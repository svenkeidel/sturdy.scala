package sturdy.fix

import sturdy.control.{ControlObservable, FixpointControlEvent}
import sturdy.effect.EffectStack
import sturdy.effect.RecurrentCall
import sturdy.effect.SturdyThrowable
import sturdy.effect.{CombineTrySturdy, TrySturdy}
import sturdy.util.{LinearStateOperationCounter, Profiler}
import sturdy.values.{Changed, Finite, Join, MaybeChanged, StackWidening, Unchanged, Widen}

import scala.collection.mutable
import scala.collection.mutable.ListBuffer
import scala.util.Failure
import scala.util.Success
import scala.util.Try


/**
  *
  * @param state
  * @param inStateWidening
  * @param readPriorOutput if true, try to find prior cache entry and reuse it instead of recursing
  * @param storeNonrecursiveOutput if true, store the output of nonrecursive functions in the cache.
  *                                This may lead to additional cache hits during fixed-pointing, and it
  *                                can be useful when using the cache after the fixed-point is computed.
  * @param storeIntermediateOutput if true, store intermediate output in the cache, even when it is not
  *                                stable yet. This requires dependency tracking, which may negatively impact
  *                                the performance. This enables reading temporarily stable output when
  *                                `readPriorOutput` is true, which may positively impact the performance.
  * @param observers
  * @tparam Dom
  * @tparam Codom
  * @tparam In
  * @tparam Out
  */
final class StackedStates[Dom, Codom, In, Out](val state: StateT[In, Out])
                                              (val inStateWidening: InStateWidening[Dom, state.In],
                                               readPriorOutput: Boolean, storeNonrecursiveOutput: Boolean, storeIntermediateOutput: Boolean,
                                               observers: Iterable[Stack.FixEvent => Unit])
                                              (using Finite[Dom], Join[Codom], Widen[Codom])
  extends Stack[Dom, Codom, In, Out]:

  /** Set of active calls identified by their context and their stack position.
   * Each call can only be active once since a second invocation triggers a recurrent call.
   */
