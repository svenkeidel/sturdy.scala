package sturdy.fix

import scala.collection.{immutable, mutable}

/**
 * Records which parts of a global state (e.g., the addresses of a global heap) the computations of fixpoint nodes read
 * (Opts.cacheAcrossRounds), and the writes of the computations to global tables that must be repeated when a result is
 * reused (`replay`). `StackedStates` opens a collector for every computation of a node, stores what the computation
 * (including the computations it contains) read and wrote in the cache entry, and adds the reads and writes of the
 * cache entries that a computation reuses (replaying the writes). An analysis that runs in rounds with a global state
 * can then keep the cache entries that did not read a part of the global state that changed in the round.
 *
 * The keys of reads are interned to integers, and reads are sets of integers.
 */
final class ReadTracker:
  import ReadTracker.Collected

  private val ids: mutable.HashMap[Any, Int] = mutable.HashMap()
  private final class Collector:
    val reads: mutable.BitSet = mutable.BitSet()
    var writes: immutable.Map[Any, Any] = immutable.Map()
  private var collectors: List[Collector] = Nil

  // repeats a write of a reused result, or null
  var replay: (Any, Any) => Unit = null

  private def idOf(key: Any): Int = ids.getOrElseUpdate(key, ids.size)

  /** The current computation reads the key. */
  def read(key: Any): Unit = collectors match
    case c :: _ => c.reads += idOf(key)
    case Nil => ()

  /** The current computation writes the value (the value of the key after the write). */
  def write(key: Any, value: Any): Unit = collectors match
    case c :: _ => c.writes = c.writes.updated(key, value)
    case Nil => ()

  /** Starts a computation. */
  def begin(): Unit = collectors = Collector() :: collectors

  /** Ends the current computation: returns its reads and writes and adds them to the enclosing computation. */
  def end(): Collected =
    collectors match
      case c :: rest =>
        collectors = rest
        rest match
          case p :: _ =>
            p.reads |= c.reads
            if c.writes.nonEmpty then p.writes = p.writes ++ c.writes
          case Nil => ()
        Collected(immutable.BitSet.fromBitMaskNoCopy(c.reads.toBitMask), c.writes)
      case Nil => ReadTracker.empty

  /** The current computation reuses a result: adds its reads and writes, and replays its writes. */
  def reuse(r: Collected): Unit =
    collectors match
      case c :: _ =>
        if r.reads.nonEmpty then c.reads |= r.reads
        if r.writes.nonEmpty then c.writes = c.writes ++ r.writes
      case Nil => ()
    if replay != null then r.writes.foreach(replay(_, _))

  /** The ids of the keys (keys that were never read have no id). */
  def idsOf(keys: IterableOnce[Any]): immutable.BitSet =
    immutable.BitSet.fromSpecific(keys.iterator.flatMap(ids.get))

object ReadTracker:
  final case class Collected(reads: immutable.BitSet, writes: immutable.Map[Any, Any]):
    def merge(that: Collected): Collected =
      if that.reads.isEmpty && that.writes.isEmpty then this
      else Collected(reads | that.reads, if that.writes.isEmpty then writes else writes ++ that.writes)
  val empty: Collected = Collected(immutable.BitSet.empty, immutable.Map())
