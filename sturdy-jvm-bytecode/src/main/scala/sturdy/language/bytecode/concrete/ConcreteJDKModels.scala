package sturdy.language.bytecode.concrete

import org.opalj.br.*
import org.opalj.br.analyses.Project
import sturdy.data.noJoin
import sturdy.language.bytecode.abstractions.{FieldIdent, Site}
import sturdy.language.bytecode.concrete.ConcreteInterpreter
import sturdy.language.bytecode.concrete.ConcreteInterpreter.{Addr, RefValue, Value}
import sturdy.language.bytecode.generic.JDKModels
import sturdy.language.bytecode.util.ClassTypeValues
import sturdy.language.bytecode.{ProjectResources, ServiceProviders}

import java.net.URL
import scala.collection.mutable

// Models of native methods (and of a few JDK methods that depend on VM-internal initialization) for the concrete
// interpreter: the concrete instance of the interface of the models of JDK methods (generic.JDKModels), whose
// operations the constant analysis implements in analyses.AbstractJDKModels.
//
// The JDK class library is interpreted from its bytecode. However, native methods have no bytecode, and parts of the
// JDK are initialized by the VM during startup (System.initPhase1-3), which the interpreter does not execute.
// This class provides the semantics of these methods. The other operations of the interface have their default
// (None): the interpreter executes the bytecode of the method. The reflection API, Unsafe and VarHandle have their own
// interfaces (generic.ReflectionModels, UnsafeModels and VarHandleModels), which ReflectionModel, UnsafeModel and
// VarHandleModel implement for the concrete interpreter; this class dispatches to them.
class ConcreteJDKModels(val interp: ConcreteInterpreter.Instance) extends JDKModels[Value](interp.project):
  import interp.{*, given}

  // System.out and System.err
  private var sysOut: Option[Value] = None
  private var sysErr: Option[Value] = None

  // the java.lang.Thread object returned by Thread.currentThread
  private var mainThread: Option[Value] = None

  // the off-heap address of the counter of the thread identifiers
  private var nextThreadIdAddress: Option[Long] = None

  // the threads that the program started and that run (innermost first): Thread.start0 runs the thread to completion
  private var runningThreads: List[Value] = List()

  private val identityHashes = mutable.Map[Any, Int]()

  // the concrete instances of the interfaces of the models of the reflection API, Unsafe and VarHandle
  lazy val reflection: ConcreteReflectionModel = ConcreteReflectionModel(this)
  lazy val unsafe: ConcreteUnsafeModel = ConcreteUnsafeModel(this)
  lazy val varHandles: ConcreteVarHandleModel = ConcreteVarHandleModel(this)
  lazy val fileSystem: ConcreteFileSystemModel = ConcreteFileSystemModel(this)
  lazy val processes: ConcreteProcesses = ConcreteProcesses(this)

  def void: Value = Value.Void

  def bool(b: Boolean): Value = Value.Int32(if b then 1 else 0)

  def int(v: Value): Int = v.asInt32

  def ref(v: Value): RefValue = v.asRef

  def isNull(v: Value): Boolean = ref(v) == RefValue.Null

  def nullValue: Value = Value.ReferenceValue(RefValue.Null)

  def throwNPE(using site: Site): Nothing = throwClass(site)(ClassType.NullPointerException)

  // -------------------------------------------------------------------------------------------------------------
  // helpers to inspect and construct values

  def identityHash(v: Value): Int = ref(v) match
    case RefValue.Null => 0
    case RefValue.Object(oid, _, _) => identityHashes.getOrElseUpdate(("o", oid), identityHashes.size + 1)
    case RefValue.Array(aid, _, _, _) => identityHashes.getOrElseUpdate(("a", aid), identityHashes.size + 1)

  def typeOf(v: Value): ReferenceType = ref(v) match
    case RefValue.Object(_, cf, _) => cf.thisType
    case RefValue.Array(_, _, at, _) => at
    case RefValue.Null => throw IllegalArgumentException("null has no type")

  def arrayElements(v: Value): IndexedSeq[Value] = ref(v) match
    case RefValue.Array(_, vals, _, _) => vals.toIndexedSeq.map(a => store.read(a).getOrElse(throw IllegalStateException(s"unbound array element $a")))
    case other => throw IllegalArgumentException(s"expected array but got $other")

  def readField(obj: Value, field: FieldIdent): Value = ref(obj) match
    case RefValue.Object(_, _, fields) =>
      store.read(fields(field)).getOrElse(throw IllegalStateException(s"unbound field $field"))
    case other => throw IllegalArgumentException(s"expected object but got $other")

  def writeField(obj: Value, field: FieldIdent, v: Value): Unit = ref(obj) match
    case RefValue.Object(_, _, fields) => store.write(fields(field), v)
    case other => throw IllegalArgumentException(s"expected object but got $other")

  // converts a java.lang.String object of the interpreted program into a Scala string (null for null)
  def hostString(v: Value): String =
    if isNull(v) then return null
    val bytes = arrayElements(readField(v, FieldIdent.StringValue)).map(b => int(b).toByte)
    int(readField(v, FieldIdent.StringCoder)) match
      case 0 => String(bytes.map(b => (b & 0xff).toChar).toArray)
      case _ =>
        val (hi, lo) = if interp.utf16BigEndian then (0, 1) else (1, 0)
        String(bytes.grouped(2).map(p => (((p(hi) & 0xff) << 8) | (p(lo) & 0xff)).toChar).toArray)

  def newString(s: String)(using Site): Value =
    if s == null then nullValue else createStringObj(s)

  def newArray(componentType: FieldType, elements: Seq[Value])(using site: Site): Value =
    val arr = createArray(Value.Int32(elements.size), componentType)
    elements.zipWithIndex.foreach: (e, i) =>
      arrayOps.set(site)(arr, Value.Int32(i), e)
    arr

  // the address of a static field, None if its class has not been initialized
  def staticFieldAddr(cls: ClassType, name: String, fieldType: FieldType): Option[Addr] =
    try staticFieldTable.get((), FieldIdent(cls, name, fieldType)).option(None)(Some(_))
    catch case _: NoSuchElementException => None

  // whether the class has been initialized (or its initialization is in progress or failed)
  def isInitializationStarted(cls: ClassType): Boolean =
    try classInitializationState.get((), cls).option(false)(_ => true)
    catch case _: NoSuchElementException => false

  private def writeStatic(cls: ClassType, name: String, fieldType: FieldType, v: Value): Unit =
    staticFieldAddr(cls, name, fieldType).foreach(store.write(_, v))

  def findMethod(cls: ClassType, name: String, descriptor: String): Method =
    project.classFile(cls).flatMap(_.findMethod(name, MethodDescriptor(descriptor))).getOrElse:
      throw IllegalStateException(s"method $cls.$name$descriptor not found")

  // invokes a static method of the JDK, initializing its class first
  def invokeStatic(cls: ClassType, name: String, descriptor: String, args: Seq[Value])(using site: Site, fixed: Fixed): Value =
    val m = findMethod(cls, name, descriptor)
    ensureInitialization(m)(cls)
    interp.invoke(m, args)

  // String.valueOf(Object) within the interpreted program, calls toString on the object
  private def stringValueOf(v: Value)(using Site, Fixed): String =
    hostString(invokeStatic(ClassType.String, "valueOf", "(Ljava/lang/Object;)Ljava/lang/String;", Seq(v)))

  def javaName(t: Type): String = t match
    case ct: ClassType => ct.toJava
    case at: ArrayType => at.toJVMTypeName.replace('/', '.')
    case bt => bt.toJava

  def simpleName(t: Type): String = sturdy.language.bytecode.generic.ReflectionLookup.simpleName(t)

  def primitiveType(name: String): Type = name match
    case "boolean" => BooleanType
    case "byte" => ByteType
    case "char" => CharType
    case "short" => ShortType
    case "int" => IntegerType
    case "long" => LongType
    case "float" => FloatType
    case "double" => DoubleType
    case "void" => VoidType
    case _ => throw IllegalArgumentException(s"unknown primitive type $name")

  def isSubtype(sub: Type, sup: Type): Boolean = (sub, sup) match
    case (s: ClassType, t: ReferenceType) if syntheticClassFile(s).isDefined =>
      sturdy.language.bytecode.algorithms.java6.isSubtypeOf(syntheticClassFile(s).get, t)
    case (s: ReferenceType, t: ReferenceType) => project.classHierarchy.isSubtypeOf(s, t)
    case (s, t) => s == t

  // -------------------------------------------------------------------------------------------------------------
  // VM initialization

  // sets up the parts of the JDK that the VM initializes during startup
  def classInitialized(classType: ClassType)(using site: Site, fixed: Fixed): Unit =
    if classType == ClassTypeValues.System then
      // System.out and System.err are set by System.initPhase1. We use uninitialized PrintStream objects, whose
      // print methods are modeled below.
      val out = createObject(ClassTypeValues.PrintStream)
      val err = createObject(ClassTypeValues.PrintStream)
      sysOut = Some(out)
      sysErr = Some(err)
      writeStatic(ClassTypeValues.System, "out", ClassTypeValues.PrintStream, out)
      writeStatic(ClassTypeValues.System, "err", ClassTypeValues.PrintStream, err)
      writeStatic(ClassTypeValues.System, "lineSeparator", ClassType.String, makeStringObj("\n"))
      writeStatic(ClassTypeValues.System, "props", PropertiesClass, systemProperties)
    else if classType == SharedSecretsClass then
      // the VM initializes Reference at startup, whose static initializer sets SharedSecrets.javaLangRefAccess (which
      // SharedSecrets.getJavaLangRefAccess returns without initializing Reference, e.g., for the intern table of
      // MethodType)
      val reference = ClassType("java/lang/ref/Reference")
      ensureInitialization(findMethod(reference, "get", "()Ljava/lang/Object;"))(reference)
    else if classType == UnsafeConstantsClass then
      // the VM injects the constants of the platform after the static initializer, which sets them to zero: the
      // values of HotSpot on x86-64 (8-byte addresses, 4K pages, little-endian, unaligned accesses)
      writeStatic(UnsafeConstantsClass, "ADDRESS_SIZE0", IntegerType, Value.Int32(8))
      writeStatic(UnsafeConstantsClass, "PAGE_SIZE", IntegerType, Value.Int32(4096))
      writeStatic(UnsafeConstantsClass, "BIG_ENDIAN", BooleanType, bool(false))
      writeStatic(UnsafeConstantsClass, "UNALIGNED_ACCESS", BooleanType, bool(true))

  // -------------------------------------------------------------------------------------------------------------
  // models

  // classes whose methods are modeled and whose static initializers are therefore not executed.
  // the initialization of the method handle infrastructure requires large parts of the VM.
  val modeledClasses: Set[String] = Set("java/lang/invoke/MethodHandles", "java/lang/invoke/MethodHandles$Lookup", "java/lang/invoke/VarHandle")

  lazy val proxies: ConcreteProxies = ConcreteProxies(this)
  lazy val methodHandleModel: ConcreteMethodHandleModel = ConcreteMethodHandleModel(this)

  // the class files that the interpreter creates: of proxy classes and of lambdas (LambdaMetafactory)
  def syntheticClassFile(t: ClassType): Option[ClassFile] = proxies.classFile(t).orElse(methodHandleModel.lambdaClassFile(t))


  // the operations of the interfaces generic.JDKModels, ReflectionModels, UnsafeModels, VarHandleModels,
  // FileSystemModels and MethodHandleModels, which cover disjoint sets of methods, after the methods of the
  // synthetic classes
  override def invoke(mth: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    proxies.invokeProxyMethod(mth, args).orElse(methodHandleModel.invokeLambdaMethod(mth, args))
      .orElse(super.invoke(mth, args)).orElse(reflection.invoke(mth, args)).orElse(unsafe.invoke(mth, args)).orElse(varHandles.invoke(mth, args))
      .orElse(fileSystem.invoke(mth, args)).orElse(methodHandleModel.invoke(mth, args))

  // System.out.print*/println* write to the output buffers of the interpreter, other print streams execute their
  // bytecode
  private def print(out: Value, text: => String, newline: Boolean): Option[Value] =
    val buffer =
      if sysOut.contains(out) then interp.stdout
      else if sysErr.contains(out) then interp.stderr
      else return None
    val output = if newline then text + "\n" else text
    buffer.append(output)
    if interp.echoOutput then
      if buffer eq interp.stdout then Console.out.print(output) else Console.err.print(output)
    Some(void)

  private def charsText(chars: Value)(using Site): String =
    if isNull(chars) then throwNPE
    String(arrayElements(chars).map(c => int(c).toChar).toArray)

  private def arraycopy(src: Value, srcPosV: Value, dest: Value, destPosV: Value, lengthV: Value)(using site: Site): Value =
    if isNull(src) || isNull(dest) then throwNPE
    (ref(src), ref(dest)) match
      case (RefValue.Array(_, srcAddrs, srcType, srcSize), RefValue.Array(_, destAddrs, destType, destSize)) =>
        val srcComp = srcType.componentType
        val destComp = destType.componentType
        if (srcComp.isBaseType || destComp.isBaseType) && srcComp != destComp then
          throwClass(site)(ClassType.ArrayStoreException)
        val (srcPos, destPos, length) = (int(srcPosV), int(destPosV), int(lengthV))
        if srcPos < 0 || destPos < 0 || length < 0 || srcPos.toLong + length > srcSize || destPos.toLong + length > destSize then
          throwClass(site)(ClassType.ArrayIndexOutOfBoundsException)
        // read all values first to support overlapping copies
        val values = (0 until length).map(i => store.read(srcAddrs(srcPos + i)).get)
        values.zipWithIndex.foreach: (v, i) =>
          if destComp.isReferenceType && !isNull(v) && !isSubtype(typeOf(v), destComp) then
            throwClass(site)(ClassType.ArrayStoreException)
          store.write(destAddrs(destPos + i), v)
        void
      case _ => throwClass(site)(ClassType.ArrayStoreException)

  private def cloneValue(v: Value)(using site: Site): Value = ref(v) match
    case RefValue.Array(_, _, at, _) =>
      newArray(at.componentType, arrayElements(v))
    case RefValue.Object(_, cf, fields) =>
      if !isSubtype(cf.thisType, ClassType.Cloneable) then
        throwClass(site)(ClassTypeValues.CloneNotSupportedException)
      val copy = createObject(cf.thisType)
      fields.foreach: (field, addr) =>
        writeField(copy, field, store.read(addr).get)
      copy
    case RefValue.Null => throwNPE

  def classType(v: Value): Type = typeOfClassObject(v)

  def classFileOf(t: Type): Option[ClassFile] = t match
    case ct: ClassType => project.classFile(ct).orElse(syntheticClassFile(ct))
    case _ => None

  private val wrapperTypes: Map[BaseType, ClassType] = Map(
    BooleanType -> ClassType.Boolean, ByteType -> ClassType.Byte, CharType -> ClassType.Character, ShortType -> ClassType.Short,
    IntegerType -> ClassType.Integer, LongType -> ClassType.Long, FloatType -> ClassType.Float, DoubleType -> ClassType.Double)

  // boxes a value of the given type (as done by method handles)
  def box(t: Type, v: Value)(using Site, Fixed): Value = t match
    case bt: BaseType =>
      val wrapper = wrapperTypes(bt)
      invokeStatic(wrapper, "valueOf", s"(${bt.toJVMTypeName})L${wrapper.fqn};", Seq(v))
    case VoidType => nullValue
    case _ => v

  def unbox(t: Type, v: Value)(using site: Site): Value = t match
    case bt: BaseType =>
      if isNull(v) then throwNPE
      readField(v, FieldIdent(wrapperTypes(bt), "value", bt))
    case _ => v

  private val ThreadHolderClass = ClassType("java/lang/Thread$FieldHolder")
  private val ThreadHolder = FieldIdent(ClassTypeValues.Thread, "holder", ThreadHolderClass)
  private val ThreadStatus = FieldIdent(ThreadHolderClass, "threadStatus", IntegerType)
  private val ThreadHolderDaemon = FieldIdent(ThreadHolderClass, "daemon", BooleanType)
  private val ThreadEetop = FieldIdent(ClassTypeValues.Thread, "eetop", LongType)
  private val ThreadInterrupted = FieldIdent(ClassTypeValues.Thread, "interrupted", BooleanType)

  private def theMainThread(using Site): Value = mainThread.getOrElse:
    val t = createMainThread
    mainThread = Some(t)
    t

  // the thread that runs the interpreted program, initialized as by Thread's constructor (the VM creates it at startup)
  private def createMainThread(using site: Site): Value =
    val ThreadClass = ClassTypeValues.Thread
    val HolderClass = ClassType("java/lang/Thread$FieldHolder")
    val holder = createObject(HolderClass)
    writeField(holder, FieldIdent(HolderClass, "priority", IntegerType), Value.Int32(5)) // Thread.NORM_PRIORITY
    // JVMTI_THREAD_STATE_ALIVE | JVMTI_THREAD_STATE_RUNNABLE
    writeField(holder, FieldIdent(HolderClass, "threadStatus", IntegerType), Value.Int32(5))
    // the thread groups "system" and "main", as created by the VM
    val GroupClass = ClassType("java/lang/ThreadGroup")
    def group(name: String, parent: Option[Value]): Value =
      val g = createObject(GroupClass)
      writeField(g, FieldIdent(GroupClass, "name", ClassType.String), makeStringObj(name))
      writeField(g, FieldIdent(GroupClass, "maxPriority", IntegerType), Value.Int32(10)) // Thread.MAX_PRIORITY
      parent.foreach(writeField(g, FieldIdent(GroupClass, "parent", GroupClass), _))
      g
    val mainGroup = group("main", Some(group("system", None)))
    writeField(holder, FieldIdent(HolderClass, "group", GroupClass), mainGroup)
    val thread = createObject(ThreadClass)
    writeField(thread, FieldIdent(ThreadClass, "holder", HolderClass), holder)
    writeField(thread, FieldIdent(ThreadClass, "name", ClassType.String), makeStringObj("main"))
    writeField(thread, FieldIdent(ThreadClass, "tid", LongType), Value.Int64(1))
    writeField(thread, ThreadEetop, Value.Int64(1))
    // the lock of interrupt and of the blocking operations of NIO (Thread.blockedOn)
    writeField(thread, FieldIdent(ThreadClass, "interruptLock", ClassType.Object), createObject(ClassType.Object))
    thread

  private val PropertiesClass = ClassType("java/util/Properties")
  private val UnsafeConstantsClass = ClassType("jdk/internal/misc/UnsafeConstants")
  private val SharedSecretsClass = ClassType("jdk/internal/access/SharedSecrets")

  // the system properties that are copied from the JVM that runs the interpreter
  val hostPropertyNames: Seq[String] = Seq(
    "java.version", "java.version.date", "java.vendor", "java.vendor.url", "java.home", "java.class.version",
    "java.specification.name", "java.specification.vendor", "java.specification.version",
    "java.vm.name", "java.vm.vendor", "java.vm.version", "java.vm.info",
    "java.vm.specification.name", "java.vm.specification.vendor", "java.vm.specification.version",
    "java.runtime.name", "java.runtime.version", "java.io.tmpdir", "java.library.path",
    "os.name", "os.arch", "os.version", "file.separator", "path.separator", "line.separator",
    "file.encoding", "native.encoding", "sun.jnu.encoding", "stdout.encoding", "stderr.encoding",
    "user.dir", "user.home", "user.name", "user.language", "user.country", "sun.arch.data.model")

  // System.props, normally initialized by System.initPhase1 from the properties of the VM
  private def systemProperties(using site: Site, fixed: Fixed): Value =
    val props = createObject(PropertiesClass)
    val init = findMethod(PropertiesClass, "<init>", "()V")
    ensureInitialization(init)(PropertiesClass)
    interp.invoke(init, Seq(props))
    val setProperty = findMethod(PropertiesClass, "setProperty", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;")
    val host = for name <- hostPropertyNames; value <- Option(System.getProperty(name)) yield name -> value
    // the working directory of the program is the one in its file system (ConcreteFileSystemRoot)
    for (name, value) <- host ++ Seq("user.dir" -> fileSystem.root.cwd.toString) ++ interp.extraSystemProperties do
      interp.invoke(setProperty, Seq(props, makeStringObj(name), makeStringObj(value)))
    props

  // the JAXP configuration of the JDK that runs the interpreter (see SecuritySupport.readConfig above)
  private def jaxpConfig(stax: Boolean): java.util.Properties =
    val conf = java.nio.file.Paths.get(System.getProperty("java.home"), "conf")
    val jaxp = conf.resolve("jaxp.properties")
    val file = if java.nio.file.Files.isRegularFile(jaxp) then Some(jaxp)
      else Some(conf.resolve("stax.properties")).filter(f => stax && java.nio.file.Files.isRegularFile(f))
    val props = java.util.Properties()
    file.foreach(f => scala.util.Using.resource(java.nio.file.Files.newInputStream(f))(props.load))
    props

  private val ServiceLoaderClass = ClassType("java/util/ServiceLoader")
  private val ArrayListClass = ClassType("java/util/ArrayList")

  // the ServiceLoader.ProviderImpl of a provider class (see ServiceLoader.newLookupIterator above)
  private def serviceProvider(loader: Value, service: Type, provider: ClassType)(using site: Site, fixed: Fixed): Value =
    val unsupported = (why: String) => throw UnsupportedOperationException(s"service provider ${provider.toJava} of ${service.toJava}: $why")
    val cf = project.classFile(provider).getOrElse(unsupported("not found"))
    if !service.isReferenceType || !isSubtype(provider, service) then unsupported("not a subtype")
    if !cf.isPublic || !cf.findMethod("<init>", MethodDescriptor.NoArgsAndReturnVoid).exists(_.isPublic) then unsupported("no public constructor")
    val providerClass = classObject(provider)
    val noTypes = newArray(ClassType.Class, Seq())
    val ctor = interp.invoke(findMethod(ClassType.Class, "getConstructor", "([Ljava/lang/Class;)Ljava/lang/reflect/Constructor;"), Seq(providerClass, noTypes))
    val implClass = ClassType("java/util/ServiceLoader$ProviderImpl")
    val implFile = project.classFile(implClass).get
    // JDK 21: ProviderImpl(service, type, ctor, acc), JDK 25: ProviderImpl(service, type, ctor)
    val init = implFile.methods.find(m => m.isConstructor && m.parameterTypes.size >= 3 && m.parameterTypes(2) == ClassType("java/lang/reflect/Constructor")).get
    val impl = createObject(implClass)
    val serviceClass = readField(loader, FieldIdent(ServiceLoaderClass, "service", ClassType.Class))
    interp.invoke(init, Seq(impl, serviceClass, providerClass, ctor) ++ Option.when(init.parameterTypes.size == 4)(nullValue))
    impl

  private val ResourceBundleClass = ClassType("java/util/ResourceBundle")

  // a resource bundle of the JDK (see SecuritySupport.getResourceBundle above)
  private def resourceBundle(name: String, locale: String)(using site: Site, fixed: Fixed): Value =
    val bundleClass = ClassType(name.replace('.', '/'))
    project.classFile(bundleClass).filter(cf => isSubtype(cf.thisType, ResourceBundleClass)) match
      case Some(cf) =>
        val init = findMethod(cf.thisType, "<init>", "()V")
        ensureInitialization(init)(cf.thisType)
        val bundle = createObject(cf.thisType)
        interp.invoke(init, Seq(bundle))
        bundle
      case None =>
        val jrt = java.nio.file.FileSystems.getFileSystem(java.net.URI.create("jrt:/"))
        val (pkg, simple) = name.splitAt(name.lastIndexOf('.'))
        val packageDir = jrt.getPath("/packages", pkg)
        val modules = if java.nio.file.Files.isDirectory(packageDir) then
          scala.util.Using.resource(java.nio.file.Files.list(packageDir))(_.toArray.toSeq.map(_.toString.split('/').last))
        else Seq()
        val parts = locale.split('_').filter(_.nonEmpty)
        val suffixes = "" +: parts.indices.map(i => parts.take(i + 1).mkString("_", "_", ""))
        val files = for suffix <- suffixes; module <- modules
                        path = jrt.getPath("/modules", module, pkg.replace('.', '/'), s"${simple.drop(1)}$suffix.properties")
                        if java.nio.file.Files.isRegularFile(path) yield path
        if files.isEmpty then throwClassWithMessage(ClassType("java/util/MissingResourceException"), s"Can't find bundle for base name $name, locale $locale")
        // properties files are ISO-8859-1 or UTF-8 (PropertyResourceBundle); the bundles of the JDK are ASCII
        val text = files.map(f => String(java.nio.file.Files.readAllBytes(f), java.nio.charset.StandardCharsets.UTF_8)).mkString("\n")
        val readerClass = ClassType("java/io/StringReader")
        val readerInit = findMethod(readerClass, "<init>", "(Ljava/lang/String;)V")
        ensureInitialization(readerInit)(readerClass)
        val reader = createObject(readerClass)
        interp.invoke(readerInit, Seq(reader, makeStringObj(text)))
        val bundleType = ClassType("java/util/PropertyResourceBundle")
        val bundle = createObject(bundleType)
        val init = findMethod(bundleType, "<init>", "(Ljava/io/Reader;)V")
        ensureInitialization(init)(bundleType)
        interp.invoke(init, Seq(bundle, reader))
        bundle

  private val FieldClass = sturdy.language.bytecode.generic.ReflectionLookup.FieldClass

  // the class and name of a java.lang.reflect.Field object
  def reflectedField(field: Value): (Value, String) =
    (readField(field, FieldIdent(FieldClass, "clazz", ClassType.Class)), hostString(readField(field, FieldIdent(FieldClass, "name", ClassType.String))))

  private var javaLangAccess: Option[Value] = None

  private def sharedJavaLangAccess(using site: Site): Value = javaLangAccess.getOrElse:
    // the anonymous class in System that implements JavaLangAccess. Its methods only delegate to package private
    // methods of java.lang, so an uninitialized instance suffices.
    val jla = ClassType("jdk/internal/access/JavaLangAccess")
    val impl = project.classHierarchy.allSubclassTypes(jla, reflexive = false).find(_.fqn.startsWith("java/lang/System$")).getOrElse:
      throw UnsupportedOperationException("no implementation of JavaLangAccess found")
    val obj = createObject(impl)
    javaLangAccess = Some(obj)
    obj

  private val ReferenceReferent = FieldIdent(ClassType("java/lang/ref/Reference"), "referent", ClassType.Object)

  // -------------------------------------------------------------------------------------------------------------
  // the operations of the interface that the concrete interpreter models

  // java.lang.Object
  override def objectHashCode(obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int32(identityHash(obj)))
  override def objectClone(obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(cloneValue(obj))
  override def objectNotify(obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def objectNotifyAll(obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  // no other thread can notify the waiting thread, but a child process may exit (see ConcreteProcesses)
  override def objectWait0(obj: Value, timeoutMillis: Value)(using site: Site, fixed: Fixed): Option[Value] =
    processes.waitForExit(timeoutMillis.asInt64)
    Some(void)
  override def registerNatives(cls: ClassType)(using site: Site, fixed: Fixed): Option[Value] = Some(void)

  // java.lang.System, Runtime, Thread, Throwable
  override def systemArraycopy(src: Value, srcPos: Value, dest: Value, destPos: Value, length: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(arraycopy(src, srcPos, dest, destPos, length))
  override def systemIdentityHashCode(obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int32(identityHash(obj)))
  override def systemCurrentTimeMillis()(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(System.currentTimeMillis()))
  override def systemNanoTime()(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(System.nanoTime()))
  override def systemGetenv(name: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(nullValue)
  override def runtimeAvailableProcessors(runtime: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int32(1))
  override def threadCurrentThread()(using site: Site, fixed: Fixed): Option[Value] =
    Some(runningThreads.headOption.getOrElse(theMainThread))
  override def threadCurrentCarrierThread()(using site: Site, fixed: Fixed): Option[Value] = threadCurrentThread()
  // we do not record stack traces
  override def throwableFillInStackTrace(throwable: Value, dummy: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(throwable)
  // the interpreter has no garbage collector; the memory is the one of the JVM that runs the interpreter
  override def runtimeGc(runtime: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def runtimeFreeMemory(runtime: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(Runtime.getRuntime.freeMemory()))
  override def runtimeTotalMemory(runtime: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(Runtime.getRuntime.totalMemory()))
  override def runtimeMaxMemory(runtime: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(Runtime.getRuntime.maxMemory()))
  // the identifiers of new threads are drawn from a counter in off-heap memory, which Thread.ThreadIdentifiers
  // increments with Unsafe.getAndAddLong. As in HotSpot, it starts at 2; the main thread has the identifier 1.
  override def threadGetNextThreadIdOffset()(using site: Site, fixed: Fixed): Option[Value] =
    Some(Value.Int64(nextThreadIdAddress.getOrElse:
      val address = unsafe.allocate(8, java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(2).array())
      nextThreadIdAddress = Some(address)
      address))
  // the live threads: the interpreter runs the program in the main thread
  override def threadGetThreads()(using site: Site, fixed: Fixed): Option[Value] =
    Some(newArray(ClassTypeValues.Thread, theMainThread +: runningThreads.reverse))
  override def threadHoldsLock(obj: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(obj) then throwNPE
    Some(bool(interp.holdsMonitor(obj)))
  // the Java fields of the thread (holder.priority, interrupted) are set by the callers
  override def threadSetPriority0(thread: Value, priority: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def threadInterrupt0(thread: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  // The interpreter is single-threaded: a started thread runs to completion before start returns, as if the starting
  // thread was suspended until the thread terminated. While the thread runs, it is the current thread. As in the VM,
  // the thread is alive (eetop) and runnable while it runs, its uncaught exception is dispatched to its handler
  // (dispatchUncaughtException), and the thread exits (exit) and is terminated afterward. Threads that wait for each
  // other (e.g., with wait and notify) do not terminate. Daemon threads are not run (see below).
  // AccessController.doPrivileged: the interpreter has no security manager and does not walk the stack, so the action
  // simply runs (the JDK's implementation needs natives such as ensureMaterializedForStackWalk). The checked
  // exceptions of a PrivilegedExceptionAction are wrapped in a PrivilegedActionException
  override def accessControllerDoPrivileged(action: Value, exceptionAction: Boolean)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(action) then throwNPE
    val actionType = ClassType(if exceptionAction then "java/security/PrivilegedExceptionAction" else "java/security/PrivilegedAction")
    val run = sturdy.language.bytecode.algorithms.java6.selectVirtualMethod(
      findMethod(actionType, "run", "()Ljava/lang/Object;"), project.classFile(typeOf(action).asClassType).get)(using throwClass(site))
    if !exceptionAction then Some(interp.invoke(run, Seq(action)))
    else Some(catchThrown[Value](interp.invoke(run, Seq(action))): exc =>
      val t = typeOf(exc)
      if isSubtype(t, ClassType("java/lang/RuntimeException")) || isSubtype(t, ClassType("java/lang/Error")) then interp.throwValue(exc)
      else
        val wrapper = ClassType("java/security/PrivilegedActionException")
        val wrapped = interp.createObject(wrapper)
        interp.invoke(findMethod(wrapper, "<init>", "(Ljava/lang/Exception;)V"), Seq(wrapped, exc))
        interp.throwValue(wrapped))

  override def threadStart0(thread: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val holder = readField(thread, ThreadHolder)
    writeField(holder, ThreadStatus, Value.Int32(5)) // JVMTI_THREAD_STATE_ALIVE | JVMTI_THREAD_STATE_RUNNABLE
    writeField(thread, ThreadEetop, Value.Int64(1))
    // daemon threads (e.g., the thread of a Cleaner) typically run forever; they are never scheduled, as if the
    // program ended before they ran (the VM does not wait for daemon threads). They stay alive and runnable.
    if int(readField(holder, ThreadHolderDaemon)) != 0 then return Some(void)
    runningThreads = thread :: runningThreads
    try
      val run = sturdy.language.bytecode.algorithms.java6.selectVirtualMethod(
        findMethod(ClassTypeValues.Thread, "run", "()V"), project.classFile(typeOf(thread).asClassType).get)(using throwClass(site))
      catchThrown[Value](interp.invoke(run, Seq(thread))): exc =>
        interp.invoke(findMethod(ClassTypeValues.Thread, "dispatchUncaughtException", "(Ljava/lang/Throwable;)V"), Seq(thread, exc))
      interp.invoke(findMethod(ClassTypeValues.Thread, "exit", "()V"), Seq(thread))
    finally
      runningThreads = runningThreads.tail
      writeField(thread, ThreadEetop, Value.Int64(0))
      writeField(holder, ThreadStatus, Value.Int32(2)) // JVMTI_THREAD_STATE_TERMINATED
    Some(void)
  // sleeping takes no time, but an interrupted thread does not sleep: its interrupt status is cleared and it throws
  // an InterruptedException
  override def threadSleep0(nanos: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val thread = threadCurrentThread().get
    if int(readField(thread, ThreadInterrupted)) != 0 then
      writeField(thread, ThreadInterrupted, bool(false))
      throwClass(site)(ClassType("java/lang/InterruptedException"))
    // while child processes run, sleeping takes the time (the program waits for the children)
    if processes.hasPending then
      Thread.sleep(math.max(0, nanos.asInt64 / 1000000), (math.max(0, nanos.asInt64) % 1000000).toInt)
      processes.completeExited()
    Some(void)
  override def threadYield0()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  // the frames of virtual threads need not be materialized, there are none
  override def threadEnsureMaterializedForStackWalk(obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  // stack traces are not recorded (see throwableFillInStackTrace): the stack traces of the threads are empty
  override def threadDumpThreads(threads: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(threads) then throwNPE
    val StackTraceElement = ClassType("java/lang/StackTraceElement")
    Some(newArray(ArrayType(StackTraceElement), arrayElements(threads).map(_ => newArray(StackTraceElement, Seq()))))
  // no native libraries are linked into the VM (System.loadLibrary then looks for them in the library paths)
  override def nativeLibrariesFindBuiltinLib(name: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(nullValue)
  // the environment of the process is empty, as for System.getenv
  override def processEnvironmentEnviron()(using site: Site, fixed: Fixed): Option[Value] =
    Some(newArray(ArrayType(ByteType), Seq()))
  override def systemMapLibraryName(name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(name) then throwNPE
    Some(newString(System.mapLibraryName(hostString(name))))
  // there are no protection domains on the stack (see ReflectionModel.classGetProtectionDomain0), and the threads
  // inherit the context of the field inheritedAccessControlContext
  override def accessControllerGetStackAccessControlContext()(using site: Site, fixed: Fixed): Option[Value] = Some(nullValue)
  override def accessControllerGetInheritedAccessControlContext()(using site: Site, fixed: Fixed): Option[Value] =
    Some(readField(threadCurrentThread().get, FieldIdent(ClassTypeValues.Thread, "inheritedAccessControlContext", ClassType("java/security/AccessControlContext"))))
  // the helpful messages of NullPointerExceptions (JEP 358) are not computed, as with
  // -XX:-ShowCodeDetailsInExceptionMessages
  override def nullPointerExceptionGetExtendedNPEMessage(npe: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(nullValue)
  // the stack walking modes of the JDK and the VM agree
  override def stackStreamFactoryCheckStackWalkModes()(using site: Site, fixed: Fixed): Option[Value] = Some(bool(true))

  // java.lang.ref.Reference: the interpreter has no garbage collector, so references are only cleared explicitly
  override def referenceRefersTo0(reference: Value, obj: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(readField(reference, ReferenceReferent) == obj))
  override def phantomReferenceRefersTo0(reference: Value, obj: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(readField(reference, ReferenceReferent) == obj))
  override def referenceGet0(reference: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(readField(reference, ReferenceReferent))
  override def referenceClear0(reference: Value)(using site: Site, fixed: Fixed): Option[Value] =
    writeField(reference, ReferenceReferent, nullValue)
    Some(void)

  // bit-level conversions of floating point numbers, strings
  override def floatFloatToRawIntBits(f: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int32(java.lang.Float.floatToRawIntBits(f.asFloat32)))
  override def floatIntBitsToFloat(bits: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Float32(java.lang.Float.intBitsToFloat(int(bits))))
  override def doubleDoubleToRawLongBits(d: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(java.lang.Double.doubleToRawLongBits(d.asFloat64)))
  override def doubleLongBitsToDouble(bits: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Float64(java.lang.Double.longBitsToDouble(bits.asInt64)))
  override def stringUTF16IsBigEndian()(using site: Site, fixed: Fixed): Option[Value] = Some(bool(true))
  override def stringIntern(s: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(internedStrings.getOrElseUpdate(hostString(s), s))
  // case conversion depends on the default locale, which is initialized from the system properties
  override def stringToUpperCase(s: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val str = hostString(s)
    val upper = str.toUpperCase(java.util.Locale.ROOT)
    Some(if upper == str then s else newString(upper))
  override def stringToLowerCase(s: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val str = hostString(s)
    val lower = str.toLowerCase(java.util.Locale.ROOT)
    Some(if lower == str then s else newString(lower))

  // java.io.PrintStream
  override def printStreamPrintBoolean(out: Value, b: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, (int(b) != 0).toString, false)
  override def printStreamPrintChar(out: Value, c: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, int(c).toChar.toString, false)
  override def printStreamPrintInt(out: Value, i: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, int(i).toString, false)
  override def printStreamPrintLong(out: Value, l: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, l.asInt64.toString, false)
  override def printStreamPrintFloat(out: Value, f: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, f.asFloat32.toString, false)
  override def printStreamPrintDouble(out: Value, d: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, d.asFloat64.toString, false)
  override def printStreamPrintChars(out: Value, chars: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, charsText(chars), false)
  override def printStreamPrintString(out: Value, s: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, String.valueOf(hostString(s)), false)
  override def printStreamPrintObject(out: Value, obj: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, stringValueOf(obj), false)
  override def printStreamPrintln(out: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, "", true)
  // printf and format: the bytecode of PrintStream.format writes to the underlying stream, which System.out and
  // System.err of the interpreter do not have (the output would be lost). The string is formatted by String.format
  // (the bytecode of the Formatter, in the same locale as PrintStream.format), which calls the methods of the arguments.
  override def printStreamFormat(out: Value, format: Value, args: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if !sysOut.contains(out) && !sysErr.contains(out) then None
    else
      val text = invokeStatic(ClassType.String, "format", "(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/String;", Seq(format, args))
      print(out, hostString(text), false).map(_ => out)
  override def printStreamPrintlnBoolean(out: Value, b: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, (int(b) != 0).toString, true)
  override def printStreamPrintlnChar(out: Value, c: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, int(c).toChar.toString, true)
  override def printStreamPrintlnInt(out: Value, i: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, int(i).toString, true)
  override def printStreamPrintlnLong(out: Value, l: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, l.asInt64.toString, true)
  override def printStreamPrintlnFloat(out: Value, f: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, f.asFloat32.toString, true)
  override def printStreamPrintlnDouble(out: Value, d: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, d.asFloat64.toString, true)
  override def printStreamPrintlnChars(out: Value, chars: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, charsText(chars), true)
  override def printStreamPrintlnString(out: Value, s: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, String.valueOf(hostString(s)), true)
  override def printStreamPrintlnObject(out: Value, obj: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, stringValueOf(obj), true)
  override def printStreamWrite(out: Value, b: Value)(using site: Site, fixed: Fixed): Option[Value] = print(out, int(b).toChar.toString, false)
  override def printStreamFlush(out: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Option.when(sysOut.contains(out) || sysErr.contains(out))(void)

  // method handles
  // a lookup of the caller with full privileges, as MethodHandles.lookup creates it
  override def methodHandlesLookup()(using site: Site, fixed: Fixed): Option[Value] =
    val caller = site match
      case Site.Instruction(m, _) => m.classFile.thisType
      case _ => interp.callStack.lift(1).map(_.classFile.thisType).getOrElse(ClassType.Object)
    Some(lookupObject(caller, LookupFullPowerModes))

  // the access modes of MethodHandles.Lookup: FULL_POWER_MODES (PUBLIC | PRIVATE | PROTECTED | PACKAGE | MODULE |
  // ORIGINAL), UNCONDITIONAL and TRUSTED
  private val LookupFullPowerModes = 0x5f
  private val LookupUnconditional = 0x20
  private val LookupTrusted = -1
  private val LookupClass = ClassType("java/lang/invoke/MethodHandles$Lookup")

  // a Lookup object, initialized as its constructor Lookup(Class, Class, int) does
  def lookupObject(lookupClass: ClassType, modes: Int)(using Site): Value =
    val lookup = createObject(LookupClass)
    writeField(lookup, FieldIdent(LookupClass, "lookupClass", ClassType.Class), interp.classObject(lookupClass))
    writeField(lookup, FieldIdent(LookupClass, "allowedModes", IntegerType), Value.Int32(modes))
    lookup

  // the static fields of the modeled classes (whose static initializers are not executed): the lookups
  // MethodHandles.Lookup.PUBLIC_LOOKUP and IMPL_LOOKUP, which are created once, and $assertionsDisabled
  private val modeledStatics = mutable.Map[String, Value]()
  def staticFieldOfModeledClass(field: Field)(using site: Site): Option[Value] =
    if field.classFile.thisType != LookupClass then return None
    field.name match
      case "PUBLIC_LOOKUP" => Some(modeledStatics.getOrElseUpdate(field.name, lookupObject(ClassType.Object, LookupUnconditional)))
      case "IMPL_LOOKUP" => Some(modeledStatics.getOrElseUpdate(field.name, lookupObject(ClassType.Object, LookupTrusted)))
      // assertions are disabled in the classes of the JDK
      case "$assertionsDisabled" => Some(bool(true))
      case _ => None

  // VM internals: no CDS archive is dumped or used, lambda form invokers are not logged
  override def cdsIsDumpingClassList0()(using site: Site, fixed: Fixed): Option[Value] = Some(bool(false))
  override def cdsGetCDSConfigStatus()(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int32(0))
  override def cdsIsDumpingArchive0()(using site: Site, fixed: Fixed): Option[Value] = Some(bool(false))
  override def cdsIsSharingEnabled0()(using site: Site, fixed: Fixed): Option[Value] = Some(bool(false))
  override def cdsGetRandomSeedForDumping()(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(0))
  override def cdsInitializeFromArchive(cls: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def vmGetSavedProperty(key: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(nullValue)
  override def vmInitialize()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def atomicLongVMSupportsCS8()(using site: Site, fixed: Fixed): Option[Value] = Some(bool(true))
  // intrinsic that compares array contents with vectorized instructions. returning the complement of the length
  // signals that no mismatch has been found and lets the caller compare all elements one by one
  override def arraysSupportVectorizedMismatch(a: Value, aOffset: Value, b: Value, bOffset: Value, length: Value, log2ElementSize: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(Value.Int32(~int(length)))
  override def sharedSecretsGetJavaLangAccess()(using site: Site, fixed: Fixed): Option[Value] = Some(sharedJavaLangAccess)
  // preview features are disabled (no --enable-preview), virtual threads have no continuations (they are bound to
  // platform threads, as on platforms without continuation support), the module system and the native field ids of
  // the file system need no initialization
  override def previewFeaturesIsPreviewEnabled()(using site: Site, fixed: Fixed): Option[Value] = Some(bool(false))
  override def continuationSupportIsSupported0()(using site: Site, fixed: Fixed): Option[Value] = Some(bool(false))
  override def bootLoaderSetBootLoaderUnnamedModule0(module: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  // the interpreter defines all classes with the boot loader (their class loader is null), so the boot loader defines
  // the packages of the library (the JDK classes of the project, which are those of java.base, at jrt:/java.base) and
  // of the program (at the root of the class path of their class files)
  private lazy val systemPackages: Map[String, String] =
    val program = for cf <- project.allProjectClassFiles.iterator; url <- project.source(cf).iterator
        if url.toString.endsWith(cf.thisType.fqn + ".class")
      yield cf.thisType.packageName -> url.toString.dropRight(cf.thisType.fqn.length + ".class".length)
    val library = project.allLibraryClassFiles.iterator.map(_.thisType.packageName -> "jrt:/java.base")
    (program ++ library).toMap
  override def bootLoaderGetSystemPackageNames()(using site: Site, fixed: Fixed): Option[Value] =
    Some(newArray(ClassType.String, systemPackages.keys.toSeq.sorted.map(newString(_))))
  override def bootLoaderGetSystemPackageLocation(name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(name) then throwNPE
    Some(systemPackages.get(hostString(name)).map(newString(_)).getOrElse(nullValue))
  // the stack traces of other threads are not recorded (as for Thread.dumpThreads)
  override def threadGetStackTrace0(thread: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(nullValue)
  override def finalizerIsFinalizationEnabled()(using site: Site, fixed: Fixed): Option[Value] = Some(bool(true))
  override def threadClearInterruptEvent()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  // the stack walker: a walk (callStackWalk) has an anchor, which identifies the frames that it has not yet fetched.
  // The frames are the ones of the interpreter's call stack below the frames of the stack walker (the methods of
  // StackWalker and AbstractStackWalker and its subclasses, as in HotSpot), without the frames of the methods that
  // are hidden from stack traces (@Hidden) unless the mode shows hidden frames. callStackWalk fills the first batch
  // and calls doStackWalk on the walker, which consumes the frames (and fetches more with fetchStackFrames); the
  // anchor is invalid afterward. Frames are Class objects (FILL_CLASS_REFS_ONLY) or the StackFrameInfo objects of
  // the buffer, whose MemberName the interpreter fills with the class, name, descriptor and flags of the method (the
  // VM leaves name and type to MethodHandleNatives.expand), and whose bci is the pc of the frame. Live stack frames
  // (FILL_LIVE_STACK_FRAMES) have no locals, operands or monitors.
  private case class Frame(method: Method, pc: Int)

  private val stackWalks = mutable.Map[Long, List[Frame]]()
  private var nextAnchor = 1L
  // the frames of the StackFrameInfo objects that the walks filled, by their addresses
  private val frameInfos = mutable.Map[Addr, Frame]()

  private val StackWalkerClass = ClassType("java/lang/StackWalker")
  private val AbstractStackWalkerClass = ClassType("java/lang/StackStreamFactory$AbstractStackWalker")
  private val StackFrameInfoClass = ClassType("java/lang/StackFrameInfo")
  private val MemberNameClass = ClassType("java/lang/invoke/MemberName")
  private val ClassFrameInfoClass = ClassType("java/lang/ClassFrameInfo")
  private val ResolvedMethodNameClass = ClassType("java/lang/invoke/ResolvedMethodName")
  // since JDK 22, the frames are ClassFrameInfos (with the class or the resolved method and the member flags) and
  // StackFrameInfos also hold the bci, while the name and the descriptor are expanded on demand
  private lazy val classFrameInfos: Boolean = project.classFile(ClassFrameInfoClass).isDefined
  private val HiddenAnnotation = ClassType("jdk/internal/vm/annotation/Hidden")
  private val CallerSensitiveAnnotation = ClassType("jdk/internal/reflect/CallerSensitive")
  private val FillClassRefsOnly = 0x2
  private val ShowHiddenFrames = 0x20

  private def isHidden(m: Method): Boolean = m.runtimeVisibleAnnotations.exists(_.annotationType == HiddenAnnotation)

  // the frames of the current call stack, innermost first, without the frame of the native that walks the stack
  private def stackFrames: List[Frame] =
    val methods = interp.callStack.toList
    val sites = interp.callSites.toList
    methods.zipWithIndex.drop(1).map: (m, i) =>
      Frame(m, sites(i - 1) match
        case Site.Instruction(caller, pc) if caller == m => pc
        case _ => 0)

  private def isStackWalkerFrame(f: Frame): Boolean =
    val cls = f.method.classFile
    cls.thisType == StackWalkerClass || cls.thisType == AbstractStackWalkerClass || cls.superclassType.contains(AbstractStackWalkerClass)

  // fills the frames buffer from the start index with at most batchSize frames, returns the end index
  private def fillFrames(anchor: Long, mode: Int, batchSize: Int, startIndex: Int, frames: Value)(using site: Site): Int =
    val buffer = arrayElements(frames)
    val n = math.max(0, math.min(batchSize, buffer.size - startIndex))
    val (batch, rest) = stackWalks.getOrElse(anchor, List()).splitAt(n)
    stackWalks(anchor) = rest
    batch.zipWithIndex.foreach: (frame, i) =>
      if classFrameInfos then
        val info = buffer(startIndex + i)
        if isNull(info) then throwNPE
        fillClassFrameInfo(info, frame, (mode & FillClassRefsOnly) != 0)
      else if (mode & FillClassRefsOnly) != 0 then
        arrayOps.set(site)(frames, Value.Int32(startIndex + i), classObject(frame.method.classFile.thisType))
      else
        val info = buffer(startIndex + i)
        if isNull(info) then throwNPE
        fillFrameInfo(info, frame)
    startIndex + batch.size

  // the flags of the MemberName of the method (without the reference kind)
  private def memberFlags(m: Method): Int =
    (m.accessFlags & 0xffff) | (if m.isConstructor then 0x00020000 else 0x00010000) |
      (if m.runtimeVisibleAnnotations.exists(_.annotationType == CallerSensitiveAnnotation) then 0x00100000 else 0) |
      (if isHidden(m) then 0x00400000 else 0)

  // keeps the flags of the walker (RETAIN_CLASS_REF_BIT) above the member flags
  private def fillClassFrameInfo(info: Value, frame: Frame, classOnly: Boolean)(using site: Site): Unit =
    val m = frame.method
    val flagsField = FieldIdent(ClassFrameInfoClass, "flags", IntegerType)
    writeField(info, flagsField, Value.Int32((int(readField(info, flagsField)) & ~0x00ffffff) | memberFlags(m)))
    val classOrMemberName =
      if classOnly then classObject(m.classFile.thisType)
      else
        val rmn = createObject(ResolvedMethodNameClass)
        writeField(rmn, FieldIdent(ResolvedMethodNameClass, "vmholder", ClassType.Class), classObject(m.classFile.thisType))
        rmn
    writeField(info, FieldIdent(ClassFrameInfoClass, "classOrMemberName", ClassType.Object), classOrMemberName)
    if !classOnly then
      writeField(info, FieldIdent(StackFrameInfoClass, "bci", IntegerType), Value.Int32(frame.pc))
      ref(info) match
        case RefValue.Object(oid, _, _) => frameInfos(oid) = frame
        case _ => ()

  override def stackFrameInfoExpandStackFrameInfo(info: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val f = ref(info) match
      case RefValue.Object(oid, _, _) => frameInfos.getOrElse(oid, throwClassWithMessage(ClassType("java/lang/InternalError"), "frame is not filled"))
      case _ => throwNPE
    writeField(info, FieldIdent(StackFrameInfoClass, "name", ClassType.String), newString(f.method.name))
    writeField(info, FieldIdent(StackFrameInfoClass, "type", ClassType.Object), newString(f.method.descriptor.toJVMDescriptor))
    Some(void)

  private def fillFrameInfo(info: Value, frame: Frame)(using site: Site): Unit =
    val m = frame.method
    val memberName = readField(info, FieldIdent(StackFrameInfoClass, "memberName", ClassType.Object))
    val refKind = if m.isStatic then 6 else if m.isConstructor then 8 else if m.classFile.isInterfaceDeclaration then 9 else if m.isPrivate then 7 else 5
    val flags = memberFlags(m) | (refKind << 24)
    writeField(memberName, FieldIdent(MemberNameClass, "clazz", ClassType.Class), classObject(m.classFile.thisType))
    writeField(memberName, FieldIdent(MemberNameClass, "name", ClassType.String), newString(m.name))
    writeField(memberName, FieldIdent(MemberNameClass, "type", ClassType.Object), newString(m.descriptor.toJVMDescriptor))
    writeField(memberName, FieldIdent(MemberNameClass, "flags", IntegerType), Value.Int32(flags))
    writeField(info, FieldIdent(StackFrameInfoClass, "bci", IntegerType), Value.Int32(frame.pc))
    ref(info) match
      case RefValue.Object(oid, _, _) => frameInfos(oid) = frame
      case _ => ()

  override def abstractStackWalkerCallStackWalk(walker: Value, mode: Value, skipFrames: Value, contScope: Value, continuation: Value, batchSize: Value, startIndex: Value, frames: Value)(using site: Site, fixed: Fixed): Option[Value] =
    callStackWalk(walker, mode.asInt64.toInt, skipFrames, batchSize, startIndex, frames, count = false)

  override def abstractStackWalkerCallStackWalkCount(walker: Value, mode: Value, skipFrames: Value, contScope: Value, continuation: Value, bufferSize: Value, startIndex: Value, frames: Value)(using site: Site, fixed: Fixed): Option[Value] =
    callStackWalk(walker, int(mode), skipFrames, bufferSize, startIndex, frames, count = true)

  override def abstractStackWalkerFetchStackFramesCount(walker: Value, mode: Value, anchor: Value, lastBatchFrameCount: Value, bufferSize: Value, startIndex: Value, frames: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(frames) then throwNPE
    if !stackWalks.contains(anchor.asInt64) then throwClassWithMessage(ClassType("java/lang/InternalError"), "doStackWalk: corrupted buffers on stack")
    Some(Value.Int32(fillFrames(anchor.asInt64, int(mode), int(bufferSize), int(startIndex), frames) - int(startIndex)))

  // count: doStackWalk takes the number of frames of the batch instead of its end index
  private def callStackWalk(walker: Value, m: Int, skipFrames: Value, batchSize: Value, startIndex: Value, frames: Value, count: Boolean)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(frames) then throwNPE
    val visible = stackFrames.dropWhile(isStackWalkerFrame).drop(int(skipFrames))
      .filter(f => (m & ShowHiddenFrames) != 0 || !isHidden(f.method))
    val anchor = nextAnchor
    nextAnchor += 1
    stackWalks(anchor) = visible
    try
      val end = fillFrames(anchor, m, int(batchSize), int(startIndex), frames)
      val doStackWalk = findMethod(AbstractStackWalkerClass, "doStackWalk", "(JIIII)Ljava/lang/Object;")
      val args =
        if count then Seq(walker, Value.Int64(anchor), skipFrames, Value.Int32(end - int(startIndex)), startIndex, Value.Int32(end))
        else Seq(walker, Value.Int64(anchor), skipFrames, batchSize, startIndex, Value.Int32(end))
      Some(interp.invoke(doStackWalk, args))
    finally stackWalks.remove(anchor)

  override def abstractStackWalkerFetchStackFrames(walker: Value, mode: Value, anchor: Value, batchSize: Value, startIndex: Value, frames: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(frames) then throwNPE
    if !stackWalks.contains(anchor.asInt64) then throwClassWithMessage(ClassType("java/lang/InternalError"), "doStackWalk: corrupted buffers on stack")
    Some(Value.Int32(fillFrames(anchor.asInt64, mode.asInt64.toInt, int(batchSize), int(startIndex), frames)))

  // the interpreter has no continuations
  override def abstractStackWalkerSetContinuation(walker: Value, anchor: Value, frames: Value, continuation: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(void)

  // the class, method, source file and line number of the frame (-2 for native methods, -1 if unknown); the module
  // and the class loader are not recorded
  override def stackTraceElementInitStackTraceElement(element: Value, frame: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(element) || isNull(frame) then throwNPE
    val f = ref(frame) match
      case RefValue.Object(oid, _, _) => frameInfos.getOrElse(oid, throwClassWithMessage(ClassType("java/lang/InternalError"), "frame is not filled"))
      case _ => throwNPE
    val ste = ClassType("java/lang/StackTraceElement")
    val cls = f.method.classFile
    writeField(element, FieldIdent(ste, "declaringClassObject", ClassType.Class), classObject(cls.thisType))
    writeField(element, FieldIdent(ste, "declaringClass", ClassType.String), newString(cls.thisType.toJava))
    writeField(element, FieldIdent(ste, "methodName", ClassType.String), newString(f.method.name))
    writeField(element, FieldIdent(ste, "fileName", ClassType.String), cls.sourceFile.map(newString(_)).getOrElse(nullValue))
    val line = if f.method.isNative then -2 else f.method.body.flatMap(_.lineNumber(f.pc)).getOrElse(-1)
    writeField(element, FieldIdent(ste, "lineNumber", IntegerType), Value.Int32(line))
    Some(void)

  // the time and processes of the host: the nanoseconds since the offset (getNanoTimeAdjustment is -1 if the offset
  // is not within 2^32 seconds of the current time), the processes of ProcessHandle (isAlive0 is the start time of a
  // live process in milliseconds, 0 if it is unknown, -1 if the process is not alive; parent0 is -1 if the process has
  // no parent or another start time)
  override def vmGetNanoTimeAdjustment(offsetInSeconds: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val now = java.time.Instant.now
    val seconds = now.getEpochSecond - offsetInSeconds.asInt64
    Some(Value.Int64(if math.abs(seconds) > (1L << 32) then -1 else seconds * 1000000000L + now.getNano))
  override def processHandleInitNative()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def inetAddressInit()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def objectStreamClassInitNative()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  // the JVM that runs the program on the host determines the same time zone
  override def timeZoneGetSystemTimeZoneID(javaHome: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(newString(java.util.TimeZone.getDefault.getID))
  override def processHandleGetCurrentPid0()(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int64(ProcessHandle.current.pid))
  private def startTime(p: ProcessHandle): Long =
    p.info.startInstant.map[Long](_.toEpochMilli).orElse(0L)
  override def processHandleIsAlive0(pid: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val p = ProcessHandle.of(pid.asInt64)
    Some(Value.Int64(if p.isPresent && p.get.isAlive then startTime(p.get) else -1))
  override def processHandleDestroy0(pid: Value, startTime: Value, force: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(processes.destroy(pid.asInt64, startTime.asInt64, int(force) != 0)))
  // the children of the process (all processes for 0): their pids, the pids of their parents and their start times,
  // as many as fit into the arrays (ppids and startTimes may be null), and their number
  override def processHandleGetProcessPids0(pid: Value, pids: Value, ppids: Value, startTimes: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(pids) then throwNPE
    val ps = (if pid.asInt64 == 0 then ProcessHandle.allProcesses
      else ProcessHandle.of(pid.asInt64).map[java.util.stream.Stream[ProcessHandle]](_.children).orElse(java.util.stream.Stream.empty()))
      .toList.toArray(Array[ProcessHandle]()).toSeq
    def set(array: Value, i: Int, v: Long) =
      if !isNull(array) && i < arrayElements(array).size then arrayOps.set(site)(array, Value.Int32(i), Value.Int64(v))
    ps.zipWithIndex.foreach: (p, i) =>
      set(pids, i, p.pid)
      set(ppids, i, p.parent.map[Long](_.pid).orElse(0L))
      set(startTimes, i, startTime(p))
    Some(Value.Int32(ps.size))
  override def processHandleCompletion(pid: Value, shouldReap: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(processes.completion(pid.asInt64))
  // the native initialization (the search path, the SIGCHLD handler) has no effect on the interpreter
  override def processImplInit()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def processImplForkAndExec(process: Value, mode: Value, helperPath: Value, prog: Value, argBlock: Value, argc: Value, envBlock: Value, envc: Value, dir: Value, fds: Value, redirectErrorStream: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(processes.forkAndExec(prog, argBlock, argc, envBlock, envc, dir, fds, redirectErrorStream))
  override def processHandleParent0(pid: Value, start: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val p = ProcessHandle.of(pid.asInt64)
    val matches = p.isPresent && (start.asInt64 == 0 || startTime(p.get) == 0 || startTime(p.get) == start.asInt64)
    Some(Value.Int64(if matches then p.get.parent.map[Long](_.pid).orElse(-1L) else -1))

  // JAXP (java.xml) configuration: the JDK loads $java.home/conf/jaxp.properties (with stax, stax.properties if
  // there is no jaxp.properties) and the file of the system property java.xml.config.file, with the file system:
  // JDK 21 in SecuritySupport.readConfig into a static cache, JDK 25 in JdkXmlConfig.loadConfig into the jaxpConfig
  // properties, which SecuritySupport.readConfig reads. The analyzed java.base and java.xml are those of the JDK
  // that runs the interpreter, so the models load the files of its java.home (they set jdk.xml.* limits);
  // java.xml.config.file is not a property of the interpreted programs
  override def securitySupportReadConfig(name: Value, stax: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(Option(jaxpConfig(stax == bool(true)).getProperty(hostString(name))).map(newString(_)).getOrElse(nullValue))
  override def jdkXmlConfigLoadConfig(config: Value, stax: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val properties = readField(config, FieldIdent(ClassType("jdk/xml/internal/JdkXmlConfig"), "jaxpConfig", PropertiesClass))
    val setProperty = findMethod(PropertiesClass, "setProperty", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;")
    val loaded = jaxpConfig(stax == bool(true))
    loaded.stringPropertyNames().forEach: name =>
      interp.invoke(setProperty, Seq(properties, makeStringObj(name), makeStringObj(loaded.getProperty(name))))
    Some(void)

  // the interpreter has a single class namespace: Class.forName finds every class regardless of the loader, and the
  // class loaders themselves are not initialized (ClassLoader.getSystemClassLoader would initialize the built-in
  // loaders with their URL class paths). With no context class loader, FactoryFinder.getProviderClass loads the
  // provider classes with Class.forName and the loader of FactoryFinder (doFallback), which finds the same classes
  override def securitySupportGetContextClassLoader()(using site: Site, fixed: Fixed): Option[Value] = Some(nullValue)

  // JAXP loads its messages with ResourceBundle.getBundle, which needs the modules of the classes (Class.getModule),
  // which the interpreter does not model. The bundles of java.xml are either classes (ListResourceBundle), which are
  // instantiated, or properties files in the module, which are read from the run-time image of the JDK that runs the
  // interpreter (the analyzed one). The properties of the candidate locales (base, language, language and country)
  // are loaded in this order into one PropertyResourceBundle, so the most specific value of each key is found, as
  // with the parent chain of ResourceBundle.getBundle
  override def securitySupportGetResourceBundle(bundle: Value, locale: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(resourceBundle(hostString(bundle), stringValueOf(locale)))

  // the resources of the program (ProjectResources): a ByteArrayInputStream with the content of the resource, or
  // null if the program has no such resource. The interpreter does not model the class loaders (Class.getClassLoader
  // returns null) and the modules of the classes (Class.getResourceAsStream looks up the resources of named modules
  // first), the program is on the class path.
  private def resourceStream(path: String)(using site: Site, fixed: Fixed): Value =
    ProjectResources.read(project, path) match
      case None => nullValue
      case Some(bytes) =>
        val cls = ClassType("java/io/ByteArrayInputStream")
        val init = findMethod(cls, "<init>", "([B)V")
        ensureInitialization(init)(cls)
        val stream = createObject(cls)
        interp.invoke(init, Seq(stream, newArray(ByteType, bytes.toSeq.map(b => Value.Int32(b.toInt)))))
        stream

  override def classGetResourceAsStream(cls: Value, name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(name) then throwNPE
    else classType(cls) match
      case ct: ClassType => Some(resourceStream(ProjectResources.nameRelativeTo(ct, hostString(name))))
      // the resources of array classes are looked up relative to the package of the element class
      case _ => None
  override def classLoaderGetResourceAsStream(loader: Value, name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(name) then throwNPE else Some(resourceStream(hostString(name)))
  override def classLoaderGetSystemResourceAsStream(name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(name) then throwNPE else Some(resourceStream(hostString(name)))

  private val URLClass = ClassType("java/net/URL")

  // the URL of a resource of the program (file: or jar:file:, see ProjectResources.url), null if there is none
  private def resourceURL(path: String)(using site: Site, fixed: Fixed): Value =
    ProjectResources.url(project, path) match
      case None => nullValue
      case Some(spec) =>
        val init = findMethod(URLClass, "<init>", "(Ljava/lang/String;)V")
        ensureInitialization(init)(URLClass)
        val url = createObject(URLClass)
        interp.invoke(init, Seq(url, makeStringObj(spec)))
        url

  override def classGetResource(cls: Value, name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(name) then throwNPE
    else classType(cls) match
      case ct: ClassType => Some(resourceURL(ProjectResources.nameRelativeTo(ct, hostString(name))))
      case _ => None
  override def classLoaderGetResource(loader: Value, name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(name) then throwNPE else Some(resourceURL(hostString(name)))
  override def classLoaderGetSystemResource(name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(name) then throwNPE else Some(resourceURL(hostString(name)))

  // openStream of the URL of a resource of the program: the stream of the resource; other URLs are not modeled
  override def urlOpenStream(url: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(url) then None
    else
      val spec = hostString(interp.invoke(findMethod(URLClass, "toExternalForm", "()Ljava/lang/String;"), Seq(url)))
      ProjectResources.nameOf(project, spec).map(resourceStream)

  // ServiceLoader: the providers are looked up in the module layers (ModuleServicesLookupIterator, which needs the
  // boot loader's native module setup) and with the class path loaders in META-INF/services
  // (LazyClassPathLookupIterator, which reads resources). The interpreted programs are not modules and the
  // interpreter does not model the providers of the JDK's modules. The model returns an iterator over the providers
  // that the program declares in META-INF/services (ServiceProviders), as LazyClassPathLookupIterator creates them:
  // a ServiceLoader.ProviderImpl with the public constructor without parameters of the provider class, which
  // Provider.get calls (and wraps its exceptions in ServiceConfigurationError). Providers that are not found, are
  // not subtypes of the service or have no such constructor (ServiceConfigurationError) are not supported.
  override def serviceLoaderNewLookupIterator(loader: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val service = classType(readField(loader, FieldIdent(ServiceLoaderClass, "service", ClassType.Class)))
    val providers = service match
      case ct: ClassType => ServiceProviders.of(project).getOrElse(ct, Seq())
      case _ => Seq()
    val list = createObject(ArrayListClass)
    interp.invoke(findMethod(ArrayListClass, "<init>", "()V"), Seq(list))
    val add = findMethod(ArrayListClass, "add", "(Ljava/lang/Object;)Z")
    providers.foreach(p => interp.invoke(add, Seq(list, serviceProvider(loader, service, p))))
    Some(interp.invoke(findMethod(ArrayListClass, "iterator", "()Ljava/util/Iterator;"), Seq(list)))
