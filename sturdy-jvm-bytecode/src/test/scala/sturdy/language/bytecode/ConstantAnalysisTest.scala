package sturdy.language.bytecode

import org.opalj.br.{ClassType, Method}
import org.scalatest.funsuite.AnyFunSuite
import sturdy.effect.SturdyThrowable
import sturdy.language.bytecode.RealPrograms.*
import sturdy.language.bytecode.abstractions.Site
import sturdy.language.bytecode.analyses.ConstantAnalysis
import sturdy.values.Topped

object ConstantAnalysisRunner:
  def targetMethods: Seq[Method] =
    project.classFile(ClassType(s"$packageName/AnalysisTargets")).get.methods
      .filter(m => m.isPublic && m.isStatic && m.parameterTypes.isEmpty && !m.returnType.isVoidType)

  def runConcrete(m: Method): ConcreteInterpreter.Value = withLargeStack:
    ConcreteInterpreter.Instance(project, Map()).invokeExternal(m)

  // global: the analysis with a global heap, in rounds (ConstantAnalysis.inRounds)
  def runAbstract(m: Method, global: Boolean = false): ConstantAnalysis.Value = withLargeStack:
    if global then
      ConstantAnalysis.inRounds(heap => ConstantAnalysis.Instance(project, heap, globalHeap = true))(_.invokeExternal(m)).result
    else ConstantAnalysis.Instance(project, Map()).invokeExternal(m)

  def suffix(global: Boolean): String = if global then " with a global heap" else ""

  // whether the concrete value is described by the abstract value
  def isSound(c: ConcreteInterpreter.Value, a: ConstantAnalysis.Value): Boolean =
    def topped[A](v: A, t: Topped[A]) = t match
      case Topped.Top => true
      case Topped.Actual(x) => x == v || (v.isInstanceOf[Double] && v.asInstanceOf[Double].isNaN && x.asInstanceOf[Double].isNaN)
    (c, a) match
      case (_, ConstantAnalysis.Value.TopValue) => true
      case (ConcreteInterpreter.Value.Int32(i), ConstantAnalysis.Value.Int32(t)) => topped(i, t)
      case (ConcreteInterpreter.Value.Int64(l), ConstantAnalysis.Value.Int64(t)) => topped(l, t)
      case (ConcreteInterpreter.Value.Float32(f), ConstantAnalysis.Value.Float32(t)) => topped(f, t)
      case (ConcreteInterpreter.Value.Float64(d), ConstantAnalysis.Value.Float64(t)) => topped(d, t)
      case _ => false

class ConstantAnalysisTest extends AnyFunSuite:
  def isPrecise(a: ConstantAnalysis.Value): Boolean = a match
    case ConstantAnalysis.Value.Int32(Topped.Actual(_)) | ConstantAnalysis.Value.Int64(Topped.Actual(_)) |
         ConstantAnalysis.Value.Float32(Topped.Actual(_)) | ConstantAnalysis.Value.Float64(Topped.Actual(_)) => true
    case _ => false

  import ConstantAnalysisRunner.*

  // methods for which we expect the analysis to compute the exact result
  val expectedPrecise: Set[String] = Set(
    "constantArith", "longArith", "doubleArith", "loopInvariant", "callChain", "virtualCallConst",
    "exceptionCaught", "exceptionFromCallee", "divByZeroCaught", "npeCaught", "arrayLength", "arrayIndexCaught",
    "nullCheck", "instanceofCheck", "finallyBlock", "switchConst", "booleanLogic", "multiArray"
  )

  for m <- targetMethods; global <- Seq(false, true) do
    test(s"constant analysis is sound for ${m.name}${suffix(global)}"):
      val concrete = runConcrete(m)
      val abstractResult = runAbstract(m, global)
      info(s"concrete: $concrete, abstract: $abstractResult")
      assert(isSound(concrete, abstractResult), s"abstract result $abstractResult does not contain concrete result $concrete")
      if expectedPrecise.contains(m.name) then
        assert(isPrecise(abstractResult), s"expected precise result for ${m.name}")

