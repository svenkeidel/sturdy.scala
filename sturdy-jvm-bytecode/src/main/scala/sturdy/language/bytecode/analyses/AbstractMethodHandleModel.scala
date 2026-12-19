package sturdy.language.bytecode.analyses

import org.opalj.br.*
import org.opalj.br.analyses.Project
import sturdy.data.MayJoin.WithJoin
import sturdy.effect.failure.Failure
import sturdy.language.bytecode.abstractions.{Addr, AddrSet, FieldIdent, HandleKind, HandleMode, InvokeType, Site, StaticMethodDeclaration, ViewKind, getIdent}
import sturdy.language.bytecode.algorithms.java6.selectVirtualMethod
import sturdy.language.bytecode.generic.{MethodHandleModels, MethodModels}
import sturdy.language.bytecode.generic.ReflectionLookup.{isWidening, javaName}
import sturdy.values.references.PowersetAddr

import java.net.URL
import scala.collection.immutable.ArraySeq
import scala.collection.mutable

// Models of method handles (java.lang.invoke) for the constant analysis: the abstract instance of the interface
// generic.MethodHandleModels, whose operations the concrete interpreter implements in ConcreteMethodHandleModel, and
// models of the methods of MethodType, MethodHandles.lookup/publicLookup and CallSite.getTarget, which the concrete
// interpreter executes (their bytecode). The analysis does not analyze the JDK, so without these models a method
// handle would be an unknown object, and its invocation would not call the methods of the program that it refers to.
//
// Abstractions:
// - every method type has a single abstract MethodType object, allocated at Site.MethodTypeObject(descriptor). The
//   factories (MethodType.methodType) yield one object for each combination of the types that their class objects
//   may represent (up to maxTypes combinations), and an unknown object otherwise.
// - a lookup is an abstract object at Site.LookupObject(lookup class, modes): MethodHandles.lookup() has the class of
//   the calling method and full privileges, publicLookup() is unconditional, privateLookupIn has full privileges in
//   the target class. The access checks of the find methods are decided for these lookups, other lookups (unknown
//   objects, e.g., from Lookup.in) may throw an IllegalAccessException.
// - a method handle is an abstract object at Site.MethodHandleObject(kind, type, varargs, allocation). The handles of
//   class members (Lookup.find*, unreflect*) are shared by all lookups of the member (allocation Site.External), the
//   other handles are allocated at the call site of the combinator; the handles that they adapt and the values that
//   they bind are stored at synthetic fields of the handle (weakly updated).
// - LambdaMetafactory returns a ConstantCallSite whose target is a factory handle (HandleKind.LambdaFactory). Its
//   invocation creates an instance of the functional interface, a view at Site.LibraryView(ViewKind.Lambda(name,
//   descriptor), call site) of the class of the interface, whose fields are the implementation handle and the captured
//   values. The call of the interface method on the instance calls the implementation.
//
// The invocation of a handle (invokeExact, invoke, invokeWithArguments) calls the methods, constructors and fields that
// the handle refers to, with the checks of the JVM: invokeExact requires the type of the call site to be the type of
// the handle (WrongMethodTypeException), invoke converts the arguments and the result as asType does (boxing,
// unboxing, widening, casts that may throw ClassCastException or NullPointerException), and collects the trailing
// arguments of varargs collectors into arrays. The exceptions of the invoked methods propagate.
//
// The invocation of an unknown handle (an unknown object, e.g., a handle returned by an unmodeled library method)
// calls every method and constructor of the program and accesses every field of the program whose type is compatible
// with the call site (for invokeExact: the same kinds of values, for invoke and invokeWithArguments: the same number of
// arguments, or more for methods with variable arity), and may return any value or throw any exception. Limitation:
// handles that refer to methods of the program through library code (e.g., a handle that the library creates with
// a lookup of the program) are only covered by this approximation if they are unknown objects.
class AbstractMethodHandleModel(interp: AbstractInterpreter.Instance, models: AbstractJDKModels, reflection: AbstractReflectionModel)
  extends MethodHandleModels[AbstractInterpreter.Value](interp.project):
  import AbstractInterpreter.*
  import MethodModels.{Cls, Obj, Str}
  import interp.{arrayOps, catchThrown, createObject, ensureInitialization, objectOps, project, store, throwValue}

  private type Fixed = interp.Fixed

  private given WithJoin[Value] = interp.jvV
  private given WithJoin[Unit] = interp.joinUnit
  private given Failure = interp.failure
  private given Project[URL] = interp.project

  private val MethodHandleClass = ClassType("java/lang/invoke/MethodHandle")
  private val MethodTypeClass = ClassType("java/lang/invoke/MethodType")
  private val LookupClass = ClassType("java/lang/invoke/MethodHandles$Lookup")
  private val CallSiteClass = ClassType("java/lang/invoke/CallSite")
  private val ConstantCallSiteClass = ClassType("java/lang/invoke/ConstantCallSite")
  private val WrongMethodType = ClassType("java/lang/invoke/WrongMethodTypeException")
  private val IllegalAccess = ClassType("java/lang/IllegalAccessException")
  private val NoSuchMethod = ClassType("java/lang/NoSuchMethodException")
  private val NoSuchField = ClassType("java/lang/NoSuchFieldException")
  private val IllegalArgument = ClassType("java/lang/IllegalArgumentException")
  private val Instantiation = ClassType("java/lang/InstantiationException")
  private val LambdaConversion = ClassType("java/lang/invoke/LambdaConversionException")
  private val CCE = ClassType("java/lang/ClassCastException")

  // the access modes of MethodHandles.Lookup
  private val PUBLIC = 1
  private val PRIVATE = 2
  private val PROTECTED = 4
  private val PACKAGE = 8
  private val MODULE = 16
  private val UNCONDITIONAL = 32
  private val ORIGINAL = 64
  val FullPower: Int = PUBLIC | PRIVATE | PROTECTED | PACKAGE | MODULE | ORIGINAL

  // the maximal number of method types that a factory of MethodType yields
  private val maxTypes = 16

  // -------------------------------------------------------------------------------------------------------------
  // values

  private def throwClass(c: ClassType)(using site: Site): Nothing = interp.throwClass(site)(c)
  private def npe(using Site): Nothing = throwClass(ClassType.NullPointerException)
  private def wmte(using Site): Nothing = throwClass(WrongMethodType)

  private def ref(v: Value): RefValue = v.asRef
  private def int(i: Int): Value = Value.Int32(int32(i))
  private val nullValue: Value = Value.ReferenceValue(nullRef)
  private def unknownObject: Value = Value.ReferenceValue(topRef.copy(maybeNull = false))

  // joins values of the same kind (values of different kinds join to the top value)
  private def joinKinds(vs: Seq[Value]): Option[Value] =
    vs.reduceOption((a, b) => if categoryOf(a) == categoryOf(b) then alternatives(Seq(() => a, () => b)) else Value.TopValue)

  private def join(vs: Seq[Value]): Option[Value] = joinKinds(vs)

  private def alternatives(alts: Seq[() => Value]): Value =
    if alts.size == 1 then alts.head() else joinAll(alts)

  private def mayThrow(v: => Value, exceptions: ClassType*)(using Site): Value =
    alternatives((() => v) +: exceptions.map(c => () => throwClass(c)))

  // the result of an operation that the analysis does not know: any value of the type, or any exception
  private def unknownResult(t: Type)(using Site): Value =
    alternatives(Seq(() => topOf(t), () => throwValue(unknownObject)))

  private def onRef(v: Value)(obj: AbstractObject => Value)(unknown: => Value)(isNull: => Value): Value =
    val r = ref(v)
    val alts = r.objects.toSeq.map(o => () => obj(o)) ++ Option.when(r.unknown || r.arrays.nonEmpty)(() => unknown) ++
      Option.when(r.mayBeNull)(() => isNull)
    if alts.isEmpty then unknown else alternatives(alts)

  // the variants of onRef, onClass, onString and onMethodType with the alternatives for unknown values first (for
  // blocks)
  // the result of an operation whose result type is abstracted by a unit domain (booleans and numbers, see
  // abstractions.Numbers): the objects are not inspected, the outcomes are those of onRef without a fork per object.
  // The objects for which `isKnown` holds yield the unit value of the result type, other objects, arrays and unknown
  // objects yield unknownResult, and null a NullPointerException.
  private def unitResult(v: Value, resultType: Type)(isKnown: AbstractObject => Boolean)(using Site): Value =
    val r = ref(v)
    val alts = Option.when(r.objects.exists(isKnown))(() => topOf(resultType)) ++
      Option.when(r.unknown || r.arrays.nonEmpty || r.objects.exists(!isKnown(_)))(() => unknownResult(resultType)) ++
      Option.when(r.mayBeNull)(() => npe)
    if alts.isEmpty then unknownResult(resultType) else alternatives(alts.toSeq)

  private def onRefOr(v: Value, unknown: => Value, isNull: => Value)(obj: AbstractObject => Value): Value = onRef(v)(obj)(unknown)(isNull)
  private def onClassOr(v: Value, unknown: => Value)(f: Type => Value)(using Site): Value = onClass(v)(f)(unknown)
  private def onStringOr(v: Value, unknown: => Value)(f: String => Value)(using Site): Value = onString(v)(f)(unknown)
  private def onMethodTypeOr(v: Value, unknown: => Value)(f: MethodDescriptor => Value)(using Site): Value = onMethodType(v)(f)(unknown)

  private def nonNull(v: Value)(f: Value => Value)(using Site): Value =
    val r = ref(v)
    if r.isDefinitelyNull then npe
    else if r.mayBeNull then alternatives(Seq(() => f(Value.ReferenceValue(r.copy(maybeNull = false))), () => npe))
    else f(v)

  private def isSubtype(sub: Type, sup: Type): Boolean = (sub, sup) match
    case (s: ReferenceType, t: ReferenceType) => project.classHierarchy.isSubtypeOf(s, t)
    case _ => sub == sup

  private def typeOf(o: AbstractObject): ReferenceType = o.cls.thisType

  private def classFile(t: Type): Option[ClassFile] = t match
    case ct: ClassType => project.classFile(ct)
    case _ => None

  private def isLibrary(t: ReferenceType): Boolean = t match
    case ct: ClassType => project.isLibraryType(ct)
    case _ => true

  private def callerClass(using site: Site): ClassType = site match
    case Site.Instruction(m, _) => m.classFile.thisType
    case _ => ClassType.Object

  private def callerMethod(using site: Site): Method = site match
    case Site.Instruction(m, _) => m
    case _ => project.classFile(MethodHandleClass).get.methods.find(_.name == "invokeWithArguments").get

  // the alternatives for the types that a class object may represent (None: any type)
  private def classTypes(v: Value): Option[Seq[Type]] =
    val r = ref(v)
    if r.unknown || r.arrays.nonEmpty then None
    else
      val types = r.objects.toSeq.map(classObjectType)
      if types.exists(_.isEmpty) then None else Some(types.flatten.distinct)

  // the alternatives of the types of class objects; null throws a NullPointerException, unknown class objects yield
  // unknown
  private def onClass(v: Value)(f: Type => Value)(unknown: => Value)(using Site): Value =
    val r = ref(v)
    classTypes(Value.ReferenceValue(r.copy(maybeNull = false))) match
      case None => alternatives(Seq(() => unknown) ++ Option.when(r.mayBeNull)(() => npe))
      case Some(ts) =>
        val alts = ts.map(t => () => f(t)) ++ Option.when(r.mayBeNull)(() => npe)
        if alts.isEmpty then npe else alternatives(alts)

  private def strings(v: Value): Option[Seq[String]] =
    val r = ref(v)
    if r.unknown || r.arrays.nonEmpty || r.objects.isEmpty then None
    else
      val ss = r.objects.toSeq.map(exactString)
      if ss.exists(_.isEmpty) then None else Some(ss.flatten.distinct)

  private def onString(v: Value)(f: String => Value)(unknown: => Value)(using Site): Value =
    val r = ref(v)
    strings(Value.ReferenceValue(r.copy(maybeNull = false))) match
      case None => alternatives(Seq(() => unknown) ++ Option.when(r.mayBeNull)(() => npe))
      case Some(ss) => alternatives(ss.map(s => () => f(s)) ++ Option.when(r.mayBeNull)(() => npe))

  private def ints(v: Value): Option[Int] = v match
    case Value.Int32(IntConst(i)) => Some(i)
    case _ => None

  // an int argument (e.g., a position of a parameter): the constant, otherwise every value of the range (bounded by a
  // known type) and the failure for the values outside it. The numbers are unit values (abstractions.Numbers), such
  // that the positions of the combinators are enumerated rather than known.
  private def eachInt(v: Value, range: => Range, failure: => Value)(f: Int => Value): Value = ints(v) match
    case Some(i) => f(i)
    case None => alternatives(range.map(i => () => f(i)) :+ (() => failure))

  // synthetic fields of the objects of the model
  private def sites(o: AbstractObject): Set[Site] = o.oid.addrs.collect { case Addr.Object(s) => s }
  private def fieldAddr(o: AbstractObject, name: String): AddrSet =
    PowersetAddr(sites(o).map(s => Addr.Field(s, FieldIdent(ClassType.Object, name, ClassType.Object))))
  private def readSynthetic(o: AbstractObject, name: String, default: => Value): Value =
    store.read(fieldAddr(o, name)) match
      case sturdy.data.JOptionA.Some(x) => x
      case sturdy.data.JOptionA.NoneSome(x) => x
      case sturdy.data.JOptionA.None() => default
  private def writeSynthetic(o: AbstractObject, name: String, v: Value): Unit = store.write(fieldAddr(o, name), v)
  private def writeSynthetic(v: Value, name: String, x: Value): Unit = ref(v).objects.foreach(writeSynthetic(_, name, x))

  // -------------------------------------------------------------------------------------------------------------
  // method types

  private def descriptor(params: Seq[Type], ret: Type): MethodDescriptor =
    MethodDescriptor(ArraySeq.from(params.map(_.asFieldType)), ret)

  private def methodTypeObject(d: MethodDescriptor)(using Site): Value =
    createObject(MethodTypeClass)(using Site.MethodTypeObject(d))

  private def methodTypeOf(o: AbstractObject): Option[MethodDescriptor] = objectSite(o) match
    case Some(Site.MethodTypeObject(d)) => Some(d)
    case _ => None

  // the alternatives of the descriptors of a MethodType value (unknown: the unknown alternative)
  private def onMethodType(v: Value)(f: MethodDescriptor => Value)(unknown: => Value)(using Site): Value =
    onRef(v)(o => methodTypeOf(o).map(f).getOrElse(unknown))(unknown)(npe)

  private def methodTypes(v: Value): Option[Seq[MethodDescriptor]] =
    val r = ref(v)
    if r.unknown || r.arrays.nonEmpty || r.mayBeNull then None
    else
      val ds = r.objects.toSeq.map(methodTypeOf)
      if ds.exists(_.isEmpty) || ds.isEmpty then None else Some(ds.flatten.distinct)

  // the method types of the combinations of the return types and the parameter types (alternatives of class objects)
  private def makeMethodTypes(ret: Value, params: Seq[Value])(using Site): Value =
    val all = ret +: params
    val nulls = all.exists(v => ref(v).mayBeNull)
    val known = all.map(v => classTypes(Value.ReferenceValue(ref(v).copy(maybeNull = false))))
    if all.exists(v => ref(v).isDefinitelyNull) then npe
    else
      val combinations = known.foldLeft[Option[Seq[Seq[Type]]]](Some(Seq(Seq()))):
        case (Some(acc), Some(ts)) if acc.size * ts.size <= maxTypes => Some(for a <- acc; t <- ts yield a :+ t)
        case _ => None
      val valid = combinations.map(_.filter(c => c.tail.forall(t => t != VoidType)))
      val results: Seq[() => Value] = valid match
        case Some(cs) => cs.map(c => () => methodTypeObject(descriptor(c.tail, c.head))) ++
          Option.when(cs.size != combinations.get.size)(() => throwClass(IllegalArgument))
        case None => Seq(() => unknownObject, () => throwClass(IllegalArgument))
      alternatives(results ++ Option.when(nulls)(() => npe))

  // the elements of an array of class objects (whose length is known), None if unknown
  private def classArray(v: Value)(using Site): Option[Seq[Value]] =
    val r = ref(v)
    if r.unknown || r.objects.nonEmpty || r.arrays.size != 1 then None
    else
      val a = r.arrays.head
      a.knownLength.map: n =>
        val element = store.read(a.elements).getOrElse(Value.ReferenceValue(topRef))
        Seq.fill(n)(element)

  private def methodTypeWith(ret: Value, fixed: Seq[Value], array: Option[Value])(using Site): Value =
    array match
      case None => makeMethodTypes(ret, fixed)
      case Some(arr) =>
        if ref(arr).isDefinitelyNull then npe
        else classArray(arr) match
          case Some(elements) => alternatives(Seq(() => makeMethodTypes(ret, fixed ++ elements)) ++ Option.when(ref(arr).mayBeNull)(() => npe))
          case None => alternatives(Seq(() => unknownObject, () => npe, () => throwClass(IllegalArgument)))

  private def mtOp(f: MethodDescriptor => Value, resultType: Type)(mt: Value)(using Site): Option[Value] =
    Some(onMethodType(mt)(f)(unknownResult(resultType)))

  private def indexed(i: Value, size: Int)(f: Int => Value)(using Site): Value = ints(i) match
    case Some(k) if 0 <= k && k < size => f(k)
    case Some(_) => throwClass(ClassType("java/lang/IndexOutOfBoundsException"))
    case None => alternatives((0 until size).map(k => () => f(k)) :+ (() => throwClass(ClassType("java/lang/IndexOutOfBoundsException"))))

  private def wrap(t: Type): Type = t match
    case bt: BaseType => wrappers(bt)
    case VoidType => ClassType.Void
    case _ => t
  private def unwrap(t: Type): Type = t match
    case ct: ClassType if unwrapped.contains(ct) => unwrapped(ct)
    case ClassType.Void => VoidType
    case _ => t
  private def erase(t: Type): Type = t match
    case _: ReferenceType => ClassType.Object
    case _ => t

  private val wrappers: Map[BaseType, ClassType] = Map(
    BooleanType -> ClassType.Boolean, ByteType -> ClassType.Byte, CharType -> ClassType.Character, ShortType -> ClassType.Short,
    IntegerType -> ClassType.Integer, LongType -> ClassType.Long, FloatType -> ClassType.Float, DoubleType -> ClassType.Double)
  private val unwrapped: Map[ClassType, BaseType] = wrappers.map(_.swap)

  private def mapTypes(mt: Value, f: Type => Type)(using Site): Option[Value] =
    mtOp(d => methodTypeObject(descriptor(d.parameterTypes.map(f), f(d.returnType))), MethodTypeClass)(mt)

  // the operations of MethodType, MethodHandles.lookup/publicLookup, Lookup and CallSite (whose bytecode the concrete
  // interpreter executes)
  private val MT = "java/lang/invoke/MethodType"
  private val MTD = s"L$MT;"
  private val LookupD = "Ljava/lang/invoke/MethodHandles$Lookup;"
  private val MHD = "Ljava/lang/invoke/MethodHandle;"

  private lazy val analysisOps: Map[String, Op] = Map(
    op(s"$MT.methodType($Cls)$MTD")(a => Some(methodTypeWith(a(0), Seq(), None))),
    op(s"$MT.methodType($Cls$Cls)$MTD")(a => Some(methodTypeWith(a(0), Seq(a(1)), None))),
    op(s"$MT.methodType($Cls[$Cls)$MTD")(a => Some(methodTypeWith(a(0), Seq(), Some(a(1))))),
    op(s"$MT.methodType($Cls$Cls[$Cls)$MTD")(a => Some(methodTypeWith(a(0), Seq(a(1)), Some(a(2))))),
    op(s"$MT.methodType($Cls$MTD)$MTD")(a => Some(nonNull(a(0))(_ =>
      onMethodType(a(1))(d => onClass(a(0))(t => methodTypeObject(descriptor(d.parameterTypes, t)))(unknownObject))(unknownObject)))),
    op(s"$MT.genericMethodType(I)$MTD")(a => Some(ints(a(0)) match
      case Some(n) if 0 <= n && n <= 255 => methodTypeObject(descriptor(Seq.fill(n)(ClassType.Object), ClassType.Object))
      case Some(_) => throwClass(IllegalArgument)
      case None => mayThrow(unknownObject, IllegalArgument))),
    // numbers and booleans are abstracted by unit domains (see abstractions.Numbers): the method type is not inspected
    op(s"$MT.parameterCount()I")(a => Some(unitResult(a(0), IntegerType)(methodTypeOf(_).isDefined))),
    op(s"$MT.returnType()$Cls")(a => mtOp(d => interp.classObject(d.returnType), ClassType.Class)(a(0))),
    op(s"$MT.parameterType(I)$Cls")(a => mtOp(d => indexed(a(1), d.parametersCount)(k => interp.classObject(d.parameterType(k))), ClassType.Class)(a(0))),
    op(s"$MT.changeReturnType($Cls)$MTD")(a => mtOp(d => onClass(a(1))(t => methodTypeObject(descriptor(d.parameterTypes, t)))(unknownObject), MethodTypeClass)(a(0))),
    op(s"$MT.changeParameterType(I$Cls)$MTD")(a => mtOp(d => indexed(a(1), d.parametersCount)(k =>
      onClass(a(2))(t => if t == VoidType then throwClass(IllegalArgument) else methodTypeObject(descriptor(d.parameterTypes.updated(k, t.asFieldType), d.returnType)))(unknownObject)), MethodTypeClass)(a(0))),
    op(s"$MT.appendParameterTypes([$Cls)$MTD")(a => mtOp(d => insertTypes(d, Some(d.parametersCount), a(1)), MethodTypeClass)(a(0))),
    op(s"$MT.insertParameterTypes(I[$Cls)$MTD")(a => mtOp(d =>
      eachInt(a(1), 0 to d.parametersCount, throwClass(ClassType("java/lang/IndexOutOfBoundsException")))(p => insertTypes(d, Some(p), a(2))), MethodTypeClass)(a(0))),
    op(s"$MT.dropParameterTypes(II)$MTD")(a => mtOp(d =>
      def ioobe = throwClass(ClassType("java/lang/IndexOutOfBoundsException"))
      eachInt(a(1), 0 to d.parametersCount, ioobe)(s => eachInt(a(2), s to d.parametersCount, ioobe)(e =>
        if 0 <= s && s <= e && e <= d.parametersCount then methodTypeObject(descriptor(d.parameterTypes.patch(s, Nil, e - s), d.returnType))
        else ioobe)), MethodTypeClass)(a(0))),
    op(s"$MT.wrap()$MTD")(a => mapTypes(a(0), wrap)),
    op(s"$MT.unwrap()$MTD")(a => mapTypes(a(0), unwrap)),
    op(s"$MT.erase()$MTD")(a => mapTypes(a(0), erase)),
    op(s"$MT.generic()$MTD")(a => mapTypes(a(0), _ => ClassType.Object)),
    op(s"$MT.hasPrimitives()Z")(a => Some(unitResult(a(0), BooleanType)(methodTypeOf(_).isDefined))),
    op(s"$MT.toMethodDescriptorString()$Str")(a => mtOp(d => interp.makeStringObj(d.toJVMDescriptor), ClassType.String)(a(0))),
    op(s"$MT.toString()$Str")(a => mtOp(d => interp.makeStringObj(d.parameterTypes.map(simpleName).mkString("(", ",", ")") + simpleName(d.returnType)), ClassType.String)(a(0))),

    op(s"java/lang/invoke/MethodHandles.publicLookup()$LookupD")(_ => Some(lookupObject(ClassType.Object, UNCONDITIONAL))),
    op(s"java/lang/invoke/MethodHandles$$Lookup.lookupClass()$Cls")(a => Some(onRef(a(0))(o => lookupOf(o) match
      case Some((c, _)) => interp.classObject(c)
      case None => unknownResult(ClassType.Class))(unknownResult(ClassType.Class))(npe))),
    // the modes are the unit int (see parameterCount)
    op(s"java/lang/invoke/MethodHandles$$Lookup.lookupModes()I")(a => Some(unitResult(a(0), IntegerType)(lookupOf(_).isDefined))),
    op(s"java/lang/invoke/MethodHandle.type()$MTD")(a => Some(onRef(a(0))(o => handleOf(o) match
      case Some(Site.MethodHandleObject(_, Some(d), _, _)) => methodTypeObject(d)
      case _ => unknownResult(MethodTypeClass))(unknownResult(MethodTypeClass))(npe))),
    op(s"java/lang/foreign/Linker.downcallHandle(Ljava/lang/foreign/MemorySegment;Ljava/lang/foreign/FunctionDescriptor;[Ljava/lang/foreign/Linker$$Option;)$MHD")(a =>
      Some(nonNull(a(0))(_ => nativeHandle))),
    op(s"java/lang/foreign/Linker.downcallHandle(Ljava/lang/foreign/FunctionDescriptor;[Ljava/lang/foreign/Linker$$Option;)$MHD")(a =>
      Some(nonNull(a(0))(_ => nativeHandle))),
    op(s"java/lang/invoke/CallSite.getTarget()$MHD")(a => Some(callSiteTarget(a(0)))),
    op(s"java/lang/invoke/ConstantCallSite.getTarget()$MHD")(a => Some(callSiteTarget(a(0)))),
    // CallSite.dynamicInvoker is abstract; ConstantCallSite implements it with getTarget
    op(s"java/lang/invoke/CallSite.dynamicInvoker()$MHD")(a => Some(callSiteTarget(a(0)))),
    op(s"java/lang/invoke/ConstantCallSite.dynamicInvoker()$MHD")(a => Some(callSiteTarget(a(0)))),
  )

  private def simpleName(t: Type): String = sturdy.language.bytecode.generic.ReflectionLookup.simpleName(t)

  private def insertTypes(d: MethodDescriptor, pos: Option[Int], array: Value)(using Site): Value =
    classArray(array) match
      case None => mayThrow(unknownObject, IllegalArgument, ClassType("java/lang/IndexOutOfBoundsException"))
      case Some(elements) => pos match
        case Some(p) if 0 <= p && p <= d.parametersCount =>
          val params = d.parameterTypes.map(t => Value.ReferenceValue(objectRef(ref(interp.classObject(t)).objects.head)): Value)
          makeMethodTypes(interp.classObject(d.returnType), params.patch(p, elements, 0))
        case Some(_) => throwClass(ClassType("java/lang/IndexOutOfBoundsException"))
        case None => mayThrow(unknownObject, IllegalArgument, ClassType("java/lang/IndexOutOfBoundsException"))

  override protected def resolve(mth: Method): Option[(String, Op)] =
    val key = MethodModels.key(mth)
    analysisOps.get(key).map(key -> _).orElse(super.resolve(mth)).orElse:
      // downcallHandle of an implementation of Linker: the operation of the method of Linker
      if !mth.isStatic && isDowncall(mth.classFile.thisType, mth.name) then
        val linkerKey = s"${LinkerClass.fqn}.${mth.name}${mth.descriptor.toJVMDescriptor}"
        analysisOps.get(linkerKey).map(linkerKey -> _)
      else None

  override def modeledMethods: Set[String] = super.modeledMethods ++ analysisOps.keySet

  // -------------------------------------------------------------------------------------------------------------
  // lookups

  def lookupObject(c: ClassType, modes: Int)(using Site): Value =
    createObject(LookupClass)(using Site.LookupObject(c, modes))

  private def lookupOf(o: AbstractObject): Option[(ClassType, Int)] = objectSite(o) match
    case Some(Site.LookupObject(c, m)) => Some((c, m))
    case _ => None

  // the alternatives of the lookups (None: unknown lookup)
  private def onLookup(lookup: Value)(f: Option[(ClassType, Int)] => Value)(using Site): Value =
    onRef(lookup)(o => f(lookupOf(o)))(f(None))(npe)

  private def nestHost(c: ClassType): ClassType =
    project.nests.getOrElse(c, c)

  private def isClassAccessible(c: ReferenceType, from: ClassType, modes: Int): Boolean = c match
    case ct: ClassType =>
      (classFile(ct).exists(_.isPublic) && (modes & (PUBLIC | UNCONDITIONAL)) != 0) ||
        ((modes & PACKAGE) != 0 && ct.packageName == from.packageName)
    case at: ArrayType => at.elementType match
      case et: ClassType => isClassAccessible(et, from, modes)
      case _ => true

  // whether the lookup may access the member of the class refc (as ConcreteMethodHandleModel.isAccessible)
  private def isAccessible(refc: ReferenceType, member: ClassMember, declaring: ClassType, from: ClassType, modes: Int): Boolean =
    if !isClassAccessible(refc, from, modes) then return false
    val samePackage = declaring.packageName == from.packageName
    if member.isPublic then (modes & (PUBLIC | UNCONDITIONAL)) != 0 || ((modes & PACKAGE) != 0 && samePackage)
    else if member.isPrivate then (modes & PRIVATE) != 0 && nestHost(declaring) == nestHost(from)
    else if member.isProtected then ((modes & PACKAGE) != 0 && samePackage) || ((modes & PROTECTED) != 0 && isSubtype(from, declaring))
    else (modes & PACKAGE) != 0 && samePackage

  // the access check of a lookup: known lookups decide it, unknown lookups may throw an IllegalAccessException
  private def accessChecked(lookup: Option[(ClassType, Int)], refc: ReferenceType, member: ClassMember, declaring: ClassType)(f: => Value)(using Site): Value =
    lookup match
      case Some((from, modes)) => if isAccessible(refc, member, declaring, from, modes) then f else throwClass(IllegalAccess)
      case None => mayThrow(f, IllegalAccess)

  // -------------------------------------------------------------------------------------------------------------
  // handles

  private def handleOf(o: AbstractObject): Option[Site.MethodHandleObject] = objectSite(o) match
    case Some(h: Site.MethodHandleObject) => Some(h)
    case _ => None

  private def handleObject(kind: HandleKind, tpe: Option[MethodDescriptor], varargs: Boolean = false, shared: Boolean = false)(using site: Site): Value =
    createObject(MethodHandleClass)(using Site.MethodHandleObject(kind, tpe, varargs, if shared then Site.External else site))

  // the handle of a class member (shared by all lookups)
  private def memberHandle(kind: HandleKind, tpe: MethodDescriptor, varargs: Boolean)(using Site): Value =
    handleObject(kind, Some(tpe), varargs, shared = true)

  private def methodHandle(m: Method, mode: HandleMode, receiver: Option[ReferenceType])(using Site): Value =
    mode match
      case HandleMode.Constructor => memberHandle(HandleKind.Invoke(m, mode), descriptor(m.parameterTypes, m.classFile.thisType), m.isVarargs)
      case _ => memberHandle(HandleKind.Invoke(m, mode), descriptor(receiver.toSeq ++ m.parameterTypes, m.returnType), m.isVarargs)

  // the alternatives of the handles of a value: known handles, and unknown handles (None)
  private def handles(v: Value): Seq[Option[(AbstractObject, Site.MethodHandleObject)]] =
    val r = ref(v)
    r.objects.toSeq.map(o => handleOf(o).map(h => (o, h))) ++ Option.when(r.unknown || r.arrays.nonEmpty)(None)

  // the types of known handles (None if a handle has an unknown type)
  private def typeOfHandles(v: Value): Option[MethodDescriptor] =
    val ts = handles(Value.ReferenceValue(ref(v).copy(maybeNull = false))).map(_.flatMap(_._2.tpe))
    if ts.isEmpty || ts.exists(_.isEmpty) then None
    else ts.flatten.distinct match
      case Seq(t) => Some(t)
      case _ => None

  private def adapted(kind: HandleKind, tpe: Option[MethodDescriptor], varargs: Boolean = false)(fields: (String, Value)*)(using Site): Value =
    val h = handleObject(kind, tpe, varargs)
    fields.foreach((name, v) => writeSynthetic(h, name, v))
    h

  private def field(o: AbstractObject, name: String): Value = readSynthetic(o, name, Value.ReferenceValue(topRef))

  // -------------------------------------------------------------------------------------------------------------
  // conversions

  // the kind of a value (the computational type of the JVM)
  private enum Category:
    case I, J, F, D, Ref, Void, Other

  private def categoryOf(t: Type): Category = t match
    case BooleanType | ByteType | CharType | ShortType | IntegerType => Category.I
    case LongType => Category.J
    case FloatType => Category.F
    case DoubleType => Category.D
    case _: ReferenceType => Category.Ref
    case VoidType => Category.Void
    case _ => Category.Other

  private def categoryOf(v: Value): Category = v match
    case Value.Int32(_) => Category.I
    case Value.Int64(_) => Category.J
    case Value.Float32(_) => Category.F
    case Value.Float64(_) => Category.D
    case Value.ReferenceValue(_) => Category.Ref
    case Value.Void => Category.Void
    case _ => Category.Other

  // the reference restricted to the objects that may be instances of the type (None if it cannot be one)
  private def castTo(v: Value, t: ReferenceType): Option[(Value, Boolean)] =
    val r = ref(v)
    val objects = r.objects.filter(o => isSubtype(typeOf(o), t) || isLibraryView(o) && isSubtype(t, typeOf(o)))
    val arrays = r.arrays.filter(a => isSubtype(a.arrayType, t))
    val mayFail = objects.size != r.objects.size || arrays.size != r.arrays.size || (r.unknown && t != ClassType.Object)
    val cast = AbstractReference(objects, arrays, r.maybeNull, r.unknown)
    if objects.isEmpty && arrays.isEmpty && !r.maybeNull && !r.unknown then None
    else Some((Value.ReferenceValue(cast), mayFail))

  // whether a value of the type `from` converts to `to` (MethodType.isConvertibleTo, as asType); explicit conversions
  // (explicitCastArguments) also narrow primitive values and unbox any reference
  private def canConvert(from: Type, to: Type, explicit: Boolean): Boolean = (from, to) match
    case (f, t) if f == t => true
    case (_, VoidType) => true
    case (VoidType, _) => true
    case (f: BaseType, t: BaseType) => explicit || isWidening(f, t)
    case (f: BaseType, t: ReferenceType) => isSubtype(wrappers(f), t)
    case (f: ReferenceType, t: BaseType) => explicit || f == ClassType.Object || f == ClassType("java/lang/Number") ||
      f == ClassType("java/io/Serializable") || f == ClassType("java/lang/Comparable") ||
      (f match
        case ct: ClassType => unwrapped.get(ct).exists(b => b == t || isWidening(b, t))
        case _ => false)
    case (_: ReferenceType, _: ReferenceType) => true
    case _ => false

  // converts a value from one type to another (asType): boxing, unboxing (unboxing null throws a NullPointerException,
  // a reference that is not a box of the type a ClassCastException), widening, casts of references
  private def convert(v: Value, from: Type, to: Type)(using Site): Value =
    if from == to then return v
    (from, to) match
      case (_, VoidType) => Value.Void
      case (VoidType, t) => t match
        case _: ReferenceType => nullValue
        case _ => zero(t)
      case (f: BaseType, t: BaseType) => if categoryOf(f) == categoryOf(t) && isWidening(f, t) then v else topOf(t)
      case (f: BaseType, _: ReferenceType) => reflection.box(f, v)
      case (_: ReferenceType, t: BaseType) =>
        val r = ref(v)
        alternatives(Seq(() => topOf(t), () => throwClass(CCE)) ++ Option.when(r.mayBeNull)(() => npe))
      case (_: ReferenceType, t: ReferenceType) => castTo(v, t) match
        case None => throwClass(CCE)
        case Some((c, mayFail)) => if mayFail then mayThrow(c, CCE) else c
      case _ => topOf(to)

  private def zero(t: Type): Value = t match
    case BooleanType | ByteType | CharType | ShortType | IntegerType => int(0)
    case LongType => Value.Int64(int64(0L))
    case FloatType => Value.Float32(float32(0f))
    case DoubleType => Value.Float64(float64(0d))
    case _: ReferenceType => nullValue
    case _ => Value.Void

  // converts the arguments, then calls f
  private def withConverted(args: Seq[Value], from: Seq[Type], to: Seq[Type])(f: Seq[Value] => Value)(using Site): Value =
    f(args.lazyZip(from).lazyZip(to).map(convert))

  // an argument passed to a parameter of the type (for calls whose types are not known): the value if it has the
  // same kind, an unknown value otherwise
  private def fit(v: Value, t: Type): Value =
    if categoryOf(v) == categoryOf(t) then (t match
      case rt: ReferenceType => castTo(v, rt).map(_._1).getOrElse(Value.ReferenceValue(nullRef))
      case _ => v)
    else topOf(t)

  private def fitArgs(args: Seq[Value], types: Seq[Type]): Seq[Value] =
    types.zipWithIndex.map((t, i) => args.lift(i).map(fit(_, t)).getOrElse(topOf(t)))

  // -------------------------------------------------------------------------------------------------------------
  // invocation

  // the descriptor of the call site of a signature polymorphic method (without the handle)
  private def siteType: MethodDescriptor = interp.invokedDescriptor

  // invokes the handle value with arguments of the types `params` and a result of the type `ret`; exact: invokeExact
  private def invokeHandle(handle: Value, params: Seq[Type], ret: Type, args: Seq[Value], exact: Boolean)(using Site, Fixed): Value =
    val r = ref(handle)
    val alts = handles(Value.ReferenceValue(r.copy(maybeNull = false))).map:
      case Some((o, h)) => () => invokeKnown(o, h, params, ret, args, exact)
      case None => () => invokeUnknown(params, ret, args, exact)
    alternatives((if alts.isEmpty then Seq(() => invokeUnknown(params, ret, args, exact)) else alts) ++ Option.when(r.mayBeNull)(() => npe))

  private def invokeKnown(o: AbstractObject, h: Site.MethodHandleObject, params: Seq[Type], ret: Type, args: Seq[Value], exact: Boolean)(using Site, Fixed): Value =
    h.tpe match
      case Some(t) if t.parameterTypes == params && t.returnType == ret => call(o, h, args)
      case Some(_) if exact => wmte
      case Some(t) =>
        val tps = t.parameterTypes
        def asType(ps: Seq[Type], as: Seq[Value]): Value =
          if ps.size != tps.size || !ps.lazyZip(tps).forall((f, to) => canConvert(f, to, false)) || !canConvert(t.returnType, ret, false) then wmte
          else withConverted(as, ps, tps)(cs => convert(call(o, h, cs), t.returnType, ret))
        // a varargs collector collects the trailing arguments into an array, unless they are a single array
        val lastIsArray = params.size == tps.size && tps.nonEmpty && isSubtype(params.last, tps.last)
        if h.varargs && tps.nonEmpty && params.size >= tps.size - 1 && !lastIsArray then
          val at = tps.last.asArrayType
          val fixed = tps.size - 1
          val trailing = args.drop(fixed).lazyZip(params.drop(fixed)).map((v, p) => convert(v, p, at.componentType))
          val array = newArray(at, trailing)
          asType(params.take(fixed) :+ at, args.take(fixed) :+ array)
        else asType(params, args)
      case None =>
        // the type is unknown: the call may fail, otherwise the arguments are passed as far as they fit
        alternatives(Seq(() => wmte, () => topOf(ret)) ++ Seq(() => fit(call(o, h, args), ret)))

  private def newArray(at: ArrayType, elements: Seq[Value])(using site: Site): Value =
    val default = elements.reduceOption((a, b) => alternatives(Seq(() => a, () => b))).getOrElse(zero(at.componentType))
    interp.makeArrayOfLength(site)(interp.arrayAlloc(site), default, at, Some(elements.size))

  // invokes the inner handle of an adapter with arguments that have the types of the inner handle
  private def callInner(handle: Value, args: Seq[Value])(using Site, Fixed): Value =
    val r = ref(handle)
    val alts = handles(Value.ReferenceValue(r.copy(maybeNull = false))).map:
      case Some((o, h)) => () => call(o, h, h.tpe.map(t => fitArgs(args, t.parameterTypes)).getOrElse(args))
      case None => () => invokeUnknown(args.map(valueType), ClassType.Object, args, false)
    alternatives((if alts.isEmpty then Seq(() => unknownResult(ClassType.Object)) else alts) ++ Option.when(r.mayBeNull)(() => npe))

  private def valueType(v: Value): Type = categoryOf(v) match
    case Category.I => IntegerType
    case Category.J => LongType
    case Category.F => FloatType
    case Category.D => DoubleType
    case _ => ClassType.Object

  private def returnTypeOf(h: Value): Type = typeOfHandles(h).map(_.returnType).getOrElse(ClassType.Object)

  // calls the handle with arguments of its type
  private def call(o: AbstractObject, h: Site.MethodHandleObject, args: Seq[Value])(using site: Site, fixed: Fixed): Value =
    def ret: Type = h.tpe.map(_.returnType).getOrElse(ClassType.Object)
    h.kind match
      case HandleKind.Invoke(m, mode) =>
        val declaring = m.classFile.thisType
        mode match
          case HandleMode.Static =>
            ensureInitialization(m)(declaring)
            interp.invoke(m, fitArgs(args, m.parameterTypes))
          case HandleMode.Constructor =>
            ensureInitialization(m)(declaring)
            val obj = createObject(declaring)
            interp.invoke(m, obj +: fitArgs(args, m.parameterTypes))
            obj
          case HandleMode.Virtual | HandleMode.Interface if m.isPrivate =>
            nonNull(args.head)(recv => interp.invoke(m, recv +: fitArgs(args.tail, m.parameterTypes)))
          case HandleMode.Virtual | HandleMode.Interface =>
            // the handle of a method of Object that is found in an interface (resolution includes the public methods
            // of Object) selects the method as a virtual call does
            val invokeType = if mode == HandleMode.Interface && m.classFile.isInterfaceDeclaration then InvokeType.Interface else InvokeType.Virtual
            castTo(args.head, declaring) match
              case None => throwClass(CCE)
              case Some((recv, _)) =>
                objectOps.invokeMethod(site, invokeType, m.classFile)(StaticMethodDeclaration(declaring, m.name, m.descriptor),
                  recv, fitArgs(args.tail, m.parameterTypes))(interp.invokeWrapper)
          case HandleMode.Special(caller) =>
            // the method of the superclass of the caller that overrides the resolved method (invokespecial)
            val selected = project.classFile(caller).flatMap(_.superclassType).iterator
              .flatMap(c => project.classHierarchy.allSuperclassesIterator(c, true)(using project))
              .flatMap(_.findMethod(m.name, m.descriptor)).find(!_.isAbstract).getOrElse(m)
            // the receiver must be a subtype of the caller (DirectMethodHandle.Special.checkReceiver)
            val icce = ClassType("java/lang/IncompatibleClassChangeError")
            castTo(args.head, caller) match
              case None => throwClass(icce)
              case Some((recv, mayFail)) =>
                def call = nonNull(recv)(r => interp.invoke(selected, r +: fitArgs(args.tail, m.parameterTypes)))
                if mayFail then mayThrow(call, icce) else call
      case HandleKind.GetField(f) =>
        if f.isStatic then interp.readStaticField(callerMethod, f)
        else nonNull(args.head)(recv => readInstanceField(recv, f))
      case HandleKind.PutField(f) =>
        if f.isStatic then
          interp.writeStaticField(callerMethod, f, fit(args.head, f.fieldType))
          Value.Void
        else nonNull(args.head)(recv => { writeInstanceField(recv, f, fit(args(1), f.fieldType)); Value.Void })
      case HandleKind.Insert(pos, count) =>
        val values = field(o, "$values")
        callInner(field(o, "$target"), args.patch(pos, Seq.fill(count)(values), 0))
      case HandleKind.Convert(explicit) =>
        val target = field(o, "$target")
        typeOfHandles(target) match
          case Some(t) if h.tpe.isDefined =>
            val from = h.tpe.get
            convert(callInner(target, args.lazyZip(from.parameterTypes).lazyZip(t.parameterTypes).map(convertExplicit(explicit))), t.returnType, from.returnType)
          case _ => fit(callInner(target, args), ret)
      case HandleKind.Drop(pos, count) => callInner(field(o, "$target"), args.patch(pos, Nil, count))
      case HandleKind.FilterReturn =>
        val result = callInner(field(o, "$target"), args)
        callInner(field(o, "$filter"), if result == Value.Void then Seq() else Seq(result))
      case HandleKind.FilterArgs(pos, count) =>
        val filters = field(o, "$filters")
        val filtered = args.zipWithIndex.map: (a, i) =>
          if i < pos || i >= pos + count then a
          else
            // the filter of the position may be null (no filter)
            val f = ref(filters)
            alternatives(Option.when(f.mayBeNull)(() => a).toSeq ++
              Option.when(f.objects.nonEmpty || f.unknown)(() => callInner(Value.ReferenceValue(f.copy(maybeNull = false)), Seq(a))))
        callInner(field(o, "$target"), filtered)
      case HandleKind.Catch(exType) =>
        catchThrown(callInner(field(o, "$target"), args)): exc =>
          castTo(exc, exType) match
            case None => throwValue(exc)
            case Some((caught, mayFail)) =>
              val handled = () => callInner(field(o, "$handler"), caught +: args)
              alternatives(Seq(handled) ++ Option.when(mayFail)(() => throwValue(exc)))
      case HandleKind.Throw(_) => nonNull(args.head)(exc => throwValue(exc))
      case HandleKind.Guard =>
        val test = field(o, "$test")
        val arity = typeOfHandles(test).map(_.parametersCount).getOrElse(args.size)
        callInner(test, args.take(arity)) match
          case Value.Int32(IntConst(0)) => callInner(field(o, "$fallback"), args)
          case Value.Int32(IntConst(_)) => callInner(field(o, "$target"), args)
          case _ => alternatives(Seq(() => callInner(field(o, "$target"), args), () => callInner(field(o, "$fallback"), args)))
      case HandleKind.Permute =>
        // the indices of the reordering are summarized: a parameter of the target may be any argument of its kind
        val target = field(o, "$target")
        val reordered = typeOfHandles(target) match
          case Some(t) => t.parameterTypes.map(pt => join(args.filter(a => categoryOf(a) == categoryOf(pt))).map(fit(_, pt)).getOrElse(topOf(pt)))
          case None => args.map(a => join(args.filter(b => categoryOf(b) == categoryOf(a))).getOrElse(a))
        callInner(target, reordered)
      case HandleKind.Fold =>
        val combiner = field(o, "$combiner")
        val arity = typeOfHandles(combiner).map(_.parametersCount).getOrElse(0)
        val combined = callInner(combiner, args.take(arity))
        callInner(field(o, "$target"), if combined == Value.Void then args else combined +: args)
      case HandleKind.Spread(pos, count, at) =>
        val array = args(pos)
        val elements = ref(array)
        val element: Value =
          if elements.isDefinitelyNull then if count == 0 then Value.Void else npe
          else
            val stored = elements.arrays.toSeq.map(a => store.read(a.elements).getOrElse(topOf(a.arrayType.componentType)))
            (stored ++ Option.when(elements.unknown)(Value.ReferenceValue(topRef))).reduceOption((a, b) =>
              if categoryOf(a) == categoryOf(b) then alternatives(Seq(() => a, () => b)) else topOf(at.componentType)).getOrElse(topOf(at.componentType))
        val lengthMayDiffer = elements.arrays.exists(a => !a.knownLength.contains(count)) || elements.unknown
        val target = field(o, "$target")
        val targetTypes = typeOfHandles(target).map(_.parameterTypes)
        def spread: Value =
          val spreadArgs = Seq.fill(count)(element).zipWithIndex.map((e, i) => targetTypes.flatMap(_.lift(pos + i)).map(t => convert(e, at.componentType, t)).getOrElse(e))
          callInner(target, args.take(pos) ++ spreadArgs ++ args.drop(pos + 1))
        alternatives(Seq(() => spread) ++ Option.when(lengthMayDiffer)(() => throwClass(IllegalArgument)) ++
          Option.when(elements.mayBeNull && count > 0)(() => npe))
      case HandleKind.Collect(pos, count, at) =>
        val array = newArray(at, args.slice(pos, pos + count))
        callInner(field(o, "$target"), args.take(pos) ++ (array +: args.drop(pos + count)))
      case HandleKind.Identity => args.head
      case HandleKind.Constant => field(o, "$value")
      case HandleKind.Zero => zero(ret)
      case HandleKind.Invoker(exact) =>
        val t = h.tpe.get
        invokeHandle(args.head, t.parameterTypes.tail, t.returnType, args.tail, exact)
      case HandleKind.ArrayGet =>
        nonNull(args.head)(a => arrayOps.get(site)(a, args(1)).getOrElse(throwClass(ClassType.ArrayIndexOutOfBoundsException)))
      case HandleKind.ArraySet =>
        nonNull(args.head): a =>
          arrayOps.set(site)(a, args(1), args(2)).getOrElse(throwClass(ClassType.ArrayIndexOutOfBoundsException))
          Value.Void
      case HandleKind.ArrayLength => nonNull(args.head)(a => arrayOps.length(site)(a))
      case HandleKind.ArrayNew =>
        val at = ret.asArrayType
        ints(args.head) match
          case Some(n) if n < 0 => throwClass(ClassType.NegativeArraySizeException)
          case Some(_) => interp.createArray(args.head, at.componentType)
          case None => mayThrow(interp.createArray(args.head, at.componentType), ClassType.NegativeArraySizeException)
      case HandleKind.LambdaFactory(interface, name, sam) =>
        val lambda = createObject(interface)(using Site.LibraryView(ViewKind.Lambda(name, sam), site))
        writeSynthetic(lambda, "$impl", field(o, "$impl"))
        args.zipWithIndex.foreach((a, i) => writeSynthetic(lambda, s"$$captured$i", a))
        lambda
      case HandleKind.Concat =>
        // String.valueOf calls toString of the objects of the program
        args.foreach:
          case v @ Value.ReferenceValue(r) if r.objects.exists(o => !project.isLibraryType(o.cls.thisType)) =>
            val objects = r.objects.filter(o => !project.isLibraryType(o.cls.thisType))
            objectOps.invokeMethod(site, InvokeType.Virtual, project.classFile(ClassType.Object).get)(
              StaticMethodDeclaration(ClassType.Object, "toString", MethodDescriptor("()Ljava/lang/String;")),
              Value.ReferenceValue(AbstractReference(objects, Set(), false, false)), Seq())(interp.invokeWrapper)
          case _ => ()
        unknownObject
      // native code does not call methods of the program (except through upcall stubs, which are not modeled): an
      // unknown value of the return type, and the arguments are left as they are
      case HandleKind.Native => topOf(ret)

  private def convertExplicit(explicit: Boolean)(v: Value, from: Type, to: Type)(using Site): Value =
    if !explicit then convert(v, from, to)
    else (from, to) match
      case (_: BaseType, t: BaseType) => if from == to then v else topOf(t)
      // explicit casts of references to interfaces do not fail (explicitCastArguments)
      case (_: ReferenceType, t: ClassType) if classFile(t).exists(_.isInterfaceDeclaration) => v
      case (_: ReferenceType, t: BaseType) => alternatives(Seq(() => topOf(t), () => throwClass(CCE)))
      case _ => convert(v, from, to)

  private def readInstanceField(recv: Value, f: Field)(using site: Site): Value =
    castTo(recv, f.classFile.thisType) match
      case None => throwClass(CCE)
      case Some((r, mayFail)) =>
        val v = () =>
          if project.isLibraryType(f.classFile.thisType) then topOf(f.fieldType)
          else objectOps.getField(site, f.classFile)(r, f.getIdent)
        alternatives(Seq(v) ++ Option.when(mayFail)(() => throwClass(CCE)))

  private def writeInstanceField(recv: Value, f: Field, v: Value)(using site: Site): Unit =
    castTo(recv, f.classFile.thisType).filter((r, _) => !ref(r).isDefinitelyNull).foreach: (r, _) =>
      if !project.isLibraryType(f.classFile.thisType) then
        objectOps.setField(site, f.classFile)(Value.ReferenceValue(ref(r).copy(maybeNull = false)), f.getIdent, v)

  // -------------------------------------------------------------------------------------------------------------
  // unknown handles: the members of the program that are compatible with the call site

  private lazy val programMethods: Seq[Method] =
    project.allProjectClassFiles.toSeq.filterNot(cf => project.isLibraryType(cf.thisType)).flatMap(_.methods)
      .filter(m => m.body.isDefined && m.name != "<clinit>")
  private lazy val programFields: Seq[Field] =
    project.allProjectClassFiles.toSeq.filterNot(cf => project.isLibraryType(cf.thisType)).flatMap(_.fields)

  // the types of the parameters of a member as a handle (the receiver first), and its result
  private def memberType(m: Method): (Seq[Type], Type) =
    if m.isStatic then (m.parameterTypes, m.returnType)
    else if m.isConstructor then (m.parameterTypes, m.classFile.thisType)
    else (m.classFile.thisType +: m.parameterTypes, m.returnType)

  private def compatible(params: Seq[Type], args: Seq[Value], exact: Boolean): Boolean =
    params.size == args.size && params.lazyZip(args).forall((p, a) => !exact || categoryOf(p) == categoryOf(a) || categoryOf(a) == Category.Other)

  private val unknownCandidates = mutable.Map[(Seq[Category], Boolean), (Seq[Method], Seq[Field])]()

  private def invokeUnknown(params: Seq[Type], ret: Type, args: Seq[Value], exact: Boolean)(using site: Site, fixed: Fixed): Value =
    val (methods, fields) = unknownCandidates.getOrElseUpdate((args.map(categoryOf), exact),
      (programMethods.filter: m =>
        val (ps, _) = memberType(m)
        (!m.isConstructor || !m.classFile.isAbstract) && (compatible(ps, args, exact) ||
          (!exact && m.isVarargs && args.size >= ps.size - 1)),
       programFields.filter: f =>
         // a getter (the receiver), or a setter (the receiver and the value)
         val receiver = if f.isStatic then Seq() else Seq(f.classFile.thisType)
         compatible(receiver, args, exact) || compatible(receiver :+ f.fieldType, args, exact)))
    // a library method of an unknown handle may do anything with the arguments
    args.foreach(models.makeUnknown(_, "unknown method handle"))
    models.writeLibraryFields(args)
    val calls: Seq[() => Value] = methods.map: m =>
      () =>
        val (ps, r) = memberType(m)
        val fitted = if args.size == ps.size then fitArgs(args, ps)
          else fitArgs(args.take(ps.size - 1), ps.init) :+ newArray(ps.last.asArrayType, args.drop(ps.size - 1).map(fit(_, ps.last.asArrayType.componentType)))
        val result =
          if m.isStatic then
            ensureInitialization(m)(m.classFile.thisType)
            interp.invoke(m, fitted)
          else if m.isConstructor then
            ensureInitialization(m)(m.classFile.thisType)
            val obj = createObject(m.classFile.thisType)
            interp.invoke(m, obj +: fitted)
            obj
          else castTo(fitted.head, m.classFile.thisType) match
            case Some((recv, _)) if !ref(recv).isDefinitelyNull =>
              val nonNullRecv = Value.ReferenceValue(ref(recv).copy(maybeNull = false))
              if m.isPrivate then interp.invoke(m, nonNullRecv +: fitted.tail)
              else objectOps.invokeMethod(site, InvokeType.Virtual, m.classFile)(StaticMethodDeclaration(m.classFile.thisType, m.name, m.descriptor),
                nonNullRecv, fitted.tail)(interp.invokeWrapper)
            case _ => topOf(r)
        if ret == VoidType then Value.Void else fit(result, ret)
    val accesses: Seq[() => Value] = fields.map: f =>
      () =>
        val static = f.isStatic
        val receiverArgs = if static then 0 else 1
        if args.size == receiverArgs then
          // a getter
          val v = if static then interp.readStaticField(callerMethod, f)
            else castTo(fit(args.head, f.classFile.thisType), f.classFile.thisType).filter((r, _) => !ref(r).isDefinitelyNull)
              .map((r, _) => objectOps.getField(site, f.classFile)(Value.ReferenceValue(ref(r).copy(maybeNull = false)), f.getIdent)).getOrElse(topOf(f.fieldType))
          if ret == VoidType then Value.Void else fit(v, ret)
        else if args.size == receiverArgs + 1 then
          // a setter
          val v = fit(args.last, f.fieldType)
          if static then interp.writeStaticField(callerMethod, f, v)
          else writeInstanceField(fit(args.head, f.classFile.thisType), f, v)
          if ret == VoidType then Value.Void else topOf(ret)
        else topOf(ret)
    alternatives(calls ++ accesses :+ (() => interp.unknownResult(ret, Seq(ClassType.Throwable))))

  // -------------------------------------------------------------------------------------------------------------
  // the operations of the interface

  override def methodHandleInvokeExact(handle: Value, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val d = siteType
    Some(invokeHandle(handle, d.parameterTypes, d.returnType, args, exact = true))

  override def methodHandleInvoke(handle: Value, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val d = siteType
    Some(invokeHandle(handle, d.parameterTypes, d.returnType, args, exact = false))

  // invokeWithArguments: invoke with the elements of the array (boxed, the result is boxed)
  override def methodHandleInvokeWithArguments(handle: Value, arguments: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val arr = ref(arguments)
    val lengths = arr.arrays.toSeq.map(_.knownLength)
    Some(nonNull(handle): h =>
      val element = (arr.arrays.toSeq.map(a => store.read(a.elements).getOrElse(Value.ReferenceValue(topRef))) ++
        Option.when(arr.unknown)(Value.ReferenceValue(topRef))).reduceOption((a, b) => alternatives(Seq(() => a, () => b)))
        .getOrElse(Value.ReferenceValue(topRef))
      val arities: Seq[Option[Int]] =
        (if arr.mayBeNull then Seq(Some(0)) else Seq()) ++ lengths ++ Option.when(arr.unknown)(None)
      val known = arities.flatten.distinct
      val unknownArity = arities.exists(_.isEmpty)
      // with an unknown number of arguments: the arities of the types of the handles
      val handleArities = handles(h).flatMap(_.flatMap(_._2.tpe).map(_.parametersCount)).distinct
      val all = (known ++ (if unknownArity then handleArities ++ (0 to 3) else Seq())).distinct
      alternatives(all.map(n => () => invokeHandle(h, Seq.fill(n)(ClassType.Object), ClassType.Object, Seq.fill(n)(element), exact = false)) ++
        Option.when(unknownArity)(() => unknownResult(ClassType.Object))))

  override def methodHandleInvokeWithArgumentList(handle: Value, arguments: Value)(using site: Site, fixed: Fixed): Option[Value] =
    // the elements of the list are unknown (unless the list is modeled, see AbstractJDKModels)
    Some(nonNull(handle): h =>
      val arities = (handles(h).flatMap(_.flatMap(_._2.tpe).map(_.parametersCount)) ++ (0 to 3)).distinct
      alternatives(arities.map(n => () => invokeHandle(h, Seq.fill(n)(ClassType.Object), ClassType.Object, Seq.fill(n)(Value.ReferenceValue(topRef)), exact = false)) :+
        (() => unknownResult(ClassType.Object))))

  // the alternatives of the known handles of the value, unknown handles yield unknown handles
  private def adapt(handle: Value)(f: (AbstractObject, Site.MethodHandleObject) => Value)(using Site): Option[Value] =
    Some(nonNull(handle): h =>
      alternatives(handles(h).map:
        case Some((o, mh)) => () => f(o, mh)
        case None => () => unknownHandleOrFailure))

  private def unknownHandleOrFailure(using Site): Value =
    alternatives(Seq(() => unknownObject, () => wmte, () => throwClass(IllegalArgument)))

  private def single(o: AbstractObject): Value = Value.ReferenceValue(objectRef(o))

  override def methodHandleAsType(handle: Value, newType: Value)(using site: Site, fixed: Fixed): Option[Value] =
    adapt(handle): (o, h) =>
      onMethodTypeOr(newType, mayThrow(unknownObject, WrongMethodType)): d =>
        h.tpe match
          case Some(t) if t == d => single(o)
          case Some(t) if h.varargs && t.parametersCount > 0 =>
            // a varargs collector adapts to any arity (asType of the collector of the trailing arguments)
            val fixed = t.parametersCount - 1
            if d.parametersCount < fixed then wmte
            else if d.parametersCount == t.parametersCount && canConvert(d.parameterTypes.last, t.parameterTypes.last, false) &&
              d.parameterTypes.lazyZip(t.parameterTypes).forall((f, to) => canConvert(f, to, false)) && canConvert(t.returnType, d.returnType, false) then
              mayThrow(adapted(HandleKind.Convert(false), Some(d), varargs = true)("$target" -> single(o)), WrongMethodType)
            else
              val at = t.parameterTypes.last.asArrayType
              val collector = adapted(HandleKind.Collect(fixed, d.parametersCount - fixed, at),
                Some(descriptor(t.parameterTypes.init ++ Seq.fill(d.parametersCount - fixed)(at.componentType), t.returnType)))("$target" -> single(o))
              ref(collector).objects.headOption.flatMap(handleOf) match
                case Some(Site.MethodHandleObject(_, Some(ct), _, _))
                  if d.parameterTypes.lazyZip(ct.parameterTypes).forall((f, to) => canConvert(f, to, false)) && canConvert(t.returnType, d.returnType, false) =>
                  adapted(HandleKind.Convert(false), Some(d))("$target" -> collector)
                case _ => wmte
          case Some(t) =>
            if t.parametersCount != d.parametersCount || !d.parameterTypes.lazyZip(t.parameterTypes).forall((f, to) => canConvert(f, to, false)) ||
              !canConvert(t.returnType, d.returnType, false) then wmte
            else adapted(HandleKind.Convert(false), Some(d))("$target" -> single(o))
          case None => mayThrow(adapted(HandleKind.Convert(false), Some(d))("$target" -> single(o)), WrongMethodType)

  override def methodHandlesExplicitCastArguments(target: Value, newType: Value)(using site: Site, fixed: Fixed): Option[Value] =
    adapt(target): (o, h) =>
      onMethodTypeOr(newType, mayThrow(unknownObject, WrongMethodType)): d =>
        h.tpe match
          case Some(t) if t == d => single(o)
          case Some(t) if t.parametersCount != d.parametersCount => wmte
          case _ => mayThrow(adapted(HandleKind.Convert(true), Some(d))("$target" -> single(o)), WrongMethodType)

  // binds the values at pos (the first parameters of the type are removed)
  // varargs: whether the result has variable arity (Lookup.bind: if the method has)
  private def insert(o: AbstractObject, h: Site.MethodHandleObject, pos: Int, values: Seq[Value], varargs: Boolean = false)(using Site): Value =
    h.tpe match
      case Some(t) if pos < 0 || pos + values.size > t.parametersCount => throwClass(IllegalArgument)
      case Some(t) =>
        val types = t.parameterTypes.slice(pos, pos + values.size)
        // reference values are cast to the parameter types, primitive values are unboxed
        val casts = values.lazyZip(types).map: (v, pt) =>
          pt match
            case bt: BaseType =>
              val r = ref(v)
              alternatives(Seq(() => topOf(bt), () => throwClass(CCE)) ++ Option.when(r.mayBeNull)(() => npe))
            case rt: ReferenceType => castTo(v, rt) match
              case None => throwClass(CCE)
              case Some((c, mayFail)) => if mayFail then mayThrow(c, CCE) else c
        adapted(HandleKind.Insert(pos, values.size), Some(descriptor(t.parameterTypes.patch(pos, Nil, values.size), t.returnType)), varargs)(
          "$target" -> single(o), "$values" -> joinKinds(casts).getOrElse(nullValue))
      case None => mayThrow(adapted(HandleKind.Insert(pos, values.size), None, varargs)("$target" -> single(o), "$values" -> values.headOption.getOrElse(nullValue)), IllegalArgument)

  override def methodHandleBindTo(handle: Value, x: Value)(using site: Site, fixed: Fixed): Option[Value] =
    adapt(handle): (o, h) =>
      h.tpe match
        case Some(t) if t.parametersCount == 0 || !t.parameterTypes.head.isReferenceType => throwClass(IllegalArgument)
        case _ => insert(o, h, 0, Seq(x))

  override def methodHandlesInsertArguments(target: Value, pos: Value, values: Value)(using site: Site, fixed: Fixed): Option[Value] =
    adapt(target): (o, h) =>
      (classArrayValues(values), h.tpe) match
        case (Some(vs), Some(t)) => eachInt(pos, 0 to t.parametersCount - vs.size, throwClass(IllegalArgument))(insert(o, h, _, vs))
        case (Some(vs), None) if ints(pos).isDefined => insert(o, h, ints(pos).get, vs)
        case _ => unknownHandleOrFailure

  // the elements of an array of values of a known length (joined)
  private def classArrayValues(v: Value)(using Site): Option[Seq[Value]] = classArray(v)

  override def methodHandleAsSpreader(handle: Value, spreadArgPos: Option[Value], arrayType: Value, arrayLength: Value)(using site: Site, fixed: Fixed): Option[Value] =
    adapt(handle): (o, h) =>
      onClassOr(arrayType, unknownHandleOrFailure): at =>
        (h.tpe, at) match
          case (Some(t), at: ArrayType) => eachInt(arrayLength, 0 to t.parametersCount, throwClass(IllegalArgument)): n =>
            def spread(pos: Int) =
              if n < 0 || pos < 0 || pos + n > t.parametersCount then throwClass(IllegalArgument)
              else
                val d = descriptor(t.parameterTypes.patch(pos, Seq(at), n), t.returnType)
                mayThrow(adapted(HandleKind.Spread(pos, n, at), Some(d))("$target" -> single(o)), IllegalArgument, WrongMethodType)
            spreadArgPos match
              case None => spread(t.parametersCount - n)
              case Some(p) => eachInt(p, 0 to t.parametersCount - n, throwClass(IllegalArgument))(spread)
          case (_, _: ArrayType) => unknownHandleOrFailure
          case _ => throwClass(IllegalArgument)

  override def methodHandleAsCollector(handle: Value, collectArgPos: Option[Value], arrayType: Value, arrayLength: Value)(using site: Site, fixed: Fixed): Option[Value] =
    adapt(handle): (o, h) =>
      onClassOr(arrayType, unknownHandleOrFailure): at =>
        (h.tpe, ints(arrayLength), at) match
          case (Some(t), Some(n), at: ArrayType) =>
            val pos = collectArgPos.flatMap(ints).getOrElse(t.parametersCount - 1)
            if n < 0 || pos < 0 || pos >= t.parametersCount || !isSubtype(at, t.parameterTypes(pos)) then throwClass(IllegalArgument)
            else adapted(HandleKind.Collect(pos, n, at), Some(descriptor(t.parameterTypes.patch(pos, Seq.fill(n)(at.componentType), 1), t.returnType)))("$target" -> single(o))
          case (_, _, _: ArrayType) => unknownHandleOrFailure
          case _ => throwClass(IllegalArgument)

  private def withVarargs(o: AbstractObject, h: Site.MethodHandleObject, varargs: Boolean)(using site: Site): Value =
    if h.varargs == varargs then single(o)
    else if varargs && !h.tpe.exists(_.parameterTypes.lastOption.exists(_.isArrayType)) then throwClass(IllegalArgument)
    else adapted(HandleKind.Convert(false), h.tpe, varargs)("$target" -> single(o))

  override def methodHandleAsVarargsCollector(handle: Value, arrayType: Value)(using site: Site, fixed: Fixed): Option[Value] =
    adapt(handle)((o, h) => withVarargs(o, h, true))
  override def methodHandleIsVarargsCollector(handle: Value)(using site: Site, fixed: Fixed): Option[Value] =
    // booleans are abstracted by the unit domain (see abstractions.Numbers): the handles are not inspected
    Some(nonNull(handle)(_ => topOf(BooleanType)))
  override def methodHandleAsFixedArity(handle: Value)(using site: Site, fixed: Fixed): Option[Value] =
    adapt(handle)((o, h) => withVarargs(o, h, false))
  override def methodHandleWithVarargs(handle: Value, makeVarargs: Value)(using site: Site, fixed: Fixed): Option[Value] =
    adapt(handle): (o, h) =>
      makeVarargs match
        case Value.Int32(IntConst(b)) => withVarargs(o, h, b != 0)
        case _ => alternatives(Seq(() => withVarargs(o, h, true), () => withVarargs(o, h, false)))

  // -------------------------------------------------------------------------------------------------------------
  // combinators

  private def typeArg(c: Value)(f: Type => Value)(using Site): Value = onClass(c)(f)(unknownHandleOrFailure)

  override def methodHandlesIdentity(tpe: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(typeArg(tpe)(t => if t == VoidType then throwClass(IllegalArgument) else adapted(HandleKind.Identity, Some(descriptor(Seq(t), t)))()))
  override def methodHandlesConstant(tpe: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(typeArg(tpe): t =>
      if t == VoidType then throwClass(IllegalArgument)
      else
        val v = t match
          case bt: BaseType =>
            val r = ref(value)
            alternatives(Seq(() => topOf(bt), () => throwClass(CCE)) ++ Option.when(r.mayBeNull)(() => npe))
          case rt: ReferenceType => convert(value, ClassType.Object, rt)
          case VoidType | CTIntType => throw IllegalArgumentException(s"No constant of type $t")
        adapted(HandleKind.Constant, Some(descriptor(Seq(), t)))("$value" -> v))
  override def methodHandlesZero(tpe: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(typeArg(tpe)(t => adapted(HandleKind.Zero, Some(descriptor(Seq(), t)))()))
  override def methodHandlesEmpty(tpe: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onMethodType(tpe)(d => adapted(HandleKind.Zero, Some(d))())(unknownObject))
  override def methodHandlesDropArguments(target: Value, pos: Value, valueTypes: Value, isList: Boolean)(using site: Site, fixed: Fixed): Option[Value] =
    adapt(target): (o, h) =>
      val types = if isList then None else classArray(valueTypes).map(_.map(classTypes))
      (h.tpe, types) match
        case (Some(t), Some(ts)) if ts.forall(_.exists(_.size == 1)) => eachInt(pos, 0 to t.parametersCount, throwClass(IllegalArgument)): p =>
          val dropped = ts.map(_.get.head)
          if p < 0 || p > t.parametersCount || dropped.contains(VoidType) then throwClass(IllegalArgument)
          else adapted(HandleKind.Drop(p, dropped.size), Some(descriptor(t.parameterTypes.patch(p, dropped, 0), t.returnType)))("$target" -> single(o))
        case (Some(t), Some(ts)) => eachInt(pos, 0 to t.parametersCount, throwClass(IllegalArgument))(p =>
          mayThrow(adapted(HandleKind.Drop(p, ts.size), None)("$target" -> single(o)), IllegalArgument))
        case (None, Some(ts)) if ints(pos).isDefined => mayThrow(adapted(HandleKind.Drop(ints(pos).get, ts.size), None)("$target" -> single(o)), IllegalArgument)
        case _ => unknownHandleOrFailure
  override def methodHandlesFilterReturnValue(target: Value, filter: Value)(using site: Site, fixed: Fixed): Option[Value] =
    adapt(target): (o, h) =>
      nonNull(filter): f =>
        (h.tpe, typeOfHandles(f)) match
          case (Some(t), Some(ft)) =>
            val ok = if t.returnType == VoidType then ft.parametersCount == 0 else ft.parametersCount == 1 && ft.parameterType(0) == t.returnType
            if !ok then throwClass(IllegalArgument)
            else adapted(HandleKind.FilterReturn, Some(descriptor(t.parameterTypes, ft.returnType)))("$target" -> single(o), "$filter" -> f)
          case _ => mayThrow(adapted(HandleKind.FilterReturn, None)("$target" -> single(o), "$filter" -> f), IllegalArgument)
  override def methodHandlesFilterArguments(target: Value, pos: Value, filters: Value)(using site: Site, fixed: Fixed): Option[Value] =
    adapt(target): (o, h) =>
      (h.tpe, classArray(filters)) match
        case (Some(t), Some(fs)) => eachInt(pos, 0 to t.parametersCount - fs.size, throwClass(IllegalArgument))(p => filterArguments(o, t, p, fs))
        case _ => unknownHandleOrFailure

  private def filterArguments(o: AbstractObject, t: MethodDescriptor, p: Int, fs: Seq[Value])(using Site): Value =
    if p < 0 || p + fs.size > t.parametersCount then throwClass(IllegalArgument)
    else
      val joined = fs.headOption.getOrElse(nullValue)
      // the types of the filtered parameters are the parameter types of the filters
      val filterType = typeOfHandles(Value.ReferenceValue(ref(joined).copy(maybeNull = false)))
      val params = t.parameterTypes.zipWithIndex.map: (pt, i) =>
        if i >= p && i < p + fs.size then filterType.filter(_.parametersCount == 1).map(_.parameterType(0)).getOrElse(pt) else pt
      mayThrow(adapted(HandleKind.FilterArgs(p, fs.size), Some(descriptor(params, t.returnType)))("$target" -> single(o), "$filters" -> joined), IllegalArgument)
  override def methodHandlesCatchException(target: Value, exType: Value, handler: Value)(using site: Site, fixed: Fixed): Option[Value] =
    adapt(target): (o, h) =>
      nonNull(handler): hd =>
        onClassOr(exType, unknownHandleOrFailure):
          case ct: ClassType if isSubtype(ct, ClassType.Throwable) =>
            mayThrow(adapted(HandleKind.Catch(ct), h.tpe)("$target" -> single(o), "$handler" -> hd), IllegalArgument)
          case _ => throwClass(ClassCastExceptionOrIAE)
  private val ClassCastExceptionOrIAE = CCE
  override def methodHandlesThrowException(returnType: Value, exType: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(typeArg(returnType)(rt => onClassOr(exType, unknownHandleOrFailure):
      case ct: ClassType => adapted(HandleKind.Throw(ct), Some(descriptor(Seq(ct), rt)))()
      case _ => throwClass(IllegalArgument)))
  override def methodHandlesGuardWithTest(test: Value, target: Value, fallback: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(test)(t => nonNull(target)(tg => nonNull(fallback): fb =>
      val types = typeOfHandles(tg)
      val ok = types.isDefined && types == typeOfHandles(fb) && typeOfHandles(t).exists(tt => tt.returnType == BooleanType &&
        tt.parametersCount <= types.get.parametersCount && tt.parameterTypes == types.get.parameterTypes.take(tt.parametersCount))
      val handle = adapted(HandleKind.Guard, types)("$test" -> t, "$target" -> tg, "$fallback" -> fb)
      if ok then handle else mayThrow(handle, IllegalArgument))))
  override def methodHandlesPermuteArguments(target: Value, newType: Value, reorder: Value)(using site: Site, fixed: Fixed): Option[Value] =
    adapt(target): (o, h) =>
      onMethodTypeOr(newType, unknownHandleOrFailure): d =>
        val indices = ref(reorder).arrays.toSeq.map(a => store.read(a.elements).getOrElse(topOf(IntegerType)))
          .reduceOption((a, b) => alternatives(Seq(() => a, () => b))).getOrElse(topOf(IntegerType))
        mayThrow(adapted(HandleKind.Permute, Some(d))("$target" -> single(o), "$reorder" -> indices), IllegalArgument)
  override def methodHandlesFoldArguments(target: Value, combiner: Value)(using site: Site, fixed: Fixed): Option[Value] =
    adapt(target): (o, h) =>
      nonNull(combiner): c =>
        val d = (h.tpe, typeOfHandles(c)) match
          case (Some(t), Some(ct)) => Some(if ct.returnType == VoidType then t else descriptor(t.parameterTypes.tail, t.returnType))
          case _ => None
        mayThrow(adapted(HandleKind.Fold, d)("$target" -> single(o), "$combiner" -> c), IllegalArgument)
  override def methodHandlesInvoker(tpe: Value, exact: Boolean)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onMethodType(tpe)(d => adapted(HandleKind.Invoker(exact), Some(descriptor(MethodHandleClass +: d.parameterTypes, d.returnType)))())(unknownObject))

  private def arrayHandle(arrayClass: Value, kind: HandleKind, tpe: ArrayType => MethodDescriptor)(using Site): Option[Value] =
    Some(typeArg(arrayClass):
      case at: ArrayType => adapted(kind, Some(tpe(at)))()
      case _ => throwClass(IllegalArgument))
  override def methodHandlesArrayElementGetter(arrayClass: Value)(using site: Site, fixed: Fixed): Option[Value] =
    arrayHandle(arrayClass, HandleKind.ArrayGet, at => descriptor(Seq(at, IntegerType), at.componentType))
  override def methodHandlesArrayElementSetter(arrayClass: Value)(using site: Site, fixed: Fixed): Option[Value] =
    arrayHandle(arrayClass, HandleKind.ArraySet, at => descriptor(Seq(at, IntegerType, at.componentType), VoidType))
  override def methodHandlesArrayLength(arrayClass: Value)(using site: Site, fixed: Fixed): Option[Value] =
    arrayHandle(arrayClass, HandleKind.ArrayLength, at => descriptor(Seq(at), IntegerType))
  override def methodHandlesArrayConstructor(arrayClass: Value)(using site: Site, fixed: Fixed): Option[Value] =
    arrayHandle(arrayClass, HandleKind.ArrayNew, at => descriptor(Seq(IntegerType), at))

  // -------------------------------------------------------------------------------------------------------------
  // lookups of members

  // method resolution: the class and its superclasses, then the superinterfaces (and Object for interfaces)
  private def resolveMethod(cls: ClassType, name: String, d: MethodDescriptor): Option[Method] =
    def inClasses(c: Option[ClassType]): Option[Method] = c.flatMap(project.classFile).flatMap: cf =>
      cf.findMethod(name, d).orElse(inClasses(cf.superclassType))
    def inInterfaces: Option[Method] =
      project.classHierarchy.allSuperinterfacetypes(cls, reflexive = true).iterator.flatMap(project.classFile)
        .flatMap(_.findMethod(name, d)).find(m => !m.isPrivate && !m.isStatic)
    inClasses(Some(cls)).orElse(inInterfaces).orElse(inClasses(Some(ClassType.Object)).filter(_.isPublic))

  private def findField(cls: ClassType, name: String, t: FieldType): Option[Field] =
    project.classFile(cls).flatMap: cf =>
      cf.fields.find(f => f.name == name && f.fieldType == t)
        .orElse(cf.interfaceTypes.iterator.flatMap(findField(_, name, t)).nextOption())
        .orElse(cf.superclassType.flatMap(findField(_, name, t)))

  // the alternatives of the arguments of find*: the lookup, the class, the name and the method type
  private def onMember(lookup: Value, refc: Value, name: Value, tpe: Value)(f: (Option[(ClassType, Int)], Type, String, MethodDescriptor) => Value)(using Site): Value =
    onLookup(lookup): l =>
      onClassOr(refc, unknownLookupResult): c =>
        onStringOr(name, unknownLookupResult): n =>
          onMethodType(tpe)(d => f(l, c, n, d))(unknownLookupResult)

  private def unknownLookupResult(using Site): Value =
    alternatives(Seq(() => unknownObject, () => throwClass(NoSuchMethod), () => throwClass(IllegalAccess)))

  private def asClass(t: Type): ClassType = t match
    case ct: ClassType => ct
    case _ => ClassType.Object

  private def isLibraryMember(m: ClassMember): Boolean = m match
    case m: Method => project.isLibraryType(m.classFile.thisType)
    case f: Field => project.isLibraryType(f.classFile.thisType)

  // the receiver type of the handle of an instance method (the lookup class, for a protected method of a superclass in
  // another package)
  private def receiverType(refc: ClassType, m: Method, lookup: Option[(ClassType, Int)]): ReferenceType = lookup match
    case Some((from, _)) if m.isProtected && m.classFile.thisType.packageName != from.packageName &&
      isSubtype(from, m.classFile.thisType) && isSubtype(from, refc) => from
    case _ => refc

  private def virtualMode(refc: ClassType): HandleMode =
    if project.classFile(refc).exists(_.isInterfaceDeclaration) then HandleMode.Interface else HandleMode.Virtual

  private def findVirtual(l: Option[(ClassType, Int)], c: Type, n: String, d: MethodDescriptor)(using Site): Value =
    if c == MethodHandleClass && (n == "invokeExact" || n == "invoke") then
      return adapted(HandleKind.Invoker(n == "invokeExact"), Some(descriptor(MethodHandleClass +: d.parameterTypes, d.returnType)))()
    val ct = asClass(c)
    resolveMethod(ct, n, d).filter(_.name != "<init>") match
      case None => throwClass(NoSuchMethod)
      case Some(m) if m.isStatic => throwClass(IllegalAccess)
      case Some(m) => accessChecked(l, ct, m, m.classFile.thisType)(methodHandle(m, virtualMode(ct), Some(receiverType(ct, m, l))))

  override def lookupFindVirtual(lookup: Value, refc: Value, name: Value, tpe: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onMember(lookup, refc, name, tpe)(findVirtual))

  override def lookupBind(lookup: Value, receiver: Value, name: Value, tpe: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(receiver): recv =>
      val r = ref(recv)
      onLookup(lookup): l =>
        onStringOr(name, unknownLookupResult): n =>
          onMethodTypeOr(tpe, unknownLookupResult): d =>
            alternatives(r.objects.toSeq.map(o => () =>
              val h = findVirtual(l, typeOf(o), n, d)
              alternatives(handles(h).map:
                // unlike bindTo, the handle has variable arity if the method has (as in ConcreteMethodHandleModel)
                case Some((ho, mh)) => () => insert(ho, mh.copy(varargs = false), 0, Seq(single(o)), varargs = mh.varargs)
                case None => () => unknownObject)) ++
              Option.when(r.unknown || r.arrays.nonEmpty)(() => unknownLookupResult)))

  override def lookupFindStatic(lookup: Value, refc: Value, name: Value, tpe: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onMember(lookup, refc, name, tpe): (l, c, n, d) =>
      val ct = asClass(c)
      val found = Iterator.iterate(Option(ct))(_.flatMap(project.classFile).flatMap(_.superclassType)).takeWhile(_.isDefined).flatten
        .flatMap(k => project.classFile(k).flatMap(_.findMethod(n, d)).filter(_ => k == ct || !project.classFile(k).exists(_.isInterfaceDeclaration))).nextOption()
        .orElse(resolveMethod(ct, n, d))
      found match
        case None => throwClass(NoSuchMethod)
        case Some(m) if !m.isStatic => throwClass(IllegalAccess)
        case Some(m) => accessChecked(l, ct, m, m.classFile.thisType)(methodHandle(m, HandleMode.Static, None)))

  // findSpecial and unreflectSpecial require private access to the special caller, which is the lookup class or a
  // subtype of the referenced interface (non-abstract methods of superinterfaces, MethodHandles.Lookup.checkSpecialCaller)
  private def specialHandle(l: Option[(ClassType, Int)], ct: ClassType, m: Method, specialCaller: Value)(using Site): Value =
    nonNull(specialCaller): sc =>
      onClassOr(sc, unknownLookupResult): callerType =>
        val caller = asClass(callerType)
        val superinterface = project.classFile(ct).exists(_.isInterfaceDeclaration) && isSubtype(caller, ct)
        val privateAccess: Option[Boolean] = l.map((from, modes) => (modes & PRIVATE) != 0 && (caller == from || superinterface))
        def handle: Value =
          if m.isStatic || !isSubtype(caller, m.classFile.thisType) then throwClass(IllegalAccess)
          else accessChecked(l, ct, m, m.classFile.thisType)(
            if m.isPrivate then memberHandle(HandleKind.Invoke(m, HandleMode.Virtual), descriptor(caller +: m.parameterTypes, m.returnType), m.isVarargs)
            else memberHandle(HandleKind.Invoke(m, HandleMode.Special(caller)), descriptor(caller +: m.parameterTypes, m.returnType), m.isVarargs))
        privateAccess match
          case Some(false) => throwClass(IllegalAccess)
          case Some(true) => handle
          case None => mayThrow(handle, IllegalAccess)

  override def lookupFindSpecial(lookup: Value, refc: Value, name: Value, tpe: Value, specialCaller: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onMember(lookup, refc, name, tpe): (l, c, n, d) =>
      val ct = asClass(c)
      if n == "<init>" then throwClass(NoSuchMethod)
      else resolveMethod(ct, n, d) match
        case None => throwClass(NoSuchMethod)
        case Some(m) => specialHandle(l, ct, m, specialCaller))

  override def lookupFindConstructor(lookup: Value, refc: Value, tpe: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onLookup(lookup): l =>
      onClassOr(refc, unknownLookupResult):
        case ct: ClassType =>
          onMethodTypeOr(tpe, unknownLookupResult): d =>
            (if d.returnType == VoidType then project.classFile(ct).flatMap(_.findMethod("<init>", d)) else None) match
              case None => throwClass(NoSuchMethod)
              case Some(m) =>
                accessChecked(l, ct, m, ct):
                  if m.classFile.isAbstract || m.classFile.isInterfaceDeclaration then throwClass(Instantiation)
                  else methodHandle(m, HandleMode.Constructor, None)
        case _ => throwClass(NoSuchMethod))

  private def findFieldHandle(lookup: Value, refc: Value, name: Value, tpe: Value, isStatic: Boolean, setter: Boolean)(using Site): Value =
    onLookup(lookup): l =>
      onClassOr(refc, unknownLookupResult): c =>
        onStringOr(name, unknownLookupResult): n =>
          onClassOr(tpe, unknownLookupResult): ft =>
            val ct = asClass(c)
            (if ft == VoidType then None else findField(ct, n, ft.asFieldType)) match
              case None => throwClass(NoSuchField)
              case Some(f) if f.isStatic != isStatic => throwClass(IllegalAccess)
              case Some(f) =>
                accessChecked(l, ct, f, f.classFile.thisType):
                  if setter && f.isFinal then throwClass(IllegalAccess) else fieldHandle(f, ct, setter)

  private def fieldHandle(f: Field, refc: ReferenceType, setter: Boolean)(using Site): Value =
    val t = f.fieldType
    if f.isStatic then
      if setter then memberHandle(HandleKind.PutField(f), descriptor(Seq(t), VoidType), false)
      else memberHandle(HandleKind.GetField(f), descriptor(Seq(), t), false)
    else if setter then memberHandle(HandleKind.PutField(f), descriptor(Seq(refc, t), VoidType), false)
    else memberHandle(HandleKind.GetField(f), descriptor(Seq(refc), t), false)

  // the constant handle of an ldc instruction: the handle of the member it refers to, as the corresponding lookup of the
  // class of the instruction finds it (None if the member cannot be resolved)
  def constantHandle(handle: org.opalj.br.MethodHandle)(using site: Site): Option[Value] =
    val caller = site match
      case Site.Instruction(m, _) => Some(m.classFile.thisType)
      case _ => None
    handle match
      case h: FieldAccessMethodHandle =>
        val setter = h.isInstanceOf[FieldWriteAccessMethodHandle]
        findField(h.declaringClassType, h.name, h.fieldType).map(f => fieldHandle(f, h.declaringClassType, setter))
      case NewInvokeSpecialMethodHandle(ct: ClassType, d) =>
        project.classFile(ct).flatMap(_.findMethod("<init>", d)).map(m => methodHandle(m, HandleMode.Constructor, None))
      case InvokeStaticMethodHandle(ct: ClassType, _, n, d) =>
        resolveMethod(ct, n, d).filter(_.isStatic).map(m => methodHandle(m, HandleMode.Static, None))
      case InvokeSpecialMethodHandle(ct: ClassType, _, n, d) =>
        (resolveMethod(ct, n, d).filter(m => !m.isStatic && m.name != "<init>"), caller) match
          case (Some(m), Some(c)) if m.isPrivate =>
            Some(memberHandle(HandleKind.Invoke(m, HandleMode.Virtual), descriptor(c +: m.parameterTypes, m.returnType), m.isVarargs))
          case (Some(m), Some(c)) =>
            Some(memberHandle(HandleKind.Invoke(m, HandleMode.Special(c)), descriptor(c +: m.parameterTypes, m.returnType), m.isVarargs))
          case _ => None
      case h: MethodCallMethodHandle => h.receiverType match
        case ct: ClassType => resolveMethod(ct, h.name, h.methodDescriptor).filter(m => !m.isStatic && m.name != "<init>")
          .map(m => methodHandle(m, virtualMode(ct), Some(receiverType(ct, m, caller.map(c => (c, PRIVATE))))))
        case _ => None
      case null => None

  override def lookupFindGetter(lookup: Value, refc: Value, name: Value, tpe: Value, isStatic: Boolean)(using site: Site, fixed: Fixed): Option[Value] =
    Some(findFieldHandle(lookup, refc, name, tpe, isStatic, setter = false))
  override def lookupFindSetter(lookup: Value, refc: Value, name: Value, tpe: Value, isStatic: Boolean)(using site: Site, fixed: Fixed): Option[Value] =
    Some(findFieldHandle(lookup, refc, name, tpe, isStatic, setter = true))

  // the reflected member of a java.lang.reflect object, and whether setAccessible(true) may have been called
  private def onReflected(v: Value)(f: (ClassMember, Option[Boolean]) => Value)(using Site): Value =
    onRefOr(v, unknownLookupResult, npe): o =>
      objectSite(o) match
        case Some(Site.ReflectiveMember(m)) =>
          val overridden = o.fields.get(FieldIdent(ClassType("java/lang/reflect/AccessibleObject"), "override", BooleanType))
            .map(a => store.read(a).getOrElse(topOf(BooleanType))) match
              case Some(Value.Int32(IntConst(b))) => Some(b != 0)
              case Some(_) => None
              case None => Some(false)
          f(m, overridden)
        case _ => unknownLookupResult

  private def unreflectChecked(l: Option[(ClassType, Int)], overridden: Option[Boolean], ct: ClassType, m: ClassMember)(f: => Value)(using Site): Value =
    overridden match
      case Some(true) => f
      case Some(false) => accessChecked(l, ct, m, ct)(f)
      case None => alternatives(Seq(() => f, () => accessChecked(l, ct, m, ct)(f)))

  override def lookupUnreflect(lookup: Value, method: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onLookup(lookup)(l => onReflected(method):
      case (m: Method, overridden) =>
        val ct = m.classFile.thisType
        unreflectChecked(l, overridden, ct, m)(
          if m.isStatic then methodHandle(m, HandleMode.Static, None)
          else methodHandle(m, virtualMode(ct), Some(receiverType(ct, m, l))))
      case _ => unknownLookupResult))
  override def lookupUnreflectSpecial(lookup: Value, method: Value, specialCaller: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onLookup(lookup)(l => onReflected(method):
      case (m: Method, _) => specialHandle(l, m.classFile.thisType, m, specialCaller)
      case _ => unknownLookupResult))
  override def lookupUnreflectConstructor(lookup: Value, constructor: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onLookup(lookup)(l => onReflected(constructor):
      case (m: Method, overridden) =>
        val ct = m.classFile.thisType
        unreflectChecked(l, overridden, ct, m)(
          if m.classFile.isAbstract then throwClass(Instantiation) else methodHandle(m, HandleMode.Constructor, None))
      case _ => unknownLookupResult))
  private def unreflectField(lookup: Value, field: Value, setter: Boolean)(using Site): Value =
    onLookup(lookup)(l => onReflected(field):
      case (f: Field, overridden) =>
        val ct = f.classFile.thisType
        def handle = unreflectChecked(l, overridden, ct, f)(fieldHandle(f, ct, setter))
        // a setter of a final field requires setAccessible(true), and the field must not be static
        if setter && f.isFinal then
          if f.isStatic || overridden.contains(false) then throwClass(IllegalAccess)
          else if overridden.contains(true) then handle
          else mayThrow(handle, IllegalAccess)
        else handle
      case _ => unknownLookupResult)
  override def lookupUnreflectGetter(lookup: Value, field: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(unreflectField(lookup, field, setter = false))
  override def lookupUnreflectSetter(lookup: Value, field: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(unreflectField(lookup, field, setter = true))

  override def lookupFindClass(lookup: Value, name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(lookup)(_ => mayThrow(reflection.classOfName(name), IllegalAccess)))

  // the handle of a native function (Linker.downcallHandle), of an unknown type. The linker checks the function
  // descriptor and the options (IllegalArgumentException) and may be restricted (IllegalCallerException).
  def nativeHandle(using Site): Value =
    mayThrow(handleObject(HandleKind.Native, None), IllegalArgument, ClassType("java/lang/IllegalCallerException"))

  // the methods of Linker that create handles of native functions, also of the classes of the JDK that implement it
  // (the linker of Linker.nativeLinker is a view of such a class, e.g., SysVx64Linker, see LibraryAllocations)
  def isDowncall(declaring: ClassType, name: String): Boolean =
    name == "downcallHandle" && project.classHierarchy.isSubtypeOf(declaring, LinkerClass)
  private val LinkerClass = ClassType("java/lang/foreign/Linker")

  override def methodHandlesPrivateLookupIn(targetClass: Value, caller: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onLookup(caller): l =>
      onClassOr(targetClass, alternatives(Seq(() => unknownObject, () => throwClass(IllegalAccess), () => throwClass(IllegalArgument)))):
        case ct: ClassType =>
          val full = lookupObject(ct, PUBLIC | PRIVATE | PROTECTED | PACKAGE | MODULE)
          l match
            case Some((_, modes)) => if (modes & MODULE) == 0 then throwClass(IllegalAccess) else full
            case None => mayThrow(full, IllegalAccess)
        case _ => throwClass(IllegalArgument))

  // -------------------------------------------------------------------------------------------------------------
  // call sites

  private def constantCallSite(target: Value)(using site: Site): Value =
    val cs = createObject(ConstantCallSiteClass)
    ref(cs).objects.foreach(o => o.fields.get(FieldIdent(CallSiteClass, "target", MethodHandleClass)).foreach(store.write(_, target)))
    cs

  private def callSiteTarget(callSite: Value)(using Site): Value =
    onRefOr(callSite, unknownResult(MethodHandleClass), npe): o =>
      o.fields.get(FieldIdent(CallSiteClass, "target", MethodHandleClass)) match
        case Some(a) if o.cls.thisType == ConstantCallSiteClass && objectSite(o).exists(!isProgramSite(_)) =>
          store.read(a).getOrElse(unknownObject)
        case _ => unknownResult(MethodHandleClass)

  // call sites that the program allocates (with new ConstantCallSite(...)) have targets that the analysis does not
  // know, since it does not analyze the constructors of the JDK
  private def isProgramSite(s: Site): Boolean = s.base match
    case Site.Instruction(m, _) => !project.isLibraryType(m.classFile.thisType) && !modeledCallSites.contains(s)
    case _ => false

  private val modeledCallSites = mutable.Set[Site]()

  // LambdaMetafactory.metafactory: a call site of a factory of instances of the functional interface (the return type
  // of the factory type). The checks of the implementation (AbstractValidatingLambdaMetafactory) are approximated:
  // the metafactory may throw a LambdaConversionException unless the types match exactly.
  private def metafactory(caller: Value, name: Value, factoryType: Value, samType: Value, implementation: Value, dynamicType: Value)(using site: Site): Value =
    nonNull(caller)(_ => nonNull(implementation): impl =>
      onStringOr(name, alternatives(Seq(() => unknownObject, () => throwClass(LambdaConversion)))): n =>
        onMethodTypeOr(factoryType, alternatives(Seq(() => unknownObject, () => throwClass(LambdaConversion)))): ft =>
          onMethodTypeOr(samType, alternatives(Seq(() => unknownObject, () => throwClass(LambdaConversion)))): sam =>
            onMethodTypeOr(dynamicType, alternatives(Seq(() => unknownObject, () => throwClass(LambdaConversion)))): dyn =>
              ft.returnType match
                case iface: ClassType if project.classFile(iface).exists(_.isInterfaceDeclaration) =>
                  modeledCallSites += site
                  val factory = adapted(HandleKind.LambdaFactory(iface, n, sam), Some(ft))("$impl" -> impl,
                    "$dynamic" -> methodTypeObject(dyn))
                  val exactTypes = typeOfHandles(impl).exists(t => t.parameterTypes == ft.parameterTypes ++ dyn.parameterTypes &&
                    t.returnType == dyn.returnType) && sam.parametersCount == dyn.parametersCount
                  val cs = constantCallSite(factory)
                  if exactTypes then cs else mayThrow(cs, LambdaConversion)
                case _ => throwClass(LambdaConversion))

  override def lambdaMetafactory(caller: Value, interfaceMethodName: Value, factoryType: Value, interfaceMethodType: Value, implementation: Value, dynamicMethodType: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(metafactory(caller, interfaceMethodName, factoryType, interfaceMethodType, implementation, dynamicMethodType))

  // altMetafactory: the arguments are the interface method type, the implementation, the dynamic type and the flags
  // (the marker interfaces and bridges are not modeled: the instances only implement the functional interface)
  override def lambdaAltMetafactory(caller: Value, interfaceMethodName: Value, factoryType: Value, args: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val elements = ref(args).arrays.toSeq.map(a => store.read(a.elements).getOrElse(unknownObject))
      .reduceOption((a, b) => alternatives(Seq(() => a, () => b)))
    Some(elements match
      case Some(e) =>
        val types = Value.ReferenceValue(AbstractReference(ref(e).objects.filter(o => methodTypeOf(o).isDefined), Set(), false, false))
        val impls = Value.ReferenceValue(AbstractReference(ref(e).objects.filter(o => handleOf(o).isDefined), Set(), false, ref(e).unknown))
        if ref(types).objects.isEmpty || (ref(impls).objects.isEmpty && !ref(impls).unknown) then alternatives(Seq(() => unknownObject, () => throwClass(LambdaConversion)))
        else alternatives(Seq(() => metafactory(caller, interfaceMethodName, factoryType, types, impls, types), () => throwClass(LambdaConversion)))
      case None => alternatives(Seq(() => unknownObject, () => throwClass(LambdaConversion))))

  // StringConcatFactory: a call site of a concatenation of the arguments (the recipe and the constants are not
  // tracked, the result is an unknown string); the concatenation calls toString of the objects of the program
  private def concatCallSite(lookup: Value, name: Value, concatType: Value)(using site: Site): Value =
    nonNull(lookup)(_ => nonNull(name)(_ => onMethodTypeOr(concatType, alternatives(Seq(() => unknownObject, () => throwClass(StringConcat)))): d =>
      if d.returnType != ClassType.String then throwClass(StringConcat)
      else
        modeledCallSites += site
        mayThrow(constantCallSite(adapted(HandleKind.Concat, Some(d))()), StringConcat)))

  private val StringConcat = ClassType("java/lang/invoke/StringConcatException")

  override def stringConcatFactoryMakeConcat(lookup: Value, name: Value, concatType: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(concatCallSite(lookup, name, concatType))
  override def stringConcatFactoryMakeConcatWithConstants(lookup: Value, name: Value, concatType: Value, recipe: Value, constants: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(recipe)(_ => concatCallSite(lookup, name, concatType)))

  // the call of the interface method on an instance of a lambda: the implementation is called with the captured values
  // and the arguments, converted from the dynamic type to the type of the implementation
  override def invoke(mth: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    invokeLambda(mth, args).orElse(super.invoke(mth, args))

  private def lambdaOf(o: AbstractObject): Option[ViewKind.Lambda] = objectSite(o) match
    case Some(Site.LibraryView(l: ViewKind.Lambda, _)) => Some(l)
    case _ => None

  private def invokeLambda(mth: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    if mth.isStatic || mth.isConstructor || args.isEmpty then return None
    args.head match
      case Value.ReferenceValue(r) if r.objects.size == 1 && r.arrays.isEmpty && !r.unknown =>
        val o = r.objects.head
        lambdaOf(o).filter(l => l.name == mth.name && l.descriptor == mth.descriptor).map: l =>
          val impl = field(o, "$impl")
          val captured = (0 until 16).map(i => store.read(fieldAddr(o, s"$$captured$i"))).takeWhile(!_.isInstanceOf[sturdy.data.JOptionA.None[?]])
            .map:
              case sturdy.data.JOptionA.Some(x) => x
              case sturdy.data.JOptionA.NoneSome(x) => x
              case _ => Value.TopValue
          // the instance checks the arguments against the dynamic (instantiated) method type with casts, which throw
          // a ClassCastException for arguments of the erased type of the interface method that are not instances of
          // the instantiated types (InnerClassLambdaMetafactory)
          val (dynamicArgs, argTypes) = methodTypes(field(o, "$dynamic")) match
            case Some(Seq(dyn)) if dyn.parametersCount == mth.descriptor.parametersCount =>
              (args.tail.lazyZip(mth.parameterTypes).lazyZip(dyn.parameterTypes).map(convert), dyn.parameterTypes)
            case _ => (args.tail, mth.parameterTypes)
          val callArgs = captured ++ dynamicArgs
          val result = alternatives(handles(impl).map:
            case Some((ho, h)) => () => h.tpe match
              case Some(t) =>
                val from = captured.map(valueType).zip(t.parameterTypes).map((_, p) => p) ++ argTypes
                val converted = callArgs.lazyZip(from).lazyZip(t.parameterTypes).map((v, f, p) => if f == p then v else convertExplicit(false)(v, f, p))
                convert(call(ho, h, converted), t.returnType, mth.returnType)
              case None => fit(call(ho, h, callArgs), mth.returnType)
            case None => () => invokeUnknown(callArgs.map(valueType), mth.returnType, callArgs, false))
          if mth.returnType == VoidType then Value.Void else result
      case _ => None
