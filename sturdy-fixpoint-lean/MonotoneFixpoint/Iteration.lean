import MonotoneFixpoint.Justified
import MonotoneFixpoint.Algorithm

/-!
# The iteration strategies `innermost`, `outermost` and `topmost`

This file models the iteration strategies of `sturdy.fix.iter` (`Innermost.scala`, `Outermost.scala`,
`Topmost.scala`), together with the stack and cache that they use (`StackedStates.scala`) and stack widening
(`ContextualInStateWidening`, `φ_stackWiden`), as one executable algorithm, and proves it sound with respect to the
collecting semantics (`solve_sound`), as Theorems 5.7 and 5.8 of the paper state for `φ_innermost` and
`φ_outermost`.

The algorithm answers a request of a call `a₀` (`fixCall`) as follows:
1. it widens the call to `a ⊒ a₀`, depending on the stack (`StackWidening`);
2. if `a` is on the stack, the call is recurrent: it is added to the SCG (`corecurrentCalls`) and answered with its
   cache entry (`⊥` if there is none);
3. if `a` has a stable cache entry, it is answered with that entry (`readPriorOutput`);
4. otherwise `a` is analyzed in a new frame (`frame`): its program runs with `a` on the stack, and when the frame is
   popped (`popFrame`) and `a` recurred, the result is widened into the cache entry of `a`. The entry grows if the
   result is not below it. If nothing else on the stack recurred and nothing grew, the entry becomes stable
   (`markPermanentlyStable`). The strategy (`Strategy.again`) decides whether to analyze `a` again:
   `innermost` if its entry grew, `outermost` if something grew and no recurrent call is left on the stack (the head
   of an outermost SCG), `topmost` if something grew and the stack is empty.

## Soundness

`solve_sound`: for *every* strategy, stack widening and widening operator, if the algorithm returns a result, the
result over-approximates the collecting semantics of the initial call. The iteration order only affects precision and
performance, as the paper states. The proof follows the argument of Theorem 5.7: unstable results only occur within
SCGs, and they are not returned until the SCG has stabilized. Formally, every result comes with a certificate
(`Cert`): a set of results that is justified relative to the hypotheses that the recurrent calls on the stack (the SCG)
are answered correctly by their cache entries (`Hyp`). When a call is popped with a result below its cache entry, its
hypothesis is discharged (`discharge`); when the stack is empty, no hypotheses remain and `justified_sound` applies.
Results that grew and were not iterated on (`outermost` and `topmost` do not iterate on inner calls) carry no
certificate; they are marked by `looping`, and the strategy must iterate before the stack is empty. `solve` checks
this, and `solve_isSome` shows that the check succeeds for the three strategies.

## Relation to the Scala implementation

* Calls `A` and results `B` include the in- and out-states of the analysis (`Dom` and `state.In`, `Codom` and
  `state.Out`); restoring the analysis state before an iteration (`state.setAllState`) is implicit.
* The cache only answers requests with *stable* entries. `StackedStates` with `storeIntermediateOutput = true` (the
  default) also answers requests with unstable entries of earlier frames and invalidates them through dependency
  tracking; this is not modelled.
* Entries are marked stable whenever a recurrent call stabilizes without other recurrent calls on the stack; the Scala
  `Topmost` only marks entries of the topmost call stable.
* `looping` is saved and restored per frame, which makes the proof compositional. The Scala implementation uses a
  global flag `someComponentIsLooping`; for the three strategies, the flag is false whenever a frame starts that
  iterates, so the two should agree (argued informally, not proven).
* The algorithm takes fuel; termination (Theorem 2.1) is not formalized. Without stack widening, infinite call chains
  exhaust the fuel (`IterationExample.lean`).
-/

set_option linter.unusedVariables false
set_option linter.unusedSectionVars false

namespace MF
namespace Iter

/-- The state of the algorithm (`StackedStates` and the iteration strategies of `sturdy.fix.iter`). -/
structure State (A B W : Type) where
  /-- The calls whose analysis is in progress (`StackedStates.stack`). -/
  stack : List A
  /-- The cache of results of recurrent calls, with a stability flag (`StackedStates.outCache`). -/
  cache : A → Option (Bool × B)
  /-- The calls on the stack that recurred (`StackedStates.corecurrentCalls`, the SCG of the paper). -/
  scg : List A
  /-- Whether the current iteration produced a result that grew and was not iterated on
  (`someComponentIsLooping`). -/
  looping : Bool
  /-- The state of the stack widening (`ContextualInStateWidening`). -/
  wst : W

