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
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.concrete.ConcreteInterpreter
import sturdy.language.bytecode.generic.JvmExcept

import java.io.{ByteArrayInputStream, DataInputStream, File}
import java.net.{URI, URL}
import java.nio.file.{FileSystems, Files, Paths, StandardOpenOption}
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*

// OpenJDK regression tests (see project/OpenJdkTests.scala), in two sets:
//   OpenJdkTests    the tests of OpenJDK 21 for the JDK that runs the tests (`sbt sturdy_jvm_bytecode/prepareOpenJdkTests`)
//   OpenJdk25Tests  the tests of OpenJDK 25 for the JDK 25 of the Qualitas projects (Temurin 25.0.3+9, the JDK of the
//                   Docker image of JCG, see QualitasCallGraphs.jdkHome; `sbt sturdy_jvm_bytecode/prepareOpenJdk25Tests`)
//
// A test passes if its main method returns normally (jtreg semantics), or throws for tests marked with @run main/fail.
// Every test is first run on the JVM of the JDK of its set. Tests that do not pass there (e.g., because they depend on
// jtreg's system properties or on VM options) are canceled. The interpreters execute the class files of the module
// java.base of that JDK.
case class OpenJdkTestRun(id: String, classesDir: File, mainClass: String, args: Seq[String], vmOptions: Seq[String], expectFailure: Boolean)

enum OpenJdkOutcome:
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

object OpenJdkTests extends OpenJdkTestSet(File("./sturdy-jvm-bytecode/openjdk-tests"), None, "prepareOpenJdkTests")

// JDK 25 is the JDK of the Qualitas projects; its line numbers are set to pc + 1, which does not matter for the tests
object OpenJdk25Tests extends OpenJdkTestSet(File("./sturdy-jvm-bytecode/openjdk25-tests"), Some(QualitasCallGraphs.jdkHome(25)), "prepareOpenJdk25Tests")

