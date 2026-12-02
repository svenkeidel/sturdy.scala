package sturdy.values.integer

import sturdy.{IsSound, Soundness}
import sturdy.data.{JOptionC, NoJoin, joinComputations, joinWithFailure, given}
import sturdy.effect.EffectStack
import sturdy.effect.failure.Failure
import sturdy.values.*
import sturdy.values.config.BitSign
import sturdy.values.config.Overflow
import sturdy.values.convert.*
import sturdy.values.ordering.*

import java.nio.ByteOrder
import scala.collection.immutable.TreeSet
import scala.collection.mutable.ListBuffer
import scala.util.boundary
import boundary.break
import Ordering.Implicits.infixOrderingOps
import Numeric.Implicits.infixNumericOps

object NumericInterval:
  /** Enables expensive consistency checks of the interval operations. */
  inline val DEBUG_INTERVALS = false

  inline def debugAssert(inline cond: Boolean, inline msg: => Any = ""): Unit =
    if (DEBUG_INTERVALS) assert(cond, msg)

  def constant[I](i: I): NumericInterval[I] = NumericInterval(i, i)

  /** Creates an interval and checks that its bounds are ordered if [[DEBUG_INTERVALS]] is enabled. */
  inline def safe[I](low: I, high: I)(using Ordering[I]): NumericInterval[I] =
    debugAssert(low <= high, s"Illegal interval bounds $low, $high")
    NumericInterval(low, high)

/** The interval of all integers `i` with `low <= i <= high`. */
case class NumericInterval[I](low: I, high: I):
  override def toString: String = s"[$low, $high]"

  def toHexString(using Numeric[I]): String =
    s"[${java.lang.Long.toHexString(low.toLong)}, ${java.lang.Long.toHexString(high.toLong)}]"

  def containsNum(n: I)(using Ordering[I]): Boolean = low <= n && n <= high

  def isConstant: Boolean = low == high

  def toConstant: Topped[I] = if (isConstant) Topped.Actual(low) else Topped.Top

  def isTop(using t: Top[NumericInterval[I]]): Boolean = this == t.top

  def toBoolean(using Ordering[I], Numeric[I]): Topped[Boolean] =
    val zero = Numeric[I].zero
    if (low == zero && high == zero) Topped.Actual(false)
    else if (containsNum(zero)) Topped.Top
    else Topped.Actual(true)

  def countOfNumsInInterval(using Numeric[I]): BigInt = BigInt(high.toLong) - BigInt(low.toLong) + 1

  /** Bounds of this interval when its numbers are interpreted as unsigned numbers. */
  def unsignedBounds(using num: Numeric[I], ord: Ordering[I]): (I, I) =
    if (low < num.zero && high >= num.zero) (num.zero, num.fromInt(-1)) // [0, unsigned max]
    else (low, high)

  /** The numbers `< 0` of this interval. */
  def negativePart(using num: Numeric[I], ord: Ordering[I]): Option[NumericInterval[I]] =
    Option.when(low < num.zero)(NumericInterval(low, high.min(num.fromInt(-1))))

  /** The numbers `<= 0` of this interval. */
  def nonPositivePart(using num: Numeric[I], ord: Ordering[I]): Option[NumericInterval[I]] =
    Option.when(low <= num.zero)(NumericInterval(low, high.min(num.zero)))

  /** The numbers `>= 0` of this interval. */
  def nonNegativePart(using num: Numeric[I], ord: Ordering[I]): Option[NumericInterval[I]] =
    Option.when(high >= num.zero)(NumericInterval(low.max(num.zero), high))

  /** The numbers `> 0` of this interval. */
  def positivePart(using num: Numeric[I], ord: Ordering[I]): Option[NumericInterval[I]] =
    Option.when(high > num.zero)(NumericInterval(low.max(num.one), high))

  def map[J](f: I => J): NumericInterval[J] = NumericInterval(f(low), f(high))

  /** Smallest interval containing `f(x, y)` for all bounds `x` of this and `y` of `other`. */
  def combineCross[J, K](other: NumericInterval[J], f: (I, J) => K)(using Ordering[K]): NumericInterval[K] =
    val results = Seq(f(low, other.low), f(low, other.high), f(high, other.low), f(high, other.high))
    NumericInterval.safe(results.min, results.max)

given StandardIntervalIntegerOps[I](using Ordering[I], IntegerOps[I, I], StrictIntegerOps[I, I, NoJoin], Numeric[I], Top[NumericInterval[I]])
  (using Failure, EffectStack): NumericIntervalIntegerOps[I] =
  new NumericIntervalIntegerOps(20)

/**
 * Interval abstraction of the two's complement integer operations `ops`.
 *
 * @param feasibleNumberOfOps if an operation cannot be computed precisely with interval arithmetic (e.g., because of
 *                            overflows) and the number of concrete operations to evaluate is at most this number, the
 *                            result is computed by evaluating the concrete operation for all values.
 */
