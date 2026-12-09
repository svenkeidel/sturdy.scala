import MonotoneFixpoint.Iteration

/-!
# Rounds with a global state and a fixpoint cache that is kept across rounds

The constant analysis of `sturdy-jvm-bytecode` analyzes the program in rounds with a global heap that only grows
(`AbstractInterpreter.inRounds`, see `MonotoneState.lean` for why the final round is sound). With
`Opts.cacheAcrossRounds`, the rounds share the fixpoint cache: the computation of every fixpoint node records which
parts of the global state it read (`ReadTracker`), including the reads of the computations it contains and of the
cache entries it reuses, and at the end of a round, `StackedStates.invalidateReads` removes the cache entries that are
not stable or that read a part of the global state that changed in the round. All other entries answer requests of the
next round.

This file models the rounds with the algorithm of `Iteration.lean`, which runs every round in the global state of the
round and records the reads of every cache entry, and proves:

* **`stableOK_startNextRound`**: the entries that `startNextRound` keeps are justified in the global state of the next
  round (`StableOK`): they only read parts of the global state that did not change (`justifiedRelR_transfer`).
* **`rounds_sound`**: if the rounds return a result, it over-approximates the collecting semantics of the initial call
  for the abstract interpreter in the final global state, and the final global state is a fixpoint of the rounds (the
  final round changes nothing). Each round may start with the entries kept from the previous rounds, and the strategy,
  stack widening, widening operator and stability rule (`Stability.perFrame`) are arbitrary.
* **`roundsEarly_sound`**: the rounds may end without a confirming round, as soon as a round read no part of the global
  state that changed in the round (`Opts.endWithoutConfirmingRound`): the final round is then a round in the final
  global state (`run_congr`) that changes nothing.

The soundness of the abstract interpreter in the final global state with respect to the program is the subject of
`MonotoneState.lean` (`round_sound`): the final round is a fixpoint computation for the abstract interpreter
specialized to the final global state, which is sound because it is monotone in the heap and the final round writes
nothing new.

## The global state grows during a round

The model runs every round in a fixed global state. In `sturdy.scala`, the global heap grows *during* a round: a read
sees the heap at the time of the read, which lies between the heap at the start and at the end of the round, and
`inRounds` compares the heap at the start and at the end of the round (`changed`). `runsRT_unchanged` shows that this
suffices: a computation whose reads see any values between the start and the end of the round (`RunsRT`) is a
computation in the global state at the end of the round, if the parts it read are the same at the start and at the end.
So every entry that `invalidateReads` keeps is an entry of a computation in the global state at the end of the round,
as the model assumes. The same argument covers `roundsEarly`, which needs that every read of the final round saw the value at the
end of the round: the read case of `runsRT_unchanged` only uses that the value read is the value at the end
(`ReadTracker.dirty` records whether some read saw a value that a later write of the round grew).

This needs that the global state at the start of a round is the global state at the end of the previous round, and
that it only grows. It holds for the global heap. It does not hold for the global class initialization state and
static field table of `Opts.globalClassState` (change 7), which are reset to empty at the start of every round
(`resetRound`) and rebuilt in the round: a read early in a round can see a value that later writes of the same round
grow, also in the final round, and comparing the tables at the end of two rounds does not detect it.
-/

set_option linter.unusedVariables false
set_option linter.unusedSectionVars false

namespace MF

/-! ## Reads of a global state that grows during a round -/

namespace RComp
variable {A B K V R : Type}

/-- `RunsRT g₀ g₁ Rd ans P r`: the computation `P` yields `r` when each request `a` is answered with some `b` such that
`ans a b` and each read of a part `x` sees some value between `g₀ x` and `g₁ x` (the global state at the start and at
the end of a round), reading only the parts `Rd`. -/
inductive RunsRT [Poset V] (g₀ g₁ : K → V) (Rd : List K) (ans : A → B → Prop) : RComp A B K V R → R → Prop where
  | ret (r : R) : RunsRT g₀ g₁ Rd ans (.ret r) r
  | call (a : A) (k : B → RComp A B K V R) (b : B) (r : R) :
      ans a b → RunsRT g₀ g₁ Rd ans (k b) r → RunsRT g₀ g₁ Rd ans (.call a k) r
  | read (x : K) (k : V → RComp A B K V R) (v : V) (r : R) :
      x ∈ Rd → g₀ x ≤ v → v ≤ g₁ x → RunsRT g₀ g₁ Rd ans (k v) r → RunsRT g₀ g₁ Rd ans (.read x k) r

