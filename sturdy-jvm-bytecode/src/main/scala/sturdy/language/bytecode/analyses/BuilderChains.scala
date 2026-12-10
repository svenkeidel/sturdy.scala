package sturdy.language.bytecode.analyses

import org.opalj.br.{Category1ComputationalTypeCategory, ClassHierarchy, ClassType, Method}
import org.opalj.br.instructions.*

import scala.collection.concurrent.TrieMap

// The appends to string builders whose receiver is the only reference to the builder (see AbstractJDKModels): the
// builder was allocated in the same basic block (`new StringBuilder(...)`, whose copy on the operand stack only
// served as the receiver of the constructor) and the reference was only passed along the operand stack from one
// append to the next, i.e., it was not stored, duplicated, passed to another method or kept across a jump. This is the
// shape of the chains that javac emits for string concatenation, and that OPAL emits when it rewrites the
// invokedynamic instructions of StringConcatFactory (`new StringBuilder().append(a).append(b).toString()`).
//
// No other reference to the builder exists when such an append runs, so no other version of the abstract builder
// describes the concrete builder that it changes: the append only creates the version that it returns.
object BuilderChains:
  private val builderTypes = Set(ClassType("java/lang/StringBuilder"), ClassType("java/lang/StringBuffer"))

  private val cache = TrieMap[Method, Set[Int]]()

  // the program counters of the appends of the method whose receiver is the only reference to the builder
  def linearAppends(m: Method, classHierarchy: ClassHierarchy): Set[Int] =
    cache.getOrElseUpdate(m, m.body.map(_ => compute(m, classHierarchy)).getOrElse(Set()))

  private def isBuilderCall(i: MethodInvocationInstruction, name: String): Boolean =
    i.name == name && builderTypes.exists(_ == i.declaringClass)

  private def compute(m: Method, classHierarchy: ClassHierarchy): Set[Int] =
    val code = m.body.get
    // the starts of the straight-line regions: join points, exception handlers, the targets of jumps and the
    // instructions after jumps (the regular successors of an instruction are not only the next instruction)
    val starts = scala.collection.mutable.Set[Int]()
    // OPAL fails for code that ends with a jsr (see AbstractInterpreter.Instance.endsBlockBefore): every
    // instruction starts a region
    try code.cfJoins.foreach(starts += _)
    catch case _: ArrayIndexOutOfBoundsException => code.programCounters.foreach(starts += _)
    code.exceptionHandlers.foreach(h => starts += h.handlerPC)
    code.iterate: (pc, inst) =>
      val next = inst.indexOfNextInstruction(pc)(using code)
      val successors = inst.nextInstructions(pc, true)(using code, classHierarchy)
      if successors != List(next) then
        successors.foreach(starts += _)
        starts += next
    val linear = Set.newBuilder[Int]
    // the operand stack of the basic block, top first: the allocation (pc of the `new`) whose builder a slot refers
    // to, None for other values and the values on the stack at the start of the block
    var stack: List[Option[Int]] = Nil
    // the number of references on the operand stack to the builder of an allocation, and whether one escaped
    val refs = scala.collection.mutable.Map[Int, Int]()
    val escaped = scala.collection.mutable.Set[Int]()
    def pop(): Option[Int] = stack match
      case h :: t => stack = t; h
      case Nil => None
    def popAll(n: Int): Seq[Option[Int]] = (0 until n).map(_ => pop())
    def escape(slots: Iterable[Option[Int]]): Unit = slots.flatten.foreach(escaped += _)
    def push(slot: Option[Int]): Unit = stack = slot :: stack
    def reset(): Unit = { escape(stack); stack = Nil }
    val category1: Int => org.opalj.br.ComputationalTypeCategory = _ => Category1ComputationalTypeCategory
    code.iterate: (pc, inst) =>
      if starts.contains(pc) then reset()
      inst match
        case NEW(ct) if builderTypes.contains(ct) =>
          refs(pc) = 1
          escaped -= pc
          push(Some(pc))
        case DUP =>
          val top = pop()
          top.foreach(a => refs(a) = refs(a) + 1)
          push(top); push(top)
        case POP =>
          pop().foreach(a => refs(a) = refs(a) - 1)
        case i: INVOKESPECIAL if i.name == "<init>" && builderTypes.contains(i.declaringClass) =>
          escape(popAll(i.methodDescriptor.parametersCount))
          pop().foreach(a => refs(a) = refs(a) - 1)
        case i: INVOKEVIRTUAL if isBuilderCall(i, "append") =>
          escape(popAll(i.methodDescriptor.parametersCount))
          val receiver = pop()
          receiver.foreach(a => if refs(a) == 1 && !escaped(a) then linear += pc)
          // the append returns the receiver
          push(receiver)
        case i: INVOKEVIRTUAL if isBuilderCall(i, "toString") || isBuilderCall(i, "length") =>
          pop().foreach(a => refs(a) = refs(a) - 1)
          push(None)
        // the stack management instructions that move values below the top, and values of category 2
        case DUP_X1 | DUP_X2 | DUP2 | DUP2_X1 | DUP2_X2 | SWAP | POP2 =>
          reset()
        case _ =>
          escape(popAll(inst.numberOfPoppedOperands(category1)))
          (0 until inst.numberOfPushedOperands(category1)).foreach(_ => push(None))
    linear.result()
