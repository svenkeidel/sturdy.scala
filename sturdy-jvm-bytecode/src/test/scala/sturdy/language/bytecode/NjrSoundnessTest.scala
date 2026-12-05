package sturdy.language.bytecode

import org.opalj.br.analyses.Project
import org.opalj.br.analyses.Project.JavaClassFileReader
import org.opalj.br.instructions.Instruction
import org.opalj.br.{ClassFile, ClassType, Method, MethodDescriptor, ReferenceType}
import org.scalatest.funsuite.AnyFunSuite
import sturdy.data.JOptionC
import sturdy.effect.SturdyThrowable
import sturdy.effect.except.{AbstractSturdyException, ConcreteSturdyException}
import sturdy.effect.failure.{AFallible, CFailureException, CollectedFailures}
import sturdy.language.bytecode.abstractions.{Addr, ExceptionTarget, Site}
import sturdy.language.bytecode.analyses.ConstantAnalysis
import sturdy.language.bytecode.concrete.ConcreteInterpreter
import sturdy.language.bytecode.generic.{FixIn, JvmExcept}
import sturdy.values.{Join, Topped, given}
import sturdy.{IsSound, Soundness}

import java.io.File
import java.net.URL
import java.nio.file.{Files, Paths}
import java.util.concurrent.TimeUnit
import scala.collection.immutable.ArraySeq
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

