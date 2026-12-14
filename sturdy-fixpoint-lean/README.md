# Fixpoint combinators of `sturdy.fix` in Lean

This Lean 4 project formalizes the fixpoint combinators of `sturdy.fix` (`sturdy-core/src/main/scala/sturdy/fix`) and
a fixpoint algorithm with a monotone global heap, and proves them sound with the theory of

> Sven Keidel, Sebastian Erdweg, Tobias Hombücher. *Combinator-Based Fixpoint Algorithms for Big-Step Abstract
> Interpreters*. ICFP 2023. https://doi.org/10.1145/3607863

Build and check all proofs with `lake build` (Lean 4.19.0, no dependencies). There is no `sorry`; the theorems use at
most the axioms `propext` and `Quot.sound` (checked with `#print axioms` in `Example.lean`, `Library.lean`,
`IterationExample.lean`, `Rounds.lean` and `StackedFramesExample.lean`).

| file | content |
|---|---|
| `Order.lean` | partial orders, lattices, complete lattices, pointwise orders, Knaster-Tarski (`lfp_fixpoint`) |
| `Soundness.lean` | Proposition 5.1 (`postfixpoint_sound`) |
| `Combinators.lean` | sound combinators, Theorems 5.2, 5.3, 5.5, Corollary 5.6 for `φ_alternative` and `φ_filter` |
| `Library.lean` | the non-iterating combinators of `sturdy.fix` and Section 4, soundness is inflationarity |
| `Justified.lean` | soundness per call: justified sets of results (`justified_sound`) |
| `WideningOrder.lean` | soundness up to widening of the call (`⊑↑`), for which `φ_stackWiden` is sound |
| `Iteration.lean` | the iteration strategies `innermost`, `outermost`, `topmost` with stack widening, restarts of frames, per-frame stability and reads of a global state (`Iter.solve_sound`, `Iter.run_sound`) |
| `IterationExample.lean` | runs of the three strategies, with and without stack widening, with and without restarts |
| `StackedFrames.lean` | the stack `StackedFrames` (`StackConfig.StackedCfgNodes`) with the three iteration strategies: cache entries per frame, shared by instances with different in-states (`Frames.run_sound`, `Frames.innermost_sound`, `Frames.topmost_sound`) |
| `StackedFramesExample.lean` | runs of `StackedFrames` with the three strategies |
| `Rounds.lean` | rounds with a global state that keep the stable cache entries whose reads did not change (`Rounds.rounds_sound`); rounds that end without a confirming round (`Rounds.roundsEarly_sound`) |
| `MonotoneState.lean`, `Algorithm.lean`, `Example.lean` | a fixpoint algorithm with a monotone global heap (below) |

## The fixpoint combinators of `sturdy.fix`

### Soundness is inflationarity (`Library.lean`)

The paper calls an atomic combinator sound if `∀ monotone f̂, x̂. φ(f̂(x̂)) ⊑ x̂ ⟹ f̂(x̂) ⊑ x̂`. Instantiating `f̂` with
a constant function shows that this is equivalent to `∀ y. y ⊑ φ(y)` (**`sound_iff_inflationary`**), and hence to
extensivity (`extensive_iff_sound`, the converse of Theorem 5.3). Two consequences: sound combinators compose without
the monotonicity assumption that `sound_comp` needs (`sound_comp'`), and a combinator is sound if, at every call, its
result is above the result of some sound combinator (**`pointwise_sound`**), which may be chosen depending on the call,
on state, or on the abstract interpreter itself.