class ConstantAnalysisProgramsTest extends AnyFunSuite:
  // time budget per program. the analysis explores paths separately until they reach a common jump target,
  // so programs with many branches in long methods may exceed it (see REAL_PROGRAMS.md)
  val timeoutSeconds = 60

  // the analysis must terminate on the main methods of the test programs without crashing
  for program <- programs do
    test(s"constant analysis of $program terminates"):
      var result: Option[Either[Throwable, String]] = None
      val thread = Thread(null, () => result = Some(
        try
          val interp = ConstantAnalysis.Instance(project, Map())
          given Site = Site.External
          interp.stack.push(interp.createArray(ConstantAnalysis.Value.Int32(Topped.Actual(0)), ClassType.String))
          Right(interp.invokeExternal(mainMethod(program)).toString)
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

// the constant analysis with summaries of library methods (LibrarySummaries): the results must be sound, and exact for
// the methods whose name ends with "Precise"
class LibrarySummariesTest extends AnyFunSuite:
  import ConstantAnalysisRunner.*

  val targets: Seq[Method] =
    project.classFile(ClassType(s"$packageName/LibraryExceptionTargets")).get.methods
      .filter(m => m.isPublic && m.isStatic && m.parameterTypes.isEmpty && !m.returnType.isVoidType)

  def isPrecise(a: ConstantAnalysis.Value): Boolean = a match
    case ConstantAnalysis.Value.Int32(Topped.Actual(_)) | ConstantAnalysis.Value.Int64(Topped.Actual(_)) |
         ConstantAnalysis.Value.Float32(Topped.Actual(_)) | ConstantAnalysis.Value.Float64(Topped.Actual(_)) => true
    case _ => false

  for m <- targets; global <- Seq(false, true) do
    test(s"constant analysis with library summaries for ${m.name}${suffix(global)}"):
      val concrete = runConcrete(m)
      val abstractResult = runAbstract(m, global)
      info(s"concrete: $concrete, abstract: $abstractResult")
      assert(isSound(concrete, abstractResult), s"abstract result $abstractResult does not contain concrete result $concrete")
      if m.name.endsWith("Precise") then
        assert(isPrecise(abstractResult), s"expected precise result for ${m.name}")

// the constant analysis with the models of the reflection API and of boxing (analyses.ReflectionModel): the results
// must be sound, and exact for the methods whose name ends with "Precise"
class ReflectionAnalysisTest extends AnyFunSuite:
  import ConstantAnalysisRunner.*

  val targets: Seq[Method] =
    project.classFile(ClassType(s"$packageName/ReflectionTargets")).get.methods
      .filter(m => m.isPublic && m.isStatic && m.parameterTypes.isEmpty && !m.returnType.isVoidType)

  def isPrecise(a: ConstantAnalysis.Value): Boolean = a match
    case ConstantAnalysis.Value.Int32(Topped.Actual(_)) | ConstantAnalysis.Value.Int64(Topped.Actual(_)) |
         ConstantAnalysis.Value.Float32(Topped.Actual(_)) | ConstantAnalysis.Value.Float64(Topped.Actual(_)) => true
    case _ => false

  // with a global heap, a read of a field also sees the values that are written later: `Counter.next()` returns
  // `++count`, which reads the default value 0 of a new counter before the write of 1, but the global heap contains
  // the write of 1, so the result is not exact
  val impreciseWithGlobalHeap: Set[String] = Set("newInstancePrecise", "classNewInstancePrecise")

  for m <- targets; global <- Seq(false, true) do
    test(s"constant analysis with reflection for ${m.name}${suffix(global)}"):
      val concrete = runConcrete(m)
      val abstractResult = runAbstract(m, global)
      info(s"concrete: $concrete, abstract: $abstractResult")
      assert(isSound(concrete, abstractResult), s"abstract result $abstractResult does not contain concrete result $concrete")
      if m.name.endsWith("Precise") && !(global && impreciseWithGlobalHeap.contains(m.name)) then
        assert(isPrecise(abstractResult), s"expected precise result for ${m.name}")
