package sturdy.effect

/**
 * [[GlobalMonotone]] is an effect with a single global state that only grows, e.g., a flow-insensitive heap with weak
 * updates.
 *
 * The state is never forked and never joined:
 *  - It is not part of the states of an [[EffectList]] (`EffectList.apply` leaves it out). It is therefore not part
 *    of the in- and out-states of fixpoint nodes, of the states that exceptions carry, and of the states that a
 *    fixpoint iteration restores before it repeats a computation.
 *  - At a control-flow fork, the state is threaded: the first alternative runs in the current state, the second one
 *    in the state that the first one left, and the state after the join is the state that the second one left
 *    ([[GlobalMonotone.threading]]). No snapshot of the state is taken or restored.
 *
 * Operations only ever grow the state, so threading it through the alternatives describes all of them.
 * Every operation that grows the state increments [[version]], and only such operations do: whether the state has
 * grown since some point is the comparison of two version numbers, without comparing states. An analysis with such
 * an effect is not sound by itself, because a computation may read the state before a later computation grows it; it
 * must repeat the analysis until [[version]] does not change anymore (e.g., in rounds).
 */
trait GlobalMonotone extends Effect:
  private var _version: Long = 0

  /** The version of the state, which increases exactly when the state grows. */
  final def version: Long = _version

  /** Records that an operation grew the state. Implementations call it for every operation that grows the state. */
  protected final def grown(): Unit = _version += 1

  /** The state is threaded through alternative computations, and never forked or joined. */
  override def makeComputationJoiner[A]: Option[ComputationJoiner[A]] = Some(GlobalMonotone.threading[A])

  /** The state never shrinks: computations without a result keep their effects on it. */
  override def setBottom: Unit = ()

object GlobalMonotone:
  /** The joiner of a [[GlobalMonotone]] effect: it neither snapshots nor restores nor joins the state. */
  def threading[A]: ComputationJoiner[A] = Threading.asInstanceOf[ComputationJoiner[A]]

  private object Threading extends ComputationJoiner[Any]:
    override def inbetween(fFailed: Boolean): Unit = ()
    override def retainNone(): Unit = ()
    override def retainFirst(fRes: TrySturdy[Any]): Unit = ()
    override def retainSecond(gRes: TrySturdy[Any]): Unit = ()
    override def retainBoth(fRes: TrySturdy[Any], gRes: TrySturdy[Any]): Unit = ()
