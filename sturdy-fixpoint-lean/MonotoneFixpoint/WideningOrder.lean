import MonotoneFixpoint.Library
import MonotoneFixpoint.Justified

/-!
# Soundness up to widening of the call (`⊑↑`)

`φ_stackWiden ∇ f = f ∘ ∇` answers a call `a` with the result for an upper bound `∇ a ⊒ a`. In the pointwise order,
this is not inflationary (`Fix.stackWiden_not_sound`): `y a ⊑ y (∇ a)` needs `y` to be monotone in the call. This file
changes the order in which the theory compares analysis results:

  `q ⊑↑ p  :⟺  ∀ a. ∃ a' ⊒ a. q a' ⊑ p a`

i.e., the result `p a` is above the result of `q` for some upper bound of the call. `⊑↑` is a preorder that contains
the pointwise order.

* Soundness of combinators is defined with `⊑↑` (`SoundUp`); as before, it is equivalent to inflationarity
  (`soundUp_iff_inflationaryUp`). Every sound combinator is sound up to widening (`soundUp_of_sound`), sound
  combinators compose (`soundUp_comp`), and **`φ_stackWiden` and `φ_callsiteSensitive` are sound** for every function,
  without monotonicity assumptions (`stackWiden_soundUp`, `callsiteSensitive_soundUp`).
* Theorem 5.2 holds for `⊑↑` (`fix_postfixpointUp`, `fixUp_postfixpoint`).
* Proposition 5.1 holds for `⊑↑` (`postfixpointUp_sound`), if the concretization is pointwise and the collecting
  semantics is monotone in the call (`Semantics` of `Justified.lean`). This is what justifies answering a call with a
  result for an upper bound. The proof is an instance of `justified_sound`.
* `fixUp_sound`: a fixpoint algorithm `fix_φ` with a combinator that is sound up to widening, e.g.,
  `φ_stackWiden ∇ ∘ φ` for a sound `φ`, yields a sound result (`stackWiden_comp_sound`).
-/

set_option linter.unusedVariables false
set_option linter.unusedSectionVars false

namespace MF

universe u v

section Order
variable {α : Type u} {β : Type v} [Poset α] [Poset β]

/-- `q ⊑↑ p`: every result of `p` is above the result of `q` for some upper bound of the call. -/
def LeUp (q p : α → β) : Prop := ∀ a, ∃ a', a ≤ a' ∧ q a' ≤ p a

@[inherit_doc] infix:50 " ⊑↑ " => LeUp

theorem leUp_refl (p : α → β) : p ⊑↑ p := fun a => ⟨a, le_refl a, le_refl _⟩

theorem leUp_trans {r q p : α → β} (h₁ : r ⊑↑ q) (h₂ : q ⊑↑ p) : r ⊑↑ p := by
  intro a
  obtain ⟨a', ha', hq⟩ := h₂ a
  obtain ⟨a'', ha'', hr⟩ := h₁ a'
  exact ⟨a'', le_trans ha' ha'', le_trans hr hq⟩

theorem leUp_of_le {q p : α → β} (h : q ≤ p) : q ⊑↑ p := fun a => ⟨a, le_refl a, h a⟩

