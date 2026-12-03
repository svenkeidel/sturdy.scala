
ThisBuild / organization := "de.uni-mainz.informatik.pl"
ThisBuild / licenses += ("MIT", url("https://opensource.org/licenses/MIT"))
ThisBuild / version := "0.1"

ThisBuild / scalaVersion := "3.3.5"

ThisBuild / Test / fork := false
ThisBuild / Test / parallelExecution := false
ThisBuild / Test / testForkedParallel := false
ThisBuild / Test / logBuffered := false

ThisBuild / assemblyMergeStrategy := {
  // Discard empty/directory entries that cause ZipFileSystem issues
  case "" => MergeStrategy.discard
  case PathList("META-INF", xs @ _*) =>
    xs match {
      case "MANIFEST.MF" :: Nil => MergeStrategy.discard
      case "services" :: _      => MergeStrategy.concat
      case _                    => MergeStrategy.discard
    }
  case "module-info.class"    => MergeStrategy.discard
  case PathList("META-INF", "versions", xs @ _*) => MergeStrategy.first
  case PathList("shapeless", xs @ _*) if xs.exists(_.contains("?")) =>
    MergeStrategy.discard
  case PathList("shapeless", xs @ _*) if xs.exists(x =>
    x.contains("\u003f") || x.matches(".*\\$qmark.*")) => MergeStrategy.discard
  case x => MergeStrategy.last
}

lazy val root = (project in file("."))
  .settings(name := "sturdy")
  .aggregate(
    sturdy_core,
    sturdy_apron,
    sturdy_apron_bench,
    sturdy_tip,
    sturdy_wasm,
    sturdy_tutorial,
    sturdy_jvm_bytecode
  )
  .settings(skip / publish := true)

lazy val sturdy_core = (project in file("sturdy-core"))
  .settings(
    name := "sturdy_core",
    libraryDependencies ++= Seq(
      "org.apache.commons" % "commons-math3" % "3.6.1",
      "org.eclipse.collections" % "eclipse-collections" % "11.0.0",
      // test
      "org.scalatest" %% "scalatest" % "3.2.9" % "test",
      "org.scalatestplus" %% "scalacheck-1-17" % "3.2.17.0" % "test"
    ),
    assembly / assemblyJarName := "sturdy-core.jar"
  )

val copyApronBinaries = taskKey[Unit]("Copies the platform-dependent Apron binaries to the project root, so that sbt loads them automatically")
val buildFenv = taskKey[Option[File]]("Compiles the JNI library fenv, unless the Nix build or the prebuilt binaries of this platform provide it")

// The operating system and architecture as used in the directory names of sturdy-apron/lib_extra, and the file
// extension of native libraries
def nativePlatform: (String, String, String) = {
  val (os, ext) = System.getProperty("os.name").toLowerCase match {
    case s if s.contains("darwin") || s.contains("mac") => ("darwin", "dylib")
    case s if s.contains("win") => ("win", "dll")
    case s if s.contains("nix") || s.contains("linux") => ("unix", "so")
  }
  (os, System.getProperty("os.arch"), ext)
}

// Prebuilt Apron binaries of this platform
def apronNativeDir(buildRoot: File): File = {
  val (os, arch, _) = nativePlatform
  buildRoot / "sturdy-apron" / "lib_extra" / s"$os-$arch"
}

// Numerical analysis libraries built with Nix (see sturdy-apron/Readme.md)
def nixNativeDir(buildRoot: File): File = buildRoot / "sturdy-apron" / "result" / "lib"

// Output directory of buildFenv
def fenvNativeDir(buildRoot: File): File = buildRoot / "sturdy-apron" / "target" / "native"

// Directories that contain the native libraries needed by sturdy-apron, in the order they are searched
def nativeLibraryDirs(buildRoot: File): Seq[File] =
  Seq(nixNativeDir(buildRoot), apronNativeDir(buildRoot), fenvNativeDir(buildRoot))

// JVM options and environment variables that let a JVM started by sbt find the native libraries: the native library
// path of the JVM and the search path of the dynamic linker (needed for the dependencies of libjapron, e.g. libapron)
// can only be set when a process starts.
def nativeLibraryJavaOptions(buildRoot: File): Seq[String] =
  Seq(s"-Djava.library.path=${nativeLibraryDirs(buildRoot).map(_.getAbsolutePath).mkString(java.io.File.pathSeparator)}")

