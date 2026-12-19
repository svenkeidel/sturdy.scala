package sturdy.language.bytecode.generic

import org.opalj.br.*
import org.opalj.br.analyses.Project
import sturdy.language.bytecode.abstractions.Site

import java.net.URL
import scala.collection.mutable

// The interface of the models of JDK methods, shared by the concrete interpreter (ConcreteJDKModels) and the constant
// analysis (analyses.AbstractJDKModels), in the style of "Compositional Soundness Proofs of Abstract Interpreters"
// (Keidel, Poulsen, Erdweg, ICFP 2018): the interface has one operation for each modeled JDK method, and both model
// classes implement the operations on their values. The dispatch from a method to its operation (invoke) is shared,
// so the soundness of the models decomposes into one soundness lemma per operation: the operation of the analysis
// approximates the operation of the concrete interpreter. The reflection API, Unsafe and VarHandle have interfaces of
// their own (ReflectionModels, UnsafeModels and VarHandleModels) with the same dispatch (MethodModels); the four
// interfaces cover disjoint sets of methods, so that each JDK method has at most one operation.
//
// The result of an operation is the result of the method, or None if the instance does not model the method on its
// arguments: then the method has its own semantics in that instance, i.e., the concrete interpreter executes its
// bytecode and the analysis treats it like any library method without a model (GenericInterpreter.invokeModel). This
// is the default of every operation, so each instance only implements the operations that it models. For example,
// the concrete interpreter models the native methods and the methods that depend on the initialization of the VM, and
// executes the bytecode of the collections, whose contents the analysis models.
//
// An operation of the interface does not expose the abstract domain: its parameters are the arguments of the method
// (the receiver first), and its result is a value of the method's return type. Overloads of a method share an
// operation if they only differ in the types of parameters that neither model distinguishes (e.g., the inputs of
// DocumentBuilder.parse); overloads with a different number of parameters are overloads of the operation. A method of
// an interface or of a superclass in the JDK (e.g., Collection.add) has one operation for all of its implementations
// in the JDK.
abstract class JDKModels[V](modelProject: Project[URL]) extends MethodModels[V](modelProject):
  import MethodModels.*

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.Object

  def objectHashCode(obj: V)(using Site, Fixed): Option[V] = None
  def objectClone(obj: V)(using Site, Fixed): Option[V] = None
  def objectNotify(obj: V)(using Site, Fixed): Option[V] = None
  def objectNotifyAll(obj: V)(using Site, Fixed): Option[V] = None
  def objectWait0(obj: V, timeoutMillis: V)(using Site, Fixed): Option[V] = None

  // the registerNatives methods of the classes of the JDK
  def registerNatives(cls: ClassType)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.System, Runtime, Thread, Throwable

  def systemArraycopy(src: V, srcPos: V, dest: V, destPos: V, length: V)(using Site, Fixed): Option[V] = None
  def systemIdentityHashCode(obj: V)(using Site, Fixed): Option[V] = None
  def systemCurrentTimeMillis()(using Site, Fixed): Option[V] = None
  def systemNanoTime()(using Site, Fixed): Option[V] = None
  def systemGetenv(name: V)(using Site, Fixed): Option[V] = None
  def systemSetProperty(key: V, value: V)(using Site, Fixed): Option[V] = None
  def runtimeAvailableProcessors(runtime: V)(using Site, Fixed): Option[V] = None
  def threadCurrentThread()(using Site, Fixed): Option[V] = None
  def throwableFillInStackTrace(throwable: V, dummy: V)(using Site, Fixed): Option[V] = None
  def runtimeGc(runtime: V)(using Site, Fixed): Option[V] = None
  def runtimeFreeMemory(runtime: V)(using Site, Fixed): Option[V] = None
  def runtimeTotalMemory(runtime: V)(using Site, Fixed): Option[V] = None
  def runtimeMaxMemory(runtime: V)(using Site, Fixed): Option[V] = None
  // the address of the off-heap counter of the identifiers of new threads (Thread.ThreadIdentifiers)
  def threadGetNextThreadIdOffset()(using Site, Fixed): Option[V] = None
  def threadGetThreads()(using Site, Fixed): Option[V] = None
  def threadHoldsLock(obj: V)(using Site, Fixed): Option[V] = None
  def threadSetPriority0(thread: V, priority: V)(using Site, Fixed): Option[V] = None
  def threadInterrupt0(thread: V)(using Site, Fixed): Option[V] = None
  def threadStart0(thread: V)(using Site, Fixed): Option[V] = None
  def threadSleep0(nanos: V)(using Site, Fixed): Option[V] = None
  def threadYield0()(using Site, Fixed): Option[V] = None
  def threadCurrentCarrierThread()(using Site, Fixed): Option[V] = None
  def threadEnsureMaterializedForStackWalk(obj: V)(using Site, Fixed): Option[V] = None
  def threadDumpThreads(threads: V)(using Site, Fixed): Option[V] = None
  // the constructors of java.lang.Thread with a task, setUncaughtExceptionHandler and start: the concrete interpreter
  // executes their bytecode (start calls start0); the analysis, which does not analyze the JDK, records the task and
  // the handler, and runs the task when the thread is started
  // AccessController.doPrivileged and doPrivilegedWithCombiner (with or without an access control context and
  // permissions, which the model ignores): the result of the run method of the action. The checked exceptions of a
  // PrivilegedExceptionAction are wrapped in a PrivilegedActionException
  def accessControllerDoPrivileged(action: V, exceptionAction: Boolean)(using Site, Fixed): Option[V] = None
  def threadInitWithTask(thread: V, task: V)(using Site, Fixed): Option[V] = None
  def threadSetUncaughtExceptionHandler(thread: V, handler: V)(using Site, Fixed): Option[V] = None
  def threadStart(thread: V)(using Site, Fixed): Option[V] = None
  def nativeLibrariesFindBuiltinLib(name: V)(using Site, Fixed): Option[V] = None
  def processEnvironmentEnviron()(using Site, Fixed): Option[V] = None
  def systemMapLibraryName(name: V)(using Site, Fixed): Option[V] = None
  def accessControllerGetStackAccessControlContext()(using Site, Fixed): Option[V] = None
  def accessControllerGetInheritedAccessControlContext()(using Site, Fixed): Option[V] = None
  def nullPointerExceptionGetExtendedNPEMessage(npe: V)(using Site, Fixed): Option[V] = None
  def stackStreamFactoryCheckStackWalkModes()(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.util.concurrent: ExecutorService.submit (callable: the task is a Callable, otherwise a Runnable, with the
  // result of the future if given), ScheduledExecutorService.schedule (with the time unit of the delay) and Future.get
  // (with the time unit of the timeout if given)

  def executorSubmit(executor: V, task: V, callable: Boolean, result: Option[V])(using Site, Fixed): Option[V] = None
  def executorSchedule(executor: V, task: V, unit: V, callable: Boolean)(using Site, Fixed): Option[V] = None
  def futureGet(future: V, unit: Option[V])(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.ThreadLocal

  def threadLocalInit(threadLocal: V)(using Site, Fixed): Option[V] = None
  def threadLocalGet(threadLocal: V)(using Site, Fixed): Option[V] = None
  def threadLocalSet(threadLocal: V, value: V)(using Site, Fixed): Option[V] = None
  def threadLocalRemove(threadLocal: V)(using Site, Fixed): Option[V] = None
  def threadLocalInitialValue(threadLocal: V)(using Site, Fixed): Option[V] = None
  def threadLocalWithInitial(supplier: V)(using Site, Fixed): Option[V] = None
  def suppliedThreadLocalInitialValue(threadLocal: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.util.concurrent.atomic.AtomicReference

  def atomicReferenceInit(ref: V, value: Option[V])(using Site, Fixed): Option[V] = None
  def atomicReferenceGet(ref: V)(using Site, Fixed): Option[V] = None
  def atomicReferenceSet(ref: V, value: V)(using Site, Fixed): Option[V] = None
  def atomicReferenceCompareAndSet(ref: V, expected: V, value: V)(using Site, Fixed): Option[V] = None
  def atomicReferenceGetAndSet(ref: V, value: V)(using Site, Fixed): Option[V] = None
  def atomicReferenceUpdate(ref: V, function: V, x: Option[V], returnsNew: Boolean)(using Site, Fixed): Option[V] = None
  def atomicReferenceToString(ref: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.ref.Reference and its subclasses (SoftReference, WeakReference, PhantomReference)

  def referenceInit(reference: V, referent: V)(using Site, Fixed): Option[V] = None
  def referenceInit(reference: V, referent: V, queue: V)(using Site, Fixed): Option[V] = None
  def referenceGet(reference: V)(using Site, Fixed): Option[V] = None
  def referenceRefersTo(reference: V, obj: V)(using Site, Fixed): Option[V] = None
  def referenceEnqueue(reference: V)(using Site, Fixed): Option[V] = None
  def referenceIsEnqueued(reference: V)(using Site, Fixed): Option[V] = None
  def referenceClear(reference: V)(using Site, Fixed): Option[V] = None
  def referenceGet0(reference: V)(using Site, Fixed): Option[V] = None
  def referenceRefersTo0(reference: V, obj: V)(using Site, Fixed): Option[V] = None
  def referenceClear0(reference: V)(using Site, Fixed): Option[V] = None
  def phantomReferenceRefersTo0(reference: V, obj: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // numbers and strings

  def floatFloatToRawIntBits(f: V)(using Site, Fixed): Option[V] = None
  def floatIntBitsToFloat(bits: V)(using Site, Fixed): Option[V] = None
  def doubleDoubleToRawLongBits(d: V)(using Site, Fixed): Option[V] = None
  def doubleLongBitsToDouble(bits: V)(using Site, Fixed): Option[V] = None
  def stringUTF16IsBigEndian()(using Site, Fixed): Option[V] = None
  def stringIntern(s: V)(using Site, Fixed): Option[V] = None
  def stringToUpperCase(s: V)(using Site, Fixed): Option[V] = None
  def stringToLowerCase(s: V)(using Site, Fixed): Option[V] = None

  // the methods of String that compute strings or inspect their content, and String.valueOf. The concrete
  // interpreter executes their bytecode; the constant analysis computes the prefix/suffix patterns of the strings
  // (analyses.AbstractJDKModels).
  def stringConcat(s: V, other: V)(using Site, Fixed): Option[V] = None
  def stringSubstring(s: V, begin: V)(using Site, Fixed): Option[V] = None
  def stringSubstring(s: V, begin: V, end: V)(using Site, Fixed): Option[V] = None
  def stringToString(s: V)(using Site, Fixed): Option[V] = None
  def stringLength(s: V)(using Site, Fixed): Option[V] = None
  def stringIsEmpty(s: V)(using Site, Fixed): Option[V] = None
  def stringHashCode(s: V)(using Site, Fixed): Option[V] = None
  def stringEquals(s: V, other: V)(using Site, Fixed): Option[V] = None
  def stringStartsWith(s: V, prefix: V)(using Site, Fixed): Option[V] = None
  def stringEndsWith(s: V, suffix: V)(using Site, Fixed): Option[V] = None
  // String.valueOf(Object), and String.valueOf of a primitive value of type t (boolean, char, int, long, float, double)
  def stringValueOfObject(obj: V)(using Site, Fixed): Option[V] = None
  def stringValueOfPrimitive(v: V, t: BaseType)(using Site, Fixed): Option[V] = None
  // Object.toString (the name of the class, "@" and the hash code)
  def objectToString(obj: V)(using Site, Fixed): Option[V] = None
  // Object.equals (the identity of the objects) and Enum.equals (final, also the identity)
  def objectEquals(obj: V, other: V)(using Site, Fixed): Option[V] = None
  def enumEquals(e: V, other: V)(using Site, Fixed): Option[V] = None

  // the methods of String that compute strings, arrays or characters from the content of a string. The concrete
  // interpreter executes their bytecode (except for the case conversions above); the constant analysis computes the
  // results from the prefix/suffix patterns of the strings
  def stringTrim(s: V)(using Site, Fixed): Option[V] = None
  // String.replace(char, char) and String.replace(CharSequence, CharSequence)
  def stringReplaceChar(s: V, oldChar: V, newChar: V)(using Site, Fixed): Option[V] = None
  def stringReplace(s: V, target: V, replacement: V)(using Site, Fixed): Option[V] = None
  def stringCharAt(s: V, index: V)(using Site, Fixed): Option[V] = None
  // String.indexOf(int) and String.indexOf(String)
  def stringIndexOfChar(s: V, ch: V)(using Site, Fixed): Option[V] = None
  def stringIndexOf(s: V, str: V)(using Site, Fixed): Option[V] = None
  def stringContains(s: V, cs: V)(using Site, Fixed): Option[V] = None
  def stringEqualsIgnoreCase(s: V, other: V)(using Site, Fixed): Option[V] = None
  def stringSplit(s: V, regex: V)(using Site, Fixed): Option[V] = None
  def stringSplit(s: V, regex: V, limit: V)(using Site, Fixed): Option[V] = None
  def stringToCharArray(s: V)(using Site, Fixed): Option[V] = None
  // String.getBytes() (in the default charset)
  def stringGetBytes(s: V)(using Site, Fixed): Option[V] = None

  // the strings of primitive values and boxes: the static toString methods of the box classes (Integer.toString(int),
  // Boolean.toString(boolean), ..., t is the type of the parameter), toString of a box, and the unsigned strings in
  // radix 2^bits of Integer and Long (toBinaryString, toOctalString, toHexString; t is int or long)
  def primitiveToString(v: V, t: BaseType)(using Site, Fixed): Option[V] = None
  def boxToString(box: V)(using Site, Fixed): Option[V] = None
  def unsignedToString(v: V, t: BaseType, bits: Int)(using Site, Fixed): Option[V] = None

  // java.lang.Enum: the constructor, which initializes the name and the ordinal, and the final methods that return them
  // (toString returns the name unless an enum of the program overrides it)
  def enumInit(e: V, name: V, ordinal: V)(using Site, Fixed): Option[V] = None
  def enumName(e: V)(using Site, Fixed): Option[V] = None
  def enumToString(e: V)(using Site, Fixed): Option[V] = None
  def enumOrdinal(e: V)(using Site, Fixed): Option[V] = None
  // Enum.valueOf(Class enumClass, String name): the constant of the enum class with the name
  def enumValueOf(enumClass: V, name: V)(using Site, Fixed): Option[V] = None

  // StringBuilder and StringBuffer: the constructors, append of strings, objects and primitive values (t is the type
  // of the parameter), toString and length
  def stringBuilderInit(sb: V)(using Site, Fixed): Option[V] = None
  def stringBuilderInitCapacity(sb: V, capacity: V)(using Site, Fixed): Option[V] = None
  def stringBuilderInitString(sb: V, s: V)(using Site, Fixed): Option[V] = None
  def stringBuilderAppend(sb: V, v: V, t: FieldType)(using Site, Fixed): Option[V] = None
  def stringBuilderToString(sb: V)(using Site, Fixed): Option[V] = None
  def stringBuilderLength(sb: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.io.PrintStream (System.out and System.err)

  def printStreamPrintBoolean(out: V, b: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintChar(out: V, c: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintInt(out: V, i: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintLong(out: V, l: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintFloat(out: V, f: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintDouble(out: V, d: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintChars(out: V, chars: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintString(out: V, s: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintObject(out: V, obj: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintln(out: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintlnBoolean(out: V, b: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintlnChar(out: V, c: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintlnInt(out: V, i: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintlnLong(out: V, l: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintlnFloat(out: V, f: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintlnDouble(out: V, d: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintlnChars(out: V, chars: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintlnString(out: V, s: V)(using Site, Fixed): Option[V] = None
  def printStreamPrintlnObject(out: V, obj: V)(using Site, Fixed): Option[V] = None
  def printStreamWrite(out: V, b: V)(using Site, Fixed): Option[V] = None
  def printStreamFlush(out: V)(using Site, Fixed): Option[V] = None
  // PrintStream.printf and PrintStream.format(String, Object...), which return the stream
  def printStreamFormat(out: V, format: V, args: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // method handles (the var handles are in VarHandleModels)

  def methodHandlesLookup()(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // VM internals

  def cdsIsDumpingClassList0()(using Site, Fixed): Option[V] = None
  def cdsGetCDSConfigStatus()(using Site, Fixed): Option[V] = None
  def cdsIsDumpingArchive0()(using Site, Fixed): Option[V] = None
  def cdsIsSharingEnabled0()(using Site, Fixed): Option[V] = None
  def cdsGetRandomSeedForDumping()(using Site, Fixed): Option[V] = None
  def cdsInitializeFromArchive(cls: V)(using Site, Fixed): Option[V] = None
  def vmGetSavedProperty(key: V)(using Site, Fixed): Option[V] = None
  def vmInitialize()(using Site, Fixed): Option[V] = None
  // the natives that initialize the native parts of classes (InetAddress.init, ObjectStreamClass.initNative)
  def inetAddressInit()(using Site, Fixed): Option[V] = None
  def objectStreamClassInitNative()(using Site, Fixed): Option[V] = None
  // the time zone of the host (TimeZone.getSystemTimeZoneID), if the property user.timezone is not set
  def timeZoneGetSystemTimeZoneID(javaHome: V)(using Site, Fixed): Option[V] = None
  def vmGetNanoTimeAdjustment(offsetInSeconds: V)(using Site, Fixed): Option[V] = None
  // java.lang.ProcessHandleImpl: the processes of the host
  def processHandleInitNative()(using Site, Fixed): Option[V] = None
  def processHandleGetCurrentPid0()(using Site, Fixed): Option[V] = None
  def processHandleIsAlive0(pid: V)(using Site, Fixed): Option[V] = None
  def processHandleParent0(pid: V, startTime: V)(using Site, Fixed): Option[V] = None
  def processHandleDestroy0(pid: V, startTime: V, force: V)(using Site, Fixed): Option[V] = None
  def processHandleGetProcessPids0(pid: V, pids: V, ppids: V, startTimes: V)(using Site, Fixed): Option[V] = None
  // ProcessHandleImpl.completion: the future that completes with the exit value of a process (the JDK waits for the
  // process in a daemon thread)
  def processHandleCompletion(pid: V, shouldReap: V)(using Site, Fixed): Option[V] = None
  // java.lang.ProcessImpl (Unix): the child processes
  def processImplInit()(using Site, Fixed): Option[V] = None
  def processImplForkAndExec(process: V, mode: V, helperPath: V, prog: V, argBlock: V, argc: V, envBlock: V, envc: V, dir: V, fds: V, redirectErrorStream: V)(using Site, Fixed): Option[V] = None
  def atomicLongVMSupportsCS8()(using Site, Fixed): Option[V] = None
  def arraysSupportVectorizedMismatch(a: V, aOffset: V, b: V, bOffset: V, length: V, log2ElementSize: V)(using Site, Fixed): Option[V] = None
  def sharedSecretsGetJavaLangAccess()(using Site, Fixed): Option[V] = None
  def previewFeaturesIsPreviewEnabled()(using Site, Fixed): Option[V] = None
  def continuationSupportIsSupported0()(using Site, Fixed): Option[V] = None
  def bootLoaderSetBootLoaderUnnamedModule0(module: V)(using Site, Fixed): Option[V] = None
  // the packages of the boot loader (in internal form) and the location of one of them (null if it is not one)
  def bootLoaderGetSystemPackageNames()(using Site, Fixed): Option[V] = None
  def bootLoaderGetSystemPackageLocation(name: V)(using Site, Fixed): Option[V] = None
  // the stack trace of another thread (null if it is not alive), whether finalization is enabled
  def threadGetStackTrace0(thread: V)(using Site, Fixed): Option[V] = None
  def finalizerIsFinalizationEnabled()(using Site, Fixed): Option[V] = None
  // JDK 25: clears the interrupt event of the thread (Windows only, a no-op on the other platforms)
  def threadClearInterruptEvent()(using Site, Fixed): Option[V] = None
  // the stack walker (java.lang.StackWalker): the natives of StackStreamFactory.AbstractStackWalker fill the buffers of
  // the walker with the frames of the stack (Class objects or StackFrameInfo objects, depending on the mode); the
  // frames of a StackFrameInfo become StackTraceElements with StackTraceElement.initStackTraceElement
  def abstractStackWalkerCallStackWalk(walker: V, mode: V, skipFrames: V, contScope: V, continuation: V, batchSize: V, startIndex: V, frames: V)(using Site, Fixed): Option[V] = None
  def abstractStackWalkerFetchStackFrames(walker: V, mode: V, anchor: V, batchSize: V, startIndex: V, frames: V)(using Site, Fixed): Option[V] = None
  // the JDK 25 natives: the mode is an int, doStackWalk and fetchStackFrames take and return the number of frames of
  // the batch (not its end index), and fetchStackFrames also takes the number of frames of the last batch
  def abstractStackWalkerCallStackWalkCount(walker: V, mode: V, skipFrames: V, contScope: V, continuation: V, bufferSize: V, startIndex: V, frames: V)(using Site, Fixed): Option[V] =
    abstractStackWalkerCallStackWalk(walker, mode, skipFrames, contScope, continuation, bufferSize, startIndex, frames)
  def abstractStackWalkerFetchStackFramesCount(walker: V, mode: V, anchor: V, lastBatchFrameCount: V, bufferSize: V, startIndex: V, frames: V)(using Site, Fixed): Option[V] =
    abstractStackWalkerFetchStackFrames(walker, mode, anchor, bufferSize, startIndex, frames)
  // JDK 25: fills the name and the descriptor of a StackFrameInfo
  def stackFrameInfoExpandStackFrameInfo(info: V)(using Site, Fixed): Option[V] = None
  def abstractStackWalkerSetContinuation(walker: V, anchor: V, frames: V, continuation: V)(using Site, Fixed): Option[V] = None
  def stackTraceElementInitStackTraceElement(element: V, frame: V)(using Site, Fixed): Option[V] = None
  // StackWalker.walk and forEach, which call the function or action of the program (the analysis does not analyze
  // the walk of the JDK, the concrete interpreter does)
  def stackWalkerWalk(walker: V, function: V)(using Site, Fixed): Option[V] = None
  def stackWalkerForEach(walker: V, action: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.util.ServiceLoader

  def serviceLoaderLoad(service: V)(using Site, Fixed): Option[V] = None
  def serviceLoaderLoad(service: V, loader: V)(using Site, Fixed): Option[V] = None
  def serviceLoaderLoadInstalled(service: V)(using Site, Fixed): Option[V] = None
  def serviceLoaderLoadFromLayer(layer: V, service: V)(using Site, Fixed): Option[V] = None
  def serviceLoaderIterator(loader: V)(using Site, Fixed): Option[V] = None
  def serviceLoaderReload(loader: V)(using Site, Fixed): Option[V] = None
  def serviceLoaderNewLookupIterator(loader: V)(using Site, Fixed): Option[V] = None
  def iterableForEach(iterable: V, consumer: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.util.Objects, Arrays and Collections

  def objectsRequireNonNull(obj: V)(using Site, Fixed): Option[V] = None
  // requireNonNull(Object, String) and requireNonNull(Object, Supplier)
  def objectsRequireNonNull(obj: V, message: V)(using Site, Fixed): Option[V] = None
  // requireNonNull(obj, Supplier<String>): the supplier is called if obj is null
  def objectsRequireNonNullSupplier(obj: V, supplier: V)(using Site, Fixed): Option[V] = None
  def objectsRequireNonNullElse(obj: V, defaultObj: V)(using Site, Fixed): Option[V] = None
  // the overloads of Arrays.fill for each component type
  def arraysFill(array: V, value: V)(using Site, Fixed): Option[V] = None
  def arraysFill(array: V, fromIndex: V, toIndex: V, value: V)(using Site, Fixed): Option[V] = None
  def arraysAsList(array: V)(using Site, Fixed): Option[V] = None
  // Arrays.copyOf and copyOfRange (for every component type; the variants with a Class give the type of the copy)
  def arraysCopyOf(original: V, newLength: V)(using Site, Fixed): Option[V] = None
  def arraysCopyOf(original: V, newLength: V, newType: V)(using Site, Fixed): Option[V] = None
  def arraysCopyOfRange(original: V, from: V, to: V)(using Site, Fixed): Option[V] = None
  def arraysCopyOfRange(original: V, from: V, to: V, newType: V)(using Site, Fixed): Option[V] = None
  def collectionsUnmodifiableCollection(c: V)(using Site, Fixed): Option[V] = None
  def collectionsSynchronizedCollection(c: V)(using Site, Fixed): Option[V] = None
  def collectionsUnmodifiableList(list: V)(using Site, Fixed): Option[V] = None
  def collectionsSynchronizedList(list: V)(using Site, Fixed): Option[V] = None
  def collectionsUnmodifiableSet(set: V)(using Site, Fixed): Option[V] = None
  def collectionsSynchronizedSet(set: V)(using Site, Fixed): Option[V] = None
  def collectionsUnmodifiableSortedSet(set: V)(using Site, Fixed): Option[V] = None
  def collectionsUnmodifiableMap(map: V)(using Site, Fixed): Option[V] = None
  def collectionsSynchronizedMap(map: V)(using Site, Fixed): Option[V] = None
  def collectionsUnmodifiableSortedMap(map: V)(using Site, Fixed): Option[V] = None
  def collectionsSingletonList(e: V)(using Site, Fixed): Option[V] = None
  def collectionsSingleton(e: V)(using Site, Fixed): Option[V] = None
  def collectionsSingletonMap(key: V, value: V)(using Site, Fixed): Option[V] = None
  def collectionsEmptyList()(using Site, Fixed): Option[V] = None
  def collectionsEmptySet()(using Site, Fixed): Option[V] = None
  def collectionsEmptyMap()(using Site, Fixed): Option[V] = None
  def collectionsAddAll(c: V, elements: V)(using Site, Fixed): Option[V] = None
  def collectionsSort(list: V)(using Site, Fixed): Option[V] = None
  def collectionsSort(list: V, comparator: V)(using Site, Fixed): Option[V] = None
  def collectionsReverse(list: V)(using Site, Fixed): Option[V] = None
  def collectionsShuffle(list: V)(using Site, Fixed): Option[V] = None
  def collectionsMax(c: V)(using Site, Fixed): Option[V] = None
  def collectionsMin(c: V)(using Site, Fixed): Option[V] = None
  // with a comparator (null: the natural order)
  def collectionsMax(c: V, comparator: V)(using Site, Fixed): Option[V] = None
  def collectionsMin(c: V, comparator: V)(using Site, Fixed): Option[V] = None
  // a list with the element (n times)
  def collectionsNCopies(e: V)(using Site, Fixed): Option[V] = None

  // java.util.stream and java.util.Optional: streams and optionals are collections of the models (the elements of a
  // stream of a collection are a view of the collection's elements, the other streams and the optionals have their own
  // elements, at the call site). The functions of the program are called on the elements (or not at all: the stream
  // may be empty, a short-circuiting operation may stop). Collectors are objects of the models that record the
  // factory method of Collectors and its arguments (collectorOf), which collect interprets.
  def collectionStream(c: V)(using Site, Fixed): Option[V] = None
  def streamOf(elements: V, array: Boolean)(using Site, Fixed): Option[V] = None
  def streamEmpty()(using Site, Fixed): Option[V] = None
  def streamConcat(a: V, b: V)(using Site, Fixed): Option[V] = None
  def primitiveStream(cls: String)(using Site, Fixed): Option[V] = None
  def streamFilter(s: V, predicate: V)(using Site, Fixed): Option[V] = None
  def streamMap(s: V, function: V)(using Site, Fixed): Option[V] = None
  def streamFlatMap(s: V, function: V)(using Site, Fixed): Option[V] = None
  def streamMapToPrimitive(s: V, function: V, iface: String, name: String, descriptor: String, streamClass: String)(using Site, Fixed): Option[V] = None
  def streamSame(s: V)(using Site, Fixed): Option[V] = None
  def streamSorted(s: V, comparator: Option[V])(using Site, Fixed): Option[V] = None
  def streamPeek(s: V, consumer: V)(using Site, Fixed): Option[V] = None
  def streamForEach(s: V, consumer: V)(using Site, Fixed): Option[V] = None
  def streamCollect(s: V, collector: V)(using Site, Fixed): Option[V] = None
  def streamToList(s: V)(using Site, Fixed): Option[V] = None
  def streamToArray(s: V, generator: Option[V])(using Site, Fixed): Option[V] = None
  def streamFind(s: V)(using Site, Fixed): Option[V] = None
  def streamMinMax(s: V, comparator: V)(using Site, Fixed): Option[V] = None
  def streamReduce(s: V, identity: Option[V], op: V)(using Site, Fixed): Option[V] = None
  def streamMatch(s: V, predicate: V)(using Site, Fixed): Option[V] = None
  def streamCount(s: V)(using Site, Fixed): Option[V] = None
  def streamIterator(s: V)(using Site, Fixed): Option[V] = None
  def streamClose(s: V)(using Site, Fixed): Option[V] = None
  def primitiveStreamBoxed(s: V, primitive: String)(using Site, Fixed): Option[V] = None
  def primitiveStreamMapToObj(s: V, function: V, iface: String, descriptor: String, primitive: String)(using Site, Fixed): Option[V] = None
  // same: the result is the stream (filter, map), otherwise a boolean or void
  def primitiveStreamCall(s: V, function: V, iface: String, name: String, descriptor: String, primitive: String, same: Boolean)(using Site, Fixed): Option[V] = None
  def collectorOf(kind: String, args: Seq[V])(using Site, Fixed): Option[V] = None
  def optionalOf(e: V)(using Site, Fixed): Option[V] = None
  def optionalEmpty()(using Site, Fixed): Option[V] = None
  def optionalGet(o: V)(using Site, Fixed): Option[V] = None
  def optionalOrElseThrow(o: V, supplier: V)(using Site, Fixed): Option[V] = None
  def optionalOrElse(o: V, other: V)(using Site, Fixed): Option[V] = None
  def optionalOrElseGet(o: V, supplier: V)(using Site, Fixed): Option[V] = None
  def optionalIsPresent(o: V)(using Site, Fixed): Option[V] = None
  def optionalIfPresent(o: V, consumer: V, orElse: Option[V])(using Site, Fixed): Option[V] = None
  def optionalMap(o: V, function: V)(using Site, Fixed): Option[V] = None
  def optionalFlatMap(o: V, function: V)(using Site, Fixed): Option[V] = None
  def optionalFilter(o: V, predicate: V)(using Site, Fixed): Option[V] = None
  def optionalOr(o: V, supplier: V)(using Site, Fixed): Option[V] = None
  def optionalStream(o: V)(using Site, Fixed): Option[V] = None
  // spliterators: the spliterator of a collection or iterator (Spliterators.spliterator, spliteratorUnknownSize,
  // Collection.spliterator) and the stream of a spliterator (StreamSupport.stream) are views of its elements
  def spliteratorOf(source: V)(using Site, Fixed): Option[V] = None
  def streamOfSpliterator(spliterator: V)(using Site, Fixed): Option[V] = None
  def spliteratorForEach(spliterator: V, action: V)(using Site, Fixed): Option[V] = None
  def spliteratorTryAdvance(spliterator: V, action: V)(using Site, Fixed): Option[V] = None
  // the comparator of a sorted map or set (TreeMap, TreeSet, PriorityQueue): the one it was created with, or null
  def sortedComparator(c: V)(using Site, Fixed): Option[V] = None

  // the factories of the immutable collections and maps (List.of, Set.of, Map.of, Map.ofEntries, Map.entry, copyOf):
  // the elements are the arguments, or the elements of the array of the varargs overload
  def listOf(elements: Seq[V])(using Site, Fixed): Option[V] = None
  // the factories of collections of java.util of other libraries (Guava's Lists, Sets and Maps): a new collection
  // or map of the class with the elements of the source (an array, iterable or iterator), or the entries of the map
  def newCollection(cls: ClassType, source: Option[V])(using Site, Fixed): Option[V] = None
  def newMap(cls: ClassType, source: Option[V])(using Site, Fixed): Option[V] = None
  // the factories of EnumSet
  def enumSetAllOf(elementType: V)(using Site, Fixed): Option[V] = None
  def enumSetNoneOf(elementType: V)(using Site, Fixed): Option[V] = None
  def enumSetOf(elements: Seq[V], rest: Option[V])(using Site, Fixed): Option[V] = None
  def enumSetRange(from: V, to: V)(using Site, Fixed): Option[V] = None
  def enumSetCopyOf(c: V)(using Site, Fixed): Option[V] = None
  def listOfArray(elements: V)(using Site, Fixed): Option[V] = None
  def listCopyOf(c: V)(using Site, Fixed): Option[V] = None
  def setOf(elements: Seq[V])(using Site, Fixed): Option[V] = None
  def setOfArray(elements: V)(using Site, Fixed): Option[V] = None
  def setCopyOf(c: V)(using Site, Fixed): Option[V] = None
  // the keys and the values alternate
  def mapOf(keysAndValues: Seq[V])(using Site, Fixed): Option[V] = None
  def mapOfEntries(entries: V)(using Site, Fixed): Option[V] = None
  def mapCopyOf(map: V)(using Site, Fixed): Option[V] = None
  def mapEntry(key: V, value: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // the constructors of the collections and maps of java.util

  def containerInit(c: V)(using Site, Fixed): Option[V] = None
  def containerInit(c: V, initialCapacity: V)(using Site, Fixed): Option[V] = None
  def containerInit(c: V, initialCapacity: V, loadFactor: V)(using Site, Fixed): Option[V] = None
  def containerInit(c: V, initialCapacity: V, loadFactor: V, accessOrder: V)(using Site, Fixed): Option[V] = None
  // the constructors with a Collection or a SortedSet
  def containerInitFromCollection(c: V, source: V)(using Site, Fixed): Option[V] = None
  // the constructors with a Map or a SortedMap
  def containerInitFromMap(c: V, source: V)(using Site, Fixed): Option[V] = None
  def containerInitComparator(c: V, comparator: V)(using Site, Fixed): Option[V] = None
  def containerInitComparator(c: V, initialCapacity: V, comparator: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.util.Collection and its subinterfaces (List, Set, SortedSet, NavigableSet, Queue, Deque) and classes
  // (Vector, Stack)

  def collectionAdd(c: V, e: V)(using Site, Fixed): Option[V] = None
  def collectionAddAll(c: V, source: V)(using Site, Fixed): Option[V] = None
  def collectionContains(c: V, o: V)(using Site, Fixed): Option[V] = None
  def collectionContainsAll(c: V, other: V)(using Site, Fixed): Option[V] = None
  def collectionRemove(c: V, o: V)(using Site, Fixed): Option[V] = None
  def collectionRemoveAll(c: V, other: V)(using Site, Fixed): Option[V] = None
  def collectionRetainAll(c: V, other: V)(using Site, Fixed): Option[V] = None
  def collectionIterator(c: V)(using Site, Fixed): Option[V] = None
  def collectionToArray(c: V)(using Site, Fixed): Option[V] = None
  def collectionToArray(c: V, array: V)(using Site, Fixed): Option[V] = None
  def collectionSize(c: V)(using Site, Fixed): Option[V] = None
  def collectionIsEmpty(c: V)(using Site, Fixed): Option[V] = None
  def collectionHashCode(c: V)(using Site, Fixed): Option[V] = None
  // toString and equals of AbstractCollection, AbstractList, AbstractSet and the collections that override them
  def collectionToString(c: V)(using Site, Fixed): Option[V] = None
  def collectionEquals(c: V, o: V)(using Site, Fixed): Option[V] = None
  def collectionClear(c: V)(using Site, Fixed): Option[V] = None
  // the methods that call functions of the program on the elements: Collection.removeIf, Iterable.forEach (also of
  // Iterable.forEach above), List.replaceAll, List.sort, Collection.toArray(IntFunction)
  def collectionRemoveIf(c: V, filter: V)(using Site, Fixed): Option[V] = None
  def listReplaceAll(list: V, operator: V)(using Site, Fixed): Option[V] = None
  def listSort(list: V, comparator: V)(using Site, Fixed): Option[V] = None
  def collectionToArrayGenerator(c: V, generator: V)(using Site, Fixed): Option[V] = None
  // the clone methods of the collection classes (ArrayList.clone, HashSet.clone, ...)
  def collectionClone(c: V)(using Site, Fixed): Option[V] = None
  // ArrayList.trimToSize, Vector.trimToSize, ArrayList.ensureCapacity, Vector.ensureCapacity
  def collectionTrimToSize(c: V)(using Site, Fixed): Option[V] = None
  def collectionEnsureCapacity(c: V, minCapacity: V)(using Site, Fixed): Option[V] = None
  def listAdd(list: V, index: V, e: V)(using Site, Fixed): Option[V] = None
  def listAddAll(list: V, index: V, source: V)(using Site, Fixed): Option[V] = None
  def listGet(list: V, index: V)(using Site, Fixed): Option[V] = None
  def listSet(list: V, index: V, e: V)(using Site, Fixed): Option[V] = None
  def listRemoveAt(list: V, index: V)(using Site, Fixed): Option[V] = None
  def listIndexOf(list: V, o: V)(using Site, Fixed): Option[V] = None
  def listLastIndexOf(list: V, o: V)(using Site, Fixed): Option[V] = None
  def listListIterator(list: V)(using Site, Fixed): Option[V] = None
  def listListIterator(list: V, index: V)(using Site, Fixed): Option[V] = None
  def listSubList(list: V, fromIndex: V, toIndex: V)(using Site, Fixed): Option[V] = None
  // SequencedCollection (List and Deque)
  def sequencedAddFirst(c: V, e: V)(using Site, Fixed): Option[V] = None
  def sequencedAddLast(c: V, e: V)(using Site, Fixed): Option[V] = None
  def sequencedGetFirst(c: V)(using Site, Fixed): Option[V] = None
  def sequencedGetLast(c: V)(using Site, Fixed): Option[V] = None
  def sequencedRemoveFirst(c: V)(using Site, Fixed): Option[V] = None
  def sequencedRemoveLast(c: V)(using Site, Fixed): Option[V] = None
  def queueOffer(queue: V, e: V)(using Site, Fixed): Option[V] = None
  def queueElement(queue: V)(using Site, Fixed): Option[V] = None
  def queueRemove(queue: V)(using Site, Fixed): Option[V] = None
  def queuePeek(queue: V)(using Site, Fixed): Option[V] = None
  def queuePoll(queue: V)(using Site, Fixed): Option[V] = None
  def dequeOfferFirst(deque: V, e: V)(using Site, Fixed): Option[V] = None
  def dequeOfferLast(deque: V, e: V)(using Site, Fixed): Option[V] = None
  def dequePush(deque: V, e: V)(using Site, Fixed): Option[V] = None
  def dequePop(deque: V)(using Site, Fixed): Option[V] = None
  def dequePeekFirst(deque: V)(using Site, Fixed): Option[V] = None
  def dequePeekLast(deque: V)(using Site, Fixed): Option[V] = None
  def dequeDescendingIterator(deque: V)(using Site, Fixed): Option[V] = None
  // Deque.pollFirst and NavigableSet.pollFirst
  def collectionPollFirst(c: V)(using Site, Fixed): Option[V] = None
  // Deque.pollLast and NavigableSet.pollLast
  def collectionPollLast(c: V)(using Site, Fixed): Option[V] = None
  def sortedSetFirst(set: V)(using Site, Fixed): Option[V] = None
  def sortedSetLast(set: V)(using Site, Fixed): Option[V] = None
  def sortedSetHeadSet(set: V, toElement: V)(using Site, Fixed): Option[V] = None
  def sortedSetTailSet(set: V, fromElement: V)(using Site, Fixed): Option[V] = None
  def sortedSetSubSet(set: V, fromElement: V, toElement: V)(using Site, Fixed): Option[V] = None
  def navigableSetCeiling(set: V, e: V)(using Site, Fixed): Option[V] = None
  def navigableSetFloor(set: V, e: V)(using Site, Fixed): Option[V] = None
  def navigableSetHigher(set: V, e: V)(using Site, Fixed): Option[V] = None
  def navigableSetLower(set: V, e: V)(using Site, Fixed): Option[V] = None
  def navigableSetDescendingSet(set: V)(using Site, Fixed): Option[V] = None
  def vectorAddElement(vector: V, e: V)(using Site, Fixed): Option[V] = None
  def vectorInsertElementAt(vector: V, e: V, index: V)(using Site, Fixed): Option[V] = None
  def vectorSetElementAt(vector: V, e: V, index: V)(using Site, Fixed): Option[V] = None
  def vectorElementAt(vector: V, index: V)(using Site, Fixed): Option[V] = None
  def vectorFirstElement(vector: V)(using Site, Fixed): Option[V] = None
  def vectorLastElement(vector: V)(using Site, Fixed): Option[V] = None
  def vectorRemoveElement(vector: V, o: V)(using Site, Fixed): Option[V] = None
  def vectorRemoveElementAt(vector: V, index: V)(using Site, Fixed): Option[V] = None
  def vectorRemoveAllElements(vector: V)(using Site, Fixed): Option[V] = None
  def vectorElements(vector: V)(using Site, Fixed): Option[V] = None
  def vectorCapacity(vector: V)(using Site, Fixed): Option[V] = None
  def vectorCopyInto(vector: V, array: V)(using Site, Fixed): Option[V] = None
  def stackPush(stack: V, e: V)(using Site, Fixed): Option[V] = None
  def stackPop(stack: V)(using Site, Fixed): Option[V] = None
  def stackPeek(stack: V)(using Site, Fixed): Option[V] = None
  def stackEmpty(stack: V)(using Site, Fixed): Option[V] = None
  def stackSearch(stack: V, o: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.util.Map and its subinterfaces (SortedMap, NavigableMap) and java.util.Dictionary (Hashtable)

  def mapPut(map: V, key: V, value: V)(using Site, Fixed): Option[V] = None
  def mapPutIfAbsent(map: V, key: V, value: V)(using Site, Fixed): Option[V] = None
  def mapPutAll(map: V, source: V)(using Site, Fixed): Option[V] = None
  def mapGet(map: V, key: V)(using Site, Fixed): Option[V] = None
  def mapGetOrDefault(map: V, key: V, defaultValue: V)(using Site, Fixed): Option[V] = None
  def mapRemove(map: V, key: V)(using Site, Fixed): Option[V] = None
  def mapContainsKey(map: V, key: V)(using Site, Fixed): Option[V] = None
  def mapContainsValue(map: V, value: V)(using Site, Fixed): Option[V] = None
  def mapKeySet(map: V)(using Site, Fixed): Option[V] = None
  def mapValues(map: V)(using Site, Fixed): Option[V] = None
  def mapEntrySet(map: V)(using Site, Fixed): Option[V] = None
  def mapSize(map: V)(using Site, Fixed): Option[V] = None
  def mapIsEmpty(map: V)(using Site, Fixed): Option[V] = None
  def mapHashCode(map: V)(using Site, Fixed): Option[V] = None
  def mapToString(map: V)(using Site, Fixed): Option[V] = None
  def mapEquals(map: V, o: V)(using Site, Fixed): Option[V] = None
  // the constructor of EnumMap with the class of the keys
  def enumMapInit(map: V, keyType: V)(using Site, Fixed): Option[V] = None
  def mapClear(map: V)(using Site, Fixed): Option[V] = None
  def mapReplace(map: V, key: V, value: V)(using Site, Fixed): Option[V] = None
  def mapReplace(map: V, key: V, oldValue: V, newValue: V)(using Site, Fixed): Option[V] = None
  def mapRemove(map: V, key: V, value: V)(using Site, Fixed): Option[V] = None
  // the methods that call functions of the program on the keys and values
  def mapForEach(map: V, action: V)(using Site, Fixed): Option[V] = None
  def mapReplaceAll(map: V, function: V)(using Site, Fixed): Option[V] = None
  def mapComputeIfAbsent(map: V, key: V, mappingFunction: V)(using Site, Fixed): Option[V] = None
  def mapComputeIfPresent(map: V, key: V, remappingFunction: V)(using Site, Fixed): Option[V] = None
  def mapCompute(map: V, key: V, remappingFunction: V)(using Site, Fixed): Option[V] = None
  def mapMerge(map: V, key: V, value: V, remappingFunction: V)(using Site, Fixed): Option[V] = None
  // the clone methods of the map classes (HashMap.clone, TreeMap.clone, Hashtable.clone, ...)
  def mapClone(map: V)(using Site, Fixed): Option[V] = None
  def sortedMapFirstKey(map: V)(using Site, Fixed): Option[V] = None
  def sortedMapLastKey(map: V)(using Site, Fixed): Option[V] = None
  def sortedMapHeadMap(map: V, toKey: V)(using Site, Fixed): Option[V] = None
  def sortedMapTailMap(map: V, fromKey: V)(using Site, Fixed): Option[V] = None
  def sortedMapSubMap(map: V, fromKey: V, toKey: V)(using Site, Fixed): Option[V] = None
  def navigableMapFloorKey(map: V, key: V)(using Site, Fixed): Option[V] = None
  def navigableMapCeilingKey(map: V, key: V)(using Site, Fixed): Option[V] = None
  def navigableMapHigherKey(map: V, key: V)(using Site, Fixed): Option[V] = None
  def navigableMapLowerKey(map: V, key: V)(using Site, Fixed): Option[V] = None
  def navigableMapFirstEntry(map: V)(using Site, Fixed): Option[V] = None
  def navigableMapLastEntry(map: V)(using Site, Fixed): Option[V] = None
  def navigableMapPollFirstEntry(map: V)(using Site, Fixed): Option[V] = None
  def navigableMapPollLastEntry(map: V)(using Site, Fixed): Option[V] = None
  def navigableMapFloorEntry(map: V, key: V)(using Site, Fixed): Option[V] = None
  def navigableMapCeilingEntry(map: V, key: V)(using Site, Fixed): Option[V] = None
  def navigableMapHigherEntry(map: V, key: V)(using Site, Fixed): Option[V] = None
  def navigableMapLowerEntry(map: V, key: V)(using Site, Fixed): Option[V] = None
  def navigableMapNavigableKeySet(map: V)(using Site, Fixed): Option[V] = None
  def navigableMapDescendingKeySet(map: V)(using Site, Fixed): Option[V] = None
  def navigableMapDescendingMap(map: V)(using Site, Fixed): Option[V] = None
  def dictionaryKeys(dictionary: V)(using Site, Fixed): Option[V] = None
  def dictionaryElements(dictionary: V)(using Site, Fixed): Option[V] = None
  def hashtableContains(table: V, value: V)(using Site, Fixed): Option[V] = None
  // java.util.Properties: the property of a key (the value if it is a string), with a default value; setProperty puts
  // the property and returns the previous value
  def propertiesGetProperty(props: V, key: V)(using Site, Fixed): Option[V] = None
  def propertiesGetProperty(props: V, key: V, defaultValue: V)(using Site, Fixed): Option[V] = None
  def propertiesSetProperty(props: V, key: V, value: V)(using Site, Fixed): Option[V] = None
  def propertiesLoad(props: V, in: V)(using Site, Fixed): Option[V] = None
  def propertiesPropertyNames(props: V)(using Site, Fixed): Option[V] = None
  def propertiesStringPropertyNames(props: V)(using Site, Fixed): Option[V] = None

  // the resources of the program (ProjectResources): the streams of the resources that the class loader of the
  // application finds on the class path
  def classGetResourceAsStream(cls: V, name: V)(using Site, Fixed): Option[V] = None
  def classLoaderGetResourceAsStream(loader: V, name: V)(using Site, Fixed): Option[V] = None
  def classLoaderGetSystemResourceAsStream(name: V)(using Site, Fixed): Option[V] = None
  def classGetResource(cls: V, name: V)(using Site, Fixed): Option[V] = None
  def classLoaderGetResource(loader: V, name: V)(using Site, Fixed): Option[V] = None
  def classLoaderGetSystemResource(name: V)(using Site, Fixed): Option[V] = None
  def urlOpenStream(url: V)(using Site, Fixed): Option[V] = None
  // Properties(Properties defaults): getProperty looks up the keys that the properties do not have in the defaults
  def propertiesInitDefaults(props: V, defaults: V)(using Site, Fixed): Option[V] = None

  // java.util.StringTokenizer: the tokens of the string
  def stringTokenizerInit(t: V, str: V)(using Site, Fixed): Option[V] = None
  def stringTokenizerInit(t: V, str: V, delimiters: V)(using Site, Fixed): Option[V] = None
  def stringTokenizerInit(t: V, str: V, delimiters: V, returnDelimiters: V)(using Site, Fixed): Option[V] = None
  def stringTokenizerNextToken(t: V)(using Site, Fixed): Option[V] = None
  // nextToken(String) changes the delimiters
  def stringTokenizerNextTokenWithDelimiters(t: V, delimiters: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.util.Iterator, ListIterator, Enumeration and Map.Entry

  def iteratorHasNext(it: V)(using Site, Fixed): Option[V] = None
  def iteratorNext(it: V)(using Site, Fixed): Option[V] = None
  def iteratorRemove(it: V)(using Site, Fixed): Option[V] = None
  def iteratorForEachRemaining(it: V, action: V)(using Site, Fixed): Option[V] = None
  def listIteratorHasPrevious(it: V)(using Site, Fixed): Option[V] = None
  def listIteratorPrevious(it: V)(using Site, Fixed): Option[V] = None
  def listIteratorNextIndex(it: V)(using Site, Fixed): Option[V] = None
  def listIteratorPreviousIndex(it: V)(using Site, Fixed): Option[V] = None
  def listIteratorSet(it: V, e: V)(using Site, Fixed): Option[V] = None
  def listIteratorAdd(it: V, e: V)(using Site, Fixed): Option[V] = None
  def enumerationHasMoreElements(e: V)(using Site, Fixed): Option[V] = None
  def enumerationNextElement(e: V)(using Site, Fixed): Option[V] = None
  def entryGetKey(entry: V)(using Site, Fixed): Option[V] = None
  def entryGetValue(entry: V)(using Site, Fixed): Option[V] = None
  def simpleEntryInit(entry: V, key: V, value: V)(using Site, Fixed): Option[V] = None
  def simpleEntryInitFrom(entry: V, other: V)(using Site, Fixed): Option[V] = None
  def entryToString(entry: V)(using Site, Fixed): Option[V] = None
  def entryEquals(entry: V, o: V)(using Site, Fixed): Option[V] = None
  def entryHashCode(entry: V)(using Site, Fixed): Option[V] = None
  def entrySetValue(entry: V, value: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // java.sql.DriverManager

  def driverManagerRegisterDriver(driver: V)(using Site, Fixed): Option[V] = None
  def driverManagerRegisterDriver(driver: V, action: V)(using Site, Fixed): Option[V] = None
  def driverManagerDeregisterDriver(driver: V)(using Site, Fixed): Option[V] = None
  def driverManagerGetConnection(url: V)(using Site, Fixed): Option[V] = None
  def driverManagerGetConnection(url: V, info: V)(using Site, Fixed): Option[V] = None
  def driverManagerGetConnection(url: V, user: V, password: V)(using Site, Fixed): Option[V] = None
  def driverManagerGetDriver(url: V)(using Site, Fixed): Option[V] = None
  def driverManagerGetDrivers()(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // JAXP and StAX (java.xml): the configuration, the factories and the parsers

  def securitySupportReadConfig(name: V, stax: V)(using Site, Fixed): Option[V] = None
  def securitySupportGetContextClassLoader()(using Site, Fixed): Option[V] = None
  def securitySupportGetResourceBundle(bundle: V, locale: V)(using Site, Fixed): Option[V] = None
  def jdkXmlConfigLoadConfig(config: V, stax: V)(using Site, Fixed): Option[V] = None

  def documentBuilderFactoryNewInstance()(using Site, Fixed): Option[V] = None
  def documentBuilderFactoryNewInstance(factoryClassName: V, classLoader: V)(using Site, Fixed): Option[V] = None
  def saxParserFactoryNewInstance()(using Site, Fixed): Option[V] = None
  def saxParserFactoryNewInstance(factoryClassName: V, classLoader: V)(using Site, Fixed): Option[V] = None
  def transformerFactoryNewInstance()(using Site, Fixed): Option[V] = None
  def transformerFactoryNewInstance(factoryClassName: V, classLoader: V)(using Site, Fixed): Option[V] = None
  def datatypeFactoryNewInstance()(using Site, Fixed): Option[V] = None
  def datatypeFactoryNewInstance(factoryClassName: V, classLoader: V)(using Site, Fixed): Option[V] = None
  def xmlInputFactoryNewInstance()(using Site, Fixed): Option[V] = None
  def xmlInputFactoryNewInstance(factoryId: V, classLoader: V)(using Site, Fixed): Option[V] = None
  def xmlInputFactoryNewFactory()(using Site, Fixed): Option[V] = None
  def xmlInputFactoryNewFactory(factoryId: V, classLoader: V)(using Site, Fixed): Option[V] = None
  def xmlOutputFactoryNewInstance()(using Site, Fixed): Option[V] = None
  def xmlOutputFactoryNewFactory()(using Site, Fixed): Option[V] = None
  def xmlOutputFactoryNewFactory(factoryId: V, classLoader: V)(using Site, Fixed): Option[V] = None
  def xmlEventFactoryNewInstance()(using Site, Fixed): Option[V] = None
  def xmlEventFactoryNewInstance(factoryId: V, classLoader: V)(using Site, Fixed): Option[V] = None
  def xmlEventFactoryNewFactory()(using Site, Fixed): Option[V] = None
  def xmlEventFactoryNewFactory(factoryId: V, classLoader: V)(using Site, Fixed): Option[V] = None
  def schemaFactoryNewInstance(schemaLanguage: V)(using Site, Fixed): Option[V] = None
  def schemaFactoryNewInstance(schemaLanguage: V, factoryClassName: V, classLoader: V)(using Site, Fixed): Option[V] = None
  def xPathFactoryNewInstance()(using Site, Fixed): Option[V] = None
  def xPathFactoryNewInstance(uri: V)(using Site, Fixed): Option[V] = None
  def xPathFactoryNewInstance(uri: V, factoryClassName: V, classLoader: V)(using Site, Fixed): Option[V] = None
  def xmlReaderFactoryCreateXMLReader()(using Site, Fixed): Option[V] = None
  def xmlReaderFactoryCreateXMLReader(className: V)(using Site, Fixed): Option[V] = None

  // the methods of the parsers: org.xml.sax.XMLReader, org.xml.sax.Parser (SAX 1), javax.xml.parsers.DocumentBuilder
  // and javax.xml.parsers.SAXParser. A class of the JDK that implements both XMLReader and Parser has the operations
  // of XMLReader for their common methods.
  def xmlReaderSetContentHandler(reader: V, handler: V)(using Site, Fixed): Option[V] = None
  def xmlReaderSetErrorHandler(reader: V, handler: V)(using Site, Fixed): Option[V] = None
  def xmlReaderSetDTDHandler(reader: V, handler: V)(using Site, Fixed): Option[V] = None
  def xmlReaderSetEntityResolver(reader: V, resolver: V)(using Site, Fixed): Option[V] = None
  def xmlReaderSetProperty(reader: V, name: V, value: V)(using Site, Fixed): Option[V] = None
  // parse(InputSource) and parse(String)
  def xmlReaderParse(reader: V, input: V)(using Site, Fixed): Option[V] = None
  def sax1ParserSetDocumentHandler(parser: V, handler: V)(using Site, Fixed): Option[V] = None
  def sax1ParserSetErrorHandler(parser: V, handler: V)(using Site, Fixed): Option[V] = None
  def sax1ParserSetDTDHandler(parser: V, handler: V)(using Site, Fixed): Option[V] = None
  def sax1ParserSetEntityResolver(parser: V, resolver: V)(using Site, Fixed): Option[V] = None
  // parse(InputSource) and parse(String)
  def sax1ParserParse(parser: V, input: V)(using Site, Fixed): Option[V] = None
  def documentBuilderSetErrorHandler(builder: V, handler: V)(using Site, Fixed): Option[V] = None
  def documentBuilderSetEntityResolver(builder: V, resolver: V)(using Site, Fixed): Option[V] = None
  // parse(InputStream), parse(String), parse(File) and parse(InputSource)
  def documentBuilderParse(builder: V, input: V)(using Site, Fixed): Option[V] = None
  def documentBuilderParse(builder: V, input: V, systemId: V)(using Site, Fixed): Option[V] = None
  // parse(input, handler) with an InputStream, String, File or InputSource and a HandlerBase or DefaultHandler
  def saxParserParse(parser: V, input: V, handler: V)(using Site, Fixed): Option[V] = None
  def saxParserParse(parser: V, input: V, handler: V, systemId: V)(using Site, Fixed): Option[V] = None

  // -------------------------------------------------------------------------------------------------------------
  // the shared dispatch from JDK methods to operations

  override def modeledMethods: Set[String] = methodOps.keySet ++ stackOps.keySet

  // the operations of the families for the methods that a class of the JDK in the family declares (the families of
  // collections and maps share the operations of the constructors)
  override def operationKeys: Set[String] = modeledMethods ++ Set(RegisterNativesKey) ++
    families.flatMap: f =>
      val classes = f.types.flatMap(t => modelProject.classHierarchy.allSubtypes(t, reflexive = true)).flatMap(modelProject.classFile)
      f.ops.keySet.filter((name, desc) => classes.exists(_.findMethod(name, MethodDescriptor(desc)).exists(m => !m.isStatic && (m.isPublic || m.isProtected)))).map(familyKey(f, _))

  // the key of the operation of a family for the method with the name and descriptor
  private def familyKey(f: Family, key: (String, String)): String = s"${f.types.head.fqn}.${key._1}${key._2}"

  private val RegisterNativesKey = "*.registerNatives()V"

  override protected def resolve(mth: Method): Option[(String, Op)] =
    val cls = mth.classFile.thisType
    val key = (mth.name, mth.descriptor.toJVMDescriptor)
    val fullKey = MethodModels.key(mth)
    methodOps.get(fullKey).orElse(stackOps.get(fullKey)).map(fullKey -> _)
      .orElse(Option.when(mth.isNative && key == ("registerNatives", "()V"))(RegisterNativesKey -> ((_ => registerNatives(cls)): Op)))
      .orElse:
        // the methods of the classes of the JDK that implement or extend the interfaces and classes of the families,
        // also the methods that the classes inherit from a superclass outside the family (e.g., hasNext of the
        // iterators of HashMap, HashMap$KeyIterator, ..., is declared by HashMap$HashIterator, which does not implement
        // Iterator): those of a class whose concrete subclasses are all in the family
        if mth.isStatic || !modelProject.isLibraryType(cls) then None
        else families.iterator.filter(f => f.types.exists(t => isLibrarySubtype(cls, t) || subclassesIn(cls, t)))
          .flatMap(f => f.ops.get(key).map(familyKey(f, key) -> _)).nextOption()

  // whether the class has concrete subclasses and all of them are subtypes of the type
  private def subclassesIn(cls: ClassType, t: ClassType): Boolean =
    val concrete = modelProject.classHierarchy.allSubtypes(cls, reflexive = false).iterator
      .flatMap(modelProject.classFile).filter(c => !c.isAbstract && !c.isInterfaceDeclaration).toSeq
    concrete.nonEmpty && concrete.forall(c => isLibrarySubtype(c.thisType, t))

  private val Coll = "Ljava/util/Collection;"
  private val StreamD = "Ljava/util/stream/Stream;"
  private val OptionalD = "Ljava/util/Optional;"
  private val Pred = "Ljava/util/function/Predicate;"
  private val Func = "Ljava/util/function/Function;"
  private val Cons = "Ljava/util/function/Consumer;"

  private val AtomicRef = "java/util/concurrent/atomic/AtomicReference"

  // the methods of a class or interface of the JDK, by their declaring class, name and descriptor
  protected lazy val methodOps: Map[String, Op] = Map(
    op(s"java/lang/Object.hashCode()I")(a => objectHashCode(a(0))),
    op(s"java/lang/Object.clone()$Obj")(a => objectClone(a(0))),
    op(s"java/lang/Object.notify()V")(a => objectNotify(a(0))),
    op(s"java/lang/Object.notifyAll()V")(a => objectNotifyAll(a(0))),
    op(s"java/lang/Object.wait0(J)V")(a => objectWait0(a(0), a(1))),

    op(s"java/lang/System.arraycopy(${Obj}I${Obj}II)V")(a => systemArraycopy(a(0), a(1), a(2), a(3), a(4))),
    op(s"java/lang/System.identityHashCode($Obj)I")(a => systemIdentityHashCode(a(0))),
    op(s"java/lang/System.currentTimeMillis()J")(_ => systemCurrentTimeMillis()),
    op(s"java/lang/System.nanoTime()J")(_ => systemNanoTime()),
    op(s"java/lang/System.getenv($Str)$Str")(a => systemGetenv(a(0))),
    op(s"java/lang/System.setProperty($Str$Str)$Str")(a => systemSetProperty(a(0), a(1))),
    op(s"java/lang/Runtime.availableProcessors()I")(a => runtimeAvailableProcessors(a(0))),
    op(s"java/lang/Thread.currentThread()Ljava/lang/Thread;")(_ => threadCurrentThread()),
    op(s"java/lang/Throwable.fillInStackTrace(I)Ljava/lang/Throwable;")(a => throwableFillInStackTrace(a(0), a(1))),
    op(s"java/lang/Runtime.gc()V")(a => runtimeGc(a(0))),
    op(s"java/lang/Runtime.freeMemory()J")(a => runtimeFreeMemory(a(0))),
    op(s"java/lang/Runtime.totalMemory()J")(a => runtimeTotalMemory(a(0))),
    op(s"java/lang/Runtime.maxMemory()J")(a => runtimeMaxMemory(a(0))),
    op(s"java/lang/Thread.getNextThreadIdOffset()J")(_ => threadGetNextThreadIdOffset()),
    op(s"java/lang/Thread.getThreads()[Ljava/lang/Thread;")(_ => threadGetThreads()),
    op(s"java/lang/Thread.holdsLock($Obj)Z")(a => threadHoldsLock(a(0))),
    op(s"java/lang/Thread.setPriority0(I)V")(a => threadSetPriority0(a(0), a(1))),
    op(s"java/lang/Thread.interrupt0()V")(a => threadInterrupt0(a(0))),
    op(s"java/lang/Thread.start0()V")(a => threadStart0(a(0))),
    op(s"java/lang/Thread.sleep0(J)V")(a => threadSleep0(a(0))),
    op(s"java/lang/Thread.sleepNanos0(J)V")(a => threadSleep0(a(0))),
    op(s"java/lang/Thread.yield0()V")(_ => threadYield0()),
    op(s"java/lang/Thread.currentCarrierThread()Ljava/lang/Thread;")(_ => threadCurrentCarrierThread()),
    op(s"java/lang/Thread.ensureMaterializedForStackWalk($Obj)V")(a => threadEnsureMaterializedForStackWalk(a(0))),
    op(s"java/lang/Thread.dumpThreads([Ljava/lang/Thread;)[[Ljava/lang/StackTraceElement;")(a => threadDumpThreads(a(0))),
    op(s"java/security/AccessController.doPrivileged(Ljava/security/PrivilegedAction;)$Obj")(a => accessControllerDoPrivileged(a(0), exceptionAction = false)),
    op(s"java/security/AccessController.doPrivileged(Ljava/security/PrivilegedAction;Ljava/security/AccessControlContext;)$Obj")(a => accessControllerDoPrivileged(a(0), exceptionAction = false)),
    op(s"java/security/AccessController.doPrivileged(Ljava/security/PrivilegedAction;Ljava/security/AccessControlContext;[Ljava/security/Permission;)$Obj")(a => accessControllerDoPrivileged(a(0), exceptionAction = false)),
    op(s"java/security/AccessController.doPrivileged(Ljava/security/PrivilegedExceptionAction;)$Obj")(a => accessControllerDoPrivileged(a(0), exceptionAction = true)),
    op(s"java/security/AccessController.doPrivileged(Ljava/security/PrivilegedExceptionAction;Ljava/security/AccessControlContext;)$Obj")(a => accessControllerDoPrivileged(a(0), exceptionAction = true)),
    op(s"java/security/AccessController.doPrivileged(Ljava/security/PrivilegedExceptionAction;Ljava/security/AccessControlContext;[Ljava/security/Permission;)$Obj")(a => accessControllerDoPrivileged(a(0), exceptionAction = true)),
    op(s"java/security/AccessController.doPrivilegedWithCombiner(Ljava/security/PrivilegedAction;)$Obj")(a => accessControllerDoPrivileged(a(0), exceptionAction = false)),
    op(s"java/security/AccessController.doPrivilegedWithCombiner(Ljava/security/PrivilegedAction;Ljava/security/AccessControlContext;[Ljava/security/Permission;)$Obj")(a => accessControllerDoPrivileged(a(0), exceptionAction = false)),
    op(s"java/security/AccessController.doPrivilegedWithCombiner(Ljava/security/PrivilegedExceptionAction;)$Obj")(a => accessControllerDoPrivileged(a(0), exceptionAction = true)),
    op(s"java/security/AccessController.doPrivilegedWithCombiner(Ljava/security/PrivilegedExceptionAction;Ljava/security/AccessControlContext;[Ljava/security/Permission;)$Obj")(a => accessControllerDoPrivileged(a(0), exceptionAction = true)),
    op(s"java/lang/Thread.<init>(Ljava/lang/Runnable;)V")(a => threadInitWithTask(a(0), a(1))),
    op(s"java/lang/Thread.<init>(Ljava/lang/Runnable;$Str)V")(a => threadInitWithTask(a(0), a(1))),
    op(s"java/lang/Thread.<init>(Ljava/lang/ThreadGroup;Ljava/lang/Runnable;)V")(a => threadInitWithTask(a(0), a(2))),
    op(s"java/lang/Thread.<init>(Ljava/lang/ThreadGroup;Ljava/lang/Runnable;$Str)V")(a => threadInitWithTask(a(0), a(2))),
    op(s"java/lang/Thread.<init>(Ljava/lang/ThreadGroup;Ljava/lang/Runnable;${Str}J)V")(a => threadInitWithTask(a(0), a(2))),
    op(s"java/lang/Thread.<init>(Ljava/lang/ThreadGroup;Ljava/lang/Runnable;${Str}JZ)V")(a => threadInitWithTask(a(0), a(2))),
    op(s"java/lang/Thread.setUncaughtExceptionHandler(Ljava/lang/Thread$$UncaughtExceptionHandler;)V")(a => threadSetUncaughtExceptionHandler(a(0), a(1))),
    op(s"java/lang/Thread.start()V")(a => threadStart(a(0))),
    op(s"jdk/internal/loader/NativeLibraries.findBuiltinLib($Str)$Str")(a => nativeLibrariesFindBuiltinLib(a(0))),
    op(s"java/lang/ProcessEnvironment.environ()[[B")(_ => processEnvironmentEnviron()),
    op(s"java/lang/System.mapLibraryName($Str)$Str")(a => systemMapLibraryName(a(0))),
    op(s"java/security/AccessController.getStackAccessControlContext()Ljava/security/AccessControlContext;")(_ => accessControllerGetStackAccessControlContext()),
    op(s"java/security/AccessController.getInheritedAccessControlContext()Ljava/security/AccessControlContext;")(_ => accessControllerGetInheritedAccessControlContext()),
    op(s"java/lang/NullPointerException.getExtendedNPEMessage()$Str")(a => nullPointerExceptionGetExtendedNPEMessage(a(0))),
    op(s"java/lang/StackStreamFactory.checkStackWalkModes()Z")(_ => stackStreamFactoryCheckStackWalkModes()),
    op(s"java/lang/StackStreamFactory$$AbstractStackWalker.callStackWalk(JILjdk/internal/vm/ContinuationScope;Ljdk/internal/vm/Continuation;II[$Obj)$Obj")(a =>
      abstractStackWalkerCallStackWalk(a(0), a(1), a(2), a(3), a(4), a(5), a(6), a(7))),
    op(s"java/lang/StackStreamFactory$$AbstractStackWalker.fetchStackFrames(JJII[$Obj)I")(a =>
      abstractStackWalkerFetchStackFrames(a(0), a(1), a(2), a(3), a(4), a(5))),
    op(s"java/lang/StackStreamFactory$$AbstractStackWalker.callStackWalk(IILjdk/internal/vm/ContinuationScope;Ljdk/internal/vm/Continuation;II[$Obj)$Obj")(a =>
      abstractStackWalkerCallStackWalkCount(a(0), a(1), a(2), a(3), a(4), a(5), a(6), a(7))),
    op(s"java/lang/StackStreamFactory$$AbstractStackWalker.fetchStackFrames(IJIII[$Obj)I")(a =>
      abstractStackWalkerFetchStackFramesCount(a(0), a(1), a(2), a(3), a(4), a(5), a(6))),
    op(s"java/lang/StackFrameInfo.expandStackFrameInfo()V")(a => stackFrameInfoExpandStackFrameInfo(a(0))),
    op(s"java/lang/StackStreamFactory$$AbstractStackWalker.setContinuation(J[${Obj}Ljdk/internal/vm/Continuation;)V")(a =>
      abstractStackWalkerSetContinuation(a(0), a(1), a(2), a(3))),
    op(s"java/lang/StackWalker.walk(Ljava/util/function/Function;)$Obj")(a => stackWalkerWalk(a(0), a(1))),
    op(s"java/lang/StackWalker.forEach(Ljava/util/function/Consumer;)V")(a => stackWalkerForEach(a(0), a(1))),
    op(s"java/lang/StackTraceElement.initStackTraceElement(Ljava/lang/StackTraceElement;Ljava/lang/StackFrameInfo;)V")(a =>
      stackTraceElementInitStackTraceElement(a(0), a(1))),

    op(s"java/lang/ThreadLocal.<init>()V")(a => threadLocalInit(a(0))),
    op(s"java/lang/ThreadLocal.get()$Obj")(a => threadLocalGet(a(0))),
    op(s"java/lang/ThreadLocal.set($Obj)V")(a => threadLocalSet(a(0), a(1))),
    op(s"java/lang/ThreadLocal.remove()V")(a => threadLocalRemove(a(0))),
    op(s"java/lang/ThreadLocal.initialValue()$Obj")(a => threadLocalInitialValue(a(0))),
    op(s"java/lang/ThreadLocal.withInitial(Ljava/util/function/Supplier;)Ljava/lang/ThreadLocal;")(a => threadLocalWithInitial(a(0))),
    op(s"java/lang/ThreadLocal$$SuppliedThreadLocal.initialValue()$Obj")(a => suppliedThreadLocalInitialValue(a(0))),

    op(s"java/util/AbstractMap$$SimpleEntry.<init>($Obj$Obj)V")(a => simpleEntryInit(a(0), a(1), a(2))),
    op(s"java/util/AbstractMap$$SimpleEntry.<init>(Ljava/util/Map$$Entry;)V")(a => simpleEntryInitFrom(a(0), a(1))),
    op(s"java/util/AbstractMap$$SimpleImmutableEntry.<init>($Obj$Obj)V")(a => simpleEntryInit(a(0), a(1), a(2))),
    op(s"java/util/AbstractMap$$SimpleImmutableEntry.<init>(Ljava/util/Map$$Entry;)V")(a => simpleEntryInitFrom(a(0), a(1))),
    op(s"$AtomicRef.<init>()V")(a => atomicReferenceInit(a(0), None)),
    op(s"$AtomicRef.<init>($Obj)V")(a => atomicReferenceInit(a(0), Some(a(1)))),
    op(s"$AtomicRef.toString()$Str")(a => atomicReferenceToString(a(0))),
    op(s"$AtomicRef.getAndUpdate(Ljava/util/function/UnaryOperator;)$Obj")(a => atomicReferenceUpdate(a(0), a(1), None, false)),
    op(s"$AtomicRef.updateAndGet(Ljava/util/function/UnaryOperator;)$Obj")(a => atomicReferenceUpdate(a(0), a(1), None, true)),
    op(s"$AtomicRef.getAndAccumulate(${Obj}Ljava/util/function/BinaryOperator;)$Obj")(a => atomicReferenceUpdate(a(0), a(2), Some(a(1)), false)),
    op(s"$AtomicRef.accumulateAndGet(${Obj}Ljava/util/function/BinaryOperator;)$Obj")(a => atomicReferenceUpdate(a(0), a(2), Some(a(1)), true)))
    ++ Seq("get", "getPlain", "getOpaque", "getAcquire").map(n => op(s"$AtomicRef.$n()$Obj")(a => atomicReferenceGet(a(0))))
    ++ Seq("set", "lazySet", "setPlain", "setOpaque", "setRelease").map(n => op(s"$AtomicRef.$n($Obj)V")(a => atomicReferenceSet(a(0), a(1))))
    ++ Seq("compareAndSet", "weakCompareAndSet", "weakCompareAndSetPlain", "weakCompareAndSetVolatile", "weakCompareAndSetAcquire",
      "weakCompareAndSetRelease").map(n => op(s"$AtomicRef.$n($Obj$Obj)Z")(a => atomicReferenceCompareAndSet(a(0), a(1), a(2))))
    ++ Seq("compareAndExchange", "compareAndExchangeAcquire", "compareAndExchangeRelease")
      .map(n => op(s"$AtomicRef.$n($Obj$Obj)$Obj")(a => atomicReferenceGetAndSet(a(0), a(2))))
    ++ Seq(op(s"$AtomicRef.getAndSet($Obj)$Obj")(a => atomicReferenceGetAndSet(a(0), a(1)))) ++ Seq(

    op(s"java/lang/ref/Reference.get0()$Obj")(a => referenceGet0(a(0))),
    op(s"java/lang/ref/Reference.refersTo0($Obj)Z")(a => referenceRefersTo0(a(0), a(1))),
    op(s"java/lang/ref/Reference.clear0()V")(a => referenceClear0(a(0))),
    op(s"java/lang/ref/PhantomReference.clear0()V")(a => referenceClear0(a(0))),
    op(s"java/lang/ref/PhantomReference.refersTo0($Obj)Z")(a => phantomReferenceRefersTo0(a(0), a(1))),


    op(s"java/lang/Float.floatToRawIntBits(F)I")(a => floatFloatToRawIntBits(a(0))),
    op(s"java/lang/Float.intBitsToFloat(I)F")(a => floatIntBitsToFloat(a(0))),
    op(s"java/lang/Double.doubleToRawLongBits(D)J")(a => doubleDoubleToRawLongBits(a(0))),
    op(s"java/lang/Double.longBitsToDouble(J)D")(a => doubleLongBitsToDouble(a(0))),
    op(s"java/lang/StringUTF16.isBigEndian()Z")(_ => stringUTF16IsBigEndian()),
    op(s"java/lang/String.intern()$Str")(a => stringIntern(a(0))),
    op(s"java/lang/String.toUpperCase()$Str")(a => stringToUpperCase(a(0))),
    op(s"java/lang/String.toLowerCase()$Str")(a => stringToLowerCase(a(0))),
    op(s"java/lang/String.concat($Str)$Str")(a => stringConcat(a(0), a(1))),
    op(s"java/lang/String.substring(I)$Str")(a => stringSubstring(a(0), a(1))),
    op(s"java/lang/String.substring(II)$Str")(a => stringSubstring(a(0), a(1), a(2))),
    op(s"java/lang/String.toString()$Str")(a => stringToString(a(0))),
    op(s"java/lang/String.length()I")(a => stringLength(a(0))),
    op(s"java/lang/String.isEmpty()Z")(a => stringIsEmpty(a(0))),
    op(s"java/lang/String.hashCode()I")(a => stringHashCode(a(0))),
    op(s"java/lang/String.equals($Obj)Z")(a => stringEquals(a(0), a(1))),
    op(s"java/lang/String.startsWith($Str)Z")(a => stringStartsWith(a(0), a(1))),
    op(s"java/lang/String.endsWith($Str)Z")(a => stringEndsWith(a(0), a(1))),
    op(s"java/lang/String.valueOf($Obj)$Str")(a => stringValueOfObject(a(0))),
    op(s"java/lang/Object.toString()$Str")(a => objectToString(a(0))),
    op(s"java/lang/Object.equals($Obj)Z")(a => objectEquals(a(0), a(1))),
    op(s"java/lang/Enum.equals($Obj)Z")(a => enumEquals(a(0), a(1))),
    op(s"java/lang/String.trim()$Str")(a => stringTrim(a(0))),
    op(s"java/lang/String.replace(CC)$Str")(a => stringReplaceChar(a(0), a(1), a(2))),
    op(s"java/lang/String.replace(Ljava/lang/CharSequence;Ljava/lang/CharSequence;)$Str")(a => stringReplace(a(0), a(1), a(2))),
    op(s"java/lang/String.charAt(I)C")(a => stringCharAt(a(0), a(1))),
    op(s"java/lang/String.indexOf(I)I")(a => stringIndexOfChar(a(0), a(1))),
    op(s"java/lang/String.indexOf($Str)I")(a => stringIndexOf(a(0), a(1))),
    op(s"java/lang/String.contains(Ljava/lang/CharSequence;)Z")(a => stringContains(a(0), a(1))),
    op(s"java/lang/String.equalsIgnoreCase($Str)Z")(a => stringEqualsIgnoreCase(a(0), a(1))),
    op(s"java/lang/String.split($Str)[$Str")(a => stringSplit(a(0), a(1))),
    op(s"java/lang/String.split(${Str}I)[$Str")(a => stringSplit(a(0), a(1), a(2))),
    op(s"java/lang/String.toCharArray()[C")(a => stringToCharArray(a(0))),
    op(s"java/lang/String.getBytes()[B")(a => stringGetBytes(a(0))),
    op(s"java/lang/Integer.toString(I)$Str")(a => primitiveToString(a(0), IntegerType)),
    op(s"java/lang/Long.toString(J)$Str")(a => primitiveToString(a(0), LongType)),
    op(s"java/lang/Short.toString(S)$Str")(a => primitiveToString(a(0), ShortType)),
    op(s"java/lang/Byte.toString(B)$Str")(a => primitiveToString(a(0), ByteType)),
    op(s"java/lang/Character.toString(C)$Str")(a => primitiveToString(a(0), CharType)),
    op(s"java/lang/Boolean.toString(Z)$Str")(a => primitiveToString(a(0), BooleanType)),
    op(s"java/lang/Float.toString(F)$Str")(a => primitiveToString(a(0), FloatType)),
    op(s"java/lang/Double.toString(D)$Str")(a => primitiveToString(a(0), DoubleType)),
    op(s"java/lang/Integer.toString()$Str")(a => boxToString(a(0))),
    op(s"java/lang/Long.toString()$Str")(a => boxToString(a(0))),
    op(s"java/lang/Short.toString()$Str")(a => boxToString(a(0))),
    op(s"java/lang/Byte.toString()$Str")(a => boxToString(a(0))),
    op(s"java/lang/Character.toString()$Str")(a => boxToString(a(0))),
    op(s"java/lang/Boolean.toString()$Str")(a => boxToString(a(0))),
    op(s"java/lang/Float.toString()$Str")(a => boxToString(a(0))),
    op(s"java/lang/Double.toString()$Str")(a => boxToString(a(0))),
    op(s"java/lang/Integer.toBinaryString(I)$Str")(a => unsignedToString(a(0), IntegerType, 1)),
    op(s"java/lang/Integer.toOctalString(I)$Str")(a => unsignedToString(a(0), IntegerType, 3)),
    op(s"java/lang/Integer.toHexString(I)$Str")(a => unsignedToString(a(0), IntegerType, 4)),
    op(s"java/lang/Long.toBinaryString(J)$Str")(a => unsignedToString(a(0), LongType, 1)),
    op(s"java/lang/Long.toOctalString(J)$Str")(a => unsignedToString(a(0), LongType, 3)),
    op(s"java/lang/Long.toHexString(J)$Str")(a => unsignedToString(a(0), LongType, 4)),
    op(s"java/lang/Enum.<init>(${Str}I)V")(a => enumInit(a(0), a(1), a(2))),
    op(s"java/lang/Enum.name()$Str")(a => enumName(a(0))),
    op(s"java/lang/Enum.toString()$Str")(a => enumToString(a(0))),
    op(s"java/lang/Enum.ordinal()I")(a => enumOrdinal(a(0))),
    op(s"java/lang/Enum.valueOf(Ljava/lang/Class;$Str)Ljava/lang/Enum;")(a => enumValueOf(a(0), a(1))),

    op(s"java/io/PrintStream.print(Z)V")(a => printStreamPrintBoolean(a(0), a(1))),
    op(s"java/io/PrintStream.print(C)V")(a => printStreamPrintChar(a(0), a(1))),
    op(s"java/io/PrintStream.print(I)V")(a => printStreamPrintInt(a(0), a(1))),
    op(s"java/io/PrintStream.print(J)V")(a => printStreamPrintLong(a(0), a(1))),
    op(s"java/io/PrintStream.print(F)V")(a => printStreamPrintFloat(a(0), a(1))),
    op(s"java/io/PrintStream.print(D)V")(a => printStreamPrintDouble(a(0), a(1))),
    op(s"java/io/PrintStream.print([C)V")(a => printStreamPrintChars(a(0), a(1))),
    op(s"java/io/PrintStream.print($Str)V")(a => printStreamPrintString(a(0), a(1))),
    op(s"java/io/PrintStream.print($Obj)V")(a => printStreamPrintObject(a(0), a(1))),
    op(s"java/io/PrintStream.println()V")(a => printStreamPrintln(a(0))),
    op(s"java/io/PrintStream.println(Z)V")(a => printStreamPrintlnBoolean(a(0), a(1))),
    op(s"java/io/PrintStream.println(C)V")(a => printStreamPrintlnChar(a(0), a(1))),
    op(s"java/io/PrintStream.println(I)V")(a => printStreamPrintlnInt(a(0), a(1))),
    op(s"java/io/PrintStream.println(J)V")(a => printStreamPrintlnLong(a(0), a(1))),
    op(s"java/io/PrintStream.println(F)V")(a => printStreamPrintlnFloat(a(0), a(1))),
    op(s"java/io/PrintStream.println(D)V")(a => printStreamPrintlnDouble(a(0), a(1))),
    op(s"java/io/PrintStream.println([C)V")(a => printStreamPrintlnChars(a(0), a(1))),
    op(s"java/io/PrintStream.println($Str)V")(a => printStreamPrintlnString(a(0), a(1))),
    op(s"java/io/PrintStream.println($Obj)V")(a => printStreamPrintlnObject(a(0), a(1))),
    op(s"java/io/PrintStream.write(I)V")(a => printStreamWrite(a(0), a(1))),
    op(s"java/io/PrintStream.flush()V")(a => printStreamFlush(a(0))),
    op(s"java/io/PrintStream.printf($Str[$Obj)Ljava/io/PrintStream;")(a => printStreamFormat(a(0), a(1), a(2))),
    op(s"java/io/PrintStream.format($Str[$Obj)Ljava/io/PrintStream;")(a => printStreamFormat(a(0), a(1), a(2))),

    op(s"java/lang/invoke/MethodHandles.lookup()Ljava/lang/invoke/MethodHandles$$Lookup;")(_ => methodHandlesLookup()),

    op(s"jdk/internal/misc/CDS.isDumpingClassList0()Z")(_ => cdsIsDumpingClassList0()),
    op(s"jdk/internal/misc/CDS.getCDSConfigStatus()I")(_ => cdsGetCDSConfigStatus()),
    op(s"jdk/internal/misc/CDS.isDumpingArchive0()Z")(_ => cdsIsDumpingArchive0()),
    op(s"jdk/internal/misc/CDS.isSharingEnabled0()Z")(_ => cdsIsSharingEnabled0()),
    op(s"jdk/internal/misc/CDS.getRandomSeedForDumping()J")(_ => cdsGetRandomSeedForDumping()),
    op(s"jdk/internal/misc/CDS.initializeFromArchive($Cls)V")(a => cdsInitializeFromArchive(a(0))),
    op(s"jdk/internal/misc/VM.getSavedProperty($Str)$Str")(a => vmGetSavedProperty(a(0))),
    op(s"jdk/internal/misc/VM.initialize()V")(_ => vmInitialize()),
    op(s"jdk/internal/misc/VM.getNanoTimeAdjustment(J)J")(a => vmGetNanoTimeAdjustment(a(0))),
    op(s"java/lang/ProcessHandleImpl.initNative()V")(_ => processHandleInitNative()),
    op(s"java/net/InetAddress.init()V")(_ => inetAddressInit()),
    op(s"java/io/ObjectStreamClass.initNative()V")(_ => objectStreamClassInitNative()),
    op(s"java/util/TimeZone.getSystemTimeZoneID($Str)$Str")(a => timeZoneGetSystemTimeZoneID(a(0))),
    op(s"java/lang/ProcessHandleImpl.getCurrentPid0()J")(_ => processHandleGetCurrentPid0()),
    op(s"java/lang/ProcessHandleImpl.isAlive0(J)J")(a => processHandleIsAlive0(a(0))),
    op(s"java/lang/ProcessHandleImpl.parent0(JJ)J")(a => processHandleParent0(a(0), a(1))),
    op(s"java/lang/ProcessHandleImpl.destroy0(JJZ)Z")(a => processHandleDestroy0(a(0), a(1), a(2))),
    op(s"java/lang/ProcessHandleImpl.getProcessPids0(J[J[J[J)I")(a => processHandleGetProcessPids0(a(0), a(1), a(2), a(3))),
    op(s"java/lang/ProcessHandleImpl.completion(JZ)Ljava/util/concurrent/CompletableFuture;")(a => processHandleCompletion(a(0), a(1))),
    op(s"java/lang/ProcessImpl.init()V")(_ => processImplInit()),
    op(s"java/lang/ProcessImpl.forkAndExec(I[B[B[BI[BI[B[IZ)I")(a => processImplForkAndExec(a(0), a(1), a(2), a(3), a(4), a(5), a(6), a(7), a(8), a(9), a(10))),
    op(s"java/util/concurrent/atomic/AtomicLong.VMSupportsCS8()Z")(_ => atomicLongVMSupportsCS8()),
    op(s"jdk/internal/util/ArraysSupport.vectorizedMismatch(${Obj}J${Obj}JII)I")(a => arraysSupportVectorizedMismatch(a(0), a(1), a(2), a(3), a(4), a(5))),
    op(s"jdk/internal/access/SharedSecrets.getJavaLangAccess()Ljdk/internal/access/JavaLangAccess;")(_ => sharedSecretsGetJavaLangAccess()),
    op(s"jdk/internal/misc/PreviewFeatures.isPreviewEnabled()Z")(_ => previewFeaturesIsPreviewEnabled()),
    op(s"jdk/internal/vm/ContinuationSupport.isSupported0()Z")(_ => continuationSupportIsSupported0()),
    op(s"jdk/internal/loader/BootLoader.setBootLoaderUnnamedModule0(Ljava/lang/Module;)V")(a => bootLoaderSetBootLoaderUnnamedModule0(a(0))),
    op(s"jdk/internal/loader/BootLoader.getSystemPackageNames()[$Str")(_ => bootLoaderGetSystemPackageNames()),
    op(s"jdk/internal/loader/BootLoader.getSystemPackageLocation($Str)$Str")(a => bootLoaderGetSystemPackageLocation(a(0))),
    op(s"java/lang/Thread.getStackTrace0()$Obj")(a => threadGetStackTrace0(a(0))),
    op(s"java/lang/ref/Finalizer.isFinalizationEnabled()Z")(_ => finalizerIsFinalizationEnabled()),
    op(s"java/lang/Thread.clearInterruptEvent()V")(_ => threadClearInterruptEvent()),

    op(s"java/util/ServiceLoader.load($Cls)Ljava/util/ServiceLoader;")(a => serviceLoaderLoad(a(0))),
    op(s"java/util/ServiceLoader.load(${Cls}Ljava/lang/ClassLoader;)Ljava/util/ServiceLoader;")(a => serviceLoaderLoad(a(0), a(1))),
    op(s"java/util/ServiceLoader.loadInstalled($Cls)Ljava/util/ServiceLoader;")(a => serviceLoaderLoadInstalled(a(0))),
    op(s"java/util/ServiceLoader.load(Ljava/lang/ModuleLayer;$Cls)Ljava/util/ServiceLoader;")(a => serviceLoaderLoadFromLayer(a(0), a(1))),
    op(s"java/util/ServiceLoader.iterator()Ljava/util/Iterator;")(a => serviceLoaderIterator(a(0))),
    op(s"java/util/ServiceLoader.reload()V")(a => serviceLoaderReload(a(0))),
    op(s"java/util/ServiceLoader.newLookupIterator()Ljava/util/Iterator;")(a => serviceLoaderNewLookupIterator(a(0))),
    op(s"java/lang/Iterable.forEach(Ljava/util/function/Consumer;)V")(a => iterableForEach(a(0), a(1))),

    op(s"java/util/Objects.requireNonNull($Obj)$Obj")(a => objectsRequireNonNull(a(0))),
    op(s"java/util/Objects.requireNonNull($Obj$Str)$Obj")(a => objectsRequireNonNull(a(0), a(1))),
    op(s"java/util/Objects.requireNonNull(${Obj}Ljava/util/function/Supplier;)$Obj")(a => objectsRequireNonNullSupplier(a(0), a(1))),
    op(s"java/util/Objects.requireNonNullElse($Obj$Obj)$Obj")(a => objectsRequireNonNullElse(a(0), a(1))),
    op(s"java/util/Arrays.asList([$Obj)Ljava/util/List;")(a => arraysAsList(a(0))),
    op(s"java/util/Collections.unmodifiableCollection($Coll)$Coll")(a => collectionsUnmodifiableCollection(a(0))),
    op(s"java/util/Collections.synchronizedCollection($Coll)$Coll")(a => collectionsSynchronizedCollection(a(0))),
    op(s"java/util/Collections.unmodifiableList(Ljava/util/List;)Ljava/util/List;")(a => collectionsUnmodifiableList(a(0))),
    op(s"java/util/Collections.synchronizedList(Ljava/util/List;)Ljava/util/List;")(a => collectionsSynchronizedList(a(0))),
    op(s"java/util/Collections.unmodifiableSet(Ljava/util/Set;)Ljava/util/Set;")(a => collectionsUnmodifiableSet(a(0))),
    op(s"java/util/Collections.synchronizedSet(Ljava/util/Set;)Ljava/util/Set;")(a => collectionsSynchronizedSet(a(0))),
    op(s"java/util/Collections.unmodifiableSortedSet(Ljava/util/SortedSet;)Ljava/util/SortedSet;")(a => collectionsUnmodifiableSortedSet(a(0))),
    op(s"java/util/Collections.unmodifiableMap(Ljava/util/Map;)Ljava/util/Map;")(a => collectionsUnmodifiableMap(a(0))),
    op(s"java/util/Collections.synchronizedMap(Ljava/util/Map;)Ljava/util/Map;")(a => collectionsSynchronizedMap(a(0))),
    op(s"java/util/Collections.unmodifiableSortedMap(Ljava/util/SortedMap;)Ljava/util/SortedMap;")(a => collectionsUnmodifiableSortedMap(a(0))),
    op(s"java/util/Collections.singletonList($Obj)Ljava/util/List;")(a => collectionsSingletonList(a(0))),
    op(s"java/util/Collections.singleton($Obj)Ljava/util/Set;")(a => collectionsSingleton(a(0))),
    op(s"java/util/Collections.singletonMap($Obj$Obj)Ljava/util/Map;")(a => collectionsSingletonMap(a(0), a(1))),
    op(s"java/util/Collections.emptyList()Ljava/util/List;")(_ => collectionsEmptyList()),
    op(s"java/util/Collections.emptySet()Ljava/util/Set;")(_ => collectionsEmptySet()),
    op(s"java/util/Collections.emptyMap()Ljava/util/Map;")(_ => collectionsEmptyMap()),
    op(s"java/util/Collections.addAll(${Coll}[$Obj)Z")(a => collectionsAddAll(a(0), a(1))),
    op(s"java/util/Collections.sort(Ljava/util/List;)V")(a => collectionsSort(a(0))),
    op(s"java/util/Collections.sort(Ljava/util/List;Ljava/util/Comparator;)V")(a => collectionsSort(a(0), a(1))),
    op(s"java/util/Collections.reverse(Ljava/util/List;)V")(a => collectionsReverse(a(0))),
    op(s"java/util/Collections.shuffle(Ljava/util/List;)V")(a => collectionsShuffle(a(0))),
    op(s"java/util/Collections.shuffle(Ljava/util/List;Ljava/util/Random;)V")(a => collectionsShuffle(a(0))),
    op(s"java/util/Collections.max($Coll)$Obj")(a => collectionsMax(a(0))),
    op(s"java/util/Collections.min($Coll)$Obj")(a => collectionsMin(a(0))),
    op(s"java/util/Collections.max(${Coll}Ljava/util/Comparator;)$Obj")(a => collectionsMax(a(0), a(1))),
    op(s"java/util/Collections.min(${Coll}Ljava/util/Comparator;)$Obj")(a => collectionsMin(a(0), a(1))),
    op(s"java/util/Collections.nCopies(I$Obj)Ljava/util/List;")(a => collectionsNCopies(a(1))),
    op(s"java/util/List.of([$Obj)Ljava/util/List;")(a => listOfArray(a(0))),
    op(s"java/util/EnumSet.allOf(Ljava/lang/Class;)Ljava/util/EnumSet;")(a => enumSetAllOf(a(0))),
    op(s"java/util/EnumSet.noneOf(Ljava/lang/Class;)Ljava/util/EnumSet;")(a => enumSetNoneOf(a(0))),
    op(s"java/util/EnumSet.of(Ljava/lang/Enum;[Ljava/lang/Enum;)Ljava/util/EnumSet;")(a => enumSetOf(Seq(a(0)), Some(a(1)))),
    op(s"java/util/EnumSet.range(Ljava/lang/Enum;Ljava/lang/Enum;)Ljava/util/EnumSet;")(a => enumSetRange(a(0), a(1))),
    op(s"java/util/EnumSet.copyOf($Coll)Ljava/util/EnumSet;")(a => enumSetCopyOf(a(0))),
    op(s"java/util/EnumSet.copyOf(Ljava/util/EnumSet;)Ljava/util/EnumSet;")(a => enumSetCopyOf(a(0))),
    op(s"java/util/List.copyOf($Coll)Ljava/util/List;")(a => listCopyOf(a(0))),
    op(s"java/util/Set.of([$Obj)Ljava/util/Set;")(a => setOfArray(a(0))),
    op(s"java/util/Set.copyOf($Coll)Ljava/util/Set;")(a => setCopyOf(a(0))),
    op(s"java/util/Map.ofEntries([Ljava/util/Map$$Entry;)Ljava/util/Map;")(a => mapOfEntries(a(0))),
    op(s"java/util/Map.copyOf(Ljava/util/Map;)Ljava/util/Map;")(a => mapCopyOf(a(0))),
    op(s"java/util/Map.entry($Obj$Obj)Ljava/util/Map$$Entry;")(a => mapEntry(a(0), a(1))),

    op(s"java/sql/DriverManager.registerDriver(Ljava/sql/Driver;)V")(a => driverManagerRegisterDriver(a(0))),
    op(s"java/sql/DriverManager.registerDriver(Ljava/sql/Driver;Ljava/sql/DriverAction;)V")(a => driverManagerRegisterDriver(a(0), a(1))),
    op(s"java/sql/DriverManager.deregisterDriver(Ljava/sql/Driver;)V")(a => driverManagerDeregisterDriver(a(0))),
    op(s"java/sql/DriverManager.getConnection($Str)Ljava/sql/Connection;")(a => driverManagerGetConnection(a(0))),
    op(s"java/sql/DriverManager.getConnection(${Str}Ljava/util/Properties;)Ljava/sql/Connection;")(a => driverManagerGetConnection(a(0), a(1))),
    op(s"java/sql/DriverManager.getConnection($Str$Str$Str)Ljava/sql/Connection;")(a => driverManagerGetConnection(a(0), a(1), a(2))),
    op(s"java/sql/DriverManager.getDriver($Str)Ljava/sql/Driver;")(a => driverManagerGetDriver(a(0))),
    op(s"java/sql/DriverManager.getDrivers()Ljava/util/Enumeration;")(_ => driverManagerGetDrivers()),

    op(s"jdk/xml/internal/SecuritySupport.readConfig(${Str}Z)$Str")(a => securitySupportReadConfig(a(0), a(1))),
    op(s"jdk/xml/internal/SecuritySupport.getContextClassLoader()Ljava/lang/ClassLoader;")(_ => securitySupportGetContextClassLoader()),
    op(s"jdk/xml/internal/SecuritySupport.getResourceBundle(${Str}Ljava/util/Locale;)Ljava/util/ResourceBundle;")(a => securitySupportGetResourceBundle(a(0), a(1))),
    op(s"jdk/xml/internal/JdkXmlConfig.loadConfig(Z)V")(a => jdkXmlConfigLoadConfig(a(0), a(1))),

    op(s"javax/xml/parsers/DocumentBuilderFactory.newInstance()Ljavax/xml/parsers/DocumentBuilderFactory;")(_ => documentBuilderFactoryNewInstance()),
    op(s"javax/xml/parsers/DocumentBuilderFactory.newInstance(${Str}Ljava/lang/ClassLoader;)Ljavax/xml/parsers/DocumentBuilderFactory;")(a => documentBuilderFactoryNewInstance(a(0), a(1))),
    op(s"javax/xml/parsers/SAXParserFactory.newInstance()Ljavax/xml/parsers/SAXParserFactory;")(_ => saxParserFactoryNewInstance()),
    op(s"javax/xml/parsers/SAXParserFactory.newInstance(${Str}Ljava/lang/ClassLoader;)Ljavax/xml/parsers/SAXParserFactory;")(a => saxParserFactoryNewInstance(a(0), a(1))),
    op(s"javax/xml/transform/TransformerFactory.newInstance()Ljavax/xml/transform/TransformerFactory;")(_ => transformerFactoryNewInstance()),
    op(s"javax/xml/transform/TransformerFactory.newInstance(${Str}Ljava/lang/ClassLoader;)Ljavax/xml/transform/TransformerFactory;")(a => transformerFactoryNewInstance(a(0), a(1))),
    op(s"javax/xml/datatype/DatatypeFactory.newInstance()Ljavax/xml/datatype/DatatypeFactory;")(_ => datatypeFactoryNewInstance()),
    op(s"javax/xml/datatype/DatatypeFactory.newInstance(${Str}Ljava/lang/ClassLoader;)Ljavax/xml/datatype/DatatypeFactory;")(a => datatypeFactoryNewInstance(a(0), a(1))),
    op(s"javax/xml/stream/XMLInputFactory.newInstance()Ljavax/xml/stream/XMLInputFactory;")(_ => xmlInputFactoryNewInstance()),
    op(s"javax/xml/stream/XMLInputFactory.newInstance(${Str}Ljava/lang/ClassLoader;)Ljavax/xml/stream/XMLInputFactory;")(a => xmlInputFactoryNewInstance(a(0), a(1))),
    op(s"javax/xml/stream/XMLInputFactory.newFactory()Ljavax/xml/stream/XMLInputFactory;")(_ => xmlInputFactoryNewFactory()),
    op(s"javax/xml/stream/XMLInputFactory.newFactory(${Str}Ljava/lang/ClassLoader;)Ljavax/xml/stream/XMLInputFactory;")(a => xmlInputFactoryNewFactory(a(0), a(1))),
    op(s"javax/xml/stream/XMLOutputFactory.newInstance()Ljavax/xml/stream/XMLOutputFactory;")(_ => xmlOutputFactoryNewInstance()),
    op(s"javax/xml/stream/XMLOutputFactory.newFactory()Ljavax/xml/stream/XMLOutputFactory;")(_ => xmlOutputFactoryNewFactory()),
    op(s"javax/xml/stream/XMLOutputFactory.newFactory(${Str}Ljava/lang/ClassLoader;)Ljavax/xml/stream/XMLOutputFactory;")(a => xmlOutputFactoryNewFactory(a(0), a(1))),
    op(s"javax/xml/stream/XMLEventFactory.newInstance()Ljavax/xml/stream/XMLEventFactory;")(_ => xmlEventFactoryNewInstance()),
    op(s"javax/xml/stream/XMLEventFactory.newInstance(${Str}Ljava/lang/ClassLoader;)Ljavax/xml/stream/XMLEventFactory;")(a => xmlEventFactoryNewInstance(a(0), a(1))),
    op(s"javax/xml/stream/XMLEventFactory.newFactory()Ljavax/xml/stream/XMLEventFactory;")(_ => xmlEventFactoryNewFactory()),
    op(s"javax/xml/stream/XMLEventFactory.newFactory(${Str}Ljava/lang/ClassLoader;)Ljavax/xml/stream/XMLEventFactory;")(a => xmlEventFactoryNewFactory(a(0), a(1))),
    op(s"javax/xml/validation/SchemaFactory.newInstance($Str)Ljavax/xml/validation/SchemaFactory;")(a => schemaFactoryNewInstance(a(0))),
    op(s"javax/xml/validation/SchemaFactory.newInstance($Str${Str}Ljava/lang/ClassLoader;)Ljavax/xml/validation/SchemaFactory;")(a => schemaFactoryNewInstance(a(0), a(1), a(2))),
    op(s"javax/xml/xpath/XPathFactory.newInstance()Ljavax/xml/xpath/XPathFactory;")(_ => xPathFactoryNewInstance()),
    op(s"javax/xml/xpath/XPathFactory.newInstance($Str)Ljavax/xml/xpath/XPathFactory;")(a => xPathFactoryNewInstance(a(0))),
    op(s"javax/xml/xpath/XPathFactory.newInstance($Str${Str}Ljava/lang/ClassLoader;)Ljavax/xml/xpath/XPathFactory;")(a => xPathFactoryNewInstance(a(0), a(1), a(2))),
    op(s"org/xml/sax/helpers/XMLReaderFactory.createXMLReader()Lorg/xml/sax/XMLReader;")(_ => xmlReaderFactoryCreateXMLReader()),
    op(s"org/xml/sax/helpers/XMLReaderFactory.createXMLReader($Str)Lorg/xml/sax/XMLReader;")(a => xmlReaderFactoryCreateXMLReader(a(0))),
  ) ++ guavaFactories ++ sizedFactories ++ streamFactories ++ (1 to 5).map(n =>
    op(s"java/util/EnumSet.of(${"Ljava/lang/Enum;" * n})Ljava/util/EnumSet;")(a => enumSetOf(a.take(n), None))
  ) ++ (0 to 10).flatMap(n => Seq(
    op(s"java/util/List.of(${Obj * n})Ljava/util/List;")(a => listOf(a.take(n))),
    op(s"java/util/Set.of(${Obj * n})Ljava/util/Set;")(a => setOf(a.take(n))),
    op(s"java/util/Map.of(${Obj * (2 * n)})Ljava/util/Map;")(a => mapOf(a.take(2 * n))))
  ) ++ Seq(BooleanType, CharType, IntegerType, LongType, FloatType, DoubleType).map(t =>
    op(s"java/lang/String.valueOf(${t.toJVMTypeName})$Str")(a => stringValueOfPrimitive(a(0), t))
  ) ++ Seq("java/lang/StringBuilder", "java/lang/StringBuffer").flatMap(cls => Seq(
    op(s"$cls.<init>()V")(a => stringBuilderInit(a(0))),
    op(s"$cls.<init>(I)V")(a => stringBuilderInitCapacity(a(0), a(1))),
    op(s"$cls.<init>($Str)V")(a => stringBuilderInitString(a(0), a(1))),
    op(s"$cls.toString()$Str")(a => stringBuilderToString(a(0))),
    op(s"$cls.length()I")(a => stringBuilderLength(a(0)))) ++
    Seq[FieldType](ClassType.String, ClassType.Object, BooleanType, CharType, IntegerType, LongType, FloatType, DoubleType).map(t =>
      op(s"$cls.append(${t.toJVMTypeName})L$cls;")(a => stringBuilderAppend(a(0), a(1), t)))
  ) ++ Seq("Z", "B", "C", "S", "I", "J", "F", "D", Obj).flatMap(t => Seq(
    op(s"java/util/Arrays.fill([$t$t)V")(a => arraysFill(a(0), a(1))),
    op(s"java/util/Arrays.fill([${t}II$t)V")(a => arraysFill(a(0), a(1), a(2), a(3))),
    op(s"java/util/Arrays.copyOf([${t}I)[$t")(a => arraysCopyOf(a(0), a(1))),
    op(s"java/util/Arrays.copyOfRange([${t}II)[$t")(a => arraysCopyOfRange(a(0), a(1), a(2))))
  ) ++ Seq(
    op(s"java/util/Arrays.copyOf([${Obj}I$Cls)[$Obj")(a => arraysCopyOf(a(0), a(1), a(2))),
    op(s"java/util/Arrays.copyOfRange([${Obj}II$Cls)[$Obj")(a => arraysCopyOfRange(a(0), a(1), a(2), a(3))),
    op(s"java/util/Vector.copyInto([$Obj)V")(a => vectorCopyInto(a(0), a(1))),
    op(s"java/util/Properties.getProperty($Str)$Str")(a => propertiesGetProperty(a(0), a(1))),
    op(s"java/util/Properties.getProperty($Str$Str)$Str")(a => propertiesGetProperty(a(0), a(1), a(2))),
    op(s"java/util/Properties.setProperty($Str$Str)$Obj")(a => propertiesSetProperty(a(0), a(1), a(2))),
    op(s"java/util/Properties.load(Ljava/io/InputStream;)V")(a => propertiesLoad(a(0), a(1))),
    op(s"java/util/Properties.propertyNames()Ljava/util/Enumeration;")(a => propertiesPropertyNames(a(0))),
    op(s"java/util/Properties.stringPropertyNames()Ljava/util/Set;")(a => propertiesStringPropertyNames(a(0))),
    op(s"java/lang/Class.getResourceAsStream($Str)Ljava/io/InputStream;")(a => classGetResourceAsStream(a(0), a(1))),
    op(s"java/lang/ClassLoader.getResourceAsStream($Str)Ljava/io/InputStream;")(a => classLoaderGetResourceAsStream(a(0), a(1))),
    op(s"java/lang/ClassLoader.getSystemResourceAsStream($Str)Ljava/io/InputStream;")(a => classLoaderGetSystemResourceAsStream(a(0))),
    op(s"java/lang/Class.getResource($Str)Ljava/net/URL;")(a => classGetResource(a(0), a(1))),
    op(s"java/lang/ClassLoader.getResource($Str)Ljava/net/URL;")(a => classLoaderGetResource(a(0), a(1))),
    op(s"java/lang/ClassLoader.getSystemResource($Str)Ljava/net/URL;")(a => classLoaderGetSystemResource(a(0))),
    op(s"java/net/URL.openStream()Ljava/io/InputStream;")(a => urlOpenStream(a(0))),
    op(s"java/util/Properties.<init>(Ljava/util/Properties;)V")(a => propertiesInitDefaults(a(0), a(1))),
    op(s"java/util/StringTokenizer.<init>($Str)V")(a => stringTokenizerInit(a(0), a(1))),
    op(s"java/util/StringTokenizer.<init>($Str$Str)V")(a => stringTokenizerInit(a(0), a(1), a(2))),
    op(s"java/util/StringTokenizer.<init>($Str${Str}Z)V")(a => stringTokenizerInit(a(0), a(1), a(2), a(3))),
    op(s"java/util/StringTokenizer.nextToken()$Str")(a => stringTokenizerNextToken(a(0))),
    op(s"java/util/StringTokenizer.nextElement()$Obj")(a => stringTokenizerNextToken(a(0))),
    op(s"java/util/StringTokenizer.nextToken($Str)$Str")(a => stringTokenizerNextTokenWithDelimiters(a(0), a(1))))

  // a family of methods: the methods of the classes of the JDK that are subtypes of one of the types, by their name
  // and descriptor
  private case class Family(types: Seq[ClassType], ops: Map[(String, String), Op])

  private val SaxInput = "Lorg/xml/sax/InputSource;"
  private val Future = "Ljava/util/concurrent/Future;"
  private val ScheduledFuture = "Ljava/util/concurrent/ScheduledFuture;"
  private val TimeUnit = "Ljava/util/concurrent/TimeUnit;"
  private val Doc = "Lorg/w3c/dom/Document;"

  private lazy val families: Seq[Family] = Seq(
    // executors and their futures (the implementations of the JDK: ThreadPoolExecutor, ScheduledThreadPoolExecutor, the
    // executors of Executors, ForkJoinPool, FutureTask, CompletableFuture, ...)
    Family(Seq(ClassType("java/util/concurrent/ExecutorService")), Map(
      op("submit", s"(Ljava/util/concurrent/Callable;)$Future")(a => executorSubmit(a(0), a(1), callable = true, None)),
      op("submit", s"(Ljava/lang/Runnable;)$Future")(a => executorSubmit(a(0), a(1), callable = false, None)),
      op("submit", s"(Ljava/lang/Runnable;$Obj)$Future")(a => executorSubmit(a(0), a(1), callable = false, Some(a(2)))))),
    Family(Seq(ClassType("java/util/concurrent/ScheduledExecutorService")), Map(
      op("schedule", s"(Ljava/util/concurrent/Callable;J$TimeUnit)$ScheduledFuture")(a => executorSchedule(a(0), a(1), a(3), callable = true)),
      op("schedule", s"(Ljava/lang/Runnable;J$TimeUnit)$ScheduledFuture")(a => executorSchedule(a(0), a(1), a(3), callable = false)))),
    Family(Seq(ClassType("java/util/concurrent/Future")), Map(
      op("get", s"()$Obj")(a => futureGet(a(0), None)),
      op("get", s"(J$TimeUnit)$Obj")(a => futureGet(a(0), Some(a(2)))))),

    Family(Seq(ClassType("java/lang/ref/Reference")), Map(
      op("<init>", s"($Obj)V")(a => referenceInit(a(0), a(1))),
      op("<init>", s"(${Obj}Ljava/lang/ref/ReferenceQueue;)V")(a => referenceInit(a(0), a(1), a(2))),
      op("get", s"()$Obj")(a => referenceGet(a(0))),
      op("refersTo", s"($Obj)Z")(a => referenceRefersTo(a(0), a(1))),
      op("enqueue", "()Z")(a => referenceEnqueue(a(0))),
      op("isEnqueued", "()Z")(a => referenceIsEnqueued(a(0))),
      op("clear", "()V")(a => referenceClear(a(0))))),

    Family(Seq(ClassType("org/xml/sax/XMLReader")), Map(
      op("setContentHandler", "(Lorg/xml/sax/ContentHandler;)V")(a => xmlReaderSetContentHandler(a(0), a(1))),
      op("setErrorHandler", "(Lorg/xml/sax/ErrorHandler;)V")(a => xmlReaderSetErrorHandler(a(0), a(1))),
      op("setDTDHandler", "(Lorg/xml/sax/DTDHandler;)V")(a => xmlReaderSetDTDHandler(a(0), a(1))),
      op("setEntityResolver", "(Lorg/xml/sax/EntityResolver;)V")(a => xmlReaderSetEntityResolver(a(0), a(1))),
      op("setProperty", s"($Str$Obj)V")(a => xmlReaderSetProperty(a(0), a(1), a(2))),
      op("parse", s"($SaxInput)V")(a => xmlReaderParse(a(0), a(1))),
      op("parse", s"($Str)V")(a => xmlReaderParse(a(0), a(1))))),
    Family(Seq(ClassType("org/xml/sax/Parser")), Map(
      op("setDocumentHandler", "(Lorg/xml/sax/DocumentHandler;)V")(a => sax1ParserSetDocumentHandler(a(0), a(1))),
      op("setErrorHandler", "(Lorg/xml/sax/ErrorHandler;)V")(a => sax1ParserSetErrorHandler(a(0), a(1))),
      op("setDTDHandler", "(Lorg/xml/sax/DTDHandler;)V")(a => sax1ParserSetDTDHandler(a(0), a(1))),
      op("setEntityResolver", "(Lorg/xml/sax/EntityResolver;)V")(a => sax1ParserSetEntityResolver(a(0), a(1))),
      op("parse", s"($SaxInput)V")(a => sax1ParserParse(a(0), a(1))),
      op("parse", s"($Str)V")(a => sax1ParserParse(a(0), a(1))))),
    Family(Seq(ClassType("javax/xml/parsers/DocumentBuilder")), Map(
      op("setErrorHandler", "(Lorg/xml/sax/ErrorHandler;)V")(a => documentBuilderSetErrorHandler(a(0), a(1))),
      op("setEntityResolver", "(Lorg/xml/sax/EntityResolver;)V")(a => documentBuilderSetEntityResolver(a(0), a(1))),
      op("parse", s"(Ljava/io/InputStream;)$Doc")(a => documentBuilderParse(a(0), a(1))),
      op("parse", s"(Ljava/io/InputStream;$Str)$Doc")(a => documentBuilderParse(a(0), a(1), a(2))),
      op("parse", s"($Str)$Doc")(a => documentBuilderParse(a(0), a(1))),
      op("parse", s"(Ljava/io/File;)$Doc")(a => documentBuilderParse(a(0), a(1))),
      op("parse", s"($SaxInput)$Doc")(a => documentBuilderParse(a(0), a(1))))),
    Family(Seq(ClassType("javax/xml/parsers/SAXParser")), Map.from(
      for input <- Seq("Ljava/io/InputStream;", Str, "Ljava/io/File;", SaxInput)
          handler <- Seq("Lorg/xml/sax/HandlerBase;", "Lorg/xml/sax/helpers/DefaultHandler;")
          entry <- Seq(op("parse", s"($input$handler)V")(a => saxParserParse(a(0), a(1), a(2)))) ++
            Option.when(input == "Ljava/io/InputStream;")(op("parse", s"($input$handler$Str)V")(a => saxParserParse(a(0), a(1), a(2), a(3))))
      yield entry)),

    // streams (of references and of primitives) and optionals
    Family(Seq(ClassType("java/util/stream/Stream")), Map(
      op("filter", s"($Pred)$StreamD")(a => streamFilter(a(0), a(1))),
      op("takeWhile", s"($Pred)$StreamD")(a => streamFilter(a(0), a(1))),
      op("dropWhile", s"($Pred)$StreamD")(a => streamFilter(a(0), a(1))),
      op("map", s"($Func)$StreamD")(a => streamMap(a(0), a(1))),
      op("flatMap", s"($Func)$StreamD")(a => streamFlatMap(a(0), a(1))),
      op("mapToInt", "(Ljava/util/function/ToIntFunction;)Ljava/util/stream/IntStream;")(a =>
        streamMapToPrimitive(a(0), a(1), "java/util/function/ToIntFunction", "applyAsInt", "(Ljava/lang/Object;)I", "java/util/stream/IntStream")),
      op("mapToLong", "(Ljava/util/function/ToLongFunction;)Ljava/util/stream/LongStream;")(a =>
        streamMapToPrimitive(a(0), a(1), "java/util/function/ToLongFunction", "applyAsLong", "(Ljava/lang/Object;)J", "java/util/stream/LongStream")),
      op("mapToDouble", "(Ljava/util/function/ToDoubleFunction;)Ljava/util/stream/DoubleStream;")(a =>
        streamMapToPrimitive(a(0), a(1), "java/util/function/ToDoubleFunction", "applyAsDouble", "(Ljava/lang/Object;)D", "java/util/stream/DoubleStream")),
      op("distinct", s"()$StreamD")(a => streamSame(a(0))),
      op("sorted", s"()$StreamD")(a => streamSorted(a(0), None)),
      op("sorted", s"(Ljava/util/Comparator;)$StreamD")(a => streamSorted(a(0), Some(a(1)))),
      op("peek", s"($Cons)$StreamD")(a => streamPeek(a(0), a(1))),
      op("limit", s"(J)$StreamD")(a => streamSame(a(0))),
      op("skip", s"(J)$StreamD")(a => streamSame(a(0))),
      op("unordered", "()Ljava/util/stream/BaseStream;")(a => streamSame(a(0))),
      op("parallel", "()Ljava/util/stream/BaseStream;")(a => streamSame(a(0))),
      op("sequential", "()Ljava/util/stream/BaseStream;")(a => streamSame(a(0))),
      op("forEach", s"($Cons)V")(a => streamForEach(a(0), a(1))),
      op("forEachOrdered", s"($Cons)V")(a => streamForEach(a(0), a(1))),
      op("collect", s"(Ljava/util/stream/Collector;)$Obj")(a => streamCollect(a(0), a(1))),
      op("toList", "()Ljava/util/List;")(a => streamToList(a(0))),
      op("toArray", s"()[$Obj")(a => streamToArray(a(0), None)),
      op("toArray", s"(Ljava/util/function/IntFunction;)[$Obj")(a => streamToArray(a(0), Some(a(1)))),
      op("findFirst", s"()$OptionalD")(a => streamFind(a(0))),
      op("findAny", s"()$OptionalD")(a => streamFind(a(0))),
      op("min", s"(Ljava/util/Comparator;)$OptionalD")(a => streamMinMax(a(0), a(1))),
      op("max", s"(Ljava/util/Comparator;)$OptionalD")(a => streamMinMax(a(0), a(1))),
      op("reduce", s"(Ljava/util/function/BinaryOperator;)$OptionalD")(a => streamReduce(a(0), None, a(1))),
      op("reduce", s"(${Obj}Ljava/util/function/BinaryOperator;)$Obj")(a => streamReduce(a(0), Some(a(1)), a(2))),
      op("anyMatch", s"($Pred)Z")(a => streamMatch(a(0), a(1))),
      op("allMatch", s"($Pred)Z")(a => streamMatch(a(0), a(1))),
      op("noneMatch", s"($Pred)Z")(a => streamMatch(a(0), a(1))),
      op("count", "()J")(a => streamCount(a(0))),
      op("iterator", "()Ljava/util/Iterator;")(a => streamIterator(a(0))),
      op("close", "()V")(a => streamClose(a(0))))),
    Family(Seq(ClassType("java/util/stream/IntStream"), ClassType("java/util/stream/LongStream"), ClassType("java/util/stream/DoubleStream")),
      Map.from(Seq(("Int", "I"), ("Long", "J"), ("Double", "D")).flatMap((t, p) => Seq(
        op("boxed", s"()$StreamD")(a => primitiveStreamBoxed(a(0), p)),
        op("mapToObj", s"(Ljava/util/function/${t}Function;)$StreamD")(a => primitiveStreamMapToObj(a(0), a(1), s"java/util/function/${t}Function", s"($p)$Obj", p)),
        op("forEach", s"(Ljava/util/function/${t}Consumer;)V")(a => primitiveStreamCall(a(0), a(1), s"java/util/function/${t}Consumer", "accept", s"($p)V", p, same = false)),
        op("filter", s"(Ljava/util/function/${t}Predicate;)Ljava/util/stream/${t}Stream;")(a => primitiveStreamCall(a(0), a(1), s"java/util/function/${t}Predicate", "test", s"($p)Z", p, same = true)),
        op("map", s"(Ljava/util/function/${t}UnaryOperator;)Ljava/util/stream/${t}Stream;")(a => primitiveStreamCall(a(0), a(1), s"java/util/function/${t}UnaryOperator", s"applyAs$t", s"($p)$p", p, same = true)),
        op("anyMatch", s"(Ljava/util/function/${t}Predicate;)Z")(a => primitiveStreamCall(a(0), a(1), s"java/util/function/${t}Predicate", "test", s"($p)Z", p, same = false)),
        op("allMatch", s"(Ljava/util/function/${t}Predicate;)Z")(a => primitiveStreamCall(a(0), a(1), s"java/util/function/${t}Predicate", "test", s"($p)Z", p, same = false)),
        op("noneMatch", s"(Ljava/util/function/${t}Predicate;)Z")(a => primitiveStreamCall(a(0), a(1), s"java/util/function/${t}Predicate", "test", s"($p)Z", p, same = false)))
      ))),
    // the methods that streams inherit from BaseStream (called on Stream, compiled as calls of BaseStream's methods)
    Family(Seq(ClassType("java/util/stream/BaseStream")), Map(
      op("iterator", "()Ljava/util/Iterator;")(a => streamIterator(a(0))),
      op("close", "()V")(a => streamClose(a(0))),
      op("unordered", "()Ljava/util/stream/BaseStream;")(a => streamSame(a(0))),
      op("parallel", "()Ljava/util/stream/BaseStream;")(a => streamSame(a(0))),
      op("sequential", "()Ljava/util/stream/BaseStream;")(a => streamSame(a(0))),
      op("onClose", "(Ljava/lang/Runnable;)Ljava/util/stream/BaseStream;")(a => streamSame(a(0))),
      op("spliterator", "()Ljava/util/Spliterator;")(a => spliteratorOf(a(0))))),
    Family(Seq(ClassType("java/util/Spliterator")), Map(
      op("forEachRemaining", s"($Cons)V")(a => spliteratorForEach(a(0), a(1))),
      op("tryAdvance", s"($Cons)Z")(a => spliteratorTryAdvance(a(0), a(1))),
      op("trySplit", "()Ljava/util/Spliterator;")(a => streamSame(a(0))))),
    Family(Seq(ClassType("java/util/Optional")), Map(
      op("get", s"()$Obj")(a => optionalGet(a(0))),
      op("orElseThrow", s"()$Obj")(a => optionalGet(a(0))),
      op("orElseThrow", s"(Ljava/util/function/Supplier;)$Obj")(a => optionalOrElseThrow(a(0), a(1))),
      op("orElse", s"($Obj)$Obj")(a => optionalOrElse(a(0), a(1))),
      op("orElseGet", s"(Ljava/util/function/Supplier;)$Obj")(a => optionalOrElseGet(a(0), a(1))),
      op("isPresent", "()Z")(a => optionalIsPresent(a(0))),
      op("isEmpty", "()Z")(a => optionalIsPresent(a(0))),
      op("ifPresent", s"($Cons)V")(a => optionalIfPresent(a(0), a(1), None)),
      op("ifPresentOrElse", s"(${Cons}Ljava/lang/Runnable;)V")(a => optionalIfPresent(a(0), a(1), Some(a(2)))),
      op("map", s"($Func)$OptionalD")(a => optionalMap(a(0), a(1))),
      op("flatMap", s"($Func)$OptionalD")(a => optionalFlatMap(a(0), a(1))),
      op("filter", s"($Pred)$OptionalD")(a => optionalFilter(a(0), a(1))),
      op("or", s"(Ljava/util/function/Supplier;)$OptionalD")(a => optionalOr(a(0), a(1))),
      op("stream", s"()$StreamD")(a => optionalStream(a(0))))),

    // collections, maps, their iterators, enumerations and entries
    Family(Seq(ClassType("java/util/Map$Entry")), Map(
      op("getKey", s"()$Obj")(a => entryGetKey(a(0))),
      op("getValue", s"()$Obj")(a => entryGetValue(a(0))),
      op("setValue", s"($Obj)$Obj")(a => entrySetValue(a(0), a(1))),
      op("toString", s"()$Str")(a => entryToString(a(0))),
      op("equals", s"($Obj)Z")(a => entryEquals(a(0), a(1))),
      op("hashCode", "()I")(a => entryHashCode(a(0))))),
    Family(Seq(ClassType("java/util/Iterator"), ClassType("java/util/Enumeration")), Map(
      op("hasNext", "()Z")(a => iteratorHasNext(a(0))),
      op("next", s"()$Obj")(a => iteratorNext(a(0))),
      op("remove", "()V")(a => iteratorRemove(a(0))),
      op("hasPrevious", "()Z")(a => listIteratorHasPrevious(a(0))),
      op("previous", s"()$Obj")(a => listIteratorPrevious(a(0))),
      op("nextIndex", "()I")(a => listIteratorNextIndex(a(0))),
      op("previousIndex", "()I")(a => listIteratorPreviousIndex(a(0))),
      op("set", s"($Obj)V")(a => listIteratorSet(a(0), a(1))),
      op("add", s"($Obj)V")(a => listIteratorAdd(a(0), a(1))),
      op("hasMoreElements", "()Z")(a => enumerationHasMoreElements(a(0))),
      op("nextElement", s"()$Obj")(a => enumerationNextElement(a(0))),
      op("forEachRemaining", "(Ljava/util/function/Consumer;)V")(a => iteratorForEachRemaining(a(0), a(1))))),
    Family(Seq(ClassType("java/util/Map"), ClassType("java/util/Dictionary")), constructorOps ++ Map(
      op("put", s"($Obj$Obj)$Obj")(a => mapPut(a(0), a(1), a(2))),
      op("putIfAbsent", s"($Obj$Obj)$Obj")(a => mapPutIfAbsent(a(0), a(1), a(2))),
      op("putAll", "(Ljava/util/Map;)V")(a => mapPutAll(a(0), a(1))),
      op("get", s"($Obj)$Obj")(a => mapGet(a(0), a(1))),
      op("getOrDefault", s"($Obj$Obj)$Obj")(a => mapGetOrDefault(a(0), a(1), a(2))),
      op("remove", s"($Obj)$Obj")(a => mapRemove(a(0), a(1))),
      op("containsKey", s"($Obj)Z")(a => mapContainsKey(a(0), a(1))),
      op("containsValue", s"($Obj)Z")(a => mapContainsValue(a(0), a(1))),
      op("contains", s"($Obj)Z")(a => hashtableContains(a(0), a(1))),
      op("keySet", "()Ljava/util/Set;")(a => mapKeySet(a(0))),
      op("values", s"()$Coll")(a => mapValues(a(0))),
      op("entrySet", "()Ljava/util/Set;")(a => mapEntrySet(a(0))),
      op("keys", "()Ljava/util/Enumeration;")(a => dictionaryKeys(a(0))),
      op("elements", "()Ljava/util/Enumeration;")(a => dictionaryElements(a(0))),
      op("size", "()I")(a => mapSize(a(0))),
      op("isEmpty", "()Z")(a => mapIsEmpty(a(0))),
      op("hashCode", "()I")(a => mapHashCode(a(0))),
      op("toString", s"()$Str")(a => mapToString(a(0))),
      op("equals", s"($Obj)Z")(a => mapEquals(a(0), a(1))),
      op("<init>", "(Ljava/lang/Class;)V")(a => enumMapInit(a(0), a(1))),
      op("<init>", "(Ljava/util/EnumMap;)V")(a => containerInitFromMap(a(0), a(1))),
      op("put", s"(Ljava/lang/Enum;$Obj)$Obj")(a => mapPut(a(0), a(1), a(2))),
      op("clear", "()V")(a => mapClear(a(0))),
      op("clone", s"()$Obj")(a => mapClone(a(0))),
      op("replace", s"($Obj$Obj)$Obj")(a => mapReplace(a(0), a(1), a(2))),
      op("replace", s"($Obj$Obj$Obj)Z")(a => mapReplace(a(0), a(1), a(2), a(3))),
      op("remove", s"($Obj$Obj)Z")(a => mapRemove(a(0), a(1), a(2))),
      op("forEach", "(Ljava/util/function/BiConsumer;)V")(a => mapForEach(a(0), a(1))),
      op("replaceAll", "(Ljava/util/function/BiFunction;)V")(a => mapReplaceAll(a(0), a(1))),
      op("computeIfAbsent", s"(${Obj}Ljava/util/function/Function;)$Obj")(a => mapComputeIfAbsent(a(0), a(1), a(2))),
      op("computeIfPresent", s"(${Obj}Ljava/util/function/BiFunction;)$Obj")(a => mapComputeIfPresent(a(0), a(1), a(2))),
      op("compute", s"(${Obj}Ljava/util/function/BiFunction;)$Obj")(a => mapCompute(a(0), a(1), a(2))),
      op("merge", s"($Obj${Obj}Ljava/util/function/BiFunction;)$Obj")(a => mapMerge(a(0), a(1), a(2), a(3))),
      op("firstKey", s"()$Obj")(a => sortedMapFirstKey(a(0))),
      op("lastKey", s"()$Obj")(a => sortedMapLastKey(a(0))),
      op("headMap", s"($Obj)Ljava/util/SortedMap;")(a => sortedMapHeadMap(a(0), a(1))),
      op("tailMap", s"($Obj)Ljava/util/SortedMap;")(a => sortedMapTailMap(a(0), a(1))),
      op("subMap", s"($Obj$Obj)Ljava/util/SortedMap;")(a => sortedMapSubMap(a(0), a(1), a(2))),
      op("floorKey", s"($Obj)$Obj")(a => navigableMapFloorKey(a(0), a(1))),
      op("ceilingKey", s"($Obj)$Obj")(a => navigableMapCeilingKey(a(0), a(1))),
      op("higherKey", s"($Obj)$Obj")(a => navigableMapHigherKey(a(0), a(1))),
      op("lowerKey", s"($Obj)$Obj")(a => navigableMapLowerKey(a(0), a(1))),
      op("firstEntry", "()Ljava/util/Map$Entry;")(a => navigableMapFirstEntry(a(0))),
      op("lastEntry", "()Ljava/util/Map$Entry;")(a => navigableMapLastEntry(a(0))),
      op("pollFirstEntry", "()Ljava/util/Map$Entry;")(a => navigableMapPollFirstEntry(a(0))),
      op("pollLastEntry", "()Ljava/util/Map$Entry;")(a => navigableMapPollLastEntry(a(0))),
      op("floorEntry", s"($Obj)Ljava/util/Map$$Entry;")(a => navigableMapFloorEntry(a(0), a(1))),
      op("ceilingEntry", s"($Obj)Ljava/util/Map$$Entry;")(a => navigableMapCeilingEntry(a(0), a(1))),
      op("higherEntry", s"($Obj)Ljava/util/Map$$Entry;")(a => navigableMapHigherEntry(a(0), a(1))),
      op("lowerEntry", s"($Obj)Ljava/util/Map$$Entry;")(a => navigableMapLowerEntry(a(0), a(1))),
      op("navigableKeySet", "()Ljava/util/NavigableSet;")(a => navigableMapNavigableKeySet(a(0))),
      op("comparator", "()Ljava/util/Comparator;")(a => sortedComparator(a(0))),
      op("descendingKeySet", "()Ljava/util/NavigableSet;")(a => navigableMapDescendingKeySet(a(0))),
      op("descendingMap", "()Ljava/util/NavigableMap;")(a => navigableMapDescendingMap(a(0))))),
    Family(Seq(ClassType("java/util/Collection")), constructorOps ++ Map(
      op("add", s"($Obj)Z")(a => collectionAdd(a(0), a(1))),
      op("addAll", s"($Coll)Z")(a => collectionAddAll(a(0), a(1))),
      op("contains", s"($Obj)Z")(a => collectionContains(a(0), a(1))),
      op("containsAll", s"($Coll)Z")(a => collectionContainsAll(a(0), a(1))),
      op("remove", s"($Obj)Z")(a => collectionRemove(a(0), a(1))),
      op("removeAll", s"($Coll)Z")(a => collectionRemoveAll(a(0), a(1))),
      op("retainAll", s"($Coll)Z")(a => collectionRetainAll(a(0), a(1))),
      op("iterator", "()Ljava/util/Iterator;")(a => collectionIterator(a(0))),
      op("toArray", s"()[$Obj")(a => collectionToArray(a(0))),
      op("toArray", s"([$Obj)[$Obj")(a => collectionToArray(a(0), a(1))),
      op("size", "()I")(a => collectionSize(a(0))),
      op("isEmpty", "()Z")(a => collectionIsEmpty(a(0))),
      op("hashCode", "()I")(a => collectionHashCode(a(0))),
      op("toString", s"()$Str")(a => collectionToString(a(0))),
      op("equals", s"($Obj)Z")(a => collectionEquals(a(0), a(1))),
      op("clear", "()V")(a => collectionClear(a(0))),
      op("clone", s"()$Obj")(a => collectionClone(a(0))),
      op("forEach", "(Ljava/util/function/Consumer;)V")(a => iterableForEach(a(0), a(1))),
      op("stream", s"()$StreamD")(a => collectionStream(a(0))),
      op("parallelStream", s"()$StreamD")(a => collectionStream(a(0))),
      op("spliterator", "()Ljava/util/Spliterator;")(a => spliteratorOf(a(0))),
      op("comparator", "()Ljava/util/Comparator;")(a => sortedComparator(a(0))),
      op("removeIf", "(Ljava/util/function/Predicate;)Z")(a => collectionRemoveIf(a(0), a(1))),
      op("replaceAll", "(Ljava/util/function/UnaryOperator;)V")(a => listReplaceAll(a(0), a(1))),
      op("sort", "(Ljava/util/Comparator;)V")(a => listSort(a(0), a(1))),
      op("toArray", "(Ljava/util/function/IntFunction;)[Ljava/lang/Object;")(a => collectionToArrayGenerator(a(0), a(1))),
      op("trimToSize", "()V")(a => collectionTrimToSize(a(0))),
      op("ensureCapacity", "(I)V")(a => collectionEnsureCapacity(a(0), a(1))),
      op("add", s"(I$Obj)V")(a => listAdd(a(0), a(1), a(2))),
      op("addAll", s"(I$Coll)Z")(a => listAddAll(a(0), a(1), a(2))),
      op("get", s"(I)$Obj")(a => listGet(a(0), a(1))),
      op("set", s"(I$Obj)$Obj")(a => listSet(a(0), a(1), a(2))),
      op("remove", s"(I)$Obj")(a => listRemoveAt(a(0), a(1))),
      op("indexOf", s"($Obj)I")(a => listIndexOf(a(0), a(1))),
      op("lastIndexOf", s"($Obj)I")(a => listLastIndexOf(a(0), a(1))),
      op("listIterator", "()Ljava/util/ListIterator;")(a => listListIterator(a(0))),
      op("listIterator", "(I)Ljava/util/ListIterator;")(a => listListIterator(a(0), a(1))),
      op("subList", "(II)Ljava/util/List;")(a => listSubList(a(0), a(1), a(2))),
      op("addFirst", s"($Obj)V")(a => sequencedAddFirst(a(0), a(1))),
      op("addLast", s"($Obj)V")(a => sequencedAddLast(a(0), a(1))),
      op("getFirst", s"()$Obj")(a => sequencedGetFirst(a(0))),
      op("getLast", s"()$Obj")(a => sequencedGetLast(a(0))),
      op("removeFirst", s"()$Obj")(a => sequencedRemoveFirst(a(0))),
      op("removeLast", s"()$Obj")(a => sequencedRemoveLast(a(0))),
      op("offer", s"($Obj)Z")(a => queueOffer(a(0), a(1))),
      op("element", s"()$Obj")(a => queueElement(a(0))),
      op("remove", s"()$Obj")(a => queueRemove(a(0))),
      op("peek", s"()$Obj")(a => queuePeek(a(0))),
      op("poll", s"()$Obj")(a => queuePoll(a(0))),
      op("offerFirst", s"($Obj)Z")(a => dequeOfferFirst(a(0), a(1))),
      op("offerLast", s"($Obj)Z")(a => dequeOfferLast(a(0), a(1))),
      op("push", s"($Obj)V")(a => dequePush(a(0), a(1))),
      op("pop", s"()$Obj")(a => dequePop(a(0))),
      op("peekFirst", s"()$Obj")(a => dequePeekFirst(a(0))),
      op("peekLast", s"()$Obj")(a => dequePeekLast(a(0))),
      op("descendingIterator", "()Ljava/util/Iterator;")(a => dequeDescendingIterator(a(0))),
      op("pollFirst", s"()$Obj")(a => collectionPollFirst(a(0))),
      op("pollLast", s"()$Obj")(a => collectionPollLast(a(0))),
      op("first", s"()$Obj")(a => sortedSetFirst(a(0))),
      op("last", s"()$Obj")(a => sortedSetLast(a(0))),
      op("headSet", s"($Obj)Ljava/util/SortedSet;")(a => sortedSetHeadSet(a(0), a(1))),
      op("tailSet", s"($Obj)Ljava/util/SortedSet;")(a => sortedSetTailSet(a(0), a(1))),
      op("subSet", s"($Obj$Obj)Ljava/util/SortedSet;")(a => sortedSetSubSet(a(0), a(1), a(2))),
      op("ceiling", s"($Obj)$Obj")(a => navigableSetCeiling(a(0), a(1))),
      op("floor", s"($Obj)$Obj")(a => navigableSetFloor(a(0), a(1))),
      op("higher", s"($Obj)$Obj")(a => navigableSetHigher(a(0), a(1))),
      op("lower", s"($Obj)$Obj")(a => navigableSetLower(a(0), a(1))),
      op("descendingSet", "()Ljava/util/NavigableSet;")(a => navigableSetDescendingSet(a(0))),
      op("addElement", s"($Obj)V")(a => vectorAddElement(a(0), a(1))),
      op("insertElementAt", s"(${Obj}I)V")(a => vectorInsertElementAt(a(0), a(1), a(2))),
      op("setElementAt", s"(${Obj}I)V")(a => vectorSetElementAt(a(0), a(1), a(2))),
      op("elementAt", s"(I)$Obj")(a => vectorElementAt(a(0), a(1))),
      op("firstElement", s"()$Obj")(a => vectorFirstElement(a(0))),
      op("lastElement", s"()$Obj")(a => vectorLastElement(a(0))),
      op("removeElement", s"($Obj)Z")(a => vectorRemoveElement(a(0), a(1))),
      op("removeElementAt", "(I)V")(a => vectorRemoveElementAt(a(0), a(1))),
      op("removeAllElements", "()V")(a => vectorRemoveAllElements(a(0))),
      op("elements", "()Ljava/util/Enumeration;")(a => vectorElements(a(0))),
      op("capacity", "()I")(a => vectorCapacity(a(0))))),
  )

  // the factories of streams, optionals and collectors
  private lazy val streamFactories: Seq[(String, Op)] =
    val C = "Ljava/util/stream/Collector;"
    val S = "Ljava/util/stream/Collectors"
    val Fn = "Ljava/util/function/Function;"
    val Sup = "Ljava/util/function/Supplier;"
    val Bin = "Ljava/util/function/BinaryOperator;"
    val CS = "Ljava/lang/CharSequence;"
    def collector(name: String, params: String, kind: String) =
      op(s"java/util/stream/Collectors.$name($params)$C")(a => collectorOf(kind, a))
    Seq(
      op(s"java/util/stream/Stream.of($Obj)$StreamD")(a => streamOf(a(0), array = false)),
      op(s"java/util/stream/Stream.ofNullable($Obj)$StreamD")(a => streamOf(a(0), array = false)),
      op(s"java/util/stream/Stream.of([$Obj)$StreamD")(a => streamOf(a(0), array = true)),
      op(s"java/util/Arrays.stream([$Obj)$StreamD")(a => streamOf(a(0), array = true)),
      op(s"java/util/stream/Stream.empty()$StreamD")(_ => streamEmpty()),
      op(s"java/util/stream/StreamSupport.stream(Ljava/util/Spliterator;Z)$StreamD")(a => streamOfSpliterator(a(0))),
      op(s"java/util/Spliterators.spliterator(${Coll}I)Ljava/util/Spliterator;")(a => spliteratorOf(a(0))),
      op(s"java/util/Spliterators.spliteratorUnknownSize(Ljava/util/Iterator;I)Ljava/util/Spliterator;")(a => spliteratorOf(a(0))),
      op(s"java/util/Spliterators.spliterator(Ljava/util/Iterator;JI)Ljava/util/Spliterator;")(a => spliteratorOf(a(0))),
      op(s"java/util/stream/Stream.concat($StreamD$StreamD)$StreamD")(a => streamConcat(a(0), a(1))),
      op(s"java/util/stream/IntStream.range(II)Ljava/util/stream/IntStream;")(_ => primitiveStream("java/util/stream/IntStream")),
      op(s"java/util/stream/IntStream.rangeClosed(II)Ljava/util/stream/IntStream;")(_ => primitiveStream("java/util/stream/IntStream")),
      op(s"java/util/stream/LongStream.range(JJ)Ljava/util/stream/LongStream;")(_ => primitiveStream("java/util/stream/LongStream")),
      op(s"java/util/stream/LongStream.rangeClosed(JJ)Ljava/util/stream/LongStream;")(_ => primitiveStream("java/util/stream/LongStream")),
      op(s"java/util/Optional.of($Obj)$OptionalD")(a => optionalOf(a(0))),
      op(s"java/util/Optional.ofNullable($Obj)$OptionalD")(a => optionalOf(a(0))),
      op(s"java/util/Optional.empty()$OptionalD")(_ => optionalEmpty()),
      collector("toList", "", "toList"), collector("toUnmodifiableList", "", "toList"),
      collector("toSet", "", "toSet"), collector("toUnmodifiableSet", "", "toSet"),
      collector("toCollection", Sup, "toCollection"),
      collector("joining", "", "joining"), collector("joining", CS, "joining"), collector("joining", s"$CS$CS$CS", "joining"),
      collector("toMap", s"$Fn$Fn", "toMap"), collector("toMap", s"$Fn$Fn$Bin", "toMap"), collector("toMap", s"$Fn$Fn$Bin$Sup", "toMap"),
      collector("toUnmodifiableMap", s"$Fn$Fn", "toMap"), collector("toUnmodifiableMap", s"$Fn$Fn$Bin", "toMap"),
      collector("toConcurrentMap", s"$Fn$Fn", "toMap"), collector("toConcurrentMap", s"$Fn$Fn$Bin", "toMap"),
      collector("groupingBy", Fn, "groupingBy"), collector("groupingBy", s"$Fn$C", "groupingBy"),
      collector("groupingBy", s"$Fn$Sup$C", "groupingByFactory"),
      collector("groupingByConcurrent", Fn, "groupingBy"), collector("groupingByConcurrent", s"$Fn$C", "groupingBy"),
      collector("partitioningBy", "Ljava/util/function/Predicate;", "partitioningBy"),
      collector("partitioningBy", s"Ljava/util/function/Predicate;$C", "partitioningBy"),
      collector("mapping", s"$Fn$C", "mapping"),
      collector("counting", "", "counting"))

  // the factories of java.util (Java 19) that create an empty collection or map for an expected number of elements
  private lazy val sizedFactories: Seq[(String, Op)] =
    Seq("HashSet", "LinkedHashSet").map(c => op(s"java/util/$c.new$c(I)Ljava/util/$c;")(_ => newCollection(ClassType(s"java/util/$c"), None))) ++
      Seq("HashMap", "LinkedHashMap", "WeakHashMap").map(c => op(s"java/util/$c.new$c(I)Ljava/util/$c;")(_ => newMap(ClassType(s"java/util/$c"), None)))

  // the factories of Guava (com.google.common.collect) that return collections and maps of java.util
  private lazy val guavaFactories: Seq[(String, Op)] =
    val G = "com/google/common/collect"
    val Iter = "Ljava/lang/Iterable;"
    val Itor = "Ljava/util/Iterator;"
    def coll(owner: String, name: String, cls: String, sources: Seq[String]): Seq[(String, Op)] =
      op(s"$G/$owner.$name()L$cls;")(_ => newCollection(ClassType(cls), None)) +:
        sources.map(src => op(s"$G/$owner.$name($src)L$cls;")(a => newCollection(ClassType(cls), Some(a(0)))))
    def map(name: String, cls: String, withSource: Boolean): Seq[(String, Op)] =
      op(s"$G/Maps.$name()L$cls;")(_ => newMap(ClassType(cls), None)) +:
        Option.when(withSource)(op(s"$G/Maps.$name(Ljava/util/Map;)L$cls;")(a => newMap(ClassType(cls), Some(a(0))))).toSeq
    coll("Lists", "newArrayList", "java/util/ArrayList", Seq(s"[$Obj", Iter, Itor)) ++
      coll("Lists", "newLinkedList", "java/util/LinkedList", Seq(Iter)) ++
      coll("Sets", "newHashSet", "java/util/HashSet", Seq(s"[$Obj", Iter, Itor)) ++
      coll("Sets", "newLinkedHashSet", "java/util/LinkedHashSet", Seq(Iter)) ++
      Seq(op(s"$G/Lists.newArrayListWithCapacity(I)Ljava/util/ArrayList;")(_ => newCollection(ClassType("java/util/ArrayList"), None)),
        op(s"$G/Lists.newArrayListWithExpectedSize(I)Ljava/util/ArrayList;")(_ => newCollection(ClassType("java/util/ArrayList"), None)),
        op(s"$G/Sets.newHashSetWithExpectedSize(I)Ljava/util/HashSet;")(_ => newCollection(ClassType("java/util/HashSet"), None)),
        op(s"$G/Sets.newLinkedHashSetWithExpectedSize(I)Ljava/util/LinkedHashSet;")(_ => newCollection(ClassType("java/util/LinkedHashSet"), None)),
        op(s"$G/Maps.newHashMapWithExpectedSize(I)Ljava/util/HashMap;")(_ => newMap(ClassType("java/util/HashMap"), None)),
        op(s"$G/Maps.newLinkedHashMapWithExpectedSize(I)Ljava/util/LinkedHashMap;")(_ => newMap(ClassType("java/util/LinkedHashMap"), None))) ++
      map("newHashMap", "java/util/HashMap", true) ++ map("newLinkedHashMap", "java/util/LinkedHashMap", true) ++
      map("newTreeMap", "java/util/TreeMap", false) ++ map("newIdentityHashMap", "java/util/IdentityHashMap", false)

  // the methods of java.util.Stack (it has no subclasses in the JDK), which override the methods of Deque with the
  // same names
  private lazy val stackOps: Map[String, Op] = Map(
    op(s"java/util/Stack.push($Obj)$Obj")(a => stackPush(a(0), a(1))),
    op(s"java/util/Stack.pop()$Obj")(a => stackPop(a(0))),
    op(s"java/util/Stack.peek()$Obj")(a => stackPeek(a(0))),
    op(s"java/util/Stack.empty()Z")(a => stackEmpty(a(0))),
    op(s"java/util/Stack.search($Obj)I")(a => stackSearch(a(0), a(1))))

  // the constructors of the collections and maps
  private def constructorOps: Map[(String, String), Op] = Map(
    op("<init>", "()V")(a => containerInit(a(0))),
    op("<init>", "(I)V")(a => containerInit(a(0), a(1))),
    op("<init>", "(IF)V")(a => containerInit(a(0), a(1), a(2))),
    op("<init>", "(IFZ)V")(a => containerInit(a(0), a(1), a(2), a(3))),
    op("<init>", s"($Coll)V")(a => containerInitFromCollection(a(0), a(1))),
    op("<init>", "(Ljava/util/SortedSet;)V")(a => containerInitFromCollection(a(0), a(1))),
    op("<init>", "(Ljava/util/Map;)V")(a => containerInitFromMap(a(0), a(1))),
    op("<init>", "(Ljava/util/SortedMap;)V")(a => containerInitFromMap(a(0), a(1))),
    op("<init>", "(Ljava/util/Comparator;)V")(a => containerInitComparator(a(0), a(1))),
    op("<init>", "(ILjava/util/Comparator;)V")(a => containerInitComparator(a(0), a(1), a(2))))

object JDKModels:
  type Fixed = MethodModels.Fixed
