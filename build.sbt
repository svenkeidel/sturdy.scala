
ThisBuild / organization := "de.uni-mainz.informatik.pl"
ThisBuild / licenses += ("MIT", url("https://opensource.org/licenses/MIT"))
ThisBuild / version := "0.1"

// the same Scala version as OPAL (TASTy of newer compilers cannot be read by older ones)
ThisBuild / scalaVersion := "3.7.3"

ThisBuild / Test / fork := false
ThisBuild / Test / parallelExecution := false
ThisBuild / Test / testForkedParallel := false
ThisBuild / Test / logBuffered := false
// JCG loads Sturdy from the local maven repository (sbt sturdy_jvm_bytecode/publishM2): a new build replaces the
// published one of the same version
val publishM2Overwrite = publishM2Configuration := publishM2Configuration.value.withOverwrite(true)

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
    assembly / assemblyJarName := "sturdy-core.jar",
    publishM2Overwrite
  )

// Native Apron libraries (see project/Apron.scala). They are built with nix before sturdy_apron is compiled.
//   sbt sturdy_apron/buildApron          build the libraries with nix (a no-op if they are up to date)
//   sbt sturdy_apron/copyApronBinaries   build the libraries and copy them into the root of the build
val buildApron = taskKey[File]("Builds the native Apron libraries with nix and returns the directory containing them")
val copyApronBinaries = taskKey[Seq[File]]("Copies the platform-dependent Apron binaries to the project root, so that sbt loads them automatically")

lazy val sturdy_apron: Project = (project in file("sturdy-apron"))
  .dependsOn(sturdy_core % "compile->compile; test->test")
  .settings(
    name := "sturdy_apron",
    libraryDependencies ++= Seq(
      // test
      "org.scalatest" %% "scalatest" % "3.2.9" % "test"
    ),
    buildApron := Apron.build((ThisBuild / baseDirectory).value, baseDirectory.value, streams.value.log),
    copyApronBinaries := Apron.install(buildApron.value, (ThisBuild / baseDirectory).value, streams.value.log),
    // use the Java bindings that were built together with the native libraries, the jars in lib otherwise
    Compile / unmanagedJars := {
      val default = (Compile / unmanagedJars).value
      Apron.jars(buildApron.value) match {
        case Seq() => default
        case jars => Attributed.blankSeq(jars)
      }
    },
    Runtime / unmanagedJars := Seq.empty,
    Test / unmanagedJars := Seq.empty,
    // forked JVMs (run, benchmarks) load the libraries from the root of the build
    javaOptions += s"-Djava.library.path=${(ThisBuild / baseDirectory).value}",
    Compile / compile  := ((Compile / compile) dependsOn copyApronBinaries).value,
    assembly / assemblyJarName := "sturdy-apron.jar"
  )