class NumericIntervalIntegerOps[I]
  (val feasibleNumberOfOps: Int)
  (using ordering: Ordering[I], ops: IntegerOps[I, I], strict: StrictIntegerOps[I, I, NoJoin], num: Numeric[I], t: Top[NumericInterval[I]])(using f: Failure, j: EffectStack) extends IntegerOps[I, NumericInterval[I]]:

  import NumericInterval.{constant, debugAssert}

  private val zero = num.zero
  private val one = num.one
  private val two = num.fromInt(2)

  private val numBits: I = ops.nonzeroBitCount(-one)
  private val minValue: I = ops.shiftLeft(one, numBits - one) // 100...0
  private val maxValue: I = ops.sub(minValue, one)           // 011...1
  private val signBit: I = minValue
  private val highestNonSignBit: I = ops.shiftRightUnsigned(signBit, one) // 010...0
  private val numBitsMinusOne: NumericInterval[I] = constant(numBits - one)

  val top: NumericInterval[I] = NumericInterval(minValue, maxValue)

  private inline def iv(low: I, high: I): NumericInterval[I] = NumericInterval.safe(low, high)

  // ---------------------------------------------------------------------------------------------------------------
  // Helpers

  /** Smallest interval containing all given (non-empty) intervals. */
  private def hull(intervals: Iterable[NumericInterval[I]]): NumericInterval[I] =
    debugAssert(intervals.nonEmpty)
    intervals.reduce((a, b) => iv(a.low.min(b.low), a.high.max(b.high)))

  /** The interval `i` without the number `n` as at most two intervals. */
  private def removeNum(i: NumericInterval[I], n: I): List[NumericInterval[I]] =
    if (!i.containsNum(n))
      List(i)
    else
      // n > i.low implies n > minValue and n < i.high implies n < maxValue, hence no overflows
      List(
        Option.when(n > i.low)(iv(i.low, n - one)),
        Option.when(n < i.high)(iv(n + one, i.high))
      ).flatten

  /** All numbers of `v`, only use for small intervals. */
  private def elements(v: NumericInterval[I]): Seq[I] =
    Seq.iterate(v.low, v.countOfNumsInInterval.toInt)(ops.add(_, one))

  /** Joins the results of `op` for all numbers of `v` if feasible, otherwise returns `fallback`. */
  private def bruteForceOrElse(v: NumericInterval[I])(op: I => NumericInterval[I])(fallback: => NumericInterval[I]): NumericInterval[I] =
    if (v.countOfNumsInInterval > feasibleNumberOfOps) fallback
    else hull(elements(v).map(op))

  /** Computes `op` for all pairs of numbers of `v1` and `v2` if feasible, otherwise returns `fallback`. */
  private def bruteForceOrElse(v1: NumericInterval[I], v2: NumericInterval[I])(op: (I, I) => I)(fallback: => NumericInterval[I]): NumericInterval[I] =
    if (v1.countOfNumsInInterval * v2.countOfNumsInInterval > feasibleNumberOfOps) fallback
    else
      val ys = elements(v2)
      hull(for (x <- elements(v1); y <- ys) yield constant(op(x, y)))

  private def divByZero(v1: NumericInterval[I], v2: NumericInterval[I]): Nothing =
    f.fail(IntegerDivisionByZero, s"$v1 / $v2")

  /**
   * Lifts a division-like operation `op` that is only defined for divisors that do not contain zero:
   * fails if the divisor is zero and may fail if the divisor contains zero.
   */
  private def withNonZeroDivisor(v1: NumericInterval[I], v2: NumericInterval[I])
                                (op: (NumericInterval[I], NumericInterval[I]) => NumericInterval[I]): NumericInterval[I] =
    withNonZeroDivisor(v1, v2, v2)(op)

  /** Like the above, but computes `op` for the non-zero numbers of `divisor`, which contains zero iff `v2` does. */
  private def withNonZeroDivisor(v1: NumericInterval[I], v2: NumericInterval[I], divisor: NumericInterval[I])
                                (op: (NumericInterval[I], NumericInterval[I]) => NumericInterval[I]): NumericInterval[I] =
    if (v2.low == zero && v2.high == zero)
      divByZero(v1, v2)
    else if (!v2.containsNum(zero))
      op(v1, divisor)
    else
      joinWithFailure(hull(removeNum(divisor, zero).map(op(v1, _))))(divByZero(v1, v2))

  private def bitIsOne(n: I, bit: I): Boolean = ops.bitAnd(n, bit) != zero

  // ---------------------------------------------------------------------------------------------------------------
  // Arithmetic

  def integerLit(i: I): NumericInterval[I] = constant(i)
  def randomInteger(): NumericInterval[I] = top

  def add(v1: NumericInterval[I], v2: NumericInterval[I]): NumericInterval[I] =
    // Overflow detection of Hacker's Delight by Henry S. Warren, Jr., Chapter 4.2, Fig. 4.2:
    // If the lower or upper bounds overflow in different directions, the result is top; otherwise wrapping the
    // bounds is precise.
    inline def not(i: I): I = ops.invertBits(i)
    inline def and(i1: I, i2: I): I = ops.bitAnd(i1, i2)
    inline def or(i1: I, i2: I): I = ops.bitOr(i1, i2)
    inline def xor(i1: I, i2: I): I = ops.bitXor(i1, i2)

    val NumericInterval(a, b) = v1
    val NumericInterval(c, d) = v2
    val s = ops.add(a, c)
    val t = ops.add(b, d)
    val u = and(and(and(a, c), not(s)), not(and(and(b, d), not(t))))
    val v = and(or(xor(a, c), not(xor(a, s))), and(and(not(b), not(d)), t))
    if (or(u, v) < zero) top else iv(s, t)

  def sub(v1: NumericInterval[I], v2: NumericInterval[I]): NumericInterval[I] =
    // v1 - v2 = v1 + (-v2), but -minValue = minValue, hence v2 = minValue is handled separately.
    if (v2.low != minValue)
      add(v1, iv(-v2.high, -v2.low))
    else if (v2.high != minValue)
      joinComputations(sub(v1, constant(minValue)))(sub(v1, iv(minValue + one, v2.high)))
    else (strict.subStrict(v1.low, minValue), strict.subStrict(v1.high, minValue)) match
      case (JOptionC.Some(l), JOptionC.Some(h)) => iv(l, h)  // no overflow
      case (JOptionC.Some(_), _) => top                       // only v1.high - minValue overflows
      case _ => iv(ops.sub(v1.low, minValue), ops.sub(v1.high, minValue)) // all results overflow

  def mul(v1: NumericInterval[I], v2: NumericInterval[I]): NumericInterval[I] =
    // Without overflows, the bounds of the product are products of the bounds, see Table 6 of "Complete Interval
    // Arithmetic and its Implementation on the Computer" by Ulrich W. Kulisch
    // (https://www.math.kit.edu/ianm2/~kulisch/media/arjpkx.pdf).
    // With overflows, the result is imprecise, e.g., for I = Int: [MaxValue, MaxValue] * [2, 3] = [-2, MaxValue - 2].
    val result = boundary[Option[NumericInterval[I]]]:
      Some(v1.combineCross(v2, (x, y) => strict.mulStrict(x, y).getOrElse(break(None))))
    result match
      case Some(r) if r != top => r
      case _ => bruteForceOrElse(v1, v2)(ops.mul)(top)

  def max(v1: NumericInterval[I], v2: NumericInterval[I]): NumericInterval[I] =
    iv(v1.low.max(v2.low), v1.high.max(v2.high))

  def min(v1: NumericInterval[I], v2: NumericInterval[I]): NumericInterval[I] =
    iv(v1.low.min(v2.low), v1.high.min(v2.high))

  def absolute(v: NumericInterval[I]): NumericInterval[I] =
    if (v.low >= zero)
      v
    else if (v.low == minValue)
      // abs(minValue) = minValue and abs(minValue + 1) = maxValue
      if (v.high == minValue) v else top
    else if (v.high < zero)
      iv(-v.high, -v.low)
    else
      iv(zero, (-v.low).max(v.high))

  def div(v1: NumericInterval[I], v2: NumericInterval[I]): NumericInterval[I] =
    withNonZeroDivisor(v1, v2) { (dividend, divisor) =>
      // Without overflows, the bounds of the quotient are quotients of the bounds, see Table 7 of Kulisch (see mul).
      // The only overflow is minValue / -1 = minValue, hence both are handled separately.
      if (dividend.low == minValue && divisor.high == -one)
        val dividends = constant(minValue) :: removeNum(dividend, minValue)
        val divisors = constant(-one) :: removeNum(divisor, -one)
        hull(for (x <- dividends; y <- divisors) yield x.combineCross(y, ops.div))
      else
        dividend.combineCross(divisor, ops.div)
    }

  def divUnsigned(v1: NumericInterval[I], v2: NumericInterval[I]): NumericInterval[I] =
    withNonZeroDivisor(v1, v2) { (x, y) =>
      // Let n = numBits. Negative numbers as signed are numbers >= 2^(n-1) as unsigned.
      val results = ListBuffer[NumericInterval[I]]()
      if (y.containsNum(one))
        results += x // x / 1 = x
      for (yNeg <- y.negativePart)
        // y >= 2^(n-1) as unsigned: x / y = 1 if x >= y as unsigned (<=> y <= x < 0 as signed) and 0 otherwise
        val xNeg = x.negativePart
        if (xNeg.exists(_.high >= yNeg.low))
          results += constant(one)
        if (x.nonNegativePart.nonEmpty || xNeg.exists(_.low < yNeg.high))
          results += constant(zero)
      for (yGeq2 <- y.positivePart.flatMap(removeNum(_, one).headOption))
        // y >= 2: the quotient is monotonically increasing in x and decreasing in y within each sign of x
        if (x.containsNum(zero))
          results += constant(zero)
        for (part <- x.negativePart ++ x.positivePart)
          results += iv(ops.divUnsigned(part.low, yGeq2.high), ops.divUnsigned(part.high, yGeq2.low))
      hull(results)
    }

  /** `-|v|`, which does not overflow in contrast to `|v|`. */
  private def negativeAbsolute(v: NumericInterval[I]): NumericInterval[I] =
    if (v.low >= zero) iv(-v.high, -v.low)
    else if (v.high <= zero) v
    else iv(v.low.min(-v.high), zero)

  def remainder(v1: NumericInterval[I], v2: NumericInterval[I]): NumericInterval[I] =
    // a % n has the following properties:
    // i)   a % n >= 0 if a >= 0 and a % n <= 0 if a < 0.
    // ii)  a % n = a % (-n). This also holds for minValue, although -minValue is not representable.
    // iii) |a % n| <= |a|
    // iv)  |a % n| <= |n| - 1
    // Using ii), we reduce the computation to divisors in [minValue, -1], because |minValue| is not representable.
    // Mapping the whole divisor to -|n| before removing zero is more precise than splitting it by sign first.
    withNonZeroDivisor(v1, v2, negativeAbsolute(v2)) { (dividend, negativeDivisor) =>
      hull(
        dividend.nonPositivePart.map(remainderNonPositiveDividend(_, negativeDivisor)) ++
        dividend.positivePart.map { a =>
          // a % n = -((-a) % n) by i) and ii)
          val r = remainderNonPositiveDividend(iv(-a.high, -a.low), negativeDivisor)
          iv(-r.high, -r.low)
        }
      )
    }

  /** Remainder for a dividend `b` in [minValue, 0] and a divisor `m` in [minValue, -1]. */
  private def remainderNonPositiveDividend(dividend: NumericInterval[I], divisor: NumericInterval[I]): NumericInterval[I] =
    val NumericInterval(b1, b2) = dividend
    val NumericInterval(m1, m2) = divisor
    debugAssert(b2 <= zero && m2 < zero)
    // The comments argue about [a1, a2] % [n1, n2] with [a1, a2] = [-b2, -b1] and [n1, n2] = [-m2, -m1],
    // i.e., the absolute values of the dividend and divisor.
    if (m2 < b1)
      // a2 < n1: a % n = a
      dividend
    else if (m1 < b1)
      // n1 <= a2 < n2: result = [0, a2] = [a2 % a2, a2 % n2], which is precise by iii)
      iv(b1, zero)
    else if (b1 == b2 && b1 == m1)
      // a1 == a2 == n2: n2 % (n2 - i) = i for i < n2/2, and n2 % (n2 - i) <= n2/2 otherwise by iv),
      // hence result = [0, min(n2 - n1, n2/2 - 1)] if n2 is even and [0, min(n2 - n1, floor(n2/2))] if n2 is odd.
      val halfN2 = ops.div(m1, two)
      val bound = if (ops.remainder(m1, two) == zero) halfN2 + one else halfN2
      iv((m1 - m2).max(bound), zero)
    else
      // result = [0, n2 - 1], which is precise if all residues are taken (a2 - a1 + 1 >= n2), if a2 == n2 and a1 != a2,
      // and if a1 < n2 < a2. Only if n2 <= a1 and a2 - a1 + 1 < n2, we try to be more precise.
      val sound = iv(m1 + one, zero)
      if (m1 >= b2 && -(b2 - b1 + one) > m1)
        bruteForceOrElse(divisor)(remainderWithConstantDivisor(dividend, _))(sound)
      else
        sound

  /** Remainder for a dividend in [minValue, 0] and a constant divisor < 0. */
  private def remainderWithConstantDivisor(dividend: NumericInterval[I], divisor: I): NumericInterval[I] =
    debugAssert(dividend.high <= zero && divisor < zero)
    val all = iv(divisor + one, zero)
    if (dividend.countOfNumsInInterval >= -BigInt(divisor.toLong))
      all // all residues are taken
    else
      val remOfLow = ops.remainder(dividend.low, divisor)
      val remOfHigh = ops.remainder(dividend.high, divisor)
      if (remOfLow <= remOfHigh) iv(remOfLow, remOfHigh) else all

  def remainderUnsigned(v1: NumericInterval[I], v2: NumericInterval[I]): NumericInterval[I] =
    // TODO: more precise implementation akin to the signed remainder
    sub(v1, mul(divUnsigned(v1, v2), v2))

  def modulo(v1: NumericInterval[I], v2: NumericInterval[I]): NumericInterval[I] =
    // a mod n = a % n if a % n >= 0, and a % n + |n| otherwise. Thus, a mod n is in [0, |n| - 1].
    withNonZeroDivisor(v1, v2) { (dividend, divisor) =>
      // the divisor does not contain zero, hence it is either positive or negative
      val (minAbs, maxAbsMinusOne) =
        if (divisor.low > zero) (divisor.low, divisor.high - one)
        else (-divisor.high, -(divisor.low + one)) // -(minValue + 1) = maxValue
      hull(
        dividend.nonNegativePart.map(remainder(_, divisor)) ++
        dividend.negativePart.map { a =>
          val r = remainder(a, divisor) // in [-(|n| - 1), 0]
          val sound =
            if (r.low == zero) constant(zero)
            else if (r.high < zero)
              // a % n < 0, hence a mod n = a % n + |n| in [max(1, r1 + min|n|), r2 + max|n|]
              iv(one.max(r.low + minAbs), r.high + one + maxAbsMinusOne)
            else iv(zero, maxAbsMinusOne)
          bruteForceOrElse(a, divisor)(ops.modulo)(sound)
        }
      )
    }

  def gcd(v1: NumericInterval[I], v2: NumericInterval[I]): NumericInterval[I] =
    // ConcreteIntOps yields gcd(minValue, minValue) = minValue, hence the fallback is top.
    bruteForceOrElse(v1, v2)(ops.gcd)(top)

  // ---------------------------------------------------------------------------------------------------------------
  // Bit operations, see Hacker's Delight by Henry S. Warren, Jr., Chapter 4.3
  // (https://doc.lagout.org/security/Hackers%20Delight.pdf)

  def invertBits(v: NumericInterval[I]): NumericInterval[I] =
    // ~x = -x - 1 is antitone, hence l <= x <= h implies ~h <= ~x <= ~l.
    iv(ops.invertBits(v.high), ops.invertBits(v.low))

  def bitAnd(v1: NumericInterval[I], v2: NumericInterval[I]): NumericInterval[I] =
    // De Morgan: x & y = ~(~x | ~y)
    invertBits(bitOr(invertBits(v1), invertBits(v2)))

  def bitOr(v1: NumericInterval[I], v2: NumericInterval[I]): NumericInterval[I] =
    // Fig. 4.3, for a <= x <= b and c <= y <= d with non-negative bounds
    def minOr(a: I, b: I, c: I, d: I): I = boundary:
      var m = highestNonSignBit
      while m != zero do
        if (!bitIsOne(a, m) && bitIsOne(c, m))
          val temp = ops.bitAnd(ops.bitOr(a, m), -m)
          if (temp <= b) break(ops.bitOr(temp, c))
        else if (bitIsOne(a, m) && !bitIsOne(c, m))
          val temp = ops.bitAnd(ops.bitOr(c, m), -m)
          if (temp <= d) break(ops.bitOr(a, temp))
        m = ops.shiftRightUnsigned(m, one)
      ops.bitOr(a, c)

    // Fig. 4.4
    def maxOr(a: I, b: I, c: I, d: I): I = boundary:
      var m = highestNonSignBit
      while m != zero do
        if (bitIsOne(b, m) && bitIsOne(d, m))
          val temp1 = ops.bitOr(b - m, m - one)
          if (temp1 >= a) break(ops.bitOr(temp1, d))
          val temp2 = ops.bitOr(d - m, m - one)
          if (temp2 >= c) break(ops.bitOr(b, temp2))
        m = ops.shiftRightUnsigned(m, one)
      ops.bitOr(b, d)

    val NumericInterval(a, b) = v1
    val NumericInterval(c, d) = v2
    // Table 4.1, the signs of a, b, c, d
    (a >= zero, b >= zero, c >= zero, d >= zero) match
      case (false, false, false, false) | (false, false, true, true) |
           (true, true, false, false) | (true, true, true, true) => iv(minOr(a, b, c, d), maxOr(a, b, c, d))
      case (false, false, false, true) => iv(a, -one)
      case (false, true, false, false) => iv(c, -one)
      case (false, true, false, true) => iv(a.min(c), maxOr(zero, b, zero, d))
      case (false, true, true, true) => iv(minOr(a, -one, c, d), maxOr(zero, b, c, d))
      case (true, true, false, true) => iv(minOr(a, b, c, -one), maxOr(a, b, zero, d))
      case signs => throw IllegalStateException(s"Impossible signs of interval bounds $signs")

  def bitXor(v1: NumericInterval[I], v2: NumericInterval[I]): NumericInterval[I] =
    // see the code right above the section "Signed Bounds", only valid for non-negative bounds
    def minXor(x: NumericInterval[I], y: NumericInterval[I]): I =
      var a = x.low
      val b = x.high
      var c = y.low
      val d = y.high
      var m = highestNonSignBit
      while m != zero do
        if (!bitIsOne(a, m) && bitIsOne(c, m))
          val temp = ops.bitAnd(ops.bitOr(a, m), -m)
          if (temp <= b) a = temp
        else if (bitIsOne(a, m) && !bitIsOne(c, m))
          val temp = ops.bitAnd(ops.bitOr(c, m), -m)
          if (temp <= d) c = temp
        m = ops.shiftRightUnsigned(m, one)
      ops.bitXor(a, c)

    def maxXor(x: NumericInterval[I], y: NumericInterval[I]): I =
      val a = x.low
      var b = x.high
      val c = y.low
      var d = y.high
      var m = highestNonSignBit
      while m != zero do
        if (bitIsOne(b, m) && bitIsOne(d, m))
          val temp1 = ops.bitOr(b - m, m - one)
          if (temp1 >= a) b = temp1
          else
            val temp2 = ops.bitOr(d - m, m - one)
            if (temp2 >= c) d = temp2
        m = ops.shiftRightUnsigned(m, one)
      ops.bitXor(b, d)

    def xorNonNegative(x: NumericInterval[I], y: NumericInterval[I]): NumericInterval[I] = iv(minXor(x, y), maxXor(x, y))

    // Split both intervals by sign. Negative numbers are mapped to non-negative ones by flipping the sign bit,
    // the sign bit of the result is set if exactly one of the arguments is negative.
    def flipSignBit(v: NumericInterval[I]): NumericInterval[I] = v.map(ops.bitXor(_, signBit))
    val pos1 = v1.nonNegativePart
    val pos2 = v2.nonNegativePart
    val neg1 = v1.negativePart.map(flipSignBit)
    val neg2 = v2.negativePart.map(flipSignBit)
    hull(
      (for (x <- pos1; y <- pos2) yield xorNonNegative(x, y)) ++
      (for (x <- neg1; y <- neg2) yield xorNonNegative(x, y)) ++
      (for (x <- neg1; y <- pos2) yield flipSignBit(xorNonNegative(x, y))) ++
      (for (x <- pos1; y <- neg2) yield flipSignBit(xorNonNegative(x, y)))
    )

  /** `shift mod numBits`, which is what the shift operations use. */
  private def modNumBits(shift: NumericInterval[I]): NumericInterval[I] = bitAnd(shift, numBitsMinusOne)

  def shiftLeft(v: NumericInterval[I], shift: NumericInterval[I]): NumericInterval[I] =
    // shiftLeft(v, s) = shiftLeft(v, s mod numBits)
    val vCount = v.countOfNumsInInterval

    def shiftLeftConstant(s: I): NumericInterval[I] =
      debugAssert(s >= zero && s < numBits)
      if (s == zero)
        v
      else
        val firstBitShiftedOut = ops.shiftLeft(one, numBits - s) // rightmost bit that overflows by the shift
        val keptBits = firstBitShiftedOut - one                   // all bits that do not overflow
        // all values of the bits that do not overflow
        val keptValues: List[NumericInterval[I]] =
          if (vCount >= (BigInt(1) << (numBits - s).toInt))
            List(iv(zero, keptBits))
          else
            val low = ops.bitAnd(v.low, keptBits)
            val high = ops.bitAnd(v.high, keptBits)
            if (low <= high) List(iv(low, high))
            // e.g., v = [0110, 1010] and firstBitShiftedOut = 1000: [110, 111] and [000, 010]
            else List(iv(low, keptBits), iv(zero, high))

        val newSignBit = ops.shiftRightUnsigned(firstBitShiftedOut, one)
        hull(keptValues.map { kept =>
          if ((kept.low >= newSignBit) == (kept.high >= newSignBit))
            // shifting is monotone if the new sign bit does not change within the interval
            iv(ops.shiftLeft(kept.low, s), ops.shiftLeft(kept.high, s))
          else
            // the result contains 100...0 = minValue and the largest result 011..10..0, which is the shifted kept bits
            // without the sign bit
            iv(minValue, ops.bitAnd(maxValue, ops.shiftLeft(keptBits, s)))
        })

    // shift mod numBits as an interval in [-numBits + 1, numBits - 1] with at most numBits numbers
    val shiftMod =
      if (shift.countOfNumsInInterval < numBits.toLong)
        val low = ops.modulo(shift.low, numBits)
        val high = ops.modulo(shift.high, numBits)
        if (low <= high) iv(low, high) else iv(low - numBits, high)
      else
        modNumBits(shift)
    hull(elements(shiftMod).map(s => shiftLeftConstant(if (s < zero) s + numBits else s)))

  /** Shift right for `v >= 0` and `0 <= shift < numBits`, which is increasing in `v` and decreasing in `shift`. */
  private def shiftRightNonNegative(v: NumericInterval[I], shift: NumericInterval[I]): NumericInterval[I] =
    debugAssert(v.low >= zero && shift.low >= zero && shift.high < numBits)
    iv(ops.shiftRight(v.low, shift.high), ops.shiftRight(v.high, shift.low))

  def shiftRight(v: NumericInterval[I], shift: NumericInterval[I]): NumericInterval[I] =
    val sh = modNumBits(shift)
    hull(
      // for x < 0 and 0 <= s < numBits, x >> s is increasing in both arguments
      v.negativePart.map(neg => iv(ops.shiftRight(neg.low, sh.low), ops.shiftRight(neg.high, sh.high))) ++
      v.nonNegativePart.map(shiftRightNonNegative(_, sh))
    )

  def shiftRightUnsigned(v: NumericInterval[I], shift: NumericInterval[I]): NumericInterval[I] =
    // sh contains too many numbers if shift wraps around a multiple of numBits, e.g., shift = [-1, 0] yields [0, numBits - 1]
    val sh = modNumBits(shift)

    // Bounds of sh - 1 for the non-zero shifts in sh
    def shiftMinusOne: NumericInterval[I] =
      val count = shift.countOfNumsInInterval
      if (count >= 2 && count < numBits.toLong && ops.bitAnd(shift.high, numBits - one) == zero)
        // shift.high is the only number with shift mod numBits = 0
        val nonZero = modNumBits(iv(shift.low, shift.high - one))
        debugAssert(nonZero.low > zero)
        iv(nonZero.low - one, nonZero.high - one)
      else
        iv(zero.max(sh.low - one), sh.high - one)

    hull(
      v.nonNegativePart.map(shiftRightNonNegative(_, sh)) ++
      v.negativePart.filter(_ => sh.low == zero) ++ // x >>> 0 = x
      v.negativePart.filter(_ => sh.high != zero).map { neg =>
        // for l <= h < 0: [l, h] >>> s = ([l >>> 1, h >>> 1] >>> (s - 1)) with [l >>> 1, h >>> 1] >= 0
        val shiftedByOne = iv(ops.shiftRightUnsigned(neg.low, one), ops.shiftRightUnsigned(neg.high, one))
        shiftRightNonNegative(shiftedByOne, shiftMinusOne)
      }
    )

  def rotateLeft(v: NumericInterval[I], shift: NumericInterval[I]): NumericInterval[I] =
    bruteForceOrElse(v, shift)(ops.rotateLeft)(top)

  def rotateRight(v: NumericInterval[I], shift: NumericInterval[I]): NumericInterval[I] =
    bruteForceOrElse(v, shift)(ops.rotateRight)(top)

  def countLeadingZeros(v: NumericInterval[I]): NumericInterval[I] =
    hull(
      v.negativePart.map(_ => constant(zero)) ++ // the sign bit is set
      // clz is decreasing for non-negative numbers
      v.nonNegativePart.map(pos => iv(ops.countLeadingZeros(pos.high), ops.countLeadingZeros(pos.low)))
    )

  def countTrailingZeros(v: NumericInterval[I]): NumericInterval[I] =
    // The maximal number of trailing zeros is achieved by the number in v that results from setting as many rightmost
    // bits of v.high to zero as possible: Suppose y in v has more trailing zeros c than this number x. Then y has a zero
    // at a position j > c where v.high has a one, otherwise y > v.high or we would have found y. Then v.high with all
    // bits right of j set to zero is a number z in v with v.high >= z > y >= v.low and ctz(z) > ctz(y), a contradiction.
    def maxTrailingZeros(b: NumericInterval[I]): I = boundary:
      debugAssert(b.high < zero || b.low > zero)
      var bit = signBit
      var candidate = zero
      while bit != one do
        if (bitIsOne(b.high, bit))
          candidate = ops.bitXor(candidate, bit)
          if (b.containsNum(candidate))
            break(ops.countTrailingZeros(candidate))
        bit = ops.shiftRightUnsigned(bit, one)
      zero // v = [1, 1] or v = [-1, -1]

    if (v.isConstant)
      constant(ops.countTrailingZeros(v.low))
    else if (v.containsNum(zero))
      iv(zero, numBits)
    else
      // the interval contains an odd number
      iv(zero, maxTrailingZeros(v))

  def nonzeroBitCount(v: NumericInterval[I]): NumericInterval[I] =
    // The minimal number of ones: going from the most significant bit to the right, copy the common bits of low and
    // high. At the first bit where they differ, low has a 0 and high has a 1. If all remaining bits of low are 0, low
    // is minimal, otherwise the common prefix followed by a single 1.
    def minOnes(b: NumericInterval[I]): I = boundary:
      val NumericInterval(l, h) = b
      var bit = signBit
      var prefix = zero
      while bit != zero do
        (bitIsOne(l, bit), bitIsOne(h, bit)) match
          case (true, true) => prefix = ops.bitXor(prefix, bit)
          case (false, false) =>
          case (true, false) => throw IllegalStateException(s"it should be $l <= $h")
          case (false, true) =>
            break(ops.nonzeroBitCount(if (prefix == l) l else ops.bitXor(prefix, bit)))
        bit = ops.shiftRightUnsigned(bit, one)
      throw IllegalStateException("l != h should hold when calling this function")

    // within a sign, the maximal number of ones is numBits minus the minimal number of ones of the inverted interval
    def countForSameSign(b: NumericInterval[I]): NumericInterval[I] =
      debugAssert(b.high < zero || b.low >= zero)
      if (b.isConstant) constant(ops.nonzeroBitCount(b.low))
      else iv(minOnes(b), numBits - minOnes(invertBits(b)))

    hull(v.nonNegativePart.map(countForSameSign) ++ v.negativePart.map(countForSameSign))

