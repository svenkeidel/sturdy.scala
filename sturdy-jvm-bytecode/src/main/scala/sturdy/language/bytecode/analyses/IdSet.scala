package sturdy.language.bytecode.analyses

import java.util.concurrent.ConcurrentHashMap
import scala.collection.immutable.{AbstractSet, Set, SetOps, StrictOptimizedSetOps}
import scala.collection.mutable
import scala.util.hashing.MurmurHash3

/** Gives each distinct value an integer id: equal values get the same id, which stays valid as long as the interner
  * lives. The interner is safe to use from several threads. */
final class Interner[A <: AnyRef]:
  private val ids = ConcurrentHashMap[A, Integer]()
  // the values by their id; a new value is stored before its id is published in `ids`
  @volatile private var values: Array[AnyRef] = new Array(64)
  private var count = 0 // guarded by this

  val emptySet: IdSet[A] = IdSet(this, Array.emptyIntArray, Array.emptyLongArray)

  /** The id of the value, which is interned if it was not yet. */
  def id(a: A): Int =
    val i = ids.get(a)
    if i != null then i else synchronized {
      val j = ids.get(a)
      if j != null then j
      else
        val n = count
        var vs = values
        if n == vs.length then vs = java.util.Arrays.copyOf(vs, 2 * n)
        vs(n) = a
        count = n + 1
        values = vs
        ids.put(a, n)
        n
    }

  /** The id of the value, or -1 if it was not interned. */
  def find(a: Any): Int =
    val i = ids.get(a)
    if i == null then -1 else i

  def value(i: Int): A = values(i).asInstanceOf[A]

  private[analyses] def valuesArray: Array[AnyRef] = values

/** An immutable set of the values of an interner, represented by a sparse bitset of their ids: the indices of the
  * non-zero 64-bit words of the bitset in increasing order (`keys`), and these words (`words`). The representation of
  * a set is unique, so two sets of the same interner are equal if their arrays are. The union, difference and
  * inclusion of two sets of the same interner work on the words; operations with other sets (of another interner or
  * of another class) are correct, but look up their elements one by one.
  *
  * The strict operations that keep the type of the elements (filter, incl, excl, concat, diff, ...) return an IdSet;
  * the union, difference and filtering return the set itself where they do not change it. */