def nativeLibraryEnvVars(buildRoot: File): Map[String, String] = {
  val dirs = nativeLibraryDirs(buildRoot).map(_.getAbsolutePath)
  def prepend(v: String) = (dirs ++ sys.env.get(v).filter(_.nonEmpty)).mkString(java.io.File.pathSeparator)
  Map("LD_LIBRARY_PATH" -> prepend("LD_LIBRARY_PATH"), "DYLD_LIBRARY_PATH" -> prepend("DYLD_LIBRARY_PATH"))
}

// Tests of projects that use Apron run in a forked JVM, which can be given the native library paths.
lazy val apronTestSettings = Seq(
  Test / fork := true,
  Test / javaOptions ++= {
    val root = (ThisBuild / baseDirectory).value
    val jvmopts = root / ".jvmopts"
    val opts = if (jvmopts.exists) IO.readLines(jvmopts).map(_.trim).filter(_.nonEmpty) else Seq()
    opts ++ nativeLibraryJavaOptions(root)
  },
  Test / envVars ++= nativeLibraryEnvVars((ThisBuild / baseDirectory).value),
  // keep the build root as working directory, as for non-forked tests
  Test / forkOptions := (Test / forkOptions).value.withWorkingDirectory((ThisBuild / baseDirectory).value)
)

