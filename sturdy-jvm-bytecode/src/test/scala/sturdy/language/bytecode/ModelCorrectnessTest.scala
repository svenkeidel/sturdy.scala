package sturdy.language.bytecode

import org.opalj.br.{ClassType, Method}
import org.scalatest.funsuite.AnyFunSuite
import sturdy.effect.SturdyThrowable
import sturdy.language.bytecode.ModelCorrectness.*
import sturdy.language.bytecode.RealPrograms.*
import sturdy.language.bytecode.generic.MethodModels

// The correctness of the models of JDK methods against a deep analysis of their bytecode (see ModelCorrectness and
// ModelCorrectnessTest.md). One test per target of programs/ModelCorrectnessTargets.java: the probe of the target (its
// last invoke instruction) is analyzed with the models and with the deep analysis, and the model must describe the
// heap (garbage collected with the receiver, the arguments and the result or the exception as roots), the result, the
// exceptions and the callbacks of the deep analysis.
object ModelCorrectnessTargets:
  val className = "ModelCorrectnessTargets"

  def targets: Seq[Method] =
    project.classFile(ClassType(s"$packageName/$className")).get.methods
      .filter(m => m.isPublic && m.isStatic && m.parameterTypes.isEmpty && m.body.isDefined)
      .sortBy(_.name)

  // analyzes the target with the models (deep = false) or with the deep analysis
  def analyze(target: Method, deep: Boolean): ProbeAnalysis =
    val analysis = ProbeAnalysis(project, deep, probeSite(target))
    try analysis.invokeExternal(target) catch case _: SturdyThrowable => ()
    analysis

  def check(target: Method): (Result, ProbeAnalysis, ProbeAnalysis) = withLargeStack:
    val model = analyze(target, deep = false)
    val deep = analyze(target, deep = true)
    (compare(project, deep.record, model.record), deep, model)

  // A difference of the deep analysis that a review found to come from its imprecision, not from the model.
  // finding: a part of the text of the violation (Finding.toString) that it justifies.
  final case class Justified(finding: String, reason: String)

  // The reviewed differences per target. A test fails if a violation has no justification, and also if a
  // justification justifies no violation (the deep analysis or the model changed, and the list must be reviewed).
  val justified: Map[String, Seq[Justified]] = Map(
    "arrayDequePush" -> Seq(
      Justified("IllegalStateException(explicit at ArrayDeque.newCapacity",
        "ArrayDeque throws it when the capacity would overflow an int (a deque of about Integer.MAX_VALUE elements), " +
        "which the memory of the JVM excludes (like the OutOfMemoryError that the analysis ignores); the deep analysis " +
        "abstracts the capacity by a unit value")),
    "collectionsSort" -> Seq(
      Justified("ConcurrentModificationException(explicit at ArrayList.sort",
        "ArrayList.sort throws it when the modCount changed during the sort, i.e., when compareTo modifies the list, " +
        "which Item.compareTo does not; the deep analysis abstracts the modCount by a unit value")),
    "hashMapPutAll" -> Seq(
      Justified("ConcurrentModificationException(explicit at HashMap$HashIterator.nextNode",
        "the iterator over the argument checks its modCount, which putAll does not change (the maps differ); the deep " +
        "analysis abstracts the modCount by a unit value"),
      Justified("NoSuchElementException(explicit at HashMap$HashIterator.nextNode",
        "putAll calls next only after hasNext, which the deep analysis abstracts by a unit boolean")),
    "hashMapPutIfAbsent" -> Seq(
      Justified("result: the deep analysis gives ModelCorrectnessTargets$Item@hashMapPutIfAbsent:38",
        "putIfAbsent returns the previous value of the key, not its argument; the deep analysis reads the value that " +
        "the call itself stored into the node of the key (weak updates, the loop over the bin joins the states)")),
    "linkedHashMapPut" -> Seq(
      Justified("result: the deep analysis gives ModelCorrectnessTargets$Item@linkedHashMapPut:38",
        "put returns the previous value of the key, not its argument; the deep analysis reads the value that the call " +
        "itself stored into the node of the key (weak updates, the loop over the bin joins the states)")),
    "optionalGet" -> Seq(
      Justified("NoSuchElementException(explicit at Optional.get",
        "the Optional of Optional.of(item) holds item, which is not null, so get does not throw; the deep analysis " +
        "initializes the field value with the default null, which the weak update of the constructor keeps")),
    "stackPop" -> Seq(
      Justified("ArrayIndexOutOfBoundsException(explicit at Vector.elementAt",
        "Stack.pop calls peek, which throws EmptyStackException if the size is 0, before elementAt and removeElementAt " +
        "check the index size() - 1 against the size; the deep analysis abstracts the sizes by unit values"),
      Justified("ArrayIndexOutOfBoundsException(explicit at Vector.removeElementAt",
        "as for elementAt: the index size() - 1 of a non-empty stack is within its bounds")),
    "treeMapGet" -> Seq(
      Justified("the deep analysis calls ModelCorrectnessTargets$Item.compareTo",
        "the TreeMap has a comparator (ByValue), so TreeMap.get never calls compareTo; the deep analysis reads the " +
        "default null of the field comparator, as the heap updates are weak")),
  )

class ModelCorrectnessTest extends AnyFunSuite:
  import ModelCorrectnessTargets.*

  for target <- targets do
    test(s"the model is correct for ${target.name}"):
      val (result, deep, model) = check(target)
      val probe = model.record.callees.map(m => MethodModels.key(m)).mkString(", ")
      assert(deep.record.before.nonEmpty, s"the deep analysis does not reach the probe ($probe)")
      assert(model.record.before.nonEmpty, s"the analysis with the models does not reach the probe")
      info(s"probe: $probe")
      info(result.summary)
      info(s"the deep analysis analyzed ${deep.analyzedLibraryMethods.size} JDK methods")
      if result.inconclusive.nonEmpty then
        info(s"${result.inconclusive.size} inconclusive comparisons (the deep analysis is less precise than the model):")
        result.inconclusive.take(8).foreach(f => info(s"  $f"))
      assert(result.inputViolations.isEmpty,
        "the inputs of the probe differ (the models of the calls before it):\n  " + result.inputViolations.mkString("\n  "))
      val justifications = justified.getOrElse(target.name, Seq())
      val (excused, violations) = result.violations.partition(v => justifications.exists(j => v.toString.contains(j.finding)))
      if excused.nonEmpty then
        info(s"${excused.size} justified differences (reviewed, see ModelCorrectnessTest.justified):")
        justifications.foreach(j => info(s"  ${j.finding}: ${j.reason}"))
      assert(violations.isEmpty, "\n  " + violations.mkString("\n  "))
      val unused = justifications.filterNot(j => result.violations.exists(_.toString.contains(j.finding)))
      assert(unused.isEmpty, s"justifications without differences (review ModelCorrectnessTest.justified): ${unused.map(_.finding).mkString(", ")}")
