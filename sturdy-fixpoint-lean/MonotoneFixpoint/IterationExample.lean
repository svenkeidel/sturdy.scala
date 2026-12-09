import MonotoneFixpoint.Iteration
import MonotoneFixpoint.Example

/-!
# Examples of the iteration strategies

Two small programs over the chain `0 ≤ 1 ≤ 2 ≤ … ≤ ⊤` of `Example.lean`, run with the three iteration strategies.
-/

set_option linter.unusedVariables false

namespace MF.IterationExample

open MF.Example
open MF.Iter (Strategy StackWidening Stability Restart innermost outermost topmost)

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

def config (st : Strategy) (sb : Stability Call := Stability.perFrame) : Iter.Config Call Lvl Unit :=
  { strategy := st, stackWiden := StackWidening.none, widenB := UpperBound.join Lvl, stability := sb }

/-- The programs, without reads of a global state. -/
def rprog : Call → RComp Call Lvl Unit Unit Lvl := fun a => RComp.ofComp (prog a)

/-- Runs the algorithm without a global state. -/
def solve (c : Iter.Config Call Lvl Unit) (n : Nat) (a : Call) : Option Lvl := Iter.solve c rprog (fun _ => ()) n () a

/-- info: (some (MF.Example.Lvl.n 3), some (MF.Example.Lvl.n 3), some (MF.Example.Lvl.n 3)) -/
#guard_msgs in
#eval (solve (config innermost) 100 ⟨0⟩, solve (config outermost) 100 ⟨0⟩, solve (config topmost) 100 ⟨0⟩)

-- the same results if entries only become stable when no recurrent call is left on the stack
/-- info: (some (MF.Example.Lvl.n 3), some (MF.Example.Lvl.n 3), some (MF.Example.Lvl.n 3)) -/
#guard_msgs in
#eval (solve (config innermost Stability.global) 100 ⟨0⟩, solve (config outermost Stability.global) 100 ⟨0⟩,
  solve (config topmost Stability.global) 100 ⟨0⟩)

/-- Whatever the collecting semantics, the results are sound (`solve_sound`). -/
theorem prog_sound {C : Type} [CompleteLattice C] (S : Semantics Call Lvl C) (hS : S.prog = prog) (st : Strategy)
    (sb : Stability Call) (b : Lvl) (h : solve (config st sb) 100 ⟨0⟩ = some b) : lfp S.eval ⟨0⟩ ≤ S.γ b :=
  Iter.solve_sound rprog (fun _ => ()) (config st sb) S (fun a => by rw [hS]; exact RComp.resolve_ofComp _ _)
    100 () ⟨0⟩ b h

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

def chainConfig (st : Strategy) (sw : StackWidening Lvl Unit) : Iter.Config Lvl Lvl Unit :=
  { strategy := st, stackWiden := sw, widenB := UpperBound.join Lvl, stability := Stability.perFrame }

def solveChain (c : Iter.Config Lvl Lvl Unit) (a : Lvl) : Option Lvl :=
  Iter.solve c (fun a => (RComp.ofComp (chain a) : RComp Lvl Lvl Unit Unit Lvl)) (fun _ => ()) 100 () a

-- Without stack widening, the algorithm runs out of fuel; with stack widening, it terminates.
/-- info: (none, some (MF.Example.Lvl.n 1), some (MF.Example.Lvl.n 1), some (MF.Example.Lvl.n 1)) -/
#guard_msgs in
#eval (solveChain (chainConfig innermost StackWidening.none) (.n 0),
  solveChain (chainConfig innermost widenTop) (.n 0),
  solveChain (chainConfig outermost widenTop) (.n 0),
  solveChain (chainConfig topmost widenTop) (.n 0))

/-! ## Restarts (`Opts.restartFrames`)

Call `n k` calls `n (k + 1)` up to `n 5`, like a recursive method whose in-state grows with every recursive call
(e.g., the receiver of `BaseTree.toStringTree` in the constant analysis, which grows by one class per level). Without
stack widening, the recursion unfolds six frames deep. With restarts, a call that the frame on the stack does not
cover restarts that frame with the join of both calls, and there is only ever one frame on the stack. -/

def capSucc : Lvl → Lvl
  | .n k => .n (min (k + 1) 5)
  | .top => .top

def capChain : Lvl → Comp Lvl Lvl Lvl := fun a => .call (capSucc a) fun b => .ret (b ⊔ .n 1)

/-- All calls belong to the same method: a call that the frame on top of the stack does not cover restarts it. -/
def restartTop : Restart Lvl where
  target S a := match S with
    | t :: _ => if a ≤ t then none else some t
    | [] => none
  join t a := t ⊔ a
  le t a := le_join_left t a
  target_mem S a t h := by
    cases S with
    | nil => exact nomatch h
    | cons t' _ =>
      simp only at h
      split at h
      · exact nomatch h
      · cases h; exact List.mem_cons_self

def restartConfig (st : Strategy) (r : Restart Lvl) : Iter.Config Lvl Lvl Unit :=
  { strategy := st, stackWiden := StackWidening.none, widenB := UpperBound.join Lvl, stability := Stability.perFrame,
    restart := r }

def solveCapChain (c : Iter.Config Lvl Lvl Unit) (n : Nat) (a : Lvl) : Option Lvl :=
  Iter.solve c (fun a => (RComp.ofComp (capChain a) : RComp Lvl Lvl Unit Unit Lvl)) (fun _ => ()) n () a

