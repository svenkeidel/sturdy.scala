import MonotoneFixpoint.Iteration
import MonotoneFixpoint.Example

/-!
# Examples of the iteration strategies

Two small programs over the chain `0 ≤ 1 ≤ 2 ≤ … ≤ ⊤` of `Example.lean`, run with the three iteration strategies.
-/

set_option linter.unusedVariables false

namespace MF.IterationExample

open MF.Example
open MF.Iter (Strategy StackWidening innermost outermost topmost)

/-! ## Mutual recursion: an SCG of two calls -/

/-- Calls with the discrete order. -/
structure Call where
  n : Nat
  deriving DecidableEq, Repr

instance : Poset Call where
  le a b := a = b
  le_refl _ := rfl
  le_trans _ _ _ h₁ h₂ := h₁.trans h₂
  le_antisymm _ _ h _ := h

def inc : Lvl → Lvl
  | .n k => .n (min (k + 1) 3)
  | .top => .top

/-- Call `0` calls `1`; calls `1` and `2` call each other: `x₁ = x₂ ⊔ 1`, `x₂ = min (x₁ + 1) 3`. -/
def prog : Call → Comp Call Lvl Lvl
  | ⟨0⟩ => .call ⟨1⟩ fun b => .ret b
  | ⟨1⟩ => .call ⟨2⟩ fun b => .ret (b ⊔ .n 1)
  | ⟨2⟩ => .call ⟨1⟩ fun b => .ret (inc b)
  | _ => .ret ⊥

def config (st : Strategy) : Iter.Config Call Lvl Unit := ⟨st, StackWidening.none, UpperBound.join Lvl⟩

/-- info: (some (MF.Example.Lvl.n 3), some (MF.Example.Lvl.n 3), some (MF.Example.Lvl.n 3)) -/
#guard_msgs in
#eval (Iter.solve (config innermost) prog 100 () ⟨0⟩, Iter.solve (config outermost) prog 100 () ⟨0⟩,
  Iter.solve (config topmost) prog 100 () ⟨0⟩)

/-- Whatever the collecting semantics, the results are sound (`solve_sound`). -/
theorem prog_sound {C : Type} [CompleteLattice C] (S : Semantics Call Lvl C) (hS : S.prog = prog) (st : Strategy)
    (b : Lvl) (h : Iter.solve (config st) prog 100 () ⟨0⟩ = some b) : lfp S.eval ⟨0⟩ ≤ S.γ b := by
  rw [← hS] at h
  exact Iter.solve_sound S (config st) 100 () ⟨0⟩ b h

/-! ## An infinite call chain: stack widening (Condition 2)

Call `n k` calls `n (k + 1)`: no call recurs, and the analysis does not terminate without stack widening. The stack
widening replaces calls below the first two stack frames by `⊤`, which recurs. -/

/-- The successor in the chain. -/
def succ : Lvl → Lvl
  | .n k => .n (k + 1)
  | .top => .top

def chain : Lvl → Comp Lvl Lvl Lvl := fun a => .call (succ a) fun b => .ret (b ⊔ .n 1)

/-- Widens calls to `⊤` once the stack has two frames. -/
def widenTop : StackWidening Lvl Unit where
  widen w S a := (if S.length < 2 then a else .top, w)
  le w S a := by
    dsimp only
    split
    · exact le_refl a
    · exact le_top a

def chainConfig (st : Strategy) (sw : StackWidening Lvl Unit) : Iter.Config Lvl Lvl Unit := ⟨st, sw, UpperBound.join Lvl⟩

-- Without stack widening, the algorithm runs out of fuel; with stack widening, it terminates.
/-- info: (none, some (MF.Example.Lvl.n 1), some (MF.Example.Lvl.n 1), some (MF.Example.Lvl.n 1)) -/
#guard_msgs in
#eval (Iter.solve (chainConfig innermost StackWidening.none) chain 100 () (.n 0),
  Iter.solve (chainConfig innermost widenTop) chain 100 () (.n 0),
  Iter.solve (chainConfig outermost widenTop) chain 100 () (.n 0),
  Iter.solve (chainConfig topmost widenTop) chain 100 () (.n 0))

end MF.IterationExample

/-- info: 'MF.Iter.solve_sound' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms MF.Iter.solve_sound

/-- info: 'MF.Iter.solve_isSome' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms MF.Iter.solve_isSome