/-- A stack widening operator (`InStateWidening`, `∇_Stack`): replaces a call by an upper bound, depending on the
stack and its own state. -/
structure StackWidening (A W : Type) [Poset A] where
  widen : W → List A → A → A × W
  le : ∀ w S a, a ≤ (widen w S a).1

/-- No stack widening (`FiniteInStateWidening`). -/
def StackWidening.none {A : Type} [Poset A] : StackWidening A Unit := ⟨fun w _ a => (a, w), fun _ _ a => le_refl a⟩

/-- An iteration strategy decides, after the analysis of a call, whether to analyze it again, depending on whether
its cache entry grew, whether the iteration produced a result that grew (`looping`), whether no recurrent calls
remain on the stack (`scgEmpty`), and whether the stack is empty. -/
structure Strategy where
  again : (grown looping scgEmpty stackEmpty : Bool) → Bool

/-- `sturdy.fix.iter.innermost` (`φ_innermost`): iterate on a call whose cache entry grew. -/
def innermost : Strategy := ⟨fun grown _ _ _ => grown⟩
/-- `sturdy.fix.iter.outermost` (`φ_outermost`): iterate on the head of an outermost SCG, i.e., when something grew and
no recurrent calls remain on the stack. -/
def outermost : Strategy := ⟨fun _ looping scgEmpty _ => looping && scgEmpty⟩
/-- `sturdy.fix.iter.topmost` (`φ_topmost`): iterate on the topmost call. -/
def topmost : Strategy := ⟨fun _ looping _ stackEmpty => looping && stackEmpty⟩

/-- The configuration of the algorithm. -/
structure Config (A B W : Type) [Poset A] [Lattice B] where
  strategy : Strategy
  stackWiden : StackWidening A W
  /-- The widening operator of cache entries (`Widen[Codom]`, `widenOut`). -/
  widenB : UpperBound B

variable {A B W : Type} [Poset A] [Lattice B] [DecidableEq A] [∀ x y : B, Decidable (x ≤ y)]

/-- The value of a cache entry; missing entries are `⊥` (a `RecurrentCall` in Scala). -/
def entryVal : Option (Bool × B) → B
  | some (_, b) => b
  | none => ⊥

def setEntry (q : A → Option (Bool × B)) (a : A) (e : Bool × B) : A → Option (Bool × B) :=
  fun x => if x = a then some e else q x