// Soundness tests of the constant analysis against the concrete interpreter on the programs of the NJR-1 corpus
// (https://zenodo.org/records/4632231), prepared by `sbt sturdy_jvm_bytecode/prepareNjrTests` (see
// project/NjrTests.scala).
//
// Each benchmark is a Java program with a main class. Its application classes (classes/) are analyzed, its third-party
// libraries (lib/) and the JDK are library code: the constant analysis does not analyze library methods (see the
// soundness assumptions in ConstantAnalysis), the concrete interpreter executes them.
//
// For each benchmark, the main method is analyzed with an empty argument array, recording for every instruction of an
// application method the join of the abstract states (operand stack and local variables) in which the analysis
// evaluated it. Then the concrete interpreter runs the main method with an empty argument array and, before every
// instruction of an application method, checks that the concrete state is described by the recorded abstract state:
//   - the analysis reached the instruction,
//   - the operand stacks have the same height and every concrete operand and local variable is in the concretization
//     of the abstract one: numbers are constants or ⊤; null requires a possibly-null reference; an object requires an
//     abstract object with the same allocation site and class (or an unknown reference); an array requires an abstract
//     array with the same allocation site, type and a matching length (or an unknown reference).
// Additionally, the outcome of main must be described: if main returns normally, the analysis must not determine that
// it never returns; if it throws an exception of class C, the analysis must throw C or an unknown object.
//
// Since the check is done during the concrete run, the states of runs that the concrete interpreter does not complete
// (unsupported native methods, timeouts) are checked up to that point. The analysis must complete, since states of an
// incomplete fixpoint iteration are no over-approximation.
//
// Violations in code that runs while a library method is on the concrete call stack (callbacks of library code into
// the application, e.g., hashCode called by a HashMap) are reported separately: the analysis does not follow such
// callbacks by design (soundiness), unless a library summary describes them. Only the other violations fail a test.
//
// The concrete interpreter is the reference, so every benchmark is also run on the JVM that runs the tests, and the
// output of the concrete interpreter is compared with the output of the JVM (equal if both complete, a prefix
// otherwise). The comparison is only reported, it does not fail a test (outputs may be nondeterministic).
//
// Environment variables:
//   NJR_TIMEOUT   time budget in seconds per run of each interpreter (default 60)
//   NJR_JVM_TIMEOUT  time budget in seconds per run of the JVM (default 30)
//   NJR_TESTS     file with the ids of the benchmarks to run (one per line); reports get the suffix -selection
//   NJR_WORKERS   number of benchmarks that are run in parallel (default 1)
//   NJR_GLOBAL_HEAP  false: the analysis uses the flow-sensitive heap instead of the global heap
//   NJR_DUMP_STATES  directory to which the abstract states recorded for each benchmark are written
//   NJR_RESUME    true: continues an interrupted run: the benchmarks already listed in the progress file are skipped
//                 (their results are only in the progress files, not in the reports)
object NjrTests:
  type CValue = ConcreteInterpreter.Value
  type AValue = ConstantAnalysis.Value
  val CValue = ConcreteInterpreter.Value
  val AValue = ConstantAnalysis.Value

  val baseDir: File = File("./sturdy-jvm-bytecode/njr-tests")
  val manifest: File = File(baseDir, "benchmarks.tsv")
  val timeoutSeconds: Int = sys.env.get("NJR_TIMEOUT").map(_.toInt).getOrElse(60)
  val jvmTimeoutSeconds: Int = sys.env.get("NJR_JVM_TIMEOUT").map(_.toInt).getOrElse(30)
  val workers: Int = sys.env.get("NJR_WORKERS").map(_.toInt).getOrElse(1)

  case class Benchmark(id: String, dir: File, mainClass: String):
    def classesDir: File = File(dir, "classes")
    def libDir: File = File(dir, "lib")

  val selection: Option[Set[String]] =
    sys.env.get("NJR_TESTS").map(f => Files.readAllLines(Paths.get(f)).asScala.map(_.trim).filter(_.nonEmpty).toSet)

  lazy val benchmarks: Seq[Benchmark] =
    if !manifest.exists then Seq()
    else Files.readAllLines(manifest.toPath).asScala.toSeq.filter(_.nonEmpty).map: line =>
      val Array(id, dir, main) = line.split("\t", -1)
      Benchmark(id, File(baseDir, dir), main)
    .filter(b => selection.forall(_.contains(b.id)))

  // ------------------------------------------------------------------------------------------------------------
  // the project

  // the class files of the modules of the Java SE platform (java.*) of the JDK that runs the tests, which are the
  // modules an application on the class path can use. The JDK is read once and shared by the projects of all benchmarks.
  lazy val jdkClassFiles: Seq[(ClassFile, URL)] =
    val jmods = File(System.getProperty("java.home"), "jmods")
    val modules = Option(jmods.listFiles()).toSeq.flatten.filter(f => f.getName.startsWith("java.") && f.getName.endsWith(".jmod"))
    if modules.isEmpty then OpenJdkTests.jdkClassFiles
    else modules.sortBy(_.getName).toSeq.flatMap(m => JavaClassFileReader().ClassFiles(m))
  lazy val jdkTypes: Set[ClassType] = jdkClassFiles.map(_._1.thisType).toSet

  // as on the class path of the JVM, classes of the JDK take precedence over those of the libraries, and classes of
  // the application over those of the libraries
  def loadProject(b: Benchmark): Project[URL] =
    val app = JavaClassFileReader().ClassFiles(b.classesDir)
    val appTypes = app.map(_._1.thisType).toSet
    val lib = if b.libDir.isDirectory then JavaClassFileReader().ClassFiles(b.libDir) else Seq()
    val libs = lib.filter(cf => !jdkTypes.contains(cf._1.thisType) && !appTypes.contains(cf._1.thisType))
      // classes that occur several times in the libraries: the first one wins
      .groupBy(_._1.thisType).values.map(_.head).toSeq
    // inconsistencies (e.g., calls of methods that have been removed from the JDK since Java 8) are ignored: as on the
    // JVM, they only matter if the code is executed
    Project(app, libs ++ jdkClassFiles, true, Iterable.empty, (_, _) => ())

  def mainMethod(project: Project[URL], b: Benchmark): Option[Method] =
    project.classFile(ClassType(b.mainClass.replace('.', '/'))).flatMap(_.findMethod("main", MethodDescriptor("([Ljava/lang/String;)V")))

  // ------------------------------------------------------------------------------------------------------------
  // the JVM

  // exception: the class of the exception that main throws (from the message of the JVM on stderr)
  case class JvmResult(exitCode: Option[Int], output: String, exception: Option[String]):
    def completed: Boolean = exitCode.contains(0)
    def label: String = exitCode match
      case Some(0) => "returns"
      case Some(c) => s"exit $c"
      case None => "timeout"

  private val jvmDir = File(baseDir, "jvm")

  // runs the benchmark on the JVM that runs the tests, in a scratch directory and without input; the results are cached
  def runJvm(b: Benchmark): JvmResult =
    val outFile = File(jvmDir, s"${b.id}.out")
    val exitFile = File(jvmDir, s"${b.id}.exit")
    val errFile = File(jvmDir, s"${b.id}.err")
    // the class of the uncaught exception of main, as reported by the JVM
    def uncaught: Option[String] =
      if !errFile.exists then None
      else """Exception in thread "main" ([\w.$]+)""".r.findFirstMatchIn(Files.readString(errFile.toPath)).map(_.group(1))
    if outFile.exists && exitFile.exists && errFile.exists then
      val code = Files.readString(exitFile.toPath).trim
      return JvmResult(code.toIntOption, Files.readString(outFile.toPath), uncaught)
    jvmDir.mkdirs()
    val javaBin = Paths.get(System.getProperty("java.home"), "bin", "java").toString
    val cp = Seq(b.classesDir, b.libDir).map(_.getAbsolutePath).mkString(File.pathSeparator)
    val scratch = File(baseDir, s"scratch/${b.id}")
    scratch.mkdirs()
    val process = ProcessBuilder(javaBin, "-Xmx512m", "-Djava.awt.headless=true", "-cp", cp, b.mainClass)
      .directory(scratch)
      .redirectError(errFile)
      .redirectOutput(outFile)
      .start()
    process.getOutputStream.close()
    val finished = process.waitFor(jvmTimeoutSeconds, TimeUnit.SECONDS)
    if !finished then
      process.descendants().forEach(_.destroyForcibly())
      process.destroyForcibly()
      process.waitFor(10, TimeUnit.SECONDS)
    val code = if finished then Some(process.exitValue()) else None
    Files.writeString(exitFile.toPath, code.map(_.toString).getOrElse("timeout"))
    JvmResult(code, Files.readString(outFile.toPath), uncaught)

  // ------------------------------------------------------------------------------------------------------------
  // timeouts

  // runs f in a thread with a large stack; None if it does not finish in time
  def withTimeout[A](f: => A): Either[Throwable, Option[A]] =
    @volatile var result: Option[Either[Throwable, A]] = None
    val thread = Thread(null, () => result = Some(try Right(f) catch case t: Throwable => Left(t)), "njr-test", 1L << 30)
    thread.start()
    thread.join(timeoutSeconds * 1000L)
    if thread.isAlive then
      thread.interrupt()
      thread.join(30000)
    result match
      case Some(Right(a)) => Right(Some(a))
      case Some(Left(_: InterruptedException)) | None => Right(None)
      case Some(Left(t)) => Left(t)

  // ------------------------------------------------------------------------------------------------------------
  // the constant analysis, recording the abstract states of the instructions of the application

  // the join of the abstract states in which the analysis evaluated an instruction.
  // consistent is false if the analysis evaluated the instruction with operand stacks of different heights.
  final class AbstractState(var stack: List[AValue], var locals: ArraySeq[AValue], var consistent: Boolean)

  private val joinValue: Join[AValue] =
    import ConstantAnalysis.given
    import sturdy.values.integer.given
    import sturdy.values.floating.given
    ConstantAnalysis.CombineValue

  private def joinValues(vs1: Seq[AValue], vs2: Seq[AValue]): Seq[AValue] =
    vs1.lazyZip(vs2).map((v1, v2) => joinValue(v1, v2).get)

  class RecordingAnalysis(proj: Project[URL], initStore: Map[abstractions.Addr, AValue] = Map(), globalHeap: Boolean = true)
    extends ConstantAnalysis.Instance(proj, initStore, globalHeap):
    val states: java.util.IdentityHashMap[Method, mutable.HashMap[Int, AbstractState]] = java.util.IdentityHashMap()

    // With Opts.cacheAcrossRounds, the rounds share the fixpoint cache, so the final round does not evaluate the
    // instructions of reused cache entries. The states are then recorded per computation of a fixpoint node (the
    // states of the instructions it evaluates itself) and joined per cache entry; when the analysis removes a cache
    // entry between rounds, its states are removed as well. The recorded states are the join of the states of the
    // cache entries at the end (finishRecording), which are those that the final round would compute.
    private type Log = java.util.IdentityHashMap[Method, mutable.HashMap[Int, AbstractState]]
    private val logging = globalHeap && sturdy.util.Opts.cacheAcrossRounds
    private val logs: mutable.HashMap[(FixIn, Any), Log] = mutable.HashMap()
    private var current: Log = states

    override def enterMethod_open(pc: Int, mth: Method)(using Fixed): Unit =
      if !logging then super.enterMethod_open(pc, mth)
      else
        val dom = FixIn.Jump(pc, mth)
        val key = (dom, effectStack.getInState(dom))
        val saved = current
        current = java.util.IdentityHashMap()
        try super.enterMethod_open(pc, mth)
        finally
          val log = current
          current = saved
          logs.get(key) match
            case None => logs(key) = log
            case Some(old) => mergeLog(old, log)

    override protected def cacheEntryRemoved(dom: FixIn, in: Any): Unit =
      if logging then logs.remove((dom, in))

    override def roundsFinished(): Unit = finishRecording()

    private def finishRecording(): Unit =
      if logging then
        logs.valuesIterator.foreach(mergeLog(states, _))
        logs.clear()

    private def mergeLog(into: Log, log: Log): Unit =
      log.forEach: (mth, pcs) =>
        val target = into.computeIfAbsent(mth, _ => mutable.HashMap())
        for (pc, s) <- pcs do recordState(target, pc, s.stack, s.locals, s.consistent)

    private def recordState(pcs: mutable.HashMap[Int, AbstractState], pc: Int, operands: List[AValue], locals: ArraySeq[AValue], consistent: Boolean): Unit =
      pcs.get(pc) match
        case None => pcs += pc -> AbstractState(operands, locals, consistent)
        case Some(s) =>
          if !consistent || s.stack.size != operands.size || s.locals.size != locals.size then s.consistent = false
          else
            s.stack = joinValues(s.stack, operands).toList
            s.locals = ArraySeq.from(joinValues(s.locals, locals))

    private val isApplication: java.util.IdentityHashMap[ClassFile, java.lang.Boolean] = java.util.IdentityHashMap()

    def isApplicationMethod(mth: Method): Boolean =
      isApplication.computeIfAbsent(mth.classFile, cf => !project.isLibraryType(cf.thisType))

    override def eval(inst: Instruction, mth: Method, pc: Int)(using Fixed): Unit =
      if mth != null && isApplicationMethod(mth) then record(mth, pc)
      super.eval(inst, mth, pc)

    private def record(mth: Method, pc: Int): Unit =
      val operands = stack.peekN(stack.frameSize) match
        case JOptionC.Some(vs) => vs
        case _ => List()
      val locals = Option(frame.getVars).getOrElse(ArraySeq.empty[AValue])
      val pcs = current.computeIfAbsent(mth, _ => mutable.HashMap())
      recordState(pcs, pc, operands, locals, true)

  // returned: the abstract result if main may return normally; thrown: the abstract objects that main may throw
  case class AbstractOutcome(returned: Option[AValue], thrown: Seq[AValue], failures: Set[String])

  enum AnalysisResult:
    // rounds: the number of rounds of the analysis with a global heap (1 without)
    case Completed(interp: RecordingAnalysis, outcome: AbstractOutcome, millis: Long, rounds: Int)
    case Unsupported(reason: String)
    case Crashed(reason: String)
    case Timeout

    def label: String = this match
      case Completed(_, _, _, _) => "completed"
      case Unsupported(_) => "unsupported"
      case Crashed(_) => "error"
      case Timeout => "timeout"

  // whether the analysis runs in rounds with a global heap (the default; NJR_GLOBAL_HEAP=false selects the
  // flow-sensitive heap): the states and outcome of the final round are checked
  val globalHeap: Boolean = !sys.env.get("NJR_GLOBAL_HEAP").contains("false")

  // analyzes main in the instance; throws if the analysis does not support the program
  private def analyzeMain(interp: RecordingAnalysis, main: Method): AbstractOutcome =
    given Site = Site.External
    interp.stack.push(interp.createArray(AValue.Int32(Topped.Actual(0)), ClassType.String))
    val failures = interp.failure.asInstanceOf[CollectedFailures[?]]
    val r = failures.fallible:
      try Some(interp.invokeExternal(main)) catch case AbstractSturdyException => None
    val thrown = interp.except.getState.toOption.toSeq.flatMap(_.collect:
      case (ExceptionTarget.Throw(_), state) => state.value)
    def show(msgs: Iterable[(Any, String)]) = msgs.map((k, msg) => s"$k: $msg").toSet
    r match
      case AFallible.Unfailing(r) => AbstractOutcome(r, thrown, Set())
      case AFallible.MaybeFailing(r, msgs) => AbstractOutcome(r, thrown, show(msgs.set))
      case AFallible.Failing(msgs) => AbstractOutcome(None, thrown, show(msgs.set))
      case AFallible.Diverging(recur) => AbstractOutcome(None, thrown, Set(s"diverging: $recur"))

  def runAnalysis(proj: Project[URL], main: Method, global: Boolean = globalHeap): AnalysisResult =
    val start = System.nanoTime()
    def millis = (System.nanoTime() - start) / 1000000
    val result = withTimeout:
      try
        if global then
          val rounds = ConstantAnalysis.inRounds(heap => RecordingAnalysis(proj, heap, globalHeap = true))(analyzeMain(_, main))
          AnalysisResult.Completed(rounds.instance, rounds.result, millis, rounds.rounds)
        else
          val interp = RecordingAnalysis(proj, globalHeap = false)
          AnalysisResult.Completed(interp, analyzeMain(interp, main), millis, 1)
      catch
        case e: UnsupportedOperationException => AnalysisResult.Unsupported(String.valueOf(e.getMessage).take(200))
        case e: InterruptedException => throw e
        case e: SturdyThrowable => AnalysisResult.Crashed(s"uncaught $e".take(300))
    result match
      case Right(Some(r)) => r
      case Right(None) => AnalysisResult.Timeout
      case Left(e) => AnalysisResult.Crashed(String.valueOf(e).take(300))

  // ------------------------------------------------------------------------------------------------------------
  // soundness of values

  def inGamma[A](c: A, a: Topped[A], same: (A, A) => Boolean = (x: A, y: A) => x == y): Boolean =
    InstructionSoundness.inGamma(c, a, same)

  // whether the concrete value is in the concretization of the abstract value; the concrete interpreter instance is
  // needed to inspect concrete objects whose abstract allocation site differs from the concrete one (see describesObject)
  given valueSoundness(using interp: ConcreteInterpreter.Instance): Soundness[CValue, AValue] with
    override def isSound(c: CValue, a: AValue): IsSound = (c, a) match
      case (_, AValue.TopValue) => IsSound.Sound
      case (CValue.Int32(i), AValue.Int32(t)) => IsSound(inGamma(i, t), s"int $i is not described by $t")
      case (CValue.Int64(l), AValue.Int64(t)) => IsSound(inGamma(l, t), s"long $l is not described by $t")
      case (CValue.Float32(f), AValue.Float32(t)) => IsSound(inGamma(f, t, InstructionSoundness.sameFloat), s"float $f is not described by $t")
      case (CValue.Float64(d), AValue.Float64(t)) => IsSound(inGamma(d, t, InstructionSoundness.sameDouble), s"double $d is not described by $t")
      case (CValue.Void, AValue.Void) => IsSound.Sound
      case (CValue.ReferenceValue(r), AValue.ReferenceValue(ar)) =>
        if ar.unknown then IsSound.Sound
        else r match
          case ConcreteInterpreter.RefValue.Null => IsSound(ar.maybeNull, "null is not described by a reference that is never null")
          case ConcreteInterpreter.RefValue.Object((site, _), cls, _) =>
            IsSound(ar.objects.exists(o => (o.cls.thisType == cls.thisType && (o.oid.addrs.contains(Addr.Object(site)) ||
              o.oid.addrs.exists:
                case Addr.Object(abstractSite) => describesObject(interp, c, site, abstractSite)
                case _ => false)) ||
              // the class of a view of a library model is the interface that the library method declares (ConstantJDKModels)
              (ConstantAnalysis.isLibraryView(o) && interp.project.classHierarchy.isSubtypeOf(cls.thisType, o.cls.thisType))),
              s"no abstract object describes the object of class ${cls.thisType.toJava} allocated at $site")
          case ConcreteInterpreter.RefValue.Array((site, _), _, arrayType, size) =>
            IsSound(ar.arrays.exists(arr => arr.arrayType == arrayType && inGamma(size, arr.length) && (arr.aid.addrs.contains(Addr.Array(site)) ||
              arr.aid.addrs.exists:
                case Addr.Array(abstractSite) => isModeledLibraryAllocation(interp, site, abstractSite)
                case _ => false)),
              s"no abstract array describes the array ${arrayType.toJava}[$size] allocated at $site")
      case _ => IsSound.NotSound(s"$c and $a are values of different kinds")

  // whether the abstract allocation site of an object (of the same class) describes a concrete object allocated at
  // another site. The analysis allocates some objects at sites that identify what they represent:
  //   - all string literals with the same content at Site.StringLiteral (the concrete interpreter allocates a literal
  //     at the first ldc that loads it)
  //   - the class object of a type at Site.ClassObject (the concrete interpreter at the site that first needs it)
  //   - the reflective object of a class member at Site.ReflectiveMember
  //   - the cached boxes of primitive values at Site.BoxedConstant, other boxes at Site.Box(call site of valueOf)
  //   - the service providers that ServiceLoader instantiates at Site.ServiceProvider (the class is compared above)
  private def describesObject(interp: ConcreteInterpreter.Instance, c: CValue, concreteSite: Site, abstractSite: Site): Boolean =
    abstractSite match
      case Site.StringLiteral(s) => s == interp.jdkModels.hostString(c)
      case Site.ClassObject(t) => try interp.typeOfClassObject(c) == t catch case _: IllegalArgumentException => false
      case Site.ReflectiveMember(m) => reflectedMember(interp, c).contains(m)
      case Site.BoxedConstant(bt, v) => boxedValue(interp, c, bt).contains(v)
      case Site.Box(_) => true
      // the instances of a service provider class that ServiceLoader creates (with reflection, in the library)
      case Site.ServiceProvider(_) => isModeledLibraryAllocation(interp, concreteSite, Site.External)
      case _ => isModeledLibraryAllocation(interp, concreteSite, abstractSite)

  // the analysis models some library methods (e.g., reflection) and allocates their results at the call site in the
  // application, while the concrete interpreter executes the library method, which allocates the result itself
  private def isModeledLibraryAllocation(interp: ConcreteInterpreter.Instance, concreteSite: Site, abstractSite: Site): Boolean =
    def inLibrary(s: Site): Boolean = s match
      case Site.Instruction(mth, _) => interp.project.isLibraryType(mth.classFile.thisType)
      case Site.FieldInitialization(s, _) => inLibrary(s)
      case Site.ArrayElementInitialization(s, _) => inLibrary(s)
      case _ => true
    abstractSite match
      case Site.Instruction(mth, pc) =>
        inLibrary(concreteSite) && mth.body.exists(_.instructions(pc).isInstanceOf[org.opalj.br.instructions.MethodInvocationInstruction])
      // objects that the reflection model allocates once per class or member (e.g., the simple name of a class); the
      // concrete interpreter allocates them in the library or at the call site
      case Site.FieldInitialization(Site.ClassObject(_) | Site.ReflectiveMember(_), _) => true
      case Site.ArrayElementInitialization(s, _) => isModeledLibraryAllocation(interp, concreteSite, s)
      // allocated by the library (e.g., the service providers)
      case Site.External => inLibrary(concreteSite)
      case _ => false

  // the class member reflected by a concrete java.lang.reflect.Method, Constructor or Field object
  private def reflectedMember(interp: ConcreteInterpreter.Instance, c: CValue): Option[org.opalj.br.ClassMember] =
    try
      val cls = interp.jdkModels.typeOf(c).asClassType
      val clazz = interp.typeOfClassObject(interp.jdkModels.readField(c, abstractions.FieldIdent(cls, "clazz", ClassType.Class))).asClassType
      val slot = interp.jdkModels.readField(c, abstractions.FieldIdent(cls, "slot", org.opalj.br.IntegerType)).asInt32(using interp.failure)
      interp.project.classFile(clazz).flatMap: cf =>
        if cls == ClassType("java/lang/reflect/Field") then cf.fields.lift(slot) else cf.methods.lift(slot)
    catch case _: Exception => None

  // the value of a concrete box of the primitive type
  private def boxedValue(interp: ConcreteInterpreter.Instance, c: CValue, bt: org.opalj.br.BaseType): Option[Long] =
    try
      val cls = interp.jdkModels.typeOf(c).asClassType
      interp.jdkModels.readField(c, abstractions.FieldIdent(cls, "value", bt)) match
        case CValue.Int32(i) => Some(i.toLong)
        case CValue.Int64(l) => Some(l)
        case _ => None
    catch case _: Exception => None

  def showConcrete(interp: ConcreteInterpreter.Instance, c: CValue): String = c match
    case CValue.ReferenceValue(ConcreteInterpreter.RefValue.Object((site, n), cls, _)) =>
      val content = if cls.thisType == ClassType.String then
        try s" \"${String.valueOf(interp.jdkModels.hostString(c)).take(40)}\"" catch case _: Throwable => ""
      else ""
      s"${cls.thisType.toJava}$content@${showSite(site)}#$n"
    case CValue.ReferenceValue(ConcreteInterpreter.RefValue.Array((site, n), _, arrayType, size)) =>
      s"${arrayType.toJava}[$size]@${showSite(site)}#$n"
    case _ => c.toString

  def showSite(site: Site): String = site match
    case Site.Instruction(mth, pc) => s"${mth.classFile.thisType.toJava}.${mth.name}:$pc"
    case s => s.toString

  // the precision of the abstract states that the analysis recorded at the instructions of the application: the
  // number of recorded values (operands and locals), the number of them that are ⊤ (numbers, or references that may
  // be unknown objects), and a digest of all states (equal digests: equally precise results)
  // NJR_DUMP_STATES=<dir>: writes the recorded states of each benchmark to <dir>/<benchmark>.txt
  def precision(analysis: RecordingAnalysis, id: String = ""): String =
    val lines = mutable.ArrayBuffer[String]()
    var values = 0L
    var tops = 0L
    def isTop(v: AValue): Boolean = v match
      case AValue.Int32(Topped.Top) | AValue.Int64(Topped.Top) | AValue.Float32(Topped.Top) | AValue.Float64(Topped.Top) | AValue.TopValue => true
      case AValue.ReferenceValue(r) => r.unknown
      case _ => false
    for (mth, pcs) <- analysis.states.asScala; (pc, st) <- pcs do
      val vs = st.stack ++ st.locals
      values += vs.size
      tops += vs.count(isTop)
      lines += s"${mth.toJava}:$pc ${vs.map(v => if v == null then "-" else showAbstract(v)).mkString(" ")}"
    val text = lines.sorted.mkString("\n")
    for dir <- sys.env.get("NJR_DUMP_STATES") do
      File(dir).mkdirs()
      Files.writeString(File(dir, s"$id.txt").toPath, text)
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes("UTF-8"))
    s"$values values, $tops top, digest ${digest.take(6).map(b => f"$b%02x").mkString}"

  def showAbstract(a: AValue): String = a match
    case AValue.ReferenceValue(r) =>
      val parts = r.objects.toSeq.map(o => s"${o.cls.thisType.toJava}@${o.oid.addrs.map(showAddr).toSeq.sorted.mkString(",")}").sorted ++
        r.arrays.toSeq.map(arr => s"${arr.arrayType.toJava}[${arr.length}]@${arr.aid.addrs.map(showAddr).toSeq.sorted.mkString(",")}").sorted ++
        (if r.maybeNull then Seq("null") else Seq()) ++ (if r.unknown then Seq("?") else Seq())
      parts.mkString("{", ", ", "}")
    case _ => a.toString

  private def showAddr(a: Addr): String = a match
    case Addr.Object(site) => showSite(site)
    case Addr.Array(site) => showSite(site)
    case a => a.toString

  // ------------------------------------------------------------------------------------------------------------
  // the concrete interpreter, checking the states of the instructions of the application

  enum ViolationKind:
    // the analysis did not evaluate the instruction
    case Unreached
    // the operand stacks have different heights, or the analysis evaluated the instruction with different heights
    case StackHeight
    case Operand(index: Int)
    case Local(index: Int)
    // the outcome of main
    case Outcome

  // a violation of soundness. underCallback: the instruction ran while a library method was on the call stack.
  // callbacksBefore: whether library code had called application code before
  case class Violation(kind: ViolationKind, method: String, pc: Int, instruction: String, underCallback: Boolean,
                       callbacksBefore: Boolean, detail: String):
    def kindLabel: String = kind match
      case ViolationKind.Unreached => "unreached"
      case ViolationKind.StackHeight => "stack height"
      case ViolationKind.Operand(_) => "operand"
      case ViolationKind.Local(_) => "local"
      case ViolationKind.Outcome => "outcome"

  class CheckingInterpreter(proj: Project[URL], analysis: RecordingAnalysis) extends ConcreteInterpreter.Instance(proj, Map()):
    private given Soundness[CValue, AValue] = valueSoundness(using this)
    // the number of library methods on the call stack
    private var libraryFrames = 0
    // the number of calls of application methods by library methods
    var callbacks = 0
    // the number of checked executions of instructions, the checked instructions, and the ones under callbacks
    var checkedExecutions = 0L
    val checkedInstructions: mutable.Set[(Method, Int)] = mutable.Set()
    var checkedUnderCallback = 0L

    // the violations per instruction and kind (the first one, and the number of occurrences)
    val violations: mutable.LinkedHashMap[(Method, Int, ViolationKind), (Violation, Long)] = mutable.LinkedHashMap()

    override def invoke(mth: Method, args: Seq[CValue])(using site: Site)(using Fixed): CValue =
      val library = !analysis.isApplicationMethod(mth)
      if library then libraryFrames += 1
      else if libraryFrames > 0 then callbacks += 1
      try
        val result = super.invoke(mth, args)
        if library && libraryFrames == 1 then site match
          case Site.Instruction(caller, pc) if analysis.isApplicationMethod(caller) => checkLibraryResult(caller, pc, mth, result)
          case _ => ()
        result
      finally if library then libraryFrames -= 1

    // library methods that return objects of classes of the application (or arrays of them), while the analysis only
    // knows that they return an unknown value: (method of the invoke instruction, invoked method) -> number of calls
    val unknownApplicationResults: mutable.Map[(String, String), Long] = mutable.Map()

    // objects of classes of the application, whose methods the analysis does not analyze if it does not know the object
    private def isApplicationObject(v: CValue): Boolean = v match
      case CValue.ReferenceValue(ConcreteInterpreter.RefValue.Object(_, cls, _)) => !project.isLibraryType(cls.thisType)
      case _ => false

    // whether the value is an object of the application, or an array that contains one
    private def carriesApplicationObject(v: CValue): Boolean = isApplicationObject(v) || (v match
      case CValue.ReferenceValue(ConcreteInterpreter.RefValue.Array(_, elements, _, _)) =>
        elements.iterator.take(1000).exists(addr => store.read(addr) match
          case JOptionC.Some(e) => isApplicationObject(e)
          case _ => false)
      case _ => false)

    private def checkLibraryResult(caller: Method, pc: Int, mth: Method, result: CValue): Unit =
      if carriesApplicationObject(result) then
        val body = caller.body.get
        val inst = body.instructions(pc)
        val next = inst.indexOfNextInstruction(pc)(using body)
        val abstractResult = Option(analysis.states.get(caller)).flatMap(_.get(next)).flatMap(_.stack.headOption)
        val unknown = abstractResult.forall:
          case AValue.TopValue => true
          case AValue.ReferenceValue(r) => r.unknown
          case _ => false
        if unknown then
          val declared = inst match
            case i: org.opalj.br.instructions.MethodInvocationInstruction => s"${i.declaringClass.toJava}.${i.name}${i.methodDescriptor.toJVMDescriptor}"
            case i => i.toString
          val key = (declared, s"${mth.classFile.thisType.toJava}.${mth.name}${mth.descriptor.toJVMDescriptor}")
          unknownApplicationResults(key) = unknownApplicationResults.getOrElse(key, 0L) + 1

    override def eval(inst: Instruction, mth: Method, pc: Int)(using Fixed): Unit =
      if mth != null && analysis.isApplicationMethod(mth) then check(inst, mth, pc)
      super.eval(inst, mth, pc)

    private def violation(kind: ViolationKind, inst: Instruction, mth: Method, pc: Int, detail: => String): Unit =
      val key = (mth, pc, kind)
      violations.get(key) match
        case Some((v, n)) => violations(key) = (v, n + 1)
        case None =>
          val v = Violation(kind, s"${mth.classFile.thisType.toJava}.${mth.name}${mth.descriptor.toJVMDescriptor}", pc,
            inst.toString.take(80), libraryFrames > 0, callbacks > 0, detail)
          violations(key) = (v, 1)

    private def check(inst: Instruction, mth: Method, pc: Int): Unit =
      checkedExecutions += 1
      if libraryFrames > 0 then checkedUnderCallback += 1
      checkedInstructions += ((mth, pc))
      val state = Option(analysis.states.get(mth)).flatMap(_.get(pc))
      state match
        case None => violation(ViolationKind.Unreached, inst, mth, pc, "the analysis did not reach the instruction")
        case Some(a) =>
          val operands = stack.peekN(stack.frameSize) match
            case JOptionC.Some(vs) => vs
            case _ => List()
          val locals = frame.getVars
          if !a.consistent then
            violation(ViolationKind.StackHeight, inst, mth, pc, "the analysis evaluated the instruction with operand stacks of different heights")
          else if operands.size != a.stack.size then
            violation(ViolationKind.StackHeight, inst, mth, pc, s"concrete stack height ${operands.size}, abstract ${a.stack.size}")
          else
            operands.lazyZip(a.stack).zipWithIndex.foreach:
              case ((c, av), i) => if Soundness.isSound(c, av).isNotSound then
                violation(ViolationKind.Operand(i), inst, mth, pc, s"operand $i: concrete ${showConcrete(this, c)}, abstract ${showAbstract(av)}")
            locals.lazyZip(a.locals).zipWithIndex.foreach:
              case ((c, av), i) => if Soundness.isSound(c, av).isNotSound then
                violation(ViolationKind.Local(i), inst, mth, pc, s"local $i: concrete ${showConcrete(this, c)}, abstract ${showAbstract(av)}")

  enum ConcreteOutcome:
    case Returns
    case Exit(code: Int)
    case Throws(cls: ReferenceType, description: String)
    // the concrete interpreter does not support a feature (e.g., a native method)
    case Unsupported(reason: String)
    case Error(reason: String)
    case Timeout

    def label: String = this match
      case Returns => "returns"
      case Exit(c) => s"exit $c"
      case Throws(_, _) => "throws"
      case Unsupported(_) => "unsupported"
      case Error(_) => "error"
      case Timeout => "timeout"

    def detail: String = this match
      case Throws(_, d) => d
      case Unsupported(r) => r
      case Error(r) => r
      case _ => ""

  def runConcrete(proj: Project[URL], main: Method, analysis: RecordingAnalysis): (Option[CheckingInterpreter], ConcreteOutcome) =
    @volatile var interpreter: Option[CheckingInterpreter] = None
    val result = withTimeout:
      val interp = CheckingInterpreter(proj, analysis)
      interpreter = Some(interp)
      given Site = Site.External
      interp.stack.push(interp.jdkModels.newArray(ClassType.String, Seq()))
      try
        interp.invokeExternal(main)
        ConcreteOutcome.Returns
      catch
        case CFailureException(interp.AbortEval.Exit(code), _) => ConcreteOutcome.Exit(code.asInt32(using interp.failure))
        case CFailureException(interp.AbortEval.Native(m), _) =>
          ConcreteOutcome.Unsupported(s"native method ${m.classFile.thisType.toJava}.${m.name}")
        case ConcreteSturdyException(JvmExcept.ThrowObject(exc: CValue @unchecked, _, _)) =>
          val message = try Option(interp.jdkModels.hostString(interp.jdkModels.readField(exc, abstractions.FieldIdent.ThrowableDetailMessage))) catch case _: Throwable => None
          val excType = interp.jdkModels.typeOf(exc)
          val raisedAt = interp.vmExceptionCallStacks.find(_._1 == excType).flatMap(_._2.headOption).map(m => s" (raised in ${m.toJava})").getOrElse("")
          ConcreteOutcome.Throws(excType, s"${excType.toJava}${message.map(": " + _).getOrElse("")}$raisedAt".take(300))
        case e: UnsupportedOperationException => ConcreteOutcome.Unsupported(String.valueOf(e.getMessage).take(200))
        case e: InterruptedException => throw e
        case e: Throwable =>
          val where = interp.failureCallStack.headOption.map(m => s" in ${m.toJava}").getOrElse("")
          ConcreteOutcome.Error(s"$e$where".take(300))
    val outcome = result match
      case Right(Some(o)) => o
      case Right(None) => ConcreteOutcome.Timeout
      case Left(e) => ConcreteOutcome.Error(String.valueOf(e).take(300))
    (interpreter, outcome)

  // whether the abstract objects describe an exception of the class
  def containsException(cls: ReferenceType, thrown: Seq[AValue]): Boolean = thrown.exists:
    case AValue.TopValue => true
    case AValue.ReferenceValue(r) => r.unknown || r.objects.exists(_.cls.thisType == cls)
    case _ => false

  // None if the abstract outcome of main describes the concrete outcome
  def outcomeSoundness(c: ConcreteOutcome, a: AbstractOutcome): Option[String] = c match
    case ConcreteOutcome.Returns if a.returned.isEmpty =>
      Some(s"main returns normally, but the analysis determines that it never returns (failures: ${a.failures.mkString("; ").take(200)})")
    case ConcreteOutcome.Throws(cls, _) if !containsException(cls, a.thrown) =>
      Some(s"main throws ${cls.toJava}, but the analysis does not (it throws ${a.thrown.map(showAbstract).mkString(", ")})")
    case _ => None

  // ------------------------------------------------------------------------------------------------------------
  // running a benchmark

  case class Result(
    benchmark: Benchmark,
    jvm: Option[JvmResult],
    analysis: String,
    analysisDetail: String,
    analysisMillis: Option[Long],
    // the number of application instructions the analysis reached
    analyzedInstructions: Int,
    concrete: Option[ConcreteOutcome],
    concreteOutput: String,
    checkedExecutions: Long,
    checkedInstructions: Int,
    checkedUnderCallback: Long,
    callbacks: Int,
    violations: Seq[(Violation, Long)],
    // library methods that returned objects of the application which the analysis does not know (see CheckingInterpreter)
    unknownApplicationResults: Map[(String, String), Long],
    error: Option[String],
    // the number of rounds of the analysis with a global heap
    rounds: Int = 1,
    // the precision of the recorded abstract states (see precision)
    precision: String = ""
  ):
    def definite: Seq[(Violation, Long)] = violations.filterNot(_._1.underCallback)
    def underCallback: Seq[(Violation, Long)] = violations.filter(_._1.underCallback)

    // the agreement of the concrete interpreter with the JVM
    def agreement: String = (jvm, concrete) match
      case (None, _) | (_, None) => "-"
      case (Some(j), Some(c)) =>
        val jOut = j.output
        val equal = jOut == concreteOutput
        val prefix = jOut.startsWith(concreteOutput)
        val bothComplete = j.completed && (c == ConcreteOutcome.Returns || c == ConcreteOutcome.Exit(0))
        if bothComplete then if equal then "same output" else "different output"
        else if j.exitCode.isEmpty then if prefix || concreteOutput.startsWith(jOut) then "jvm timeout, consistent" else "jvm timeout, different output"
        else if prefix then "prefix of output" else "different output"

    // the outcome of the test
    def status: String =
      if error.isDefined then "error"
      else if analysis != "completed" then s"analysis $analysis"
      else if definite.nonEmpty then "unsound"
      else if checkedExecutions == 0 then "nothing checked"
      else if underCallback.nonEmpty then "sound (violations under callbacks)"
      else "sound"

  def run(b: Benchmark): Result =
    val jvm = try Some(runJvm(b)) catch case _: Throwable => None
    def failed(reason: String) = Result(b, jvm, "-", "", None, 0, None, "", 0, 0, 0, 0, Seq(), Map(), Some(reason))
    val proj = try loadProject(b) catch
      case e: Throwable => return failed(s"loading the project failed: ${String.valueOf(e).take(200)}")
    mainMethod(proj, b) match
      case None => failed(s"no main method in ${b.mainClass}")
      case Some(main) =>
        runAnalysis(proj, main) match
          case AnalysisResult.Completed(analysis, outcome, millis, rounds) =>
            val analyzed = analysis.states.values.asScala.map(_.size).sum
            val (interp, concrete) = runConcrete(proj, main, analysis)
            // the outcome of main is only checked if the concrete interpreter agrees with the JVM: an exception of the
            // concrete interpreter that the JVM does not throw (e.g., a failing static initializer of a library class
            // that uses an unsupported part of the VM) is no outcome of the program
            val deviates = concrete match
              case ConcreteOutcome.Throws(cls, _) =>
                jvm.exists(j => j.completed || j.exception.exists(_ != cls.toJava))
              case _ => false
            val outcomeViolation = if deviates then None else outcomeSoundness(concrete, outcome).map: reason =>
              Violation(ViolationKind.Outcome, main.toJava, -1, "", false, interp.exists(_.callbacks > 0), reason) -> 1L
            val violations = interp.toSeq.flatMap(_.violations.values) ++ outcomeViolation
            val outcomeDetail = (outcome.returned.map(r => s"returns ${showAbstract(r)}").toSeq ++
              outcome.thrown.map(t => s"throws ${showAbstract(t)}")).mkString(", ")
            Result(b, jvm, "completed", outcomeDetail.take(200), Some(millis), analyzed, Some(concrete),
              interp.map(_.stdout.toString).getOrElse(""),
              interp.map(_.checkedExecutions).getOrElse(0L), interp.map(_.checkedInstructions.size).getOrElse(0),
              interp.map(_.checkedUnderCallback).getOrElse(0L), interp.map(_.callbacks).getOrElse(0),
              violations, interp.map(_.unknownApplicationResults.toMap).getOrElse(Map()), None, rounds, precision(analysis, b.id))
          case r =>
            val detail = r match
              case AnalysisResult.Unsupported(reason) => reason
              case AnalysisResult.Crashed(reason) => reason
              case _ => ""
            Result(b, jvm, r.label, detail, None, 0, None, "", 0, 0, 0, 0, Seq(), Map(), None)

  // the results of all benchmarks, computed by NJR_WORKERS workers
  lazy val results: Map[String, Result] =
    val pool = java.util.concurrent.Executors.newFixedThreadPool(workers)
    try
      val progress = File(baseDir, s"progress$suffix.tsv")
      // the violations of each benchmark, written as soon as it is done
      val progressViolations = File(baseDir, s"progress-violations$suffix.tsv")
      val resume = sys.env.get("NJR_RESUME").contains("true")
      val done: Set[String] =
        if resume && progress.exists() then
          Files.readAllLines(progress.toPath).asScala.map(_.takeWhile(_ != '\t')).filter(_.nonEmpty).toSet
        else
          Files.writeString(progress.toPath, "")
          Files.writeString(progressViolations.toPath, "")
          Set()
      // the summary of each benchmark is written as soon as it is done, so that results survive a crash of the test run
      def runAndLog(b: Benchmark): Result =
        val r = run(b)
        val line = Seq(b.id, r.status, r.analysis, r.analysisMillis.map(ms => if globalHeap then s"$ms (${r.rounds} rounds)" else ms.toString).getOrElse(""),
          r.concrete.map(c => s"${c.label} ${c.detail}").getOrElse(""), r.agreement, r.checkedExecutions.toString,
          r.checkedInstructions.toString, r.definite.size.toString, r.underCallback.size.toString,
          r.definite.headOption.map((v, _) => s"${v.kindLabel} at ${v.method}:${v.pc}: ${v.detail}").getOrElse(""),
          r.unknownApplicationResults.toSeq.sortBy(-_._2).map { case ((declared, invoked), n) => s"$declared [$invoked] x$n" }.mkString("; "),
          r.precision)
          .map(_.replace('\t', ' ').replace('\n', ' ')).mkString("\t")
        val vlines = violationLines(r).map(_ + "\n").mkString
        progress.synchronized:
          Files.writeString(progressViolations.toPath, vlines, java.nio.file.StandardOpenOption.APPEND)
          Files.writeString(progress.toPath, line + "\n", java.nio.file.StandardOpenOption.APPEND)
        r
      val futures = benchmarks.filterNot(b => done(b.id)).map(b => b.id -> pool.submit(() => runAndLog(b)))
      futures.map((id, f) => id -> f.get()).toMap
    finally pool.shutdown()

  // ------------------------------------------------------------------------------------------------------------
  // reports

  private def suffix = if selection.isDefined then "-selection" else ""
  private def esc(s: String) = s.replace("|", "\\|").replace("\n", " ")

  def writeReport(results: Seq[Result]): File =
    val file = File(baseDir, s"report-soundness$suffix.md")
    val sb = StringBuilder()
    sb.append(s"# NJR-1: soundness of the constant analysis\n\n")
    sb.append(s"${results.size} benchmarks, time budget $timeoutSeconds s per run of each interpreter, $jvmTimeoutSeconds s per run of the JVM.\n\n")
    sb.append(if globalHeap then "The analysis runs in rounds with a global heap.\n\n" else "The analysis uses a flow-sensitive heap (NJR_GLOBAL_HEAP=false).\n\n")
    def table(title: String, labels: Seq[(String, Int)]): Unit =
      sb.append(s"| $title | benchmarks |\n|---|---|\n")
      labels.foreach((l, n) => sb.append(s"| $l | $n |\n"))
      sb.append("\n")
    table("test outcome", results.groupBy(_.status).view.mapValues(_.size).toSeq.sortBy(-_._2))
    table("analysis", results.groupBy(_.analysis).view.mapValues(_.size).toSeq.sortBy(-_._2))
    table("concrete interpreter", results.flatMap(_.concrete).groupBy(_.label).view.mapValues(_.size).toSeq.sortBy(-_._2))
    table("JVM", results.flatMap(_.jvm).groupBy(_.label.takeWhile(_ != ' ')).view.mapValues(_.size).toSeq.sortBy(-_._2))
    table("concrete interpreter vs. JVM", results.filter(_.concrete.isDefined).groupBy(_.agreement).view.mapValues(_.size).toSeq.sortBy(-_._2))
    val checked = results.filter(_.analysis == "completed")
    sb.append(s"Checked: ${checked.map(_.checkedExecutions).sum} executions of ${checked.map(_.checkedInstructions).sum} application instructions " +
      s"(${checked.map(_.checkedUnderCallback).sum} executions under callbacks) in ${checked.size} benchmarks.\n\n")
    val all = results.flatMap(r => r.violations.map(v => (r, v._1, v._2)))
    sb.append("| violations | instructions (definite) | instructions (under callbacks) |\n|---|---|---|\n")
    for kind <- Seq("unreached", "stack height", "operand", "local", "outcome") do
      val vs = all.filter(_._2.kindLabel == kind)
      sb.append(s"| $kind | ${vs.count(!_._2.underCallback)} | ${vs.count(_._2.underCallback)} |\n")
    sb.append("\n## Library methods that return objects of the application unknown to the analysis\n\n")
    sb.append("Calls of library methods by the application whose concrete result is an object of a class of the application (or an array that contains one), but whose abstract result is an unknown reference.\n\n")
    sb.append("| method of the invoke instruction | invoked method | unsound benchmarks | all benchmarks | calls |\n|---|---|---|---|---|\n")
    val unknownResults = results.flatMap(r => r.unknownApplicationResults.toSeq.map((k, n) => (k, r, n))).groupBy(_._1).toSeq
      .sortBy((_, rs) => (-rs.count(_._2.status == "unsound"), -rs.size))
    for ((declared, invoked), rs) <- unknownResults do
      sb.append(s"| $declared | $invoked | ${rs.count(_._2.status == "unsound")} | ${rs.size} | ${rs.map(_._3).sum} |\n")
    sb.append("\n## Analysis failures\n\n| benchmark | outcome | reason |\n|---|---|---|\n")
    for r <- results.sortBy(_.benchmark.id) if r.analysis != "completed" do
      sb.append(s"| ${r.benchmark.id} | ${r.error.map(_ => "error").getOrElse(r.analysis)} | ${esc(r.error.getOrElse(r.analysisDetail))} |\n")
    sb.append("\n## Benchmarks\n\n| benchmark | status | analysis (ms) | analyzed instructions | concrete | vs. JVM | checked executions | checked instructions | callbacks | definite violations | violations under callbacks | first definite violation |\n|---|---|---|---|---|---|---|---|---|---|---|---|\n")
    for r <- results.sortBy(_.benchmark.id) if r.analysis == "completed" do
      val first = r.definite.headOption.map((v, _) => s"${v.kindLabel} at ${v.method}:${v.pc} ${v.instruction}: ${v.detail}").getOrElse("")
      sb.append(s"| ${r.benchmark.id} | ${r.status} | ${r.analysisMillis.getOrElse("")} | ${r.analyzedInstructions} | ${r.concrete.map(c => s"${c.label} ${esc(c.detail).take(120)}").getOrElse("")} | ${r.agreement} | ${r.checkedExecutions} | ${r.checkedInstructions} | ${r.callbacks} | ${r.definite.size} | ${r.underCallback.size} | ${esc(first).take(300)} |\n")
    Files.writeString(file.toPath, sb.toString)
    file

  private def violationLines(r: Result): Seq[String] =
    for (v, n) <- r.violations.toSeq yield
      Seq(r.benchmark.id, v.kindLabel, if v.underCallback then "under-callback" else "definite",
        if v.callbacksBefore then "callbacks-before" else "no-callbacks-before",
        v.method, v.pc.toString, v.instruction, n.toString, v.detail).map(_.replace('\t', ' ').replace('\n', ' ')).mkString("\t")

  // all violations, one line per instruction and kind
  def writeViolations(results: Seq[Result]): File =
    val file = File(baseDir, s"violations$suffix.tsv")
    val lines = results.sortBy(_.benchmark.id).flatMap(violationLines)
    Files.writeString(file.toPath, ("benchmark\tkind\tclass\tcallbacks\tmethod\tpc\tinstruction\toccurrences\tdetail" +: lines).mkString("", "\n", "\n"))
    file

