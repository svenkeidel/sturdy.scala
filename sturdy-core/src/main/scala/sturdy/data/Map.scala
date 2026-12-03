package sturdy.data

import sturdy.values.*

import scala.collection.immutable.{HashMap, IntMap, SortedMap}

// Joins (or widens) the entries of m2 into m1 with `combine`. Entries whose values are identical (eq) are skipped, and
// m1 is only updated where the combined value changed, so an unchanged map is not rebuilt and its identity (and the
// cached hash codes of the states that contain it) is preserved.
// If one of the maps is a SharedMap, the join skips the subtrees that both maps share (see SharedMap).
inline def combineInto[K, V](m1: Map[K, V], m2: Map[K, V], inline combine: (V, V) => MaybeChanged[V]): MaybeChanged[Map[K, V]] =
  if m1 eq m2 then Unchanged(m1)
  else if m1.isInstanceOf[SharedMap[?, ?]] || m2.isInstanceOf[SharedMap[?, ?]] then
    val c: (V, V) => MaybeChanged[V] = (v1, v2) => combine(v1, v2)
    SharedMap.combine(SharedMap.from(m1), SharedMap.from(m2), c)
  else if m1.isEmpty then MaybeChanged(m2, m2.nonEmpty)
  else
    var joined = m1
    var changed = false
    for (x, v2) <- m2 do
      m1.get(x) match
        case None =>
          joined += x -> v2
          changed = true
        case Some(v1) =>
          if !(v1.asInstanceOf[AnyRef] eq v2.asInstanceOf[AnyRef]) then
            val joinedV = combine(v1, v2)
            if joinedV.hasChanged then
              joined += x -> joinedV.get
              changed = true
    MaybeChanged(joined, changed)

given FiniteMap[K, V](using Finite[K], Finite[V]): Finite[Map[K, V]] with {}

given JoinMap[K, V](using j: Join[V]): Join[Map[K, V]] with
  override def apply(vs1: Map[K, V], vs2: Map[K, V]): MaybeChanged[Map[K, V]] =
    combineInto(vs1, vs2, j(_, _))

given WidenFiniteKeyMap[K, V](using j: Widen[V], fk: Finite[K]): Widen[Map[K, V]] with
  override def apply(v1: Map[K, V], v2: Map[K, V]): MaybeChanged[Map[K, V]] =
    combineInto(v1, v2, j(_, _))


given CombineFiniteKeyMap[K, V, W <: Widening](using j: Combine[V, W], fk: Finite[K]): Combine[Map[K, V], W] with
  override def apply(v1: Map[K, V], v2: Map[K, V]): MaybeChanged[Map[K, V]] =
    combineInto(v1, v2, j(_, _))

given CombineIntMap[V, W <: Widening](using j: Combine[V, W]): Combine[IntMap[V], W] with
  override def apply(vs1: IntMap[V], vs2: IntMap[V]): MaybeChanged[IntMap[V]] =
    if (vs1 eq vs2)
      Unchanged(vs1)
    else
      var changed = false
      val joined = vs1.unionWith(vs2, (_key, v1, v2) =>
        val joined = j(v1, v2)
        changed |= joined.hasChanged
        joined.get
      )
      MaybeChanged(joined, changed)

given CombineFiniteKeySortedMap[K, V, W <: Widening](using j: Combine[V, W], fk: Finite[K]): Combine[SortedMap[K, V], W] with
  override def apply(v1: SortedMap[K, V], v2: SortedMap[K, V]): MaybeChanged[SortedMap[K, V]] =
    if(v1 eq v2)
      Unchanged(v1)
    else
      var joined = v1
      var changed = false
      for ((x, v2V) <- v2)
        joined.get(x) match
          case None =>
            joined += x -> v2V
            changed = true
          case Some(v1V) =>
            val joinedV = j(v1V, v2V)
            joined += x -> joinedV.get
            changed |= joinedV.hasChanged
      MaybeChanged(joined, changed)

inline def combineMaps[K, V](m1: Map[K, V], m2: Map[K, V], inline combine: (V, V) => V): Map[K, V] =
  val (large, small) = if (m1.size >= m2.size) (m1, m2) else (m2, m1)
  var result = large
  for ((k, v1) <- small)
    val v = large.get(k) match
      case None => v1
      case Some(v2) => combine(v1, v2)
    result += k -> v
  result

given CombineFiniteKeyHashMap[K, V, W <: Widening](using combineValue: Combine[V, W], finiteKey: Finite[K]): Combine[HashMap[K, V], W] with
  override def apply(v1: HashMap[K, V], v2: HashMap[K, V]): MaybeChanged[HashMap[K, V]] =
    if(v1 eq v2)
      Unchanged(v1)
    else
      var changed = false
      val result = v1.merged(v2){case ((k,v1),(_,v2)) =>
        val combined = Combine(v1,v2)
        changed |= combined.hasChanged
        (k, combined.get)
      }
      MaybeChanged(result, changed || result.size > v1.size)

object MapEquals:
  inline def apply[K,V](m1: Map[K,V], m2: Map[K,V], eqVals: (V,V) => Boolean): Boolean =
    (m1 eq m2) || m1.size == m2.size && m1.forall((k1, v1) =>
      m2.get(k1) match
        case None => false
        case Some(v2) => eqVals(v1,v2)
    )
  inline def apply[K,V](m1: Map[K,V], m2: Map[K,V]): Boolean =
    (m1, m2) match
      // skips shared subtrees and compares cached hash codes
      case (s1: SharedMap[?, ?], s2: SharedMap[?, ?]) => s1 == s2
      case _ => apply(m1, m2, _ == _)