/-- For results `q` that are monotone in the call, `q ⊑↑ p` implies the pointwise order `q ⊑ p`. -/
theorem le_of_leUp {q p : α → β} (hq : Monotone q) (h : q ⊑↑ p) : q ≤ p := by
  intro a
  obtain ⟨a', ha', hle⟩ := h a
  exact le_trans (hq _ _ ha') hle

end Order

/-! ## Combinators that are sound up to widening -/

section Combinators
variable {α : Type u} {β : Type v} [Poset α] [Poset β]

open Fix (Comb)

/-- Soundness of an atomic combinator (Section 5) with respect to `⊑↑`:
`∀ monotone f̂, x̂. φ (f̂ x̂) ⊑↑ x̂ ⟹ f̂ x̂ ⊑↑ x̂`. -/
def SoundUp (φ : Comb α β) : Prop :=
  ∀ f : (α → β) → (α → β), Monotone f → ∀ x, φ (f x) ⊑↑ x → f x ⊑↑ x

/-- Inflationary up to widening: `y ⊑↑ φ y`. -/
def InflationaryUp (φ : Comb α β) : Prop := ∀ y, y ⊑↑ φ y

theorem soundUp_iff_inflationaryUp (φ : Comb α β) : SoundUp φ ↔ InflationaryUp φ := by
  constructor
  · intro h y
    exact h (fun _ => y) (fun _ _ _ => le_refl y) (φ y) (leUp_refl _)
  · intro h f _ x hx
    exact leUp_trans (h (f x)) hx

/-- Every sound combinator is sound up to widening. -/
theorem soundUp_of_sound {φ : Comb α β} (h : SoundCombinator φ) : SoundUp φ :=
  (soundUp_iff_inflationaryUp φ).2 fun y => leUp_of_le (inflationary_of_sound h y)

/-- Combinators that are sound up to widening compose. -/
theorem soundUp_comp {φ₁ φ₂ : Comb α β} (h₁ : SoundUp φ₁) (h₂ : SoundUp φ₂) : SoundUp (φ₁ ∘ φ₂) := by
  rw [soundUp_iff_inflationaryUp] at *
  exact fun y => leUp_trans (h₂ y) (h₁ (φ₂ y))

/-- A combinator that, at every call, is above the result of `ψ` for an upper bound of the call, is sound up to
widening if `ψ` is. -/
theorem soundUp_of_leUp {φ ψ : Comb α β} (h : SoundUp ψ) (hle : ∀ y, ψ y ⊑↑ φ y) : SoundUp φ := by
  rw [soundUp_iff_inflationaryUp] at *
  exact fun y => leUp_trans (h y) (hle y)

/-- **Corollary 5.4 for `φ_stackWiden`**: stack widening is sound up to widening, for every function. -/
theorem stackWiden_soundUp {w : α → α} (hw : ∀ a, a ≤ w a) : SoundUp (Fix.stackWiden w : Comb α β) :=
  (soundUp_iff_inflationaryUp _).2 fun y a => ⟨w a, hw a, le_refl _⟩

/-- `φ_callsiteSensitive` is sound up to widening. -/
theorem callsiteSensitive_soundUp {α : Type u} [Lattice α] (cached : α → α) :
    SoundUp (Fix.callsiteSensitive cached : Comb α β) :=
  stackWiden_soundUp fun a => le_join_left a (cached a)

/-- Stack widening in front of a sound combinator, `φ_stackWiden ∇ ∘ φ`, as in
`φ_filter isFunctionBody (φ_stackWiden ∇ ∘ φ_innermost)`. -/
theorem stackWiden_comp_soundUp {w : α → α} (hw : ∀ a, a ≤ w a) {φ : Comb α β} (h : SoundCombinator φ) :
    SoundUp (Fix.stackWiden w ∘ φ) :=
  soundUp_comp (stackWiden_soundUp hw) (soundUp_of_sound h)

/-- Theorem 5.2 for `⊑↑`: the result of `fix_φ` is a post-fixpoint up to widening. -/
theorem fix_postfixpointUp {φ : Comb α β} (hφ : SoundUp φ) {eval : Comb α β} (heval : Monotone eval) {p : α → β}
    (hp : p = φ (eval p)) : eval p ⊑↑ p :=
  hφ eval heval p (hp ▸ leUp_refl _)

/-- Theorem 5.2 for `⊑↑`, without monotonicity of the abstract interpreter. -/
theorem fixUp_postfixpoint {φ : Comb α β} (hφ : SoundUp φ) (eval : Comb α β) {p : α → β}
    (hp : p = φ (eval p)) : eval p ⊑↑ p := by
  have := (soundUp_iff_inflationaryUp φ).1 hφ (eval p)
  rw [← hp] at this
  exact this

end Combinators

/-! ## Proposition 5.1 up to widening -/

section Soundness
variable {A B C : Type} [Poset A] [Poset B] [CompleteLattice C]

/-- The abstract interpreter of a `Semantics` as a function on analysis results: requests are answered by `p`. -/
def Semantics.evalA (S : Semantics A B C) (p : A → B) : A → B := fun a => (S.prog a).run p

/-- **Proposition 5.1 for `⊑↑`.** A post-fixpoint up to widening, `eval̂ p ⊑↑ p`, over-approximates the collecting
semantics, if the collecting semantics is monotone in the call (`Semantics.callMono`). -/
theorem postfixpointUp_sound (S : Semantics A B C) (p : A → B) (hpost : S.evalA p ⊑↑ p) (a : A) :
    lfp S.eval a ≤ S.γ (p a) := by
  let J : A → B → Prop := fun a b => b = S.evalA p a
  have hJ : Justified S J := by
    intro a b hb
    rw [hb]
    apply Comp.Runs.mono _ (Comp.runs_run p (S.prog a))
    intro x y hy
    rw [hy]
    obtain ⟨x', hx', hle⟩ := hpost x
    exact ⟨x', _, hx', Or.inl rfl, hle⟩
  obtain ⟨a', ha', hle⟩ := hpost a
  exact justified_sound S hJ ⟨a', _, ha', rfl, hle⟩

/-- **Soundness of fixpoint algorithms with stack widening.** The result of a fixpoint algorithm `fix_φ` with a
combinator that is sound up to widening over-approximates the collecting semantics. -/
theorem fixUp_sound (S : Semantics A B C) {φ : Fix.Comb A B} (hφ : SoundUp φ) {p : A → B}
    (hp : p = φ (S.evalA p)) (a : A) : lfp S.eval a ≤ S.γ (p a) :=
  postfixpointUp_sound S p (fixUp_postfixpoint hφ S.evalA hp) a

/-- For example, `fix_φ` with `φ = φ_stackWiden ∇ ∘ φ'` and a sound `φ'` is sound. -/
theorem stackWiden_comp_sound (S : Semantics A B C) {w : A → A} (hw : ∀ a, a ≤ w a) {φ : Fix.Comb A B}
    (h : SoundCombinator φ) {p : A → B} (hp : p = (Fix.stackWiden w ∘ φ) (S.evalA p)) (a : A) :
    lfp S.eval a ≤ S.γ (p a) :=
  fixUp_sound S (stackWiden_comp_soundUp hw h) hp a

end Soundness

end MF

/-- info: 'MF.stackWiden_comp_sound' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms MF.stackWiden_comp_sound
