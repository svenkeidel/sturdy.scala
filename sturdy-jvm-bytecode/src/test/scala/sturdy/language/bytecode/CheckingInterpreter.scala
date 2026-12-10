package sturdy.language.bytecode

import org.opalj.br.analyses.Project
import org.opalj.br.instructions.Instruction
import org.opalj.br.{ClassType, Method}
import sturdy.Soundness
import sturdy.data.JOptionC
import sturdy.language.bytecode.abstractions.{Addr, Site}
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.analyses.AbstractInterpreter.Value as AValue
import sturdy.language.bytecode.concrete.ConcreteInterpreter
import sturdy.language.bytecode.concrete.ConcreteInterpreter.Value as CValue
import sturdy.language.bytecode.ValuePrinting.*


import java.net.URL
import scala.collection.mutable

// The concrete interpreter, checking before every instruction of an application method that the concrete state is
// described by the abstract state that a RecordingAnalysis recorded for the instruction:
//   - the analysis reached the instruction,
//   - the operand stacks have the same height and every concrete operand and local variable is in the concretization
//     of the abstract one (AbstractInterpreterSoundness.valueSoundness).
// The violations are collected per instruction and kind; violations under callbacks (while a library method is on the
// concrete call stack) are marked. Used by the soundness tests (NjrSoundnessTest, JDKModelsTest).

enum ViolationKind:
  // the analysis did not evaluate the instruction
  case Unreached
  // the operand stacks have different heights, or the analysis evaluated the instruction with different heights
  case StackHeight
  case Operand(index: Int)
  case Local(index: Int)
  // the outcome of main
  case Outcome

// a violation of soundness. underCallback: the instruction ran while a library method was on the call stack.
// callbacksBefore: whether library code had called application code before
case class Violation(kind: ViolationKind, method: String, pc: Int, instruction: String, underCallback: Boolean,
                     callbacksBefore: Boolean, detail: String):
  def kindLabel: String = kind match
    case ViolationKind.Unreached => "unreached"
    case ViolationKind.StackHeight => "stack height"
    case ViolationKind.Operand(_) => "operand"
    case ViolationKind.Local(_) => "local"
    case ViolationKind.Outcome => "outcome"