//  private val stack: MutableMap[(Dom, state.In), FrameInstanceInfo] = Maps.mutable.empty()
  private val stack: mutable.Map[(Dom, state.In), FrameInstanceInfo] = mutable.Map()
  private var stackHeight: Int = 0

  private var dependencyStack: List[ListBuffer[OutCacheEntry]] = List(ListBuffer.empty)
  private inline def pushDependencyStack(): Unit = {
    if (storeIntermediateOutput)
      dependencyStack = ListBuffer.empty +: dependencyStack
  }
  private inline def popDependencyStack(): List[OutCacheEntry] =
    if (storeIntermediateOutput) {
      val depInfo = dependencyStack.head
      dependencyStack = dependencyStack.tail
      depInfo.toList
    } else {
      List.empty
    }
  private inline def addParentDependency(out: OutCacheEntry): Unit = {
    if (storeIntermediateOutput) {
      if (Fixpoint.DEBUG_PRIOR_OUTPUT)
        println(s"${stackHeightMinusOneIndent}REGISTER PARENT DEPENDENCY <- $out")
      dependencyStack.head += out
    }
  }


  /** Cache of the outputs of previously executed co-recurrent stack frames. */
  private val outCache: mutable.Map[(Dom, state.In), OutCacheEntry] = mutable.Map()

  override def getCache: Map[Dom, TrySturdy[Codom]] = outCache.filter((_, e) => !e.removed).groupBy(_._1._1).view.mapValues { m =>
    m.values.map(_.result).reduce((r1,r2) => Join(r1,r2).get)
  }.toMap

  class OutCacheEntry(dom: Dom, in: state.In, var result: TrySturdy[Codom], var out: state.Out, var stability: Stability, val dependencies: mutable.Set[OutCacheEntry]) extends StableMaker:
    // the active frames (by stack height) on whose results the computations of this unstable entry depend (null:
    // none). When such a frame is popped, the entry depends on the dependencies of that frame instead, or it is
    // outdated (see resolveDependents).
    var depSet: mutable.BitSet = null
    // the lowest active frame on which the entry depends (Int.MaxValue: none)
    def dep: Int = if (depSet == null || depSet.isEmpty) Int.MaxValue else depSet.head
    // with a ReadTracker: the parts of the global state that the computations of this entry read, and their writes
    var reads: ReadTracker.Collected = ReadTracker.empty
    // increases whenever the result or output of the entry changes (Opts.reviveOutdated)
    var version: Int = 0
    // with Opts.reviveOutdated: the direct inputs of the latest computation of the entry (see revive), or null
    var inputs: Inputs = null
    // with Opts.reviveAcrossRounds: the entry was removed at the end of a round and is kept to be revived (it is
    // outdated)
    var removed: Boolean = false
    def isStable: Boolean = stability eq Stability.Stable
    def mayReadEntry: Boolean = (stability eq Stability.Stable) || storeIntermediateOutput && (stability eq Stability.Unstable)
    override def toString: String = s"OutCacheEntry($dom, $in, $stability) = $result:$out"
    override def markPermanentlyStable(): Unit =
      Profiler.addData("fix_stable", 1)(_ + 1)
      OutCacheEntry.this.stability = Stability.Stable
      // the frame of this entry (at the current height) has converged, and so have the unstable entries that it
      // depends on (computed in its last iteration) if they only depended on frames at or above it
      if (sturdy.util.Opts.perFrameStability) {
        val root = stackHeight
        var todo: List[OutCacheEntry] = dependencies.toList
        while (todo.nonEmpty) {
          val e = todo.head
          todo = todo.tail
          if ((e.stability eq Stability.Unstable) && e.dep >= root) {
            e.stability = Stability.Stable
            todo = e.dependencies.toList ++ todo
          }
        }
      }

  object OutCacheEntry:
    def unapply(out: OutCacheEntry): (TrySturdy[Codom], state.Out) = (out.result, out.out)

  enum Stability:
    case Stable
    case Unstable
    case Outdated


  private def invalidateCache(out: OutCacheEntry): Unit =
    if (out.stability == Stability.Unstable) {
      if (Fixpoint.DEBUG_PRIOR_OUTPUT)
        println(s"${stackHeightIndent}  INVALIDATE PRIOR OUTPUT $out")
      out.stability = Stability.Outdated
      out.dependencies.foreach(invalidateCache)
    }

  /** Set of _active_ stack frames that have recurred.
   *  When a stack frame becomes inactive, it is also removed from this set.
   */
  private val corecurrentCalls: mutable.Set[Int] = mutable.BitSet()

  // with Opts.joinedInStates: per node, the widening of all in-states with which it was requested
  private val inSummaries: mutable.HashMap[Dom, state.In] = mutable.HashMap()
  private val widenUnit: Widen[Unit] = (_: Unit, _: Unit) => MaybeChanged.Unchanged(())
  private def summarizeIn(dom: Dom, in: state.In): state.In =
    inSummaries.get(dom) match
      case None =>
        inSummaries(dom) = in
        in
      case Some(summary) =>
        val widened = state.widenIn[Unit](using widenUnit)(dom)(((), summary), ((), in))
        if (widened.hasChanged) {
          val s = widened.get._2
          inSummaries(dom) = s
          s
        } else summary

  // records the reads of the global state of the computations (Opts.cacheAcrossRounds), or null
  var readTracker: ReadTracker = null
  private def redundancy: RedundancyTracker = if (readTracker == null) null else readTracker.redundancy

  // Opts.reviveOutdated: an outdated cache entry (its computation depended on a frame that iterated or was abandoned)
  // is used again instead of being recomputed if a computation of its node now would observe the same inputs as its
  // latest computation did. The analysis is deterministic, so that computation would compute the same result: using
  // the entry is equivalent to recomputing it (up to the stack widening of the in-states of the nodes it calls, which
  // depends on the active frames; the cache ignores this for every entry it reads).
  //
  // The direct inputs of a computation (`Inputs`) are the cells of the global state it read (ReadTracker ids, with the
  // version of the cell at the first read), and the answers to its requests of nodes (`Callee`): the cache entry and
  // its version that a cache read or a recurrent call returned, no entry for a recurrent call without result, and for
  // a computed callee its entry after the computation (the result of the computation must be the result of the entry;
  // otherwise the inputs are not recorded). Inputs of nested computations are checked through their entries. An
  // entry is revived (`revive`) if every cell has its version, and every callee would give the same answer now: the
  // same entry with the same version, which is an active frame (a recurrent call), a readable entry, or an outdated
  // entry that can be revived itself (a cycle of such entries is revived together). Like a recomputation, a revived
  // entry is unstable, depends on the active frames it called and on the dependencies of the unstable entries it read,
  // and makes the recurrent calls of its computation (so that an active frame whose result it read iterates if that
  // result grows). The class tables of Opts.globalClassState are rebuilt in every round, so only entries of the
  // current round are revived.
  //
  // Opts.reviveAcrossRounds: the entries that `invalidateReads` removes at the end of a round are kept as outdated
  // entries (`removed`) and revived in the same way in a later round. The cells of the global state keep their
  // versions across rounds; the class tables, which every round rebuilds, are read with `readValue` and compared by
  // value. A removed entry that is computed again is replaced by a new entry (and its effects are removed, `onRemove`),
  // as if it had been removed; removed entries that are not used again are removed after the final round
  // (`dropRemoved`).
  private val reviving: Boolean = sturdy.util.Opts.reviveOutdated
  private val acrossRounds: Boolean = sturdy.util.Opts.reviveAcrossRounds
  private val keepCurrent: Boolean = sturdy.util.Opts.keepCurrentEntries
  // the callee's entry and its version, result and out-state when it was read (entry null: the ⊥ of a recurrent call)
  final class Callee(val key: (Dom, state.In), val entry: OutCacheEntry, val version: Int, val result: TrySturdy[Codom], val out: state.Out)
  // reads: id << 32 | version; valueIds and values: the keys read with readValue and their values
  final class Inputs(val reads: Array[Long], val valueIds: Array[Int], val values: Array[Any], val callees: Array[Callee])
  private final class FrameInputs:
    val reads: mutable.LongMap[Int] = mutable.LongMap()
    val values: mutable.LongMap[Any] = mutable.LongMap()
    val callees: mutable.ArrayBuffer[Callee] = mutable.ArrayBuffer()
    var unknown: Boolean = false
  private val frameInputs: mutable.ArrayBuffer[FrameInputs] = mutable.ArrayBuffer()
  private var readHookInstalled = false
  private def recordReads: Boolean = (reviving || acrossRounds || keepCurrent) && readTracker != null
  // the onRemove of the last invalidateReads (for removed entries that are computed again)
  private var removeHook: (Dom, state.In) => Unit = null

  private val reviveDebug = System.getenv("STURDY_REVIVE_DEBUG") != null
  private val reviveFailures = mutable.HashMap[String, Int]().withDefaultValue(0)
  private def readsCause(in: Inputs): String =
    if (in.reads.exists(r => readTracker.version((r >>> 32).toInt) != r.toInt)) "heap/table version" else "table value"
  // Whether the entry may be used again in a later round (Opts.reviveAcrossRounds, Opts.keepCurrentEntries): only if it
  // replays no writes to the class tables. A reused entry replays the writes of all its computations (they accumulate,
  // see `pop`), also those of earlier iterations whose callees are no longer in the cache: e.g., it would mark a class
  // as initialized without the computation of its static initializer (and its call-graph edges) in the cache.
  private def reusableAcrossRounds(e: OutCacheEntry): Boolean = e.reads.writes.isEmpty

  // whether the reads of the inputs have their current versions and values
  private def readsCurrent(in: Inputs): Boolean =
    var i = 0
    var ok = true
    while (ok && i < in.reads.length) {
      val r = in.reads(i)
      ok = readTracker.version((r >>> 32).toInt) == r.toInt
      i += 1
    }
    i = 0
    while (ok && i < in.valueIds.length) {
      val v = in.values(i)
      val cur = readTracker.currentValue(readTracker.keyOf(in.valueIds(i)))
      ok = (cur.asInstanceOf[AnyRef] eq v.asInstanceOf[AnyRef]) || cur == v
      i += 1
    }
    ok
  private def currentInputs: FrameInputs = if (recordReads && stackHeight > 0) frameInputs(stackHeight - 1) else null
  private def recordCallee(key: (Dom, state.In), entry: OutCacheEntry): Unit =
    val fi = currentInputs
    if (fi != null)
      fi.callees += (if (entry == null) Callee(key, null, 0, null, null.asInstanceOf[state.Out])
                     else Callee(key, entry, entry.version, entry.result, entry.out))

  // revives the outdated entry if a computation of its node would observe the same inputs (see above)
  private def revive(top: OutCacheEntry): Boolean =
    val candidates = mutable.LinkedHashSet[OutCacheEntry]()
    val failed = mutable.HashSet[OutCacheEntry]()
    var cause: String = null
    val kind = if (top.removed) "removed" else "outdated"
    def fail(c: String): Boolean = { if (cause == null) cause = c; false }
    def answers(c: Callee): Boolean =
      val cur = outCache.get(c.key).orNull
      if (reviveDebug && cur != null && (cur ne c.entry) && c.entry != null && !cur.removed) {
        if (!((cur.result eq c.result) || cur.result == c.result)) fail("callee replaced, result differs")
        else if (!((cur.out.asInstanceOf[AnyRef] eq c.out.asInstanceOf[AnyRef]) || cur.out == c.out)) fail("callee replaced, out differs")
      }
      if (reviveDebug && cur == null && c.entry != null) fail("callee gone")
      if (reviveDebug && cur != null && (cur eq c.entry) && cur.version != c.version) fail("callee version")
      // the same entry at the same version, or (Opts.reviveAcrossRounds) an entry with the same result, e.g. a removed
      // entry that was computed again
      def same =
        if (cur eq c.entry) cur == null || cur.version == c.version
        else acrossRounds && cur != null && c.entry != null && !cur.removed &&
          ((cur.result eq c.result) || cur.result == c.result) && ((cur.out.asInstanceOf[AnyRef] eq c.out.asInstanceOf[AnyRef]) || cur.out == c.out)
      if (!same) fail("callee differs")
      else if (cur == null) stack.contains(c.key) || fail("bottom callee not active")
      else if (stack.contains(c.key) || cur.mayReadEntry) true
      else if (cur.stability eq Stability.Outdated) valid(cur)
      else fail("callee unstable")
    def valid(e: OutCacheEntry): Boolean =
      if (candidates.contains(e)) true // a cycle: revived together
      else if (failed.contains(e)) false
      else {
        val in = e.inputs
        val ok = (in != null || fail("no inputs")) && {
          candidates += e
          var ok = readsCurrent(in) || fail(if (reviveDebug) readsCause(in) else "reads")
          var i = 0
          while (ok && i < in.callees.length) {
            ok = answers(in.callees(i))
            i += 1
          }
          ok
        }
        if (!ok) { candidates -= e; failed += e }
        ok
      }
    // entries of earlier rounds replay their writes (the tables are rebuilt in every round)
    val ok = valid(top) && (candidates.forall(e => !e.removed || reusableAcrossRounds(e)) || fail("table writes"))
    if (!ok) {
      Profiler.addData("fix_revive_failed", 1)(_ + 1)
      if (reviveDebug) reviveFailures(s"$kind: $cause") += 1
      false
    } else {
      // the dependencies of the revived entries: the active frames they called and the dependencies of the unstable
      // entries they read (the same for all of them, which over-approximates the dependencies within a cycle)
      val deps = mutable.BitSet()
      val recurrentHeights = mutable.BitSet()
      var readUnstable = false
      candidates.foreach(e => e.inputs.callees.foreach { c =>
        stack.get(c.key) match
          case Some(info) =>
            val h = info.frameIdWithInStateOfCache.get
            deps += h
            recurrentHeights += h
          case None =>
            val cur = outCache(c.key)
            if (!candidates.contains(cur) && !cur.isStable) {
              readUnstable = true
              if (cur.depSet != null) deps |= cur.depSet
            }
      })
      // like a frame that pops without depending on an active frame, the revived entries are stable if they depend on
      // no active frame and read no unstable entry
      val stable = deps.isEmpty && !readUnstable
      candidates.foreach { e =>
        e.stability = if (stable) Stability.Stable else Stability.Unstable
        e.removed = false
        if (trackDeps) {
          e.depSet = if (deps.isEmpty) null else deps.clone()
          deps.foreach(d => dependents(d) += e)
        }
      }
      // the recurrent calls of the computations (see recurrent)
      recurrentHeights.foreach { h =>
        corecurrentCalls += h
        dependOn(h)
      }
      addParentDependency(top)
      Profiler.addData("fix_revived", candidates.size)(_ + candidates.size)
      if (reviveDebug) reviveFailures(s"$kind: revived (entries: ${candidates.size min 2})") += 1
      true
    }

  // With Opts.restartFrames (sturdy-fixpoint-lean, Iteration.lean, `Restart`): the nodes (e.g., method entries) whose
  // frames are restarted instead of unfolded, or null. If such a node is requested with an in-state that its active
  // frame does not cover, no new frame is pushed: the frames above the active frame are abandoned (their requests are
  // answered as recurrent calls without result, and they store nothing in the cache), and the active frame is
  // analyzed again with the join of both in-states (PopResult.Restart). A node then has at most one active frame,
  // whose in-state grows like the in-state of a loop head.
  var restartable: Dom => Boolean = null
  // With Opts.restartLoopsInInvocation: for a restartable node, the node that owns its frames (e.g., the method entry
  // of a loop head), or None. A frame of the node is restarted only if it lies above the innermost active frame of
  // its owner, i.e., in the same invocation of the method; a frame of an outer invocation is kept, and a new frame
  // is pushed. The owner must be restartable. Null: every active frame is restarted.
  var restartOwner: Dom => Option[Dom] = null
  private def restartsActiveFrame(dom: Dom, activeHeight: Int): Boolean =
    restartOwner == null || (restartOwner(dom) match
      case Some(owner) => activeByNode.get(owner) match
        case Some((_, ownerHeight) :: _) => ownerHeight < activeHeight
        case _ => true
      case None => true)
  private def tracked(dom: Dom): Boolean = restartable != null && restartable(dom)
  // per restartable node, its active frames (in-state and stack height), the most recent first
  private val activeByNode: mutable.HashMap[Dom, List[(state.In, Int)]] = mutable.HashMap()
  // the pending restart: the height of the frame to restart and its new in-state (restartHeight < 0: none)
  private var restartHeight: Int = -1
  private var restartIn: state.In = null.asInstanceOf[state.In]
  private val unitJoin: Join[Unit] = (_: Unit, _: Unit) => MaybeChanged.Unchanged(())

  // With a read tracker (Opts.cacheAcrossRounds): per node and in-state, the nodes and in-states that its computations
  // called directly (whether they computed them, read their cache entries or called them recurrently), since it was
  // last invalidated by `invalidateReads` (all computations, not only the latest one: the cache entry of the node can
  // stem from an earlier computation, e.g. when the latest one was abandoned by a restart); and the nodes and
  // in-states of the active frames, by stack height.
  // (initialized at the first push: the read tracker is set after the construction)
  private lazy val calleeKeys: mutable.HashMap[(Dom, state.In), mutable.HashSet[(Dom, state.In)]] =
    if (readTracker != null) mutable.HashMap() else null
  private val frameKeys: mutable.ArrayBuffer[(Dom, state.In)] = mutable.ArrayBuffer()

  // At the end of a round, removes the cache entries that are not stable or whose reads changed, and the entries whose
  // computation called a removed entry, transitively (also through nodes without a cache entry). A kept entry is
  // reused in the next round without its computation being repeated, so its computation must not depend on an entry
  // that the next round recomputes: otherwise the effects logged for the removed entry (e.g. call edges, see
  // `onRemove`) would be lost, as no computation of the next round reaches the removed node in that in-state. The
  // dependencies of the cache entries do not cover this: a read of a stable entry is not recorded, and an entry can be
  // replaced by a later computation of its node.
  override def invalidateReads(changed: scala.collection.immutable.BitSet, onRemove: (Dom, state.In) => Unit): Int =
    val callers = mutable.HashMap[(Dom, state.In), mutable.ArrayBuffer[(Dom, state.In)]]()
    if (calleeKeys != null)
      calleeKeys.foreach((k, cs) => cs.foreach(c => callers.getOrElseUpdate(c, mutable.ArrayBuffer()) += k))
    val keyOf = mutable.HashMap[OutCacheEntry, (Dom, state.In)]()
    outCache.foreach((k, e) => keyOf(e) = k)
    outCache.foreach((k, e) => e.dependencies.foreach(d => keyOf.get(d).foreach(dk => callers.getOrElseUpdate(dk, mutable.ArrayBuffer()) += k)))
    removeHook = onRemove
    // Opts.keepCurrentEntries: a stable entry whose latest computation read the current versions and values and got
    // the current results of its callees is kept. Its transitive reads include those of its callees, so the callees
    // that are removed remove it as their caller: the callees recorded in its inputs count as callers too. It must not
    // replay writes to the class tables (see reusableAcrossRounds).
    def current(e: OutCacheEntry): Boolean =
      keepCurrent && e.inputs != null && readsCurrent(e.inputs) && e.inputs.callees.forall(c =>
        c.entry != null && outCache.get(c.key).exists(cur => (cur eq c.entry) && cur.version == c.version && !cur.removed)) &&
        reusableAcrossRounds(e)
    if (keepCurrent) outCache.foreach((k, e) => if (e.inputs != null && !e.removed)
      e.inputs.callees.foreach(c => callers.getOrElseUpdate(c.key, mutable.ArrayBuffer()) += k))
    // (entries removed in an earlier round, Opts.reviveAcrossRounds, are already removed with their callers)
    var todo = outCache.iterator.filter((_, e) => !e.removed && (!e.isStable || (e.reads.reads & changed).nonEmpty && !current(e))).map(_._1).toList
    if (redundancy != null) todo.foreach { k =>
      val e = outCache(k)
      redundancy.removed(k._1, k._2, if (!e.isStable) "unstable" else "read a changed cell")
    }
    val visited = mutable.HashSet[(Dom, state.In)]() ++= todo
    var removed = 0
    while (todo.nonEmpty) {
      val k = todo.head
      todo = todo.tail
      outCache.get(k) match
        // Opts.reviveAcrossRounds: kept as a removed (outdated) entry, which a later round may revive
        case Some(e) if acrossRounds && e.inputs != null && reusableAcrossRounds(e) =>
          if (!e.removed) removed += 1
          e.stability = Stability.Outdated
          e.removed = true
        case Some(_) =>
          outCache.remove(k)
          removed += 1
          onRemove(k._1, k._2)
          if (calleeKeys != null) calleeKeys.remove(k)
        case None =>
          if (calleeKeys != null) calleeKeys.remove(k)
      callers.get(k).foreach(_.foreach(c => if (visited.add(c)) {
        if (redundancy != null) redundancy.removed(c._1, c._2, "called a removed entry")
        todo = c :: todo
      }))
    }
    removed

  override def dropRemoved(onRemove: (Dom, state.In) => Unit): Int =
    if (reviveDebug) reviveFailures.toSeq.sortBy(-_._2).foreach((c, n) => System.err.println(s"revive failed: $c\t$n"))
    val keys = outCache.iterator.collect { case (k, e) if e.removed => k }.toList
    keys.foreach { k =>
      outCache.remove(k)
      onRemove(k._1, k._2)
      if (calleeKeys != null) calleeKeys.remove(k)
    }
    keys.size

  // The dependencies of the active frames and of the unstable cache entries that may be read (sturdy-fixpoint-lean,
  // Iteration.lean, `popUnstable` and `popUnstable_ok`). Per active frame (by stack height): the heights of the active
  // frames on whose results its computation depends so far (frames that it reached in recurrent calls, and the
  // dependencies of the unstable entries that it read), whether it is looping (a result in it grew and was not
  // iterated on, or it was abandoned by a restart), the looping flag of the frame below before this frame was last
  // popped (restored when the frame is analyzed again), and the unstable entries that depend on it.
  private val trackDeps: Boolean = storeIntermediateOutput || sturdy.util.Opts.perFrameStability
  private var frameDepSets: Array[mutable.BitSet] = Array.fill(64)(mutable.BitSet())
  private var frameLooping: Array[Boolean] = new Array[Boolean](64)
  private var savedLooping: Array[Boolean] = new Array[Boolean](64)
  private var dependents: Array[mutable.ArrayBuffer[OutCacheEntry]] = Array.fill(64)(mutable.ArrayBuffer())
  private def ensureFrame(h: Int): Unit =
    if (h >= frameDepSets.length) {
      val n = math.max(frameDepSets.length * 2, h + 1)
      val old = frameDepSets.length
      frameDepSets = java.util.Arrays.copyOf(frameDepSets, n)
      dependents = java.util.Arrays.copyOf(dependents, n)
      for (k <- old until n) {
        frameDepSets(k) = mutable.BitSet()
        dependents(k) = mutable.ArrayBuffer()
      }
      frameLooping = java.util.Arrays.copyOf(frameLooping, n)
      savedLooping = java.util.Arrays.copyOf(savedLooping, n)
    }
  private var lastPopIndep: Boolean = true
  override def lastPopIndependent: Boolean = lastPopIndep
  private inline def dependOn(d: Int): Unit =
    if (trackDeps && stackHeight > 0)
      frameDepSets(stackHeight - 1) += d
  // When the frame at height `h` is popped, the unstable entries that depend on it either depend on the dependencies
  // `frameDeps` of the frame instead (if `discharge`: the frame recurred, its result is below its cache entry, and
  // nothing in it is looping), or they are outdated: their computations used a result of the frame that is not final
  // (a recurrent call answered without result or with a result that grew, or a frame that a restart abandoned).
  private def resolveDependents(h: Int, discharge: Boolean, frameDeps: mutable.BitSet): Unit =
    val buf = dependents(h)
    var i = 0
    while (i < buf.size) {
      val e = buf(i)
      i += 1
      if ((e.stability eq Stability.Unstable) && e.depSet != null && e.depSet.contains(h)) {
        if (discharge) {
          e.depSet -= h
          e.depSet |= frameDeps
          frameDeps.foreach(d => dependents(d) += e)
        } else {
          Profiler.addData("fix_dep_outdated", 1)(_ + 1)
          e.stability = Stability.Outdated
        }
      }
    }
    buf.clear()
  def hasRecurrentCalls: Boolean = corecurrentCalls.nonEmpty

  /** For diagnostics: the active frames (node and in-state), from the bottom of the stack to the top. */
  def activeFrames: Seq[(Dom, state.In)] =
    stack.toSeq.sortBy(_._2.frameIdWithInStateOfCache.getOrElse(0)).map(_._1)

  override def toString: String =
    s"Stack: ${stack.keys.map(k => k.hashCode()).toString()}\n"+
    s"Cache: ${outCache.toList.map(k => s"${k._1._1} @ ${k._1._2.hashCode()} -> ${k._2.result} @ ${k._2.out.hashCode()}, ${k._2.stability}").sorted.mkString("\n       ")}\n" +
    s"In:    ${outCache.toList.map(k => s"${k._1._2.hashCode()}: ${k._1._2}").sorted.mkString("\n       ")}\n" +
    s"Out:   ${outCache.toList.map(k => s"${k._2.out.hashCode()}: ${k._2.out}").sorted.mkString("\n       ")}\n"

  private def fire(ev: Stack.FixEvent): Unit = observers.foreach(_.apply(ev.asInstanceOf[Stack.FixEvent]))

  /** Current height of the stack. */
  def height: Int = stackHeight //stack.size()

  def stackHeightIndent: String = "  " * (height)
  def stackHeightMinusOneIndent: String = "  " * (height - 1)

  /** Pushes a frame on top of the stack and detects if the frame is recurrent.
   *
   *  If the frame is not recurrent, yields None.
   *  If the frame is recurrent and has not been previously executed, throws a `RecurrentCall` exception.
   *  If the frame is recurrent and has been previously executed, yields the previous result.
   */
  def push(dom: Dom, in: state.In, currentOut: state.Out, iterate: Boolean): PushResult =
    if (Thread.currentThread().isInterrupted)
      throw new InterruptedException

    // a restart is pending: the frames above the restarted frame are abandoned
    if (restartHeight >= 0) {
      Profiler.addData("fix_abandoned", 1)(_ + 1)
      return PushResult.Skip(TrySturdy(throw RecurrentCall((dom, in))), None)
    }

    if (recordReads && !readHookInstalled) {
      readHookInstalled = true
      readTracker.onRead = id =>
        if (stackHeight > 0) {
          val fi = frameInputs(stackHeight - 1)
          if (!fi.reads.contains(id)) fi.reads(id) = readTracker.version(id)
        }
      readTracker.onReadValue = (id, value) =>
        if (stackHeight > 0) {
          val fi = frameInputs(stackHeight - 1)
          if (!fi.values.contains(id)) fi.values(id) = value
        }
    }
    val widenedIn0 = inStateWidening.push(dom, in).get
    // with Opts.joinedInStates, every node is computed in the widening of all in-states it was requested with
    val widenedIn = if (sturdy.util.Opts.joinedInStates) summarizeIn(dom, widenedIn0) else widenedIn0
    val stateFrame = (dom, widenedIn)
    if (calleeKeys != null && stackHeight > 0)
      calleeKeys.getOrElseUpdate(frameKeys(stackHeight - 1), mutable.HashSet()) += stateFrame
    // the cache entry before the computation (for the RedundancyTracker)
    val entryBefore: String = if (redundancy == null) null else outCache.get(stateFrame) match
      case None => "none"
      case Some(e) => e.stability match
        case Stability.Stable => "stable"
        case Stability.Unstable => "unstable"
        case Stability.Outdated => "outdated"
    if (storeIntermediateOutput && iterate) {
      Profiler.addData("fix_invalidate", 1)(_ + 1)
      outCache.get(stateFrame) match
        case Some(entry) => invalidateCache(entry)
        case None => dependencyStack.head.foreach(invalidateCache)
    }

    stack.get(stateFrame) match
      // call is not recurrent
      case None =>
        if (readPriorOutput) {
          val outEntry = outCache.get(stateFrame)
          if (recordReads && !iterate && outEntry.exists(e => (e.stability eq Stability.Outdated) && (if (e.removed) acrossRounds else reviving)))
            revive(outEntry.get)
          if (Fixpoint.DEBUG_PRIOR_OUTPUT && outEntry.isDefined)
            println(s"${stackHeightIndent}FOUND PRIOR OUTPUT $stateFrame <- $outEntry")
          if (outEntry.exists(_.mayReadEntry)) {
            Profiler.addData("fix_read", 1)(_ + 1)
            // previous input subsumes current input and previous result still stable => return previous result
            val OutCacheEntry(result, out) = outEntry.get
            if (Fixpoint.DEBUG_PRIOR_OUTPUT)
              println(s"${stackHeightIndent}READ PRIOR OUTPUT $stateFrame <- $result:$out")
            fire(FixpointControlEvent.Recurrent(stateFrame))
            inStateWidening.pop(dom, in)
            val entry = outEntry.get
            if (trackDeps && !entry.isStable && entry.depSet != null && stackHeight > 0)
              frameDepSets(stackHeight - 1) |= entry.depSet
            if (readTracker != null) readTracker.reuse(entry.reads)
            if (redundancy != null) redundancy.reused(dom, widenedIn, result, out)
            recordCallee(stateFrame, entry)
            return PushResult.Skip(result, Some(out))
          }
        }

        // restart the active frame of the node instead of pushing a new one
        if (restartable != null && restartable(dom)) activeByNode.get(dom) match
          case Some((activeIn, activeHeight) :: _) if restartsActiveFrame(dom, activeHeight) =>
            val joined = state.joinIn[Unit](using unitJoin)(dom)(((), activeIn), ((), widenedIn)).get._2
            val activeFrame = (dom, activeIn)
            stack.get(activeFrame) match
              case Some(info) if joined == activeIn =>
                // the active frame covers the call: a recurrent call of the active frame
                inStateWidening.pop(dom, in)
                return recurrent(activeFrame, info)
              case _ =>
                Profiler.addData("fix_restart", 1)(_ + 1)
                if (Fixpoint.DEBUG)
                  println(s"${stackHeightIndent}RESTART $activeFrame WITH $joined")
                inStateWidening.pop(dom, in)
                restartHeight = activeHeight
                restartIn = joined
                corecurrentCalls += activeHeight
                dependOn(activeHeight)
                // the frames above the restarted frame are abandoned: they are looping
                if (trackDeps && stackHeight > 0) frameLooping(stackHeight - 1) = true
                return PushResult.Skip(TrySturdy(throw RecurrentCall(stateFrame)), None)
          case _ => ()

        // a removed entry that is computed again is replaced by a new entry (Opts.reviveAcrossRounds)
        if (acrossRounds) outCache.get(stateFrame) match
          case Some(e) if e.removed =>
            outCache.remove(stateFrame)
            if (removeHook != null) removeHook(dom, widenedIn)
            if (calleeKeys != null) calleeKeys.remove(stateFrame)
          case _ => ()
        // push call to stack
        Profiler.addData("fix_push", 1)(_ + 1)
        if (readTracker != null) readTracker.begin()
        if (redundancy != null) redundancy.begin(dom, widenedIn, entryBefore, iterate)
        val info = new FrameInstanceInfo(stackHeight)
        stack.put(stateFrame, info)
        if (trackDeps) {
          ensureFrame(stackHeight)
          frameDepSets(stackHeight).clear()
          frameLooping(stackHeight) = false
          // analyzing the frame again (an iteration or a restart) replaces its last analysis: the frame below is
          // looping only if it was before that analysis
          if (iterate && stackHeight > 0) frameLooping(stackHeight - 1) = savedLooping(stackHeight)
        }
        pushDependencyStack()
        if (Fixpoint.DEBUG)
          println(s"${stackHeightIndent}PUSH $stateFrame:$currentOut")
        if (tracked(dom))
          activeByNode(dom) = (widenedIn, stackHeight) :: activeByNode.getOrElse(dom, Nil)
        if (calleeKeys != null) {
          if (frameKeys.length > stackHeight) frameKeys(stackHeight) = stateFrame else frameKeys += stateFrame
        }
        if (recordReads) {
          if (frameInputs.length > stackHeight) frameInputs(stackHeight) = FrameInputs() else frameInputs += FrameInputs()
        }
        stackHeight += 1
        fire(FixpointControlEvent.BeginFixpoint(stateFrame))
        PushResult.Continue(Some(widenedIn))

      case Some(info) =>
        inStateWidening.pop(dom, in)
        recurrent(stateFrame, info)

  // answers a recurrent call of the active frame `stateFrame` with its cache entry
  private def recurrent(stateFrame: (Dom, state.In), info: FrameInstanceInfo): PushResult =
        val currentOut = ()
        // call is recurrent
        Profiler.addData("fix_recurrent", 1)(_ + 1)
        corecurrentCalls += info.frameIdWithInStateOfCache.get
        dependOn(info.frameIdWithInStateOfCache.get)
        if (Fixpoint.DEBUG)
          println(s"${stackHeightIndent}PUSH RECURRENT $stateFrame:$currentOut")
        outCache.get(stateFrame) match
          case None =>
            if (Fixpoint.DEBUG)
              println(s"${stackHeightIndent}POP RECURRENT  $stateFrame")
            fire(FixpointControlEvent.Recurrent(stateFrame))
            if (redundancy != null) redundancy.reused(stateFrame._1, stateFrame._2, null, null)
            recordCallee(stateFrame, null)
            PushResult.Skip(TrySturdy(throw RecurrentCall(stateFrame)), None)
          case Some(out@OutCacheEntry(res, previousOut)) =>
            if (readTracker != null) readTracker.reuse(out.reads)
            if (redundancy != null) redundancy.reused(stateFrame._1, stateFrame._2, res, previousOut)
            recordCallee(stateFrame, out)
            if (Fixpoint.DEBUG)
              println(s"${stackHeightIndent}POP RECURRENT  $stateFrame <- $res:$previousOut")
            fire(FixpointControlEvent.Recurrent(stateFrame))
            PushResult.Skip(res, Some(previousOut))

  /** Pops a frame from the stack and detects if this frame recurred recursively.
   *
   * If the frame recurred, updates the cache to store the result of this frame.
   */
  def pop(dom: Dom, in: state.In, result: TrySturdy[Codom], out: state.Out): PopResult =
    Profiler.addData("fix_pop", 1)(_ + 1)
    val stateFrame = (dom, in)
    inStateWidening.pop(dom, in)
    val previousInfo = stack.remove(stateFrame)
    if (Fixpoint.DEBUG_INVARIANTS && previousInfo.isEmpty)
      throw new IllegalStateException(s"Pop must delete a previously pushed frame but did not $stateFrame")
    val deps = popDependencyStack()
    val frameReads = if (readTracker != null) readTracker.end() else null
    if (redundancy != null) redundancy.end(dom, complete = restartHeight < 0, result, out)

    val newStackHeight = stackHeight - 1
    if (tracked(dom)) activeByNode.get(dom) match
      case Some(_ :: Nil) => activeByNode.remove(dom)
      case Some(_ :: rest) => activeByNode(dom) = rest
      case _ => ()
    if (restartHeight >= 0) {
      // the frame is abandoned, or it is the frame to restart: nothing is stored. The unstable entries that its
      // computations stored become dependencies of the frame below. Otherwise no entry would list them, the iteration
      // of the frame on whose result they depend would not invalidate them, and they could be read with results of
      // that computation that were not final (e.g., a recurrent call without result).
      deps.foreach(addParentDependency)
      corecurrentCalls.remove(newStackHeight)
      if (trackDeps) {
        lastPopIndep = false
        val h = newStackHeight
        val frameDeps = frameDepSets(h)
        frameDeps -= h
        resolveDependents(h, discharge = false, frameDeps)
        if (h > 0) {
          frameDepSets(h - 1) |= frameDeps
          savedLooping(h) = frameLooping(h - 1)
          frameLooping(h - 1) = true
        }
      }
      stackHeight = newStackHeight
      fire(FixpointControlEvent.EndFixpoint())
      if (restartHeight == newStackHeight) {
        restartHeight = -1
        val joined = restartIn
        restartIn = null.asInstanceOf[state.In]
        return PopResult.Restart(joined)
      }
      return PopResult.Stable(StableMaker.empty)
    }
    val isCorecurrent = corecurrentCalls.remove(newStackHeight)
    // the dependencies of the frame on the frames below it
    val frameDeps = if (trackDeps) { val s = frameDepSets(newStackHeight); s -= newStackHeight; s } else null
    if (trackDeps) lastPopIndep = frameDeps.isEmpty
    val updatedResult = if (isCorecurrent) {
      storeCorecurrentOutput(widen = true, stateFrame, result, out, deps)
    } else if (storeNonrecursiveOutput) {
      storeCorecurrentOutput(widen = false, stateFrame, result, out, deps) match {
        case s@PopResult.Stable(_) => s
        // with Opts.perFrameStability, the new entry can be marked as stable
        case PopResult.Unstable(_, _) =>
          PopResult.Stable(if (sturdy.util.Opts.perFrameStability) outCache.get(stateFrame).getOrElse(StableMaker.empty) else StableMaker.empty)
        // storeCorecurrentOutput never restarts
        case r@PopResult.Restart(_) => r
      }
    } else {
      if (Fixpoint.DEBUG)
        println(s"${stackHeightMinusOneIndent}POP  $stateFrame:$in \n${stackHeightIndent}  <- $result:$out")
      if (storeIntermediateOutput) {
        val outCacheEntry = OutCacheEntry(dom, in, result, out, Stability.Unstable, mutable.Set() ++ deps)
        addParentDependency(outCacheEntry)
        PopResult.Stable(outCacheEntry)
      } else {
        PopResult.Stable(StableMaker.empty)
      }
    }

    if (frameReads != null)
      outCache.get(stateFrame).foreach(e => e.reads = e.reads.merge(frameReads))
    if (recordReads) {
      val fi = frameInputs(newStackHeight)
      val entry = outCache.get(stateFrame).orNull
      if (entry != null)
        entry.inputs =
          if (fi.unknown) null
          else Inputs(fi.reads.iterator.map((id, v) => (id << 32) | (v.toLong & 0xffffffffL)).toArray,
            fi.values.keysIterator.map(_.toInt).toArray, fi.values.valuesIterator.toArray, fi.callees.toArray)
      // the caller receives the result of the computation if it is final (the frame is not iterated again): it is an
      // input of the caller if it is the result of the entry
      if (newStackHeight > 0 && !updatedResult.isInstanceOf[PopResult.Unstable]) {
        val parent = frameInputs(newStackHeight - 1)
        if (entry != null && (entry.result.eq(result) || entry.result == result) && (entry.out.asInstanceOf[AnyRef].eq(out.asInstanceOf[AnyRef]) || entry.out == out))
          parent.callees += Callee(stateFrame, entry, entry.version, entry.result, entry.out)
        else parent.unknown = true
      }
    }
    if (trackDeps) {
      val h = newStackHeight
      val grown = isCorecurrent && updatedResult.isInstanceOf[PopResult.Unstable]
      val looping = frameLooping(h) || grown
      resolveDependents(h, discharge = isCorecurrent && !looping, frameDeps)
      // the unstable entry of the frame depends on the dependencies of the frame. If something in the frame is
      // looping, its result is not final: the entry is read only within the current analysis of the frame below,
      // and outdated when that frame is popped while looping (the Lean model does not read such entries)
      outCache.get(stateFrame).foreach { e =>
        if (e.stability eq Stability.Unstable) {
          val ds = frameDeps.clone()
          if (looping && h > 0) ds += (h - 1)
          e.depSet = if (ds.isEmpty) null else ds
          ds.foreach(d => dependents(d) += e)
        }
      }
      if (h > 0) {
        frameDepSets(h - 1) |= frameDeps
        savedLooping(h) = frameLooping(h - 1)
        if (looping) frameLooping(h - 1) = true
      }
    }
    stackHeight = newStackHeight
    fire(FixpointControlEvent.EndFixpoint())
    updatedResult

  private def storeCorecurrentOutput(widen: Boolean, frame: (Dom, state.In), result: TrySturdy[Codom], out: state.Out, deps: Iterable[OutCacheEntry]): PopResult = outCache.get(frame) match
    case None =>
      val outCacheEntry = OutCacheEntry(frame._1, frame._2, result, out, Stability.Unstable, mutable.Set() ++ deps)
      outCache.put(frame, outCacheEntry)
      if (Fixpoint.DEBUG)
        println(s"${stackHeightMinusOneIndent}POP  $frame \n${stackHeightMinusOneIndent}  <- Initial($result):$out")
      addParentDependency(outCacheEntry)
      PopResult.Unstable(result, None)
    // A recurrent result is bottom (the computation has no result yet), and so is its output state, which is the
    // state in which the computation was cut off. Joining that state with the output of a completed computation
    // would mix unrelated states (e.g., operand stacks of different heights).
    case Some(outCacheEntry) if result.isRecurrent =>
      outCacheEntry.stability = Stability.Unstable
      if (storeIntermediateOutput) {
        outCacheEntry.dependencies ++= deps
        addParentDependency(outCacheEntry)
      }
      PopResult.Stable(outCacheEntry)
    case Some(outCacheEntry) if outCacheEntry.result.isRecurrent =>
      outCacheEntry.stability = Stability.Unstable
      outCacheEntry.result = result
      outCacheEntry.out = out
      outCacheEntry.version += 1
      if (storeIntermediateOutput) {
        outCacheEntry.dependencies ++= deps
        addParentDependency(outCacheEntry)
      }
      PopResult.Unstable(result, Some(out))
    case Some(outCacheEntry@OutCacheEntry(previousResult, previousOut)) =>
      LinearStateOperationCounter.wideningCounter += 1
      val joined = (if (widen) state.widenOut[TrySturdy[Codom]](frame._1) else state.joinOut[TrySturdy[Codom]](frame._1))((previousResult,previousOut), (result,out))
      val (newResult,newOut) = joined.get
      val changed = joined.hasChanged
      if (Fixpoint.DEBUG)
        println(s"${stackHeightMinusOneIndent}POP  $frame \n${stackHeightMinusOneIndent}  <- $newResult:$newOut (changed=$changed)")
      if (changed) {
        if (Fixpoint.DEBUG_INVARIANTS && outCacheEntry.isStable) {
          throw new IllegalStateException(s"Stable out cache entry may not be written again. $frame ($changed) <- $outCacheEntry")
        }
        outCacheEntry.stability = Stability.Unstable
        outCacheEntry.result = newResult
        outCacheEntry.out = newOut
        outCacheEntry.version += 1
        if (storeIntermediateOutput) {
          outCacheEntry.dependencies ++= deps
          addParentDependency(outCacheEntry)
        }
        PopResult.Unstable(newResult, Some(newOut))
      } else {
        outCacheEntry.stability = Stability.Unstable // in case it was invalid
        if (storeIntermediateOutput) {
          // store entry but also track its dependencies to invalidate it when needed
          outCacheEntry.dependencies ++= deps
          addParentDependency(outCacheEntry)
        }
        PopResult.Stable(outCacheEntry)
      }

