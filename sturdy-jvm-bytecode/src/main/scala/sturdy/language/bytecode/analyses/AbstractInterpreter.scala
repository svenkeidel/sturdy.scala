package sturdy.language.bytecode.analyses

import org.opalj.br.analyses.Project
import org.opalj.br.{ArrayType, BaseType, BooleanType, ByteType, CharType, ClassFile, ClassType, DoubleType, Field, FieldType, FloatType, IntegerType, LongType, Method, ReferenceType, ShortType, Type, VoidType}
import sturdy.data.{*, given}
import sturdy.data.MayJoin.WithJoin
import sturdy.effect.{Effect, EffectList, EffectStack, SturdyThrowable, TrySturdy}
import sturdy.util.{Lazy, lazily}
import sturdy.effect.allocation.{AAllocatorFromContext, Allocator}
import sturdy.effect.callframe.JoinableDecidableCallFrame
import sturdy.effect.except.{Except, JoinedExcept}
import sturdy.effect.failure.{CollectedFailures, Failure}
import sturdy.effect.operandstack.JoinableDecidableOperandStack
import sturdy.effect.store.{AStoreMonotone, AStoreThreaded, Store}
import sturdy.effect.symboltable.JoinableDecidableSymbolTable
import sturdy.fix
import sturdy.fix.StackConfig.StackedStates
import sturdy.fix.{Fixpoint, Logger}
import sturdy.language.bytecode.{Interpreter, abstractions}
import sturdy.language.bytecode.abstractions.{Addr, AddrSet, ArrayOpContext, ContentSlot, Exceptions, FieldAccessContext, FieldIdent, InvokeContext, InvokeType, Numbers, Site, StaticMethodDeclaration, StringPattern, getIdent, given}
import sturdy.language.bytecode.algorithms.java6.{resolveField, resolveMethod, selectMethodForInvocation}
import sturdy.language.bytecode.generic.{BytecodeFailure, BytecodeOps, FixIn, FixOut, JvmExcept, MethodModels, ReflectionLookup, ThrowClass, given}
import sturdy.language.bytecode.util.{ClassTypeValues, given}
import sturdy.values.{Combine, Join, MaybeChanged, Widen, Widening, given}
import sturdy.values.types.given
import sturdy.values.booleans.given
import sturdy.values.convert.given
import sturdy.values.floating.given
import sturdy.values.integer.given
import sturdy.values.objects.*
import sturdy.values.ordering.{EqOps, given}
import sturdy.values.arrays.{ArrayOps, LiftedArrayOps}
import sturdy.values.references.{PowersetAddr, given}

import java.net.URL
import scala.util.hashing.MurmurHash3
import sturdy.util.Opts