lazy val sturdy_apron: Project = (project in file("sturdy-apron"))
  .dependsOn(sturdy_core % "compile->compile; test->test")
  .settings(apronTestSettings)
  .settings(
    name := "sturdy_apron",
    libraryDependencies ++= Seq(
      // test
      "org.scalatest" %% "scalatest" % "3.2.9" % "test"
    ),
    buildFenv := {
      val log = streams.value.log
      val root = (ThisBuild / baseDirectory).value
      val (os, _, ext) = nativePlatform
      val prebuiltFenv = Seq(nixNativeDir(root), apronNativeDir(root)).map(_ / s"libfenv.$ext").find(_.exists)
      if (prebuiltFenv.isDefined) {
        prebuiltFenv
      } else {
        val source = (Compile / sourceDirectory).value / "jni" / "fenv_FEnv.c"
        val target = fenvNativeDir(root) / s"libfenv.$ext"
        if (target.exists && target.lastModified >= source.lastModified) {
          Some(target)
        } else {
          IO.createDirectory(target.getParentFile)
          val javaInclude = file(System.getProperty("java.home")) / "include"
          val platformInclude = javaInclude / (if (os == "darwin") "darwin" else if (os == "win") "win32" else "linux")
          val cc = sys.env.getOrElse("CC", "cc")
          val cmd = Seq(cc, "-shared", "-fPIC", "-O2",
            s"-I${javaInclude.getAbsolutePath}", s"-I${platformInclude.getAbsolutePath}",
            "-o", target.getAbsolutePath, source.getAbsolutePath, "-lm")
          log.info(s"Compiling ${source.getName} to $target")
          val exitCode = scala.util.Try(scala.sys.process.Process(cmd).!(log)).getOrElse(-1)
          if (exitCode == 0) {
            Some(target)
          } else {
            log.warn(s"Could not compile $source with '${cmd.mkString(" ")}'. Code that uses fenv.FEnv will fail. " +
              "Install a C compiler (or set CC) or build the numerical analysis libraries with Nix (see sturdy-apron/Readme.md).")
            None
          }
        }
      }
    },
    copyApronBinaries := {
      println("Copies Apron binaries")
      val root = (ThisBuild / baseDirectory).value
      val (_, _, ext) = nativePlatform
      val nativeDir = apronNativeDir(root)
      val sourceDirs = Seq(nixNativeDir(root), nativeDir).filter(_.exists)
      if (sourceDirs.isEmpty) {
        println(s"No Apron binaries for ${System.getProperty("os.name")} on ${System.getProperty("os.arch")} available in ${baseDirectory.value / "lib_extra"}.")
        println(s"Please create $nativeDir and add Apron binaries there, or build them with Nix (see sturdy-apron/Readme.md).")
        throw new FeedbackProvidedException {}
      }
      val files = sourceDirs.flatMap(_.listFiles().filter(_.name.endsWith(ext))) ++ buildFenv.value
      for (source <- files.groupBy(_.name).values.map(_.head)) {
        val target = baseDirectory.value.toPath.getParent / source.name
        println(s"Copies $source to $target")
        java.nio.file.Files.copy(source.toPath, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
      }
    },
    Compile / compile  := ((Compile / compile) dependsOn copyApronBinaries).value,
    assembly / assemblyJarName := "sturdy-apron.jar"
  )

lazy val sturdy_apron_bench: Project = (project in file("sturdy-apron-bench"))
  .dependsOn(sturdy_apron % "compile->compile; test->test")
  .enablePlugins(JmhPlugin)
  .settings(
    javaOptions ++= nativeLibraryJavaOptions((ThisBuild / baseDirectory).value),
    envVars ++= nativeLibraryEnvVars((ThisBuild / baseDirectory).value),
    Jmh / sourceDirectory := (Test / sourceDirectory).value,
    Jmh / classDirectory := (Test / classDirectory).value,
    Jmh / dependencyClasspath := (Test / dependencyClasspath).value,
    // rewire tasks, so that 'bench/Jmh/run' automatically invokes 'bench/Jmh/compile' (otherwise a clean 'bench/Jmh/run' would fail)
    Jmh / compile := (Jmh / compile).dependsOn(Test / compile).value,
    Jmh / run := (Jmh / run).dependsOn(Jmh / compile).evaluated
  )

lazy val sturdy_tip = (project in file("sturdy-tip"))
  .dependsOn(sturdy_core % "compile->compile")
  .dependsOn(sturdy_apron % "compile->compile")
  .settings(apronTestSettings)
  .settings(
    name := "sturdy_tip",
    libraryDependencies ++= Seq(
      "org.typelevel" %% "cats-parse" % "1.1.0",
      "org.typelevel" %% "cats-core" % "2.13.0",
      // test
      "org.scalatest" %% "scalatest" % "3.2.9" % "test"
    ),
    assembly / assemblyJarName := "sturdy-tip.jar"
  )

lazy val sturdy_pcf = (project in file("sturdy-pcf"))
  .dependsOn(sturdy_core % "compile->compile;test->test")
  .settings(
    name := "sturdy_pcf",
    libraryDependencies ++= Seq(
      "org.typelevel" %% "cats-parse" % "1.1.0",
      "org.typelevel" %% "cats-core" % "2.13.0",
      // test
      "org.scalatest" %% "scalatest" % "3.2.9" % "test"
    ),
    assembly / assemblyJarName := "sturdy-pcf.jar"
  )

val swam = file("sturdy-wasm/swam")

lazy val sturdy_wasm = {
  // An explicit id is needed: inside this block the `project` macro would name the project after `base`.
  val base = Project("sturdy_wasm", file("sturdy-wasm"))
    .dependsOn(sturdy_core % "compile->compile;test->test")
    .dependsOn(sturdy_apron % "compile->compile")
    .settings(
      name := "sturdy_wasm",
      libraryDependencies ++= Seq(
        "org.scalatest" %% "scalatest" % "3.2.9" % "test"
      )
    )
  if (!(swam / "core").exists() || !(swam / "text").exists()) {
    println(
      """
        |[Error] SWAM submodule not found.
        |
        |Run:
        |  git submodule update --init --recursive
        |
        |or clone with:
        |  git clone --recursive <repo-url>
        |
        |""".stripMargin)
  }

    base.dependsOn(ProjectRef(swam, "swam_core") % "compile->compile;test->test")
        .dependsOn(ProjectRef(swam, "swam_text") % "compile->compile;test->test")
}.settings(apronTestSettings).settings(
    name := "sturdy_wasm",
    libraryDependencies ++= Seq(
      // test
      "org.scalatest" %% "scalatest" % "3.2.9" % "test",
      "org.json4s" %% "json4s-native" % "4.0.4" % "test",
      "com.github.tototoshi" %% "scala-csv" % "2.0.0" % "test",
      ("org.typelevel" %% "cats-parse" % "1.1.0").cross(CrossVersion.for3Use2_13) % "test",
      "org.xerial" % "sqlite-jdbc" % "3.36.0.3" % "test",
      ("io.circe" %% "circe-yaml" % "0.16.0").cross(CrossVersion.for3Use2_13) % "test"
    ),
    dependencyOverrides ++= Seq(
      "org.typelevel" %% "cats-core"   % "2.12.0",
      "org.typelevel" %% "cats-kernel" % "2.12.0",
      "org.typelevel" %% "cats-free"   % "2.12.0"
    ),
    // Include test dependencies in main assembly
    assembly / fullClasspath ++= (Test / fullClasspath).value,
    assembly / assemblyJarName := "sturdy-wasm.jar"
  )

lazy val sturdy_tutorial = (project in file("sturdy-tutorial"))
  .dependsOn(sturdy_core % "compile->compile;test->test")
  .settings(
    name := "sturdy_tutorial",
    libraryDependencies ++= Seq(
      "org.typelevel" %% "cats-parse" % "1.1.0",
      "org.typelevel" %% "cats-core" % "2.13.0",
      "org.scalatest" %% "scalatest" % "3.2.9" % "test"
    )
  )

val opalCommit = "1cdb64f98d166f8bc3c08e501aeffa2bf2ef659d"
val opal = uri(s"https://github.com/opalj/opal.git#$opalCommit")

// OpenJDK regression tests for sturdy-jvm-bytecode (see project/OpenJdkTests.scala). They are licensed under GPLv2
// and therefore not part of the repository.
//   sbt sturdy_jvm_bytecode/prepareOpenJdkTests                 download the pinned OpenJDK sources and compile the tests
//   sbt "sturdy_jvm_bytecode/prepareOpenJdkTests <file-or-url>"  use another (already downloaded) source archive
//   sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.OpenJdkConcreteTest"   run the tests
val prepareOpenJdkTests = inputKey[Unit]("Downloads and compiles the OpenJDK regression tests")
val AsmTools = config("asmtools").hide

lazy val sturdy_jvm_bytecode = (project in file("sturdy-jvm-bytecode"))
  .dependsOn(sturdy_core % "compile->compile")
  // https://github.com/opalj/opal/pull/143 introduced support for class file version 65 (java 21)
  // however, using commit e4bd7f58a9c0698285e325e3c80d339af951dc8d causes issues, so we just use the latest commit on the default branch as of writing
  // TODO this is most likely unneeded now .dependsOn(ProjectRef(opal, "BytecodeRepresentation") % "compile->compile")
  .settings(
    name := "sturdy_jvm_bytecode",
    libraryDependencies ++= Seq(
      // there has been no release that supports class file version 65 as of 7.7.25, so we depend on the commit that introduced support for it.
      "de.opal-project" % "framework_2.13" % "6.0.0",
      // testing
      "org.scalatest" %% "scalatest" % "3.2.19" % "test",
      "org.scalatestplus" %% "scalacheck-1-17" % "3.2.17.0" % "test"
    ),
    // resolve conflicts between scala-xml_2.13 and scala-xml_3 by excluding one of them
    excludeDependencies ++= Seq(
      ExclusionRule("org.scala-lang.modules", "scala-xml_2.13"),
      // OPAL depends on the Scala 2.13 version of scalacheck, which conflicts with the one of the tests
      ExclusionRule("org.scalacheck", "scalacheck_2.13")
    ),
    scalacOptions += "-deprecation",
    ivyConfigurations += AsmTools,
    libraryDependencies += "org.openjdk.asmtools" % "asmtools-core" % "7.0.b10-ea" % AsmTools,
    // the .jasm files in src/test/jasm (methods with instructions that javac does not emit) are assembled with asmtools
    // into the test class path
    Test / resourceGenerators += Def.task {
      val sources = ((Test / sourceDirectory).value / "jasm" ** "*.jasm").get.toSet
      val out = (Test / resourceManaged).value
      val asmtools = update.value.select(configurationFilter(AsmTools.name)).headOption.getOrElse(sys.error("asmtools not found"))
      val java = (file(sys.props("java.home")) / "bin" / "java").getPath
      val log = streams.value.log
      val assemble = FileFunction.cached(streams.value.cacheDirectory / "jasm", FilesInfo.lastModified, FilesInfo.exists) { (in: Set[File]) =>
        in.flatMap { source =>
          val dir = IO.createTemporaryDirectory
          val exit = scala.sys.process.Process(Seq(java, "-cp", asmtools.getPath, "org.openjdk.asmtools.Main", "jasm", "-d", dir.getPath, source.getPath)).!(log)
          if (exit != 0) sys.error(s"asmtools failed on $source")
          val classes = (dir ** "*.class").get.map(c => c -> (out / IO.relativize(dir, c).get))
          IO.copy(classes, CopyOptions().withOverwrite(true))
          IO.delete(dir)
          classes.map(_._2)
        }
      }
      assemble(sources).toSeq
    }.taskValue,
    prepareOpenJdkTests := {
      import complete.DefaultParsers._
      val source = spaceDelimited("<file-or-url>").parsed.headOption.getOrElse(OpenJdkTests.defaultSource)
      val asmtools = update.value.select(configurationFilter(AsmTools.name)).headOption.getOrElse(sys.error("asmtools not found"))
      OpenJdkTests.prepare(source, baseDirectory.value / "openjdk-tests", asmtools, streams.value.log)
    },
  )

//lazy val sturdy_wasm_benchmarks = (project in file("sturdy-wasm-benchmarks"))
//  .dependsOn(sturdy_wasm % "compile->compile")
//  .dependsOn(ProjectRef(swam, "swam_core") % "compile->compile")
//  .dependsOn(ProjectRef(swam, "swam_text") % "compile->compile")
//  .settings(
//    name := "sturdy-wasm-benchmarks"
//  )
//  .enablePlugins(JmhPlugin)