| Scala (`sturdy.fix`) / paper | Lean (`MF.Fix`) | theorem |
|---|---|---|
| `identity` | `identity` | `identity_sound` |
| `const` | `const` | `const_sound_iff`: sound iff it answers every call with `⊤`, i.e., not sound in general |
| `filter` (predicate on the call) | `filter` | `filter_sound` |
| `conditional` | `conditional` | `conditional_sound` |
| `dispatch` | `dispatch` | `dispatch_sound` |
| `unwind` (stateful step counter) | `unwind` | `unwind_sound` |
| `φ_alternative` (effectful predicate) | `select` | `select_sound` |
| `φ_unroll`, `φ_unfold` | `unroll`, `unfold` | `unroll_sound`, `unfold_sound` |
| `log`, `ControlLogger`, `φ_CFG`, `φ_debug` | `trace` (extensive post-processing) | `trace_sound` |
| `contextSensitive`, `checkThreadInterrupted` | `wrap` (result-preserving) | `wrap_sound` |
| `φ_stackWiden`, `φ_callsiteSensitive` | `stackWiden`, `callsiteSensitive` | `stackWiden_soundUp`, `callsiteSensitive_soundUp` (for `⊑↑`); `stackWiden_not_sound` (for `⊑`) |
| `iter.innermost`, `iter.outermost`, `iter.topmost`, `StackedStates`, `ContextualInStateWidening`, `Opts.restartFrames` | `Iter.fixCall`, `Iter.solve`, `Iter.Restart` | `Iter.solve_sound`, `Iter.solve_isSome` |
| `iter.innermost`, `iter.outermost`, `iter.topmost` with `StackedFrames` (`StackConfig.StackedCfgNodes`) | `Frames.fixCall`, `Frames.run` | `Frames.run_sound`, `Frames.innermost_sound`, `Frames.topmost_sound` |

Stateful combinators (`Unwind`, `Log`, `ContextSensitive`, the predecessor of the control-flow graph) are modelled
as in the paper, which threads such state through the arrow computation: the state is information available at the
call, and the theorems hold for every behavior of the state.

**Stack widening.** Corollary 5.4 argues that `φ_stackWiden` is extensive "by monotonicity of `f̂`". This needs the
*results* `f̂(x̂)` to be monotone in the call, which the definition does not provide, and in fact `φ_stackWiden` is
not sound in the sense of the paper (`stackWiden_not_sound`, a two-element counterexample). It is sound for results
that are monotone in the call (`stackWiden_soundFor`), but the fixpoint `p = φ(eval(p))` of an algorithm with stack
widening is in general not monotone in the call, so Theorem 5.2 does not apply.

### Soundness up to widening (`WideningOrder.lean`)

The fix is to compare analysis results up to an upper bound of the call:

`q ⊑↑ p  :⟺  ∀ a. ∃ a' ⊒ a. q(a') ⊑ p(a)`

`⊑↑` is a preorder that contains `⊑` (and coincides with it for `q` monotone in the call, `le_of_leUp`).

* With `⊑↑` in place of `⊑`, soundness of combinators (`SoundUp`) is again inflationarity
  (`soundUp_iff_inflationaryUp`); every sound combinator stays sound (`soundUp_of_sound`), and sound combinators
  compose (`soundUp_comp`).
* **`φ_stackWiden` and `φ_callsiteSensitive` are sound** for every function, without monotonicity assumptions
  (`stackWiden_soundUp`, `callsiteSensitive_soundUp`): take `a' := ∇ a`.
* Theorem 5.2 holds for `⊑↑` (`fix_postfixpointUp`, and `fixUp_postfixpoint` without monotonicity of `eval̂`).
* **Proposition 5.1 holds for `⊑↑`** (`postfixpointUp_sound`): if `eval̂(p) ⊑↑ p`, then `lfp(eval) ⊑ γ ∘ p`. This needs
  a pointwise concretization and a collecting semantics that is monotone in the call (`Semantics` of `Justified.lean`):
  answering a call with the result of an upper bound is only sound if the larger call means more. The proof is an
  instance of `justified_sound`.
* Together: `fix_φ` with a combinator that is sound up to widening, e.g., `φ_stackWiden ∇ ∘ φ` for a sound `φ`, yields a
  sound result (`fixUp_sound`, `stackWiden_comp_sound`).

The stateful iteration strategies are not functions `(A → B) → (A → B)`; they are proven sound with stack widening in
`Iteration.lean`, whose `Covered` is `⊑↑` at the level of single results.

### Soundness per call (`Justified.lean`)

The iteration strategies are stateful: during the iteration, the same call is answered with different results
(results of different iterations, of different stack contexts, or of cache entries that grew in between), and their
results do not form one function `p̂` with `eval(p̂) ⊑ p̂`. Proposition 5.1 is therefore refined to single calls:

* the abstract interpreter is a program per call that requests recursive calls (`Comp`, a free monad), and the
  collecting semantics `eval : (A → C) → (A → C)` is over a complete lattice `C`;
* the abstract interpreter is sound per request (`Semantics.sound`): if every request is answered with a result that
  over-approximates the meaning of the requested call, the result over-approximates the meaning of the call;
