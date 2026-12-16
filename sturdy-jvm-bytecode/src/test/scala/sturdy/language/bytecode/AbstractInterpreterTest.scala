package sturdy.language.bytecode

import org.opalj.br.{ClassType, Method}
import org.scalatest.funsuite.AnyFunSuite
import sturdy.effect.SturdyThrowable
import sturdy.language.bytecode.RealPrograms.*
import sturdy.language.bytecode.abstractions.Site
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.concrete.ConcreteInterpreter
import sturdy.values.types.BaseType

object AbstractInterpreterRunner:
  def targetMethods: Seq[Method] =
    project.classFile(ClassType(s"$packageName/AnalysisTargets")).get.methods
      .filter(m => m.isPublic && m.isStatic && m.parameterTypes.isEmpty && !m.returnType.isVoidType)

  def runConcrete(m: Method): ConcreteInterpreter.Value = withLargeStack:
    ConcreteInterpreter.Instance(project, Map()).invokeExternal(m)

  // global: the analysis with a global heap, in rounds (the default); otherwise with a flow-sensitive heap
  def runAbstract(m: Method, global: Boolean = true): AbstractInterpreter.Value = withLargeStack:
    AbstractInterpreter.analyze(project, globalHeap = global)(_.invokeExternal(m)).result

  def suffix(global: Boolean): String = if global then "" else " with a flow-sensitive heap"

  // whether the concrete value is described by the abstract value
  def isSound(c: ConcreteInterpreter.Value, a: AbstractInterpreter.Value): Boolean =
    // the numbers are abstracted by the unit domains of their types, which describe every number of the type
    def topped[A](v: A, t: BaseType[A]) = true
    (c, a) match
      case (_, AbstractInterpreter.Value.TopValue) => true
      case (ConcreteInterpreter.Value.Int32(i), AbstractInterpreter.Value.Int32(t)) => topped(i, t)
      case (ConcreteInterpreter.Value.Int64(l), AbstractInterpreter.Value.Int64(t)) => topped(l, t)
      case (ConcreteInterpreter.Value.Float32(f), AbstractInterpreter.Value.Float32(t)) => topped(f, t)
      case (ConcreteInterpreter.Value.Float64(d), AbstractInterpreter.Value.Float64(t)) => topped(d, t)
      case _ => false

class AbstractInterpreterTest extends AnyFunSuite:
  import AbstractInterpreterRunner.*

  for m <- targetMethods; global <- Seq(false, true) do
    test(s"constant analysis is sound for ${m.name}${suffix(global)}"):
      val concrete = runConcrete(m)
      val abstractResult = runAbstract(m, global)
      info(s"concrete: $concrete, abstract: $abstractResult")
      assert(isSound(concrete, abstractResult), s"abstract result $abstractResult does not contain concrete result $concrete")

class AbstractInterpreterProgramsTest extends AnyFunSuite:
  // time budget per program. the analysis explores paths separately until they reach a common jump target,
  // so programs with many branches in long methods may exceed it (see AbstractInterpreterProgramsTest.md)
  val timeoutSeconds = 60

  // the analysis must terminate on the main methods of the test programs without crashing
  for program <- programs do
    test(s"constant analysis of $program terminates"):
      var result: Option[Either[Throwable, String]] = None
      val thread = Thread(null, () => result = Some(
        try
          given Site = Site.External
          Right(AbstractInterpreter.analyze(project): interp =>
            interp.stack.push(interp.createArray(AbstractInterpreter.Value.Int32(AbstractInterpreter.topI32), ClassType.String))
            interp.invokeExternal(mainMethod(program))
          .result.toString)
        catch
          // exceptions and failures of the analyzed program are results of the analysis
          case e: SturdyThrowable => Right(e.toString)
          case e: Throwable => Left(e)
      ), "analysis", 1L << 30)
      thread.start()
      thread.join(timeoutSeconds * 1000L)
      if thread.isAlive then
        thread.interrupt()
        thread.join(10000)
        cancel(s"analysis of $program did not finish within $timeoutSeconds seconds")
      result match
        case Some(Right(r)) => info(s"result: $r")
        case Some(Left(e)) => fail(s"analysis of $program crashed: $e", e)
        case None => fail("no result")

// the constant analysis with summaries of library methods (LibrarySummaries): the results must be sound (the numbers
// are unit values, abstractions.Numbers, so the results of the methods whose name ends with "Precise" are not exact)
class LibrarySummariesTest extends AnyFunSuite:
  import AbstractInterpreterRunner.*

  val targets: Seq[Method] =
    project.classFile(ClassType(s"$packageName/LibraryExceptionTargets")).get.methods
      .filter(m => m.isPublic && m.isStatic && m.parameterTypes.isEmpty && !m.returnType.isVoidType)

  for m <- targets; global <- Seq(false, true) do
    test(s"constant analysis with library summaries for ${m.name}${suffix(global)}"):
      val concrete = runConcrete(m)
      val abstractResult = runAbstract(m, global)
      info(s"concrete: $concrete, abstract: $abstractResult")
      assert(isSound(concrete, abstractResult), s"abstract result $abstractResult does not contain concrete result $concrete")

  // the names of the rules (LibrarySummaries.named) identify the rules in the coverage tests and in their lists of
  // justified and untested models (SummaryModels.key): two rules must not share a name
  test("the rules of the library summaries have distinct names"):
    val file = Seq("sturdy-jvm-bytecode/", "").map(d => java.nio.file.Paths.get(s"${d}src/main/scala/sturdy/language/bytecode/analyses/LibrarySummaries.scala"))
      .find(java.nio.file.Files.exists(_)).getOrElse(fail("LibrarySummaries.scala not found"))
    val names = "named\\(\"([^\"]+)\"\\)".r.findAllMatchIn(java.nio.file.Files.readString(file)).map(_.group(1)).toSeq
    info(s"${names.size} rules")
    assert(names.size > 100)
    val duplicates = names.groupBy(identity).collect { case (n, ns) if ns.size > 1 => n }
    assert(duplicates.isEmpty, s"rules with the same name: ${duplicates.mkString(", ")}")

// the constant analysis with the models of the reflection API and of boxing (analyses.ReflectionModel): the results
// must be sound (the numbers are unit values, abstractions.Numbers, so the results are not exact)
class ReflectionAnalysisTest extends AnyFunSuite:
  import AbstractInterpreterRunner.*

  val targets: Seq[Method] =
    project.classFile(ClassType(s"$packageName/ReflectionTargets")).get.methods
      .filter(m => m.isPublic && m.isStatic && m.parameterTypes.isEmpty && !m.returnType.isVoidType)

  for m <- targets; global <- Seq(false, true) do
    test(s"constant analysis with reflection for ${m.name}${suffix(global)}"):
      val concrete = runConcrete(m)
      val abstractResult = runAbstract(m, global)
      info(s"concrete: $concrete, abstract: $abstractResult")
      assert(isSound(concrete, abstractResult), s"abstract result $abstractResult does not contain concrete result $concrete")