// Constant propagation analysis for JVM bytecode.
//
// Numeric values are abstracted by the unit domains of their types (see abstractions.Numbers). References are abstracted by the set of abstract objects and
// arrays they may point to, where abstract objects/arrays are identified by their allocation site, together with
// flags that indicate whether the reference may be null and whether it may point to objects that are unknown to the
// analysis (e.g., objects returned by library methods).
//
// Since an abstract object summarizes all objects allocated at the same site, all heap updates are weak. All elements
// of an array are summarized by a single abstract element.
//
// Strings are abstracted by their content where it is known: string literals are interned objects allocated at
// Site.StringLiteral, and the strings that the models of library methods compute (concatenations, string builders,
// conversions; see AbstractJDKModels) are objects allocated at Site.ComputedString, whose prefix/suffix pattern
// (StringPattern) describes their content. A reference holds at most MaxComputedStrings computed strings, none of
// which subsumes another (mergeComputedStrings); a join that yields more joins their patterns into one. The models
// of the reflection API resolve the names of classes and members by these patterns (AbstractReflectionModel).
//
// Soundness assumptions (soundiness):
// - methods of library classes (the JDK) and native methods are not analyzed. They return an unknown value of their
//   return type, and we assume that they do not modify the state of the analyzed program and throw no exceptions,
//   unless they have a summary (see LibrarySummaries) that describes their exceptions and side effects.
// - static initializers of library classes are not executed and their static fields are unknown.
// - writes to fields of unknown objects are ignored.
object AbstractInterpreter extends Interpreter, Numbers, Exceptions:
  override type J[A] = WithJoin[A]
  override type Mth = Method
  override type StaticMth = StaticMethodDeclaration
  private type Exc = JvmExcept[Value]

  override type Addr = AddrSet

  override type ObjType = ClassFile
  override type FieldName = FieldIdent
  override type TypeRep = ReferenceType
  override type AType = ArrayType

  // the abstract objects: an object with fields (PlainObject), or a collection or a map of the JDK, whose contents are
  // summarized (AbstractCollection, AbstractMap)
  sealed trait AbstractObject:
    def oid: AddrSet
    def cls: ClassFile
    // the addresses of the fields of the object
    def fields: Map[FieldIdent, AddrSet]
    override def toString: String = s"${cls.thisType.toJava}@${oid.addrs.mkString(",")}"

  // abstract objects and references compute their hash code once (the hash code of an object
  // includes its map of fields), and equality compares the hash codes first
  final case class PlainObject(oid: AddrSet, cls: ClassFile, fields: Map[FieldIdent, AddrSet]) extends AbstractObject:
    private val cachedHash: Int = MurmurHash3.productHash(this)
    override def hashCode: Int = cachedHash
    override def equals(o: Any): Boolean = o match
      case that: PlainObject =>
        (this eq that) || (cachedHash == that.cachedHash && cls == that.cls && oid == that.oid && fields == that.fields)
      case _ => false
    override def toString: String = s"${cls.thisType.toJava}@${oid.addrs.mkString(",")}"

  // a collection of the JDK (a list, set, queue, ...) that the program allocates (or a model, see AbstractJDKModels):
  // all elements of the collection are summarized by a single abstract location per allocation site (Addr.Contents),
  // and the comparator of a sorted collection by another one. The object has no fields: the fields of the library
  // classes (e.g., the array of an ArrayList, the table of a HashSet) are only accessed by library methods, whose
  // models read and write the summaries instead. An object of a class of the program that extends a collection class
  // of the JDK without overriding its methods (see AbstractInterpreter.Instance.containerKind) is a collection as
  // well: its fields are the fields that the classes of the program declare.
  final case class AbstractCollection(oid: AddrSet, cls: ClassFile, elements: AddrSet, comparator: AddrSet,
                                      fields: Map[FieldIdent, AddrSet] = Map()) extends AbstractObject:
    override val hashCode: Int = MurmurHash3.productHash(this)
    override def toString: String = s"${cls.thisType.toJava}[collection]@${oid.addrs.mkString(",")}"

  // a map of the JDK (HashMap, TreeMap, ConcurrentHashMap, Hashtable, Properties, ...): its keys, its values and the
  // comparator of a sorted map are summarized by one abstract location each per allocation site (Addr.Contents)
  final case class AbstractMap(oid: AddrSet, cls: ClassFile, keys: AddrSet, values: AddrSet, comparator: AddrSet,
                               fields: Map[FieldIdent, AddrSet] = Map()) extends AbstractObject:
    override val hashCode: Int = MurmurHash3.productHash(this)
    override def toString: String = s"${cls.thisType.toJava}[map]@${oid.addrs.mkString(",")}"

  // the kind of container that an object allocated at a site of the class is (AbstractInterpreter.Instance.containerKind)
  enum ContainerKind:
    case Collection, Map

  private def contents(oid: AddrSet, slot: ContentSlot): AddrSet =
    PowersetAddr(oid.addrs.collect { case Addr.Object(s) => Addr.Contents(s, slot) })

  def makeContainer(oid: AddrSet, cls: ClassFile, kind: ContainerKind, fields: Map[FieldIdent, AddrSet] = Map()): AbstractObject = kind match
    case ContainerKind.Collection => AbstractCollection(oid, cls, contents(oid, ContentSlot.Elements), contents(oid, ContentSlot.Comparator), fields)
    case ContainerKind.Map => AbstractMap(oid, cls, contents(oid, ContentSlot.Keys), contents(oid, ContentSlot.Values), contents(oid, ContentSlot.Comparator), fields)

  // the length of an array is a unit value like all numbers (abstractions.Numbers). The abstract array keeps the length
  // that is known when the array is allocated: the constant that the bytecode pushes right before the allocation, or
  // the number of elements of an array that a model allocates. The models of reflection and method handles need it
  // for the arrays of parameter types and of arguments.
  case class AbstractArray(aid: AddrSet, elements: AddrSet, arrayType: ArrayType, knownLength: Option[Int]):
    override val hashCode: Int = MurmurHash3.productHash(this)
    def length: I32 = topI32
    override def toString: String = s"${arrayType.toJava}[${knownLength.getOrElse("?")}]@${aid.addrs.mkString(",")}"

  // The interners that give the abstract objects and arrays of the analyzed project their ids, by which references
  // store them in bitsets (IdSet). An Instance for another project replaces them, such that the interners do not keep
  // the objects of the projects analyzed before alive. The sets of a reference always belong to the interners at the
  // time the reference is created (AbstractReference.apply): the operations on sets of the same interner work on the
  // words of the bitsets, the others are correct but slower (the sets of references created before the replacement,
  // or of analyses of different projects that run at the same time).
  final class Interners(val project: AnyRef):
    val objects: Interner[AbstractObject] = Interner()
    val arrays: Interner[AbstractArray] = Interner()
  @volatile private var currentInterners = Interners(null)
  def interners: Interners = currentInterners
  def useInternersOf(project: AnyRef): Unit = synchronized {
    if currentInterners.project ne project then currentInterners = Interners(project)
  }

  // STURDY_UNKNOWN_ORIGINS (diagnostics): unknown references carry the origins of their unknown part, labels that
  // say where an unknown value entered the analysis (the result of a library method without a model, a field of an
  // unknown object, the contents of a collection that became unknown, ...; by default the code location that created
  // it). Joins unite the origins. An origin may derive from others (originParents: e.g., the result of a call on an
  // unknown receiver derives from the origins of the receiver); the origins without parents are the root causes. The
  // labels are finitely many (code locations, methods, fields, causes), so the domain stays finite. Without the
  // variable, references have no origins.
  val trackOrigins: Boolean = sys.env.contains("STURDY_UNKNOWN_ORIGINS")
  private val originContext = ThreadLocal[String]()
  val originParents: java.util.concurrent.ConcurrentHashMap[String, java.util.Set[String]] = java.util.concurrent.ConcurrentHashMap()
  // per call on an unknown receiver (the static method), the origins of the receiver and the call sites
  val receiverOrigins: java.util.concurrent.ConcurrentHashMap[String, java.util.concurrent.ConcurrentHashMap[String, java.util.Set[String]]] =
    java.util.concurrent.ConcurrentHashMap()
  def deriveOrigin(label: String, parents: Iterable[String]): Unit =
    if trackOrigins then
      val s = originParents.computeIfAbsent(label, _ => java.util.concurrent.ConcurrentHashMap.newKeySet())
      parents.foreach(p => if p != label then s.add(p))
  // the unknown references created by the body have the origin (unless they get one otherwise)
  def withOrigin[A](label: => String, parents: => Iterable[String] = Nil)(body: => A): A =
    if !trackOrigins then body
    else
      val l = label
      deriveOrigin(l, parents)
      val saved = originContext.get
      originContext.set(l)
      try body finally originContext.set(saved)
  private val originSkipped = Set("topRef", "topOf", "copy", "apply", "unknownObject", "unknownValue", "unknownDocument",
    "libraryResultOf", "defaultOrigin", "originOf", "lambda$defaultOrigin$1")
  private def defaultOrigin(): String = originContext.get match
    case null =>
      val frames = StackWalker.getInstance().walk(fs => fs.limit(24).filter(f => !originSkipped(f.getMethodName) &&
        !f.getClassName.startsWith("sturdy.language.bytecode.analyses.AbstractInterpreter$AbstractReference") &&
        !f.getClassName.startsWith("scala.")).limit(2).toList)
      import scala.jdk.CollectionConverters.*
      frames.asScala.map(f => s"${f.getFileName}:${f.getLineNumber} ${f.getMethodName}").mkString("code ", " < ", "")
    case l => l

  // the abstract objects and arrays that a reference may point to, as bitsets of their ids (see Interners)
  final class AbstractReference private (val objects: IdSet[AbstractObject], val arrays: IdSet[AbstractArray],
                                         val maybeNull: Boolean, val unknown: Boolean, val origins: Set[String]):
    private var cachedHash = 0
    private var hashed = false
    override def hashCode: Int =
      if !hashed then
        val h = MurmurHash3.mix(MurmurHash3.mix(MurmurHash3.mix(
          MurmurHash3.mix(0x52454652, objects.hashCode), arrays.hashCode), maybeNull.hashCode), unknown.hashCode)
        cachedHash = MurmurHash3.finalizeHash(if origins.isEmpty then h else MurmurHash3.mix(h, origins.hashCode), 4)
        hashed = true
      cachedHash
    override def equals(o: Any): Boolean = o match
      case that: AbstractReference =>
        (this eq that) || (maybeNull == that.maybeNull && unknown == that.unknown &&
          objects == that.objects && arrays == that.arrays && origins == that.origins)
      case _ => false
    def copy(objects: IterableOnce[AbstractObject] = this.objects, arrays: IterableOnce[AbstractArray] = this.arrays,
             maybeNull: Boolean = this.maybeNull, unknown: Boolean = this.unknown, origins: Set[String] = this.origins): AbstractReference =
      AbstractReference(objects, arrays, maybeNull, unknown, origins)
    def isDefinitelyNull: Boolean = maybeNull && objects.isEmpty && arrays.isEmpty && !unknown
    def isDefinitelyNonNull: Boolean = !maybeNull && !unknown
    def mayBeNull: Boolean = maybeNull || unknown

    override def toString: String =
      val parts = objects.toSeq.map(_.toString) ++ arrays.toSeq.map(_.toString) ++
        (if maybeNull then Seq("null") else Seq()) ++ (if unknown then Seq("?") else Seq())
      parts.mkString("{", ", ", "}")

  object AbstractReference:
    def apply(objects: IterableOnce[AbstractObject], arrays: IterableOnce[AbstractArray], maybeNull: Boolean, unknown: Boolean,
              origins: Set[String] = Set.empty): AbstractReference =
      val is = interners
      val os = if !unknown || !trackOrigins then Set.empty[String] else if origins.nonEmpty then origins else Set(defaultOrigin())
      new AbstractReference(IdSet.from(is.objects, objects), IdSet.from(is.arrays, arrays), maybeNull, unknown, os)

  override type RefValue = AbstractReference

  val nullRef: RefValue = AbstractReference(Set(), Set(), true, false)

  override final def topRef: RefValue = AbstractReference(Set(), Set(), true, true)

  def objectRef(o: AbstractObject): RefValue = AbstractReference(Set(o), Set(), false, false)

  def arrayRef(a: AbstractArray): RefValue = AbstractReference(Set(), Set(a), false, false)


  // the maximal number of computed strings of a reference
  val MaxComputedStrings = 8

  // the computed strings of a reference without the ones that another one subsumes; more than MaxComputedStrings are
  // joined into one (the patterns of a join of references only grow along finite chains, see StringPattern.normalize)
  def mergeComputedStrings(objects: Set[AbstractObject]): Set[AbstractObject] =
    val computed = objects.filter(isComputedString)
    if computed.size <= 1 then objects
    else
      val patterns = computed.toSeq.flatMap(computedPattern)
      val normalized = StringPattern.normalize(patterns, MaxComputedStrings)
      if normalized.size == patterns.size then objects
      else (objects -- computed) ++ normalized.map(computedStringObject(_, computed.head.cls))

  // the abstract object of the computed strings that the pattern describes
  def computedStringObject(pattern: StringPattern, stringClass: ClassFile): AbstractObject =
    PlainObject(PowersetAddr(Addr.Object(Site.ComputedString(pattern))), stringClass, Map())

  // arrays with the same allocation site and type are merged, joining their lengths
  private def normalizeArrays(arrays: Iterable[AbstractArray]): Set[AbstractArray] =
    arrays.groupBy(a => (a.aid, a.elements, a.arrayType)).map { case ((aid, elements, arrayType), as) =>
      val length = as.map(_.knownLength).reduce((l1, l2) => if l1 == l2 then l1 else None)
      AbstractArray(aid, elements, arrayType, length)
    }.toSet

  private def sameArraySite(a1: AbstractArray, a2: AbstractArray): Boolean =
    a1.arrayType == a2.arrayType && a1.aid == a2.aid && a1.elements == a2.elements

  given combineRef[W <: Widening]: Combine[RefValue, W] with
    override def apply(v1: RefValue, v2: RefValue): MaybeChanged[RefValue] =
      // a reference that is identical to or subsumed by the first one does not change it
      if ((v1 eq v2) || ((!v2.maybeNull || v1.maybeNull) && (!v2.unknown || v1.unknown) &&
          v2.objects.subsetOf(v1.objects) && v2.arrays.subsetOf(v1.arrays) && v2.origins.subsetOf(v1.origins))) then
        return MaybeChanged.Unchanged(v1)
      // the computed strings of v1 are normalized already: only new computed strings of v2 need a normalization
      val objects = v1.objects ++ v2.objects
      val newComputed = (objects ne v1.objects) && (v2.objects -- v1.objects).exists(isComputedString)
      // the arrays of v1 are normalized already: only a new array of v2 with the site and type of another one needs a
      // normalization
      val newArrays = v2.arrays -- v1.arrays
      val arrays =
        if newArrays.isEmpty then v1.arrays
        else if newArrays.size == 1 && !v1.arrays.exists(a => sameArraySite(a, newArrays.head)) then v1.arrays ++ newArrays
        else normalizeArrays(v1.arrays ++ newArrays)
      val joined = AbstractReference(
        if newComputed then mergeComputedStrings(objects) else objects,
        arrays,
        v1.maybeNull || v2.maybeNull,
        v1.unknown || v2.unknown,
        v1.origins ++ v2.origins)
      MaybeChanged(joined, v1)

  // the unknown value of an element of the array. An element cell that may be unbound is read as the join of its value
  // with this value: it must have the type of the elements (the untyped TopValue has no size category, which, e.g.,
  // dup2 needs).
  def elementTop(a: AbstractArray): Value = topOf(a.arrayType.componentType)

  // the unknown value that the array load instruction at the site reads from an unknown array
  def loadedTop(site: Site): Value = site match
    case Site.Instruction(m, pc) if m != null && m.body.isDefined => m.body.get.instructions(pc) match
      case org.opalj.br.instructions.LALOAD => topOf(LongType)
      case org.opalj.br.instructions.DALOAD => topOf(DoubleType)
      case org.opalj.br.instructions.FALOAD => topOf(FloatType)
      case org.opalj.br.instructions.IALOAD | org.opalj.br.instructions.BALOAD | org.opalj.br.instructions.CALOAD |
           org.opalj.br.instructions.SALOAD => topOf(IntegerType)
      case org.opalj.br.instructions.AALOAD => topOf(ClassType.Object)
      case _ => Value.TopValue
    case _ => Value.TopValue

  // whether the array load instruction at the site can read from an array of the component type
  def loads(site: Site, componentType: FieldType): Boolean = site match
    case Site.Instruction(m, pc) if m != null && m.body.isDefined => (m.body.get.instructions(pc), componentType) match
      case (org.opalj.br.instructions.LALOAD, t) => t == LongType
      case (org.opalj.br.instructions.DALOAD, t) => t == DoubleType
      case (org.opalj.br.instructions.FALOAD, t) => t == FloatType
      case (org.opalj.br.instructions.IALOAD, t) => t == IntegerType
      case (org.opalj.br.instructions.BALOAD, t) => t == ByteType || t == BooleanType
      case (org.opalj.br.instructions.CALOAD, t) => t == CharType
      case (org.opalj.br.instructions.SALOAD, t) => t == ShortType
      case (org.opalj.br.instructions.AALOAD, t) => t.isReferenceType
      case _ => true
    case _ => true

  // the unknown value of a type
  def topOf(ty: Type): Value = ty match
    case BooleanType | ByteType | CharType | ShortType | IntegerType => Value.Int32(topI32)
    case FloatType => Value.Float32(topF32)
    case LongType => Value.Int64(topI64)
    case DoubleType => Value.Float64(topF64)
    case _: ReferenceType => Value.ReferenceValue(topRef)
    case VoidType => Value.Void
    case _ => Value.TopValue

  // joins the results and effects of the alternative computations
  private[analyses] def joinAll[A](alternatives: Seq[() => A])(using WithJoin[A]): A =
    if alternatives.isEmpty then throw IllegalStateException("no alternatives to join")
    mapJoin(alternatives, _())

  // the alternatives of an operation on a reference, one for each value that the reference may point to. A reference
  // that points to no value (e.g., the result of a cast that no object of the reference passes, on a path that a
  // branch whose condition is not exact does not exclude) occurs only on infeasible paths: the result of the operation
  // is then the given unknown value, which is sound.
  private def onTargets[A](alternatives: Seq[() => A])(unknown: => A)(using WithJoin[A]): A =
    if alternatives.isEmpty then unknown else joinAll(alternatives)

  // the result of an operation on a reference that points to no value (an infeasible path, see onTargets): a reference
  // to no value for reference types (an unknown object would flow to the joins with the feasible paths), the top of
  // the other types
  private def infeasibleResult(t: Type): Value = t match
    case _: ReferenceType => Value.ReferenceValue(AbstractReference(Set(), Set(), false, false))
    case _ => topOf(t)

  // libraryMethod: the summarized library method that is called by a call of the static method on an unknown object.
  // unknownCall: the effects on the arguments of a call of a method of an unknown object that is not summarized (as
  // the effects of a library method without a model, see AbstractInterpreter.Instance.unmodeledLibraryMethod).
  // trimmed: whether the object of the class has no heap cell for the field (Opts.trimLibraryFields): its reads are
  // unknown and its writes are ignored
  class AbstractObjectOps(libraryMethod: StaticMth => Option[Method], unknownCall: (Site, StaticMth, RefValue, Seq[Value]) => Value,
                          trimmed: (ClassFile, FieldIdent) => Boolean = (_, _) => false,
                          containerKind: (AddrSet, ClassFile) => Option[ContainerKind] = (_, _) => None)(using alloc: Allocator[Addr, Site], store: Store[Addr, Value, WithJoin], project: Project[URL], failure: Failure, eff: EffectStack, throwClass: ThrowClass, jv: WithJoin[Value], ju: WithJoin[Unit])
    extends ObjectOps[FieldName, Addr, Value, ClassFile, RefValue, Site, Method, StaticMth, I32, InvokeContext, FieldAccessContext, WithJoin]:

    // collections and maps of the JDK have no fields (AbstractCollection, AbstractMap), only the fields that the
    // classes of the program declare (of a subclass of a collection class)
    override def makeObject(oid: Addr, c: ClassFile, fields: Seq[(Value, Site, FieldName)]): RefValue =
      def fieldAddrs(fs: Seq[(Value, Site, FieldName)]) = fs.map: (v, site, name) =>
        val addr = alloc(site)
        store.write(addr, v)
        (name, addr)
      .toMap
      containerKind(oid, c) match
        case Some(kind) => objectRef(makeContainer(oid, c, kind, fieldAddrs(fields.filter((_, _, name) => !project.isLibraryType(name.declaringClass)))))
        case None => objectRef(PlainObject(oid, c, fieldAddrs(fields)))

    private def npe(site: Site): Nothing = throwClass(site)(ClassType.NullPointerException)

    override def getField(context: FieldAccessContext)(ref: RefValue, identifier: FieldName): Value =
      val (site, accessingClass) = context
      val field = resolveField(identifier, accessingClass.thisType)(using throwClass(site)).getIdent
      val reads: Seq[() => Value] = ref.objects.toSeq.map: o =>
        () => o.fields.get(field) match
          case Some(addr) => store.read(addr).getOrElse(topOf(field.fieldType))
          case None if trimmed(o.cls, field) || !o.isInstanceOf[PlainObject] => topOf(field.fieldType)
          case None => throwClass(site)(ClassTypeValues.IncompatibleClassChangeError)
      onTargets(reads ++
        Option.when(ref.unknown)(() => withOrigin(s"field ${field.declaringClass.toJava}.${field.name} of an unknown object", ref.origins)(topOf(field.fieldType))) ++
        Option.when(ref.arrays.nonEmpty)(() => throwClass(site)(ClassTypeValues.LinkageError)) ++
        Option.when(ref.mayBeNull)(() => npe(site)))(infeasibleResult(field.fieldType))

    override def setField(context: FieldAccessContext)(ref: RefValue, identifier: FieldName, v: Value): JOption[WithJoin, Unit] =
      val (site, accessingClass) = context
      val field = resolveField(identifier, accessingClass.thisType)(using throwClass(site)).getIdent
      val writes: Seq[() => Unit] = ref.objects.toSeq.map: o =>
        () => o.fields.get(field) match
          case Some(addr) => store.write(addr, v)
          case None if trimmed(o.cls, field) || !o.isInstanceOf[PlainObject] => ()
          case None => throwClass(site)(ClassTypeValues.IncompatibleClassChangeError)
      onTargets(writes ++
        // writes to unknown objects are ignored
        Option.when(ref.unknown)(() => ()) ++
        Option.when(ref.arrays.nonEmpty)(() => throwClass(site)(ClassTypeValues.LinkageError)) ++
        Option.when(ref.mayBeNull)(() => npe(site)))(())
      JOptionA.Some(())

    override def invokeMethod(context: InvokeContext)(staticMethod: StaticMth, ref: RefValue, args: Seq[Value])(invoke: (RefValue, Method, Seq[Value]) => Value): Value =
      val (site, invokeType, callingClass) = context
      val objectCalls: Seq[() => Value] = ref.objects.toSeq.map: o =>
        () =>
          if isLibraryView(o) then
            // the class of a view (see AbstractJDKModels) is the class of the JDK that the library method allocates
            // (e.g., ArrayList$Itr), whose method the call selects, or the interface that the library method declares,
            // whose method (or that of Object) the models handle (or of the declaring class of the method, for the
            // interfaces of proxies, whose class is Proxy)
            viewMethod(o.cls, staticMethod).orElse(declaredMethod(o.cls, staticMethod)).orElse(project.classFile(staticMethod.declaringClass).flatMap(declaredMethod(_, staticMethod))) match
              case Some(mth) => invoke(objectRef(o), mth, args)
              case None => topOf(staticMethod.descriptor.returnType)
          else
            val selected = selectMethodForInvocation(invokeType, staticMethod, o.cls, callingClass)(using throwClass(site))
            invoke(objectRef(o), selected, args)
      // arrays only have the methods of java.lang.Object
      val arrayCalls: Seq[() => Value] = ref.arrays.toSeq.map: a =>
        () =>
          val resolved = resolveMethod(staticMethod.copy(declaringClass = ClassType.Object), callingClass.thisType)(using throwClass(site))
          invoke(arrayRef(a), resolved, args)
      onTargets(objectCalls ++ arrayCalls ++
        // methods of unknown objects are not analyzed, unless they are summarized library methods
        Option.when(ref.unknown)(() => libraryMethod(staticMethod) match
          case Some(mth) => invoke(ref.copy(objects = Set(), arrays = Set(), maybeNull = false), mth, args)
          case None => unknownCall(site, staticMethod, ref, args)) ++
        Option.when(ref.mayBeNull)(() => npe(site)))(infeasibleResult(staticMethod.descriptor.returnType))

    override def makeNull(): RefValue = nullRef

    override def isNull(ref: RefValue): I32 =
      if ref.isDefinitelyNull then int32(1)
      else if ref.isDefinitelyNonNull then int32(0)
      else topI32

  class AbstractArrayOps(using alloc: Allocator[Addr, Site], store: Store[Addr, Value, WithJoin], project: Project[URL], eff: EffectStack, throwClass: ThrowClass, jv: WithJoin[Value], ju: WithJoin[Unit])
    extends ArrayOps[Addr, I32, Value, RefValue, ArrayType, ArrayOpContext, WithJoin]:

    given joinOptValue: WithJoin[JOptionA[Value]] = MakeJoined
    given joinOptUnit: WithJoin[JOptionA[Unit]] = MakeJoined
    given joinI32: WithJoin[I32] = MakeJoined

    // all elements of an array are summarized by a single address.
    // the number of dimensions distinguishes the arrays of a multianewarray instruction.
    override def makeArray(ctx: ArrayOpContext)(aid: Addr, defaultValue: => Value, arrayType: AType, arraySize: I32): RefValue =
      makeArrayOfLength(ctx)(aid, defaultValue, arrayType, constantLength(ctx, arrayType))

    def makeArrayOfLength(ctx: ArrayOpContext)(aid: Addr, defaultValue: => Value, arrayType: AType, length: Option[Int]): RefValue =
      val elements = alloc(Site.ArrayElementInitialization(ctx, arrayType.dimensions))
      store.write(elements, defaultValue)
      arrayRef(AbstractArray(aid, elements, arrayType, length))

    // the length of the arrays of a newarray or anewarray instruction whose length is pushed by the instruction right
    // before it (iconst, bipush, sipush, ldc), unless another path joins between the two instructions
    private def constantLength(site: Site, arrayType: AType): Option[Int] = site match
      case Site.Instruction(m, pc) if m != null && m.body.isDefined =>
        val code = m.body.get
        code.instructions(pc) match
          case _: org.opalj.br.instructions.NEWARRAY | _: org.opalj.br.instructions.ANEWARRAY if pc > 0 =>
            val prev = code.pcOfPreviousInstruction(pc)
            if prev < 0 || joinsAt(m, pc) then None
            else code.instructions(prev) match
              case c: org.opalj.br.instructions.LoadConstantInstruction[?] => c.value match
                case i: Int => Some(i)
                case _ => None
              case _ => None
          case _ => None
      case _ => None

    private val joins = scala.collection.mutable.Map[Method, org.opalj.collection.immutable.IntTrieSet]()
    private def joinsAt(m: Method, pc: Int): Boolean =
      joins.getOrElseUpdate(m, m.body.get.cfJoins).contains(pc) ||
        m.body.get.exceptionHandlers.exists(_.handlerPC == pc)

    // whether the index is within the bounds of the array: Some(true/false) if known, None otherwise
    private def inBounds(a: AbstractArray, idx: I32): Option[Boolean] = (a.length, idx) match
      // an array of length 0 has no elements (e.g., the shared empty arrays of the JDK's collections): every index is
      // out of bounds, also an unknown one
      case _ if a.knownLength.contains(0) => Some(false)
      case (_, IntConst(i)) if a.knownLength.isDefined => Some(0 <= i && i < a.knownLength.get)
      case (_, IntConst(i)) if i < 0 => Some(false)
      case _ => None

    private def withArrays[A](ctx: ArrayOpContext, ref: RefValue)(onArray: AbstractArray => A)(onUnknown: => A)(using WithJoin[A]): A =
      onTargets(ref.arrays.toSeq.map(a => () => onArray(a)) ++
        Option.when(ref.unknown)(() => onUnknown) ++
        Option.when(ref.objects.nonEmpty)(() => throw IllegalStateException(s"array operation at $ctx on object $ref")) ++
        Option.when(ref.mayBeNull)(() => throwClass(ctx)(ClassType.NullPointerException)))(onUnknown)

    // the elements of the array, with the top of the component type in place of an untyped top. The elements of an
    // array of a reference component type are instances of the component type or null (aastore and System.arraycopy
    // check it): objects and arrays of other types in the element cell are imprecisions of the analysis, e.g., of
    // arrays of different types that share their element cell because they are allocated at the same site (the
    // generic ArrayUtil.growExact of lucene allocates all grown arrays with Array.newInstance), and are removed.
    private def element(a: AbstractArray): Value = store.read(a.elements).getOrElse(elementTop(a)) match
      case Value.TopValue => elementTop(a)
      case Value.ReferenceValue(r) if a.arrayType.componentType.isReferenceType =>
        Value.ReferenceValue(instancesOf(r, a.arrayType.componentType.asReferenceType))
      case v => v

    // the objects and arrays of the reference that may be instances of the type (classes that the class hierarchy does
    // not know are kept; the concrete class of a view of a library model is unknown, so views are kept unless the type
    // is an array type)
    private def instancesOf(r: RefValue, t: ReferenceType): RefValue =
      val hierarchy = project.classHierarchy
      def known(ty: ReferenceType): Boolean = ty match
        case at: ArrayType => at.elementType match
          case ct: ClassType => hierarchy.isKnown(ct)
          case _ => true
        case ct: ClassType => hierarchy.isKnown(ct)
      def mayBe(ty: ReferenceType): Boolean = !known(ty) || !known(t) || hierarchy.isSubtypeOf(ty, t)
      val objects = r.objects.filter(o => mayBe(o.cls.thisType) || (isLibraryView(o) && viewMayBe(o, t)(using project)))
      val arrays = r.arrays.filter(arr => mayBe(arr.arrayType))
      if (objects.size == r.objects.size) && (arrays.size == r.arrays.size) then r
      else r.copy(objects = objects, arrays = arrays)

    override def get(ctx: ArrayOpContext)(ref: RefValue, idx: I32): JOption[WithJoin, Value] =
      // the verifier guarantees that the array has the component type the load instruction reads: arrays of another
      // component type are imprecisions of the analysis, and joining their elements would give an untyped top
      val loaded = ref.copy(arrays = ref.arrays.filter(a => loads(ctx, a.arrayType.componentType)))
      withArrays[JOptionA[Value]](ctx, loaded) { a =>
        inBounds(a, idx) match
          case Some(true) => JOptionA.Some(element(a))
          case Some(false) => JOptionA.None()
          case None => JOptionA.NoneSome(element(a))
      } (JOptionA.NoneSome(withOrigin("element of an unknown array", ref.origins)(loadedTop(ctx))))

    override def set(ctx: ArrayOpContext)(ref: RefValue, idx: I32, v: Value): JOption[WithJoin, Unit] =
      withArrays[JOptionA[Unit]](ctx, ref) { a =>
        inBounds(a, idx) match
          case Some(true) => storeCheck(ctx, Some(a.arrayType.componentType), v) { store.write(a.elements, v); JOptionA.Some(()) }
          case Some(false) => JOptionA.None()
          case None => storeCheck(ctx, Some(a.arrayType.componentType), v) { store.write(a.elements, v); JOptionA.NoneSome(()) }
      } (storeCheck(ctx, None, v)(JOptionA.NoneSome(())))

    // the check of aastore: storing an object that is not an instance of the component type of the array throws an
    // ArrayStoreException. componentType is None for unknown arrays.
    private def storeCheck(ctx: ArrayOpContext, componentType: Option[FieldType], v: Value)(store: => JOptionA[Unit]): JOptionA[Unit] =
      val violation: Option[Boolean] = (componentType, v) match
        case (Some(_: BaseType), _) => Some(false)
        case (_, Value.ReferenceValue(r)) =>
          val types: Seq[ReferenceType] = r.objects.toSeq.map(_.cls.thisType) ++ r.arrays.toSeq.map(_.arrayType)
          val decisions = componentType match
            case Some(ct: ReferenceType) => types.map(t => !project.classHierarchy.isSubtypeOf(t, ct)).toSet ++
              (if r.maybeNull then Set(false) else Set()) ++ (if r.unknown then Set(true, false) else Set())
            // the component type of an unknown array is unknown
            case _ => (if types.nonEmpty || r.unknown then Set(true, false) else Set()) ++ (if r.mayBeNull then Set(false) else Set())
          if decisions == Set(true) then Some(true) else if decisions.contains(true) then None else Some(false)
        case (_, Value.TopValue) => None
        case _ => Some(false)
      violation match
        case Some(false) => store
        case Some(true) => throwClass(ctx)(ClassType.ArrayStoreException)
        case None => joinAll(Seq(() => store, () => throwClass(ctx)(ClassType.ArrayStoreException)))

    override def length(ctx: ArrayOpContext)(ref: RefValue): I32 =
      withArrays[I32](ctx, ref)(_.length)(topI32)

  // the content of interned string literals (see Instance.makeStringObj)
  def literal(o: AbstractObject): Option[String] =
    val addrs = o.oid.addrs
    if addrs.size != 1 then None else addrs.head match
      case Addr.Object(Site.StringLiteral(s)) => Some(s)
      case _ => None

  // the pattern of a computed string (see Instance.computedString)
  def computedPattern(o: AbstractObject): Option[StringPattern] =
    // called for every object of every join of references (mergeComputedStrings): the class is checked first
    if o.cls.thisType != ClassType.String then None
    else
      val addrs = o.oid.addrs
      if addrs.size != 1 then None
      else addrs.head match
        case Addr.Object(Site.ComputedString(p)) => Some(p)
        case _ => None

  def isComputedString(o: AbstractObject): Boolean = computedPattern(o).isDefined

  // the content of a string whose content the analysis tracks: a literal or a computed string
  def stringPattern(o: AbstractObject): Option[StringPattern] =
    literal(o).map(StringPattern.Exact(_)).orElse(computedPattern(o))

  // the content of a string that is known exactly
  def exactString(o: AbstractObject): Option[String] = stringPattern(o).flatMap(_.exact)

  // the patterns of the strings that a reference may point to, apart from null: None if it may point to an object
  // whose content is not tracked (an unknown object, an array, an object that is not a string, or a string allocated
  // by the program, e.g., with `new String(chars)`)
  def stringPatterns(r: RefValue): Option[Seq[StringPattern]] =
    if r.unknown || r.arrays.nonEmpty then None
    else
      val patterns = r.objects.toSeq.map(stringPattern)
      if patterns.exists(_.isEmpty) then None else Some(patterns.flatten.distinct)

  // the pattern of all strings that a reference may point to, apart from null (Top if their content is not tracked)
  def stringContent(r: RefValue): StringPattern =
    stringPatterns(r).flatMap(StringPattern.joinAll).getOrElse(StringPattern.Top)

  // the allocation site of an abstract object, if it is unique
  def objectSite(o: AbstractObject): Option[Site] =
    val addrs = o.oid.addrs
    if addrs.size != 1 then None else addrs.head match
      case Addr.Object(site) => Some(site)
      case _ => None

  // objects that the models of library methods return to give access to the contents of collections (AbstractJDKModels)
  def isLibraryView(o: AbstractObject): Boolean = objectSite(o) match
    case Some(Site.LibraryView(_, _)) => true
    case _ => false

  // whether a view (see isLibraryView) may be an instance of the type: the concrete class of a view is an unknown
  // subclass of its class (the class of the JDK that the library method allocates, or the interface that it declares),
  // so it may be an instance of a class or interface of the libraries that one of the subclasses of its class in the
  // libraries extends (a view of a map entry, HashMap$Node, is not a String or a Comparable), but not of an array type.
  // It is an instance of a type of the program only if its class is a subtype, or if it is an object whose class the
  // program may provide: a proxy or a lambda (which implement interfaces of the program) or an object that a library
  // method without a model returns. The other views (of the contents of collections and maps, the collections with
  // their own contents, class loaders, resources and futures) are objects of the JDK, whose classes do not extend the
  // types of the program.
  def viewMayBe(o: AbstractObject, ty: ReferenceType)(using project: Project[URL]): Boolean = ty match
    case _: ArrayType => false
    case ct: ClassType =>
      !project.classHierarchy.isKnown(ct) || project.classHierarchy.isSubtypeOf(o.cls.thisType, ct) ||
        (project.isLibraryType(ct) && librarySubclassMayBe(o.cls.thisType, ct)) || (objectSite(o) match
          case Some(Site.LibraryView(abstractions.ViewKind.Proxy | abstractions.ViewKind.Lambda(_, _) | abstractions.ViewKind.Returned, _)) => true
          case _ => false)

  // whether a class of the libraries, or one of its subclasses there, is a subtype of the type (cached per project, as
  // the analysis asks for the same pairs of classes at many casts and calls)
  private def librarySubclassMayBe(cls: ClassType, ty: ClassType)(using project: Project[URL]): Boolean =
    val cache = subclassMayBeCache.synchronized:
      subclassMayBeCache.computeIfAbsent(project, _ => java.util.concurrent.ConcurrentHashMap[(ClassType, ClassType), Boolean]())
    cache.computeIfAbsent((cls, ty), _ =>
      val hierarchy = project.classHierarchy
      !hierarchy.isKnown(cls) || hierarchy.allSubtypes(cls, reflexive = true).exists(s => hierarchy.isSubtypeOf(s, ty)))

  private val subclassMayBeCache =
    java.util.WeakHashMap[Project[URL], java.util.concurrent.ConcurrentHashMap[(ClassType, ClassType), Boolean]]()

  // the exceptions in the throws clause of a method (the analysis assumes that library methods without a model or
  // summary only throw these)
  def declaredExceptions(m: Method): Seq[ClassType] = m.exceptionTable.toSeq.flatMap(_.exceptions)

  // the access methods of VarHandle (signature polymorphic, JVM spec §2.9.3) declare no exceptions, but throw the
  // exceptions of their access: NullPointerException, ClassCastException, IndexOutOfBoundsException (array elements
  // and byte array views), IllegalStateException (misaligned atomic accesses of byte array views),
  // UnsupportedOperationException (unsupported access modes). The invocation methods of MethodHandle (invokeExact,
  // invoke) declare Throwable, but the invoke instructions name them with the descriptors of the call sites, which
  // their declarations do not have.
  def accessExceptions(declaringClass: ReferenceType, name: String)(using project: Project[URL]): Seq[ClassType] =
    def polymorphic(cls: ClassType) = declaringClass == cls && project.classFile(cls).exists(_.methods.exists(m =>
      m.name == name && m.isNative && m.isVarargs && m.parameterTypes == Seq(ArrayType(ClassType.Object))))
    if polymorphic(ClassType("java/lang/invoke/VarHandle")) then Seq(ClassType("java/lang/RuntimeException"))
    else if polymorphic(ClassType("java/lang/invoke/MethodHandle")) then Seq(ClassType.Throwable)
    else if isAnnotationElement(declaringClass, name) then annotationElementExceptions
    else if isStreamMethod(declaringClass) then Seq(ClassType("java/lang/IllegalStateException"))
    else Seq()

  // the operations of streams throw IllegalStateException if the stream has already been operated upon or closed
  // (e.g., a stream of StackWalker.walk that is used after the walk)
  private val streamInterfaces = Set("BaseStream", "Stream", "IntStream", "LongStream", "DoubleStream").map(n => ClassType(s"java/util/stream/$n"))

  private def isStreamMethod(declaringClass: ReferenceType)(using project: Project[URL]): Boolean = declaringClass match
    case ct: ClassType => streamInterfaces.contains(ct) || streamInterfaces.exists(s => project.classHierarchy.isSubtypeOf(ct, s) && project.isLibraryType(ct))
    case _ => false

  // the elements of annotations (the methods of an annotation interface, which the annotation proxies of the library
  // implement, AnnotationInvocationHandler) throw the exceptions of values that cannot be resolved: an enum constant
  // or a class that does not exist at run time, an element of another type than the one in the class file, or an
  // element without value (an annotation compiled against another version of the annotation interface)
  private val annotationElementExceptions: Seq[ClassType] = Seq(
    ClassType("java/lang/EnumConstantNotPresentException"), ClassType("java/lang/TypeNotPresentException"),
    ClassType("java/lang/annotation/AnnotationTypeMismatchException"), ClassType("java/lang/annotation/IncompleteAnnotationException"))

  private def isAnnotationElement(declaringClass: ReferenceType, name: String)(using project: Project[URL]): Boolean =
    declaringClass match
      case ct: ClassType => project.classFile(ct).exists(cf => cf.isAnnotationDeclaration &&
        cf.methods.exists(m => m.name == name && m.isAbstract && m.descriptor.parametersCount == 0))
      case _ => false

  // the declaration of a method in an interface, its superinterfaces or Object
  def declaredMethod(cf: ClassFile, m: StaticMethodDeclaration)(using project: Project[URL]): Option[Method] =
    (Iterator(cf) ++ project.classHierarchy.allSupertypes(cf.thisType, false).iterator.flatMap(project.classFile) ++
      project.classFile(ClassType.Object).iterator)
      .flatMap(_.findMethod(m.name, m.descriptor)).nextOption()

  // the method of a class of the JDK that a virtual call on a view of that class selects: the method of the class or
  // of its superclasses that is not abstract, or a default method of its interfaces
  def viewMethod(cf: ClassFile, m: StaticMethodDeclaration)(using project: Project[URL]): Option[Method] =
    if cf.isInterfaceDeclaration then None
    else
      def superclasses(c: ClassType): Iterator[ClassFile] =
        project.classFile(c).iterator.flatMap(cf => Iterator(cf) ++ cf.superclassType.iterator.flatMap(superclasses))
      superclasses(cf.thisType).flatMap(_.findMethod(m.name, m.descriptor)).find(m => !m.isAbstract && !m.isStatic)
        .orElse(project.classHierarchy.allSupertypes(cf.thisType, false).iterator.flatMap(project.classFile)
          .filter(_.isInterfaceDeclaration).flatMap(_.findMethod(m.name, m.descriptor)).find(m => !m.isAbstract && !m.isStatic))

  // the type represented by an abstract class object (see Instance.classObject)
  def classObjectType(o: AbstractObject): Option[Type] = objectSite(o) match
    case Some(Site.ClassObject(t)) => Some(t)
    case _ => None

  // the content of a reference that definitely points to strings with the same, exactly known content (string
  // literals or computed strings)
  def knownString(r: RefValue): Option[String] =
    if r.maybeNull || r.objects.isEmpty then None
    else stringPatterns(r).flatMap(StringPattern.joinAll).flatMap(_.exact)

  // reference equality (if_acmpeq, if_acmpne, Object.equals): booleans are abstracted by the unit domain (see
  // abstractions.Numbers), which cannot represent a decision, so the references are not compared
  given AbstractRefEqOps: EqOps[RefValue, Bool] with
    override def equ(r1: RefValue, r2: RefValue): Bool = topBool
    override def neq(r1: RefValue, r2: RefValue): Bool = topBool

  // The result of the analysis in rounds with a global heap: the instance of the final round (in which the heap did
  // not grow), the result of that round, and the number of rounds.
  case class Rounds[I, R](instance: I, result: R, rounds: Int)

  // Runs an analysis in rounds with a global heap (Instance with globalHeap = true). Every round analyzes the program
  // from scratch (fresh fixpoint caches) with the heap of the previous round as global heap, until a round does not
  // grow the heap. In the final round, every read of the heap sees the final heap and the analysis writes nothing new,
  // so the result of the final round is sound (theorem round_sound in sturdy-fixpoint-lean: the round is a fixpoint
  // computation of a sound fixpoint algorithm for the abstract interpreter specialized to the final heap).
  // `mk` creates the instance of a round from its initial heap, `run` runs the analysis in it. Exceptions and failures
  // of the analyzed program (e.g., a main method that always throws) end a round like a result; the one of the final
  // round is rethrown.
  //
  // With Opts.cacheAcrossRounds, all rounds run in the same instance, which keeps its fixpoint cache: after a round,
  // the cache entries that read an address whose value changed in the round, or that are not stable, are removed
  // (Instance.startNextRound), and the next round starts in the initial state of the effects (except the heap). A kept
  // entry read the same values as the computation of its node in the final round, so it is the result of that
  // computation.
  def inRounds[I <: Instance, R](mk: Map[abstractions.Addr, Value] => I, initialHeap: Map[abstractions.Addr, Value] = Map(),
                                 maxRounds: Int = 1000)(run: I => R): Rounds[I, R] =
    if Opts.cacheAcrossRounds then return inRoundsWithCache(mk, initialHeap, maxRounds)(run)
    var heap = initialHeap
    var round = 0
    while true do
      round += 1
      val interp = mk(heap)
      interp.startRoundTracking()
      val version = storeVersion(interp)
      val result = try Right(run(interp)) catch case e: SturdyThrowable => Left(e)
      val grown = interp.store.getState
      // Opts.endWithoutConfirmingRound: a round that read no value that a later write of the round grew is a round in
      // the heap at its end (see inRoundsWithCache)
      if storeVersion(interp) == version || Opts.endWithoutConfirmingRound && !interp.roundDirty then result match
        case Right(r) => return Rounds(interp, r, round)
        case Left(e) => throw e
      if round >= maxRounds then throw IllegalStateException(s"the heap still grows after $maxRounds rounds")
      heap = grown
    throw IllegalStateException("unreachable")

  // the version of the global store of the instance (see GlobalMonotone): it increases exactly when the store grows
  private def storeVersion(interp: Instance): Long = interp.store match
    case s: AStoreMonotone[?, ?, ?] => s.version
    case _ => throw IllegalStateException("rounds need a global store")

  private def inRoundsWithCache[I <: Instance, R](mk: Map[abstractions.Addr, Value] => I, initialHeap: Map[abstractions.Addr, Value],
                                                  maxRounds: Int)(run: I => R): Rounds[I, R] =
    val interp = mk(initialHeap)
    val initialState = interp.effectStack.getAllState
    var heap = interp.store.getState
    // with Opts.globalClassState, the global tables at the end of the previous round
    var tables: Map[Any, Any] = null
    var round = 0
    while true do
      round += 1
      if round > 1 then interp.effectStack.setAllState(initialState)
      interp.resetRound()
      interp.roundStarted(round)
      interp.startRoundTracking()
      val version = storeVersion(interp)
      val result = try Right(run(interp)) catch case e: SturdyThrowable => Left(e)
      val grown = interp.store.getState
      val grownTables = interp.classStateSnapshot
      // Opts.endWithoutConfirmingRound: a round that read no value that a later write of the round grew (and reused
      // no result of an earlier round that read a value that grew before the reuse) is a round in the heap at its
      // end, which a confirming round would repeat (roundsEarly_sound in sturdy-fixpoint-lean)
      val clean = Opts.endWithoutConfirmingRound && !interp.roundDirty
      if (storeVersion(interp) == version || clean) && (tables == null && grownTables.isEmpty || grownTables == tables) then
        interp.roundsFinished()
        result match
          case Right(r) => return Rounds(interp, r, round)
          case Left(e) => throw e
      if round >= maxRounds then throw IllegalStateException(s"the heap still grows after $maxRounds rounds")
      def same(a: Any, b: Any) = (a.asInstanceOf[AnyRef] eq b.asInstanceOf[AnyRef]) || a == b
      val changed = grown.iterator.collect { case (a, v) if !heap.get(a).exists(same(_, v)) => a: Any }.toSeq
      val previousTables = if tables == null then Map[Any, Any]() else tables
      val changedTables = (grownTables.keySet ++ previousTables.keySet).filter(k => !(grownTables.get(k), previousTables.get(k)).match
        case (Some(a), Some(b)) => same(a, b)
        case _ => false).toSeq
      interp.startNextRound(changed ++ changedTables)
      heap = grown
      tables = grownTables
    throw IllegalStateException("unreachable")

  // Runs the constant analysis: with a global heap (the default) in rounds, returning the instance and result of the
  // final round; with a flow-sensitive heap (globalHeap = false) in a single instance.
  def analyze[R](proj: Project[URL], globalHeap: Boolean = true, objectSensitivity: ObjectSensitivity = ObjectSensitivity.configured)
                (run: Instance => R): Rounds[Instance, R] =
    if globalHeap then inRounds(heap => Instance(proj, heap, globalHeap = true, objectSensitivity))(run)
    else
      val interp = Instance(proj, Map(), globalHeap = false, objectSensitivity)
      Rounds(interp, run(interp), 1)

  // Object sensitivity: the analysis distinguishes the invocations of an instance method by the allocation sites of
  // their receiver, of the receiver of the method that allocated the receiver, and so on, up to k sites (k-object
  // sensitivity; static methods are analyzed in the context of their caller). With heap cloning (heap > 0), the
  // objects (and their fields and the elements of arrays) that a method allocates in a context are distinguished by
  // the first `heap` sites of the context (Site.InContext). k = 0 (the default) is the context-insensitive analysis.
  // The environment variable STURDY_OBJ_SENS (or the system property sturdy.objSens) sets the default: "k" (with
  // heap = k - 1, e.g., "2" is 2-object sensitivity with a 1-object heap) or "k,heap".
  case class ObjectSensitivity(k: Int, heap: Int):
    require(k >= 0 && heap >= 0 && heap <= k, s"invalid object sensitivity: k = $k, heap = $heap")
    def enabled: Boolean = k > 0
    override def toString: String = if !enabled then "context-insensitive" else s"$k-object sensitive, heap context $heap"

  object ObjectSensitivity:
    val none: ObjectSensitivity = ObjectSensitivity(0, 0)
    def parse(spec: String): ObjectSensitivity = spec.split(",").map(_.trim).filter(_.nonEmpty).map(_.toInt).toSeq match
      case Seq() => none
      case Seq(k) => ObjectSensitivity(k, (k - 1).max(0))
      case Seq(k, h) => ObjectSensitivity(k, h)
      case _ => throw IllegalArgumentException(s"invalid object sensitivity: $spec")
    lazy val configured: ObjectSensitivity =
      sys.env.get("STURDY_OBJ_SENS").orElse(sys.props.get("sturdy.objSens")).map(parse).getOrElse(none)

  // globalHeap: the store is a global state that only grows (see Instance.stateEffects); the analysis must then be run
  // in rounds (analyze, inRounds). With globalHeap = false, the heap is flow-sensitive and part of the states of the
  // fixpoint algorithm.
  class Instance(proj: Project[URL], initStore: Map[abstractions.Addr, Value], globalHeap: Boolean = true,
                 val objectSensitivity: ObjectSensitivity = ObjectSensitivity.configured) extends GenericInstance:
    useInternersOf(proj)
    // Whether the store is a global state that only grows (its updates are weak). A global store is not part of the
    // states of the effect stack: not of the in- and out-states of fixpoint nodes, not of the states of jumps,
    // returns and exceptions, and not of the joins of alternative computations, whose writes accumulate in the
    // store. The analysis must then run in rounds until the store does not grow anymore (see inRounds and the
    // soundness proof in sturdy-fixpoint-lean).
    private def globalStore: Boolean = globalHeap

    // the operand frame that remains after a jump, return or exception is meaningless (its handler restores the state
    // carried by the exception); it is cleared, such that it does not mix with the operand frames of alternative
    // computations or of other iterations of fixpoint nodes, which may have a different height
    override protected def leaveThrownState(): Unit = stack.clearCurrentOperandFrame()

    // with Opts.cacheAcrossRounds: the reads of the heap by the computations of fixpoint nodes, and the iteration
    // combinator that holds the fixpoint cache. With Opts.endWithoutConfirmingRound, the tracker also tells whether a
    // round read a value that a later write of the round grew (ReadTracker.dirty), also without Opts.cacheAcrossRounds.
    private val readTracker: fix.ReadTracker =
      if globalHeap && (Opts.cacheAcrossRounds || Opts.endWithoutConfirmingRound) then fix.ReadTracker() else null
    // diagnostics (STURDY_REDUNDANCY=1, needs Opts.cacheAcrossRounds): the computations of methods that repeat an
    // earlier computation of the same method with the same in-state and the same observed inputs (see
    // fix.RedundancyTracker)
    val redundancy: fix.RedundancyTracker =
      if readTracker != null && Opts.cacheAcrossRounds && sys.env.get("STURDY_REDUNDANCY").contains("1") then
        val t = fix.RedundancyTracker(
          {
            case FixIn.Jump(_, mth, _) => mth.toJava
            case d => d.toString
          },
          {
            case FixIn.Jump(0, _, _) => true
            case _ => false
          },
          // STURDY_REDUNDANCY_DEBUG=<n>: prints the first n computations that repeat an earlier one with a different result
          debug = sys.env.get("STURDY_REDUNDANCY_DEBUG").map(_.toInt).getOrElse(0),
          // STURDY_REDUNDANCY_DEBUG_INPUTS=1: the mismatches also list the inputs that differ (needs much memory)
          debugInputs = sys.env.get("STURDY_REDUNDANCY_DEBUG_INPUTS").contains("1"))
        readTracker.redundancy = t
        t
      else null
    // the iteration strategy (Opts.topmost: topmost, otherwise innermost) with the options of StackedStates
    private var iteration: fix.iter.StackOptions[FixIn] = null

    /** For diagnostics: the active frames of the fixpoint (node and in-state), from the bottom of the stack to the top. */
    def fixpointFrames: Seq[(FixIn, Any)] = if iteration == null then Seq() else iteration.activeFrames

    // called at the start of each round of inRounds with Opts.cacheAcrossRounds
    def roundStarted(round: Int): Unit = ()

    // starts the round in the read tracker, see ReadTracker.dirty
    private[AbstractInterpreter] def startRoundTracking(): Unit = if readTracker != null then readTracker.startRound()

    // whether a computation of the current round may have read a value that a later write of the round grew
    def roundDirty: Boolean = readTracker == null || readTracker.dirty

    // for diagnostics: why the round is dirty
    def roundDirtyCause: String =
      if readTracker == null then "no read tracker"
      else s"dirty=${readTracker.dirty} growths=${readTracker.dirtyGrowths} reuses=${readTracker.dirtyReuses} first=${readTracker.dirtyCause} tables=${readTracker.untrackedGrowths}"

    // called after the final round of inRounds with Opts.cacheAcrossRounds
    def roundsFinished(): Unit = ()

    // removes the cache entries that read one of the addresses or are not stable (Opts.cacheAcrossRounds)
    def startNextRound(changed: Seq[Any]): Unit =
      val ids = readTracker.idsOf(changed)
      iteration.invalidateReads(ids, (dom, in) => cacheEntryRemoved(dom, in))

    // called for each cache entry that startNextRound removes
    protected def cacheEntryRemoved(dom: FixIn, in: Any): Unit = ()

    override val fixpoint: fix.Fixpoint[FixIn, FixOut] =
      fix.log(new Logger[FixIn, FixOut]:
        override def enter(dom: FixIn): Unit = ()

        override def exit(dom: FixIn, codom: TrySturdy[FixOut]): Unit = ()

        ,
        fix.notContextSensitive(
          fix.filter[FixIn, FixOut](_.isInstanceOf[FixIn.Jump],
            // the outputs of non-recursive fixpoint nodes (join points and method entries) are cached: otherwise the
            // analysis recomputes the rest of a method each time it reaches a join point in the same state
            { val stackConfig = StackedStates(storeNonrecursiveOutput = true,
                readTracker = if Opts.cacheAcrossRounds then readTracker else null)
              val combinator: fix.Combinator[FixIn, FixOut] & fix.iter.StackOptions[FixIn] =
                if Opts.topmost then fix.iter.topmost[FixIn, FixOut, Unit](stackConfig)
                else fix.iter.innermost[FixIn, FixOut, Unit](stackConfig)
              iteration = combinator
              // with Opts.restartFrames, recursive calls of a method restart its active frame with the joined in-state
              if Opts.restartFrames then iteration.setRestartable:
                case FixIn.Jump(0, _, _) => true
                // with Opts.restartLoopsInInvocation, also the loop heads (the other jump targets), but only the frames
                // of the current invocation of their method (the frames above the innermost frame of its entry)
                case FixIn.Jump(_, _, _) => Opts.restartLoopsInInvocation
                case _ => false
              if Opts.restartFrames && Opts.restartLoopsInInvocation then iteration.setRestartOwner:
                case FixIn.Jump(pc, mth, ctx) if pc != 0 => Some(FixIn.Jump(0, mth, ctx))
                case _ => None
              combinator }
          )
        )
      ).fixpoint

    Fixpoint.DEBUG = false

    override val joinUnit: WithJoin[Unit] = implicitly
    override val jvV: WithJoin[AbstractInterpreter.Value] = implicitly
    override val joinAddr: WithJoin[Addr] = implicitly

    override val stack = new JoinableDecidableOperandStack
    override val failure = new CollectedFailures[BytecodeFailure]
    // exceptions with the same target are joined, including the effect states they carry (see Exceptions)
    private given Lazy[EffectStack] = lazily(effectStack)
    override val except: JoinedExcept[Exc, ExcV] = new JoinedExcept[Exc, ExcV]
    // object sensitivity (ObjectSensitivity): the context of an invocation of an instance method is the allocation
    // site of its receiver followed by the context of the receiver's site (its heap context), up to k sites; the
    // invocations on receivers that the analysis does not know exactly (several sites, arrays, unknown objects) are
    // analyzed in the empty context. Static methods are analyzed in the context of their caller.
    override def calleeContext(mth: Method, args: Seq[Value]): List[Site] =
      if !objectSensitivity.enabled || mth.isStatic then currentContext
      else args.headOption match
        case Some(Value.ReferenceValue(r)) if !r.unknown && r.arrays.isEmpty && r.objects.size == 1 =>
          r.objects.head.oid.addrs.toSeq match
            case Seq(Addr.Object(s)) => receiverContext(s)
            case _ => Nil
        case _ => Nil

    private def receiverContext(s: Site): List[Site] = s match
      case Site.InContext(base, heapContext) => (base :: heapContext).take(objectSensitivity.k)
      case base => List(base)

    // heap cloning: the allocation sites of the instructions of the methods that are analyzed in a context are
    // qualified by the context (its first `heap` sites). The fields of an object and the elements of an array are
    // allocated together with the object or array, in the same context.
    private def heapSite(site: Site): Site = site match
      case Site.Instruction(_, _) if objectSensitivity.heap > 0 && currentContext.nonEmpty =>
        Site.InContext(site, currentContext.take(objectSensitivity.heap))
      case _ => site

    override val objAlloc: Allocator[AddrSet, Site] = AAllocatorFromContext(site => PowersetAddr(Addr.Object(heapSite(site))))
    override val objFieldAlloc: Allocator[AddrSet, Site] = AAllocatorFromContext:
      case Site.FieldInitialization(s, ident) => PowersetAddr(Addr.Field(heapSite(s), ident))
      case site => throw IllegalArgumentException(s"unexpected site for field allocation: $site")
    override val arrayAlloc: Allocator[AddrSet, Site] = AAllocatorFromContext(site => PowersetAddr(Addr.Array(heapSite(site))))
    override val arrayValAlloc: Allocator[AddrSet, Site] = AAllocatorFromContext:
      case Site.ArrayElementInitialization(s, ix) => PowersetAddr(Addr.ArrayElement(heapSite(s), ix))
      case site => throw IllegalArgumentException(s"unexpected site for array allocation: $site")
    override val staticAlloc: Allocator[AddrSet, Site] = AAllocatorFromContext:
      case Site.StaticInitialization(ident) => PowersetAddr(Addr.Static(ident))
      case site => throw IllegalArgumentException(s"unexpected site for static field allocation: $site")
    // a global store is a GlobalMonotone effect: it is left out of the effect lists (stateEffects), so it is threaded
    // through alternative computations and is not part of any state of the fixpoint, and its version tells whether a
    // round grew it
    override val store: AStoreThreaded[abstractions.Addr, Addr, Value] =
      if globalStore then new AStoreMonotone(initStore) else new AStoreThreaded(initStore)
    if readTracker != null then
      store.readListener = a => readTracker.read(a)
      store match
        case s: AStoreMonotone[abstractions.Addr, Addr, Value] @unchecked => s.growListener = a => readTracker.grew(a)
        case _ => ()
    override val frame = JoinableDecidableCallFrame(0, List())
    override val project: Project[URL] = proj

    override type InitState = AbstractInitState
    override def initState(result: InitializationResult): InitState = result match
      case InitializationResult.Ongoing => AbstractInitState.Ongoing
      case InitializationResult.Success => AbstractInitState.Success
      case InitializationResult.Failure => AbstractInitState.Failure
    override def ifInitializationFailed(state: InitState)(failed: => Unit)(using Site): Unit = AbstractInitState.ifFailed(state)(failed)
    // A class that is not in the table is not initialized: joined with a state in which it is, it may or may not be
    // initialized (AbstractInitState.MaybeUninitialized). Taking the initialized side would skip its static
    // initializer on the paths on which it is not initialized (unsound, e.g., with the joined in-states of Opts 6).
    override val classInitializationState: GlobalTable[ClassType, InitState] = new GlobalTable[ClassType, InitState]("init"):
      override protected def joinUnbound(entry: InitState): InitState = entry match
        case m: AbstractInitState.MaybeUninitialized => m
        case s => AbstractInitState.MaybeUninitialized(s)
    override protected def ifMaybeUninitialized(classType: ClassType, state: InitState)(uninitialized: => Unit)(initialized: InitState => Unit): Unit =
      state match
        case AbstractInitState.MaybeUninitialized(s) =>
          AbstractInterpreter.joinAll(Seq(() => uninitialized, () =>
            // on the paths on which the class is initialized, its state is s
            classInitializationState.set((), classType, s)
            initialized(s)))
        case s => initialized(s)
    override val staticFieldTable: GlobalTable[FieldName, AddrSet] = GlobalTable[FieldName, AddrSet]("static")

    // Whether the class initialization state and the static field table are global states, like a global store
    private def globalClassState: Boolean = globalHeap && Opts.globalClassState

    // the global states are not part of the states of the effect stack (the global store is left out by EffectList)
    override protected def stateEffects(effects: Effect*): EffectList =
      EffectList(effects.filterNot(e => globalClassState && ((e eq staticFieldTable) || (e eq classInitializationState)))*)

    // With Opts.globalClassState, the class initialization state and the static field table are global within a
    // round, like the heap: writes join with the current entry, and the tables are not part of the states of the
    // fixpoint. Each round starts with empty tables (resetRound), so that every round analyzes the static
    // initializers again. With Opts.cacheAcrossRounds, the reads of the tables are recorded like the reads of the heap,
    // and a reused cache entry repeats the writes of its computations to the tables (ReadTracker.replay).
    class GlobalTable[S, E](prefix: String)(using Join[E], Widen[E], sturdy.values.Finite[S]) extends JoinableDecidableSymbolTable[Unit, S, E]:
      private def global = globalClassState
      override def get(key: Unit, symbol: S): JOptionC[E] =
        val entry = super.get(key, symbol)
        // the tables are rebuilt in every round: the redundancy diagnostics compare the values read
        if global && readTracker != null then readTracker.readValue((prefix, symbol), entry)
        entry
      override def set(key: Unit, symbol: S, newEntry: E): JOptionC[Unit] =
        if !global then super.set(key, symbol, newEntry)
        else
          if !tables.contains(key) then putNew(key)
          val old = tables(key).get(symbol)
          // an entry that the write does not change (e.g., a replayed write, see ReadTracker.reuse) is kept as it is,
          // and so is the table
          val (joined, unchanged) = old match
            case Some(old) if old.asInstanceOf[AnyRef] eq newEntry.asInstanceOf[AnyRef] => (old, true)
            case Some(old) =>
              val j = Join(old, newEntry)
              if j.hasChanged then (j.get, false) else (old, true)
            case None => (newEntry, false)
          if readTracker != null then
            readTracker.write((prefix, symbol), joined)
            // the tables are rebuilt in every round (they are compared at the ends of two rounds instead)
            if !unchanged && !old.contains(joined) then readTracker.grew((prefix, symbol), tracked = false)
          if unchanged then JOptionC.Some(()) else super.set(key, symbol, joined)
      def replay(symbol: Any, value: Any): Unit = set((), symbol.asInstanceOf[S], value.asInstanceOf[E])
      // the current entry of the symbol (as `get` returns it), without recording a read
      def peek(symbol: Any): JOptionC[E] = JOptionC(tables.get(()).flatMap(_.get(symbol.asInstanceOf[S])))
      def reset(): Unit = tables = Map()
      def snapshot: Map[Any, Any] = tables.get(()).toSeq.flatMap(_.iterator).map((s, e) => ((prefix, s): Any) -> (e: Any)).toMap

    if readTracker != null && globalClassState then
      readTracker.replay = (key, value) => key match
        case ("init", s) => classInitializationState.replay(s, value)
        case ("static", s) => staticFieldTable.replay(s, value)
        case _ => throw IllegalStateException(s"unexpected write $key")
      readTracker.currentValue =
        case ("init", s) => classInitializationState.peek(s)
        case ("static", s) => staticFieldTable.peek(s)
        case key => throw IllegalStateException(s"unexpected key $key")

    // the global tables (Opts.globalClassState), empty otherwise
    def classStateSnapshot: Map[Any, Any] =
      if globalClassState then classInitializationState.snapshot ++ staticFieldTable.snapshot else Map()

    // called by inRounds at the start of every round
    def resetRound(): Unit =
      if globalClassState then
        classInitializationState.reset()
        staticFieldTable.reset()

    given Project[URL] = project

    private given Failure = failure

    // Opts.trimLibraryFields: the fields of library classes that have a heap cell. The analyzed code can access only the
    // public and protected fields of library classes, and the package-private ones of the packages that it shares with
    // the library (the field resolution throws IllegalAccessError otherwise). The reflection model reads the fields of
    // library classes as unknown values (AbstractReflectionModel.getField). The other fields are kept only if a model
    // reads or writes them.
    private lazy val applicationPackages: Set[String] = project.allProjectClassFiles.iterator.map(_.thisType.packageName).toSet
    private val modelFields: Set[(String, String)] =
      Seq("Boolean", "Byte", "Character", "Short", "Integer", "Long", "Float", "Double").map(c => (s"java/lang/$c", "value")).toSet ++
        Set(("java/lang/reflect/AccessibleObject", "override"),
          ("java/lang/invoke/CallSite", "target"), ("java/lang/Class", "simpleName"), ("java/lang/reflect/Proxy", "h"),
          // the name and the ordinal of enum constants (AbstractJDKModels.enumInit)
          ("java/lang/Enum", "name"), ("java/lang/Enum", "ordinal"))

    //
    // Independently of the option, strings and the exceptions of library classes have no fields: the models describe
    // strings by their allocation sites (Site.StringLiteral, Site.ComputedString), which give their contents, such that
    // strings have no backing arrays. The fields of library exceptions (the message, the cause, the stack trace, the
    // suppressed exceptions) are only accessed by library methods, which are not analyzed.
    def keepsField(field: Field): Boolean =
      val ct = field.classFile.thisType
      !withoutFields(ct) && (!Opts.trimLibraryFields || !project.isLibraryType(ct) || field.isPublic || field.isProtected ||
        (!field.isPrivate && applicationPackages.contains(ct.packageName)) || modelFields.contains((ct.fqn, field.name)))

    // the collections and maps of the JDK are AbstractCollections and AbstractMaps: the objects of library classes that
    // are subtypes of Collection, Map or Dictionary, and the collections and maps that the models allocate with their
    // own contents (Site.LibraryView(Owned), e.g., Collections.emptyList, a ServiceLoader). The other views of the
    // models (iterators, key sets, entries, ...) are plain objects that refer to the object whose contents they give
    // access to (AbstractJDKModels).
    private val containerKinds = scala.collection.mutable.HashMap[ClassType, Option[ContainerKind]]()
    // whether the collections and maps of the JDK are AbstractCollections and AbstractMaps. An analysis that analyzes
    // the bytecode of the JDK's collection classes instead of their models (the deep analysis of the correctness
    // tests of the models, ModelCorrectnessTest) turns this off: the collections are plain objects with the fields
    // of their classes, which the bytecode reads and writes.
    protected def summarizesContainers: Boolean = true
    private def containerKind(oid: AddrSet, cls: ClassFile): Option[ContainerKind] =
      if !summarizesContainers then return None
      val sites = oid.addrs.collect { case Addr.Object(s) => s }
      val owned = sites.nonEmpty && sites.forall { case Site.LibraryView(abstractions.ViewKind.Owned, _) => true; case _ => false }
      val view = sites.exists { case Site.LibraryView(_, _) => true; case _ => false }
      // the sublists that the template methods of AbstractList allocate for lists of the program are analyzed by their
      // bytecode (isTemplateMethod), they are not collections of the models
      if templateHelperClasses.contains(cls.thisType.fqn) then None
      else if view && !owned then None
      else
        val kind = containerKinds.getOrElseUpdate(cls.thisType,
          if !project.isLibraryType(cls.thisType) then programContainerKind(cls) else libraryContainerKind(cls.thisType))
        // the collections of the models (e.g., ServiceLoader, which is only Iterable)
        if owned then kind.orElse(Some(ContainerKind.Collection)) else kind

    // a class of the program that extends a concrete collection or map class of the JDK (e.g., class Queue extends
    // ArrayList) is a container: the models apply to the methods that it inherits, and its own methods (also those that
    // override methods of the library class) are analyzed. A library method on such a container may call methods of
    // the receiver that the program overrides (e.g., AbstractMap.equals calls size()); see selfCalls.
    // the entries that the program creates (AbstractMap.SimpleEntry and SimpleImmutableEntry) are maps with one key
    // and one value, as the entries of the models (ViewKind.Entry)
    private val simpleEntryClasses = Set("java/util/AbstractMap$SimpleEntry", "java/util/AbstractMap$SimpleImmutableEntry")
    private def libraryContainerKind(ct: ClassType): Option[ContainerKind] =
      if simpleEntryClasses.contains(ct.fqn) then Some(ContainerKind.Map)
      else if isSubtype(ct, ClassType("java/util/Map")) || isSubtype(ct, ClassType("java/util/Dictionary")) then Some(ContainerKind.Map)
      else if isSubtype(ct, ClassType("java/util/Collection")) then Some(ContainerKind.Collection)
      else None

    private def programContainerKind(cls: ClassFile): Option[ContainerKind] =
      libraryBase(cls) match
        case Some(lib) if !lib.isAbstract && !lib.isInterfaceDeclaration => libraryContainerKind(lib.thisType)
        case _ => None

    // the first library class among the superclasses of a class of the program
    private def libraryBase(cls: ClassFile): Option[ClassFile] =
      Iterator.iterate(Option(cls))(_.flatMap(_.superclassType).flatMap(project.classFile)).takeWhile(_.isDefined).map(_.get)
        .find(c => project.isLibraryType(c.thisType))

    // The methods of the program that a library method may call on its receiver: the public and protected methods of
    // the library classes that the program overrides and that the bytecode of the library method (or of the methods of
    // the receiver's library classes that it calls, up to a small depth) invokes. Only used for containers of the
    // program (the library methods of other objects of the program are not analyzed, see Soundness assumptions).
    private val selfCallCache = scala.collection.mutable.HashMap[(Method, ClassType), Seq[Method]]()
    private def selfCalls(mth: Method, cls: ClassFile): Seq[Method] =
      selfCallCache.getOrElseUpdate((mth, cls.thisType), libraryBase(cls) match
        case None => Seq()
        case Some(lib) =>
          val libraryTypes = (lib.thisType +: project.classHierarchy.allSupertypes(lib.thisType, false).toSeq).toSet
          val programTypes = Iterator.iterate(Option(cls))(_.flatMap(_.superclassType).flatMap(project.classFile))
            .takeWhile(_.exists(c => !project.isLibraryType(c.thisType))).map(_.get).toSeq
          val invoked = scala.collection.mutable.LinkedHashSet[(String, org.opalj.br.MethodDescriptor)]()
          val visited = scala.collection.mutable.HashSet[Method]()
          val libraryClasses = Iterator.iterate(Option(lib))(_.flatMap(_.superclassType).flatMap(project.classFile))
            .takeWhile(_.isDefined).map(_.get).toSeq
          // a virtual call on the receiver runs the method of its most specific library class (e.g., HashMap.putVal
          // calls afterNodeInsertion, which LinkedHashMap overrides to call removeEldestEntry)
          def resolve(i: org.opalj.br.instructions.MethodInvocationInstruction): Option[Method] =
            val declared = project.classFile(i.declaringClass.asClassType).flatMap(_.findMethod(i.name, i.methodDescriptor))
            if i.isInstanceOf[org.opalj.br.instructions.INVOKESPECIAL] then declared
            else libraryClasses.iterator.flatMap(_.findMethod(i.name, i.methodDescriptor)).find(_.body.isDefined).orElse(declared)
          // breadth first, so that the budget of methods is spent on the calls closest to the library method
          val queue = scala.collection.mutable.Queue((mth, 0))
          while queue.nonEmpty do
            val (m, depth) = queue.dequeue()
            if visited.add(m) && visited.size <= 128 then m.body.foreach(_.instructions.foreach:
              case i: org.opalj.br.instructions.MethodInvocationInstruction if i.declaringClass.isClassType &&
                  libraryTypes.contains(i.declaringClass.asClassType) && !i.isInstanceOf[org.opalj.br.instructions.INVOKESTATIC] =>
                invoked += ((i.name, i.methodDescriptor))
                if depth < 3 then resolve(i).foreach(c => queue.enqueue((c, depth + 1)))
              case i: org.opalj.br.instructions.INVOKESTATIC if depth < 3 && i.declaringClass.isClassType && libraryTypes.contains(i.declaringClass.asClassType) =>
                project.classFile(i.declaringClass.asClassType).flatMap(_.findMethod(i.name, i.methodDescriptor)).foreach(c => queue.enqueue((c, depth + 1)))
              case _ => ())
          // the overridden methods: declared public or protected by a library class of the receiver
          def overridable(name: String, d: org.opalj.br.MethodDescriptor): Boolean =
            libraryTypes.iterator.flatMap(project.classFile).flatMap(_.findMethod(name, d)).exists(m => (m.isPublic || m.isProtected) && !m.isStatic && !m.isFinal)
          invoked.iterator.filter((n, d) => !(n == mth.name && d == mth.descriptor) && n != "<init>" && overridable(n, d))
            .flatMap((n, d) => programTypes.iterator.flatMap(_.findMethod(n, d)).find(m => !m.isStatic && !m.isPrivate && !m.isAbstract))
            .toSeq.distinct)

    // the library class that declares the overridden method: the call dispatches from it, as the call in the library
    // does (a protected method of the program is not accessible from the library class by its own name)
    private def declaringLibraryClass(cls: ClassFile, callee: Method): ClassType =
      libraryBase(cls).flatMap(lib => (lib.thisType +: project.classHierarchy.allSupertypes(lib.thisType, false).toSeq).find(t =>
        project.classFile(t).exists(_.findMethod(callee.name, callee.descriptor).isDefined))).getOrElse(callee.classFile.thisType)

    // the calls of overridden methods of the program by a library method on a container of the program (see selfCalls):
    // each may or may not happen, with the reference arguments of the call and the contents of the container as its
    // reference arguments
    private def callOverrides(mth: Method, args: Seq[Value])(using site: Site)(using Fixed): Unit =
      if !mth.isStatic && args.nonEmpty then args.head match
        case Value.ReferenceValue(r) =>
          val containers = r.objects.filter(o => (o.isInstanceOf[AbstractCollection] || o.isInstanceOf[AbstractMap]) && !project.isLibraryType(o.cls.thisType))
          for (cls, objs) <- containers.groupBy(_.cls); callee <- selfCalls(mth, cls) do
            def stored(a: AddrSet): Seq[Value] = store.read(a) match
              case JOptionA.Some(v) => Seq(v)
              case JOptionA.NoneSome(v) => Seq(v)
              case _ => Seq()
            val contents = objs.toSeq.flatMap:
              case c: AbstractCollection => stored(c.elements)
              case m: AbstractMap => stored(m.keys) ++ stored(m.values)
              case _ => Seq()
            val references = (args.tail.filter(_.isInstanceOf[Value.ReferenceValue]) ++ contents).reduceOption((a, b) => Join[Value](a, b).get)
            val maps = objs.filter(_.isInstanceOf[AbstractMap])
            // an entry of a map is passed as an entry of the container (e.g., removeEldestEntry of LinkedHashMap)
            val calleeArgs = callee.descriptor.parameterTypes.map:
              case EntryType if maps.nonEmpty => models.entryOf(Value.ReferenceValue(AbstractReference(maps, Set(), false, false)))
              case _: ReferenceType => references.getOrElse(Value.ReferenceValue(nullRef))
              case t => topOf(t)
            joinAll[Unit](Seq(() => (), () =>
              objectOps.invokeMethod(site, InvokeType.Virtual, mth.classFile)(StaticMethodDeclaration(declaringLibraryClass(cls, callee), callee.name, callee.descriptor),
                Value.ReferenceValue(AbstractReference(objs, Set(), false, false)), calleeArgs)(invokeWrapper)
              ()))(using joinUnit)
        case _ => ()

    private val EntryType = ClassType("java/util/Map$Entry")

    private def withoutFields(ct: ClassType): Boolean =
      ct == ClassType.String || (project.isLibraryType(ct) && isSubtype(ct, ClassType.Throwable))

    private val trimmedCache = scala.collection.mutable.HashMap[(ClassFile, FieldIdent), Boolean]()
    private def trimmedField(cls: ClassFile, id: FieldIdent): Boolean =
      trimmedCache.getOrElseUpdate((cls, id),
        project.isLibraryType(id.declaringClass) && isSubtype(cls.thisType, id.declaringClass) &&
          project.classFile(id.declaringClass).flatMap(_.findField(id.name, id.fieldType)).exists(f => !keepsField(f)))

    override def buildFieldSeq(fields: Seq[Field])(using site: Site): Seq[(Value, Site, FieldIdent)] =
      super.buildFieldSeq(fields.filter(keepsField))

    private def isSubtype(sub: ReferenceType, sup: ReferenceType): Boolean =
      project.classHierarchy.isSubtypeOf(sub, sup)

    given constantTypeOps: TypeOps[RefValue, TypeRep] with
      override def typeOf(v: RefValue): ReferenceType =
        if !v.unknown && v.arrays.isEmpty && v.objects.map(_.cls).size == 1 then v.objects.head.cls.thisType
        else if !v.unknown && v.objects.isEmpty && v.arrays.map(_.arrayType).size == 1 then v.arrays.head.arrayType
        else ClassType.Object

      // the generic interpreter only uses this operation with values (not with side effects) in the branches
      override def ifInstanceOf[A](v: RefValue, ty: ReferenceType)(ifTrue: => A)(ifFalse: => A): A =
        // the concrete class of a view is an unknown subtype of the class of the abstract object
        val decisions = v.objects.flatMap(o =>
            if isSubtype(o.cls.thisType, ty) then Set(true) else if isLibraryView(o) && viewMayBe(o, ty)(using project) then Set(true, false) else Set(false)) ++
          v.arrays.map(a => isSubtype(a.arrayType, ty)) ++
          (if v.unknown then Set(true, false) else Set())
        if decisions.isEmpty || decisions == Set(true) then ifTrue
        else if decisions == Set(false) then ifFalse
        else (ifTrue, ifFalse) match
          case (t: Value, f: Value) => Join[Value](t, f).get.asInstanceOf[A]
          case (t, f) => throw UnsupportedOperationException(s"cannot join results $t and $f of an undecided instanceof check")

    // after a successful checkcast, the value only points to the objects and arrays that are instances of the type
    // (the concrete class of a view of a library model is an unknown class, so views are kept unless the type is an
    // array type)
    override protected def castValue(objectref: Value, referenceType: ReferenceType): Value = objectref match
      case Value.ReferenceValue(r) =>
        Value.ReferenceValue(r.copy(
          objects = r.objects.filter(o => isSubtype(o.cls.thisType, referenceType) || (isLibraryView(o) && viewMayBe(o, referenceType)(using project))),
          arrays = r.arrays.filter(a => isSubtype(a.arrayType, referenceType))))
      case v => v


    override val bytecodeOps: BytecodeOps[Value, ReferenceType] = implicitly

    override val objectOps: ObjectOps[FieldName, Addr, AbstractInterpreter.Value, ClassFile, AbstractInterpreter.Value, Site, Method, StaticMth, AbstractInterpreter.Value, InvokeContext, FieldAccessContext, WithJoin] =
      new LiftedObjectOps[FieldName, Addr, AbstractInterpreter.Value, ClassFile, AbstractInterpreter.Value, Site, Method, StaticMth, AbstractInterpreter.Value, InvokeContext, FieldAccessContext, WithJoin, RefValue, I32](_.asRef, Value.ReferenceValue.apply, _.asInt32, Value.Int32.apply)(
        using AbstractObjectOps(summarizedLibraryMethod, unknownLibraryCall, trimmedField, containerKind)(using objFieldAlloc, store, project, failure, effectStack, this.throwClass, jvV, joinUnit)
      )

    override val arrayOps: ArrayOps[Addr, Value, Value, Value, ArrayType, ArrayOpContext, WithJoin] =
      new LiftedArrayOps[Addr, Value, Value, Value, ArrayType, ArrayOpContext, WithJoin, RefValue, I32](_.asRef, Value.ReferenceValue.apply, _.asInt32, Value.Int32.apply)(
        using abstractArrayOps
      )
    private lazy val abstractArrayOps = AbstractArrayOps(using arrayValAlloc, store, project, effectStack, this.throwClass, jvV, joinUnit)

    // an array of a known length (allocated by the models)
    def makeArrayOfLength(site: Site)(aid: Addr, defaultValue: => Value, arrayType: ArrayType, length: Option[Int]): Value =
      Value.ReferenceValue(abstractArrayOps.makeArrayOfLength(site)(aid, defaultValue, arrayType, length))

    // the argument array of main: of unknown length with null elements if no arguments are given (which describes the
    // empty array), otherwise of the length of the arguments with their join as elements
    def mainArguments(args: Seq[String])(using site: Site): Value =
      if args.isEmpty then createArray(Value.Int32(topI32), ClassType.String)
      else
        val strings = args.distinct.map(a => () => createStringObj(a))
        makeArrayOfLength(site)(arrayAlloc(site), joinAll(strings)(using jvV), ArrayType(ClassType.String), Some(args.size))

    // The semantics of a library or native method, chosen in one place: the first of the models (modelChain) whose
    // operation applies to the method and its arguments (an operation may decline, then the next one is consulted), or
    // else an unknown result (unmodeledLibraryMethod). Library methods are not analyzed, except the template methods on
    // objects of the program (see templateClasses), which are analyzed even if a model or summary exists.
    override def invokeModel(mth: Method, args: Seq[Value])(using site: Site)(using Fixed): Option[Value] =
      val template = isTemplateMethod(mth, args)
      val result = (if template then templateModelChain else modelChain).iterator
        .map(_.invoke(mth, args)).collectFirst { case Some(v) => v }
        .orElse(if template then None else unmodeledLibraryMethod(mth, args))
      if result.isDefined then callOverrides(mth, args)
      result

    // the models, in the order in which invokeModel consults them: the reflection API and boxing, method handles, the
    // models of the JDK, the natives of the file system, and the declarative summaries (SummaryModels). For template
    // methods, the models of the JDK and the summaries are skipped.
    private lazy val modelChain: Seq[MethodModels[Value]] = Seq(reflection, methodHandles, models, fileSystem, summaries)
    private lazy val templateModelChain: Seq[MethodModels[Value]] = Seq(reflection, methodHandles, fileSystem)

    // the summaries of library methods (LibrarySummaries), as models
    private lazy val summaries = SummaryModels[Value](project, summaryIsSubtype, (mth, args) => librarySummary(mth, args))

    // models of the reflection API and of boxing
    private lazy val reflection = AbstractReflectionModel(this)

    // models of library methods that return objects of the program
    private lazy val models = AbstractJDKModels(this)

    // models of method handles, method types and lambda metafactories
    private lazy val methodHandles = AbstractMethodHandleModel(this, models, reflection)

    // models of the natives of the file system
    private lazy val fileSystem = AbstractFileSystemModel(this)

    // the effects of a call of a library method without a model (with a summary or not): it may add anything to the
    // collections that it gets, and write the fields that library classes declare in the objects of the program
    private def libraryCallEffects(mth: Method, args: Seq[Value])(using site: Site)(using Fixed): Unit =
      if !LibraryResults.keepsArguments(mth.classFile.thisType, mth.name) &&
          !LibraryResults.readsArguments(mth.classFile.thisType, mth.name, mth.descriptor) then
        args.foreach(models.makeUnknown(_, s"resolved ${MethodModels.key(mth)}"))
      models.writeLibraryFields(args)
      models.storeLibraryFields(mth, args)
      models.callListeners(mth, args)

    // the operation of a summarized library method (SummaryModels): the effects of a library call, then the summary on
    // the arguments (decided after the effects, as the arguments may have changed)
    private def librarySummary(mth: Method, args: Seq[Value])(using site: Site)(using Fixed): Value =
      libraryCallEffects(mth, args)
      val summary = LibrarySummaries.summary(mth, ArgsView(args, if mth.isStatic then 0 else 1), summaryIsSubtype)
        .getOrElse(throw IllegalStateException(s"no summary of ${MethodModels.key(mth)}"))
      models.withLibraryFields(mth, args, applySummary(mth, args, summary))

    // a library or native method without a model and without a summary: an unknown result (or an object of the class
    // that the method allocates, see LibraryAllocations), and the exceptions that it declares
    private def unmodeledLibraryMethod(mth: Method, args: Seq[Value])(using site: Site)(using Fixed): Option[Value] =
      Option.when(mth.isNative || project.isLibraryType(mth.classFile.thisType)):
        libraryCallEffects(mth, args)
        unmodeledLibraryCall(site, mth)
        // the methods that only read their arguments do not write the arrays that they get
        if !LibraryResults.keepsArrayArguments(mth.classFile.thisType, mth.name) &&
            !LibraryResults.readsArguments(mth.classFile.thisType, mth.name, mth.descriptor) then
          models.writeArrayArguments(mth, args)
        val nonNull = LibraryResults.neverNull(mth.classFile.thisType, mth.name, mth.descriptor)
        models.withLibraryFields(mth, args, withOrigin(s"result of unmodeled library method ${MethodModels.key(mth)}")(
          unknownResult(mth.returnType, declaredExceptions(mth) ++ accessExceptions(mth.classFile.thisType, mth.name),
          nonNull = nonNull, result = allocatedResult(mth, args, nonNull))))

    // template methods: the methods of abstract library classes and the default methods of library interfaces that
    // the program extends or implements, which call the abstract methods of the receiver (e.g., AbstractCollection.
    // containsAll calls contains, Map.getOrDefault calls get, InputStream.read(byte[]) calls read()). If the receiver
    // only points to objects of the program, they are analyzed (their bytecode), so the methods of the program
    // that they call are analyzed. Their other calls are library calls as usual (e.g., the iterators that AbstractList
    // allocates are library objects).
    private val templateClasses: Set[String] = Set(
      "java/util/AbstractCollection", "java/util/AbstractList", "java/util/AbstractSequentialList", "java/util/AbstractSet",
      "java/util/AbstractQueue", "java/util/AbstractMap", "java/util/Collection", "java/util/List", "java/util/Set",
      "java/util/Queue", "java/util/Deque", "java/util/Map", "java/lang/Iterable", "java/util/Iterator",
      "java/util/Enumeration", "java/io/InputStream", "java/io/OutputStream", "java/io/Reader", "java/io/Writer",
      "java/lang/Number",
      // the convenience methods of the JAXP parsers (parse(InputStream), parse(File, DefaultHandler), ...) call the
      // abstract methods that the parser of the program implements (e.g., xerces' DocumentBuilderImpl)
      "javax/xml/parsers/DocumentBuilder", "javax/xml/parsers/SAXParser")

    private def isTemplateMethod(mth: Method, args: Seq[Value]): Boolean =
      !mth.isNative && mth.body.isDefined && {
        val cls = mth.classFile.thisType.fqn
        // the combinators of the functional interfaces and comparators of the JDK, on any receiver
        if isCombinator(cls) || combinatorMethods.contains(s"$cls.${mth.name}") then true
        else if mth.isStatic then
          // the private helpers of the template classes (e.g., AbstractCollection.finishToArray, called by toArray with
          // an iterator of the receiver), which only the template methods call
          mth.isPrivate && templateClasses.contains(cls)
        else if templateClasses.contains(cls) then programBacked(args.head)
        // the helper classes of AbstractList (its iterators and sublists), which the template methods allocate for
        // lists of the program: their constructors get the list (or a sublist of it), their methods are analyzed on the
        // helpers that a template method allocated
        else if templateHelperClasses.contains(cls) then
          if mth.isConstructor then args.lift(1).exists(programBacked) && programBackedHelpers(args.head)
          else programBackedHelpers(args.head)
        else false
      }

    // the combinators of the functional interfaces (Predicate.negate, and, or, Function.andThen, compose, identity, ...)
    // and of the comparators (Comparator.comparing, thenComparing, reversed, naturalOrder, ..., the comparators of
    // Collections.reverseOrder and Comparators): their bytecode creates lambdas (or small comparator objects) that call
    // the functions that they get. All their methods are analyzed, also the private methods that implement the lambdas,
    // whatever the receiver (these classes have no state other than the functions they combine).
    private lazy val combinatorClasses: Set[String] =
      Seq("Predicate", "BiPredicate", "IntPredicate", "LongPredicate", "DoublePredicate", "Function", "BiFunction",
        "UnaryOperator", "BinaryOperator", "IntUnaryOperator", "LongUnaryOperator", "DoubleUnaryOperator", "Consumer",
        "BiConsumer", "IntConsumer", "LongConsumer", "DoubleConsumer").map("java/util/function/" + _).toSet ++
      Set("java/util/Comparator", "java/util/Comparators$NaturalOrderComparator", "java/util/Comparators$NullComparator",
        "java/util/Collections$ReverseComparator", "java/util/Collections$ReverseComparator2")
    private lazy val combinatorMethods: Set[String] = Set("java/util/Collections.reverseOrder")
    // also the classes that OPAL generates for the lambdas of their methods (<class>$<method>(<descriptor>):<pc>$Lambda)
    private def isCombinator(cls: String): Boolean =
      combinatorClasses.contains(cls) ||
        cls.endsWith("$Lambda") && combinatorClasses.contains(cls.substring(0, math.max(cls.indexOf('$'), 0))) ||
        cls.endsWith("$Lambda") && cls.startsWith("java/util/Collections$") && cls.contains("reverseOrder")

    // the helper classes of AbstractList that its template methods allocate (iterator, listIterator, subList)
    private lazy val templateHelperClasses: Set[String] = Set(
      "java/util/AbstractList$Itr", "java/util/AbstractList$ListItr", "java/util/AbstractList$SubList",
      "java/util/AbstractList$RandomAccessSubList", "java/util/AbstractList$SubList$1")

    // a helper object that a template method (or a method of a helper) allocated: it serves a list of the program, as
    // the template methods are only analyzed for receivers of the program
    private def isProgramHelper(o: AbstractObject): Boolean =
      templateHelperClasses.contains(o.cls.thisType.fqn) && (objectSite(o) match
        case Some(Site.Instruction(m, _)) if m != null =>
          val c = m.classFile.thisType.fqn
          templateClasses.contains(c) || templateHelperClasses.contains(c)
        case _ => false)

    // objects of classes defined outside the JDK (not views), or helpers that serve them
    private def programBacked(v: Value): Boolean = v match
      case Value.ReferenceValue(r) => !r.unknown && r.arrays.isEmpty && r.objects.nonEmpty &&
        r.objects.forall(o => (!project.isLibraryType(o.cls.thisType) && !isLibraryView(o)) || isProgramHelper(o))
      case _ => false

    private def programBackedHelpers(v: Value): Boolean = v match
      case Value.ReferenceValue(r) => !r.unknown && r.arrays.isEmpty && r.objects.nonEmpty && r.objects.forall(isProgramHelper)
      case _ => false

    private def applySummary(mth: Method, args: Seq[Value], summary: LibrarySummaries.Summary)(using site: Site)(using Fixed): Value =
      val offset = if mth.isStatic then 0 else 1
      summary.effects.foreach:
        case LibrarySummaries.Effect.WriteArray(param) =>
          args(param + offset).asRef.arrays.foreach(a => store.write(a.elements, topOf(a.arrayType.componentType)))
        case LibrarySummaries.Effect.CallBack(param, declaringClass, name, descriptor, params, wrap, optional) =>
          // the method is only called if the object is not null
          val obj = args(param + offset).asRef.copy(maybeNull = false)
          if obj.objects.nonEmpty || obj.arrays.nonEmpty || obj.unknown then
            def call(): Unit =
              objectOps.invokeMethod(site, InvokeType.Virtual, mth.classFile)(StaticMethodDeclaration(declaringClass, name, descriptor),
                Value.ReferenceValue(obj), params.map(k => args(k + offset)))(invokeWrapper)
            def callWrapped(): Unit = wrap match
              case None => call()
              // the exception may also be one that the library method does not wrap (e.g., a RuntimeException)
              case Some(w) => catchThrown[Unit](call())(exc => joinAll[Unit](Seq(() => { throwClass(site)(w); () }, () => throwValue(exc)))(using joinUnit))(using joinUnit)
            if optional then joinAll(Seq(() => (), () => callWrapped()))(using joinUnit) else callWrapped()
        case LibrarySummaries.Effect.CallBackOn(receiver, declaringClass, name, descriptor, operands, optional) =>
          def operand(o: LibrarySummaries.Operand): Value = o match
            case LibrarySummaries.Operand.Param(k) => args(k + offset)
            case LibrarySummaries.Operand.AnyInt => Value.Int32(topI32)
            // the elements of the arrays (an unknown array has unknown elements)
            case LibrarySummaries.Operand.Elements(k) =>
              val r = args(k + offset).asRef
              val elements = r.arrays.toSeq.flatMap(a => store.read(a.elements) match
                case JOptionA.Some(v) => Seq(v)
                case JOptionA.NoneSome(v) => Seq(v)
                case _ => Seq()) ++
                Option.when(r.unknown || r.objects.nonEmpty)(topOf(declaringClass))
              elements.reduceOption((a, b) => Join[Value](a, b).get).getOrElse(Value.ReferenceValue(nullRef))
          val obj = operand(receiver).asRef.copy(maybeNull = false)
          if obj.objects.nonEmpty || obj.arrays.nonEmpty || obj.unknown then
            def call(): Unit =
              objectOps.invokeMethod(site, InvokeType.Virtual, mth.classFile)(StaticMethodDeclaration(declaringClass, name, descriptor),
                Value.ReferenceValue(obj), operands.map(operand))(invokeWrapper)
            if optional then joinAll(Seq(() => (), () => call()))(using joinUnit) else call()
      val result = summary.result.map(hostValue(_, mth.returnType))
        .getOrElse(withOrigin(s"result of summarized library method ${MethodModels.key(mth)}")(
          libraryResultOf(mth.returnType, LibraryResults.neverNull(mth.classFile.thisType, mth.name, mth.descriptor))))
      joinAll(
        Option.when(summary.returns)(() => result).toSeq ++
          summary.throws.map(exc => () => throwClass(site)(exc)) ++
          Option.when(summary.throwsUnknown)(() => throwObject(Value.ReferenceValue(topRef.copy(maybeNull = false)), currentPC)))

    // the abstract value of a result of host evaluation
    private def hostValue(v: Any, ty: Type): Value = (v, ty) match
      case (b: java.lang.Boolean, BooleanType) => Value.Int32(int32(if b then 1 else 0))
      case (c: java.lang.Character, CharType) => Value.Int32(int32(c.toInt))
      case (i: java.lang.Integer, IntegerType) => Value.Int32(int32(i))
      case (s: java.lang.Short, ShortType) => Value.Int32(int32(s.toInt))
      case (b: java.lang.Byte, ByteType) => Value.Int32(int32(b.toInt))
      case (l: java.lang.Long, LongType) => Value.Int64(int64(l))
      case (f: java.lang.Float, FloatType) => Value.Float32(float32(f))
      case (d: java.lang.Double, DoubleType) => Value.Float64(float64(d))
      case (null, _: ReferenceType) => Value.ReferenceValue(nullRef)
      // strings computed by the host are computed strings (the empty string may be the interned literal)
      case (s: String, _: ReferenceType) if s.nonEmpty => computedString(StringPattern.exactly(s))
      // objects computed by the host are unknown objects
      case (_, _: ReferenceType) => Value.ReferenceValue(topRef.copy(maybeNull = false))
      case _ => topOf(ty)

    // called for each call of a method on an unknown object, which the analysis does not resolve to a method (e.g., a
    // call of println on System.out): the static method is the method of the invoke instruction (used by call graphs)
    protected def unknownReceiverCall(site: Site, staticMethod: StaticMth): Unit = ()

    // called when the contents of collections or maps of the model become unknown (see AbstractJDKModels.makeUnknown)
    def contentsMadeUnknown(cause: String, containers: Set[AbstractObject]): Unit = ()

    // called for each call of a library or native method that has no model and no summary (see unmodeledLibraryMethod)
    protected def unmodeledLibraryCall(site: Site, mth: Method): Unit = ()

    // the summarized library method that a call of the static method on an unknown object resolves to
    // a method of an unknown object may add anything to the collections that it gets, and write the fields that
    // library classes declare in the objects of the program and the arrays that it gets (as in libraryCallEffects)
    // (except for the methods that the analysis assumes to only read their arguments, LibraryResults.readsArguments)
    private def unknownLibraryCall(site: Site, staticMethod: StaticMth, receiver: RefValue, args: Seq[Value]): Value =
      unknownReceiverCall(site, staticMethod)
      // the linker of an unknown object creates handles of native functions, which call no code of the program
      if methodHandles.isDowncall(staticMethod.declaringClass, staticMethod.name) then
        return methodHandles.nativeHandle(using site)
      val declaringClass = staticMethod.declaringClass.fqn
      val call = s"unknown receiver ${staticMethod.declaringClass.toJava}.${staticMethod.name}${staticMethod.descriptor.toJVMDescriptor}"
      if trackOrigins then
        deriveOrigin(call, receiver.origins)
        val byOrigin = receiverOrigins.computeIfAbsent(call, _ => java.util.concurrent.ConcurrentHashMap())
        val origins = if receiver.origins.isEmpty then Set("(none)") else receiver.origins
        origins.foreach(o => byOrigin.computeIfAbsent(o, _ => java.util.concurrent.ConcurrentHashMap.newKeySet()).add(site.toString))
      if !LibraryResults.readsArguments(staticMethod.declaringClass, staticMethod.name, staticMethod.descriptor) then
        args.foreach(models.makeUnknown(_, call))
        models.writeLibraryFields(args)
        models.writeArrayArguments(declaringClass, staticMethod.name, args)
      // the method may throw the exceptions that its declaration declares
      val declared = project.classFile(staticMethod.declaringClass).flatMap(declaredMethod(_, staticMethod)).toSeq.flatMap(declaredExceptions) ++
        accessExceptions(staticMethod.declaringClass, staticMethod.name)
      // the method of the receiver may be one of the program, unless the class is final
      val nonNull = project.classFile(staticMethod.declaringClass).exists(_.isFinal) &&
        LibraryResults.neverNull(staticMethod.declaringClass, staticMethod.name, staticMethod.descriptor)
      withOrigin(s"result of $call", Seq(call))(unknownResult(staticMethod.descriptor.returnType, declared, nonNull = nonNull)(using site))

    // the value of the return type that a library method without a model returns. Since String is a final class, a
    // method that is declared to return a String returns a string or null, whichever method of the receiver is called:
    // a computed string that may be any string (it describes every string, see Site.ComputedString). nonNull: the
    // method never returns null (LibraryResults). The values of the other types are unknown.
    // The wrapper classes and BigInteger and BigDecimal: a box of an unknown value (allocated at the call site, see
    // AbstractReflectionModel.box), or an object of the class with unknown fields (or null, unless nonNull).
    def libraryResultOf(returnType: Type, nonNull: Boolean = false)(using site: Site): Value =
      def orNull(v: Value): Value = if nonNull then v else Value.ReferenceValue(v.asRef.copy(maybeNull = true))
      returnType match
        case ClassType.String => orNull(computedString(StringPattern.Top))
        case ct: ClassType if ReflectionLookup.unwrappedTypes.contains(ct) =>
          val bt = ReflectionLookup.unwrappedTypes(ct)
          orNull(reflection.box(bt, topOf(bt)))
        case ct: ClassType if valueClasses.contains(ct.fqn) => orNull(valueObject(ct, Site.LibraryView(abstractions.ViewKind.Returned, site)))
        case _ => topOf(returnType)

    // the immutable number classes of java.math, whose methods return new objects of the class
    private lazy val valueClasses = Set("java/math/BigInteger", "java/math/BigDecimal")
    def isValueClass(ct: ClassType): Boolean = valueClasses.contains(ct.fqn)

    // an object of the class at the site, with unknown fields
    private def valueObject(ct: ClassType, site: Site): Value =
      val obj = createObject(ct)(using site)
      obj.asRef.objects.foreach(_.fields.foreach((ident, addr) => store.write(addr, topOf(ident.fieldType))))
      obj

    // the result of a library method that the analysis does not know: an unknown value of the return type, or one of
    // the exceptions that the method declares (e.g., IOException). The method may throw any subclass of a declared
    // exception (e.g., NoSuchFileException), so an exception that has subclasses may also be an unknown exception.
    // result: the result if the method returns (instead of an unknown value)
    def unknownResult(returnType: Type, declared: Seq[ClassType], others: Seq[ClassType] = Seq(), nonNull: Boolean = false,
                      result: Option[Value] = None)(using site: Site): Value =
      val exceptions = (declared ++ others).distinct
      val subclasses = declared.exists(c => project.classHierarchy.directSubtypesOf(c).nonEmpty)
      joinAll(((() => result.getOrElse(libraryResultOf(returnType, nonNull))) +: exceptions.map(c => () => throwClass(site)(c))) ++
        Option.when(subclasses)(() => throwObject(Value.ReferenceValue(topRef.copy(maybeNull = false)), currentPC)))

    // the result of a library method without a model whose bytecode allocates the objects that it returns (e.g.,
    // AffineTransform.createTransformedShape returns a new Path2D.Double) or returns its receiver or an argument (e.g.,
    // Container.add(Component)): an object of that class (or of a subclass, see LibraryAllocations.strict), allocated
    // at the call site with unknown contents, the receiver or the argument, or null if the method may return null.
    // None if the result is not known (it is unknown). Strings are computed strings.
    // the factories of the JDK that return objects from caches or registries, or of several classes, which
    // LibraryAllocations cannot infer: an object of the class (or a subclass) at a view site of the call (whether the
    // result may be null)
    private val registryFactories: Map[(String, String), (String, Boolean)] = Map(
      ("java/awt/Cursor", "getPredefinedCursor") -> ("java/awt/Cursor", false),
      ("java/awt/Cursor", "getDefaultCursor") -> ("java/awt/Cursor", false),
      ("java/awt/Cursor", "getSystemCustomCursor") -> ("java/awt/Cursor", true),
      ("javax/swing/KeyStroke", "getKeyStroke") -> ("javax/swing/KeyStroke", true),
      ("javax/swing/KeyStroke", "getKeyStrokeForEvent") -> ("javax/swing/KeyStroke", false),
      ("java/util/logging/Logger", "getLogger") -> ("java/util/logging/Logger", false),
      ("java/util/logging/Logger", "getAnonymousLogger") -> ("java/util/logging/Logger", false),
      ("java/util/logging/Logger", "getGlobal") -> ("java/util/logging/Logger", false),
      ("java/util/ResourceBundle", "getBundle") -> ("java/util/ResourceBundle", false),
      ("java/util/Calendar", "getInstance") -> ("java/util/Calendar", false),
      ("java/security/MessageDigest", "getInstance") -> ("java/security/MessageDigest", false),
      ("java/text/NumberFormat", "getInstance") -> ("java/text/NumberFormat", false),
      ("java/text/NumberFormat", "getNumberInstance") -> ("java/text/NumberFormat", false),
      ("java/text/NumberFormat", "getIntegerInstance") -> ("java/text/NumberFormat", false),
      ("java/text/NumberFormat", "getPercentInstance") -> ("java/text/NumberFormat", false),
      ("java/text/NumberFormat", "getCurrencyInstance") -> ("java/text/NumberFormat", false),
      ("java/text/DateFormat", "getInstance") -> ("java/text/DateFormat", false),
      ("java/text/DateFormat", "getDateInstance") -> ("java/text/DateFormat", false),
      ("java/text/DateFormat", "getTimeInstance") -> ("java/text/DateFormat", false),
      ("java/text/DateFormat", "getDateTimeInstance") -> ("java/text/DateFormat", false),
      ("java/text/Collator", "getInstance") -> ("java/text/Collator", false))

    private def registryResult(mth: Method): Option[LibraryAllocations.Returned] =
      if !mth.isStatic then None
      else registryFactories.get((mth.classFile.thisType.fqn, mth.name)).collect:
        case (cls, nullable) if project.classFile(ClassType(cls)).isDefined && mth.returnType == ClassType(cls) =>
          LibraryAllocations.Returned(Some(ClassType(cls)), Set(), nullable)

    private def allocatedResult(mth: Method, args: Seq[Value], nonNull: Boolean)(using site: Site): Option[Value] =
      mth.returnType match
        // the models of reflection and method handles only know the reflective objects, method handles and var handles
        // that they create themselves (an object of the JDK's class would be taken for one of them)
        case ct: ClassType if ct != ClassType.String && ct != ClassType.Class && project.isLibraryType(ct) &&
          !ct.fqn.startsWith("java/lang/invoke/") && !ct.fqn.startsWith("java/lang/reflect/") =>
          val (receiver, exact) =
            if mth.isStatic then (None, true)
            else args.head match
              case Value.ReferenceValue(r) if !r.unknown && r.arrays.isEmpty && r.objects.nonEmpty && r.objects.map(_.cls.thisType).size == 1 =>
                (Some(r.objects.head.cls.thisType), !r.objects.exists(isLibraryView))
              case _ => (None, true)
          LibraryAllocations.strict(project).returnedObject(mth, receiver, exact, ct).orElse(registryResult(mth)).map: returned =>
            val objects = returned.cls.toSeq.map: cls =>
              () =>
                val obj = createObject(cls)(using Site.LibraryView(abstractions.ViewKind.Returned, site))
                // the method initialized the fields (e.g., the public fields of a Rectangle)
                obj.asRef.objects.foreach(_.fields.foreach((ident, addr) => store.write(addr, topOf(ident.fieldType))))
                obj
            // the receiver or arguments that the method returns (e.g., Container.add(Component) returns the component)
            val params = returned.params.toSeq.sorted.flatMap(p => args.lift(if mth.isStatic then p else p + 1)).map(a => () => a)
            val result = joinAll(objects ++ params)
            if returned.nullable && !nonNull then Value.ReferenceValue(result.asRef.copy(maybeNull = true)) else result
        case _ => None

    private val MethodHandleType = ClassType("java/lang/invoke/MethodHandle")
    private val PrintStreamType = ClassType("java/io/PrintStream")
    private val ClassLoaderType = ClassType("java/lang/ClassLoader")

    // throws an exception that the analysis does not know (e.g., any subclass of a declared exception)
    def throwUnknownException()(using Site): Nothing = throwObject(Value.ReferenceValue(topRef.copy(maybeNull = false)), currentPC)

    private val summaryIsSubtype: (ClassType, ClassType) => Boolean = (sub, sup) => isSubtype(sub, sup)

    private def summarizedLibraryMethod(staticMethod: StaticMth): Option[Method] =
      // the summaries of interface methods describe all implementations of the JDK (e.g., ExecutorService.submit)
      project.classFile(staticMethod.declaringClass).filter(_.isInterfaceDeclaration).flatMap(_.findMethod(staticMethod.name, staticMethod.descriptor))
        .filter(m => !m.isStatic && project.isLibraryType(m.classFile.thisType) && LibrarySummaries.hasSummary(m, summaryIsSubtype)).orElse(
      project.classFile(staticMethod.declaringClass).filter(cf => !cf.isInterfaceDeclaration).flatMap: cf =>
        project.classHierarchy.allSuperclassesIterator(cf.thisType, true)(using project)
          .flatMap(_.findMethod(staticMethod.name, staticMethod.descriptor)).nextOption()
          // the signature polymorphic methods of MethodHandle (invokeExact, invoke) match any descriptor
          .orElse(Option.when(cf.thisType == MethodHandleType)(cf.methods.find(m => m.name == staticMethod.name && m.isNative && m.isVarargs)).flatten)
      .filter(m => !m.isStatic && project.isLibraryType(m.classFile.thisType) &&
        // a method with a model is only selected if no subclass can override it (e.g., StackWalker.walk)
        (LibrarySummaries.hasSummary(m, summaryIsSubtype) || ((m.isFinal || m.classFile.isFinal) && (models.modeledMethods.contains(MethodModels.key(m)) ||
          methodHandles.modeledMethods.contains(MethodModels.key(m)))) ||
          // the print methods of PrintStream (e.g., on System.out, a static field of a library class, which is unknown).
          // Soundiness: a subclass of the program that overrides them is not analyzed (as for any unknown object)
          (m.classFile.thisType == PrintStreamType && models.modeledMethods.contains(MethodModels.key(m))) ||
          // the resources of the program (e.g., on the class loader of a class, which is unknown). Soundiness: a class
          // loader of the program that overrides getResourceAsStream is not analyzed
          (m.classFile.thisType == ClassLoaderType && m.name == "getResourceAsStream")))
      ) // the parsers of the XML factories call the handlers of the program (AbstractJDKModels)
      .orElse(models.xmlParserMethod(staticMethod.declaringClass, staticMethod.name, staticMethod.descriptor))

    private class ArgsView(args: Seq[Value], offset: Int) extends LibrarySummaries.Args:
      import LibrarySummaries.Tri
      private def ref(k: Int): Option[RefValue] = args(k + offset) match
        case Value.ReferenceValue(r) => Some(r)
        case _ => None
      def int(k: Int): Option[Int] = args(k + offset) match
        case Value.Int32(IntConst(i)) => Some(i)
        case _ => None
      def long(k: Int): Option[Long] = args(k + offset) match
        case Value.Int64(LongConst(l)) => Some(l)
        case _ => None
      def isNull(k: Int): Tri = ref(k) match
        case Some(r) if r.isDefinitelyNull => Tri.Must
        case Some(r) if r.isDefinitelyNonNull => Tri.Never
        case _ => Tri.May
      def string(k: Int): Option[String] = ref(k).flatMap(knownString)
      def length(k: Int): Option[Int] = ref(k).flatMap: r =>
        if !r.unknown && !r.maybeNull && r.objects.isEmpty && r.arrays.nonEmpty then
          r.arrays.map(_.knownLength) match
            case lengths if lengths.size == 1 => lengths.head
            case _ => None
        else knownString(r).map(_.length)
      def mayBeProgramObject(k: Int): Boolean = ref(k).exists: r =>
        r.unknown || r.objects.exists(o => !project.isLibraryType(o.cls.thisType))
      def receiverString: Option[String] =
        if offset == 0 then None else args.head match
          case Value.ReferenceValue(r) => knownString(r)
          case _ => None

    // a string computed by a model of a library method, whose content the pattern describes (Site.ComputedString)
    def computedString(pattern: StringPattern): Value =
      Value.ReferenceValue(objectRef(computedStringObject(pattern, project.classFile(ClassType.String).get)))

    // computed strings of any of the patterns
    def computedStrings(patterns: Seq[StringPattern]): Value =
      val cls = project.classFile(ClassType.String).get
      Value.ReferenceValue(AbstractReference(mergeComputedStrings(patterns.map(computedStringObject(_, cls)).toSet), Set(), false, false))

    // string literals are interned: the literals with the same content are allocated at the same site
    override def makeStringObj(value: String)(using site: Site): Value =
      createStringObj(value)(using Site.StringLiteral(value))

    // strings have no fields and no backing arrays (keepsField): their site describes their content
    override def createStringObj(value: String)(using site: Site): Value =
      createObject(ClassType.String)

    // the exceptions that the JVM and the models raise: one object per class, without fields (keepsField)
    override def createThrowable(c: ClassType, message: Option[String])(using site: Site): Value =
      createObject(c)(using Site.VMException(c))

    // static initializers of library classes are not analyzed
    override protected def requiresInitialization(classType: ClassType): Boolean =
      !project.isLibraryType(classType)

    override protected def staticFieldOfUninitializedClass(field: Field)(using Site): Value =
      (field.classFile.thisType, field.name) match
        // the class objects of the primitive types (int.class is compiled to Integer.TYPE)
        case (ct, "TYPE") if ReflectionLookup.unwrappedTypes.contains(ct) => classObject(ReflectionLookup.unwrappedTypes(ct))
        case (ClassType.Void, "TYPE") => classObject(VoidType)
        // the cached boxes of Boolean, and the constants of BigInteger and BigDecimal (ZERO, ONE, TEN, ...)
        case (ClassType.Boolean, "TRUE") => reflection.box(BooleanType, Value.Int32(int32(1)))
        case (ClassType.Boolean, "FALSE") => reflection.box(BooleanType, Value.Int32(int32(0)))
        case (ct, name) if field.isFinal && isValueClass(ct) && field.fieldType == ct =>
          valueObject(ct, Site.LibraryView(abstractions.ViewKind.Returned, Site.FieldInitialization(Site.ClassObject(ct), FieldIdent(ct, name, ct))))
        // the objects that the static initializer stores in a final field (e.g., Collections.EMPTY_LIST), at a view
        // site of the field (their fields are unknown)
        case (ct, name) if field.isFinal => field.fieldType match
          case ft: ClassType if ft != ClassType.String && ft != ClassType.Class && !ft.fqn.startsWith("java/lang/invoke/") &&
              !ft.fqn.startsWith("java/lang/reflect/") && !ReflectionLookup.unwrappedTypes.contains(ft) &&
              !ReflectionLookup.unwrappedTypes.contains(ct) =>
            LibraryAllocations.strict(project).staticFieldClass(ct, name, ft) match
              case Some((cls, nullable)) =>
                val obj = createObject(cls)(using Site.LibraryView(abstractions.ViewKind.Returned,
                  Site.FieldInitialization(Site.ClassObject(ct), FieldIdent(ct, name, ft))))
                obj.asRef.objects.foreach(_.fields.foreach((ident, addr) => store.write(addr, topOf(ident.fieldType))))
                if nullable then Value.ReferenceValue(obj.asRef.copy(maybeNull = true)) else obj
              case None => unknownStatic(field)
          case _ => unknownStatic(field)
        case _ => unknownStatic(field)

    private def unknownStatic(field: Field): Value =
      withOrigin(s"static field ${field.classFile.thisType.toJava}.${field.name} of a library class")(topOf(field.fieldType))

    // class objects are unique per type: they are allocated at a site that identifies the type
    override def classObject(t: Type)(using site: Site): Value =
      createObject(ClassType.Class)(using Site.ClassObject(t))

    // constant method handles (generated by OPAL for records) are opaque objects, their invocation is a library call
    override def methodHandleObject(handle: org.opalj.br.MethodHandle)(using site: Site): Value =
      methodHandles.constantHandle(handle).getOrElse(createObject(ClassType("java/lang/invoke/MethodHandle")))

    // basic blocks end before instructions with several predecessors, such that the abstract states of all
    // paths are joined there (the jump exceptions of all predecessors are joined by the except effect)
    override protected def endsBlockBefore(mth: Method, pc: Int): Boolean =
      joinPoints.getOrElseUpdate(mth, {
        val code = mth.body.get
        var joins = code.exceptionHandlers.map(_.handlerPC).toSet
        // OPAL fails for code that ends with a jsr (whose return address is after the code, e.g., LastJsr of the
        // OpenJDK tests, which the JVM accepts if the jsr is unreachable): then every instruction is a join point
        try code.cfJoins.foreach(pc => joins += pc)
        catch case _: ArrayIndexOutOfBoundsException => code.programCounters.foreach(pc => joins += pc)
        joins
      }).contains(pc)

    private val joinPoints = scala.collection.mutable.Map[Method, Set[Int]]()

    // every handler continues in the (joined) state in which its exceptions were raised
    override def exceptionHandler(mth: Method)(using Fixed): Exc => Unit =
      case JvmExcept.Jump(targetPC, state) =>
        restoreExceptionState(state)
        enterMethod(targetPC, mth)
      case JvmExcept.Ret(_) =>
        throw UnsupportedOperationException("unsupported instruction: ret")
      case JvmExcept.Return(_, state) =>
        restoreExceptionState(state)
      case JvmExcept.ThrowObject(exception, pc, state) =>
        restoreExceptionState(state)
        handleException(mth, exception.asRef, pc)

    // dispatches an abstract exception to the exception handlers of the method:
    // each abstract exception object is handled by the first handler whose catch type matches its class,
    // unknown exceptions may be handled by any handler or leave the method.
    private def handleException(mth: Method, exception: RefValue, pc: Int)(using Fixed): Unit =
      val handlers = activeExceptionHandlers(mth, pc)
      def handlerFor(cls: ReferenceType) = handlers.find(_.catchType.forall(ct => isSubtype(cls, ct)))
      // the exception objects and arrays grouped by the handler that catches them (None: they leave the method)
      val known: Map[Option[Int], RefValue] =
        val objects = exception.objects.groupBy(o => handlerFor(o.cls.thisType).map(_.handlerPC))
        val arrays = exception.arrays.groupBy(a => handlerFor(a.arrayType).map(_.handlerPC))
        (objects.keySet ++ arrays.keySet).iterator.map(h =>
          h -> AbstractReference(objects.getOrElse(h, Set()), arrays.getOrElse(h, Set()), false, false)).toMap
      val unknown: Map[Option[Int], RefValue] =
        if exception.unknown then
          val exc = topRef.copy(maybeNull = false)
          (handlers.map(h => Some(h.handlerPC)) :+ None).map(_ -> exc).toMap
        else Map()
      val targets = (known.toSeq ++ unknown.toSeq).groupMapReduce(_._1)(_._2)((r1, r2) => Join(r1, r2).get)
      if targets.isEmpty then
        // only null was thrown, which athrow already turned into a NullPointerException
        ()
      else
        mapJoin(targets.toSeq, { (target, exc) =>
          stack.clearCurrentOperandFrame()
          target match
            case Some(handlerPC) =>
              stack.push(Value.ReferenceValue(exc))
              enterMethod(handlerPC, mth)
            case None =>
              throwObject(Value.ReferenceValue(exc), pc)
        })(using joinUnit)
