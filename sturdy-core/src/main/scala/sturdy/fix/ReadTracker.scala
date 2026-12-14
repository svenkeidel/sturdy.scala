package sturdy.fix

import sturdy.data.SharedMap
import sturdy.values.{Changed, MaybeChanged, Unchanged}

import scala.collection.{immutable, mutable}

/**
 * Records which parts of a global state (e.g., the addresses of a global heap) the computations of fixpoint nodes read
 * (Opts.cacheAcrossRounds), and the writes of the computations to global tables that must be repeated when a result is
 * reused (`replay`). `StackedStates` opens a collector for every computation of a node, stores what the computation
 * (including the computations it contains) read and wrote in the cache entry, and adds the reads and writes of the
 * cache entries that a computation reuses (replaying the writes). An analysis that runs in rounds with a global state
 * can then keep the cache entries that did not read a part of the global state that changed in the round.
 *
 * The keys of reads are interned to integers, and reads are sets of integers. The writes of a computation are a
 * `SharedMap` from keys to the values after the writes: the writes of the computations it contains, and the writes of
 * the results it reuses, are merged into it with `SharedMap.combine`, which skips the parts that the maps share (the
 * maps of nested computations mostly contain the same writes), and the maps that cache entries keep share these parts.
 * A later write of a key replaces an earlier one.
 *
 * Opts.endWithoutConfirmingRound: the tracker also records whether a round is *dirty*, i.e., whether some computation
 * of the round may have read a value that differs from the value at the end of the round. The global state only
 * grows; a round is dirty if a key grows (`grew`) after the round read it, or if the round reuses a result of an
 * earlier round that read a key that grew in the round before the reuse. A round that is not dirty read only the
 * values at its end: it is a round in the global state at its end, and no further (confirming) round is needed
 * (`roundsEarly_sound` in sturdy-fixpoint-lean).
 */