final class IdSet[A <: AnyRef] private[analyses] (val interner: Interner[A], private val keys: Array[Int], private val words: Array[Long])
  extends AbstractSet[A], SetOps[A, Set, IdSet[A]], StrictOptimizedSetOps[A, Set, IdSet[A]]:

  override val size: Int =
    var n = 0
    var i = 0
    while i < words.length do
      n += java.lang.Long.bitCount(words(i))
      i += 1
    n

  override def knownSize: Int = size
  override def isEmpty: Boolean = keys.length == 0

  private def sameInterner(that: Any): IdSet[A] | Null = that match
    case s: IdSet[?] if s.interner eq interner => s.asInstanceOf[IdSet[A]]
    case _ => null

  // the index of the word with the key in `keys`, or (-insertion point - 1)
  private def wordIndex(key: Int): Int = java.util.Arrays.binarySearch(keys, key)

  private def containsId(id: Int): Boolean =
    val k = wordIndex(id >>> 6)
    k >= 0 && (words(k) & (1L << (id & 63))) != 0

  override def contains(elem: A): Boolean =
    if isEmpty then false
    else
      val id = interner.find(elem)
      id >= 0 && containsId(id)

  override def incl(elem: A): IdSet[A] =
    val id = interner.id(elem)
    val key = id >>> 6
    val bit = 1L << (id & 63)
    val k = wordIndex(key)
    if k >= 0 then
      if (words(k) & bit) != 0 then this
      else
        val ws = words.clone()
        ws(k) |= bit
        IdSet(interner, keys, ws)
    else
      val at = -k - 1
      val ks = new Array[Int](keys.length + 1)
      val ws = new Array[Long](words.length + 1)
      System.arraycopy(keys, 0, ks, 0, at)
      System.arraycopy(words, 0, ws, 0, at)
      ks(at) = key
      ws(at) = bit
      System.arraycopy(keys, at, ks, at + 1, keys.length - at)
      System.arraycopy(words, at, ws, at + 1, words.length - at)
      IdSet(interner, ks, ws)

  override def excl(elem: A): IdSet[A] =
    val id = interner.find(elem)
    if id < 0 || !containsId(id) then this
    else
      val k = wordIndex(id >>> 6)
      val w = words(k) & ~(1L << (id & 63))
      if w != 0 then
        val ws = words.clone()
        ws(k) = w
        IdSet(interner, keys, ws)
      else
        val ks = new Array[Int](keys.length - 1)
        val ws = new Array[Long](words.length - 1)
        System.arraycopy(keys, 0, ks, 0, k)
        System.arraycopy(words, 0, ws, 0, k)
        System.arraycopy(keys, k + 1, ks, k, keys.length - k - 1)
        System.arraycopy(words, k + 1, ws, k, words.length - k - 1)
        IdSet(interner, ks, ws)

  override def iterator: Iterator[A] = new Iterator[A]:
    private val values = interner.valuesArray
    private var k = 0
    private var w = if words.length == 0 then 0L else words(0)
    override def hasNext: Boolean =
      while w == 0 && k < words.length - 1 do
        k += 1
        w = words(k)
      w != 0
    override def next(): A =
      if !hasNext then throw java.util.NoSuchElementException()
      val bit = java.lang.Long.numberOfTrailingZeros(w)
      w &= w - 1
      values((keys(k) << 6) + bit).asInstanceOf[A]

  override def foreach[U](f: A => U): Unit =
    val values = interner.valuesArray
    var k = 0
    while k < words.length do
      var w = words(k)
      val base = keys(k) << 6
      while w != 0 do
        f(values(base + java.lang.Long.numberOfTrailingZeros(w)).asInstanceOf[A])
        w &= w - 1
      k += 1

  override def exists(p: A => Boolean): Boolean =
    val values = interner.valuesArray
    var k = 0
    while k < words.length do
      var w = words(k)
      val base = keys(k) << 6
      while w != 0 do
        if p(values(base + java.lang.Long.numberOfTrailingZeros(w)).asInstanceOf[A]) then return true
        w &= w - 1
      k += 1
    false

  override def forall(p: A => Boolean): Boolean = !exists(a => !p(a))

  override def filter(p: A => Boolean): IdSet[A] = filterBits(p, true)
  override def filterNot(p: A => Boolean): IdSet[A] = filterBits(p, false)

  private def filterBits(p: A => Boolean, keep: Boolean): IdSet[A] =
    val values = interner.valuesArray
    var ws: Array[Long] = null
    var k = 0
    while k < words.length do
      var w = words(k)
      var kept = w
      val base = keys(k) << 6
      while w != 0 do
        val bit = java.lang.Long.numberOfTrailingZeros(w)
        if p(values(base + bit).asInstanceOf[A]) != keep then kept &= ~(1L << bit)
        w &= w - 1
      if kept != words(k) then
        if ws == null then ws = words.clone()
        ws(k) = kept
      k += 1
    if ws == null then this else IdSet.compact(interner, keys, ws)

  override def subsetOf(that: scala.collection.Set[A]): Boolean =
    if isEmpty then true
    else sameInterner(that) match
      case s: IdSet[A] =>
        // every word of this set is covered by the word with the same key in s
        if keys.length > s.keys.length then return false
        var i = 0
        var j = 0
        while i < keys.length do
          while j < s.keys.length && s.keys(j) < keys(i) do j += 1
          if j == s.keys.length || s.keys(j) != keys(i) || (words(i) & ~s.words(j)) != 0 then return false
          i += 1
          j += 1
        true
      case null => size <= that.size && forall(that.contains)

  override def concat(that: IterableOnce[A]): IdSet[A] = sameInterner(that) match
    case s: IdSet[A] => union(s)
    case null => that match
      case s: IdSet[A] @unchecked if s.isEmpty => this
      // an empty set of another interner (e.g., of a reference created before the interner was replaced)
      case s: IdSet[A] @unchecked if isEmpty => s
      case _ => union(IdSet.from(interner, that))

  // the union of two sets of the same interner: this set if it contains the other one, and the other one if it
  // contains this set
  private def union(that: IdSet[A]): IdSet[A] =
    if that.isEmpty || (this eq that) then return this
    if isEmpty then return that
    val ks = new Array[Int](keys.length + that.keys.length)
    val ws = new Array[Long](keys.length + that.keys.length)
    var i = 0
    var j = 0
    var n = 0
    var growsThis = false
    var growsThat = false
    while i < keys.length || j < that.keys.length do
      if j == that.keys.length || (i < keys.length && keys(i) < that.keys(j)) then
        ks(n) = keys(i); ws(n) = words(i); growsThat = true; i += 1
      else if i == keys.length || that.keys(j) < keys(i) then
        ks(n) = that.keys(j); ws(n) = that.words(j); growsThis = true; j += 1
      else
        val w = words(i) | that.words(j)
        if w != words(i) then growsThis = true
        if w != that.words(j) then growsThat = true
        ks(n) = keys(i); ws(n) = w; i += 1; j += 1
      n += 1
    if !growsThis then this
    else if !growsThat then that
    else IdSet(interner, java.util.Arrays.copyOf(ks, n), java.util.Arrays.copyOf(ws, n))

  override def removedAll(that: IterableOnce[A]): IdSet[A] = sameInterner(that) match
    case s: IdSet[A] => difference(s)
    case null =>
      var r = this
      that.iterator.foreach(a => r = r.excl(a))
      r

  override def diff(that: scala.collection.Set[A]): IdSet[A] = removedAll(that)

  private def difference(that: IdSet[A]): IdSet[A] =
    if isEmpty || that.isEmpty then return this
    var ws: Array[Long] = null
    var i = 0
    var j = 0
    while i < keys.length && j < that.keys.length do
      if keys(i) < that.keys(j) then i += 1
      else if that.keys(j) < keys(i) then j += 1
      else
        val w = words(i) & ~that.words(j)
        if w != words(i) then
          if ws == null then ws = words.clone()
          ws(i) = w
        i += 1
        j += 1
    if ws == null then this else IdSet.compact(interner, keys, ws)

  override def empty: IdSet[A] = interner.emptySet

  override protected def fromSpecific(coll: IterableOnce[A]): IdSet[A] = IdSet.from(interner, coll)

  override protected def newSpecificBuilder: mutable.Builder[A, IdSet[A]] = IdSet.newBuilder(interner)

  override def equals(that: Any): Boolean = sameInterner(that) match
    case s: IdSet[A] => (this eq s) || (java.util.Arrays.equals(keys, s.keys) && java.util.Arrays.equals(words, s.words))
    case null => super.equals(that)

  // the hash code of a set (MurmurHash3.setHash), which equal sets of other interners and classes have as well
  private var cachedHash = 0
  private var hashed = false
  override def hashCode: Int =
    if !hashed then
      cachedHash = MurmurHash3.setHash(this)
      hashed = true
    cachedHash

  override protected def className: String = "IdSet"