class CheckingInterpreter(proj: Project[URL], analysis: RecordingAnalysis) extends ConcreteInterpreter.Instance(proj, Map()):
  private given Soundness[CValue, AValue] = AbstractInterpreterSoundness.valueSoundness(using this)
  // the number of library methods on the call stack
  private var libraryFrames = 0
  // the number of calls of application methods by library methods
  var callbacks = 0
  // the number of checked executions of instructions, the checked instructions, and the ones under callbacks
  var checkedExecutions = 0L
  val checkedInstructions: mutable.Set[(Method, Int)] = mutable.Set()
  var checkedUnderCallback = 0L

  // records the executions of the reflective calls of the application (see NjrReflection)
  var reflection: Option[NjrReflection.Recorder] = None

  // the violations per instruction and kind (the first one, and the number of occurrences)
  val violations: mutable.LinkedHashMap[(Method, Int, ViolationKind), (Violation, Long)] = mutable.LinkedHashMap()

  override def invoke(mth: Method, args: Seq[CValue])(using site: Site)(using Fixed): CValue =
    val library = !analysis.isApplicationMethod(mth)
    if library then libraryFrames += 1
    else if libraryFrames > 0 then callbacks += 1
    if library && libraryFrames == 1 then site match
      case Site.Instruction(caller, pc) if analysis.isApplicationMethod(caller) => reflection.foreach(_.recordCall(this, caller, pc, mth, args))
      case _ => ()
    try
      val result = super.invoke(mth, args)
      if library && libraryFrames == 1 then site match
        case Site.Instruction(caller, pc) if analysis.isApplicationMethod(caller) =>
          checkLibraryResult(caller, pc, mth, result)
          reflection.foreach(_.recordResult(this, caller, pc, mth, result))
        case _ => ()
      result
    finally if library then libraryFrames -= 1

  // library methods that return objects of classes of the application (or arrays of them), while the analysis only
  // knows that they return an unknown value: (method of the invoke instruction, invoked method) -> number of calls
  val unknownApplicationResults: mutable.Map[(String, String), Long] = mutable.Map()

  // objects of classes of the application, whose methods the analysis does not analyze if it does not know the object
  private def isApplicationObject(v: CValue): Boolean = v match
    case CValue.ReferenceValue(ConcreteInterpreter.RefValue.Object(_, cls, _)) => !project.isLibraryType(cls.thisType)
    case _ => false

  // whether the value is an object of the application, or an array that contains one
  private def carriesApplicationObject(v: CValue): Boolean = isApplicationObject(v) || (v match
    case CValue.ReferenceValue(ConcreteInterpreter.RefValue.Array(_, elements, _, _)) =>
      elements.iterator.take(1000).exists(addr => store.read(addr) match
        case JOptionC.Some(e) => isApplicationObject(e)
        case _ => false)
    case _ => false)

  private def checkLibraryResult(caller: Method, pc: Int, mth: Method, result: CValue): Unit =
    if carriesApplicationObject(result) then
      val body = caller.body.get
      val inst = body.instructions(pc)
      val next = inst.indexOfNextInstruction(pc)(using body)
      val abstractResult = Option(analysis.states.get(caller)).flatMap(_.get(next)).flatMap(_.stack.headOption)
      val unknown = abstractResult.forall:
        case AValue.TopValue => true
        case AValue.ReferenceValue(r) => r.unknown
        case _ => false
      if unknown then
        val declared = inst match
          case i: org.opalj.br.instructions.MethodInvocationInstruction => s"${i.declaringClass.toJava}.${i.name}${i.methodDescriptor.toJVMDescriptor}"
          case i => i.toString
        val key = (declared, s"${mth.classFile.thisType.toJava}.${mth.name}${mth.descriptor.toJVMDescriptor} <${receiverKind(caller, pc, inst)}>")
        unknownApplicationResults(key) = unknownApplicationResults.getOrElse(key, 0L) + 1

  // the instruction that pushed the operand at the given depth below the top of the stack at pc, found by scanning
  // backwards in straight-line code (through local variables and casts)
  private def producer(mth: Method, pc0: Int, depth0: Int): String =
    import org.opalj.br.instructions.*
    val body = mth.body.get
    val joins = body.cfJoins
    var pc = pc0
    var depth = depth0
    var local = -1
    var steps = 0
    while steps < 200 do
      steps += 1
      if joins.contains(pc) && pc != pc0 then return if local >= 0 then s"local $local (join)" else "join"
      val prev = body.pcOfPreviousInstruction(pc)
      if prev < 0 then return if local >= 0 then (if local < mth.descriptor.parametersCount + (if mth.isStatic then 0 else 1) then "parameter" else s"local $local") else "start"
      pc = prev
      val inst = body.instructions(pc)
      if local >= 0 then
        inst match
          case st: StoreLocalVariableInstruction if st.lvIndex == local => local = -1; depth = 0
          case _ => ()
      else
        val pushed = inst.numberOfPushedOperands(_ => org.opalj.br.Category1ComputationalTypeCategory)
        val popped = inst.numberOfPoppedOperands(_ => org.opalj.br.Category1ComputationalTypeCategory)
        if depth < pushed then inst match
          case ld: LoadLocalVariableInstruction => local = ld.lvIndex
          case _: CHECKCAST => depth = 0
          case f: GETFIELD => return s"getfield ${f.declaringClass.simpleName}.${f.name}"
          case f: GETSTATIC => return s"getstatic ${f.declaringClass.simpleName}.${f.name}"
          case m: MethodInvocationInstruction => return s"invoke ${m.declaringClass.toJava}.${m.name}"
          case DUP | DUP_X1 | DUP_X2 => depth = 0
          case other => return other.mnemonic
        else depth = depth - pushed + popped
    "far"

  // the kind of the abstract receiver of a library call whose result the analysis does not know (for the report)
  private def receiverKind(caller: Method, pc: Int, inst: Instruction): String = inst match
    case i: org.opalj.br.instructions.MethodInvocationInstruction if !i.isInstanceOf[org.opalj.br.instructions.INVOKESTATIC] =>
      val receiver = Option(analysis.states.get(caller)).flatMap(_.get(pc)).flatMap(_.stack.lift(i.methodDescriptor.parametersCount))
      receiver match
        case Some(AValue.ReferenceValue(r)) =>
          def kind(o: AbstractInterpreter.AbstractObject): String = o match
            case _: AbstractInterpreter.AbstractCollection | _: AbstractInterpreter.AbstractMap => "container"
            case _ if o.oid.addrs.exists { case Addr.Object(Site.LibraryView(k, _)) => true; case _ => false } =>
              o.oid.addrs.collectFirst { case Addr.Object(Site.LibraryView(k, _)) => s"view ${k.toString.takeWhile(_ != '(')}" }.get
            case _ => s"object ${o.cls.thisType.simpleName}"
          val kinds = (r.objects.toSeq.map(kind) ++ Option.when(r.unknown)("unknown") ++ Option.when(r.arrays.nonEmpty)("array")).distinct.sorted
          val k = if kinds.isEmpty then "null" else kinds.mkString("+")
          if r.unknown then s"$k from ${producer(caller, pc, i.methodDescriptor.parametersCount)}" else k
        case Some(v) => "non-reference"
        case None => "no state"
    case _ => "static"

  override def eval(inst: Instruction, mth: Method, pc: Int)(using Fixed): Unit =
    if mth != null && analysis.isApplicationMethod(mth) then check(inst, mth, pc)
    super.eval(inst, mth, pc)

  private def violation(kind: ViolationKind, inst: Instruction, mth: Method, pc: Int, detail: => String): Unit =
    val key = (mth, pc, kind)
    violations.get(key) match
      case Some((v, n)) => violations(key) = (v, n + 1)
      case None =>
        val v = Violation(kind, s"${mth.classFile.thisType.toJava}.${mth.name}${mth.descriptor.toJVMDescriptor}", pc,
          inst.toString.take(80), libraryFrames > 0, callbacks > 0, detail)
        violations(key) = (v, 1)

  private def check(inst: Instruction, mth: Method, pc: Int): Unit =
    checkedExecutions += 1
    if libraryFrames > 0 then checkedUnderCallback += 1
    checkedInstructions += ((mth, pc))
    val state = Option(analysis.states.get(mth)).flatMap(_.get(pc))
    state match
      case None => violation(ViolationKind.Unreached, inst, mth, pc, "the analysis did not reach the instruction")
      case Some(a) =>
        val operands = stack.peekN(stack.frameSize) match
          case JOptionC.Some(vs) => vs
          case _ => List()
        val locals = frame.getVars
        if !a.consistent then
          violation(ViolationKind.StackHeight, inst, mth, pc, "the analysis evaluated the instruction with operand stacks of different heights")
        else if operands.size != a.stack.size then
          violation(ViolationKind.StackHeight, inst, mth, pc, s"concrete stack height ${operands.size}, abstract ${a.stack.size}")
        else
          operands.lazyZip(a.stack).zipWithIndex.foreach:
            case ((c, av), i) => if Soundness.isSound(c, av).isNotSound then
              violation(ViolationKind.Operand(i), inst, mth, pc, s"operand $i: concrete ${showConcrete(this, c)}, abstract ${showAbstract(av)}")
          locals.lazyZip(a.locals).zipWithIndex.foreach:
            case ((c, av), i) => if Soundness.isSound(c, av).isNotSound then
              violation(ViolationKind.Local(i), inst, mth, pc, s"local $i: concrete ${showConcrete(this, c)}, abstract ${showAbstract(av)}")