final class ReadTracker:
  import ReadTracker.Collected

  private val ids: mutable.HashMap[Any, Int] = mutable.HashMap()
  private final class Collector:
    val reads: mutable.BitSet = mutable.BitSet()
    var writes: SharedMap[Any, Any] = SharedMap.empty
  private var collectors: List[Collector] = Nil

  // repeats a write of a reused result, or null. The written state must only grow within a round (writes join with
  // the current value) and may only be reset at the start of a round: a replay of the writes of a result that ran in
  // the current round, or whose writes were replayed in it already, then changes nothing and is skipped.
  var replay: (Any, Any) => Unit = null
  // whether the writes of a reused result are being replayed: `reuse` adds them to the current computation already,
  // so the writes of the replay are not recorded again
  private var replaying: Boolean = false

  // diagnostics: measures the redundant computations of the fixpoint (see RedundancyTracker), or null
  var redundancy: RedundancyTracker = null

  // called with the id of every key that is read with `read` (Opts.reviveOutdated, see StackedStates.revive), or null
  var onRead: Int => Unit = null
  // called with the id and value of every key that is read with `readValue`, or null
  var onReadValue: (Int, Any) => Unit = null
  // the current value of a key that is read with `readValue` (for keys whose state every round rebuilds, which their
  // version does not describe; see StackedStates.revive), or null
  var currentValue: Any => Any = null
  private val keys: mutable.ArrayBuffer[Any] = mutable.ArrayBuffer()
  /** The key of an id. */
  def keyOf(id: Int): Any = keys(id)

  // the version of each key (by id): the number of times it grew (keys that grew before they were first read have
  // version 0)
  private var versions: Array[Int] = new Array[Int](1024)
  def version(id: Int): Int = if id < versions.length then versions(id) else 0
  private def increaseVersion(id: Int): Unit =
    if id >= versions.length then versions = java.util.Arrays.copyOf(versions, math.max(versions.length * 2, id + 1))
    versions(id) += 1

  /** The current round (1 for the first). */
  def currentRound: Int = round

  private def idOf(key: Any): Int = ids.getOrElseUpdate(key, { keys += key; ids.size })

  // the current round, the keys that it read (also outside of computations of nodes and through reused results), the
  // keys that grew in it (only keys that were ever read have an id), and whether it is dirty
  private var round: Int = 0
  private val roundReads: mutable.BitSet = mutable.BitSet()
  private val roundGrown: mutable.BitSet = mutable.BitSet()
  private var _dirty: Boolean = false

  /** Starts a round. */
  def startRound(): Unit =
    round += 1
    dirtyCause = null
    dirtyGrowths = 0
    dirtyReuses = 0
    untrackedGrowths = 0
    roundReads.clear()
    roundGrown.clear()
    _dirty = false
    if redundancy != null then redundancy.startRound(round)

  /** Whether a computation of the current round may have read a value that differs from its value at the end of the
   * round. */
  def dirty: Boolean = _dirty

  /** For diagnostics: what made the round dirty first, the number of keys that grew after the round read them, and
   * the number of reused results that read a key that grew before the reuse. */
  var dirtyCause: Any = null
  var dirtyGrowths: Int = 0
  var dirtyReuses: Int = 0
  var untrackedGrowths: Int = 0

  /** The value of the key grew. `tracked = false` for keys whose state does not carry over from the previous round
   * (the global tables of Opts.globalClassState, which every round rebuilds, and whose class initializations read a
   * table entry before they grow it in every round): they do not make the round dirty, and the analysis compares them
   * at the ends of two rounds instead; such growths after a read are only counted (`untrackedGrowths`). */
  def grew(key: Any, tracked: Boolean = true): Unit = ids.get(key) match
    case Some(id) =>
      increaseVersion(id)
      if redundancy != null then redundancy.grew(id)
      if (roundReads.contains(id)) {
        if (tracked) {
          _dirty = true
          dirtyGrowths += 1
          if (dirtyCause == null) dirtyCause = ("grew after read", key)
        } else untrackedGrowths += 1
      }
      if (tracked) roundGrown += id
    case None => ()

  /** The current computation reads the key. */
  def read(key: Any): Unit =
    val id = idOf(key)
    if redundancy != null then redundancy.read(id)
    if onRead != null then onRead(id)
    roundReads += id
    collectors match
      case c :: _ => c.reads += id
      case Nil => ()

  /** The current computation reads the key, whose current value is `value` (for RedundancyTracker: keys whose state is
   * rebuilt in every round, see `grew`). */
  def readValue(key: Any, value: => Any): Unit =
    val id = idOf(key)
    if redundancy != null then redundancy.readValue(id, value)
    if onReadValue != null then onReadValue(id, value)
    roundReads += id
    collectors match
      case c :: _ => c.reads += id
      case Nil => ()

  /** The current computation writes the value (the value of the key after the write). Writes of a replay (see
   * `reuse`) are not recorded. */
  def write(key: Any, value: Any): Unit = if (!replaying) collectors match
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
            p.writes = ReadTracker.mergeWrites(p.writes, c.writes)
          case Nil => ()
        Collected(immutable.BitSet.fromBitMaskNoCopy(c.reads.toBitMask), c.writes, round)
      case Nil => ReadTracker.empty

  /** The current computation reuses a result: adds its reads and writes, and replays its writes. */
  def reuse(r: Collected): Unit =
    if (r.reads.nonEmpty) {
      // a result of an earlier round read the values at the start of this round
      if (r.round < round && roundGrown.nonEmpty && (r.reads & roundGrown).nonEmpty) {
        _dirty = true
        dirtyReuses += 1
        if (dirtyCause == null) dirtyCause = ("reused result of round " + r.round, (r.reads & roundGrown).size)
      }
      roundReads |= r.reads
    }
    collectors match
      case c :: _ =>
        if r.reads.nonEmpty then c.reads |= r.reads
        c.writes = ReadTracker.mergeWrites(c.writes, r.writes)
      case Nil => ()
    if (replay != null && r.writes.nonEmpty && r.round != round && r.replayedIn != round) {
      r.replayedIn = round
      replaying = true
      try r.writes.foreachEntry(replay(_, _)) finally replaying = false
    }

  /** The ids of the keys (keys that were never read have no id). */
  def idsOf(keys: IterableOnce[Any]): immutable.BitSet =
    immutable.BitSet.fromSpecific(keys.iterator.flatMap(ids.get))

object ReadTracker:
  /** The reads and writes of a computation, and the round in which it ran (the earliest one, for merged results). */
  final case class Collected(reads: immutable.BitSet, writes: SharedMap[Any, Any], round: Int = Int.MaxValue):
    // the last round in which `reuse` replayed the writes
    private[ReadTracker] var replayedIn: Int = 0
    def merge(that: Collected): Collected =
      if that.reads.isEmpty && that.writes.isEmpty then this
      else Collected(reads | that.reads, mergeWrites(writes, that.writes), math.min(round, that.round))
  val empty: Collected = Collected(immutable.BitSet.empty, SharedMap.empty)

  // the writes of w1 followed by those of w2: a write of w2 replaces the write of the same key in w1. Returns w1 itself
  // if w2 adds nothing, and skips the parts that both maps share.
  private val later: (Any, Any) => MaybeChanged[Any] = (v1, v2) =>
    if v1.asInstanceOf[AnyRef] eq v2.asInstanceOf[AnyRef] then Unchanged(v1) else Changed(v2)
  def mergeWrites(w1: SharedMap[Any, Any], w2: SharedMap[Any, Any]): SharedMap[Any, Any] =
    if w2.isEmpty then w1
    else if w1.isEmpty then w2
    else SharedMap.combine(w1, w2, later).get