object StackedStates:
  def apply[Dom, Codom](state: State)
                       (inStateWidening: InStateWidening[Dom, state.In], readPriorOutput: Boolean, storeNonrecursiveOutput: Boolean, storeIntermediateOutput: Boolean, observers: Iterable[Stack.FixEvent => Unit])
                       (using Finite[Dom], Join[Codom], Widen[Codom]): Stack[Dom, Codom, state.In, state.Out] =
    new StackedStates(state)(inStateWidening, readPriorOutput, storeNonrecursiveOutput, storeIntermediateOutput, observers)

trait InStateWidening[Dom, In]:
  def push(dom: Dom, in: In): MaybeChanged[In]
  def pop(dom: Dom, in: In): Unit

class FiniteInStateWidening[Dom, In](using Finite[In]) extends InStateWidening[Dom, In]:
  def push(dom: Dom, in: In): MaybeChanged[In] = MaybeChanged.Unchanged(in)
  def pop(dom: Dom, in: In): Unit = ()

class ContextualInStateWidening[Ctx, Dom, In, Codom](contextual: Contextual[Ctx, Dom, Codom])(using widenIn: Dom => StackWidening[In]) extends InStateWidening[Dom, In]:
  class ContextEntry(var in: List[In]):
    override def toString: String = in.toString()
  private var contexts: Map[(Dom, Ctx), ContextEntry] = Map()

  private val DEBUG = false

  private def height: Int = contexts.values.map(_.in.size).sum

  override def toString: String = s"ContextualInWidening($contexts)"

  def push(dom: Dom, in: In): MaybeChanged[In] =
    val ctx =  contextual.getCurrentContext
    contexts.get((dom, ctx)) match
      case None =>
        if (DEBUG) println(s"${"  " * height}SW push ($dom,$ctx) = ${MaybeChanged.Unchanged(in)}")
        contexts += ((dom, ctx) -> new ContextEntry(List(in)))
        MaybeChanged.Unchanged(in)
      case Some(ce: ContextEntry) =>
        val widenedIn = widenIn(dom)(ce.in, in)
        if (DEBUG) println(s"${"  " * height}SW push ($dom,$ctx) = $widenedIn")
        ce.in = widenedIn.get :: ce.in
        widenedIn

  def pop(dom: Dom, in: In): Unit =
    val ctx =  contextual.getCurrentContext
    if (DEBUG) println(s"${"  " * (height-1)}SW pop  ($dom,$ctx)")
    contexts.get((dom, ctx)) match
      case None => throw new IllegalStateException()
      case Some(ce: ContextEntry) =>
        ce.in match
          case Nil => throw new IllegalStateException()
          case _::Nil => contexts -= ((dom, ctx))
          case _ => ce.in = ce.in.tail