lazy val sturdy_apron_bench: Project = (project in file("sturdy-apron-bench"))
  .dependsOn(sturdy_apron % "compile->compile; test->test")
  .enablePlugins(JmhPlugin)
  .settings(
    javaOptions += s"-Djava.library.path=${(ThisBuild / baseDirectory).value}",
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
  val base = (project in file("sturdy-wasm"))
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
}.settings(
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

// The latest release of OPAL. JCG (https://github.com/opalj/JCG) uses the snapshot 7.0.1-SNAPSHOT, which replaces this
// version on the class path of JCG; Sturdy is compatible with both.
val opalVersion = "7.0.0"

// OpenJDK regression tests for sturdy-jvm-bytecode (see project/OpenJdkTests.scala). They are licensed under GPLv2
// and therefore not part of the repository.
//   sbt sturdy_jvm_bytecode/prepareOpenJdkTests                 download the pinned OpenJDK sources and compile the tests
//   sbt "sturdy_jvm_bytecode/prepareOpenJdkTests <file-or-url>"  use another (already downloaded) source archive
//   sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.OpenJdkConcreteTest"   run the tests
val prepareOpenJdkTests = inputKey[Unit]("Downloads and compiles the OpenJDK regression tests")
// The same for the tests of OpenJDK 25 (jdk25u, the tag of Temurin 25.0.3+9), compiled and run with the JDK 25 of the
// Qualitas projects (prepareQualitasJdks, which it runs first), in sturdy-jvm-bytecode/openjdk25-tests.
//   sbt sturdy_jvm_bytecode/prepareOpenJdk25Tests                 download the sources of the tag and compile the tests
//   sbt "sturdy_jvm_bytecode/prepareOpenJdk25Tests <file-or-url>"  use another (already downloaded) source archive
//   sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.OpenJdk25ConcreteTest"   run the tests
val prepareOpenJdk25Tests = inputKey[Unit]("Downloads and compiles the OpenJDK 25 regression tests")

// NJR-1 corpus of Java programs for sturdy-jvm-bytecode (see project/NjrTests.scala), not part of the repository.
//   sbt sturdy_jvm_bytecode/prepareNjrTests                     download the dataset from Zenodo (2.6 GB) and extract it
//   sbt "sturdy_jvm_bytecode/prepareNjrTests <file-or-url>"      use an already downloaded njr-1_dataset.zip
//   sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.NjrSoundnessTest"   run the soundness tests
val prepareNjrTests = inputKey[Unit]("Downloads and extracts the NJR-1 corpus of Java programs")
val AsmTools = config("asmtools").hide

// The JDKs of the Qualitas projects (see project/QualitasJdks.scala and QUALITAS.md): the JDKs of the Docker image of JCG
// that recorded the dynamic call graphs (Temurin 8u342-b07 and 25.0.3+9), with their line numbers set to pc + 1 by
// adjust_linenumber_to_pc, in sturdy-jvm-bytecode/qualitas-jdks (the defaults of JDK8_HOME and JDK25_HOME).
//   sbt sturdy_jvm_bytecode/prepareQualitasJdks
val prepareQualitasJdks = taskKey[Unit]("Downloads the JDKs of the Qualitas projects and adjusts their line numbers")
val AdjustLineNumbers = config("adjustlinenumbers").hide

lazy val sturdy_jvm_bytecode = (project in file("sturdy-jvm-bytecode"))
  .dependsOn(sturdy_core % "compile->compile")
  .settings(
    name := "sturdy_jvm_bytecode",
    publishM2Overwrite,
    libraryDependencies ++= Seq(
      "de.opal-project" %% "bytecode-representation" % opalVersion,
      // testing
      "org.scalatest" %% "scalatest" % "3.2.19" % "test",
      "org.scalatestplus" %% "scalacheck-1-17" % "3.2.17.0" % "test",
      // the precision and recall of call graphs, computed by the code of JCG (src/test/scala/sturdy/language/bytecode/jcg)
      "org.playframework" %% "play-json" % "3.0.6" % "test",
      "org.ow2.asm" % "asm-tree" % "9.11.1" % "test"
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
    ivyConfigurations += AdjustLineNumbers,
    libraryDependencies ++= QualitasJdks.adjustDependencies.map(_ % AdjustLineNumbers),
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
    prepareOpenJdk25Tests := {
      import complete.DefaultParsers._
      val source = spaceDelimited("<file-or-url>").parsed.headOption.getOrElse(OpenJdkTests.defaultSource25)
      prepareQualitasJdks.value
      val asmtools = update.value.select(configurationFilter(AsmTools.name)).headOption.getOrElse(sys.error("asmtools not found"))
      val jdk = baseDirectory.value / "qualitas-jdks" / QualitasJdks.jdk25.name
      OpenJdkTests.prepare(source, baseDirectory.value / "openjdk25-tests", asmtools, streams.value.log, Some(jdk))
    },
    prepareNjrTests := {
      import complete.DefaultParsers._
      val source = spaceDelimited("<file-or-url>").parsed.headOption.getOrElse(NjrTests.defaultSource)
      NjrTests.prepare(source, baseDirectory.value / "njr-tests", streams.value.log)
    },
    prepareQualitasJdks := {
      val classpath = update.value.select(configurationFilter(AdjustLineNumbers.name))
      QualitasJdks.prepare(baseDirectory.value / "qualitas-jdks", classpath, streams.value.log)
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