* a *justified set* `J` of calls and results is one in which the program of every `(a, b) ∈ J` yields `b` when every
  request is answered by a result covered by `J` (above a result in `J` for an upper bound of the call). Justified sets
  may be cyclic, like the fixpoint iteration.

**`justified_sound`**: every result covered by a justified set over-approximates the collecting semantics (by
Knaster-Tarski, with the post-fixpoint `X(a) = ⨅ {γ(b) | (a', b) ∈ J, a ⊑ a'}`; stack widening needs the collecting
semantics to be monotone in the call, `Semantics.callMono`). Post-fixpoints are a special case
(`postfixpoint_justified`).

### The iteration strategies (`Iteration.lean`)

`Iter.fixCall` models `Innermost`, `Outermost` and `Topmost` with the stack and cache of `StackedStates` as one
algorithm: requests are widened by a stack widening operator (`StackWidening`, e.g., `ContextualInStateWidening`);
recurrent calls (calls on the stack) are added to the SCG (`corecurrentCalls`) and answered with their cache entry
(`⊥` if none); calls with a stable cache entry are answered with it; all other calls are analyzed in a new frame. When a
frame is popped and the call recurred, the result is widened into its cache entry, which is marked stable if the
stability rule (`Stability`) allows it and nothing grew; a frame whose call did not recur stores its result as a stable
entry (`storeNonrecursiveOutput`). The stability rule `Stability.global` requires that nothing else on the stack
recurred; `Stability.perFrame` (`Opts.perFrameStability`) only requires that the frame does not depend on a recurrent
call below it (`deps`: the recurrent calls that the frame and the frames it contains were answered with from the
cache). The computations read a global state (`RComp.read`); every frame records the parts that it and the frames and
cache entries it uses read (`reads`, `ReadTracker`), and stores them with its cache entry. A run may start with a cache
of stable entries (`Iter.run`). An iteration strategy (`Strategy`) decides whether to analyze the call
again: `innermost` if its cache entry grew, `outermost` if something grew and no recurrent call is left on the stack,
`topmost` if something grew and the stack is empty.

**Restarts** (`Restart`, `Opts.restartFrames`). With stack widening alone, a recursive method whose in-state grows with
every recursive call unfolds once per element of the ascending chain of in-states: in the constant analysis, the
receiver of `BaseTree.toStringTree` in antlr grows by one class per level (calls are dispatched per receiver class),
which put 68 nested frames of the method on the stack, each iterating the frames above it. A restart rule chooses, for
a request of a call `a` that is not on the stack and has no stable cache entry, a frame `t` on the stack (the frame of
the same method, whose in-state does not cover the one of `a`). The request is not analyzed: the algorithm abandons
the frames above `t` (requests are answered with `⊥` and nothing becomes stable: `looping` is set, so their results
carry no certificate) and, when `t` is popped, analyzes the call `join t a` instead (`t ≤ join t a`). The result
answers the request of `t`, by monotonicity of the collecting semantics in the call (as for stack widening). A method
then has at most one frame on the stack, whose in-state grows like the in-state of a loop head in a worklist
algorithm, and the number of restarts is bounded by the height of the in-states. `Iter.solve_sound` holds for every
restart rule, and `Iter.solve_isSome` still holds since restarts only target frames on the stack (`grow_live`).

**Loop heads** (`Opts.restartLoopsInInvocation`; the former `Opts` 10, removed). Loop heads are fixpoint nodes keyed by their
in-state too, so a loop whose in-state changes in an iteration unfolds as well. The restart rule may choose the active
frame of the same loop head if it belongs to the current invocation of the method (`Opts.restartLoopsInInvocation`:
the `Restart` rule chooses any frame on the stack, or none). Alternatively, the stack
widening `StackWidening.joinActive` (the former `Opts` 10, superseded by 11) widens a request of a loop head with the in-state of the active
frame of that loop head (`a ≤ join t a`): a covered request is a recurrent call of that frame, otherwise a new frame
with the joined in-state is pushed, keeping the frames above the active one. Both are instances of the rules above,
so `Iter.solve_sound` covers them.

