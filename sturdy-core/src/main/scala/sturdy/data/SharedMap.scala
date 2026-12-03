package sturdy.data

import sturdy.values.{Changed, MaybeChanged, Unchanged}

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import scala.collection.immutable.{AbstractMap, Map}
import scala.collection.mutable.ReusableBuilder
import scala.collection.{MapFactory, mutable}
import scala.util.hashing.MurmurHash3

/**
 * An immutable map whose joins take time proportional to the parts of the maps that differ.
 *
 * Keys are interned to integers (`SharedMap.Interner`), and the entries are stored in a little-endian Patricia trie
 * over the integers (Okasaki and Gill, "Fast Mergeable Integer Maps"). The shape of the trie only depends on the set of
 * keys, so maps that were derived from each other share all subtrees that were not changed, and
 *   - joins and widenings (`combine`) skip shared (identical) subtrees and identical values, and return the first map
 *     itself if the second one does not add anything;
 *   - every node caches the hash code of its entries (in the form of `MurmurHash3.mapHash`, so that the hash code is
 *     the same as the one of other maps with the same entries), and equality skips shared subtrees and compares
 *     hash codes first.
 *
 * Iteration is in the order of the interned integers of the keys.
 */
final class SharedMap[K, +V] private[data] (private[data] val root: SharedMap.Node) extends AbstractMap[K, V]:
  import SharedMap.*

  override def size: Int = root.size
  override def knownSize: Int = root.size
  override def isEmpty: Boolean = root.size == 0

  override def get(key: K): Option[V] =
    val id = Interner.lookup(key)
    if id < 0 then None
    else
      val t = root.find(id)
      if t == null then None else Some(t.value.asInstanceOf[V])

  override def contains(key: K): Boolean =
    val id = Interner.lookup(key)
    id >= 0 && root.find(id) != null

  override def updated[V1 >: V](key: K, value: V1): SharedMap[K, V1] =
    val id = Interner.intern(key)
    val t = root.find(id)
    if t != null && (t.value.asInstanceOf[AnyRef] eq value.asInstanceOf[AnyRef]) then this
    else new SharedMap(root.insert(Tip(id, key, value)))

  override def removed(key: K): SharedMap[K, V] =
    val id = Interner.lookup(key)
    if id < 0 then this
    else
      val r = root.remove(id)
      if r eq root then this else new SharedMap(r)

  override def iterator: Iterator[(K, V)] = root.tips.map(t => (t.key.asInstanceOf[K], t.value.asInstanceOf[V]))
  override def keysIterator: Iterator[K] = root.tips.map(_.key.asInstanceOf[K])
  override def valuesIterator: Iterator[V] = root.tips.map(_.value.asInstanceOf[V])
  override def foreachEntry[U](f: (K, V) => U): Unit = root.foreachTip(t => f(t.key.asInstanceOf[K], t.value.asInstanceOf[V]))

  override def empty: SharedMap[K, V] = SharedMap.empty
  override def mapFactory: MapFactory[Map] = SharedMap.asInstanceOf[MapFactory[Map]]

  override def hashCode(): Int = root.hash

  override def equals(that: Any): Boolean = that match
    case that: SharedMap[?, ?] => (this eq that) || root.sameAs(that.root)
    case _ => super.equals(that)

  override protected def className: String = "SharedMap"

