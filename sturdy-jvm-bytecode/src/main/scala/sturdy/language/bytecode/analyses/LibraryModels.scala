package sturdy.language.bytecode.analyses

import org.opalj.br.*
import org.opalj.br.analyses.Project
import sturdy.data.MayJoin.WithJoin
import sturdy.effect.failure.Failure
import sturdy.language.bytecode.abstractions.{Addr, AddrSet, FieldIdent, InvokeType, Site, StaticMethodDeclaration, ViewKind}
import sturdy.language.bytecode.util.ClassTypeValues
import sturdy.values.Topped
import sturdy.values.references.PowersetAddr

import java.net.URL

// Models of library methods that return objects of the analyzed program, for the constant analysis.
//
// Without a model, the result of a library method is an unknown value. When the program calls one of its own methods
// on such an unknown object, the analysis cannot know which method is called and does not analyze it, which is
// unsound for programs that store their own objects in library data structures and get them back. The models return
// the objects of the program that the library methods return:
//
// - Object.clone: a shallow copy of the receiver, allocated at the call site.
// - collections and maps (java.util): every collection or map object that the program allocates has abstract contents,
//   stored at synthetic fields of the object: the elements of a collection, or the keys and the values of a map. The
//   models of the methods that add elements (add, put, addAll, ...) join the added values into the contents (weak
//   updates), the models of the methods that return elements (get, remove, poll, next, ...) return the contents.
//   Iterators, views (keySet, values, entrySet, subList, unmodifiable wrappers, Arrays.asList) and map entries are
//   abstract objects allocated at Site.LibraryView(kind, call site) that refer to the object whose contents they
//   give access to. Their class is the interface that the library method declares (their concrete class is unknown),
//   so instanceof checks on them are only decided for supertypes of that interface.
// - the models call the methods of the program that the library methods call: hashCode and equals of the keys of
//   hash-based collections, compareTo or the comparator of sorted collections and priority queues, equals for
//   contains/indexOf/remove (in both directions, since the library compares in both directions).
// - ThreadLocal: the value is stored at a synthetic field of the thread local object; get also returns the initial
//   value (initialValue, which the program may override, or the supplier of withInitial).
// - Reference (soft, weak and phantom references): the referent is stored at a synthetic field; get may also return
//   null, since the garbage collector may clear the reference.
//
// - library methods without a model may write the fields that library classes declare in the objects that the program
//   allocated and passes to them (e.g., the constructor of a library class or of a library superclass), which therefore
//   become unknown.
// - arrays: System.arraycopy and Arrays.fill write the copied or given values into the arrays. Other library methods
//   without a model or summary may write anything into the arrays that they get, unless they only read them (e.g.,
//   the methods of String except getChars/getBytes, of Arrays except fill/setAll, and of print streams).
//
// Soundness assumptions: the contents are only tracked for collections and maps of library classes that the program
// allocates. If such an object is passed to a library method without a model, the contents become unknown, since the
// method may add elements to it. Collections that are reachable from the arguments only through other objects are not
// made unknown. Subclasses of collections in the program are not modeled (their methods may be overridden). Methods
// of the program that unmodeled library methods call (e.g., the consumer of forEach) are not analyzed.
//
// The concrete interpreter executes the bytecode of the JDK for these methods; it models their native methods
// (Object.clone, Reference.get0/refersTo0/clear0) in ConcreteNatives. LibraryModelsTest tests the soundness of each
// model against the concrete interpreter, and the concrete interpreter against the JVM.
class LibraryModels(interp: ConstantAnalysis.Instance):
  import ConstantAnalysis.*
  import interp.{arrayAlloc, arrayOps, objAlloc, objectOps, project, store}

  private type Fixed = interp.Fixed

  private given WithJoin[Value] = interp.jvV
  private given WithJoin[Unit] = interp.joinUnit
  private given Failure = interp.failure
  private given Project[URL] = interp.project

  private def throwClass(c: ClassType)(using site: Site): Nothing = interp.throwClass(site)(c)

  private def npe(using Site): Nothing = throwClass(ClassType.NullPointerException)

  private val unknownObject: Value = Value.ReferenceValue(topRef.copy(maybeNull = false))
  private val unknownValue: Value = topOf(ClassType.Object)
  private val nullValue: Value = Value.ReferenceValue(nullRef)
  private val void: Value = Value.Void
  private val topInt: Value = Value.Int32(Topped.Top)

  private def isSubtype(sub: ReferenceType, sup: ReferenceType): Boolean = project.classHierarchy.isSubtypeOf(sub, sup)

  private def alternatives(alts: Seq[() => Value]): Value = joinAll(alts)

  // the value, or one of the exceptions
  private def mayThrow(v: => Value, exceptions: ClassType*)(using Site): Value =
    alternatives((() => v) +: exceptions.map(c => () => throwClass(c)))

  // the alternatives of an operation on a reference: one for each abstract object and array, and for unknown objects and null
  private def onRef(v: Value)(obj: AbstractObject => Value)(arr: AbstractArray => Value)(unknown: => Value)(isNull: => Value): Value =
    val r = v.asRef
    val alts = r.objects.toSeq.map(o => () => obj(o)) ++ r.arrays.toSeq.map(a => () => arr(a)) ++
      Option.when(r.unknown)(() => unknown) ++ Option.when(r.mayBeNull)(() => isNull)
    if alts.isEmpty then unknown else alternatives(alts)

  // throws a NullPointerException if the value is null, continues with the non-null value otherwise
  private def nonNull(v: Value)(f: Value => Value)(using Site): Value =
    val r = v.asRef
    if r.isDefinitelyNull then npe
    else if r.mayBeNull then alternatives(Seq(() => f(Value.ReferenceValue(r.copy(maybeNull = false))), () => npe))
    else f(v)

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.Object.clone (a native method; the concrete interpreter models it in ConcreteNatives.cloneValue)

  // a shallow copy, allocated at the call site like the copy of the concrete interpreter
  def cloneValue(receiver: Value)(using site: Site): Value =
    onRef(receiver)(cloneObject)(cloneArray)(unknownObject)(npe)

  // the copy of an array has the same type, length and elements
  private def cloneArray(a: AbstractArray)(using site: Site): Value =
    val elements = store.read(a.elements).getOrElse(Value.TopValue)
    arrayOps.makeArray(site)(arrayAlloc(site), elements, a.arrayType, Value.Int32(a.length))

  // the copy of an object has the same class and field values; objects of classes that do not implement Cloneable
  // cannot be cloned. Collections are copied with their contents.
  private def cloneObject(o: AbstractObject)(using site: Site): Value =
    if !isSubtype(o.cls.thisType, ClassType.Cloneable) then throwClass(ClassTypeValues.CloneNotSupportedException)
    else
      val fields = o.fields.toSeq.map: (ident, addr) =>
        (store.read(addr).getOrElse(topOf(ident.fieldType)), Site.FieldInitialization(site, ident), ident)
      val copy = objectOps.makeObject(objAlloc(site), o.cls, fields)
      if isContainer(o) then
        val source = Value.ReferenceValue(objectRef(o))
        Seq(Slot.Elements, Slot.Values, Slot.Comparator).foreach(slot => read(source, slot).foreach(write(copy, slot, _)))
      copy

  // -------------------------------------------------------------------------------------------------------------
  // contents of collections and maps

  private val CollectionType = ClassType("java/util/Collection")
  private val ListType = ClassType("java/util/List")
  private val SetType = ClassType("java/util/Set")
  private val SortedSetType = ClassType("java/util/SortedSet")
  private val NavigableSetType = ClassType("java/util/NavigableSet")
  private val MapType = ClassType("java/util/Map")
  private val SortedMapType = ClassType("java/util/SortedMap")
  private val NavigableMapType = ClassType("java/util/NavigableMap")
  private val EntryType = ClassType("java/util/Map$Entry")
  private val IteratorType = ClassType("java/util/Iterator")
  private val ListIteratorType = ClassType("java/util/ListIterator")
  private val EnumerationType = ClassType("java/util/Enumeration")
  private val DictionaryType = ClassType("java/util/Dictionary")
  private val StackType = ClassType("java/util/Stack")
  private val VectorType = ClassType("java/util/Vector")
  private val HashtableType = ClassType("java/util/Hashtable")
  private val PriorityQueueType = ClassType("java/util/PriorityQueue")
  private val ComparatorType = ClassType("java/util/Comparator")
  private val ComparableType = ClassType("java/lang/Comparable")

  private val NoSuchElementException = ClassType("java/util/NoSuchElementException")
  private val ConcurrentModificationException = ClassType("java/util/ConcurrentModificationException")
  private val EmptyStackException = ClassType("java/util/EmptyStackException")
  private val IndexOutOfBoundsException = ClassType("java/lang/IndexOutOfBoundsException")
  private val UnsupportedOperationException = ClassType("java/lang/UnsupportedOperationException")
  private val IllegalStateException = ClassType("java/lang/IllegalStateException")
  private val IllegalArgumentException = ClassType("java/lang/IllegalArgumentException")

  // the slots of the contents: the elements of a collection (the keys of a map), the values of a map, and the
  // comparator of a sorted collection
  private enum Slot:
    case Elements, Values, Comparator

  private def slotIdent(slot: Slot): FieldIdent = slot match
    case Slot.Elements => FieldIdent(ClassType.Object, "$elements", ClassType.Object)
    case Slot.Values => FieldIdent(ClassType.Object, "$values", ClassType.Object)
    case Slot.Comparator => FieldIdent(ClassType.Object, "$comparator", ClassType.Object)

  // the object whose contents a view gives access to
  private val Backing = FieldIdent(ClassType.Object, "$backing", ClassType.Object)

  private def sites(o: AbstractObject): Set[Site] = o.oid.addrs.collect { case Addr.Object(s) => s }

  private def fieldAddr(o: AbstractObject, ident: FieldIdent): AddrSet = PowersetAddr(sites(o).map(s => Addr.Field(s, ident)))

  def viewKind(o: AbstractObject): Option[ViewKind] = sites(o).toSeq match
    case Seq(Site.LibraryView(kind, _)) => Some(kind)
    case _ => None

  def isView(o: AbstractObject): Boolean = viewKind(o).isDefined

  private val containerTypes = Seq(CollectionType, MapType, DictionaryType)

  // collections and maps of library classes allocated by the program, and views. Other iterators (e.g., Scanner,
  // StringTokenizer) are not containers: their elements do not come from methods that add elements.
  def isContainer(o: AbstractObject): Boolean =
    isView(o) || (project.isLibraryType(o.cls.thisType) && containerTypes.exists(t => isSubtype(o.cls.thisType, t)))

  // where the contents of a slot of a value are stored
  private enum Source:
    case Stored(addr: AddrSet)
    // the entries of a map (they are created when they are read)
    case Entries(map: Value)
    // the contents are unknown
    case Unknown

  private def backing(o: AbstractObject): Value = store.read(fieldAddr(o, Backing)).getOrElse(unknownValue)

  private def sources(v: Value, slot: Slot, depth: Int = 0): Seq[Source] =
    if depth > 8 then return Seq(Source.Unknown)
    v match
      case Value.ReferenceValue(r) =>
        Option.when(r.unknown)(Source.Unknown).toSeq ++
          r.arrays.toSeq.flatMap(a => if slot == Slot.Elements then Seq(Source.Stored(a.elements)) else Seq()) ++
          r.objects.toSeq.flatMap(o => objectSources(o, slot, depth))
      case _ => Seq(Source.Unknown)

  private def objectSources(o: AbstractObject, slot: Slot, depth: Int): Seq[Source] =
    def viewed(s: Slot) = sources(backing(o), s, depth + 1)
    viewKind(o) match
      case None => if isContainer(o) then Seq(Source.Stored(fieldAddr(o, slotIdent(slot)))) else Seq(Source.Unknown)
      case Some(ViewKind.Owned) => Seq(Source.Stored(fieldAddr(o, slotIdent(slot))))
      case Some(ViewKind.Map) => viewed(slot)
      case Some(ViewKind.Entry) => if slot == Slot.Comparator then Seq() else viewed(slot)
      case Some(ViewKind.Elements) => if slot == Slot.Values then Seq() else viewed(slot)
      case Some(ViewKind.Values) => slot match
        case Slot.Elements => viewed(Slot.Values)
        case Slot.Values => Seq()
        case Slot.Comparator => Seq()
      case Some(ViewKind.Entries) => slot match
        case Slot.Elements => Seq(Source.Entries(backing(o)))
        case _ => Seq()

  // the contents of a slot, None if the slot is empty
  private def read(v: Value, slot: Slot)(using site: Site): Option[Value] =
    val values = sources(v, slot).flatMap:
      case Source.Stored(addr) => store.read(addr) match
        case sturdy.data.JOptionA.Some(x) => Some(x)
        case sturdy.data.JOptionA.NoneSome(x) => Some(x)
        case sturdy.data.JOptionA.None() => None
      case Source.Entries(map) => Some(view(ViewKind.Entry, map, EntryType))
      case Source.Unknown => Some(unknownValue)
    values.reduceOption((v1, v2) => alternatives(Seq(() => v1, () => v2)))

  // adds the value to the contents of a slot
  private def write(target: Value, slot: Slot, v: Value): Unit =
    sources(target, slot).foreach:
      case Source.Stored(addr) => store.write(addr, v)
      case _ => ()

  // the contents of a collection or map may become anything (e.g., when it is passed to an unmodeled library method)
  def makeUnknown(v: Value): Unit = v match
    case Value.ReferenceValue(r) =>
      val containers = r.objects.filter(isContainer)
      if containers.nonEmpty then
        val target = Value.ReferenceValue(AbstractReference(containers, Set(), false, false))
        write(target, Slot.Elements, unknownValue)
        write(target, Slot.Values, unknownValue)
    case _ => ()

  // a library method without a model may write the fields that library classes declare in the objects that the
  // program allocated and that the method gets (e.g., the constructor of a library class or of the library superclass
  // of a class of the program initializes its fields): these fields become unknown. The objects that the models
  // allocate (class objects, reflective objects, boxes, views) are not changed by unmodeled methods.
  def writeLibraryFields(args: Seq[Value]): Unit = args.foreach:
    case Value.ReferenceValue(r) =>
      r.objects.filter(o => sites(o).exists(isProgramAllocation)).foreach(_.fields.foreach: (ident, addr) =>
        if project.isLibraryType(ident.declaringClass) then store.write(addr, topOf(ident.fieldType)))
    case _ => ()

  private def isProgramAllocation(site: Site): Boolean = site match
    case Site.Instruction(mth, _) => !project.isLibraryType(mth.classFile.thisType)
    case _ => false

  // library classes whose methods only read the arrays that they get (except for the given methods)
  private val readsArrays: Map[String, Set[String]] = Map(
    "java/lang/String" -> Set("getChars", "getBytes"),
    "java/util/Arrays" -> Set("fill", "setAll", "parallelSetAll", "parallelPrefix"),
    "java/io/PrintStream" -> Set(),
    "java/io/PrintWriter" -> Set(),
    "java/io/OutputStream" -> Set(),
    "java/io/Writer" -> Set(),
    "java/lang/Math" -> Set(),
    "java/lang/StrictMath" -> Set())

  // a library method without a model or summary may write anything into the arrays that it gets, unless it is known
  // to only read them
  def writeArrayArguments(mth: Method, args: Seq[Value]): Unit =
    val readOnly = readsArrays.get(mth.classFile.thisType.fqn).exists(writing => !writing.contains(mth.name))
    if !readOnly then args.foreach:
      case Value.ReferenceValue(r) => r.arrays.foreach(a => store.write(a.elements, topOf(a.arrayType.componentType)))
      case _ => ()

  // System.arraycopy: the destination arrays get the elements of the source arrays
  private def arraycopy(args: Seq[Value])(using site: Site): Value =
    val Seq(src, srcPos, dest, destPos, length) = args
    nonNull(src)(src => nonNull(dest): dest =>
      val srcArrays = src.asRef.arrays
      val destArrays = dest.asRef.arrays
      val srcElements = srcArrays.toSeq.flatMap(a => store.read(a.elements).toOption) ++
        Option.when(src.asRef.unknown || src.asRef.objects.nonEmpty)(Value.TopValue)
      destArrays.foreach(d => srcElements.foreach(e => store.write(d.elements, e)))
      // the copy fails if the arrays are not arrays of compatible types or the ranges are not within the arrays
      val storeChecks = for s <- srcArrays.toSeq.map(_.arrayType.componentType); d <- destArrays.toSeq.map(_.arrayType.componentType) yield
        if s.isBaseType || d.isBaseType then (if s == d then Some(false) else Some(true))
        else if isSubtype(s.asReferenceType, d.asReferenceType) then Some(false) else None
      val unknownTypes = src.asRef.unknown || dest.asRef.unknown || src.asRef.objects.nonEmpty || dest.asRef.objects.nonEmpty
      val mayFailStore = unknownTypes || storeChecks.exists(!_.contains(false))
      val inBounds = (srcPos, destPos, length) match
        case (Value.Int32(Topped.Actual(sp)), Value.Int32(Topped.Actual(dp)), Value.Int32(Topped.Actual(n))) if sp >= 0 && dp >= 0 && n >= 0 =>
          val fits = (arrays: Set[AbstractArray], pos: Int) => arrays.forall(a => a.length match
            case Topped.Actual(l) => pos.toLong + n <= l
            case Topped.Top => false)
          fits(srcArrays, sp) && fits(destArrays, dp) && !src.asRef.unknown && !dest.asRef.unknown
        case _ => false
      val exceptions = Option.when(mayFailStore)(ClassType.ArrayStoreException).toSeq ++
        Option.when(!inBounds)(ClassType.ArrayIndexOutOfBoundsException).toSeq
      mayThrow(void, exceptions*))

  // Arrays.fill(array, [from, to,] value)
  private def fill(args: Seq[Value])(using site: Site): Value =
    nonNull(args.head): a =>
      a.asRef.arrays.foreach(arr => store.write(arr.elements, args.last))
      val exceptions = (if args.size == 4 then Seq(IllegalArgumentException, ClassType.ArrayIndexOutOfBoundsException) else Seq()) ++
        (if a.asRef.arrays.exists(!_.arrayType.componentType.isBaseType) then Seq(ClassType.ArrayStoreException) else Seq())
      mayThrow(void, exceptions*)

  // an element of a slot, or one of the exceptions if the slot is empty
  private def element(v: Value, slot: Slot, exceptions: ClassType*)(using Site): Value =
    read(v, slot) match
      case Some(e) => mayThrow(e, exceptions*)
      case None if exceptions.nonEmpty => alternatives(exceptions.map(c => () => throwClass(c)))
      case None => unknownValue

  private def elementOrNull(v: Value, slot: Slot)(using Site): Value =
    read(v, slot).map(e => alternatives(Seq(() => e, () => nullValue))).getOrElse(nullValue)

  // a view of the contents of the backing object, allocated at the call site
  private def view(kind: ViewKind, backingValue: Value, cls: ClassType)(using site: Site): Value =
    val v = interp.createObject(cls)(using Site.LibraryView(kind, site))
    v.asRef.objects.foreach(o => store.write(fieldAddr(o, Backing), backingValue))
    v

  // a collection with its own contents, allocated at the call site
  private def owned(cls: ClassType)(using site: Site): Value =
    interp.createObject(cls)(using Site.LibraryView(ViewKind.Owned, site))

  // -------------------------------------------------------------------------------------------------------------
  // calls of methods of the program by library methods

  private def isProgramObject(o: AbstractObject): Boolean = !project.isLibraryType(o.cls.thisType)

  // calls the method on the objects of the program that the receiver may be (the methods of library objects are
  // library methods, which are not analyzed). The result is ignored, the exceptions are propagated.
  private def callBack(receiver: Value, declaringClass: ClassType, name: String, descriptor: String, args: Seq[Value],
                       invokeType: InvokeType = InvokeType.Virtual)(using site: Site, fixed: Fixed): Unit = receiver match
    case Value.ReferenceValue(r) =>
      val objects = r.objects.filter(isProgramObject)
      if objects.nonEmpty then
        val callingClass = project.classFile(ClassType.Object).get
        objectOps.invokeMethod(site, invokeType, callingClass)(
          StaticMethodDeclaration(declaringClass, name, MethodDescriptor(descriptor)),
          Value.ReferenceValue(AbstractReference(objects, Set(), false, false)), args)(interp.invokeWrapper)
    case _ => ()

  // calls the method on the receiver (dispatching as an invoke instruction of the library) and returns its result
  private def callResult(receiver: Value, declaringClass: ClassType, name: String, descriptor: String, args: Seq[Value],
                         invokeType: InvokeType = InvokeType.Virtual)(using site: Site, fixed: Fixed): Value =
    val callingClass = project.classFile(ClassType.Object).get
    objectOps.invokeMethod(site, invokeType, callingClass)(
      StaticMethodDeclaration(declaringClass, name, MethodDescriptor(descriptor)), receiver, args)(interp.invokeWrapper)

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.ThreadLocal: the value of a thread local object is stored at a synthetic field of the object (the
  // analyzed program has a single thread). get returns the stored value or the initial value (the result of
  // initialValue, which the program may override, or of the supplier of ThreadLocal.withInitial).

  private val ThreadLocalType = ClassType("java/lang/ThreadLocal")
  private val SuppliedThreadLocalType = ClassType("java/lang/ThreadLocal$SuppliedThreadLocal")
  private val ThreadLocalValue = FieldIdent(ThreadLocalType, "$value", ClassType.Object)
  private val ThreadLocalSupplier = FieldIdent(ThreadLocalType, "$supplier", ClassType.Object)

  private def threadLocalModel(key: String, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    def receiver = args.head.asRef.objects
    key match
      case "java/lang/ThreadLocal.get()Ljava/lang/Object;" =>
        val initial = callResult(args.head, ThreadLocalType, "initialValue", "()Ljava/lang/Object;", Seq())
        receiver.foreach(o => store.write(fieldAddr(o, ThreadLocalValue), initial))
        Some(alternatives(receiver.toSeq.map(o => () => store.read(fieldAddr(o, ThreadLocalValue)).getOrElse(initial)) :+ (() => initial)))
      case "java/lang/ThreadLocal.set(Ljava/lang/Object;)V" =>
        receiver.foreach(o => store.write(fieldAddr(o, ThreadLocalValue), args(1)))
        Some(void)
      case "java/lang/ThreadLocal.remove()V" | "java/lang/ThreadLocal.<init>()V" => Some(void)
      case "java/lang/ThreadLocal.initialValue()Ljava/lang/Object;" => Some(nullValue)
      case "java/lang/ThreadLocal$SuppliedThreadLocal.initialValue()Ljava/lang/Object;" =>
        val suppliers = receiver.toSeq.map(o => store.read(fieldAddr(o, ThreadLocalSupplier)).getOrElse(unknownValue))
        Some(alternatives(suppliers.map(s => () => callResult(s, ClassType("java/util/function/Supplier"), "get", "()Ljava/lang/Object;", Seq(), InvokeType.Interface))))
      case "java/lang/ThreadLocal.withInitial(Ljava/util/function/Supplier;)Ljava/lang/ThreadLocal;" =>
        Some(nonNull(args.head): supplier =>
          val tl = interp.createObject(SuppliedThreadLocalType)
          tl.asRef.objects.foreach(o => store.write(fieldAddr(o, ThreadLocalSupplier), supplier))
          tl)
      case _ => None

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.ref.Reference (soft, weak and phantom references): the referent is stored at a synthetic field. The
  // garbage collector may clear a reference at any time, so get may also return null. (The concrete interpreter has
  // no garbage collector and models the native methods refersTo0 and clear0 in ConcreteNatives.)

  private val ReferenceType = ClassType("java/lang/ref/Reference")
  private val Referent = FieldIdent(ReferenceType, "$referent", ClassType.Object)

  private def referenceModel(name: String, desc: String, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val receiver = args.head.asRef.objects
    (name, desc) match
      case ("<init>", "(Ljava/lang/Object;)V") | ("<init>", "(Ljava/lang/Object;Ljava/lang/ref/ReferenceQueue;)V") =>
        receiver.foreach(o => store.write(fieldAddr(o, Referent), args(1)))
        Some(void)
      case ("get", "()Ljava/lang/Object;") =>
        // phantom references always return null
        Some(alternatives(receiver.toSeq.filterNot(o => isSubtype(o.cls.thisType, ClassType("java/lang/ref/PhantomReference")))
          .flatMap(o => store.read(fieldAddr(o, Referent)).toOption).map(v => () => v) :+ (() => nullValue)))
      case ("refersTo", "(Ljava/lang/Object;)Z") | ("enqueue" | "isEnqueued", "()Z") => Some(topInt)
      case ("clear", "()V") => Some(void)
      case _ => None

  // -------------------------------------------------------------------------------------------------------------

  // collections that compare their elements: sorted maps and sets, and priority queues
  private def isSorted(o: AbstractObject): Boolean =
    isSubtype(o.cls.thisType, SortedMapType) || isSubtype(o.cls.thisType, SortedSetType) || isSubtype(o.cls.thisType, PriorityQueueType)

  private def isHashed(o: AbstractObject): Boolean =
    !isSorted(o) && (isSubtype(o.cls.thisType, MapType) || isSubtype(o.cls.thisType, SetType) || isSubtype(o.cls.thisType, DictionaryType))

  // the comparisons of a key with the keys of a map or the elements of a set: hashCode and equals for hash-based
  // collections, compareTo or the comparator for sorted collections, equals for others. The library compares in both
  // directions (e.g., a sorted map compares the key with its keys, a view of it compares its keys with the bounds).
  private def compareKey(container: AbstractObject, key: Value)(using site: Site, fixed: Fixed): Unit =
    val self = Value.ReferenceValue(objectRef(container))
    val others = read(self, Slot.Elements).getOrElse(key)
    if isSorted(container) then
      read(self, Slot.Comparator) match
        case Some(cmp) =>
          callBack(cmp, ComparatorType, "compare", "(Ljava/lang/Object;Ljava/lang/Object;)I", Seq(key, others), InvokeType.Interface)
          callBack(cmp, ComparatorType, "compare", "(Ljava/lang/Object;Ljava/lang/Object;)I", Seq(others, key), InvokeType.Interface)
        case None =>
          callBack(key, ComparableType, "compareTo", "(Ljava/lang/Object;)I", Seq(others), InvokeType.Interface)
          callBack(others, ComparableType, "compareTo", "(Ljava/lang/Object;)I", Seq(key), InvokeType.Interface)
    else
      if isHashed(container) then callBack(key, ClassType.Object, "hashCode", "()I", Seq())
      callBack(key, ClassType.Object, "equals", "(Ljava/lang/Object;)Z", Seq(others))
      callBack(others, ClassType.Object, "equals", "(Ljava/lang/Object;)Z", Seq(key))

  // the keys of sorted maps without comparator, Hashtables and priority queues must not be null
  private def checkKey(container: AbstractObject, key: Value)(f: => Value)(using Site): Value =
    val requiresNonNull = (isSorted(container) && read(Value.ReferenceValue(objectRef(container)), Slot.Comparator).isEmpty) ||
      isSubtype(container.cls.thisType, HashtableType) || isSubtype(container.cls.thisType, PriorityQueueType)
    val exceptions = if isSorted(container) then Seq(ClassType.ClassCastException) else Seq()
    if requiresNonNull then nonNull(key)(_ => mayThrow(f, exceptions*)) else mayThrow(f, exceptions*)

  // writes through views and wrappers may be unsupported
  private def writable(o: AbstractObject)(f: => Value)(using Site): Value =
    if isView(o) && viewKind(o) != Some(ViewKind.Owned) then mayThrow(f, UnsupportedOperationException) else f

  // -------------------------------------------------------------------------------------------------------------
  // the models

  def invoke(mth: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val desc = mth.descriptor.toJVMDescriptor
    val key = s"${mth.classFile.thisType.fqn}.${mth.name}$desc"
    key match
      case "java/lang/Object.clone()Ljava/lang/Object;" => Some(cloneValue(args.head))
      case _ if key.startsWith("java/lang/ThreadLocal") => threadLocalModel(key, args)
      case _ if !mth.isStatic && isSubtype(mth.classFile.thisType, ReferenceType) && project.isLibraryType(mth.classFile.thisType) =>
        referenceModel(mth.name, desc, args)
      case _ if mth.isStatic => staticModel(key, args)
      case _ => args.head match
        case Value.ReferenceValue(r) if r.objects.size == 1 && r.arrays.isEmpty && !r.unknown && isContainer(r.objects.head) =>
          val o = r.objects.head
          val t = o.cls.thisType
          val model =
            if mth.isConstructor then constructorModel(o, desc, args.tail)
            else if isSubtype(t, EntryType) then entryModel(o, mth.name, desc, args.tail)
            else if isSubtype(t, IteratorType) || isSubtype(t, EnumerationType) then iteratorModel(o, mth.name, desc, args.tail)
            else if isSubtype(t, MapType) || isSubtype(t, DictionaryType) then mapModel(o, mth.name, desc, args.tail)
            else if isSubtype(t, CollectionType) then collectionModel(o, mth.name, desc, args.tail)
            else None
          // operations on views that are not modeled: the result is unknown, the method is not analyzed
          model.orElse(Option.when(isView(o))({ args.foreach(makeUnknown); topOf(mth.returnType) }))
        case _ => None

  private def constructorModel(o: AbstractObject, desc: String, args: Seq[Value])(using Site, Fixed): Option[Value] =
    val self = Value.ReferenceValue(objectRef(o))
    desc match
      case "()V" | "(F)V" => Some(void)
      case "(I)V" | "(IF)V" | "(IFZ)V" => Some(args.head match
        case Value.Int32(Topped.Actual(n)) if n >= 0 => void
        case _ => mayThrow(void, IllegalArgumentException))
      case "(Ljava/util/Collection;)V" | "(Ljava/util/SortedSet;)V" => Some(nonNull(args.head): c =>
        read(c, Slot.Elements).foreach(write(self, Slot.Elements, _))
        read(c, Slot.Comparator).foreach(write(self, Slot.Comparator, _))
        if isSorted(o) || isHashed(o) then read(c, Slot.Elements).foreach(compareKey(o, _))
        void)
      case "(Ljava/util/Map;)V" | "(Ljava/util/SortedMap;)V" => Some(nonNull(args.head): m =>
        read(m, Slot.Elements).foreach(write(self, Slot.Elements, _))
        read(m, Slot.Values).foreach(write(self, Slot.Values, _))
        read(m, Slot.Comparator).foreach(write(self, Slot.Comparator, _))
        read(m, Slot.Elements).foreach(compareKey(o, _))
        void)
      case "(Ljava/util/Comparator;)V" =>
        write(self, Slot.Comparator, args.head)
        Some(void)
      case "(ILjava/util/Comparator;)V" =>
        write(self, Slot.Comparator, args(1))
        Some(args.head match
          case Value.Int32(Topped.Actual(n)) if n >= 1 => void
          case _ => mayThrow(void, IllegalArgumentException))
      case _ => None

  private def collectionModel(o: AbstractObject, name: String, desc: String, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val self = Value.ReferenceValue(objectRef(o))
    def add(v: Value, result: => Value, exceptions: ClassType*): Value = writable(o):
      if isSorted(o) || isHashed(o) then compareKey(o, v)
      write(self, Slot.Elements, v)
      if isSorted(o) then checkKey(o, v)(mayThrow(result, exceptions*)) else mayThrow(result, exceptions*)
    def get(exceptions: ClassType*): Value = element(self, Slot.Elements, exceptions*)
    val isStack = isSubtype(o.cls.thisType, StackType)
    val isVector = isSubtype(o.cls.thisType, VectorType)
    val indexException = if isVector then ClassType.ArrayIndexOutOfBoundsException else IndexOutOfBoundsException
    (name, desc) match
      case ("add" | "offer" | "offerFirst" | "offerLast", "(Ljava/lang/Object;)Z") => Some(add(args.head, topInt))
      case ("add" | "addElement" | "addFirst" | "addLast" | "push", "(Ljava/lang/Object;)V") => Some(add(args.head, void))
      case ("push", "(Ljava/lang/Object;)Ljava/lang/Object;") => Some(add(args.head, args.head))
      case ("add", "(ILjava/lang/Object;)V") => Some(add(args(1), void, indexException))
      case ("insertElementAt", "(Ljava/lang/Object;I)V") => Some(add(args.head, void, ClassType.ArrayIndexOutOfBoundsException))
      case ("set", "(ILjava/lang/Object;)Ljava/lang/Object;") =>
        val old = get(indexException)
        Some(add(args(1), old))
      case ("setElementAt", "(Ljava/lang/Object;I)V") => Some(add(args.head, void, ClassType.ArrayIndexOutOfBoundsException))
      case ("addAll", "(Ljava/util/Collection;)Z") | ("addAll", "(ILjava/util/Collection;)Z") =>
        val c = args.last
        Some(nonNull(c): c =>
          read(c, Slot.Elements) match
            case Some(e) => add(e, topInt, (if args.size == 2 then Seq(indexException) else Seq())*)
            case None => mayThrow(topInt, (if args.size == 2 then Seq(indexException) else Seq())*))
      case ("get" | "remove", "(I)Ljava/lang/Object;") => Some(get(indexException))
      case ("elementAt", "(I)Ljava/lang/Object;") => Some(get(ClassType.ArrayIndexOutOfBoundsException))
      case ("getFirst" | "getLast" | "removeFirst" | "removeLast" | "element" | "remove" | "firstElement" | "lastElement" | "first" | "last", "()Ljava/lang/Object;") =>
        Some(get(NoSuchElementException))
      case ("pop" | "peek", "()Ljava/lang/Object;") if isStack => Some(get(EmptyStackException))
      case ("pop", "()Ljava/lang/Object;") => Some(get(NoSuchElementException))
      case ("peek" | "poll" | "pollFirst" | "pollLast" | "peekFirst" | "peekLast", "()Ljava/lang/Object;") => Some(elementOrNull(self, Slot.Elements))
      case ("ceiling" | "floor" | "higher" | "lower", "(Ljava/lang/Object;)Ljava/lang/Object;") =>
        compareKey(o, args.head)
        Some(checkKey(o, args.head)(elementOrNull(self, Slot.Elements)))
      case ("iterator" | "descendingIterator", "()Ljava/util/Iterator;") => Some(view(ViewKind.Elements, self, IteratorType))
      case ("listIterator", "()Ljava/util/ListIterator;") => Some(view(ViewKind.Elements, self, ListIteratorType))
      case ("listIterator", "(I)Ljava/util/ListIterator;") => Some(mayThrow(view(ViewKind.Elements, self, ListIteratorType), IndexOutOfBoundsException))
      case ("elements", "()Ljava/util/Enumeration;") => Some(view(ViewKind.Elements, self, EnumerationType))
      case ("subList", "(II)Ljava/util/List;") => Some(mayThrow(view(ViewKind.Elements, self, ListType), IndexOutOfBoundsException, IllegalArgumentException))
      case ("headSet" | "tailSet", "(Ljava/lang/Object;)Ljava/util/SortedSet;") | ("subSet", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/util/SortedSet;") =>
        args.foreach(compareKey(o, _))
        Some(mayThrow(view(ViewKind.Elements, self, SortedSetType), IllegalArgumentException, ClassType.NullPointerException, ClassType.ClassCastException))
      case ("descendingSet", "()Ljava/util/NavigableSet;") => Some(view(ViewKind.Elements, self, NavigableSetType))
      case ("toArray", "()[Ljava/lang/Object;") =>
        Some(arrayOps.makeArray(site)(arrayAlloc(site), elementOrNull(self, Slot.Elements), ArrayType(ClassType.Object), topInt))
      case ("toArray", "([Ljava/lang/Object;)[Ljava/lang/Object;") =>
        // the elements are stored in the given array if they fit, otherwise in a new array of the same type
        Some(nonNull(args.head): a =>
          val elements = elementOrNull(self, Slot.Elements)
          write(a, Slot.Elements, elements)
          val copies = a.asRef.arrays.toSeq.map(arr => () => arrayOps.makeArray(site)(arrayAlloc(site), elements, arr.arrayType, topInt))
          mayThrow(alternatives((() => a) +: copies), ClassType.ArrayStoreException))
      case ("contains" | "remove" | "removeElement", "(Ljava/lang/Object;)Z") | ("indexOf" | "lastIndexOf", "(Ljava/lang/Object;)I") =>
        compareKey(o, args.head)
        Some(if isSorted(o) then checkKey(o, args.head)(topInt) else topInt)
      case ("containsAll" | "removeAll" | "retainAll", "(Ljava/util/Collection;)Z") =>
        Some(nonNull(args.head): c =>
          read(c, Slot.Elements).foreach(compareKey(o, _))
          topInt)
      case ("clone", "()Ljava/lang/Object;") if !isView(o) => Some(cloneObject(o))
      case ("size" | "hashCode" | "capacity", "()I") | ("isEmpty", "()Z") | ("empty", "()Z") => Some(topInt)
      case ("search", "(Ljava/lang/Object;)I") =>
        compareKey(o, args.head)
        Some(topInt)
      case ("clear" | "removeAllElements" | "trimToSize", "()V") | ("ensureCapacity", "(I)V") => Some(void)
      case ("removeElementAt", "(I)V") => Some(mayThrow(void, ClassType.ArrayIndexOutOfBoundsException))
      case _ => None

  private def mapModel(o: AbstractObject, name: String, desc: String, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val self = Value.ReferenceValue(objectRef(o))
    val isHashtable = isSubtype(o.cls.thisType, HashtableType)
    def lookup(key: Value)(result: => Value): Value =
      compareKey(o, key)
      checkKey(o, key)(result)
    def put(key: Value, value: Value): Value = writable(o):
      lookup(key):
        val old = elementOrNull(self, Slot.Values)
        write(self, Slot.Elements, key)
        write(self, Slot.Values, value)
        // a Hashtable does not allow null values
        if isHashtable then nonNull(value)(_ => old) else old
    (name, desc) match
      case ("put" | "putIfAbsent", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;") => Some(put(args(0), args(1)))
      case ("get" | "remove", "(Ljava/lang/Object;)Ljava/lang/Object;") => Some(lookup(args.head)(elementOrNull(self, Slot.Values)))
      case ("getOrDefault", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;") =>
        Some(lookup(args.head)(alternatives(read(self, Slot.Values).map(v => () => v).toSeq :+ (() => args(1)))))
      case ("containsKey", "(Ljava/lang/Object;)Z") => Some(lookup(args.head)(topInt))
      case ("containsValue" | "contains", "(Ljava/lang/Object;)Z") =>
        read(self, Slot.Values).foreach(v => callBack(args.head, ClassType.Object, "equals", "(Ljava/lang/Object;)Z", Seq(v)))
        Some(if isHashtable then nonNull(args.head)(_ => topInt) else topInt)
      case ("putAll", "(Ljava/util/Map;)V") => Some(nonNull(args.head): m =>
        writable(o):
          read(m, Slot.Elements).foreach: k =>
            compareKey(o, k)
            write(self, Slot.Elements, k)
          read(m, Slot.Values).foreach(write(self, Slot.Values, _))
          void)
      case ("keySet", "()Ljava/util/Set;") => Some(view(ViewKind.Elements, self, SetType))
      case ("navigableKeySet" | "descendingKeySet", "()Ljava/util/NavigableSet;") => Some(view(ViewKind.Elements, self, NavigableSetType))
      case ("keys", "()Ljava/util/Enumeration;") => Some(view(ViewKind.Elements, self, EnumerationType))
      case ("values", "()Ljava/util/Collection;") => Some(view(ViewKind.Values, self, CollectionType))
      case ("elements", "()Ljava/util/Enumeration;") => Some(view(ViewKind.Values, self, EnumerationType))
      case ("entrySet", "()Ljava/util/Set;") => Some(view(ViewKind.Entries, self, SetType))
      case ("firstKey" | "lastKey", "()Ljava/lang/Object;") => Some(element(self, Slot.Elements, NoSuchElementException))
      case ("floorKey" | "ceilingKey" | "higherKey" | "lowerKey", "(Ljava/lang/Object;)Ljava/lang/Object;") =>
        Some(lookup(args.head)(elementOrNull(self, Slot.Elements)))
      case ("firstEntry" | "lastEntry" | "pollFirstEntry" | "pollLastEntry", "()Ljava/util/Map$Entry;") =>
        Some(if read(self, Slot.Elements).isEmpty then nullValue else alternatives(Seq(() => view(ViewKind.Entry, self, EntryType), () => nullValue)))
      case ("floorEntry" | "ceilingEntry" | "higherEntry" | "lowerEntry", "(Ljava/lang/Object;)Ljava/util/Map$Entry;") =>
        Some(lookup(args.head)(if read(self, Slot.Elements).isEmpty then nullValue else alternatives(Seq(() => view(ViewKind.Entry, self, EntryType), () => nullValue))))
      case ("headMap" | "tailMap", "(Ljava/lang/Object;)Ljava/util/SortedMap;") | ("subMap", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/util/SortedMap;") =>
        args.foreach(compareKey(o, _))
        Some(mayThrow(view(ViewKind.Map, self, SortedMapType), IllegalArgumentException, ClassType.NullPointerException, ClassType.ClassCastException))
      case ("descendingMap", "()Ljava/util/NavigableMap;") => Some(view(ViewKind.Map, self, NavigableMapType))
      case ("clone", "()Ljava/lang/Object;") if !isView(o) => Some(cloneObject(o))
      case ("size" | "hashCode", "()I") | ("isEmpty", "()Z") => Some(topInt)
      case ("clear", "()V") => Some(void)
      case _ => None

  private def iteratorModel(o: AbstractObject, name: String, desc: String, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val self = Value.ReferenceValue(objectRef(o))
    (name, desc) match
      case ("hasNext" | "hasPrevious" | "hasMoreElements", "()Z") | ("nextIndex" | "previousIndex", "()I") => Some(topInt)
      case ("next" | "previous" | "nextElement", "()Ljava/lang/Object;") =>
        Some(element(self, Slot.Elements, NoSuchElementException, ConcurrentModificationException))
      case ("remove", "()V") => Some(mayThrow(void, IllegalStateException, UnsupportedOperationException, ConcurrentModificationException))
      case ("set" | "add", "(Ljava/lang/Object;)V") =>
        write(self, Slot.Elements, args.head)
        Some(mayThrow(void, IllegalStateException, UnsupportedOperationException, ConcurrentModificationException,
          ClassType.ClassCastException, IllegalArgumentException))
      case _ => None

  private def entryModel(o: AbstractObject, name: String, desc: String, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val self = Value.ReferenceValue(objectRef(o))
    (name, desc) match
      case ("getKey", "()Ljava/lang/Object;") => Some(element(self, Slot.Elements))
      case ("getValue", "()Ljava/lang/Object;") => Some(element(self, Slot.Values))
      case ("setValue", "(Ljava/lang/Object;)Ljava/lang/Object;") =>
        val old = element(self, Slot.Values)
        write(self, Slot.Values, args.head)
        Some(mayThrow(old, UnsupportedOperationException))
      case _ => None

  private def staticModel(key: String, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    def wrapper(kind: ViewKind, cls: ClassType): Value = nonNull(args.head)(c => view(kind, c, cls))
    key match
      case "java/lang/System.arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V" => Some(arraycopy(args))
      case _ if key.startsWith("java/util/Arrays.fill(") => Some(fill(args))
      case "java/util/Arrays.asList([Ljava/lang/Object;)Ljava/util/List;" => Some(wrapper(ViewKind.Elements, ListType))
      case "java/util/Collections.unmodifiableCollection(Ljava/util/Collection;)Ljava/util/Collection;" |
           "java/util/Collections.synchronizedCollection(Ljava/util/Collection;)Ljava/util/Collection;" => Some(wrapper(ViewKind.Elements, CollectionType))
      case "java/util/Collections.unmodifiableList(Ljava/util/List;)Ljava/util/List;" |
           "java/util/Collections.synchronizedList(Ljava/util/List;)Ljava/util/List;" => Some(wrapper(ViewKind.Elements, ListType))
      case "java/util/Collections.unmodifiableSet(Ljava/util/Set;)Ljava/util/Set;" |
           "java/util/Collections.synchronizedSet(Ljava/util/Set;)Ljava/util/Set;" => Some(wrapper(ViewKind.Elements, SetType))
      case "java/util/Collections.unmodifiableSortedSet(Ljava/util/SortedSet;)Ljava/util/SortedSet;" => Some(wrapper(ViewKind.Elements, SortedSetType))
      case "java/util/Collections.unmodifiableMap(Ljava/util/Map;)Ljava/util/Map;" |
           "java/util/Collections.synchronizedMap(Ljava/util/Map;)Ljava/util/Map;" => Some(wrapper(ViewKind.Map, MapType))
      case "java/util/Collections.unmodifiableSortedMap(Ljava/util/SortedMap;)Ljava/util/SortedMap;" => Some(wrapper(ViewKind.Map, SortedMapType))
      case "java/util/Collections.singletonList(Ljava/lang/Object;)Ljava/util/List;" | "java/util/Collections.singleton(Ljava/lang/Object;)Ljava/util/Set;" =>
        val c = owned(if key.contains("singletonList") then ListType else SetType)
        write(c, Slot.Elements, args.head)
        Some(c)
      case "java/util/Collections.singletonMap(Ljava/lang/Object;Ljava/lang/Object;)Ljava/util/Map;" =>
        val m = owned(MapType)
        write(m, Slot.Elements, args(0))
        write(m, Slot.Values, args(1))
        Some(m)
      case "java/util/Collections.emptyList()Ljava/util/List;" => Some(owned(ListType))
      case "java/util/Collections.emptySet()Ljava/util/Set;" => Some(owned(SetType))
      case "java/util/Collections.emptyMap()Ljava/util/Map;" => Some(owned(MapType))
      case "java/util/Collections.addAll(Ljava/util/Collection;[Ljava/lang/Object;)Z" =>
        // calls add for every element, which is analyzed with the model of add if the collection is known
        Some(nonNull(args(0))(c => nonNull(args(1)): a =>
          read(a, Slot.Elements).foreach(e => c.asRef.objects.filter(isContainer).foreach: o =>
            if isSorted(o) || isHashed(o) then compareKey(o, e)
            write(Value.ReferenceValue(objectRef(o)), Slot.Elements, e))
          if c.asRef.unknown || c.asRef.objects.exists(o => !isContainer(o)) then makeUnknown(a)
          mayThrow(topInt, UnsupportedOperationException, ClassType.ClassCastException, IllegalArgumentException)))
      case "java/util/Collections.sort(Ljava/util/List;)V" =>
        Some(nonNull(args.head): l =>
          read(l, Slot.Elements).foreach(e => callBack(e, ComparableType, "compareTo", "(Ljava/lang/Object;)I", Seq(e), InvokeType.Interface))
          mayThrow(void, ClassType.ClassCastException, UnsupportedOperationException, IllegalArgumentException))
      case "java/util/Collections.sort(Ljava/util/List;Ljava/util/Comparator;)V" =>
        Some(nonNull(args.head): l =>
          read(l, Slot.Elements).foreach: e =>
            if args(1).asRef.mayBeNull then callBack(e, ComparableType, "compareTo", "(Ljava/lang/Object;)I", Seq(e), InvokeType.Interface)
            callBack(args(1), ComparatorType, "compare", "(Ljava/lang/Object;Ljava/lang/Object;)I", Seq(e, e), InvokeType.Interface)
          mayThrow(void, ClassType.ClassCastException, UnsupportedOperationException, IllegalArgumentException))
      case "java/util/Collections.reverse(Ljava/util/List;)V" | "java/util/Collections.shuffle(Ljava/util/List;)V" =>
        Some(nonNull(args.head)(_ => mayThrow(void, UnsupportedOperationException)))
      case "java/util/Collections.max(Ljava/util/Collection;)Ljava/lang/Object;" | "java/util/Collections.min(Ljava/util/Collection;)Ljava/lang/Object;" =>
        Some(nonNull(args.head): c =>
          read(c, Slot.Elements).foreach(e => callBack(e, ComparableType, "compareTo", "(Ljava/lang/Object;)I", Seq(e), InvokeType.Interface))
          element(c, Slot.Elements, NoSuchElementException, ClassType.ClassCastException))
      case _ => None
