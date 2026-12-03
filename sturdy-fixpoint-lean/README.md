# A fixpoint algorithm with a monotone global state

This Lean 4 project formalizes a fixpoint algorithm for big-step abstract interpreters in which part of the analysis
state (the heap) is a global state that only grows, and proves it sound with the theory of

> Sven Keidel, Sebastian Erdweg, Tobias Hombücher. *Combinator-Based Fixpoint Algorithms for Big-Step Abstract
> Interpreters*. ICFP 2023. https://doi.org/10.1145/3607863

Build and check all proofs with `lake build` (Lean 4.19.0, no dependencies).

## Motivation

The constant analysis of `sturdy-jvm-bytecode` spends most of its time joining and hashing stores (see
`sturdy-jvm-bytecode/REAL_PROGRAMS.md`, "Running time of the constant analysis"): the in-state of every fixpoint
node, the states of all pending jumps and exceptions, and the states of all alternative computations contain the
whole heap, and a method is analyzed again for every heap in which it is called. The heap of the analysis only grows
(all heap updates are weak). The idea is to take the heap out of the cached state: one global heap that only grows,
and caches keyed by the remaining (small) input.

## The soundness problem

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

## Plan

### Theory (this project)

1. `Order.lean`: partial orders, join semilattices with top and bottom, complete lattices, pointwise orders on
   functions and products, the least fixpoint of a monotone function (Knaster-Tarski).
2. `Soundness.lean`: Proposition 5.1 of the paper — an abstract interpreter whose result is a post-fixpoint is sound
   w.r.t. the least fixpoint of the collecting semantics.
3. `Combinators.lean`: the soundness notions of Section 5 — sound atomic combinators, Theorem 5.2 (a fixpoint of a
   sound combinator is a post-fixpoint), composition, Theorem 5.3 (extensive combinators) and Theorem 5.5
   (interleaving combinators).
4. `MonotoneState.lean`: the analysis domain `A → H → B × H` and the main lemma of the new algorithm. A cache
   `q : A → Option B` (keyed by calls only) and a global heap `H` represent the analysis result
   `embed q H a h = (q a, H)` if `a` is cached and `h ⊑ H`, and `⊤` otherwise. **Theorem `embed_postfixpoint`**:
   if every cached call, analyzed in the global heap `H` with recursive calls answered by `embed q H`, yields a result
   below its cache entry and writes nothing beyond `H`, then `embed q H` is a post-fixpoint of the abstract
   interpreter, hence sound by Proposition 5.1. **Theorem `round_sound`** (modular version): the condition is
   established by any fixpoint algorithm that is sound in the sense of the paper (Theorem 5.2) for the abstract
   interpreter specialized to the heap `H`, if the heap did not grow in the round (no output heap exceeds `H`). The
   algorithm iterates rounds until the heap is stable; inside a round, any sound combinator-based algorithm (e.g.,
   `φ_innermost`, proven sound in Theorem 5.7) can be used.
5. `Algorithm.lean`: an executable fixpoint algorithm. The abstract interpreter is given as a program that requests
   recursive calls (a free monad over the call effect), the algorithm keeps a cache keyed by calls, the set of
   discovered calls and one global heap, and re-analyzes all discovered calls (reading the current global heap, joining
   or widening results into the cache and output heaps into the global heap) until a pass changes nothing. **Theorem
   `solve_sound`**: if the algorithm returns a cache and a heap, they represent a post-fixpoint of the abstract
   interpreter (with `embed`), and the initial call and heap are covered.
6. `Example.lean`: the algorithm on a small language with a global counter.

Termination is not formalized; as in the paper (Theorem 2.1), it follows from finite-height domains or widening
operators. The algorithm takes fuel and the theorems are about its results.

### Implementation (sturdy.scala)

1. sturdy-core: a store effect whose state is global and monotone: writes join into one mutable store and record
   whether it grew; its state is excluded from the in-states and out-states of fixpoint nodes, from the states of
   jumps and exceptions, and from the joins of alternative computations (its writes are already joined).
2. the JVM constant analysis (optional, configurable): the store of objects, arrays and static fields becomes the global
   store. The analysis of `main` runs in rounds: every round starts with fresh fixpoint caches and the heap of the
   previous round, and the analysis stops after the first round in which the heap did not grow (`round_sound`; the
   rounds are the outer loop, the existing `φ_innermost` iteration the inner algorithm).
3. evaluation: the soundness tests (instruction tests, library model tests, NJR-1 soundness tests) and the precision
   tests must pass; the running time on NJR-1 is compared with `NjrProfilingTest`.

Precision: the heap becomes flow-insensitive — a read sees all values written anywhere in the program, also later.
Since all heap updates of the analysis are weak and fields of new objects are already joined with their default
values, the loss is limited to reads that precede writes.
