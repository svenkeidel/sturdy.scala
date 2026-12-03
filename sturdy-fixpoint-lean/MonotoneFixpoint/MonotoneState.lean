import MonotoneFixpoint.Combinators

/-!
# Fixpoints with a monotone global state

The analysis computes a function `p̂ : A → H → B × H` from calls (`A`, e.g., an expression or method with its local
state) and input heaps (`H`) to results (`B`) and output heaps, ordered pointwise. A fixpoint algorithm with a global
heap does not cache results per input heap: it keeps a cache `q : A → Option B` that is keyed by calls only and one
global heap `Hg` that only grows. This file proves under which conditions such a pair represents a sound analysis
result.

The pair `(q, Hg)` represents the function `embed q Hg`, which answers a cached call in every heap `h ⊑ Hg` with the
cached result and the global heap, and every other call with `⊤`. It is a post-fixpoint of the abstract interpreter
(and hence sound by Proposition 5.1) if every cached call, analyzed *in the global heap*, yields a result below its
cache entry and writes nothing beyond the global heap (`embed_postfixpoint`). The proof needs that the abstract
interpreter is monotone in the input heap, which justifies answering calls in smaller heaps with results for the
global heap and reading the global heap instead of the heap of the call.

`round_sound` states the same condition modularly: a round of the analysis with the global heap fixed to `Hg` is an
ordinary fixpoint computation for the abstract interpreter specialized to `Hg`. If any sound fixpoint algorithm of
the paper (Theorem 5.2) computes the result of the round, then this result is sound for the original abstract
interpreter. Recursive calls in heaps that are not below `Hg` are answered with `⊤` by the specialized interpreter;
the algorithm instead grows the global heap and starts another round, so that in the final round no heap exceeds `Hg`.
-/

namespace MF

universe u v w

variable {A : Type u} {B : Type v} {H : Type w} [Lattice B] [Lattice H]

/-- The domain of the analysis: calls and input heaps to results and output heaps. -/
abbrev Dom (A : Type u) (B : Type v) (H : Type w) := A → H → B × H