given TopNumericIntervalInt: Top[NumericInterval[Int]] with
  def top: NumericInterval[Int] = NumericInterval.safe(Integer.MIN_VALUE, Integer.MAX_VALUE)
given TopNumericIntervalLong: Top[NumericInterval[Long]] with
  def top: NumericInterval[Long] = NumericInterval.safe(Long.MinValue, Long.MaxValue)
given TopNumericIntervalByte: Top[NumericInterval[Byte]] with
  def top: NumericInterval[Byte] = NumericInterval.safe(Byte.MinValue, Byte.MaxValue)

given NumericIntervalAbstractly[I](using Ordering[I]): Abstractly[I, NumericInterval[I]] with
  override def apply(i: I): NumericInterval[I] =
    NumericInterval.safe(i, i)

given NumericIntervalOrdering[I](using Ordering[I]): PartialOrder[NumericInterval[I]] with
  override def lteq(x: NumericInterval[I], y: NumericInterval[I]): Boolean =
    y.low <= x.low && x.high <= y.high

given NumericIntervalJoin[I](using Ordering[I]): Join[NumericInterval[I]] with
  override def apply(v1: NumericInterval[I], v2: NumericInterval[I]): MaybeChanged[NumericInterval[I]] =
    MaybeChanged(NumericInterval.safe(v1.low.min(v2.low), v1.high.max(v2.high)), v1)