// printing of concrete and abstract values in the reports of violations
object ValuePrinting:
  def showConcrete(interp: ConcreteInterpreter.Instance, c: CValue): String = c match
    case CValue.ReferenceValue(ConcreteInterpreter.RefValue.Object((site, n), cls, _)) =>
      val content = if cls.thisType == ClassType.String then
        try s" \"${String.valueOf(interp.jdkModels.hostString(c)).take(40)}\"" catch case _: Throwable => ""
      else ""
      s"${cls.thisType.toJava}$content@${showSite(site)}#$n"
    case CValue.ReferenceValue(ConcreteInterpreter.RefValue.Array((site, n), _, arrayType, size)) =>
      s"${arrayType.toJava}[$size]@${showSite(site)}#$n"
    case _ => c.toString

  def showSite(site: Site): String = site match
    case Site.Instruction(mth, pc) => s"${mth.classFile.thisType.toJava}.${mth.name}:$pc"
    case s => s.toString

  def showAbstract(a: AValue): String = a match
    case AValue.ReferenceValue(r) =>
      val parts = r.objects.toSeq.map(o => s"${o.cls.thisType.toJava}@${o.oid.addrs.map(showAddr).toSeq.sorted.mkString(",")}").sorted ++
        r.arrays.toSeq.map(arr => s"${arr.arrayType.toJava}[${arr.length}]@${arr.aid.addrs.map(showAddr).toSeq.sorted.mkString(",")}").sorted ++
        (if r.maybeNull then Seq("null") else Seq()) ++ (if r.unknown then Seq("?") else Seq())
      parts.mkString("{", ", ", "}")
    case _ => a.toString

  private def showAddr(a: Addr): String = a match
    case Addr.Object(site) => showSite(site)
    case Addr.Array(site) => showSite(site)
    case a => a.toString