/-- Elements of the domain that are monotone in the input heap. -/
def HeapMonotone (p : Dom A B H) : Prop :=
  ∀ (a : A) (h h' : H), h ≤ h' → p a h ≤ p a h'

/-- An abstract interpreter in open-recursive style, `eval : (A → H → B × H) → (A → H → B × H)`, that is monotone and
monotone in the input heap (if the recursive calls are). -/
structure AbstractInterpreter (A : Type u) (B : Type v) (H : Type w) [Lattice B] [Lattice H] where
  eval : Dom A B H → Dom A B H
  mono : Monotone eval
  heapMono : ∀ p : Dom A B H, HeapMonotone p → HeapMonotone (eval p)

/-! ## A cache keyed by calls and a global heap -/

section Embed
variable [∀ x y : H, Decidable (x ≤ y)]

/-- The analysis result represented by a cache `q` (keyed by calls) and a global heap `Hg`. -/
def embed (q : A → Option B) (Hg : H) : Dom A B H := fun a h =>
  match q a with
  | some b => if h ≤ Hg then (b, Hg) else ⊤
  | none => ⊤

theorem embed_some {q : A → Option B} {Hg : H} {a : A} {b : B} {h : H} (hq : q a = some b) (hh : h ≤ Hg) :
    embed q Hg a h = (b, Hg) := by
  simp [embed, hq, hh]

theorem embed_heapMonotone (q : A → Option B) (Hg : H) : HeapMonotone (embed q Hg) := by
  intro a h h' hle
  unfold embed
  cases q a with
  | none => exact le_refl _
  | some b =>
    by_cases h₂ : h' ≤ Hg
    · have h₁ : h ≤ Hg := le_trans hle h₂
      simp [h₁, h₂]; exact le_refl _
    · simp only [h₂, if_false]; exact le_top _

/-- **Main lemma.** If every cached call, analyzed in the global heap with recursive calls answered by the cache,
yields a result below its cache entry and an output heap below the global heap, then the cache and the global heap
represent a post-fixpoint of the abstract interpreter. -/
theorem embed_postfixpoint (I : AbstractInterpreter A B H) (q : A → Option B) (Hg : H)
    (hstable : ∀ (a : A) (b : B), q a = some b → I.eval (embed q Hg) a Hg ≤ (b, Hg)) :
    I.eval (embed q Hg) ≤ embed q Hg := by
  intro a h
  cases hq : q a with
  | none => simp [embed, hq]; exact le_top _
  | some b =>
    by_cases hh : h ≤ Hg
    · rw [embed_some hq hh]
      exact le_trans (I.heapMono _ (embed_heapMonotone q Hg) a h Hg hh) (hstable a b hq)
    · simp [embed, hq, hh]; exact le_top _

/-- With Proposition 5.1: the analysis result represented by a stable cache and global heap is sound. -/
theorem embed_sound {D : Type u} [CompleteLattice D] (eval : D → D) (I : AbstractInterpreter A B H)
    (γ : Dom A B H → D) (hγ : Monotone γ)
    (hsound : ∀ (x : D) (xa : Dom A B H), x ≤ γ xa → eval x ≤ γ (I.eval xa))
    (q : A → Option B) (Hg : H)
    (hstable : ∀ (a : A) (b : B), q a = some b → I.eval (embed q Hg) a Hg ≤ (b, Hg)) :
    lfp eval ≤ γ (embed q Hg) :=
  postfixpoint_sound eval I.eval γ hγ hsound (embed_postfixpoint I q Hg hstable)

end Embed

/-! ## Rounds with a fixed global heap -/

section Rounds
variable [∀ x y : H, Decidable (x ≤ y)]

/-- The result of a round with global heap `Hg`, as an element of the domain: calls in heaps below `Hg` are answered
by the round, all others by `⊤`. -/
def lift (Hg : H) (r : A → B × H) : Dom A B H := fun a h => if h ≤ Hg then r a else ⊤

theorem lift_heapMonotone (Hg : H) (r : A → B × H) : HeapMonotone (lift Hg r) := by
  intro a h h' hle
  unfold lift
  by_cases h₂ : h' ≤ Hg
  · have h₁ : h ≤ Hg := le_trans hle h₂
    simp [h₁, h₂]; exact le_refl _
  · simp only [h₂, if_false]; exact le_top _

theorem lift_monotone (Hg : H) : Monotone (lift (A := A) (B := B) Hg) := by
  intro r r' hr a h
  unfold lift
  by_cases hh : h ≤ Hg
  · simp [hh]; exact hr a
  · simp [hh]; exact le_refl _

/-- The abstract interpreter specialized to the global heap `Hg`: every call is analyzed in the heap `Hg`. -/
def specialize (I : AbstractInterpreter A B H) (Hg : H) : (A → B × H) → (A → B × H) :=
  fun r a => I.eval (lift Hg r) a Hg

theorem specialize_monotone (I : AbstractInterpreter A B H) (Hg : H) : Monotone (specialize I Hg) :=
  fun r r' hr a => I.mono _ _ (lift_monotone Hg r r' hr) a Hg

/-- **Modular soundness of a round.** A post-fixpoint of the specialized abstract interpreter is a post-fixpoint of
the abstract interpreter. -/
theorem round_postfixpoint (I : AbstractInterpreter A B H) (Hg : H) {r : A → B × H}
    (hpost : specialize I Hg r ≤ r) : I.eval (lift Hg r) ≤ lift Hg r := by
  intro a h
  by_cases hh : h ≤ Hg
  · have e : lift Hg r a h = r a := by simp [lift, hh]
    rw [e]
    exact le_trans (I.heapMono _ (lift_heapMonotone Hg r) a h Hg hh) (hpost a)
  · simp [lift, hh]; exact le_top _

/-- Theorem 5.2 for rounds: if the result of a round is computed by a fixpoint algorithm `fix_φ` with a sound
combinator `φ` (e.g., `φ_innermost`) for the specialized abstract interpreter, the result is a post-fixpoint of the
abstract interpreter. -/
theorem round_sound (I : AbstractInterpreter A B H) (Hg : H) {φ : (A → B × H) → (A → B × H)}
    (hφ : SoundCombinator φ) {r : A → B × H} (hr : r = φ (specialize I Hg r)) :
    I.eval (lift Hg r) ≤ lift Hg r :=
  round_postfixpoint I Hg (fix_postfixpoint hφ (specialize_monotone I Hg) hr)

end Rounds

end MF
