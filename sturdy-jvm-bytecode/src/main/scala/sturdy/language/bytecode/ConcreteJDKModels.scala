package sturdy.language.bytecode

import org.opalj.br.*
import org.opalj.br.analyses.Project
import sturdy.data.noJoin
import sturdy.language.bytecode.ConcreteInterpreter.{Addr, RefValue, Value}
import sturdy.language.bytecode.abstractions.{FieldIdent, Site}
import sturdy.language.bytecode.generic.JDKModels
import sturdy.language.bytecode.util.ClassTypeValues

import java.net.URL
import scala.collection.mutable

// Models of native methods (and of a few JDK methods that depend on VM-internal initialization) for the concrete
// interpreter: the concrete instance of the interface of the models of JDK methods (generic.JDKModels), whose
// operations the constant analysis implements in analyses.ConstantJDKModels.
//
// The JDK class library is interpreted from its bytecode. However, native methods have no bytecode, and parts of the
// JDK are initialized by the VM during startup (System.initPhase1-3), which the interpreter does not execute.
// This class provides the semantics of these methods. The other operations of the interface have their default
// (None): the interpreter executes the bytecode of the method. The natives of Unsafe, VarHandle and of the reflection
// API are modeled by UnsafeModel, VarHandleModel and ReflectionModel, which are not part of the interface.
class ConcreteJDKModels(val interp: ConcreteInterpreter.Instance) extends JDKModels[Value](interp.project):
  import interp.{*, given}

  private given sturdy.effect.failure.Failure = interp.failure

  // System.out and System.err
  private var sysOut: Option[Value] = None
  private var sysErr: Option[Value] = None

  // the java.lang.Thread object returned by Thread.currentThread
  private var mainThread: Option[Value] = None

  private val identityHashes = mutable.Map[Any, Int]()

  private val simpleNames = mutable.Map[Type, Value]()

  private lazy val unsafe = UnsafeModel(this)
  private lazy val varHandles = VarHandleModel(this)
  private lazy val reflection = ReflectionModel(this)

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
      case _ => String(bytes.grouped(2).map(p => (((p(0) & 0xff) << 8) | (p(1) & 0xff)).toChar).toArray)

  def newString(s: String)(using Site): Value =
    if s == null then nullValue else createStringObj(s)

  def newArray(componentType: FieldType, elements: Seq[Value])(using site: Site): Value =
    val arr = createArray(Value.Int32(elements.size), componentType)
    elements.zipWithIndex.foreach: (e, i) =>
      arrayOps.set(site)(arr, Value.Int32(i), e)
    arr

  private def staticFieldAddr(cls: ClassType, name: String, fieldType: FieldType): Option[Addr] =
    staticFieldTable.get((), FieldIdent(cls, name, fieldType)).option(None)(Some(_))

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

  // -------------------------------------------------------------------------------------------------------------
  // models

  // classes whose methods are modeled and whose static initializers are therefore not executed.
  // the initialization of the method handle infrastructure requires large parts of the VM.
  val modeledClasses: Set[String] = Set("java/lang/invoke/MethodHandles", "java/lang/invoke/MethodHandles$Lookup", "java/lang/invoke/VarHandle")

  // the operations of the interface (generic.JDKModels), then the natives of Unsafe, VarHandle and reflection
  override def invoke(mth: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    super.invoke(mth, args).orElse:
      val cls = mth.classFile.thisType.fqn
      if mth.isNative && cls == "jdk/internal/misc/Unsafe" then unsafe.invoke(mth, args)
      else if cls == "java/lang/invoke/VarHandle" then varHandles.invoke(mth, args)
      else reflection.invoke(mth, args)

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
    case ct: ClassType => project.classFile(ct)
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

  private def invokeMethodHandle(handleObj: Value, args: Seq[Value])(using site: Site, fixed: Fixed): Value =
    val handle = ref(handleObj) match
      case RefValue.Object(oid, _, _) => methodHandles.getOrElse(oid, throw UnsupportedOperationException(s"unknown method handle $handleObj"))
      case _ => throwNPE
    def invokeWith(mth: Method, receiver: Option[Value], params: Seq[Value]): Value =
      val unboxed = params.zip(mth.parameterTypes).map((v, t) => unbox(t, v))
      box(mth.returnType, interp.invoke(mth, receiver.toSeq ++ unboxed))
    handle match
      case GetFieldMethodHandle(cls, name, fieldType) =>
        if isNull(args.head) then throwNPE
        box(fieldType, readField(args.head, FieldIdent(cls, name, fieldType)))
      case InvokeStaticMethodHandle(cls, _, name, descriptor) =>
        val m = findMethod(cls.asClassType, name, descriptor.toJVMDescriptor)
        ensureInitialization(m)(m.classFile.thisType)
        invokeWith(m, None, args)
      case h: InvokeVirtualMethodHandle =>
        if isNull(args.head) then throwNPE
        val resolved = findMethod(h.receiverType.asClassType, h.name, h.methodDescriptor.toJVMDescriptor)
        val selected = sturdy.language.bytecode.algorithms.java6.selectVirtualMethod(resolved, project.classFile(typeOf(args.head).mostPreciseClassType).get)(using throwClass(site))
        invokeWith(selected, Some(args.head), args.tail)
      case h => throw UnsupportedOperationException(s"unsupported method handle $h")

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
    thread

  private val PropertiesClass = ClassType("java/util/Properties")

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
    for name <- hostPropertyNames; value <- Option(System.getProperty(name)) do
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
  override def objectGetClass(obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(classObject(typeOf(obj)))
  override def objectClone(obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(cloneValue(obj))
  override def objectNotify(obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def objectNotifyAll(obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def objectWait0(obj: Value, timeoutMillis: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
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
    Some(mainThread.getOrElse:
      val t = createMainThread
      mainThread = Some(t)
      t)
  // we do not record stack traces
  override def throwableFillInStackTrace(throwable: Value, dummy: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(throwable)

  // java.lang.ref.Reference: the interpreter has no garbage collector, so references are only cleared explicitly
  override def referenceRefersTo0(reference: Value, obj: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(readField(reference, ReferenceReferent) == obj))
  override def phantomReferenceRefersTo0(reference: Value, obj: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(readField(reference, ReferenceReferent) == obj))
  override def referenceGet0(reference: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(readField(reference, ReferenceReferent))
  override def referenceClear0(reference: Value)(using site: Site, fixed: Fixed): Option[Value] =
    writeField(reference, ReferenceReferent, nullValue)
    Some(void)

  // java.lang.Class, java.lang.reflect.Array
  override def classDesiredAssertionStatus0(cls: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(bool(false))
  override def classGetPrimitiveClass(name: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(classObject(primitiveType(hostString(name))))
  override def classIsArray(cls: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(bool(classType(cls).isArrayType))
  override def classIsPrimitive(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(classType(cls).isBaseType || classType(cls).isVoidType))
  override def classIsInterface(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(classFileOf(classType(cls)).exists(_.isInterfaceDeclaration)))
  override def classIsHidden(cls: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(bool(false))
  override def classIsInstance(cls: Value, obj: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(!isNull(obj) && isSubtype(typeOf(obj), classType(cls))))
  override def classIsAssignableFrom(cls: Value, other: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if isNull(other) then throwNPE
    Some(bool(isSubtype(classType(other), classType(cls))))
  override def classGetSuperclass(cls: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(classType(cls) match
    case _: ArrayType => classObject(ClassType.Object)
    case ct: ClassType =>
      classFileOf(ct).filterNot(_.isInterfaceDeclaration).flatMap(_.superclassType).map(classObject(_)).getOrElse(nullValue)
    case _ => nullValue)
  override def classGetModifiers(cls: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(classType(cls) match
    case ct: ClassType => Value.Int32(classFileOf(ct).map(sturdy.language.bytecode.generic.ReflectionLookup.classModifiers).getOrElse(0))
    // arrays and primitive types are public, final and abstract
    case _ => Value.Int32(0x1 | 0x10 | 0x400))
  override def classInitClassName(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val name = makeStringObj(javaName(classType(cls)))
    writeField(cls, FieldIdent.ClassName, name)
    Some(name)
  // getSimpleName relies on reflection data, which requires much of the VM. The JVM caches the simple name. It is only
  // interned if it is the name of the class (a top-level class in the unnamed package), since it is computed as a
  // substring of the name otherwise
  override def classGetSimpleName(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val t = classType(cls)
    val name = simpleName(t)
    Some(if name == javaName(t) then makeStringObj(name) else simpleNames.getOrElseUpdate(t, newString(name)))
  // used by Enum.valueOf, normally implemented with reflection
  override def classGetEnumConstantsShared(cls: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(classType(cls) match
    case ct: ClassType if classFileOf(ct).exists(_.isEnumDeclaration) => invokeStatic(ct, "values", s"()[L${ct.fqn};", Seq())
    case _ => nullValue)
  override def arrayNewArray(componentType: Value, length: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val n = int(length)
    if n < 0 then throwClass(site)(ClassType.NegativeArraySizeException)
    Some(classType(componentType) match
      case VoidType => throwClass(site)(ClassType("java/lang/IllegalArgumentException"))
      case ft: FieldType => createArray(Value.Int32(n), ft)
      case t => throw IllegalStateException(s"unexpected component type $t"))
  override def arrayGetLength(array: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(ref(array) match
    case RefValue.Array(_, _, _, size) => Value.Int32(size)
    case RefValue.Null => throwNPE
    case _ => throwClass(site)(ClassType("java/lang/IllegalArgumentException")))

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

  // method handles and reflection
  override def reflectionGetCallerClass()(using site: Site, fixed: Fixed): Option[Value] =
    // the top of the call stack is getCallerClass itself, followed by the caller-sensitive method and its caller
    Some(interp.callStack.lift(2).map(m => classObject(m.classFile.thisType)).getOrElse(nullValue))
  override def methodHandlesLookup()(using site: Site, fixed: Fixed): Option[Value] =
    Some(createObject(ClassType("java/lang/invoke/MethodHandles$Lookup")))
  override def methodHandlesArrayElementVarHandle(arrayClass: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(varHandles.arrayHandle(arrayClass))
  override def lookupFindVarHandle(lookup: Value, declaringClass: Value, name: Value, fieldType: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(varHandles.fieldHandle(name, fieldType, isStatic = false))
  override def lookupFindStaticVarHandle(lookup: Value, declaringClass: Value, name: Value, fieldType: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(varHandles.fieldHandle(name, fieldType, isStatic = true))
  override def methodHandleInvokeWithArguments(handle: Value, arguments: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(invokeMethodHandle(handle, arrayElements(arguments)))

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
