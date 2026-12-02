import sbt._
import sbt.io.Using

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.zip.ZipFile
import scala.collection.JavaConverters._

// Preparation of the NJR-1 corpus (Normalized Java Resource, https://zenodo.org/records/4632231) for the soundness
// tests of the JVM bytecode interpreters.
//
// NJR-1 consists of 293 Java 8 programs from GitHub, each with a main class. Every benchmark directory contains
//   classes/               the compiled application classes
//   lib/                   the compiled classes of the third-party libraries the application uses
//   jarfile/<name>.jar     classes/ and lib/ in one jar
//   src/                   the sources (not extracted)
//   info/mainclassname     the main class
//
// The corpus is licensed under CC BY 4.0, but consists of programs of many authors under different licenses, so it is
// not checked into the repository. `prepare` downloads the dataset (2.6 GB, verified by its MD5 checksum) or uses an
// already downloaded archive, extracts everything but the sources and writes a manifest with one line per benchmark:
//
//   id <TAB> benchmark directory (relative to the base directory) <TAB> main class
object NjrTests {
  val defaultSource = "https://zenodo.org/api/records/4632231/files/njr-1_dataset.zip/content"
  val md5 = "c0a57feaf93f4b9374b32885b01997fc"

  private def checksum(file: File): String = {
    val digest = MessageDigest.getInstance("MD5")
    Using.fileInputStream(file) { in =>
      val buffer = new Array[Byte](1 << 20)
      var n = in.read(buffer)
      while (n >= 0) { digest.update(buffer, 0, n); n = in.read(buffer) }
    }
    digest.digest().map("%02x".format(_)).mkString
  }

  def prepare(source: String, baseDir: File, log: Logger): Unit = {
    IO.withTemporaryDirectory { tmp =>
      val archive =
        if (source.startsWith("http://") || source.startsWith("https://")) {
          val downloaded = tmp / "njr-1_dataset.zip"
          log.info(s"downloading $source (2.6 GB)")
          Using.urlInputStream(new URL(source))(in => IO.transfer(in, downloaded))
          downloaded
        } else file(source)
      if (!archive.isFile) sys.error(s"$archive does not exist")
      log.info(s"verifying the checksum of $archive")
      val actual = checksum(archive)
      if (actual != md5) sys.error(s"MD5 checksum of $archive is $actual, expected $md5")

      val benchmarksDir = baseDir / "benchmarks"
      IO.delete(benchmarksDir)
      IO.createDirectory(benchmarksDir)
      log.info(s"extracting the classes of the benchmarks to $benchmarksDir")
      val zip = new ZipFile(archive)
      try {
        val base = benchmarksDir.getCanonicalFile.toPath
        for (entry <- zip.entries().asScala if !entry.isDirectory) {
          // njr-1_dataset/<benchmark>/<kind>/...
          val parts = entry.getName.split("/").toSeq
          if (parts.size >= 4 && parts(0) == "njr-1_dataset" && parts(2) != "src") {
            val target = (benchmarksDir / parts.drop(1).mkString("/")).getCanonicalFile
            // the archive must not write outside of the benchmarks directory
            if (!target.toPath.startsWith(base)) sys.error(s"invalid entry ${entry.getName}")
            IO.createDirectory(target.getParentFile)
            Using.zipEntry(zip)(entry)(in => IO.transfer(in, target))
          }
        }
      } finally zip.close()

      val benchmarks = IO.listFiles(benchmarksDir).filter(_.isDirectory).sortBy(_.getName)
      val manifest = benchmarks.flatMap { dir =>
        val mainFile = dir / "info" / "mainclassname"
        if (!mainFile.isFile) { log.warn(s"no main class for ${dir.getName}"); None }
        else {
          val main = IO.read(mainFile, StandardCharsets.UTF_8).linesIterator.next().trim
          Some(Seq(dir.getName, IO.relativize(baseDir, dir).get, main).mkString("\t"))
        }
      }
      IO.write(baseDir / "benchmarks.tsv", manifest.mkString("", "\n", "\n"))
      log.info(s"prepared ${manifest.size} benchmarks; manifest: ${baseDir / "benchmarks.tsv"}")
    }
  }
}
