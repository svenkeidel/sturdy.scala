package sturdy.language.bytecode.analyses

import sturdy.data.MayJoin.WithJoin
import sturdy.values.{Join, MaybeChanged, Widen}

// The initialization state of a class in the analyses (GenericInterpreter.InitState): the initialization results of
// the generic interpreter, and MaybeFailure, which describes an initialization that succeeded on some paths and
// failed on others. A running initialization behaves like a successful one (the static initializer is not run again).
// MaybeUninitialized(s) describes a class that is not initialized on some paths and in the state s on the others: it
// is the join of s with a state in which the class is not in the class initialization table
// (AbstractInterpreter.InitTable.joinUnbound), and ensureInitialization both runs the static initializer and skips it.
enum AbstractInitState:
  case Ongoing, Success, Failure, MaybeFailure
  case MaybeUninitialized(initialized: AbstractInitState)

object AbstractInitState:
  given Join[AbstractInitState] with
    override def apply(v1: AbstractInitState, v2: AbstractInitState): MaybeChanged[AbstractInitState] =
      MaybeChanged(join(v1, v2), v1)

  private def join(v1: AbstractInitState, v2: AbstractInitState): AbstractInitState = (v1, v2) match
    case _ if v1 == v2 => v1
    case (MaybeUninitialized(s1), MaybeUninitialized(s2)) => MaybeUninitialized(join(s1, s2))
    case (MaybeUninitialized(s1), s2) => MaybeUninitialized(join(s1, s2))
    case (s1, MaybeUninitialized(s2)) => MaybeUninitialized(join(s1, s2))
    case (Ongoing, Success) | (Success, Ongoing) => Success
    case _ => MaybeFailure

  // the lattice is finite
  given Widen[AbstractInitState] with
    override def apply(v1: AbstractInitState, v2: AbstractInitState): MaybeChanged[AbstractInitState] =
      Join[AbstractInitState].apply(v1, v2)

  // GenericInterpreter.ifInitializationFailed: with MaybeFailure, the initialization may have failed or not
  def ifFailed(state: AbstractInitState)(failed: => Unit)(using WithJoin[Unit]): Unit = state match
    case Failure => failed
    case MaybeFailure => AbstractInterpreter.joinAll(Seq(() => (), () => failed))
    case Ongoing | Success => ()
    // ensureInitialization resolves MaybeUninitialized (GenericInterpreter.ifMaybeUninitialized) before
    case MaybeUninitialized(s) => ifFailed(s)(failed)
