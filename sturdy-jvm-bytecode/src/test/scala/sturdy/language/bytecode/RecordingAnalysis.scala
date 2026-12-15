package sturdy.language.bytecode

import org.opalj.br.analyses.Project
import org.opalj.br.instructions.Instruction
import org.opalj.br.{ClassFile, Method}
import sturdy.data.JOptionC
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.analyses.AbstractInterpreter.Value as AValue
import sturdy.language.bytecode.generic.FixIn
import sturdy.values.{Join, given}
import sturdy.values.types.given

import java.net.URL
import scala.collection.immutable.ArraySeq
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

// The constant analysis, recording for every instruction of an application method (a method of a class that is not
// library code) the join of the abstract states (operand stack and local variables) in which the analysis evaluated
// it. CheckingInterpreter checks the states of a concrete run against the recorded states. Used by the soundness tests
// (NjrSoundnessTest, JDKModelsTest).

// the join of the abstract states in which the analysis evaluated an instruction.
// consistent is false if the analysis evaluated the instruction with operand stacks of different heights.
final class AbstractState(var stack: List[AValue], var locals: ArraySeq[AValue], var consistent: Boolean)

object AbstractState:
  private val joinValue: Join[AValue] =
    import AbstractInterpreter.given
    import sturdy.values.integer.given
    import sturdy.values.floating.given
    AbstractInterpreter.CombineValue

  def joinValues(vs1: Seq[AValue], vs2: Seq[AValue]): Seq[AValue] =
    vs1.lazyZip(vs2).map((v1, v2) => joinValue(v1, v2).get)

// the calls of library methods without a model or summary that the analysis evaluated, keyed by (kind, method):
// kind "resolved" for calls that the analysis resolved to a library method, "unknown receiver" for calls of a method of
// an unknown object (the method of the invoke instruction). Shared by the rounds of an analysis.
final class UnmodeledCalls:
  val calls: java.util.concurrent.ConcurrentHashMap[(String, String), java.util.concurrent.atomic.LongAdder] =
    java.util.concurrent.ConcurrentHashMap()
  def add(kind: String, method: String): Unit =
    calls.computeIfAbsent((kind, method), _ => java.util.concurrent.atomic.LongAdder()).increment()
  def toMap: Map[(String, String), Long] = calls.asScala.view.mapValues(_.sum()).toMap

object UnmodeledCalls:
  // e.g., java.lang.String.indexOf(int, int): int
  def show(cls: org.opalj.br.ReferenceType, name: String, d: org.opalj.br.MethodDescriptor): String =
    s"${cls.toJava}.$name(${d.parameterTypes.map(_.toJava).mkString(", ")}): ${d.returnType.toJava}"

class RecordingAnalysis(proj: Project[URL], initStore: Map[abstractions.Addr, AValue] = Map(), globalHeap: Boolean = true,
                        unmodeled: Option[UnmodeledCalls] = None)
  extends AbstractInterpreter.Instance(proj, initStore, globalHeap):

  override protected def unmodeledLibraryCall(site: abstractions.Site, mth: Method): Unit =
    unmodeled.foreach(_.add("resolved", UnmodeledCalls.show(mth.classFile.thisType, mth.name, mth.descriptor)))

  override protected def unknownReceiverCall(site: abstractions.Site, staticMethod: abstractions.StaticMethodDeclaration): Unit =
    unmodeled.foreach(_.add("unknown receiver", UnmodeledCalls.show(staticMethod.declaringClass, staticMethod.name, staticMethod.descriptor)))
  override def contentsMadeUnknown(cause: String, containers: Set[AbstractInterpreter.AbstractObject]): Unit =
    unmodeled.foreach(_.add("contents unknown", cause))

  val states: java.util.IdentityHashMap[Method, mutable.HashMap[Int, AbstractState]] = java.util.IdentityHashMap()

  // With Opts.cacheAcrossRounds, the rounds share the fixpoint cache, so the final round does not evaluate the
  // instructions of reused cache entries. The states are then recorded per computation of a fixpoint node (the
  // states of the instructions it evaluates itself) and joined per cache entry; when the analysis removes a cache
  // entry between rounds, its states are removed as well. The recorded states are the join of the states of the
  // cache entries at the end (finishRecording), which are those that the final round would compute.
  private type Log = java.util.IdentityHashMap[Method, mutable.HashMap[Int, AbstractState]]
  private val logging = globalHeap && sturdy.util.Opts.cacheAcrossRounds
  private val logs: mutable.HashMap[(FixIn, Any), Log] = mutable.HashMap()
  private var current: Log = states

  override def enterMethod_open(pc: Int, mth: Method)(using Fixed): Unit =
    if !logging then super.enterMethod_open(pc, mth)
    else
      val dom = FixIn.Jump(pc, mth, invocationContext)
      val key = (dom, effectStack.getInState(dom))
      val saved = current
      current = java.util.IdentityHashMap()
      try super.enterMethod_open(pc, mth)
      finally
        val log = current
        current = saved
        logs.get(key) match
          case None => logs(key) = log
          case Some(old) => mergeLog(old, log)

  override protected def cacheEntryRemoved(dom: FixIn, in: Any): Unit =
    if logging then logs.remove((dom, in))

  override def roundsFinished(): Unit = finishRecording()

  private def finishRecording(): Unit =
    if logging then
      logs.valuesIterator.foreach(mergeLog(states, _))
      logs.clear()

  private def mergeLog(into: Log, log: Log): Unit =
    log.forEach: (mth, pcs) =>
      val target = into.computeIfAbsent(mth, _ => mutable.HashMap())
      for (pc, s) <- pcs do recordState(target, pc, s.stack, s.locals, s.consistent)

  private def recordState(pcs: mutable.HashMap[Int, AbstractState], pc: Int, operands: List[AValue], locals: ArraySeq[AValue], consistent: Boolean): Unit =
    pcs.get(pc) match
      case None => pcs += pc -> AbstractState(operands, locals, consistent)
      case Some(s) =>
        if !consistent || s.stack.size != operands.size || s.locals.size != locals.size then s.consistent = false
        else
          s.stack = AbstractState.joinValues(s.stack, operands).toList
          s.locals = ArraySeq.from(AbstractState.joinValues(s.locals, locals))

  private val isApplication: java.util.IdentityHashMap[ClassFile, java.lang.Boolean] = java.util.IdentityHashMap()

  def isApplicationMethod(mth: Method): Boolean =
    isApplication.computeIfAbsent(mth.classFile, cf => !project.isLibraryType(cf.thisType))

  override def eval(inst: Instruction, mth: Method, pc: Int)(using Fixed): Unit =
    if mth != null && isApplicationMethod(mth) then record(mth, pc)
    super.eval(inst, mth, pc)

  private def record(mth: Method, pc: Int): Unit =
    val operands = stack.peekN(stack.frameSize) match
      case JOptionC.Some(vs) => vs
      case _ => List()
    val locals = Option(frame.getVars).getOrElse(ArraySeq.empty[AValue])
    val pcs = current.computeIfAbsent(mth, _ => mutable.HashMap())
    recordState(pcs, pc, operands, locals, true)
