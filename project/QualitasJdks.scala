import sbt._

import java.nio.charset.StandardCharsets
import scala.sys.process._

// Preparation of the JDKs that the Qualitas projects (sturdy-jvm-bytecode/src/test/resources/qualitas, QualitasCallGraphs.md)
// are analyzed and compared with.
//
// The dynamic call graphs of the projects were recorded in the Docker image of JCG (https://github.com/svenkeidel/JCG),
// with the JDKs of that image: Temurin 8u342-b07 for the Java 8 projects and Temurin 25.0.3+9 for the Java 25 projects.
// Both were preprocessed with adjust_linenumber_to_pc (https://github.com/svenkeidel/adjust_linenumber_to_pc), which
// sets the line number of every instruction to its pc + 1. `prepare` downloads the same JDKs and preprocesses them as
// the Dockerfile of the image does:
//
//   JDK 8:  every jar in jre/lib and jre/lib/ext is adjusted.
//   JDK 25: lib/modules is adjusted (Temurin 25 has no jmods), the default CDS archives (lib/server/classes*.jsa) are
//           dumped anew for the new lib/modules, and lib/rt.jar is created from it: the class files of all modules
//           without module-info.class (CallGraphAnalysis.jdkFiles uses rt.jar if a JDK has no jmods).
//
// The JDKs are installed in <dir>/jdk8u342-b07 and <dir>/jdk-25.0.3+9, which are the defaults of JDK8_HOME and
// JDK25_HOME in QualitasCallGraphs. In the Docker image, JDK8_HOME=$JDK8 and JDK25_HOME=$JDK25 are the same JDKs.
object QualitasJdks {
  final case class Jdk(name: String, url: String)

  // the versions and URLs of the Dockerfile of JCG
  val jdk8 = Jdk("jdk8u342-b07",
    "https://github.com/adoptium/temurin8-binaries/releases/download/jdk8u342-b07/OpenJDK8U-jdk_x64_linux_hotspot_8u342b07.tar.gz")
  val jdk25 = Jdk("jdk-25.0.3+9",
    "https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.3%2B9/OpenJDK25U-jdk_x64_linux_hotspot_25.0.3_9.tar.gz")

  // adjust_linenumber_to_pc: the commit (with the fixes for the lib/modules of JDK 9 and later) and its dependencies
  // (see its pom.xml), which are resolved by sbt (configuration adjustlinenumbers in build.sbt)
  // (the repository uses SHA-256 object names)
  val adjustRevision = "9e51a25c4d9812bfa393606e80f0fd7d1b8ae72c8cd9462a47b0de21a276f0d1"
  val adjustSource = s"https://github.com/svenkeidel/adjust_linenumber_to_pc/archive/$adjustRevision.zip"
  val adjustDependencies = Seq(
    "org.ow2.asm" % "asm" % "9.10.1",
    "org.ow2.asm" % "asm-tree" % "9.10.1",
    "org.ow2.asm" % "asm-util" % "9.10.1",
    "commons-io" % "commons-io" % "2.22.0")

  // written last: if it is present with the same content, the JDKs are prepared
  private def stamp = s"${jdk8.name} ${jdk25.name} adjust_linenumber_to_pc $adjustRevision\n"

  private def run(cmd: Seq[String], log: Logger, cwd: Option[File] = None): Unit = {
    log.info(cmd.mkString(" "))
    val exit = Process(cmd, cwd).!(log)
    if (exit != 0) sys.error(s"failed with exit code $exit: ${cmd.mkString(" ")}")
  }

  private def extract(jdk: Jdk, into: File, tmp: File, log: Logger): File = {
    val archive = tmp / s"${jdk.name}.tar.gz"
    if (!archive.exists) Download(jdk.url, archive, log)
    IO.createDirectory(into)
    run(Seq("tar", "-xzf", archive.getAbsolutePath, "-C", into.getAbsolutePath), log)
    val home = into / jdk.name
    if (!(home / "bin" / "java").isFile) sys.error(s"$archive does not contain ${jdk.name}/bin/java")
    home
  }

