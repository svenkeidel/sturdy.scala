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

## What is proven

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

### The main theorems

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

### Why the conditions matter

The theorems make precise what goes wrong with a naive global heap: (1) a cached result may only answer calls in
heaps below the heap it was computed in, (2) results computed before the heap grew are not valid for the grown heap,
which is why the algorithm repeats passes (rounds) until nothing changes, and (3) the analysis of every call in the
final heap must not write anything new: otherwise reads that happened earlier in the round missed these writes.

## Implementation in sturdy.scala

`sturdy-jvm-bytecode` implements the rounds of `round_sound` for the constant analysis:

* `GenericInterpreter.globalStore`: with a global store, the store is not part of the states of the effect stack —
  not of the in- and out-states of fixpoint nodes, not of the states of jumps, returns and exceptions, and not of the
  joins of alternative computations. All heap updates of the constant analysis are weak, so the writes of all
  alternatives accumulate in the store, which only grows (the global heap `Hg`).
* `ConstantAnalysis.inRounds`: every round analyzes the program with fresh fixpoint caches and the heap of the
  previous round as global heap, until a round does not grow the heap. In the final round, every read sees the final
  heap and nothing new is written, so the round is a fixpoint computation for the abstract interpreter specialized to
  the final heap, computed by the existing fixpoint algorithm (`φ_innermost` with stack widening); its result is sound
  by `round_sound`.
* `ConstantAnalysis.analyze` runs the analysis in rounds with a global heap; this is the default.
  `globalHeap = false` selects the flow-sensitive heap, in which the store is part of all states.

The heap becomes flow-insensitive: a read sees all values written anywhere in the program, also later. Since all heap
updates of the analysis are weak and the fields of new objects are joined with their default values, the loss is
limited to reads that precede writes (e.g., `++count` on a new object). See `sturdy-jvm-bytecode/REAL_PROGRAMS.md`
for the evaluation.
