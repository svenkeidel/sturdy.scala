package sturdy.language.bytecode

import org.opalj.br.{ClassType, Method, MethodDescriptor}
import org.scalatest.funsuite.AnyFunSuite
import sturdy.effect.except.{AbstractSturdyException, ConcreteSturdyException}
import sturdy.effect.failure.CFailureException
import sturdy.language.bytecode.RealPrograms.*
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.concrete.ConcreteInterpreter
import sturdy.language.bytecode.generic.JvmExcept

// Soundness tests of the models of library methods of the constant analysis (analyses.AbstractJDKModels, the
// abstract instance of the interface generic.JDKModels), one test per model: the soundness lemmas of the operations
// of the interface (the operation of the analysis approximates the one of the concrete interpreter). The targets are the public static methods of programs/JDKModelTargets.java and programs/ModelTargets.java (which
// applies the operations that JDKModelTargets does not, see ModelCoverageTest); each stores objects of the
// program in a library data structure, gets them back and calls a method of the program on them.
//
// For each target, the test checks (with the instrumented interpreters RecordingAnalysis and CheckingInterpreter) that
//   - the analysis evaluated every instruction that the concrete interpreter executes, in an abstract state that
//     describes the concrete state (operand stack and local variables, with objects identified by allocation site),
//     including the methods of the program that the library calls (hashCode, equals, compareTo, compare),
//   - the result of the concrete interpreter is described by the result of the analysis.
// A second test per target checks that the concrete interpreter, the reference of the soundness test, returns the same
// result as the JVM.
object JDKModelTargets:
  val classNames: Seq[String] = Seq("JDKModelTargets", "ModelTargets")

  def targets: Seq[Method] = classNames.flatMap: className =>
    project.classFile(ClassType(s"$packageName/$className")).get.methods
      .filter(m => m.isPublic && m.isStatic && m.parameterTypes.isEmpty && m.returnType == org.opalj.br.IntegerType)
      .sortBy(_.name)

  def runOnHost(m: Method): Int =
    Class.forName(m.classFile.thisType.toJava).getMethod(m.name).invoke(null).asInstanceOf[Integer]

  // the name of a target in the names of the tests
  def name(m: Method): String = if m.classFile.thisType.simpleName == "JDKModelTargets" then m.name else s"${m.classFile.thisType.simpleName}.${m.name}"

