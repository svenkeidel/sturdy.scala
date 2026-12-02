package sturdy.values.integer

import org.scalacheck.Gen
import org.scalacheck.Gen.Choose
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks
import sturdy.util.{Bounded, given}
import sturdy.util.GenInterval.*
import sturdy.values.{Join, MaybeChanged, PartialOrder, Widen}

import math.Ordering.Implicits.infixOrderingOps

/**
 * Lattice properties of [[NumericInterval]]: the partial order, join and widening.
 */
class NumericIntervalLatticeTest[I: Numeric: Choose: Bounded](specials: Seq[I]) extends AnyFunSuite with ScalaCheckPropertyChecks:

  val minValue: I = Bounded[I].minValue
  val maxValue: I = Bounded[I].maxValue

  val order: PartialOrder[NumericInterval[I]] = NumericIntervalOrdering[I]
  val join: Join[NumericInterval[I]] = NumericIntervalJoin[I]

  def leq(x: NumericInterval[I], y: NumericInterval[I]): Boolean = order.lteq(x, y)

  /** An interval together with a number it contains. */
  val genIntervalWithMember: Gen[(NumericInterval[I], I)] =
    genInterval[I](minValue, maxValue, specials*).map(iv => (NumericInterval(iv.low, iv.high), iv.included))

  val genNumericInterval: Gen[NumericInterval[I]] = genIntervalWithMember.map(_._1)

  val genBounds: Gen[Set[I]] =
    Gen.containerOf[Set, I](Gen.chooseNum(minValue, maxValue, specials*))

  /** A sub-interval of `iv`. */
  def genSubInterval(iv: NumericInterval[I]): Gen[NumericInterval[I]] =
    for {
      low <- Gen.chooseNum(iv.low, iv.high)
      high <- Gen.chooseNum(low, iv.high)
    } yield NumericInterval(low, high)

  /** An interval together with a sub-interval of it, which is distinct if possible. */
  val genIntervalWithSubInterval: Gen[(NumericInterval[I], NumericInterval[I])] =
    for {
      iv <- genNumericInterval
      sub <- genSubInterval(iv)
    } yield (iv, sub)

  def widen(bounds: Set[I]): Widen[NumericInterval[I]] = NumericIntervalWiden[I](bounds, minValue, maxValue)

  // Partial order

  test("order is reflexive") {
    forAll(genNumericInterval) { x =>
      leq(x, x) shouldBe true
    }
  }

  test("order is antisymmetric") {
    forAll(genIntervalWithSubInterval) { case (x, y) =>
      leq(y, x) shouldBe true
      leq(x, y) shouldBe (x == y)
    }
  }

  test("order is transitive") {
    val genChain = for {
      z <- genNumericInterval
      y <- genSubInterval(z)
      x <- genSubInterval(y)
    } yield (x, y, z)
    forAll(genChain) { case (x, y, z) =>
      leq(x, y) shouldBe true
      leq(y, z) shouldBe true
      leq(x, z) shouldBe true
    }
  }

  test("order coincides with set inclusion") {
    // every member of a sub-interval is a member of the interval
    val genMemberOfSubInterval = for {
      (x, y) <- genIntervalWithSubInterval
      n <- Gen.chooseNum(y.low, y.high)
    } yield (x, y, n)
    forAll(genMemberOfSubInterval) { case (x, y, n) =>
      leq(y, x) shouldBe true
      x.containsNum(n) shouldBe true
    }
    // an interval that is not below another has a member outside of it
    forAll(genNumericInterval, genNumericInterval) { (x, y) =>
      leq(y, x) shouldBe (x.containsNum(y.low) && x.containsNum(y.high))
    }
  }

  // Join

  test("join is sound") {
    forAll(genIntervalWithMember, genIntervalWithMember) { case ((x, m), (y, n)) =>
      val j = join(x, y).get
      j.containsNum(m) shouldBe true
      j.containsNum(n) shouldBe true
    }
  }

  test("join is an upper bound") {
    forAll(genNumericInterval, genNumericInterval) { (x, y) =>
      val j = join(x, y).get
      leq(x, j) shouldBe true
      leq(y, j) shouldBe true
    }
  }

  test("join is the least upper bound") {
    val genUpperBound = for {
      z <- genNumericInterval
      x <- genSubInterval(z)
      y <- genSubInterval(z)
    } yield (x, y, z)
    forAll(genUpperBound) { case (x, y, z) =>
      leq(join(x, y).get, z) shouldBe true
    }
    forAll(genNumericInterval, genNumericInterval) { (x, y) =>
      val j = join(x, y).get
      j.low shouldBe x.low.min(y.low)
      j.high shouldBe x.high.max(y.high)
    }
  }

  test("join is commutative, associative and idempotent") {
    forAll(genNumericInterval, genNumericInterval, genNumericInterval) { (x, y, z) =>
      join(x, y).get shouldBe join(y, x).get
      join(join(x, y).get, z).get shouldBe join(x, join(y, z).get).get
      join(x, x).get shouldBe x
    }
  }

  test("join is consistent with the order") {
    forAll(genNumericInterval, genNumericInterval) { (x, y) =>
      (join(x, y).get == y) shouldBe leq(x, y)
    }
  }

  test("join reports a change exactly if the result differs from the first argument") {
    forAll(genNumericInterval, genNumericInterval) { (x, y) =>
      val result = join(x, y)
      result.hasChanged shouldBe (result.get != x)
      result.hasChanged shouldBe !leq(y, x)
    }
  }

  // Widening

  test("widen is an upper bound") {
    forAll(genBounds, genNumericInterval, genNumericInterval) { (bounds, x, y) =>
      val w = widen(bounds)(x, y).get
      leq(x, w) shouldBe true
      leq(y, w) shouldBe true
    }
  }

  test("widen is sound") {
    forAll(genBounds, genIntervalWithMember, genIntervalWithMember) { case (bounds, (x, m), (y, n)) =>
      val w = widen(bounds)(x, y).get
      w.containsNum(m) shouldBe true
      w.containsNum(n) shouldBe true
    }
  }

  test("widen does not change the first argument if it already contains the second") {
    forAll(genBounds, genNumericInterval, genNumericInterval) { (bounds, x, y) =>
      val xy = join(x, y).get
      val result = widen(bounds)(xy, y)
      result.hasChanged shouldBe false
      result.get shouldBe xy
    }
  }

  test("widen jumps to the next bound or to the extremes") {
    forAll(genBounds, genNumericInterval, genNumericInterval) { (bounds, x, y) =>
      val w = widen(bounds)(x, y).get
      // the widened bound is the next bound below y.low (above y.high), there is no bound in between
      if y.low < x.low then {
        (bounds.contains(w.low) || w.low == minValue) shouldBe true
        bounds.exists(b => w.low < b && b <= y.low) shouldBe false
      } else {
        w.low shouldBe x.low
      }
      if y.high > x.high then {
        (bounds.contains(w.high) || w.high == maxValue) shouldBe true
        bounds.exists(b => y.high <= b && b < w.high) shouldBe false
      } else {
        w.high shouldBe x.high
      }
    }
  }

  test("widen reports a change exactly if the result differs from the first argument") {
    forAll(genBounds, genNumericInterval, genNumericInterval) { (bounds, x, y) =>
      val result = widen(bounds)(x, y)
      result.hasChanged shouldBe (result.get != x)
    }
  }

  test("widening ascending chains terminates") {
    forAll(genBounds, Gen.nonEmptyListOf(genNumericInterval)) { (bounds, ivs) =>
      val w = widen(bounds)
      // each bound of the widened interval can only change to a bound in `bounds` or to the extremes
      val maxChanges = 2 * (bounds.size + 1)
      var current = ivs.head
      var changes = 0
      for (iv <- ivs.tail ++ ivs.reverse)
        val next = w(current, iv)
        if (next.hasChanged) changes += 1
        leq(current, next.get) shouldBe true
        current = next.get
      changes should be <= maxChanges
    }
  }

class NumericIntervalIntLatticeTest extends NumericIntervalLatticeTest[Int](
  specials = List(Int.MinValue, -1, 0, 1, Int.MaxValue)
)

class NumericIntervalLongLatticeTest extends NumericIntervalLatticeTest[Long](
  specials = List(Long.MinValue, -1, 0, 1, Long.MaxValue)
)
