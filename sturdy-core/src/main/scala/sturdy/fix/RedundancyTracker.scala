package sturdy.fix

import scala.collection.mutable

/**
 * Diagnostics: measures how much of the work of a fixpoint computation is redundant, i.e., repeats an earlier
 * computation of the same node whose inputs were identical.
 *
 * A *computation* is one analysis of a fixpoint node (`StackedStates.push` returning `Continue` up to its `pop`). Its
 * inputs are its in-state and everything it observed, including what its nested computations observed:
 *
 *  - every read of a cell of the global state (`ReadTracker.read`) together with the version of the cell, a counter that
 *    increases whenever the cell grows (`ReadTracker.grew`), or, for cells whose value is passed (`readValue`, e.g.
 *    the global tables that every round rebuilds), the hash of the value read;
 *  - every result that it took from the fixpoint cache or from a recurrent call instead of computing it (`reused`),
 *    with the hash of that result and output state (or "no result yet").
 *
 * The *fingerprint* of a computation is a multiset hash of these inputs. A computation is *redundant* if an earlier,
 * complete computation of the same node with the same in-state had the same fingerprint: the analysis is deterministic,
 * so the computation repeats the earlier one instruction by instruction. As a check, the tracker counts the redundant
 * computations whose result differs from the result of the computation they repeat (`resultMismatches`, which should
 * be 0; otherwise the fingerprint misses an input).
 *
 * Work is measured in evaluated instructions (`instruction`), each attributed to the innermost active computation.
 * Computations that a restart abandons (or the restarted computation itself) are incomplete: they are counted as
 * abandoned work and never serve as the earlier computation of a redundant one.
 *
 * @param label  groups the statistics per node (e.g., the method of a method entry or loop head)
 * @param isEntry whether a node is a method entry (computations of method entries are reported separately)
 */