  def prepare(dir: File, adjustClasspath: Seq[File], log: Logger): Unit = {
    val stampFile = dir / "prepared"
    if (stampFile.isFile && IO.read(stampFile) == stamp) {
      log.info(s"the JDKs in $dir are already prepared (delete $stampFile to prepare them anew)")
      return
    }
    IO.withTemporaryDirectory { tmp =>
      // a separate, unmodified JDK 25 compiles and runs adjust_linenumber_to_pc (it rewrites lib/modules with the
      // jlink classes of the JDK it runs on)
      val toolJdk = extract(jdk25, tmp / "tool-jdk", tmp, log)
      val toolJava = (toolJdk / "bin" / "java").getAbsolutePath

      val sourceZip = tmp / "adjust_linenumber_to_pc.zip"
      Download(adjustSource, sourceZip, log)
      IO.unzip(sourceZip, tmp / "adjust-src")
      val sources = ((tmp / "adjust-src") ** "*.java").get.filter(_.getPath.contains("/src/main/java/"))
      if (sources.isEmpty) sys.error(s"$adjustSource contains no sources")
      val classes = tmp / "adjust-classes"
      val cp = adjustClasspath.map(_.getAbsolutePath).mkString(java.io.File.pathSeparator)
      run(Seq((toolJdk / "bin" / "javac").getAbsolutePath, "-nowarn", "-cp", cp, "-d", classes.getAbsolutePath) ++
        sources.map(_.getAbsolutePath), log)
      val tool = Seq(toolJava, "-cp", classes.getAbsolutePath + java.io.File.pathSeparator + cp)
      val main = "adjustlinenumberstopc.Main"

      IO.delete(dir)
      IO.createDirectory(dir)

      // JDK 8: the jars in jre/lib and jre/lib/ext
      val home8 = extract(jdk8, dir, tmp, log)
      val jars8 = ((home8 / "jre" / "lib") * "*.jar").get ++ ((home8 / "jre" / "lib" / "ext") * "*.jar").get
      for (jar <- jars8.sortBy(_.getPath)) run(tool ++ Seq(main, jar.getAbsolutePath), log)

      // JDK 25: lib/modules, the CDS archives, and lib/rt.jar
      val home25 = extract(jdk25, dir, tmp, log)
      val lib = home25 / "lib"
      run(tool.take(1) ++ Seq("--add-opens", "jdk.jlink/jdk.tools.jlink.internal=ALL-UNNAMED",
        "--add-opens", "jdk.jlink/jdk.tools.jlink.plugin=ALL-UNNAMED") ++ tool.drop(1) ++
        Seq(main, (lib / "modules").getAbsolutePath), log)
      val java25 = (home25 / "bin" / "java").getAbsolutePath
      for (jsa <- ((lib / "server") * "classes*.jsa").get.sortBy(_.getName)) {
        val opts = jsa.getName match {
          case "classes.jsa" => Seq()
          case "classes_nocoops.jsa" => Seq("-XX:-UseCompressedOops")
          case "classes_coh.jsa" => Seq("-XX:+UseCompactObjectHeaders")
          case "classes_nocoops_coh.jsa" => Seq("-XX:+UseCompactObjectHeaders", "-XX:-UseCompressedOops")
          case other => sys.error(s"unknown CDS archive $jsa")
        }
        val exit = Process(Seq(java25) ++ opts :+ "-Xshare:dump").!(ProcessLogger(_ => (), log.warn(_)))
        if (exit != 0) sys.error(s"dumping $jsa failed")
      }
      val extracted = tmp / "modules-extracted"
      val merged = tmp / "jar-extracted"
      run(Seq((home25 / "bin" / "jimage").getAbsolutePath, "extract", "--dir", extracted.getAbsolutePath,
        (lib / "modules").getAbsolutePath), log)
      // as `cp -rf modules-extracted/*/* jar-extracted/`: the modules in alphabetical order, later ones overwrite
      for (module <- IO.listFiles(extracted).filter(_.isDirectory).sortBy(_.getName)) {
        IO.copyDirectory(module, merged, CopyOptions().withOverwrite(true))
      }
      (merged ** "module-info.class").get.foreach(IO.delete)
      run(Seq((home25 / "bin" / "jar").getAbsolutePath, "cf", (lib / "rt.jar").getAbsolutePath,
        "-C", merged.getAbsolutePath, "."), log)
    }
    IO.write(stampFile, stamp, StandardCharsets.UTF_8)
    log.info(s"prepared ${dir / jdk8.name} and ${dir / jdk25.name}")
  }
}
