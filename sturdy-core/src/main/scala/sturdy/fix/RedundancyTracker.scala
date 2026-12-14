package sturdy.fix

import scala.collection.mutable

/**
 * Diagnostics: counts the computations of methods that the fixpoint repeats although none of their inputs changed.
 *
 * A *computation* of a method is one analysis of its entry node (`isEntry`; `StackedStates.push` returning `Continue`
 * up to its `pop`). Its inputs are its in-state and everything that it, its loop heads and the methods it calls
 * observed:
 *
 *  - every read of a cell of the global state (`ReadTracker.read`) together with the version of the cell, a counter that
 *    increases whenever the cell grows (`ReadTracker.grew`), or, for cells whose value is passed (`readValue`, e.g.
 *    the global tables that every round rebuilds), the hash of the value read;
 *  - every result that it took from the fixpoint cache or from a recurrent call instead of computing it (`reused`),
 *    with the hash of that result and output state (or "no result yet");
 *  - the node and in-state of every computation nested in it (`begin`): the in-state of a callee is widened against
 *    the in-states of the active frames of the same node, which lie outside of the computation.
 *
 * The *fingerprint* of a computation is a multiset hash of these inputs. A computation is *redundant* if an earlier,
 * complete computation of the same method with the same in-state had the same fingerprint: the analysis is
 * deterministic, so the computation repeats the earlier one. As a check, the tracker counts the redundant computations
 * whose result differs from the result of the computation they repeat (`resultMismatches`); with `debug > 0` it keeps
 * the results and prints the first `debug` mismatches with the parts of the results that differ.
 *
 * Computations that a restart abandons (or the restarted computation itself) are incomplete: they are counted as
 * abandoned and never serve as the earlier computation of a redundant one.
 *
 * @param label   names the method of an entry node
 * @param isEntry whether a node is a method entry
 */