object IdSet:
  // the set of the words without the zero words
  private def compact[A <: AnyRef](interner: Interner[A], keys: Array[Int], words: Array[Long]): IdSet[A] =
    var n = 0
    var i = 0
    while i < words.length do
      if words(i) != 0 then n += 1
      i += 1
    if n == words.length then IdSet(interner, keys, words)
    else
      val ks = new Array[Int](n)
      val ws = new Array[Long](n)
      var j = 0
      i = 0
      while i < words.length do
        if words(i) != 0 then
          ks(j) = keys(i); ws(j) = words(i); j += 1
        i += 1
      IdSet(interner, ks, ws)

  // the set of the ids
  private def ofIds[A <: AnyRef](interner: Interner[A], ids: Array[Int], count: Int): IdSet[A] =
    if count == 0 then return interner.emptySet
    java.util.Arrays.sort(ids, 0, count)
    val ks = new Array[Int](count)
    val ws = new Array[Long](count)
    var n = -1
    var i = 0
    while i < count do
      val key = ids(i) >>> 6
      if n < 0 || ks(n) != key then
        n += 1
        ks(n) = key
      ws(n) |= 1L << (ids(i) & 63)
      i += 1
    IdSet(interner, java.util.Arrays.copyOf(ks, n + 1), java.util.Arrays.copyOf(ws, n + 1))

  /** The set of the values, which keeps its interner if it is an IdSet of the interner already. */
  def from[A <: AnyRef](interner: Interner[A], values: IterableOnce[A]): IdSet[A] = values match
    case s: IdSet[A] @unchecked if s.interner eq interner => s
    case _ => (newBuilder(interner) ++= values).result()

  def newBuilder[A <: AnyRef](interner: Interner[A]): mutable.Builder[A, IdSet[A]] = new mutable.Builder[A, IdSet[A]]:
    private var ids = new Array[Int](8)
    private var count = 0
    override def addOne(a: A): this.type =
      if count == ids.length then ids = java.util.Arrays.copyOf(ids, 2 * count)
      ids(count) = interner.id(a)
      count += 1
      this
    override def clear(): Unit = count = 0
    override def result(): IdSet[A] = ofIds(interner, ids, count)