class NumericIntervalWiden[I](bounds: => Set[I], minValue: I, maxValue: I)(using Numeric[I]) extends Widen[NumericInterval[I]]:
  private lazy val treeSet: TreeSet[I] = TreeSet.from(bounds)
  override def apply(v1: NumericInterval[I], v2: NumericInterval[I]): MaybeChanged[NumericInterval[I]] =
    // jump to the next bound below or above, respectively
    val low =
      if (v1.low <= v2.low) v1.low
      else treeSet.maxBefore(v2.low + Numeric[I].one).getOrElse(minValue) // largest bound <= v2.low
    val high =
      if (v1.high >= v2.high) v1.high
      else treeSet.minAfter(v2.high).getOrElse(maxValue) // smallest bound >= v2.high
    MaybeChanged(NumericInterval.safe(low, high), v1)

given NumericIntervalOrderingOps[I](using Ordering[I]): OrderingOps[NumericInterval[I], Topped[Boolean]] with
  def lt(iv1: NumericInterval[I], iv2: NumericInterval[I]): Topped[Boolean] =
    if (iv1.high < iv2.low) Topped.Actual(true)
    else if (iv2.high <= iv1.low) Topped.Actual(false)
    else Topped.Top
  def le(iv1: NumericInterval[I], iv2: NumericInterval[I]): Topped[Boolean] =
    if (iv1.high <= iv2.low) Topped.Actual(true)
    else if (iv2.high < iv1.low) Topped.Actual(false)
    else Topped.Top

