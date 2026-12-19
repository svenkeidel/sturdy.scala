package sturdy.language.bytecode.analyses

import org.opalj.br.*
import sturdy.data.MayJoin.WithJoin
import sturdy.effect.failure.Failure
import sturdy.language.bytecode.abstractions.{FieldIdent, Site, StringPattern, getIdent}
import sturdy.language.bytecode.algorithms.java6.selectVirtualMethod
import sturdy.language.bytecode.generic.{ReflectionLookup, ReflectionModels}
import sturdy.language.bytecode.generic.ReflectionLookup.*
import org.opalj.br.analyses.Project

import java.net.URL

// Models of the reflection API (java.lang.Class, java.lang.reflect) and of boxing for the constant analysis: the abstract
// instance of the interface generic.ReflectionModels, whose operations the concrete interpreter implements in
// ReflectionModel. The operations that the analysis does not model (the natives that the JDK methods call, e.g.,
// Class.forName0) have their default (None).
//
// The analysis does not analyze the JDK, so without these models every reflective operation would return an unknown
// value, and reflective invocations would neither execute the invoked method nor have its side effects or exceptions.
//
// Abstractions:
// - every type has a single abstract class object, allocated at the site Site.ClassObject(type). Class literals,
//   getClass, Class.forName with a known name and the TYPE fields of the wrapper classes yield these objects, so the
//   analysis knows which type a class object represents and decides comparisons of class objects.
// - every class member has a single abstract java.lang.reflect object (Method, Constructor or Field), allocated at the
//   site Site.ReflectiveMember(member). Its `override` flag (setAccessible) is a field of the abstract object.
// - the boxes of the primitive values that are cached by valueOf (Integer.valueOf(1), Boolean.valueOf(true), ...) are
//   allocated at the site Site.BoxedConstant(type, value), other boxes at the site Site.Box(site of the valueOf call).
//   The boxes of unknown values are allocated at Site.Box as well, although they may be cached objects (the analysis
//   does not decide reference comparisons of boxes). Only these
//   boxes are unboxed precisely: the fields of objects allocated by `new Integer(...)` are not initialized by the
//   analysis, since it does not analyze the constructors of the JDK.
//
// The names of classes and members are the contents of strings (string literals and computed strings, see
// AbstractJDKModels). A name that is known exactly is looked up exactly. A name that is only known by a prefix/suffix
// pattern (e.g., `Class.forName("com.example.plugins." + name)`) resolves to every class of the project, or every
// member of the class, whose name the pattern describes, or fails (ClassNotFoundException, NoSuchMethodException,
// NoSuchFieldException) for a name of no class or member. A pattern of a class name that describes more than
// MaxPatternClasses classes (e.g., only the prefix "java.") is treated like an unknown name, as are names that may
// be the names of array classes (descriptors such as "[Lcom.example.Plugin;").
//
// The lookups (getMethod, getDeclaredField, ...) are exact if the class and the name are known; since the analysis
// summarizes all elements of an array (and joins them with the default value null), the parameter types of
// getMethod(name, types...) only exclude methods, and the lookup may fail if more than zero parameter types are given.
// Reflective invocations invoke the reflected methods with the same checks as the JVM (access, receiver, number and
// types of the arguments) and wrap their exceptions in InvocationTargetExceptions.
//
// Operations on reflective objects that are unknown to the analysis (e.g., a Method returned by a library method or a
// class loaded by an unknown name) return an unknown value and may throw any exception. As for other library methods,
// their side effects on the analyzed program (e.g., the invoked method or static initializer) are not analyzed.
class AbstractReflectionModel(interp: AbstractInterpreter.Instance) extends ReflectionModels[AbstractInterpreter.Value](interp.project):
  import AbstractInterpreter.*
  import interp.{arrayOps, catchThrown, createArray, createObject, createThrowable, ensureInitialization, makeStringObj, objAlloc, objectOps, project, readStaticField, store, throwClassWithMessage, throwValue, writeStaticField}

  private type Fixed = interp.Fixed

  private given WithJoin[Value] = interp.jvV
  private given WithJoin[Unit] = interp.joinUnit
  private given Failure = interp.failure
  private given Project[URL] = interp.project

  private val Override = FieldIdent(AccessibleObjectClass, "override", BooleanType)
  private val InvocationTarget = FieldIdent(InvocationTargetException, "target", ClassType.Throwable)
  private val SimpleName = FieldIdent(ClassType.Class, "simpleName", ClassType.String)

  private def throwClass(c: ClassType)(using site: Site): Nothing = interp.throwClass(site)(c)

  private def npe(using Site): Nothing = throwClass(ClassType.NullPointerException)

  private def iae(using Site): Nothing = throwClass(IllegalArgumentException)

  private def classObject(t: Type)(using Site): Value = interp.classObject(t)

  // the method that is passed to the initialization of classes (it only identifies the cause of the initialization)
  private lazy val initializingMethod: Method =
    project.classFile(ClassType.Class).get.findMethod("forName", MethodDescriptor("(Ljava/lang/String;)Ljava/lang/Class;")).get

  // -------------------------------------------------------------------------------------------------------------
  // values

  private def ref(v: Value): RefValue = v.asRef

  private def bool(b: Boolean): Value = Value.Int32(int32(if b then 1 else 0))

  private def int(i: Int): Value = Value.Int32(int32(i))

  private val nullValue: Value = Value.ReferenceValue(nullRef)

  private def unknownObject: Value = Value.ReferenceValue(topRef.copy(maybeNull = false))

  private def join(v1: Value, v2: Value): Value = joinAll(Seq(() => v1, () => v2))

  // joins the results and effects of the alternatives
  private def alternatives(alts: Seq[() => Value]): Value = joinAll(alts)

  private def mayThrow(v: => Value, c: ClassType)(using Site): Value = alternatives(Seq(() => v, () => throwClass(c)))

  // the result of an operation on an object that is unknown to the analysis: any value of the type, or any exception
  private def unknownResult(t: Type)(using Site): Value =
    alternatives(Seq(() => withOrigin("result of reflection on an unknown object")(topOf(t)), () => throwValue(unknownObject)))

  // a decision of three-valued logic
  private def decide(b: Option[Boolean])(ifTrue: => Value)(ifFalse: => Value): Value = b match
    case Some(true) => ifTrue
    case Some(false) => ifFalse
    case None => alternatives(Seq(() => ifTrue, () => ifFalse))

  // the alternatives of an operation on a reference: one for each abstract object and array, and for unknown objects and null
  private def onRef(v: Value)(obj: AbstractObject => Value)(arr: AbstractArray => Value)(unknown: => Value)(isNull: => Value): Value =
    val r = ref(v)
    val alts = r.objects.toSeq.map(o => () => obj(o)) ++ r.arrays.toSeq.map(a => () => arr(a)) ++
      Option.when(r.unknown)(() => unknown) ++ Option.when(r.maybeNull)(() => isNull)
    if alts.isEmpty then unknown else alternatives(alts)

  // an operation on a reflective object (a class object or a java.lang.reflect object): the operation is applied to
  // the objects that the analysis knows, unknown objects yield unknownResult(resultType), null a NullPointerException
  private def onReflective[A](v: Value, resultType: Type)(known: AbstractObject => Option[A])(f: (AbstractObject, A) => Value)(using Site): Value =
    onRef(v)(o => known(o).map(f(o, _)).getOrElse(unknownResult(resultType)))(_ => unknownResult(resultType))(unknownResult(resultType))(npe)

  private def onClass(v: Value, resultType: Type)(f: Type => Value)(using Site): Value =
    onReflective(v, resultType)(classObjectType)((_, t) => f(t))

  // the result of a method of Class that returns a boolean. Booleans are abstracted by the unit domain (see
  // abstractions.Numbers), which cannot represent a decision, so the classes are not inspected: the outcomes are those
  // of onClass without a fork per class object. The class objects yield `known` (the unknown boolean by default),
  // other objects, arrays and unknown objects yield unknownResult, and null a NullPointerException.
  private def classBool(v: Value)(known: => Value = Value.Int32(topI32))(using Site): Value =
    reflectiveUnit(v, BooleanType)(classObjectType(_).isDefined)(known)

  // the result of a reflective operation whose result type is abstracted by a unit domain (booleans and numbers, see
  // abstractions.Numbers): the reflective objects are not inspected, the outcomes are those of onReflective without a
  // fork per object. The objects for which `isKnown` holds yield `known` (the unit value of the result type by
  // default), other objects, arrays and unknown objects yield unknownResult, and null a NullPointerException.
  private def reflectiveUnit(v: Value, resultType: Type)(isKnown: AbstractObject => Boolean)(known: => Value = topOf(resultType))(using Site): Value =
    val r = ref(v)
    val alts = Option.when(r.objects.exists(isKnown))(() => known) ++
      Option.when(r.unknown || r.arrays.nonEmpty || r.objects.exists(!isKnown(_)))(() => unknownResult(resultType)) ++
      Option.when(r.maybeNull)(() => npe)
    if alts.isEmpty then unknownResult(resultType) else alternatives(alts.toSeq)

  private def member(o: AbstractObject): Option[ClassMember] = objectSite(o) match
    case Some(Site.ReflectiveMember(m)) => Some(m)
    case _ => None

  private def onMethod(v: Value, resultType: Type)(f: (AbstractObject, Method) => Value)(using Site): Value =
    onReflective(v, resultType)(o => member(o).collect { case m: Method => m })(f)

  private def onField(v: Value, resultType: Type)(f: (AbstractObject, Field) => Value)(using Site): Value =
    onReflective(v, resultType)(o => member(o).collect { case f: Field => f })(f)

  private def readField(o: AbstractObject, field: FieldIdent): Value =
    o.fields.get(field).map(a => store.read(a).getOrElse(topOf(field.fieldType))).getOrElse(topOf(field.fieldType))

  private def writeField(o: AbstractObject, field: FieldIdent, v: Value): Unit =
    o.fields.get(field).foreach(store.write(_, v))

  private def isSubtype(sub: ReferenceType, sup: ReferenceType): Boolean = project.classHierarchy.isSubtypeOf(sub, sup)

  private def isSubtype(sub: Type, sup: Type): Boolean = (sub, sup) match
    case (s: ReferenceType, t: ReferenceType) => isSubtype(s, t)
    case _ => sub == sup

  private def typeOf(o: AbstractObject): ReferenceType = o.cls.thisType

  // the class of the method that executes the reflective operation
  private def callerClass(using site: Site): Option[ClassType] = site match
    case Site.Instruction(m, _) => Some(m.classFile.thisType)
    case _ => None

  private def classFile(t: Type): Option[ClassFile] = t match
    case ct: ClassType => project.classFile(ct)
    case _ => None

  // -------------------------------------------------------------------------------------------------------------
  // boxing

  private def constant(v: Value): Option[AnyVal] = v match
    case Value.Int32(IntConst(i)) => Some(i)
    case Value.Int64(LongConst(l)) => Some(l)
    case Value.Float32(FloatConst(f)) => Some(f)
    case Value.Float64(DoubleConst(d)) => Some(d)
    case _ => None

  // the values whose boxes are cached by valueOf (with the default size of the integer cache)
  private def isCached(t: BaseType, value: Long): Boolean = t match
    case BooleanType | ByteType => true
    case CharType => 0 <= value && value <= 127
    case ShortType | IntegerType | LongType => -128 <= value && value <= 127
    case _ => false

  // the box of a primitive value (valueOf)
  def box(t: Type, v: Value)(using site: Site): Value = t match
    case bt: BaseType =>
      // the box of an unknown value (the numbers are unit values, abstractions.Numbers) is allocated at the call site,
      // although it may be a cached object: reference comparisons of boxes are not decided (the results of comparisons
      // are unit values as well), and its class is the final wrapper class
      val s = (bt, constant(v)) match
        case (_, Some(c: Int)) if isCached(bt, c) => Site.BoxedConstant(bt, c)
        case (_, Some(c: Long)) if isCached(bt, c) => Site.BoxedConstant(bt, c)
        case _ => Site.Box(site)
      val wrapper = wrapperTypes(bt)
      val field = FieldIdent(wrapper, "value", bt)
      objectOps.makeObject(objAlloc(s), project.classFile(wrapper).get, Seq((v, Site.FieldInitialization(s, field), field)))
    case VoidType => nullValue
    case _ => v

  // the type and value of a box, the value is unknown if the box was not created by `box`
  private def unbox(o: AbstractObject): Option[(BaseType, Value)] =
    unwrappedTypes.get(o.cls.thisType).map: bt =>
      objectSite(o) match
        case Some(Site.BoxedConstant(_, _) | Site.Box(_)) => bt -> readField(o, FieldIdent(o.cls.thisType, "value", bt))
        case _ => bt -> topOf(bt)

  // the conversion of a primitive value to another primitive type (as done by the xxxValue methods of the wrappers)
  private def convert(v: Value, to: BaseType): Value =
    val number: Option[java.lang.Number] = constant(v).map:
      case i: Int => Int.box(i)
      case l: Long => Long.box(l)
      case f: Float => Float.box(f)
      case d: Double => Double.box(d)
      case other => throw IllegalStateException(s"unexpected constant $other")
    number match
      case None => topOf(to)
      case Some(n) => to match
        case BooleanType => v
        case ByteType => int(n.byteValue)
        case CharType => int(n.intValue.toChar.toInt)
        case ShortType => int(n.shortValue)
        case IntegerType => int(n.intValue)
        case LongType => Value.Int64(int64(n.longValue))
        case FloatType => Value.Float32(float32(n.floatValue))
        case DoubleType => Value.Float64(float64(n.doubleValue))

  // the conversion of an argument of a reflective operation (an element of the Object[] of Method.invoke, or the
  // value of Field.set) to the parameter type: None if the conversion definitely fails, and whether it may fail
  private case class Converted(value: Option[Value], mayFail: Boolean)

  private def convertArg(t: Type, v: Value): Converted =
    val r = ref(v)
    t match
      case bt: BaseType =>
        val unboxed = r.objects.toSeq.map(o => unbox(o).filter((src, _) => isWidening(src, bt)).map((_, value) => convert(value, bt)))
        val values = unboxed.flatten ++ Option.when(r.unknown)(topOf(bt))
        Converted(values.reduceOption(join), unboxed.exists(_.isEmpty) || r.arrays.nonEmpty || r.mayBeNull)
      case rt: ReferenceType =>
        // the method only gets the objects and arrays of the parameter type; the others throw
        val objects = r.objects.filter(o => isSubtype(typeOf(o), rt))
        val arrays = r.arrays.filter(a => isSubtype(a.arrayType, rt))
        val mayFail = r.unknown || objects.size < r.objects.size || arrays.size < r.arrays.size
        val maySucceed = r.mayBeNull || r.unknown || objects.nonEmpty || arrays.nonEmpty
        Converted(Option.when(maySucceed)(Value.ReferenceValue(r.copy(objects = objects, arrays = arrays))), mayFail)
      case _ => Converted(None, true)

  // calls f with the converted arguments, or throws an IllegalArgumentException
  private def withConverted(converted: Seq[Converted], mayFail: Boolean)(f: Seq[Value] => Value)(using Site): Value =
    if converted.exists(_.value.isEmpty) then iae
    else if mayFail || converted.exists(_.mayFail) then mayThrow(f(converted.map(_.value.get)), IllegalArgumentException)
    else f(converted.map(_.value.get))

  // the arguments of a reflective invocation, given as Object[]
  private def withArguments(m: Method, argsArray: Value)(f: Seq[Value] => Value)(using Site): Value =
    val params = m.parameterTypes
    onRef(argsArray)(_ => iae) { a =>
      val element = store.read(a.elements).getOrElse(elementTop(a))
      a.knownLength match
        case Some(n) if n != params.size => iae
        case Some(_) => withConverted(params.map(convertArg(_, element)), false)(f)
        case _ => withConverted(params.map(convertArg(_, element)), true)(f)
    } (withConverted(params.map(p => Converted(Some(topOf(p)), true)), true)(f)) {
      // a null array is an empty argument list
      if params.isEmpty then f(Seq()) else iae
    }

  // -------------------------------------------------------------------------------------------------------------
  // reflective objects

  private def memberObject(m: ClassMember)(using Site): Value =
    val cls = m match
      case _: Field => FieldClass
      case m: Method if m.isConstructor => ConstructorClass
      case _ => MethodClass
    createObject(cls)(using Site.ReflectiveMember(m))

  // an array of reflective objects, allocated at the call site
  private def objectArray(componentType: ClassType, elements: Seq[Value])(using site: Site): Value =
    val default = elements.reduceOption(join).getOrElse(nullValue)
    interp.makeArrayOfLength(site)(interp.arrayAlloc(site), default, ArrayType(componentType), Some(elements.size))

  // the access check of reflective operations, unless setAccessible(true) was called
  private def accessChecked(o: AbstractObject, m: Method | Field)(f: => Value)(using Site): Value =
    if callerClass.forall(mayAccess(_, m)) then f
    else readField(o, Override) match
      case Value.Int32(IntConst(0)) => throwClass(IllegalAccessException)
      case Value.Int32(IntConst(_)) => f
      case _ => mayThrow(f, IllegalAccessException)

  // -------------------------------------------------------------------------------------------------------------
  // classes

  // the maximal number of classes that the pattern of a class name resolves to
  val MaxPatternClasses = 64

  // the binary names of the classes of the project (the names that Class.forName loads)
  private lazy val classNames: Seq[(String, ClassType)] =
    project.allClassFiles.iterator.map(cf => cf.thisType.toJava -> cf.thisType).toSeq.sortBy(_._1)

  private val classesByPattern = scala.collection.mutable.HashMap[StringPattern, Option[Seq[ClassType]]]()

  // the classes whose names the pattern describes, None if there are more than MaxPatternClasses
  private def classesMatching(p: StringPattern): Option[Seq[ClassType]] =
    classesByPattern.getOrElseUpdate(p, {
      val matching = classNames.iterator.filter((n, _) => p.contains(n)).map(_._2).take(MaxPatternClasses + 1).toSeq
      Option.when(matching.size <= MaxPatternClasses)(matching) })

  // whether the pattern may describe the name of an array class, a descriptor such as [I or [Ljava.lang.String;
  private def mayNameArray(p: StringPattern): Boolean =
    (p.prefix.isEmpty || p.prefix.startsWith("[")) && (p.suffix.isEmpty || p.suffix.endsWith(";") || p.suffix.matches("\\[*[BCDFIJSZ]"))

  // the alternatives for the contents of a name: f for each name that is known exactly, and pattern for each pattern;
  // null throws a NullPointerException, names whose content is unknown yield unknownResult(resultType)
  private def onNames(nameV: Value, resultType: Type)(f: String => Value)(pattern: StringPattern => Value)(using Site): Value =
    val r = ref(nameV)
    if r.isDefinitelyNull then npe
    else stringPatterns(r.copy(maybeNull = false)) match
      case Some(patterns) if patterns.nonEmpty =>
        alternatives(patterns.map:
          case StringPattern.Exact(n) => () => f(n)
          case p => () => pattern(p)
        ++ Option.when(r.maybeNull)(() => npe))
      case _ => unknownResult(resultType)

  private def forName(nameV: Value, initialize: Option[Boolean])(using site: Site, fixed: Fixed): Value =
    def forType(t: ReferenceType): Value = decide(initialize)(initialized(t))(classObject(t))
    def forKnownName(name: String): Value = typeForName(name) match
      case None => throwClassWithMessage(ClassNotFoundException, name)
      case Some(t) => forType(t)
    // the name may be one of several strings (e.g., chosen by a condition or read from a collection), and strings that
    // are only known by a pattern
    onNames(nameV, ClassType.Class)(forKnownName): p =>
      classesMatching(p) match
        case Some(classes) =>
          alternatives(classes.map(c => () => forType(c)) ++ Seq(() => throwClass(ClassNotFoundException)) ++
            Option.when(mayNameArray(p))(() => unknownResult(ClassType.Class)))
        case None => unknownResult(ClassType.Class)

  private def initialized(t: ReferenceType)(using site: Site, fixed: Fixed): Value =
    t match
      case ct: ClassType => ensureInitialization(initializingMethod)(ct)
      case _ => ()
    classObject(t)

  // the parameter types given to getMethod and its siblings: the possible types of the elements and the length of the
  // array (None if unknown), or None if the array is unknown
  private def parameterTypes(v: Value): Seq[Option[(Option[Set[Type]], Option[Int])]] =
    val r = ref(v)
    r.arrays.toSeq.map: a =>
      val element = ref(store.read(a.elements).getOrElse(elementTop(a)))
      val types = Option.when(!element.unknown && element.arrays.isEmpty && element.objects.forall(classObjectType(_).isDefined))(element.objects.flatMap(classObjectType))
      Some((types, a.knownLength))
    ++ Option.when(r.maybeNull)(Some((Some(Set()), Some(0)))) ++ Option.when(r.unknown)(None)

  // the lookup of a method or constructor by name and parameter types among the candidates
  private def lookupMethod(candidates: Seq[Method], name: String, paramsV: Value)(using Site): Value =
    val named = candidates.filter(_.name == name)
    val alts = parameterTypes(paramsV).map:
      case None => () => if named.isEmpty then throwClass(NoSuchMethodException) else mayThrow(named.map(memberObject).reduce(join), NoSuchMethodException)
      case Some((types, length)) =>
        val matching = named.filter(m => length.forall(_ == m.parameterTypes.size) && types.forall(ts => m.parameterTypes.forall(ts.contains)))
        // methods with more than one parameter may be found or not, since the element types are summarized
        val exact = length.contains(0)
        val found = if exact then ReflectionLookup.selectMethod(matching, name, Seq()).toSeq else matching
        () =>
          if found.isEmpty then throwClass(NoSuchMethodException)
          else if exact then memberObject(found.head)
          else mayThrow(found.map(memberObject).reduce(join), NoSuchMethodException)
    if alts.isEmpty then unknownResult(MethodClass) else alternatives(alts)

  // the alternatives for the name of a member: f for the names that are known exactly, and for the names of the
  // candidates that a pattern describes; a name that only a pattern describes may be the name of no candidate
  private def withName(nameV: Value, resultType: Type, candidates: => Seq[String], missing: ClassType)(f: String => Value)(using Site): Value =
    onNames(nameV, resultType)(f): p =>
      alternatives(candidates.distinct.filter(p.contains).map(n => () => f(n)) :+ (() => throwClass(missing)))

  // whether an object of the type is an instance of the class (Class.isInstance and Class.cast)
  // isNull is the result for null
  private def isInstance(cls: Type, v: Value, isNull: Boolean): Option[Boolean] =
    val r = ref(v)
    val decisions = r.objects.map(o => isSubtype(typeOf(o), cls)) ++ r.arrays.map(a => isSubtype(a.arrayType, cls)) ++
      (if r.unknown then Set(true, false) else Set()) ++ (if r.maybeNull then Set(isNull) else Set())
    if decisions.isEmpty then None
    else if decisions == Set(true) then Some(true)
    else if decisions == Set(false) then Some(false)
    else None

  private def members(cls: Value, resultComponent: ClassType)(f: Type => Seq[ClassMember])(using Site): Option[Value] =
    Some(onClass(cls, ArrayType(resultComponent))(t => objectArray(resultComponent, f(t).map(memberObject))))

  private def declared(t: Type)(f: ClassFile => Seq[ClassMember]): Seq[ClassMember] = classFile(t).toSeq.flatMap(f)

  override def classForName(name: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(forName(name, Some(true)))
  // the class of the name, as Class.forName, without initializing it (Lookup.findClass)
  def classOfName(name: Value)(using site: Site, fixed: Fixed): Value = forName(name, Some(false))
  override def classForName(name: Value, initialize: Value, loader: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(forName(name, initialize match
      case Value.Int32(IntConst(b)) => Some(b != 0)
      case _ => None))
  // ClassLoader.loadClass(String) finds the class by its name, as Class.forName, without initializing it. The analysis
  // has a single class namespace (as the concrete interpreter, whose findLoadedClass0 finds every class of the project).
  // A class loader of the program may also find the class with its own findClass (ClassLoader.loadClass calls it when
  // the parents do not find the class): it is called on the loaders of the program as an alternative
  override def classLoaderLoadClass(loader: Value, name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val programLoaders = ref(loader).objects.toSeq.filter(o => !project.isLibraryType(o.cls.thisType))
    val findClass = project.classFile(ClassType("java/lang/ClassLoader")).get.findMethod("findClass", MethodDescriptor("(Ljava/lang/String;)Ljava/lang/Class;"))
    Some(alternatives((() => forName(name, Some(false))) +: (for
      o <- programLoaders
      m <- findClass.toSeq
    yield () => interp.invoke(selectVirtualMethod(m, o.cls)(using interp.throwClass(site)), Seq(Value.ReferenceValue(objectRef(o)), name)))))
  // Class.getClassLoader: one view of ClassLoader for all classes (the analysis has a single class namespace), whose
  // getResource, getResourceAsStream and loadClass find the resources and classes of the program, or null (the
  // classes of the JDK, and the concrete interpreter, which has no class loaders). The view is of the abstract class
  // ClassLoader, so its methods are those of ClassLoader, which have models (the loaders of the JDK override some of
  // them, e.g., URLClassLoader.getResourceAsStream in Java 8)
  override def classGetClassLoader(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onRef(cls)(_ => loader(nullable = true))(_ => loader(nullable = true))(loader(nullable = true))(npe))
  // the context class loader of a thread is the same loader (or null); the system class loader is not null
  override def threadGetContextClassLoader(thread: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onRef(thread)(_ => loader(nullable = true))(_ => loader(nullable = true))(loader(nullable = true))(npe))
  override def classLoaderGetSystemClassLoader()(using site: Site, fixed: Fixed): Option[Value] = Some(loader(nullable = false))

  private def loader(nullable: Boolean)(using Site): Value =
    val loaderType = ClassType("java/lang/ClassLoader")
    val view = createObject(loaderType)(using Site.LibraryView(sturdy.language.bytecode.abstractions.ViewKind.ClassLoader, Site.ClassObject(loaderType)))
    if nullable then join(view, Value.ReferenceValue(AbstractReference(Set(), Set(), false, true))) else view

  override def classGetName(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, ClassType.String)(t => makeStringObj(javaName(t))))
  // the simple name is cached per class, and only interned if it is the name of the class
  override def classGetSimpleName(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, ClassType.String): t =>
      val name = simpleName(t)
      if name == javaName(t) then makeStringObj(name)
      else interp.createStringObj(name)(using Site.FieldInitialization(Site.ClassObject(t), SimpleName)))
  override def classIsInstance(cls: Value, obj: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(classBool(cls)())
  override def classIsAssignableFrom(cls: Value, other: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(classBool(cls)(classBool(other)()))
  override def classIsInterface(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(classBool(cls)())
  override def classIsArray(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(classBool(cls)())
  override def classIsPrimitive(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(classBool(cls)())
  // Class.getEnumConstants: a copy (allocated at the call site) of the array that the static method values of the enum
  // returns, null if the class is no enum (Class.isEnum: an enum declaration whose superclass is Enum), unknown for
  // the enums of the library
  override def classGetEnumConstants(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val resultType = ArrayType(ClassType.Object)
    Some(onClass(cls, resultType):
      case ct: ClassType => project.classFile(ct) match
        case Some(cf) if cf.isEnumDeclaration && cf.superclassType.contains(ClassType("java/lang/Enum")) =>
          cf.findMethod("values", MethodDescriptor(s"()[L${ct.fqn};")).filter(_ => !project.isLibraryType(ct)) match
            case Some(m) =>
              interp.ensureInitialization(m)(ct)
              val values = interp.invoke(m, Seq()).asRef
              val copies = values.arrays.toSeq.map(a => () =>
                interp.makeArrayOfLength(site)(interp.arrayAlloc(site), store.read(a.elements).getOrElse(elementTop(a)), a.arrayType, a.knownLength))
              joinAll(copies ++ Option.when(values.unknown || values.objects.nonEmpty || copies.isEmpty)(() => unknownResult(resultType)))
            case None => unknownResult(resultType)
        case Some(_) => nullValue
        case None => unknownResult(resultType)
      // arrays and primitive types are no enums
      case _ => nullValue)

  override def classIsEnum(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(classBool(cls)())
  override def reflectionGetClassAccessFlags(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(reflectiveUnit(cls, IntegerType)(classObjectType(_).isDefined)())
  override def classGetSuperclass(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, ClassType.Class):
      case _: ArrayType => classObject(ClassType.Object)
      case t => classFile(t).filterNot(_.isInterfaceDeclaration).flatMap(_.superclassType).map(classObject).getOrElse(nullValue))
  override def classGetComponentType(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, ClassType.Class):
      case at: ArrayType => classObject(at.componentType)
      case _ => nullValue)
  override def classCast(cls: Value, obj: Value)(using site: Site, fixed: Fixed): Option[Value] =
    def cast(b: Option[Boolean]) = decide(b)(obj)(throwClass(ClassType.ClassCastException))
    Some(onRef(cls)(o => cast(classObjectType(o).flatMap(isInstance(_, obj, isNull = true))))(_ => cast(None))(cast(None))(npe))
  override def classGetDeclaredMethods(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    members(cls, MethodClass)(declared(_)(declaredMethods))
  override def classGetMethods(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    members(cls, MethodClass)(publicMethods)
  override def classGetDeclaredConstructors(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    members(cls, ConstructorClass)(declared(_)(declaredConstructors))
  override def classGetConstructors(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    members(cls, ConstructorClass)(declared(_)(publicConstructors))
  override def classGetDeclaredFields(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    members(cls, FieldClass)(declared(_)(declaredFields))
  override def classGetFields(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    members(cls, FieldClass)(ReflectionLookup.publicFields)
  override def classGetDeclaredMethod(cls: Value, name: Value, parameterTypes: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, MethodClass): t =>
      val candidates = classFile(t).toSeq.flatMap(declaredMethods)
      withName(name, MethodClass, candidates.map(_.name), NoSuchMethodException)(n => lookupMethod(candidates, n, parameterTypes)))
  override def classGetMethod(cls: Value, name: Value, parameterTypes: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, MethodClass): t =>
      val candidates = publicMethods(t)
      withName(name, MethodClass, candidates.map(_.name), NoSuchMethodException)(n => lookupMethod(candidates, n, parameterTypes)))
  override def classGetDeclaredConstructor(cls: Value, parameterTypes: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, ConstructorClass)(t => lookupMethod(classFile(t).toSeq.flatMap(declaredConstructors), "<init>", parameterTypes)))
  override def classGetConstructor(cls: Value, parameterTypes: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onViews(cls, sturdy.language.bytecode.abstractions.ViewKind.ProxyClass)(() => proxyConstructor())(c =>
      onClass(c, ConstructorClass)(t => lookupMethod(classFile(t).toSeq.flatMap(publicConstructors), "<init>", parameterTypes))))
  override def classGetDeclaredField(cls: Value, name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, FieldClass)(t => withName(name, FieldClass, classFile(t).toSeq.flatMap(_.fields.map(_.name)), NoSuchFieldException)(n =>
      classFile(t).flatMap(_.fields.find(_.name == n)).map(memberObject).getOrElse(throwClass(NoSuchFieldException)))))
  override def classGetField(cls: Value, name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, FieldClass)(t => withName(name, FieldClass, ReflectionLookup.publicFields(t).map(_.name), NoSuchFieldException)(n =>
      findPublicField(t, n).map(memberObject).getOrElse(throwClass(NoSuchFieldException)))))
  override def classNewInstance(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, ClassType.Object)(t => classFile(t).toSeq.flatMap(declaredConstructors).find(_.parameterTypes.isEmpty) match
      case None => throwClass(InstantiationException)
      case Some(ctor) =>
        if !callerClass.forall(mayAccess(_, ctor)) then throwClass(IllegalAccessException)
        else instantiate(ctor, Seq(), wrap = false)))

  // -------------------------------------------------------------------------------------------------------------
  // invocation

  private def invocationTargetException(target: Value)(using site: Site): Value =
    val exc = createThrowable(InvocationTargetException, None)
    objectOps.setField(site, project.classFile(InvocationTargetException).get)(exc, InvocationTarget, target)
    exc

  // invokes the method, its exceptions are wrapped in an InvocationTargetException
  private def invokeWrapped(m: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Value =
    catchThrown(interp.invoke(m, args))(exc => throwValue(invocationTargetException(exc)))

  private def invokeMethod(methodV: Value, receiver: Value, argsArray: Value)(using site: Site, fixed: Fixed): Value =
    onMethod(methodV, ClassType.Object): (o, m) =>
      accessChecked(o, m):
        val declaring = m.classFile.thisType
        if m.isStatic then
          withArguments(m, argsArray): args =>
            ensureInitialization(m)(declaring)
            box(m.returnType, invokeWrapped(m, args))
        else
          def invokeOn(recv: Value, cls: ClassFile): Value =
            withArguments(m, argsArray): args =>
              val target = if m.isPrivate then m else selectVirtualMethod(m, cls)(using interp.throwClass(site))
              box(m.returnType, invokeWrapped(target, recv +: args))
          onRef(receiver) { obj =>
            if !isSubtype(typeOf(obj), declaring) then iae
            else invokeOn(Value.ReferenceValue(objectRef(obj)), obj.cls)
          } { arr =>
            if !isSubtype(arr.arrayType, declaring) then iae
            else invokeOn(Value.ReferenceValue(arrayRef(arr)), project.classFile(ClassType.Object).get)
          } (unknownResult(ClassType.Object)) (npe)

  private def instantiate(ctor: Method, args: Seq[Value], wrap: Boolean)(using site: Site, fixed: Fixed): Value =
    val cf = ctor.classFile
    if cf.isAbstract || cf.isInterfaceDeclaration then throwClass(InstantiationException)
    ensureInitialization(ctor)(cf.thisType)
    val obj = createObject(cf.thisType)
    if wrap then invokeWrapped(ctor, obj +: args) else interp.invoke(ctor, obj +: args)
    obj

  private def newInstance(ctorV: Value, argsArray: Value)(using site: Site, fixed: Fixed): Value =
    onMethod(ctorV, ClassType.Object): (o, ctor) =>
      accessChecked(o, ctor):
        val cf = ctor.classFile
        if cf.isEnumDeclaration then iae
        else if cf.isAbstract || cf.isInterfaceDeclaration then throwClass(InstantiationException)
        else withArguments(ctor, argsArray)(args => instantiate(ctor, args, wrap = true))

  // -------------------------------------------------------------------------------------------------------------
  // fields

  // the alternatives for the receiver of a field access
  // unknownValue is the result for unknown receivers
  private def onReceiver(f: Field, objV: Value, unknownValue: Value)(access: Option[AbstractObject] => Value)(using Site): Value =
    if f.isStatic then access(None)
    else onRef(objV)(o => if isSubtype(typeOf(o), f.classFile.thisType) then access(Some(o)) else iae)(_ => iae) {
      alternatives(Seq(() => unknownValue, () => npe, () => iae))
    } (npe)

  private def getField(fieldV: Value, objV: Value, as: Option[BaseType])(using site: Site, fixed: Fixed): Value =
    val resultType = as.getOrElse(ClassType.Object)
    onField(fieldV, resultType): (o, f) =>
      accessChecked(o, f):
        val known = onReceiver(f, objV, topOf(f.fieldType)) {
          case None => readStaticField(initializingMethod, f)
          // the fields of library classes are initialized by library code, which is not analyzed
          case Some(obj) => if project.isLibraryType(f.classFile.thisType) then topOf(f.fieldType) else readField(obj, f.getIdent)
        }
        as match
          case None => box(f.fieldType, known)
          case Some(t) => f.fieldType match
            case bt: BaseType if isWidening(bt, t) => convert(known, t)
            case _ => iae

  private def setField(fieldV: Value, objV: Value, value: Value, as: Option[BaseType])(using site: Site, fixed: Fixed): Value =
    onField(fieldV, VoidType): (o, f) =>
      accessChecked(o, f):
        onReceiver(f, objV, Value.Void): receiver =>
          def write: Value =
            val converted = as match
              case None => convertArg(f.fieldType, value)
              case Some(t) => f.fieldType match
                case bt: BaseType if isWidening(t, bt) => Converted(Some(convert(value, bt)), false)
                case _ => Converted(None, true)
            withConverted(Seq(converted), false): vs =>
              receiver match
                case None => writeStaticField(initializingMethod, f, vs.head)
                case Some(obj) => writeField(obj, f.getIdent, vs.head)
              Value.Void
          if !f.isFinal then write
          else if f.isStatic || f.classFile.superclassType.contains(ClassType("java/lang/Record")) then throwClass(IllegalAccessException)
          else readField(o, Override) match
            case Value.Int32(IntConst(0)) => throwClass(IllegalAccessException)
            case Value.Int32(IntConst(_)) => write
            case _ => mayThrow(write, IllegalAccessException)

  private def setAccessible(v: Value, flag: Value)(using Site): Value =
    onRef(v)(o => { writeField(o, Override, flag); Value.Void })(_ => Value.Void)(Value.Void)(npe)

  override def methodInvoke(method: Value, obj: Value, args: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(invokeMethod(method, obj, args))
  override def constructorNewInstance(ctor: Value, args: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onViews(ctor, sturdy.language.bytecode.abstractions.ViewKind.ProxyConstructor)(() => newProxy(args))(newInstance(_, args)))
  override def accessibleObjectSetAccessible(obj: Value, flag: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(setAccessible(obj, flag))
  override def accessibleObjectTrySetAccessible(obj: Value)(using site: Site, fixed: Fixed): Option[Value] =
    setAccessible(obj, bool(true))
    Some(bool(true))
  // the name of a constructor is the name of its class
  override def memberGetName(member: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onReflective(member, ClassType.String)(this.member):
      case (_, m: Method) if m.isConstructor => makeStringObj(javaName(m.classFile.thisType))
      case (_, m) => makeStringObj(m.name))
  override def memberGetDeclaringClass(member: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onReflective(member, ClassType.Class)(this.member):
      case (_, m: Method) => classObject(m.classFile.thisType)
      case (_, f: Field) => classObject(f.classFile.thisType)
      case _ => topOf(ClassType.Class))
  override def memberGetModifiers(member: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(reflectiveUnit(member, IntegerType)(this.member(_).isDefined)())
  override def executableGetParameterCount(executable: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(reflectiveUnit(executable, IntegerType)(this.member(_).exists(_.isInstanceOf[Method]))())
  override def methodGetReturnType(method: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onMethod(method, ClassType.Class)((_, m) => classObject(m.returnType)))
  override def fieldGetType(field: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onField(field, ClassType.Class)((_, f) => classObject(f.fieldType)))
  override def fieldGet(field: Value, obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(getField(field, obj, None))
  override def fieldSet(field: Value, obj: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(setField(field, obj, value, None))
  override def fieldGetPrimitive(field: Value, obj: Value, as: BaseType)(using site: Site, fixed: Fixed): Option[Value] =
    Some(getField(field, obj, Some(as)))
  override def fieldSetPrimitive(field: Value, obj: Value, value: Value, as: BaseType)(using site: Site, fixed: Fixed): Option[Value] =
    Some(setField(field, obj, value, Some(as)))

  // -------------------------------------------------------------------------------------------------------------
  // proxies (java.lang.reflect.Proxy): a proxy is a view (Site.LibraryView(Proxy), allocated at the call site) of class
  // Proxy, whose field h is the invocation handler. Its interfaces are not tracked, so instanceof checks on it are only
  // decided for Proxy and its supertypes (as for the other views). The methods of a proxy call InvocationHandler.invoke
  // of the handler with the proxy, the Method of the interface (or of Object) and the boxed arguments (null without
  // arguments), at the call of the method (invokeProxy).

  private val ProxyClass = ClassType("java/lang/reflect/Proxy")
  private val InvocationHandlerClass = ClassType("java/lang/reflect/InvocationHandler")
  private val ProxyHandler = FieldIdent(ProxyClass, "h", InvocationHandlerClass)

  private def isProxy(o: AbstractObject): Boolean = objectSite(o) match
    case Some(Site.LibraryView(sturdy.language.bytecode.abstractions.ViewKind.Proxy, _)) => true
    case _ => false

  override def invoke(mth: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    invokeProxy(mth, args).orElse(super.invoke(mth, args))

  private def invokeProxy(mth: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    // of the methods of Object, proxies only override hashCode, equals and toString
    if mth.isStatic || mth.isConstructor || (mth.classFile.thisType == ClassType.Object &&
      !Set("hashCode()I", "equals(Ljava/lang/Object;)Z", "toString()Ljava/lang/String;").contains(mth.name + mth.descriptor.toJVMDescriptor)) then return None
    args.head match
      case Value.ReferenceValue(r) if r.objects.nonEmpty && r.objects.forall(isProxy) && r.arrays.isEmpty && !r.unknown =>
        val handler = r.objects.toSeq.map(readField(_, ProxyHandler)).reduce(join)
        val params = args.tail.zip(mth.parameterTypes).map((v, t) => box(t, v))
        val argArray = if params.isEmpty then nullValue else objectArray(ClassType.Object, params)
        val invoke = sturdy.language.bytecode.abstractions.StaticMethodDeclaration(InvocationHandlerClass, "invoke",
          MethodDescriptor("(Ljava/lang/Object;Ljava/lang/reflect/Method;[Ljava/lang/Object;)Ljava/lang/Object;"))
        val result = objectOps.invokeMethod(site, sturdy.language.bytecode.abstractions.InvokeType.Interface, project.classFile(ClassType.Object).get)(
          invoke, handler, Seq(Value.ReferenceValue(r), memberObject(mth), argArray))(interp.invokeWrapper)
        Some(mth.returnType match
          case VoidType => Value.Void
          // the result is unboxed, a null result throws a NullPointerException
          case bt: BaseType => if ref(result).mayBeNull then alternatives(Seq(() => topOf(bt), () => npe)) else topOf(bt)
          case _ => result)
      case _ => None

  override def proxyNewProxyInstance(loader: Value, interfaces: Value, handler: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val h = ref(handler)
    def proxy(): Value =
      val p = createObject(ProxyClass)(using Site.LibraryView(sturdy.language.bytecode.abstractions.ViewKind.Proxy, site))
      ref(p).objects.foreach(writeField(_, ProxyHandler, Value.ReferenceValue(h.copy(maybeNull = false))))
      p
    // the interfaces may be invalid (not interfaces, duplicates), null handlers and arrays throw NullPointerExceptions
    Some(alternatives(Seq(() => proxy(), () => iae) ++
      Option.when(h.mayBeNull || ref(interfaces).mayBeNull)(() => npe)))
  override def proxyIsProxyClass(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(classBool(cls)())
  // the class of the proxies is a view of Class (Site.LibraryView(ProxyClass), allocated at the call site), whose
  // properties are unknown (the reflection model treats it as an unknown class). Its public constructor (the only
  // constructor of a proxy class, with the parameter InvocationHandler) is a view of Constructor
  // (Site.LibraryView(ProxyConstructor)), whose newInstance creates a proxy with the handler (as newProxyInstance).
  override def proxyGetProxyClass(loader: Value, interfaces: Value)(using site: Site, fixed: Fixed): Option[Value] =
    def proxyClass(): Value = createObject(ClassType.Class)(using Site.LibraryView(sturdy.language.bytecode.abstractions.ViewKind.ProxyClass, site))
    Some(alternatives(Seq(() => proxyClass(), () => iae) ++ Option.when(ref(interfaces).mayBeNull)(() => npe)))

  private def isView(o: AbstractObject, kind: sturdy.language.bytecode.abstractions.ViewKind): Boolean = objectSite(o) match
    case Some(Site.LibraryView(k, _)) => k == kind
    case _ => false

  // the alternatives of a reflective operation on the views of the proxy model (`view` for the objects of the kind) and
  // on the other values (`other`)
  private def onViews(v: Value, kind: sturdy.language.bytecode.abstractions.ViewKind)(view: () => Value)(other: Value => Value): Value =
    val r = ref(v)
    val (views, others) = r.objects.partition(isView(_, kind))
    if views.isEmpty then other(v)
    else
      val rest = r.copy(objects = others)
      alternatives(Seq(view) ++ Option.when(others.nonEmpty || rest.arrays.nonEmpty || rest.unknown || rest.maybeNull)(
        () => other(Value.ReferenceValue(rest))))

  // getConstructor on the class of proxies: the constructor if the parameter types are (InvocationHandler)
  private def proxyConstructor()(using site: Site): Value =
    alternatives(Seq(() => createObject(ConstructorClass)(using Site.LibraryView(sturdy.language.bytecode.abstractions.ViewKind.ProxyConstructor, site)),
      () => throwClass(NoSuchMethodException)))

  // newInstance of the constructor of proxies: the proxy with the handler of the arguments; a null handler throws a
  // NullPointerException in the constructor (wrapped in an InvocationTargetException), other arguments than one
  // handler an IllegalArgumentException
  private def newProxy(argsArray: Value)(using site: Site, fixed: Fixed): Value =
    val args = ref(argsArray)
    val handlers = args.arrays.toSeq.map(a => store.read(a.elements).getOrElse(nullValue))
    val handler = ref(handlers.reduceOption(join).getOrElse(Value.ReferenceValue(topRef)))
    def proxy(): Value =
      val p = createObject(ProxyClass)(using Site.LibraryView(sturdy.language.bytecode.abstractions.ViewKind.Proxy, site))
      ref(p).objects.foreach(writeField(_, ProxyHandler, Value.ReferenceValue(handler.copy(maybeNull = false))))
      p
    alternatives(Option.when(handler.objects.nonEmpty || handler.unknown)(() => proxy()).toSeq ++
      Option.when(handler.mayBeNull)(() => throwValue(invocationTargetException(createThrowable(ClassType.NullPointerException, None)))) ++
      Seq(() => iae))
  override def proxyGetInvocationHandler(proxy: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onRef(proxy)(o => if isProxy(o) then readField(o, ProxyHandler) else iae)(_ => iae)(unknownResult(InvocationHandlerClass))(npe))

  // -------------------------------------------------------------------------------------------------------------
  // arrays

  private def onArray(arrayV: Value, resultType: Type)(f: AbstractArray => Value)(using Site): Value =
    onRef(arrayV)(_ => iae)(f)(alternatives(Seq(() => topOf(resultType), () => npe, () => iae, () => throwClass(ClassType.ArrayIndexOutOfBoundsException))))(npe)

  private def element(a: AbstractArray, index: Value)(using site: Site): Value =
    arrayOps.get(site)(Value.ReferenceValue(arrayRef(a)), index).getOrElse(throwClass(ClassType.ArrayIndexOutOfBoundsException))

  private def setElement(a: AbstractArray, index: Value, converted: Converted)(using site: Site): Value =
    withConverted(Seq(converted), false): vs =>
      arrayOps.set(site)(Value.ReferenceValue(arrayRef(a)), index, vs.head).getOrElse(throwClass(ClassType.ArrayIndexOutOfBoundsException))
      Value.Void

  override def arrayNewInstance(componentType: Value, length: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(componentType, ClassType.Object):
      case VoidType => iae
      case ct: FieldType =>
        def create = createArray(length, ct)
        length match
          case Value.Int32(IntConst(n)) if n < 0 => throwClass(ClassType.NegativeArraySizeException)
          case Value.Int32(IntConst(_)) => create
          case _ => mayThrow(create, ClassType.NegativeArraySizeException)
      case _ => unknownResult(ClassType.Object))
  override def arrayGetLength(array: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onArray(array, IntegerType)(a => Value.Int32(a.length)))
  override def arrayGet(array: Value, index: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onArray(array, ClassType.Object)(a => box(a.arrayType.componentType, element(a, index))))
  override def arraySet(array: Value, index: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onArray(array, VoidType)(a => setElement(a, index, convertArg(a.arrayType.componentType, value))))
  override def arrayGetPrimitive(array: Value, index: Value, as: BaseType)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onArray(array, as)(a => a.arrayType.componentType match
      case ct: BaseType if isWidening(ct, as) => convert(element(a, index), as)
      case _ => iae))
  override def arraySetPrimitive(array: Value, index: Value, value: Value, as: BaseType)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onArray(array, VoidType)(a => a.arrayType.componentType match
      case ct: BaseType if isWidening(as, ct) => setElement(a, index, Converted(Some(convert(value, ct)), false))
      case _ => iae))

  // -------------------------------------------------------------------------------------------------------------
  // boxing

  override def wrapperValueOf(value: Value, t: BaseType)(using site: Site, fixed: Fixed): Option[Value] = Some(box(t, value))
  override def wrapperPrimitiveValue(wrapper: Value, as: BaseType)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onRef(wrapper)(o => unbox(o).map((_, v) => convert(v, as)).getOrElse(topOf(as)))(_ => topOf(as))(topOf(as))(npe))

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.Object

  override def objectGetClass(obj: Value)(using site: Site, fixed: Fixed): Option[Value] =
    // the concrete class of a view (of a library model or a proxy) is unknown, its class is a supertype
    Some(onRef(obj)(o => if isLibraryView(o) then withOrigin("class of a view")(unknownObject) else classObject(typeOf(o)))(a => classObject(a.arrayType))(withOrigin("class of an unknown object", obj match { case Value.ReferenceValue(r) => r.origins; case _ => Set() })(unknownObject))(npe))

  // -------------------------------------------------------------------------------------------------------------
  // natives of java.lang.Class and java.lang.reflect that the JDK's implementations of the reflection API call
  // (the concrete interpreter models them in ConcreteReflectionModel). The results that only depend on the class
  // files (nest hosts, records, sealed classes, interfaces, generic signatures, the declared members) are computed as
  // by the concrete interpreter, for the class objects that the analysis knows. The annotations are byte arrays in the
  // format of the class file (with indices into a constant pool) that the JDK parses, which the analysis does not
  // track: they are unknown arrays, and null if the class has no annotations.

  private val ByteArray = ArrayType(ByteType)

  private def classArray(types: Seq[Type])(using Site): Value = objectArray(ClassType.Class, types.map(classObject))

  // the attributes that the VM ignores in class files of earlier versions (see ConcreteReflectionModel)
  private def recordAttribute(t: Type): Option[Record] =
    classFile(t).filter(_.majorVersion >= 60).flatMap(_.attributes.collectFirst { case r: Record => r })

  // the result of an operation on the bytes of annotations: unknown if there are annotations, null otherwise
  private def annotationBytes(present: Boolean): Value = if present then topOf(ByteArray) else nullValue

  // the alternatives for the values of a boolean flag
  private def onFlag(flag: Value)(f: Boolean => Value): Value = flag match
    case Value.Int32(IntConst(b)) => f(b != 0)
    case _ => alternatives(Seq(() => f(true), () => f(false)))

  override def classGetNestHost0(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, ClassType.Class): t =>
      classFile(t).filter(_.majorVersion >= 55).flatMap(_.attributes.collectFirst { case NestHost(host) => host })
        .map(classObject).getOrElse(classObject(t)))
  override def classGetPermittedSubclasses0(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, ArrayType(ClassType.Class)): t =>
      classFile(t).filter(_.majorVersion >= 61).flatMap(_.attributes.collectFirst { case p: PermittedSubclasses => p.classes })
        .map(cs => classArray(cs.filter(c => project.classFile(c).isDefined))).getOrElse(nullValue))
  override def classIsRecord0(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(classBool(cls)())
  override def classGetRecordComponents0(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val components = ArrayType(ClassType("java/lang/reflect/RecordComponent"))
    Some(onClass(cls, components)(t => if recordAttribute(t).isDefined then topOf(components) else nullValue))
  override def classGetInterfaces0(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, ArrayType(ClassType.Class)):
      case _: ArrayType => classArray(Seq(ClassType.Cloneable, ClassType.Serializable))
      case t => classArray(classFile(t).toSeq.flatMap(_.interfaceTypes)))
  override def classGetProtectionDomain0(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, ClassType("java/security/ProtectionDomain"))(_ => topOf(ClassType("java/security/ProtectionDomain"))))
  override def classGetGenericSignature0(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, ClassType.String)(t => classFile(t).flatMap(_.classSignature).map(s => makeStringObj(s.toJVMSignature)).getOrElse(nullValue)))
  override def classGetDeclaredMethods0(cls: Value, publicOnly: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onFlag(publicOnly)(p => members(cls, MethodClass)(declared(_)(declaredMethods).filter(m => !p || m.asMethod.isPublic)).get))
  override def classGetDeclaredConstructors0(cls: Value, publicOnly: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onFlag(publicOnly)(p => members(cls, ConstructorClass)(declared(_)(declaredConstructors).filter(m => !p || m.asMethod.isPublic)).get))
  override def executableGetParameters0(executable: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val parameters = ArrayType(ClassType("java/lang/reflect/Parameter"))
    Some(onMethod(executable, parameters)((_, m) => if m.methodParameters.isDefined then topOf(parameters) else nullValue))

  override def classGetRawAnnotations(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, ByteArray)(t => annotationBytes(classFile(t).exists(_.runtimeVisibleAnnotations.nonEmpty))))
  override def classGetRawTypeAnnotations(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, ByteArray)(t => annotationBytes(classFile(t).exists(_.runtimeVisibleTypeAnnotations.nonEmpty))))
  override def classGetConstantPool(cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onClass(cls, ClassType.Object)(_ => unknownObject))
  override def executableGetTypeAnnotationBytes0(executable: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onMethod(executable, ByteArray)((_, m) => annotationBytes(m.runtimeVisibleTypeAnnotations.nonEmpty)))
  override def fieldGetTypeAnnotationBytes0(field: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onField(field, ByteArray)((_, f) => annotationBytes(f.runtimeVisibleTypeAnnotations.nonEmpty)))
  // the constant pool is unknown: any constant of the type, or an IllegalArgumentException for a wrong index or type
  private def constantAt(t: Type)(using Site): Option[Value] = Some(mayThrow(topOf(t), IllegalArgumentException))
  override def constantPoolGetSize0(pool: Value, cls: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(topOf(IntegerType))
  override def constantPoolGetTagAt0(pool: Value, cls: Value, index: Value)(using site: Site, fixed: Fixed): Option[Value] = constantAt(ByteType)
  override def constantPoolGetIntAt0(pool: Value, cls: Value, index: Value)(using site: Site, fixed: Fixed): Option[Value] = constantAt(IntegerType)
  override def constantPoolGetLongAt0(pool: Value, cls: Value, index: Value)(using site: Site, fixed: Fixed): Option[Value] = constantAt(LongType)
  override def constantPoolGetFloatAt0(pool: Value, cls: Value, index: Value)(using site: Site, fixed: Fixed): Option[Value] = constantAt(FloatType)
  override def constantPoolGetDoubleAt0(pool: Value, cls: Value, index: Value)(using site: Site, fixed: Fixed): Option[Value] = constantAt(DoubleType)
  override def constantPoolGetUTF8At0(pool: Value, cls: Value, index: Value)(using site: Site, fixed: Fixed): Option[Value] = constantAt(ClassType.String)