**Unstable entries** (`Config.readUnstable`, `storeIntermediateOutput`). A request without a stable entry may be
answered with an unstable entry of an earlier frame (`ucache`); the dependencies and reads of the entry become
dependencies and reads of the current frame. A popped frame stores its result as an unstable entry, with the
dependencies of the frame, if nothing grew in it without being iterated on (`popUnstable`). Such an entry is justified
relative to the hypotheses that its dependencies are answered by their current cache entries (`UnstableOK`, part of
the invariant). When the frame of a dependency `a` is popped, the entries that depend on `a` either have the
hypothesis about `a` discharged (if `a`'s result is below its cache entry and justified), and then depend on the
dependencies of `a`'s frame and read its reads, or are removed (if `a`'s entry grew, or its frame was abandoned or
restarted) (`popUnstable_ok`). So a restart removes the unstable entries computed from a recurrent call of the
restarted frame. `IterationExample.lean` (`pprog`) has the pattern of `TemplateBuilder.process` in javacc. If the
variant of `popUnstable` keeps these entries (`StackedStates`, whose dependency tracking loses them), the result for
all three strategies is `n 1`, below the least fixpoint `n 3`.

* **`Iter.solve_sound`**, **`Iter.run_sound`**: for *every* iteration strategy, stack widening operator, restart
  rule, widening operator for the cache, choice of reading unstable entries and stability rule that only marks frames stable that do not depend on recurrent calls
  below them (`Stability.ok`), if the algorithm returns a result, it over-approximates the collecting semantics of the initial call. The proof
  follows the argument of Theorems 5.7 and 5.8: every result carries a justified set relative to the hypotheses that
  the recurrent calls on the stack are answered correctly by their cache entries; a hypothesis is discharged when the
  call is popped with a result below its cache entry, and none remain when the stack is empty. Moreover, every stable
  cache entry carries a justified set whose computations only read the parts of the global state recorded with the
  entry (`StableOK`, `Iter.run_ok`), and the result carries a justified set that only reads the reads of the run,
  which is what `Rounds.lean` needs.
* **`Iter.run_congr`**: a run depends only on what it read. If the algorithm returns a result in the global state
  `g`, it returns the same result and final state in every global state that agrees with `g` on the reads of the run
  (proven by induction on the fuel, mirroring `fixCall`, `frame` and `runBody`: every read is recorded in the reads of
  the state, reads only grow, and nothing else of a run depends on the global state).
* **`Iter.solve_isSome`**: for `innermost`, `outermost` and `topmost`, the algorithm never returns a result that grew
  without being iterated on, so `solve` returns a result whenever the algorithm terminates within its fuel.

Differences to the Scala implementation: unstable entries record the set of calls on which they depend, while
`StackedStates` only records the lowest stack height (`OutCacheEntry.dep`, resolved for one level of popped frames,
unknown otherwise) and invalidates along `dependencies` when a frame iterates. After a restart, this keeps entries
readable that the model removes, which is unsound (the false negatives of `topmost` with restarts in javacc). The model
does not store results that grew without being iterated on as unstable entries; `StackedStates` does, and reads them
only in iterations whose results are not used (argued informally); the
`looping` flag is saved and restored per frame instead of being global; the frames that a restart abandons still
store unstable cache entries (`StackedStates` does not store entries while a restart is pending); termination is not formalized (the algorithm
takes fuel). See the header of `Iteration.lean` for details.

### The stack `StackedFrames` (`StackedFrames.lean`)

`StackedFrames` (`StackConfig.StackedCfgNodes`) keeps one in-cache and one out-cache entry per *frame* (the node and the
context of a call, `Config.key`), not per call: the calls of a frame with different in-states share the entries, the
in-cache is widened with the in-state of every call of the frame, and a frame can be active several times on the stack
(*instances*). A call is recurrent if an instance of its frame is active, the in-cache covers its in-state and the
in-cache belongs to an active instance (`topId`, `frameIdWithInStateOfCache`); it is answered with the out-cache entry.
Otherwise a new instance analyzes the call with the in-state of the in-cache, unless no instance is active, the
in-cache did not grow and the out-cache entry is stable (`readPriorOutput`).

Before the fixes below, `StackedFrames` was unsound; the counterexamples are in
`sturdy-core/src/test/scala/sturdy/fix/StackedFramesSoundness.scala`. The model is of the fixed implementation:

1. an out-cache entry only becomes stable if no recurrent call is left on the stack (`Stability.global`);
2. nor if the instance used a result that grew and was not iterated on (`looping`; `tainted` and `pendingTaint` in
   Scala, where a frame that popped unstable taints the enclosing frame unless the next push above it analyzes the
   same frame again);