given NumericIntervalUnsignedOrderingOps[I](using ops: UnsignedOrderingOps[I, Boolean], num: Numeric[I]): UnsignedOrderingOps[NumericInterval[I], Topped[Boolean]] with
  def ltUnsigned(iv1: NumericInterval[I], iv2: NumericInterval[I]): Topped[Boolean] =
    val (u1low, u1high) = iv1.unsignedBounds
    val (u2low, u2high) = iv2.unsignedBounds
    if (ops.ltUnsigned(u1high, u2low)) Topped.Actual(true)
    else if (ops.leUnsigned(u2high, u1low)) Topped.Actual(false)
    else Topped.Top
  def leUnsigned(iv1: NumericInterval[I], iv2: NumericInterval[I]): Topped[Boolean] =
    val (u1low, u1high) = iv1.unsignedBounds
    val (u2low, u2high) = iv2.unsignedBounds
    if (ops.leUnsigned(u1high, u2low)) Topped.Actual(true)
    else if (ops.ltUnsigned(u2high, u1low)) Topped.Actual(false)
    else Topped.Top

given NumericIntervalEqOps[I](using Ordering[I]): EqOps[NumericInterval[I], Topped[Boolean]] with
  override def equ(iv1: NumericInterval[I], iv2: NumericInterval[I]): Topped[Boolean] =
    if (iv1.isConstant && iv1 == iv2) Topped.Actual(true)
    else if (iv1.high < iv2.low || iv2.high < iv1.low) Topped.Actual(false)
    else Topped.Top
  override def neq(iv1: NumericInterval[I], iv2: NumericInterval[I]): Topped[Boolean] =
    equ(iv1, iv2).map(!_)