final class RedundancyTracker(val label: Any => String, val isEntry: Any => Boolean, val debug: Int = 0,
                              val debugInputs: Boolean = false):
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
    // with debug: the inputs, for the diagnosis of mismatches
    val inputs: mutable.ArrayBuffer[Any] = if debugInputs then mutable.ArrayBuffer() else null

  private val stack = mutable.ArrayBuffer[TFrame]()

  // per method and hash of its in-state: the fingerprints of its complete computations, with the round of the first such
  // computation and the hash of its result (with debug also the result, the output state and the inputs)
  private final class Seen(val round: Int, val result: Int, val res: Any, val out: Any, val inputs: Seq[Any])
  private val seen = mutable.HashMap[(Any, Int), mutable.LongMap[Seen]]()

  // the reason why each node and in-state was removed from the cache at the end of the last round that removed it
  private val removedReason = mutable.HashMap[(Any, Int), String]()

  // statistics
  val total: Stats = Stats()
  val perRound: mutable.TreeMap[Int, Stats] = mutable.TreeMap()
  // per reason for which the method was computed again and whether the repeated computation is of an earlier round
  val perReason: mutable.TreeMap[String, Stats] = mutable.TreeMap()
  val perLabel: mutable.HashMap[String, Stats] = mutable.HashMap()
  var resultMismatches: Long = 0L
  private var printed = 0

  def startRound(r: Int): Unit = round = r

  /** A computation of `dom` with in-state `in` starts. `entry` describes the cache entry of the node and in-state before
   * the computation (`"none"`, `"unstable"`, `"outdated"`, `"stable"`), `iterate` whether the fixpoint algorithm
   * analyzes the node again because its result grew. */
  def begin(dom: Any, in: Any, entry: String, iterate: Boolean): Unit =
    val inHash = in.hashCode
    // the node and in-state of a nested computation are inputs of the enclosing computation: the in-state of a call
    // depends on the active frames of the stack (stack widening against the in-states of active frames of the same
    // node), which lie outside of the enclosing computation
    if stack.nonEmpty then
      val p = stack.last
      p.acc += mix(mix(dom.hashCode.toLong + 0x632be59bd9b4e019L) + inHash)
      if p.inputs != null then p.inputs += (("computes", dom, inHash))
    if !isEntry(dom) then return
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
      if f.inputs != null then f.inputs += (("read", id, version(id)))

  /** The current computation reads the value of cell `id` of a global state that is not versioned. */
  def readValue(id: Int, value: Any): Unit =
    if stack.nonEmpty then
      val f = stack.last
      f.acc += mix(((id.toLong << 32) | (value.hashCode.toLong & 0xffffffffL)) ^ 0x5bd1e9955bd1e995L)
      if f.inputs != null then f.inputs += (("value", id, value))

  /** The current computation uses the cached result of node `dom` with in-state `in` (result and out null: no result). */
  def reused(dom: Any, in: Any, result: Any, out: Any): Unit =
    if stack.nonEmpty then
      val f = stack.last
      // each component is mixed separately: combining them with xor loses information, e.g., the in- and out-state of
      // a loop head whose out-state is its in-state cancel out
      var h = mix(dom.hashCode.toLong)
      h = mix(h + in.hashCode)
      h = mix(h + (if result == null then 0x7fffffffL else result.hashCode.toLong))
      h = mix(h + (if out == null then 0 else out.hashCode))
      f.acc += h
      if f.inputs != null then f.inputs += (("reused", dom, in.hashCode, result, out))

  /** The computation of `dom` ends. `complete = false`: it was abandoned by a restart (or is the restarted one). */
  def end(dom: Any, complete: Boolean, result: Any, out: Any): Unit =
    if !isEntry(dom) || stack.isEmpty then return
    val f = stack.remove(stack.length - 1)
    val stats = Seq(total, perRound.getOrElseUpdate(f.round, Stats()), perLabel.getOrElseUpdate(label(f.dom), Stats()))
    if !complete then
      stats.foreach(_.abandoned += 1)
      perReason.getOrElseUpdate(f.reason, Stats()).abandoned += 1
      return
    // the inputs of the called method are inputs of the calling one
    if stack.nonEmpty then
      val p = stack.last
      p.acc += f.acc
      if p.inputs != null then p.inputs ++= f.inputs
    val resultHash = (if result == null then 0 else result.hashCode) * 31 + (if out == null then 0 else out.hashCode)
    val fps = seen.getOrElseUpdate((f.dom, f.inHash), mutable.LongMap())
    fps.get(f.acc) match
      case Some(s) =>
        if s.result != resultHash then
          resultMismatches += 1
          if printed < debug then
            printed += 1
            printMismatch(f, s, result, out)
        val reason = f.reason + (if s.round < f.round then " (earlier round)" else " (same round)")
        stats.foreach(_.computed(redundant = true))
        perReason.getOrElseUpdate(reason, Stats()).computed(redundant = true)
      case None =>
        fps(f.acc) =
          if debug > 0 then Seen(f.round, resultHash, result, out, if f.inputs == null then null else f.inputs.toSeq)
          else Seen(f.round, resultHash, null, null, null)
        stats.foreach(_.computed(redundant = false))
        perReason.getOrElseUpdate(f.reason, Stats()).computed(redundant = false)

  private def printMismatch(f: TFrame, s: Seen, result: Any, out: Any): Unit =
    val err = System.err
    def show(x: Any) = String.valueOf(x).take(3000)
    err.println(s"REDUNDANCY-MISMATCH ${f.dom} (round ${f.round}, ${f.reason}; earlier: round ${s.round})")
    if s.inputs != null then compareInputs(f, s)
    if s.res != result then err.println(s"  result earlier: ${show(s.res)}\n  result now:     ${show(result)}")
    def diff(path: String, a: Any, b: Any, depth: Int): Unit =
      if a != b then (a, b) match
        case (x: Iterable[?], y: Iterable[?]) if depth < 4 && x.size == y.size && !x.isInstanceOf[collection.Set[?]] && !x.isInstanceOf[collection.Map[?, ?]] =>
          x.iterator.zip(y.iterator).zipWithIndex.foreach { case ((u, v), i) => diff(s"$path($i)", u, v, depth + 1) }
        case (x: Product, y: Product) if depth < 4 && x.productArity == y.productArity && x.getClass == y.getClass && x.productArity > 0 =>
          (0 until x.productArity).foreach(i => diff(s"$path.${x.productElementName(i)}", x.productElement(i), y.productElement(i), depth + 1))
        case _ =>
          err.println(s"  $path earlier (${a.getClass.getSimpleName}): ${show(a)}\n  $path now     (${b.getClass.getSimpleName}): ${show(b)}")
    diff("out", s.out, out, 0)

  private def compareInputs(f: TFrame, s: Seen): Unit =
    val err = System.err
    def show(x: Any) = String.valueOf(x).take(3000)
    def counts(xs: Seq[Any]) = xs.groupMapReduce(x => x)(_ => 1)(_ + _)
    err.println(s"  inputs equal as multisets: ${counts(s.inputs) == counts(f.inputs.toSeq)} (${s.inputs.size} / ${f.inputs.size})")
    if counts(s.inputs) != counts(f.inputs.toSeq) then
      (counts(s.inputs).keySet diff counts(f.inputs.toSeq).keySet).foreach(x => err.println(s"  input only earlier: ${show(x)}"))
      (counts(f.inputs.toSeq).keySet diff counts(s.inputs).keySet).foreach(x => err.println(s"  input only now: ${show(x)}"))

  /** The cache entry of `dom` with in-state `in` was removed at the end of a round, for `reason`. */
  def removed(dom: Any, in: Any, reason: String): Unit =
    if isEntry(dom) then removedReason((dom, in.hashCode)) = reason

  def report(out: java.io.PrintWriter, top: Int = 50): Unit =
    out.println("# redundant computations of methods: computations of a method entry whose in-state and observed inputs (heap")
    out.println("# cells read with their versions, global table values, reused cache results, also of the loop heads and")
    out.println("# called methods) equal those of an earlier complete computation of the same method and in-state.")
    out.println(s"result_mismatches\t$resultMismatches")
    out.println(s"unfinished\t${stack.size}")
    out.println(Seq("scope", "computations", "redundant", "abandoned").mkString("\t"))
    out.println(total.row("total"))
    perRound.foreach((r, s) => out.println(s.row(s"round $r")))
    perReason.foreach((r, s) => out.println(s.row(s"reason: $r")))
    perLabel.toSeq.sortBy(-_._2.redundant).take(top).foreach((l, s) => out.println(s.row(s"method: $l")))

object RedundancyTracker:
  // splitmix64
  private def mix(x0: Long): Long =
    var x = x0 + 0x9e3779b97f4a7c15L
    x = (x ^ (x >>> 30)) * 0xbf58476d1ce4e5b9L
    x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL
    x ^ (x >>> 31)

  final class Stats:
    var computations, redundant, abandoned: Long = 0L
    def computed(redundant: Boolean): Unit =
      computations += 1
      if redundant then this.redundant += 1
    def row(name: String): String = Seq(name, computations, redundant, abandoned).mkString("\t")
