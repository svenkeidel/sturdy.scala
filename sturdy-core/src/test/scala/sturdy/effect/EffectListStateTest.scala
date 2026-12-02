package sturdy.effect

import org.scalatest.funsuite.AnyFunSuite

import scala.collection.immutable.ArraySeq

class EffectListStateTest extends AnyFunSuite:

  test("equal states have equal hash codes"):
    val s1 = EffectListState(Seq(1, Map("x" -> 2), List(3)))
    val s2 = EffectListState(Seq(1, Map("x" -> 2), List(3)))
    assert(s1 == s2)
    assert(s1.hashCode == s2.hashCode)

  test("equality and hash code agree with Seq"):
    val s = EffectListState(Seq(1, "a", None))
    val seq = ArraySeq[Any](1, "a", None)
    assert(s == seq)
    assert(seq == s)
    assert(s.hashCode == seq.hashCode)

  test("states with different elements are different"):
    val s1 = EffectListState(Seq(1, 2))
    assert(s1 != EffectListState(Seq(1, 3)))
    assert(s1 != EffectListState(Seq(1, 2, 3)))
    // also when the hash codes have been computed
    val s2 = EffectListState(Seq(2, 1))
    s1.hashCode; s2.hashCode
    assert(s1 != s2)

  test("the hash code is computed once"):
    var hashed = 0
    class Counted:
      override def hashCode: Int = { hashed += 1; 42 }
    val s = EffectListState(Seq(Counted()))
    s.hashCode; s.hashCode; (("dom", s)).hashCode
    assert(hashed == 1)

  test("states can be used as keys of hash maps"):
    val m = scala.collection.mutable.Map[(Int, EffectListState), Int]()
    m.put((1, EffectListState(Seq("a", 1))), 10)
    assert(m.get((1, EffectListState(Seq("a", 1)))).contains(10))
    assert(m.get((1, EffectListState(Seq("a", 2)))).isEmpty)