given ConvertNumericIntervalsByteInt[B, I](using convert: ConvertByteInt[B, I])(using Numeric[B], Ordering[B], Numeric[I], Ordering[I]): ConvertByteInt[NumericInterval[B], NumericInterval[I]] with
  override def apply(from: NumericInterval[B], conf: BitSign): NumericInterval[I] = ??? // TODO

given ConvertNumericIntervalsShortInt[S, I](using convert: ConvertShortInt[S, I])(using Numeric[S], Ordering[S], Numeric[I], Ordering[I]): ConvertShortInt[NumericInterval[S], NumericInterval[I]] with
  override def apply(from: NumericInterval[S], conf: BitSign): NumericInterval[I] = ??? // TODO

given ConvertNumericIntervalsCharInt[C, I](using convert: ConvertCharInt[C, I])(using Numeric[C], Ordering[C], Numeric[I], Ordering[I]): ConvertCharInt[NumericInterval[C], NumericInterval[I]] with
  override def apply(from: NumericInterval[C], conf: NilCC.type): NumericInterval[I] = ??? // TODO

given ConvertNumericIntervalsIntByte[I, B](using convert: ConvertIntByte[I, B])(using Numeric[I], Ordering[I], Numeric[B], Ordering[B]): ConvertIntByte[NumericInterval[I], NumericInterval[B]] with
  override def apply(from: NumericInterval[I], conf: Overflow): NumericInterval[B] = ??? // TODO