/-- Runs the program of a call, answering its requests with `ans`. -/
def runBody (ans : A → State A B W → Option (B × State A B W)) :
    Comp A B B → State A B W → Option (B × State A B W)
  | .ret r, s => some (r, s)
  | .call a k, s =>
    match ans a s with
    | none => none
    | some (b, s') => runBody ans (k b) s'

/-- Pops the frame of call `a` with result `r` (`StackedStates.pop`): if `a` recurred, the result is widened into the
cache entry of `a`; the entry is marked stable if nothing else on the stack recurred and nothing grew. Returns the
result, whether the cache entry grew, and the new state. -/
def popFrame (c : Config A B W) (a : A) (r : B) (s : State A B W) : B × Bool × State A B W :=
  if a ∈ s.scg then
    let scg' := s.scg.filter (fun x => x ≠ a)
    match s.cache a with
    | some (_, e) =>
      if r ≤ e then
        (r, false, { s with scg := scg',
                            cache := if scg'.isEmpty && !s.looping then setEntry s.cache a (true, e) else s.cache })
      else
        (c.widenB.op e r, true,
          { s with scg := scg', cache := setEntry s.cache a (false, c.widenB.op e r), looping := true })
    | none => (r, true, { s with scg := scg', cache := setEntry s.cache a (false, r), looping := true })
  else (r, false, s)

mutual
/-- Answers a request of call `a₀` (`Innermost.apply`, `StackedStates.push`): widens the call; answers recurrent calls
with their cache entry and stable calls with their stable cache entry; analyzes all other calls in a new frame. -/
def fixCall (c : Config A B W) (prog : A → Comp A B B) : Nat → A → State A B W → Option (B × State A B W)
  | 0, _, _ => none
  | n + 1, a₀, s =>
    let aw := c.stackWiden.widen s.wst s.stack a₀
    let a := aw.1
    let s := { s with wst := aw.2 }
    if a ∈ s.stack then
      some (entryVal (s.cache a), { s with scg := if a ∈ s.scg then s.scg else a :: s.scg })
    else
      match s.cache a with
      | some (true, b) => some (b, s)
      | _ => frame c prog n a s

/-- Analyzes call `a` in a new frame, and again as long as the iteration strategy says so (`Innermost.step`). -/
def frame (c : Config A B W) (prog : A → Comp A B B) : Nat → A → State A B W → Option (B × State A B W)
  | 0, _, _ => none
  | n + 1, a, s =>
    match runBody (fixCall c prog n) (prog a) { s with stack := a :: s.stack, looping := false } with
    | none => none
    | some (r, s₁) =>
      let p := popFrame c a r s₁
      let s₂ := { p.2.2 with stack := s.stack }
      if c.strategy.again p.2.1 s₂.looping s₂.scg.isEmpty s.stack.isEmpty then
        frame c prog n a { s₂ with looping := s.looping }
      else
        some (p.1, { s₂ with looping := s.looping || s₂.looping })
end

/-- The initial state. -/
def init (w : W) : State A B W := ⟨[], fun _ => none, [], false, w⟩

/-- The fixpoint algorithm: analyzes call `a₀` with fuel `n`. Returns `none` if it runs out of fuel or if a result
that grew was not iterated on (which does not happen for the three strategies, see `solve_isSome`). -/
def solve (c : Config A B W) (prog : A → Comp A B B) (n : Nat) (w : W) (a₀ : A) : Option B :=
  match fixCall c prog n a₀ (init w) with
  | some (b, s) => if s.looping then none else some b
  | none => none

/-! ## Soundness -/

section Soundness
variable {C : Type} [CompleteLattice C] (S : Semantics A B C) (c : Config A B W)

/-- The hypotheses of a state: recurrent calls on the stack, answered with their cache entries. -/
def Hyp (s : State A B W) : A → B → Prop := fun a b => a ∈ s.scg ∧ b = entryVal (s.cache a)

/-- The invariant: recurrent calls are on the stack, and stable cache entries are justified. -/
structure Inv (s : State A B W) : Prop where
  scg : ∀ a, a ∈ s.scg → a ∈ s.stack
  stable : ∀ a b, s.cache a = some (true, b) → ∃ J, Justified S J ∧ Covered J a b

/-- The analysis of a call from state `s` to state `s'` leaves the stack and the cache entries of calls on the stack
unchanged, and only adds recurrent calls and changes. -/
structure Frame (s s' : State A B W) : Prop where
  stack : s'.stack = s.stack
  cache : ∀ d, d ∈ s.stack → s'.cache d = s.cache d
  scg : ∀ d, d ∈ s.scg → d ∈ s'.scg
  looping : s.looping = true → s'.looping = true

theorem Frame.refl (s : State A B W) : Frame s s := ⟨rfl, fun _ _ => rfl, fun _ h => h, id⟩

theorem Frame.trans {s₁ s₂ s₃ : State A B W} (h₁ : Frame s₁ s₂) (h₂ : Frame s₂ s₃) : Frame s₁ s₃ where
  stack := h₂.stack.trans h₁.stack
  cache d hd := (h₂.cache d (h₁.stack ▸ hd)).trans (h₁.cache d hd)
  scg d hd := h₂.scg d (h₁.scg d hd)
  looping h := h₂.looping (h₁.looping h)

theorem looping_false_of_frame {s s' : State A B W} (hf : Frame s s') (h : s'.looping = false) :
    s.looping = false := by
  cases e : s.looping
  · rfl
  · rw [hf.looping e] at h; exact absurd h (by decide)

theorem hyp_mono {s s' : State A B W} (hi : Inv S s) (hf : Frame s s') : ∀ a b, Hyp s a b → Hyp s' a b :=
  fun a b ⟨ha, hb⟩ => ⟨hf.scg a ha, by rw [hb, hf.cache a (hi.scg a ha)]⟩

/-- The certificate of a result `b` of a request `a`: if nothing grew without being iterated on, `b` is covered by a
set that is justified relative to the hypotheses. -/
def Cert (s' : State A B W) (a : A) (b : B) : Prop :=
  s'.looping = false → ∃ J, JustifiedRel S J (Hyp s') ∧ Covered (RUnion J (Hyp s')) a b

def CallOK (n : Nat) : Prop :=
  ∀ a₀ s b s', fixCall c S.prog n a₀ s = some (b, s') → Inv S s → Inv S s' ∧ Frame s s' ∧ Cert S s' a₀ b

def FrameOK (n : Nat) : Prop :=
  ∀ a s b s', frame c S.prog n a s = some (b, s') → Inv S s → a ∉ s.stack → Inv S s' ∧ Frame s s' ∧ Cert S s' a b

theorem runBody_ok {n : Nat} (hc : CallOK S c n) (P : Comp A B B) :
    ∀ s r s', runBody (fixCall c S.prog n) P s = some (r, s') → Inv S s → Inv S s' ∧ Frame s s' ∧
      (s'.looping = false → ∃ J, JustifiedRel S J (Hyp s') ∧ Comp.Runs (Covered (RUnion J (Hyp s'))) P r) := by
  induction P with
  | ret r =>
    intro s r' s' h hi
    simp only [runBody, Option.some.injEq, Prod.mk.injEq] at h
    obtain ⟨rfl, rfl⟩ := h
    exact ⟨hi, Frame.refl _, fun _ => ⟨REmpty, justifiedRel_empty _, .ret _⟩⟩
  | call a k ih =>
    intro s r s' h hi
    simp only [runBody] at h
    split at h
    · contradiction
    · rename_i b s₁ hcall
      obtain ⟨hi₁, hf₁, hc₁⟩ := hc a s b s₁ hcall hi
      obtain ⟨hi', hf', hc'⟩ := ih b s₁ r s' h hi₁
      refine ⟨hi', hf₁.trans hf', fun hl => ?_⟩
      obtain ⟨J₁, hJ₁, hcov₁⟩ := hc₁ (looping_false_of_frame hf' hl)
      obtain ⟨J₂, hJ₂, hruns⟩ := hc' hl
      have hm := hyp_mono S hi₁ hf'
      refine ⟨RUnion J₁ J₂, justifiedRel_union (justifiedRel_weaken hm hJ₁) hJ₂, ?_⟩
      apply Comp.Runs.call a k b r
      · exact covered_mono (fun x y h => h.elim (fun h => Or.inl (Or.inl h)) (fun h => Or.inr (hm x y h))) hcov₁
      · exact Comp.Runs.mono (fun _ _ => covered_mono (fun x y h => h.elim (fun h => Or.inl (Or.inr h)) Or.inr))
          hruns

theorem entryVal_setEntry_ne (q : A → Option (Bool × B)) {a x : A} (e : Bool × B) (h : x ≠ a) :
    setEntry q a e x = q x := by
  simp [setEntry, h]

/-- The result of popping a frame. -/
structure PopOK (a : A) (s₁ : State A B W) (p : B × Bool × State A B W) : Prop where
  stack : p.2.2.stack = s₁.stack
  scg : ∀ d, d ∈ p.2.2.scg ↔ d ∈ s₁.scg ∧ d ≠ a
  cache : ∀ d, d ≠ a → p.2.2.cache d = s₁.cache d
  looping : p.2.2.looping = (s₁.looping || p.2.1)
  stable : ∀ d b, p.2.2.cache d = some (true, b) → ∃ J, Justified S J ∧ Covered J d b
  cert : p.2.2.looping = false → ∃ J, JustifiedRel S J (Hyp p.2.2) ∧ Covered (RUnion J (Hyp p.2.2)) a p.1

theorem popFrame_ok {a : A} {r : B} {s₁ : State A B W} (hi : Inv S s₁)
    (hc : s₁.looping = false → ∃ J, JustifiedRel S J (Hyp s₁) ∧ Comp.Runs (Covered (RUnion J (Hyp s₁))) (S.prog a) r) :
    PopOK S a s₁ (popFrame c a r s₁) := by
  have stable_ne : ∀ (q : A → Option (Bool × B)) (e : Bool × B), e.1 = false ∨ (∃ J, Justified S J ∧ Covered J a e.2) →
      ∀ d b, setEntry q a e d = some (true, b) → q d = some (true, b) ∨ ∃ J, Justified S J ∧ Covered J d b := by
    intro q e he d b hd
    by_cases hda : d = a
    · subst hda
      have he' : e = (true, b) := by simpa [setEntry] using hd
      subst he'
      cases he with
      | inl h => exact absurd h (by simp)
      | inr h => exact Or.inr h
    · rw [entryVal_setEntry_ne q e hda] at hd; exact Or.inl hd
  by_cases hm : a ∈ s₁.scg
  · cases hca : s₁.cache a with
    | none =>
      simp only [popFrame, if_pos hm, hca]
      refine ⟨rfl, fun d => by simp, fun d hd => entryVal_setEntry_ne _ _ hd, by simp, ?_, fun h => nomatch h⟩
      intro d b hd
      cases stable_ne s₁.cache (false, r) (Or.inl rfl) d b hd with
      | inl h => exact hi.stable d b h
      | inr h => exact h
    | some e =>
      obtain ⟨st, e⟩ := e
      by_cases hre : r ≤ e
      · simp only [popFrame, if_pos hm, hca, if_pos hre]
        -- the certificate of the result, discharging the hypothesis `(a, e)`
        have key : s₁.looping = false → ∃ J, JustifiedRel S J (Hyp s₁) ∧ J a r ∧
            ∀ q : A → Option (Bool × B), (∀ d, d ≠ a → q d = s₁.cache d) →
              JustifiedRel S J (Hyp { s₁ with scg := s₁.scg.filter (fun x => x ≠ a), cache := q }) := by
          intro hl
          obtain ⟨J, hJ, hruns⟩ := hc hl
          refine ⟨RInsert J a r, justifiedRel_insert hJ hruns, rinsert_mem J a r, fun q hq => ?_⟩
          apply discharge (justifiedRel_insert hJ hruns) (d := a) (e := e)
          · intro x y ⟨hx, hy⟩
            by_cases hxa : x = a
            · subst hxa; right; exact ⟨rfl, by rw [hy, hca]; rfl⟩
            · left; exact ⟨by simp [hx, hxa], by rw [hy]; simp only; rw [hq x hxa]⟩
          · exact ⟨a, r, le_refl a, rinsert_mem J a r, hre⟩
        refine ⟨rfl, fun d => by simp, ?_, by simp, ?_, ?_⟩
        · intro d hd
          split
          · exact entryVal_setEntry_ne _ _ hd
          · rfl
        · intro d b hd
          split at hd
          · next hcond =>
            simp only [Bool.and_eq_true, Bool.not_eq_true'] at hcond
            obtain ⟨hempty, hl⟩ := hcond
            have hstab : ∃ J, Justified S J ∧ Covered J a e := by
              obtain ⟨J, _, hJa, hJ'⟩ := key hl
              refine ⟨J, ?_, ⟨a, r, le_refl a, hJa, hre⟩⟩
              have h2 := hJ' (setEntry s₁.cache a (true, e)) (fun d hd => entryVal_setEntry_ne _ _ hd)
              refine justifiedRel_weaken (fun x y hxy => ?_) h2
              obtain ⟨hx, _⟩ := hxy
              simp only [List.isEmpty_iff] at hempty
              rw [hempty] at hx
              exact nomatch hx
            cases stable_ne s₁.cache (true, e) (Or.inr hstab) d b hd with
            | inl h => exact hi.stable d b h
            | inr h => exact h
          · exact hi.stable d b hd
        · intro hl
          obtain ⟨J, _, hJa, hJ'⟩ := key hl
          refine ⟨J, hJ' _ ?_, covered_of_mem (Or.inl hJa)⟩
          intro d hd
          split
          · exact entryVal_setEntry_ne _ _ hd
          · rfl
      · simp only [popFrame, if_pos hm, hca, if_neg hre]
        refine ⟨rfl, fun d => by simp, fun d hd => entryVal_setEntry_ne _ _ hd, by simp, ?_, fun h => nomatch h⟩
        intro d b hd
        cases stable_ne s₁.cache (false, c.widenB.op e r) (Or.inl rfl) d b hd with
        | inl h => exact hi.stable d b h
        | inr h => exact h
  · simp only [popFrame, if_neg hm]
    refine ⟨rfl, fun d => ⟨fun h => ⟨h, fun e => hm (e ▸ h)⟩, fun h => h.1⟩, fun _ _ => rfl, by simp, hi.stable, ?_⟩
    intro hl
    obtain ⟨J, hJ, hruns⟩ := hc hl
    exact ⟨RInsert J a r, justifiedRel_insert hJ hruns, covered_of_mem (Or.inl (rinsert_mem J a r))⟩

theorem frame_succ {n : Nat} (hc : CallOK S c n) (hfr : FrameOK S c n) : FrameOK S c (n + 1) := by
  intro a s b s' h hi ha
  simp only [frame] at h
  split at h
  · contradiction
  · rename_i r s₁ hbody
    have hib : Inv S { s with stack := a :: s.stack, looping := false } :=
      ⟨fun d hd => List.mem_cons_of_mem a (hi.scg d hd), hi.stable⟩
    obtain ⟨hi₁, hf₁, hc₁⟩ := runBody_ok S c hc (S.prog a) _ r s₁ hbody hib
    have hp := popFrame_ok S c hi₁ hc₁
    generalize popFrame c a r s₁ = p at h hp
    obtain ⟨v, grown, s₂⟩ := p
    simp only at h hp
    have hst₁ : s₁.stack = a :: s.stack := hf₁.stack
    -- the state after popping
    have hinv : ∀ l, Inv S { s₂ with stack := s.stack, looping := l } := by
      intro l
      refine ⟨fun d hd => ?_, hp.stable⟩
      obtain ⟨hd₁, hda⟩ := (hp.scg d).1 hd
      have := hi₁.scg d hd₁
      rw [hst₁] at this
      exact (List.mem_cons.1 this).resolve_left hda
    have hframe : ∀ l, (s.looping = true → l = true) → Frame s { s₂ with stack := s.stack, looping := l } := by
      intro l hl
      refine ⟨rfl, fun d hd => ?_, fun d hd => ?_, hl⟩
      · have hda : d ≠ a := fun e => ha (e ▸ hd)
        exact (hp.cache d hda).trans (hf₁.cache d (List.mem_cons_of_mem a hd))
      · have hda : d ≠ a := fun e => ha (e ▸ hi.scg d hd)
        exact (hp.scg d).2 ⟨hf₁.scg d hd, hda⟩
    split at h
    · obtain ⟨hi', hf', hc'⟩ := hfr a _ b s' h (hinv s.looping) ha
      exact ⟨hi', (hframe s.looping id).trans hf', hc'⟩
    · simp only [Option.some.injEq, Prod.mk.injEq] at h
      obtain ⟨rfl, rfl⟩ := h
      refine ⟨hinv _, hframe _ (fun h => by simp [h]), fun hl => ?_⟩
      simp only [Bool.or_eq_false_iff] at hl
      exact hp.cert hl.2

theorem call_succ {n : Nat} (hfr : FrameOK S c n) : CallOK S c (n + 1) := by
  intro a₀ s b s' h hi
  have hle := c.stackWiden.le s.wst s.stack a₀
  simp only [fixCall] at h
  generalize c.stackWiden.widen s.wst s.stack a₀ = aw at h hle
  obtain ⟨a, w'⟩ := aw
  simp only at h hle
  have hfw : Frame s { s with wst := w' } := ⟨rfl, fun _ _ => rfl, fun _ h => h, id⟩
  by_cases hs : a ∈ s.stack
  · rw [if_pos hs] at h
    simp only [Option.some.injEq, Prod.mk.injEq] at h
    obtain ⟨rfl, rfl⟩ := h
    have hmem : a ∈ (if a ∈ s.scg then s.scg else a :: s.scg) := by
      split
      · assumption
      · exact List.mem_cons_self
    refine ⟨⟨fun d hd => ?_, hi.stable⟩, ⟨rfl, fun _ _ => rfl, fun d hd => ?_, id⟩,
      fun _ => ⟨REmpty, justifiedRel_empty _, covered_le_call hle (covered_union_right (covered_of_mem ⟨hmem, rfl⟩))⟩⟩
    · split at hd
      · exact hi.scg d hd
      · cases List.mem_cons.1 hd with
        | inl e => exact e ▸ hs
        | inr hd => exact hi.scg d hd
    · split
      · exact hd
      · exact List.mem_cons_of_mem a hd
  · rw [if_neg hs] at h
    split at h
    · rename_i b' hcb
      simp only [Option.some.injEq, Prod.mk.injEq] at h
      obtain ⟨rfl, rfl⟩ := h
      obtain ⟨J, hJ, hcov⟩ := hi.stable a _ hcb
      refine ⟨⟨hi.scg, hi.stable⟩, hfw, fun _ => ⟨J, justifiedRel_weaken (fun _ _ h => nomatch h) hJ, ?_⟩⟩
      exact covered_le_call hle (covered_union_left hcov)
    · obtain ⟨hi', hf', hc'⟩ := hfr a _ b s' h ⟨hi.scg, hi.stable⟩ hs
      refine ⟨hi', hfw.trans hf', fun hl => ?_⟩
      obtain ⟨J, hJ, hcov⟩ := hc' hl
      exact ⟨J, hJ, covered_le_call hle hcov⟩

theorem ok : ∀ n, CallOK S c n ∧ FrameOK S c n
  | 0 => ⟨fun _ _ _ _ h => by simp [fixCall] at h, fun _ _ _ _ h => by simp [frame] at h⟩
  | n + 1 => ⟨call_succ S c (ok n).2, frame_succ S c (ok n).1 (ok n).2⟩

/-- **Soundness of the iteration strategies.** For every iteration strategy (in particular `innermost`, `outermost` and
`topmost`), every stack widening operator and every widening operator for the cache, the result of the algorithm
over-approximates the collecting semantics of the initial call. -/
theorem solve_sound (n : Nat) (w : W) (a₀ : A) (b : B) (h : solve c S.prog n w a₀ = some b) :
    lfp S.eval a₀ ≤ S.γ b := by
  unfold solve at h
  split at h
  · rename_i b' s' hrun
    split at h
    · contradiction
    · rename_i hl
      simp only [Option.some.injEq] at h
      subst h
      have hinit : Inv S (init (A := A) (B := B) w) := ⟨fun _ h => (nomatch h), fun _ _ h => by simp [init] at h⟩
      obtain ⟨hi', hf', hc'⟩ := (ok S c n).1 a₀ _ b' s' hrun hinit
      obtain ⟨J, hJ, hcov⟩ := hc' (by simpa using hl)
      have hnone : ∀ x y, Hyp s' x y → False := by
        intro x y ⟨hx, _⟩
        have := hi'.scg x hx
        rw [hf'.stack] at this
        exact nomatch this
      apply justified_sound S (J := J) (justifiedRel_weaken (fun x y h => (hnone x y h).elim) hJ)
      exact covered_mono (fun x y h => h.elim id (fun h => (hnone x y h).elim)) hcov
  · contradiction

/-! ## The check of `solve` succeeds for `innermost`, `outermost` and `topmost`

`solve` only returns a result if no result grew without being iterated on. The three iteration strategies of
`sturdy.fix.iter` always iterate in this case: `innermost` iterates on every call whose cache entry grew, and
`outermost` and `topmost` iterate on the topmost call whenever something grew. -/

/-- At the empty stack, the strategy iterates whenever something grew. -/
def IteratesAtTop (st : Strategy) : Prop := ∀ g l, st.again g l true true = false → l = false

theorem topmost_iteratesAtTop : IteratesAtTop topmost := by
  intro g l h; simpa [topmost] using h

theorem outermost_iteratesAtTop : IteratesAtTop outermost := by
  intro g l h; simpa [outermost] using h

theorem frame_top (hst : IteratesAtTop c.strategy) : ∀ n a s b s', frame c S.prog n a s = some (b, s') →
    Inv S s → s.stack = [] → s.looping = false → s'.looping = false
  | 0, _, _, _, _, h, _, _, _ => by simp [frame] at h
  | n + 1, a, s, b, s', h, hi, hs, hl => by
    simp only [frame] at h
    split at h
    · contradiction
    · rename_i r s₁ hbody
      have hib : Inv S { s with stack := a :: s.stack, looping := false } :=
        ⟨fun d hd => List.mem_cons_of_mem a (hi.scg d hd), hi.stable⟩
      obtain ⟨hi₁, hf₁, hc₁⟩ := runBody_ok S c (ok S c n).1 (S.prog a) _ r s₁ hbody hib
      have hp := popFrame_ok S c hi₁ hc₁
      generalize popFrame c a r s₁ = p at h hp
      obtain ⟨v, grown, s₂⟩ := p
      simp only at h hp
      have hnil : s₂.scg = [] := by
        cases hq : s₂.scg with
        | nil => rfl
        | cons d t =>
        exfalso
        have hd : d ∈ s₂.scg := hq ▸ List.mem_cons_self
        obtain ⟨hd₁, hda⟩ := (hp.scg d).1 hd
        have := hi₁.scg d hd₁
        rw [hf₁.stack, hs] at this
        exact hda (List.mem_singleton.1 this)
      simp only [hnil, hs, List.isEmpty_nil] at h
      split at h
      · refine frame_top hst n a _ b s' h ⟨fun d hd => ?_, hp.stable⟩ rfl hl
        simp only [hnil] at hd
        exact nomatch hd
      · rename_i hagain
        simp only [Option.some.injEq, Prod.mk.injEq] at h
        obtain ⟨rfl, rfl⟩ := h
        simp only [hl, Bool.false_or]
        exact hst _ _ (by simpa using hagain)

theorem fixCall_top (hst : IteratesAtTop c.strategy) {n : Nat} {w : W} {a₀ : A} {b : B} {s' : State A B W}
    (h : fixCall c S.prog n a₀ (init w) = some (b, s')) : s'.looping = false := by
  cases n with
  | zero => simp [fixCall] at h
  | succ n =>
    simp only [fixCall] at h
    generalize c.stackWiden.widen (init (A := A) (B := B) w).wst (init (A := A) (B := B) w).stack a₀ = aw at h
    obtain ⟨a, w'⟩ := aw
    simp only [init, List.not_mem_nil, if_false] at h
    exact frame_top S c hst n a _ b s' h ⟨fun _ h => (nomatch h), fun _ _ h => by simp at h⟩ rfl rfl

theorem runBody_looping {n : Nat} {prog : A → Comp A B B}
    (hc : ∀ a₀ s b s', fixCall c prog n a₀ s = some (b, s') → s'.looping = s.looping) (P : Comp A B B) :
    ∀ s r s', runBody (fixCall c prog n) P s = some (r, s') → s'.looping = s.looping := by
  induction P with
  | ret r =>
    intro s r' s' h
    simp only [runBody, Option.some.injEq, Prod.mk.injEq] at h
    rw [← h.2]
  | call a k ih =>
    intro s r s' h
    simp only [runBody] at h
    split at h
    · contradiction
    · rename_i b s₁ hcall
      exact (ih b s₁ r s' h).trans (hc a s b s₁ hcall)

theorem popFrame_looping (a : A) (r : B) (s : State A B W) :
    (popFrame c a r s).2.2.looping = (s.looping || (popFrame c a r s).2.1) := by
  unfold popFrame
  split
  · split
    · split <;> simp
    · simp
  · simp

/-- `innermost` never returns a result that grew without being iterated on. -/
theorem innermost_looping (hst : c.strategy = innermost) {prog : A → Comp A B B} : ∀ n,
    (∀ a₀ s b s', fixCall c prog n a₀ s = some (b, s') → s'.looping = s.looping) ∧
    (∀ a s b s', frame c prog n a s = some (b, s') → s'.looping = s.looping)
  | 0 => ⟨fun _ _ _ _ h => by simp [fixCall] at h, fun _ _ _ _ h => by simp [frame] at h⟩
  | n + 1 => by
    have ih := innermost_looping hst (prog := prog) n
    refine ⟨fun a₀ s b s' h => ?_, fun a s b s' h => ?_⟩
    · simp only [fixCall] at h
      generalize c.stackWiden.widen s.wst s.stack a₀ = aw at h
      obtain ⟨a, w'⟩ := aw
      simp only at h
      split at h
      · simp only [Option.some.injEq, Prod.mk.injEq] at h
        rw [← h.2]
      · split at h
        · simp only [Option.some.injEq, Prod.mk.injEq] at h
          rw [← h.2]
        · exact (ih.2 a _ b s' h).trans rfl
    · simp only [frame] at h
      split at h
      · contradiction
      · rename_i r s₁ hbody
        have h₁ : s₁.looping = false := runBody_looping c ih.1 (prog a) _ r s₁ hbody
        have hpl := popFrame_looping c a r s₁
        generalize popFrame c a r s₁ = p at h hpl
        obtain ⟨v, grown, s₂⟩ := p
        simp only [h₁, Bool.false_or] at h hpl
        rw [hst] at h
        simp only [innermost] at h
        split at h
        · exact (ih.2 a _ b s' h).trans rfl
        · rename_i hg
          simp only [Option.some.injEq, Prod.mk.injEq] at h
          obtain ⟨rfl, rfl⟩ := h
          simp [hpl, hg]

/-- For `innermost`, `outermost` and `topmost`, `solve` returns a result whenever the algorithm terminates within the
fuel. -/
theorem solve_isSome (hst : c.strategy = innermost ∨ c.strategy = outermost ∨ c.strategy = topmost)
    {n : Nat} {w : W} {a₀ : A} {b : B} {s' : State A B W} (h : fixCall c S.prog n a₀ (init w) = some (b, s')) :
    solve c S.prog n w a₀ = some b := by
  have hl : s'.looping = false := by
    rcases hst with hst | hst | hst
    · have := (innermost_looping c hst n).1 a₀ _ b s' h
      rw [this]; rfl
    · exact fixCall_top S c (hst ▸ outermost_iteratesAtTop) h
    · exact fixCall_top S c (hst ▸ topmost_iteratesAtTop) h
  simp [solve, h, hl]

end Soundness

end Iter
end MF
