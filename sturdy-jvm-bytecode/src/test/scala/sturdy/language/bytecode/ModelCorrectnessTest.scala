package sturdy.language.bytecode

import org.opalj.br.{ClassType, Method}
import org.scalatest.funsuite.AnyFunSuite
import sturdy.effect.SturdyThrowable
import sturdy.language.bytecode.ModelCorrectness.*
import sturdy.language.bytecode.RealPrograms.*
import sturdy.language.bytecode.abstractions.Site
import sturdy.language.bytecode.analyses.LibrarySummaries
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

  // analyzes the target with the models (deep = false) or with the deep analysis, recording the probe (null: none)
  // and the models that the analysis applies
  def analyze(target: Method, deep: Boolean, probe: Site): ProbeAnalysis =
    val analysis = ProbeAnalysis(project, deep, probe)
    val modelListener = MethodModels.listener.get()
    val summaryListener = LibrarySummaries.summaryListener.get()
    MethodModels.listener.set(Some(k => analysis.fired(k)))
    LibrarySummaries.summaryListener.set(Some(r => analysis.fired(summaryKey(r))))
    try analysis.invokeExternal(target) catch case _: SturdyThrowable => ()
    finally
      MethodModels.listener.set(modelListener)
      LibrarySummaries.summaryListener.set(summaryListener)
    analysis

  def check(target: Method): (Result, ProbeAnalysis, ProbeAnalysis) = check(target, probeSite(target))

  def check(target: Method, probe: Site): (Result, ProbeAnalysis, ProbeAnalysis) = withLargeStack:
    val model = analyze(target, deep = false, probe)
    val deep = analyze(target, deep = true, probe)
    (compare(project, deep.record, model.record), deep, model)

  // A difference of the deep analysis that a review found to come from its imprecision, not from the model.
  // finding: a part of the text of the violation (Finding.toString) that it justifies.
  final case class Justified(finding: String, reason: String)

  // The reviewed differences per target. A test fails if a violation has no justification, and also if a
  // justification justifies no violation (the deep analysis or the model changed, and the list must be reviewed).
  // The exceptions of the JDK on infeasible paths are listed in ModelCorrectness.infeasibleThrows.
  val justified: Map[String, Seq[Justified]] = Map(
    "linkedHashMapPut" -> Seq(
      Justified("result: the deep analysis gives ModelCorrectnessTargets$Item@linkedHashMapPut:38",
        "put returns the previous value of the key, not its argument; the deep analysis reads the value that the call " +
        "itself stored into the node of the key (weak updates, the loop over the bin joins the states)")),
    "treeMapGet" -> Seq(
      Justified("the deep analysis calls ModelCorrectnessTargets$Item.compareTo",
        "the TreeMap has a comparator (ByValue), so TreeMap.get never calls compareTo; the deep analysis reads the " +
        "default null of the field comparator, as the heap updates are weak")),
    // the deep analysis does not run the tasks of a ThreadPoolExecutor: it starts the worker thread with the model of
    // Thread.start, which only calls run methods of the program, and the worker is an object of the JDK. The task stays
    // NEW, and the deep analysis does not decide the state of the FutureTask that the loop of awaitDone reads.
    "futureGet" -> Seq(
      Justified("ExecutionException(explicit at FutureTask.report",
        "MakeTask.call does not throw, so the future does not complete exceptionally; the deep analysis does not run " +
        "the task and does not decide the state of the FutureTask")),
    "futureGetTimeout" -> Seq(
      Justified("ExecutionException(explicit at FutureTask.report",
        "MakeTask.call does not throw, so the future does not complete exceptionally; the deep analysis does not run " +
        "the task and does not decide the state of the FutureTask")),
    "futureGetFailing" -> Seq(
      Justified("the deep analysis returns, the model never returns",
        "Fail.call always throws, so get never returns normally; the deep analysis does not run the task, does not " +
        "decide the state of the FutureTask, and returns the default null of its field outcome")),
    "enumValueOfMissing" -> Seq(
      Justified("the deep analysis returns, the model never returns",
        "Level has no constant MIDDLE, so valueOf always throws an IllegalArgumentException; the deep analysis does not " +
        "decide the lookup of the name in the map of Class.enumConstantDirectory")),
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