given ConvertNumericIntervalsIntShort[I, S](using convert: ConvertIntShort[I, S])(using Numeric[I], Ordering[I], Numeric[S], Ordering[S]): ConvertIntShort[NumericInterval[I], NumericInterval[S]] with
  override def apply(from: NumericInterval[I], conf: Overflow): NumericInterval[S] = ??? // TODO

given ConvertNumericIntervalsIntChar[I, C](using convert: ConvertIntChar[I, C])(using Numeric[I], Ordering[I], Numeric[C], Ordering[C]): ConvertIntChar[NumericInterval[I], NumericInterval[C]] with
  override def apply(from: NumericInterval[I], conf: Overflow): NumericInterval[C] = ??? // TODO

given ConvertNumericIntervalsIntLong[I, L](using convert: ConvertIntLong[I, L])(using Numeric[I], Ordering[I], Numeric[L], Ordering[L])
  : ConvertIntLong[NumericInterval[I], NumericInterval[L]] with

  def apply(from: NumericInterval[I], conf: BitSign): NumericInterval[L] =
    conf match
      case BitSign.Signed | BitSign.Raw =>
        NumericInterval.safe(convert(from.low, conf), convert(from.high, conf))
      case BitSign.Unsigned =>
        val (unsignedLow, unsignedHigh) = from.unsignedBounds
        NumericInterval.safe(convert(unsignedLow, conf), convert(unsignedHigh, conf))