// The suite only runs if the corpus has been prepared. A test fails if the analysis is unsound on the benchmark (a
// violation outside of callbacks) or crashes; it is canceled if the analysis times out or does not support the
// benchmark, or if the concrete interpreter checked no instruction.
class NjrSoundnessTest extends AnyFunSuite:
  import NjrTests.*

  if benchmarks.isEmpty then
    test("NJR-1 benchmarks are prepared"):
      cancel("run `sbt sturdy_jvm_bytecode/prepareNjrTests` first")

  for b <- benchmarks do
    test(b.id):
      val r = results.getOrElse(b.id, cancel("skipped: the result of an earlier run is resumed (NJR_RESUME)"))
      info(s"analysis: ${r.analysis} ${r.analysisMillis.map(ms => s"($ms ms)").getOrElse("")}, concrete: ${r.concrete.map(_.label).getOrElse("-")}, " +
        s"JVM: ${r.jvm.map(_.label).getOrElse("-")}, ${r.agreement}; checked ${r.checkedExecutions} executions of ${r.checkedInstructions} instructions")
      r.error.foreach(e => fail(e))
      r.analysis match
        case "completed" => ()
        case "error" => fail(s"analysis error: ${r.analysisDetail}")
        case "timeout" => cancel(s"analysis timeout after $timeoutSeconds s")
        case other => cancel(s"analysis $other: ${r.analysisDetail}")
      if r.definite.nonEmpty then
        fail(s"${r.definite.size} violations, e.g.:\n" + r.definite.take(5).map((v, n) =>
          s"  ${v.kindLabel} at ${v.method}:${v.pc} ${v.instruction} ($n times): ${v.detail}").mkString("\n"))
      if r.checkedExecutions == 0 then cancel(s"the concrete interpreter checked no instruction: ${r.concrete.map(c => s"${c.label} ${c.detail}").getOrElse("")}")

  if benchmarks.nonEmpty then
    test("report"):
      val rs = benchmarks.flatMap(b => results.get(b.id))
      info(s"report: ${writeReport(rs)}")
      info(s"violations: ${writeViolations(rs)}")