3. an instance whose out-cache entry was grown by another instance while it was active is unstable (version numbers
   `ver`), since its recurrent calls were answered with an older entry;
4. a new instance runs with the in-state of the in-cache, since recurrent calls are detected with the in-cache;
5. an instance only marks the out-cache entry stable if the in-cache did not grow while it was active (`inVer`), since
   otherwise the entry is only justified for the smaller in-state of the instance.

* **`Frames.run_sound`**: for every iteration strategy, frame abstraction, widening operators for in-states and
  results, and both settings of `readPriorOutput` and `onlyWriteInCacheWhenRecurrent`, if the algorithm returns a
  result, it over-approximates the collecting semantics of the initial call. The proof follows `Iteration.lean`; the
  hypotheses are recorded per instance (`hyps`, a ghost variable), because one out-cache entry answers the recurrent
  calls of several instances, and they are discharged when the instance pops with a result below the entry that
  answered them (`ver` unchanged). Stable entries are justified for the call of the in-cache (`StableOK`).
* **`Frames.innermost_sound`**: with `innermost`, every result of the analysis is returned and sound (Scala's
  `Innermost` does not check `looping`; `Outermost` and `Topmost` check `someComponentIsLooping`).
* **`Frames.topmost_sound`**: with `topmost`, every result of the analysis is returned and sound. `topmost` analyzes
  the call at the bottom of the stack again whenever something in its analysis grew, so the analysis it returns used
  no result that grew without being iterated on (`bottom_looping`, for every strategy that iterates at the empty stack
  whenever something grew, `IteratesAtBottom`). In Scala, `Topmost` repeats the bottom call while
  `someComponentIsLooping`; at the bottom of the stack this is the propagated `looping` of the model, since `topmost`
  never iterates inner frames. `StackedFrames` marks its entries stable itself (the markers that `Topmost` calls are
  empty), and has no restarts. (The analysis of JVM bytecode no longer offers `StackedFrames`: the former `Opts` 15 was removed, as it does not
  finish the first round on javacc.)

Differences to the Scala implementation: instances are identified by a counter instead of the stack height; the
out-state of a recurrent call is not joined with the current out-state; `looping` is saved and restored per frame
(in Scala, `Outermost` and `Topmost` decide whether to iterate with the global flag `someComponentIsLooping`);
termination is not formalized. See the header of `StackedFrames.lean` for details.

### Rounds with a cache that is kept across rounds (`Rounds.lean`)

`Rounds.rounds` runs the algorithm of `Iteration.lean` in rounds with a global state (`AbstractInterpreter.inRounds`): a
round runs in the global state of the round; if the round changed the global state, the next round starts with the
cache entries that are stable and did not read a part that changed (`startNextRound`, `StackedStates.invalidateReads`,
`Opts.cacheAcrossRounds`).

* **`stableOK_startNextRound`**: the kept entries are justified in the global state of the next round
  (`justifiedRelR_transfer`: a computation that only reads unchanged parts computes the same in both states).
* **`Rounds.rounds_sound`**: if the rounds return a result, it over-approximates the collecting semantics of the initial
  call for the abstract interpreter specialized to the final global state, and the final round does not change the
  global state. Together with `round_sound` (below), the result is sound for the program.
* **`RComp.runsRT_unchanged`**: in `sturdy.scala` the global heap grows during a round, so a read sees a value between
  the heap at the start and at the end of the round. If a part is the same at the start and at the end, every read of
  it saw this value, so comparing the heap at the start and at the end of a round suffices.

This needs a global state that only grows and that the next round starts with. It does not hold for the global class
initialization state and static field table of `Opts.globalClassState`, which are reset at the start of every round
and rebuilt during it: a read early in a round may see a smaller value than later reads of the same round, also in
the final round. `Opts.globalClassState` is therefore *not* covered by the proofs. (`Opts.endWithoutConfirmingRound`,
see below, does not change this: class initialization reads an entry of the tables before it grows it in every round,
so the tables do not make a round dirty, and a round still ends only if the tables are the same as at the end of the
previous round.)

**Ending without a confirming round** (`Rounds.roundsEarly`, `Opts.endWithoutConfirmingRound`). `rounds` ends when a
round changes nothing, so the final round only confirms the round before it. `roundsEarly` ends as soon as the round
read no part of the global state that changed in the round, with or without a cache that is kept across rounds:

