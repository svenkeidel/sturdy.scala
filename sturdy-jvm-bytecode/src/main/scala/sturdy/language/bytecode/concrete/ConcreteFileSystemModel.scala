package sturdy.language.bytecode.concrete

import org.opalj.br.*
import sturdy.language.bytecode.abstractions.{FieldIdent, Site}
import sturdy.language.bytecode.concrete.ConcreteInterpreter.{RefValue, Value}
import sturdy.language.bytecode.generic.FileSystemModels

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.*
import java.nio.file.attribute.{FileTime, PosixFilePermission}
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

// The natives of the file system for the concrete interpreter (the concrete instance of generic.FileSystemModels):
// the program reads and writes the files in a root directory of the host, by default a temporary directory, and reads
// the read-only directories of the host (java.home) at their own paths (root, see ConcreteFileSystemRoot). The natives
// get and return the paths of the program; the files of their file descriptors have paths of the host.
//
// The interpreter has its own table of file descriptors, which map to channels of the host (FileChannel), or to the
// parent's ends of the pipes to the child processes (host streams, see ConcreteProcessModel). The file
// descriptors 0, 1 and 2 are the standard streams: standard input is empty, the output streams write to the output
// buffers of the interpreter (as System.out and System.err). The java.io streams store the file descriptor in the
// field fd of their java.io.FileDescriptor, the NIO channels pass the FileDescriptor or the int. The NIO file system
// (UnixNativeDispatcher) gets paths and buffers as addresses of off-heap memory (ConcreteUnsafeModel) and reports
// errors with the errno of the system call (as a result, or as a UnixException). init reports no capabilities: the
// JDK then uses the system calls on paths, not the ones on directory file descriptors (openat, ...).
class ConcreteFileSystemModel(natives: ConcreteJDKModels) extends FileSystemModels[Value](natives.interp.project):
  import ConcreteFileSystemModel.Pipe
  import natives.{arrayElements, bool, findMethod, hostString, int, isNull, newArray, newString, nullValue, readField, ref, throwNPE, void, writeField}
  import natives.interp.{createObject, ensureInitialization, store, throwClassWithMessage, throwValue}
  import sturdy.language.bytecode.generic.MethodModels.Fixed

  private given sturdy.effect.failure.Failure = natives.interp.failure

  private def memory = natives.unsafe

  // the file system of the program, configured by the interpreter (see ConcreteInterpreter.Instance)
  lazy val root: ConcreteFileSystemRoot =
    val i = natives.interp
    def property(name: String) = i.extraSystemProperties.get(name).orElse(Option(System.getProperty(name)))
    ConcreteFileSystemRoot(i.fileSystemRoot, i.workingDirectory, i.readOnlyHostDirectories.toSeq,
      Seq("java.io.tmpdir", "user.home").flatMap(property))

  // -------------------------------------------------------------------------------------------------------------
  // file descriptors

  private class OpenFile(val path: Path, val channel: FileChannel, val append: Boolean)

  private val files = mutable.Map[Int, OpenFile]()
  private var nextFd = 3

  private val pipes = mutable.Map[Int, Pipe]()

  def registerPipe(p: Pipe): Int =
    val fd = nextFd
    nextFd += 1
    pipes(fd) = p
    fd

  def pipeOf(fd: Int): Option[Pipe] = pipes.get(fd)

  // the path of the file of a file descriptor
  def pathOf(fd: Int): Option[Path] = files.get(fd).map(_.path)

  private val FileDescriptorClass = ClassType("java/io/FileDescriptor")
  private val FdField = FieldIdent(FileDescriptorClass, "fd", IntegerType)
  private val AppendField = FieldIdent(FileDescriptorClass, "append", BooleanType)

  private def register(f: OpenFile): Int =
    val fd = nextFd
    nextFd += 1
    files(fd) = f
    fd

  private def fdOf(fdObj: Value)(using Site): Int =
    if isNull(fdObj) then throwNPE
    int(readField(fdObj, FdField))

  // the FileDescriptor of a java.io stream (its field fd)
  private def streamFd(stream: Value, cls: ClassType): Value = readField(stream, FieldIdent(cls, "fd", FileDescriptorClass))

  private def openFile(fd: Int)(using Site): OpenFile =
    files.getOrElse(fd, throwIOException("Bad file descriptor"))

  // reads at most n bytes at the position of the file (or at the given position), None at the end of the file
  private def readBytes(fd: Int, n: Int, position: Option[Long] = None)(using Site): Option[Array[Byte]] =
    if fd == 0 then None
    else if pipes.contains(fd) then
      val in = pipes(fd).in.getOrElse(throwIOException("Bad file descriptor"))
      val buffer = new Array[Byte](n)
      val read = hostIO(in.read(buffer, 0, n))
      if read < 0 then None else Some(buffer.take(read))
    else
      val f = openFile(fd)
      val buffer = ByteBuffer.allocate(n)
      val read = hostIO(position.fold(f.channel.read(buffer))(p => f.channel.read(buffer, p)))
      if read < 0 then None else Some(buffer.array.take(read))

  // writes the bytes at the position of the file (or at the given position), returns the number of written bytes
  private def writeBytes(fd: Int, bytes: Array[Byte], position: Option[Long] = None)(using Site): Int =
    if fd == 1 || fd == 2 then
      val text = String(bytes, StandardCharsets.UTF_8)
      val buffer = if fd == 1 then natives.interp.stdout else natives.interp.stderr
      buffer.append(text)
      if natives.interp.echoOutput then (if fd == 1 then Console.out else Console.err).print(text)
      bytes.length
    else if pipes.contains(fd) then
      val out = pipes(fd).out.getOrElse(throwIOException("Bad file descriptor"))
      hostIO:
        out.write(bytes)
        out.flush()
      bytes.length
    else
      val f = openFile(fd)
      val buffer = ByteBuffer.wrap(bytes)
      hostIO:
        position match
          case Some(p) => f.channel.write(buffer, p)
          case None =>
            if f.append then f.channel.position(f.channel.size)
            while buffer.hasRemaining do f.channel.write(buffer)
            bytes.length

  private def close(fd: Int): Unit =
    pipes.remove(fd).filterNot(_.transferred).foreach: p =>
      try
        p.in.foreach(_.close())
        p.out.foreach(_.close())
      catch case _: IOException => ()
    files.remove(fd).foreach(f => if !files.values.exists(_.channel eq f.channel) then f.channel.close())

  private def hostIO[A](body: => A)(using Site): A =
    try body catch case e: IOException => throwIOException(String.valueOf(e.getMessage))

  private def throwIOException(message: String)(using Site): Nothing =
    throwClassWithMessage(ClassType("java/io/IOException"), message)

  // -------------------------------------------------------------------------------------------------------------
  // errno

  private val ENOENT = 2
  private val EIO = 5
  private val EBADF = 9
  private val EACCES = 13
  private val EEXIST = 17
  private val ENOTDIR = 20
  private val EISDIR = 21
  private val EINVAL = 22
  private val ENOTEMPTY = 39
  private val EROFS = 30
  private val ELOOP = 40

  private val messages = Map(
    1 -> "Operation not permitted", ENOENT -> "No such file or directory", EIO -> "Input/output error",
    EBADF -> "Bad file descriptor", EACCES -> "Permission denied", EEXIST -> "File exists", 18 -> "Invalid cross-device link",
    ENOTDIR -> "Not a directory", EISDIR -> "Is a directory", EINVAL -> "Invalid argument", 28 -> "No space left on device",
    EROFS -> "Read-only file system", 36 -> "File name too long", ENOTEMPTY -> "Directory not empty",
    ELOOP -> "Too many levels of symbolic links")

  private def errnoOf(e: Throwable): Int = e match
    case _: NoSuchFileException => ENOENT
    case _: FileAlreadyExistsException => EEXIST
    case _: DirectoryNotEmptyException => ENOTEMPTY
    case _: AccessDeniedException => EACCES
    case _: NotDirectoryException => ENOTDIR
    case _: NotLinkException => EINVAL
    case _: FileSystemLoopException => ELOOP
    case f: FileSystemException => messages.collectFirst { case (errno, m) if f.getReason == m => errno }.getOrElse(EIO)
    case _ => EIO

  private val UnixExceptionClass = ClassType("sun/nio/fs/UnixException")

  private def throwUnixException(errno: Int)(using Site, Fixed): Nothing =
    val init = findMethod(UnixExceptionClass, "<init>", "(I)V")
    ensureInitialization(init)(UnixExceptionClass)
    val e = createObject(UnixExceptionClass)
    natives.interp.invoke(init, Seq(e, Value.Int32(errno)))
    throwValue(e)

  // a system call of the NIO file system: an IOException of the host becomes a UnixException with its errno
  private def syscall[A](body: => A)(using Site, Fixed): A =
    try body catch case e: IOException => throwUnixException(errnoOf(e))

  // the path of the host of the path of the program at the address of a NUL-terminated string
  private def pathAt(address: Value): Path = root.host(stringAt(address))

  private def stringAt(address: Value): String = String(memory.readCString(address.asInt64), StandardCharsets.UTF_8)

  // the path of the host of a file whose directory entry or attributes the system call changes: EROFS outside of the
  // root
  private def writablePathAt(address: Value)(using Site, Fixed): Path =
    val p = pathAt(address)
    if !root.changeable(p) then throwUnixException(EROFS)
    p

  private def bytes(b: Array[Byte])(using Site): Value = newArray(ByteType, b.toSeq.map(x => Value.Int32(x)))

  private def pathBytes(p: Path)(using Site): Value = bytes(p.toString.getBytes(StandardCharsets.UTF_8))

  // the path of the program of a path of the host
  private def programPathBytes(p: Path)(using Site): Value = pathBytes(root.program(p))

  // -------------------------------------------------------------------------------------------------------------
  // java.io.UnixFileSystem

  private val FileClass = ClassType("java/io/File")

  private def hostFile(file: Value)(using Site): java.io.File =
    if isNull(file) then throwNPE
    root.host(hostString(readField(file, FieldIdent(FileClass, "path", ClassType.String)))).toFile

  // the file of the host, if the program may change its directory entry or attributes (it is in the root)
  private def writableFile(file: Value)(using Site): Option[java.io.File] =
    Some(hostFile(file)).filter(f => root.changeable(f.toPath))

  override def unixFileSystemInitIDs()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def unixFileSystemCanonicalize0(fs: Value, path: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(path) then throwNPE
    Some(newString(root.program(Paths.get(hostIO(root.host(hostString(path)).toFile.getCanonicalPath))).toString))
  override def unixFileSystemGetBooleanAttributes0(fs: Value, file: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val f = hostFile(file)
    // BA_EXISTS, BA_REGULAR, BA_DIRECTORY (UnixFileSystem computes BA_HIDDEN from the name)
    Some(Value.Int32((if f.exists then 0x01 else 0) | (if f.isFile then 0x02 else 0) | (if f.isDirectory then 0x04 else 0)))
  override def unixFileSystemCheckAccess0(fs: Value, file: Value, access: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val f = hostFile(file)
    Some(bool(int(access) match
      case 0x04 => f.canRead
      case 0x02 => f.canWrite && root.writable(f.toPath)
      case 0x01 => f.canExecute
      case _ => f.exists))
  override def unixFileSystemGetLastModifiedTime0(fs: Value, file: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(Value.Int64(hostFile(file).lastModified))
  override def unixFileSystemGetLength0(fs: Value, file: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(Value.Int64(hostFile(file).length))
  override def unixFileSystemSetPermission0(fs: Value, file: Value, access: Value, enable: Value, ownerOnly: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val (on, owner) = (int(enable) != 0, int(ownerOnly) != 0)
    Some(bool(writableFile(file).exists(f => int(access) match
      case 0x04 => f.setReadable(on, owner)
      case 0x02 => f.setWritable(on, owner)
      case 0x01 => f.setExecutable(on, owner)
      case _ => false)))
  override def unixFileSystemCreateFileExclusively0(fs: Value, path: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(path) then throwNPE
    val p = root.host(hostString(path))
    if !root.changeable(p) then throwIOException(messages(EROFS))
    Some(bool(hostIO(p.toFile.createNewFile)))
  override def unixFileSystemDelete0(fs: Value, file: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(writableFile(file).exists(_.delete)))
  override def unixFileSystemList0(fs: Value, file: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(Option(hostFile(file).list).map(names => newArray(ClassType.String, names.toSeq.map(newString(_)))).getOrElse(nullValue))
  override def unixFileSystemCreateDirectory0(fs: Value, file: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(writableFile(file).exists(_.mkdir)))
  override def unixFileSystemRename0(fs: Value, from: Value, to: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(writableFile(from).zip(writableFile(to)).exists(_.renameTo(_))))
  override def unixFileSystemSetLastModifiedTime0(fs: Value, file: Value, time: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(writableFile(file).exists(_.setLastModified(time.asInt64))))
  override def unixFileSystemSetReadOnly0(fs: Value, file: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(writableFile(file).exists(_.setReadOnly)))
  override def unixFileSystemGetSpace0(fs: Value, file: Value, t: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val f = hostFile(file)
    // SPACE_TOTAL, SPACE_FREE, SPACE_USABLE
    Some(Value.Int64(int(t) match
      case 0 => f.getTotalSpace
      case 1 => f.getFreeSpace
      case _ => f.getUsableSpace))
  override def unixFileSystemGetNameMax0(fs: Value, path: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(Value.Int64(255))

  // -------------------------------------------------------------------------------------------------------------
  // java.io.FileDescriptor and the java.io streams

  override def fileDescriptorInitIDs()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  // file descriptors have no handles on Unix
  override def fileDescriptorGetHandle(fd: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(-1))
  override def fileDescriptorGetAppend(fd: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(files.get(int(fd)).exists(_.append)))
  override def fileDescriptorClose0(fdObj: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val fd = fdOf(fdObj)
    if fd != -1 then
      writeField(fdObj, FdField, Value.Int32(-1))
      close(fd)
    Some(void)
  override def fileDescriptorSync0(fdObj: Value)(using site: Site, fixed: Fixed): Option[Value] =
    files.get(fdOf(fdObj)).foreach(f => hostIO(f.channel.force(true)))
    Some(void)

  // opens the file of a java.io stream and stores its file descriptor in the FileDescriptor of the stream; a file
  // that cannot be opened is a FileNotFoundException, with the reason in parentheses (as the JDK)
  private def openStream(stream: Value, cls: ClassType, name: Value, options: Seq[OpenOption], append: Boolean)(using Site): Option[Value] =
    if isNull(name) then throwNPE
    val path = hostString(name)
    val p = root.host(path)
    val reason =
      if Files.isDirectory(p) then Some(EISDIR)
      else if options.contains(StandardOpenOption.WRITE) && !root.writable(p) then Some(EROFS)
      else
        try
          val fd = register(OpenFile(p, FileChannel.open(p, options*), append))
          val fdObj = streamFd(stream, cls)
          writeField(fdObj, FdField, Value.Int32(fd))
          writeField(fdObj, AppendField, bool(append))
          None
        catch case e: IOException => Some(errnoOf(e))
    reason.foreach(errno => throwClassWithMessage(ClassType("java/io/FileNotFoundException"), s"$path (${messages(errno)})"))
    Some(void)

  private def checkBounds(b: Value, off: Value, len: Value)(using Site): Unit =
    if isNull(b) then throwNPE
    val length = arrayElements(b).size
    if int(off) < 0 || int(len) < 0 || int(off) + int(len) > length then
      throwClassWithMessage(ClassType("java/lang/IndexOutOfBoundsException"), s"Range [${int(off)}, ${int(off)} + ${int(len)}) out of bounds for length $length")

  // reads into the byte array of the program, returns the number of read bytes, -1 at the end of the file
  private def readInto(fd: Int, b: Value, off: Value, len: Value)(using site: Site): Value =
    checkBounds(b, off, len)
    if int(len) == 0 then Value.Int32(0)
    else readBytes(fd, int(len)) match
      case None => Value.Int32(-1)
      case Some(read) =>
        ref(b) match
          case RefValue.Array(_, addrs, _, _) => read.zipWithIndex.foreach((x, i) => store.write(addrs(int(off) + i), Value.Int32(x)))
          case _ => ()
        Value.Int32(read.length)

  private def readOne(fd: Int)(using Site): Value =
    Value.Int32(readBytes(fd, 1).flatMap(_.headOption).map(_ & 0xff).getOrElse(-1))

  private def writeFrom(fd: Int, b: Value, off: Value, len: Value)(using Site): Value =
    checkBounds(b, off, len)
    writeBytes(fd, arrayElements(b).slice(int(off), int(off) + int(len)).map(x => int(x).toByte).toArray)
    void

  private def position(fd: Int)(using Site): Long = if fd < 3 || pipes.contains(fd) then 0 else hostIO(openFile(fd).channel.position)
  private def size(fd: Int)(using Site): Long = if fd < 3 || pipes.contains(fd) then 0 else hostIO(openFile(fd).channel.size)

  private val FIS = ClassType("java/io/FileInputStream")
  private val FOS = ClassType("java/io/FileOutputStream")
  private val RAF = ClassType("java/io/RandomAccessFile")

  private def inFd(in: Value)(using Site): Int = fdOf(streamFd(in, FIS))
  private def outFd(out: Value)(using Site): Int = fdOf(streamFd(out, FOS))
  private def rafFd(raf: Value)(using Site): Int = fdOf(streamFd(raf, RAF))

  override def fileInputStreamInitIDs()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def fileInputStreamOpen0(in: Value, name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    openStream(in, FIS, name, Seq(StandardOpenOption.READ), false)
  override def fileInputStreamRead0(in: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(readOne(inFd(in)))
  override def fileInputStreamReadBytes(in: Value, b: Value, off: Value, len: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(readInto(inFd(in), b, off, len))
  override def fileInputStreamLength0(in: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(size(inFd(in))))
  override def fileInputStreamPosition0(in: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(position(inFd(in))))
  override def fileInputStreamSkip0(in: Value, n: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val fd = inFd(in)
    if fd < 3 then Some(Value.Int64(0))
    else if pipes.contains(fd) then Some(Value.Int64(hostIO(pipes(fd).in.map(_.skip(n.asInt64)).getOrElse(0L))))
    else
      val f = openFile(fd)
      val from = hostIO(f.channel.position)
      hostIO(f.channel.position(math.max(0, from + n.asInt64)))
      Some(Value.Int64(hostIO(f.channel.position) - from))
  override def fileInputStreamAvailable0(in: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val fd = inFd(in)
    pipes.get(fd) match
      case Some(p) => Some(Value.Int32(hostIO(p.in.map(_.available).getOrElse(0))))
      case None => Some(Value.Int32(math.min(Int.MaxValue, math.max(0, size(fd) - position(fd))).toInt))

  override def fileOutputStreamInitIDs()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def fileOutputStreamOpen0(out: Value, name: Value, append: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val a = int(append) != 0
    openStream(out, FOS, name, Seq(StandardOpenOption.WRITE, StandardOpenOption.CREATE) :+
      (if a then StandardOpenOption.APPEND else StandardOpenOption.TRUNCATE_EXISTING), a)
  override def fileOutputStreamWrite(out: Value, b: Value, append: Value)(using site: Site, fixed: Fixed): Option[Value] =
    writeBytes(outFd(out), Array(int(b).toByte))
    Some(void)
  override def fileOutputStreamWriteBytes(out: Value, b: Value, off: Value, len: Value, append: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(writeFrom(outFd(out), b, off, len))

  override def randomAccessFileInitIDs()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  // the mode is O_RDONLY (1) or O_RDWR (2), with O_SYNC (4) or O_DSYNC (8)
  override def randomAccessFileOpen0(raf: Value, name: Value, mode: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val options =
      if (int(mode) & 2) != 0 then Seq(StandardOpenOption.READ, StandardOpenOption.WRITE, StandardOpenOption.CREATE) ++
        Option.when((int(mode) & 4) != 0)(StandardOpenOption.SYNC) ++ Option.when((int(mode) & 8) != 0)(StandardOpenOption.DSYNC)
      else Seq(StandardOpenOption.READ)
    openStream(raf, RAF, name, options, false)
  override def randomAccessFileRead0(raf: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(readOne(rafFd(raf)))
  override def randomAccessFileReadBytes0(raf: Value, b: Value, off: Value, len: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(readInto(rafFd(raf), b, off, len))
  override def randomAccessFileWrite0(raf: Value, b: Value)(using site: Site, fixed: Fixed): Option[Value] =
    writeBytes(rafFd(raf), Array(int(b).toByte))
    Some(void)
  override def randomAccessFileWriteBytes0(raf: Value, b: Value, off: Value, len: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(writeFrom(rafFd(raf), b, off, len))
  override def randomAccessFileGetFilePointer(raf: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(position(rafFd(raf))))
  override def randomAccessFileSeek0(raf: Value, pos: Value)(using site: Site, fixed: Fixed): Option[Value] =
    hostIO(openFile(rafFd(raf)).channel.position(pos.asInt64))
    Some(void)
  override def randomAccessFileLength0(raf: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(size(rafFd(raf))))
  // truncates or extends the file; the position is at most the new length
  override def randomAccessFileSetLength0(raf: Value, length: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val f = openFile(rafFd(raf))
    val n = length.asInt64
    hostIO:
      val pos = f.channel.position
      if n < f.channel.size then f.channel.truncate(n)
      else if n > f.channel.size then f.channel.write(ByteBuffer.wrap(Array[Byte](0)), n - 1)
      f.channel.position(math.min(pos, n))
    Some(void)

  // -------------------------------------------------------------------------------------------------------------
  // sun.nio.fs.UnixNativeDispatcher and LinuxNativeDispatcher

  private val AttrsClass = ClassType("sun/nio/fs/UnixFileAttributes")

  // fills the UnixFileAttributes object with the attributes of the file, returns the errno (0 on success)
  private def stat(path: Path, follow: Boolean, attrs: Value): Int =
    val options = if follow then Seq() else Seq(LinkOption.NOFOLLOW_LINKS)
    try
      val a = Files.readAttributes(path, "unix:*", options*).asScala
      def int(name: String) = Value.Int32(a(name).asInstanceOf[Number].intValue)
      def long(name: String) = Value.Int64(a(name).asInstanceOf[Number].longValue)
      def time(name: String, field: String) =
        val i = a(name).asInstanceOf[FileTime].toInstant
        writeField(attrs, FieldIdent(AttrsClass, s"${field}_sec", LongType), Value.Int64(i.getEpochSecond))
        writeField(attrs, FieldIdent(AttrsClass, s"${field}_nsec", LongType), Value.Int64(i.getNano))
      for (field, v) <- Seq("st_mode" -> int("mode"), "st_nlink" -> int("nlink"), "st_uid" -> int("uid"), "st_gid" -> int("gid")) do
        writeField(attrs, FieldIdent(AttrsClass, field, IntegerType), v)
      for (field, v) <- Seq("st_ino" -> long("ino"), "st_dev" -> long("dev"), "st_rdev" -> long("rdev"), "st_size" -> long("size")) do
        writeField(attrs, FieldIdent(AttrsClass, field, LongType), v)
      time("lastAccessTime", "st_atime")
      time("lastModifiedTime", "st_mtime")
      time("ctime", "st_ctime")
      time("creationTime", "st_birthtime")
      0
    catch case e: IOException => errnoOf(e)

  // the directory streams of opendir0, by their handles
  private val directories = mutable.Map[Long, Iterator[String]]()
  private var nextDirectory = 0x7000L

  private def opendir(path: Path)(using Site, Fixed): Value =
    val names = syscall:
      if !Files.isDirectory(path) then throw (if Files.exists(path) then NotDirectoryException(path.toString) else NoSuchFileException(path.toString))
      scala.util.Using.resource(Files.list(path))(_.iterator.asScala.map(_.getFileName.toString).toList)
    nextDirectory += 1
    directories(nextDirectory) = (Seq(".", "..") ++ names).iterator
    Value.Int64(nextDirectory)

  // the name of a user or group in /etc/passwd or /etc/group
  private def nameOf(file: String, id: Int)(using Site, Fixed): Value =
    val lines = try Files.readAllLines(Paths.get(file)).asScala catch case _: IOException => Seq()
    lines.map(_.split(':')).collectFirst { case f if f.length > 2 && f(2) == id.toString => f(0) } match
      case Some(name) => bytes(name.getBytes(StandardCharsets.UTF_8))
      case None => throwUnixException(ENOENT)

  private def checkFd(fd: Int)(using Site, Fixed): OpenFile = files.getOrElse(fd, throwUnixException(EBADF))

  override def unixInit()(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int32(0))
  override def unixGetcwd()(using site: Site, fixed: Fixed): Option[Value] = Some(pathBytes(root.cwd))
  override def unixStrerror(errno: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bytes(messages.getOrElse(int(errno), s"Unknown error ${int(errno)}").getBytes(StandardCharsets.UTF_8)))
  override def unixStat0(path: Value, attrs: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(Value.Int32(stat(pathAt(path), true, attrs)))
  override def unixLstat0(path: Value, attrs: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val errno = stat(pathAt(path), false, attrs)
    if errno != 0 then throwUnixException(errno)
    Some(void)
  override def unixFstat0(fd: Value, attrs: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val errno = stat(checkFd(int(fd)).path, true, attrs)
    if errno != 0 then throwUnixException(errno)
    Some(void)
  // F_OK (0), X_OK (1), W_OK (2), R_OK (4); the result is the errno
  override def unixAccess0(path: Value, amode: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val p = pathAt(path)
    val mode = int(amode)
    val ok = Files.exists(p) && ((mode & 4) == 0 || Files.isReadable(p)) && ((mode & 2) == 0 || Files.isWritable(p)) &&
      ((mode & 1) == 0 || Files.isExecutable(p))
    Some(Value.Int32(
      if !Files.exists(p) then ENOENT
      else if (mode & 2) != 0 && !root.writable(p) then EROFS
      else if ok then 0 else EACCES))
  override def unixRealpath0(path: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(programPathBytes(syscall(pathAt(path).toRealPath())))
  override def unixReadlink0(path: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(pathBytes(root.programTarget(syscall(Files.readSymbolicLink(pathAt(path))))))
  // the flags of open(2) on Linux
  override def unixOpen0(path: Value, flags: Value, mode: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val p = pathAt(path)
    val f = int(flags)
    val access = f & 3
    val append = (f & 0x400) != 0
    val options = Seq.empty[OpenOption] ++
      Option.when(access == 0 || (access == 2 && !append))(StandardOpenOption.READ) ++
      Option.when(access != 0)(StandardOpenOption.WRITE) ++
      Option.when((f & 0xc0) == 0xc0)(StandardOpenOption.CREATE_NEW) ++
      Option.when((f & 0xc0) == 0x40)(StandardOpenOption.CREATE) ++
      Option.when((f & 0x200) != 0)(StandardOpenOption.TRUNCATE_EXISTING) ++
      Option.when(append)(StandardOpenOption.APPEND) ++
      Option.when((f & 0x20000) != 0)(LinkOption.NOFOLLOW_LINKS) ++
      Option.when((f & 0x101000) == 0x101000)(StandardOpenOption.SYNC) ++
      Option.when((f & 0x101000) == 0x1000)(StandardOpenOption.DSYNC)
    if (f & 0x10000) != 0 && !Files.isDirectory(p) then throwUnixException(if Files.exists(p) then ENOTDIR else ENOENT)
    if access != 0 && Files.isDirectory(p) then throwUnixException(EISDIR)
    // O_TRUNC, and O_CREAT of a file that does not exist, change the file system
    if (access != 0 || (f & 0x200) != 0 || ((f & 0x40) != 0 && !Files.exists(p))) && !root.writable(p) then throwUnixException(EROFS)
    Some(Value.Int32(register(OpenFile(p, syscall(FileChannel.open(p, options*)), append))))
  override def unixClose0(fd: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if int(fd) >= 3 then
      checkFd(int(fd))
      close(int(fd))
    Some(void)
  override def unixDup(fd: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(Value.Int32(register(checkFd(int(fd)))))
  override def unixRead0(fd: Value, address: Value, n: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val read = syscall(readBytes(int(fd), int(n)))
    read.foreach(b => memory.writeMemory(address.asInt64, b))
    Some(Value.Int32(read.map(_.length).getOrElse(0)))
  override def unixWrite0(fd: Value, address: Value, n: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(Value.Int32(syscall(writeBytes(int(fd), memory.readMemory(address.asInt64, int(n))))))
  override def unixMkdir0(path: Value, mode: Value)(using site: Site, fixed: Fixed): Option[Value] =
    syscall(Files.createDirectory(writablePathAt(path)))
    Some(void)
  override def unixRmdir0(path: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val p = writablePathAt(path)
    if Files.exists(p, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS) then throwUnixException(ENOTDIR)
    syscall(Files.delete(p))
    Some(void)
  override def unixUnlink0(path: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val p = writablePathAt(path)
    if Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS) then throwUnixException(EISDIR)
    syscall(Files.delete(p))
    Some(void)
  override def unixRename0(from: Value, to: Value)(using site: Site, fixed: Fixed): Option[Value] =
    syscall(Files.move(writablePathAt(from), writablePathAt(to), StandardCopyOption.ATOMIC_MOVE))
    Some(void)
  override def unixLink0(existing: Value, newFile: Value)(using site: Site, fixed: Fixed): Option[Value] =
    // a hard link to a file outside of the root would make it writable
    syscall(Files.createLink(writablePathAt(newFile), writablePathAt(existing)))
    Some(void)
  override def unixSymlink0(target: Value, link: Value)(using site: Site, fixed: Fixed): Option[Value] =
    syscall(Files.createSymbolicLink(writablePathAt(link), root.hostTarget(stringAt(target))))
    Some(void)
  override def unixChmod0(path: Value, mode: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val bits = Seq(PosixFilePermission.OTHERS_EXECUTE, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_READ,
      PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_READ,
      PosixFilePermission.OWNER_EXECUTE, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_READ)
    syscall(Files.setPosixFilePermissions(writablePathAt(path), bits.zipWithIndex.collect { case (perm, i) if (int(mode) & (1 << i)) != 0 => perm }.toSet.asJava))
    Some(void)
  // the times are in microseconds
  override def unixUtimes0(path: Value, atime: Value, mtime: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val p = writablePathAt(path)
    syscall:
      Files.setAttribute(p, "lastAccessTime", FileTime.from(atime.asInt64, java.util.concurrent.TimeUnit.MICROSECONDS))
      Files.setAttribute(p, "lastModifiedTime", FileTime.from(mtime.asInt64, java.util.concurrent.TimeUnit.MICROSECONDS))
    Some(void)
  override def unixOpendir0(path: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(opendir(pathAt(path)))
  override def unixFdopendir(fd: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val dir = opendir(checkFd(int(fd)).path)
    close(int(fd))
    Some(dir)
  override def unixReaddir0(dir: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val names = directories.getOrElse(dir.asInt64, throwUnixException(EBADF))
    Some(if names.hasNext then bytes(names.next().getBytes(StandardCharsets.UTF_8)) else nullValue)
  override def unixClosedir(dir: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if directories.remove(dir.asInt64).isEmpty then throwUnixException(EBADF)
    Some(void)
  override def unixGetpwuid(uid: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(nameOf("/etc/passwd", int(uid)))
  override def unixGetgrgid(gid: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(nameOf("/etc/group", int(gid)))
  override def linuxInit()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def linuxPosixFadvise(fd: Value, offset: Value, len: Value, advice: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int32(0))

  // -------------------------------------------------------------------------------------------------------------
  // sun.nio.ch: IOUtil, the file dispatcher, NativeThread

  override def ioUtilInitIDs()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def ioUtilIovMax()(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int32(1024))
  override def ioUtilWritevMax()(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(Int.MaxValue))
  override def ioUtilFdLimit()(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int32(1 << 20))
  override def ioUtilFdVal(fdObj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int32(fdOf(fdObj)))
  override def ioUtilSetfdVal(fdObj: Value, fd: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(fdObj) then throwNPE
    writeField(fdObj, FdField, fd)
    Some(void)
  override def ioUtilConfigureBlocking(fdObj: Value, blocking: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)

  // the dispatcher reads into and writes from off-heap memory; the result of a read at the end of the file is -1
  // (IOStatus.EOF)
  private def dispatchRead(fdObj: Value, address: Value, len: Value, position: Option[Long])(using Site): Value =
    readBytes(fdOf(fdObj), int(len), position) match
      case None => Value.Int32(-1)
      case Some(read) =>
        memory.writeMemory(address.asInt64, read)
        Value.Int32(read.length)

  override def fileDispatcherRead0(fdObj: Value, address: Value, len: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(dispatchRead(fdObj, address, len, None))
  override def fileDispatcherPread0(fdObj: Value, address: Value, len: Value, position: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(dispatchRead(fdObj, address, len, Some(position.asInt64)))
  override def fileDispatcherWrite0(fdObj: Value, address: Value, len: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(Value.Int32(writeBytes(fdOf(fdObj), memory.readMemory(address.asInt64, int(len)))))
  override def fileDispatcherPwrite0(fdObj: Value, address: Value, len: Value, position: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(Value.Int32(writeBytes(fdOf(fdObj), memory.readMemory(address.asInt64, int(len)), Some(position.asInt64))))
  // a negative offset asks for the position
  override def fileDispatcherSeek0(fdObj: Value, offset: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val f = openFile(fdOf(fdObj))
    if offset.asInt64 >= 0 then hostIO(f.channel.position(offset.asInt64))
    Some(Value.Int64(hostIO(f.channel.position)))
  override def fileDispatcherSize0(fdObj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(size(fdOf(fdObj))))
  override def fileDispatcherTruncate0(fdObj: Value, size: Value)(using site: Site, fixed: Fixed): Option[Value] =
    hostIO(openFile(fdOf(fdObj)).channel.truncate(size.asInt64))
    Some(Value.Int32(0))
  override def fileDispatcherForce0(fdObj: Value, metaData: Value)(using site: Site, fixed: Fixed): Option[Value] =
    hostIO(openFile(fdOf(fdObj)).channel.force(int(metaData) != 0))
    Some(Value.Int32(0))
  // a single process holds every lock (FileDispatcher.LOCKED)
  override def fileDispatcherLock0(fdObj: Value, blocking: Value, pos: Value, size: Value, shared: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(Value.Int32(0))
  override def fileDispatcherRelease0(fdObj: Value, pos: Value, size: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def fileDispatcherCloseIntFD(fd: Value)(using site: Site, fixed: Fixed): Option[Value] =
    close(int(fd))
    Some(void)
  override def fileDispatcherAllocationGranularity0()(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(4096))
  override def fileDispatcherInit0()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def unixDispatcherInit()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def unixDispatcherClose0(fdObj: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val fd = fdOf(fdObj)
    if fd >= 3 then close(fd)
    Some(void)
  override def unixDispatcherPreClose0(fdObj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  // the interpreter has no native threads to signal (0 is not a native thread, see NativeThread.isNativeThread)
  override def nativeThreadInit()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def nativeThreadCurrent0()(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(0))
  override def nativeThreadSignal0(tid: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def nativeThreadSupportPendingSignals0()(using site: Site, fixed: Fixed): Option[Value] = Some(bool(false))

object ConcreteFileSystemModel:
  // the parent's end of a pipe to a child process: the host stream that reads from the child's output or writes to
  // its input. A pipe that the parent passes on to another child (a pipeline) is owned by the host thread that copies
  // the data (transferred), closing its file descriptor does not close the stream.
  class Pipe(val in: Option[java.io.InputStream], val out: Option[java.io.OutputStream]):
    var transferred = false
