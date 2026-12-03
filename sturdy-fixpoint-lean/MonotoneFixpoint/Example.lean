import MonotoneFixpoint.Algorithm

/-!
# Example

A tiny language with a global counter. The domain of results and heaps is the chain `0 ≤ 1 ≤ 2 ≤ … ≤ ⊤`.

* call `0` (the entry point) in heap `h` calls `1` in heap `h ⊔ 1` and returns its result;
* call `1` in heap `h` calls itself in the same heap and returns the join of the result and the output heap, with
  the output heap grown by `2` (the concrete program would not terminate; the analysis does).

The heap is not part of the cache key: both calls have a single cache entry, and the global heap grows to `2`.
-/

set_option linter.unusedVariables false

namespace MF.Example

/-- The chain `0 ≤ 1 ≤ 2 ≤ … ≤ ⊤`. -/
inductive Lvl where
  | n : Nat → Lvl
  | top : Lvl
  deriving DecidableEq, Repr

namespace Lvl

def le : Lvl → Lvl → Prop
  | n a, n b => a ≤ b
  | _, top => True
  | top, n _ => False

instance : LE Lvl := ⟨le⟩

instance (x y : Lvl) : Decidable (x ≤ y) :=
  match x, y with
  | n a, n b => inferInstanceAs (Decidable (a ≤ b))
  | n _, top => isTrue trivial
  | top, top => isTrue trivial
  | top, n _ => isFalse (fun h => h)

def join : Lvl → Lvl → Lvl
  | n a, n b => n (max a b)
  | _, _ => top

theorem le_refl' : ∀ x : Lvl, le x x
  | n a => Nat.le_refl a
  | top => trivial

theorem le_trans' : ∀ x y z : Lvl, le x y → le y z → le x z := by
  intro x y z h₁ h₂
  cases x <;> cases y <;> cases z <;> simp only [le] at h₁ h₂ ⊢ <;> first | trivial | omega | contradiction

theorem le_antisymm' : ∀ x y : Lvl, le x y → le y x → x = y := by
  intro x y h₁ h₂
  cases x <;> cases y <;> simp only [le] at h₁ h₂ ⊢ <;> first | trivial | (congr 1; omega) | contradiction

theorem le_join_left' : ∀ x y : Lvl, le x (join x y) := by
  intro x y; cases x <;> cases y <;> simp only [le, join] <;> first | trivial | omega

theorem le_join_right' : ∀ x y : Lvl, le y (join x y) := by
  intro x y; cases x <;> cases y <;> simp only [le, join] <;> first | trivial | omega

theorem join_le' : ∀ x y z : Lvl, le x z → le y z → le (join x y) z := by
  intro x y z h₁ h₂
  cases x <;> cases y <;> cases z <;> simp only [le, join] at h₁ h₂ ⊢ <;> first | trivial | omega | contradiction

theorem le_top' : ∀ x : Lvl, le x top := fun x => by cases x <;> trivial

theorem bot_le' : ∀ x : Lvl, le (n 0) x := fun x => by cases x <;> simp only [le] <;> first | trivial | omega

instance : Lattice Lvl where
  le_refl := le_refl'
  le_trans := le_trans'
  le_antisymm := le_antisymm'
  top := top
  bot := n 0
  join := join
  le_top := le_top'
  bot_le := bot_le'
  le_join_left := le_join_left'
  le_join_right := le_join_right'
  join_le := join_le'

end Lvl

open Lvl

theorem join_mono {α : Type} [Lattice α] {x x' y y' : α} (hx : x ≤ x') (hy : y ≤ y') : x ⊔ y ≤ x' ⊔ y' :=
  join_le (le_trans hx (le_join_left _ _)) (le_trans hy (le_join_right _ _))

/-- The continuation of call `1`. -/
def k₁ (r : Lvl × Lvl) : Prog Nat Lvl Lvl (Lvl × Lvl) := .ret (r.1 ⊔ r.2, r.2 ⊔ Lvl.n 2)

def prog : Nat → Lvl → Prog Nat Lvl Lvl (Lvl × Lvl)
  | 0, h => .call 1 (h ⊔ Lvl.n 1) .ret
  | _, h => .call 1 h k₁

theorem k₁_mono (p p' : Dom Nat Lvl Lvl) {r r' : Lvl × Lvl} (h : r ≤ r') : (k₁ r).run p ≤ (k₁ r').run p' :=
  ⟨join_mono h.1 h.2, join_mono h.2 (le_refl _)⟩

def lang : Language Nat Lvl Lvl where
  prog := prog
  mono := by
    intro p p' hp a h
    cases a with
    | zero => exact hp 1 _
    | succ a => exact k₁_mono p p' (hp 1 h)
  heapMono := by
    intro p hp a h h' hle
    cases a with
    | zero => exact hp 1 _ _ (join_mono hle (le_refl _))
    | succ a => exact k₁_mono p p (hp 1 h h' hle)

def config : Config Lvl Lvl := ⟨UpperBound.join Lvl, UpperBound.join Lvl⟩

/-- The cache entries of the calls `0` and `1` and the global heap computed by the algorithm. -/
def result : Option (Option Lvl × Option Lvl × Lvl × Nat) :=
  (solve lang config 20 (init 0 (Lvl.n 0))).map fun t => (t.cache 0, t.cache 1, t.heap, t.calls.length)

-- The algorithm terminates; both calls are analyzed with the global heap 2, and return 2.
/-- info: some (some (MF.Example.Lvl.n 2), some (MF.Example.Lvl.n 2), MF.Example.Lvl.n 2, 2) -/
#guard_msgs in
#eval result

/-- The result is sound (by `solve_sound`) whenever the algorithm returns. -/
theorem result_sound (t : State Nat Lvl Lvl) (h : solve lang config 20 (init 0 (Lvl.n 0)) = some t) :
    lang.interp.eval (embed t.cache t.heap) ≤ embed t.cache t.heap :=
  (solve_sound lang config 20 0 (Lvl.n 0) t h).1

end MF.Example

/-! The main theorems only use the standard axioms `propext` and `Quot.sound` (function extensionality), not choice. -/
/-- info: 'MF.solve_sound' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms MF.solve_sound

/-- info: 'MF.round_sound' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms MF.round_sound

/-- info: 'MF.postfixpoint_sound' does not depend on any axioms -/
#guard_msgs in
#print axioms MF.postfixpoint_sound
