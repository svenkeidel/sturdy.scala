package sturdy.language.bytecode.abstractions

import sturdy.data.{*, given}
import sturdy.effect.EffectStack
import sturdy.language.bytecode.Interpreter
import sturdy.language.bytecode.generic.{FixIn, JvmExcept}
import sturdy.util.Lazy
import sturdy.values.{Finite, Join, MaybeChanged, Widen}
import sturdy.values.exceptions.{Exceptional, ExceptionalByTarget}

// targets of abstract exceptions: exceptions with the same target are joined
enum ExceptionTarget:
  case Jump(pc: Int)
  case Return
  // the pc of the instruction that raised the exception
  case Throw(pc: Int)

// there are finitely many targets per program (jump targets and pcs), which permits widening the map of targets pointwise
given Finite[ExceptionTarget] with {}

// Abstract exceptions for JVM interpreters, analogous to ExceptionByTarget of the WebAssembly analyses:
// an abstract exception maps each target to the joined value and the joined effect state (see JvmExcept)
// of all exceptions with this target.
trait Exceptions extends Interpreter:
  final type ExcV = Map[ExceptionTarget, ExceptionState]

  // value is the return value or the thrown object, Void for jumps
  case class ExceptionState(value: Value, effectState: Any)

  given JoinExceptionState(using lazyEffectStack: Lazy[EffectStack], joinValue: Join[Value]): Join[ExceptionState] =
    (state1, state2) =>
      keep(state1, lazyEffectStack.value.joinOut[Value](FixIn.Exception)((state1.value, state1.effectState), (state2.value, state2.effectState)))

  given WidenExceptionState(using lazyEffectStack: Lazy[EffectStack], widenValue: Widen[Value]): Widen[ExceptionState] =
    (state1, state2) =>
      keep(state1, lazyEffectStack.value.widenOut[Value](FixIn.Exception)((state1.value, state1.effectState), (state2.value, state2.effectState)))

  // with Opts.keepIdentity, an unchanged exception state is returned as it is
  private def keep(state1: ExceptionState, joined: MaybeChanged[(Value, Any)]): MaybeChanged[ExceptionState] =
    if sturdy.util.Opts.keepIdentity && !joined.hasChanged && (joined.get._1.asInstanceOf[AnyRef] eq state1.value.asInstanceOf[AnyRef]) &&
        (joined.get._2.asInstanceOf[AnyRef] eq state1.effectState.asInstanceOf[AnyRef]) then MaybeChanged.Unchanged(state1)
    else joined.map(ExceptionState.apply)

  given Exceptional[JvmExcept[Value], ExcV, WithJoin] = ExceptionalByTarget[JvmExcept[Value], ExceptionTarget, ExceptionState](
    {
      case JvmExcept.Jump(pc, state) => (ExceptionTarget.Jump(pc), ExceptionState(Value.Void, state))
      case JvmExcept.Return(v, state) => (ExceptionTarget.Return, ExceptionState(v, state))
      case JvmExcept.ThrowObject(v, pc, state) => (ExceptionTarget.Throw(pc), ExceptionState(v, state))
      case JvmExcept.Ret(_) => throw UnsupportedOperationException("unsupported instruction: ret")
    },
    {
      case (ExceptionTarget.Jump(pc), st) => JvmExcept.Jump(pc, st.effectState)
      case (ExceptionTarget.Return, st) => JvmExcept.Return(st.value, st.effectState)
      case (ExceptionTarget.Throw(pc), st) => JvmExcept.ThrowObject(st.value, pc, st.effectState)
    }
  )
