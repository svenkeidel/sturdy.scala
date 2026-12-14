package sturdy.util

// Switches for the performance changes of the fixpoint algorithm and the constant analysis of JVM bytecode (see
// sturdy-jvm-bytecode/JAVA_ANALYSIS.md, "Switches"). They are read once from the environment
// variable STURDY_OPTS (or the system property sturdy.opts): a comma-separated list of numbers and ranges, e.g.
// "4,5" or "4-5,7". Without the variable, the default changes 4, 5, 6, 7, 8, 11 and 13 are enabled; an empty value
// (STURDY_OPTS=) disables all of them. Changes 4 and 5 are proven sound in sturdy-fixpoint-lean (Iteration.lean,
// Rounds.lean); changes 6 and 7 are not covered by the proofs (see the README there). Change 6 was unsound until the
// join of the class initialization state was fixed (see the NJR-1 results of 2026-12-10 in
// sturdy-jvm-bytecode/src/test/scala/sturdy/language/bytecode/NjrSoundnessTest.md).
// The former changes 1-3 are always enabled and no longer switches (numbers 1-3 are ignored): joins keep the
// identity of unchanged values, abstract objects and references cache their hash codes, and the joins of the pending
// exceptions of alternative computations take the other side if one side is unchanged. The former change 9 (restart
// the active frame of any loop head, also of an outer invocation of the method) is removed; it is replaced by 11
// (number 9 is ignored). The former switch 15 (the stack StackedFrames instead of StackedStates) is removed (number
// 15 is ignored), and so is the former switch 10 (a loop head reached with an in-state that its active frame does not
// cover is analyzed in a new frame with the join of both in-states, stack widening); it is superseded by 11 (number 10
// is ignored).
//   4  the stability of fixpoint results is decided per frame
//   5  the fixpoint cache is kept across the rounds of the analysis with a global heap
//   6  each fixpoint node is computed with one growing in-state
//   7  the class initialization state and the static field table are global, like the heap
//   8  a recursive call of a method whose in-state the active frame of the method does not cover restarts that frame
//      with the joined in-state instead of unfolding the recursion (proven sound in Iteration.lean, `Restart`)
//  11  with 8, also a loop head reached with an in-state that its active frame does not cover restarts that frame,
//      if the frame belongs to the same invocation of the method (it lies above the innermost active frame of the
//      method's entry; the same rule, `Restart` chooses any frame on the stack); a frame of an outer invocation is
//      kept and a new frame is pushed
//  12  the constant analysis of JVM bytecode keeps no heap cells for the fields of library classes that the analyzed
//      code cannot access and that no model of a library method uses (AbstractInterpreter.Instance.keepsField)
//  13  the rounds of the analysis with a global heap end without a confirming round when no computation of the round
//      read a value of the global state that a later write of the round grew (ReadTracker.dirty; proven sound in
//      Rounds.lean, `roundsEarly`)
//  14  the constant analysis of JVM bytecode iterates with `topmost` instead of `innermost` (fix.iter.Topmost, with the
//      same options 4, 5, 6, 8 and 11; proven sound in Iteration.lean for every strategy)
//  16  with 5 (a ReadTracker), an outdated cache entry is used again instead of being recomputed if its computation
//      would observe the same inputs: the cells of the global state it read have the same versions, and the nodes it
//      called have the same answers (StackedStates.revive)
//  17  with 5, the entries that a round would remove are kept as outdated entries and revived in a later round if
//      their computation would observe the same inputs (as with 16; StackedStates.invalidateReads)
//  18  with 5, a stable entry whose latest computation read every cell of the global state at its version at the end
//      of the round, and whose callees still have the same results, is kept even if a cell it read changed in the round
object Opts:
  val default: Set[Int] = Set(4, 5, 6, 7, 8, 11, 13)

  val enabled: Set[Int] =
    sys.env.get("STURDY_OPTS").orElse(sys.props.get("sturdy.opts")).map(parse).getOrElse(default)

  def parse(s: String): Set[Int] =
    s.split(",").map(_.trim).filter(_.nonEmpty).flatMap { part =>
      part.split("-") match
        case Array(from, to) => from.toInt to to.toInt
        case Array(n) => Seq(n.toInt)
        case _ => throw IllegalArgumentException(s"invalid STURDY_OPTS: $s")
    }.toSet

  final val perFrameStability: Boolean = enabled(4)
  final val cacheAcrossRounds: Boolean = enabled(5)
  final val joinedInStates: Boolean = enabled(6)
  final val globalClassState: Boolean = enabled(7)
  final val restartFrames: Boolean = enabled(8)
  final val restartLoopsInInvocation: Boolean = enabled(11)
  final val trimLibraryFields: Boolean = enabled(12)
  final val endWithoutConfirmingRound: Boolean = enabled(13)
  final val topmost: Boolean = enabled(14)
  final val reviveOutdated: Boolean = enabled(16)
  final val reviveAcrossRounds: Boolean = enabled(17)
  final val keepCurrentEntries: Boolean = enabled(18)

  override def toString: String = enabled.toSeq.sorted.mkString(",")
