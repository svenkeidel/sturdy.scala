package sturdy.values.floating

import sturdy.{IsSound, Soundness}
import sturdy.values.Abstractly
import sturdy.values.Join
import sturdy.values.MaybeChanged
import sturdy.values.Widen
import sturdy.values.PartialOrder
import sturdy.values.Topped
import sturdy.values.ordering.*

import scala.collection.mutable.ArrayBuffer

object FloatInterval:
  /** All floats, including NaN. */
  val Top: FloatInterval = FloatInterval(Float.NegativeInfinity, Float.PositiveInfinity, nan = true)

  /** The empty set of floats. */
  val Bottom: FloatInterval = FloatInterval(Float.PositiveInfinity, Float.NegativeInfinity, nan = false)

  /** Only NaN. */
  val NaN: FloatInterval = FloatInterval(Float.PositiveInfinity, Float.NegativeInfinity, nan = true)

  def constant(f: Float): FloatInterval =
    if (f.isNaN) NaN else FloatInterval(normalize(f), normalize(f))

  /** Creates an interval from a range and a set of special values. */
  def apply(l: Float, h: Float, specials: FloatSpecials): FloatInterval =
    var iv = FloatInterval(normalize(l), normalize(h), specials.nan)
    if (specials.negInfinity) iv = iv.join(constant(Float.NegativeInfinity))
    if (specials.posInfinity) iv = iv.join(constant(Float.PositiveInfinity))
    if (specials.negZero) iv = iv.join(constant(0.0f))
    iv

  /** Smallest interval that contains all given floats. */
  def hull(fs: Iterable[Float]): FloatInterval =
    var l = Float.PositiveInfinity
    var h = Float.NegativeInfinity
    var nan = false
    for (f <- fs)
      if (f.isNaN)
        nan = true
      else
        if (f < l) l = f
        if (f > h) h = f
    if (l > h) FloatInterval(Float.PositiveInfinity, Float.NegativeInfinity, nan)
    else FloatInterval(normalize(l), normalize(h), nan)

  /**
   * Lifts a float operation that, on the regions between the representatives of its arguments, is monotone in each
   * argument and that produces NaN only at representatives or on regions bounded by a representative.
   * NaN in an argument yields NaN.
   */
  def liftUnary(x: FloatInterval, splitPoints: Float*)(f: Float => Float): FloatInterval =
    val iv = hull(x.representatives(splitPoints*).map(f))
    iv.withNaN(iv.nan || x.nan)

  def liftBinary(x: FloatInterval, y: FloatInterval, xSplitPoints: Seq[Float] = Seq(), ySplitPoints: Seq[Float] = Seq())(f: (Float, Float) => Float): FloatInterval =
    val xs = x.representatives(xSplitPoints*)
    val ys = y.representatives(ySplitPoints*)
    val iv = hull(for (a <- xs; b <- ys) yield f(a, b))
    iv.withNaN(iv.nan || x.nan || y.nan)

  /** -0.0 and +0.0 are both represented by the bound 0.0. */
  private inline def normalize(f: Float): Float = if (f == 0.0f) 0.0f else f

/**
 * An interval of floating point numbers.
 *
 * The interval represents all floats `f` with `l <= f && f <= h` (in IEEE 754 comparison, i.e., the bounds may be
 * infinite and both -0.0 and +0.0 are contained whenever 0 lies within the bounds) and additionally NaN if `nan` is
 * true. The range is empty if `l = +∞` and `h = -∞`, which allows to represent the interval containing only NaN.
 */
