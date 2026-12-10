import sbt._

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import scala.sys.process._

// Preparation of the OpenJDK regression tests (jtreg tests) for the JVM bytecode interpreters.
//
// The tests are part of the OpenJDK sources (GPLv2) and are therefore not checked into the repository.
// `prepare` downloads the OpenJDK sources, extracts the selected test directories and compiles every test that
// can run without jtreg itself: tests whose actions are `@run main` (possibly with `@compile`, `@build`, `@library`,
// `@modules`). Tests with `@requires`, `@run driver/shell/testng/junit`, native code or expected compilation errors
// are skipped. The result is a manifest with one line per run of a test:
//
//   id <TAB> classes directory <TAB> main class <TAB> arguments <TAB> VM options <TAB> expect failure
//
// The actions of a test are executed in order, as by jtreg: `@compile` compiles the given files (.java with javac,
// .jasm/.jcod with asmtools), `@build` compiles the given classes, and `@run main` compiles the main class if it
// has not been compiled by an earlier action.
//
// There are two sets of tests: those of OpenJDK 21 for the JDK that runs the tests (openjdk-tests), and those of
// OpenJDK 25 for the JDK 25 of the Qualitas projects (openjdk25-tests, see QualitasJdks), which compiles them.
object OpenJdkTests {
  // the version of the OpenJDK sources; it should match the JDK whose class library the interpreter executes
  val version = "21.0.13.1+2"
  val defaultSource = s"http://archive.ubuntu.com/ubuntu/pool/main/o/openjdk-21/openjdk-21_$version.orig.tar.xz"
  // the sources of the JDK 25 of the Qualitas projects (Temurin 25.0.3+9 is built from this tag of jdk25u)
  val version25 = "25.0.3+9"
  val defaultSource25 = s"https://github.com/openjdk/jdk25u/archive/refs/tags/jdk-$version25.tar.gz"

  // test directories relative to the root of the OpenJDK sources
  val testDirectories = Seq("test/hotspot/jtreg/runtime", "test/jdk/java/lang")
  // directories that tests may refer to with @library, but that contain no tests themselves
  val libraryDirectories = Seq("test/lib")

  final case class Tag(name: String, value: String)

  final case class Run(mainClass: String, args: Seq[String], vmOptions: Seq[String], expectFailure: Boolean)

  final case class TestCase(id: String, file: File, tags: Seq[Tag])

  // ------------------------------------------------------------------------------------------------------------
  // download and extraction

  def fetch(source: String, sourcesDir: File, log: Logger): Unit = {
    IO.withTemporaryDirectory { tmp =>
      val archive =
        if (source.startsWith("http://") || source.startsWith("https://")) {
          val downloaded = tmp / (if (source.endsWith(".gz")) "openjdk.tar.gz" else "openjdk.tar.xz")
          Download(source, downloaded, log)
          downloaded
        } else file(source)
      if (!archive.isFile) sys.error(s"$archive does not exist")
      IO.delete(sourcesDir)
      IO.createDirectory(sourcesDir)
      // tar of Linux and macOS detects the compression (xz, gzip); only the test directories are extracted
      val dirs = testDirectories ++ libraryDirectories
      val wildcards = dirs.map(d => s"*/$d")
      log.info(s"extracting ${dirs.mkString(", ")}")
      val exit = (Seq("tar", "-xf", archive.getAbsolutePath, "-C", sourcesDir.getAbsolutePath,
        "--strip-components=1", "--wildcards") ++ wildcards).!(log)
      if (exit != 0) sys.error(s"extracting $archive failed")
    }
  }

  // ------------------------------------------------------------------------------------------------------------
  // jtreg tags

  private val testComment = """(?s)/\*((?:(?!\*/).)*?@test\b(?:(?!\*/).)*)\*/""".r

  // the test descriptions of a file: each @test starts a new test
  def parseTests(file: File, root: File): Seq[TestCase] = {
    val src = IO.read(file, StandardCharsets.UTF_8)
    val rel = IO.relativize(root, file).getOrElse(file.getPath)
    val blocks = testComment.findAllMatchIn(src).map(_.group(1)).toSeq
    blocks.zipWithIndex.map { case (block, i) =>
      // remove the leading "*" of comment lines and split at tags
      val text = block.linesIterator.map(_.replaceFirst("""^\s*\*""", "")).mkString("\n")
      val tags = """@(\w+)((?:(?!(?:^|\s)@\w).)*)""".r.findAllMatchIn(text).map(m => Tag(m.group(1), m.group(2).trim.replaceAll("\\s+", " "))).toSeq
      val id = tags.find(_.name == "test").map(_.value.split(" ").head).filter(_.nonEmpty) match {
        case Some(name) if blocks.size > 1 => s"$rel#$name"
        case _ if blocks.size > 1 => s"$rel#id$i"
        case _ => rel
      }
      TestCase(id, file, tags)
    }
  }

