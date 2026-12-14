package sturdy.language.bytecode

import org.scalatest.funsuite.AnyFunSuite
import sturdy.language.bytecode.analyses.{IdSet, Interner}

import scala.util.Random

// IdSet (the sparse bitsets of the abstract objects and arrays of references) agrees with the sets of the standard
// library on random sets, of the same and of different interners
class IdSetTest extends AnyFunSuite:
  private val rnd = Random(42)

  // values whose ids are spread over many words: some small, some large
  private def randomValues(n: Int): Set[String] =
    Set.fill(n)(if rnd.nextBoolean() then s"v${rnd.nextInt(100)}" else s"v${rnd.nextInt(5000)}")

  private def check(i1: Interner[String], i2: Interner[String]): Unit =
    for _ <- 0 until 500 do
      val a = randomValues(rnd.nextInt(30))
      val b = if rnd.nextInt(4) == 0 then a.filter(_ => rnd.nextBoolean()) else randomValues(rnd.nextInt(30))
      val sa = IdSet.from(i1, a)
      val sb = IdSet.from(i2, b)
      assert(sa == a && a == sa && sa.hashCode == a.hashCode && sa.size == a.size)
      assert(sa.toSet == a)
      assert((sa ++ sb) == (a ++ b))
      assert((sa -- sb) == (a -- b))
      assert((sa diff sb) == (a diff b))
      assert(sa.subsetOf(sb) == a.subsetOf(b))
      assert(sb.subsetOf(sa ++ sb))
      assert((sa == sb) == (a == b))
      assert(sa.filter(_.length > 3) == a.filter(_.length > 3))
      assert(sa.filterNot(_.length > 3) == a.filterNot(_.length > 3))
      val x = s"v${rnd.nextInt(5000)}"
      assert((sa + x) == (a + x) && (sa - x) == (a - x) && sa.contains(x) == a.contains(x))
      assert(sa.exists(_.endsWith("7")) == a.exists(_.endsWith("7")))
      assert(sa.iterator.toList.sorted == a.toList.sorted)
      val each = List.newBuilder[String]
      sa.foreach(each += _)
      assert(each.result().sorted == a.toList.sorted)
      // the operations that do not change a set return it
      assert((sa ++ sa.filter(_ => rnd.nextBoolean())) eq sa)
      assert(sa.filter(_ => true) eq sa)
      assert((sa -- IdSet.from(i1, Set("absent"))) eq sa)

  test("IdSet agrees with Set for sets of one interner") {
    val i = Interner[String]()
    check(i, i)
  }

  test("IdSet agrees with Set for sets of different interners") {
    check(Interner[String](), Interner[String]())
  }
