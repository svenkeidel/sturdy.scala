import MonotoneFixpoint.StackedFrames
import MonotoneFixpoint.IterationExample

/-!
# Examples of `StackedFrames`

The programs of `IterationExample.lean` over the chain `0 ≤ 1 ≤ 2 ≤ … ≤ ⊤`, whose calls are levels of the chain (the
in-state), run with the model of `StackedFrames` and the three iteration strategies.
-/

set_option linter.unusedVariables false

namespace MF.StackedFramesExample

open MF.Example
open MF.IterationExample (capChain chain)
open MF.Iter (Strategy innermost outermost topmost)

/-- All calls belong to the same frame (one node, no context): the in-cache grows with the in-states. -/
def config (st : Strategy) (onlyWrite : Bool) : Frames.Config Lvl Lvl Unit :=
  { strategy := st, key := fun _ => (), widenIn := UpperBound.join Lvl, widenB := UpperBound.join Lvl,
    readPriorOutput := true, onlyWriteInCacheWhenRecurrent := onlyWrite }

def solve (c : Frames.Config Lvl Lvl Unit) (P : Lvl → Comp Lvl Lvl Lvl) (n : Nat) (a : Lvl) : Option Lvl :=
  (Frames.run c P n a).map Prod.fst

-- Call `n k` calls `n (min (k + 1) 5)`: the in-cache grows to `5`, where the call recurs.
/-- info: (some (MF.Example.Lvl.n 1),
 some (MF.Example.Lvl.n 1),
 some (MF.Example.Lvl.n 1),
 some (MF.Example.Lvl.n 1),
 some (MF.Example.Lvl.n 1),
 some (MF.Example.Lvl.n 1)) -/
#guard_msgs in
#eval (solve (config innermost true) capChain 100 (.n 0), solve (config outermost true) capChain 100 (.n 0),
  solve (config topmost true) capChain 100 (.n 0), solve (config innermost false) capChain 100 (.n 0),
  solve (config outermost false) capChain 100 (.n 0), solve (config topmost false) capChain 100 (.n 0))

-- Call `n k` calls `n (k + 1)`: the in-cache is widened to `⊤`, where the call recurs.
def widenTop : UpperBound Lvl := ⟨fun x y => if y ≤ x then x else .top, fun x y => by
    dsimp only; split
    · exact le_refl x
    · exact Lattice.le_top x,
  fun x y => by
    dsimp only; split
    · assumption
    · exact Lattice.le_top y⟩

def topConfig (st : Strategy) : Frames.Config Lvl Lvl Unit :=
  { config st false with widenIn := widenTop }

/-- info: (some (MF.Example.Lvl.n 1), some (MF.Example.Lvl.n 1), some (MF.Example.Lvl.n 1)) -/
#guard_msgs in
#eval (solve (topConfig innermost) chain 100 (.n 0), solve (topConfig outermost) chain 100 (.n 0),
  solve (topConfig topmost) chain 100 (.n 0))

/-- Whatever the collecting semantics, the results are sound (`run_sound`). -/
theorem capChain_sound {C : Type} [CompleteLattice C] (S : Semantics Lvl Lvl C) (hS : S.prog = capChain)
    (st : Strategy) (onlyWrite : Bool) (b : Lvl) (h : solve (config st onlyWrite) capChain 100 (.n 0) = some b) :
    lfp S.eval (.n 0) ≤ S.γ b := by
  unfold solve at h
  cases hr : Frames.run (config st onlyWrite) capChain 100 (.n 0) with
  | none => rw [hr] at h; exact nomatch h
  | some bs =>
    rw [hr] at h
    simp only [Option.map_some', Option.some.injEq] at h
    subst h
    exact Frames.run_sound S (config st onlyWrite) (hS ▸ hr)

end MF.StackedFramesExample

/-- info: 'MF.Frames.run_sound' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms MF.Frames.run_sound

/-- info: 'MF.Frames.innermost_sound' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms MF.Frames.innermost_sound

/-- info: 'MF.Frames.topmost_sound' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms MF.Frames.topmost_sound
