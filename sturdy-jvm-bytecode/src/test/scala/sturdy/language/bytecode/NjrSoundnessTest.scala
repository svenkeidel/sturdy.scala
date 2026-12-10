package sturdy.language.bytecode

import org.opalj.br.analyses.Project
import org.opalj.br.analyses.Project.JavaClassFileReader
import org.opalj.br.{ClassFile, ClassType, Method, MethodDescriptor, ReferenceType}
import org.scalatest.funsuite.AnyFunSuite
import sturdy.effect.SturdyThrowable
import sturdy.effect.except.{AbstractSturdyException, ConcreteSturdyException}
import sturdy.effect.failure.{AFallible, CFailureException, CollectedFailures}
import sturdy.language.bytecode.abstractions.{ExceptionTarget, Site}
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.concrete.ConcreteInterpreter
import sturdy.language.bytecode.generic.JvmExcept

import java.io.File
import java.net.URL
import java.nio.file.{Files, Paths}
import java.util.concurrent.TimeUnit
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

// Soundness tests of the constant analysis against the concrete interpreter on the programs of the NJR-1 corpus
// (https://zenodo.org/records/4632231), prepared by `sbt sturdy_jvm_bytecode/prepareNjrTests` (see
// project/NjrTests.scala).
//
// Each benchmark is a Java program with a main class. Its application classes (classes/) are analyzed, its third-party
// libraries (lib/) and the JDK are library code: the constant analysis does not analyze library methods (see the
// soundness assumptions in AbstractInterpreter), the concrete interpreter executes them.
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
//   NJR_DUMP_OUTPUT  directory to which the outputs of the JVM and of the concrete interpreter are written
//   NJR_RESUME    true: continues an interrupted run: the benchmarks already listed in the progress file are skipped
//                 (their results are only in the progress files, not in the reports)
object NjrTests:
  import ValuePrinting.*

  type CValue = ConcreteInterpreter.Value
  type AValue = AbstractInterpreter.Value
  val CValue = ConcreteInterpreter.Value
  val AValue = AbstractInterpreter.Value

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
  private def analyzeMain(interp: RecordingAnalysis, main: Method, args: Seq[String]): AbstractOutcome =
    given Site = Site.External
    interp.stack.push(interp.mainArguments(args))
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

  def runAnalysis(proj: Project[URL], main: Method, global: Boolean = globalHeap, unmodeled: Option[UnmodeledCalls] = None, args: Seq[String] = Seq()): AnalysisResult =
    val start = System.nanoTime()
    def millis = (System.nanoTime() - start) / 1000000
    val result = withTimeout:
      try
        if global then
          val rounds = AbstractInterpreter.inRounds(heap => RecordingAnalysis(proj, heap, globalHeap = true, unmodeled = unmodeled))(analyzeMain(_, main, args))
          AnalysisResult.Completed(rounds.instance, rounds.result, millis, rounds.rounds)
        else
          val interp = RecordingAnalysis(proj, globalHeap = false, unmodeled = unmodeled)
          AnalysisResult.Completed(interp, analyzeMain(interp, main, args), millis, 1)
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
  // the precision of the abstract states that the analysis recorded at the instructions of the application: the
  // number of recorded values (operands and locals), the number of them that are ⊤ (numbers, or references that may
  // be unknown objects), and a digest of all states (equal digests: equally precise results)
  // NJR_DUMP_STATES=<dir>: writes the recorded states of each benchmark to <dir>/<benchmark>.txt
  def precision(analysis: RecordingAnalysis, id: String = ""): String =
    val lines = mutable.ArrayBuffer[String]()
    var values = 0L
    var tops = 0L
    def isTop(v: AValue): Boolean = v match
      case AValue.Int32(_) | AValue.Int64(_) | AValue.Float32(_) | AValue.Float64(_) | AValue.TopValue => true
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

  // ------------------------------------------------------------------------------------------------------------
  // the concrete interpreter, checking the states of the instructions of the application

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

  def runConcrete(proj: Project[URL], main: Method, analysis: RecordingAnalysis, reflection: Option[NjrReflection.Recorder] = None): (Option[CheckingInterpreter], ConcreteOutcome) =
    @volatile var interpreter: Option[CheckingInterpreter] = None
    val result = withTimeout:
      val interp = CheckingInterpreter(proj, analysis)
      interp.reflection = reflection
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
    precision: String = "",
    // the reflective calls of the application (see NjrReflection)
    reflection: Seq[NjrReflection.SiteStats] = Seq(),
    // the calls of library methods without a model or summary that the analysis evaluated (also if it did not
    // complete), see UnmodeledCalls
    unmodeled: Map[(String, String), Long] = Map()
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
        val unmodeled = UnmodeledCalls()
        runAnalysis(proj, main, unmodeled = Some(unmodeled)) match
          case AnalysisResult.Completed(analysis, outcome, millis, rounds) =>
            val analyzed = analysis.states.values.asScala.map(_.size).sum
            val reflection = NjrReflection.analyze(analysis)
            val (interp, concrete) = runConcrete(proj, main, analysis, Some(NjrReflection.Recorder(analysis, reflection)))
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
            for dir <- sys.env.get("NJR_DUMP_OUTPUT") do
              File(dir).mkdirs()
              Files.writeString(File(dir, s"${b.id}.concrete.txt").toPath, interp.map(_.stdout.toString).getOrElse(""))
              jvm.foreach(j => Files.writeString(File(dir, s"${b.id}.jvm.txt").toPath, j.output))
            Result(b, jvm, "completed", outcomeDetail.take(200), Some(millis), analyzed, Some(concrete),
              interp.map(_.stdout.toString).getOrElse(""),
              interp.map(_.checkedExecutions).getOrElse(0L), interp.map(_.checkedInstructions.size).getOrElse(0),
              interp.map(_.checkedUnderCallback).getOrElse(0L), interp.map(_.callbacks).getOrElse(0),
              violations, interp.map(_.unknownApplicationResults.toMap).getOrElse(Map()), None, rounds, precision(analysis, b.id), reflection, unmodeled.toMap)
          case r =>
            val detail = r match
              case AnalysisResult.Unsupported(reason) => reason
              case AnalysisResult.Crashed(reason) => reason
              case _ => ""
            Result(b, jvm, r.label, detail, None, 0, None, "", 0, 0, 0, 0, Seq(), Map(), None, unmodeled = unmodeled.toMap)

  // the results of all benchmarks, computed by NJR_WORKERS workers
  lazy val results: Map[String, Result] =
    val pool = java.util.concurrent.Executors.newFixedThreadPool(workers)
    try
      val progress = File(baseDir, s"progress$suffix.tsv")
      // the violations of each benchmark, written as soon as it is done
      val progressViolations = File(baseDir, s"progress-violations$suffix.tsv")
      // the reflective call sites of each benchmark (see NjrReflection)
      val progressReflection = File(baseDir, s"progress-reflection$suffix.tsv")
      // the unmodeled library calls of each benchmark
      val progressUnmodeled = File(baseDir, s"progress-unmodeled$suffix.tsv")
      val resume = sys.env.get("NJR_RESUME").contains("true")
      val done: Set[String] =
        if resume && progress.exists() then
          Files.readAllLines(progress.toPath).asScala.map(_.takeWhile(_ != '\t')).filter(_.nonEmpty).toSet
        else
          Files.writeString(progress.toPath, "")
          Files.writeString(progressViolations.toPath, "")
          Files.writeString(progressReflection.toPath, "")
          Files.writeString(progressUnmodeled.toPath, "")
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
        val rlines = reflectionLines(r).map(_ + "\n").mkString
        val ulines = unmodeledLines(r).map(_ + "\n").mkString
        progress.synchronized:
          Files.writeString(progressReflection.toPath, rlines, java.nio.file.StandardOpenOption.APPEND)
          Files.writeString(progressUnmodeled.toPath, ulines, java.nio.file.StandardOpenOption.APPEND)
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
    reflectionReport(sb, results)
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

  private def unmodeledLines(r: Result): Seq[String] =
    for ((kind, m), n) <- r.unmodeled.toSeq.sortBy(_._1) yield
      Seq(r.benchmark.id, r.analysis, kind, if isJdkMethod(m) then "jdk" else "library", m, n.toString).mkString("\t")

  private lazy val jdkClassNames: Set[String] = jdkTypes.map(_.toJava)

  // whether the method (formatted as in UnmodeledCalls) is declared by a class of the JDK
  def isJdkMethod(m: String): Boolean =
    val qualified = m.takeWhile(_ != '(')
    jdkClassNames.contains(qualified.substring(0, qualified.lastIndexOf('.')))

  // the JDK methods without a model or summary that the analysis called, one line per method: the number of
  // benchmarks (all, and those whose analysis completed) and of calls
  def writeUnmodeled(results: Seq[Result]): File =
    val file = File(baseDir, s"unmodeled-jdk$suffix.tsv")
    val all = results.flatMap(r => r.unmodeled.toSeq.map { case ((kind, m), n) => (kind, m, r, n) }).filter(t => isJdkMethod(t._2))
    val lines = all.groupBy(t => (t._1, t._2)).toSeq.map { case ((kind, m), ts) =>
      (ts.size, Seq(m, kind, ts.size.toString, ts.count(_._3.analysis == "completed").toString, ts.map(_._4).sum.toString,
        ts.map(_._3.benchmark.id).sorted.take(5).mkString(",")).mkString("\t"))
    }.sortBy(t => (-t._1, t._2)).map(_._2)
    Files.writeString(file.toPath, ("method\tkind\tbenchmarks\tcompleted benchmarks\tcalls\texamples" +: lines).mkString("", "\n", "\n"))
    file

  private def reflectionLines(r: Result): Seq[String] =
    for s <- r.reflection yield
      Seq(r.benchmark.id, s.method.toJava, s.pc.toString, s.call.label, s.nameKind, s.status, s.executions.toString,
        s.described.toString, s.targets).map(_.replace('\t', ' ').replace('\n', ' ')).mkString("\t")

  // the reflective calls of the application: their static resolution per call and kind of name, and the executions whose
  // concrete target a known abstract object describes
  private def reflectionReport(sb: StringBuilder, results: Seq[Result]): Unit =
    val sites = results.filter(_.analysis == "completed").flatMap(r => r.reflection.map(r -> _))
    sb.append("\n## Reflective calls\n\n")
    sb.append(s"${sites.size} reflective call sites in the application methods of ${sites.map(_._1).distinct.size} analyzed benchmarks " +
      "(see NjrReflection). Resolved: the abstract target is a set of known objects; partial: known objects or an unknown object; " +
      "throws: the call never returns normally; executed: sites that the concrete interpreter executed; described: executions whose " +
      "concrete target is a known abstract object.\n\n")
    val statuses = Seq("resolved", "partial", "unresolved", "throws", "null", "unreached")
    sb.append(s"| call | sites | ${statuses.mkString(" | ")} | executed sites | executions | described executions |\n")
    sb.append(s"|---|---|${statuses.map(_ => "---|").mkString}---|---|---|\n")
    def row(label: String, ss: Seq[NjrReflection.SiteStats]): Unit =
      sb.append(s"| $label | ${ss.size} | ${statuses.map(st => ss.count(_.status == st)).mkString(" | ")} | " +
        s"${ss.count(_.executions > 0)} | ${ss.map(_.executions).sum} | ${ss.map(_.described).sum} |\n")
    for (label, ss) <- sites.map(_._2).groupBy(_.call.label).toSeq.sortBy(-_._2.size) do row(label, ss)
    row("all", sites.map(_._2))
    sb.append("\n| name of the lookup | sites | resolved | partial | unresolved | executions | described executions |\n|---|---|---|---|---|---|---|\n")
    for (kind, ss) <- sites.map(_._2).filter(_.call.kind == NjrReflection.Kind.Lookup).groupBy(_.nameKind).toSeq.sortBy(-_._2.size) do
      sb.append(s"| $kind | ${ss.size} | ${ss.count(_.status == "resolved")} | ${ss.count(_.status == "partial")} | " +
        s"${ss.count(_.status == "unresolved")} | ${ss.map(_.executions).sum} | ${ss.map(_.described).sum} |\n")

  // all reflective call sites, one line per site
  def writeReflection(results: Seq[Result]): File =
    val file = File(baseDir, s"reflection$suffix.tsv")
    val lines = results.sortBy(_.benchmark.id).flatMap(reflectionLines)
    Files.writeString(file.toPath, ("benchmark\tmethod\tpc\tcall\tname\tstatus\texecutions\tdescribed\ttargets" +: lines).mkString("", "\n", "\n"))
    file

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
      info(s"reflection: ${writeReflection(rs)}")
      info(s"unmodeled JDK methods: ${writeUnmodeled(rs)}")
