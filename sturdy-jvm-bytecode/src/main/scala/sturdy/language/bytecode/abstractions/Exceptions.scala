package sturdy.language.bytecode.abstractions

import sturdy.data.{CombineOption, *}
import sturdy.data.MayJoin.WithJoin
import sturdy.effect.Effect
import sturdy.values.{Combine, MaybeChanged, Powerset, Widening}
import sturdy.values.exceptions.Exceptional
import sturdy.language.bytecode.generic.JvmExcept

trait Exceptions:
  // The effect state (operand stack, locals, heap, ...) at the point where an exception was thrown.
  //
  // Abstract interpreters join the computations of both branches of a conditional. If one branch throws (e.g., jumps
  // or returns) and the other continues, the computation joiners of the effects keep the state of the continuing
  // branch only. The state of the throwing branch therefore has to be stored in the exception and restored by its handler.
  final class ThrowState(val state: Any, val effects: Effect):
    def restore(): Unit = if effects != null then effects.setState(state.asInstanceOf[effects.State])

    def join(other: ThrowState): MaybeChanged[ThrowState] =
      if effects == null then MaybeChanged.Unchanged(this)
      else effects.join(state.asInstanceOf[effects.State], other.state.asInstanceOf[effects.State]).map(ThrowState(_, effects))

    override def equals(obj: Any): Boolean = obj match
      case other: ThrowState => state == other.state
      case _ => false

    override def hashCode(): Int = state.hashCode()

    override def toString: String = "ThrowState"

  // jumps and thrown objects are indexed by the pc of the jump target or of the instruction that raised the exception
  case class JvmExceptAbstract[V](jumps: Map[Int, ThrowState],
                                  rets: Option[V],
                                  returns: Option[(V, ThrowState)],
                                  throwObjects: Map[Int, (V, ThrowState)])

  // abstract exceptions that capture the state of the given effects when they are thrown
  class ExceptionalJvm[V](effects: () => Effect) extends Exceptional[JvmExcept[V], JvmExceptAbstract[V], WithJoin]:
    private def snapshot: ThrowState =
      val eff = effects()
      ThrowState(if eff == null then () else eff.getState, eff)

    override def exception(exc: JvmExcept[V]): JvmExceptAbstract[V] = exc match
      case JvmExcept.Jump(pc) => JvmExceptAbstract(Map(pc -> snapshot), None, None, Map())
      case JvmExcept.Ret(pc) => JvmExceptAbstract(Map(), Some(pc), None, Map())
      case JvmExcept.Return(returnValue) => JvmExceptAbstract(Map(), None, Some((returnValue, snapshot)), Map())
      case JvmExcept.ThrowObject(exception, pc) => JvmExceptAbstract(Map(), None, None, Map(pc -> (exception, snapshot)))

    // the handler has to be applied lazily to each exception, such that mapJoin can reset the effects between them.
    // each handler starts in the state in which its exception was thrown.
    override def handle[A](e: JvmExceptAbstract[V])(f: JvmExcept[V] => A): WithJoin[A] ?=> A =
      val exceptions: Seq[(JvmExcept[V], Option[ThrowState])] =
        e.jumps.toSeq.map((pc, st) => (JvmExcept.Jump(pc), Some(st))) ++
        e.rets.map(v => (JvmExcept.Ret(v), None)) ++
        e.returns.map((v, st) => (JvmExcept.Return(v), Some(st))) ++
        e.throwObjects.toSeq.map { case (pc, (v, st)) => (JvmExcept.ThrowObject(v, pc), Some(st)) }

      mapJoin(exceptions, { (exc, st) =>
        st.foreach(_.restore())
        f(exc)
      })

  given exceptionalJvm[V]: Exceptional[JvmExcept[V], JvmExceptAbstract[V], WithJoin] = ExceptionalJvm[V](() => null)

  given CombineJvmExceptAbstract[V, W <: Widening](using Combine[V, W]): Combine[JvmExceptAbstract[V], W] with
    override def apply(v1: JvmExceptAbstract[V], v2: JvmExceptAbstract[V]): MaybeChanged[JvmExceptAbstract[V]] =
      for
        jumps <- combineMaps(v1.jumps, v2.jumps)(_.join(_))
        rets <- CombineOption(v1.rets, v2.rets)
        returns <- combineOptions(v1.returns, v2.returns)(combineWithState)
        throwObjects <- combineMaps(v1.throwObjects, v2.throwObjects)(combineWithState)
      yield JvmExceptAbstract(jumps, rets, returns, throwObjects)

    private def combineWithState(x1: (V, ThrowState), x2: (V, ThrowState)): MaybeChanged[(V, ThrowState)] =
      for
        v <- Combine[V, W](x1._1, x2._1)
        st <- x1._2.join(x2._2)
      yield (v, st)

    private def combineOptions[A](o1: Option[A], o2: Option[A])(combine: (A, A) => MaybeChanged[A]): MaybeChanged[Option[A]] = (o1, o2) match
      case (None, None) => MaybeChanged.Unchanged(None)
      case (Some(a), None) => MaybeChanged.Unchanged(Some(a))
      case (None, Some(b)) => MaybeChanged.Changed(Some(b))
      case (Some(a), Some(b)) => combine(a, b).map(Some(_))

    private def combineMaps[A](m1: Map[Int, A], m2: Map[Int, A])(combine: (A, A) => MaybeChanged[A]): MaybeChanged[Map[Int, A]] =
      var changed = false
      val result = m2.foldLeft(m1) { case (acc, (pc, v2)) =>
        acc.get(pc) match
          case None =>
            changed = true
            acc + (pc -> v2)
          case Some(v1) =>
            val combined = combine(v1, v2)
            if combined.hasChanged then changed = true
            acc + (pc -> combined.get)
      }
      if changed then MaybeChanged.Changed(result) else MaybeChanged.Unchanged(result)
