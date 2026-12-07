package sturdy.language.bytecode.concrete

import org.opalj.br.*
import sturdy.language.bytecode.abstractions.Site
import sturdy.language.bytecode.concrete.ConcreteInterpreter.Value
import sturdy.language.bytecode.generic.MethodModels.Fixed

import java.io.{File, IOException, InputStream, OutputStream}
import java.lang.ProcessBuilder.Redirect
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

// The child processes of the program in the concrete interpreter (java.lang.ProcessImpl on Unix): they are processes
// of the host, which run in the working directory in the root of the program's file system (ConcreteFileSystemRoot),
// but see the file system of the host.
//
// ProcessImpl.forkAndExec starts the process with the host's ProcessBuilder. The file descriptors fds of the child's
// standard streams are -1 for a pipe to the parent, 0, 1 or 2 to inherit the parent's stream, or a file descriptor of
// the interpreter's table (a file of a redirect, or the parent's end of the pipe from the previous process of a
// pipeline). For each pipe, the native stores the parent's end in fds, as a file descriptor of the interpreter's table
// (ConcreteFileSystemModel.Pipe). The interpreter's standard input is empty; the output of a child that inherits the
// standard output or error is collected and appended to the interpreter's output buffers when the child exits. A
// pipe that the parent passes to the next process of a pipeline is copied by a host thread.
//
// The JDK waits for the exit of a child in a daemon thread (ProcessHandleImpl.completion), which the interpreter does
// not run (see ConcreteJDKModels.threadStart0). Instead, completion returns a future that the interpreter completes
// with the exit value when the program waits (Object.wait, LockSupport.park) or sleeps (Thread.sleep) after the
// process has exited. A program that waits without a timeout while a child runs waits for the next child to exit.
class ConcreteProcesses(natives: ConcreteJDKModels):
  import natives.*
  import natives.interp.{createObject, ensureInitialization, throwClassWithMessage}

  private given sturdy.effect.failure.Failure = natives.interp.failure

  private val CompletableFutureClass = ClassType("java/util/concurrent/CompletableFuture")

  // a process that the program waits for: the host process (or, for processes that are not children, its handle), the
  // futures to complete, and the threads that copy the output that the child inherits
  private class Waiting(val handle: ProcessHandle, val process: Option[Process]):
    val futures = mutable.ListBuffer[Value]()
    val collectors = mutable.ListBuffer[(Thread, StringBuffer, Boolean)]()

  private val children = mutable.Map[Long, Waiting]()
  private val pending = mutable.LinkedHashMap[Long, Waiting]()

  private def cString(bytes: Value): String =
    String(arrayElements(bytes).map(b => int(b).toByte).takeWhile(_ != 0).toArray)

  // the null-terminated strings of a block
  private def strings(block: Value, count: Int): Seq[String] =
    if isNull(block) then Seq()
    else
      val bytes = arrayElements(block).map(b => int(b).toByte).toArray
      val result = mutable.ListBuffer[String]()
      var start = 0
      for i <- bytes.indices if result.size < count && bytes(i) == 0 do
        result += String(bytes, start, i - start)
        start = i + 1
      result.toList

  def forkAndExec(prog: Value, argBlock: Value, argc: Value, envBlock: Value, envc: Value, dir: Value, fds: Value,
                  redirectErrorStream: Value)(using site: Site, fixed: Fixed): Value =
    val command = cString(prog) +: strings(argBlock, int(argc))
    val builder = ProcessBuilder(command.asJava)
    if !isNull(envBlock) then
      val env = builder.environment()
      env.clear()
      strings(envBlock, int(envc)).foreach: entry =>
        entry.split("=", 2) match
          case Array(k, v) => env.put(k, v)
          case _ => ()
    // the working directory of the child is in the file system of the program (ConcreteFileSystemRoot)
    builder.directory(fileSystem.root.host(if isNull(dir) then fileSystem.root.cwd.toString else cString(dir)).toFile)
    val std = arrayElements(fds).map(int)
    // the pipes from the previous processes of a pipeline (copied into the child's standard input)
    var inputPipe: Option[InputStream] = None
    val devNull = Redirect.from(File("/dev/null"))
    def pipedInput(fd: Int): Option[Redirect] = fileSystem.pipeOf(fd).flatMap(_.in).map: in =>
      fileSystem.pipeOf(fd).get.transferred = true
      inputPipe = Some(in)
      Redirect.PIPE
    builder.redirectInput(std(0) match
      case -1 => Redirect.PIPE
      case 0 => devNull
      case fd => fileSystem.pathOf(fd).map(p => Redirect.from(p.toFile)).orElse(pipedInput(fd)).getOrElse(devNull))
    def output(fd: Int): Redirect = fd match
      case -1 | 1 | 2 => Redirect.PIPE
      case fd => fileSystem.pathOf(fd).map(p => Redirect.appendTo(p.toFile)).getOrElse(Redirect.DISCARD)
    builder.redirectOutput(output(std(1)))
    val mergeErr = int(redirectErrorStream) != 0
    if mergeErr then builder.redirectErrorStream(true) else builder.redirectError(output(std(2)))
    val process =
      try builder.start()
      catch case e: IOException =>
        // the message of the native (error=..., ...), which ProcessImpl wraps
        val message = Option(e.getCause).map(_.getMessage).getOrElse(e.getMessage)
        throwClassWithMessage(ClassType("java/io/IOException"), message)
    val waiting = Waiting(process.toHandle, Some(process))
    children(process.pid) = waiting
    // the parent's ends of the pipes, and the collectors of the inherited output
    def set(i: Int, v: Int): Unit = natives.interp.arrayOps.set(site)(fds, Value.Int32(i), Value.Int32(v))
    std(0) match
      case -1 => set(0, fileSystem.registerPipe(ConcreteFileSystemModel.Pipe(None, Some(process.getOutputStream))))
      case _ =>
        set(0, -1)
        inputPipe match
          case Some(in) => copy(in, process.getOutputStream)
          case None => process.getOutputStream.close()
    def outputPipe(i: Int, in: InputStream): Unit = std(i) match
      case -1 => set(i, fileSystem.registerPipe(ConcreteFileSystemModel.Pipe(Some(in), None)))
      case 1 | 2 =>
        set(i, -1)
        waiting.collectors += collect(in, std(i) == 1)
      case _ =>
        set(i, -1)
        in.close()
    outputPipe(1, process.getInputStream)
    if mergeErr then set(2, -1) else outputPipe(2, process.getErrorStream)
    Value.Int32(process.pid.toInt)

  // copies the stream in a host thread (the pipe between two processes of a pipeline)
  private def copy(in: InputStream, out: OutputStream): Unit =
    val t = Thread((() =>
      try in.transferTo(out)
      catch case _: IOException => ()
      finally
        try in.close() catch case _: IOException => ()
        try out.close() catch case _: IOException => ()): Runnable)
    t.setDaemon(true)
    t.start()

  // collects the output of the child in a host thread
  private def collect(in: InputStream, stdout: Boolean): (Thread, StringBuffer, Boolean) =
    val buffer = StringBuffer()
    val t = Thread((() =>
      try buffer.append(String(in.readAllBytes()))
      catch case _: IOException => ()): Runnable)
    t.setDaemon(true)
    t.start()
    (t, buffer, stdout)

  // ProcessHandleImpl.completion: a future that the interpreter completes when the process has exited
  def completion(pid: Long)(using site: Site, fixed: Fixed): Value =
    val waiting = pending.getOrElseUpdate(pid, children.getOrElse(pid,
      Waiting(ProcessHandle.of(pid).orElse(null), None)))
    val future = createObject(CompletableFutureClass)
    val init = findMethod(CompletableFutureClass, "<init>", "()V")
    ensureInitialization(init)(CompletableFutureClass)
    natives.interp.invoke(init, Seq(future))
    waiting.futures += future
    // a process that is not alive (or does not exist) completes right away
    if waiting.handle == null || !waiting.handle.isAlive then complete(pid)
    future

  def destroy(pid: Long, startTime: Long, force: Boolean): Boolean =
    val handle = children.get(pid).map(_.handle).orElse(ProcessHandle.of(pid).map(Option(_)).orElse(None))
    handle.exists: h =>
      val start = h.info.startInstant.map[Long](_.toEpochMilli).orElse(0L)
      (startTime == 0 || start == 0 || start == startTime) && (if force then h.destroyForcibly() else h.destroy())

  // completes the futures of the processes that have exited, returns whether there were any
  def completeExited()(using Site, Fixed): Boolean =
    val exited = pending.filter((_, w) => w.handle == null || !w.handle.isAlive).keys.toSeq
    exited.foreach(complete)
    exited.nonEmpty

  // waits for a process to exit (at most the given milliseconds, unbounded if 0) and completes its futures
  def waitForExit(millis: Long)(using Site, Fixed): Unit =
    if pending.isEmpty then return
    val deadline = System.currentTimeMillis + millis
    while !completeExited() && (millis == 0 || System.currentTimeMillis < deadline) do
      Thread.sleep(if millis == 0 then 5 else math.max(0, math.min(5, deadline - System.currentTimeMillis)))

  def hasPending: Boolean = pending.nonEmpty

  private def complete(pid: Long)(using site: Site, fixed: Fixed): Unit =
    pending.remove(pid).foreach: waiting =>
      // the exit value of a child (128 + the signal if a signal terminated it, as ProcessHandleImpl), 0 otherwise
      val exitValue = waiting.process.map(_.waitFor()).getOrElse(0)
      waiting.collectors.foreach: (t, buffer, stdout) =>
        t.join()
        (if stdout then natives.interp.stdout else natives.interp.stderr).append(buffer.toString)
      waiting.collectors.clear()
      val complete = findMethod(CompletableFutureClass, "complete", "(Ljava/lang/Object;)Z")
      waiting.futures.foreach(f => natives.interp.invoke(complete, Seq(f, box(IntegerType, Value.Int32(exitValue)))))
