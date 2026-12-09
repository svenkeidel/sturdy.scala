package sturdy.util

// Switches for the performance changes of the fixpoint algorithm and the constant analysis of JVM bytecode (see
// sturdy-jvm-bytecode/REAL_PROGRAMS.md, "Running time with the global heap"). They are read once from the environment
// variable STURDY_OPTS (or the system property sturdy.opts): a comma-separated list of numbers and ranges, e.g.
// "4,5" or "4-5,7". Without the variable, the default changes 4, 5, 7, 8, 11 and 13 are enabled; an empty value
// (STURDY_OPTS=) disables all of them. Changes 4 and 5 are proven sound in sturdy-fixpoint-lean (Iteration.lean,
// Rounds.lean); change 7 is not covered by the proofs (see the README there), and change 6 is unsound.
// The former changes 1-3 are always enabled and no longer switches (numbers 1-3 are ignored): joins keep the
// identity of unchanged values, abstract objects and references cache their hash codes, and the joins of the pending
// exceptions of alternative computations take the other side if one side is unchanged. The former change 9 (restart
// the active frame of any loop head, also of an outer invocation of the method) is removed; it is replaced by 11
// (number 9 is ignored).
//   4  the stability of fixpoint results is decided per frame
//   5  the fixpoint cache is kept across the rounds of the analysis with a global heap
//   6  each fixpoint node is computed with one growing in-state
//   7  the class initialization state and the static field table are global, like the heap
//   8  a recursive call of a method whose in-state the active frame of the method does not cover restarts that frame
//      with the joined in-state instead of unfolding the recursion (proven sound in Iteration.lean, `Restart`)
//  10  a loop head reached with an in-state that its active frame does not cover is analyzed in a new frame with the
//      join of both in-states (stack widening, Iteration.lean, `StackWidening`); the frames above are kept. Only
//      without 11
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
//      same options 4, 5, 6, 8, 10 and 11; proven sound in Iteration.lean for every strategy)
//  15  the constant analysis of JVM bytecode uses the stack StackedFrames (StackConfig.StackedCfgNodes: one cache entry
//      per node, shared by its calls with different in-states) instead of StackedStates, with innermost or (with 14)
//      topmost (proven sound in StackedFrames.lean, `Frames.innermost_sound`, `Frames.topmost_sound`). The options 5, 8
//      and 10 need StackedStates and are refused; 4, 6 and 11 have no effect on StackedFrames
object Opts:
  val default: Set[Int] = Set(4, 5, 7, 8, 11, 13)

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
  final val joinLoops: Boolean = enabled(10)
  final val restartLoopsInInvocation: Boolean = enabled(11)
  final val trimLibraryFields: Boolean = enabled(12)
  final val endWithoutConfirmingRound: Boolean = enabled(13)
  final val topmost: Boolean = enabled(14)
  final val stackedFrames: Boolean = enabled(15)

  override def toString: String = enabled.toSeq.sorted.mkString(",")
