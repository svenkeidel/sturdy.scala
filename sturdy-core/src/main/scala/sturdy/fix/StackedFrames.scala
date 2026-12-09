package sturdy.fix

import org.eclipse.collections.api.factory.Maps
import org.eclipse.collections.api.map.MutableMap
import sturdy.data.{*,given}
import sturdy.effect.EffectStack
import sturdy.effect.RecurrentCall
import sturdy.effect.SturdyThrowable
import sturdy.effect.{CombineTrySturdy, TrySturdy}
import sturdy.util.{LinearStateOperationCounter, Profiler}
import sturdy.values.Finite
import sturdy.values.{Changed, Join, MaybeChanged, Unchanged, Widen}

import scala.collection.mutable
import scala.util.Failure
import scala.util.Success
import scala.util.Try

/** This class implements the central Stack data structure for computing fixpoints in Sturdy.
 *  The function to be fixed has purified type `f: (Dom, In) => (Codom, Out)`.
 *  The stack is intended to be used by iteration strategies, which push and pop calls to the stack and
 *  invoke `repeatUntilStable` to compute fixpoints.
 *
 *  Terminology:
 *   - Call: a call of function `f(dom,in)` identified by its input value `Dom` and input state `In`. Type `Dom` must be finite.
 *   - Context: a finite abstraction of input states, denoted `Ctx`.
 *   - Frame: a Call whose input state is abstracted to a context yielding `(Dom,Ctx)`, which is finite.
 *   - FrameInfo: information associated with a frame, including its input state
 *
 *   Big-step fixpoint algorithms must identify and prevent recurrent calls to interrupt unbounded recursion.
 *   Recurrent calls occur when pushing to the stack:
 *   - Recurrent calls: A call `f(dom,in)` is recurrent if `fr = Frame(dom,context(in))` already exists on the stack and
 *     `fr.in >= in`, that is, we have seen a call with the same `dom`, same context, and a larger `fr.in` before.
 *   - Co-recurrent calls: When `f(dom,in)` is a recurrent call due to frame `fr = Frame(dom,context(in))` on the stack,
 *     then `f(dom,fr.in)` is the co-recurrent call belonging to `f(from,in)`.
 *   - Semi-recurrent calls: A call `f(dom,in)` is semi-recurrent if `fr = Frame(dom,context(in))` is on the stack but
 *     `fr.in < in`, that is, the current input `in` is larger than the previous `fr.in`.
 *
 *   The soundness of this stack with the iteration strategies is proven in
 *   `sturdy-fixpoint-lean/MonotoneFixpoint/StackedFrames.lean` (`MF.Frames.run_sound`).
 */
