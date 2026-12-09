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

  override def getCache: Map[Dom, TrySturdy[Codom]] = outCache.groupBy(_._1._1).view.mapValues { m =>
    m.values.map(_.result).reduce((r1,r2) => Join(r1,r2).get)
  }.toMap

  class OutCacheEntry(dom: Dom, in: state.In, var result: TrySturdy[Codom], var out: state.Out, var stability: Stability, val dependencies: mutable.Set[OutCacheEntry]) extends StableMaker:
    // with Opts.perFrameStability: the lowest active frame (stack height and serial number) on which the computations
    // of this entry depended (Int.MaxValue: none below the frame of the entry)
    var dep: Int = Int.MaxValue
    var depSerial: Long = 0
    // with a ReadTracker: the parts of the global state that the computations of this entry read, and their writes
    var reads: ReadTracker.Collected = ReadTracker.empty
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
  // is pushed. The owner must be tracked (restartable or joinedPush). Null: every active frame is restarted.
  var restartOwner: Dom => Option[Dom] = null
  private def restartsActiveFrame(dom: Dom, activeHeight: Int): Boolean =
    restartOwner == null || (restartOwner(dom) match
      case Some(owner) => activeByNode.get(owner) match
        case Some((_, ownerHeight) :: _) => ownerHeight < activeHeight
        case _ => true
      case None => true)
  // With Opts.joinLoops (sturdy-fixpoint-lean, Iteration.lean, `StackWidening`): the nodes (e.g., loop heads) whose
  // requests are widened with the in-state of their active frame, or null. A request that the active frame covers is
  // a recurrent call of that frame; otherwise a new frame is pushed with the joined in-state. Unlike a restart, the
  // frames above the active frame are kept; the in-states of the frames of a node grow along the stack, so their
  // number is bounded by the height of the lattice.
  var joinedPush: Dom => Boolean = null
  private def tracked(dom: Dom): Boolean =
    (restartable != null && restartable(dom)) || (joinedPush != null && joinedPush(dom))
  // per restartable node, its active frames (in-state and stack height), the most recent first
  private val activeByNode: mutable.HashMap[Dom, List[(state.In, Int)]] = mutable.HashMap()
  // the pending restart: the height of the frame to restart and its new in-state (restartHeight < 0: none)
  private var restartHeight: Int = -1
  private var restartIn: state.In = null.asInstanceOf[state.In]
  private val unitJoin: Join[Unit] = (_: Unit, _: Unit) => MaybeChanged.Unchanged(())

  override def invalidateReads(changed: scala.collection.immutable.BitSet, onRemove: (Dom, state.In) => Unit): Int =
    val removed = outCache.iterator.filter((_, e) => !e.isStable || (e.reads.reads & changed).nonEmpty).map(_._1).toList
    removed.foreach { k =>
      outCache.remove(k)
      onRemove(k._1, k._2)
    }
    removed.size

  // with Opts.perFrameStability: for every active frame (by stack height), the lowest frame on which its computation
  // depended so far: frames that it reached in recurrent calls, and the dependencies of unstable cache entries that it
  // read (-1 if they are not known)
  private var frameDeps: Array[Int] = new Array[Int](64)
  // the serial numbers of the active frames, and, for the last popped frame of each height that depended on a frame
  // below it, its serial number and that dependency (height and serial number)
  private var frameSerials: Array[Long] = new Array[Long](64)
  private var poppedSerials: Array[Long] = new Array[Long](64)
  private var poppedDeps: Array[Int] = new Array[Int](64)
  private var poppedDepSerials: Array[Long] = new Array[Long](64)
  private var serialCounter: Long = 0
  private var lastPopIndep: Boolean = true
  // the dependencies of the frames on the frames below them are tracked for the stability per frame
  // (Opts.perFrameStability) and for the restarts of frames (Opts.restartFrames, see invalidateRestarted)
  private val trackDeps: Boolean = sturdy.util.Opts.perFrameStability || sturdy.util.Opts.restartFrames
  // the dependency of an unstable entry that is read: its frame if it is still active, the dependency of its frame
  // if that frame has popped (one level), otherwise unknown (-1)
  private def resolveDep(e: OutCacheEntry): Int =
    val d = e.dep
    if (d == Int.MaxValue || d < 0) -1
    else if (d < stackHeight && frameSerials(d) == e.depSerial) d
    else if (d < poppedSerials.length && poppedSerials(d) == e.depSerial) {
      val d2 = poppedDeps(d)
      if (d2 >= 0 && d2 < stackHeight && frameSerials(d2) == poppedDepSerials(d)) d2 else -1
    } else -1
  override def lastPopIndependent: Boolean = lastPopIndep
  private inline def dependOn(d: Int): Unit =
    if (trackDeps && stackHeight > 0 && d < frameDeps(stackHeight - 1))
      frameDeps(stackHeight - 1) = d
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

    val widenedIn0 = inStateWidening.push(dom, in).get
    // with Opts.joinedInStates, every node is computed in the widening of all in-states it was requested with
    val widenedIn1 = if (sturdy.util.Opts.joinedInStates) summarizeIn(dom, widenedIn0) else widenedIn0
    val widenedIn =
      if (joinedPush != null && joinedPush(dom)) activeByNode.get(dom) match
        case Some((activeIn, _) :: _) => state.joinIn[Unit](using unitJoin)(dom)(((), activeIn), ((), widenedIn1)).get._2
        case _ => widenedIn1
      else widenedIn1
    val stateFrame = (dom, widenedIn)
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
            if (trackDeps && !entry.isStable) dependOn(resolveDep(entry))
            if (readTracker != null) readTracker.reuse(entry.reads)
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
                return PushResult.Skip(TrySturdy(throw RecurrentCall(stateFrame)), None)
          case _ => ()

        // push call to stack
        Profiler.addData("fix_push", 1)(_ + 1)
        if (readTracker != null) readTracker.begin()
        val info = new FrameInstanceInfo(stackHeight)
        stack.put(stateFrame, info)
        if (trackDeps) {
          if (stackHeight >= frameDeps.length) {
            val n = frameDeps.length * 2
            frameDeps = java.util.Arrays.copyOf(frameDeps, n)
            frameSerials = java.util.Arrays.copyOf(frameSerials, n)
            poppedSerials = java.util.Arrays.copyOf(poppedSerials, n)
            poppedDeps = java.util.Arrays.copyOf(poppedDeps, n)
            poppedDepSerials = java.util.Arrays.copyOf(poppedDepSerials, n)
          }
          frameDeps(stackHeight) = Int.MaxValue
          serialCounter += 1
          frameSerials(stackHeight) = serialCounter
        }
        pushDependencyStack()
        if (Fixpoint.DEBUG)
          println(s"${stackHeightIndent}PUSH $stateFrame:$currentOut")
        if (tracked(dom))
          activeByNode(dom) = (widenedIn, stackHeight) :: activeByNode.getOrElse(dom, Nil)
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
            PushResult.Skip(TrySturdy(throw RecurrentCall(stateFrame)), None)
          case Some(out@OutCacheEntry(res, previousOut)) =>
            if (readTracker != null) readTracker.reuse(out.reads)
            if (Fixpoint.DEBUG)
              println(s"${stackHeightIndent}POP RECURRENT  $stateFrame <- $res:$previousOut")
            fire(FixpointControlEvent.Recurrent(stateFrame))
            PushResult.Skip(res, Some(previousOut))

  // A restart abandons the analysis of the restarted frame (at `height`) and of the frames above it. The unstable
  // entries that their computations stored and whose lowest dependency (dep) is the restarted frame or a frame above
  // it (e.g., a recurrent call of the restarted frame, answered without its final result) are outdated, and so are the
  // unstable entries that contain an outdated entry (their dependency can be lower when they also read entries whose
  // dependency is unknown, the dependency is the lowest of all their computations): otherwise the
  // analysis of the restarted frame reads them instead of computing them again. Pushing the restarted frame again
  // does not find them if the frame already has an entry (iterate only invalidates that entry). The entries that
  // depended on no frame below their own, or on a frame below the restarted one, are kept (the latter are invalidated
  // when that frame is iterated), and so are the stable entries and the entries below them.
  private def invalidateRestarted(deps: List[OutCacheEntry], height: Int): Unit =
    // whether an entry is outdated: its own dependency is the restarted frame or above, or it contains an outdated
    // entry (its result was computed from that entry's result)
    val memo = mutable.HashMap[OutCacheEntry, Boolean]()
    def outdated(e: OutCacheEntry): Boolean =
      if (!(e.stability eq Stability.Unstable)) false
      else memo.get(e) match
        case Some(b) => b
        case None =>
          memo(e) = false
          var b = e.dep != Int.MaxValue && e.dep >= height
          for (d <- e.dependencies) if (outdated(d)) b = true
          if (b) {
            Profiler.addData("fix_restart_invalidate", 1)(_ + 1)
            memo(e) = true
          }
          b
    deps.foreach(outdated)
    for ((e, true) <- memo) e.stability = Stability.Outdated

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
        val frameDep = frameDeps(newStackHeight)
        if (newStackHeight > 0 && frameDep < frameDeps(newStackHeight - 1))
          frameDeps(newStackHeight - 1) = frameDep
      }
      stackHeight = newStackHeight
      fire(FixpointControlEvent.EndFixpoint())
      if (restartHeight == newStackHeight) {
        invalidateRestarted(deps, newStackHeight)
        restartHeight = -1
        val joined = restartIn
        restartIn = null.asInstanceOf[state.In]
        return PopResult.Restart(joined)
      }
      return PopResult.Stable(StableMaker.empty)
    }
    val isCorecurrent = corecurrentCalls.remove(newStackHeight)
    val frameDep = if (trackDeps) frameDeps(newStackHeight) else Int.MaxValue
    if (trackDeps) {
      lastPopIndep = frameDep >= newStackHeight
      if (!lastPopIndep) {
        poppedSerials(newStackHeight) = frameSerials(newStackHeight)
        poppedDeps(newStackHeight) = frameDep
        poppedDepSerials(newStackHeight) = if (frameDep >= 0) frameSerials(frameDep) else -1
        if (newStackHeight > 0 && frameDep < frameDeps(newStackHeight - 1))
          frameDeps(newStackHeight - 1) = frameDep
      }
    }
    val updatedResult = if (isCorecurrent) {
      storeCorecurrentOutput(widen = true, stateFrame, result, out, deps)
    } else if (storeNonrecursiveOutput) {
      storeCorecurrentOutput(widen = false, stateFrame, result, out, deps) match {
        case s@PopResult.Stable(_) => s
        // with Opts.perFrameStability, the new entry can be marked as stable
        case PopResult.Unstable(_, _) =>
          PopResult.Stable(if (sturdy.util.Opts.perFrameStability) outCache.get(stateFrame).getOrElse(StableMaker.empty) else StableMaker.empty)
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
    // the entry depends on the lowest frame of all its computations (frames below the current one are still active)
    if (trackDeps && frameDep < newStackHeight)
      outCache.get(stateFrame).foreach { e =>
        if (frameDep < e.dep || e.dep == Int.MaxValue) {
          e.dep = frameDep
          e.depSerial = if (frameDep >= 0) frameSerials(frameDep) else -1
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