-- The same results with and without restarts, for the three strategies.
/-- info: (some (MF.Example.Lvl.n 1), some (MF.Example.Lvl.n 1), some (MF.Example.Lvl.n 1), some (MF.Example.Lvl.n 1)) -/
#guard_msgs in
#eval (solveCapChain (restartConfig innermost Restart.none) 100 (.n 0),
  solveCapChain (restartConfig innermost restartTop) 100 (.n 0),
  solveCapChain (restartConfig outermost restartTop) 100 (.n 0),
  solveCapChain (restartConfig topmost restartTop) 100 (.n 0))

/-- Restarts are sound (`solve_sound`). -/
theorem capChain_sound {C : Type} [CompleteLattice C] (S : Semantics Lvl Lvl C) (hS : S.prog = capChain)
    (st : Strategy) (b : Lvl) (h : solveCapChain (restartConfig st restartTop) 100 (.n 0) = some b) :
    lfp S.eval (.n 0) ≤ S.γ b :=
  Iter.solve_sound (fun a => (RComp.ofComp (capChain a) : RComp Lvl Lvl Unit Unit Lvl)) (fun _ => ())
    (restartConfig st restartTop) S (fun a => by rw [hS]; exact RComp.resolve_ofComp _ _) 100 () (.n 0) b h

/-! ## Unstable entries and restarts (`storeIntermediateOutput`, `Opts.restartFrames`)

The pattern of `TemplateBuilder.process` in javacc: `process k` calls `processIf`, and then itself with a larger
in-state (the back edge of a loop whose head is the method entry); `processIf` calls `process 0`. The first analysis
of `processIf` answers its recurrent call of `process 0` with `⊥`, so its unstable entry depends on the frame of
`process 0`. The back edge restarts that frame with `process 1`. The entry of `processIf` is then removed
(`popUnstable`). A variant of `popUnstable` that keeps the entries of the restarted frame (only removing it from
their dependencies) returns `n 1` with `readUnstable` for all three strategies, below the least fixpoint `n 3`. -/

inductive PCall where
  | process (k : Lvl)
  | processIf
  deriving DecidableEq, Repr

def PCall.le : PCall → PCall → Prop
  | .process k, .process k' => k ≤ k'
  | .processIf, .processIf => True
  | _, _ => False

instance : Poset PCall where
  le := PCall.le
  le_refl a := by cases a <;> simp [PCall.le, le_refl]
  le_trans a b c h₁ h₂ := by
    cases a <;> cases b <;> cases c <;> simp_all [PCall.le] <;> exact le_trans h₁ h₂
  le_antisymm a b h₁ h₂ := by
    cases a <;> cases b <;> simp_all [PCall.le] <;> exact le_antisymm h₁ h₂

def isProcess : PCall → Bool
  | .process _ => true
  | .processIf => false

/-- A call of `process` that the frame of `process` on the stack does not cover restarts that frame. -/
def restartProcess : Restart PCall where
  target S a := match a, S.find? isProcess with
    | .process k, some (.process t) => if k ≤ t then none else some (.process t)
    | _, _ => none
  join t a := match t, a with
    | .process t, .process k => .process (t ⊔ k)
    | t, _ => t
  le t a := by
    cases t with
    | processIf => cases a <;> exact True.intro
    | process t =>
      cases a with
      | process k => exact (le_join_left t k : t ≤ t ⊔ k)
      | processIf => exact (le_refl t : t ≤ t)
  target_mem S a t h := by
    cases a with
    | processIf => exact nomatch h
    | process k =>
      split at h
      · rename_i t' hf
        split at h
        · exact nomatch h
        · cases h; exact List.mem_of_find?_eq_some hf
      · exact nomatch h

def pprog : PCall → Comp PCall Lvl Lvl
  | .process k => .call .processIf fun b => .call (.process (k ⊔ .n 1)) fun b' => .ret (b ⊔ b')
  | .processIf => .call (.process (.n 0)) fun b => .ret (inc b ⊔ .n 1)

def pconfig (st : Strategy) (ru : Bool) : Iter.Config PCall Lvl Unit :=
  { strategy := st, stackWiden := StackWidening.none, widenB := UpperBound.join Lvl, stability := Stability.perFrame,
    restart := restartProcess, readUnstable := ru }

def solveP (c : Iter.Config PCall Lvl Unit) (a : PCall) : Option Lvl :=
  Iter.solve c (fun a => (RComp.ofComp (pprog a) : RComp PCall Lvl Unit Unit Lvl)) (fun _ => ()) 200 () a

-- The same results with and without reading unstable entries, for the three strategies.
/--
info: [some (MF.Example.Lvl.n 3),
 some (MF.Example.Lvl.n 3),
 some (MF.Example.Lvl.n 3),
 some (MF.Example.Lvl.n 3),
 some (MF.Example.Lvl.n 3),
 some (MF.Example.Lvl.n 3)]
-/
#guard_msgs in
#eval [innermost, outermost, topmost].flatMap fun st =>
  [solveP (pconfig st false) (.process (.n 0)), solveP (pconfig st true) (.process (.n 0))]

/-- Reading unstable entries is sound (`solve_sound`). -/
theorem pprog_sound {C : Type} [CompleteLattice C] (S : Semantics PCall Lvl C) (hS : S.prog = pprog)
    (st : Strategy) (ru : Bool) (b : Lvl) (h : solveP (pconfig st ru) (.process (.n 0)) = some b) :
    lfp S.eval (.process (.n 0)) ≤ S.γ b :=
  Iter.solve_sound (fun a => (RComp.ofComp (pprog a) : RComp PCall Lvl Unit Unit Lvl)) (fun _ => ())
    (pconfig st ru) S (fun a => by rw [hS]; exact RComp.resolve_ofComp _ _) 200 () _ b h

end MF.IterationExample

/-- info: 'MF.Iter.solve_sound' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms MF.Iter.solve_sound

/-- info: 'MF.Iter.solve_isSome' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms MF.Iter.solve_isSome
