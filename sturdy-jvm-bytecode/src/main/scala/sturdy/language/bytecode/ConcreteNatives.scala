package sturdy.language.bytecode

import org.opalj.br.*
import org.opalj.br.analyses.Project
import sturdy.data.noJoin
import sturdy.language.bytecode.ConcreteInterpreter.{Addr, RefValue, Value}
import sturdy.language.bytecode.abstractions.{FieldIdent, Site}
import sturdy.language.bytecode.util.ClassTypeValues

import java.net.URL
import scala.collection.mutable

// Models of native methods (and of a few JDK methods that depend on VM-internal initialization) for the concrete interpreter.
//
// The JDK class library is interpreted from its bytecode. However, native methods have no bytecode, and parts of the
// JDK are initialized by the VM during startup (System.initPhase1-3), which the interpreter does not execute.
// This class provides the semantics of these methods. Methods are identified by their declaring class, name and descriptor.
class ConcreteNatives(val interp: ConcreteInterpreter.Instance):
  import interp.{*, given}

  private given sturdy.effect.failure.Failure = interp.failure

  private type Model = (Seq[Value], Site, Fixed) => Value

  // System.out and System.err
  private var sysOut: Option[Value] = None
  private var sysErr: Option[Value] = None

  // the java.lang.Thread object returned by Thread.currentThread
  private var mainThread: Option[Value] = None

  private val identityHashes = mutable.Map[Any, Int]()

  private lazy val unsafe = UnsafeModel(this)
  private lazy val varHandles = VarHandleModel(this)

  def void: Value = Value.Void

  def bool(b: Boolean): Value = Value.Int32(if b then 1 else 0)

  def int(v: Value): Int = v.asInt32

  def ref(v: Value): RefValue = v.asRef

  def isNull(v: Value): Boolean = ref(v) == RefValue.Null

  def nullValue: Value = Value.ReferenceValue(RefValue.Null)

  private def throwNPE(using site: Site): Nothing = throwClass(site)(ClassType.NullPointerException)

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

  private def findMethod(cls: ClassType, name: String, descriptor: String): Method =
    project.classFile(cls).flatMap(_.findMethod(name, MethodDescriptor(descriptor))).getOrElse:
      throw IllegalStateException(s"method $cls.$name$descriptor not found")

  // invokes a static method of the JDK, initializing its class first
  private def invokeStatic(cls: ClassType, name: String, descriptor: String, args: Seq[Value])(using site: Site, fixed: Fixed): Value =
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

  def simpleName(t: Type): String = t match
    case at: ArrayType => simpleName(at.componentType) + "[]"
    case ct: ClassType =>
      val name = ct.simpleName
      val inner = name.substring(name.lastIndexOf('$') + 1)
      if inner.nonEmpty && inner.forall(_.isDigit) then "" else inner
    case bt => bt.toJava

  private def primitiveType(name: String): Type = name match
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

  private def isSubtype(sub: Type, sup: Type): Boolean = (sub, sup) match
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

  def invoke(mth: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val cls = mth.classFile.thisType.fqn
    val key = s"$cls.${mth.name}${mth.descriptor.toJVMDescriptor}"
    models.get(key) match
      case Some(model) => Some(model(args, site, fixed))
      case None =>
        if cls == "java/io/PrintStream" then printStreamModel(mth, args)
        else if mth.isNative && mth.name == "registerNatives" then Some(void)
        else if mth.isNative && cls == "java/lang/StrictMath" then Some(strictMath(mth, args))
        else if mth.isNative && cls == "jdk/internal/misc/Unsafe" then unsafe.invoke(mth, args)
        else if cls == "java/lang/invoke/VarHandle" then varHandles.invoke(mth, args)
        else None

  // System.out.print*/println* write to the output buffers of the interpreter
  private def printStreamModel(mth: Method, args: Seq[Value])(using Site, Fixed): Option[Value] =
    val buffer =
      if sysOut.contains(args.head) then interp.stdout
      else if sysErr.contains(args.head) then interp.stderr
      else return None
    val text: String = mth.name match
      case "print" | "println" if args.size == 2 =>
        val arg = args(1)
        mth.descriptor.parameterType(0) match
          case BooleanType => (int(arg) != 0).toString
          case CharType => int(arg).toChar.toString
          case IntegerType => int(arg).toString
          case LongType => arg.asInt64.toString
          case FloatType => arg.asFloat32.toString
          case DoubleType => arg.asFloat64.toString
          case ArrayType(CharType) =>
            if isNull(arg) then throwNPE
            String(arrayElements(arg).map(c => int(c).toChar).toArray)
          case ClassType.String => String.valueOf(hostString(arg))
          case _ => stringValueOf(arg)
      case "println" if args.size == 1 => ""
      case "write" if mth.descriptor.toJVMDescriptor == "(I)V" => int(args(1)).toChar.toString
      case "flush" => return Some(void)
      case _ => return None
    val output = if mth.name == "println" then text + "\n" else text
    buffer.append(output)
    if interp.echoOutput then
      if buffer eq interp.stdout then Console.out.print(output) else Console.err.print(output)
    Some(void)

  private def strictMath(mth: Method, args: Seq[Value]): Value =
    val paramClasses = mth.parameterTypes.map:
      case DoubleType => java.lang.Double.TYPE
      case t => throw UnsupportedOperationException(s"unsupported StrictMath method ${mth.toJava}")
    val hostArgs = args.map(a => java.lang.Double.valueOf(a.asFloat64))
    val result = classOf[java.lang.StrictMath].getMethod(mth.name, paramClasses*).invoke(null, hostArgs*)
    Value.Float64(result.asInstanceOf[java.lang.Double].doubleValue())

  private def arraycopy(args: Seq[Value])(using site: Site): Value =
    val Seq(src, srcPosV, dest, destPosV, lengthV) = args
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

  private def classFileOf(t: Type): Option[ClassFile] = t match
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

  private val FieldClass = ClassType("java/lang/reflect/Field")

  // a java.lang.reflect.Field object with the fields that are needed by Unsafe.objectFieldOffset
  private def reflectField(cls: Value, nameV: Value)(using site: Site): Value =
    if isNull(nameV) then throwNPE
    val name = hostString(nameV)
    val field = classType(cls) match
      case ct: ClassType => classFileOf(ct).flatMap(_.fields.find(_.name == name))
      case _ => None
    field match
      case None => throwClass(site)(ClassType("java/lang/NoSuchFieldException"))
      case Some(f) =>
        val obj = createObject(FieldClass)
        writeField(obj, FieldIdent(FieldClass, "clazz", ClassType.Class), cls)
        writeField(obj, FieldIdent(FieldClass, "name", ClassType.String), makeStringObj(name))
        writeField(obj, FieldIdent(FieldClass, "type", ClassType.Class), classObject(f.fieldType))
        writeField(obj, FieldIdent(FieldClass, "modifiers", IntegerType), Value.Int32(f.accessFlags))
        obj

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

  private val models: Map[String, Model] = Map(
    // java.lang.Object
    "java/lang/Object.hashCode()I" -> { (args, _, _) => Value.Int32(identityHash(args.head)) },
    "java/lang/Object.getClass()Ljava/lang/Class;" -> { (args, site, _) => classObject(typeOf(args.head))(using site) },
    "java/lang/Object.clone()Ljava/lang/Object;" -> { (args, site, _) => cloneValue(args.head)(using site) },
    "java/lang/Object.notify()V" -> { (_, _, _) => void },
    "java/lang/Object.notifyAll()V" -> { (_, _, _) => void },
    "java/lang/Object.wait0(J)V" -> { (_, _, _) => void },

    // java.lang.System
    "java/lang/System.arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V" -> { (args, site, _) => arraycopy(args)(using site) },
    "java/lang/System.identityHashCode(Ljava/lang/Object;)I" -> { (args, _, _) => Value.Int32(identityHash(args.head)) },
    "java/lang/System.currentTimeMillis()J" -> { (_, _, _) => Value.Int64(System.currentTimeMillis()) },
    "java/lang/System.nanoTime()J" -> { (_, _, _) => Value.Int64(System.nanoTime()) },
    "java/lang/System.getenv(Ljava/lang/String;)Ljava/lang/String;" -> { (_, _, _) => nullValue },
    "java/lang/Runtime.availableProcessors()I" -> { (_, _, _) => Value.Int32(1) },

    // java.lang.Thread
    "java/lang/Thread.currentThread()Ljava/lang/Thread;" -> { (_, site, _) =>
      mainThread.getOrElse:
        val t = createMainThread(using site)
        mainThread = Some(t)
        t
    },

    // java.lang.Throwable: we do not record stack traces
    "java/lang/Throwable.fillInStackTrace(I)Ljava/lang/Throwable;" -> { (args, _, _) => args.head },

    // java.lang.Class
    "java/lang/Class.desiredAssertionStatus0(Ljava/lang/Class;)Z" -> { (_, _, _) => bool(false) },
    "java/lang/Class.getPrimitiveClass(Ljava/lang/String;)Ljava/lang/Class;" -> { (args, site, _) =>
      classObject(primitiveType(hostString(args.head)))(using site)
    },
    "java/lang/Class.isArray()Z" -> { (args, _, _) => bool(classType(args.head).isArrayType) },
    "java/lang/Class.isPrimitive()Z" -> { (args, _, _) => bool(classType(args.head).isBaseType || classType(args.head).isVoidType) },
    "java/lang/Class.isInterface()Z" -> { (args, _, _) => bool(classFileOf(classType(args.head)).exists(_.isInterfaceDeclaration)) },
    "java/lang/Class.isHidden()Z" -> { (_, _, _) => bool(false) },
    "java/lang/Class.isInstance(Ljava/lang/Object;)Z" -> { (args, _, _) =>
      bool(!isNull(args(1)) && isSubtype(typeOf(args(1)), classType(args.head)))
    },
    "java/lang/Class.isAssignableFrom(Ljava/lang/Class;)Z" -> { (args, site, _) =>
      if isNull(args(1)) then throwNPE(using site)
      bool(isSubtype(classType(args(1)), classType(args.head)))
    },
    "java/lang/Class.getSuperclass()Ljava/lang/Class;" -> { (args, site, _) =>
      classType(args.head) match
        case _: ArrayType => classObject(ClassType.Object)(using site)
        case ct: ClassType =>
          classFileOf(ct).filterNot(_.isInterfaceDeclaration).flatMap(_.superclassType).map(classObject(_)(using site)).getOrElse(nullValue)
        case _ => nullValue
    },
    "java/lang/Class.getModifiers()I" -> { (args, _, _) =>
      classType(args.head) match
        case ct: ClassType => Value.Int32(classFileOf(ct).map(_.accessFlags & 0xffdf).getOrElse(0))
        // arrays and primitive types are public, final and abstract
        case _ => Value.Int32(0x1 | 0x10 | 0x400)
    },
    "java/lang/Class.initClassName()Ljava/lang/String;" -> { (args, site, _) =>
      val name = makeStringObj(javaName(classType(args.head)))(using site)
      writeField(args.head, FieldIdent.ClassName, name)
      name
    },
    // getSimpleName relies on reflection data, which requires much of the VM
    "java/lang/Class.getSimpleName()Ljava/lang/String;" -> { (args, site, _) =>
      makeStringObj(simpleName(classType(args.head)))(using site)
    },
    // used by Enum.valueOf, normally implemented with reflection
    "java/lang/Class.getEnumConstantsShared()[Ljava/lang/Object;" -> { (args, site, fixed) =>
      classType(args.head) match
        case ct: ClassType if classFileOf(ct).exists(_.isEnumDeclaration) =>
          invokeStatic(ct, "values", s"()[L${ct.fqn};", Seq())(using site, fixed)
        case _ => nullValue
    },
    "java/lang/reflect/Array.newArray(Ljava/lang/Class;I)Ljava/lang/Object;" -> { (args, site, _) =>
      val length = int(args(1))
      if length < 0 then throwClass(site)(ClassType.NegativeArraySizeException)
      classType(args.head) match
        case VoidType => throwClass(site)(ClassType("java/lang/IllegalArgumentException"))
        case ft: FieldType => createArray(Value.Int32(length), ft)(using site)
        case t => throw IllegalStateException(s"unexpected component type $t")
    },
    "java/lang/reflect/Array.getLength(Ljava/lang/Object;)I" -> { (args, site, _) =>
      ref(args.head) match
        case RefValue.Array(_, _, _, size) => Value.Int32(size)
        case RefValue.Null => throwNPE(using site)
        case _ => throwClass(site)(ClassType("java/lang/IllegalArgumentException"))
    },

    // bit-level conversions of floating point numbers
    "java/lang/Float.floatToRawIntBits(F)I" -> { (args, _, _) => Value.Int32(java.lang.Float.floatToRawIntBits(args.head.asFloat32)) },
    "java/lang/Float.intBitsToFloat(I)F" -> { (args, _, _) => Value.Float32(java.lang.Float.intBitsToFloat(int(args.head))) },
    "java/lang/Double.doubleToRawLongBits(D)J" -> { (args, _, _) => Value.Int64(java.lang.Double.doubleToRawLongBits(args.head.asFloat64)) },
    "java/lang/Double.longBitsToDouble(J)D" -> { (args, _, _) => Value.Float64(java.lang.Double.longBitsToDouble(args.head.asInt64)) },

    // strings
    "java/lang/StringUTF16.isBigEndian()Z" -> { (_, _, _) => bool(true) },
    "java/lang/String.intern()Ljava/lang/String;" -> { (args, _, _) =>
      internedStrings.getOrElseUpdate(hostString(args.head), args.head)
    },
    // case conversion depends on the default locale, which is initialized from the system properties
    "java/lang/String.toUpperCase()Ljava/lang/String;" -> { (args, site, _) =>
      val s = hostString(args.head)
      val upper = s.toUpperCase(java.util.Locale.ROOT)
      if upper == s then args.head else newString(upper)(using site)
    },
    "java/lang/String.toLowerCase()Ljava/lang/String;" -> { (args, site, _) =>
      val s = hostString(args.head)
      val lower = s.toLowerCase(java.util.Locale.ROOT)
      if lower == s then args.head else newString(lower)(using site)
    },

    // reflection
    "java/lang/Class.getDeclaredField(Ljava/lang/String;)Ljava/lang/reflect/Field;" -> { (args, site, _) =>
      reflectField(args.head, args(1))(using site)
    },
    "jdk/internal/reflect/Reflection.getCallerClass()Ljava/lang/Class;" -> { (_, site, _) =>
      // the top of the call stack is getCallerClass itself, followed by the caller-sensitive method and its caller
      interp.callStack.lift(2).map(m => classObject(m.classFile.thisType)(using site)).getOrElse(nullValue)
    },
    "java/lang/invoke/MethodHandles.lookup()Ljava/lang/invoke/MethodHandles$Lookup;" -> { (_, site, _) =>
      createObject(ClassType("java/lang/invoke/MethodHandles$Lookup"))(using site)
    },
    "java/lang/invoke/MethodHandles$Lookup.findVarHandle(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/VarHandle;" -> { (args, site, _) =>
      varHandles.fieldHandle(args(1), args(2), isStatic = false)(using site)
    },
    "java/lang/invoke/MethodHandles$Lookup.findStaticVarHandle(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/VarHandle;" -> { (args, site, _) =>
      varHandles.fieldHandle(args(1), args(2), isStatic = true)(using site)
    },
    "java/lang/invoke/MethodHandles.arrayElementVarHandle(Ljava/lang/Class;)Ljava/lang/invoke/VarHandle;" -> { (args, site, _) =>
      varHandles.arrayHandle(args.head)(using site)
    },
    "java/lang/invoke/MethodHandle.invokeWithArguments([Ljava/lang/Object;)Ljava/lang/Object;" -> { (args, site, fixed) =>
      invokeMethodHandle(args.head, arrayElements(args(1)))(using site, fixed)
    },

    // VM internals
    "jdk/internal/misc/CDS.isDumpingClassList0()Z" -> { (_, _, _) => bool(false) },
    "jdk/internal/misc/CDS.isDumpingArchive0()Z" -> { (_, _, _) => bool(false) },
    "jdk/internal/misc/CDS.isSharingEnabled0()Z" -> { (_, _, _) => bool(false) },
    "jdk/internal/misc/CDS.getRandomSeedForDumping()J" -> { (_, _, _) => Value.Int64(0) },
    "jdk/internal/misc/CDS.initializeFromArchive(Ljava/lang/Class;)V" -> { (_, _, _) => void },
    "jdk/internal/misc/VM.getSavedProperty(Ljava/lang/String;)Ljava/lang/String;" -> { (_, _, _) => nullValue },
    "jdk/internal/misc/VM.initialize()V" -> { (_, _, _) => void },
    "java/util/concurrent/atomic/AtomicLong.VMSupportsCS8()Z" -> { (_, _, _) => bool(true) },
    // intrinsic that compares array contents with vectorized instructions. returning the complement of the
    // length signals that no mismatch has been found and lets the caller compare all elements one by one
    "jdk/internal/util/ArraysSupport.vectorizedMismatch(Ljava/lang/Object;JLjava/lang/Object;JII)I" -> { (args, _, _) =>
      Value.Int32(~int(args(4)))
    },
    "jdk/internal/access/SharedSecrets.getJavaLangAccess()Ljdk/internal/access/JavaLangAccess;" -> { (_, site, _) =>
      sharedJavaLangAccess(using site)
    },
  )