// jdk: the home of the JDK whose tests these are (None: the JDK that runs the tests)
class OpenJdkTestSet(val baseDir: File, jdk: => Option[File], val prepareTask: String):
  val manifest: File = File(baseDir, "tests.tsv")
  // the time budget per test run, can be changed with the environment variable OPENJDK_TIMEOUT
  val timeoutSeconds: Int = sys.env.get("OPENJDK_TIMEOUT").map(_.toInt).getOrElse(30)

  type TestRun = OpenJdkTestRun
  val TestRun: OpenJdkTestRun.type = OpenJdkTestRun
  type Outcome = OpenJdkOutcome
  val Outcome: OpenJdkOutcome.type = OpenJdkOutcome

  // the JDK is only located if the tests have been prepared (QualitasCallGraphs.jdkHome fails if it does not exist)
  lazy val jdkHome: Option[File] = jdk.map(_.getAbsoluteFile)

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

  // the JDK is read once and shared by the projects of all tests: java.base of the JDK that runs the tests
  // (jmods/java.base.jmod), or of the JDK of the set, which may have no jmods (as Temurin 25): its lib/modules
  lazy val jdkClassFiles: Seq[(ClassFile, URL)] = jdkHome match
    case None => JavaClassFileReader().ClassFiles(bytecode.JavaBase).toSeq
    case Some(home) => moduleClassFiles(home, "java.base")

  // the class files of a module of a JDK, read from its lib/modules with the jrt file system of that JDK
  private def moduleClassFiles(home: File, module: String): Seq[(ClassFile, URL)] =
    val fs = FileSystems.newFileSystem(URI.create("jrt:/"), java.util.Map.of("java.home", home.getAbsolutePath))
    try
      val root = fs.getPath("/modules", module)
      val files = Files.walk(root).iterator.asScala.filter(_.toString.endsWith(".class")).toSeq.sortBy(_.toString)
      files.flatMap: f =>
        val bytes = Files.readAllBytes(f)
        val url = URI.create(s"jrt:/$module/${root.relativize(f)}").toURL
        JavaClassFileReader().ClassFile(() => DataInputStream(ByteArrayInputStream(bytes))).map(_ -> url)
    finally fs.close()

  // the classes of the test, as the JVM loads them with the class path of the test (passesOnJvm): the class files of the
  // directory whose path is their binary name (directories of the test may contain other versions of its classes,
  // e.g., for redefinitions, which the test loads itself), except those of the classes of the JDK, which the boot
  // class loader defines (e.g., a test's own jdk/internal/vm/StackChunk.class)
  def project(run: TestRun): Project[URL] =
    val root = run.classesDir.toPath.toAbsolutePath.normalize
    val classFiles = JavaClassFileReader().ClassFiles(run.classesDir)
    def relativePath(url: URL): String = root.relativize(Paths.get(url.toURI).toAbsolutePath.normalize).toString.replace(java.io.File.separatorChar, '/')
    // the files on the class path: those whose path is the binary name of a class that they define (OPAL also
    // synthesizes classes for lambdas, whose URL is the file of the class that defines the lambda)
    val filesOnClassPath = classFiles.iterator.collect { case (cf, url) if relativePath(url) == cf.thisType.fqn + ".class" => url.toString }.toSet
    val onClassPath = classFiles.filter((cf, url) => filesOnClassPath.contains(url.toString) && !jdkTypes.contains(cf.thisType))
    // the JVM ignores the flag ACC_MODULE of classes that are not module declarations (classFileParserBug/
    // AccModuleTest, whose class file version precedes modules), for which OPAL expects a Module attribute
    .map: (cf, url) =>
      if cf.isModuleDeclaration && cf.module.isEmpty then (cf.copy(accessFlags = cf.accessFlags & ~0x8000), url) else (cf, url)
    Project(onClassPath, jdkClassFiles, true, Iterable.empty, (_, ex) => throw ex)

  private lazy val jdkTypes: Set[ClassType] = jdkClassFiles.iterator.map(_._1.thisType).toSet

  // the main method of the main class, which may be inherited from a superclass (as the launcher finds it)
  def mainMethod(project: Project[URL], run: TestRun): Option[Method] =
    val descriptor = MethodDescriptor("([Ljava/lang/String;)V")
    Iterator.iterate(Option(ClassType(run.mainClass.replace('.', '/'))))(_.flatMap(project.classFile).flatMap(_.superclassType))
      .takeWhile(_.isDefined).flatten.flatMap(project.classFile).flatMap(_.findMethod("main", descriptor)).nextOption()

  // the system properties of the JDK of the set (java.*), which the interpreter otherwise copies from the JVM that
  // runs it (ConcreteJDKModels.hostPropertyNames)
  lazy val jdkProperties: Seq[(String, String)] = jdkHome match
    case None => Seq()
    case Some(home) =>
      val process = ProcessBuilder(File(home, "bin/java").getPath, "-XshowSettings:properties", "-version").redirectErrorStream(true).start()
      val lines = String(process.getInputStream.readAllBytes()).linesIterator.toSeq
      process.waitFor()
      val names = Set("java.version", "java.version.date", "java.vendor", "java.vendor.url", "java.home", "java.class.version",
        "java.specification.name", "java.specification.vendor", "java.specification.version",
        "java.vm.name", "java.vm.vendor", "java.vm.version", "java.vm.info",
        "java.vm.specification.name", "java.vm.specification.vendor", "java.vm.specification.version",
        "java.runtime.name", "java.runtime.version")
      val props = lines.map(_.trim.split(" = ", 2)).collect { case Array(k, v) if names.contains(k) => k -> v }
      if !props.exists(_._1 == "java.version") then sys.error(s"no system properties of $home")
      props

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
    val home = jdkHome.map(_.getPath).getOrElse(System.getProperty("java.home"))
    val javaBin = Paths.get(home, "bin", "java").toString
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
    runConcreteIn(run, proj, ConcreteInterpreter.Instance(proj, Map()))

  // runs the test in an instance of the concrete interpreter (e.g., a CheckingInterpreter) for the project of the test
  def runConcreteIn(run: TestRun, proj: Project[URL], interp: ConcreteInterpreter.Instance): Outcome =
    mainMethod(proj, run) match
      case None => Outcome.Unsupported(s"no main method in ${run.mainClass}")
      case Some(main) =>
        // the system properties of jtreg and of the -D options of the test, as on the JVM (passesOnJvm)
        // the VM ignores -D options for the properties that it reserves (Arguments::is_internal_module_property,
        // the unwriteable properties of the VM)
        // the properties of the JDK of the set replace those of the JVM that runs the interpreter
        interp.extraSystemProperties ++= jdkProperties
        jdkHome.foreach(home => interp.readOnlyHostDirectories += home.toPath)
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
            // OPENJDK_DEBUG=1 prints the whole call stack of the interpreter at the failure
            if sys.env.contains("OPENJDK_DEBUG") then
              System.err.println(s"${run.id}: $e\n" + interp.failureCallStack.map(m => s"  at ${m.toJava}").mkString("\n"))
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
          AbstractInterpreter.analyze(proj): interp =>
            interp.stack.push(interp.mainArguments(run.args))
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
    // reasons can contain unpaired surrogates (the messages of tests of strings), which String.getBytes replaces
    Files.write(file.toPath, sb.toString.getBytes(java.nio.charset.StandardCharsets.UTF_8))
    file

