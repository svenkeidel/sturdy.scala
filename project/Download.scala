import sbt._
import sbt.io.Using

import java.io.FileOutputStream

// Downloads a file and logs the progress: every 5 % if the size is known, otherwise every 50 MB.
object Download {
  private def mb(bytes: Long): String = f"${bytes / 1e6}%.1f MB"

  def apply(url: String, target: File, log: Logger): Unit = {
    val connection = new URL(url).openConnection()
    val total = connection.getContentLengthLong
    log.info(s"downloading $url" + (if (total > 0) s" (${mb(total)})" else ""))
    val start = System.nanoTime()
    var downloaded = 0L
    var lastReported = 0L
    def report(): Unit = {
      val seconds = (System.nanoTime() - start) / 1e9
      val speed = if (seconds > 0) f", ${downloaded / 1e6 / seconds}%.1f MB/s" else ""
      if (total > 0) log.info(f"  ${downloaded * 100.0 / total}%5.1f %% (${mb(downloaded)} of ${mb(total)}$speed)")
      else log.info(s"  ${mb(downloaded)}$speed")
    }
    val step = if (total > 0) math.max(total / 20, 1L) else 50L * 1000 * 1000
    Using.bufferedInputStream(connection.getInputStream) { in =>
      Using.resource((f: File) => new FileOutputStream(f))(target) { out =>
        val buffer = new Array[Byte](1 << 16)
        var n = in.read(buffer)
        while (n >= 0) {
          out.write(buffer, 0, n)
          downloaded += n
          if (downloaded - lastReported >= step) { lastReported = downloaded; report() }
          n = in.read(buffer)
        }
      }
    }
    if (downloaded != lastReported) report()
    if (total > 0 && downloaded != total) sys.error(s"download of $url incomplete: ${mb(downloaded)} of ${mb(total)}")
  }
}
