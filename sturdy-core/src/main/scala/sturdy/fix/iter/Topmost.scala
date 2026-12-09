package sturdy.fix.iter

import sturdy.effect.EffectStack
import sturdy.effect.TrySturdy
import sturdy.fix.StackConfig.StackedStates
import sturdy.fix.{Combinator, Contextual, Fixpoint, HasFixpointCache, Stack, StackConfig, StackedFrames, State}
import sturdy.values.Finite
import sturdy.values.MaybeChanged
import sturdy.values.{Join, Widen}

import scala.annotation.tailrec
import scala.collection.mutable
import scala.util.Try

/**
 * Fixpoint combinator [[Topmost]] iterates on the entire program.
 * The combinator uses widening on the output of the abstract interpreter to avoid non-termination.
 * Furthermore, the combinator assumes that every recursive call chain of the abstract interpreter contains a recurrent call.
 *
 * It supports the same options of [[StackedStates]] as [[Innermost]] ([[StackOptions]]):
 *  - Restarts (`Opts.restartFrames`, `Opts.restartLoopsInInvocation`): a frame that `StackedStates` restarts is
 *    analyzed again with the joined in-state, from the state before the frame. Unlike in sturdy-fixpoint-lean
 *    (Iteration.lean, `frame`, which restores `looping`), the iteration stays looping if the abandoned analysis grew
 *    a result: that result stays in the cache, and `StackedStates` (storeIntermediateOutput) answers later requests
 *    with it although it was not iterated on. Only the next iteration of the topmost call invalidates it.
 *  - Stability: without `Opts.perFrameStability`, only the result of the topmost call is marked stable; with it, the
 *    result of every frame that does not depend on a frame below it (`Stack.lastPopIndependent`). In both cases only
 *    if nothing has been looping since the iteration of the topmost call started, because the result of a frame may
 *    depend on a result that grew and has not been iterated on (`topmost` does not iterate on inner frames).
 *  - `Opts.joinLoops`, `Opts.joinedInStates` and `Opts.cacheAcrossRounds` are options of `StackedStates` alone.
 *
 * `Iter.solve_sound` in sturdy-fixpoint-lean covers these combinations (strategy `topmost`, any `Restart` rule,
 * `Stability.perFrame`); the flag `someComponentIsLooping` is global here and covers the `looping` flag of every frame
 * of the model.
 */
def topmost[Dom, Codom, Ctx]
  (config: StackConfig)
  (using context: Contextual[Ctx, Dom, Codom])
  (using state: State)
  (using Finite[Dom], Finite[Ctx], Join[Codom], Widen[Codom])
  : Topmost[Dom, Codom, Ctx] =
  new Topmost(config, state, context)

final class Topmost[Dom, Codom, Ctx]
  (config: StackConfig, state: State, context: Contextual[Ctx, Dom, Codom])
  (using Finite[Dom], Finite[Ctx], Join[Codom], Widen[Codom])
  extends Combinator[Dom, Codom], HasFixpointCache[Dom, Codom], StackOptions[Dom]:

  override def equals(obj: Any): Boolean = super.equals(obj)

  private val stack: Stack[Dom, Codom, state.In, state.Out] = Stack(state)(config, context)
  override protected def optionStack: Stack[Dom, ?, ?, ?] = stack
  private var someComponentIsLooping: Boolean = false
  private var iterationCount: Int = 1

  override def getCache: Map[Dom, TrySturdy[Codom]] = stack.getCache

  /** Runs `f`. If this is the topmost call, runs `f` until a fixed point is reached. A frame that is restarted is
   * analyzed again with the joined in-state. */
  override def apply(f: Dom => Codom): Dom => Codom =
    @tailrec
    def apply_(iterate: Boolean)(dom: Dom): Codom =
      val top = stack.height == 0
      val allState: state.All = state.getAllState
      val (result, restartIn) = step(f, dom, iterate)
      if (restartIn != null) {
        if (Fixpoint.DEBUG)
          println(s"## RESTART of $dom with $restartIn")
        state.setAllState(allState)
        state.setInState(dom, restartIn.asInstanceOf[state.In])
        apply_(iterate = true)(dom)
      } else if (top && someComponentIsLooping) {
        if (Fixpoint.DEBUG) {
          iterationCount += 1
          println(s"## REPEAT (Iteration $iterationCount) of $dom")
        }
        someComponentIsLooping = false
        state.setAllState(allState)
        apply_(iterate = true)(dom)
      } else
        result.getOrThrow
    def start(dom: Dom): Codom = apply_(stack.height == 0)(dom)
    start

  // the result, and the in-state with which to restart the frame (or null)
  private def step(f: Dom => Codom, dom: Dom, iterate: Boolean): (TrySturdy[Codom], Any) =
    val in = state.getInState(dom)
    val outBefore = state.getOutState(dom)
    stack.push(dom, in, outBefore, iterate) match
      case stack.PushResult.Skip(result, widenedOut) =>
        widenedOut.foreach(state.setOutState(dom, _))
        (result, null)
      case stack.PushResult.Continue(widenedIn) =>
        widenedIn.foreach(state.setInState(dom, _))
        val result = TrySturdy(f(dom))
        val out = state.getOutState(dom)
        stack.pop(dom, widenedIn.getOrElse(in), result, out) match
          case stack.PopResult.Stable(marker) =>
            val independent = if (sturdy.util.Opts.perFrameStability) stack.lastPopIndependent else stack.height == 0
            if (independent && !someComponentIsLooping)
              marker.markPermanentlyStable()
            (result, null)
          case stack.PopResult.Restart(newIn) =>
            (result, newIn)
          case stack.PopResult.Unstable(newresult, newout) =>
            newout.foreach(state.setOutState(dom, _))
            someComponentIsLooping = true
            (newresult, null)
