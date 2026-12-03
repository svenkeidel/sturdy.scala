set_option linter.unusedVariables false

/-!
# Order theory

A self-contained development of the order theory that the soundness theory of the paper needs: partial orders,
lattices (join semilattices with top and bottom), complete lattices, pointwise orders on functions and products, and
the least fixpoint of a monotone function (Knaster-Tarski).
-/

namespace MF

universe u v w

/-- A partial order. -/
class Poset (α : Type u) extends LE α where
  le_refl : ∀ x : α, x ≤ x
  le_trans : ∀ x y z : α, x ≤ y → y ≤ z → x ≤ z
  le_antisymm : ∀ x y : α, x ≤ y → y ≤ x → x = y

section Poset
variable {α : Type u} [Poset α]

theorem le_refl (x : α) : x ≤ x := Poset.le_refl x

theorem le_trans {x y z : α} (h₁ : x ≤ y) (h₂ : y ≤ z) : x ≤ z := Poset.le_trans x y z h₁ h₂

theorem le_antisymm {x y : α} (h₁ : x ≤ y) (h₂ : y ≤ x) : x = y := Poset.le_antisymm x y h₁ h₂

theorem le_of_eq {x y : α} (h : x = y) : x ≤ y := h ▸ le_refl x

end Poset

/-- A monotone function. -/
def Monotone {α : Type u} {β : Type v} [LE α] [LE β] (f : α → β) : Prop :=
  ∀ x y : α, x ≤ y → f x ≤ f y

theorem Monotone.comp {α : Type u} {β : Type v} {γ : Type w} [LE α] [LE β] [LE γ] {f : β → γ} {g : α → β}
    (hf : Monotone f) (hg : Monotone g) : Monotone (f ∘ g) :=
  fun x y h => hf _ _ (hg _ _ h)

/-- A lattice in the sense of the analysis: a join semilattice with a top and a bottom element. -/
class Lattice (α : Type u) extends Poset α where
  top : α
  bot : α
  join : α → α → α
  le_top : ∀ x : α, x ≤ top
  bot_le : ∀ x : α, bot ≤ x
  le_join_left : ∀ x y : α, x ≤ join x y
  le_join_right : ∀ x y : α, y ≤ join x y
  join_le : ∀ x y z : α, x ≤ z → y ≤ z → join x y ≤ z

notation "⊤" => Lattice.top
notation "⊥" => Lattice.bot
infixl:68 " ⊔ " => Lattice.join

section Lattice
variable {α : Type u} [Lattice α]

theorem le_top (x : α) : x ≤ ⊤ := Lattice.le_top x
theorem bot_le (x : α) : ⊥ ≤ x := Lattice.bot_le x
theorem le_join_left (x y : α) : x ≤ x ⊔ y := Lattice.le_join_left x y
theorem le_join_right (x y : α) : y ≤ x ⊔ y := Lattice.le_join_right x y
theorem join_le {x y z : α} (h₁ : x ≤ z) (h₂ : y ≤ z) : x ⊔ y ≤ z := Lattice.join_le x y z h₁ h₂

end Lattice

/-! ## Pointwise order on functions -/

instance instPosetFun {α : Type u} {β : Type v} [Poset β] : Poset (α → β) where
  le f g := ∀ x, f x ≤ g x
  le_refl f x := le_refl (f x)
  le_trans f g h h₁ h₂ x := le_trans (h₁ x) (h₂ x)
  le_antisymm f g h₁ h₂ := funext fun x => le_antisymm (h₁ x) (h₂ x)

theorem fun_le_def {α : Type u} {β : Type v} [Poset β] (f g : α → β) : f ≤ g ↔ ∀ x, f x ≤ g x := Iff.rfl

instance instLatticeFun {α : Type u} {β : Type v} [Lattice β] : Lattice (α → β) where
  top := fun _ => ⊤
  bot := fun _ => ⊥
  join f g := fun x => f x ⊔ g x
  le_top f x := le_top (f x)
  bot_le f x := bot_le (f x)
  le_join_left f g x := le_join_left (f x) (g x)
  le_join_right f g x := le_join_right (f x) (g x)
  join_le f g h h₁ h₂ x := join_le (h₁ x) (h₂ x)

/-! ## Componentwise order on products -/

instance instPosetProd {α : Type u} {β : Type v} [Poset α] [Poset β] : Poset (α × β) where
  le p q := p.1 ≤ q.1 ∧ p.2 ≤ q.2
  le_refl p := ⟨le_refl p.1, le_refl p.2⟩
  le_trans p q r h₁ h₂ := ⟨le_trans h₁.1 h₂.1, le_trans h₁.2 h₂.2⟩
  le_antisymm p q h₁ h₂ := by
    cases p; cases q
    simp only [Prod.mk.injEq]
    exact ⟨le_antisymm h₁.1 h₂.1, le_antisymm h₁.2 h₂.2⟩

theorem prod_le_def {α : Type u} {β : Type v} [Poset α] [Poset β] (p q : α × β) :
    p ≤ q ↔ p.1 ≤ q.1 ∧ p.2 ≤ q.2 := Iff.rfl

instance instLatticeProd {α : Type u} {β : Type v} [Lattice α] [Lattice β] : Lattice (α × β) where
  top := (⊤, ⊤)
  bot := (⊥, ⊥)
  join p q := (p.1 ⊔ q.1, p.2 ⊔ q.2)
  le_top p := ⟨le_top p.1, le_top p.2⟩
  bot_le p := ⟨bot_le p.1, bot_le p.2⟩
  le_join_left p q := ⟨le_join_left p.1 q.1, le_join_left p.2 q.2⟩
  le_join_right p q := ⟨le_join_right p.1 q.1, le_join_right p.2 q.2⟩
  join_le p q r h₁ h₂ := ⟨join_le h₁.1 h₂.1, join_le h₁.2 h₂.2⟩

/-! ## Complete lattices and the least fixpoint -/

/-- A complete lattice, given by the infimum of every set (sets are predicates). -/
class CompleteLattice (α : Type u) extends Poset α where
  sInf : (α → Prop) → α
  sInf_le : ∀ (s : α → Prop) (x : α), s x → sInf s ≤ x
  le_sInf : ∀ (s : α → Prop) (y : α), (∀ x, s x → y ≤ x) → y ≤ sInf s

/-- The least fixpoint of a function: the infimum of its post-fixpoints `f x ≤ x`. -/
def lfp {α : Type u} [CompleteLattice α] (f : α → α) : α :=
  CompleteLattice.sInf (fun x => f x ≤ x)

section Lfp
variable {α : Type u} [CompleteLattice α]

/-- The least fixpoint is below every post-fixpoint. -/
theorem lfp_le (f : α → α) {x : α} (h : f x ≤ x) : lfp f ≤ x :=
  CompleteLattice.sInf_le _ x h

/-- Knaster-Tarski: the least fixpoint of a monotone function is a fixpoint. -/
theorem lfp_fixpoint {f : α → α} (hf : Monotone f) : f (lfp f) = lfp f := by
  have h₁ : f (lfp f) ≤ lfp f :=
    CompleteLattice.le_sInf _ _ fun x hx => le_trans (hf _ _ (lfp_le f hx)) hx
  have h₂ : lfp f ≤ f (lfp f) := lfp_le f (hf _ _ h₁)
  exact le_antisymm h₁ h₂

/-- The least fixpoint is below every fixpoint. -/
theorem lfp_least (f : α → α) {x : α} (h : f x = x) : lfp f ≤ x :=
  lfp_le f (le_of_eq h)

end Lfp

end MF