case class FloatInterval(l: Float, h: Float, nan: Boolean = false):
  if (l.isNaN || h.isNaN)
    throw new IllegalArgumentException(s"Interval bounds must not be NaN: [$l,$h]")
  if (l > h && !(l == Float.PositiveInfinity && h == Float.NegativeInfinity))
    throw new IllegalArgumentException(s"Empty intervals are illegal [$l,$h]")

  /** True if the interval contains no number (it may still contain NaN). */
  inline def isRangeEmpty: Boolean = l > h

  inline def isBottom: Boolean = isRangeEmpty && !nan

  def contains(f: Float): Boolean =
    if (f.isNaN) nan else l <= f && f <= h

  def containsZero: Boolean = l <= 0 && 0 <= h

  def isConstant: Boolean = !nan && l == h

  def join(other: FloatInterval): FloatInterval =
    if (this.isRangeEmpty) FloatInterval(other.l, other.h, this.nan || other.nan)
    else if (other.isRangeEmpty) FloatInterval(this.l, this.h, this.nan || other.nan)
    else FloatInterval(Math.min(l, other.l), Math.max(h, other.h), nan || other.nan)

  def withNaN(b: Boolean): FloatInterval = if (b == nan) this else copy(nan = b)

  def +(y: FloatInterval): FloatInterval = FloatInterval.liftBinary(this, y)(_ + _)
  def -(y: FloatInterval): FloatInterval = FloatInterval.liftBinary(this, y)(_ - _)
  def *(y: FloatInterval): FloatInterval = FloatInterval.liftBinary(this, y)(_ * _)
  def /(y: FloatInterval): FloatInterval = FloatInterval.liftBinary(this, y)(_ / _)

  /**
   * Values of this interval at which a monotone (piecewise in each argument) float operation needs to be evaluated
   * to obtain the bounds of its result: the bounds, both signed zeros, the largest finite values if the interval
   * contains finite values and infinities, and the given additional split points that lie within the interval.
   */
  def representatives(splitPoints: Float*): ArrayBuffer[Float] =
    val reps = ArrayBuffer[Float]()
    if (!isRangeEmpty)
      reps += l
      reps += h
      if (containsZero)
        reps += 0.0f
        reps += -0.0f
      if (l == Float.NegativeInfinity && h > Float.NegativeInfinity)
        reps += -Float.MaxValue
      if (h == Float.PositiveInfinity && l < Float.PositiveInfinity)
        reps += Float.MaxValue
      for (p <- splitPoints if l <= p && p <= h)
        reps += p
    reps

  override def toString: String =
    val range = if (isRangeEmpty) "∅" else s"[$l,$h]"
    if (nan) s"$range∪{NaN}" else range

given Abstractly[Float, FloatInterval] with
  override def apply(d: Float): FloatInterval = FloatInterval.constant(d)

given PartialOrder[FloatInterval] with
  override def lteq(x: FloatInterval, y: FloatInterval): Boolean =
    (x.isRangeEmpty || (y.l <= x.l && x.h <= y.h)) && (!x.nan || y.nan)

given JoinFfloatInterval: Join[FloatInterval] with
  override def apply(v1: FloatInterval, v2: FloatInterval): MaybeChanged[FloatInterval] =
    MaybeChanged(v1.join(v2), v1)

given WidenFloatInterval: Widen[FloatInterval] with
  override def apply(v1: FloatInterval, v2: FloatInterval): MaybeChanged[FloatInterval] =
    val nan = v1.nan || v2.nan
    val result =
      if (v2.isRangeEmpty)
        v1.withNaN(nan)
      else if (v1.isRangeEmpty)
        FloatInterval(v2.l, v2.h, nan)
      else
        val low = if (v1.l <= v2.l) v1.l else Float.NegativeInfinity
        val high = if (v1.h >= v2.h) v1.h else Float.PositiveInfinity
        FloatInterval(low, high, nan)
    MaybeChanged(result, v1)

given FloatIntervalFloatOps: FloatOps[Float, FloatInterval] = new IntervalFloatOps {}

/**
 * Sound interval abstraction of [[ConcreteFloatOps]].
 *
 * Since rounding to nearest is monotone, evaluating monotone float operations at the representatives of their
 * arguments with float arithmetic yields sound bounds, no outward rounding is necessary.
 */
