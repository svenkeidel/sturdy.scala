package sturdy.effect.store

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*
import sturdy.data.{*, given}
import sturdy.effect.{EffectList, EffectStack, GlobalMonotone}
import sturdy.values.{*, given}
import sturdy.values.references.AbstractAddr

class AStoreMonotoneTest extends AnyFunSuite:
  // a set of addresses; a single address counts as strong, which the monotone store ignores
  case class Addrs(as: Set[String]) extends AbstractAddr[String]:
    override def isEmpty: Boolean = as.isEmpty
    override def isStrong: Boolean = as.size == 1
    override def reduce[B](f: String => B)(using Join[B]): B = as.iterator.map(f).reduce((b1, b2) => Join(b1, b2).get)
    override def iterator: Iterator[String] = as.iterator
  def at(as: String*): Addrs = Addrs(as.toSet)

  given Finite[String] with {}
  given Join[Set[Int]] = (v1: Set[Int], v2: Set[Int]) => MaybeChanged(v1 ++ v2, v1)
  given Widen[Set[Int]] = (v1: Set[Int], v2: Set[Int]) => MaybeChanged(v1 ++ v2, v1)

  def newStore: AStoreMonotone[String, Addrs, Set[Int]] = new AStoreMonotone(Map())

  test("writes are weak and the version increases exactly when the store grows") {
    val store = newStore
    store.version shouldBe 0
    store.write(at("x"), Set(1))
    store.version shouldBe 1
    store.write(at("x"), Set(2))
    store.read(at("x")) shouldBe JOptionA.Some(Set(1, 2))
    store.version shouldBe 2
    val before = store.getState
    store.write(at("x"), Set(1))
    store.version shouldBe 2
    store.getState should be theSameInstanceAs before
    store.free(at("x"))
    store.setBottom
    store.read(at("x")) shouldBe JOptionA.Some(Set(1, 2))
    store.version shouldBe 2
  }

  test("an effect list leaves the store out") {
    val store = newStore
    EffectList(store).effects shouldBe empty
  }

  test("the store is threaded through alternative computations, not forked and joined") {
    val store = newStore
    val effects = EffectStack(store)
    store.write(at("x"), Set(0))
    var seenBySecond: JOptionA[Set[Int]] = null
    effects.joinComputations {
      store.write(at("x"), Set(1))
    } {
      seenBySecond = store.read(at("x"))
      store.write(at("y"), Set(2))
    }
    // the second alternative runs in the state that the first one left
    seenBySecond shouldBe JOptionA.Some(Set(0, 1))
    store.read(at("x")) shouldBe JOptionA.Some(Set(0, 1))
    store.read(at("y")) shouldBe JOptionA.Some(Set(2))
    store.version shouldBe 3
  }

  test("alternatives without a result keep their writes") {
    val store = newStore
    val effects = EffectStack(store)
    given Join[Int] = (a: Int, b: Int) => MaybeChanged(a max b, a)
    try effects.joinComputations[Int] {
      store.write(at("x"), Set(1))
      throw sturdy.effect.RecurrentCall(())
    } {
      store.write(at("x"), Set(2))
      throw sturdy.effect.RecurrentCall(())
    } catch case _: sturdy.effect.RecurrentCall => ()
    store.read(at("x")) shouldBe JOptionA.Some(Set(1, 2))
  }
