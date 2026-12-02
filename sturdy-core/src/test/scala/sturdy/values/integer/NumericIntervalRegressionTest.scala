package sturdy.values.integer

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*
import sturdy.data.NoJoin
import sturdy.effect.EffectStack
import sturdy.effect.failure.{*, given}
import sturdy.util.{Bounded, given}
import sturdy.values.{Finite, Top}

import math.Ordering.Implicits.infixOrderingOps
import math.Numeric.Implicits.infixNumericOps

/**
 * Regression tests for [[NumericIntervalIntegerOps]] with fixed inputs at the boundaries of the integer type, which
 * the randomized property tests only hit occasionally.
 */
abstract class NumericIntervalRegressionTest[I: Numeric: Bounded](using concrete: IntegerOps[I, I], strict: StrictIntegerOps[I, I, NoJoin], top: Top[NumericInterval[I]])
  extends AnyFunSuite:

  val minValue: I = Bounded[I].minValue
  val maxValue: I = Bounded[I].maxValue
  def n(i: Int): I = Numeric[I].fromInt(i)

  def ops: NumericIntervalIntegerOps[I] =
    given failure: Failure = new CollectedFailures[FailureKind]
    given Finite[FailureKind] with {}
    given EffectStack = EffectStack(failure)
    new NumericIntervalIntegerOps[I](20)

  def iv(low: I, high: I): NumericInterval[I] = NumericInterval(low, high)

  /** Checks that the abstract result is a valid interval that contains the concrete results of all sample pairs. */
  def assertSound(result: NumericInterval[I], concreteResults: Iterable[I]): Unit =
    assert(result.low <= result.high, s"invalid interval $result")
    for (c <- concreteResults)
      assert(result.containsNum(c), s"$result does not contain $c")

  /** Some numbers of the interval: its bounds and their neighbours. */
  def samples(v: NumericInterval[I]): Seq[I] =
    Seq(v.low, v.high, v.low + n(1), v.high - n(1), n(0), n(-1), n(1)).filter(v.containsNum).distinct

  def assertSoundUnary(name: String, v: NumericInterval[I])(abs: NumericInterval[I] => NumericInterval[I], conc: I => I): Unit =
    test(s"$name $v") {
      assertSound(abs(v), samples(v).map(conc))
    }

  def assertSoundBinary(name: String, v1: NumericInterval[I], v2: NumericInterval[I])
                       (abs: (NumericInterval[I], NumericInterval[I]) => NumericInterval[I], conc: (I, I) => I): Unit =
    test(s"$name $v1 $v2") {
      val concreteResults = for (x <- samples(v1); y <- samples(v2) if y != n(0)) yield conc(x, y)
      assertSound(abs(v1, v2), concreteResults)
    }

  // absolute: abs(minValue) = minValue, but abs(minValue + 1) = maxValue

  test("absolute of [minValue, minValue] is precise") {
    ops.absolute(iv(minValue, minValue)) shouldBe iv(minValue, minValue)
  }
  test("absolute of [minValue, -1] contains maxValue") {
    ops.absolute(iv(minValue, n(-1))) shouldBe top.top
  }
  test("absolute of a negative interval without minValue is precise") {
    ops.absolute(iv(minValue + n(1), n(-5))) shouldBe iv(n(5), maxValue)
  }
  test("absolute of an interval containing zero is precise") {
    ops.absolute(iv(n(-7), n(5))) shouldBe iv(n(0), n(7))
    ops.absolute(iv(n(-3), n(5))) shouldBe iv(n(0), n(5))
  }
  for (v <- Seq(iv(minValue, n(-1)), iv(minValue, n(0)), iv(minValue, n(846519557)), iv(minValue, maxValue), iv(minValue, minValue + n(1))))
    assertSoundUnary("absolute", v)(ops.absolute, concrete.absolute)

  // modulo: |minValue| is not representable and |n| - 1 + 1 may overflow

  test("minValue mod minValue is zero") {
    ops.modulo(iv(minValue, minValue), iv(minValue, minValue)) shouldBe iv(n(0), n(0))
  }
  test("-1 mod minValue is maxValue") {
    ops.modulo(iv(n(-1), n(-1)), iv(minValue, minValue)) shouldBe iv(maxValue, maxValue)
  }
  test("modulo by zero fails") {
    a[AFailureCollectException.type] should be thrownBy ops.modulo(iv(n(-5), n(5)), iv(n(0), n(0)))
  }
  test("modulo of a negative dividend by a positive divisor") {
    ops.modulo(iv(n(-3), n(-3)), iv(n(5), n(5))) shouldBe iv(n(2), n(2))
    ops.modulo(iv(n(-3), n(-3)), iv(n(-5), n(-5))) shouldBe iv(n(2), n(2))
  }
  for {
    v1 <- Seq(iv(minValue, minValue), iv(minValue, n(-1)), iv(minValue, n(0)), iv(n(-1), n(-1)), iv(minValue, maxValue), iv(n(-5), n(7)))
    v2 <- Seq(iv(minValue, minValue), iv(minValue, n(-1)), iv(minValue, n(0)), iv(minValue, maxValue), iv(n(1), maxValue), iv(maxValue, maxValue))
  }
    assertSoundBinary("modulo", v1, v2)(ops.modulo, concrete.modulo)

  // remainder and division at the boundaries

  for {
    v1 <- Seq(iv(minValue, minValue), iv(maxValue, maxValue), iv(minValue, n(-1)), iv(n(-1), n(1)))
    v2 <- Seq(iv(minValue, minValue), iv(n(-1), n(-1)), iv(minValue, maxValue), iv(n(-1526806285), maxValue))
  }
    assertSoundBinary("remainder", v1, v2)(ops.remainder, concrete.remainder)
    assertSoundBinary("div", v1, v2)(ops.div, concrete.div)

  test("remainder of maxValue is precise for divisors whose absolute values reach maxValue") {
    ops.remainder(iv(maxValue, maxValue), iv(n(-1526806285), maxValue)).high should be <= concrete.div(maxValue, n(2))
  }

class NumericIntervalIntRegressionTest extends NumericIntervalRegressionTest[Int]
class NumericIntervalLongRegressionTest extends NumericIntervalRegressionTest[Long]
