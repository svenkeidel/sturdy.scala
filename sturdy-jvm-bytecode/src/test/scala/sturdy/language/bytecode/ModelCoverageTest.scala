package sturdy.language.bytecode

import org.opalj.br.{ClassType, Method}
import org.scalatest.funsuite.AnyFunSuite
import sturdy.language.bytecode.RealPrograms.*
import sturdy.language.bytecode.analyses.{AbstractInterpreter, LibrarySummaries, SummaryModels}
import sturdy.language.bytecode.concrete.ConcreteInterpreter
import sturdy.language.bytecode.generic.MethodModels

import java.util.concurrent.ConcurrentHashMap
import scala.jdk.CollectionConverters.*

// The coverage of the models of library methods by the tests: every operation of the interfaces of the models
// (generic.JDKModels, ReflectionModels, UnsafeModels, VarHandleModels, FileSystemModels, MethodHandleModels and
// the operations of analyses.AbstractMethodHandleModel) and every summary of analyses.LibrarySummaries must be
// applied by the concrete interpreter or by the analysis on some target of the test programs (programs/*Targets.java).
// The test runs the targets with both interpreters and records the models that they apply (MethodModels.listener):
// the operations by their keys, the summaries by the names of their rules (SummaryModels.key).
object ModelCoverage:
  val targetClasses: Seq[String] = Seq("JDKModelTargets", "ModelTargets", "LibraryExceptionTargets", "ReflectionTargets", "AnalysisTargets")

  def targets(className: String): Seq[Method] =
    project.classFile(ClassType(s"$packageName/$className")).toSeq.flatMap(_.methods)
      .filter(m => m.isPublic && m.isStatic && m.parameterTypes.isEmpty && !m.returnType.isVoidType)
      .sortBy(_.name)

  // the keys of the operations and summaries that the interpreters apply on all targets
  lazy val applied: (Set[String], Set[String]) =
    val keys = ConcurrentHashMap.newKeySet[String]()
    MethodModels.listener.set(Some(k => keys.add(k)))
    try
      for c <- targetClasses; m <- targets(c) do
        withLargeStack:
          // the soundness of the results is checked by the other tests (JDKModelsTest, LibrarySummariesTest, ...)
          try ConcreteInterpreter.Instance(project, Map()).invokeExternal(m) catch case _: Throwable => ()
          for global <- Seq(false, true) do
            try AbstractInterpreter.analyze(project, globalHeap = global)(_.invokeExternal(m)) catch case _: Throwable => ()
    finally
      MethodModels.listener.set(None)
    val (summaries, ops) = keys.asScala.toSet.partition(_.startsWith(SummaryModels.key("")))
    (ops, summaries.map(_.stripPrefix(SummaryModels.key(""))))

  // the rules of the summaries of the public and protected methods of the public classes of the JDK, with the
  // methods that they summarize
  lazy val summaryRules: Map[String, Seq[String]] =
    val isSubtype = (sub: ClassType, sup: ClassType) => project.classHierarchy.isSubtypeOf(sub, sup)
    project.allLibraryClassFiles.iterator
      .filter(cf => cf.isPublic && (cf.thisType.fqn.startsWith("java/") || cf.thisType.fqn.startsWith("javax/")))
      .flatMap(_.methods.filter(m => m.isPublic || m.isProtected))
      .flatMap(m => LibrarySummaries.summaryRule(m, isSubtype).map(_ -> MethodModels.key(m)))
      .toSeq.groupMap(_._1)(_._2).view.mapValues(_.sorted).toMap

  // whether the JDK of the tests has the method of the key (MethodModels.key)
  def exists(key: String): Boolean =
    val paren = key.indexOf('(')
    val dot = key.lastIndexOf('.', paren)
    project.classFile(ClassType(key.take(dot))).exists(_.findMethod(key.substring(dot + 1, paren), org.opalj.br.MethodDescriptor(key.drop(paren))).isDefined)

  lazy val interfaces = {
    val jdkModels = ConcreteInterpreter.Instance(project, Map()).jdkModels
    Seq(jdkModels, jdkModels.reflection, jdkModels.unsafe, jdkModels.varHandles, jdkModels.fileSystem, jdkModels.methodHandleModel,
      sturdy.language.bytecode.analyses.AbstractMethodHandleModel(RecordingAnalysis(project, globalHeap = false), null, null))
  }