/-- A computation in a global state that grows during the round is a computation in the global state at the end of
the round, if the parts that it reads are the same at the start and at the end of the round. -/
theorem runsRT_unchanged [Poset V] {g₀ g₁ : K → V} {Rd : List K} {ans : A → B → Prop} {P : RComp A B K V R} {r : R}
    (hr : RunsRT g₀ g₁ Rd ans P r) (hun : ∀ x, x ∈ Rd → g₀ x = g₁ x) : RunsR g₁ Rd ans P r := by
  induction hr with
  | ret r => exact .ret r
  | call a k b r hab _ ih => exact .call a k b r hab ih
  | read x k v r hx h₀ h₁ _ ih =>
    have hv : v = g₁ x := le_antisymm h₁ (hun x hx ▸ h₀)
    exact .read x k r hx (hv ▸ ih)

end RComp

namespace Rounds
open Iter

variable {A B K V W : Type} [Poset A] [Lattice B] [DecidableEq A] [∀ x y : B, Decidable (x ≤ y)] [DecidableEq K]

/-- Keeps a cache entry if it is stable and read no part of the global state that changed
(`StackedStates.invalidateReads`). -/
def keep (changed : List K) : Option (Bool × B × List K) → Option (Bool × B × List K)
  | some (st, b, rd) => if st && !rd.any (fun x => decide (x ∈ changed)) then some (true, b, rd) else none
  | none => none

/-- The cache at the start of the next round (`AbstractInterpreter.Instance.startNextRound`). -/
def startNextRound (changed : List K) (q : A → Option (Bool × B × List K)) : A → Option (Bool × B × List K) :=
  fun a => keep changed (q a)

