package sturdy.language.bytecode.concrete

import java.io.{IOException, UncheckedIOException}
import java.nio.file.*
import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*
import scala.util.Try

// The file system of the program in the concrete interpreter (see ConcreteFileSystemModel): the program reads and
// writes the files in a root directory of the host, as after chroot. The program's paths are absolute in the root or
// relative to the program's working directory (workingDirectory, the system property user.dir): the path /a/b of the
// program is the path <root>/a/b of the host. Paths cannot leave the root with "..", since ".." of the root is the
// root.
//
// The root is the given directory of the host, or a new temporary directory that is deleted when the JVM exits. The
// program reads the given read-only directories of the host (by default java.home, whose files the JDK reads) at their
// own paths, and cannot change them (the system calls fail with EROFS). The root contains the working directory, the
// given directories (java.io.tmpdir, user.home) and the parents of the read-only directories. The devices of the host
// that the JDK uses (/dev/null, /dev/random, ...) are at their own paths; the program reads and writes them, but cannot
// change their directory entries.
//
// Symbolic links that the program creates with an absolute target point into the root. The root does not protect
// against symbolic links with relative targets that leave the root, and against child processes (ConcreteProcesses),
// which run in the working directory, but see the file system of the host.
class ConcreteFileSystemRoot(rootDirectory: Option[Path], workingDirectory: String, readOnlyDirectories: Seq[Path],
                             createdDirectories: Seq[String]):
  import ConcreteFileSystemRoot.*

  // the working directory of the program
  val cwd: Path = Slash.resolve(workingDirectory).normalize

  // the read-only directories of the host, as given and with symbolic links resolved
  private val readOnly: Seq[Path] =
    readOnlyDirectories.map(_.toAbsolutePath.normalize).flatMap(p => Seq(p) ++ Try(p.toRealPath()).toOption).distinct

  // the root directory of the host (with symbolic links resolved), created when the program first accesses a file
  lazy val directory: Path =
    val dir = rootDirectory match
      case Some(d) => Files.createDirectories(d)
      case None =>
        val d = Files.createTempDirectory("sturdy-fs-")
        deleteOnExit(d)
        d
    val root = dir.toRealPath()
    val created = (cwd +: createdDirectories.flatMap(d => Try(virtual(d)).toOption)) ++
      (readOnly ++ devices).flatMap(p => Option(p.getParent))
    created.filterNot(isReadOnly).foreach(v => Try(Files.createDirectories(inRoot(root, v))))
    root

  // the absolute path of the program of a path of the program
  def virtual(path: String): Path = cwd.resolve(path).normalize

  private def isReadOnly(v: Path): Boolean = readOnly.exists(v.startsWith) || devices.contains(v)

  private def inRoot(root: Path, v: Path): Path = root.resolve(Slash.relativize(v).toString)

  // the path of the host of a path of the program; the empty path is the empty path (a file that does not exist)
  def host(path: String): Path =
    if path.isEmpty then Paths.get("")
    else
      val v = virtual(path)
      if isReadOnly(v) then v else inRoot(directory, v)

  // the path of the program of a path of the host
  def program(host: Path): Path =
    val h = host.toAbsolutePath.normalize
    if h.startsWith(directory) then Slash.resolve(directory.relativize(h).toString) else h

  // whether the program may create, delete, rename the file at the path of the host or change its attributes (it is in
  // the root)
  def changeable(host: Path): Boolean = !host.toString.isEmpty && host.toAbsolutePath.normalize.startsWith(directory)

  // whether the program may write the contents of the file at the path of the host (it is in the root or a device)
  def writable(host: Path): Boolean = changeable(host) || devices.contains(host)

  // the target of a symbolic link of the host: absolute targets are in the root
  def hostTarget(target: String): Path = if Paths.get(target).isAbsolute then host(target) else Paths.get(target)

  // the target of a symbolic link of the program
  def programTarget(target: Path): Path = if target.isAbsolute then program(target) else target

object ConcreteFileSystemRoot:
  private val Slash = Paths.get("/")

  // the devices of the host in the file system of the program
  private val devices: Set[Path] = Set("null", "zero", "full", "random", "urandom").map(d => Paths.get("/dev", d))

  // the temporary roots, deleted when the JVM exits
  private val temporary = ConcurrentLinkedQueue[Path]()
  private lazy val hook: Unit =
    Runtime.getRuntime.addShutdownHook(Thread(() => temporary.asScala.foreach(deleteRecursively)))

  private def deleteOnExit(dir: Path): Unit =
    hook
    temporary.add(dir)

  def deleteRecursively(dir: Path): Unit =
    try
      scala.util.Using.resource(Files.walk(dir))(_.iterator.asScala.toSeq).reverse.foreach(p => Try(Files.deleteIfExists(p)))
    catch case _: IOException | _: UncheckedIOException => ()
