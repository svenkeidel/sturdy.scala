package sturdy.language.bytecode.analyses

import org.opalj.br.*
import org.opalj.br.analyses.Project
import sturdy.data.MayJoin.WithJoin
import sturdy.effect.failure.Failure
import sturdy.language.bytecode.abstractions.{Addr, AddrSet, FieldIdent, InvokeType, Site, StaticMethodDeclaration, StringPattern, ViewKind}
import sturdy.language.bytecode.{ProjectResources, ServiceProviders}
import sturdy.language.bytecode.generic.{JDKModels, ReflectionLookup}
import sturdy.language.bytecode.util.ClassTypeValues
import sturdy.values.references.PowersetAddr

import java.net.URL

// Models of library methods that return objects of the analyzed program, for the constant analysis: the abstract
// instance of the interface of the models of JDK methods (generic.JDKModels), whose operations the concrete
// interpreter implements in ConcreteJDKModels. The operations that the analysis does not model have their default
// (None): the next model of the dispatch is consulted (AbstractInterpreter.Instance.invokeModel): the summary of the
// method, if any, or else the unknown result of a library method without a model.
//
// Without a model, the result of a library method is an unknown value. When the program calls one of its own methods
// on such an unknown object, the analysis cannot know which method is called and does not analyze it, which is
// unsound for programs that store their own objects in library data structures and get them back. The models return
// the objects of the program that the library methods return:
//
// - Object.clone: a shallow copy of the receiver, allocated at the call site.
// - collections and maps (java.util): the collections and maps of library classes are abstract values of their own
//   (AbstractInterpreter.AbstractCollection and AbstractMap) without the fields of their classes: all elements of a
//   collection are summarized by a single abstract location per allocation site, and the keys and the values of a map
//   by one location each (Addr.Contents). The models of the methods that add elements (add, put, addAll, ...) join the
//   added values into the summaries (weak updates), the models of the methods that return elements (get, remove, poll,
//   next, ...) return the summaries. The methods that take functions of the program (forEach, removeIf, replaceAll,
//   sort, computeIfAbsent, compute, merge, ...) call them on the summaries and add their results; the factories of
//   immutable collections (List.of, Set.of, Map.of, Map.entry, copyOf) allocate collections with their arguments.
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
// - strings: the methods of String that compute strings (concat, substring, valueOf) return computed strings, whose
//   content a prefix/suffix pattern describes (StringPattern, Site.ComputedString), and the methods that inspect the
//   content (length, isEmpty, equals, startsWith, ...) are decided by the patterns. String.valueOf(obj) and
//   Object.toString call the methods of the program that the library calls (toString, hashCode).
// - string builders (StringBuilder, StringBuffer): the content of a builder is stored at a synthetic field. Since
//   javac (and OPAL's rewriting of string concatenation) appends to a builder in a chain
//   (`new StringBuilder().append(a).append(b).toString()`), a weak update of a single content per allocation site
//   would join every intermediate content of the chain into the content of the builder. Instead, every append returns
//   a version of the abstract builder (the same allocation site, Site.BuilderVersion(builder, call site)) with a content
//   of its own. An append writes the new content into all versions of the builder (weak updates), since every
//   reference to the builder sees the append; the version that it returns has exactly the new content.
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
// The concrete interpreter executes the bytecode of the JDK for most of these methods; it models their native methods
// (Object.clone, Reference.get0/refersTo0/clear0) in ConcreteJDKModels. JDKModelsTest tests the soundness of each
// model against the concrete interpreter, and the concrete interpreter against the JVM.
class AbstractJDKModels(interp: AbstractInterpreter.Instance) extends JDKModels[AbstractInterpreter.Value](interp.project):
  import AbstractInterpreter.*
  import interp.{arrayAlloc, arrayOps, objAlloc, objectOps, project, store}

  private type Fixed = interp.Fixed

  private given WithJoin[Value] = interp.jvV
  private given WithJoin[Unit] = interp.joinUnit
  private given Failure = interp.failure
  private given Project[URL] = interp.project

  private def throwClass(c: ClassType)(using site: Site): Nothing = interp.throwClass(site)(c)

  private def npe(using Site): Nothing = throwClass(ClassType.NullPointerException)

  private def unknownObject: Value = Value.ReferenceValue(topRef.copy(maybeNull = false))
  private def unknownValue: Value = topOf(ClassType.Object)
  private val nullValue: Value = Value.ReferenceValue(nullRef)
  private val void: Value = Value.Void
  private val topInt: Value = Value.Int32(topI32)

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
  // java.lang.Object.clone (a native method; the concrete interpreter models it in ConcreteJDKModels.objectClone)

  // a shallow copy, allocated at the call site like the copy of the concrete interpreter
  def cloneValue(receiver: Value)(using site: Site): Value =
    onRef(receiver)(cloneObject)(cloneArray)(unknownObject)(npe)

  // the copy of an array has the same type, length and elements
  private def cloneArray(a: AbstractArray)(using site: Site): Value =
    val elements = store.read(a.elements).getOrElse(elementTop(a))
    interp.makeArrayOfLength(site)(arrayAlloc(site), elements, a.arrayType, a.knownLength)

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
  private val IterableType = ClassType("java/lang/Iterable")
  private val ListIteratorType = ClassType("java/util/ListIterator")
  private val EnumerationType = ClassType("java/util/Enumeration")
  private val InputStreamType = ClassType("java/io/InputStream")
  private val URLType = ClassType("java/net/URL")
  private val DictionaryType = ClassType("java/util/Dictionary")
  private val StackType = ClassType("java/util/Stack")
  private val VectorType = ClassType("java/util/Vector")
  private val HashtableType = ClassType("java/util/Hashtable")
  private val PriorityQueueType = ClassType("java/util/PriorityQueue")
  private val ComparatorType = ClassType("java/util/Comparator")
  private val ComparableType = ClassType("java/lang/Comparable")

  private val NoSuchElementException = ClassType("java/util/NoSuchElementException")
  private val ConcurrentModificationException = ClassType("java/util/ConcurrentModificationException")
  private val ConcurrentHashMapType = ClassType("java/util/concurrent/ConcurrentHashMap")
  private val EmptyStackException = ClassType("java/util/EmptyStackException")
  private val IndexOutOfBoundsException = ClassType("java/lang/IndexOutOfBoundsException")
  private val UnsupportedOperationException = ClassType("java/lang/UnsupportedOperationException")
  private val IllegalStateException = ClassType("java/lang/IllegalStateException")
  private val IllegalArgumentException = ClassType("java/lang/IllegalArgumentException")

  // the slots of the contents: the elements of a collection (the keys of a map), the values of a map, and the
  // comparator of a sorted collection. A collection or a map stores them in its summaries (AbstractCollection,
  // AbstractMap); a view gives access to the contents of the object that it refers to.
  private enum Slot:
    case Elements, Values, Comparator

  // the object whose contents a view gives access to
  private val Backing = FieldIdent(ClassType.Object, "$backing", ClassType.Object)

  // the bounds of the views of a sorted collection or map (subSet, headMap, ...) in the collection or map: the JDK's
  // views keep their bounds and compare the keys of their operations with them (e.g., TreeMap.NavigableSubMap.tooHigh),
  // so compareKey compares the keys of the collection with them as well (found by ModelCorrectnessTest)
  private val Bounds = FieldIdent(ClassType.Object, "$bounds", ClassType.Object)

  private def sites(o: AbstractObject): Set[Site] = o.oid.addrs.collect { case Addr.Object(s) => s }

  private def fieldAddr(o: AbstractObject, ident: FieldIdent): AddrSet = PowersetAddr(sites(o).map(s => Addr.Field(s, ident)))

  def viewKind(o: AbstractObject): Option[ViewKind] = sites(o).toSeq match
    case Seq(Site.LibraryView(kind, _)) => Some(kind)
    case _ => None

  def isView(o: AbstractObject): Boolean = viewKind(o).isDefined

  // collections and maps of library classes (AbstractCollection, AbstractMap, see AbstractInterpreter.Instance.containerKind)
  // and views. Other iterators (e.g., Scanner, StringTokenizer) are not containers: their elements do not come from
  // methods that add elements.
  def isContainer(o: AbstractObject): Boolean = o match
    case _: AbstractCollection | _: AbstractMap => true
    case _ => isView(o)

  // where the contents of a slot of a value are stored
  private enum Source:
    case Stored(addr: AddrSet)
    // the entries of a map (they are created when they are read)
    case Entries(map: Value)
    // the contents are unknown (the origin of the unknown value and the origins it derives from, see
    // AbstractInterpreter.trackOrigins)
    case Unknown(origin: String, parents: Set[String] = Set())
    // the contents of a collection, map or iterator of the program: read with its methods (iterator, next, ...), see
    // programContents (unknown, with the label, outside of the models)
    case Program(o: AbstractObject, label: String)

  // without AbstractInterpreter.trackOrigins, the unknown sources have no labels (no strings are built)
  private val unlabelledUnknown = Source.Unknown("")
  private inline def unknownSource(inline origin: String, inline parents: Set[String] = Set()): Source =
    if trackOrigins then Source.Unknown(origin, parents) else unlabelledUnknown

  // the model that reads contents (for the labels of AbstractInterpreter.trackOrigins): the first frames of the
  // models outside the reading of contents
  private val contentReaders = Set("sources", "valueSources", "objectSources", "viewSources", "viewed", "read",
    "element", "elementOrNull", "modelCaller", "contents", "joined")
  private def modelCaller(): String =
    import scala.jdk.CollectionConverters.*
    StackWalker.getInstance().walk(fs => fs.limit(40).filter(f =>
      (f.getClassName.contains("AbstractJDKModels") || f.getClassName.contains("generic.JDKModels")) &&
        !contentReaders.exists(r => f.getMethodName == r || f.getMethodName.startsWith(r + "$"))).limit(2).toList)
      .asScala.map(f => s"${f.getMethodName.takeWhile(_ != '$')}:${f.getLineNumber}").mkString(" < ")

  private def backing(o: AbstractObject): Value = store.read(fieldAddr(o, Backing)).getOrElse(unknownValue)

  // the sources of the slot of the value, each once. Views refer to their backing objects, which may be views
  // themselves: the views and their backing objects form a graph, which is finite (a view is allocated at
  // Site.LibraryView(kind, call site), so there are finitely many views) but may be cyclic (e.g., a view of a view
  // allocated in a loop at the same call site) and may share backing objects (a view whose backing reference has
  // several objects). The graph is traversed once per object and slot: a backing object that is reached again
  // (another path or a cycle) adds no sources.
  private def sources(v: Value, slot: Slot): Seq[Source] =
    val result = scala.collection.mutable.LinkedHashSet[Source]()
    val visited = scala.collection.mutable.HashSet[(AbstractObject, Slot)]()
    def valueSources(v: Value, slot: Slot): Unit = v match
      case Value.ReferenceValue(r) =>
        if r.unknown then result += unknownSource("contents of an unknown object", r.origins)
        if slot == Slot.Elements then r.arrays.foreach(a => result += Source.Stored(a.elements))
        r.objects.foreach(o => if visited.add((o, slot)) then objectSources(o, slot))
      case _ => result += unknownSource("contents of an untyped value")
    def objectSources(o: AbstractObject, slot: Slot): Unit = o match
      // the summaries of the contents
      case c: AbstractCollection => slot match
        case Slot.Elements => result += Source.Stored(c.elements)
        case Slot.Values => ()
        case Slot.Comparator => result += Source.Stored(c.comparator)
      case m: AbstractMap => slot match
        case Slot.Elements => result += Source.Stored(m.keys)
        case Slot.Values => result += Source.Stored(m.values)
        case Slot.Comparator => result += Source.Stored(m.comparator)
      case _ => viewSources(o, slot)
    def viewSources(o: AbstractObject, slot: Slot): Unit =
      def viewed(s: Slot): Unit = valueSources(backing(o), s)
      viewKind(o) match
        // a collection or map of the program (or another object that is not a container of the models) that is the
        // backing object of a view or that a model reads (e.g., the copy constructor of ArrayList)
        case None =>
          val label = if trackOrigins then s"contents of a program collection ${o.cls.thisType.toJava} read by ${modelCaller()}" else ""
          result += (if isProgramObject(o) then Source.Program(o, label) else unknownSource(label))
        // the collections that the models allocate are AbstractCollections and AbstractMaps
        case Some(ViewKind.Owned) => result += unknownSource(s"contents of an owned view ${o.cls.thisType.toJava}")
        case Some(ViewKind.Map) => viewed(slot)
        case Some(ViewKind.Entry) => if slot != Slot.Comparator then viewed(slot)
        case Some(ViewKind.Elements) => if slot != Slot.Values then viewed(slot)
        case Some(ViewKind.Values) => if slot == Slot.Elements then viewed(Slot.Values)
        case Some(ViewKind.Entries) => if slot == Slot.Elements then result += Source.Entries(backing(o))
        // the contents of a proxy (whose methods call its invocation handler) are unknown
        case Some(ViewKind.Proxy | ViewKind.ProxyClass | ViewKind.ProxyConstructor) => result += unknownSource("contents of a proxy")
        // the contents of a lambda (whose method calls its implementation) are unknown
        case Some(ViewKind.Lambda(_, _)) => result += unknownSource("contents of a lambda")
        // the empty collections of Collections (EMPTY_SET, EMPTY_LIST, EMPTY_MAP, the empty iterators) have no contents
        case Some(ViewKind.Returned) if o.cls.thisType.fqn.startsWith("java/util/Collections$Empty") => ()
        case Some(k @ (ViewKind.Resource(_) | ViewKind.Returned | ViewKind.ClassLoader | ViewKind.Future)) =>
          result += unknownSource(s"contents of a ${k.productPrefix} view ${o.cls.thisType.toJava}")
    valueSources(v, slot)
    result.toSeq

  // the contents of a slot, None if the slot is empty
  private def read(v: Value, slot: Slot)(using site: Site): Option[Value] =
    val values = sources(v, slot).flatMap:
      case Source.Stored(addr) => store.read(addr) match
        case sturdy.data.JOptionA.Some(x) => Some(x)
        case sturdy.data.JOptionA.NoneSome(x) => Some(x)
        case sturdy.data.JOptionA.None() => None
      case Source.Entries(map) => Some(view(ViewKind.Entry, map, EntryType))
      case Source.Unknown(origin, parents) => Some(withOrigin(origin, parents)(unknownValue))
      case Source.Program(o, label) => programContents(o, slot, label)
    values.reduceOption((v1, v2) => alternatives(Seq(() => v1, () => v2)))

  // the contents of a slot of a collection, map, iterator or enumeration of the program, read as the JDK reads them: the
  // elements with iterator() (or the receiver itself if it is an iterator), hasNext() and next(), the keys and values
  // of a map with entrySet().iterator() and getKey() or getValue(), the comparator of a sorted set or map with
  // comparator(). The methods of the program are analyzed, their exceptions propagate out of the model. Outside of the
  // models (no Fixed) and for other objects, the contents are unknown.
  private def programContents(o: AbstractObject, slot: Slot, label: String)(using site: Site): Option[Value] =
    def unknown = Some(withOrigin(label)(unknownValue))
    modelFixed match
      case None => unknown
      // a read of the contents of the object within the methods that read it (e.g., an iterator of the program whose
      // next reads a view of the collection itself, by an imprecision of the analysis), or nested too deeply: the
      // nested reads would analyze the methods again and again. The contents are those that the reads of the object
      // returned so far (a synthetic field of the object, which grows in the global heap: the rounds of the analysis
      // repeat until it is stable), nothing before the first read returned
      case Some(_) if programReads.exists(_ eq o) || programReads.size >= MaxProgramReads =>
        store.read(fieldAddr(o, programRead(slot))) match
          case sturdy.data.JOptionA.Some(x) => Some(x)
          case sturdy.data.JOptionA.NoneSome(x) => Some(x)
          case sturdy.data.JOptionA.None() => None
      case Some(fixed) =>
        programReads = o :: programReads
        val result = try programContentsWith(o, slot, label, fixed) finally programReads = programReads.tail
        result.foreach(v => joinField(fieldAddr(o, programRead(slot)), v))
        result

  // the contents of a slot of an object of the program that programContents read (see above)
  private val programReadFields = Map(
    Slot.Elements -> FieldIdent(ClassType.Object, "$programElements", ClassType.Object),
    Slot.Values -> FieldIdent(ClassType.Object, "$programValues", ClassType.Object),
    Slot.Comparator -> FieldIdent(ClassType.Object, "$programComparator", ClassType.Object))
  private def programRead(slot: Slot): FieldIdent = programReadFields(slot)

  // the objects whose contents programContents is reading, the innermost first
  private var programReads: List[AbstractObject] = Nil
  private val MaxProgramReads = 3

  private def programContentsWith(o: AbstractObject, slot: Slot, label: String, fixed: Fixed)(using site: Site): Option[Value] =
    def unknown = Some(withOrigin(label)(unknownValue))
    locally:
        given Fixed = fixed
        val self = selfOf(o)
        def is(t: ClassType) = project.classHierarchy.isSubtypeOf(o.cls.thisType, t)
        def call(receiver: Value, cls: ClassType, name: String, descriptor: String) =
          callResult(receiver, cls, name, descriptor, Seq(), InvokeType.Interface)
        def next(it: Value): Value =
          callBack(it, IteratorType, "hasNext", "()Z", Seq(), InvokeType.Interface)
          call(it, IteratorType, "next", "()Ljava/lang/Object;")
        def entry: Value = next(call(call(self, MapType, "entrySet", "()Ljava/util/Set;"), IterableType, "iterator", "()Ljava/util/Iterator;"))
        slot match
          case Slot.Elements =>
            if is(IteratorType) then Some(next(self))
            else if is(MapType) then Some(call(entry, EntryType, "getKey", "()Ljava/lang/Object;"))
            else if is(EntryType) then Some(call(self, EntryType, "getKey", "()Ljava/lang/Object;"))
            else if is(IterableType) then Some(next(call(self, IterableType, "iterator", "()Ljava/util/Iterator;")))
            else if is(EnumerationType) then
              callBack(self, EnumerationType, "hasMoreElements", "()Z", Seq(), InvokeType.Interface)
              Some(call(self, EnumerationType, "nextElement", "()Ljava/lang/Object;"))
            else unknown
          case Slot.Values =>
            if is(MapType) then Some(call(entry, EntryType, "getValue", "()Ljava/lang/Object;"))
            else if is(EntryType) then Some(call(self, EntryType, "getValue", "()Ljava/lang/Object;"))
            else unknown
          case Slot.Comparator =>
            if is(SortedSetType) then Some(call(self, SortedSetType, "comparator", "()Ljava/util/Comparator;"))
            else if is(SortedMapType) then Some(call(self, SortedMapType, "comparator", "()Ljava/util/Comparator;"))
            else unknown

  // the Fixed of the innermost model that is applied (for the calls of programContents), None outside of the models
  private var modelFixed: Option[Fixed] = None

  // adds the value to the contents of a slot
  private def write(target: Value, slot: Slot, v: Value): Unit =
    if slot == Slot.Values then
      target.asRef.objects.filter(isKeyedProperties).foreach: o =>
        putKeys match
          case Some(keys) => keys.foreach(k => joinField(fieldAddr(o, propertyKeyField(k)), v))
          case None => store.write(fieldAddr(o, PropertiesUntracked), unknownValue)
    sources(target, slot).foreach:
      case Source.Stored(addr) => store.write(addr, v)
      case _ => ()

  // the values of the properties by key: the Properties objects that the program allocates (of the class
  // Properties itself) store the values that are put with keys that are known exactly also in a synthetic field per
  // key. Values that are added otherwise (with other keys, by Properties.load of an unknown stream, by unmodeled
  // methods, ...) mark the object as untracked; getProperty of a tracked object with a known key returns the values
  // of the key only (otherwise all values, as for other maps)
  private val PropertiesUntracked = FieldIdent(PropertiesType, "$untracked", ClassType.Object)
  private def propertyKeyField(key: String): FieldIdent = FieldIdent(PropertiesType, "$key$" + key, ClassType.Object)
  // the keys of the put that is being written (None for other writes)
  private var putKeys: Option[Seq[String]] = None

  private def isKeyedProperties(o: AbstractObject): Boolean =
    o.cls.thisType == PropertiesType && sites(o).forall(isProgramAllocation)

  private def isTracked(o: AbstractObject): Boolean =
    isKeyedProperties(o) && store.read(fieldAddr(o, PropertiesUntracked)).toOption.isEmpty

  private def joinField(addr: AddrSet, v: Value): Unit =
    val old = store.read(addr).toOption.toSeq
    store.write(addr, if old.isEmpty then v else joinAll((old :+ v).map(x => () => x)))

  // writes the contents of a put with the key (the per-key values of Properties, see above)
  private def withKey[A](key: Value)(f: => A): A =
    val saved = putKeys
    putKeys = knownStrings(key)
    try f finally putKeys = saved

  // the contents of a collection, map or string builder may become anything (e.g., when it is passed to an unmodeled
  // library method)
  def makeUnknown(v: Value, cause: => String = "other"): Unit = v match
    case Value.ReferenceValue(r) =>
      val containers = r.objects.filter(isContainer)
      if containers.nonEmpty then
        interp.contentsMadeUnknown(cause, containers)
        val target = Value.ReferenceValue(AbstractReference(containers, Set(), false, false))
        val contents =
          if AbstractInterpreter.trackOrigins then
            val c = cause
            AbstractInterpreter.withOrigin(s"contents made unknown by $c", Seq(c))(topOf(ClassType.Object))
          else unknownValue
        write(target, Slot.Elements, contents)
        write(target, Slot.Values, contents)
      r.objects.filter(isBuilder).foreach(writeContent(_, Seq(StringPattern.Top)))
    case _ => ()

  // a library method without a model may write the fields that library classes declare in the objects that the
  // program allocated and that the method gets (e.g., the constructor of a library class or of the library superclass
  // of a class of the program initializes its fields): these fields become unknown. The objects that the models
  // allocate (class objects, reflective objects, boxes, views) are not changed by unmodeled methods.
  // listeners: a library method that registers a listener (a method add... or set..., or a constructor, with a
  // parameter whose type is an EventListener, e.g., addActionListener, addPropertyChangeListener, the constructor of
  // javax.swing.Timer) may call it later, when the event happens (in Swing and AWT, in the event dispatch thread).
  // The methods of the listener interfaces are called on the listeners of the program (and lambdas and proxies) as
  // alternatives at the registration, with unknown events; their exceptions do not propagate to the registration.
  private val EventListenerType = ClassType("java/util/EventListener")

  def callListeners(mth: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Unit =
    if mth.isConstructor || mth.name.startsWith("add") || mth.name.startsWith("set") then
      val offset = if mth.isStatic then 0 else 1
      mth.parameterTypes.zipWithIndex.foreach:
        case (pt: ClassType, i) if isSubtype(pt, EventListenerType) => args.lift(i + offset).foreach: arg =>
          val listeners = arg.asRef.objects.filter(o => isProgramObject(o) || viewKind(o).exists:
            case ViewKind.Lambda(_, _) | ViewKind.Proxy => true
            case _ => false)
          listeners.foreach: o =>
            // the listener interfaces: the declared type, or the listener interfaces of the object for EventListener
            val interfaces =
              if pt != EventListenerType then Set(pt)
              else project.classHierarchy.allSupertypes(o.cls.thisType, false).filter(t =>
                t != EventListenerType && project.classFile(t).exists(_.isInterfaceDeclaration) && isSubtype(t, EventListenerType)).toSet
            for
              itf <- interfaces.toSeq
              m <- listenerMethods(itf)
            do maybe:
              interp.catchThrown[Unit]:
                val callingClass = project.classFile(ClassType.Object).get
                objectOps.invokeMethod(site, InvokeType.Interface, callingClass)(
                  StaticMethodDeclaration(m.classFile.thisType, m.name, m.descriptor),
                  Value.ReferenceValue(AbstractReference(Set(o), Set(), false, false)), m.parameterTypes.map(topOf))(interp.invokeWrapper)
                ()
              .apply(_ => ())
        case _ => ()

  // the abstract methods of the listener interface and of its superinterfaces
  private def listenerMethods(itf: ClassType): Seq[Method] =
    (itf +: project.classHierarchy.allSupertypes(itf, false).toSeq).flatMap(project.classFile)
      .filter(_.isInterfaceDeclaration).flatMap(_.methods.filter(m => m.isAbstract && !m.isStatic))

  // the fields of the objects of library classes that the analysis tracks for the library methods without a model:
  // what setters and constructors store from their arguments in a field of the receiver (LibraryAllocations.
  // parameterStores) is joined in a synthetic field of the receiver objects, and the getters that return the field
  // (returnedFields) may return it, in addition to their other result (the field may also hold values that the
  // library code stores itself)
  private def libraryField(k: LibraryAllocations.FieldKey): FieldIdent = FieldIdent(k._1, "$lib$" + k._2, ClassType.Object)

  def storeLibraryFields(mth: Method, args: Seq[Value])(using Site): Unit =
    if !mth.isStatic && args.nonEmpty then
      val receivers = args.head.asRef.objects
      if receivers.nonEmpty then
        LibraryAllocations.strict(project).parameterStores(mth).foreach: (k, ps) =>
          val values = ps.toSeq.flatMap(p => args.lift(p + 1)).filter(_.isInstanceOf[Value.ReferenceValue])
          if values.nonEmpty then
            receivers.foreach: o =>
              val addr = fieldAddr(o, libraryField(k))
              val old = store.read(addr).toOption.toSeq
              store.write(addr, joinAll((old ++ values).map(v => () => v)))

  def withLibraryFields(mth: Method, args: Seq[Value], result: Value)(using Site): Value =
    if mth.isStatic || args.isEmpty || !mth.returnType.isReferenceType then result
    else
      val r = args.head.asRef
      val classes = r.objects.map(_.cls.thisType)
      val (receiver, exact) =
        if classes.size == 1 && !r.unknown then (classes.head, !r.objects.exists(isView)) else (mth.classFile.thisType, false)
      val fields = LibraryAllocations.strict(project).returnedFields(mth, Some(receiver), exact)
      val stored = for
        k <- fields.toSeq
        o <- r.objects.toSeq
        v <- store.read(fieldAddr(o, libraryField(k))).toOption.toSeq
      yield v
      if stored.isEmpty then result else joinAll((result +: stored).map(v => () => v))

  def writeLibraryFields(args: Seq[Value]): Unit = args.foreach:
    case Value.ReferenceValue(r) =>
      r.objects.filter(o => sites(o).exists(isProgramAllocation)).foreach(_.fields.foreach: (ident, addr) =>
        if project.isLibraryType(ident.declaringClass) && !isModelInitialized(ident) then store.write(addr, topOf(ident.fieldType)))
    case _ => ()

  private def isProgramAllocation(site: Site): Boolean = site.base match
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
  def writeArrayArguments(mth: Method, args: Seq[Value]): Unit = writeArrayArguments(mth.classFile.thisType.fqn, mth.name, args)

  def writeArrayArguments(declaringClass: String, name: String, args: Seq[Value]): Unit =
    val readOnly = readsArrays.get(declaringClass).exists(writing => !writing.contains(name))
    if !readOnly then args.foreach:
      case Value.ReferenceValue(r) => r.arrays.foreach(a => store.write(a.elements,
        withOrigin(s"elements of an array passed to library method ${declaringClass.replace('/', '.')}.$name")(topOf(a.arrayType.componentType))))
      case _ => ()

  // System.arraycopy: the destination arrays get the elements of the source arrays
  private def arraycopy(src: Value, srcPos: Value, dest: Value, destPos: Value, length: Value)(using site: Site): Value =
    nonNull(src)(src => nonNull(dest): dest =>
      val srcArrays = src.asRef.arrays
      val destArrays = dest.asRef.arrays
      // a copy between arrays of different primitive component types throws an ArrayStoreException without writing, and
      // the elements of an unknown source are the unknown value of the component type of the destination
      val unknownSrc = src.asRef.unknown || src.asRef.objects.nonEmpty
      destArrays.foreach: d =>
        val dt = d.arrayType.componentType
        val compatible = srcArrays.toSeq.filter(s => s.arrayType.componentType == dt || !s.arrayType.componentType.isBaseType && !dt.isBaseType)
        compatible.flatMap(s => store.read(s.elements).toOption).foreach(e => store.write(d.elements, e))
        if unknownSrc then store.write(d.elements, withOrigin("elements of an unknown array copied by arraycopy", src.asRef.origins)(topOf(dt)))
      // the copy fails if the arrays are not arrays of compatible types or the ranges are not within the arrays
      val storeChecks = for s <- srcArrays.toSeq.map(_.arrayType.componentType); d <- destArrays.toSeq.map(_.arrayType.componentType) yield
        if s.isBaseType || d.isBaseType then (if s == d then Some(false) else Some(true))
        else if isSubtype(s.asReferenceType, d.asReferenceType) then Some(false) else None
      val unknownTypes = src.asRef.unknown || dest.asRef.unknown || src.asRef.objects.nonEmpty || dest.asRef.objects.nonEmpty
      val mayFailStore = unknownTypes || storeChecks.exists(!_.contains(false))
      val inBounds = (srcPos, destPos, length) match
        case (Value.Int32(IntConst(sp)), Value.Int32(IntConst(dp)), Value.Int32(IntConst(n))) if sp >= 0 && dp >= 0 && n >= 0 =>
          val fits = (arrays: Set[AbstractArray], pos: Int) => arrays.forall(a => a.knownLength.exists(l => pos.toLong + n <= l))
          fits(srcArrays, sp) && fits(destArrays, dp) && !src.asRef.unknown && !dest.asRef.unknown
        case _ => false
      val exceptions = Option.when(mayFailStore)(ClassType.ArrayStoreException).toSeq ++
        Option.when(!inBounds)(ClassType.ArrayIndexOutOfBoundsException).toSeq
      mayThrow(void, exceptions*))

  // Arrays.fill(array, [from, to,] value)
  private def fill(array: Value, value: Value, ranged: Boolean)(using site: Site): Value =
    nonNull(array): a =>
      a.asRef.arrays.foreach(arr => store.write(arr.elements, value))
      val exceptions = (if ranged then Seq(IllegalArgumentException, ClassType.ArrayIndexOutOfBoundsException) else Seq()) ++
        (if a.asRef.arrays.exists(!_.arrayType.componentType.isBaseType) then Seq(ClassType.ArrayStoreException) else Seq())
      mayThrow(void, exceptions*)

  // an element of a slot, or one of the exceptions if the slot is empty
  private def element(v: Value, slot: Slot, exceptions: ClassType*)(using Site): Value =
    read(v, slot) match
      case Some(e) => mayThrow(e, exceptions*)
      case None if exceptions.nonEmpty => alternatives(exceptions.map(c => () => throwClass(c)))
      case None => withOrigin("element of an empty slot")(unknownValue)

  private def elementOrNull(v: Value, slot: Slot)(using Site): Value =
    read(v, slot).map(e => alternatives(Seq(() => e, () => nullValue))).getOrElse(nullValue)

  // a view of the contents of the backing object, allocated at the call site
  private def view(kind: ViewKind, backingValue: Value, cls: ClassType)(using site: Site): Value =
    val v = interp.createObject(viewClass(cls))(using Site.LibraryView(kind, site))
    v.asRef.objects.foreach(o => store.write(fieldAddr(o, Backing), backingValue))
    v

  // an entry of the map (e.g., the argument of removeEldestEntry that LinkedHashMap.put passes)
  def entryOf(map: Value)(using site: Site): Value = view(ViewKind.Entry, map, EntryType)

  // a collection with its own contents, allocated at the call site
  private def owned(cls: ClassType)(using site: Site): Value =
    interp.createObject(viewClass(cls))(using Site.LibraryView(ViewKind.Owned, site))

  // -------------------------------------------------------------------------------------------------------------
  // calls of methods of the program by library methods

  private def isProgramObject(o: AbstractObject): Boolean = !project.isLibraryType(o.cls.thisType)

  // calls the method on the objects of the program that the receiver may be (the methods of library objects are
  // library methods, which are not analyzed). The result is ignored, the exceptions are propagated. If the receiver
  // may also be a library object or an unknown object, the call of a method of the program may not happen at all: the
  // computation also continues without it (otherwise a call that only throws, e.g., compareTo on an object of the
  // program that is not Comparable, would cut off the computation for the library objects, e.g., the Integers of a
  // collection whose summarized elements are of several classes).
  private def callBack(receiver: Value, declaringClass: ClassType, name: String, descriptor: String, args: Seq[Value],
                       invokeType: InvokeType = InvokeType.Virtual)(using site: Site, fixed: Fixed): Unit = receiver match
    case Value.ReferenceValue(r) =>
      val objects = r.objects.filter(isProgramObject)
      if objects.nonEmpty then
        val callingClass = project.classFile(ClassType.Object).get
        def call(): Unit = objectOps.invokeMethod(site, invokeType, callingClass)(
          StaticMethodDeclaration(declaringClass, name, MethodDescriptor(descriptor)),
          Value.ReferenceValue(AbstractReference(objects, Set(), false, false)), args)(interp.invokeWrapper)
        if r.unknown || objects.size < r.objects.size then maybe(call()) else call()
    case _ => ()

  // calls the method on the receiver (dispatching as an invoke instruction of the library) and returns its result
  private def callResult(receiver: Value, declaringClass: ClassType, name: String, descriptor: String, args: Seq[Value],
                         invokeType: InvokeType = InvokeType.Virtual)(using site: Site, fixed: Fixed): Value =
    val callingClass = project.classFile(ClassType.Object).get
    objectOps.invokeMethod(site, invokeType, callingClass)(
      StaticMethodDeclaration(declaringClass, name, MethodDescriptor(descriptor)), receiver, args)(interp.invokeWrapper)

  // -------------------------------------------------------------------------------------------------------------
  // java.security.AccessController: doPrivileged runs the action (the analysis has no security manager and ignores the
  // access control context). The run method of a PrivilegedExceptionAction may throw checked exceptions, which
  // doPrivileged wraps in a PrivilegedActionException; unchecked exceptions and errors propagate unchanged.

  private val PrivilegedActionType = ClassType("java/security/PrivilegedAction")
  private val PrivilegedExceptionActionType = ClassType("java/security/PrivilegedExceptionAction")
  private val PrivilegedActionExceptionType = ClassType("java/security/PrivilegedActionException")
  private val RuntimeExceptionType = ClassType("java/lang/RuntimeException")
  private val ErrorType = ClassType("java/lang/Error")

  override def accessControllerDoPrivileged(action: Value, exceptionAction: Boolean)(using site: Site, fixed: Fixed): Option[Value] =
    val actionType = if exceptionAction then PrivilegedExceptionActionType else PrivilegedActionType
    def run(): Value = nonNull(action)(a => callResult(a, actionType, "run", "()Ljava/lang/Object;", Seq(), InvokeType.Interface))
    if !exceptionAction then Some(run())
    else Some(interp.catchThrown(run()): exc =>
      val r = exc.asRef
      val unchecked = r.objects.filter(o => isSubtype(o.cls.thisType, RuntimeExceptionType) || isSubtype(o.cls.thisType, ErrorType))
      val checked = r.objects -- unchecked
      alternatives(
        Option.when(unchecked.nonEmpty || r.unknown)(() =>
          interp.throwValue(Value.ReferenceValue(AbstractReference(unchecked, Set(), r.unknown, false)))).toSeq ++
        Option.when(checked.nonEmpty || r.unknown)(() => interp.throwClass(site)(PrivilegedActionExceptionType)).toSeq))

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.ThreadLocal: the value of a thread local object is stored at a synthetic field of the object (the
  // analyzed program has a single thread). get returns the stored value or the initial value (the result of
  // initialValue, which the program may override, or of the supplier of ThreadLocal.withInitial).

  private val ThreadLocalType = ClassType("java/lang/ThreadLocal")
  private val SuppliedThreadLocalType = ClassType("java/lang/ThreadLocal$SuppliedThreadLocal")
  private val ThreadLocalValue = FieldIdent(ThreadLocalType, "$value", ClassType.Object)
  private val ThreadLocalSupplier = FieldIdent(ThreadLocalType, "$supplier", ClassType.Object)

  override def threadLocalGet(threadLocal: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val receiver = threadLocal.asRef.objects
    val initial = callResult(threadLocal, ThreadLocalType, "initialValue", "()Ljava/lang/Object;", Seq())
    receiver.foreach(o => store.write(fieldAddr(o, ThreadLocalValue), initial))
    Some(alternatives(receiver.toSeq.map(o => () => store.read(fieldAddr(o, ThreadLocalValue)).getOrElse(initial)) :+ (() => initial)))

  override def threadLocalSet(threadLocal: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    threadLocal.asRef.objects.foreach(o => store.write(fieldAddr(o, ThreadLocalValue), value))
    Some(void)

  override def threadLocalRemove(threadLocal: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def threadLocalInit(threadLocal: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def threadLocalInitialValue(threadLocal: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(nullValue)

  override def suppliedThreadLocalInitialValue(threadLocal: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val suppliers = threadLocal.asRef.objects.toSeq.map(o => store.read(fieldAddr(o, ThreadLocalSupplier)).getOrElse(unknownValue))
    Some(alternatives(suppliers.map(s => () => callResult(s, ClassType("java/util/function/Supplier"), "get", "()Ljava/lang/Object;", Seq(), InvokeType.Interface))))

  override def threadLocalWithInitial(supplier: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(supplier): s =>
      val tl = interp.createObject(SuppliedThreadLocalType)
      tl.asRef.objects.foreach(o => store.write(fieldAddr(o, ThreadLocalSupplier), s))
      tl)

  // -------------------------------------------------------------------------------------------------------------
  // java.util.concurrent.atomic.AtomicReference: the value is stored at a synthetic field of the object (the analyzed
  // program has a single thread, so a compareAndSet may or may not succeed, and the functions of updateAndGet and
  // accumulateAndGet are called once). An unknown receiver holds an unknown value, and the values that the program
  // stores in it become unknown.

  private val AtomicReferenceType = ClassType("java/util/concurrent/atomic/AtomicReference")
  private val AtomicValue = FieldIdent(AtomicReferenceType, "$value", ClassType.Object)

  private def atomicValue(ref: Value)(using Site): Value =
    val r = ref.asRef
    alternatives(r.objects.toSeq.map(o => () => store.read(fieldAddr(o, AtomicValue)) match
        case sturdy.data.JOptionA.Some(v) => v
        case sturdy.data.JOptionA.NoneSome(v) => alternatives(Seq(() => v, () => nullValue))
        case _ => nullValue)
      ++ Option.when(r.unknown || r.objects.isEmpty)(() => unknownValue))

  private def setAtomicValue(ref: Value, value: Value): Unit =
    val r = ref.asRef
    r.objects.foreach(o => store.write(fieldAddr(o, AtomicValue), value))
    if r.unknown then makeUnknown(value, "stored in an unknown AtomicReference")

  // the methods are called on non-null receivers (the invoke instruction checks the receiver)
  override def atomicReferenceInit(ref: Value, value: Option[Value])(using site: Site, fixed: Fixed): Option[Value] =
    setAtomicValue(ref, value.getOrElse(nullValue))
    Some(void)
  override def atomicReferenceGet(ref: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(atomicValue(ref))
  override def atomicReferenceSet(ref: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    setAtomicValue(ref, value)
    Some(void)
  override def atomicReferenceCompareAndSet(ref: Value, expected: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    maybe(setAtomicValue(ref, value))
    Some(topInt)
  // getAndSet, and compareAndExchange (which returns the old value whether or not it succeeds)
  override def atomicReferenceGetAndSet(ref: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val old = atomicValue(ref)
    setAtomicValue(ref, value)
    Some(old)
  override def atomicReferenceUpdate(ref: Value, function: Value, x: Option[Value], returnsNew: Boolean)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(function): f =>
      val old = atomicValue(ref)
      val updated = x match
        case None => apply(f, UnaryOperatorType, "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", Seq(old))
        case Some(v) => apply(f, ClassType("java/util/function/BinaryOperator"), "apply", ObjObj, Seq(old, v))
      setAtomicValue(ref, updated)
      if returnsNew then updated else old)
  // String.valueOf of the value
  override def atomicReferenceToString(ref: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(valueOf(atomicValue(ref)))

  // -------------------------------------------------------------------------------------------------------------
  // library methods that call methods of the program any number of times and in any order (e.g., the handlers of
  // a parser, the drivers of the driver manager): the calls are repeated until the heap no longer changes, so every
  // call sees the effects of the others (with a flow-sensitive heap; with a global heap, the rounds do the same).
  // Each call may happen or not: its exceptions propagate, and the calls after it still happen. The heap only grows
  // (weak updates) and has a finite height, so the repetition terminates.

  private def untilStable[A](calls: => A): Seq[A] =
    val results = scala.collection.mutable.ArrayBuffer[A]()
    // a global store tells by its version whether it grew; a flow-sensitive one is compared
    def snapshot: Any = store match
      case g: sturdy.effect.GlobalMonotone => g.version
      case _ => store.getState
    var before = snapshot
    var changed = true
    while changed do
      results += calls
      val after = snapshot
      changed = after != before
      before = after
    results.toSeq

  // the call happens or not
  private def maybe(call: => Unit)(using Site): Unit =
    alternatives(Seq(() => { call; void }, () => void))

  private def readStatic(addr: AddrSet): Option[Value] = store.read(addr) match
    case sturdy.data.JOptionA.Some(x) => Some(x)
    case sturdy.data.JOptionA.NoneSome(x) => Some(x)
    case sturdy.data.JOptionA.None() => None

  // -------------------------------------------------------------------------------------------------------------
  // java.util.ServiceLoader: a service loader is a collection (Site.LibraryView(Owned)) whose elements are the
  // providers of the service: an instance of each provider class that the program declares in META-INF/services
  // (ServiceProviders), allocated at Site.ServiceProvider(class) and initialized with its constructor without
  // parameters (each constructor call may happen or not, its exceptions propagate out of load), and, if the service
  // is a library type (e.g., a provider interface of the JDK), unknown objects (the providers of the JDK's modules).
  // The concrete ServiceLoader instantiates the providers lazily, while iterating, and wraps the exceptions of the
  // constructors in ServiceConfigurationError: the model instantiates them at load and next may throw
  // ServiceConfigurationError. If the service class is unknown, the providers are unknown.

  private val ServiceLoaderType = ClassType("java/util/ServiceLoader")
  private val ServiceConfigurationError = ClassType("java/util/ServiceConfigurationError")

  private def serviceLoader(serviceClass: Value)(using site: Site, fixed: Fixed): Value =
    nonNull(serviceClass): c =>
      val r = c.asRef
      val services = if r.unknown || r.arrays.nonEmpty then None
        else Some(r.objects.toSeq.map(classObjectType)).filter(_.forall(_.isDefined)).map(_.flatten)
      val loader = owned(ServiceLoaderType)
      val providers: Seq[() => Value] = services match
        case None => Seq(() => unknownObject)
        case Some(ts) => ts.flatMap:
          case ct: ClassType =>
            ServiceProviders.of(project).getOrElse(ct, Seq()).filter(p => project.classFile(p).isDefined).map(p => () => provider(p)) ++
              Option.when(project.isLibraryType(ct))(() => unknownObject)
          case _ => Seq()
      providers.foreach(p => write(loader, Slot.Elements, p()))
      loader

  // an instance of the provider class, initialized with its constructor
  private def provider(cls: ClassType)(using site: Site, fixed: Fixed): Value =
    val obj = interp.createObject(cls)(using Site.ServiceProvider(cls))
    project.classFile(cls).flatMap(_.findMethod("<init>", MethodDescriptor.NoArgsAndReturnVoid)) match
      case Some(init) =>
        alternatives(Seq(
          () => { interp.ensureInitialization(init)(cls); callBack(obj, cls, "<init>", "()V", Seq(), InvokeType.Special(false)); void },
          () => void))
      case None => ()
    obj

  override def serviceLoaderLoad(service: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(serviceLoader(service))
  override def serviceLoaderLoad(service: Value, loader: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(serviceLoader(service))
  override def serviceLoaderLoadInstalled(service: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(serviceLoader(service))
  override def serviceLoaderLoadFromLayer(layer: Value, service: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(serviceLoader(service))

  // the operation on a service loader of the model (a collection of its providers)
  private def onServiceLoader(v: Value)(f: Value => Value): Option[Value] =
    onContainer(v)(o => Option.when(o.cls.thisType == ServiceLoaderType)(f(Value.ReferenceValue(objectRef(o)))))

  override def serviceLoaderIterator(loader: Value)(using site: Site, fixed: Fixed): Option[Value] =
    onServiceLoader(loader)(self => mayThrow(view(ViewKind.Elements, self, IteratorType), ServiceConfigurationError))

  override def serviceLoaderReload(loader: Value)(using site: Site, fixed: Fixed): Option[Value] = onServiceLoader(loader)(_ => void)

  // the consumer is called on the elements of the service loader or of the collection (or not at all, if it is empty)
  override def iterableForEach(iterable: Value, consumer: Value)(using site: Site, fixed: Fixed): Option[Value] =
    onServiceLoader(iterable): self =>
      nonNull(consumer): c =>
        read(self, Slot.Elements).foreach(e => maybe(apply(c, ConsumerType, "accept", "(Ljava/lang/Object;)V", Seq(e))))
        mayThrow(void, ServiceConfigurationError)
    .orElse(eachElement(iterable, consumer, ConsumerType, "accept", "(Ljava/lang/Object;)V"))

  // -------------------------------------------------------------------------------------------------------------
  // the factories of JAXP and StAX (DocumentBuilderFactory.newInstance, TransformerFactory.newInstance, ...): the
  // JDK's FactoryFinder takes the class named by the system property of the factory, then by jaxp.properties (which
  // names none in the JDK), then the first provider of the factory class that ServiceLoader finds (META-INF/services
  // of the program: ServiceProviders), and only without one the JDK's implementation. The model returns an instance
  // of a provider of the program (any of them, since the order of the class path is not modeled), or an unknown
  // object (the JDK's implementation) if there is none. SchemaFactory and XPathFactory only take providers that
  // support the schema language or object model, so they may also return the JDK's implementation.
  // XMLReaderFactory.createXMLReader reads the class name of the reader from the system property and from
  // META-INF/services/org.xml.sax.driver. The variants with a class name instantiate the named class (unknown if the
  // name is unknown or not a class of the program). The values that the program sets for the system properties of
  // the factories (System.setProperty) are stored at synthetic static locations (weak updates: a property may also
  // be unset again or set on the command line, so the lookup still considers the providers and the JDK's
  // implementation); the lookup also instantiates the classes they name.

  private val factoryTypes: Map[String, Boolean] = Map( // the factory class -> whether the JDK's implementation may be chosen over the providers
    "javax/xml/parsers/DocumentBuilderFactory" -> false, "javax/xml/parsers/SAXParserFactory" -> false,
    "javax/xml/transform/TransformerFactory" -> false, "javax/xml/datatype/DatatypeFactory" -> false,
    "javax/xml/stream/XMLInputFactory" -> false, "javax/xml/stream/XMLOutputFactory" -> false,
    "javax/xml/stream/XMLEventFactory" -> false, "javax/xml/validation/SchemaFactory" -> true,
    "javax/xml/xpath/XPathFactory" -> true)
  private val SaxDriverService = ClassType("org/xml/sax/driver")

  private val SystemType = ClassType("java/lang/System")
  private val factoryProperties: Set[String] = factoryTypes.keySet.map(_.replace('/', '.')) + "org.xml.sax.driver"
  private def propertyAddr(property: String): AddrSet =
    PowersetAddr(Set(Addr.Static(FieldIdent(SystemType, "$property:" + property, ClassType.String))))

  // System.setProperty(key, value): records the value if the key may be the property of a factory
  private def recordFactoryProperty(key: Value, value: Value): Unit =
    val keys = key match
      case Value.ReferenceValue(r) => knownString(r.copy(maybeNull = false)) match
        case Some(k) => Set(k).intersect(factoryProperties)
        case None => factoryProperties
      case _ => factoryProperties
    keys.foreach(k => store.write(propertyAddr(k), value))

  // the classes of the program that the program may have set as the system property of the factory, and whether it
  // may have set another value (an unknown string or a class that is not in the program)
  private def propertyClasses(property: String): (Seq[ClassType], Boolean) =
    readStatic(propertyAddr(property)) match
      case Some(Value.ReferenceValue(r)) =>
        val names = r.objects.toSeq.map(exactString)
        val classes = names.flatten.map(n => ClassType(n.replace('.', '/')))
          .filter(c => project.classFile(c).exists(cf => !project.isLibraryType(c) && !cf.isAbstract))
        (classes.distinct, r.unknown || r.arrays.nonEmpty || names.exists(_.isEmpty) || classes.size < names.flatten.size)
      case Some(_) => (Seq(), true)
      case None => (Seq(), false)

  // the lookup of the factory by the static method of the factory class (with its name and the parameter types of its
  // descriptor); className is the argument that names the class of the factory, if the method has one
  private def factory(factoryClass: String, name: String, params: String, className: Option[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val factory = ClassType(factoryClass)
    val returnType = if factoryClass == "org/xml/sax/helpers/XMLReaderFactory" then "Lorg/xml/sax/XMLReader;" else s"L$factoryClass;"
    val declared = project.classFile(factory).flatMap(_.findMethod(name, MethodDescriptor(s"($params)$returnType"))).toSeq.flatMap(declaredExceptions)
    val service = if factoryClass == "org/xml/sax/helpers/XMLReaderFactory" then SaxDriverService else factory
    val instances: Seq[() => Value] =
      className match
        case Some(n) =>
          knownString(n.asRef.copy(maybeNull = false)).map(n => ClassType(n.replace('.', '/'))) match
            case Some(c) if project.classFile(c).exists(cf => !project.isLibraryType(c) && !cf.isAbstract) => Seq(() => provider(c))
            case _ => Seq(() => unknownObject)
        case None =>
          val providers = ServiceProviders.of(project).getOrElse(service, Seq())
            .filter(p => project.classFile(p).exists(cf => !project.isLibraryType(p) && !cf.isAbstract))
          val (named, other) = propertyClasses(if service == SaxDriverService then "org.xml.sax.driver" else factory.toJava)
          (named ++ providers).distinct.map(p => () => provider(p)) ++
            Option.when(other || providers.isEmpty || factoryTypes.getOrElse(factory.fqn, true))(() => unknownObject)
    Some(mayThrow(alternatives(instances), declared*))

  private val DBF = "javax/xml/parsers/DocumentBuilderFactory"
  private val SPF = "javax/xml/parsers/SAXParserFactory"
  private val TF = "javax/xml/transform/TransformerFactory"
  private val DF = "javax/xml/datatype/DatatypeFactory"
  private val XIF = "javax/xml/stream/XMLInputFactory"
  private val XOF = "javax/xml/stream/XMLOutputFactory"
  private val XEF = "javax/xml/stream/XMLEventFactory"
  private val SF = "javax/xml/validation/SchemaFactory"
  private val XPF = "javax/xml/xpath/XPathFactory"
  private val XRF = "org/xml/sax/helpers/XMLReaderFactory"
  private val NameAndLoader = "Ljava/lang/String;Ljava/lang/ClassLoader;"
  private val Str = "Ljava/lang/String;"

  // the variants with the name of the factory class instantiate the named class (the String of the StAX factories
  // names a property, not a class)
  override def documentBuilderFactoryNewInstance()(using site: Site, fixed: Fixed): Option[Value] = factory(DBF, "newInstance", "", None)
  override def documentBuilderFactoryNewInstance(factoryClassName: Value, classLoader: Value)(using site: Site, fixed: Fixed): Option[Value] =
    factory(DBF, "newInstance", NameAndLoader, Some(factoryClassName))
  override def saxParserFactoryNewInstance()(using site: Site, fixed: Fixed): Option[Value] = factory(SPF, "newInstance", "", None)
  override def saxParserFactoryNewInstance(factoryClassName: Value, classLoader: Value)(using site: Site, fixed: Fixed): Option[Value] =
    factory(SPF, "newInstance", NameAndLoader, Some(factoryClassName))
  override def transformerFactoryNewInstance()(using site: Site, fixed: Fixed): Option[Value] = factory(TF, "newInstance", "", None)
  override def transformerFactoryNewInstance(factoryClassName: Value, classLoader: Value)(using site: Site, fixed: Fixed): Option[Value] =
    factory(TF, "newInstance", NameAndLoader, Some(factoryClassName))
  override def datatypeFactoryNewInstance()(using site: Site, fixed: Fixed): Option[Value] = factory(DF, "newInstance", "", None)
  override def datatypeFactoryNewInstance(factoryClassName: Value, classLoader: Value)(using site: Site, fixed: Fixed): Option[Value] =
    factory(DF, "newInstance", NameAndLoader, Some(factoryClassName))
  override def xmlInputFactoryNewInstance()(using site: Site, fixed: Fixed): Option[Value] = factory(XIF, "newInstance", "", None)
  override def xmlInputFactoryNewInstance(factoryId: Value, classLoader: Value)(using site: Site, fixed: Fixed): Option[Value] =
    factory(XIF, "newInstance", NameAndLoader, None)
  override def xmlInputFactoryNewFactory()(using site: Site, fixed: Fixed): Option[Value] = factory(XIF, "newFactory", "", None)
  override def xmlInputFactoryNewFactory(factoryId: Value, classLoader: Value)(using site: Site, fixed: Fixed): Option[Value] =
    factory(XIF, "newFactory", NameAndLoader, None)
  override def xmlOutputFactoryNewInstance()(using site: Site, fixed: Fixed): Option[Value] = factory(XOF, "newInstance", "", None)
  override def xmlOutputFactoryNewFactory()(using site: Site, fixed: Fixed): Option[Value] = factory(XOF, "newFactory", "", None)
  override def xmlOutputFactoryNewFactory(factoryId: Value, classLoader: Value)(using site: Site, fixed: Fixed): Option[Value] =
    factory(XOF, "newFactory", NameAndLoader, None)
  override def xmlEventFactoryNewInstance()(using site: Site, fixed: Fixed): Option[Value] = factory(XEF, "newInstance", "", None)
  override def xmlEventFactoryNewInstance(factoryId: Value, classLoader: Value)(using site: Site, fixed: Fixed): Option[Value] =
    factory(XEF, "newInstance", NameAndLoader, None)
  override def xmlEventFactoryNewFactory()(using site: Site, fixed: Fixed): Option[Value] = factory(XEF, "newFactory", "", None)
  override def xmlEventFactoryNewFactory(factoryId: Value, classLoader: Value)(using site: Site, fixed: Fixed): Option[Value] =
    factory(XEF, "newFactory", NameAndLoader, None)
  override def schemaFactoryNewInstance(schemaLanguage: Value)(using site: Site, fixed: Fixed): Option[Value] = factory(SF, "newInstance", Str, None)
  override def schemaFactoryNewInstance(schemaLanguage: Value, factoryClassName: Value, classLoader: Value)(using site: Site, fixed: Fixed): Option[Value] =
    factory(SF, "newInstance", Str + NameAndLoader, Some(factoryClassName))
  override def xPathFactoryNewInstance()(using site: Site, fixed: Fixed): Option[Value] = factory(XPF, "newInstance", "", None)
  override def xPathFactoryNewInstance(uri: Value)(using site: Site, fixed: Fixed): Option[Value] = factory(XPF, "newInstance", Str, None)
  override def xPathFactoryNewInstance(uri: Value, factoryClassName: Value, classLoader: Value)(using site: Site, fixed: Fixed): Option[Value] =
    factory(XPF, "newInstance", Str + NameAndLoader, Some(factoryClassName))
  override def xmlReaderFactoryCreateXMLReader()(using site: Site, fixed: Fixed): Option[Value] = factory(XRF, "createXMLReader", "", None)
  override def xmlReaderFactoryCreateXMLReader(className: Value)(using site: Site, fixed: Fixed): Option[Value] =
    factory(XRF, "createXMLReader", Str, Some(className))

  override def systemSetProperty(key: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    recordFactoryProperty(key, value)
    None

  // -------------------------------------------------------------------------------------------------------------
  // java.sql.DriverManager: the registered drivers are stored at a synthetic static location. Drivers are registered
  // with registerDriver (usually by the static initializer of the driver class, e.g., after Class.forName) and, when
  // the driver manager initializes its drivers, are the providers of java.sql.Driver in META-INF/services (the
  // service loader model). getConnection calls connect of the registered drivers, each of which may happen or not
  // (an earlier driver may connect), and returns a connection that a driver returns (not null) or throws
  // SQLException (no driver connects; the SQLExceptions of connect are caught, its other exceptions propagate).
  // getDriver calls acceptsURL and returns a registered driver. Deregistering keeps the driver (a weak update).
  // Unknown drivers (e.g., unknown objects, drivers of the JDK) connect with unknown connections.

  private val DriverManagerType = ClassType("java/sql/DriverManager")
  private val DriverType = ClassType("java/sql/Driver")
  private val SQLException = ClassType("java/sql/SQLException")
  private val Drivers: AddrSet = PowersetAddr(Set(Addr.Static(FieldIdent(DriverManagerType, "$drivers", ClassType.Object))))
  private val DriverActionType = ClassType("java/sql/DriverAction")
  private val DriverActions: AddrSet = PowersetAddr(Set(Addr.Static(FieldIdent(DriverManagerType, "$actions", ClassType.Object))))

  private def registeredDrivers()(using site: Site, fixed: Fixed): Option[Value] =
    ServiceProviders.of(project).getOrElse(DriverType, Seq()).filter(p => project.classFile(p).isDefined)
      .foreach(p => store.write(Drivers, provider(p)))
    readStatic(Drivers)

  // calls the method on the registered drivers (until the heap is stable, each call may happen or not); the results
  // of the calls
  private def callDrivers(name: String, descriptor: String, args: Seq[Value])(using site: Site, fixed: Fixed): Seq[Value] =
    registeredDrivers().toSeq.flatMap: drivers =>
      val r = drivers.asRef
      val programDrivers = r.objects.filter(isProgramObject)
      val results = scala.collection.mutable.ArrayBuffer[Value]()
      if programDrivers.nonEmpty then untilStable:
        programDrivers.foreach: d =>
          maybe(results += callResult(Value.ReferenceValue(objectRef(d)), DriverType, name, descriptor, args, InvokeType.Interface))
      results.toSeq ++
        Option.when(r.unknown || r.objects.exists(o => !isProgramObject(o)))(topOf(MethodDescriptor(descriptor).returnType))

  private def connection(url: Value, info: Value)(using site: Site, fixed: Fixed): Option[Value] = Some:
    if url.asRef.isDefinitelyNull then throwClass(SQLException)
    else
      val connections = callDrivers("connect", "(Ljava/lang/String;Ljava/util/Properties;)Ljava/sql/Connection;", Seq(url, info))
        .map(c => () => c match
          case Value.ReferenceValue(r) if r.objects.nonEmpty || r.arrays.nonEmpty || r.unknown => Value.ReferenceValue(r.copy(maybeNull = false))
          // the driver does not connect
          case _ => throwClass(SQLException))
      alternatives(connections :+ (() => throwClass(SQLException)))

  private def registerDriver(driver: Value)(using Site): Option[Value] =
    Some(nonNull(driver): d =>
      store.write(Drivers, d)
      void)

  override def driverManagerRegisterDriver(driver: Value)(using site: Site, fixed: Fixed): Option[Value] = registerDriver(driver)
  override def driverManagerRegisterDriver(driver: Value, action: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if !action.asRef.isDefinitelyNull then store.write(DriverActions, Value.ReferenceValue(action.asRef.copy(maybeNull = false)))
    registerDriver(driver)
  // calls deregister of the DriverAction of the driver, if it was registered with one
  override def driverManagerDeregisterDriver(driver: Value)(using site: Site, fixed: Fixed): Option[Value] =
    readStatic(DriverActions).foreach(a => maybe(callBack(a, DriverActionType, "deregister", "()V", Seq(), InvokeType.Interface)))
    Some(void)
  override def driverManagerGetConnection(url: Value)(using site: Site, fixed: Fixed): Option[Value] =
    connection(url, Value.ReferenceValue(topRef.copy(maybeNull = false)))
  override def driverManagerGetConnection(url: Value, info: Value)(using site: Site, fixed: Fixed): Option[Value] = connection(url, info)
  override def driverManagerGetConnection(url: Value, user: Value, password: Value)(using site: Site, fixed: Fixed): Option[Value] =
    connection(url, Value.ReferenceValue(topRef.copy(maybeNull = false)))
  override def driverManagerGetDriver(url: Value)(using site: Site, fixed: Fixed): Option[Value] =
    callDrivers("acceptsURL", "(Ljava/lang/String;)Z", Seq(url))
    Some(alternatives(registeredDrivers().map(d => () => Value.ReferenceValue(d.asRef.copy(maybeNull = false))).toSeq :+ (() => throwClass(SQLException))))
  override def driverManagerGetDrivers()(using site: Site, fixed: Fixed): Option[Value] =
    val list = owned(ListType)
    registeredDrivers().foreach(write(list, Slot.Elements, _))
    Some(view(ViewKind.Elements, list, EnumerationType))

  // -------------------------------------------------------------------------------------------------------------
  // XML parsers (SAX and DOM, java.xml): the parsers call the handlers of the program (content, error, DTD, lexical
  // and declaration handlers, entity resolvers) while they parse. The parsers are library objects that the factories
  // create (SAXParserFactory.newInstance, ...), which are unknown objects, so the handlers that the program registers
  // (XMLReader.setContentHandler, setProperty with the lexical handler, DocumentBuilder.setErrorHandler,
  // SAXParser.parse with a DefaultHandler, ...) are stored at a single synthetic static location, regardless of the
  // parser. The parse methods call every handler method of every registered handler that implements its interface,
  // with unknown arguments, in any order and any number of times: the calls are repeated until the heap no longer
  // changes (the parser may call the methods repeatedly). Exceptions of the handlers propagate out of parse
  // (e.g., ErrorHandler.fatalError rethrows the SAXParseException); parse also may throw the exceptions that it
  // declares (SAXException, IOException) and IllegalArgumentException (for null inputs).

  private val XMLReaderType = ClassType("org/xml/sax/XMLReader")
  private val SAX1ParserType = ClassType("org/xml/sax/Parser")
  private val DocumentBuilderType = ClassType("javax/xml/parsers/DocumentBuilder")
  private val SAXParserType = ClassType("javax/xml/parsers/SAXParser")
  private val xmlParserTypes = Seq(XMLReaderType, SAX1ParserType, DocumentBuilderType, SAXParserType)
  private val XmlHandlers: AddrSet = PowersetAddr(Set(Addr.Static(FieldIdent(XMLReaderType, "$handlers", ClassType.Object))))
  private val SAXException = ClassType("org/xml/sax/SAXException")

  // the modeled method that a call on an unknown object (e.g., the parser of a factory) resolves to
  def xmlParserMethod(declaringClass: ClassType, name: String, descriptor: MethodDescriptor): Option[Method] =
    if !xmlParserTypes.exists(isSubtype(declaringClass, _)) || !(registrations + "setProperty" + "parse").contains(name) then None
    else project.classFile(declaringClass).flatMap: cf =>
      (project.classHierarchy.allSuperclassesIterator(cf.thisType, true)(using project).flatMap(_.findMethod(name, descriptor)) ++
        declaredMethod(cf, StaticMethodDeclaration(declaringClass, name, descriptor)).iterator).nextOption()
    .filter(isXmlParser)

  private def isXmlParser(mth: Method): Boolean =
    !mth.isStatic && project.isLibraryType(mth.classFile.thisType) && xmlParserTypes.exists(isSubtype(mth.classFile.thisType, _))

  private val registrations = Set("setContentHandler", "setErrorHandler", "setDTDHandler", "setEntityResolver", "setDocumentHandler")

  // the methods of the handler interfaces; true if the reference arguments may be null (public and system ids)
  private val handlerMethods: Seq[(ClassType, String, String, Boolean)] =
    val content = ClassType("org/xml/sax/ContentHandler")
    val error = ClassType("org/xml/sax/ErrorHandler")
    val dtd = ClassType("org/xml/sax/DTDHandler")
    val resolver = ClassType("org/xml/sax/EntityResolver")
    val resolver2 = ClassType("org/xml/sax/ext/EntityResolver2")
    val lexical = ClassType("org/xml/sax/ext/LexicalHandler")
    val decl = ClassType("org/xml/sax/ext/DeclHandler")
    val document = ClassType("org/xml/sax/DocumentHandler")
    val str = "Ljava/lang/String;"
    Seq(
      (content, "setDocumentLocator", "(Lorg/xml/sax/Locator;)V", false),
      (content, "startDocument", "()V", false),
      (content, "endDocument", "()V", false),
      (content, "startPrefixMapping", s"($str$str)V", false),
      (content, "endPrefixMapping", s"($str)V", false),
      (content, "startElement", s"($str$str${str}Lorg/xml/sax/Attributes;)V", false),
      (content, "endElement", s"($str$str$str)V", false),
      (content, "characters", "([CII)V", false),
      (content, "ignorableWhitespace", "([CII)V", false),
      (content, "processingInstruction", s"($str$str)V", false),
      (content, "skippedEntity", s"($str)V", false),
      (content, "declaration", s"($str$str$str)V", true),
      (error, "warning", "(Lorg/xml/sax/SAXParseException;)V", false),
      (error, "error", "(Lorg/xml/sax/SAXParseException;)V", false),
      (error, "fatalError", "(Lorg/xml/sax/SAXParseException;)V", false),
      (dtd, "notationDecl", s"($str$str$str)V", true),
      (dtd, "unparsedEntityDecl", s"($str$str$str$str)V", true),
      (resolver, "resolveEntity", s"($str$str)Lorg/xml/sax/InputSource;", true),
      (resolver2, "getExternalSubset", s"($str$str)Lorg/xml/sax/InputSource;", true),
      (resolver2, "resolveEntity", s"($str$str$str$str)Lorg/xml/sax/InputSource;", true),
      (lexical, "startDTD", s"($str$str$str)V", true),
      (lexical, "endDTD", "()V", false),
      (lexical, "startEntity", s"($str)V", false),
      (lexical, "endEntity", s"($str)V", false),
      (lexical, "startCDATA", "()V", false),
      (lexical, "endCDATA", "()V", false),
      (lexical, "comment", "([CII)V", false),
      (decl, "elementDecl", s"($str$str)V", false),
      (decl, "attributeDecl", s"($str$str$str$str$str)V", true),
      (decl, "internalEntityDecl", s"($str$str)V", false),
      (decl, "externalEntityDecl", s"($str$str$str)V", true),
      (document, "setDocumentLocator", "(Lorg/xml/sax/Locator;)V", false),
      (document, "startDocument", "()V", false),
      (document, "endDocument", "()V", false),
      (document, "startElement", s"(${str}Lorg/xml/sax/AttributeList;)V", false),
      (document, "endElement", s"($str)V", false),
      (document, "characters", "([CII)V", false),
      (document, "ignorableWhitespace", "([CII)V", false),
      (document, "processingInstruction", s"($str$str)V", false))

  private def registerHandler(handler: Value): Unit = handler match
    case Value.ReferenceValue(r) if r.objects.exists(isProgramObject) =>
      store.write(XmlHandlers, Value.ReferenceValue(AbstractReference(r.objects.filter(isProgramObject), Set(), false, false)))
    case _ => ()

  // calls the handler methods until the heap no longer changes
  private def callHandlers()(using site: Site, fixed: Fixed): Unit = untilStable:
    readStatic(XmlHandlers).foreach: handlers =>
      val objects = handlers.asRef.objects
      handlerMethods.foreach: (iface, name, desc, nullable) =>
        val receivers = objects.filter(o => isSubtype(o.cls.thisType, iface))
        if receivers.nonEmpty then
          val params = MethodDescriptor(desc).parameterTypes.map: t =>
            val v = topOf(t)
            if t.isReferenceType && !nullable then Value.ReferenceValue(v.asRef.copy(maybeNull = false)) else v
          // each call may happen or not; the exceptions of a call propagate out of parse, the others still happen
          maybe(callBack(Value.ReferenceValue(AbstractReference(receivers, Set(), false, false)), iface, name, desc, params, InvokeType.Interface))

  private def parse(result: Value)(using site: Site, fixed: Fixed): Option[Value] =
    callHandlers()
    Some(mayThrow(result, SAXException, ClassType("java/io/IOException"), IllegalArgumentException))

  private def registration(handler: Value): Option[Value] =
    registerHandler(handler)
    Some(void)

  private def unknownDocument: Value = Value.ReferenceValue(topRef.copy(maybeNull = false))

  override def xmlReaderSetContentHandler(reader: Value, handler: Value)(using site: Site, fixed: Fixed): Option[Value] = registration(handler)
  override def xmlReaderSetErrorHandler(reader: Value, handler: Value)(using site: Site, fixed: Fixed): Option[Value] = registration(handler)
  override def xmlReaderSetDTDHandler(reader: Value, handler: Value)(using site: Site, fixed: Fixed): Option[Value] = registration(handler)
  override def xmlReaderSetEntityResolver(reader: Value, resolver: Value)(using site: Site, fixed: Fixed): Option[Value] = registration(resolver)
  // lexical and declaration handlers are properties of XMLReader
  override def xmlReaderSetProperty(reader: Value, name: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    registerHandler(value)
    Some(mayThrow(void, ClassType("org/xml/sax/SAXNotRecognizedException"), ClassType("org/xml/sax/SAXNotSupportedException")))
  override def xmlReaderParse(reader: Value, input: Value)(using site: Site, fixed: Fixed): Option[Value] = parse(void)
  override def sax1ParserSetDocumentHandler(parser: Value, handler: Value)(using site: Site, fixed: Fixed): Option[Value] = registration(handler)
  override def sax1ParserSetErrorHandler(parser: Value, handler: Value)(using site: Site, fixed: Fixed): Option[Value] = registration(handler)
  override def sax1ParserSetDTDHandler(parser: Value, handler: Value)(using site: Site, fixed: Fixed): Option[Value] = registration(handler)
  override def sax1ParserSetEntityResolver(parser: Value, resolver: Value)(using site: Site, fixed: Fixed): Option[Value] = registration(resolver)
  override def sax1ParserParse(parser: Value, input: Value)(using site: Site, fixed: Fixed): Option[Value] = parse(void)
  override def documentBuilderSetErrorHandler(builder: Value, handler: Value)(using site: Site, fixed: Fixed): Option[Value] = registration(handler)
  override def documentBuilderSetEntityResolver(builder: Value, resolver: Value)(using site: Site, fixed: Fixed): Option[Value] = registration(resolver)
  override def documentBuilderParse(builder: Value, input: Value)(using site: Site, fixed: Fixed): Option[Value] = parse(unknownDocument)
  override def documentBuilderParse(builder: Value, input: Value, systemId: Value)(using site: Site, fixed: Fixed): Option[Value] = parse(unknownDocument)
  // the handler is a DefaultHandler or HandlerBase
  override def saxParserParse(parser: Value, input: Value, handler: Value)(using site: Site, fixed: Fixed): Option[Value] =
    registerHandler(handler)
    parse(void)
  override def saxParserParse(parser: Value, input: Value, handler: Value, systemId: Value)(using site: Site, fixed: Fixed): Option[Value] =
    registerHandler(handler)
    parse(void)

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.ref.Reference (soft, weak and phantom references): the referent is stored at a synthetic field. The
  // garbage collector may clear a reference at any time, so get may also return null. (The concrete interpreter has
  // no garbage collector and models the native methods refersTo0 and clear0 in ConcreteJDKModels.)

  private val ReferenceType = ClassType("java/lang/ref/Reference")
  private val Referent = FieldIdent(ReferenceType, "$referent", ClassType.Object)
  private val Queue = FieldIdent(ReferenceType, "$queue", ClassType.Object)

  private def setReferent(reference: Value, referent: Value): Option[Value] =
    reference.asRef.objects.foreach(o => store.write(fieldAddr(o, Referent), referent))
    Some(void)

  override def referenceInit(reference: Value, referent: Value)(using site: Site, fixed: Fixed): Option[Value] = setReferent(reference, referent)
  // the queue is kept (it is reachable from the reference, ModelCorrectnessTest); the methods of ReferenceQueue have no
  // models, their results are unknown
  override def referenceInit(reference: Value, referent: Value, queue: Value)(using site: Site, fixed: Fixed): Option[Value] =
    reference.asRef.objects.foreach(o => store.write(fieldAddr(o, Queue), queue))
    setReferent(reference, referent)
  // phantom references always return null
  override def referenceGet(reference: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(alternatives(reference.asRef.objects.toSeq.filterNot(o => isSubtype(o.cls.thisType, ClassType("java/lang/ref/PhantomReference")))
      .flatMap(o => store.read(fieldAddr(o, Referent)).toOption).map(v => () => v) :+ (() => nullValue)))
  override def referenceRefersTo(reference: Value, obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(topInt)
  override def referenceEnqueue(reference: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(topInt)
  override def referenceIsEnqueued(reference: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(topInt)
  override def referenceClear(reference: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)

  // -------------------------------------------------------------------------------------------------------------

  // collections that compare their elements: sorted maps and sets, and priority queues
  private def isSorted(o: AbstractObject): Boolean =
    isSubtype(o.cls.thisType, SortedMapType) || isSubtype(o.cls.thisType, SortedSetType) || isSubtype(o.cls.thisType, PriorityQueueType)

  private val TreeifyingTypes = Seq(ClassType("java/util/HashMap"), ClassType("java/util/HashSet"),
    ClassType("java/util/concurrent/ConcurrentHashMap"))

  private def isTreeified(o: AbstractObject): Boolean = TreeifyingTypes.exists(t => isSubtype(o.cls.thisType, t))

  private def isHashed(o: AbstractObject): Boolean =
    !isSorted(o) && (isSubtype(o.cls.thisType, MapType) || isSubtype(o.cls.thisType, SetType) || isSubtype(o.cls.thisType, DictionaryType))

  // the comparisons of a key with the keys of a map or the elements of a set: hashCode and equals for hash-based
  // collections, compareTo or the comparator for sorted collections, equals for others. The library compares in both
  // directions (e.g., a sorted map compares the key with its keys, a view of it compares its keys with the bounds).
  private def compareKey(container: AbstractObject, key: Value)(using site: Site, fixed: Fixed): Unit =
    val self = Value.ReferenceValue(objectRef(container))
    // the key is also compared with itself (TreeMap.put compares the first key with itself)
    val others = read(self, Slot.Elements).fold(key)(e => joinAll(Seq(() => e, () => key)))
    if isSorted(container) then
      val bounds = store.read(fieldAddr(container, Bounds)).toOption
      compare(read(self, Slot.Comparator), key, bounds.fold(others)(b => joinAll(Seq(() => others, () => b))))
    else
      if isHashed(container) then callBack(key, ClassType.Object, "hashCode", "()I", Seq())
      // the library compares in either direction (HashMap: key.equals(k), AbstractCollection.contains: o.equals(e))
      alternatives(Seq(
        () => { callBack(key, ClassType.Object, "equals", "(Ljava/lang/Object;)Z", Seq(others)); void },
        () => { callBack(others, ClassType.Object, "equals", "(Ljava/lang/Object;)Z", Seq(key)); void }))
      // HashMap (and HashSet, LinkedHashMap, ...) and ConcurrentHashMap turn a bin of many colliding keys into a tree,
      // which orders the keys that are Comparable by compareTo (HashMap.compareComparables: key.compareTo(k));
      // found by ModelCorrectnessTest
      if isTreeified(container) then treeBinCompare(key, others)

  // the comparison of a key with the keys of a bin of a HashMap or ConcurrentHashMap that is a tree: compareTo of the
  // key if it is Comparable (HashMap.compareComparables)
  private def treeBinCompare(key: Value, others: Value)(using site: Site, fixed: Fixed): Unit =
    val comparable = key.asRef.objects.filter(o => isProgramObject(o) && isSubtype(o.cls.thisType, ComparableType))
    if comparable.nonEmpty then maybe(callBack(Value.ReferenceValue(AbstractReference(comparable, Set(), false, false)),
      ComparableType, "compareTo", "(Ljava/lang/Object;)I", Seq(others), InvokeType.Interface))

  // a comparison of the values a and b by the library, in either direction: with the comparator if it is not null,
  // otherwise (no comparator, or a comparator that may be null) with compareTo. The alternatives are separate
  // computations: a comparison that always throws (e.g., compareTo of an object of the program that is not
  // Comparable) does not cut off the other ones. A comparator of the library (e.g., Comparator.naturalOrder or
  // Collections.reverseOrder, whose results the analysis infers from the bytecode, see LibraryAllocations) or an
  // unknown comparator may call compareTo of the values.
  private def compare(comparator: Option[Value], a: Value, b: Value)(using site: Site, fixed: Fixed): Unit =
    val cmp = comparator.map(_.asRef)
    val natural = Option.when(cmp.forall(c => c.mayBeNull || c.unknown || c.objects.exists(!isProgramObject(_))))(Seq(
      () => { callBack(a, ComparableType, "compareTo", "(Ljava/lang/Object;)I", Seq(b), InvokeType.Interface); void },
      () => { callBack(b, ComparableType, "compareTo", "(Ljava/lang/Object;)I", Seq(a), InvokeType.Interface); void })).toSeq.flatten
    val withComparator = cmp.filter(!_.isDefinitelyNull).map(c => Value.ReferenceValue(c.copy(maybeNull = false))).toSeq.flatMap(c => Seq(
      () => { callBack(c, ComparatorType, "compare", "(Ljava/lang/Object;Ljava/lang/Object;)I", Seq(a, b), InvokeType.Interface); void },
      () => { callBack(c, ComparatorType, "compare", "(Ljava/lang/Object;Ljava/lang/Object;)I", Seq(b, a), InvokeType.Interface); void }))
    val alts = natural ++ withComparator
    if alts.nonEmpty then alternatives(alts)

  // the keys of sorted maps without comparator, Hashtables and priority queues must not be null
  private def checkKey(container: AbstractObject, key: Value)(f: => Value)(using Site): Value =
    val requiresNonNull = (isSorted(container) && read(Value.ReferenceValue(objectRef(container)), Slot.Comparator).isEmpty) ||
      isSubtype(container.cls.thisType, HashtableType) || isSubtype(container.cls.thisType, PriorityQueueType)
    val exceptions = if isSorted(container) then Seq(ClassType.ClassCastException) else Seq()
    if requiresNonNull then nonNull(key)(_ => mayThrow(f, exceptions*)) else mayThrow(f, exceptions*)

  // writes through views and wrappers, and to the (immutable) collections that the models allocate (Collections.emptyList,
  // List.of, ...), may be unsupported
  private def writable(o: AbstractObject)(f: => Value)(using Site): Value =
    if isView(o) then mayThrow(f, UnsupportedOperationException) else f

  // -------------------------------------------------------------------------------------------------------------
  // the dispatch and the operations on the objects of the collections and maps of the model

  // the operations of the interface (generic.JDKModels). Operations on views that are not modeled: the result is
  // unknown, the method is not analyzed
  // a lookup of the caller with full privileges (see AbstractMethodHandleModel)
  override def methodHandlesLookup()(using site: Site, fixed: Fixed): Option[Value] =
    val caller = site match
      case Site.Instruction(m, _) => m.classFile.thisType
      case _ => ClassType.Object
    Some(interp.createObject(ClassType("java/lang/invoke/MethodHandles$Lookup"))(using Site.LookupObject(caller, 0x5f)))

  // the library methods whose models are applied, the innermost first, with the class of their receiver (see viewClass)
  private var modeledCalls: List[(Method, Option[ClassType])] = Nil

  override def invoke(mth: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val receiver = if mth.isStatic then None else args.headOption.flatMap(a => a match
      case Value.ReferenceValue(r) if r.objects.size == 1 => Some(r.objects.head.cls.thisType)
      case _ => None)
    modeledCalls = (mth, receiver) :: modeledCalls
    val savedFixed = modelFixed
    modelFixed = Some(fixed)
    try invokeModel(mth, args) finally
      modeledCalls = modeledCalls.tail
      modelFixed = savedFixed

  // the class of a view (or of a collection with its own contents) that the model of the library method returns: the
  // class of the object that the method of the JDK returns when called on the receiver (e.g., ArrayList$Itr for
  // ArrayList.iterator(), see LibraryAllocations), or the interface (e.g., Iterator) if that class is not known
  private def viewClass(cls: ClassType): ClassType = modeledCalls.headOption match
    case Some((mth, receiver)) if mth.returnType.isReferenceType && project.classHierarchy.isSubtypeOf(cls, mth.returnType.asReferenceType) || mth.returnType == cls =>
      LibraryAllocations.of(project).returnedClass(mth, receiver, cls).getOrElse(cls)
    case _ => cls

  private def invokeModel(mth: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    super.invoke(mth, args).orElse:
      if mth.isStatic then None
      else onContainer(args.head)(o => Option.when(isView(o)):
        // a method of a type that the view cannot be an instance of (e.g., a method of an interface of the program
        // called on a view of the contents of a map, which reaches the call by an imprecision of the analysis) is not
        // called: the result is unknown, the arguments are not changed
        // the methods of Object (hashCode, equals, toString) do not change the contents of the view or of its arguments
        if AbstractInterpreter.viewMayBe(o, mth.classFile.thisType)(using project) && mth.classFile.thisType != ClassType.Object &&
            !LibraryResults.readsArguments(mth.classFile.thisType, mth.name, mth.descriptor) then
          args.foreach(makeUnknown(_, s"unmodeled view method ${sturdy.language.bytecode.generic.MethodModels.key(mth)} on ${o.cls.thisType.toJava}@${sites(o).mkString(",")}"))
        withOrigin(s"result of unmodeled view method ${sturdy.language.bytecode.generic.MethodModels.key(mth)}")(interp.libraryResultOf(mth.returnType)))

  // the operation on a collection or map of the model: the receiver is a single container object (see isContainer)
  private def onContainer(v: Value)(f: AbstractObject => Option[Value]): Option[Value] = v match
    case Value.ReferenceValue(r) if r.objects.size == 1 && r.arrays.isEmpty && !r.unknown && isContainer(r.objects.head) => f(r.objects.head)
    case _ => None

  private def container(v: Value)(f: AbstractObject => Value): Option[Value] = onContainer(v)(o => Some(f(o)))

  private def selfOf(o: AbstractObject): Value = Value.ReferenceValue(objectRef(o))

  // java.lang.Object.clone and System.arraycopy, Arrays.fill
  override def objectClone(obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(cloneValue(obj))
  override def systemArraycopy(src: Value, srcPos: Value, dest: Value, destPos: Value, length: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(arraycopy(src, srcPos, dest, destPos, length))
  override def arraysFill(array: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(fill(array, value, ranged = false))
  override def arraysFill(array: Value, fromIndex: Value, toIndex: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(fill(array, value, ranged = true))

  // Arrays.copyOf and copyOfRange: a new array (allocated at the call site) with the elements of the original, padded
  // with the default value of the component type. The copy has the type of the original (or the type of the Class
  // argument) and the new length (to - from for copyOfRange), if it is known.
  private def copyOfArray(original: Value, length: Value, newType: Option[Value], ranged: Boolean)(using site: Site, fixed: Fixed): Value =
    nonNull(original): o =>
      val knownLength = length match
        case Value.Int32(IntConst(n)) if n >= 0 => Some(n)
        case _ => None
      val copies = o.asRef.arrays.toSeq.flatMap: a =>
        val types: Seq[ArrayType] = newType match
          case None => Seq(a.arrayType)
          case Some(t) => t.asRef.objects.toSeq.map(c => classObjectType(c) match
            case Some(at: ArrayType) => Some(at)
            case _ => None) match
            case ts if ts.nonEmpty && ts.forall(_.isDefined) && !t.asRef.unknown => ts.flatten
            // an unknown type of the copy: an unknown array
            case _ => Seq()
        val elements = store.read(a.elements).getOrElse(elementTop(a))
        types.map(at => () =>
          val padded = joinAll(Seq(() => elements, () => interp.defaultValue(at.componentType)))
          interp.makeArrayOfLength(site)(arrayAlloc(site), padded, at, knownLength))
      val unknownCopy = Option.when(o.asRef.unknown || o.asRef.objects.nonEmpty ||
        (newType.nonEmpty && o.asRef.arrays.nonEmpty && copies.isEmpty))(() => withOrigin("copy of an unknown array", o.asRef.origins)(unknownValue))
      // an original without objects, arrays, unknown values or null (code that is not reachable): no copy
      if copies.isEmpty && unknownCopy.isEmpty then o
      else
        val result = alternatives(copies ++ unknownCopy)
        val exceptions = Seq(ClassType("java/lang/NegativeArraySizeException")) ++
          (if ranged then Seq(ClassType.ArrayIndexOutOfBoundsException, IllegalArgumentException) else Seq()) ++
          (if newType.nonEmpty then Seq(ClassType.ArrayStoreException, ClassType.NullPointerException) else Seq())
        knownLength match
          case Some(_) if !ranged => mayThrow(result, exceptions.filterNot(_.fqn == "java/lang/NegativeArraySizeException")*)
          case _ => mayThrow(result, exceptions*)

  override def arraysCopyOf(original: Value, newLength: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(copyOfArray(original, newLength, None, ranged = false))
  override def arraysCopyOf(original: Value, newLength: Value, newType: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(copyOfArray(original, newLength, Some(newType), ranged = false))
  private def rangeLength(from: Value, to: Value): Value = (from, to) match
    case (Value.Int32(IntConst(f)), Value.Int32(IntConst(t))) => Value.Int32(int32(t - f))
    case _ => topInt
  override def arraysCopyOfRange(original: Value, from: Value, to: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(copyOfArray(original, rangeLength(from, to), None, ranged = true))
  override def arraysCopyOfRange(original: Value, from: Value, to: Value, newType: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(copyOfArray(original, rangeLength(from, to), Some(newType), ranged = true))

  // Vector.copyInto: the elements are stored in the array (NullPointerException for a null array,
  // IndexOutOfBoundsException if it is too short, ArrayStoreException for an element of another type)
  override def vectorCopyInto(vector: Value, array: Value)(using site: Site, fixed: Fixed): Option[Value] = container(vector): o =>
    nonNull(array): a =>
      read(selfOf(o), Slot.Elements).foreach(e => write(a, Slot.Elements, e))
      mayThrow(void, ClassType.ArrayIndexOutOfBoundsException, ClassType.ArrayStoreException)

  // Properties (a Hashtable of the model): getProperty returns the value of the key if it is a string (otherwise null,
  // or the default value)
  // The defaults (Properties(Properties)) are at a synthetic field: getProperty also returns their values.
  private def propertyValue(props: Value, key: Value)(using Site, Fixed): Option[Value] = container(props): o =>
    nonNull(key): k =>
      compareKey(o, k)
      val keys = knownStrings(k)
      // the values of the key in tracked properties, the values of all keys in the others
      def valuesOf(p: Value): Seq[Value] =
        val r = p.asRef
        val (tracked, others) = r.objects.partition(isTracked)
        keys match
          case Some(ks) if tracked.nonEmpty =>
            tracked.toSeq.flatMap(t => ks.flatMap(key => store.read(fieldAddr(t, propertyKeyField(key))).toOption)) ++
              Option.when(others.nonEmpty || r.unknown)(Value.ReferenceValue(r.copy(objects = others))).toSeq.flatMap(read(_, Slot.Values))
          case _ => read(p, Slot.Values).toSeq
      val values = (selfOf(o) +: propertyDefaults(o)).flatMap(valuesOf).map: v =>
        val r = v.asRef
        Value.ReferenceValue(r.copy(objects = r.objects.filter(_.cls.thisType == ClassType.String),
          arrays = Set(), maybeNull = true))
      if values.isEmpty then nullValue else joinAll(values.map(v => () => v))

  private val PropertiesType = ClassType("java/util/Properties")
  private val PropertiesDefaults = FieldIdent(PropertiesType, "$defaults", PropertiesType)

  // the defaults of the properties and their defaults (up to a depth); unknown defaults are unknown containers
  private def propertyDefaults(o: AbstractObject, depth: Int = 0): Seq[Value] =
    if depth > 4 then Seq(unknownValue)
    else store.read(fieldAddr(o, PropertiesDefaults)).toOption.toSeq.flatMap: d =>
      val r = d.asRef
      val objects = r.objects.filter(isContainer)
      Option.when(objects.nonEmpty)(Value.ReferenceValue(AbstractReference(objects, Set(), false, false))).toSeq ++
        objects.toSeq.flatMap(propertyDefaults(_, depth + 1)) ++
        Option.when(r.unknown || r.objects.exists(!isContainer(_)))(unknownValue)

  override def propertiesInitDefaults(props: Value, defaults: Value)(using site: Site, fixed: Fixed): Option[Value] =
    container(props): o =>
      store.write(fieldAddr(o, PropertiesDefaults), defaults)
      void
  override def propertiesGetProperty(props: Value, key: Value)(using site: Site, fixed: Fixed): Option[Value] = propertyValue(props, key)
  override def propertiesGetProperty(props: Value, key: Value, defaultValue: Value)(using site: Site, fixed: Fixed): Option[Value] =
    propertyValue(props, key).map(v => joinAll(Seq(() => v, () => defaultValue)))
  override def propertiesSetProperty(props: Value, key: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    onContainer(props)(_ => Some(nonNull(key)(k => nonNull(value)(v => put(props, k, v).get))))

  // Properties.load: the properties of a resource of the program (see resourceStream) are put as string literals;
  // the properties of other streams are unknown. The stream may be malformed (IllegalArgumentException for a
  // malformed \uxxxx escape) or fail (IOException).
  override def propertiesLoad(props: Value, in: Value)(using site: Site, fixed: Fixed): Option[Value] = container(props): o =>
    nonNull(in): s =>
      val r = s.asRef
      r.objects.foreach: so =>
        sites(so).toSeq match
          case Seq(Site.LibraryView(ViewKind.Resource(path), _)) =>
            ProjectResources.read(project, path).foreach: bytes =>
              val loaded = java.util.Properties()
              try
                loaded.load(java.io.ByteArrayInputStream(bytes))
                loaded.stringPropertyNames().forEach(k => put(props, interp.makeStringObj(k), interp.makeStringObj(loaded.getProperty(k))))
              catch case _: IllegalArgumentException => ()
          case _ => makeUnknown(props, "Properties.load of a stream that is not a resource")
      if r.unknown || r.arrays.nonEmpty then makeUnknown(props, "Properties.load of a stream that is not a resource")
      mayThrow(void, ClassType("java/io/IOException"), IllegalArgumentException)
  // the names of the properties and of their defaults (if they have defaults, the names are unknown)
  override def propertiesPropertyNames(props: Value)(using site: Site, fixed: Fixed): Option[Value] =
    onContainer(props)(o => Some(if propertyDefaults(o).isEmpty then view(ViewKind.Elements, selfOf(o), EnumerationType) else owned(EnumerationType)))
  override def propertiesStringPropertyNames(props: Value)(using site: Site, fixed: Fixed): Option[Value] =
    onContainer(props)(o => Some(if propertyDefaults(o).isEmpty then view(ViewKind.Elements, selfOf(o), SetType) else owned(SetType)))

  // the stream of a resource of the program (ProjectResources): a view of the resource (ByteArrayInputStream, as
  // the concrete interpreter), null if the program has no resource with the name. The streams of names that are not
  // known exactly are unknown, or null.
  private def resourceStream(name: Value)(path: String => Option[String])(using site: Site): Value =
    onString(name): c =>
      alternatives(c.map:
        case StringPattern.Exact(n) => () => path(n) match
          case Some(p) if ProjectResources.read(project, p).isDefined =>
            interp.createObject(ClassType("java/io/ByteArrayInputStream"))(using Site.LibraryView(ViewKind.Resource(p), site))
          case Some(_) => nullValue
          case None => joinAll(Seq(() => unknownOf(InputStreamType), () => nullValue))
        case _ => () => joinAll(Seq(() => unknownOf(InputStreamType), () => nullValue)))

  // the URL of a resource of the program: a view of the resource, null if the program has no resource with the name;
  // the URLs of names that are not known exactly are unknown, or null. openStream of the view is the stream of the
  // resource.
  private def resourceURL(name: Value)(path: String => Option[String])(using site: Site): Value =
    onString(name): c =>
      alternatives(c.map:
        case StringPattern.Exact(n) => () => path(n) match
          case Some(p) if ProjectResources.read(project, p).isDefined =>
            interp.createObject(URLType)(using Site.LibraryView(ViewKind.Resource(p), site))
          case Some(_) => nullValue
          case None => joinAll(Seq(() => unknownOf(URLType), () => nullValue))
        case _ => () => joinAll(Seq(() => unknownOf(URLType), () => nullValue)))

  // the path of a resource relative to the class (Class.getResource and getResourceAsStream)
  private def relativePath(c: Value)(n: String): Option[String] =
    if n.startsWith("/") then Some(n.drop(1))
    else c.asRef.objects.toSeq.map(classObjectType) match
      case Seq(Some(ct: ClassType)) if !c.asRef.unknown => Some(ProjectResources.nameRelativeTo(ct, n))
      case _ => None

  override def classGetResource(cls: Value, name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(cls)(c => resourceURL(name)(relativePath(c))))
  override def classLoaderGetResource(loader: Value, name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(loader)(_ => resourceURL(name)(Some(_))))
  override def classLoaderGetSystemResource(name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(resourceURL(name)(Some(_)))

  // openStream of the URL of a resource; the streams of other URLs (and of unknown URLs) are unknown
  override def urlOpenStream(url: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val r = url.asRef
    val paths = r.objects.toSeq.map(o => sites(o).toSeq match
      case Seq(Site.LibraryView(ViewKind.Resource(p), _)) => Some(p)
      case _ => None)
    Option.when(paths.exists(_.isDefined)):
      nonNull(url)(_ => mayThrow(alternatives(paths.flatten.distinct.map(p => () =>
        interp.createObject(ClassType("java/io/ByteArrayInputStream"))(using Site.LibraryView(ViewKind.Resource(p), site))) ++
        Option.when(r.unknown || r.arrays.nonEmpty || paths.exists(_.isEmpty))(() => unknownOf(InputStreamType))),
        ClassType("java/io/IOException")))

  override def classGetResourceAsStream(cls: Value, name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(cls): c =>
      val types = c.asRef.objects.toSeq.map(classObjectType)
      resourceStream(name): n =>
        if n.startsWith("/") then Some(n.drop(1))
        else types match
          case Seq(Some(ct: ClassType)) if !c.asRef.unknown => Some(ProjectResources.nameRelativeTo(ct, n))
          case _ => None)
  override def classLoaderGetResourceAsStream(loader: Value, name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(loader)(_ => resourceStream(name)(Some(_))))
  override def classLoaderGetSystemResourceAsStream(name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(resourceStream(name)(Some(_)))

  // the constructors
  // the initial capacity must be at least the minimum
  private def checkCapacity(initialCapacity: Value, min: Int)(using Site): Value = initialCapacity match
    case Value.Int32(IntConst(n)) if n >= min => void
    case _ => mayThrow(void, IllegalArgumentException)

  private def capacity(c: Value, initialCapacity: Value, min: Int)(using Site): Option[Value] = container(c)(_ => checkCapacity(initialCapacity, min))

  override def containerInit(c: Value)(using site: Site, fixed: Fixed): Option[Value] = container(c)(_ => void)
  override def containerInit(c: Value, initialCapacity: Value)(using site: Site, fixed: Fixed): Option[Value] = capacity(c, initialCapacity, 0)
  override def containerInit(c: Value, initialCapacity: Value, loadFactor: Value)(using site: Site, fixed: Fixed): Option[Value] =
    capacity(c, initialCapacity, 0)
  override def containerInit(c: Value, initialCapacity: Value, loadFactor: Value, accessOrder: Value)(using site: Site, fixed: Fixed): Option[Value] =
    capacity(c, initialCapacity, 0)
  override def containerInitFromCollection(c: Value, source: Value)(using site: Site, fixed: Fixed): Option[Value] = container(c): o =>
    val self = selfOf(o)
    nonNull(source): s =>
      read(s, Slot.Elements).foreach(write(self, Slot.Elements, _))
      read(s, Slot.Comparator).foreach(write(self, Slot.Comparator, _))
      if isSorted(o) || isHashed(o) then read(s, Slot.Elements).foreach(compareKey(o, _))
      void
  override def containerInitFromMap(c: Value, source: Value)(using site: Site, fixed: Fixed): Option[Value] = container(c): o =>
    val self = selfOf(o)
    // the constructor of RenderingHints accepts null (no hints), the constructors of the other maps throw a
    // NullPointerException
    def fromMap(m: Value): Value =
      read(m, Slot.Elements).foreach(write(self, Slot.Elements, _))
      read(m, Slot.Values).foreach(write(self, Slot.Values, _))
      read(m, Slot.Comparator).foreach(write(self, Slot.Comparator, _))
      read(m, Slot.Elements).foreach(compareKey(o, _))
      void
    val r = source.asRef
    if o.cls.thisType == ClassType("java/awt/RenderingHints") && r.mayBeNull then
      if r.isDefinitelyNull then void
      else alternatives(Seq(() => fromMap(Value.ReferenceValue(r.copy(maybeNull = false))), () => void))
    else nonNull(source)(fromMap)
  override def containerInitComparator(c: Value, comparator: Value)(using site: Site, fixed: Fixed): Option[Value] = container(c): o =>
    write(selfOf(o), Slot.Comparator, comparator)
    void
  override def containerInitComparator(c: Value, initialCapacity: Value, comparator: Value)(using site: Site, fixed: Fixed): Option[Value] =
    container(c): o =>
      write(selfOf(o), Slot.Comparator, comparator)
      checkCapacity(initialCapacity, 1)

  // -------------------------------------------------------------------------------------------------------------
  // collections

  // adds the element to the collection
  private def add(o: AbstractObject, v: Value, result: => Value, exceptions: ClassType*)(using Site, Fixed): Value = writable(o):
    if isSorted(o) || isHashed(o) then compareKey(o, v)
    write(selfOf(o), Slot.Elements, v)
    if isSorted(o) then checkKey(o, v)(mayThrow(result, exceptions*)) else mayThrow(result, exceptions*)

  private def adds(c: Value, v: Value, result: => Value, exceptions: ClassType*)(using Site, Fixed): Option[Value] =
    container(c)(add(_, v, result, exceptions*))

  // an element of the collection, or one of the exceptions
  private def get(c: Value, exceptions: AbstractObject => Seq[ClassType])(using Site): Option[Value] =
    container(c)(o => element(selfOf(o), Slot.Elements, exceptions(o)*))

  // PriorityQueue.poll and remove() restore the heap after removing its head (siftDown): they compare the remaining
  // elements among each other (found by the correctness test of the models, ModelCorrectnessTest)
  private def restoreHeap(queue: Value)(using Site, Fixed): Unit = queue match
    case Value.ReferenceValue(r) =>
      r.objects.filter(o => !isView(o) && isSubtype(o.cls.thisType, PriorityQueueType)).foreach: o =>
        val self = selfOf(o)
        read(self, Slot.Elements).foreach(e => compare(read(self, Slot.Comparator), e, e))
    case _ => ()

  private def getOrNull(c: Value)(using Site): Option[Value] = container(c)(o => elementOrNull(selfOf(o), Slot.Elements))

  private def indexException(o: AbstractObject): ClassType =
    if isSubtype(o.cls.thisType, VectorType) then ClassType.ArrayIndexOutOfBoundsException else IndexOutOfBoundsException

  // compares the element with the elements of the collection (contains, indexOf, ...)
  private def search(c: Value, e: Value)(using Site, Fixed): Option[Value] = container(c): o =>
    compareKey(o, e)
    if isSorted(o) then checkKey(o, e)(topInt) else topInt

  private def addAll(c: Value, source: Value, exceptions: AbstractObject => Seq[ClassType])(using Site, Fixed): Option[Value] = container(c): o =>
    nonNull(source): s =>
      read(s, Slot.Elements) match
        case Some(e) => add(o, e, topInt, exceptions(o)*)
        case None => mayThrow(topInt, exceptions(o)*)

  private def compareAll(c: Value, other: Value)(using Site, Fixed): Option[Value] = container(c): o =>
    nonNull(other): s =>
      read(s, Slot.Elements).foreach(compareKey(o, _))
      topInt

  private def viewOf(c: Value, kind: ViewKind, cls: ClassType, exceptions: ClassType*)(using Site): Option[Value] =
    container(c)(o => mayThrow(view(kind, selfOf(o), cls), exceptions*))

  private def closest(c: Value, e: Value)(using Site, Fixed): Option[Value] = container(c): o =>
    compareKey(o, e)
    checkKey(o, e)(elementOrNull(selfOf(o), Slot.Elements))

  private def subSet(c: Value, bounds: Value*)(using Site, Fixed): Option[Value] = container(c): o =>
    bounds.foreach(compareKey(o, _))
    bounds.foreach(b => joinField(fieldAddr(o, Bounds), b))
    mayThrow(view(ViewKind.Elements, selfOf(o), SortedSetType), IllegalArgumentException, ClassType.NullPointerException, ClassType.ClassCastException)

  private def cloned(c: Value)(using Site): Option[Value] = onContainer(c)(o => Option.when(!isView(o))(cloneObject(o)))

  private def unknownInt(c: Value): Option[Value] = container(c)(_ => topInt)

  // toString, equals and hashCode of collections, maps and entries call the methods of their contents (the elements,
  // or the keys and the values): the methods of the objects of the program are called (callBack), the contents that
  // are collections, maps or entries of the model are visited recursively. Each container is visited once per call of
  // the outermost model (the contents of a summary may contain the container itself, and the containers that the
  // contents of several containers share would otherwise be visited once per path); visiting it again would call the
  // same methods with the same arguments. The results are unknown.
  private val visited = scala.collection.mutable.Set[AbstractObject]()
  private var visitDepth = 0

  private def visit(o: AbstractObject)(f: => Unit): Unit =
    if !visited.contains(o) then
      visited += o
      visitDepth += 1
      try f
      finally
        visitDepth -= 1
        if visitDepth == 0 then visited.clear()

  // the contents (elements, keys and values) of a container, joined
  private def contents(o: AbstractObject)(using Site): Option[Value] = joined(Seq(Slot.Elements, Slot.Values).flatMap(read(selfOf(o), _)))

  private def joined(vs: Seq[Value]): Option[Value] = vs.reduceOption((a, b) => alternatives(Seq(() => a, () => b)))

  private def containersOf(v: Value): Seq[AbstractObject] = v match
    case Value.ReferenceValue(r) => r.objects.toSeq.filter(isContainer)
    case _ => Seq()

  private def stringOfContents(o: AbstractObject)(using Site, Fixed): Value =
    visit(o)(contents(o).foreach(valueOf))
    interp.computedString(StringPattern.Top)

  private def hashOf(v: Value)(using Site, Fixed): Unit =
    callBack(v, ClassType.Object, "hashCode", "()I", Seq())
    containersOf(v).foreach(hashContents)

  private def hashContents(o: AbstractObject)(using Site, Fixed): Unit = visit(o)(contents(o).foreach(hashOf))

  // the library compares in both directions (e.g., AbstractList.equals calls equals of its elements, AbstractSet.equals
  // calls contains of the other set) and hashes the elements of hash-based collections
  private def equalValues(a: Value, b: Value)(using Site, Fixed): Unit =
    callBack(a, ClassType.Object, "equals", "(Ljava/lang/Object;)Z", Seq(b))
    callBack(b, ClassType.Object, "equals", "(Ljava/lang/Object;)Z", Seq(a))
    hashOf(a)
    hashOf(b)
    containersOf(a).foreach(o => equalContents(o, b))

  private def equalContents(o: AbstractObject, other: Value)(using Site, Fixed): Unit = visit(o):
    val others = containersOf(other)
    // each collection looks up the elements (keys) of the other one (contains, get: hashCode and equals, or compareTo
    // and the comparator of sorted collections)
    read(selfOf(o), Slot.Elements).foreach(e => others.foreach(compareKey(_, e)))
    others.flatMap(c => read(selfOf(c), Slot.Elements)).foreach(compareKey(o, _))
    val theirs = joined(others.flatMap(contents) ++ Option.when(other.asRef.unknown)(withOrigin("contents of an unknown object compared by equals", other.asRef.origins)(unknownValue)))
    for mine <- contents(o); t <- theirs do equalValues(mine, t)
  private def nothing(c: Value): Option[Value] = container(c)(_ => void)

  override def collectionAdd(c: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] = adds(c, e, topInt)
  override def queueOffer(queue: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] = adds(queue, e, topInt)
  override def dequeOfferFirst(deque: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] = adds(deque, e, topInt)
  override def dequeOfferLast(deque: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] = adds(deque, e, topInt)
  override def vectorAddElement(vector: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] = adds(vector, e, void)
  override def sequencedAddFirst(c: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] = adds(c, e, void)
  override def sequencedAddLast(c: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] = adds(c, e, void)
  override def dequePush(deque: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] = adds(deque, e, void)
  override def stackPush(stack: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] = adds(stack, e, e)
  override def listAdd(list: Value, index: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] =
    container(list)(o => add(o, e, void, indexException(o)))
  override def vectorInsertElementAt(vector: Value, e: Value, index: Value)(using site: Site, fixed: Fixed): Option[Value] =
    adds(vector, e, void, ClassType.ArrayIndexOutOfBoundsException)
  override def listSet(list: Value, index: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] = container(list): o =>
    val old = element(selfOf(o), Slot.Elements, indexException(o))
    add(o, e, old)
  override def vectorSetElementAt(vector: Value, e: Value, index: Value)(using site: Site, fixed: Fixed): Option[Value] =
    adds(vector, e, void, ClassType.ArrayIndexOutOfBoundsException)
  override def collectionAddAll(c: Value, source: Value)(using site: Site, fixed: Fixed): Option[Value] = addAll(c, source, _ => Seq())
  override def listAddAll(list: Value, index: Value, source: Value)(using site: Site, fixed: Fixed): Option[Value] =
    addAll(list, source, o => Seq(indexException(o)))

  override def listGet(list: Value, index: Value)(using site: Site, fixed: Fixed): Option[Value] = get(list, o => Seq(indexException(o)))
  override def listRemoveAt(list: Value, index: Value)(using site: Site, fixed: Fixed): Option[Value] = get(list, o => Seq(indexException(o)))
  override def vectorElementAt(vector: Value, index: Value)(using site: Site, fixed: Fixed): Option[Value] =
    get(vector, _ => Seq(ClassType.ArrayIndexOutOfBoundsException))
  override def sequencedGetFirst(c: Value)(using site: Site, fixed: Fixed): Option[Value] = get(c, _ => Seq(NoSuchElementException))
  override def sequencedGetLast(c: Value)(using site: Site, fixed: Fixed): Option[Value] = get(c, _ => Seq(NoSuchElementException))
  override def sequencedRemoveFirst(c: Value)(using site: Site, fixed: Fixed): Option[Value] = get(c, _ => Seq(NoSuchElementException))
  override def sequencedRemoveLast(c: Value)(using site: Site, fixed: Fixed): Option[Value] = get(c, _ => Seq(NoSuchElementException))
  override def queueElement(queue: Value)(using site: Site, fixed: Fixed): Option[Value] = get(queue, _ => Seq(NoSuchElementException))
  override def queueRemove(queue: Value)(using site: Site, fixed: Fixed): Option[Value] =
    restoreHeap(queue)
    get(queue, _ => Seq(NoSuchElementException))
  override def vectorFirstElement(vector: Value)(using site: Site, fixed: Fixed): Option[Value] = get(vector, _ => Seq(NoSuchElementException))
  override def vectorLastElement(vector: Value)(using site: Site, fixed: Fixed): Option[Value] = get(vector, _ => Seq(NoSuchElementException))
  override def sortedSetFirst(set: Value)(using site: Site, fixed: Fixed): Option[Value] = get(set, _ => Seq(NoSuchElementException))
  override def sortedSetLast(set: Value)(using site: Site, fixed: Fixed): Option[Value] = get(set, _ => Seq(NoSuchElementException))
  override def dequePop(deque: Value)(using site: Site, fixed: Fixed): Option[Value] = get(deque, _ => Seq(NoSuchElementException))
  override def stackPop(stack: Value)(using site: Site, fixed: Fixed): Option[Value] = get(stack, _ => Seq(EmptyStackException))
  override def stackPeek(stack: Value)(using site: Site, fixed: Fixed): Option[Value] = get(stack, _ => Seq(EmptyStackException))
  override def queuePeek(queue: Value)(using site: Site, fixed: Fixed): Option[Value] = getOrNull(queue)
  override def queuePoll(queue: Value)(using site: Site, fixed: Fixed): Option[Value] =
    restoreHeap(queue)
    getOrNull(queue)
  override def collectionPollFirst(c: Value)(using site: Site, fixed: Fixed): Option[Value] = getOrNull(c)
  override def collectionPollLast(c: Value)(using site: Site, fixed: Fixed): Option[Value] = getOrNull(c)
  override def dequePeekFirst(deque: Value)(using site: Site, fixed: Fixed): Option[Value] = getOrNull(deque)
  override def dequePeekLast(deque: Value)(using site: Site, fixed: Fixed): Option[Value] = getOrNull(deque)
  override def navigableSetCeiling(set: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] = closest(set, e)
  override def navigableSetFloor(set: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] = closest(set, e)
  override def navigableSetHigher(set: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] = closest(set, e)
  override def navigableSetLower(set: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] = closest(set, e)

  override def collectionIterator(c: Value)(using site: Site, fixed: Fixed): Option[Value] = viewOf(c, ViewKind.Elements, IteratorType)
  override def dequeDescendingIterator(deque: Value)(using site: Site, fixed: Fixed): Option[Value] = viewOf(deque, ViewKind.Elements, IteratorType)
  override def listListIterator(list: Value)(using site: Site, fixed: Fixed): Option[Value] = viewOf(list, ViewKind.Elements, ListIteratorType)
  override def listListIterator(list: Value, index: Value)(using site: Site, fixed: Fixed): Option[Value] =
    viewOf(list, ViewKind.Elements, ListIteratorType, IndexOutOfBoundsException)
  override def vectorElements(vector: Value)(using site: Site, fixed: Fixed): Option[Value] = viewOf(vector, ViewKind.Elements, EnumerationType)
  override def listSubList(list: Value, fromIndex: Value, toIndex: Value)(using site: Site, fixed: Fixed): Option[Value] =
    viewOf(list, ViewKind.Elements, ListType, IndexOutOfBoundsException, IllegalArgumentException)
  override def sortedSetHeadSet(set: Value, toElement: Value)(using site: Site, fixed: Fixed): Option[Value] = subSet(set, toElement)
  override def sortedSetTailSet(set: Value, fromElement: Value)(using site: Site, fixed: Fixed): Option[Value] = subSet(set, fromElement)
  override def sortedSetSubSet(set: Value, fromElement: Value, toElement: Value)(using site: Site, fixed: Fixed): Option[Value] =
    subSet(set, fromElement, toElement)
  override def navigableSetDescendingSet(set: Value)(using site: Site, fixed: Fixed): Option[Value] = viewOf(set, ViewKind.Elements, NavigableSetType)

  override def collectionToArray(c: Value)(using site: Site, fixed: Fixed): Option[Value] = container(c): o =>
    arrayOps.makeArray(site)(arrayAlloc(site), elementOrNull(selfOf(o), Slot.Elements), ArrayType(ClassType.Object), topInt)
  // the elements are stored in the given array if they fit, otherwise in a new array of the same type
  override def collectionToArray(c: Value, array: Value)(using site: Site, fixed: Fixed): Option[Value] = container(c): o =>
    nonNull(array): a =>
      val elements = elementOrNull(selfOf(o), Slot.Elements)
      write(a, Slot.Elements, elements)
      val copies = a.asRef.arrays.toSeq.map(arr => () => arrayOps.makeArray(site)(arrayAlloc(site), elements, arr.arrayType, topInt))
      mayThrow(alternatives((() => a) +: copies), ClassType.ArrayStoreException)

  override def collectionContains(c: Value, o: Value)(using site: Site, fixed: Fixed): Option[Value] = search(c, o)
  override def collectionRemove(c: Value, o: Value)(using site: Site, fixed: Fixed): Option[Value] = search(c, o)
  override def vectorRemoveElement(vector: Value, o: Value)(using site: Site, fixed: Fixed): Option[Value] = search(vector, o)
  override def listIndexOf(list: Value, o: Value)(using site: Site, fixed: Fixed): Option[Value] = search(list, o)
  override def listLastIndexOf(list: Value, o: Value)(using site: Site, fixed: Fixed): Option[Value] = search(list, o)
  override def collectionContainsAll(c: Value, other: Value)(using site: Site, fixed: Fixed): Option[Value] = compareAll(c, other)
  override def collectionRemoveAll(c: Value, other: Value)(using site: Site, fixed: Fixed): Option[Value] = compareAll(c, other)
  override def collectionRetainAll(c: Value, other: Value)(using site: Site, fixed: Fixed): Option[Value] = compareAll(c, other)
  override def stackSearch(stack: Value, o: Value)(using site: Site, fixed: Fixed): Option[Value] = container(stack): s =>
    compareKey(s, o)
    topInt

  override def collectionClone(c: Value)(using site: Site, fixed: Fixed): Option[Value] = cloned(c)
  override def collectionSize(c: Value)(using site: Site, fixed: Fixed): Option[Value] = unknownInt(c)
  override def collectionHashCode(c: Value)(using site: Site, fixed: Fixed): Option[Value] = container(c): o =>
    hashContents(o)
    topInt
  override def collectionToString(c: Value)(using site: Site, fixed: Fixed): Option[Value] = container(c)(stringOfContents)
  override def collectionEquals(c: Value, other: Value)(using site: Site, fixed: Fixed): Option[Value] = container(c): o =>
    equalContents(o, other)
    topInt
  override def collectionIsEmpty(c: Value)(using site: Site, fixed: Fixed): Option[Value] = unknownInt(c)
  override def vectorCapacity(vector: Value)(using site: Site, fixed: Fixed): Option[Value] = unknownInt(vector)
  override def stackEmpty(stack: Value)(using site: Site, fixed: Fixed): Option[Value] = unknownInt(stack)
  override def collectionClear(c: Value)(using site: Site, fixed: Fixed): Option[Value] = nothing(c)
  override def vectorRemoveAllElements(vector: Value)(using site: Site, fixed: Fixed): Option[Value] = nothing(vector)
  override def collectionTrimToSize(c: Value)(using site: Site, fixed: Fixed): Option[Value] = nothing(c)
  override def collectionEnsureCapacity(c: Value, minCapacity: Value)(using site: Site, fixed: Fixed): Option[Value] = nothing(c)
  override def vectorRemoveElementAt(vector: Value, index: Value)(using site: Site, fixed: Fixed): Option[Value] =
    container(vector)(_ => mayThrow(void, ClassType.ArrayIndexOutOfBoundsException))

  // -------------------------------------------------------------------------------------------------------------
  // maps

  private def isHashtable(o: AbstractObject): Boolean = isSubtype(o.cls.thisType, HashtableType)

  // the result of an operation that looks up the key in the map
  private def lookup(map: Value, key: Value)(result: AbstractObject => Value)(using Site, Fixed): Option[Value] = container(map): o =>
    compareKey(o, key)
    checkKey(o, key)(result(o))

  private def put(map: Value, key: Value, value: Value)(using Site, Fixed): Option[Value] = container(map): o =>
    writable(o):
      val self = selfOf(o)
      compareKey(o, key)
      checkKey(o, key):
        val old = elementOrNull(self, Slot.Values)
        write(self, Slot.Elements, key)
        withKey(key)(write(self, Slot.Values, value))
        // a Hashtable does not allow null values
        if isHashtable(o) then nonNull(value)(_ => old) else old

  // containsValue calls equals of the argument, Hashtable.contains (and containsValue of Hashtable) equals of the values
  private def containsValue(map: Value, value: Value)(using Site, Fixed): Option[Value] = container(map): o =>
    read(selfOf(o), Slot.Values).foreach: v =>
      if isHashtable(o) then callBack(v, ClassType.Object, "equals", "(Ljava/lang/Object;)Z", Seq(value))
      else callBack(value, ClassType.Object, "equals", "(Ljava/lang/Object;)Z", Seq(v))
    if isHashtable(o) then nonNull(value)(_ => topInt) else topInt

  private def entryOrNull(o: AbstractObject)(using Site): Value =
    val self = selfOf(o)
    if read(self, Slot.Elements).isEmpty then nullValue else alternatives(Seq(() => view(ViewKind.Entry, self, EntryType), () => nullValue))

  private def subMap(map: Value, bounds: Value*)(using Site, Fixed): Option[Value] = container(map): o =>
    bounds.foreach(compareKey(o, _))
    bounds.foreach(b => joinField(fieldAddr(o, Bounds), b))
    mayThrow(view(ViewKind.Map, selfOf(o), SortedMapType), IllegalArgumentException, ClassType.NullPointerException, ClassType.ClassCastException)

  override def mapPut(map: Value, key: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] = put(map, key, value)
  override def mapPutIfAbsent(map: Value, key: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] = put(map, key, value)
  override def mapGet(map: Value, key: Value)(using site: Site, fixed: Fixed): Option[Value] = lookup(map, key)(o => elementOrNull(selfOf(o), Slot.Values))
  override def mapRemove(map: Value, key: Value)(using site: Site, fixed: Fixed): Option[Value] = lookup(map, key)(o => elementOrNull(selfOf(o), Slot.Values))
  override def mapGetOrDefault(map: Value, key: Value, defaultValue: Value)(using site: Site, fixed: Fixed): Option[Value] =
    lookup(map, key)(o => alternatives(read(selfOf(o), Slot.Values).map(v => () => v).toSeq :+ (() => defaultValue)))
  override def mapContainsKey(map: Value, key: Value)(using site: Site, fixed: Fixed): Option[Value] = lookup(map, key)(_ => topInt)
  override def mapContainsValue(map: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] = containsValue(map, value)
  override def hashtableContains(table: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] = containsValue(table, value)
  override def mapPutAll(map: Value, source: Value)(using site: Site, fixed: Fixed): Option[Value] = container(map): o =>
    val self = selfOf(o)
    nonNull(source): m =>
      writable(o):
        read(m, Slot.Elements).foreach: k =>
          compareKey(o, k)
          write(self, Slot.Elements, k)
        read(m, Slot.Values).foreach(write(self, Slot.Values, _))
        void
  override def mapKeySet(map: Value)(using site: Site, fixed: Fixed): Option[Value] = viewOf(map, ViewKind.Elements, SetType)
  override def navigableMapNavigableKeySet(map: Value)(using site: Site, fixed: Fixed): Option[Value] = viewOf(map, ViewKind.Elements, NavigableSetType)
  override def navigableMapDescendingKeySet(map: Value)(using site: Site, fixed: Fixed): Option[Value] = viewOf(map, ViewKind.Elements, NavigableSetType)
  override def dictionaryKeys(dictionary: Value)(using site: Site, fixed: Fixed): Option[Value] = viewOf(dictionary, ViewKind.Elements, EnumerationType)
  override def mapValues(map: Value)(using site: Site, fixed: Fixed): Option[Value] = viewOf(map, ViewKind.Values, CollectionType)
  override def dictionaryElements(dictionary: Value)(using site: Site, fixed: Fixed): Option[Value] = viewOf(dictionary, ViewKind.Values, EnumerationType)
  override def mapEntrySet(map: Value)(using site: Site, fixed: Fixed): Option[Value] = viewOf(map, ViewKind.Entries, SetType)
  override def sortedMapFirstKey(map: Value)(using site: Site, fixed: Fixed): Option[Value] = get(map, _ => Seq(NoSuchElementException))
  override def sortedMapLastKey(map: Value)(using site: Site, fixed: Fixed): Option[Value] = get(map, _ => Seq(NoSuchElementException))
  override def navigableMapFloorKey(map: Value, key: Value)(using site: Site, fixed: Fixed): Option[Value] = lookup(map, key)(o => elementOrNull(selfOf(o), Slot.Elements))
  override def navigableMapCeilingKey(map: Value, key: Value)(using site: Site, fixed: Fixed): Option[Value] = lookup(map, key)(o => elementOrNull(selfOf(o), Slot.Elements))
  override def navigableMapHigherKey(map: Value, key: Value)(using site: Site, fixed: Fixed): Option[Value] = lookup(map, key)(o => elementOrNull(selfOf(o), Slot.Elements))
  override def navigableMapLowerKey(map: Value, key: Value)(using site: Site, fixed: Fixed): Option[Value] = lookup(map, key)(o => elementOrNull(selfOf(o), Slot.Elements))
  override def navigableMapFirstEntry(map: Value)(using site: Site, fixed: Fixed): Option[Value] = container(map)(entryOrNull)
  override def navigableMapLastEntry(map: Value)(using site: Site, fixed: Fixed): Option[Value] = container(map)(entryOrNull)
  override def navigableMapPollFirstEntry(map: Value)(using site: Site, fixed: Fixed): Option[Value] = container(map)(entryOrNull)
  override def navigableMapPollLastEntry(map: Value)(using site: Site, fixed: Fixed): Option[Value] = container(map)(entryOrNull)
  override def navigableMapFloorEntry(map: Value, key: Value)(using site: Site, fixed: Fixed): Option[Value] = lookup(map, key)(entryOrNull)
  override def navigableMapCeilingEntry(map: Value, key: Value)(using site: Site, fixed: Fixed): Option[Value] = lookup(map, key)(entryOrNull)
  override def navigableMapHigherEntry(map: Value, key: Value)(using site: Site, fixed: Fixed): Option[Value] = lookup(map, key)(entryOrNull)
  override def navigableMapLowerEntry(map: Value, key: Value)(using site: Site, fixed: Fixed): Option[Value] = lookup(map, key)(entryOrNull)
  override def sortedMapHeadMap(map: Value, toKey: Value)(using site: Site, fixed: Fixed): Option[Value] = subMap(map, toKey)
  override def sortedMapTailMap(map: Value, fromKey: Value)(using site: Site, fixed: Fixed): Option[Value] = subMap(map, fromKey)
  override def sortedMapSubMap(map: Value, fromKey: Value, toKey: Value)(using site: Site, fixed: Fixed): Option[Value] = subMap(map, fromKey, toKey)
  override def navigableMapDescendingMap(map: Value)(using site: Site, fixed: Fixed): Option[Value] = viewOf(map, ViewKind.Map, NavigableMapType)
  override def mapClone(map: Value)(using site: Site, fixed: Fixed): Option[Value] = cloned(map)
  override def mapSize(map: Value)(using site: Site, fixed: Fixed): Option[Value] = unknownInt(map)
  override def mapHashCode(map: Value)(using site: Site, fixed: Fixed): Option[Value] = container(map): o =>
    hashContents(o)
    topInt
  override def mapToString(map: Value)(using site: Site, fixed: Fixed): Option[Value] = container(map)(stringOfContents)
  override def mapEquals(map: Value, other: Value)(using site: Site, fixed: Fixed): Option[Value] = container(map): o =>
    equalContents(o, other)
    topInt
  // the constructor gets the constants of the enum (its static method values), and throws a NullPointerException for
  // classes that are not enums
  override def enumMapInit(map: Value, keyType: Value)(using site: Site, fixed: Fixed): Option[Value] =
    container(map)(_ => nonNull(keyType): k =>
      val r = k.asRef
      val enums = r.objects.toSeq.map(o => classObjectType(o).flatMap:
        case ct: ClassType => project.classFile(ct).filter(_.isEnumDeclaration)
          .flatMap(_.findMethod("values", MethodDescriptor(s"()[L${ct.fqn};")))
        case _ => None)
      enums.flatten.filterNot(m => project.isLibraryType(m.classFile.thisType)).foreach: m =>
        interp.ensureInitialization(m)(m.classFile.thisType)
        interp.invoke(m, Seq())
      if r.unknown || r.arrays.nonEmpty || enums.exists(_.isEmpty) then mayThrow(void, ClassType.NullPointerException) else void)
  override def entryToString(entry: Value)(using site: Site, fixed: Fixed): Option[Value] = container(entry)(stringOfContents)
  override def entryEquals(entry: Value, other: Value)(using site: Site, fixed: Fixed): Option[Value] = container(entry): o =>
    equalContents(o, other)
    topInt
  override def entryHashCode(entry: Value)(using site: Site, fixed: Fixed): Option[Value] = container(entry): o =>
    hashContents(o)
    topInt
  override def mapIsEmpty(map: Value)(using site: Site, fixed: Fixed): Option[Value] = unknownInt(map)
  override def mapClear(map: Value)(using site: Site, fixed: Fixed): Option[Value] = nothing(map)

  // -------------------------------------------------------------------------------------------------------------
  // iterators, enumerations and entries

  private def next(it: Value)(using Site): Option[Value] = get(it, _ => Seq(NoSuchElementException, ConcurrentModificationException))

  private def modify(it: Value, e: Value)(using Site): Option[Value] = container(it): o =>
    write(selfOf(o), Slot.Elements, e)
    mayThrow(void, IllegalStateException, UnsupportedOperationException, ConcurrentModificationException, ClassType.ClassCastException, IllegalArgumentException)

  override def iteratorHasNext(it: Value)(using site: Site, fixed: Fixed): Option[Value] = unknownInt(it)
  override def listIteratorHasPrevious(it: Value)(using site: Site, fixed: Fixed): Option[Value] = unknownInt(it)
  override def enumerationHasMoreElements(e: Value)(using site: Site, fixed: Fixed): Option[Value] = unknownInt(e)
  override def listIteratorNextIndex(it: Value)(using site: Site, fixed: Fixed): Option[Value] = unknownInt(it)
  override def listIteratorPreviousIndex(it: Value)(using site: Site, fixed: Fixed): Option[Value] = unknownInt(it)
  override def iteratorNext(it: Value)(using site: Site, fixed: Fixed): Option[Value] = next(it)
  override def listIteratorPrevious(it: Value)(using site: Site, fixed: Fixed): Option[Value] = next(it)
  override def enumerationNextElement(e: Value)(using site: Site, fixed: Fixed): Option[Value] = next(e)
  override def iteratorRemove(it: Value)(using site: Site, fixed: Fixed): Option[Value] =
    container(it)(_ => mayThrow(void, IllegalStateException, UnsupportedOperationException, ConcurrentModificationException))
  override def listIteratorSet(it: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] = modify(it, e)
  override def listIteratorAdd(it: Value, e: Value)(using site: Site, fixed: Fixed): Option[Value] = modify(it, e)

  override def entryGetKey(entry: Value)(using site: Site, fixed: Fixed): Option[Value] = container(entry)(o => element(selfOf(o), Slot.Elements))
  override def entryGetValue(entry: Value)(using site: Site, fixed: Fixed): Option[Value] = container(entry)(o => element(selfOf(o), Slot.Values))
  // the entries that the program creates (AbstractMap.SimpleEntry and SimpleImmutableEntry): containers with one key
  // and one value; the copy constructor calls getKey and getValue of the other entry
  override def simpleEntryInit(entry: Value, key: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] = container(entry): o =>
    write(selfOf(o), Slot.Elements, key)
    write(selfOf(o), Slot.Values, value)
    void
  override def simpleEntryInitFrom(entry: Value, other: Value)(using site: Site, fixed: Fixed): Option[Value] = container(entry): o =>
    nonNull(other): e =>
      write(selfOf(o), Slot.Elements, callResult(e, EntryType, "getKey", "()Ljava/lang/Object;", Seq(), InvokeType.Interface))
      write(selfOf(o), Slot.Values, callResult(e, EntryType, "getValue", "()Ljava/lang/Object;", Seq(), InvokeType.Interface))
      void
  override def entrySetValue(entry: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] = container(entry): o =>
    val self = selfOf(o)
    val old = element(self, Slot.Values)
    write(self, Slot.Values, value)
    mayThrow(old, UnsupportedOperationException)

  // -------------------------------------------------------------------------------------------------------------
  // java.util.Objects, Arrays and Collections

  // Objects.requireNonNull: the argument, or NullPointerException (javac emits it for null checks, e.g., of the
  // selectors of switches and of the receivers of method references); with a supplier of the message, the supplier
  // is called if the argument is null
  override def objectsRequireNonNull(obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(nonNull(obj)(v => v))
  override def objectsRequireNonNull(obj: Value, message: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(nonNull(obj)(v => v))
  override def objectsRequireNonNullSupplier(obj: Value, supplier: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val r = obj.asRef
    Some(alternatives(
      Option.when(!r.isDefinitelyNull)(() => Value.ReferenceValue(r.copy(maybeNull = false))).toSeq ++
        Option.when(r.mayBeNull)(() => {
          // the message of the exception: the result of the supplier (null if the supplier is null)
          if !supplier.asRef.isDefinitelyNull then
            callBack(Value.ReferenceValue(supplier.asRef.copy(maybeNull = false)), ClassType("java/util/function/Supplier"), "get", "()Ljava/lang/Object;", Seq(), InvokeType.Interface)
          throwClass(ClassType.NullPointerException)
        })))
  override def objectsRequireNonNullElse(obj: Value, defaultObj: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val r = obj.asRef
    Some(alternatives(
      Option.when(!r.isDefinitelyNull)(() => Value.ReferenceValue(r.copy(maybeNull = false))).toSeq ++
        Option.when(r.mayBeNull)(() => nonNull(defaultObj)(v => v))))

  private def wrapper(c: Value, kind: ViewKind, cls: ClassType)(using Site): Option[Value] = Some(nonNull(c)(view(kind, _, cls)))

  override def arraysAsList(array: Value)(using site: Site, fixed: Fixed): Option[Value] = wrapper(array, ViewKind.Elements, ListType)
  override def collectionsUnmodifiableCollection(c: Value)(using site: Site, fixed: Fixed): Option[Value] = wrapper(c, ViewKind.Elements, CollectionType)
  override def collectionsSynchronizedCollection(c: Value)(using site: Site, fixed: Fixed): Option[Value] = wrapper(c, ViewKind.Elements, CollectionType)
  override def collectionsUnmodifiableList(list: Value)(using site: Site, fixed: Fixed): Option[Value] = wrapper(list, ViewKind.Elements, ListType)
  override def collectionsSynchronizedList(list: Value)(using site: Site, fixed: Fixed): Option[Value] = wrapper(list, ViewKind.Elements, ListType)
  override def collectionsUnmodifiableSet(set: Value)(using site: Site, fixed: Fixed): Option[Value] = wrapper(set, ViewKind.Elements, SetType)
  override def collectionsSynchronizedSet(set: Value)(using site: Site, fixed: Fixed): Option[Value] = wrapper(set, ViewKind.Elements, SetType)
  override def collectionsUnmodifiableSortedSet(set: Value)(using site: Site, fixed: Fixed): Option[Value] = wrapper(set, ViewKind.Elements, SortedSetType)
  override def collectionsUnmodifiableMap(map: Value)(using site: Site, fixed: Fixed): Option[Value] = wrapper(map, ViewKind.Map, MapType)
  override def collectionsSynchronizedMap(map: Value)(using site: Site, fixed: Fixed): Option[Value] = wrapper(map, ViewKind.Map, MapType)
  override def collectionsUnmodifiableSortedMap(map: Value)(using site: Site, fixed: Fixed): Option[Value] = wrapper(map, ViewKind.Map, SortedMapType)

  override def collectionsSingletonList(e: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val c = owned(ListType)
    write(c, Slot.Elements, e)
    Some(c)
  override def collectionsSingleton(e: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val c = owned(SetType)
    write(c, Slot.Elements, e)
    Some(c)
  override def collectionsSingletonMap(key: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val m = owned(MapType)
    write(m, Slot.Elements, key)
    write(m, Slot.Values, value)
    Some(m)
  override def collectionsEmptyList()(using site: Site, fixed: Fixed): Option[Value] = Some(owned(ListType))
  override def collectionsEmptySet()(using site: Site, fixed: Fixed): Option[Value] = Some(owned(SetType))
  override def collectionsEmptyMap()(using site: Site, fixed: Fixed): Option[Value] = Some(owned(MapType))

  // calls add for every element, which is analyzed with the model of add if the collection is known
  override def collectionsAddAll(c: Value, elements: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(c)(c => nonNull(elements): a =>
      read(a, Slot.Elements).foreach(e => c.asRef.objects.filter(isContainer).foreach: o =>
        if isSorted(o) || isHashed(o) then compareKey(o, e)
        write(selfOf(o), Slot.Elements, e))
      if c.asRef.unknown || c.asRef.objects.exists(o => !isContainer(o)) then makeUnknown(a, "Collections.addAll to an unknown collection")
      mayThrow(topInt, UnsupportedOperationException, ClassType.ClassCastException, IllegalArgumentException)))

  override def collectionsSort(list: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(list): l =>
      read(l, Slot.Elements).foreach(e => callBack(e, ComparableType, "compareTo", "(Ljava/lang/Object;)I", Seq(e), InvokeType.Interface))
      mayThrow(void, ClassType.ClassCastException, UnsupportedOperationException, IllegalArgumentException))
  override def collectionsSort(list: Value, comparator: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(list): l =>
      read(l, Slot.Elements).foreach(e => compare(Some(comparator), e, e))
      mayThrow(void, ClassType.ClassCastException, UnsupportedOperationException, IllegalArgumentException))
  override def collectionsReverse(list: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(list)(_ => mayThrow(void, UnsupportedOperationException)))
  override def collectionsShuffle(list: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(list)(_ => mayThrow(void, UnsupportedOperationException)))
  private def extremum(c: Value)(using Site, Fixed): Option[Value] =
    Some(nonNull(c): c =>
      // the elements are not compared if the collection has a single element
      read(c, Slot.Elements).foreach(e => maybe(callBack(e, ComparableType, "compareTo", "(Ljava/lang/Object;)I", Seq(e), InvokeType.Interface)))
      element(c, Slot.Elements, NoSuchElementException, ClassType.ClassCastException))
  override def collectionsMax(c: Value)(using site: Site, fixed: Fixed): Option[Value] = extremum(c)
  override def collectionsMin(c: Value)(using site: Site, fixed: Fixed): Option[Value] = extremum(c)
  private def extremum(c: Value, comparator: Value)(using Site, Fixed): Option[Value] =
    Some(nonNull(c): c =>
      read(c, Slot.Elements).foreach(e => maybe(compare(Some(comparator), e, e)))
      element(c, Slot.Elements, NoSuchElementException, ClassType.ClassCastException))
  override def collectionsMax(c: Value, comparator: Value)(using site: Site, fixed: Fixed): Option[Value] = extremum(c, comparator)
  override def collectionsMin(c: Value, comparator: Value)(using site: Site, fixed: Fixed): Option[Value] = extremum(c, comparator)
  // -------------------------------------------------------------------------------------------------------------
  // java.util.stream and java.util.Optional (see JDKModels.collectionStream): a stream of a collection is a view of its
  // elements (ViewKind.Elements), the other streams and the optionals are collections with their own elements
  // (ViewKind.Owned). The intermediate operations that keep the elements (filter, distinct, sorted, limit, ...) return
  // the stream itself, the others a new stream with the results of the function. The functions are called on the
  // elements or not at all (the stream may be empty, or a short-circuiting operation may stop before an element).

  private val StreamType = ClassType("java/util/stream/Stream")
  private val OptionalType = ClassType("java/util/Optional")
  private val CollectorType = ClassType("java/util/stream/Collector")
  private val SupplierType = ClassType("java/util/function/Supplier")
  private val BinaryOperatorType = ClassType("java/util/function/BinaryOperator")
  // the factory method of Collectors and its arguments, in synthetic fields of the collector
  private val CollectorKind = FieldIdent(CollectorType, "$kind", ClassType.String)
  private def collectorArg(i: Int) = FieldIdent(CollectorType, "$arg" + i, ClassType.Object)

  // a stream (or optional) with the elements, allocated at the call site
  private def ownedWith(cls: ClassType, elements: Iterable[Value])(using Site): Value =
    val c = owned(cls)
    elements.foreach(write(c, Slot.Elements, _))
    c
  private def elementsOf(v: Value)(using Site): Option[Value] = read(v, Slot.Elements)
  // the results of the function on each element (or of none)
  private def mapped(elements: Option[Value], f: Value, iface: ClassType, name: String, descriptor: String)(using Site, Fixed): Option[Value] =
    joined(elements.toSeq.map(e => apply(f, iface, name, descriptor, Seq(e))))

  override def collectionStream(c: Value)(using site: Site, fixed: Fixed): Option[Value] = viewOf(c, ViewKind.Elements, StreamType)
  override def streamOf(elements: Value, array: Boolean)(using site: Site, fixed: Fixed): Option[Value] =
    Some(ownedWith(StreamType, if array then read(elements, Slot.Elements).toSeq else Seq(elements)))
  override def streamEmpty()(using site: Site, fixed: Fixed): Option[Value] = Some(owned(StreamType))
  override def streamConcat(a: Value, b: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(ownedWith(StreamType, elementsOf(a).toSeq ++ elementsOf(b)))
  override def primitiveStream(cls: String)(using site: Site, fixed: Fixed): Option[Value] = Some(owned(ClassType(cls)))
  override def streamFilter(s: Value, predicate: Value)(using site: Site, fixed: Fixed): Option[Value] = container(s): o =>
    nonNull(predicate): p =>
      elementsOf(selfOf(o)).foreach(e => maybe(apply(p, PredicateType, "test", "(Ljava/lang/Object;)Z", Seq(e))))
      selfOf(o)
  override def streamMap(s: Value, function: Value)(using site: Site, fixed: Fixed): Option[Value] = container(s): o =>
    nonNull(function)(f => ownedWith(StreamType, mapped(elementsOf(selfOf(o)), f, FunctionType, "apply", "(Ljava/lang/Object;)Ljava/lang/Object;")))
  override def streamFlatMap(s: Value, function: Value)(using site: Site, fixed: Fixed): Option[Value] = container(s): o =>
    nonNull(function): f =>
      val streams = mapped(elementsOf(selfOf(o)), f, FunctionType, "apply", "(Ljava/lang/Object;)Ljava/lang/Object;")
      ownedWith(StreamType, streams.flatMap(elementsOf))
  override def streamMapToPrimitive(s: Value, function: Value, iface: String, name: String, descriptor: String, streamClass: String)(using site: Site, fixed: Fixed): Option[Value] =
    container(s): o =>
      nonNull(function): f =>
        elementsOf(selfOf(o)).foreach(e => maybe(apply(f, ClassType(iface), name, descriptor, Seq(e))))
        owned(ClassType(streamClass))
  override def streamSame(s: Value)(using site: Site, fixed: Fixed): Option[Value] = container(s)(selfOf)
  override def streamSorted(s: Value, comparator: Option[Value])(using site: Site, fixed: Fixed): Option[Value] = container(s): o =>
    elementsOf(selfOf(o)).foreach(e => maybe(compare(comparator, e, e)))
    mayThrow(selfOf(o), ClassType.ClassCastException)
  override def streamPeek(s: Value, consumer: Value)(using site: Site, fixed: Fixed): Option[Value] = container(s): o =>
    nonNull(consumer): c =>
      elementsOf(selfOf(o)).foreach(e => maybe(apply(c, ConsumerType, "accept", "(Ljava/lang/Object;)V", Seq(e))))
      selfOf(o)
  override def streamForEach(s: Value, consumer: Value)(using site: Site, fixed: Fixed): Option[Value] =
    eachElement(s, consumer, ConsumerType, "accept", "(Ljava/lang/Object;)V")
  override def streamCollect(s: Value, collector: Value)(using site: Site, fixed: Fixed): Option[Value] = container(s): o =>
    nonNull(collector)(c => collectInto(elementsOf(selfOf(o)), c))
  override def streamToList(s: Value)(using site: Site, fixed: Fixed): Option[Value] = container(s): o =>
    ownedWith(ListType, elementsOf(selfOf(o)))
  override def streamToArray(s: Value, generator: Option[Value])(using site: Site, fixed: Fixed): Option[Value] = container(s): o =>
    val elements = elementOrNull(selfOf(o), Slot.Elements)
    generator match
      case None => arrayOps.makeArray(site)(arrayAlloc(site), elements, ArrayType(ClassType.Object), topInt)
      case Some(g) => nonNull(g): gen =>
        val arr = apply(gen, IntFunctionType, "apply", "(I)Ljava/lang/Object;", Seq(topInt))
        write(arr, Slot.Elements, elements)
        mayThrow(arr, ClassType.ArrayStoreException)
  override def streamFind(s: Value)(using site: Site, fixed: Fixed): Option[Value] = container(s): o =>
    ownedWith(OptionalType, elementsOf(selfOf(o)))
  override def streamMinMax(s: Value, comparator: Value)(using site: Site, fixed: Fixed): Option[Value] = container(s): o =>
    val elements = elementsOf(selfOf(o))
    elements.foreach(e => maybe(compare(Some(comparator), e, e)))
    ownedWith(OptionalType, elements)
  override def streamReduce(s: Value, identity: Option[Value], op: Value)(using site: Site, fixed: Fixed): Option[Value] = container(s): o =>
    nonNull(op): f =>
      val elements = elementsOf(selfOf(o))
      val start = joined(elements.toSeq ++ identity)
      // the operator is applied to the elements and its results (once for each: its results are joined with them)
      val results = start.toSeq.map(a => apply(f, BinaryOperatorType, "apply", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", Seq(a, a)))
      val all = joined(start.toSeq ++ results)
      identity match
        case Some(_) => all.getOrElse(nullValue)
        case None => ownedWith(OptionalType, all)
  override def streamMatch(s: Value, predicate: Value)(using site: Site, fixed: Fixed): Option[Value] = container(s): o =>
    nonNull(predicate): p =>
      elementsOf(selfOf(o)).foreach(e => maybe(apply(p, PredicateType, "test", "(Ljava/lang/Object;)Z", Seq(e))))
      topInt
  override def streamCount(s: Value)(using site: Site, fixed: Fixed): Option[Value] = container(s)(_ => topOf(LongType))
  override def streamIterator(s: Value)(using site: Site, fixed: Fixed): Option[Value] = viewOf(s, ViewKind.Elements, IteratorType)
  override def streamClose(s: Value)(using site: Site, fixed: Fixed): Option[Value] = container(s)(_ => void)

  private def primitiveOf(p: String): BaseType = p match
    case "I" => IntegerType
    case "J" => LongType
    case _ => DoubleType
  override def primitiveStreamBoxed(s: Value, primitive: String)(using site: Site, fixed: Fixed): Option[Value] = container(s): _ =>
    val bt = primitiveOf(primitive)
    ownedWith(StreamType, Seq(interp.libraryResultOf(ReflectionLookup.wrapperTypes(bt), nonNull = true)))
  override def primitiveStreamMapToObj(s: Value, function: Value, iface: String, descriptor: String, primitive: String)(using site: Site, fixed: Fixed): Option[Value] =
    container(s): _ =>
      nonNull(function): f =>
        val r = apply(f, ClassType(iface), "apply", descriptor, Seq(topOf(primitiveOf(primitive))))
        ownedWith(StreamType, Seq(r))
  override def primitiveStreamCall(s: Value, function: Value, iface: String, name: String, descriptor: String, primitive: String, same: Boolean)(using site: Site, fixed: Fixed): Option[Value] =
    container(s): o =>
      nonNull(function): f =>
        maybe(apply(f, ClassType(iface), name, descriptor, Seq(topOf(primitiveOf(primitive)))))
        if same then selfOf(o) else if descriptor.endsWith("Z") then topInt else void

  // a collector records the factory method of Collectors and its arguments
  override def collectorOf(kind: String, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val c = owned(CollectorType)
    c.asRef.objects.foreach: o =>
      store.write(fieldAddr(o, CollectorKind), interp.makeStringObj(kind))
      args.zipWithIndex.foreach((a, i) => joinField(fieldAddr(o, collectorArg(i)), a))
    Some(c)

  // the result of collecting the elements with the collector (unknown for collectors that the models did not create)
  private def collectInto(elements: Option[Value], collector: Value)(using site: Site, fixed: Fixed): Value =
    val r = collector.asRef
    val collectors = r.objects.filter(o => o.cls.thisType == CollectorType || viewKind(o).contains(ViewKind.Owned) &&
      store.read(fieldAddr(o, CollectorKind)).toOption.isDefined)
    val known = collectors.toSeq.flatMap(o => readStatic(fieldAddr(o, CollectorKind)).flatMap(knownStrings).getOrElse(Seq()).map(k => (o, k)))
    def arg(o: AbstractObject, i: Int): Value = readStatic(fieldAddr(o, collectorArg(i))).getOrElse(unknownValue)
    def fn(f: Value, e: Value): Value = apply(f, FunctionType, "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", Seq(e))
    val results = known.map: (o, kind) =>
      () => kind match
        case "toList" => ownedWith(ListType, elements)
        case "toSet" =>
          val set = owned(SetType)
          elements.foreach(e => set.asRef.objects.foreach(so => { hashOf(e); write(selfOf(so), Slot.Elements, e) }))
          set
        case "toCollection" =>
          val target = apply(arg(o, 0), SupplierType, "get", "()Ljava/lang/Object;", Seq())
          elements.foreach(e => maybe(callResult(target, CollectionType, "add", "(Ljava/lang/Object;)Z", Seq(e), InvokeType.Interface)))
          target
        case "joining" =>
          elements.foreach(e => maybe(valueOf(e)))
          strings(Seq(StringPattern.Top))
        case "toMap" =>
          val m = owned(MapType)
          elements.foreach: e =>
            val k = fn(arg(o, 0), e)
            val v = fn(arg(o, 1), e)
            hashOf(k)
            write(m, Slot.Elements, k)
            write(m, Slot.Values, v)
            readStatic(fieldAddr(o, collectorArg(2))).foreach(merge => maybe(apply(merge, BinaryOperatorType, "apply",
              "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", Seq(v, v))))
          readStatic(fieldAddr(o, collectorArg(3))).foreach(sup => maybe(apply(sup, SupplierType, "get", "()Ljava/lang/Object;", Seq())))
          mayThrow(m, IllegalStateException)
        case "groupingBy" | "groupingByFactory" =>
          val m = owned(MapType)
          val downstream = readStatic(fieldAddr(o, collectorArg(if kind == "groupingBy" then 1 else 2)))
          if kind == "groupingByFactory" then maybe(apply(arg(o, 1), SupplierType, "get", "()Ljava/lang/Object;", Seq()))
          elements.foreach: e =>
            val k = fn(arg(o, 0), e)
            hashOf(k)
            write(m, Slot.Elements, k)
          write(m, Slot.Values, downstream.map(d => collectInto(elements, d)).getOrElse(ownedWith(ListType, elements)))
          m
        case "partitioningBy" =>
          val m = owned(MapType)
          elements.foreach(e => maybe(apply(arg(o, 0), PredicateType, "test", "(Ljava/lang/Object;)Z", Seq(e))))
          write(m, Slot.Elements, interp.libraryResultOf(ClassType.Boolean, nonNull = true))
          write(m, Slot.Values, readStatic(fieldAddr(o, collectorArg(1))).map(d => collectInto(elements, d)).getOrElse(ownedWith(ListType, elements)))
          m
        case "mapping" =>
          collectInto(joined(elements.toSeq.map(e => fn(arg(o, 0), e))), arg(o, 1))
        case "counting" => interp.libraryResultOf(ClassType.Long, nonNull = true)
        case _ => unknownValue
    val unknown = Option.when(r.unknown || r.objects.size > collectors.size || collectors.size > known.map(_._1).distinct.size)(() => unknownValue)
    if results.isEmpty && unknown.isEmpty then unknownValue else alternatives(results ++ unknown)

  // optionals
  override def optionalOf(e: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(ownedWith(OptionalType, Seq(e)))
  override def optionalEmpty()(using site: Site, fixed: Fixed): Option[Value] = Some(owned(OptionalType))
  override def optionalGet(o: Value)(using site: Site, fixed: Fixed): Option[Value] = container(o)(c => element(selfOf(c), Slot.Elements, NoSuchElementException))
  override def optionalOrElseThrow(o: Value, supplier: Value)(using site: Site, fixed: Fixed): Option[Value] = container(o): c =>
    alternatives(read(selfOf(c), Slot.Elements).map(e => () => e).toSeq :+
      (() => interp.throwValue(apply(supplier, SupplierType, "get", "()Ljava/lang/Object;", Seq()))))
  override def optionalOrElse(o: Value, other: Value)(using site: Site, fixed: Fixed): Option[Value] = container(o): c =>
    alternatives(read(selfOf(c), Slot.Elements).map(e => () => e).toSeq :+ (() => other))
  override def optionalOrElseGet(o: Value, supplier: Value)(using site: Site, fixed: Fixed): Option[Value] = container(o): c =>
    alternatives(read(selfOf(c), Slot.Elements).map(e => () => e).toSeq :+ (() => apply(supplier, SupplierType, "get", "()Ljava/lang/Object;", Seq())))
  override def optionalIsPresent(o: Value)(using site: Site, fixed: Fixed): Option[Value] = container(o)(_ => topInt)
  override def optionalIfPresent(o: Value, consumer: Value, orElse: Option[Value])(using site: Site, fixed: Fixed): Option[Value] = container(o): c =>
    read(selfOf(c), Slot.Elements).foreach(e => maybe(apply(consumer, ConsumerType, "accept", "(Ljava/lang/Object;)V", Seq(e))))
    orElse.foreach(r => maybe(apply(r, RunnableType, "run", "()V", Seq())))
    void
  override def optionalMap(o: Value, function: Value)(using site: Site, fixed: Fixed): Option[Value] = container(o): c =>
    ownedWith(OptionalType, mapped(read(selfOf(c), Slot.Elements), function, FunctionType, "apply", "(Ljava/lang/Object;)Ljava/lang/Object;"))
  override def optionalFlatMap(o: Value, function: Value)(using site: Site, fixed: Fixed): Option[Value] = container(o): c =>
    alternatives(mapped(read(selfOf(c), Slot.Elements), function, FunctionType, "apply", "(Ljava/lang/Object;)Ljava/lang/Object;")
      .map(v => () => v).toSeq :+ (() => owned(OptionalType)))
  override def optionalFilter(o: Value, predicate: Value)(using site: Site, fixed: Fixed): Option[Value] = container(o): c =>
    read(selfOf(c), Slot.Elements).foreach(e => maybe(apply(predicate, PredicateType, "test", "(Ljava/lang/Object;)Z", Seq(e))))
    selfOf(c)
  override def optionalOr(o: Value, supplier: Value)(using site: Site, fixed: Fixed): Option[Value] = container(o): c =>
    alternatives(Seq(() => selfOf(c), () => apply(supplier, SupplierType, "get", "()Ljava/lang/Object;", Seq())))
  // a view of the elements of the containers of the models, collections, maps or iterators of the program (whose
  // elements are read with their methods, see programContents) that the value may be: the backing reference may have
  // several objects, or be unknown (then the contents are unknown, see sources)
  private def elementsView(c: Value, cls: ClassType)(using Site): Option[Value] = c match
    case Value.ReferenceValue(r) if r.arrays.isEmpty && (r.objects.nonEmpty || r.unknown) =>
      val v = view(ViewKind.Elements, Value.ReferenceValue(r.copy(maybeNull = false)), cls)
      Some(if r.maybeNull then alternatives(Seq(() => v, () => npe)) else v)
    case _ => None

  private val SpliteratorType = ClassType("java/util/Spliterator")
  override def spliteratorOf(source: Value)(using site: Site, fixed: Fixed): Option[Value] = elementsView(source, SpliteratorType)
  override def streamOfSpliterator(spliterator: Value)(using site: Site, fixed: Fixed): Option[Value] = elementsView(spliterator, StreamType)
  override def spliteratorForEach(spliterator: Value, action: Value)(using site: Site, fixed: Fixed): Option[Value] =
    eachElement(spliterator, action, ConsumerType, "accept", "(Ljava/lang/Object;)V")
  override def spliteratorTryAdvance(spliterator: Value, action: Value)(using site: Site, fixed: Fixed): Option[Value] =
    eachElement(spliterator, action, ConsumerType, "accept", "(Ljava/lang/Object;)V").map(_ => topInt)

  override def optionalStream(o: Value)(using site: Site, fixed: Fixed): Option[Value] = container(o): c =>
    ownedWith(StreamType, read(selfOf(c), Slot.Elements))

  override def sortedComparator(c: Value)(using site: Site, fixed: Fixed): Option[Value] = container(c): o =>
    elementOrNull(selfOf(o), Slot.Comparator)

  override def collectionsNCopies(e: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val c = owned(ListType)
    write(c, Slot.Elements, e)
    Some(mayThrow(c, IllegalArgumentException))

  // -------------------------------------------------------------------------------------------------------------
  // the methods of collections and maps that call functions of the program (lambdas, method references or objects of
  // the program that implement the functional interfaces): the function is called on the summarized elements, keys
  // and values (or not at all, since the collection may be empty), and its results are added to the contents. The
  // exceptions of the function propagate; the library throws ConcurrentModificationException if the function modifies
  // the collection.

  private val ConsumerType = ClassType("java/util/function/Consumer")
  private val BiConsumerType = ClassType("java/util/function/BiConsumer")
  private val FunctionType = ClassType("java/util/function/Function")
  private val BiFunctionType = ClassType("java/util/function/BiFunction")
  private val PredicateType = ClassType("java/util/function/Predicate")
  private val UnaryOperatorType = ClassType("java/util/function/UnaryOperator")
  private val IntFunctionType = ClassType("java/util/function/IntFunction")
  private val ObjObj = "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"

  // the result of the function of the program (an interface method)
  private def apply(f: Value, iface: ClassType, name: String, descriptor: String, args: Seq[Value])(using Site, Fixed): Value =
    callResult(f, iface, name, descriptor, args, InvokeType.Interface)

  // the function is called on each element of the container (Iterable.forEach, Iterator.forEachRemaining)
  private def eachElement(c: Value, f: Value, iface: ClassType, name: String, descriptor: String)(using Site, Fixed): Option[Value] =
    container(c): o =>
      nonNull(f): fn =>
        read(selfOf(o), Slot.Elements).foreach(e => maybe(apply(fn, iface, name, descriptor, Seq(e))))
        mayThrow(void, ConcurrentModificationException)

  override def iteratorForEachRemaining(it: Value, action: Value)(using site: Site, fixed: Fixed): Option[Value] =
    eachElement(it, action, ConsumerType, "accept", "(Ljava/lang/Object;)V")

  override def collectionRemoveIf(c: Value, filter: Value)(using site: Site, fixed: Fixed): Option[Value] = container(c): o =>
    nonNull(filter): p =>
      read(selfOf(o), Slot.Elements).foreach(e => maybe(apply(p, PredicateType, "test", "(Ljava/lang/Object;)Z", Seq(e))))
      writable(o)(mayThrow(topInt, ConcurrentModificationException))

  override def listReplaceAll(list: Value, operator: Value)(using site: Site, fixed: Fixed): Option[Value] = container(list): o =>
    nonNull(operator): op =>
      val self = selfOf(o)
      read(self, Slot.Elements).foreach: e =>
        maybe(write(self, Slot.Elements, apply(op, UnaryOperatorType, "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", Seq(e))))
      writable(o)(mayThrow(void, ConcurrentModificationException))

  // List.sort compares the elements with the comparator, or with compareTo if the comparator is null
  override def listSort(list: Value, comparator: Value)(using site: Site, fixed: Fixed): Option[Value] = container(list): o =>
    read(selfOf(o), Slot.Elements).foreach(e => compare(Some(comparator), e, e))
    writable(o)(mayThrow(void, ClassType.ClassCastException, IllegalArgumentException, ConcurrentModificationException))

  // toArray(IntFunction) calls the generator with 0 and stores the elements in the array that it returns if they fit,
  // otherwise in a new array of the same type (as toArray(Object[]))
  override def collectionToArrayGenerator(c: Value, generator: Value)(using site: Site, fixed: Fixed): Option[Value] =
    onContainer(c)(_ => Some(nonNull(generator): g =>
      val array = apply(g, IntFunctionType, "apply", "(I)Ljava/lang/Object;", Seq(topInt))
      collectionToArray(c, array).get))

  // the action is called on the keys and the values
  override def mapForEach(map: Value, action: Value)(using site: Site, fixed: Fixed): Option[Value] = container(map): o =>
    nonNull(action): f =>
      val self = selfOf(o)
      (read(self, Slot.Elements), read(self, Slot.Values)) match
        case (Some(k), Some(v)) => maybe(apply(f, BiConsumerType, "accept", "(Ljava/lang/Object;Ljava/lang/Object;)V", Seq(k, v)))
        case _ => ()
      mayThrow(void, ConcurrentModificationException)

  // the values are replaced by the results of the function on the keys and the values
  override def mapReplaceAll(map: Value, function: Value)(using site: Site, fixed: Fixed): Option[Value] = container(map): o =>
    nonNull(function): f =>
      val self = selfOf(o)
      (read(self, Slot.Elements), read(self, Slot.Values)) match
        case (Some(k), Some(v)) => maybe(write(self, Slot.Values, apply(f, BiFunctionType, "apply", ObjObj, Seq(k, v))))
        case _ => ()
      writable(o)(mayThrow(void, ConcurrentModificationException))

  // the operations on the entry of a key: the key is compared with the keys of the map, and the map may refuse it
  private def onKey(map: Value, key: Value)(f: (AbstractObject, Value) => Value)(using Site, Fixed): Option[Value] = container(map): o =>
    compareKey(o, key)
    writable(o)(checkKey(o, key)(f(o, selfOf(o))))

  // stores the key and the value (if it is not null: a null result of a remapping function removes the entry)
  private def storeEntry(self: Value, key: Value, value: Value): Unit =
    val r = value.asRef
    if !r.isDefinitelyNull then
      write(self, Slot.Elements, key)
      write(self, Slot.Values, Value.ReferenceValue(r.copy(maybeNull = false)))

  // the exceptions of the library if the function modifies the map: ConcurrentModificationException, and
  // IllegalStateException("Recursive update") of a ConcurrentHashMap (found by ModelCorrectnessTest)
  private def modifiedByFunction(o: AbstractObject): Seq[ClassType] =
    if isSubtype(o.cls.thisType, ConcurrentHashMapType) then Seq(ConcurrentModificationException, IllegalStateException)
    else Seq(ConcurrentModificationException)

  // the result of the function on the key, which becomes the value of the key if it is not null; or the present value
  override def mapComputeIfAbsent(map: Value, key: Value, mappingFunction: Value)(using site: Site, fixed: Fixed): Option[Value] =
    onKey(map, key): (o, self) =>
      nonNull(mappingFunction): f =>
        val computed = () =>
          val v = apply(f, FunctionType, "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", Seq(key))
          storeEntry(self, key, v)
          mayThrow(v, modifiedByFunction(o)*)
        alternatives(read(self, Slot.Values).map(v => () => v).toSeq :+ computed)

  // null if the key is absent, otherwise the result of the function on the key and its value (its new value)
  override def mapComputeIfPresent(map: Value, key: Value, remappingFunction: Value)(using site: Site, fixed: Fixed): Option[Value] =
    onKey(map, key): (o, self) =>
      nonNull(remappingFunction): f =>
        val remapped = read(self, Slot.Values).map: old =>
          () =>
            val v = apply(f, BiFunctionType, "apply", ObjObj, Seq(key, old))
            storeEntry(self, key, v)
            mayThrow(v, modifiedByFunction(o)*)
        alternatives(remapped.toSeq :+ (() => nullValue))

  // the result of the function on the key and its value (null if absent), which becomes the new value
  override def mapCompute(map: Value, key: Value, remappingFunction: Value)(using site: Site, fixed: Fixed): Option[Value] =
    onKey(map, key): (o, self) =>
      nonNull(remappingFunction): f =>
        val v = apply(f, BiFunctionType, "apply", ObjObj, Seq(key, elementOrNull(self, Slot.Values)))
        storeEntry(self, key, v)
        mayThrow(v, modifiedByFunction(o)*)

  // the value if the key is absent, otherwise the result of the function on the present and the given value
  override def mapMerge(map: Value, key: Value, value: Value, remappingFunction: Value)(using site: Site, fixed: Fixed): Option[Value] =
    onKey(map, key): (o, self) =>
      nonNull(value)(v => nonNull(remappingFunction): f =>
        val merged = read(self, Slot.Values).map: old =>
          () =>
            val m = apply(f, BiFunctionType, "apply", ObjObj, Seq(old, v))
            storeEntry(self, key, m)
            mayThrow(m, modifiedByFunction(o)*)
        storeEntry(self, key, v)
        alternatives((() => v) +: merged.toSeq))

  // replace(key, value): the old value (null if absent), the value replaces it
  override def mapReplace(map: Value, key: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    onKey(map, key): (o, self) =>
      val old = elementOrNull(self, Slot.Values)
      if read(self, Slot.Elements).isDefined then write(self, Slot.Values, value)
      if isHashtable(o) then nonNull(value)(_ => old) else old

  // compares the present values with the value (the library calls equals on either)
  private def compareValue(self: Value, value: Value)(using Site, Fixed): Unit =
    read(self, Slot.Values).foreach: v =>
      callBack(value, ClassType.Object, "equals", "(Ljava/lang/Object;)Z", Seq(v))
      callBack(v, ClassType.Object, "equals", "(Ljava/lang/Object;)Z", Seq(value))

  // replace(key, oldValue, newValue): compares the present value with oldValue
  override def mapReplace(map: Value, key: Value, oldValue: Value, newValue: Value)(using site: Site, fixed: Fixed): Option[Value] =
    onKey(map, key): (o, self) =>
      compareValue(self, oldValue)
      if read(self, Slot.Elements).isDefined then write(self, Slot.Values, newValue)
      if isHashtable(o) then nonNull(newValue)(_ => topInt) else topInt

  // remove(key, value): compares the present value with the value
  override def mapRemove(map: Value, key: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    onKey(map, key): (o, self) =>
      compareValue(self, value)
      topInt

  // -------------------------------------------------------------------------------------------------------------
  // the factories of the immutable collections and maps (List.of, Set.of, Map.of, ...): collections with their own
  // contents (Site.LibraryView(Owned)), which reject null elements, and sets and maps duplicate elements or keys. The
  // elements of sets and the keys of maps are hashed (hashCode and equals).

  // the elements of an array (of the varargs overloads)
  private def arrayElements(array: Value)(using Site): Option[Value] = read(array, Slot.Elements)

  private def immutable(cls: ClassType, elements: Seq[Value], hashed: Boolean, values: Seq[Value] = Seq())(using Site, Fixed): Value =
    val c = owned(cls)
    val self = c.asRef.objects.head
    elements.foreach: e =>
      if hashed then compareKey(self, e)
      write(c, Slot.Elements, e)
    values.foreach(write(c, Slot.Values, _))
    val mayBeNull = (elements ++ values).exists(_.asRef.mayBeNull)
    val duplicates = hashed && elements.size > 1
    alternatives(Seq(() => c) ++ Option.when(mayBeNull)(() => throwClass(ClassType.NullPointerException)) ++
      (if duplicates then elements.map(e => () => duplicate(e)) else Seq()))

  // a duplicate element or key: IllegalArgumentException("duplicate element: " + e), which calls toString of e
  private def duplicate(e: Value)(using Site, Fixed): Value =
    valueOf(e)
    throwClass(IllegalArgumentException)

  // the varargs overloads (and copyOf): the elements of the array or collection, which may be null or duplicates
  private def immutableFrom(cls: ClassType, source: Value, hashed: Boolean, values: Value => Option[Value] = _ => None)(using Site, Fixed): Value =
    nonNull(source): s =>
      val elements = read(s, Slot.Elements)
      val c = owned(cls)
      val self = c.asRef.objects.head
      elements.foreach: e =>
        if hashed then compareKey(self, e)
        write(c, Slot.Elements, Value.ReferenceValue(e.asRef.copy(maybeNull = false)))
      values(s).foreach(v => write(c, Slot.Values, Value.ReferenceValue(v.asRef.copy(maybeNull = false))))
      alternatives(Seq(() => c) ++ Option.when(elements.isDefined)(() => throwClass(ClassType.NullPointerException)) ++
        (if hashed then elements.map(e => () => duplicate(e)).toSeq else Seq()))

  // the factories of other libraries (Guava): a collection or map of the class allocated at the call site, with the
  // elements of the source (an array, a collection, map, view or iterator of the model). For a source that may be an
  // object of the program (whose iterator the factory calls back) there is no model.
  private def newContainer(cls: ClassType, source: Option[Value], slots: Seq[Slot])(using site: Site, fixed: Fixed): Option[Value] =
    if source.exists(_.asRef.objects.exists(o => isProgramObject(o) && !isContainer(o))) then None
    else
      val c = interp.createObject(cls)
      Some(source match
        case None => c
        case Some(src) => nonNull(src): s =>
          val self = c.asRef.objects.head
          slots.foreach(slot => read(s, slot).foreach: e =>
            if slot == Slot.Elements && (isSorted(self) || isHashed(self)) then compareKey(self, e)
            write(c, slot, e))
          c)

  override def newCollection(cls: ClassType, source: Option[Value])(using site: Site, fixed: Fixed): Option[Value] =
    newContainer(cls, source, Seq(Slot.Elements))
  override def newMap(cls: ClassType, source: Option[Value])(using site: Site, fixed: Fixed): Option[Value] =
    newContainer(cls, source, Seq(Slot.Elements, Slot.Values))

  // EnumSet: a set of the model (allocated at the call site, Site.LibraryView(Owned), mutable) whose elements are the
  // given constants, or the constants of the enum (the elements of the array that its static method values returns,
  // unknown for enums of the library and unknown classes). EnumSet does not call methods of its elements.
  // The class of the set is the concrete class of the JDK (the methods of EnumSet are abstract): RegularEnumSet for
  // enums with at most 64 constants, JumboEnumSet for larger ones, both if the enum is not known.
  private val RegularEnumSetType = ClassType("java/util/RegularEnumSet")
  private val JumboEnumSetType = ClassType("java/util/JumboEnumSet")

  private def enumSet(elements: Seq[Value], enumTypes: Seq[Option[ClassType]])(using Site, Fixed): Value =
    val classes = (if enumTypes.isEmpty then Seq(None) else enumTypes).distinct.flatMap:
      case Some(ct) => project.classFile(ct) match
        case Some(cf) if cf.isEnumDeclaration && !project.isLibraryType(ct) =>
          // the universe of the set: the constants (Class.getEnumConstantsShared calls values())
          cf.findMethod("values", MethodDescriptor(s"()[L${ct.fqn};")).foreach: m =>
            interp.ensureInitialization(m)(ct)
            interp.invoke(m, Seq())
          Seq(if cf.fields.count(f => (f.accessFlags & org.opalj.bi.ACC_ENUM.mask) != 0) <= 64 then RegularEnumSetType else JumboEnumSetType)
        case _ => Seq(RegularEnumSetType, JumboEnumSetType)
      case None => Seq(RegularEnumSetType, JumboEnumSetType)
    val c = joinAll(classes.distinct.map(cls => () => owned(cls)))
    elements.foreach(write(c, Slot.Elements, _))
    c

  // the enum classes of the constants (a constant with a body is an instance of a subclass of its enum), None for
  // unknown values
  private def enumTypesOf(values: Seq[Value]): Seq[Option[ClassType]] = values.flatMap: v =>
    val r = v.asRef
    r.objects.toSeq.map(o => Iterator.iterate(Option(o.cls))(_.flatMap(_.superclassType).flatMap(project.classFile))
      .takeWhile(_.isDefined).flatten.find(_.superclassType.contains(ClassType("java/lang/Enum"))).map(_.thisType)) ++
      Option.when(r.unknown || r.arrays.nonEmpty)(None)

  // the constants of the enums that the class objects represent, and whether the class may be no enum
  private def enumConstants(cls: Value)(using site: Site, fixed: Fixed): (Seq[Value], Boolean) =
    val r = cls.asRef
    val perObject = r.objects.toSeq.map(o => classObjectType(o) match
      case Some(ct: ClassType) => project.classFile(ct) match
        // the class of a constant with a body is no enum class (Class.isEnum: its superclass is not Enum)
        case Some(cf) if cf.isEnumDeclaration && !cf.superclassType.contains(EnumType) => (Seq(), true)
        case Some(cf) if cf.isEnumDeclaration && !project.isLibraryType(ct) =>
          cf.findMethod("values", MethodDescriptor(s"()[L${ct.fqn};")) match
            case Some(m) =>
              interp.ensureInitialization(m)(ct)
              (read(interp.invoke(m, Seq()), Slot.Elements).toSeq, false)
            case None => (Seq(unknownValue), true)
        case Some(cf) if cf.isEnumDeclaration => (Seq(unknownValue), false)
        case _ => (Seq(), true)
      case _ => (Seq(unknownValue), true))
    (perObject.flatMap(_._1) ++ Option.when(r.unknown || r.arrays.nonEmpty)(unknownValue),
      perObject.exists(_._2) || r.unknown || r.arrays.nonEmpty)

  private def enumSetOfType(elementType: Value, all: Boolean)(using Site, Fixed): Value =
    nonNull(elementType): t =>
      val (constants, mayNotBeEnum) = enumConstants(t)
      val types = t.asRef.objects.toSeq.map(classObjectType(_).collect { case ct: ClassType => ct }) ++ Option.when(t.asRef.unknown)(None)
      mayThrow(enumSet(if all then constants else Seq(), types), (if mayNotBeEnum then Seq(ClassType.ClassCastException) else Seq())*)

  override def enumSetAllOf(elementType: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(enumSetOfType(elementType, all = true))
  override def enumSetNoneOf(elementType: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(enumSetOfType(elementType, all = false))
  override def enumSetOf(elements: Seq[Value], rest: Option[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val restElements = rest.flatMap(a => read(a, Slot.Elements)).toSeq
    val nonNullElements = (elements ++ restElements).map(e => Value.ReferenceValue(e.asRef.copy(maybeNull = false)))
    val mayBeNull = elements.exists(_.asRef.mayBeNull) || restElements.exists(_.asRef.mayBeNull) || rest.exists(_.asRef.mayBeNull)
    val set = enumSet(nonNullElements, enumTypesOf(nonNullElements))
    Some(if mayBeNull then mayThrow(set, ClassType.NullPointerException) else set)
  // the constants between from and to: the constants of the enum of from (which may be a subclass of the enum, for
  // constants with a body)
  override def enumSetRange(from: Value, to: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(from)(f => nonNull(to): t =>
      val enums = f.asRef.objects.toSeq.flatMap(o => Iterator.iterate(Option(o.cls))(_.flatMap(_.superclassType).flatMap(project.classFile))
        .takeWhile(_.isDefined).flatten.find(_.superclassType.contains(ClassType("java/lang/Enum"))))
      val constants = enums.distinct.flatMap(cf => enumConstants(interp.classObject(cf.thisType))._1) ++
        Option.when(f.asRef.unknown || enums.size < f.asRef.objects.size)(unknownValue)
      mayThrow(enumSet(constants :+ f :+ t, enumTypesOf(Seq(f))), IllegalArgumentException, ClassType.ClassCastException)))
  // the elements of the collection: an IllegalArgumentException for an empty collection that is no EnumSet
  override def enumSetCopyOf(c: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(c): s =>
      val elements = read(s, Slot.Elements).toSeq.map(e => Value.ReferenceValue(e.asRef.copy(maybeNull = false)))
      // the enum of an empty EnumSet is not known
      mayThrow(enumSet(elements, enumTypesOf(elements) :+ None), IllegalArgumentException, ClassType.NullPointerException, ClassType.ClassCastException))

  override def listOf(elements: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] = Some(immutable(ListType, elements, hashed = false))
  override def setOf(elements: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] = Some(immutable(SetType, elements, hashed = true))
  override def mapOf(keysAndValues: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val (keys, values) = keysAndValues.grouped(2).map(kv => (kv(0), kv(1))).toSeq.unzip
    Some(immutable(MapType, keys, hashed = true, values))
  override def listOfArray(elements: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(immutableFrom(ListType, elements, hashed = false))
  override def setOfArray(elements: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(immutableFrom(SetType, elements, hashed = true))
  override def listCopyOf(c: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(immutableFrom(ListType, c, hashed = false))
  // Set.copyOf copies a collection that is not an immutable set into a HashSet first (see compareKey)
  override def setCopyOf(c: Value)(using site: Site, fixed: Fixed): Option[Value] =
    read(c, Slot.Elements).foreach(e => treeBinCompare(e, e))
    Some(immutableFrom(SetType, c, hashed = true))
  override def mapCopyOf(map: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(immutableFrom(MapType, map, hashed = true, m => read(m, Slot.Values)))
  // the entries of the array: their keys and values
  override def mapOfEntries(entries: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(entries): a =>
      val es = arrayElements(a)
      val m = owned(MapType)
      es.foreach: e =>
        nonNull(e): entry =>
          read(entry, Slot.Elements).foreach: k =>
            compareKey(m.asRef.objects.head, k)
            write(m, Slot.Elements, k)
          read(entry, Slot.Values).foreach(write(m, Slot.Values, _))
          void
      alternatives(Seq(() => m) ++ Option.when(es.isDefined)(() => throwClass(ClassType.NullPointerException)) ++
        Option.when(es.isDefined)(() => throwClass(IllegalArgumentException))))
  // an entry of a map with the key and the value
  override def mapEntry(key: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(key)(k => nonNull(value): v =>
      val m = owned(MapType)
      write(m, Slot.Elements, k)
      write(m, Slot.Values, v)
      view(ViewKind.Entry, m, EntryType)))

  // -------------------------------------------------------------------------------------------------------------
  // natives of the VM (Runtime, Thread, System, the security context, processes): the concrete interpreter
  // models them in ConcreteJDKModels. Without a model, the analysis would treat them like any library method, which
  // may write the arrays and library fields of its arguments and throw the exceptions that it declares. The models
  // describe their effects precisely: the natives without effects on the heap of the program return void or an
  // unknown value of their type. Their results depend on the VM (memory, threads, the time, the configuration
  // of the VM), so they are unknown, except where the JDK fixes them (checkStackWalkModes) and for the
  // NullPointerExceptions of null arguments. Thread.start0 has no model: the analysis models Thread.start (below).

  private val unknownLong: Value = Value.Int64(topI64)
  private val unknownBoolean: Value = Value.Int32(topI32)
  private def unknownOf(t: Type): Value = topOf(t)

  override def runtimeGc(runtime: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def runtimeFreeMemory(runtime: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(unknownLong)
  override def runtimeTotalMemory(runtime: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(unknownLong)
  override def runtimeMaxMemory(runtime: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(unknownLong)
  override def threadGetNextThreadIdOffset()(using site: Site, fixed: Fixed): Option[Value] = Some(unknownLong)
  override def threadGetThreads()(using site: Site, fixed: Fixed): Option[Value] = Some(unknownOf(ArrayType(ClassTypeValues.Thread)))
  override def threadHoldsLock(obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(nonNull(obj)(_ => unknownBoolean))
  override def threadSetPriority0(thread: Value, priority: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def threadInterrupt0(thread: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def threadYield0()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  // an interrupted thread throws InterruptedException
  override def threadSleep0(nanos: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(mayThrow(void, ClassType("java/lang/InterruptedException")))
  override def threadCurrentCarrierThread()(using site: Site, fixed: Fixed): Option[Value] = Some(unknownObject)
  override def threadEnsureMaterializedForStackWalk(obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def threadDumpThreads(threads: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(threads)(_ => unknownOf(ArrayType(ArrayType(ClassType("java/lang/StackTraceElement"))))))
  override def nullPointerExceptionGetExtendedNPEMessage(npe: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(unknownOf(ClassType.String))
  override def stackStreamFactoryCheckStackWalkModes()(using site: Site, fixed: Fixed): Option[Value] = Some(Value.Int32(int32(1)))
  // the platform-specific name of a native library: a constant for a constant name
  override def systemMapLibraryName(name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(name): n =>
      knownString(n.asRef) match
        case Some(s) => interp.computedString(StringPattern.exactly(System.mapLibraryName(s)))
        case None => unknownOf(ClassType.String))
  override def accessControllerGetStackAccessControlContext()(using site: Site, fixed: Fixed): Option[Value] =
    Some(unknownOf(ClassType("java/security/AccessControlContext")))
  override def accessControllerGetInheritedAccessControlContext()(using site: Site, fixed: Fixed): Option[Value] =
    Some(unknownOf(ClassType("java/security/AccessControlContext")))
  override def nativeLibrariesFindBuiltinLib(name: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(unknownOf(ClassType.String))
  override def processEnvironmentEnviron()(using site: Site, fixed: Fixed): Option[Value] = Some(unknownOf(ArrayType(ArrayType(ByteType))))
  override def previewFeaturesIsPreviewEnabled()(using site: Site, fixed: Fixed): Option[Value] = Some(unknownBoolean)
  override def continuationSupportIsSupported0()(using site: Site, fixed: Fixed): Option[Value] = Some(unknownBoolean)
  override def bootLoaderSetBootLoaderUnnamedModule0(module: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def finalizerIsFinalizationEnabled()(using site: Site, fixed: Fixed): Option[Value] = Some(unknownBoolean)
  override def threadClearInterruptEvent()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  // the stack walker calls back the walker (doStackWalk), which only the JDK calls, so the models are not reached
  // from the program: the result of the walk and the frames are unknown
  override def abstractStackWalkerCallStackWalk(walker: Value, mode: Value, skipFrames: Value, contScope: Value, continuation: Value, batchSize: Value, startIndex: Value, frames: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(frames)(_ => unknownValue))
  override def abstractStackWalkerFetchStackFrames(walker: Value, mode: Value, anchor: Value, batchSize: Value, startIndex: Value, frames: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(frames)(_ => mayThrow(topInt, ClassType("java/lang/InternalError"))))
  override def stackFrameInfoExpandStackFrameInfo(info: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(info)(_ => mayThrow(void, ClassType("java/lang/InternalError"))))
  override def abstractStackWalkerSetContinuation(walker: Value, anchor: Value, frames: Value, continuation: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def stackTraceElementInitStackTraceElement(element: Value, frame: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(element)(_ => nonNull(frame)(_ => mayThrow(void, ClassType("java/lang/InternalError")))))
  // StackWalker.walk calls the function on the stream of the frames (unknown) and returns its result; forEach calls
  // the action on each frame (any number of times)
  override def stackWalkerWalk(walker: Value, function: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(function)(f => callResult(f, ClassType("java/util/function/Function"), "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", Seq(unknownObject), InvokeType.Interface)))
  override def stackWalkerForEach(walker: Value, action: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(action): a =>
      untilStable(maybe(callBack(a, ClassType("java/util/function/Consumer"), "accept", "(Ljava/lang/Object;)V", Seq(unknownObject), InvokeType.Interface)))
      void)
  // the time and the processes of the host are unknown
  override def vmGetNanoTimeAdjustment(offsetInSeconds: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(unknownLong)
  override def processHandleInitNative()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def processHandleGetCurrentPid0()(using site: Site, fixed: Fixed): Option[Value] = Some(unknownLong)
  override def processHandleIsAlive0(pid: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(unknownLong)
  override def processHandleParent0(pid: Value, startTime: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(unknownLong)
  override def processHandleDestroy0(pid: Value, startTime: Value, force: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(unknownBoolean)
  override def processHandleGetProcessPids0(pid: Value, pids: Value, ppids: Value, startTimes: Value)(using site: Site, fixed: Fixed): Option[Value] =
    writeArrayArguments("java/lang/ProcessHandleImpl", "getProcessPids0", Seq(pids, ppids, startTimes))
    Some(topInt)
  // the future of the exit value of a process, which the analysis does not know (it may already be completed)
  override def processHandleCompletion(pid: Value, shouldReap: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(unknownOf(ClassType("java/util/concurrent/CompletableFuture")))
  override def processImplInit()(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  // the process id of the child, which the native writes the parent's ends of the pipes into fds, or an IOException
  override def processImplForkAndExec(process: Value, mode: Value, helperPath: Value, prog: Value, argBlock: Value, argc: Value, envBlock: Value, envc: Value, dir: Value, fds: Value, redirectErrorStream: Value)(using site: Site, fixed: Fixed): Option[Value] =
    writeArrayArguments("java/lang/ProcessImpl", "forkAndExec", Seq(fds))
    Some(alternatives(Seq(() => topInt, () => throwClass(ClassType("java/io/IOException")))))

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.Thread: the task of a thread (the Runnable of its constructor) and its uncaught-exception handler are
  // stored at synthetic fields of the thread object. start runs the thread (as in the concrete interpreter, which is
  // single-threaded and runs a started thread to completion): it calls run on the thread, which is the run method of
  // the program for subclasses of Thread that override it, and Thread.run otherwise, which calls run on the task. An
  // exception that run throws goes to the handler of the thread (and to handlers that the analysis does not know: the
  // default handler, the thread group). start may throw IllegalThreadStateException if the thread has been started.
  // A daemon thread may not run at all (the concrete interpreter does not schedule daemon threads).

  private val ThreadType = ClassType("java/lang/Thread")
  private val ThreadTask = FieldIdent(ThreadType, "$task", ClassType.Object)
  private val ThreadHandler = FieldIdent(ThreadType, "$handler", ClassType.Object)
  private val RunnableType = ClassType("java/lang/Runnable")
  private val HandlerType = ClassType("java/lang/Thread$UncaughtExceptionHandler")

  // the value of a synthetic field of the thread objects (unknown for unknown threads and threads whose field the
  // program did not set)
  private def threadField(thread: Value, field: FieldIdent): Value = thread match
    case Value.ReferenceValue(r) =>
      val stored = r.objects.toSeq.map(o => () => store.read(fieldAddr(o, field)).getOrElse(nullValue))
      if stored.isEmpty then nullValue else alternatives(stored ++ Option.when(r.unknown)(() => unknownObject))
    case _ => unknownObject

  override def threadInitWithTask(thread: Value, task: Value)(using site: Site, fixed: Fixed): Option[Value] =
    writeLibraryFields(Seq(thread))
    thread.asRef.objects.foreach(o => store.write(fieldAddr(o, ThreadTask), task))
    Some(void)

  override def threadSetUncaughtExceptionHandler(thread: Value, handler: Value)(using site: Site, fixed: Fixed): Option[Value] =
    thread.asRef.objects.foreach(o => store.write(fieldAddr(o, ThreadHandler), handler))
    Some(void)

  // whether the class or one of its superclasses in the program declares run (overriding Thread.run)
  private def overridesRun(cls: ClassFile): Boolean =
    !project.isLibraryType(cls.thisType) && (cls.findMethod("run", MethodDescriptor.NoArgsAndReturnVoid).exists(!_.isAbstract) ||
      cls.superclassType.flatMap(project.classFile).exists(overridesRun))

  override def threadStart(thread: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(alternatives(Seq(
      () =>
        interp.catchThrown[Unit]:
          // the run methods of the program: of the thread, or of its task (Thread.run)
          val programRun = thread.asRef.objects.filter(o => isProgramObject(o) && overridesRun(o.cls))
          callBack(Value.ReferenceValue(AbstractReference(programRun, Set(), false, false)), ThreadType, "run", "()V", Seq())
          if programRun.size < thread.asRef.objects.size || thread.asRef.unknown then
            callBack(threadField(thread, ThreadTask), RunnableType, "run", "()V", Seq(), InvokeType.Interface)
        .apply: exc =>
          callBack(threadField(thread, ThreadHandler), HandlerType, "uncaughtException", "(Ljava/lang/Thread;Ljava/lang/Throwable;)V",
            Seq(thread, exc), InvokeType.Interface)
        void,
      () => void,
      () => interp.throwClass(site)(ClassType("java/lang/IllegalThreadStateException")))))

  // -------------------------------------------------------------------------------------------------------------
  // java.util.concurrent.ExecutorService and Future: submit and schedule run the task when it is submitted, as start
  // runs a thread (see above): the analyzed program has a single thread, and the task runs to completion before the
  // program continues. Or the task does not run at all: the executor queues it for a worker that never takes it (in
  // the single-threaded concrete interpreter, a worker that waits for a task never stops waiting), or the program
  // ends before it runs. Both throw a NullPointerException for a null task (and schedule for a null time unit), and
  // a RejectedExecutionException if the executor does not accept the task (e.g., after shutdown).
  //
  // The future is a view at the call site (Site.LibraryView(Future)) of the class that the executor's method returns
  // (FutureTask for a ThreadPoolExecutor, see LibraryAllocations), or of the interface Future or ScheduledFuture if
  // the class is not known (e.g., for unknown executors). Its synthetic fields record how the task ended, as the
  // fields outcome and callable of a FutureTask do: $result, the result of a task that completed (the result of call,
  // or for a Runnable the given result, or null), $failure, the exception of a task that threw, and $task and $given,
  // the task and the given result of a task that did not run. The future of schedule refers to the executor ($executor:
  // ScheduledThreadPoolExecutor.ScheduledFutureTask is an inner class, found by ModelCorrectnessCoverageTest). The
  // library fields of the executor become unknown (it keeps the task in its queue, its workers, ...).
  //
  // get returns the result of a completed task, and throws an ExecutionException if the task threw. If the task did
  // not run, get waits: it never returns normally (unless the task is cancelled), and throws an InterruptedException
  // (the thread is interrupted while it waits), a CancellationException (the future is cancelled while it waits, or
  // before), or with a timeout, a TimeoutException. The futures of other library methods (e.g., CompletableFuture)
  // have no model.

  private val FutureType = ClassType("java/util/concurrent/Future")
  private val ScheduledFutureType = ClassType("java/util/concurrent/ScheduledFuture")
  private val CallableType = ClassType("java/util/concurrent/Callable")
  private val FutureResult = FieldIdent(FutureType, "$result", ClassType.Object)
  private val FutureFailure = FieldIdent(FutureType, "$failure", ClassType.Object)
  private val FutureTask = FieldIdent(FutureType, "$task", ClassType.Object)
  private val FutureGiven = FieldIdent(FutureType, "$given", ClassType.Object)
  private val FutureExecutor = FieldIdent(FutureType, "$executor", ClassType.Object)
  private val RejectedExecutionException = ClassType("java/util/concurrent/RejectedExecutionException")
  private val ExecutionException = ClassType("java/util/concurrent/ExecutionException")
  private val CancellationException = ClassType("java/util/concurrent/CancellationException")
  private val TimeoutException = ClassType("java/util/concurrent/TimeoutException")
  private val InterruptedException = ClassType("java/lang/InterruptedException")

  override def executorSubmit(executor: Value, task: Value, callable: Boolean, result: Option[Value])(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(task)(t => submitted(executor, t, callable, result.getOrElse(nullValue), FutureType)))

  override def executorSchedule(executor: Value, task: Value, unit: Value, callable: Boolean)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(task)(t => nonNull(unit)(_ => submitted(executor, t, callable, nullValue, ScheduledFutureType))))

  private def submitted(executor: Value, task: Value, callable: Boolean, result: Value, cls: ClassType)(using site: Site, fixed: Fixed): Value =
    writeLibraryFields(Seq(executor))
    def run(): Value =
      if callable then callResult(task, CallableType, "call", "()Ljava/lang/Object;", Seq(), InvokeType.Interface)
      else
        callResult(task, RunnableType, "run", "()V", Seq(), InvokeType.Interface)
        result
    alternatives(Seq(
      () =>
        val future = interp.createObject(viewClass(cls))(using Site.LibraryView(ViewKind.Future, site))
        def write(field: FieldIdent, v: Value): Unit = future.asRef.objects.foreach(o => store.write(fieldAddr(o, field), v))
        if cls == ScheduledFutureType then write(FutureExecutor, executor)
        alternatives(Seq(
          // the task runs
          () =>
            interp.catchThrown[Unit](write(FutureResult, run()))(exc => write(FutureFailure, exc))
            future,
          // the task does not run
          () =>
            write(FutureTask, task)
            if !callable then write(FutureGiven, result)
            future)),
      () => throwClass(RejectedExecutionException)))

  private def isModeledFuture(o: AbstractObject): Boolean = viewKind(o).contains(ViewKind.Future)

  override def futureGet(future: Value, unit: Option[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val r = future.asRef
    val modeled = r.objects.filter(isModeledFuture)
    Option.when(modeled.nonEmpty):
      // other futures: any result, any exception
      val other = r.unknown || r.arrays.nonEmpty || modeled.size < r.objects.size
      def stored(field: FieldIdent): Seq[Value] = modeled.toSeq.flatMap(o => store.read(fieldAddr(o, field)).toOption)
      val results = stored(FutureResult)
      val failed = other || stored(FutureFailure).nonEmpty
      val waits = other || stored(FutureTask).nonEmpty
      def get(): Value = alternatives(
        results.map(v => () => v) ++
        Option.when(other)(() => unknownValue) ++
        Option.when(failed)(() => throwClass(ExecutionException)) ++
        Option.when(waits)(() => throwClass(InterruptedException)) ++
        Option.when(waits)(() => throwClass(CancellationException)) ++
        Option.when(waits && unit.isDefined)(() => throwClass(TimeoutException)))
      unit match
        case Some(u) => nonNull(u)(_ => get())
        case None => get()

  // -------------------------------------------------------------------------------------------------------------
  // strings: the computed strings are objects at Site.ComputedString, whose pattern describes their content. The
  // content of a value is the set of patterns of the strings that it may be (Seq(Top) if it may be a string whose
  // content is not tracked); the operations apply to every pattern.

  import StringPattern.{Exact, Top}

  private type Content = Seq[StringPattern]

  private val StringIndexOutOfBoundsException = ClassType("java/lang/StringIndexOutOfBoundsException")
  private val NegativeArraySizeException = ClassType("java/lang/NegativeArraySizeException")

  private def strings(c: Content): Value = interp.computedStrings(if c.isEmpty then Seq(Top) else c)

  // a computed string with the content
  private def computedString(s: String): Value = interp.computedStrings(Seq(Exact(s)))

  // the strings that the value definitely is one of (not null, not unknown)
  private def knownStrings(v: Value): Option[Seq[String]] =
    val r = v.asRef
    if r.unknown || r.maybeNull || r.arrays.nonEmpty || r.objects.isEmpty then None
    else
      val c = contentOf(v)
      Option.when(c.nonEmpty && c.forall(_.exact.isDefined))(c.flatMap(_.exact).distinct)

  // java.util.StringTokenizer: the string, the delimiters and whether delimiters are returned are at synthetic fields
  // of the tokenizer; nextToken returns the tokens of the strings if they are known exactly, otherwise any string.
  // nextToken(String) changes the delimiters (its summary returns any string), the tokens are then unknown.
  private val StringTokenizerType = ClassType("java/util/StringTokenizer")
  private val TokenizerString = FieldIdent(StringTokenizerType, "$string", ClassType.String)
  private val TokenizerDelimiters = FieldIdent(StringTokenizerType, "$delimiters", ClassType.String)
  // whether the delimiters are returned: "false" for the constructors without the flag, otherwise not known (the
  // numbers of the analysis are unit values)
  private val TokenizerReturnDelimiters = FieldIdent(StringTokenizerType, "$returnDelimiters", ClassType.String)

  private def tokenizerInit(t: Value, str: Value, delimiters: Value, returnDelimiters: Value)(using Site): Option[Value] =
    Some(nonNull(str): s =>
      t.asRef.objects.foreach: o =>
        store.write(fieldAddr(o, TokenizerString), s)
        store.write(fieldAddr(o, TokenizerDelimiters), delimiters)
        store.write(fieldAddr(o, TokenizerReturnDelimiters), returnDelimiters)
      void)
  override def stringTokenizerInit(t: Value, str: Value)(using site: Site, fixed: Fixed): Option[Value] =
    tokenizerInit(t, str, computedString(" \t\n\r\f"), computedString("false"))
  override def stringTokenizerInit(t: Value, str: Value, delimiters: Value)(using site: Site, fixed: Fixed): Option[Value] =
    tokenizerInit(t, str, delimiters, computedString("false"))
  override def stringTokenizerInit(t: Value, str: Value, delimiters: Value, returnDelimiters: Value)(using site: Site, fixed: Fixed): Option[Value] =
    tokenizerInit(t, str, delimiters, unknownOf(ClassType.String))

  // the tokens of the strings of each tokenizer: the tokens of the strings that are known exactly, and any string
  // (Top) if the string or the delimiters may also be unknown (e.g., freemind's preferences are properties loaded from
  // a file, with defaults loaded from a resource: the tokens of the defaults are known)
  override def stringTokenizerNextToken(t: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val r = t.asRef
    if r.objects.isEmpty || r.unknown then None
    else
      val tokens: Seq[(Seq[String], Boolean)] = r.objects.toSeq.map: o =>
        def field(f: FieldIdent) = store.read(fieldAddr(o, f)).toOption
        val (strs, unknownStr) = field(TokenizerString).map(partialStrings).getOrElse((Seq(), true))
        knownStrings(field(TokenizerDelimiters).getOrElse(unknownValue)) match
          case None => (Seq(), true)
          case Some(delims) =>
            val returned = field(TokenizerReturnDelimiters).flatMap(knownStrings) match
              case Some(Seq("false")) => Seq(false)
              case _ => Seq(false, true)
            ((for s <- strs; d <- delims; ret <- returned; tok <- tokenize(s, d, ret) yield tok), unknownStr)
      val known = tokens.flatMap(_._1).distinct
      val anyString = tokens.exists(_._2)
      Some(nonNull(t)(_ =>
        if known.isEmpty && !anyString then throwClass(NoSuchElementException)
        else mayThrow(alternatives(known.map(tok => () => interp.makeStringObj(tok)) ++
          Option.when(anyString)(() => interp.computedStrings(Seq(Top)))), NoSuchElementException)))

  // the strings that the value is known to be (exactly), and whether it may also be another (unknown) string
  private def partialStrings(v: Value): (Seq[String], Boolean) =
    val r = v.asRef
    val strings = r.objects.filter(_.cls.thisType == ClassType.String)
    // per object: a string whose content is not tracked does not hide the strings that are known
    val c = strings.toSeq.flatMap(o => contentOf(Value.ReferenceValue(AbstractReference(Set(o), Set(), false, false))))
    (c.flatMap(_.exact).distinct, r.unknown || c.exists(_.exact.isEmpty) || strings.size < r.objects.size)

  // the token after the change of the delimiters starts at the position of the previous token, which the model does
  // not track: the delimiters become unknown, and the summary of nextToken(String) returns any string
  override def stringTokenizerNextTokenWithDelimiters(t: Value, delimiters: Value)(using site: Site, fixed: Fixed): Option[Value] =
    t.asRef.objects.foreach(o => store.write(fieldAddr(o, TokenizerDelimiters), unknownOf(ClassType.String)))
    None

  private def tokenize(s: String, delimiters: String, returnDelimiters: Boolean): Seq[String] =
    val t = java.util.StringTokenizer(s, delimiters, returnDelimiters)
    val tokens = scala.collection.mutable.ArrayBuffer[String]()
    while t.hasMoreTokens do tokens += t.nextToken()
    tokens.toSeq



  // the decision of all patterns, if they agree
  private def decided[P, A](c: Seq[P])(f: P => Option[A]): Option[A] =
    val results = c.map(f)
    if results.nonEmpty && results.forall(_.isDefined) && results.distinct.size == 1 then results.head else None

  private def constantInt(v: Value): Option[Int] = v match
    case Value.Int32(IntConst(i)) => Some(i)
    case _ => None

  private def normalized(c: Content): Content = StringPattern.normalize(c, MaxComputedStrings)

  private def concat(c1: Content, c2: Content): Content = normalized(for p <- c1; q <- c2 yield p.concat(q))

  // the content of a non-null string value
  private def contentOf(v: Value): Content =
    stringPatterns(v.asRef.copy(maybeNull = false)).filter(_.nonEmpty).getOrElse(Seq(Top))

  // the content of a string value, "null" for null (as appended by StringBuilder.append(String))
  private def contentOrNull(v: Value): Content =
    val r = v.asRef
    if r.isDefinitelyNull then Seq(Exact("null"))
    else normalized(contentOf(v) ++ Option.when(r.maybeNull)(Exact("null")))

  // the content of the receiver strings; null throws a NullPointerException
  private def onString(s: Value)(f: Content => Value)(using Site): Value =
    nonNull(s)(r => f(contentOf(r)))

  // String.valueOf of a primitive value (also StringBuilder.append)
  private def primitiveString(v: Value, t: BaseType): Content = (t, v) match
    case (BooleanType, Value.Int32(IntConst(b))) => Seq(Exact(if b != 0 then "true" else "false"))
    case (BooleanType, _) => Seq(Exact("true"), Exact("false"))
    case (CharType, Value.Int32(IntConst(c))) => Seq(Exact(c.toChar.toString))
    case (ByteType | ShortType | IntegerType, Value.Int32(IntConst(i))) => Seq(Exact(i.toString))
    case (LongType, Value.Int64(LongConst(l))) => Seq(Exact(l.toString))
    case (FloatType, Value.Float32(FloatConst(f))) => Seq(Exact(java.lang.Float.toString(f)))
    case (DoubleType, Value.Float64(DoubleConst(d))) => Seq(Exact(java.lang.Double.toString(d)))
    case _ => Seq(Top)

  // the result of toString of an object whose class the analysis knows and that does not call the program: builders,
  // boxes and class objects (strings are returned themselves, see valueOf)
  private def directString(o: AbstractObject): Option[Content] =
    if isBuilder(o) then Some(builderContent(o))
    else objectSite(o) match
      case Some(Site.BoxedConstant(bt, value)) => Some(primitiveString(bt match
        case LongType => Value.Int64(int64(value))
        case FloatType | DoubleType => Value.TopValue
        case _ => Value.Int32(int32(value.toInt)), bt))
      case Some(Site.Box(_)) => ReflectionLookup.unwrappedTypes.get(o.cls.thisType).map: bt =>
        val field = FieldIdent(o.cls.thisType, "value", bt)
        primitiveString(o.fields.get(field).flatMap(a => store.read(a).toOption).getOrElse(Value.TopValue), bt)
      case Some(Site.ClassObject(t)) => Some(Seq(t match
        case _: BaseType | VoidType => Exact(t.toJava)
        case ct: ClassType if project.classFile(ct).exists(_.isInterfaceDeclaration) => Exact("interface " + ct.toJava)
        case _ => Exact("class " + ReflectionLookup.javaName(t))))
      case _ => None

  // Object.toString of an object of the type: the name of its class, "@" and the hash code
  private def identityString(t: ReferenceType): StringPattern = StringPattern.affix(ReflectionLookup.javaName(t) + "@", "")

  // String.valueOf(obj): the string itself for strings, "null" for null, and the result of toString otherwise (which
  // calls the method of the program, and may return null)
  private def valueOf(v: Value)(using site: Site, fixed: Fixed): Value =
    val r = v.asRef
    val strs = r.objects.filter(o => stringPattern(o).isDefined)
    val direct = (r.objects -- strs).toSeq.flatMap(o => directString(o)).flatten ++ r.arrays.toSeq.map(a => identityString(a.arrayType))
    val called = r.objects.filter(o => stringPattern(o).isEmpty && directString(o).isEmpty)
    val alts = Option.when(strs.nonEmpty)(() => Value.ReferenceValue(AbstractReference(strs, Set(), false, false))).toSeq ++
      Option.when(direct.nonEmpty)(() => strings(normalized(direct))) ++
      Option.when(called.nonEmpty || r.unknown)(() => callResult(Value.ReferenceValue(AbstractReference(called, Set(), false, r.unknown, r.origins)),
        ClassType.Object, "toString", "()Ljava/lang/String;", Seq())) ++
      Option.when(r.maybeNull)(() => interp.makeStringObj("null"))
    if alts.isEmpty then unknownOf(ClassType.String) else alternatives(alts)

  // the content of String.valueOf(obj) (StringBuilder.append(Object))
  private def stringOf(v: Value)(using Site, Fixed): Content = contentOrNull(valueOf(v))

  override def stringConcat(s: Value, other: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onString(s)(c => onString(other)(d => strings(concat(c, d)))))

  // the substrings from begin of the strings of a pattern, and whether the index may be out of bounds
  private def substring(p: StringPattern, begin: Option[Int]): (Option[StringPattern], Boolean) = begin match
    case Some(b) if b < 0 => (None, true)
    case Some(b) => p.dropPrefix(b) match
      case Some(q) => (Some(q), false)
      case None if p.exact.isDefined => (None, true)
      // beyond the shortest string: the rest ends with the rest of the suffix
      case None => (Some(StringPattern.affix("", p.suffix.drop(b))), true)
    case None => (Some(Top), true)

  private def substring(p: StringPattern, begin: Option[Int], end: Option[Int]): (Option[StringPattern], Boolean) = (begin, end) match
    case (Some(b), Some(e)) if b < 0 || b > e => (None, true)
    case (Some(b), Some(e)) => p match
      case Exact(v) => if e > v.length then (None, true) else (Some(Exact(v.substring(b, e))), false)
      // the strings are at least as long as the prefix
      case _ if e <= p.prefix.length => (Some(Exact(p.prefix.substring(b, e))), false)
      case _ => (Some(StringPattern.affix(p.prefix.substring(b min p.prefix.length), "")), true)
    case _ => (Some(Top), true)

  private def substrings(c: Content)(f: StringPattern => (Option[StringPattern], Boolean))(using Site): Value =
    val results = c.map(f)
    val found = results.flatMap(_._1)
    val mayFail = results.exists(_._2)
    if found.isEmpty then throwClass(StringIndexOutOfBoundsException)
    else if mayFail then mayThrow(strings(normalized(found)), StringIndexOutOfBoundsException)
    else strings(normalized(found))

  override def stringSubstring(s: Value, begin: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onString(s)(c => substrings(c)(substring(_, constantInt(begin)))))

  override def stringSubstring(s: Value, begin: Value, end: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onString(s)(c => substrings(c)(substring(_, constantInt(begin), constantInt(end)))))

  // toString of a string returns the string itself
  override def stringToString(s: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(nonNull(s)(r => r))

  // the numeric results of the string models: numbers are abstracted by the unit domains (see abstractions.Numbers),
  // which cannot represent a length, hash code or index, so the patterns are not inspected (only the exceptions are
  // decided)
  override def stringLength(s: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(s)(_ => topInt))

  override def stringIsEmpty(s: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(s)(_ => unknownBoolean))

  override def stringHashCode(s: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(s)(_ => topInt))

  // String.equals: the argument may be any object or null
  override def stringEquals(s: Value, other: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(s)(_ => unknownBoolean))

  override def stringStartsWith(s: Value, prefix: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(s)(_ => nonNull(prefix)(_ => unknownBoolean)))

  override def stringEndsWith(s: Value, suffix: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(s)(_ => nonNull(suffix)(_ => unknownBoolean)))

  override def stringValueOfObject(obj: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(valueOf(obj))

  override def stringValueOfPrimitive(v: Value, t: BaseType)(using site: Site, fixed: Fixed): Option[Value] =
    Some(strings(primitiveString(v, t)))

  // Object.toString: getClass().getName() + "@" + Integer.toHexString(hashCode()), where hashCode may be a method of
  // the program. The class of a view is unknown: the classes of the views of the JDK (entries, key sets, ...)
  // override toString, which calls toString of the contents.
  override def objectToString(obj: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(obj): o =>
      val r = o.asRef
      val (views, others) = r.objects.partition(isView)
      views.foreach(stringOfContents)
      if others.nonEmpty || r.arrays.nonEmpty || r.unknown then
        callBack(Value.ReferenceValue(r.copy(objects = others)), ClassType.Object, "hashCode", "()I", Seq())
      val names = others.toSeq.map(x => identityString(x.cls.thisType)) ++ Option.when(views.nonEmpty)(Top) ++
        r.arrays.toSeq.map(a => identityString(a.arrayType)) ++ Option.when(r.unknown)(Top)
      strings(normalized(names)))

  // -------------------------------------------------------------------------------------------------------------
  // string builders (StringBuilder and StringBuffer): the content of a version of a builder is stored at the synthetic
  // field $content of the version (a version of the builder at the allocation site S that an append at the call site
  // C returned has its content at Site.BuilderVersion(S, C)), the versions of a builder at the synthetic field
  // $versions of the allocation site. The base object (allocated by `new`) has the content at the allocation site.

  private val AbstractStringBuilderType = ClassType("java/lang/AbstractStringBuilder")
  private val BuilderContent = FieldIdent(AbstractStringBuilderType, "$content", ClassType.String)
  private val BuilderVersions = FieldIdent(AbstractStringBuilderType, "$versions", ClassType.Object)

  // the builders whose content the model tracks (allocated at a single site)
  private def isBuilder(o: AbstractObject): Boolean =
    sites(o).size == 1 && !isView(o) && isSubtype(o.cls.thisType, AbstractStringBuilderType)

  // builders are plain objects
  private def withFields(o: AbstractObject, fields: Map[FieldIdent, AddrSet]): AbstractObject = o match
    case p: PlainObject => p.copy(fields = fields)
    case _ => o

  private def contentAddr(o: AbstractObject): AddrSet = o.fields.getOrElse(BuilderContent, fieldAddr(o, BuilderContent))

  private def builderContent(o: AbstractObject): Content =
    store.read(contentAddr(o)).toOption.map(contentOf).getOrElse(Seq(Top))

  // all versions of the builder that the appends returned so far, and the base object
  private def versions(o: AbstractObject): Set[AbstractObject] =
    val base = withFields(o, o.fields - BuilderContent)
    store.read(fieldAddr(o, BuilderVersions)).toOption.toSet.flatMap(_.asRef.objects) + base + o

  // every reference to the builder sees the new content
  private def writeContent(o: AbstractObject, c: Content): Unit =
    val content = strings(c)
    versions(o).foreach(v => store.write(contentAddr(v), content))

  // whether the receiver of the append at the site is the only reference to the builder (BuilderChains)
  private def isLinearAppend(site: Site): Boolean = site match
    case Site.Instruction(m, pc) => BuilderChains.linearAppends(m, project.classHierarchy).contains(pc)
    case _ => false

  // appends the string to the builders, returns the versions of the builders that the call site returns. Unless the
  // receiver is the only reference to the builder, every version of the builder gets the new content.
  private def appendTo(sb: Value, appended: Content)(using site: Site): Value =
    val r = sb.asRef
    val (builders, others) = r.objects.partition(isBuilder)
    val linear = isLinearAppend(site)
    val returned = builders.map: o =>
      val content = concat(builderContent(o), appended)
      if !linear then writeContent(o, content)
      val version = withFields(o, o.fields + (BuilderContent -> PowersetAddr(Addr.Field(Site.BuilderVersion(sites(o).head, site), BuilderContent))))
      store.write(contentAddr(version), strings(content))
      store.write(fieldAddr(o, BuilderVersions), Value.ReferenceValue(objectRef(version)))
      version
    Value.ReferenceValue(r.copy(objects = returned ++ others))

  private def initBuilder(sb: Value, c: Content): Value =
    sb.asRef.objects.filter(isBuilder).foreach(o => store.write(contentAddr(o), strings(c)))
    void

  override def stringBuilderInit(sb: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(initBuilder(sb, Seq(Exact(""))))

  override def stringBuilderInitCapacity(sb: Value, capacity: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(constantInt(capacity) match
      case Some(c) if c < 0 => throwClass(NegativeArraySizeException)
      case Some(_) => initBuilder(sb, Seq(Exact("")))
      case None => mayThrow(initBuilder(sb, Seq(Exact(""))), NegativeArraySizeException))

  override def stringBuilderInitString(sb: Value, s: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onString(s)(c => initBuilder(sb, c)))

  override def stringBuilderAppend(sb: Value, v: Value, t: FieldType)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(sb): b =>
      val appended = t match
        case bt: BaseType => primitiveString(v, bt)
        case ClassType.String => contentOrNull(v)
        case _ => stringOf(v)
      appendTo(b, appended))

  private def builderContents(sb: Value): Content =
    val r = sb.asRef
    normalized(r.objects.toSeq.flatMap(o => if isBuilder(o) then builderContent(o) else Seq(Top)) ++ Option.when(r.unknown)(Top))

  override def stringBuilderToString(sb: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(sb)(b => strings(builderContents(b))))

  // the contents of the builder are not read: the length is the unit int (see stringLength)
  override def stringBuilderLength(sb: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(sb)(_ => topInt))

  // -------------------------------------------------------------------------------------------------------------
  // identity: Object.equals and Enum.equals only throw for a null receiver; their boolean is the unit value

  private def identical(obj: Value, other: Value)(using Site): Value =
    nonNull(obj)(_ => unknownBoolean)

  override def objectEquals(obj: Value, other: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(identical(obj, other))
  override def enumEquals(e: Value, other: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(identical(e, other))

  // -------------------------------------------------------------------------------------------------------------
  // the methods of String that compute strings, characters, indices and arrays from the patterns of the strings. The
  // concrete interpreter executes their bytecode (the case conversions use the root locale, ConcreteJDKModels).

  // whether a CharSequence argument is a string or null: the methods are not modeled for other objects (e.g., a
  // CharSequence of the program, whose methods the library method calls)
  private def isStringArgument(v: Value): Boolean =
    val r = v.asRef
    !r.unknown && r.arrays.isEmpty && r.objects.forall(o => o.cls.thisType == ClassType.String)

  // the exact strings of the content, if all patterns are exact
  private def exactStrings(c: Content): Option[Seq[String]] =
    val exact = c.flatMap(_.exact)
    Option.when(exact.size == c.size && exact.nonEmpty)(exact)

  // the result of a pattern-wise function on the strings: exact strings are computed by the host (the class library of
  // the analysis is the one of the concrete interpreter)
  private def mapPatterns(c: Content)(exact: String => String)(affix: StringPattern.Affix => StringPattern): Value =
    strings(normalized(c.map:
      case Exact(v) => StringPattern.exactly(exact(v))
      case a: StringPattern.Affix => affix(a)))

  private def isAscii(s: String): Boolean = s.forall(_ < 128)

  // trim removes the leading and trailing characters <= ' '. A prefix that starts with another character is not cut
  // at the start, only at its end (if the string is the prefix itself); the same holds for a suffix.
  override def stringTrim(s: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onString(s)(c => mapPatterns(c)(_.trim): a =>
      val p = if a.start.nonEmpty && a.start.head > ' ' then a.start.reverse.dropWhile(_ <= ' ').reverse else ""
      val x = if a.end.nonEmpty && a.end.last > ' ' then a.end.dropWhile(_ <= ' ') else ""
      StringPattern.affix(p, x)))

  // the case conversion of ASCII characters does not depend on the context (unlike, e.g., the final sigma), so the
  // conversions of an ASCII prefix and suffix are a prefix and a suffix of the result
  private def convertCase(s: Value, f: String => String)(using Site): Value =
    onString(s)(c => mapPatterns(c)(f)(a => if isAscii(a.start) && isAscii(a.end) then StringPattern.affix(f(a.start), f(a.end)) else Top))

  override def stringToLowerCase(s: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(convertCase(s, _.toLowerCase(java.util.Locale.ROOT)))

  override def stringToUpperCase(s: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(convertCase(s, _.toUpperCase(java.util.Locale.ROOT)))

  // the replacement of characters is local: it applies to the prefix and the suffix
  override def stringReplaceChar(s: Value, oldChar: Value, newChar: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onString(s): c =>
      (constantInt(oldChar), constantInt(newChar)) match
        case (Some(o), Some(n)) =>
          mapPatterns(c)(_.replace(o.toChar, n.toChar))(a => StringPattern.affix(a.start.replace(o.toChar, n.toChar), a.end.replace(o.toChar, n.toChar)))
        case _ => strings(Seq(Top)))

  override def stringReplace(s: Value, target: Value, replacement: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Option.when(isStringArgument(target) && isStringArgument(replacement)):
      onString(s)(c => onString(target)(t => onString(replacement)(r =>
        (exactStrings(c), exactStrings(t), exactStrings(r)) match
          case (Some(ss), Some(ts), Some(rs)) => strings(normalized(for x <- ss; y <- ts; z <- rs yield StringPattern.exactly(x.replace(y, z))))
          case _ => strings(Seq(Top)))))

  // charAt: an index within the prefix (or within an exact string) is in bounds, other indices may be out of bounds.
  // The character is the unit int (see stringLength).
  override def stringCharAt(s: Value, index: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onString(s): c =>
      val i = constantInt(index)
      // whether the index may be in bounds, and whether it may be out of bounds
      val outcomes: Seq[(Boolean, Boolean)] = c.map: p =>
        (p, i) match
          case (Exact(v), Some(k)) => if k >= 0 && k < v.length then (true, false) else (false, true)
          case (_, Some(k)) if k < 0 => (false, true)
          case (_, Some(k)) if k < p.prefix.length => (true, false)
          case _ => (true, true)
      if !outcomes.exists(_._1) then throwClass(StringIndexOutOfBoundsException)
      else if outcomes.exists(_._2) then mayThrow(topInt, StringIndexOutOfBoundsException)
      else topInt)

  // indexOf: the index is the unit int (see stringLength)
  override def stringIndexOfChar(s: Value, ch: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(s)(_ => topInt))

  override def stringIndexOf(s: Value, str: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(s)(_ => nonNull(str)(_ => topInt)))

  override def stringContains(s: Value, cs: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Option.when(isStringArgument(cs))(nonNull(s)(_ => nonNull(cs)(_ => unknownBoolean)))

  // equalsIgnoreCase: the argument may be any object or null
  override def stringEqualsIgnoreCase(s: Value, other: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(s)(_ => unknownBoolean))

  private val PatternSyntaxException = ClassType("java/util/regex/PatternSyntaxException")
  private val StringArrayType = ArrayType(ClassType.String)

  // split: an array of strings, allocated at the call site (the concrete interpreter allocates it in the library).
  // For exact strings, a known regular expression and a known limit, the host computes the parts; otherwise the
  // parts are any strings and the regular expression may be invalid.
  private def split(s: Value, regex: Value, limit: Option[Option[Int]])(using site: Site): Value =
    onString(s)(c => onString(regex): d =>
      val exact = for ss <- exactStrings(c); rs <- exactStrings(d); l <- limit.getOrElse(Some(0)) yield
        for x <- ss; r <- rs yield
          try Right(x.split(r, l).toSeq) catch case _: java.util.regex.PatternSyntaxException => Left(())
      exact match
        case Some(results) =>
          val parts = results.collect { case Right(p) => p }
          val arrays = parts.map(p => () => interp.makeArrayOfLength(site)(arrayAlloc(site),
            if p.isEmpty then strings(Seq(Top)) else strings(normalized(p.map(StringPattern.exactly))), StringArrayType, Some(p.size)))
          val all = if arrays.isEmpty then Seq() else Seq(() => alternatives(arrays))
          alternatives(all ++ Option.when(parts.size < results.size)(() => throwClass(PatternSyntaxException)))
        case None =>
          mayThrow(interp.makeArrayOfLength(site)(arrayAlloc(site), strings(Seq(Top)), StringArrayType, None), PatternSyntaxException))

  override def stringSplit(s: Value, regex: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(split(s, regex, None))

  override def stringSplit(s: Value, regex: Value, limit: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(split(s, regex, Some(constantInt(limit))))

  // toCharArray: a new array of the length of the string (allocated in the library), if all patterns agree on it
  // (array lengths are tracked, see AbstractArray.knownLength); the characters are the unit int
  override def stringToCharArray(s: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onString(s)(c => interp.makeArrayOfLength(site)(arrayAlloc(site), topInt, ArrayType(CharType), decided(c)(_.exact.map(_.length)))))

  override def stringGetBytes(s: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(onString(s)(_ => interp.makeArrayOfLength(site)(arrayAlloc(site), topInt, ArrayType(ByteType), None)))

  // -------------------------------------------------------------------------------------------------------------
  // the strings of primitive values and boxes

  override def primitiveToString(v: Value, t: BaseType)(using site: Site, fixed: Fixed): Option[Value] =
    Some(strings(primitiveString(v, t)))

  // the value of a box: boxes of the models (Site.BoxedConstant, Site.Box) and boxes that the program allocates
  // (`new Integer(i)`) have the field value
  private def boxString(o: AbstractObject): Content =
    directString(o).getOrElse(ReflectionLookup.unwrappedTypes.get(o.cls.thisType) match
      case Some(bt) =>
        val field = FieldIdent(o.cls.thisType, "value", bt)
        primitiveString(o.fields.get(field).flatMap(a => store.read(a).toOption).getOrElse(Value.TopValue), bt)
      case None => Seq(Top))

  override def boxToString(box: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(box): b =>
      val r = b.asRef
      strings(normalized(r.objects.toSeq.flatMap(boxString) ++ Option.when(r.unknown || r.arrays.nonEmpty)(Top))))

  override def unsignedToString(v: Value, t: BaseType, bits: Int)(using site: Site, fixed: Fixed): Option[Value] =
    val radix = 1 << bits
    Some(strings((t, v) match
      case (IntegerType, Value.Int32(IntConst(i))) => Seq(StringPattern.exactly(java.lang.Integer.toUnsignedString(i, radix)))
      case (LongType, Value.Int64(LongConst(l))) => Seq(StringPattern.exactly(java.lang.Long.toUnsignedString(l, radix)))
      case _ => Seq(Top)))

  // -------------------------------------------------------------------------------------------------------------
  // java.lang.Enum: the constructor initializes the fields name and ordinal of the constant (they are fields with heap
  // cells, see AbstractInterpreter.Instance.keepsField), which are final: library methods without a model do not
  // write them (writeLibraryFields). The name is never null.

  private val EnumType = ClassType("java/lang/Enum")
  private val EnumName = FieldIdent(EnumType, "name", ClassType.String)
  private val EnumOrdinal = FieldIdent(EnumType, "ordinal", IntegerType)

  // the fields that only modeled library methods write
  def isModelInitialized(ident: FieldIdent): Boolean = ident == EnumName || ident == EnumOrdinal

  override def enumInit(e: Value, name: Value, ordinal: Value)(using site: Site, fixed: Fixed): Option[Value] =
    e.asRef.objects.foreach: o =>
      o.fields.get(EnumName).foreach(store.write(_, name))
      o.fields.get(EnumOrdinal).foreach(store.write(_, ordinal))
    Some(void)

  // the value of a field of the enum constants, unknown for unknown objects and objects without the field
  private def enumField(e: Value, ident: FieldIdent)(using Site): Value =
    nonNull(e): x =>
      val r = x.asRef
      val alts = r.objects.toSeq.map(o => () => o.fields.get(ident).flatMap(a => store.read(a).toOption).getOrElse(topOf(ident.fieldType))) ++
        Option.when(r.unknown || r.arrays.nonEmpty)(() => topOf(ident.fieldType))
      if alts.isEmpty then topOf(ident.fieldType) else alternatives(alts)

  // the name: the strings of the field (the default null of the field before the constructor ran is not a name, and
  // values that are not strings are any string)
  private def enumNameOf(e: Value)(using Site): Value =
    val r = enumField(e, EnumName).asRef
    val names = r.objects.filter(o => stringPattern(o).isDefined)
    val other = r.unknown || r.arrays.nonEmpty || names.size < r.objects.size
    val known = Option.when(names.nonEmpty)(() => Value.ReferenceValue(AbstractReference(names, Set(), false, false)))
    val alts = known.toSeq ++ Option.when(other || names.isEmpty)(() => strings(Seq(Top)))
    alternatives(alts)

  override def enumName(e: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(enumNameOf(e))
  override def enumToString(e: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(enumNameOf(e))
  override def enumOrdinal(e: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(enumField(e, EnumOrdinal))

  // Enum.valueOf(Class enumClass, String name): the constants of the enum (enumConstants: the elements of the array
  // that values() returns, which initializes the enum) whose name may be the name. Class.enumConstantDirectory, which
  // maps the names to the constants, throws a NullPointerException for a null class and an IllegalArgumentException
  // for a class that is no enum (also for a null name); valueOf throws a NullPointerException for a null name and an
  // IllegalArgumentException if no constant has the name. The constants of the enums of the library are unknown.
  override def enumValueOf(enumClass: Value, name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(nonNull(enumClass): c =>
      val (constants, mayNotBeEnum) = enumConstants(c)
      val refs = constants.map(_.asRef)
      val unknown = refs.exists(r => r.unknown || r.arrays.nonEmpty)
      val n = name.asRef
      val names = knownStrings(Value.ReferenceValue(n.copy(maybeNull = false)))
      def nameOf(o: AbstractObject): Option[Seq[String]] = knownStrings(enumNameOf(Value.ReferenceValue(objectRef(o))))
      // the constants whose name may be the name, and whether one of them has the name
      val matching = refs.flatMap(_.objects).distinct.filter(o => (names, nameOf(o)) match
        case (Some(ns), Some(cs)) => cs.exists(ns.contains)
        case _ => true)
      val found = !unknown && c.asRef.objects.size == 1 && !c.asRef.unknown && (names match
        case Some(Seq(wanted)) => matching.exists(o => nameOf(o).contains(Seq(wanted)))
        case _ => false)
      val nonNullName = !n.isDefinitelyNull
      alternatives(
        Option.when(nonNullName && (matching.nonEmpty || unknown))(() =>
          Value.ReferenceValue(AbstractReference(matching, Set(), false, unknown))).toSeq ++
        Option.when(n.mayBeNull)(() => npe) ++
        Option.when(mayNotBeEnum || (nonNullName && !found))(() => throwClass(IllegalArgumentException))))

  // -------------------------------------------------------------------------------------------------------------
  // java.io.PrintStream: printing has no effect on the program, except that print(Object) and println(Object) call
  // toString of the object (String.valueOf), print(char[]) throws a NullPointerException for null, and printf and
  // format call toString of the arguments and may throw an IllegalFormatException (a subclass of it). The calls of
  // print methods on unknown objects (e.g., System.out, a static field of a library class) use the models too
  // (AbstractInterpreter.Instance.summarizedLibraryMethod). Streams of classes of the program are not modeled.

  private def onPrintStream(out: Value)(f: => Value): Option[Value] =
    if out.asRef.objects.exists(isProgramObject) then None else Some(f)

  private def printChars(out: Value, chars: Value)(using Site): Option[Value] = onPrintStream(out)(nonNull(chars)(_ => void))
  private def printObject(out: Value, obj: Value)(using Site, Fixed): Option[Value] = onPrintStream(out) { valueOf(obj); void }

  override def printStreamPrintBoolean(out: Value, b: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)
  override def printStreamPrintChar(out: Value, c: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)
  override def printStreamPrintInt(out: Value, i: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)
  override def printStreamPrintLong(out: Value, l: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)
  override def printStreamPrintFloat(out: Value, f: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)
  override def printStreamPrintDouble(out: Value, d: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)
  override def printStreamPrintChars(out: Value, chars: Value)(using site: Site, fixed: Fixed): Option[Value] = printChars(out, chars)
  override def printStreamPrintString(out: Value, s: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)
  override def printStreamPrintObject(out: Value, obj: Value)(using site: Site, fixed: Fixed): Option[Value] = printObject(out, obj)
  override def printStreamPrintln(out: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)
  override def printStreamPrintlnBoolean(out: Value, b: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)
  override def printStreamPrintlnChar(out: Value, c: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)
  override def printStreamPrintlnInt(out: Value, i: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)
  override def printStreamPrintlnLong(out: Value, l: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)
  override def printStreamPrintlnFloat(out: Value, f: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)
  override def printStreamPrintlnDouble(out: Value, d: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)
  override def printStreamPrintlnChars(out: Value, chars: Value)(using site: Site, fixed: Fixed): Option[Value] = printChars(out, chars)
  override def printStreamPrintlnString(out: Value, s: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)
  override def printStreamPrintlnObject(out: Value, obj: Value)(using site: Site, fixed: Fixed): Option[Value] = printObject(out, obj)
  override def printStreamWrite(out: Value, b: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)
  override def printStreamFlush(out: Value)(using site: Site, fixed: Fixed): Option[Value] = onPrintStream(out)(void)

  override def printStreamFormat(out: Value, format: Value, args: Value)(using site: Site, fixed: Fixed): Option[Value] =
    onPrintStream(out):
      nonNull(format): _ =>
        args.asRef.arrays.foreach(a => store.read(a.elements).toOption.foreach(valueOf))
        alternatives(Seq(() => Value.ReferenceValue(out.asRef.copy(maybeNull = false)), () => interp.throwUnknownException()))