* **`Rounds.roundsEarly_sound`**: if `roundsEarly` returns a result, it over-approximates the collecting semantics of
  the initial call for the abstract interpreter in the final global state `gf` (the justified set of the result only
  reads unchanged parts, `justifiedRelR_transfer`), and the final round *is* a round of the algorithm in `gf`
  (`run_congr`) that changes nothing, provided that joining the writes of a round twice is joining them once
  (`next_idem`). So the confirming round would compute the same, and `round_sound` applies to the final round.

In `sturdy.scala`, the heap grows during a round, and `ReadTracker` marks the round *dirty* when a heap cell grows after
the round read it, or when the round reuses a cache entry of an earlier round that read a cell that grew in the round
before the reuse. A round that is not dirty read only the values at its end, which is the condition of
`roundsEarly` (a read of a value equal to the final one is a read in the final state, as in `runsRT_unchanged`).

## A fixpoint algorithm with a monotone global state

### Motivation

The constant analysis of `sturdy-jvm-bytecode` spends most of its time joining and hashing stores (see the
NJR-1 results in `sturdy-jvm-bytecode/src/test/scala/sturdy/language/bytecode/NjrSoundnessTest.md`): the in-state of every fixpoint
node, the states of all pending jumps and exceptions, and the states of all alternative computations contain the
whole heap, and a method is analyzed again for every heap in which it is called. The heap of the analysis only grows
(all heap updates are weak). The idea is to take the heap out of the cached state: one global heap that only grows,
and caches keyed by the remaining (small) input.

### The soundness problem

Removing the heap from the cache key changes the meaning of a cached result. In the paper, the analysis result is a
function `p̂ : A × H → B × H` from calls and input heaps to results and output heaps, and a fixpoint algorithm is
sound if it computes a post-fixpoint `eval(p̂) ⊑ p̂` (Proposition 5.1). A cache that is keyed by the call `A` alone
must answer a call in heap `h` with a result that was computed in some other heap `h'`. This is only sound if the
result over-approximates the result in `h`, and if the cache is not used to *store* results computed in a heap that
later grows. Concretely:

1. a result computed in a heap `H` can answer calls in every heap `h ⊑ H` (by monotonicity of the abstract interpreter
   in the input heap), but not in larger heaps;
2. reads of the global heap during the analysis of a call may see a heap that is larger than the heap of the call (a
   sound over-approximation, by monotonicity), but results computed before the heap grew are not valid for the grown
   heap;
3. the writes of all analyzed calls must be included in the global heap, and the global heap must be a fixpoint:
   the analysis of a call in the final heap must not write anything new.

### What is proven

All theorems are checked by Lean (`lake build`); there is no `sorry`, and the main theorems only use the axioms
`propext` and `Quot.sound` (function extensionality).

| file | content |
|---|---|
| `Order.lean` | partial orders, lattices (join semilattices with top and bottom), complete lattices, pointwise orders on functions and products, Knaster-Tarski (`lfp_fixpoint`) |
| `Soundness.lean` | Proposition 5.1 (`postfixpoint_sound`): a post-fixpoint `evalA p̂ ⊑ p̂` of a sound abstract interpreter over-approximates the collecting semantics `lfp eval` |
| `Combinators.lean` | sound combinators (Section 5), Theorem 5.2 (`fix_postfixpoint`), composition (`sound_comp`; the formal proof needs the inner combinator to be monotone), Theorem 5.3 (`extensive_sound`), Theorem 5.5 (`interleaving_sound`), Corollary 5.6 for `φ_alternative` and `φ_filter` |
| `MonotoneState.lean` | the analysis domain `A → H → B × H`; `embed q Hg` (a cache keyed by calls and a global heap); **`embed_postfixpoint`** and `embed_sound`; rounds with a fixed global heap: `specialize`, **`round_postfixpoint`**, **`round_sound`** |
| `Algorithm.lean` | abstract interpreters as programs that request recursive calls (`Prog`), an executable fixpoint algorithm with a cache keyed by calls and a global heap (`solve`), **`solve_sound`** and `solve_sound_collecting` |
| `Example.lean` | a small language with a global counter, its monotonicity proofs, and a run of the algorithm (`#eval`, checked with `#guard_msgs`) |

#### The main theorems