given ConvertNumericIntervalsLongInt[L, I](using Numeric[I], Numeric[L], Top[NumericInterval[I]])(using convert: ConvertLongInt[L, I]): ConvertLongInt[NumericInterval[L], NumericInterval[I]] with
  def apply(from: NumericInterval[L], conf: NilCC.type): NumericInterval[I] =
    val low32 = from.low.toLong >>> 32
    val high32 = from.high.toLong >>> 32
    if (low32 == high32) {
      val low = convert(from.low, conf)
      val high = convert(from.high, conf)
      if (low <= high)
        NumericInterval.safe(low, high)
      else
        Top.top
    } else {
      Top.top
    }

given ConvertNumericIntervalToConstant[From, To, I]: Convert[From, To, NumericInterval[I], Topped[I], NilCC.type] with
  def apply(i: NumericInterval[I], conf: NilCC.type): Topped[I] = i.toConstant

given ConvertConstantToNumericInterval[From, To, I](using Top[NumericInterval[I]]): Convert[From, To, Topped[I], NumericInterval[I], NilCC.type] with
  def apply(i: Topped[I], conf: NilCC.type): NumericInterval[I] = i match
    case Topped.Top => summon[Top[NumericInterval[I]]].top
    case Topped.Actual(l) => NumericInterval.constant(l)

given ConvertNumericIntervalToBytes[From, To, I, B]
  (using convert: Convert[From, To, I, Seq[B], config.BytesSize && SomeCC[ByteOrder]], topB: Top[NumericInterval[B]], num: Numeric[I])
  (using Failure, EffectStack, Ordering[B])
  : Convert[From, To, NumericInterval[I], Seq[NumericInterval[B]], config.BytesSize && SomeCC[ByteOrder]] with

  def apply(i: NumericInterval[I], conf: config.BytesSize && SomeCC[ByteOrder]): Seq[NumericInterval[B]] =
    val bigEndianConf = conf.c1 && SomeCC(ByteOrder.BIG_ENDIAN, false)
    val lowBytes = convert(i.low, bigEndianConf)
    val highBytes = convert(i.high, bigEndianConf)

    val lowPrefix = i.low.toLong >>> lowBytes.size * 8
    val highPrefix = i.high.toLong >>> highBytes.size * 8
    var equalPrefix = lowPrefix == highPrefix

    val byteIntervals = new ListBuffer[NumericInterval[B]]
    lowBytes.zip(highBytes).foreach { case (lowByte, highByte) =>
      if (equalPrefix) {
        if (lowByte == highByte)
          byteIntervals += NumericInterval.constant(lowByte)
        else {
          equalPrefix = false
          if (lowByte <= highByte)
            byteIntervals += NumericInterval.safe(lowByte, highByte)
          else
            byteIntervals += topB.top
        }
      } else {
        byteIntervals += topB.top
      }
    }
    if (conf.c2.t == ByteOrder.BIG_ENDIAN) byteIntervals.toSeq
    else byteIntervals.reverse.toSeq


given ConvertBytesToNumericInterval[From, To, I]
  (using convert: Convert[From, To, Seq[Byte], I, config.BytesSize && SomeCC[ByteOrder] && config.BitSign], top: Top[NumericInterval[I]])
  (using Failure, EffectStack, Ordering[I])
  : Convert[From, To, Seq[NumericInterval[Byte]], NumericInterval[I], config.BytesSize && SomeCC[ByteOrder] && config.BitSign] with

  def apply(bytes: Seq[NumericInterval[Byte]], conf: config.BytesSize && SomeCC[ByteOrder] && config.BitSign): NumericInterval[I] =
    val lowBytes = new ListBuffer[Byte]
    val highBytes = new ListBuffer[Byte]

    val byteIntervals = if (conf.c1.c2.t == ByteOrder.BIG_ENDIAN) bytes else bytes.reverse
    val convertUnsigned = conf.c2 == config.BitSign.Unsigned

    // treat the sign of the most significant byte according to the conversion configuration
    val mostSignificantByte = byteIntervals.head
    if (!convertUnsigned) {
      lowBytes += mostSignificantByte.low
      highBytes += mostSignificantByte.high
    } else {
      val (low, high) = mostSignificantByte.unsignedBounds
      lowBytes += low
      highBytes += high
    }

    // all other bytes must treated as unsigned
    byteIntervals.tail.foreach { i =>
      val (low, high) = i.unsignedBounds
      lowBytes += low
      highBytes += high
    }

    val bigEndianConf = conf.c1.c1 && SomeCC(ByteOrder.BIG_ENDIAN, false) && conf.c2
    val low = convert(lowBytes.toSeq, bigEndianConf)
    val high = convert(highBytes.toSeq, bigEndianConf)
    NumericInterval.safe(low, high)

given SoundnessNumericInterval[L: Ordering]: Soundness[L, NumericInterval[L]] with
  override def isSound(l: L, n: NumericInterval[L]): IsSound =
    if (n.containsNum(l)) IsSound.Sound
    else IsSound.NotSound(s"$n does not contain $l")

given NumericIntervalRange: IntervalRange[NumericInterval[Int]] with
  override def range(iv: NumericInterval[Int]): Option[Range] =
    Some(Range.inclusive(iv.low, iv.high))
  override def fromInt(l: Int, h: Int): NumericInterval[Int] = NumericInterval(l, h)