package sturdy.fix.iter

import sturdy.fix.{Stack, StackedStates}

/**
 * The options of [[StackedStates]] that the iteration strategies [[Innermost]] and [[Topmost]] support (the switches of
 * `sturdy.util.Opts`): restarts of frames (`Opts.restartFrames`, `Opts.restartLoopsInInvocation`), requests widened
 * with the in-state of the active frame (`Opts.joinLoops`), and keeping the cache across rounds
 * (`Opts.cacheAcrossRounds`, `invalidateReads`).
 */
trait StackOptions[Dom]:
  protected def optionStack: Stack[Dom, ?, ?, ?]

  private def stackedStates(what: String): StackedStates[Dom, ?, ?, ?] = optionStack match
    case s: StackedStates[Dom, ?, ?, ?] @unchecked => s
    case _ => throw IllegalStateException(s"$what needs StackedStates")

  /** For diagnostics: the active frames (node and in-state), from the bottom of the stack to the top. */
  def activeFrames: Seq[(Dom, Any)] = optionStack match
    case s: StackedStates[Dom, ?, ?, ?] @unchecked => s.activeFrames
    case _ => Seq()

  /** See Stack.invalidateReads. */
  def invalidateReads(changed: scala.collection.immutable.BitSet, onRemove: (Dom, Any) => Unit): Int =
    optionStack.invalidateReads(changed, onRemove)

  /** With `Opts.restartFrames`: the nodes whose frames are restarted with a joined in-state instead of unfolding
   * (see `StackedStates.restartable`). */
  def setRestartable(p: Dom => Boolean): Unit = stackedStates("restarts of frames").restartable = p

  /** With `Opts.restartLoopsInInvocation`: the owner of the frames of a restartable node (see
   * `StackedStates.restartOwner`). */
  def setRestartOwner(p: Dom => Option[Dom]): Unit = stackedStates("restarts of frames").restartOwner = p

  /** With `Opts.joinLoops`: the nodes whose requests are widened with the in-state of their active frame (see
   * `StackedStates.joinedPush`). */
  def setJoinedPush(p: Dom => Boolean): Unit = stackedStates("joined pushes").joinedPush = p
