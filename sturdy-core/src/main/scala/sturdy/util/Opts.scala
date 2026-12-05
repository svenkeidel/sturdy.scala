package sturdy.util

// Switches for the performance changes of the fixpoint algorithm and the constant analysis of JVM bytecode (see
// sturdy-jvm-bytecode/REAL_PROGRAMS.md, "Running time with the global heap"). They are read once from the environment
// variable STURDY_OPTS (or the system property sturdy.opts): a comma-separated list of numbers and ranges, e.g.
// "1,2,3" or "1-5,7". Without the variable, the default changes 1-5, 7 and 8 are enabled; an empty value
// (STURDY_OPTS=) disables all of them. Changes 4 and 5 are proven sound in sturdy-fixpoint-lean (Iteration.lean,
// Rounds.lean); change 7 is not covered by the proofs (see the README there), and change 6 is unsound.
//   1  joins keep the identity of unchanged values
//   2  abstract objects and references cache their hash codes
//   3  the joins of the pending exceptions of alternative computations take the other side if one side is unchanged
//   4  the stability of fixpoint results is decided per frame
//   5  the fixpoint cache is kept across the rounds of the analysis with a global heap
//   6  each fixpoint node is computed with one growing in-state
//   7  the class initialization state and the static field table are global, like the heap
//   8  a recursive call of a method whose in-state the active frame of the method does not cover restarts that frame
//      with the joined in-state instead of unfolding the recursion (proven sound in Iteration.lean, `Restart`)
//   9  with 8, also a loop head reached with an in-state that its active frame does not cover restarts that frame
//      (the same rule, `Restart` chooses any frame on the stack)
//  10  a loop head reached with an in-state that its active frame does not cover is analyzed in a new frame with the
//      join of both in-states (stack widening, Iteration.lean, `StackWidening`); the frames above are kept
object Opts:
  val default: Set[Int] = Set(1, 2, 3, 4, 5, 7, 8)

  val enabled: Set[Int] =
    sys.env.get("STURDY_OPTS").orElse(sys.props.get("sturdy.opts")).map(parse).getOrElse(default)

  def parse(s: String): Set[Int] =
    s.split(",").map(_.trim).filter(_.nonEmpty).flatMap { part =>
      part.split("-") match
        case Array(from, to) => from.toInt to to.toInt
        case Array(n) => Seq(n.toInt)
        case _ => throw IllegalArgumentException(s"invalid STURDY_OPTS: $s")
    }.toSet

  final val keepIdentity: Boolean = enabled(1)
  final val cachedHashes: Boolean = enabled(2)
  final val exceptJoinShortcut: Boolean = enabled(3)
  final val perFrameStability: Boolean = enabled(4)
  final val cacheAcrossRounds: Boolean = enabled(5)
  final val joinedInStates: Boolean = enabled(6)
  final val globalClassState: Boolean = enabled(7)
  final val restartFrames: Boolean = enabled(8)
  final val restartLoops: Boolean = enabled(9)
  final val joinLoops: Boolean = enabled(10)

  override def toString: String = enabled.toSeq.sorted.mkString(",")