final class StackedFrames[Dom, Codom, Ctx, In, Out]
    (val state: StateT[In, Out])
    (contextual: Contextual[Ctx, Dom, Codom], readPriorOutput: Boolean, onlyWriteInCacheWhenRecurrent: Boolean)
    (using Finite[Dom], Finite[Ctx], Join[Codom], Widen[Codom])
  extends Stack[Dom, Codom, In, Out]:

  /** Set of active calls identified by their context and their stack position.
   * Each call can only be active once since a second invocation triggers a recurrent call.
   */
  private val stack: mutable.Map[Frame[Dom, Ctx], FrameInstanceInfo] = mutable.Map.empty
  private var stackHeight: Int = 0

  /** Cache of the inputs of previously executed stack frames.
   */
  private val inCache: mutable.Map[Frame[Dom, Ctx], state.In] = mutable.Map.empty

  /** Cache of the outputs of previously executed co-recurrent stack frames. */
  private val outCache: mutable.Map[Frame[Dom, Ctx], OutCacheEntry] = mutable.Map.empty

  override def getCache: Map[Dom, TrySturdy[Codom]] = outCache.groupBy(_._1._1).view.mapValues { m =>
    m.values.map(_.result).reduce((r1,r2) => Join(r1,r2).get)
  }.toMap

  case class OutCacheEntry(result: TrySturdy[Codom], out: state.Out, var stability: Stability):
    def isStable: Boolean = stability eq Stability.Stable
    def setStable(): Unit = this.stability = Stability.Stable
    def setUnstable(): Unit = this.stability = Stability.Unstable

  enum Stability:
    case Stable
    case Unstable

  /** Number of times the out-cache entry of a frame grew. Several instances of the same frame (with different in-states)
   *  can be active and share one out-cache entry, so an instance must not conclude from an unchanged entry that its
   *  recurrent calls were answered correctly if the entry was changed by another instance in between. */
  private val outVersion: mutable.Map[Frame[Dom, Ctx], Int] = mutable.Map.empty
  /** The version of the out-cache entry of its frame when an active frame instance (identified by its stack height) was pushed. */
  private val instanceVersion: mutable.Map[Int, Int] = mutable.Map.empty
  /** Number of times the in-cache entry of a frame changed. A frame instance runs with the in-state of the in-cache when
   *  it is pushed; if the in-cache grows while the instance is active (by a nested instance of the same frame), the
   *  result of the instance does not justify the out-cache entry for the grown in-state, so it may not mark it stable. */
  private val inVersion: mutable.Map[Frame[Dom, Ctx], Int] = mutable.Map.empty
  /** The version of the in-cache entry of its frame when an active frame instance (by stack height) was pushed. */
  private val instanceInVersion: mutable.Map[Int, Int] = mutable.Map.empty

  /** The heights of the active frame instances whose result is tainted: a frame called from them popped unstable (or
   *  tainted), and was not analyzed again right away. Their results were not justified (recurrent calls were answered
   *  with too small results), so they may not mark their out-cache entry stable (`looping` in the Lean formalization). */
  private val tainted: mutable.Set[Int] = mutable.BitSet()
  /** For an active frame instance (by stack height), the frame called from it that popped last if it popped unstable or
   *  tainted. If the next push above the instance analyzes the same frame again (`iterate`), the earlier result is
   *  discarded and does not taint the instance; any other push taints it. */
  private val pendingTaint: mutable.Map[Int, Frame[Dom, Ctx]] = mutable.Map.empty

  inline private def currentVersion(frame: Frame[Dom, Ctx]): Int = outVersion.getOrElse(frame, 0)
  inline private def bumpVersion(frame: Frame[Dom, Ctx]): Unit = outVersion(frame) = currentVersion(frame) + 1
  inline private def currentInVersion(frame: Frame[Dom, Ctx]): Int = inVersion.getOrElse(frame, 0)
  inline private def putInCache(frame: Frame[Dom, Ctx], in: state.In): Unit =
    inCache.put(frame, in)
    inVersion(frame) = currentInVersion(frame) + 1

  /** Registers the frame instance pushed at the current stack height. */
  inline private def startInstance(frame: Frame[Dom, Ctx]): Unit =
    instanceVersion(stackHeight) = currentVersion(frame)
    instanceInVersion(stackHeight) = currentInVersion(frame)
    tainted -= stackHeight
    pendingTaint.remove(stackHeight)

  /** Set of _active_ stack frames that have recurred.
   *  When a stack frame becomes inactive, it is also removed from this set.
   */
  private val corecurrentCalls: mutable.Set[Int] = mutable.BitSet()
  def hasRecurrentCalls: Boolean = corecurrentCalls.nonEmpty

  override def toString: String = stack.keys.toString

  /** Current height of the stack. */
  def height: Int = stackHeight //stack.size()

  def stackHeightIndent: String = "  " * (height)
  def stackHeightMinusOneIndent: String = "  " * (height - 1)

  inline private def dropFrame(frame: Frame[Dom, Ctx], id: Int): Boolean = {
    val info = stack.getOrElse(frame, throw new MatchError(stack))
    val isEmpty = info.popAndGetIsEmpty(id)
    if (isEmpty)
      stack.remove(frame)
    isEmpty
  }

  /** Pushes a frame on top of the stack and detects if the frame is recurrent.
   *
   *  If the frame is not recurrent, yields None.
   *  If the frame is recurrent and has not been previously executed, throws a `RecurrentCall` exception.
   *  If the frame is recurrent and has been previously executed, yields the previous result.
   */
  def push(dom: Dom, in: state.In, currentOut: state.Out, iterate: Boolean): PushResult =
    if (Thread.currentThread().isInterrupted)
      throw new InterruptedException

    val ctx = contextual.getCurrentContext
    val frame = Frame(dom, ctx)
    if (stackHeight > 0)
      pendingTaint.remove(stackHeight - 1).foreach { previous =>
        // the call that popped unstable is analyzed again, or the enclosing frame continues with its result
        if (!(iterate && previous == frame))
          tainted += stackHeight - 1
      }
    stack.get(frame) match
      case None =>
        // call is not recurrent
        // load input state based on previous calls with the same context
        val MaybeChanged(loadedIn, inHasChanged) = loadStateFromInCache(frame, in)
        val outEntry = outCache.get(frame)

        if (readPriorOutput && !inHasChanged) {
          val outEntry = outCache.get(frame)
          if (outEntry.exists(_.isStable)) {
            // previous input subsumes current input and previous result still stable => return previous result
            val OutCacheEntry(result, out, _) = outEntry.get
            if (Fixpoint.DEBUG)
              println(s"${stackHeightIndent}READ PRIOR OUTPUT $frame:$loadedIn <- $result:$out")
            return PushResult.Skip(result, Some(out))
          }
        }

        if (inHasChanged) {
          val outEntry = outCache.get(frame)
          outEntry.foreach(_.setUnstable())
        }

        // push call to stack
        val info = new FrameInstanceInfo(stackHeight)
        stack.put(frame, info)
        startInstance(frame)
        if (Fixpoint.DEBUG)
          println(s"${stackHeightIndent}PUSH $frame:$in")
        stackHeight += 1
        // Recurrent calls of this frame are detected by comparing with the in-cache, hence the frame must run with the
        // in-state of the in-cache, not with the (possibly smaller) current in-state.
        if (inHasChanged || inCache.contains(frame))
          PushResult.Continue(Some(loadedIn))
        else
          PushResult.Continue(None)

      case Some(info) =>
        inCache.get(frame) match {
          case None =>
            if (!onlyWriteInCacheWhenRecurrent)
              throw new IllegalStateException("inCache(frame) should have been created when frame was pushed to stack")
            if (Fixpoint.DEBUG)
              println(s"${stackHeightIndent}PUSH SEMI-RECURRENT (new) $frame:$in")
            putInCache(frame, in)
            info.push(stackHeight)
            startInstance(frame)
            stackHeight += 1
            PushResult.Continue(None)
          case Some(cachedIn) =>
            LinearStateOperationCounter.wideningCounter += 1
            val inWidenedWithCache = Profiler.addTime("widen"){state.widenIn[Unit](dom)(((),cachedIn), ((),in))}
            if (inWidenedWithCache.hasChanged || info.frameIdWithInStateOfCache.isEmpty) {
              // call is semi-recurrent: output state occurs in the cache but for an incompatible input state
              val newIn = inWidenedWithCache.get._2
              if (Fixpoint.DEBUG)
                println(s"${stackHeightIndent}PUSH SEMI-RECURRENT $frame:$newIn")

              info.push(stackHeight)
              if (inWidenedWithCache.hasChanged)
                putInCache(frame, newIn)
              startInstance(frame)
              stackHeight += 1
              outCache.get(frame).foreach(_.stability = Stability.Unstable)
              PushResult.Continue(Some(newIn))
            } else {
              // call is recurrent
              corecurrentCalls += info.frameIdWithInStateOfCache.get
              if (Fixpoint.DEBUG)
                println(s"${stackHeightIndent}PUSH RECURRENT $frame:${inWidenedWithCache.get}")
              loadRecurrentOutput(frame, currentOut)
            }
        }

  /** Pops a frame from the stack and detects if this frame recurred recursively.
   *
   * If the frame recurred, updates the cache to store the result of this frame.
   */
  def pop(dom: Dom, in: state.In, codom: TrySturdy[Codom], out: state.Out): PopResult =
    val ctx = contextual.getCurrentContext
    val frame = Frame(dom, ctx)
    val newStackHeight = stackHeight - 1
    val startVersion = instanceVersion.remove(newStackHeight).getOrElse(0)
    val startInVersion = instanceInVersion.remove(newStackHeight).getOrElse(0)
    val isTainted = tainted.remove(newStackHeight) | pendingTaint.remove(newStackHeight).isDefined
    val updatedResult = if (corecurrentCalls.remove(newStackHeight)) {
      storeCorecurrentOutput(frame, codom, out, changedByOthers = currentVersion(frame) != startVersion,
        mayBecomeStable = !isTainted && currentInVersion(frame) == startInVersion)
    } else {
      if (Fixpoint.DEBUG)
        println(s"${stackHeightMinusOneIndent}POP  $frame:$in <- $codom:$out")
      PopResult.Stable(StableMaker.empty)
    }
    if (newStackHeight > 0 && (isTainted || updatedResult.isInstanceOf[PopResult.Unstable])) {
      if (pendingTaint.contains(newStackHeight - 1))
        tainted += newStackHeight - 1
      pendingTaint(newStackHeight - 1) = frame
    }
    if (dropFrame(frame, newStackHeight) && false) {
      inCache.remove(frame)
      outCache.remove(frame)
    }
    stackHeight = newStackHeight
    updatedResult


  inline private def loadStateFromInCache(frame: Frame[Dom, Ctx], in: state.In): MaybeChanged[state.In] = inCache.get(frame) match
    case None =>
      if (!onlyWriteInCacheWhenRecurrent)
        putInCache(frame, in)
      Unchanged(in)
    case Some(recurrentIn) =>
      LinearStateOperationCounter.wideningCounter += 1
      val newIn = Profiler.addTime("widen"){state.widenIn[Unit](frame.dom)(((),recurrentIn), ((),in))}.map(_._2)
      if (newIn.hasChanged)
        putInCache(frame, newIn.get)
      newIn

  inline private def loadRecurrentOutput(frame: Frame[Dom, Ctx], currentOut: state.Out): PushResult = outCache.get(frame) match
    case None =>
      if (Fixpoint.DEBUG)
        println(s"${stackHeightIndent}POP RECURRENT  $frame")
      PushResult.Skip(TrySturdy(throw RecurrentCall(frame)), None)
    case Some(OutCacheEntry(result, out, _)) =>
      LinearStateOperationCounter.wideningCounter += 1
      val ((),joinedOut) = Profiler.addTime("widen"){ state.joinOut[Unit](frame.dom)(((), currentOut), ((), out)).get }
      if (Fixpoint.DEBUG)
        println(s"${stackHeightIndent}POP RECURRENT  $frame <- $result:$joinedOut")
      PushResult.Skip(result, Some(joinedOut))

  inline private def storeCorecurrentOutput(frame: Frame[Dom, Ctx], result: TrySturdy[Codom], out: state.Out, changedByOthers: Boolean, mayBecomeStable: Boolean): PopResult = outCache.get(frame) match
    case None =>
      outCache.put(frame, OutCacheEntry(result, out, Stability.Unstable))
      bumpVersion(frame)
      if (Fixpoint.DEBUG)
        println(s"${stackHeightMinusOneIndent}POP  $frame <- ${Changed(result)}")
      PopResult.Unstable(result, None)
    case Some(outCacheEntry@OutCacheEntry(previousResult, previousOut, stability)) =>
      LinearStateOperationCounter.wideningCounter += 1
      val joined = Profiler.addTime("widen"){state.widenOut[TrySturdy[Codom]](frame.dom)((previousResult,previousOut), (result,out))}
      val (newResult,newOut) = joined.get

      if (Fixpoint.DEBUG)
        println(s"${stackHeightMinusOneIndent}POP  $frame <- $newResult")

      if (joined.hasChanged || changedByOthers) {
        // The entry grew, or it grew while this instance was active, after it answered recurrent calls of this instance.
        if (joined.hasChanged)
          bumpVersion(frame)
        outCache.put(frame, OutCacheEntry(newResult, newOut, Stability.Unstable))
        if (Fixpoint.DEBUG_INVARIANTS && outCacheEntry.isStable) {
          throw new IllegalStateException(s"Stable out cache entry may not be written again. $frame (${joined.hasChanged}) <- $outCacheEntry")
        }
        PopResult.Unstable(newResult, Some(newOut))
      } else {
        // The result of this frame is below the answers of its recurrent calls. The entry is only stable if the result
        // does not depend on recurrent calls of frames below this one, which may still grow (as `Stability.global`
        // in the Lean formalization), if no frame called from it was left unstable (`tainted`), and if the in-cache did
        // not grow while the frame was active (otherwise, the entry is not justified for the in-state of the in-cache).
        if (corecurrentCalls.isEmpty && mayBecomeStable)
          outCacheEntry.stability = Stability.Stable
        PopResult.Stable(StableMaker.empty)
      }

object StackedFrames:
  def apply[Dom, Codom, Ctx](state: State)
                            (contextual: Contextual[Ctx, Dom, Codom], readPriorOutput: Boolean, onlyWriteInCacheWhenRecurrent: Boolean)
                            (using Finite[Dom], Finite[Ctx], Join[Codom], Widen[Codom]): Stack[Dom, Codom, state.In, state.Out] =
    new StackedFrames(state)(contextual, readPriorOutput, onlyWriteInCacheWhenRecurrent).asInstanceOf[Stack[Dom, Codom, state.In, state.Out]]

case class Frame[Dom, Ctx](dom: Dom, ctx: Ctx)
class FrameInstanceInfo(var frameIdWithInStateOfCache: Option[Int]):
  private var frameCounter: Int = 1

  def this(id: Int) =
    this(Some(id))

  def push(newID: Int): Unit =
    frameIdWithInStateOfCache = Some(newID)
    frameCounter += 1

  def popAndGetIsEmpty(id: Int): Boolean =
    frameIdWithInStateOfCache = None
    frameCounter -= 1
//    assert(frameCounter >= 0)
    frameCounter == 0