final class RedundancyTracker(val label: Any => String, val isEntry: Any => Boolean):
  import RedundancyTracker.*

  var round: Int = 0

  // the version of each cell (by the id of the ReadTracker), increased when the cell grows
  private var versions: Array[Int] = new Array[Int](1024)
  private def version(id: Int): Int = if id < versions.length then versions(id) else 0
  def grew(id: Int): Unit =
    if id >= versions.length then versions = java.util.Arrays.copyOf(versions, math.max(versions.length * 2, id + 1))
    versions(id) += 1

  private final class TFrame(val dom: Any, val inHash: Int, val reason: String, val round: Int):
    var acc: Long = 0L
    var self: Long = 0L
    var observations: Long = 0L

  private val stack = mutable.ArrayBuffer[TFrame]()

  // per node and hash of its in-state: the fingerprints of its complete computations, with the round of the first such
  // computation and the hash of its result
  private final class Seen(val round: Int, val result: Int)
  private val seen = mutable.HashMap[(Any, Int), mutable.LongMap[Seen]]()

  // the reason why each node and in-state was removed from the cache at the end of the last round that removed it
  private val removedReason = mutable.HashMap[(Any, Int), String]()

  // statistics
  val total: Stats = Stats()
  val perRound: mutable.TreeMap[Int, Stats] = mutable.TreeMap()
  // per reason for which the node was computed again (see `reasonOf`) and whether the repeated computation is of an
  // earlier round
  val perReason: mutable.TreeMap[String, Stats] = mutable.TreeMap()
  val perLabel: mutable.HashMap[String, Stats] = mutable.HashMap()
  var resultMismatches: Long = 0L
  var reuses: Long = 0L
  var unattributedInstructions: Long = 0L

  def startRound(r: Int): Unit = round = r

  /** A computation of `dom` with in-state `in` starts. `entry` describes the cache entry of the node and in-state before
   * the computation (`"none"`, `"unstable"`, `"outdated"`, `"stable"`), `iterate` whether the fixpoint algorithm
   * analyzes the node again because its result grew. */
  def begin(dom: Any, in: Any, entry: String, iterate: Boolean): Unit =
    val inHash = in.hashCode
    val reason =
      if iterate && entry != "none" then "iterate"
      else if entry != "none" then s"entry $entry"
      else removedReason.get((dom, inHash)) match
        case Some(r) => s"removed: $r"
        case None => if seen.contains((dom, inHash)) then "no entry" else "first"
    stack += TFrame(dom, inHash, reason, round)

  /** The current computation reads cell `id` (of the ReadTracker) of the global state. */
  def read(id: Int): Unit =
    if stack.nonEmpty then
      val f = stack.last
      f.acc += mix((id.toLong << 32) | (version(id).toLong & 0xffffffffL))
      f.observations += 1

  /** The current computation reads the value of cell `id` of a global state that is not versioned. */
  def readValue(id: Int, value: Any): Unit =
    if stack.nonEmpty then
      val f = stack.last
      f.acc += mix(((id.toLong << 32) | (value.hashCode.toLong & 0xffffffffL)) ^ 0x5bd1e9955bd1e995L)
      f.observations += 1

  /** The current computation uses the cached result of node `dom` with in-state `in` (result and out null: no result). */
  def reused(dom: Any, in: Any, result: Any, out: Any): Unit =
    reuses += 1
    if stack.nonEmpty then
      val f = stack.last
      val h = if result == null then 0x7fffffffL else (result.hashCode.toLong << 32) ^ (if out == null then 0 else out.hashCode).toLong
      f.acc += mix(h ^ (dom.hashCode.toLong * 0x9e3779b97f4a7c15L) ^ in.hashCode.toLong)
      f.observations += 1

  /** One instruction is evaluated (attributed to the innermost computation). */
  def instruction(): Unit =
    if stack.nonEmpty then stack.last.self += 1 else unattributedInstructions += 1

  /** The current computation ends. `complete = false`: it was abandoned by a restart (or is the restarted one). */
  def end(complete: Boolean, result: Any, out: Any): Unit =
    if stack.isEmpty then return
    val f = stack.remove(stack.length - 1)
    val stats = Seq(total, perRound.getOrElseUpdate(f.round, Stats()), perLabel.getOrElseUpdate(label(f.dom), Stats()))
    val entry = isEntry(f.dom)
    if !complete then
      stats.foreach(_.abandoned(f.self, entry))
      perReason.getOrElseUpdate(f.reason, Stats()).abandoned(f.self, entry)
      return
    // the nested computation's inputs are inputs of the enclosing computation
    if stack.nonEmpty then
      val p = stack.last
      p.acc += f.acc
      p.observations += f.observations
    val resultHash = (if result == null then 0 else result.hashCode) * 31 + (if out == null then 0 else out.hashCode)
    val key = (f.dom, f.inHash)
    val fps = seen.getOrElseUpdate(key, mutable.LongMap())
    fps.get(f.acc) match
      case Some(s) =>
        if s.result != resultHash then resultMismatches += 1
        val reason = f.reason + (if s.round < f.round then " (earlier round)" else " (same round)")
        stats.foreach(_.computed(f.self, redundant = true, entry))
        perReason.getOrElseUpdate(reason, Stats()).computed(f.self, redundant = true, entry)
      case None =>
        fps(f.acc) = Seen(f.round, resultHash)
        stats.foreach(_.computed(f.self, redundant = false, entry))
        perReason.getOrElseUpdate(f.reason, Stats()).computed(f.self, redundant = false, entry)

  /** The cache entry of `dom` with in-state `in` was removed at the end of a round, for `reason`. */
  def removed(dom: Any, in: Any, reason: String): Unit =
    removedReason((dom, in.hashCode)) = reason

  /** The instructions of the computations that are still active (e.g., after a timeout). */
  def unfinishedInstructions: Long = stack.iterator.map(_.self).sum

  def report(out: java.io.PrintWriter, top: Int = 50): Unit =
    out.println(s"# redundant computations: computations of a fixpoint node whose in-state and observed inputs (heap cells read")
    out.println(s"# with their versions, global table values, reused cache results) equal those of an earlier complete")
    out.println(s"# computation of the same node. Work = instructions evaluated (self, i.e. excluding nested computations).")
    out.println(s"reuses\t$reuses")
    out.println(s"result_mismatches\t$resultMismatches")
    out.println(s"unattributed_instructions\t$unattributedInstructions")
    out.println(s"unfinished_instructions\t$unfinishedInstructions")
    out.println(Stats.header("scope"))
    out.println(total.row("total"))
    perRound.foreach((r, s) => out.println(s.row(s"round $r")))
    perReason.foreach((r, s) => out.println(s.row(s"reason: $r")))
    perLabel.toSeq.sortBy(-_._2.redundantInstr).take(top).foreach((l, s) => out.println(s.row(s"node: $l")))

object RedundancyTracker:
  // splitmix64
  private def mix(x0: Long): Long =
    var x = x0 + 0x9e3779b97f4a7c15L
    x = (x ^ (x >>> 30)) * 0xbf58476d1ce4e5b9L
    x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL
    x ^ (x >>> 31)

  final class Stats:
    var computations, redundant, abandonedComputations: Long = 0L
    var entryComputations, entryRedundant: Long = 0L
    var instr, redundantInstr, abandonedInstr: Long = 0L
    var entryInstr, entryRedundantInstr: Long = 0L

    def computed(self: Long, redundant: Boolean, entry: Boolean): Unit =
      computations += 1; instr += self
      if redundant then { this.redundant += 1; redundantInstr += self }
      if entry then
        entryComputations += 1; entryInstr += self
        if redundant then { entryRedundant += 1; entryRedundantInstr += self }

    def abandoned(self: Long, entry: Boolean): Unit =
      abandonedComputations += 1; abandonedInstr += self

    def row(name: String): String =
      Seq(name, computations, redundant, entryComputations, entryRedundant, abandonedComputations,
        instr + abandonedInstr, instr, redundantInstr, entryInstr, entryRedundantInstr, abandonedInstr).mkString("\t")

  object Stats:
    def apply(): Stats = new Stats
    def header(first: String): String =
      Seq(first, "computations", "redundant", "entry_computations", "entry_redundant", "abandoned",
        "instr_all", "instr_complete", "instr_redundant", "entry_instr", "entry_instr_redundant", "instr_abandoned").mkString("\t")