// The suites only run if the tests have been prepared. A test fails if the interpreter fails or crashes on it;
// unsupported features, timeouts and tests that do not pass on the JVM cancel the test.
abstract class OpenJdkTestSuite(name: String, val set: OpenJdkTestSet = OpenJdkTests) extends AnyFunSuite:
  import set.*

  private val results = scala.collection.mutable.ArrayBuffer[(TestRun, Outcome)]()

  // additional reports that a suite produces (name -> results)
  protected val extraResults: scala.collection.mutable.Map[String, scala.collection.mutable.ArrayBuffer[(TestRun, Outcome)]] =
    scala.collection.mutable.Map()

  def runTest(run: TestRun): Outcome

  if runs.isEmpty then
    test("OpenJDK tests are prepared"):
      cancel(s"run `sbt sturdy_jvm_bytecode/$prepareTask` first")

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
      if analysisMillis.nonEmpty then info(s"timings: ${writeTimings(name, results.toSeq)}")
      for (extra, rs) <- extraResults do info(s"report: ${writeReport(extra, rs.toSeq)}")

class OpenJdkConcreteTest(set: OpenJdkTestSet) extends OpenJdkTestSuite("concrete", set):
  def this() = this(OpenJdkTests)
  override def runTest(run: OpenJdkTestRun): OpenJdkOutcome = set.runConcrete(run)

// also reports the results of the concrete interpreter, which it needs for the soundness check
class OpenJdkAbstractTest(set: OpenJdkTestSet) extends OpenJdkTestSuite("constant-analysis", set):
  def this() = this(OpenJdkTests)
  private val concreteResults = scala.collection.mutable.ArrayBuffer[(OpenJdkTestRun, OpenJdkOutcome)]()
  extraResults += "concrete" -> concreteResults

  override def runTest(run: OpenJdkTestRun): OpenJdkOutcome =
    val concrete = set.runConcrete(run)
    concreteResults += run -> concrete
    set.runAbstract(run, concrete == OpenJdkOutcome.Pass)

// the tests of OpenJDK 25 on the JDK 25 of the Qualitas projects
class OpenJdk25ConcreteTest extends OpenJdkConcreteTest(OpenJdk25Tests)
class OpenJdk25AbstractTest extends OpenJdkAbstractTest(OpenJdk25Tests)
