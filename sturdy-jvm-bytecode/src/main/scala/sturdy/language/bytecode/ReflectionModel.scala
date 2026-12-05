package sturdy.language.bytecode

import org.opalj.br.*
import sturdy.data.noJoin
import sturdy.language.bytecode.ConcreteInterpreter.{RefValue, Value}
import sturdy.language.bytecode.abstractions.{FieldIdent, Site, getIdent}
import sturdy.language.bytecode.algorithms.java6.selectVirtualMethod
import sturdy.language.bytecode.generic.ReflectionLookup
import sturdy.language.bytecode.generic.ReflectionLookup.*

// Model of the reflection API (java.lang.Class, java.lang.reflect) for the concrete interpreter.
//
// In the JDK, the reflection API is implemented by natives of the VM (Class.forName0, Class.getDeclaredMethods0, ...)
// and by method accessors that are generated at run time (with method handles since JDK 18). The model covers the
// most common operations: the lookup of classes by name, the lookup of methods, constructors and fields, reflective
// method invocation and instantiation, field access, setAccessible, and reflective array access.
//
// Method, Constructor and Field objects are allocated with the fields that the Java code of the JDK reads (clazz, name,
// returnType, parameterTypes, modifiers, ...), so that methods like getName, getParameterTypes, toString or equals
// are interpreted from the bytecode of the JDK. The member that an object reflects is recovered from these fields.
// Annotations, generic signatures and the module system are not modeled.
class ReflectionModel(natives: ConcreteJDKModels):
  import natives.*
  import natives.interp.{arrayOps, catchThrown, createArray, createObject, ensureInitialization, project, readStaticField, store, throwClass, throwClassWithMessage, throwValue, writeStaticField, given}

  private given sturdy.effect.failure.Failure = natives.interp.failure

  private type Fixed = natives.interp.Fixed

  private val ClassArray = ArrayType(ClassType.Class)
  private val Override = FieldIdent(AccessibleObjectClass, "override", BooleanType)

  private def ident(cls: ClassType, name: String, t: FieldType) = FieldIdent(cls, name, t)

  private def throwIAE(message: String)(using Site): Nothing = throwClassWithMessage(IllegalArgumentException, message)

  // the class of the method that executes the reflective operation
  private def callerClass(using site: Site): Option[ClassType] = site match
    case Site.Instruction(m, _) => Some(m.classFile.thisType)
    case _ => interp.callStack.lift(1).map(_.classFile.thisType)

  private def classTypes(array: Value): Seq[Option[Type]] =
    if isNull(array) then Seq() else arrayElements(array).map(c => if isNull(c) then None else Some(classType(c)))

  private def string(v: Value)(using Site): String =
    if isNull(v) then throwNPE else hostString(v)

  private def classArray(types: Seq[Type])(using Site): Value = newArray(ClassType.Class, types.map(interp.classObject))

  // -------------------------------------------------------------------------------------------------------------
  // reflection objects

  def methodObject(m: Method)(using site: Site): Value =
    val obj = createObject(MethodClass)
    writeField(obj, ident(MethodClass, "clazz", ClassType.Class), interp.classObject(m.classFile.thisType))
    writeField(obj, ident(MethodClass, "slot", IntegerType), Value.Int32(m.classFile.methods.indexOf(m)))
    writeField(obj, ident(MethodClass, "name", ClassType.String), interp.makeStringObj(m.name))
    writeField(obj, ident(MethodClass, "returnType", ClassType.Class), interp.classObject(m.returnType))
    writeField(obj, ident(MethodClass, "parameterTypes", ClassArray), classArray(m.parameterTypes))
    writeField(obj, ident(MethodClass, "exceptionTypes", ClassArray), classArray(exceptionTypes(m)))
    writeField(obj, ident(MethodClass, "modifiers", IntegerType), Value.Int32(methodModifiers(m)))
    obj

  def constructorObject(m: Method)(using site: Site): Value =
    val obj = createObject(ConstructorClass)
    writeField(obj, ident(ConstructorClass, "clazz", ClassType.Class), interp.classObject(m.classFile.thisType))
    writeField(obj, ident(ConstructorClass, "slot", IntegerType), Value.Int32(m.classFile.methods.indexOf(m)))
    writeField(obj, ident(ConstructorClass, "parameterTypes", ClassArray), classArray(m.parameterTypes))
    writeField(obj, ident(ConstructorClass, "exceptionTypes", ClassArray), classArray(exceptionTypes(m)))
    writeField(obj, ident(ConstructorClass, "modifiers", IntegerType), Value.Int32(methodModifiers(m)))
    obj

  def fieldObject(f: Field)(using site: Site): Value =
    val obj = createObject(FieldClass)
    writeField(obj, ident(FieldClass, "clazz", ClassType.Class), interp.classObject(f.classFile.thisType))
    writeField(obj, ident(FieldClass, "slot", IntegerType), Value.Int32(f.classFile.fields.indexOf(f)))
    writeField(obj, ident(FieldClass, "name", ClassType.String), interp.makeStringObj(f.name))
    writeField(obj, ident(FieldClass, "type", ClassType.Class), interp.classObject(f.fieldType))
    writeField(obj, ident(FieldClass, "modifiers", IntegerType), Value.Int32(fieldModifiers(f)))
    writeField(obj, ident(FieldClass, "trustedFinal", BooleanType), bool(f.isFinal && (f.isStatic || isRecord(f.classFile))))
    obj

  private def isRecord(cf: ClassFile): Boolean = cf.superclassType.contains(ClassType("java/lang/Record"))

  private def exceptionTypes(m: Method): Seq[Type] = m.exceptionTable.toSeq.flatMap(_.exceptions)

  // the method or constructor reflected by a Method or Constructor object
  def reflectedMethod(obj: Value): Method =
    val cls = typeOf(obj).asClassType
    val clazz = classType(readField(obj, ident(cls, "clazz", ClassType.Class))).asClassType
    val params = arrayElements(readField(obj, ident(cls, "parameterTypes", ClassArray))).map(c => classType(c).asFieldType)
    val (name, returnType) =
      if cls == ConstructorClass then ("<init>", VoidType)
      else (hostString(readField(obj, ident(cls, "name", ClassType.String))), classType(readField(obj, ident(cls, "returnType", ClassType.Class))))
    project.classFile(clazz).flatMap(_.findMethod(name, MethodDescriptor(scala.collection.immutable.ArraySeq.from(params), returnType))).getOrElse:
      throw IllegalStateException(s"reflected method ${methodToString(clazz, name, params)} not found")

  // the field reflected by a Field object
  def reflectedFieldOf(obj: Value): Field =
    val (cls, name) = reflectedField(obj)
    val ct = classType(cls).asClassType
    project.classFile(ct).flatMap(_.fields.find(_.name == name)).getOrElse:
      throw IllegalStateException(s"reflected field ${ct.toJava}.$name not found")

  private def isOverridden(obj: Value): Boolean = int(readField(obj, Override)) != 0

  // Reflection.verifyMemberAccess, unless setAccessible(true) was called
  private def checkAccess(obj: Value, member: Method | Field)(using Site): Unit =
    if !isOverridden(obj) && !callerClass.forall(c => mayAccess(c, member)) then
      throwClassWithMessage(IllegalAccessException, s"class ${callerClass.map(_.toJava).getOrElse("")} cannot access a member of ${memberClass(member).toJava}")

  private def memberClass(member: Method | Field): ClassType = member match
    case m: Method => m.classFile.thisType
    case f: Field => f.classFile.thisType

  // -------------------------------------------------------------------------------------------------------------
  // conversions

  // the widening conversion of a primitive value
  private def widen(v: Value, to: BaseType): Value = (v, to) match
    case (Value.Int32(i), LongType) => Value.Int64(i)
    case (Value.Int32(i), FloatType) => Value.Float32(i.toFloat)
    case (Value.Int32(i), DoubleType) => Value.Float64(i.toDouble)
    case (Value.Int64(l), FloatType) => Value.Float32(l.toFloat)
    case (Value.Int64(l), DoubleType) => Value.Float64(l.toDouble)
    case (Value.Float32(f), DoubleType) => Value.Float64(f.toDouble)
    case _ => v

  // the primitive type of a boxed value
  private def boxedType(v: Value): Option[BaseType] =
    if isNull(v) then None else typeOf(v) match
      case ct: ClassType => unwrappedTypes.get(ct)
      case _ => None

  // converts a reflective argument (a boxed value for primitive types) to the given type, None if this is not possible
  private def convertArg(t: Type, v: Value)(using Site): Option[Value] = t match
    case bt: BaseType => boxedType(v).filter(isWidening(_, bt)).map(src => widen(unbox(src, v), bt))
    case rt: ReferenceType => Option.when(isNull(v) || isSubtype(typeOf(v), rt))(v)
    case _ => None

  private def arguments(m: Method, argsArray: Value)(using Site): Seq[Value] =
    val args = if isNull(argsArray) then IndexedSeq() else arrayElements(argsArray)
    if args.size != m.parameterTypes.size then
      throwIAE(s"wrong number of arguments: ${args.size} expected: ${m.parameterTypes.size}")
    args.zip(m.parameterTypes).map((v, t) => convertArg(t, v).getOrElse(throwIAE("argument type mismatch")))

  // -------------------------------------------------------------------------------------------------------------
  // invocation

  private def invocationTargetException(target: Value)(using site: Site, fixed: Fixed): Value =
    val exc = createObject(InvocationTargetException)
    interp.invoke(findMethod(InvocationTargetException, "<init>", "(Ljava/lang/Throwable;)V"), Seq(exc, target))
    exc

  // invokes the method, exceptions of the method are wrapped in an InvocationTargetException
  private def invokeWrapped(m: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Value =
    catchThrown(interp.invoke(m, args))(exc => throwValue(invocationTargetException(exc)))

  private def invokeMethod(methodObj: Value, receiver: Value, argsArray: Value)(using site: Site, fixed: Fixed): Value =
    val m = reflectedMethod(methodObj)
    checkAccess(methodObj, m)
    val declaring = m.classFile.thisType
    if m.isStatic then
      val args = arguments(m, argsArray)
      ensureInitialization(m)(declaring)
      box(m.returnType, invokeWrapped(m, args))
    else
      if isNull(receiver) then throwNPE
      if !isSubtype(typeOf(receiver), declaring) then throwIAE("object is not an instance of declaring class")
      val args = arguments(m, argsArray)
      val receiverClass = classFileOf(typeOf(receiver).mostPreciseClassType).getOrElse(classFileOf(ClassType.Object).get)
      val target = if m.isPrivate then m else selectVirtualMethod(m, receiverClass)(using throwClass(site))
      box(m.returnType, invokeWrapped(target, receiver +: args))

  private def instantiate(ctor: Method, args: Seq[Value])(using site: Site, fixed: Fixed)(wrap: (Method, Seq[Value]) => Value): Value =
    val cf = ctor.classFile
    if cf.isAbstract || cf.isInterfaceDeclaration then throwClass(site)(InstantiationException)
    ensureInitialization(ctor)(cf.thisType)
    val obj = createObject(cf.thisType)
    wrap(ctor, obj +: args)
    obj

  private def newInstance(ctorObj: Value, argsArray: Value)(using site: Site, fixed: Fixed): Value =
    val ctor = reflectedMethod(ctorObj)
    checkAccess(ctorObj, ctor)
    if ctor.classFile.isEnumDeclaration then throwIAE("Cannot reflectively create enum objects")
    if ctor.classFile.isAbstract || ctor.classFile.isInterfaceDeclaration then throwClass(site)(InstantiationException)
    val args = arguments(ctor, argsArray)
    instantiate(ctor, args)(invokeWrapped)

  // Class.newInstance: the exceptions of the constructor are not wrapped
  private def classNewInstance(cls: Value)(using site: Site, fixed: Fixed): Value =
    val ctor = classType(cls) match
      case ct: ClassType => classFileOf(ct).flatMap(cf => declaredConstructors(cf).find(_.parameterTypes.isEmpty))
      case _ => None
    ctor match
      case None => throwClassWithMessage(InstantiationException, javaName(classType(cls)))
      case Some(c) =>
        if !callerClass.forall(caller => mayAccess(caller, c)) then throwClass(site)(IllegalAccessException)
        instantiate(c, Seq())((m, args) => interp.invoke(m, args))

  // -------------------------------------------------------------------------------------------------------------
  // lookup

  private def forName(nameV: Value, initialize: Boolean)(using site: Site, fixed: Fixed): Value =
    val name = string(nameV)
    typeForName(name) match
      case None => throwClassWithMessage(ClassNotFoundException, name)
      case Some(t) =>
        t match
          case ct: ClassType if initialize => ensureInitialization(findMethod(ClassType.Class, "forName", "(Ljava/lang/String;)Ljava/lang/Class;"))(ct)
          case _ => ()
        interp.classObject(t)

  private def classFile(cls: Value): Option[ClassFile] = classType(cls) match
    case ct: ClassType => classFileOf(ct)
    case _ => None

  private def lookupMethod(cls: Value, nameV: Value, paramsV: Value, candidates: Seq[Method])(using Site): Value =
    val name = string(nameV)
    val params = classTypes(paramsV)
    val found = if params.exists(_.isEmpty) then None else selectMethod(candidates, name, params.flatten)
    found match
      case Some(m) if name == "<init>" => constructorObject(m)
      case Some(m) => methodObject(m)
      case None =>
        throwClassWithMessage(NoSuchMethodException, s"${javaName(classType(cls))}.$name(${params.map(_.map(javaName).getOrElse("null")).mkString(",")})")

  private def lookupField(cls: Value, nameV: Value, publicOnly: Boolean)(using Site): Value =
    val name = string(nameV)
    val field =
      if publicOnly then findPublicField(classType(cls), name)
      else classFile(cls).flatMap(_.fields.find(_.name == name))
    field.map(fieldObject).getOrElse(throwClassWithMessage(NoSuchFieldException, name))

  // -------------------------------------------------------------------------------------------------------------
  // fields

  private def fieldValue(fieldObj: Value, obj: Value, mth: Method)(using site: Site, fixed: Fixed): (Field, Value) =
    val f = reflectedFieldOf(fieldObj)
    checkAccess(fieldObj, f)
    if f.isStatic then (f, readStaticField(mth, f))
    else
      if isNull(obj) then throwNPE
      if !isSubtype(typeOf(obj), f.classFile.thisType) then throwIAE(s"Can not get field ${f.toJava} on ${javaName(typeOf(obj))}")
      (f, readField(obj, f.getIdent))

  private def getField(fieldObj: Value, obj: Value, as: Option[BaseType], mth: Method)(using site: Site, fixed: Fixed): Value =
    val (f, v) = fieldValue(fieldObj, obj, mth)
    as match
      case None => box(f.fieldType, v)
      case Some(t) => f.fieldType match
        case bt: BaseType if isWidening(bt, t) => widen(v, t)
        case _ => throwIAE(s"Attempt to get ${javaName(f.fieldType)} field as ${t.toJava}")

  // value is a boxed value for set(Object, Object), and a primitive value of type `as` for the primitive setters
  private def setField(fieldObj: Value, obj: Value, value: Value, as: Option[BaseType], mth: Method)(using site: Site, fixed: Fixed): Value =
    val f = reflectedFieldOf(fieldObj)
    checkAccess(fieldObj, f)
    if !f.isStatic then
      if isNull(obj) then throwNPE
      if !isSubtype(typeOf(obj), f.classFile.thisType) then throwIAE(s"Can not set field ${f.toJava} on ${javaName(typeOf(obj))}")
    if f.isFinal && (f.isStatic || !isOverridden(fieldObj) || int(readField(fieldObj, ident(FieldClass, "trustedFinal", BooleanType))) != 0) then
      throwClassWithMessage(IllegalAccessException, s"Can not set final field ${f.toJava}")
    val converted = as match
      case None => convertArg(f.fieldType, value)
      case Some(t) => f.fieldType match
        case bt: BaseType if isWidening(t, bt) => Some(widen(value, bt))
        case _ => None
    val v = converted.getOrElse(throwIAE(s"Can not set ${javaName(f.fieldType)} field ${f.toJava}"))
    if f.isStatic then writeStaticField(mth, f, v) else writeField(obj, f.getIdent, v)
    void

  // -------------------------------------------------------------------------------------------------------------
  // arrays

  private def arrayElement(array: Value, index: Value)(using site: Site): (ArrayType, sturdy.language.bytecode.ConcreteInterpreter.Addr) = ref(array) match
    case RefValue.Null => throwNPE
    case RefValue.Array(_, addrs, at, size) =>
      val i = int(index)
      if i < 0 || i >= size then throwClassWithMessage(ClassType.ArrayIndexOutOfBoundsException, s"Index $i out of bounds for length $size")
      (at, addrs(i))
    case _ => throwIAE("Argument is not an array")

  private def arrayGet(array: Value, index: Value, as: Option[BaseType])(using site: Site, fixed: Fixed): Value =
    val (at, addr) = arrayElement(array, index)
    val v = store.read(addr).get
    (as, at.componentType) match
      case (None, ct) => box(ct, v)
      case (Some(t), ct: BaseType) if isWidening(ct, t) => widen(v, t)
      case _ => throwIAE("argument type mismatch")

  private def arraySet(array: Value, index: Value, value: Value, as: Option[BaseType])(using site: Site): Value =
    val (at, addr) = arrayElement(array, index)
    val converted = (as, at.componentType) match
      case (None, ct) => convertArg(ct, value)
      case (Some(t), ct: BaseType) => Option.when(isWidening(t, ct))(widen(value, ct))
      case _ => None
    store.write(addr, converted.getOrElse(throwIAE("argument type mismatch")))
    void

  private def multiNewArray(componentType: Value, dims: Value)(using site: Site): Value =
    if isNull(componentType) || isNull(dims) then throwNPE
    val sizes = arrayElements(dims).map(int)
    if sizes.isEmpty then throwIAE("Empty dimensions array")
    if sizes.exists(_ < 0) then throwClass(site)(ClassType.NegativeArraySizeException)
    val component = classType(componentType) match
      case VoidType => throwIAE("Illegal component type")
      case ft: FieldType => ft
      case t => throw IllegalStateException(s"unexpected component type $t")
    def create(sizes: Seq[Int], depth: Int): Value =
      val elementType = (1 until depth).foldLeft(component)((t, _) => ArrayType(t))
      if depth == 1 then createArray(Value.Int32(sizes.head), elementType)
      else newArray(elementType, Seq.fill(sizes.head)(create(sizes.tail, depth - 1)))
    create(sizes, sizes.size)

  // -------------------------------------------------------------------------------------------------------------
  // dispatch

  def invoke(mth: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val cls = mth.classFile.thisType
    val desc = mth.descriptor.toJVMDescriptor
    def arg(i: Int) = args(i)
    val result: Value = (cls, mth.name, desc) match
      // java.lang.Class
      case (ClassType.Class, "forName0", "(Ljava/lang/String;ZLjava/lang/ClassLoader;Ljava/lang/Class;)Ljava/lang/Class;") =>
        forName(arg(0), int(arg(1)) != 0)
      case (ClassType.Class, "getDeclaredMethods", "()[Ljava/lang/reflect/Method;") =>
        newArray(MethodClass, classFile(arg(0)).toSeq.flatMap(declaredMethods).map(methodObject))
      case (ClassType.Class, "getMethods", "()[Ljava/lang/reflect/Method;") =>
        newArray(MethodClass, publicMethods(classType(arg(0))).map(methodObject))
      case (ClassType.Class, "getDeclaredConstructors", "()[Ljava/lang/reflect/Constructor;") =>
        newArray(ConstructorClass, classFile(arg(0)).toSeq.flatMap(declaredConstructors).map(constructorObject))
      case (ClassType.Class, "getConstructors", "()[Ljava/lang/reflect/Constructor;") =>
        newArray(ConstructorClass, classFile(arg(0)).toSeq.flatMap(publicConstructors).map(constructorObject))
      case (ClassType.Class, "getDeclaredFields", "()[Ljava/lang/reflect/Field;") =>
        newArray(FieldClass, classFile(arg(0)).toSeq.flatMap(declaredFields).map(fieldObject))
      case (ClassType.Class, "getFields", "()[Ljava/lang/reflect/Field;") =>
        newArray(FieldClass, ReflectionLookup.publicFields(classType(arg(0))).map(fieldObject))
      case (ClassType.Class, "getDeclaredMethod", "(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;") =>
        lookupMethod(arg(0), arg(1), arg(2), classFile(arg(0)).toSeq.flatMap(declaredMethods))
      case (ClassType.Class, "getMethod", "(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;") =>
        lookupMethod(arg(0), arg(1), arg(2), publicMethods(classType(arg(0))))
      case (ClassType.Class, "getDeclaredConstructor", "([Ljava/lang/Class;)Ljava/lang/reflect/Constructor;") =>
        lookupMethod(arg(0), interp.makeStringObj("<init>"), arg(1), classFile(arg(0)).toSeq.flatMap(declaredConstructors))
      case (ClassType.Class, "getConstructor", "([Ljava/lang/Class;)Ljava/lang/reflect/Constructor;") =>
        lookupMethod(arg(0), interp.makeStringObj("<init>"), arg(1), classFile(arg(0)).toSeq.flatMap(publicConstructors))
      case (ClassType.Class, "getDeclaredField", "(Ljava/lang/String;)Ljava/lang/reflect/Field;") =>
        lookupField(arg(0), arg(1), publicOnly = false)
      case (ClassType.Class, "getField", "(Ljava/lang/String;)Ljava/lang/reflect/Field;") =>
        lookupField(arg(0), arg(1), publicOnly = true)
      case (ClassType.Class, "getInterfaces", "()[Ljava/lang/Class;") =>
        classType(arg(0)) match
          case _: ArrayType => classArray(Seq(ClassType.Cloneable, ClassType.Serializable))
          case _ => classArray(classFile(arg(0)).toSeq.flatMap(_.interfaceTypes))
      case (ClassType.Class, "getDeclaredClasses", "()[Ljava/lang/Class;") =>
        classArray(classFile(arg(0)).toSeq.flatMap(declaredClasses))
      case (ClassType.Class, "getDeclaringClass0", "()Ljava/lang/Class;") =>
        classFile(arg(0)).flatMap(declaringClass).map(interp.classObject).getOrElse(nullValue)
      case (ClassType.Class, "getEnclosingMethod0", "()[Ljava/lang/Object;") =>
        classFile(arg(0)).flatMap(_.enclosingMethod) match
          case None => nullValue
          case Some(em) => newArray(ClassType.Object, Seq(interp.classObject(em.clazz),
            em.name.map(interp.makeStringObj).getOrElse(nullValue), em.descriptor.map(d => interp.makeStringObj(d.toJVMDescriptor)).getOrElse(nullValue)))
      case (ClassType.Class, "newInstance", "()Ljava/lang/Object;") =>
        classNewInstance(arg(0))

      // java.lang.reflect
      case (MethodClass, "invoke", "(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;") =>
        invokeMethod(arg(0), arg(1), arg(2))
      case (ConstructorClass, "newInstance", "([Ljava/lang/Object;)Ljava/lang/Object;") =>
        newInstance(arg(0), arg(1))
      case (AccessibleObjectClass | MethodClass | ConstructorClass | FieldClass, "setAccessible", "(Z)V") =>
        writeField(arg(0), Override, arg(1))
        void
      case (AccessibleObjectClass, "trySetAccessible", "()Z") =>
        writeField(arg(0), Override, bool(true))
        bool(true)
      case (AccessibleObjectClass, "setAccessible", "([Ljava/lang/reflect/AccessibleObject;Z)V") =>
        if isNull(arg(0)) then throwNPE
        arrayElements(arg(0)).foreach(o => if isNull(o) then throwNPE else writeField(o, Override, arg(1)))
        void
      case (FieldClass, "get", "(Ljava/lang/Object;)Ljava/lang/Object;") =>
        getField(arg(0), arg(1), None, mth)
      case (FieldClass, "set", "(Ljava/lang/Object;Ljava/lang/Object;)V") =>
        setField(arg(0), arg(1), arg(2), None, mth)
      case (FieldClass, name, _) if name.startsWith("get") && accessorType(name.drop(3)).isDefined && args.size == 2 =>
        getField(arg(0), arg(1), accessorType(name.drop(3)), mth)
      case (FieldClass, name, _) if name.startsWith("set") && accessorType(name.drop(3)).isDefined && args.size == 3 =>
        setField(arg(0), arg(1), arg(2), accessorType(name.drop(3)), mth)

      // java.lang.reflect.Array (static natives)
      case (ArrayClass, "get", "(Ljava/lang/Object;I)Ljava/lang/Object;") =>
        arrayGet(arg(0), arg(1), None)
      case (ArrayClass, "set", "(Ljava/lang/Object;ILjava/lang/Object;)V") =>
        arraySet(arg(0), arg(1), arg(2), None)
      case (ArrayClass, name, _) if name.startsWith("get") && accessorType(name.drop(3)).isDefined && args.size == 2 =>
        arrayGet(arg(0), arg(1), accessorType(name.drop(3)))
      case (ArrayClass, name, _) if name.startsWith("set") && accessorType(name.drop(3)).isDefined && args.size == 3 =>
        arraySet(arg(0), arg(1), arg(2), accessorType(name.drop(3)))
      case (ArrayClass, "multiNewArray", "(Ljava/lang/Class;[I)Ljava/lang/Object;") =>
        multiNewArray(arg(0), arg(1))
      case _ => return None
    Some(result)
