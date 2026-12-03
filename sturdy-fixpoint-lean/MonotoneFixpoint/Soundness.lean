import MonotoneFixpoint.Order

/-!
# Soundness of fixpoint algorithms (Proposition 5.1)

The collecting semantics of the concrete interpreter is the least fixpoint of a monotone function `eval : D → D`
on a complete lattice. An abstract interpreter `evalA : D̂ → D̂` is sound w.r.t. `eval` and a monotone concretization
function `γ` if it over-approximates `eval` on concretized arguments. A fixpoint algorithm for the abstract interpreter
is sound if its result `p̂` is a post-fixpoint, `evalA p̂ ≤ p̂`: then the collecting semantics is below `γ p̂`.
-/

namespace MF

universe u v

/-- Proposition 5.1 of the paper (soundness of monolithic fixpoint algorithms, after Cousot and Cousot 1992). -/
theorem postfixpoint_sound {D : Type u} {DA : Type v} [CompleteLattice D] [Poset DA]
    (eval : D → D) (evalA : DA → DA) (γ : DA → D)
    (hγ : Monotone γ)
    (hsound : ∀ (x : D) (xa : DA), x ≤ γ xa → eval x ≤ γ (evalA xa))
    {p : DA} (hp : evalA p ≤ p) :
    lfp eval ≤ γ p := by
  -- γ p is a post-fixpoint of eval: eval (γ p) ≤ γ (evalA p) ≤ γ p
  have h : eval (γ p) ≤ γ p := le_trans (hsound (γ p) p (le_refl _)) (hγ _ _ hp)
  exact lfp_le eval h

/-- The collecting semantics `lfp eval` is a fixpoint, so the theorem above is about the semantics of the program. -/
theorem collecting_semantics_fixpoint {D : Type u} [CompleteLattice D] {eval : D → D} (hmono : Monotone eval) :
    eval (lfp eval) = lfp eval :=
  lfp_fixpoint hmono

end MF
