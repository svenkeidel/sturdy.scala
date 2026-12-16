package sturdy.language.bytecode.analyses

import org.opalj.br.{ClassType, ComputationalTypeCategory, ComputationalTypeReference, Category1ComputationalTypeCategory, Category2ComputationalTypeCategory, Method, MethodDescriptor, ReferenceType}
import org.opalj.br.analyses.Project
import org.opalj.br.instructions.*

import java.net.URL
import scala.collection.mutable

// The classes of the objects that a method of the JDK returns, read from its bytecode: the objects that the method
// allocates (NEW), that the methods it calls return, or that are stored in the fields it reads. For example,
// ArrayList.iterator() returns a new ArrayList$Itr, HashMap.keySet() the HashMap$KeySet cached in the field keySet,
// HashSet.iterator() the iterator of the key set of its map (a HashMap$KeyIterator), and LinkedHashSet.iterator()
// (inherited from HashSet) a LinkedHashMap$LinkedKeyIterator, since the constructors of LinkedHashSet store a
// LinkedHashMap in the field map.
//
// The models of the analysis (AbstractJDKModels) allocate the views of collections (iterators, key sets, ...) with the
// class that the method of the JDK allocates, so that the calls on a view are calls of the methods of that class, as
// in a run of the program (e.g., ArrayList$Itr.hasNext instead of Iterator.hasNext).
//
// The analysis of a method is a small data-flow analysis over its instructions: it tracks the classes of the
// references on the operand stack and in the local variables (a set of classes, or unknown), and follows calls into
// the methods of the JDK on receivers of known classes, up to a depth. The fields of the receiver hold what the
// public and protected constructors of its class store in them (following the constructors and methods that they
// call on the receiver, with the classes of the arguments), unless the method itself stores the field (a field that
// caches the result, as HashMap.keySet). The result is only used if it is complete: no returned value is unknown,
// other than an argument of the method (e.g., Collections.unmodifiableList returns an unmodifiable list as it is).
//
// In the strict mode (for the results of the library methods that have no model, see returnedObject), the classes
// only come from what the Java type system guarantees: the objects that the method (or the methods it calls)
// allocates, the declared classes of the fields that it reads (the objects are of the class or its subclasses), and
// the objects stored in static final fields; an argument may be any object.
final class LibraryAllocations(project: Project[URL], strict: Boolean):
  import LibraryAllocations.{FieldKey, Returned}

  // the classes of a reference: the classes of the objects, or unknown (any object). null adds no class.
  // exact: the objects are of the classes, otherwise of the classes or their subclasses (e.g., the declared class of
  // a field)
  // self: the reference is the receiver of the analyzed method
  // nullable: the reference may be null
  // params: the reference may be the receiver (-1) or an argument (0, 1, ...) of the analyzed method (in the strict
  // mode; for example, Container.add(Component) returns its argument, StringBuffer.append returns the receiver)
  // element: the class of the elements of an array (they are of the class or its subclasses)
  // fields: the reference may be the value of these fields of the receiver of the analyzed method (in the strict
  // mode; for example, EventObject.getSource returns the field source), in addition to the other objects
  private case class Ref(classes: Set[ClassType], unknown: Boolean, self: Boolean = false, exact: Boolean = true, nullable: Boolean = false,
                         params: Set[Int] = Set(), element: Option[ClassType] = None, fields: Set[FieldKey] = Set()):
    def join(o: Ref): Ref = Ref(classes ++ o.classes, unknown || o.unknown, self && o.self, exact && o.exact, nullable || o.nullable,
      params ++ o.params, if element == o.element then element else None, fields ++ o.fields)

  private enum Slot:
    case R(ref: Ref)
    // a primitive value, or the first slot of a value of category 2
    case Prim
    // the second slot of a value of category 2
    case Filler

  private val Unknown = Slot.R(Ref(Set(), true, nullable = true))
  private val Null = Slot.R(Ref(Set(), false, nullable = true))
  private val UnknownRef = Ref(Set(), true, nullable = true)
  private val NoRef = Ref(Set(), false)

  private def joinSlot(a: Slot, b: Slot): Slot = (a, b) match
    case (Slot.R(x), Slot.R(y)) => Slot.R(x.join(y))
    case (x, y) if x == y => x
    case _ => Unknown

  private case class State(stack: List[Slot], locals: Map[Int, Slot]):
    def join(o: State): Option[State] =
      if stack.size != o.stack.size then None
      else Some(State(stack.zip(o.stack).map(joinSlot), (locals.keySet ++ o.locals.keySet).map(k =>
        k -> ((locals.get(k), o.locals.get(k)) match
          case (Some(a), Some(b)) => joinSlot(a, b)
          case _ => Unknown)).toMap))

  // the analyzed method: the class of its receiver (exact: the receiver is of the class, otherwise of the class or
  // a subclass) and the classes of its arguments (None: no class)
  private case class Context(mth: Method, receiver: Option[ClassType], args: Option[Seq[Slot]], receiverExact: Boolean = true)

  private val MaxDepth = 6

  private val storeCache = mutable.HashMap[Method, Map[FieldKey, Set[Int]]]()
  private val storesInProgress = mutable.HashSet[Method]()

  // the fields of the receiver whose values the library method may return (in the strict mode; e.g., the getters
  // EventObject.getSource and AbstractButton.getIcon), when called on a receiver of the class
  def returnedFields(mth: Method, receiver: Option[ClassType], receiverExact: Boolean): Set[FieldKey] = synchronized:
    if mth.isStatic then Set()
    else try returned(mth, receiver, 0, receiverExact).fields catch case _: Exception => Set()

  // the fields of the receiver in which the library method stores its arguments (the indices of the arguments, the
  // first is 0), directly or through the methods and constructors that it calls on the receiver (e.g., the setters
  // AbstractButton.setIcon and the constructor of EventObject, which stores its argument in the field source)
  def parameterStores(mth: Method): Map[FieldKey, Set[Int]] = synchronized:
    if mth.isStatic then Map() else try stores(mth, 0) catch case _: Exception => Map()

  // the class of the objects in the static final field of a library class, as its static initializer stores them
  // (the analysis does not run the static initializers of library classes; e.g., Collections.EMPTY_LIST is a
  // Collections$EmptyList), and whether the field may be null. None if the class is not known.
  def staticFieldClass(declaringClass: ClassType, name: String, fieldType: ReferenceType): Option[(ClassType, Boolean)] = synchronized:
    val r = try staticStores(declaringClass, name, 0) catch case _: Exception => UnknownRef
    if r.unknown || r.classes.isEmpty || r.params.nonEmpty then None
    else commonClass(r.classes).filter(c => project.classHierarchy.isSubtypeOf(c, fieldType) && isConcrete(c)).map(c => (c, r.nullable))

  private def stores(mth: Method, depth: Int): Map[FieldKey, Set[Int]] =
    storeCache.get(mth) match
      case Some(r) => r
      case None if depth > MaxDepth || storesInProgress.contains(mth) || mth.body.isEmpty || mth.isNative => Map()
      case None =>
        storesInProgress += mth
        val result = mutable.HashMap[FieldKey, Set[Int]]()
        def add(k: FieldKey, ps: Set[Int]): Unit = if ps.nonEmpty then result(k) = result.getOrElse(k, Set()) ++ ps
        val cls = mth.classFile.thisType
        try
          analyze(Context(mth, Some(cls), None, receiverExact = false), depth, (inst, state) => inst match
            case f: PUTFIELD if f.fieldType.isReferenceType => state.stack match
              case Slot.R(v) :: Slot.R(r) :: _ if r.self => add((f.declaringClass, f.name), v.params.filter(_ >= 0))
              case _ => ()
            case i: MethodInvocationInstruction if !i.isInstanceOf[INVOKESTATIC] => receiverOf(i, state.stack) match
              case Some(Slot.R(r)) if r.self =>
                val target = (i, i.declaringClass) match
                  case (_: INVOKESPECIAL, ct: ClassType) => special(ct, i.name, i.methodDescriptor)
                  case _ => select(cls, i.name, i.methodDescriptor)
                val args = argumentsOf(i, state.stack)
                target.foreach(t => stores(t, depth + 1).foreach: (k, ps) =>
                  add(k, ps.flatMap(p => args.lift(p) match
                    case Some(Slot.R(a)) => a.params.filter(_ >= 0)
                    case _ => Set())))
              case _ => ()
            case _ => ())
        finally storesInProgress -= mth
        val r = result.toMap
        storeCache(mth) = r
        r

  private val returnCache = mutable.HashMap[(Method, Option[ClassType], Boolean), Ref]()
  private val constructorFieldCache = mutable.HashMap[(ClassType, ClassType, String), Ref]()
  private val staticFieldCache = mutable.HashMap[(ClassType, String), Ref]()
  private val inProgress = mutable.HashSet[(Method, Option[ClassType], Boolean)]()
  private val resultCache = mutable.HashMap[(Method, Option[ClassType], ReferenceType), Option[ClassType]]()
  private val objectCache = mutable.HashMap[(Method, Option[ClassType], Boolean, ReferenceType), Option[Returned]]()

  // what the library method returns, when called on a receiver of the class (receiverExact: the receiver is of the
  // class, otherwise of the class or a subclass), as returnedClass. None if the result is not known.
  def returnedObject(mth: Method, receiver: Option[ClassType], receiverExact: Boolean, resultType: ReferenceType): Option[Returned] = synchronized:
    val rcv = receiver.filter(_ => !mth.isStatic)
    objectCache.getOrElseUpdate((mth, rcv, receiverExact, resultType), {
      val r = try returned(mth, rcv, 0, receiverExact) catch case _: Exception => UnknownRef
      if r.unknown || (r.classes.isEmpty && r.params.isEmpty) then None
      else if r.classes.isEmpty then Some(Returned(None, r.params, r.nullable))
      else commonClass(r.classes).filter(c => project.classHierarchy.isSubtypeOf(c, resultType) && isConcrete(c))
        .map(c => Returned(Some(c), r.params, r.nullable))
    })

  // the class that the library method returns when called on a receiver of the class (None for static methods): the
  // only class, or the most specific superclass of the classes that is a subtype of the result type. None if the
  // classes are unknown or have no such superclass. The returned objects are of the class or of its subclasses.
  def returnedClass(mth: Method, receiver: Option[ClassType], resultType: ReferenceType): Option[ClassType] = synchronized:
    val rcv = receiver.filter(_ => !mth.isStatic)
    resultCache.getOrElseUpdate((mth, rcv, resultType), {
      val r0 = try returned(mth, rcv, 0) catch case _: Exception => UnknownRef
      // the receiver, as an object of its class
      val r = if r0.params.contains(-1) then r0.copy(classes = r0.classes ++ rcv) else r0
      if r.unknown || r.classes.isEmpty then None
      else commonClass(r.classes).filter(c => project.classHierarchy.isSubtypeOf(c, resultType) && isConcrete(c))
    })

  // the classes of the reference in the analyzed method (with the class of the receiver if it may be the receiver),
  // whether they are exact, and whether the reference may be an unknown object (or an argument of the method)
  private def classesOf(ctx: Context, r: Ref): (Set[ClassType], Boolean, Boolean) =
    val recv = r.params.contains(-1)
    (r.classes ++ (if recv then ctx.receiver else None), r.exact && (!recv || ctx.receiverExact),
      r.unknown || r.params.exists(_ >= 0) || (recv && ctx.receiver.isEmpty))

  // the result of a call: the receiver and arguments of the call for those of the called method
  private def substitute(result: Ref, receiver: Option[Slot], args: Seq[Slot]): Ref =
    def ref(s: Slot) = s match
      case Slot.R(r) => r
      case _ => UnknownRef
    // the fields of the receiver of the called method are fields of the receiver of the calling method if the call is
    // on its receiver
    val fields = receiver match
      case Some(Slot.R(r)) if r.self => result.fields
      case _ => Set()
    result.params.foldLeft(result.copy(params = Set(), self = false, fields = fields)): (acc, p) =>
      acc.join(if p == -1 then receiver.map(ref).getOrElse(UnknownRef) else args.lift(p).map(ref).getOrElse(UnknownRef))

  // the most specific common superclass of the classes
  private def commonClass(classes: Set[ClassType]): Option[ClassType] =
    val chains = classes.toSeq.map(superclasses)
    chains.head.find(c => c != ClassType.Object && chains.forall(_.contains(c)))

  // the class and its superclasses, the most specific first
  private def superclasses(c: ClassType): List[ClassType] =
    c :: project.classHierarchy.superclassType(c).map(superclasses).getOrElse(Nil)

  private def isConcrete(c: ClassType): Boolean = project.classFile(c).exists(cf => !cf.isInterfaceDeclaration)

  private def returned(mth: Method, receiver: Option[ClassType], depth: Int, receiverExact: Boolean = true): Ref =
    val key = (mth, receiver, receiverExact)
    returnCache.get(key) match
      case Some(r) => r
      case None if depth > MaxDepth || inProgress.contains(key) || mth.body.isEmpty || mth.isNative => UnknownRef
      case None =>
        inProgress += key
        val r = try
          var result = NoRef
          analyze(Context(mth, receiver, None, receiverExact), depth, (inst, state) => inst match
            case ARETURN => state.stack.head match
              case Slot.R(r) => result = result.join(r)
              case _ => result = UnknownRef
            case _ => ())
          result
        finally inProgress -= key
        returnCache(key) = r
        r

  // the method of the class (or a superclass, or a default method of an interface) that a virtual call selects
  private def select(cls: ClassType, name: String, desc: MethodDescriptor): Option[Method] =
    superclasses(cls).iterator.flatMap(project.classFile).flatMap(_.findMethod(name, desc)).find(m => !m.isAbstract)
      .orElse(project.classHierarchy.allSupertypes(cls, false).iterator.flatMap(project.classFile)
        .filter(_.isInterfaceDeclaration).flatMap(_.findMethod(name, desc)).find(m => !m.isAbstract && !m.isStatic))

  // whether a subclass of the class declares the method
  private def overridden(cls: ClassType, name: String, desc: MethodDescriptor): Boolean =
    project.classHierarchy.allSubclassTypes(cls, reflexive = false).exists(s => project.classFile(s).exists(_.findMethod(name, desc).exists(!_.isAbstract)))

  // the method that invokespecial calls: the method of the class, or of its superclasses
  private def special(cls: ClassType, name: String, desc: MethodDescriptor): Option[Method] =
    if name == "<init>" then project.classFile(cls).flatMap(_.findMethod(name, desc)) else select(cls, name, desc)

  // the receiver of the invocation: the operand below the arguments
  private def receiverOf(i: MethodInvocationInstruction, stack: List[Slot]): Option[Slot] =
    if i.isInstanceOf[INVOKESTATIC] then None else popOperands(stack, i.methodDescriptor.parametersCount).headOption

  // the arguments of the invocation, the first first
  private def argumentsOf(i: MethodInvocationInstruction, stack: List[Slot]): Seq[Slot] =
    var s = stack
    val args = (0 until i.methodDescriptor.parametersCount).map: _ =>
      val v = s.head
      s = if v == Slot.Filler then s.drop(2) else s.drop(1)
      if v == Slot.Filler then Slot.Prim else v
    args.reverse

  // the classes of the objects that the public and protected constructors of the class (all constructors of a class
  // that is not public) store in the field of the receiver (following the constructors and methods that they call on the receiver)
  private def constructorStores(cls: ClassType, declaringClass: ClassType, name: String, depth: Int): Ref =
    val key = (cls, declaringClass, name)
    constructorFieldCache.get(key) match
      case Some(r) => r
      case None if depth > MaxDepth => UnknownRef
      case None =>
        constructorFieldCache(key) = UnknownRef // a cycle is unknown
        // the constructors that other classes may call: those of a class that is not public are called by the classes
        // of its package (e.g., TreeMap$KeySet by TreeMap)
        val ctors = project.classFile(cls).toSeq.flatMap(cf => cf.methods.filter(m => m.isConstructor && m.body.isDefined &&
          (m.isPublic || m.isProtected || !cf.isPublic)))
        val r =
          if ctors.isEmpty then UnknownRef
          else
            val visited = mutable.HashSet[Context]()
            ctors.map(c => storesThrough(Context(c, Some(cls), None), declaringClass, name, depth + 1, visited)).reduce(_.join(_))
        constructorFieldCache(key) = r
        r

  // the classes of the objects that the method stores in the field of its receiver, and that the methods that it
  // calls on its receiver store
  private def storesThrough(ctx: Context, declaringClass: ClassType, name: String, depth: Int, visited: mutable.HashSet[Context]): Ref =
    if depth > MaxDepth || ctx.mth.body.isEmpty || ctx.mth.isNative then UnknownRef
    else if !visited.add(ctx) then NoRef
    else
      var result = NoRef
      analyze(ctx, depth, (inst, state) => inst match
        case f: PUTFIELD if f.declaringClass == declaringClass && f.name == name => state.stack match
          case Slot.R(v) :: Slot.R(r) :: _ if r.self => result = result.join(v)
          case _ :: Slot.R(r) :: _ if !r.self && !r.unknown && r.exact => ()
          case _ => result = UnknownRef
        case i: MethodInvocationInstruction if !i.isInstanceOf[INVOKESTATIC] => receiverOf(i, state.stack) match
          case Some(Slot.R(r)) if r.self =>
            val target = (i, i.declaringClass) match
              case (_: INVOKESPECIAL, ct: ClassType) => special(ct, i.name, i.methodDescriptor)
              case _ => select(ctx.receiver.get, i.name, i.methodDescriptor)
            target match
              case Some(t) => result = result.join(storesThrough(Context(t, ctx.receiver, Some(argumentsOf(i, state.stack))), declaringClass, name, depth + 1, visited))
              // a method that is not found does not store the field
              case None => ()
          case _ => ()
        case _ => ())
      result

  // the classes of the objects that the methods of the declaring class store in the static field
  private def staticStores(declaringClass: ClassType, name: String, depth: Int): Ref =
    val key = (declaringClass, name)
    staticFieldCache.get(key) match
      case Some(r) => r
      case None if depth > MaxDepth => UnknownRef
      case None =>
        staticFieldCache(key) = UnknownRef // a cycle is unknown
        val r = project.classFile(declaringClass) match
          case None => UnknownRef
          case Some(cf) =>
            cf.methods.toSeq.filter(m => m.body.isDefined && m.body.get.instructions.exists:
              case f: PUTSTATIC => f.declaringClass == declaringClass && f.name == name
              case _ => false).map: m =>
                var stored = NoRef
                analyze(Context(m, None, None), depth + 1, (inst, state) => inst match
                  case f: PUTSTATIC if f.declaringClass == declaringClass && f.name == name => state.stack.head match
                    case Slot.R(v) => stored = stored.join(v)
                    case _ => stored = UnknownRef
                  case _ => ())
                stored
            .foldLeft(NoRef)(_.join(_))
        staticFieldCache(key) = r
        r

  private def isFinalStatic(f: FieldReadAccess): Boolean =
    project.classFile(f.declaringClass).flatMap(_.findField(f.name, f.fieldType)).exists(fd => fd.isStatic && fd.isFinal)

  // whether the method stores the field (of any object)
  private def storesField(mth: Method, declaringClass: ClassType, name: String): Boolean =
    mth.body.exists(_.instructions.exists:
      case f: PUTFIELD => f.declaringClass == declaringClass && f.name == name
      case _ => false)

  // the data-flow analysis of the method: calls visit with each instruction and the state before it
  private def analyze(ctx: Context, depth: Int, visit: (Instruction, State) => Unit): Unit =
    val mth = ctx.mth
    val code = mth.body.get
    val initialLocals = mutable.HashMap[Int, Slot]()
    var lv = 0
    if !mth.isStatic then
      initialLocals(0) = Slot.R(Ref(Set(), false, self = true, params = Set(-1)))
      lv = 1
    mth.parameterTypes.zipWithIndex.foreach: (t, i) =>
      // a parameter adds no class unless the caller passes its classes: the methods that return an argument as it is
      // (e.g., Collections.unmodifiableList of an unmodifiable list) return a new object of the class otherwise, which
      // is the object of the view
      if t.isReferenceType then initialLocals(lv) = ctx.args.flatMap(_.lift(i)).getOrElse(if strict then Slot.R(Ref(Set(), false, params = Set(i))) else Null)
      else
        initialLocals(lv) = Slot.Prim
        if t.computationalType.category == Category2ComputationalTypeCategory then initialLocals(lv + 1) = Slot.Filler
      lv += (if t.computationalType.category == Category2ComputationalTypeCategory then 2 else 1)
    val states = mutable.HashMap[Int, State](0 -> State(List(), initialLocals.toMap))
    code.exceptionHandlers.foreach(h => states(h.handlerPC) = State(List(Unknown), Map()))
    val worklist = mutable.Queue[Int](0) ++ code.exceptionHandlers.map(_.handlerPC)
    var steps = 0
    while worklist.nonEmpty && steps < 20000 do
      steps += 1
      val pc = worklist.dequeue()
      val state = states(pc)
      val inst = code.instructions(pc)
      transfer(ctx, inst, state, depth) match
        case None => ()
        case Some(next) =>
          val successors =
            try inst.nextInstructions(pc, regularSuccessorsOnly = true)(using code, project.classHierarchy)
            catch case _: Exception => List()
          successors.foreach: s =>
            states.get(s) match
              case None => states(s) = next; worklist += s
              case Some(old) => old.join(next) match
                case Some(joined) if joined != old => states(s) = joined; worklist += s
                case _ => ()
    // the instructions are visited with the final states
    states.foreach((pc, state) => visit(code.instructions(pc), state))

  // the category of the i-th operand from the top
  private def category(stack: List[Slot])(i: Int): ComputationalTypeCategory =
    val s = popOperands(stack, i)
    if s.head == Slot.Filler then Category2ComputationalTypeCategory else Category1ComputationalTypeCategory

  private def popOperands(stack: List[Slot], n: Int): List[Slot] =
    var s = stack
    (0 until n).foreach(_ => s = if s.head == Slot.Filler then s.drop(2) else s.drop(1))
    s

  private def pushValue(t: org.opalj.br.Type, r: => Ref, stack: List[Slot]): List[Slot] =
    if t.isVoidType then stack
    else if t.isReferenceType then Slot.R(r) :: stack
    else if t.computationalType.category == Category2ComputationalTypeCategory then Slot.Filler :: Slot.Prim :: stack
    else Slot.Prim :: stack

  // the classes of the objects in the field of the object: what the constructors of its class store, otherwise the
  // declared class of the field (the objects are of the class or its subclasses), if it is a class
  private def fieldValue(ctx: Context, f: FieldReadAccess, obj: Option[Slot], depth: Int): Ref =
    val declared = f.fieldType match
      case ct: ClassType if project.classFile(ct).exists(!_.isInterfaceDeclaration) => Ref(Set(ct), false, exact = false, nullable = true)
      case org.opalj.br.ArrayType(ct: ClassType) => UnknownRef.copy(element = Some(ct))
      case _ => UnknownRef
    if strict then (f, obj) match
      case (_: GETSTATIC, _) if isFinalStatic(f) => staticStores(f.declaringClass, f.name, depth)
      case (_: GETFIELD, Some(Slot.R(r))) if r.self && f.fieldType.isReferenceType => declared.copy(fields = Set((f.declaringClass, f.name)))
      case _ => declared
    else (f, obj) match
      case (_: GETSTATIC, _) => staticStores(f.declaringClass, f.name, depth)
      // a field that the method stores (e.g., a field that caches the result, which the method returns): what the
      // method stores in it flows to the result, the field holds objects of the declared class otherwise
      case (_, Some(Slot.R(r))) if r.self && storesField(ctx.mth, f.declaringClass, f.name) => if declared.unknown then NoRef else declared
      case (_, Some(Slot.R(r))) if { val (cs, exact, unknown) = classesOf(ctx, r); !unknown && exact && cs.nonEmpty } =>
        val stored = classesOf(ctx, r)._1.toSeq.map(c => constructorStores(c, f.declaringClass, f.name, depth)).reduce(_.join(_))
        if stored.unknown || stored.classes.isEmpty then declared else stored
      case _ => declared

  private def transfer(ctx: Context, inst: Instruction, state: State, depth: Int): Option[State] =
    val State(stack, locals) = state
    inst match
      case n: NEW => Some(state.copy(stack = Slot.R(Ref(Set(n.classType), false)) :: stack))
      case ACONST_NULL => Some(state.copy(stack = Null :: stack))
      case _: CHECKCAST => Some(state)
      case l: LoadLocalVariableInstruction if l.computationalType == ComputationalTypeReference =>
        Some(state.copy(stack = locals.getOrElse(l.lvIndex, Unknown) :: stack))
      case s: StoreLocalVariableInstruction if s.computationalType == ComputationalTypeReference =>
        Some(State(stack.tail, locals + (s.lvIndex -> stack.head)))
      case s: StoreLocalVariableInstruction =>
        if s.computationalType.category == Category2ComputationalTypeCategory then
          Some(State(stack.drop(2), locals + (s.lvIndex -> Slot.Prim) + (s.lvIndex + 1 -> Slot.Filler)))
        else Some(State(stack.tail, locals + (s.lvIndex -> Slot.Prim)))
      case DUP => Some(state.copy(stack = stack.head :: stack))
      case DUP_X1 => val a :: b :: rest = stack: @unchecked; Some(state.copy(stack = a :: b :: a :: rest))
      case DUP_X2 => val a :: b :: c :: rest = stack: @unchecked; Some(state.copy(stack = a :: b :: c :: a :: rest))
      case DUP2 => val a :: b :: rest = stack: @unchecked; Some(state.copy(stack = a :: b :: a :: b :: rest))
      case DUP2_X1 => val a :: b :: c :: rest = stack: @unchecked; Some(state.copy(stack = a :: b :: c :: a :: b :: rest))
      case DUP2_X2 => val a :: b :: c :: d :: rest = stack: @unchecked; Some(state.copy(stack = a :: b :: c :: d :: a :: b :: rest))
      case SWAP => val a :: b :: rest = stack: @unchecked; Some(state.copy(stack = b :: a :: rest))
      case POP => Some(state.copy(stack = stack.tail))
      case POP2 => Some(state.copy(stack = stack.drop(2)))
      case f: FieldReadAccess =>
        val (obj, rest) = if f.isInstanceOf[GETFIELD] then (stack.headOption, stack.tail) else (None, stack)
        Some(state.copy(stack = pushValue(f.fieldType, fieldValue(ctx, f, obj, depth + 1), rest)))
      case i: MethodInvocationInstruction =>
        val receiver = receiverOf(i, stack)
        val args = argumentsOf(i, stack)
        val rest = popOperands(stack, i.methodDescriptor.parametersCount + (if receiver.isDefined then 1 else 0))
        def call(m: Method, rcv: Option[ClassType], exact: Boolean): Ref =
          // Object.clone returns a new object of the class of the receiver
          if m.classFile.thisType == ClassType.Object && m.name == "clone" then
            receiver match
              case Some(Slot.R(r)) =>
                val (cs, ex, unknown) = classesOf(ctx, r)
                if unknown || cs.isEmpty then UnknownRef else Ref(cs, false, exact = ex)
              case _ => UnknownRef
          else substitute(returned(m, rcv, depth + 1, exact), receiver, args)
        def result: Ref = (i, receiver) match
          case (_: INVOKESTATIC, _) => i.declaringClass match
            case ct: ClassType => project.classFile(ct).flatMap(_.findMethod(i.name, i.methodDescriptor)).map(call(_, None, true)).getOrElse(UnknownRef)
            case _ => UnknownRef
          case (_: INVOKESPECIAL, Some(Slot.R(r))) => i.declaringClass match
            case ct: ClassType =>
              val (cs, ex, unknown) = classesOf(ctx, r)
              val rcv = cs.headOption.filter(_ => cs.size == 1 && !unknown)
              special(ct, i.name, i.methodDescriptor).map(call(_, rcv, ex)).getOrElse(UnknownRef)
            case _ => UnknownRef
          case (_, Some(Slot.R(r))) =>
            val (cs, ex, unknown) = classesOf(ctx, r)
            if unknown || cs.isEmpty then UnknownRef
            else if ex then
              cs.toSeq.map(c => select(c, i.name, i.methodDescriptor).map(call(_, Some(c), true)).getOrElse(UnknownRef)).reduce(_.join(_))
            // objects of the classes or their subclasses: the method of the class, if no subclass overrides it
            else cs.toSeq.map(c => select(c, i.name, i.methodDescriptor).filter(_ => !overridden(c, i.name, i.methodDescriptor))
              .map(call(_, Some(c), false)).getOrElse(UnknownRef)).reduce(_.join(_))
          case _ => UnknownRef
        Some(state.copy(stack = pushValue(i.methodDescriptor.returnType, result, rest)))
      // the elements of an array of a class are of the class or its subclasses
      case AALOAD => stack match
        case _ :: Slot.R(r) :: rest => Some(state.copy(stack = Slot.R(r.element.filter(c => project.classFile(c).exists(!_.isInterfaceDeclaration))
          .map(c => Ref(Set(c), false, exact = false, nullable = true)).getOrElse(UnknownRef)) :: rest))
        case _ => Some(state.copy(stack = Unknown :: stack.drop(2)))
      case a: ANEWARRAY => a.componentType match
        case ct: ClassType => Some(state.copy(stack = Slot.R(UnknownRef.copy(element = Some(ct))) :: stack.tail))
        case _ => Some(state.copy(stack = Unknown :: stack.tail))
      case _ if inst.isReturnInstruction || inst == ATHROW => Some(state)
      case _ =>
        val popped = inst.numberOfPoppedOperands(category(stack))
        val rest = popOperands(stack, popped)
        val poppedSlots = stack.size - rest.size
        val pushedSlots = inst.stackSlotsChange + poppedSlots
        val pushed = inst.numberOfPushedOperands(category(stack))
        val newSlots: List[Slot] =
          if pushed == 1 && pushedSlots == 2 then List(Slot.Filler, Slot.Prim)
          else List.fill(pushedSlots)(if isReferenceProducing(inst) then Unknown else Slot.Prim)
        Some(state.copy(stack = newSlots ++ rest))

  // instructions that push references (other than the ones handled above)
  private def isReferenceProducing(inst: Instruction): Boolean = inst match
    case AALOAD | _: ANEWARRAY | _: MULTIANEWARRAY | _: NEWARRAY | _: LoadConstantInstruction[?] | _: INVOKEDYNAMIC => true
    case _ => false

object LibraryAllocations:
  // a field by its declaring class and name
  type FieldKey = (ClassType, String)

  // what a library method returns (in the strict mode): new objects of the class (or of its subclasses), the receiver
  // or arguments of the call (-1 for the receiver, 0, 1, ... for the arguments), or null
  case class Returned(cls: Option[ClassType], params: Set[Int], nullable: Boolean)

  private val cache = java.util.Collections.synchronizedMap(java.util.WeakHashMap[Project[URL], LibraryAllocations]())
  private val strictCache = java.util.Collections.synchronizedMap(java.util.WeakHashMap[Project[URL], LibraryAllocations]())

  // the classes of the views of the models (AbstractJDKModels)
  def of(project: Project[URL]): LibraryAllocations = cache.synchronized:
    Option(cache.get(project)).getOrElse:
      val a = LibraryAllocations(project, strict = false)
      cache.put(project, a)
      a

  // the classes of the results of the library methods without a model (AbstractInterpreter.Instance.unmodeledLibraryMethod)
  def strict(project: Project[URL]): LibraryAllocations = strictCache.synchronized:
    Option(strictCache.get(project)).getOrElse:
      val a = LibraryAllocations(project, strict = true)
      strictCache.put(project, a)
      a