The analysis computes a function `p̂ : A → H → B × H` from calls and input heaps to results and output heaps. The
abstract interpreter `eval : (A → H → B × H) → (A → H → B × H)` must be monotone, and monotone in the input heap.

* **`embed_postfixpoint`.** A cache `q : A → Option B` that is keyed by calls only and a global heap `Hg` represent
  `embed q Hg a h = (q a, Hg)` if `a` is cached and `h ⊑ Hg`, and `⊤` otherwise. If every cached call `a`, analyzed
  in the global heap with recursive calls answered by `embed q Hg`, yields a result below `(q a, Hg)` — below its cache
  entry, and writing nothing beyond the global heap — then `embed q Hg` is a post-fixpoint of `eval`, and hence sound
  by Proposition 5.1. Answering calls in smaller heaps and reading the global heap instead of the heap of the call are
  justified by the monotonicity of `eval` in the input heap.
* **`round_sound`.** A round of the analysis with the global heap fixed to `Hg` computes a fixpoint of the abstract
  interpreter specialized to `Hg` (`specialize eval Hg r a = eval (lift Hg r) a Hg`, where recursive calls in heaps
  that are not below `Hg` are answered with `⊤`). If the round is computed by a fixpoint algorithm `fix_φ` with a
  sound combinator `φ` in the sense of the paper (Theorem 5.2), then `lift Hg r` is a post-fixpoint of `eval`. The
  inner algorithm is arbitrary, e.g., `φ_innermost` (Theorem 5.7 of the paper).
* **`solve_sound`.** The executable algorithm keeps a cache keyed by calls, the list of discovered calls and a global
  heap, and analyzes all discovered calls in passes: calls are analyzed in the current global heap, recursive calls are
  answered from the cache, recursive calls in heaps beyond the global heap grow it, results are joined (or widened)
  into the cache and output heaps into the global heap, until a pass changes nothing. If it returns a state, the state
  represents a post-fixpoint (`embed`), the initial call is cached and the initial heap is below the global heap.

Termination is not formalized; as in the paper (Theorem 2.1), it follows from domains of finite height or widening
operators (the algorithm is parametric in the upper bound operators, `Config`). The algorithm takes fuel, and the
theorems are about the results it returns.

#### Why the conditions matter

The theorems make precise what goes wrong with a naive global heap: (1) a cached result may only answer calls in
heaps below the heap it was computed in, (2) results computed before the heap grew are not valid for the grown heap,
which is why the algorithm repeats passes (rounds) until nothing changes, and (3) the analysis of every call in the
final heap must not write anything new: otherwise reads that happened earlier in the round missed these writes.

### Implementation in sturdy.scala

`sturdy-jvm-bytecode` implements the rounds of `round_sound` for the constant analysis:

* `AbstractInterpreter.Instance.globalStore` (`stateEffects`): with a global store, the store is not part of the states of the effect stack —
  not of the in- and out-states of fixpoint nodes, not of the states of jumps, returns and exceptions, and not of the
  joins of alternative computations. All heap updates of the constant analysis are weak, so the writes of all
  alternatives accumulate in the store, which only grows (the global heap `Hg`).
* `AbstractInterpreter.inRounds`: every round analyzes the program with the heap of the previous round as global heap
  (and, with `Opts.cacheAcrossRounds`, the fixpoint cache entries of the previous round that are still valid, see
  `Rounds.lean`; otherwise fresh fixpoint caches), until a round does not grow the heap, or, with
  `Opts.endWithoutConfirmingRound`, until a round read no cell that it grew later (`Rounds.roundsEarly`). In the final round, every read sees the final
  heap and nothing new is written, so the round is a fixpoint computation for the abstract interpreter specialized to
  the final heap, computed by the existing fixpoint algorithm (`φ_innermost` with stack widening); its result is sound
  by `round_sound`.
* `AbstractInterpreter.analyze` runs the analysis in rounds with a global heap; this is the default.
  `globalHeap = false` selects the flow-sensitive heap, in which the store is part of all states.

The heap becomes flow-insensitive: a read sees all values written anywhere in the program, also later. Since all heap
updates of the analysis are weak and the fields of new objects are joined with their default values, the loss is
limited to reads that precede writes (e.g., `++count` on a new object). See
`sturdy-jvm-bytecode/src/test/scala/sturdy/language/bytecode/NjrSoundnessTest.md` for the evaluation.