  // the reason why a test cannot run without jtreg, or None
  def unsupportedReason(t: TestCase): Option[String] = {
    val names = t.tags.map(_.name).toSet
    val actions = t.tags.filter(tag => tag.name == "run").map(_.value.split("[ /]").head)
    if (names.contains("requires")) Some("@requires")
    else if (names.contains("ignore")) Some("@ignore")
    else if ((actions.toSet -- Set("main", "build", "compile", "clean")).nonEmpty) Some(s"@run ${(actions.toSet -- Set("main", "build", "compile", "clean")).mkString(",")}")
    else if (t.tags.exists(tag => tag.name == "run" && tag.value.matches("""main\S*/native.*"""))) Some("native code")
    else if (t.tags.exists(tag => tag.name == "compile" && tag.value.startsWith("/fail"))) Some("@compile/fail")
    else if (t.tags.exists(tag => tag.name == "run" && tag.value.contains("--enable-preview"))) Some("preview features")
    else None
  }

  // parses "main[/othervm][/fail][/timeout=n] [vm options] class [args]"
  def parseRun(value: String): Run = {
    val words = value.split(" ").toSeq.filter(_.nonEmpty)
    val modifiers = words.head.split("/").toSeq.tail
    // VM options precede the main class; options with a separate argument
    val withArg = Set("-cp", "-classpath", "--class-path", "--add-exports", "--add-opens", "--add-modules", "--add-reads", "--patch-module", "-p", "--module-path")
    var rest = words.tail
    var vmOptions = Seq[String]()
    while (rest.nonEmpty && rest.head.startsWith("-")) {
      if (withArg.contains(rest.head) && rest.size > 1) { vmOptions ++= rest.take(2); rest = rest.drop(2) }
      else { vmOptions :+= rest.head; rest = rest.tail }
    }
    Run(rest.headOption.getOrElse(""), rest.drop(1), vmOptions, modifiers.contains("fail"))
  }

  // ------------------------------------------------------------------------------------------------------------
  // compilation