trait IntervalFloatOps extends FloatOps[Float, FloatInterval]:
  import FloatInterval.{liftUnary, liftBinary}

  def floatingLit(f: Float): FloatInterval = FloatInterval.constant(f)

  override def NaN: FloatInterval = FloatInterval.NaN
  override def posInfinity: FloatInterval = FloatInterval.constant(Float.PositiveInfinity)
  override def negInfinity: FloatInterval = FloatInterval.constant(Float.NegativeInfinity)

  // Random.nextFloat returns a float in [0, 1)
  def randomFloat(): FloatInterval = FloatInterval(0, 1)

  def add(v1: FloatInterval, v2: FloatInterval): FloatInterval = liftBinary(v1, v2)(_ + _)
  def sub(v1: FloatInterval, v2: FloatInterval): FloatInterval = liftBinary(v1, v2)(_ - _)
  def mul(v1: FloatInterval, v2: FloatInterval): FloatInterval = liftBinary(v1, v2)(_ * _)
  def div(v1: FloatInterval, v2: FloatInterval): FloatInterval = liftBinary(v1, v2)(_ / _)

  def min(v1: FloatInterval, v2: FloatInterval): FloatInterval = liftBinary(v1, v2)(Math.min)
  def max(v1: FloatInterval, v2: FloatInterval): FloatInterval = liftBinary(v1, v2)(Math.max)

  def absolute(v: FloatInterval): FloatInterval = liftUnary(v)(Math.abs)
  def negated(v: FloatInterval): FloatInterval = liftUnary(v)(f => -f)
  def sqrt(v: FloatInterval): FloatInterval = liftUnary(v)(f => Math.sqrt(f).toFloat)
  def ceil(v: FloatInterval): FloatInterval = liftUnary(v)(_.ceil)
  def floor(v: FloatInterval): FloatInterval = liftUnary(v)(_.floor)
  def truncate(v: FloatInterval): FloatInterval = liftUnary(v)(f => if (f < 0) f.ceil else f.floor)
  def nearest(v: FloatInterval): FloatInterval = liftUnary(v)(ConcreteFloatOps.nearest)

  def copysign(v: FloatInterval, sign: FloatInterval): FloatInterval =
    // The sign bit of NaN is unknown, hence a NaN sign may yield both signs.
    val signs = if (sign.nan) sign.join(FloatInterval(-1, 1)).withNaN(false) else sign
    liftBinary(v, signs)(Math.copySign)

  /**
   * Power with the semantics of `Math.pow` on doubles, rounded to float.
   * (Note that [[ConcreteFloatOps]] does not support pow on floats.)
   */
  def pow(base: FloatInterval, exponent: FloatInterval): FloatInterval =
    def p(b: Float, e: Float): Float = Math.pow(b, e).toFloat
    val expIsInteger = exponent.isConstant && exponent.l.isWhole
    // pow(NaN, ±0) = 1, otherwise pow(NaN, e) = NaN
    val fromNaNBase =
      if (!base.nan) FloatInterval.Bottom
      else
        val one = if (exponent.containsZero) FloatInterval.constant(1) else FloatInterval.Bottom
        val nan = exponent.nan || !exponent.isRangeEmpty && (exponent.l != 0 || exponent.h != 0)
        one.withNaN(nan)
    // pow(b, NaN) = NaN
    val fromNaNExponent = if (exponent.nan && !base.isRangeEmpty) FloatInterval.NaN else FloatInterval.Bottom
    val baseNoNaN = base.withNaN(false)
    val expNoNaN = exponent.withNaN(false)
    // On non-negative bases, pow is monotone in each argument on the regions split at base 1 and exponent 0.
    val nonNegBase =
      if (baseNoNaN.h < 0) FloatInterval.Bottom
      else FloatInterval(Math.max(baseNoNaN.l, 0f), baseNoNaN.h)
    val fromNonNegBase = liftBinary(nonNegBase, expNoNaN, Seq(1f), Seq())(p)
    // On negative bases, the magnitude is pow(|b|, e), the sign depends on the parity of the exponent,
    // and the result is NaN for non-integer exponents.
    val fromNegBase =
      if (baseNoNaN.isRangeEmpty || baseNoNaN.l >= 0) FloatInterval.Bottom
      else if (expIsInteger)
        liftBinary(FloatInterval(baseNoNaN.l, Math.min(baseNoNaN.h, -0f)), expNoNaN, Seq(-1f), Seq())(p)
      else
        val negAbs = FloatInterval(Math.max(-baseNoNaN.h, 0f), -baseNoNaN.l)
        val magnitude = liftBinary(negAbs, expNoNaN, Seq(1f), Seq())(p)
        val signed = magnitude.join(liftUnary(magnitude.withNaN(false))(f => -f))
        signed.withNaN(true)
    fromNaNBase.join(fromNaNExponent).join(fromNonNegBase).join(fromNegBase)

  /** IEEE 754 remainder with the semantics of `Math.IEEEremainder`, rounded to float. */
  override def remainder(dividend: FloatInterval, divisor: FloatInterval): FloatInterval =
    if (dividend.isConstant && divisor.isConstant)
      return FloatInterval.constant(Math.IEEEremainder(dividend.l, divisor.l).toFloat)
    // NaN if an argument is NaN, the dividend is infinite, or the divisor is zero
    val nan = dividend.nan || divisor.nan ||
      dividend.l == Float.NegativeInfinity || dividend.h == Float.PositiveInfinity ||
      divisor.containsZero
    val finiteDividend = !dividend.isRangeEmpty && !(dividend.l == dividend.h && dividend.l.isInfinite)
    val nonZeroDivisor = !divisor.isRangeEmpty && !(divisor.l == 0 && divisor.h == 0)
    if (!finiteDividend || !nonZeroDivisor)
      FloatInterval.Bottom.withNaN(nan)
    else
      // |r| <= |dividend| and |r| <= |divisor| / 2
      val maxAbsDividend = Math.min(Math.max(-dividend.l, dividend.h), Float.MaxValue)
      val maxAbsDivisor = Math.max(-divisor.l, divisor.h).toDouble
      val minAbsDivisor = if (divisor.containsZero) 0d else Math.min(Math.abs(divisor.l), Math.abs(divisor.h)).toDouble
      if (maxAbsDividend <= minAbsDivisor / 2)
        // the remainder is the dividend itself
        FloatInterval(Math.max(dividend.l, -Float.MaxValue), Math.min(dividend.h, Float.MaxValue), nan)
      else
        val halfDivisor = maxAbsDivisor / 2
        val halfDivisorUp = if (halfDivisor.toFloat.toDouble < halfDivisor) Math.nextUp(halfDivisor.toFloat) else halfDivisor.toFloat
        val bound = Math.min(maxAbsDividend, halfDivisorUp)
        FloatInterval(-bound, bound, nan)

