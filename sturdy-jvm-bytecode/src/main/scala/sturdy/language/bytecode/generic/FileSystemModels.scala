package sturdy.language.bytecode.generic

import org.opalj.br.analyses.Project
import sturdy.language.bytecode.abstractions.Site

import java.net.URL

// The interface of the models of the natives of the file system, in the style of JDKModels: one operation for each
// modeled JDK method, whose default (None) means that the method has its own semantics in the instance. It covers
//   - java.io: the file system (UnixFileSystem, whose receiver is the file system object), file descriptors and the
//     file streams (FileInputStream, FileOutputStream, RandomAccessFile, whose receiver is the stream),
//   - sun.nio.fs: the system calls of the NIO file system (UnixNativeDispatcher, LinuxNativeDispatcher), which get
//     paths as addresses of NUL-terminated strings in off-heap memory and report errors as UnixExceptions,
//   - sun.nio.ch: the file channels (IOUtil, UnixFileDispatcherImpl, UnixDispatcher, NativeThread), which read and
//     write off-heap memory.
// File descriptors are ints (the field fd of java.io.FileDescriptor). The concrete interpreter implements the
// interface with a root directory of the host, by default a temporary directory, in which the program reads and writes
// its files (ConcreteFileSystemModel, ConcreteFileSystemRoot); the analysis does not know the file system
// (ConstantFileSystemModel).
abstract class FileSystemModels[V](modelProject: Project[URL]) extends MethodModels[V](modelProject):
  import MethodModels.*

  // java.io.UnixFileSystem
  def unixFileSystemInitIDs()(using Site, Fixed): Option[V] = None
  def unixFileSystemCanonicalize0(fs: V, path: V)(using Site, Fixed): Option[V] = None
  def unixFileSystemGetBooleanAttributes0(fs: V, file: V)(using Site, Fixed): Option[V] = None
  def unixFileSystemCheckAccess0(fs: V, file: V, access: V)(using Site, Fixed): Option[V] = None
  def unixFileSystemGetLastModifiedTime0(fs: V, file: V)(using Site, Fixed): Option[V] = None
  def unixFileSystemGetLength0(fs: V, file: V)(using Site, Fixed): Option[V] = None
  def unixFileSystemSetPermission0(fs: V, file: V, access: V, enable: V, ownerOnly: V)(using Site, Fixed): Option[V] = None
  def unixFileSystemCreateFileExclusively0(fs: V, path: V)(using Site, Fixed): Option[V] = None
  def unixFileSystemDelete0(fs: V, file: V)(using Site, Fixed): Option[V] = None
  def unixFileSystemList0(fs: V, file: V)(using Site, Fixed): Option[V] = None
  def unixFileSystemCreateDirectory0(fs: V, file: V)(using Site, Fixed): Option[V] = None
  def unixFileSystemRename0(fs: V, from: V, to: V)(using Site, Fixed): Option[V] = None
  def unixFileSystemSetLastModifiedTime0(fs: V, file: V, time: V)(using Site, Fixed): Option[V] = None
  def unixFileSystemSetReadOnly0(fs: V, file: V)(using Site, Fixed): Option[V] = None
  def unixFileSystemGetSpace0(fs: V, file: V, t: V)(using Site, Fixed): Option[V] = None
  def unixFileSystemGetNameMax0(fs: V, path: V)(using Site, Fixed): Option[V] = None

  // java.io.FileDescriptor
  def fileDescriptorInitIDs()(using Site, Fixed): Option[V] = None
  def fileDescriptorGetHandle(fd: V)(using Site, Fixed): Option[V] = None
  def fileDescriptorGetAppend(fd: V)(using Site, Fixed): Option[V] = None
  def fileDescriptorClose0(fdObj: V)(using Site, Fixed): Option[V] = None
  def fileDescriptorSync0(fdObj: V)(using Site, Fixed): Option[V] = None

  // java.io.FileInputStream, FileOutputStream and RandomAccessFile (the receiver is the stream)
  def fileInputStreamInitIDs()(using Site, Fixed): Option[V] = None
  def fileInputStreamOpen0(in: V, name: V)(using Site, Fixed): Option[V] = None
  def fileInputStreamRead0(in: V)(using Site, Fixed): Option[V] = None
  def fileInputStreamReadBytes(in: V, b: V, off: V, len: V)(using Site, Fixed): Option[V] = None
  def fileInputStreamLength0(in: V)(using Site, Fixed): Option[V] = None
  def fileInputStreamPosition0(in: V)(using Site, Fixed): Option[V] = None
  def fileInputStreamSkip0(in: V, n: V)(using Site, Fixed): Option[V] = None
  def fileInputStreamAvailable0(in: V)(using Site, Fixed): Option[V] = None
  def fileOutputStreamInitIDs()(using Site, Fixed): Option[V] = None
  def fileOutputStreamOpen0(out: V, name: V, append: V)(using Site, Fixed): Option[V] = None
  def fileOutputStreamWrite(out: V, b: V, append: V)(using Site, Fixed): Option[V] = None
  def fileOutputStreamWriteBytes(out: V, b: V, off: V, len: V, append: V)(using Site, Fixed): Option[V] = None
  def randomAccessFileInitIDs()(using Site, Fixed): Option[V] = None
  def randomAccessFileOpen0(raf: V, name: V, mode: V)(using Site, Fixed): Option[V] = None
  def randomAccessFileRead0(raf: V)(using Site, Fixed): Option[V] = None
  def randomAccessFileReadBytes0(raf: V, b: V, off: V, len: V)(using Site, Fixed): Option[V] = None
  def randomAccessFileWrite0(raf: V, b: V)(using Site, Fixed): Option[V] = None
  def randomAccessFileWriteBytes0(raf: V, b: V, off: V, len: V)(using Site, Fixed): Option[V] = None
  def randomAccessFileGetFilePointer(raf: V)(using Site, Fixed): Option[V] = None
  def randomAccessFileSeek0(raf: V, pos: V)(using Site, Fixed): Option[V] = None
  def randomAccessFileLength0(raf: V)(using Site, Fixed): Option[V] = None
  def randomAccessFileSetLength0(raf: V, length: V)(using Site, Fixed): Option[V] = None

  // sun.nio.fs.UnixNativeDispatcher and LinuxNativeDispatcher (paths are addresses of NUL-terminated strings)
  def unixInit()(using Site, Fixed): Option[V] = None
  def unixGetcwd()(using Site, Fixed): Option[V] = None
  def unixStrerror(errno: V)(using Site, Fixed): Option[V] = None
  def unixStat0(path: V, attrs: V)(using Site, Fixed): Option[V] = None
  def unixLstat0(path: V, attrs: V)(using Site, Fixed): Option[V] = None
  def unixFstat0(fd: V, attrs: V)(using Site, Fixed): Option[V] = None
  def unixAccess0(path: V, amode: V)(using Site, Fixed): Option[V] = None
  def unixRealpath0(path: V)(using Site, Fixed): Option[V] = None
  def unixReadlink0(path: V)(using Site, Fixed): Option[V] = None
  def unixOpen0(path: V, flags: V, mode: V)(using Site, Fixed): Option[V] = None
  def unixClose0(fd: V)(using Site, Fixed): Option[V] = None
  def unixDup(fd: V)(using Site, Fixed): Option[V] = None
  def unixRead0(fd: V, address: V, n: V)(using Site, Fixed): Option[V] = None
  def unixWrite0(fd: V, address: V, n: V)(using Site, Fixed): Option[V] = None
  def unixMkdir0(path: V, mode: V)(using Site, Fixed): Option[V] = None
  def unixRmdir0(path: V)(using Site, Fixed): Option[V] = None
  def unixUnlink0(path: V)(using Site, Fixed): Option[V] = None
  def unixRename0(from: V, to: V)(using Site, Fixed): Option[V] = None
  def unixLink0(existing: V, newFile: V)(using Site, Fixed): Option[V] = None
  def unixSymlink0(target: V, link: V)(using Site, Fixed): Option[V] = None
  def unixChmod0(path: V, mode: V)(using Site, Fixed): Option[V] = None
  def unixUtimes0(path: V, atime: V, mtime: V)(using Site, Fixed): Option[V] = None
  def unixOpendir0(path: V)(using Site, Fixed): Option[V] = None
  def unixFdopendir(fd: V)(using Site, Fixed): Option[V] = None
  def unixReaddir0(dir: V)(using Site, Fixed): Option[V] = None
  def unixClosedir(dir: V)(using Site, Fixed): Option[V] = None
  def unixGetpwuid(uid: V)(using Site, Fixed): Option[V] = None
  def unixGetgrgid(gid: V)(using Site, Fixed): Option[V] = None
  def linuxInit()(using Site, Fixed): Option[V] = None
  def linuxPosixFadvise(fd: V, offset: V, len: V, advice: V)(using Site, Fixed): Option[V] = None

  // sun.nio.ch: IOUtil, the file dispatcher (the file descriptor is a java.io.FileDescriptor), NativeThread
  def ioUtilInitIDs()(using Site, Fixed): Option[V] = None
  def ioUtilIovMax()(using Site, Fixed): Option[V] = None
  def ioUtilWritevMax()(using Site, Fixed): Option[V] = None
  def ioUtilFdLimit()(using Site, Fixed): Option[V] = None
  def ioUtilFdVal(fdObj: V)(using Site, Fixed): Option[V] = None
  def ioUtilSetfdVal(fdObj: V, fd: V)(using Site, Fixed): Option[V] = None
  def ioUtilConfigureBlocking(fdObj: V, blocking: V)(using Site, Fixed): Option[V] = None
  def fileDispatcherRead0(fdObj: V, address: V, len: V)(using Site, Fixed): Option[V] = None
  def fileDispatcherPread0(fdObj: V, address: V, len: V, position: V)(using Site, Fixed): Option[V] = None
  def fileDispatcherWrite0(fdObj: V, address: V, len: V)(using Site, Fixed): Option[V] = None
  def fileDispatcherPwrite0(fdObj: V, address: V, len: V, position: V)(using Site, Fixed): Option[V] = None
  def fileDispatcherSeek0(fdObj: V, offset: V)(using Site, Fixed): Option[V] = None
  def fileDispatcherSize0(fdObj: V)(using Site, Fixed): Option[V] = None
  def fileDispatcherTruncate0(fdObj: V, size: V)(using Site, Fixed): Option[V] = None
  def fileDispatcherForce0(fdObj: V, metaData: V)(using Site, Fixed): Option[V] = None
  def fileDispatcherLock0(fdObj: V, blocking: V, pos: V, size: V, shared: V)(using Site, Fixed): Option[V] = None
  def fileDispatcherRelease0(fdObj: V, pos: V, size: V)(using Site, Fixed): Option[V] = None
  def fileDispatcherCloseIntFD(fd: V)(using Site, Fixed): Option[V] = None
  def fileDispatcherAllocationGranularity0()(using Site, Fixed): Option[V] = None
  def fileDispatcherInit0()(using Site, Fixed): Option[V] = None
  def unixDispatcherInit()(using Site, Fixed): Option[V] = None
  def unixDispatcherClose0(fdObj: V)(using Site, Fixed): Option[V] = None
  def unixDispatcherPreClose0(fdObj: V)(using Site, Fixed): Option[V] = None
  def nativeThreadInit()(using Site, Fixed): Option[V] = None
  def nativeThreadCurrent0()(using Site, Fixed): Option[V] = None
  def nativeThreadSignal0(tid: V)(using Site, Fixed): Option[V] = None
  def nativeThreadSupportPendingSignals0()(using Site, Fixed): Option[V] = None

  private val FileD = "Ljava/io/File;"
  private val FD = "Ljava/io/FileDescriptor;"
  private val Attrs = "Lsun/nio/fs/UnixFileAttributes;"
  private val UFS = "java/io/UnixFileSystem"
  private val UND = "sun/nio/fs/UnixNativeDispatcher"
  private val Disp = "sun/nio/ch/UnixFileDispatcherImpl"

  protected lazy val methodOps: Map[String, Op] = Map(
    op(s"$UFS.initIDs()V")(_ => unixFileSystemInitIDs()),
    op(s"$UFS.canonicalize0($Str)$Str")(a => unixFileSystemCanonicalize0(a(0), a(1))),
    op(s"$UFS.getBooleanAttributes0($FileD)I")(a => unixFileSystemGetBooleanAttributes0(a(0), a(1))),
    op(s"$UFS.checkAccess0(${FileD}I)Z")(a => unixFileSystemCheckAccess0(a(0), a(1), a(2))),
    op(s"$UFS.getLastModifiedTime0($FileD)J")(a => unixFileSystemGetLastModifiedTime0(a(0), a(1))),
    op(s"$UFS.getLength0($FileD)J")(a => unixFileSystemGetLength0(a(0), a(1))),
    op(s"$UFS.setPermission0(${FileD}IZZ)Z")(a => unixFileSystemSetPermission0(a(0), a(1), a(2), a(3), a(4))),
    op(s"$UFS.createFileExclusively0($Str)Z")(a => unixFileSystemCreateFileExclusively0(a(0), a(1))),
    op(s"$UFS.delete0($FileD)Z")(a => unixFileSystemDelete0(a(0), a(1))),
    op(s"$UFS.list0($FileD)[$Str")(a => unixFileSystemList0(a(0), a(1))),
    op(s"$UFS.createDirectory0($FileD)Z")(a => unixFileSystemCreateDirectory0(a(0), a(1))),
    op(s"$UFS.rename0($FileD$FileD)Z")(a => unixFileSystemRename0(a(0), a(1), a(2))),
    op(s"$UFS.setLastModifiedTime0(${FileD}J)Z")(a => unixFileSystemSetLastModifiedTime0(a(0), a(1), a(2))),
    op(s"$UFS.setReadOnly0($FileD)Z")(a => unixFileSystemSetReadOnly0(a(0), a(1))),
    op(s"$UFS.getSpace0(${FileD}I)J")(a => unixFileSystemGetSpace0(a(0), a(1), a(2))),
    op(s"$UFS.getNameMax0($Str)J")(a => unixFileSystemGetNameMax0(a(0), a(1))),

    op(s"java/io/FileDescriptor.initIDs()V")(_ => fileDescriptorInitIDs()),
    op(s"java/io/FileDescriptor.getHandle(I)J")(a => fileDescriptorGetHandle(a(0))),
    op(s"java/io/FileDescriptor.getAppend(I)Z")(a => fileDescriptorGetAppend(a(0))),
    op(s"java/io/FileDescriptor.close0()V")(a => fileDescriptorClose0(a(0))),
    op(s"java/io/FileDescriptor.sync0()V")(a => fileDescriptorSync0(a(0))),

    op(s"java/io/FileInputStream.initIDs()V")(_ => fileInputStreamInitIDs()),
    op(s"java/io/FileInputStream.open0($Str)V")(a => fileInputStreamOpen0(a(0), a(1))),
    op(s"java/io/FileInputStream.read0()I")(a => fileInputStreamRead0(a(0))),
    op(s"java/io/FileInputStream.readBytes([BII)I")(a => fileInputStreamReadBytes(a(0), a(1), a(2), a(3))),
    op(s"java/io/FileInputStream.length0()J")(a => fileInputStreamLength0(a(0))),
    op(s"java/io/FileInputStream.position0()J")(a => fileInputStreamPosition0(a(0))),
    op(s"java/io/FileInputStream.skip0(J)J")(a => fileInputStreamSkip0(a(0), a(1))),
    op(s"java/io/FileInputStream.available0()I")(a => fileInputStreamAvailable0(a(0))),
    op(s"java/io/FileOutputStream.initIDs()V")(_ => fileOutputStreamInitIDs()),
    op(s"java/io/FileOutputStream.open0(${Str}Z)V")(a => fileOutputStreamOpen0(a(0), a(1), a(2))),
    op(s"java/io/FileOutputStream.write(IZ)V")(a => fileOutputStreamWrite(a(0), a(1), a(2))),
    op(s"java/io/FileOutputStream.writeBytes([BIIZ)V")(a => fileOutputStreamWriteBytes(a(0), a(1), a(2), a(3), a(4))),
    op(s"java/io/RandomAccessFile.initIDs()V")(_ => randomAccessFileInitIDs()),
    op(s"java/io/RandomAccessFile.open0(${Str}I)V")(a => randomAccessFileOpen0(a(0), a(1), a(2))),
    op(s"java/io/RandomAccessFile.read0()I")(a => randomAccessFileRead0(a(0))),
    op(s"java/io/RandomAccessFile.readBytes0([BII)I")(a => randomAccessFileReadBytes0(a(0), a(1), a(2), a(3))),
    op(s"java/io/RandomAccessFile.write0(I)V")(a => randomAccessFileWrite0(a(0), a(1))),
    op(s"java/io/RandomAccessFile.writeBytes0([BII)V")(a => randomAccessFileWriteBytes0(a(0), a(1), a(2), a(3))),
    op(s"java/io/RandomAccessFile.getFilePointer()J")(a => randomAccessFileGetFilePointer(a(0))),
    op(s"java/io/RandomAccessFile.seek0(J)V")(a => randomAccessFileSeek0(a(0), a(1))),
    op(s"java/io/RandomAccessFile.length0()J")(a => randomAccessFileLength0(a(0))),
    op(s"java/io/RandomAccessFile.setLength0(J)V")(a => randomAccessFileSetLength0(a(0), a(1))),

    op(s"$UND.init()I")(_ => unixInit()),
    op(s"$UND.getcwd()[B")(_ => unixGetcwd()),
    op(s"$UND.strerror(I)[B")(a => unixStrerror(a(0))),
    op(s"$UND.stat0(J$Attrs)I")(a => unixStat0(a(0), a(1))),
    op(s"$UND.lstat0(J$Attrs)V")(a => unixLstat0(a(0), a(1))),
    op(s"$UND.fstat0(I$Attrs)V")(a => unixFstat0(a(0), a(1))),
    op(s"$UND.access0(JI)I")(a => unixAccess0(a(0), a(1))),
    op(s"$UND.realpath0(J)[B")(a => unixRealpath0(a(0))),
    op(s"$UND.readlink0(J)[B")(a => unixReadlink0(a(0))),
    op(s"$UND.open0(JII)I")(a => unixOpen0(a(0), a(1), a(2))),
    op(s"$UND.close0(I)V")(a => unixClose0(a(0))),
    op(s"$UND.dup(I)I")(a => unixDup(a(0))),
    op(s"$UND.read0(IJI)I")(a => unixRead0(a(0), a(1), a(2))),
    op(s"$UND.write0(IJI)I")(a => unixWrite0(a(0), a(1), a(2))),
    op(s"$UND.mkdir0(JI)V")(a => unixMkdir0(a(0), a(1))),
    op(s"$UND.rmdir0(J)V")(a => unixRmdir0(a(0))),
    op(s"$UND.unlink0(J)V")(a => unixUnlink0(a(0))),
    op(s"$UND.rename0(JJ)V")(a => unixRename0(a(0), a(1))),
    op(s"$UND.link0(JJ)V")(a => unixLink0(a(0), a(1))),
    op(s"$UND.symlink0(JJ)V")(a => unixSymlink0(a(0), a(1))),
    op(s"$UND.chmod0(JI)V")(a => unixChmod0(a(0), a(1))),
    op(s"$UND.utimes0(JJJ)V")(a => unixUtimes0(a(0), a(1), a(2))),
    op(s"$UND.opendir0(J)J")(a => unixOpendir0(a(0))),
    op(s"$UND.fdopendir(I)J")(a => unixFdopendir(a(0))),
    op(s"$UND.readdir0(J)[B")(a => unixReaddir0(a(0))),
    op(s"$UND.closedir(J)V")(a => unixClosedir(a(0))),
    op(s"$UND.getpwuid(I)[B")(a => unixGetpwuid(a(0))),
    op(s"$UND.getgrgid(I)[B")(a => unixGetgrgid(a(0))),
    op(s"sun/nio/fs/LinuxNativeDispatcher.init()V")(_ => linuxInit()),
    op(s"sun/nio/fs/LinuxNativeDispatcher.posix_fadvise(IJJI)I")(a => linuxPosixFadvise(a(0), a(1), a(2), a(3))),

    op(s"sun/nio/ch/IOUtil.initIDs()V")(_ => ioUtilInitIDs()),
    op(s"sun/nio/ch/IOUtil.iovMax()I")(_ => ioUtilIovMax()),
    op(s"sun/nio/ch/IOUtil.writevMax()J")(_ => ioUtilWritevMax()),
    op(s"sun/nio/ch/IOUtil.fdLimit()I")(_ => ioUtilFdLimit()),
    op(s"sun/nio/ch/IOUtil.fdVal($FD)I")(a => ioUtilFdVal(a(0))),
    op(s"sun/nio/ch/IOUtil.setfdVal(${FD}I)V")(a => ioUtilSetfdVal(a(0), a(1))),
    op(s"sun/nio/ch/IOUtil.configureBlocking(${FD}Z)V")(a => ioUtilConfigureBlocking(a(0), a(1))),
    op(s"$Disp.read0(${FD}JI)I")(a => fileDispatcherRead0(a(0), a(1), a(2))),
    op(s"$Disp.pread0(${FD}JIJ)I")(a => fileDispatcherPread0(a(0), a(1), a(2), a(3))),
    op(s"$Disp.write0(${FD}JI)I")(a => fileDispatcherWrite0(a(0), a(1), a(2))),
    op(s"$Disp.pwrite0(${FD}JIJ)I")(a => fileDispatcherPwrite0(a(0), a(1), a(2), a(3))),
    op(s"$Disp.seek0(${FD}J)J")(a => fileDispatcherSeek0(a(0), a(1))),
    op(s"$Disp.size0($FD)J")(a => fileDispatcherSize0(a(0))),
    op(s"$Disp.truncate0(${FD}J)I")(a => fileDispatcherTruncate0(a(0), a(1))),
    op(s"$Disp.force0(${FD}Z)I")(a => fileDispatcherForce0(a(0), a(1))),
    op(s"$Disp.lock0(${FD}ZJJZ)I")(a => fileDispatcherLock0(a(0), a(1), a(2), a(3), a(4))),
    op(s"$Disp.release0(${FD}JJ)V")(a => fileDispatcherRelease0(a(0), a(1), a(2))),
    op(s"$Disp.closeIntFD(I)V")(a => fileDispatcherCloseIntFD(a(0))),
    op(s"$Disp.allocationGranularity0()J")(_ => fileDispatcherAllocationGranularity0()),
    op(s"sun/nio/ch/FileDispatcherImpl.init0()V")(_ => fileDispatcherInit0()),
    op(s"sun/nio/ch/UnixDispatcher.init()V")(_ => unixDispatcherInit()),
    op(s"sun/nio/ch/UnixDispatcher.close0($FD)V")(a => unixDispatcherClose0(a(0))),
    op(s"sun/nio/ch/UnixDispatcher.preClose0($FD)V")(a => unixDispatcherPreClose0(a(0))),
    op(s"sun/nio/ch/NativeThread.init()V")(_ => nativeThreadInit()),
    op(s"sun/nio/ch/NativeThread.current0()J")(_ => nativeThreadCurrent0()),
    op(s"sun/nio/ch/NativeThread.signal0(J)V")(a => nativeThreadSignal0(a(0))),
    op(s"sun/nio/ch/NativeThread.supportPendingSignals0()Z")(_ => nativeThreadSupportPendingSignals0()),
  )
