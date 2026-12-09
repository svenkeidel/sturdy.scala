package sturdy.effect.store

import sturdy.data.{*, given}
import sturdy.effect.GlobalMonotone
import sturdy.values.references.AbstractAddr
import sturdy.values.{*, given}

/**
 * A flow-insensitive abstract store: a [[GlobalMonotone]] effect whose updates are weak. A write joins the value into
 * the cell, and a free does nothing, so the store only grows. Its state is never forked or joined (see
 * [[GlobalMonotone]]), and [[version]] increases exactly when a write or a set of the state changes the store.
 */
class AStoreMonotone[A, AA <: AbstractAddr[A], V](_init: Map[A, V])(using Join[V], Widen[V], Finite[A])
  extends AStoreThreaded[A, AA, V](_init), GlobalMonotone:

  // weak updates only; the store is returned as it is if no cell changes, which withInternalState detects
  override def writePure(xs: AA, v: V, state: State): State =
    var store = state
    if (!xs.isEmpty)
      xs.reduce { x => store.get(x) match
        case None => store += x -> v
        case Some(old) =>
          val joined = Join(old, v)
          if (joined.hasChanged) store += x -> joined.get
      }
    store

  override def freePure(xs: AA, state: State): State = state

  override def withInternalState[B](f: State => (B, State)): B =
    val before = getState
    val result = super.withInternalState(f)
    if (getState ne before) grown()
    result

  // the state only grows: setting a state joins it into the store
  override def setState(s: State): Unit =
    val joined = join(getState, s)
    if (joined.hasChanged) {
      super.setState(joined.get)
      grown()
    }

  override def setStateNonMonotonically(s: State): Unit = setState(s)

  override def setBottom: Unit = ()