given FloatIntervalOrderingOps: OrderingOps[FloatInterval, Topped[Boolean]] with
  private def result(canBeTrue: Boolean, canBeFalse: Boolean): Topped[Boolean] =
    if (canBeTrue && !canBeFalse) Topped.Actual(true)
    else if (!canBeTrue && canBeFalse) Topped.Actual(false)
    else Topped.Top

  def lt(iv1: FloatInterval, iv2: FloatInterval): Topped[Boolean] =
    val ranges = !iv1.isRangeEmpty && !iv2.isRangeEmpty
    result(
      canBeTrue = ranges && iv1.l < iv2.h,
      canBeFalse = iv1.nan || iv2.nan || (ranges && iv1.h >= iv2.l)
    )
  def le(iv1: FloatInterval, iv2: FloatInterval): Topped[Boolean] =
    val ranges = !iv1.isRangeEmpty && !iv2.isRangeEmpty
    result(
      canBeTrue = ranges && iv1.l <= iv2.h,
      canBeFalse = iv1.nan || iv2.nan || (ranges && iv1.h > iv2.l)
    )

given FloatIntervalEqOps: EqOps[FloatInterval, Topped[Boolean]] with
  private def canBeEqual(iv1: FloatInterval, iv2: FloatInterval): Boolean =
    !iv1.isRangeEmpty && !iv2.isRangeEmpty && iv1.l <= iv2.h && iv2.l <= iv1.h
  private def canBeUnequal(iv1: FloatInterval, iv2: FloatInterval): Boolean =
    iv1.nan || iv2.nan ||
      (!iv1.isRangeEmpty && !iv2.isRangeEmpty && !(iv1.l == iv1.h && iv1.h == iv2.l && iv2.l == iv2.h))

  override def equ(iv1: FloatInterval, iv2: FloatInterval): Topped[Boolean] =
    (canBeEqual(iv1, iv2), canBeUnequal(iv1, iv2)) match
      case (true, false) => Topped.Actual(true)
      case (false, true) => Topped.Actual(false)
      case _ => Topped.Top
  override def neq(iv1: FloatInterval, iv2: FloatInterval): Topped[Boolean] =
    (canBeEqual(iv1, iv2), canBeUnequal(iv1, iv2)) match
      case (true, false) => Topped.Actual(false)
      case (false, true) => Topped.Actual(true)
      case _ => Topped.Top

given SoundnessFloatInterval: Soundness[Float, FloatInterval] with
  override def isSound(f: Float, iv: FloatInterval): IsSound =
    if (iv.contains(f))
      IsSound.Sound
    else
      IsSound.NotSound(s"Float $f not in interval $iv")