object SharedMap extends MapFactory[SharedMap]:
  // interns keys to non-negative integers; the integers are never freed
  object Interner:
    private val ids = ConcurrentHashMap[Any, Integer]()
    private val next = AtomicInteger()
    def intern(key: Any): Int =
      val id = ids.get(key)
      if id != null then id else ids.computeIfAbsent(key, _ => next.getAndIncrement())
    // -1 if the key was never interned (then no map contains it)
    def lookup(key: Any): Int =
      val id = ids.get(key)
      if id == null then -1 else id

  private val emptyNode: Node = Empty
  private val emptyMap: SharedMap[Any, Nothing] = new SharedMap(emptyNode)

  override def empty[K, V]: SharedMap[K, V] = emptyMap.asInstanceOf[SharedMap[K, V]]

  override def from[K, V](it: IterableOnce[(K, V)]): SharedMap[K, V] = it match
    case m: SharedMap[K, V] @unchecked => m
    case _ =>
      var root = emptyNode
      it.iterator.foreach((k, v) => root = root.insert(Tip(Interner.intern(k), k, v)))
      new SharedMap(root)

  override def newBuilder[K, V]: mutable.Builder[(K, V), SharedMap[K, V]] = new ReusableBuilder[(K, V), SharedMap[K, V]]:
    private var root = emptyNode
    override def clear(): Unit = root = emptyNode
    override def result(): SharedMap[K, V] = new SharedMap(root)
    override def addOne(elem: (K, V)): this.type =
      root = root.insert(Tip(Interner.intern(elem._1), elem._1, elem._2))
      this

  /**
   * Joins (or widens) the entries of m2 into m1 with `combine`. Subtrees and values that m1 and m2 share are skipped;
   * the result is m1 itself (and unchanged) if m2 adds nothing to m1.
   */
  def combine[K, V](m1: SharedMap[K, V], m2: SharedMap[K, V], combine: (V, V) => MaybeChanged[V]): MaybeChanged[SharedMap[K, V]] =
    if m1.root eq m2.root then Unchanged(m1)
    else
      val f = combine.asInstanceOf[(Any, Any) => MaybeChanged[Any]]
      val r = union(m1.root, m2.root, f)
      if r eq m1.root then Unchanged(m1) else Changed(new SharedMap(r))

  // ---------------------------------------------------------------------------------------------------------------
  // the Patricia trie

  // the hash of the entries, accumulated like in MurmurHash3.mapHash: a sum, b xor, c product (of h | 1)
  private def finalHash(a: Int, b: Int, c: Int, n: Int): Int =
    if n == 0 then MurmurHash3.mapHash(Map.empty)
    else
      var h = MurmurHash3.mapSeed
      h = MurmurHash3.mix(h, a)
      h = MurmurHash3.mix(h, b)
      h = MurmurHash3.mixLast(h, c)
      MurmurHash3.finalizeHash(h, n)

  private[data] sealed abstract class Node:
    def size: Int
    def a: Int
    def b: Int
    def c: Int
    lazy val hash: Int = finalHash(a, b, c, size)

    final def find(id: Int): Tip =
      var n = this
      while true do
        n match
          case t: Tip => return if t.id == id then t else null
          case bin: Bin =>
            if !matchPrefix(id, bin.prefix, bin.mask) then return null
            n = if zero(id, bin.mask) then bin.left else bin.right
          case _ => return null
      null

    final def insert(t: Tip): Node = this match
      case Empty => t
      case s: Tip =>
        if s.id == t.id then
          if s.value.asInstanceOf[AnyRef] eq t.value.asInstanceOf[AnyRef] then s else t
        else link(t.id, t, s.id, s)
      case bin: Bin =>
        if matchPrefix(t.id, bin.prefix, bin.mask) then
          if zero(t.id, bin.mask) then
            val l = bin.left.insert(t)
            if l eq bin.left then bin else Bin(bin.prefix, bin.mask, l, bin.right)
          else
            val r = bin.right.insert(t)
            if r eq bin.right then bin else Bin(bin.prefix, bin.mask, bin.left, r)
        else link(t.id, t, bin.prefix, bin)

    final def remove(id: Int): Node = this match
      case Empty => this
      case t: Tip => if t.id == id then Empty else t
      case bin: Bin =>
        if !matchPrefix(id, bin.prefix, bin.mask) then bin
        else if zero(id, bin.mask) then
          val l = bin.left.remove(id)
          if l eq bin.left then bin else mkBin(bin.prefix, bin.mask, l, bin.right)
        else
          val r = bin.right.remove(id)
          if r eq bin.right then bin else mkBin(bin.prefix, bin.mask, bin.left, r)

    final def tips: Iterator[Tip] = this match
      case Empty => Iterator.empty
      case t: Tip => Iterator.single(t)
      case bin: Bin => bin.left.tips ++ bin.right.tips

    final def foreachTip(f: Tip => Unit): Unit = this match
      case Empty =>
      case t: Tip => f(t)
      case bin: Bin =>
        bin.left.foreachTip(f)
        bin.right.foreachTip(f)

    // structural equality; the trie of a set of keys is unique
    final def sameAs(that: Node): Boolean =
      (this eq that) || (size == that.size && hash == that.hash && ((this, that) match
        case (t1: Tip, t2: Tip) => t1.id == t2.id && t1.value == t2.value
        case (b1: Bin, b2: Bin) => b1.prefix == b2.prefix && b1.mask == b2.mask && b1.left.sameAs(b2.left) && b1.right.sameAs(b2.right)
        case _ => false))

  private[data] case object Empty extends Node:
    def size = 0
    def a = 0
    def b = 0
    def c = 1

  private[data] final class Tip(val id: Int, val key: Any, val value: Any) extends Node:
    // the hash of the entry, computed on demand (hashes of abstract values are deep)
    private lazy val h = (key, value).##
    def size = 1
    def a: Int = h
    def b: Int = h
    def c: Int = h | 1

  private[data] final class Bin(val prefix: Int, val mask: Int, val left: Node, val right: Node) extends Node:
    val size: Int = left.size + right.size
    lazy val a: Int = left.a + right.a
    lazy val b: Int = left.b ^ right.b
    lazy val c: Int = left.c * right.c

  // a Bin whose children may be empty
  private def mkBin(prefix: Int, mask: Int, l: Node, r: Node): Node =
    if l eq Empty then r else if r eq Empty then l else Bin(prefix, mask, l, r)

  private inline def zero(id: Int, mask: Int): Boolean = (id & mask) == 0
  private inline def maskBits(id: Int, mask: Int): Int = id & (mask - 1)
  private inline def matchPrefix(id: Int, prefix: Int, mask: Int): Boolean = maskBits(id, mask) == prefix
  private inline def branchingBit(p1: Int, p2: Int): Int = Integer.lowestOneBit(p1 ^ p2)
  // whether the mask m1 is (unsigned) below m2, i.e., the node with mask m1 branches on a lower bit
  private inline def below(m1: Int, m2: Int): Boolean = Integer.compareUnsigned(m1, m2) < 0

  private def link(p1: Int, t1: Node, p2: Int, t2: Node): Node =
    val m = branchingBit(p1, p2)
    if zero(p1, m) then Bin(maskBits(p1, m), m, t1, t2) else Bin(maskBits(p1, m), m, t2, t1)

  // the join of the entries of s and t, with values combined by f; returns s itself if t adds nothing to s
  private def union(s: Node, t: Node, f: (Any, Any) => MaybeChanged[Any]): Node =
    if s eq t then s
    else (s, t) match
      case (_, Empty) => s
      case (Empty, _) => t
      case (_, t2: Tip) => insertWith(s, t2, f)
      case (s1: Tip, t2: Bin) =>
        // t has at least two keys, the result differs from s
        val existing = t2.find(s1.id)
        if existing == null then insert(t2, s1)
        else if existing.value.asInstanceOf[AnyRef] eq s1.value.asInstanceOf[AnyRef] then t2
        else
          val v = f(s1.value, existing.value)
          if v.get.asInstanceOf[AnyRef] eq existing.value.asInstanceOf[AnyRef] then t2
          else t2.insert(Tip(s1.id, s1.key, v.get))
      case (s1: Bin, t2: Bin) =>
        if s1.mask == t2.mask && s1.prefix == t2.prefix then
          val l = union(s1.left, t2.left, f)
          val r = union(s1.right, t2.right, f)
          if (l eq s1.left) && (r eq s1.right) then s1 else Bin(s1.prefix, s1.mask, l, r)
        else if below(s1.mask, t2.mask) && matchPrefix(t2.prefix, s1.prefix, s1.mask) then
          // t lies in one of the subtrees of s
          if zero(t2.prefix, s1.mask) then
            val l = union(s1.left, t2, f)
            if l eq s1.left then s1 else Bin(s1.prefix, s1.mask, l, s1.right)
          else
            val r = union(s1.right, t2, f)
            if r eq s1.right then s1 else Bin(s1.prefix, s1.mask, s1.left, r)
        else if below(t2.mask, s1.mask) && matchPrefix(s1.prefix, t2.prefix, t2.mask) then
          // s lies in one of the subtrees of t: the result contains keys of t that are not in s
          if zero(s1.prefix, t2.mask) then Bin(t2.prefix, t2.mask, union(s1, t2.left, f), t2.right)
          else Bin(t2.prefix, t2.mask, t2.left, union(s1, t2.right, f))
        else link(s1.prefix, s1, t2.prefix, t2)
      case _ => throw IllegalStateException(s"unexpected nodes $s, $t")

  private def insert(s: Node, t: Tip): Node = s.insert(t)

  // s joined with the single entry t
  private def insertWith(s: Node, t: Tip, f: (Any, Any) => MaybeChanged[Any]): Node =
    val existing = s.find(t.id)
    if existing == null then s.insert(t)
    else if existing.value.asInstanceOf[AnyRef] eq t.value.asInstanceOf[AnyRef] then s
    else
      val v = f(existing.value, t.value)
      if !v.hasChanged then s else s.insert(Tip(t.id, existing.key, v.get))