  // javac of another JDK (whose tests are compiled), in a process of that JDK that compiles one request after the
  // other: a request is the number of options, the options, the number of files and the files (one per line), the
  // answer a line "<marker> OK" or "<marker> ERR <the first lines of the messages>"
  final class JavacServer(jdk: File, dir: File, log: Logger) {
    private val marker = "@@javac@@"
    private val source = dir / "JavacServer.java"
    IO.write(source,
      s"""import javax.tools.*; import java.io.*; import java.nio.charset.StandardCharsets; import java.util.*;
         |public class JavacServer {
         |  public static void main(String[] args) throws Exception {
         |    JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
         |    BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
         |    PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, "UTF-8");
         |    String line;
         |    while ((line = in.readLine()) != null) {
         |      List<String> options = new ArrayList<>();
         |      for (int i = Integer.parseInt(line); i > 0; i--) options.add(in.readLine());
         |      List<File> files = new ArrayList<>();
         |      for (int i = Integer.parseInt(in.readLine()); i > 0; i--) files.add(new File(in.readLine()));
         |      StringWriter messages = new StringWriter();
         |      boolean ok;
         |      try (StandardJavaFileManager fm = javac.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
         |        ok = javac.getTask(messages, fm, null, options, null, fm.getJavaFileObjectsFromFiles(files)).call();
         |      } catch (Throwable e) { ok = false; messages.write(e.toString()); }
         |      String first = String.join(" | ", messages.toString().lines().limit(3).toList());
         |      out.println("$marker " + (ok ? "OK" : "ERR " + first));
         |    }
         |  }
         |}
         |""".stripMargin, StandardCharsets.UTF_8)
    private val process = new java.lang.ProcessBuilder((jdk / "bin" / "java").getPath, "-Xss16m", source.getPath)
      .redirectError(java.lang.ProcessBuilder.Redirect.DISCARD).start()
    private val toServer = new java.io.PrintStream(process.getOutputStream, false, "UTF-8")
    private val fromServer = new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream, StandardCharsets.UTF_8))

    def compile(options: Seq[String], files: Seq[File]): Either[String, Unit] = synchronized {
      toServer.println(options.size); options.foreach(toServer.println)
      toServer.println(files.size); files.foreach(f => toServer.println(f.getAbsolutePath))
      toServer.flush()
      // lines that the compiled code prints (e.g., annotation processors) are skipped
      var line = fromServer.readLine()
      while (line != null && !line.startsWith(marker)) line = fromServer.readLine()
      if (line == null) sys.error(s"javac of $jdk terminated")
      val answer = line.drop(marker.length + 1)
      if (answer == "OK") Right(()) else Left(answer.stripPrefix("ERR "))
    }

    def close(): Unit = { toServer.close(); process.waitFor() }
  }

  // compiles with the javac of the JVM that runs sbt, or with a JavacServer of another JDK
  final class Compiler(sourcesDir: File, asmtools: File, log: Logger, javacServer: Option[JavacServer] = None) {
    private lazy val javac = javax.tools.ToolProvider.getSystemJavaCompiler

    // the root directory of the test suite a file belongs to (for absolute @library paths)
    private def suiteRoot(file: File): File =
      if (file.getPath.contains("/test/hotspot/jtreg/")) sourcesDir / "test/hotspot/jtreg" else sourcesDir / "test/jdk"

    private def libraries(t: TestCase): Seq[File] =
      t.tags.filter(_.name == "library").flatMap(_.value.split(" ")).filter(_.nonEmpty).map { lib =>
        if (lib == "/test/lib") sourcesDir / "test/lib"
        else if (lib.startsWith("/")) suiteRoot(t.file) / lib.drop(1)
        else new File(t.file.getParentFile, lib)
      }

    private def moduleOptions(t: TestCase): Seq[String] =
      t.tags.filter(_.name == "modules").flatMap(_.value.split(" ")).filter(_.contains("/")).flatMap { entry =>
        val Array(module, pkgs) = entry.split("/", 2)
        val pkg = pkgs.split(":").head
        Seq("--add-exports", s"$module/$pkg=ALL-UNNAMED")
      }

    private def runJavac(options: Seq[String], files: Seq[File]): Either[String, Unit] =
      javacServer.map(_.compile(options, files)).getOrElse(runJavacInProcess(options, files))

    private def runJavacInProcess(options: Seq[String], files: Seq[File]): Either[String, Unit] = {
      val out = new java.io.StringWriter()
      val fm = javac.getStandardFileManager(null, null, StandardCharsets.UTF_8)
      try {
        val units = fm.getJavaFileObjects(files: _*)
        import scala.collection.JavaConverters._
        val ok = javac.getTask(out, fm, null, options.asJava, null, units).call()
        if (ok) Right(()) else Left(out.toString.linesIterator.take(3).mkString(" | "))
      } finally fm.close()
    }

    private def assemble(tool: String, file: File, out: File): Either[String, Unit] = {
      val output = new StringBuilder
      val logger = ProcessLogger(line => output.append(line).append('\n'), line => output.append(line).append('\n'))
      val java = new File(System.getProperty("java.home"), "bin/java").getPath
      val exit = Seq(java, "-cp", asmtools.getPath, "org.openjdk.asmtools.Main", tool, "-d", out.getPath, file.getPath).!(logger)
      if (exit == 0) Right(()) else Left(s"$tool: ${output.toString.linesIterator.take(2).mkString(" | ")}")
    }

    // compiles a test into out and returns its runs, or the reason why it cannot be compiled
    def compile(t: TestCase, out: File): Either[String, Seq[Run]] = {
      IO.delete(out)
      IO.createDirectory(out)
      val dir = t.file.getParentFile
      val sourcePath = (dir +: libraries(t)).map(_.getPath).mkString(java.io.File.pathSeparator)
      def javacOptions(extra: Seq[String]) =
        Seq("-d", out.getPath, "-cp", out.getPath, "-sourcepath", sourcePath, "-nowarn", "-XDignore.symbol.file", "-implicit:class") ++
          moduleOptions(t) ++ extra
      def compileClass(cls: String): Either[String, Unit] = {
        val classFile = out / (cls.replace('.', '/') + ".class")
        if (classFile.exists) Right(())
        else {
          val relPath = cls.replace('.', '/') + ".java"
          (dir +: libraries(t)).map(_ / relPath).find(_.exists).orElse(Some(t.file).filter(_ => cls.split('.').last == t.file.base)) match {
            case Some(src) => runJavac(javacOptions(Seq()), Seq(src))
            case None => Left(s"source of $cls not found")
          }
        }
      }
      val actions = t.tags.filter(tag => Set("compile", "build", "run").contains(tag.name))
      val implicitRun = if (actions.exists(_.name == "run")) Seq() else Seq(Tag("run", s"main ${t.file.base}"))
      val runs = Seq.newBuilder[Run]
      val results = (actions ++ implicitRun).iterator.map { action =>
        action.name match {
          case "compile" =>
            val words = action.value.split(" ").toSeq.filter(_.nonEmpty).dropWhile(_.startsWith("/"))
            val (files, options) = words.partition(w => w.endsWith(".java") || w.endsWith(".jasm") || w.endsWith(".jcod"))
            val sources = files.map(f => new File(dir, f))
            val javaFiles = sources.filter(_.getName.endsWith(".java"))
            val assembled = sources.filterNot(_.getName.endsWith(".java")).foldLeft[Either[String, Unit]](Right(())) { (acc, f) =>
              acc.flatMap(_ => assemble(if (f.getName.endsWith(".jasm")) "jasm" else "jcoder", f, out))
            }
            assembled.flatMap(_ => if (javaFiles.isEmpty) Right(()) else runJavac(javacOptions(options), javaFiles))
          case "build" =>
            action.value.split(" ").toSeq.filter(c => c.nonEmpty && !c.contains("*") && !c.contains("/"))
              // classes that cannot be built are reported when the test needs them
              .foreach(cls => compileClass(cls))
            Right(())
          case "run" =>
            val run = parseRun(action.value)
            if (action.value.startsWith("main")) {
              runs += run
              compileClass(run.mainClass)
            } else Right(())
          case _ => Right(())
        }
      }.find(_.isLeft).getOrElse(Right(()))
      results.map(_ => runs.result())
    }
  }

  // ------------------------------------------------------------------------------------------------------------
  // the sbt task

  // jdk: the JDK whose javac compiles the tests (None: the JDK that runs sbt)
  def prepare(source: String, baseDir: File, asmtools: File, log: Logger, jdk: Option[File] = None): Unit = {
    val sourcesDir = baseDir / "sources"
    val classesDir = baseDir / "classes"
    fetch(source, sourcesDir, log)
    IO.delete(classesDir)
    IO.createDirectory(baseDir)
    val javacServer = jdk.map(j => new JavacServer(j, baseDir, log))
    try prepareTests(baseDir, sourcesDir, classesDir, new Compiler(sourcesDir, asmtools, log, javacServer), log)
    finally javacServer.foreach(_.close())
  }

  private def prepareTests(baseDir: File, sourcesDir: File, classesDir: File, compiler: Compiler, log: Logger): Unit = {
    val files = testDirectories.flatMap(d => (sourcesDir / d ** "*.java").get).sorted
    val tests = files.flatMap(f => parseTests(f, sourcesDir))
    log.info(s"found ${tests.size} tests in ${files.size} files")
    val manifest = new StringBuilder
    val skipped = new StringBuilder
    var compiled = 0
    tests.zipWithIndex.foreach { case (t, i) =>
      if (i % 100 == 0) log.info(s"compiling tests ${i + 1} - ${math.min(i + 100, tests.size)}")
      unsupportedReason(t) match {
        case Some(reason) => skipped.append(s"${t.id}\t$reason\n")
        case None =>
          val out = classesDir / f"$i%04d"
          compiler.compile(t, out) match {
            case Left(error) =>
              skipped.append(s"${t.id}\tcompilation failed: ${error.replace('\t', ' ')}\n")
              IO.delete(out)
            case Right(runs) =>
              compiled += 1
              runs.zipWithIndex.foreach { case (run, r) =>
                val id = if (runs.size > 1) s"${t.id}[run ${r + 1}]" else t.id
                manifest.append(Seq(id, IO.relativize(baseDir, out).get, run.mainClass, run.args.mkString(" "), run.vmOptions.mkString(" "), run.expectFailure.toString).mkString("\t")).append('\n')
              }
          }
      }
    }
    IO.write(baseDir / "tests.tsv", manifest.toString)
    IO.write(baseDir / "skipped.tsv", skipped.toString)
    log.info(s"compiled $compiled tests (${manifest.count(_ == '\n')} runs), skipped ${skipped.count(_ == '\n')}; manifest: ${baseDir / "tests.tsv"}")
  }
}