/-- **The entries that are kept are justified in the next round.** If the stable entries of the cache are justified
in the global state `g`, and `changed` contains every part of the global state in which `g` and `g'` differ (every part not in `changed` is the same), then the
entries that `startNextRound` keeps are justified in `g'`. -/
theorem stableOK_startNextRound (P : A → RComp A B K V B) {g g' : K → V} {changed : List K}
    (hch : ∀ x, x ∉ changed → g x = g' x) {q : A → Option (Bool × B × List K)} (hq : StableOK P g q) :
    StableOK P g' (startNextRound changed q) := by
  intro a b rd h
  unfold startNextRound keep at h
  split at h
  · rename_i st b' rd' hqa
    split at h
    · rename_i hc
      simp only [Option.some.injEq, Prod.mk.injEq] at h
      obtain ⟨-, rfl, rfl⟩ := h
      simp only [Bool.and_eq_true, Bool.not_eq_true', List.any_eq_false, decide_eq_true_eq] at hc
      obtain ⟨rfl, hnot⟩ := hc
      obtain ⟨J, hJ, hcov⟩ := hq a _ _ hqa
      exact ⟨J, justifiedRelR_transfer (fun x hx => hch x (hnot x hx)) hJ, hcov⟩
    · contradiction
  · contradiction

/-- The configuration of the rounds. -/
structure Config (A B K V W : Type) [Poset A] [Lattice B] where
  /-- The fixpoint algorithm of every round. -/
  iter : Iter.Config A B W
  /-- The global state after a round (the writes of the round, joined into the global state). -/
  next : (K → V) → Iter.State A B K W → (K → V)
  /-- The parts of the global state that differ between two global states (`changed` in `inRounds`). -/
  changed : (K → V) → (K → V) → List K
  changed_ok : ∀ g g' x, x ∉ changed g g' → g x = g' x

/-- Analyzes call `a₀` in rounds (`AbstractInterpreter.inRoundsWithCache`), starting in the global state `g` with the
cache `q`, with fuel `n` per round and at most `m` rounds: every round runs the fixpoint algorithm in the global state
of the round; if the round changed the global state, the next round starts with the entries of the cache that are
stable and did not read a part of the global state that changed. Returns the result and the global state of the final
round. -/
def rounds (rc : Config A B K V W) (P : A → RComp A B K V B) (n : Nat) (w : W) (a₀ : A) :
    Nat → (K → V) → (A → Option (Bool × B × List K)) → Option (B × (K → V))
  | 0, _, _ => none
  | m + 1, g, q =>
    match run rc.iter P g n w q a₀ with
    | none => none
    | some (b, s) =>
      let ch := rc.changed g (rc.next g s)
      if ch.isEmpty then some (b, g) else rounds rc P n w a₀ m (rc.next g s) (startNextRound ch s.cache)

/-- **Soundness of the rounds with a cache that is kept across rounds.** If the rounds return a result, it
over-approximates the collecting semantics of the initial call for the abstract interpreter in the final global state
`g`, and `g` is a fixpoint of the rounds. -/
theorem rounds_sound {C : Type} [CompleteLattice C] (rc : Config A B K V W) (P : A → RComp A B K V B)
    (S : (K → V) → Semantics A B C) (hprog : ∀ g a, (P a).resolve g = (S g).prog a) (n : Nat) (w : W) (a₀ : A) :
    ∀ m g q b gf, StableOK P g q → rounds rc P n w a₀ m g q = some (b, gf) →
      lfp (S gf).eval a₀ ≤ (S gf).γ b ∧ ∃ s : Iter.State A B K W, ∀ x, rc.next gf s x = gf x
  | 0, _, _, _, _, _, h => by simp [rounds] at h
  | m + 1, g, q, b, gf, hq, h => by
    simp only [rounds] at h
    split at h
    · contradiction
    · rename_i b' s hrun
      split at h
      · rename_i hempty
        simp only [Option.some.injEq, Prod.mk.injEq] at h
        obtain ⟨rfl, rfl⟩ := h
        refine ⟨run_sound P g rc.iter (S g) (hprog g) hq hrun, s, fun x => ?_⟩
        simp only [List.isEmpty_iff] at hempty
        exact (rc.changed_ok g (rc.next g s) x (by rw [hempty]; exact List.not_mem_nil)).symm
      · have hs := (run_ok P g rc.iter hq hrun).2
        exact rounds_sound rc P S hprog n w a₀ m _ _ b gf
          (stableOK_startNextRound P (rc.changed_ok g (rc.next g s)) hs) h

/-- The rounds start with an empty cache. -/
def solve (rc : Config A B K V W) (P : A → RComp A B K V B) (n m : Nat) (w : W) (a₀ : A) (g₀ : K → V) :
    Option (B × (K → V)) :=
  rounds rc P n w a₀ m g₀ (fun _ => none)

theorem solve_sound {C : Type} [CompleteLattice C] (rc : Config A B K V W) (P : A → RComp A B K V B)
    (S : (K → V) → Semantics A B C) (hprog : ∀ g a, (P a).resolve g = (S g).prog a) {n m : Nat} {w : W} {a₀ : A}
    {g₀ : K → V} {b : B} {gf : K → V} (h : solve rc P n m w a₀ g₀ = some (b, gf)) :
    lfp (S gf).eval a₀ ≤ (S gf).γ b ∧ ∃ s : Iter.State A B K W, ∀ x, rc.next gf s x = gf x :=
  rounds_sound rc P S hprog n w a₀ m g₀ _ b gf (fun _ _ _ h => by simp at h) h

/-! ## Ending the rounds without a confirming round

`rounds` ends when a round changes nothing: the final round only confirms the global state of the round before it.
`roundsEarly` (`AbstractInterpreter.inRoundsWithCache` with `Opts.endWithoutConfirmingRound`) ends as soon as no part
of the global state that the round read changed in the round: the round read no value that a write of the same round
grew (in `sturdy.scala`, where the global state grows during the round, `ReadTracker` marks the round *dirty* when a
write grows a part that the round already read). Then the round is a round in the global state at its end
(`run_congr`), and that round changes nothing if joining the writes of a round twice is joining them once
(`next_idem`): it is the confirming round, which therefore need not run. -/

/-- The cache at the start of the next round: with `cache` (`Opts.cacheAcrossRounds`) the entries that
`startNextRound` keeps, otherwise none (`AbstractInterpreter.inRounds` without the option, which analyzes every round
in a new instance). -/
def nextCache (cache : Bool) (changed : List K) (q : A → Option (Bool × B × List K)) : A → Option (Bool × B × List K) :=
  if cache then startNextRound changed q else fun _ => none

theorem stableOK_nextCache (P : A → RComp A B K V B) {g g' : K → V} {changed : List K}
    (hch : ∀ x, x ∉ changed → g x = g' x) (cache : Bool) {q : A → Option (Bool × B × List K)} (hq : StableOK P g q) :
    StableOK P g' (nextCache cache changed q) := by
  cases cache
  · intro a b rd h; simp [nextCache] at h
  · exact stableOK_startNextRound P hch hq

/-- Analyzes call `a₀` in rounds, as `rounds`, but ends with the global state after the round as soon as the round
read no part of the global state that changed in the round. With `cache`, the rounds share the cache as in `rounds`;
without, every round starts with an empty cache. -/
def roundsEarly (rc : Config A B K V W) (P : A → RComp A B K V B) (cache : Bool) (n : Nat) (w : W) (a₀ : A) :
    Nat → (K → V) → (A → Option (Bool × B × List K)) → Option (B × (K → V))
  | 0, _, _ => none
  | m + 1, g, q =>
    match run rc.iter P g n w q a₀ with
    | none => none
    | some (b, s) =>
      let ch := rc.changed g (rc.next g s)
      if s.reads.any (fun x => decide (x ∈ ch)) then roundsEarly rc P cache n w a₀ m (rc.next g s) (nextCache cache ch s.cache)
      else some (b, rc.next g s)

/-- **Soundness of ending without a confirming round.** If `roundsEarly` returns a result, it over-approximates the
collecting semantics of the initial call for the abstract interpreter in the final global state `gf`, and the final
round is a round of the algorithm in `gf` (it starts with a cache whose kept entries are justified in its global state
and returns the same result) that changes nothing, provided that joining the writes of a round into the global state
twice is joining them once. -/
theorem roundsEarly_sound {C : Type} [CompleteLattice C] (rc : Config A B K V W) (P : A → RComp A B K V B)
    (S : (K → V) → Semantics A B C) (hprog : ∀ g a, (P a).resolve g = (S g).prog a)
    (next_idem : ∀ g s x, rc.next (rc.next g s) s x = rc.next g s x) (cache : Bool) (n : Nat) (w : W) (a₀ : A) :
    ∀ m g q b gf, StableOK P g q → roundsEarly rc P cache n w a₀ m g q = some (b, gf) →
      lfp (S gf).eval a₀ ≤ (S gf).γ b ∧
      ∃ g q s, StableOK P g q ∧ run rc.iter P gf n w q a₀ = some (b, s) ∧ (∀ x, x ∈ s.reads → g x = gf x) ∧
        ∀ x, rc.next gf s x = gf x
  | 0, _, _, _, _, _, h => by simp [roundsEarly] at h
  | m + 1, g, q, b, gf, hq, h => by
    simp only [roundsEarly] at h
    split at h
    · contradiction
    · rename_i b' s hrun
      split at h
      · have hs := (run_ok P g rc.iter hq hrun).2
        exact roundsEarly_sound rc P S hprog next_idem cache n w a₀ m _ _ b gf
          (stableOK_nextCache P (rc.changed_ok g (rc.next g s)) cache hs) h
      · rename_i hnone
        simp only [Option.some.injEq, Prod.mk.injEq] at h
        obtain ⟨rfl, rfl⟩ := h
        simp only [List.any_eq_true, decide_eq_true_eq, not_exists, not_and] at hnone
        have hag : ∀ x, x ∈ s.reads → g x = rc.next g s x := fun x hx => rc.changed_ok _ _ x (hnone x hx)
        obtain ⟨⟨J, hJ, hcov⟩, _⟩ := run_ok P g rc.iter hq hrun
        refine ⟨justified_sound (S _) (justified_of_justifiedRelR (S _) (hprog _) (justifiedRelR_transfer hag hJ)) hcov,
          g, q, s, hq, run_congr rc.iter P g _ hrun hag, hag, next_idem g s⟩

/-- `roundsEarly`, starting with an empty cache. -/
def solveEarly (rc : Config A B K V W) (P : A → RComp A B K V B) (cache : Bool) (n m : Nat) (w : W) (a₀ : A)
    (g₀ : K → V) : Option (B × (K → V)) :=
  roundsEarly rc P cache n w a₀ m g₀ (fun _ => none)

theorem solveEarly_sound {C : Type} [CompleteLattice C] (rc : Config A B K V W) (P : A → RComp A B K V B)
    (S : (K → V) → Semantics A B C) (hprog : ∀ g a, (P a).resolve g = (S g).prog a)
    (next_idem : ∀ g s x, rc.next (rc.next g s) s x = rc.next g s x) {cache : Bool} {n m : Nat} {w : W} {a₀ : A}
    {g₀ : K → V} {b : B} {gf : K → V} (h : solveEarly rc P cache n m w a₀ g₀ = some (b, gf)) :
    lfp (S gf).eval a₀ ≤ (S gf).γ b :=
  (roundsEarly_sound rc P S hprog next_idem cache n w a₀ m g₀ _ b gf (fun _ _ _ h => by simp at h) h).1

end Rounds

/-- info: 'MF.Rounds.rounds_sound' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms MF.Rounds.rounds_sound

/-- info: 'MF.Rounds.solve_sound' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms MF.Rounds.solve_sound

/-- info: 'MF.Rounds.roundsEarly_sound' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms MF.Rounds.roundsEarly_sound

/-- info: 'MF.Rounds.solveEarly_sound' depends on axioms: [propext, Quot.sound] -/
#guard_msgs in
#print axioms MF.Rounds.solveEarly_sound

end MF
