import MonotoneFixpoint.Soundness

/-!
# Modular soundness of fixpoint combinators (Section 5)

A fixpoint algorithm `fix_φ eval = φ (eval (fix_φ eval))` is composed of fixpoint combinators `φ`. A combinator is
sound if all post-fixpoints of `φ ∘ f̂` are post-fixpoints of `f̂`, for every monotone `f̂`. Then the result of the
fixpoint algorithm is a post-fixpoint of the abstract interpreter (Theorem 5.2), and hence sound by Proposition 5.1.
-/

namespace MF

universe u

variable {D : Type u} [Poset D]

/-- A sound atomic fixpoint combinator (Section 5): `∀ monotone f̂, x̂. φ (f̂ x̂) ⊑ x̂ ⟹ f̂ x̂ ⊑ x̂`. -/
def SoundCombinator (φ : D → D) : Prop :=
  ∀ f : D → D, Monotone f → ∀ x : D, φ (f x) ≤ x → f x ≤ x

/-- Theorem 5.2 (soundness of modular fixpoint algorithms): the result of a fixpoint algorithm `fix_φ` built from a
sound combinator, i.e., any `p` with `p = φ (eval p)`, is a post-fixpoint of the abstract interpreter. -/
theorem fix_postfixpoint {φ : D → D} (hφ : SoundCombinator φ) {eval : D → D} (heval : Monotone eval)
    {p : D} (hp : p = φ (eval p)) : eval p ≤ p :=
  hφ eval heval p (le_of_eq hp.symm)

/-- The identity combinator is sound. -/
theorem sound_id : SoundCombinator (fun x : D => x) :=
  fun _ _ _ h => h

/-- Sequential composition of sound combinators is sound. The formal proof needs the inner combinator to be monotone
(it applies the soundness of `φ₁` to the function `φ₂ ∘ f̂`, which must be monotone). -/
theorem sound_comp {φ₁ φ₂ : D → D} (h₁ : SoundCombinator φ₁) (h₂ : SoundCombinator φ₂) (hm : Monotone φ₂) :
    SoundCombinator (φ₁ ∘ φ₂) :=
  fun f hf x hx => h₂ f hf x (h₁ (φ₂ ∘ f) (Monotone.comp hm hf) x hx)

/-- Extensive combinators: `f̂ x̂ ⊑ φ (f̂ x̂)`. -/
def Extensive (φ : D → D) : Prop :=
  ∀ f : D → D, Monotone f → ∀ x : D, f x ≤ φ (f x)

/-- Theorem 5.3: an extensive fixpoint combinator is sound. -/
theorem extensive_sound {φ : D → D} (h : Extensive φ) : SoundCombinator φ :=
  fun f hf x hx => le_trans (h f hf x) hx

/-- Interleaving higher-order combinators: `φ(φ₁, φ₂)` behaves like `φ₁` or like `φ₂` on every argument. -/
def Interleaving (Φ : (D → D) → (D → D) → D → D) : Prop :=
  ∀ (φ₁ φ₂ : D → D) (y : D), φ₁ y ≤ Φ φ₁ φ₂ y ∨ φ₂ y ≤ Φ φ₁ φ₂ y

/-- Theorem 5.5 (soundness of interleaving fixpoint combinators). -/
theorem interleaving_sound {Φ : (D → D) → (D → D) → D → D} (hΦ : Interleaving Φ)
    {φ₁ φ₂ : D → D} (h₁ : SoundCombinator φ₁) (h₂ : SoundCombinator φ₂) : SoundCombinator (Φ φ₁ φ₂) := by
  intro f hf x hx
  cases hΦ φ₁ φ₂ (f x) with
  | inl h => exact h₁ f hf x (le_trans h hx)
  | inr h => exact h₂ f hf x (le_trans h hx)

/-- The combinator `φ_alternative P φ₁ φ₂`, which chooses a combinator depending on a predicate. -/
def alternative (P : D → Prop) [DecidablePred P] (φ₁ φ₂ : D → D) : D → D :=
  fun y => if P y then φ₁ y else φ₂ y

/-- Corollary 5.6: `φ_alternative` (and hence `φ_filter P φ = φ_alternative P φ id`) is sound. -/
theorem alternative_sound (P : D → Prop) [DecidablePred P] {φ₁ φ₂ : D → D}
    (h₁ : SoundCombinator φ₁) (h₂ : SoundCombinator φ₂) : SoundCombinator (alternative P φ₁ φ₂) := by
  apply interleaving_sound (Φ := alternative P) _ h₁ h₂
  intro ψ₁ ψ₂ y
  unfold alternative
  by_cases hy : P y
  · exact Or.inl (by simp [hy]; exact le_refl _)
  · exact Or.inr (by simp [hy]; exact le_refl _)

theorem filter_sound (P : D → Prop) [DecidablePred P] {φ : D → D} (h : SoundCombinator φ) :
    SoundCombinator (alternative P φ (fun x => x)) :=
  alternative_sound P h sound_id

end MF
