package sturdy.language.bytecode

import org.opalj.br.analyses.Project
import org.opalj.br.analyses.Project.JavaClassFileReader
import org.opalj.br.{ClassFile, ClassType, Method, MethodDescriptor}
import org.opalj.bytecode
import org.scalatest.funsuite.AnyFunSuite
import sturdy.effect.SturdyThrowable
import sturdy.effect.except.{AbstractSturdyException, ConcreteSturdyException}
import sturdy.effect.failure.CFailureException
import sturdy.language.bytecode.abstractions.Site
import sturdy.language.bytecode.analyses.ConstantAnalysis
import sturdy.language.bytecode.concrete.ConcreteInterpreter
import sturdy.language.bytecode.generic.JvmExcept
import sturdy.values.Topped

import java.io.File
import java.net.URL
import java.nio.file.{Files, Paths, StandardOpenOption}
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*

// OpenJDK regression tests, prepared by `sbt sturdy_jvm_bytecode/prepareOpenJdkTests` (see project/OpenJdkTests.scala).
//
// A test passes if its main method returns normally (jtreg semantics), or throws for tests marked with @run main/fail.
// Every test is first run on the JVM that runs the tests. Tests that do not pass there (e.g., because they depend on
// jtreg's system properties or on VM options) are canceled.
object OpenJdkTests:
  val baseDir: File = File("./sturdy-jvm-bytecode/openjdk-tests")
  val manifest: File = File(baseDir, "tests.tsv")
  // the time budget per test run, can be changed with the environment variable OPENJDK_TIMEOUT
  val timeoutSeconds: Int = sys.env.get("OPENJDK_TIMEOUT").map(_.toInt).getOrElse(30)

  case class TestRun(id: String, classesDir: File, mainClass: String, args: Seq[String], vmOptions: Seq[String], expectFailure: Boolean)

  // the environment variable OPENJDK_TESTS can name a file that lists the ids of the tests to run (one per line,
  // a test file selects all its runs). the reports of such a selection are written to report-<name>-selection.md.
  val selection: Option[Set[String]] =
    sys.env.get("OPENJDK_TESTS").map(f => Files.readAllLines(Paths.get(f)).asScala.map(_.trim).filter(_.nonEmpty).toSet)

  private def selected(id: String): Boolean =
    selection.forall(ids => ids.contains(id) || ids.contains(id.replaceAll("\\[run [0-9]+\\]$", "")))

  lazy val runs: Seq[TestRun] =
    if !manifest.exists then Seq()
    else Files.readAllLines(manifest.toPath).asScala.toSeq.filter(_.nonEmpty).map: line =>
      val Array(id, dir, main, args, vmOptions, fail) = line.split("\t", -1)
      TestRun(id, File(baseDir, dir), main, args.split(" ").filter(_.nonEmpty).toSeq, vmOptions.split(" ").filter(_.nonEmpty).toSeq, fail.toBoolean)
    .filter(run => selected(run.id))

  // the JDK is read once and shared by the projects of all tests
  lazy val jdkClassFiles: Seq[(ClassFile, URL)] = JavaClassFileReader().ClassFiles(bytecode.JavaBase).toSeq

  def project(run: TestRun): Project[URL] =
    Project(JavaClassFileReader().ClassFiles(run.classesDir), jdkClassFiles, true, Iterable.empty, (_, ex) => throw ex)

  def mainMethod(project: Project[URL], run: TestRun): Option[Method] =
    project.classFile(ClassType(run.mainClass.replace('.', '/'))).flatMap(_.findMethod("main", MethodDescriptor("([Ljava/lang/String;)V")))

  enum Outcome:
    case Pass
    case Fail(reason: String)
    case Unsupported(reason: String)
    case Error(reason: String)
    case Timeout
    // the test does not pass on the JVM either
    case JvmFail

    def label: String = this match
      case Pass => "pass"
      case Fail(_) => "fail"
      case Unsupported(_) => "unsupported"
      case Error(_) => "error"
      case Timeout => "timeout"
      case JvmFail => "jvm-fail"

    def detail: String = this match
      case Fail(r) => r
      case Unsupported(r) => r
      case Error(r) => r
      case _ => ""

  // the outcome of a test whose main method returned normally (true) or threw (false)
  private def outcome(run: TestRun, completed: Boolean, exception: => String): Outcome =
    if completed != run.expectFailure then Outcome.Pass
    else if completed then Outcome.Fail("expected failure, but main returned normally")
    else Outcome.Fail(exception)

  // runs f in a thread with a large stack and a time limit
  def withTimeout(f: => Outcome): Outcome =
    var result: Option[Outcome] = None
    val thread = Thread(null, () => result = Some(
      try f catch
        case _: InterruptedException => Outcome.Timeout
        case e: StackOverflowError => Outcome.Error("stack overflow in the interpreter")
        case e: OutOfMemoryError => Outcome.Error("out of memory")
        // OPAL rejects the class files of tests that check the class file parser of the VM
        case e: org.opalj.br.analyses.InconsistentProjectException => Outcome.Unsupported(s"invalid class files: ${String.valueOf(e.getMessage).take(150)}")
        // exceptions outside of the interpreters (e.g., while loading the project) must not be reported as timeouts
        case e: Exception => Outcome.Error(String.valueOf(e).take(300))
    ), "openjdk-test", 1L << 30)
    thread.start()
    thread.join(timeoutSeconds * 1000L)
    if thread.isAlive then
      thread.interrupt()
      thread.join(10000)
      // the interpreter did not react to the interrupt
      if thread.isAlive then return Outcome.Timeout
    result.getOrElse(Outcome.Timeout)

  // ------------------------------------------------------------------------------------------------------------
  // reference: the JVM

  private val jvmResultsFile = File(baseDir, "jvm-results.tsv")
  private lazy val cachedJvmResults: Map[String, Boolean] =
    if !jvmResultsFile.exists then Map()
    else Files.readAllLines(jvmResultsFile.toPath).asScala.map(_.split("\t")).collect { case Array(id, ok) => id -> ok.toBoolean }.toMap

  // the system properties that jtreg defines for a test
  def jtregProperties(run: TestRun): Seq[(String, String)] =
    val testSrc = run.id.takeWhile(c => c != '#' && c != '[')
    Seq("test.src" -> File(baseDir, "sources/" + testSrc).getAbsoluteFile.getParent, "test.classes" -> run.classesDir.getAbsolutePath)

  // whether the test passes on the JVM, with the system properties that jtreg defines
  def passesOnJvm(run: TestRun): Boolean = cachedJvmResults.getOrElse(run.id, {
    val javaBin = Paths.get(System.getProperty("java.home"), "bin", "java").toString
    val props = jtregProperties(run).map((k, v) => s"-D$k=$v")
    val cmd = Seq(javaBin, "-cp", run.classesDir.getAbsolutePath) ++ props ++ run.vmOptions.filterNot(_.startsWith("-XX:")) ++ Seq(run.mainClass) ++ run.args
    // tests may write files into the working directory, which is a scratch directory as in jtreg
    val scratch = File(baseDir, "scratch")
    scratch.mkdirs()
    val process = ProcessBuilder(cmd*).directory(scratch).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
    val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
    if !finished then process.destroyForcibly()
    val ok = finished && ((process.exitValue() == 0) != run.expectFailure)
    synchronized(Files.writeString(jvmResultsFile.toPath, s"${run.id}\t$ok\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND))
    ok
  })

  // ------------------------------------------------------------------------------------------------------------
  // concrete interpreter

  def runConcrete(run: TestRun): Outcome = withTimeout:
    val proj = project(run)
    mainMethod(proj, run) match
      case None => Outcome.Unsupported(s"no main method in ${run.mainClass}")
      case Some(main) =>
        val interp = ConcreteInterpreter.Instance(proj, Map())
        // the system properties of jtreg and of the -D options of the test, as on the JVM (passesOnJvm)
        // the VM ignores -D options for the properties that it reserves (Arguments::is_internal_module_property,
        // the unwriteable properties of the VM)
        interp.extraSystemProperties ++= jtregProperties(run) ++ run.vmOptions.collect:
          case o if o.startsWith("-D") => o.drop(2).split("=", 2) match
            case Array(k, v) => k -> v
            case Array(k) => k -> ""
        .filterNot((k, _) => k.startsWith("java.vm.") || k == "jdk.boot.class.path.append" || k == "jdk.debug")
        // the test reads the files of test.src and test.classes; it writes into its working directory, which is in
        // the file system of the program (a temporary directory, as jtreg's scratch directory)
        interp.readOnlyHostDirectories ++= jtregProperties(run).map((_, dir) => Paths.get(dir))
        given Site = Site.External
        val args = interp.jdkModels.newArray(ClassType.String, run.args.map(interp.createStringObj))
        interp.stack.push(args)
        try
          interp.invokeExternal(main)
          outcome(run, completed = true, "")
        catch
          case CFailureException(interp.AbortEval.Exit(code), _) =>
            if code.asInt32(using interp.failure) == 0 then outcome(run, completed = true, "")
            else outcome(run, completed = false, s"System.exit(${code.asInt32(using interp.failure)})")
          case CFailureException(interp.AbortEval.Native(m), _) =>
            Outcome.Unsupported(s"native method ${m.classFile.thisType.toJava}.${m.name}")
          case ConcreteSturdyException(JvmExcept.ThrowObject(exc: ConcreteInterpreter.Value, _, _)) =>
            val message = try Option(interp.jdkModels.hostString(interp.jdkModels.readField(exc, abstractions.FieldIdent.ThrowableDetailMessage))) catch case _: Throwable => None
            val excType = interp.jdkModels.typeOf(exc)
            // for exceptions raised by the JVM itself, the method that raised it
            val raisedAt = interp.vmExceptionCallStacks.find(_._1 == excType).flatMap(_._2.headOption).map(m => s" (raised in ${m.toJava})").getOrElse("")
            outcome(run, completed = false, s"${excType.toJava}${message.map(": " + _).getOrElse("")}$raisedAt${causes(interp, exc)}")
          case e: UnsupportedOperationException => Outcome.Unsupported(String.valueOf(e.getMessage).take(200))
          case e: InterruptedException => throw e
          case e: Throwable =>
            val where = interp.failureCallStack.headOption.map(m => s" in ${m.toJava}").getOrElse("")
            Outcome.Error(s"$e$where".take(300))

  // the chain of causes of an exception (Throwable.cause, which is the exception itself if not set)
  private def causes(interp: ConcreteInterpreter.Instance, exc: ConcreteInterpreter.Value, depth: Int = 0): String =
    if depth >= 3 then return ""
    try
      val cause = interp.jdkModels.readField(exc, abstractions.FieldIdent.ThrowableCause)
      if interp.jdkModels.isNull(cause) || interp.jdkModels.identityHash(cause) == interp.jdkModels.identityHash(exc) then ""
      else
        val message = Option(interp.jdkModels.hostString(interp.jdkModels.readField(cause, abstractions.FieldIdent.ThrowableDetailMessage)))
        s"; caused by ${interp.jdkModels.typeOf(cause).toJava}${message.map(": " + _).getOrElse("")}${causes(interp, cause, depth + 1)}"
    catch case _: Throwable => ""

  // ------------------------------------------------------------------------------------------------------------
  // constant analysis

  // the analysis passes if it terminates without crashing. It is unsound if the main method returns normally
  // in the concrete interpreter, but the analysis determines that it always throws.
  def runAbstract(run: TestRun, concretelyCompletes: Boolean): Outcome = withTimeout:
    val proj = project(run)
    mainMethod(proj, run) match
      case None => Outcome.Unsupported(s"no main method in ${run.mainClass}")
      case Some(main) =>
        val start = System.nanoTime()
        given Site = Site.External
        try
          ConstantAnalysis.analyze(proj): interp =>
            interp.stack.push(interp.createArray(ConstantAnalysis.Value.Int32(Topped.Actual(run.args.size)), ClassType.String))
            interp.invokeExternal(main)
          Outcome.Pass
        catch
          case AbstractSturdyException =>
            if concretelyCompletes then Outcome.Fail("unsound: the analysis determines that main always throws, but it returns normally")
            else Outcome.Pass
          case e: UnsupportedOperationException => Outcome.Unsupported(String.valueOf(e.getMessage).take(200))
          case e: InterruptedException => throw e
          // failures of the analyzed program (e.g., System.exit) are results of the analysis
          case e: SturdyThrowable => Outcome.Pass
          case e: Throwable => Outcome.Error(String.valueOf(e).take(300))
        finally
          analysisMillis.put(run.id, (System.nanoTime() - start) / 1000000)

  // the running time of the constant analysis per test run (in ms, without loading the project)
  val analysisMillis: scala.collection.concurrent.TrieMap[String, Long] = scala.collection.concurrent.TrieMap()

  // ------------------------------------------------------------------------------------------------------------
  // reports

  // writes the running times of the constant analysis (test, outcome, ms) to timings-<name>.tsv
  def writeTimings(name: String, results: Seq[(TestRun, Outcome)]): File =
    val file = File(baseDir, if selection.isDefined then s"timings-$name-selection.tsv" else s"timings-$name.tsv")
    val lines = for (run, o) <- results.sortBy(_._1.id); ms <- analysisMillis.get(run.id).orElse(Option.when(o == Outcome.Timeout)(timeoutSeconds * 1000L))
      yield s"${run.id}\t${o.label}\t$ms"
    Files.writeString(file.toPath, lines.mkString("", "\n", "\n"))
    file

  def writeReport(name: String, results: Seq[(TestRun, Outcome)]): File =
    val file = File(baseDir, if selection.isDefined then s"report-$name-selection.md" else s"report-$name.md")
    val counts = results.groupBy(_._2.label).view.mapValues(_.size).toMap
    val reasons = results.filter(_._2.detail.nonEmpty)
      .groupBy((_, o) => (o.label, o.detail.replaceAll("[0-9]+", "N").take(120))).toSeq.sortBy(-_._2.size).take(40)
    val sb = StringBuilder()
    sb.append(s"# OpenJDK tests: $name\n\n")
    sb.append("| outcome | tests |\n|---|---|\n")
    for label <- Seq("pass", "fail", "unsupported", "error", "timeout", "jvm-fail") do sb.append(s"| $label | ${counts.getOrElse(label, 0)} |\n")
    sb.append("\n## Most frequent reasons\n\n| outcome | reason | tests |\n|---|---|---|\n")
    for ((label, reason), rs) <- reasons do sb.append(s"| $label | ${reason.replace("|", "\\|")} | ${rs.size} |\n")
    sb.append("\n## All tests\n\n| test | outcome | reason |\n|---|---|---|\n")
    for (run, o) <- results.sortBy(_._1.id) do sb.append(s"| ${run.id} | ${o.label} | ${o.detail.replace("|", "\\|")} |\n")
    Files.writeString(file.toPath, sb.toString)
    file

// The suites only run if the tests have been prepared. A test fails if the interpreter fails or crashes on it;
// unsupported features, timeouts and tests that do not pass on the JVM cancel the test.
abstract class OpenJdkTestSuite(name: String) extends AnyFunSuite:
  import OpenJdkTests.*

  private val results = scala.collection.mutable.ArrayBuffer[(TestRun, Outcome)]()

  // additional reports that a suite produces (name -> results)
  protected val extraResults: scala.collection.mutable.Map[String, scala.collection.mutable.ArrayBuffer[(TestRun, Outcome)]] =
    scala.collection.mutable.Map()

  def runTest(run: TestRun): Outcome

  if runs.isEmpty then
    test("OpenJDK tests are prepared"):
      cancel("run `sbt sturdy_jvm_bytecode/prepareOpenJdkTests` first")

  for run <- runs do
    test(run.id):
      val o = if passesOnJvm(run) then runTest(run) else
        extraResults.values.foreach(_ += run -> Outcome.JvmFail)
        Outcome.JvmFail
      results.synchronized(results += run -> o)
      o match
        case Outcome.Pass => ()
        case Outcome.Fail(reason) => fail(reason)
        case Outcome.Error(reason) => fail(s"interpreter error: $reason")
        case Outcome.Unsupported(reason) => cancel(reason)
        case Outcome.Timeout => cancel(s"timeout after $timeoutSeconds s")
        case Outcome.JvmFail => cancel("does not pass on the JVM")

  if runs.nonEmpty then
    test("report"):
      val file = writeReport(name, results.toSeq)
      info(s"report: $file")
      if OpenJdkTests.analysisMillis.nonEmpty then info(s"timings: ${writeTimings(name, results.toSeq)}")
      for (extra, rs) <- extraResults do info(s"report: ${writeReport(extra, rs.toSeq)}")

class OpenJdkConcreteTest extends OpenJdkTestSuite("concrete"):
  override def runTest(run: OpenJdkTests.TestRun): OpenJdkTests.Outcome = OpenJdkTests.runConcrete(run)

// also reports the results of the concrete interpreter, which it needs for the soundness check
class OpenJdkAbstractTest extends OpenJdkTestSuite("constant-analysis"):
  private val concreteResults = scala.collection.mutable.ArrayBuffer[(OpenJdkTests.TestRun, OpenJdkTests.Outcome)]()
  extraResults += "concrete" -> concreteResults

  override def runTest(run: OpenJdkTests.TestRun): OpenJdkTests.Outcome =
    val concrete = OpenJdkTests.runConcrete(run)
    concreteResults += run -> concrete
    OpenJdkTests.runAbstract(run, concrete == OpenJdkTests.Outcome.Pass)
