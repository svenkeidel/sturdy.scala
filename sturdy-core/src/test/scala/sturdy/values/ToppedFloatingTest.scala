package sturdy.values

import org.scalatest.funsuite.AnyFunSuite
import sturdy.values.floating.given

// the lattice operations of Topped must distinguish floating point values by their bits: Scala's == treats NaN as
// different from itself and 0.0 as equal to -0.0, although 1/0.0 != 1/-0.0
class ToppedFloatingTest extends AnyFunSuite:
  val negativeNaN: Double = java.lang.Double.longBitsToDouble(0xfff8000000000000L)

  test("NaN constants are equal to themselves"):
    assert(Topped.Actual(Double.NaN) == Topped.Actual(Double.NaN))
    assert(Topped.Actual(Float.NaN) == Topped.Actual(Float.NaN))
    assert(Topped.Actual(Double.NaN).hashCode == Topped.Actual(Double.NaN).hashCode)

  test("0.0 and -0.0 are different constants"):
    assert(Topped.Actual(0.0) != Topped.Actual(-0.0))
    assert(Topped.Actual(0.0f) != Topped.Actual(-0.0f))

  test("NaNs with different bits are different constants"):
    assert(Topped.Actual(Double.NaN) != Topped.Actual(negativeNaN))

  test("joining a NaN constant with itself is unchanged"):
    val joined = Join(Topped.Actual(Double.NaN), Topped.Actual(Double.NaN))
    assert(!joined.hasChanged)
    assert(joined.get == Topped.Actual(Double.NaN))
    val widened = Widen(Topped.Actual(Float.NaN), Topped.Actual(Float.NaN))
    assert(!widened.hasChanged)

  test("joining 0.0 and -0.0 yields Top"):
    assert(Join(Topped.Actual(0.0), Topped.Actual(-0.0)).get == Topped.Top)
    assert(Join(Topped.Actual(-0.0f), Topped.Actual(0.0f)).get == Topped.Top)

  test("other values are compared as before"):
    assert(Topped.Actual(1.5) == Topped.Actual(1.5))
    assert(Topped.Actual(3) == Topped.Actual(3))
    assert(Topped.Actual("a") != Topped.Actual("b"))
    assert(Join(Topped.Actual(3), Topped.Actual(3)).get == Topped.Actual(3))
    assert(Join(Topped.Actual(3), Topped.Actual(4)).get == Topped.Top)
