package sturdy.data

import org.scalatest.funsuite.AnyFunSuite
import sturdy.values.{Join, MaybeChanged}

import scala.util.Random

// SharedMap agrees with HashMap on all operations, and its join with JoinMap
class SharedMapTest extends AnyFunSuite:
  // values: sets of small integers, joined by union
  given Join[Set[Int]] = (s1, s2) =>
    val u = s1 ++ s2
    MaybeChanged(u, u.size != s1.size)

  private def randomMap(rnd: Random, base: Map[String, Set[Int]], ops: Int): Map[String, Set[Int]] =
    var m = base
    for _ <- 0 until ops do
      val k = s"k${rnd.nextInt(200)}"
      rnd.nextInt(4) match
        case 0 => m = m.removed(k)
        case _ => m = m.updated(k, m.getOrElse(k, Set()) + rnd.nextInt(5))
    m

  test("operations agree with HashMap"):
    val rnd = Random(1)
    for _ <- 0 until 300 do
      val ref = randomMap(rnd, Map(), rnd.nextInt(300))
      val shared = SharedMap.from(ref)
      assert(shared.size == ref.size)
      assert(shared == ref && ref == shared)
      assert(shared.hashCode == ref.hashCode)
      assert(shared.toMap == ref)
      for i <- 0 until 220 do assert(shared.get(s"k$i") == ref.get(s"k$i"))
      // derived maps stay SharedMaps
      val derived = randomMap(rnd, shared, rnd.nextInt(50))
      assert(derived.isInstanceOf[SharedMap[?, ?]])
      assert(derived == SharedMap.from(derived.toList))
      assert(derived.hashCode == derived.toList.toMap.hashCode)
      assert(derived.filter(_._2.size > 1).isInstanceOf[SharedMap[?, ?]])

  test("joins agree with the join of HashMaps and detect changes"):
    val rnd = Random(2)
    val join = summon[Join[Map[String, Set[Int]]]]
    for _ <- 0 until 500 do
      val base = SharedMap.from(randomMap(rnd, Map(), rnd.nextInt(200)))
      // two maps derived from a common base share most of their subtrees
      val m1 = randomMap(rnd, base, rnd.nextInt(20))
      val m2 = if rnd.nextBoolean() then randomMap(rnd, base, rnd.nextInt(20)) else randomMap(rnd, Map(), rnd.nextInt(100))
      val expected = m2.foldLeft(m1.toMap) { case (acc, (k, v)) => acc.updated(k, acc.getOrElse(k, Set()) ++ v) }
      val joined = join(m1, m2)
      assert(joined.get == expected)
      assert(joined.hasChanged == (joined.get != m1))
      if !joined.hasChanged then assert(joined.get eq m1)
      assert(joined.get.isInstanceOf[SharedMap[?, ?]])
      // joining a map into a larger one that contains it changes nothing
      val again = join(joined.get, m1)
      assert(!again.hasChanged && (again.get eq joined.get))
