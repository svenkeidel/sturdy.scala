package sturdy.values.floating

import org.scalatest.Assertion
import org.scalatest.Assertions.{fail, succeed}
import sturdy.data.NoJoin
import sturdy.effect.EffectStack
import sturdy.effect.failure.{*, given}
import sturdy.util.{*,given}
import sturdy.values.floating.{FloatInterval, IntervalFloatOps}
import sturdy.values.{Finite, Top}
given Ordering[Float] = scala.math.Ordering.Float.TotalOrdering

given FloatIsInterval: IsInterval[Float, FloatInterval] with
  override def constant(i: Float): FloatInterval = FloatInterval.constant(i)
  override def interval(low: Float, high: Float, floatSpecials: FloatSpecials) = FloatInterval(low, high, floatSpecials)


class FloatIntervalFloatOpsTest extends FloatOpsTest[Float,FloatInterval](
  specials = List(Float.MinValue, -0.5f, 0.0f, 0.5f, Float.MaxValue),
  makeFloatOps = (FloatIsInterval, FloatIntervalFloatOps, SoundnessFloatInterval)
):
  binOpTest(
    testName = "remainder",
    testFun = _.remainder(_, _),
    expectedFun = (x, y) => Math.IEEEremainder(x, y).toFloat
  )

  // ConcreteFloatOps does not support pow on floats, the interval abstraction follows Math.pow on doubles.
  binOpTest(
    testName = "pow",
    testFun = _.pow(_, _),
    expectedFun = (x, y) => Math.pow(x, y).toFloat
  )
