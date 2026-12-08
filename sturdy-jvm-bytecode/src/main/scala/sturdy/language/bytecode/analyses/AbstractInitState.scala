package sturdy.language.bytecode.analyses

import sturdy.data.MayJoin.WithJoin
import sturdy.values.{Join, MaybeChanged, Widen}

// The initialization state of a class in the analyses (GenericInterpreter.InitState): the initialization results of
// the generic interpreter, and MaybeFailure, which describes an initialization that succeeded on some paths and
// failed on others. A running initialization behaves like a successful one (the static initializer is not run again).
enum AbstractInitState:
  case Ongoing, Success, Failure, MaybeFailure

object AbstractInitState:
  given Join[AbstractInitState] with
    override def apply(v1: AbstractInitState, v2: AbstractInitState): MaybeChanged[AbstractInitState] =
      val joined = (v1, v2) match
        case _ if v1 == v2 => v1
        case (Ongoing, Success) | (Success, Ongoing) => Success
        case _ => MaybeFailure
      MaybeChanged(joined, v1)

  // the lattice is finite
  given Widen[AbstractInitState] with
    override def apply(v1: AbstractInitState, v2: AbstractInitState): MaybeChanged[AbstractInitState] =
      Join[AbstractInitState].apply(v1, v2)

  // GenericInterpreter.ifInitializationFailed: with MaybeFailure, the initialization may have failed or not
  def ifFailed(state: AbstractInitState)(failed: => Unit)(using WithJoin[Unit]): Unit = state match
    case Failure => failed
    case MaybeFailure => AbstractInterpreter.joinAll(Seq(() => (), () => failed))
    case Ongoing | Success => ()
