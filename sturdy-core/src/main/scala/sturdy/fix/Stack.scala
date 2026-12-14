package sturdy.fix

import sturdy.control.FixpointControlEvent
import sturdy.values.{Join, Widen}
import sturdy.effect.EffectStack
import sturdy.effect.RecurrentCall
import sturdy.effect.TrySturdy
import sturdy.values.Finite
import sturdy.values.MaybeChanged

object Stack:
  def apply[Dom, Codom, Ctx](state: State)
                            (config: StackConfig, contextual: Contextual[Ctx, Dom, Codom])
                            (using Finite[Dom], Finite[Ctx], Join[Codom], Widen[Codom])
                            : Stack[Dom, Codom, state.In, state.Out] = config match
    case StackConfig.StackedStatesMinimal =>
      StackedStatesMinimal(state)(new ContextualInStateWidening(contextual)(using state.stackWiden))
    case StackConfig.StackedStates(readPriorOutput, storeNonrecursiveOutput, storeIntermediateOutput, observers, readTracker) =>
      val s = StackedStates(state)(new ContextualInStateWidening(contextual)(using state.stackWiden), readPriorOutput, storeNonrecursiveOutput, storeIntermediateOutput, observers)
      s.asInstanceOf[StackedStates[Dom, Codom, state.In, state.Out]].readTracker = readTracker
      s
    case StackConfig.StackedCfgNodes(readPriorOutput, onlyWriteInCacheWhenRecurrent, observers) =>
      StackedFrames(state)(contextual, readPriorOutput, onlyWriteInCacheWhenRecurrent) // TODO pass observers

  type FixEvent = FixpointControlEvent[Nothing,Nothing,Nothing,Any]

trait StableMaker:
  def markPermanentlyStable(): Unit
object StableMaker:
  def empty: StableMaker = () => ()

trait Stack[Dom, Codom, In, Out] extends HasFixpointCache[Dom, Codom]:
  enum PushResult:
    case Skip(result: TrySturdy[Codom], widenedOut: Option[Out])
    case Continue(widenedIn: Option[In])

  enum PopResult:
    case Stable(maker: StableMaker)
    case Unstable(codom: TrySturdy[Codom], widenedOut: Option[Out])
    /** The frame is analyzed again with the given (larger) in-state (`StackedStates.restartable`). */
    case Restart(in: In)

  def push(dom: Dom, in: In, currentOut: Out, iterate: Boolean): PushResult
  def pop(dom: Dom, in: In, codom: TrySturdy[Codom], out: Out): PopResult

  def height: Int
  def hasRecurrentCalls: Boolean
  /** Whether the result of the last popped frame does not depend on a frame that is still active (and may still
   * iterate). By default, whether no recursion is active at all. */
  def lastPopIndependent: Boolean = !hasRecurrentCalls
  /** Removes the cache entries that are not stable or that read one of the given parts of the global state (see
   * ReadTracker); calls onRemove with the node and in-state of each removed entry. Returns the number of removed entries. */
  def invalidateReads(changed: scala.collection.immutable.BitSet, onRemove: (Dom, In) => Unit): Int = 0
  /** Removes the entries that `invalidateReads` kept for later rounds and that were not used again; calls onRemove with
   * the node and in-state of each. */
  def dropRemoved(onRemove: (Dom, In) => Unit): Int = 0

enum StackConfig:
  case StackedStatesMinimal
  case StackedStates(readPriorOutput: Boolean = true, storeNonrecursiveOutput: Boolean = false, storeIntermediateOutput: Boolean = true, observers: Iterable[Stack.FixEvent => Unit] = Seq(), readTracker: ReadTracker = null)
  case StackedCfgNodes(readPriorOutput: Boolean = true, onlyWriteInCacheWhenRecurrent: Boolean = true, observers: Iterable[Stack.FixEvent => Unit] = Seq())

  def withObservers[Fx](newObservers: Iterable[FixpointControlEvent[Nothing,Nothing,Nothing,Fx] => Unit]): StackConfig = this match
    case StackedStatesMinimal => StackedStatesMinimal
    case ss: StackedStates => StackedStates(ss.readPriorOutput, ss.storeNonrecursiveOutput, ss.storeIntermediateOutput, observers = ss.observers ++ newObservers.map(_.asInstanceOf[Stack.FixEvent => Unit]), ss.readTracker)
    case ss: StackedCfgNodes => StackedCfgNodes(ss.readPriorOutput, observers = ss.observers ++ newObservers.map(_.asInstanceOf[Stack.FixEvent => Unit]))


trait HasFixpointCache[Dom, Codom]:
  def getCache: Map[Dom, TrySturdy[Codom]]