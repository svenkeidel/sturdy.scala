import sbt._

import java.io.IOException
import java.nio.file.{Files, StandardCopyOption}
import scala.sys.process._

// Native libraries of the Apron numerical abstract domain library (and of fenv), which sturdy-apron calls via JNI.
//
// The libraries are built with nix (see sturdy-apron/default.nix, libraries.nix, apron.nix and fenv.nix, the same
// derivation as `numerical-analysis-libraries` in flake.nix). `build` runs
//
//   nix-build sturdy-apron -o sturdy-apron/result
//
// which is a no-op if nothing changed since the last build. The out-link keeps the libraries alive across nix garbage
// collections. Where the libraries come from:
//
//   1. the directory in the environment variable STURDY_APRON_LIB, if it is set,
//   2. otherwise the nix build, if nix is installed,
//   3. otherwise the prebuilt binaries in sturdy-apron/lib_extra/<os>-<arch>.
//
// `install` copies the shared libraries of the chosen directory into the root of the build, which is on the
// `java.library.path` of sbt (see .jvmopts), so that tests running in the sbt JVM can load them.
object Apron {
  val libraryDirEnv = "STURDY_APRON_LIB"

  final case class Platform(os: String, arch: String, ext: String)

  def platform: Platform = {
    val (os, ext) = System.getProperty("os.name").toLowerCase match {
      case s if s.contains("darwin") || s.contains("mac") => ("darwin", "dylib")
      case s if s.contains("win") => ("win", "dll")
      case _ => ("unix", "so")
    }
    Platform(os, System.getProperty("os.arch"), ext)
  }

  def nixAvailable: Boolean =
    try Process(Seq("nix-build", "--version")).!(ProcessLogger(_ => ())) == 0
    catch { case _: IOException => false }

  // Builds the libraries with nix and returns the directory containing them.
  def nixBuild(rootDir: File, apronDir: File, log: Logger): File = {
    val outLink = apronDir / "result"
    val cmd = Seq("nix-build", apronDir.getAbsolutePath, "--out-link", outLink.getAbsolutePath)
    log.info(s"Building the Apron libraries with nix: ${cmd.mkString(" ")}")
    // nix-build reports its progress on stderr, which would otherwise be logged as errors
    val exit = Process(cmd, rootDir).!(ProcessLogger(log.info(_), log.info(_)))
    if (exit != 0)
      throw new MessageOnlyException(s"nix build of the Apron libraries failed with exit code $exit. " +
        s"Set $libraryDirEnv to a directory with prebuilt libraries to skip the build.")
    outLink / "lib"
  }

  def prebuilt(apronDir: File): File = {
    val p = platform
    apronDir / "lib_extra" / s"${p.os}-${p.arch}"
  }

  // Returns the directory containing the native libraries, building them first if necessary.
  def build(rootDir: File, apronDir: File, log: Logger): File = {
    val dir = sys.env.get(libraryDirEnv).filter(_.nonEmpty) match {
      case Some(d) =>
        log.info(s"Using the Apron libraries in $d ($libraryDirEnv)")
        file(d)
      case None if nixAvailable =>
        nixBuild(rootDir, apronDir, log)
      case None =>
        val d = prebuilt(apronDir)
        log.warn(s"nix is not installed, using the prebuilt Apron libraries in $d. " +
          "Install nix (see sturdy-apron/Readme.md) to build them from source.")
        d
    }
    if (!dir.isDirectory)
      throw new MessageOnlyException(s"There are no Apron libraries in $dir. Install nix (see sturdy-apron/Readme.md), " +
        s"or set $libraryDirEnv to a directory with the libraries.")
    dir
  }

  def sharedLibraries(dir: File): Seq[File] = {
    val ext = platform.ext
    Option(dir.listFiles()).toSeq.flatten.filter(f => f.isFile && f.getName.endsWith(s".$ext")).sortBy(_.getName)
  }

  // Copies the shared libraries in `dir` into `targetDir`, skipping those that are unchanged.
  def install(dir: File, targetDir: File, log: Logger): Seq[File] =
    for (source <- sharedLibraries(dir)) yield {
      val target = targetDir / source.getName
      if (!target.exists || !sameContent(source, target)) {
        log.info(s"Copies $source to $target")
        // the files in the nix store are read-only and follow symbolic links
        Files.copy(source.toPath, target.toPath, StandardCopyOption.REPLACE_EXISTING)
        target.setWritable(true)
      }
      target
    }

  // The jars of the Java bindings (apron.jar, gmp.jar) that belong to the libraries in `dir`, if there are any.
  def jars(dir: File): Seq[File] =
    Option(dir.listFiles()).toSeq.flatten.filter(_.getName.endsWith(".jar")).sortBy(_.getName)

  private def sameContent(a: File, b: File): Boolean =
    a.length == b.length && java.util.Arrays.equals(Files.readAllBytes(a.toPath), Files.readAllBytes(b.toPath))
}