class JDKModelsTest extends AnyFunSuite:
  import JDKModelTargets.*

  // the analysis of the target, with a global heap in rounds (the instance of the final round) or without
  def analyze(m: Method, global: Boolean): (RecordingAnalysis, Option[AbstractInterpreter.Value]) =
    def run(analysis: RecordingAnalysis) = try Some(analysis.invokeExternal(m)) catch case AbstractSturdyException => None
    if global then
      val rounds = AbstractInterpreter.inRounds(heap => RecordingAnalysis(project, heap, globalHeap = true))(run)
      (rounds.instance, rounds.result)
    else
      val analysis = RecordingAnalysis(project, globalHeap = false)
      (analysis, run(analysis))

  for m <- targets; global <- Seq(false, true) do
    test(s"library model is sound for ${name(m)}${if global then "" else " with a flow-sensitive heap"}"):
      withLargeStack:
        val (analysis, abstractResult) = analyze(m, global)
        val interp = CheckingInterpreter(project, analysis)
        val concrete =
          try interp.invokeExternal(m)
          catch
            case ConcreteSturdyException(JvmExcept.ThrowObject(exc: ConcreteInterpreter.Value @unchecked, _, _)) =>
              fail(s"the concrete interpreter throws ${interp.jdkModels.typeOf(exc).toJava}")
            case CFailureException(kind, message) => fail(s"the concrete interpreter fails: $kind: $message")
        val violations = interp.violations.values.toSeq
        assert(violations.isEmpty, "\n" + violations.take(10).map((v, n) =>
          s"  ${v.kindLabel} at ${v.method}:${v.pc} ${v.instruction} ($n times${if v.underCallback then ", under callback" else ""}): ${v.detail}").mkString("\n"))
        assert(interp.checkedExecutions > 0)
        abstractResult match
          case None => fail(s"the concrete interpreter returns $concrete, but the analysis determines that the method never returns")
          case Some(r) =>
            val sound = AbstractInterpreterSoundness.valueSoundness(using interp).isSound(concrete, r)
            assert(sound.isSound, s"the concrete interpreter returns $concrete, the analysis $r: $sound")
        info(s"concrete: $concrete, abstract: $abstractResult")

  // the dispatch is shared: each JDK method has at most one operation, and each method of an interface names a method
  // of the JDK (a misspelled descriptor would leave the method without a model)
  test("the interfaces of the models cover disjoint sets of methods of the JDK"):
    val jdkModels = ConcreteInterpreter.Instance(project, Map()).jdkModels
    val interfaces = Seq("JDKModels" -> jdkModels, "ReflectionModels" -> jdkModels.reflection, "UnsafeModels" -> jdkModels.unsafe, "VarHandleModels" -> jdkModels.varHandles,
      "FileSystemModels" -> jdkModels.fileSystem, "MethodHandleModels" -> jdkModels.methodHandleModel)
    for (n1, i1) <- interfaces; (n2, i2) <- interfaces if n1 < n2 do
      val shared = i1.modeledMethods intersect i2.modeledMethods
      assert(shared.isEmpty, s"$n1 and $n2 share operations for ${shared.mkString(", ")}")
    def exists(key: String): Boolean =
      val paren = key.indexOf('(')
      val dot = key.lastIndexOf('.', paren)
      project.classFile(ClassType(key.take(dot))).exists(_.findMethod(key.substring(dot + 1, paren), MethodDescriptor(key.drop(paren))).isDefined)
    // the models of methods that only some versions of the JDK have (JDK 25)
    val versionSpecific = Set("jdk/internal/misc/CDS.getCDSConfigStatus()I", "jdk/xml/internal/JdkXmlConfig.loadConfig(Z)V",
      "java/lang/Class.forName0(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;",
      "jdk/internal/misc/Unsafe.knownObjectFieldOffset0(Ljava/lang/Class;Ljava/lang/String;)J",
      "java/lang/StackStreamFactory$AbstractStackWalker.callStackWalk(IILjdk/internal/vm/ContinuationScope;Ljdk/internal/vm/Continuation;II[Ljava/lang/Object;)Ljava/lang/Object;",
      "java/lang/StackStreamFactory$AbstractStackWalker.fetchStackFrames(IJIII[Ljava/lang/Object;)I",
      "java/lang/StackFrameInfo.expandStackFrameInfo()V", "java/lang/Thread.sleepNanos0(J)V", "java/lang/ref/PhantomReference.clear0()V")
    // the analysis models methods of java.lang.invoke whose bytecode the concrete interpreter executes
    val analysisMethodHandles = sturdy.language.bytecode.analyses.AbstractMethodHandleModel(RecordingAnalysis(project, globalHeap = false), null, null)
    for (name, i) <- interfaces :+ ("AbstractMethodHandleModel" -> analysisMethodHandles) do
      // the models of the collection factories of Guava (not on the class path of the tests)
      val missing = i.modeledMethods.filterNot(k => exists(k) || versionSpecific.contains(k) || k.startsWith("com/google/common/collect/"))
      assert(missing.isEmpty, s"$name has operations for methods that are not in the JDK: ${missing.toSeq.sorted.mkString(", ")}")

  for m <- targets do
    test(s"concrete interpreter agrees with the JVM on ${name(m)}"):
      val concrete = withLargeStack:
        try ConcreteInterpreter.Instance(project, Map()).invokeExternal(m)
        catch case CFailureException(kind, message) => fail(s"the concrete interpreter fails: $kind: $message")
      assertResult(ConcreteInterpreter.Value.Int32(runOnHost(m)))(concrete)
