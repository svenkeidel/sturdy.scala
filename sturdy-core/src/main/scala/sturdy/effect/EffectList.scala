package sturdy.effect

import sturdy.values.{Combine, Join, MaybeChanged, StackWidening, Widen, Widening}

import scala.collection.immutable.ArraySeq
import scala.reflect.ClassTag
import scala.util.hashing.MurmurHash3

object EffectList:
  /** The list of the effects whose states are forked and joined: [[GlobalMonotone]] effects are left out, their state
   * is threaded through all computations. */
  def apply(effects: Effect*): EffectList = new EffectList(ArraySeq.from(effects.filterNot(_.isInstanceOf[GlobalMonotone])))

case class EffectList(effects: ArraySeq[Effect]) extends Effect:
  override type State = EffectListState

  override def getState: State =
    EffectListState(effects.map[Any](_.getState))

  override def setState(st: State): Unit =
    effects.view.zip(st).foreach((effect,state) =>
      effect.setState(state.asInstanceOf)
    )

  override def setStateNonMonotonically(st: State): Unit =
    effects.view.zip(st).foreach((effect,state) =>
      effect.setStateNonMonotonically(state.asInstanceOf)
    )
    
  override def join: Join[State] = combine((effect) => (s1, s2) => effect.join(s1.asInstanceOf, s2.asInstanceOf).asInstanceOf)
  override def widen: Widen[State] = combine((effect) => (s1, s2) => effect.widen(s1.asInstanceOf, s2.asInstanceOf).asInstanceOf)
  def combine[W <: Widening](combineEffectState: Effect => (Any, Any) => MaybeChanged[Any]): Combine[State, W] =
    (states1: State, states2: State) =>
      var changed = false
      val joinedStates = effects.view.zip(states1.view.zip(states2)).map {
        case (effect, (state1, state2)) =>
          val joinedState = combineEffectState(effect)(state1, state2)
          changed ||= joinedState.hasChanged
          joinedState.get
      }

      // joinedStates is a view: building the state computes `changed`
      val joined = EffectListState(joinedStates)
      // the first state is kept if the join returned the state of every effect as it is
      if (!changed && joined.indices.forall(i => joined(i).asInstanceOf[AnyRef] eq states1(i).asInstanceOf[AnyRef]))
        MaybeChanged.Unchanged(states1)
      else MaybeChanged(joined, changed)

  override def stackWiden: StackWidening[State] =
    (stack: List[State], call: State) =>
      var changed = false
      val joinedCall = effects.view.zipWithIndex.map {
        (effect, idx) =>
          val joined = effect.stackWiden(stack.map(_.apply(idx)).asInstanceOf, call(idx).asInstanceOf)
          changed ||= joined.hasChanged
          joined.get
      }

      MaybeChanged(EffectListState(joinedCall), changed)

  override def makeComputationJoiner[A]: Option[ComputationJoiner[A]] = Some(EffectListJoiner[A](effects))

  override def addressIterator[Addr: ClassTag](valueIterator: Any => Iterator[Addr]): Iterator[Addr] =
    for(effect <- effects.iterator;
        addr <- effect.addressIterator[Addr](valueIterator))
      yield(addr)

/**
 * The state of an [[EffectList]]: the states of its effects, in the order of the effects.
 *
 * The state caches its hash code. Fixpoint algorithms use states as keys of hash maps (e.g., the stack and the cache of
 * `StackedStates` are indexed by the in-state of a fixpoint node) and hash the same state several times, and hashing a
 * state traverses the states of all effects, which include, e.g., the whole store. States are immutable, so their hash
 * code does not change.
 *
 * The hash code and equality are those of `Seq`, so that an `EffectListState` is equal to any `Seq` with the same
 * elements. Equality first compares the cached hash codes if both have been computed.
 */
final class EffectListState private (private val states: Array[Any]) extends scala.collection.immutable.IndexedSeq[Any]:
  // 0 if the hash code has not been computed yet (like the hash code of `java.lang.String`)
  private var hash: Int = 0

  override def apply(i: Int): Any = states(i)
  override def length: Int = states.length
  override def iterator: Iterator[Any] = states.iterator

  override def hashCode(): Int =
    var h = hash
    if h == 0 then
      h = MurmurHash3.seqHash(this)
      hash = h
    h

  override def equals(o: Any): Boolean = o match
    case that: EffectListState =>
      (this eq that) || (
        states.length == that.states.length &&
        (hash == 0 || that.hash == 0 || hash == that.hash) &&
        { var i = 0; while i < states.length && states(i) == that.states(i) do i += 1; i == states.length })
    case _ => super.equals(o)

  override protected def className: String = "EffectListState"

object EffectListState:
  def apply(states: IterableOnce[Any]): EffectListState = new EffectListState(Array.from(states))