class ModelCoverageTest extends AnyFunSuite:
  import ModelCoverage.*

  // the operations that the tests cannot apply, with the reason
  private val overridden = "the method is abstract or overridden by every class of the JDK that inherits it, whose operations apply instead"
  private val unsupported = "the JDK calls the method only on paths that the concrete interpreter cannot run (native methods without a model)"
  private val byName = "the concrete interpreter cannot load the implementation class by its name (FactoryConfigurationError)"
  private val channels = "channels of pipes and sockets: the concrete interpreter has no model of IOUtil.makePipe and of sockets"
  private val nativeLinker = "the linker of native functions (Linker.nativeLinker) is not implemented by the concrete " +
    "interpreter; the analysis also gives the handle of a native function for calls of downcallHandle on unknown objects"
  private val streamInterface = "only resolved for streams whose class is the interface Stream (views for which " +
    "LibraryAllocations knows no class of the JDK, e.g., in jgrapht); the streams of the targets have classes of the JDK " +
    "(ReferencePipeline), whose iterator and unordered are operations of the family of Stream"
  val untestedOps: Map[String, String] = Map(
    "java/lang/foreign/Linker.downcallHandle(Ljava/lang/foreign/MemorySegment;Ljava/lang/foreign/FunctionDescriptor;[Ljava/lang/foreign/Linker$Option;)Ljava/lang/invoke/MethodHandle;" -> nativeLinker,
    "java/lang/foreign/Linker.downcallHandle(Ljava/lang/foreign/FunctionDescriptor;[Ljava/lang/foreign/Linker$Option;)Ljava/lang/invoke/MethodHandle;" -> nativeLinker,
    "java/util/stream/BaseStream.iterator()Ljava/util/Iterator;" -> streamInterface,
    "java/util/stream/BaseStream.unordered()Ljava/util/stream/BaseStream;" -> streamInterface,
    "java/lang/invoke/CallSite.getTarget()Ljava/lang/invoke/MethodHandle;" -> overridden,
    "java/lang/invoke/CallSite.dynamicInvoker()Ljava/lang/invoke/MethodHandle;" -> overridden,
    "java/lang/reflect/AccessibleObject.setAccessible(Z)V" -> overridden,
    "java/lang/invoke/LambdaMetafactory.altMetafactory(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;" ->
      "the interpreters link the call sites of lambda expressions (invokedynamic) themselves, without calling the bootstrap method",
    "java/lang/Class.getSimpleBinaryName0()Ljava/lang/String;" -> "Class.getSimpleName and getEnclosingClass have models of their own",
    "java/lang/Thread.clearInterruptEvent()V" -> "the JDK calls it only on Windows",
    "java/lang/Thread.getStackTrace0()Ljava/lang/Object;" ->
      "only for the stack traces of other live threads; the concrete interpreter runs a thread to completion when it starts",
    "java/lang/StackStreamFactory$AbstractStackWalker.setContinuation(J[Ljava/lang/Object;Ljdk/internal/vm/Continuation;)V" ->
      "only for the stacks of continuations (virtual threads), which the concrete interpreter does not run",
    "java/lang/ref/Finalizer.isFinalizationEnabled()Z" ->
      "the initialization of Finalizer starts the finalizer thread, which the concrete interpreter runs to completion, but which waits forever",
    "java/io/ObjectStreamClass.initNative()V" -> unsupported,
    "java/net/InetAddress.init()V" -> unsupported,
    "java/lang/Class.getClassFileVersion0()I" -> unsupported,
    "java/lang/ClassLoader.findLoadedClass0(Ljava/lang/String;)Ljava/lang/Class;" -> unsupported,
    "jdk/internal/reflect/ConstantPool.getSize0(Ljava/lang/Object;)I" -> unsupported,
    "jdk/internal/reflect/ConstantPool.getTagAt0(Ljava/lang/Object;I)B" -> unsupported,
    "jdk/internal/loader/BootLoader.getSystemPackageLocation(Ljava/lang/String;)Ljava/lang/String;" -> unsupported,
    "jdk/internal/loader/BootLoader.getSystemPackageNames()[Ljava/lang/String;" -> unsupported,
    "java/security/AccessController.getInheritedAccessControlContext()Ljava/security/AccessControlContext;" -> unsupported,
    "java/security/AccessController.getProtectionDomain(Ljava/lang/Class;)Ljava/security/ProtectionDomain;" -> unsupported,
    "jdk/internal/misc/Unsafe.compareAndExchangeReference(Ljava/lang/Object;JLjava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;" -> unsupported,
    "java/util/ServiceLoader.load(Ljava/lang/ModuleLayer;Ljava/lang/Class;)Ljava/util/ServiceLoader;" -> unsupported,
    "javax/xml/validation/SchemaFactory.newInstance(Ljava/lang/String;)Ljavax/xml/validation/SchemaFactory;" -> unsupported,
    "javax/xml/datatype/DatatypeFactory.newInstance(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljavax/xml/datatype/DatatypeFactory;" -> byName,
    "javax/xml/parsers/DocumentBuilderFactory.newInstance(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljavax/xml/parsers/DocumentBuilderFactory;" -> byName,
    "javax/xml/parsers/SAXParserFactory.newInstance(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljavax/xml/parsers/SAXParserFactory;" -> byName,
    "javax/xml/stream/XMLEventFactory.newFactory(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljavax/xml/stream/XMLEventFactory;" -> byName,
    "javax/xml/stream/XMLEventFactory.newInstance(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljavax/xml/stream/XMLEventFactory;" -> byName,
    "javax/xml/stream/XMLInputFactory.newFactory(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljavax/xml/stream/XMLInputFactory;" -> byName,
    "javax/xml/stream/XMLInputFactory.newInstance(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljavax/xml/stream/XMLInputFactory;" -> byName,
    "javax/xml/stream/XMLOutputFactory.newFactory(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljavax/xml/stream/XMLOutputFactory;" -> byName,
    "javax/xml/transform/TransformerFactory.newInstance(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljavax/xml/transform/TransformerFactory;" -> byName,
    "javax/xml/validation/SchemaFactory.newInstance(Ljava/lang/String;Ljava/lang/String;Ljava/lang/ClassLoader;)Ljavax/xml/validation/SchemaFactory;" -> byName,
    "javax/xml/xpath/XPathFactory.newInstance(Ljava/lang/String;Ljava/lang/String;Ljava/lang/ClassLoader;)Ljavax/xml/xpath/XPathFactory;" -> byName,
    "sun/nio/ch/IOUtil.configureBlocking(Ljava/io/FileDescriptor;Z)V" -> channels,
    "sun/nio/ch/IOUtil.fdLimit()I" -> channels,
    "sun/nio/ch/IOUtil.fdVal(Ljava/io/FileDescriptor;)I" -> channels,
    "sun/nio/ch/IOUtil.setfdVal(Ljava/io/FileDescriptor;I)V" -> channels,
    "sun/nio/ch/NativeThread.signal0(J)V" -> channels,
    "sun/nio/ch/NativeThread.supportPendingSignals0()Z" -> channels,
    "sun/nio/ch/UnixDispatcher.close0(Ljava/io/FileDescriptor;)V" -> channels,
    "sun/nio/ch/UnixDispatcher.init()V" -> channels,
    "sun/nio/ch/UnixDispatcher.preClose0(Ljava/io/FileDescriptor;)V" -> channels,
    "sun/nio/ch/UnixFileDispatcherImpl.closeIntFD(I)V" -> channels,
    "sun/nio/ch/UnixFileDispatcherImpl.allocationGranularity0()J" -> "FileChannel.map: the concrete interpreter has no model of map0",
    "sun/nio/ch/UnixFileDispatcherImpl.lock0(Ljava/io/FileDescriptor;ZJJZ)I" -> "FileChannel.lock: the concrete interpreter has no model of FileKey.initIDs",
    "sun/nio/ch/UnixFileDispatcherImpl.release0(Ljava/io/FileDescriptor;JJ)V" -> "FileChannel.lock: the concrete interpreter has no model of FileKey.initIDs",
    "sun/nio/fs/LinuxNativeDispatcher.init()V" -> "Files.copy: the concrete interpreter has no model of directCopy0",
    "sun/nio/fs/LinuxNativeDispatcher.posix_fadvise(IJJI)I" -> "Files.copy: the concrete interpreter has no model of directCopy0",
    "sun/nio/fs/UnixNativeDispatcher.dup(I)I" -> "SecureDirectoryStream, which the concrete file system does not open",
    "sun/nio/fs/UnixNativeDispatcher.fdopendir(I)J" -> "SecureDirectoryStream, which the concrete file system does not open",
    "sun/nio/fs/UnixNativeDispatcher.read0(IJI)I" -> unsupported,
    "sun/nio/fs/UnixNativeDispatcher.write0(IJI)I" -> unsupported)

  // the rules of the summaries that the tests cannot apply (by an example method of the rule), with the reason
  private val superseded = "superseded by the model of string builders (AbstractJDKModels), which applies to every receiver"
  private val timerThread = "the constructors of Timer start the timer thread, which the concrete interpreter runs to completion, but which waits for tasks forever"
  private val awtEventThread = "the event dispatch thread of AWT needs the toolkit, whose natives the concrete interpreter does not model"
  val untestedSummaries: Map[String, String] = Map(
    "java/lang/StringBuilder.<init>(I)V" -> superseded,
    "java/lang/StringBuilder.<init>(Ljava/lang/String;)V" -> superseded,
    "java/lang/StringBuilder.append(Ljava/lang/Object;)Ljava/lang/StringBuilder;" -> superseded,
    "java/util/Timer.<init>()V" -> timerThread,
    "java/util/Timer.cancel()V" -> timerThread,
    "java/util/Timer.schedule(Ljava/util/TimerTask;J)V" -> timerThread,
    "java/lang/ClassLoader.resources(Ljava/lang/String;)Ljava/util/stream/Stream;" ->
      "the concrete interpreter fails in the lookup of resources by the class loader of the application",
    "java/lang/System.setOut(Ljava/io/PrintStream;)V" -> "the concrete interpreter has no model of the native setOut0",
    "java/lang/System.setErr(Ljava/io/PrintStream;)V" -> "the concrete interpreter has no model of the native setErr0",
    "java/lang/System.setIn(Ljava/io/InputStream;)V" -> "the concrete interpreter has no model of the native setIn0",
    "javax/swing/SwingUtilities.invokeLater(Ljava/lang/Runnable;)V" -> awtEventThread,
    "javax/swing/SwingUtilities.invokeAndWait(Ljava/lang/Runnable;)V" -> awtEventThread,
    "javax/swing/SwingUtilities.isEventDispatchThread()Z" -> awtEventThread,
    "java/lang/System.setSecurityManager(Ljava/lang/SecurityManager;)V" ->
      "the concrete interpreter throws a NullPointerException (System's state of the security manager is not initialized)")

  test("every operation of the models of library methods is applied by a test"):
    // the models of methods that the JDK of the tests does not have (of other versions of the JDK, and the
    // collection factories of Guava, which is not on the class path of the tests)
    val absent = interfaces.flatMap(_.modeledMethods).filterNot(exists).toSet
    val allOps = interfaces.flatMap(_.operationKeys).toSet -- absent
    val uncovered = (allOps -- applied._1 -- untestedOps.keySet).toSeq.sorted
    info(s"${allOps.size} operations (and ${absent.size} of methods of other versions of the JDK and of Guava), ${untestedOps.size} without tests")
    // the list of the operations without tests is up to date
    val stale = untestedOps.keySet.filter(k => !allOps.contains(k) || applied._1.contains(k))
    assert(stale.isEmpty, s"operations that are listed as untested, but that are applied or do not exist: ${stale.mkString(", ")}")
    if uncovered.nonEmpty then fail(s"${uncovered.size} operations are not applied by any test:\n  ${uncovered.mkString("\n  ")}")

  test("every rule of the library summaries is applied by a test"):
    val untested = untestedSummaries.keySet
    val uncovered = summaryRules.filter((rule, methods) => !applied._2.contains(rule) && !methods.exists(untested.contains)).toSeq.sortBy(_._2.head)
    info(s"${summaryRules.size} rules, summarizing ${summaryRules.values.map(_.size).sum} methods")
    val stale = untested.filter(k => !summaryRules.exists((rule, methods) => methods.contains(k) && !applied._2.contains(rule)))
    assert(stale.isEmpty, s"summaries that are listed as untested, but that are applied or not summarized: ${stale.mkString(", ")}")
    if uncovered.nonEmpty then fail(s"${uncovered.size} rules of the summaries are not applied by any test:\n  " +
      uncovered.map((rule, methods) => s"$rule (${methods.take(3).mkString(", ")}${if methods.size > 3 then ", ..." else ""})").mkString("\n  "))
