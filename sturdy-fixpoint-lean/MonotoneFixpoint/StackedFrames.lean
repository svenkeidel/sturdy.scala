import MonotoneFixpoint.Iteration

/-!
# The stack `StackedFrames` (`StackConfig.StackedCfgNodes`)

This file models the stack `StackedFrames.scala` together with the iteration strategies of `sturdy.fix.iter`, and
proves it sound (`run_sound`). In contrast to `StackedStates` (`Iteration.lean`), whose cache entries belong to calls,
`StackedFrames` keeps one in-cache entry and one out-cache entry per *frame*, a finite abstraction of calls (`key`, the
node `Dom` and the context `Ctx` of a call, but not its in-state). The frames of the same key share their cache
entries, while their in-states differ, and the same frame can be active several times on the stack (instances).

The algorithm answers a request of a call `a₀` with frame `f = key a₀` (`StackedFrames.push`):
1. If an instance of `f` is active and the in-cache of `f` covers `a₀` (`a₀ ≤ ci`), and the in-cache belongs to an
   active instance (`topId`, `frameIdWithInStateOfCache`), the call is recurrent: the instance is added to the SCG
   (`corecurrentCalls`), and the request is answered with the out-cache entry of `f` (`⊥` if there is none).
2. If an instance of `f` is active otherwise, the call is semi-recurrent: the in-cache is widened with `a₀` and a new
   instance analyzes the call of the in-cache. Without an in-cache entry (`onlyWriteInCacheWhenRecurrent`), the call
   becomes the in-cache entry.
3. If no instance of `f` is active, the in-cache is widened with `a₀` (or `a₀` is stored if
   `onlyWriteInCacheWhenRecurrent` is false). If the in-cache did not grow and the out-cache entry is stable, the request
   is answered with it (`readPriorOutput`); otherwise a new instance analyzes the call of the in-cache (or `a₀` if there
   is no in-cache entry).

When an instance is popped (`StackedFrames.pop`) and it recurred, its result is widened into the out-cache entry. The
result is *unstable* (and the strategy may iterate) if the entry grew, or if the entry was grown by another instance
while the instance was active (`changedByOthers`, compared with version numbers `ver`). Otherwise all recurrent
calls of the instance were answered with the current entry, which is above the result, and the entry becomes stable
if no recurrent call is left on the stack (`corecurrentCalls.isEmpty`), no result that grew was used without being
iterated on (`looping`, `tainted` in Scala), and the in-cache did not grow while the instance was active (`inVer`).

The model is of the implementation with the fixes described in the `README.md`; before them, `StackedFrames` was
unsound (counterexamples in `StackedFramesSoundness.scala`). The theorem `run_sound` holds for every iteration strategy, frame abstraction, widening operators of in-states and
results, and both settings of `readPriorOutput` and `onlyWriteInCacheWhenRecurrent`. The proof is the one of
`Iteration.lean`: results carry a set that is justified relative to the hypotheses that the recurrent calls were
answered correctly (`Hyp`); here, the hypotheses are recorded per instance (`hyps`, a ghost variable that does not
influence the algorithm), since the same out-cache entry answers recurrent calls of different instances.

`innermost_sound`, `topmost_sound`: with `innermost` or `topmost`, every result of the analysis is returned by `run`,
hence sound.

## Relation to the Scala implementation

* Calls `A` and results `B` include the in- and out-states (`Dom` and `state.In`, `Codom` and `state.Out`). The out-state
  of a recurrent call is joined with the current out-state in Scala; the model answers with the entry.
* Instances are identified by a counter (`cnt`) instead of the stack height; the active instances have distinct
  identifiers in both.
* `looping` is saved and restored per frame as in `Iteration.lean`. In Scala, `tainted` and `pendingTaint` implement it:
  a frame that popped unstable taints the enclosing frame unless the next push above it analyzes the same frame again
  (the iteration of the strategy).
* The version numbers of the Scala implementation are bumped when the in-cache or the out-cache of a frame changes; the
  model bumps them in the same cases.
* A call whose frame is active but has no in-cache entry is analyzed with the call as the new in-cache entry; in Scala,
  this only happens with `onlyWriteInCacheWhenRecurrent` (otherwise it throws, which does not happen since the first
  instance writes the in-cache).
* The algorithm takes fuel; termination is not formalized.
-/

set_option linter.unusedVariables false
set_option linter.unusedSectionVars false

namespace MF
namespace Frames

/-- An active instance of a frame (`FrameInstanceInfo` and the per-height maps of `StackedFrames`). -/
structure Inst (A F : Type) where
  /-- The identifier of the instance (its stack height in Scala). -/
  id : Nat
  /-- The frame of the instance (`Frame(dom, ctx)`). -/
  key : F
  /-- The call that the instance analyzes (with the in-state of the in-cache). -/
  call : A
  /-- The version of the out-cache entry of the frame when the instance was pushed (`instanceVersion`). -/
  ver : Nat
  /-- The version of the in-cache entry of the frame when the instance was pushed (`instanceInVersion`). -/
  inVer : Nat

/-- The state of `StackedFrames` and the iteration strategy. -/
structure State (A B F : Type) where
  /-- The active instances, the top of the stack first. -/
  stack : List (Inst A F)
  /-- The next identifier of an instance. -/
  cnt : Nat
  /-- The instance whose call is the in-cache entry of the frame (`frameIdWithInStateOfCache`). -/
  topId : F → Option Nat
  /-- The in-cache (`inCache`). -/
  inCache : F → Option A
  /-- The version of the in-cache entries (`inVersion`). -/
  inVer : F → Nat
  /-- The out-cache, with a stability flag (`outCache`). -/
  out : F → Option (Bool × B)
  /-- The version of the out-cache entries (`outVersion`). -/
  ver : F → Nat
  /-- The instances that recurred (`corecurrentCalls`). -/
  scg : List Nat
  /-- Ghost variable: the recurrent calls, recorded as the instance, its call and the answer. -/
  hyps : List (Nat × A × B)
  /-- Whether the current frame used a result that grew without being iterated on (`tainted`). -/
  looping : Bool

/-- The configuration. -/
structure Config (A B F : Type) [Poset A] [Lattice B] where
  strategy : Iter.Strategy
  /-- The frame of a call (`Frame(dom, contextual.getCurrentContext)`). -/
  key : A → F
  /-- The widening of in-states (`state.widenIn`). -/
  widenIn : UpperBound A
  /-- The widening of results (`state.widenOut`). -/
  widenB : UpperBound B
  readPriorOutput : Bool
  onlyWriteInCacheWhenRecurrent : Bool

variable {A B F : Type} [Poset A] [Lattice B] [DecidableEq F]
  [∀ x y : A, Decidable (x ≤ y)] [∀ x y : B, Decidable (x ≤ y)]

/-- Updates a map at one frame. -/
def upd {α : Type} (q : F → α) (f : F) (v : α) : F → α := fun x => if x = f then v else q x

theorem upd_self {α : Type} (q : F → α) (f : F) (v : α) : upd q f v f = v := by simp [upd]

theorem upd_ne {α : Type} (q : F → α) {f x : F} (v : α) (h : x ≠ f) : upd q f v x = q x := by simp [upd, h]

/-- The value of an out-cache entry; missing entries are `⊥` (a `RecurrentCall` in Scala). -/
def outVal : Option (Bool × B) → B
  | some (_, b) => b
  | none => ⊥

/-- Marks an out-cache entry unstable. -/
def unstable : Option (Bool × B) → Option (Bool × B)
  | some (_, b) => some (false, b)
  | none => none

theorem outVal_unstable (e : Option (Bool × B)) : outVal (unstable e) = outVal e := by
  cases e with
  | none => rfl
  | some e => rfl

/-- The value of a stable out-cache entry. -/
def stableVal : Option (Bool × B) → Option B
  | some (true, b) => some b
  | _ => none

/-- Inserts an element into a list if it is not in it. -/
def ins (x : Nat) (l : List Nat) : List Nat := if x ∈ l then l else x :: l

theorem mem_ins {x d : Nat} {l : List Nat} : d ∈ ins x l ↔ d = x ∨ d ∈ l := by
  unfold ins
  split
  · constructor
    · exact Or.inr
    · rintro (rfl | h) <;> assumption
  · simp

/-- Whether an instance of frame `f` is active (`stack.get(frame)`). -/
def active (s : State A B F) (f : F) : Bool := s.stack.any (fun i => decide (i.key = f))

/-- Runs the program of a call, answering its requests with `ans`. -/
def runBody (ans : A → State A B F → Option (B × State A B F)) : Comp A B B → State A B F → Option (B × State A B F)
  | .ret r, s => some (r, s)
  | .call a k, s =>
    match ans a s with
    | none => none
    | some (b, s') => runBody ans (k b) s'

/-- Pops the instance `i` with result `r` (`StackedFrames.pop`, `storeCorecurrentOutput`). Returns the result, whether
it is unstable, and the new state (whose stack is set by the caller). -/
def popFrame (c : Config A B F) (i : Inst A F) (r : B) (s : State A B F) : B × Bool × State A B F :=
  let f := i.key
  let s := { s with topId := upd s.topId f none }
  if i.id ∈ s.scg then
    let scg' := s.scg.filter (fun x => x ≠ i.id)
    match s.out f with
    | none =>
      (r, true, { s with scg := scg', out := upd s.out f (some (false, r)), ver := upd s.ver f (s.ver f + 1),
                         looping := true })
    | some (_, e) =>
      if r ≤ e then
        if s.ver f = i.ver then
          (r, false,
            { s with
              scg := scg',
              out := if scg'.isEmpty && !s.looping && decide (s.inVer f = i.inVer) then upd s.out f (some (true, e))
                     else s.out })
        else
          -- the entry was grown by another instance after it answered recurrent calls of `i`
          (e, true, { s with scg := scg', out := upd s.out f (some (false, e)), looping := true })
      else
        (c.widenB.op e r, true,
          { s with scg := scg', out := upd s.out f (some (false, c.widenB.op e r)), ver := upd s.ver f (s.ver f + 1),
                   looping := true })
  else
    (r, false, s)

mutual
/-- Answers a request of call `a₀` (`StackedFrames.push` and `step` of the iteration strategies). -/
def fixCall (c : Config A B F) (P : A → Comp A B B) : Nat → A → State A B F → Option (B × State A B F)
  | 0, _, _ => none
  | n + 1, a₀, s =>
    let f := c.key a₀
    if active s f then
      match s.inCache f with
      | none =>
        -- semi-recurrent, the first time (`onlyWriteInCacheWhenRecurrent`)
        frame c P n a₀ a₀ { s with inCache := upd s.inCache f (some a₀), inVer := upd s.inVer f (s.inVer f + 1) }
      | some ci =>
        if a₀ ≤ ci then
          match s.topId f with
          | some id =>
            -- recurrent
            some (outVal (s.out f), { s with scg := ins id s.scg, hyps := (id, ci, outVal (s.out f)) :: s.hyps })
          | none =>
            -- semi-recurrent, with the in-state of the in-cache
            frame c P n a₀ ci { s with out := upd s.out f (unstable (s.out f)) }
        else
          -- semi-recurrent, with the widened in-state
          frame c P n a₀ (c.widenIn.op ci a₀)
            { s with inCache := upd s.inCache f (some (c.widenIn.op ci a₀)), inVer := upd s.inVer f (s.inVer f + 1),
                     out := upd s.out f (unstable (s.out f)) }
    else
      match s.inCache f with
      | none =>
        let s' := if c.onlyWriteInCacheWhenRecurrent then s
                  else { s with inCache := upd s.inCache f (some a₀), inVer := upd s.inVer f (s.inVer f + 1) }
        match (if c.readPriorOutput then stableVal (s'.out f) else none) with
        | some e => some (e, s')
        | none => frame c P n a₀ a₀ s'
      | some ci =>
        if a₀ ≤ ci then
          match (if c.readPriorOutput then stableVal (s.out f) else none) with
          | some e => some (e, s)
          | none => frame c P n a₀ ci s
        else
          frame c P n a₀ (c.widenIn.op ci a₀)
            { s with inCache := upd s.inCache f (some (c.widenIn.op ci a₀)), inVer := upd s.inVer f (s.inVer f + 1),
                     out := upd s.out f (unstable (s.out f)) }

/-- Analyzes the request `a₀` with a new instance of its frame that analyzes the call `a ⊒ a₀`, pops it, and asks the
iteration strategy whether to answer the request again. -/
def frame (c : Config A B F) (P : A → Comp A B B) : Nat → A → A → State A B F → Option (B × State A B F)
  | 0, _, _, _ => none
  | n + 1, a₀, a, s =>
    let i : Inst A F := ⟨s.cnt, c.key a₀, a, s.ver (c.key a₀), s.inVer (c.key a₀)⟩
    match runBody (fixCall c P n) (P a)
        { s with stack := i :: s.stack, cnt := s.cnt + 1, topId := upd s.topId (c.key a₀) (some s.cnt),
                 looping := false } with
    | none => none
    | some (r, s₁) =>
      let p := popFrame c i r s₁
      let s₂ := { p.2.2 with stack := s.stack }
      if c.strategy.again p.2.1 s₂.looping s₂.scg.isEmpty s.stack.isEmpty then
        fixCall c P n a₀ { s₂ with looping := s.looping }
      else
        some (p.1, { s₂ with looping := s.looping || s₂.looping })
end

/-- The initial state. -/
def init : State A B F := ⟨[], 0, fun _ => none, fun _ => none, fun _ => 0, fun _ => none, fun _ => 0, [], [], false⟩

/-- Analyzes call `a₀` with fuel `n`. Returns `none` if it runs out of fuel or if a result grew without being iterated
on (in Scala, `Outermost` and `Topmost` iterate if `someComponentIsLooping`). -/
def run (c : Config A B F) (P : A → Comp A B B) (n : Nat) (a₀ : A) : Option (B × State A B F) :=
  match fixCall c P n a₀ init with
  | some (b, s) => if s.looping then none else some (b, s)
  | none => none

/-! ## Soundness -/

section Soundness
variable {C : Type} [CompleteLattice C] (S : Semantics A B C) (c : Config A B F)

/-- Discharging hypotheses: hypotheses can be removed once `J` covers them. -/
theorem dischargeAll {J H H' : A → B → Prop} (hJ : JustifiedRel S J H')
    (hH : ∀ x y, H' x y → H x y ∨ Covered J x y) : JustifiedRel S J H := by
  intro a b h
  apply Comp.Runs.mono _ (hJ a b h)
  intro x y ⟨x', y', hx, hxy, hy⟩
  cases hxy with
  | inl hj => exact ⟨x', y', hx, Or.inl hj, hy⟩
  | inr hh =>
    cases hH x' y' hh with
    | inl hh => exact ⟨x', y', hx, Or.inr hh, hy⟩
    | inr hc =>
      obtain ⟨x'', y'', hx'', hj, hy''⟩ := hc
      exact ⟨x'', y'', le_trans hx hx'', Or.inl hj, le_trans hy'' hy⟩

/-- The hypotheses of a state: the recurrent calls of the instances in the SCG, answered with the recorded results. -/
def Hyp (s : State A B F) : A → B → Prop := fun a b => ∃ id, id ∈ s.scg ∧ (id, a, b) ∈ s.hyps

/-- Stable out-cache entries are justified for the call of the in-cache entry. -/
def StableOK (out : F → Option (Bool × B)) (inCache : F → Option A) : Prop :=
  ∀ f e, out f = some (true, e) → ∃ ci, inCache f = some ci ∧ ∃ J, JustifiedRel S J REmpty ∧ Covered J ci e

/-- The invariant of the states of the algorithm. -/
structure Inv (s : State A B F) : Prop where
  uniq : ∀ i, i ∈ s.stack → ∀ j, j ∈ s.stack → i.id = j.id → i = j
  cnt : ∀ i, i ∈ s.stack → i.id < s.cnt
  /-- The SCG consists of active instances, which have an in-cache entry. -/
  scg : ∀ id, id ∈ s.scg → ∃ i, i ∈ s.stack ∧ i.id = id ∧ (s.inCache i.key).isSome
  ver : ∀ i, i ∈ s.stack → i.ver ≤ s.ver i.key
  inVer : ∀ i, i ∈ s.stack → i.inVer ≤ s.inVer i.key
  /-- If the in-cache did not change since an instance was pushed, it is the call of the instance. -/
  inCall : ∀ i, i ∈ s.stack → s.inVer i.key = i.inVer → ∀ ci, s.inCache i.key = some ci → ci = i.call
  /-- `topId` is an active instance whose call is the in-cache entry. -/
  top : ∀ f id, s.topId f = some id →
    ∃ i, i ∈ s.stack ∧ i.id = id ∧ i.key = f ∧ ∀ ci, s.inCache f = some ci → ci = i.call
  /-- The recurrent calls of an instance are calls of the instance, and as long as the out-cache entry did not grow,
  they were answered with the entry. -/
  hyps : ∀ id a b, (id, a, b) ∈ s.hyps → id < s.cnt ∧
    ∀ i, i ∈ s.stack → i.id = id → a = i.call ∧ (s.ver i.key = i.ver → b = outVal (s.out i.key))
  stable : StableOK S s.out s.inCache

/-- The answer of a request from state `s` to state `s'` leaves the stack unchanged and only adds recurrent calls,
hypotheses and changes. -/
structure Step (s s' : State A B F) : Prop where
  stack : s'.stack = s.stack
  cnt : s.cnt ≤ s'.cnt
  scg : ∀ id, id ∈ s.scg → id ∈ s'.scg
  hyps : ∀ x, x ∈ s.hyps → x ∈ s'.hyps
  looping : s.looping = true → s'.looping = true

theorem Step.refl (s : State A B F) : Step s s := ⟨rfl, Nat.le_refl _, fun _ h => h, fun _ h => h, id⟩

theorem Step.trans {s₁ s₂ s₃ : State A B F} (h₁ : Step s₁ s₂) (h₂ : Step s₂ s₃) : Step s₁ s₃ :=
  ⟨h₂.stack.trans h₁.stack, Nat.le_trans h₁.cnt h₂.cnt, fun x h => h₂.scg x (h₁.scg x h),
    fun x h => h₂.hyps x (h₁.hyps x h), fun h => h₂.looping (h₁.looping h)⟩

theorem looping_false_of_step {s s' : State A B F} (hf : Step s s') (h : s'.looping = false) : s.looping = false := by
  cases e : s.looping
  · rfl
  · rw [hf.looping e] at h; exact absurd h (by decide)

theorem hyp_mono {s s' : State A B F} (hf : Step s s') : ∀ a b, Hyp s a b → Hyp s' a b :=
  fun _ _ ⟨id, hid, hh⟩ => ⟨id, hf.scg id hid, hf.hyps _ hh⟩

/-- The certificate of a result `b` of a request `a`. -/
def Cert (s' : State A B F) (a : A) (b : B) : Prop :=
  s'.looping = false → ∃ J, JustifiedRel S J (Hyp s') ∧ Covered (RUnion J (Hyp s')) a b

def CallOK (n : Nat) : Prop :=
  ∀ a₀ s b s', fixCall c S.prog n a₀ s = some (b, s') → Inv S s → Inv S s' ∧ Step s s' ∧ Cert S s' a₀ b

/-- `frame` overwrites `topId` of the frame of the request first, so its precondition does not constrain it. -/
def FrameOK (n : Nat) : Prop :=
  ∀ a₀ a s b s', frame c S.prog n a₀ a s = some (b, s') → Inv S { s with topId := upd s.topId (c.key a₀) none } →
    a₀ ≤ a → (∀ ci, s.inCache (c.key a₀) = some ci → ci = a) → Inv S s' ∧ Step s s' ∧ Cert S s' a₀ b

theorem runBody_ok {n : Nat} (hc : CallOK S c n) (Q : Comp A B B) :
    ∀ s r s', runBody (fixCall c S.prog n) Q s = some (r, s') → Inv S s → Inv S s' ∧ Step s s' ∧
      (s'.looping = false → ∃ J, JustifiedRel S J (Hyp s') ∧ Comp.Runs (Covered (RUnion J (Hyp s'))) Q r) := by
  induction Q with
  | ret r =>
    intro s r' s' h hi
    simp only [runBody, Option.some.injEq, Prod.mk.injEq] at h
    obtain ⟨rfl, rfl⟩ := h
    exact ⟨hi, Step.refl _, fun _ => ⟨REmpty, justifiedRel_empty _, .ret _⟩⟩
  | call a k ih =>
    intro s r s' h hi
    simp only [runBody] at h
    split at h
    · contradiction
    · rename_i b s₁ hcall
      obtain ⟨hi₁, hf₁, hc₁⟩ := hc a s b s₁ hcall hi
      obtain ⟨hi', hf', hc'⟩ := ih b s₁ r s' h hi₁
      refine ⟨hi', hf₁.trans hf', fun hl => ?_⟩
      obtain ⟨J₁, hJ₁, hcov₁⟩ := hc₁ (looping_false_of_step hf' hl)
      obtain ⟨J₂, hJ₂, hruns⟩ := hc' hl
      have hm := hyp_mono hf'
      refine ⟨RUnion J₁ J₂, justifiedRel_union (justifiedRel_weaken hm hJ₁) hJ₂, ?_⟩
      apply Comp.Runs.call a k b r
      · exact covered_mono (fun x y h => h.elim (fun h => Or.inl (Or.inl h)) (fun h => Or.inr (hm x y h))) hcov₁
      · exact Comp.Runs.mono (fun _ _ => covered_mono (fun x y h => h.elim (fun h => Or.inl (Or.inr h)) Or.inr))
          hruns

/-! ### Updates of the state -/

/-- Updating the in-cache and the out-cache of the frame `f` of a request before a new instance is pushed. -/
theorem inv_update {s : State A B F} (hi : Inv S s) (f : F) (inC' : F → Option A) (inV' : F → Nat)
    (out' : F → Option (Bool × B))
    (hin : ∀ g, g ≠ f → inC' g = s.inCache g ∧ inV' g = s.inVer g)
    (hinf : (inC' f = s.inCache f ∧ inV' f = s.inVer f) ∨ ((inC' f).isSome ∧ inV' f = s.inVer f + 1))
    (hout : ∀ g, outVal (out' g) = outVal (s.out g))
    (hst : StableOK S out' inC') :
    Inv S { s with inCache := inC', inVer := inV', out := out', topId := upd s.topId f none } := by
  have hle : ∀ g, s.inVer g ≤ inV' g := by
    intro g
    by_cases hg : g = f
    · subst hg
      rcases hinf with h | h
      · rw [h.2]; exact Nat.le_refl _
      · rw [h.2]; exact Nat.le_succ _
    · rw [(hin g hg).2]; exact Nat.le_refl _
  refine ⟨hi.uniq, hi.cnt, ?_, hi.ver, fun i hi' => Nat.le_trans (hi.inVer i hi') (hle _), ?_, ?_, ?_, hst⟩
  · intro id hid
    obtain ⟨i, hi', rfl, hs⟩ := hi.scg id hid
    refine ⟨i, hi', rfl, ?_⟩
    by_cases hg : i.key = f
    · dsimp only; rw [hg]; rw [hg] at hs; rcases hinf with h | h
      · rw [h.1]; exact hs
      · exact h.1
    · simp only; rw [(hin _ hg).1]; exact hs
  · intro i hi' hv ci hci
    by_cases hg : i.key = f
    · have := hi.inVer i hi'
      dsimp only at hv hci
      rw [hg] at hv hci this
      rcases hinf with h | h
      · rw [h.1] at hci; rw [h.2] at hv; exact hi.inCall i hi' (hg ▸ hv) ci (hg ▸ hci)
      · rw [hv.symm.trans h.2] at this; exact absurd this (Nat.not_succ_le_self _)
    · simp only at hv hci
      rw [(hin _ hg).1] at hci; rw [(hin _ hg).2] at hv
      exact hi.inCall i hi' hv ci hci
  · intro g id ht
    by_cases hg : g = f
    · subst hg; simp [upd] at ht
    · simp only [upd_ne _ _ hg] at ht
      obtain ⟨i, hi', hid, hk, hc⟩ := hi.top g id ht
      refine ⟨i, hi', hid, hk, fun ci hci => hc ci ?_⟩
      simp only at hci; rw [(hin g hg).1] at hci; exact hci
  · intro id a b hh
    obtain ⟨hlt, h⟩ := hi.hyps id a b hh
    refine ⟨hlt, fun i hi' hid => ?_⟩
    obtain ⟨h₁, h₂⟩ := h i hi' hid
    exact ⟨h₁, fun hv => (h₂ hv).trans (hout _).symm⟩

/-- Forgetting `topId` of a frame. -/
theorem inv_clearTop {s : State A B F} (hi : Inv S s) (f : F) :
    Inv S { s with topId := upd s.topId f none } :=
  inv_update S hi f s.inCache s.inVer s.out (fun _ _ => ⟨rfl, rfl⟩) (Or.inl ⟨rfl, rfl⟩) (fun _ => rfl) hi.stable

theorem stableOK_unstable {out : F → Option (Bool × B)} {inC inC' : F → Option A} (h : StableOK S out inC) (f : F)
    (hin : ∀ g, g ≠ f → inC' g = inC g) : StableOK S (upd out f (unstable (out f))) inC' := by
  intro g e hg
  by_cases hgf : g = f
  · subst hgf
    rw [upd_self] at hg
    cases ho : out g with
    | none => rw [ho] at hg; exact nomatch hg
    | some x => rw [ho] at hg; simp [unstable] at hg
  · rw [upd_ne _ _ hgf] at hg
    rw [hin g hgf]
    exact h g e hg

/-- Pushing the new instance `i` of frame `f` with call `a`. -/
theorem inv_push {s : State A B F} (f : F) (a : A) (hi : Inv S { s with topId := upd s.topId f none })
    (hca : ∀ ci, s.inCache f = some ci → ci = a) :
    Inv S { s with stack := ⟨s.cnt, f, a, s.ver f, s.inVer f⟩ :: s.stack, cnt := s.cnt + 1,
                   topId := upd s.topId f (some s.cnt), looping := false } := by
  let i : Inst A F := ⟨s.cnt, f, a, s.ver f, s.inVer f⟩
  have hnew : ∀ j, j ∈ s.stack → j.id ≠ s.cnt := fun j hj e => Nat.lt_irrefl _ (e ▸ hi.cnt j hj)
  refine ⟨?_, ?_, ?_, ?_, ?_, ?_, ?_, ?_, hi.stable⟩
  · intro x hx y hy hxy
    simp only [List.mem_cons] at hx hy
    rcases hx with rfl | hx <;> rcases hy with rfl | hy
    · rfl
    · exact absurd hxy.symm (hnew _ hy)
    · exact absurd hxy (hnew _ hx)
    · exact hi.uniq x hx y hy hxy
  · intro x hx
    simp only [List.mem_cons] at hx
    rcases hx with rfl | hx
    · exact Nat.lt_succ_self _
    · exact Nat.lt_succ_of_lt (hi.cnt x hx)
  · intro id hid
    obtain ⟨j, hj, h₁, h₂⟩ := hi.scg id hid
    exact ⟨j, List.mem_cons_of_mem _ hj, h₁, h₂⟩
  · intro x hx
    simp only [List.mem_cons] at hx
    rcases hx with rfl | hx
    · exact Nat.le_refl _
    · exact hi.ver x hx
  · intro x hx
    simp only [List.mem_cons] at hx
    rcases hx with rfl | hx
    · exact Nat.le_refl _
    · exact hi.inVer x hx
  · intro x hx hv ci hci
    simp only [List.mem_cons] at hx
    rcases hx with rfl | hx
    · exact hca ci hci
    · exact hi.inCall x hx hv ci hci
  · intro g id ht
    by_cases hg : g = f
    · subst hg
      simp only [upd_self, Option.some.injEq] at ht
      subst ht
      exact ⟨i, List.mem_cons_self, rfl, rfl, hca⟩
    · simp only [upd_ne _ _ hg] at ht
      have := hi.top g id (by simp only [upd_ne _ _ hg]; exact ht)
      obtain ⟨j, hj, h₁, h₂, h₃⟩ := this
      exact ⟨j, List.mem_cons_of_mem _ hj, h₁, h₂, h₃⟩
  · intro id a' b hh
    obtain ⟨hlt, h⟩ := hi.hyps id a' b hh
    refine ⟨Nat.lt_succ_of_lt hlt, fun x hx hid => ?_⟩
    simp only [List.mem_cons] at hx
    rcases hx with rfl | hx
    · exact absurd hid (Nat.ne_of_gt hlt)
    · exact h x hx hid

theorem stableOK_set {out : F → Option (Bool × B)} {inC : F → Option A} (h : StableOK S out inC) (f : F)
    (x : Bool × B) (hx : ∀ e, x = (true, e) → ∃ ci, inC f = some ci ∧ ∃ J, JustifiedRel S J REmpty ∧ Covered J ci e) :
    StableOK S (upd out f (some x)) inC := by
  intro g e hg
  by_cases hgf : g = f
  · subst hgf
    rw [upd_self, Option.some.injEq] at hg
    exact hx e hg
  · rw [upd_ne _ _ hgf] at hg
    exact h g e hg

/-! ### Popping an instance -/

/-- The state after popping the instance `i` from the top of the stack. -/
theorem pop_inv {s₁ : State A B F} {i : Inst A F} {rest : List (Inst A F)} (hi : Inv S s₁)
    (hst : s₁.stack = i :: rest) (scg' : List Nat) (out' : F → Option (Bool × B)) (ver' : F → Nat) (l : Bool)
    (hscg : ∀ id, id ∈ scg' → id ∈ s₁.scg ∧ id ≠ i.id)
    (hver : ∀ g, (ver' g = s₁.ver g ∧ outVal (out' g) = outVal (s₁.out g)) ∨ ver' g = s₁.ver g + 1)
    (hstab : StableOK S out' s₁.inCache) :
    Inv S { s₁ with stack := rest, topId := upd s₁.topId i.key none, scg := scg', out := out', ver := ver',
                    looping := l } := by
  have hmem : ∀ j, j ∈ rest → j ∈ s₁.stack := fun j hj => hst ▸ List.mem_cons_of_mem _ hj
  have hrest : ∀ j, j ∈ s₁.stack → j ≠ i → j ∈ rest := by
    intro j hj hne
    rw [hst] at hj
    exact (List.mem_cons.1 hj).resolve_left hne
  have hvle : ∀ g, s₁.ver g ≤ ver' g := by
    intro g
    rcases hver g with h | h
    · rw [h.1]; exact Nat.le_refl _
    · rw [h]; exact Nat.le_succ _
  refine ⟨fun x hx y hy => hi.uniq x (hmem x hx) y (hmem y hy), fun x hx => hi.cnt x (hmem x hx), ?_,
    fun x hx => Nat.le_trans (hi.ver x (hmem x hx)) (hvle _), fun x hx => hi.inVer x (hmem x hx),
    fun x hx => hi.inCall x (hmem x hx), ?_, ?_, hstab⟩
  · intro id hid
    obtain ⟨h₁, h₂⟩ := hscg id hid
    obtain ⟨j, hj, hjid, hs⟩ := hi.scg _ h₁
    exact ⟨j, hrest j hj (fun e => h₂ (by rw [← hjid, e])), hjid, hs⟩
  · intro g id ht
    dsimp only at ht ⊢
    by_cases hg : g = i.key
    · subst hg; simp [upd] at ht
    · rw [upd_ne _ _ hg] at ht
      obtain ⟨j, hj, h₁, h₂, h₃⟩ := hi.top g id ht
      exact ⟨j, hrest j hj (fun e => hg (by rw [← h₂, e])), h₁, h₂, h₃⟩
  · intro id a b hh
    obtain ⟨hlt, h⟩ := hi.hyps id a b hh
    refine ⟨hlt, fun j hj hid => ?_⟩
    obtain ⟨h₁, h₂⟩ := h j (hmem j hj) hid
    refine ⟨h₁, fun hv => ?_⟩
    dsimp only at hv ⊢
    rcases hver j.key with ⟨he, ho⟩ | he
    · exact (h₂ (he ▸ hv)).trans ho.symm
    · have := hi.ver j (hmem j hj)
      rw [← hv, he] at this
      exact absurd this (Nat.not_succ_le_self _)

/-- The result of popping an instance. -/
structure PopOK (i : Inst A F) (s₁ : State A B F) (p : B × Bool × State A B F) : Prop where
  inv : ∀ rest, s₁.stack = i :: rest → ∀ l, Inv S { p.2.2 with stack := rest, looping := l }
  cnt : p.2.2.cnt = s₁.cnt
  scg : ∀ id, id ∈ s₁.scg → id ≠ i.id → id ∈ p.2.2.scg
  hyps : p.2.2.hyps = s₁.hyps
  looping : p.2.2.looping = (s₁.looping || p.2.1)
  cert : p.2.2.looping = false →
    ∃ J, JustifiedRel S J (Hyp p.2.2) ∧ Covered (RUnion J (Hyp p.2.2)) i.call p.1

theorem pop_ok {i : Inst A F} {r : B} {s₁ : State A B F} (hi : Inv S s₁) (hmem : i ∈ s₁.stack)
    (hc : s₁.looping = false →
      ∃ J, JustifiedRel S J (Hyp s₁) ∧ Comp.Runs (Covered (RUnion J (Hyp s₁))) (S.prog i.call) r) :
    PopOK S i s₁ (popFrame c i r s₁) := by
  -- the result of the instance, inserted into its certificate
  have hins : s₁.looping = false → ∃ J, JustifiedRel S J (Hyp s₁) ∧ J i.call r := by
    intro hl
    obtain ⟨J, hJ, hruns⟩ := hc hl
    exact ⟨RInsert J i.call r, justifiedRel_insert hJ hruns, rinsert_mem J i.call r⟩
  have hfilter : ∀ id, id ∈ s₁.scg.filter (fun x => x ≠ i.id) ↔ id ∈ s₁.scg ∧ id ≠ i.id := by
    intro id; simp [List.mem_filter]
  have hscgf : ∀ id, id ∈ s₁.scg.filter (fun x => x ≠ i.id) → id ∈ s₁.scg ∧ id ≠ i.id := fun id => (hfilter id).1
  have hscgf' : ∀ id, id ∈ s₁.scg → id ≠ i.id → id ∈ s₁.scg.filter (fun x => x ≠ i.id) :=
    fun id h₁ h₂ => (hfilter id).2 ⟨h₁, h₂⟩
  have hbump : ∀ g, (upd s₁.ver i.key (s₁.ver i.key + 1) g = s₁.ver g ∧
      outVal (upd s₁.out i.key (some (false, r)) g) = outVal (s₁.out g)) ∨
      upd s₁.ver i.key (s₁.ver i.key + 1) g = s₁.ver g + 1 := by
    intro g
    by_cases hg : g = i.key
    · subst hg; right; rw [upd_self]
    · left; rw [upd_ne _ _ hg, upd_ne _ _ hg]; exact ⟨rfl, rfl⟩
  have hfalse : ∀ x : B, ∀ e, (false, x) = (true, e) →
      ∃ ci, s₁.inCache i.key = some ci ∧ ∃ J, JustifiedRel S J REmpty ∧ Covered J ci e := by
    intro x e h; simp at h
  by_cases hm : i.id ∈ s₁.scg
  · cases ho : s₁.out i.key with
    | none =>
      simp only [popFrame, if_pos hm, ho]
      refine ⟨fun rest hst l => pop_inv S hi hst _ _ _ l hscgf hbump (stableOK_set S hi.stable _ _ (hfalse r)),
        rfl, hscgf', rfl, by simp, fun h => by simp at h⟩
    | some x =>
      obtain ⟨st, e⟩ := x
      by_cases hre : r ≤ e
      · by_cases hv : s₁.ver i.key = i.ver
        · simp only [popFrame, if_pos hm, ho, if_pos hre, if_pos hv]
          -- the certificate of the result, discharging the hypotheses of `i`
          have key : s₁.looping = false → ∃ J, J i.call r ∧ ∀ (q : F → Option (Bool × B)),
              JustifiedRel S J
                (Hyp { s₁ with topId := upd s₁.topId i.key none, scg := s₁.scg.filter (fun x => x ≠ i.id),
                               out := q }) := by
            intro hl
            obtain ⟨J, hJ, hJa⟩ := hins hl
            refine ⟨J, hJa, fun q => dischargeAll S hJ ?_⟩
            intro x y ⟨id, hid, hh⟩
            by_cases hidi : id = i.id
            · subst hidi
              obtain ⟨_, h⟩ := hi.hyps _ x y hh
              obtain ⟨h₁, h₂⟩ := h i hmem rfl
              have hy : y = e := by rw [h₂ hv, ho]; rfl
              right
              exact ⟨i.call, r, h₁ ▸ le_refl _, hJa, hy ▸ hre⟩
            · left
              exact ⟨id, hscgf' id hid hidi, hh⟩
          have hout : ∀ g, outVal ((if ((s₁.scg.filter (fun x => x ≠ i.id)).isEmpty && !s₁.looping &&
              decide (s₁.inVer i.key = i.inVer)) = true then upd s₁.out i.key (some (true, e)) else s₁.out) g) =
              outVal (s₁.out g) := by
            intro g
            split
            · by_cases hg : g = i.key
              · subst hg; rw [upd_self, ho]; rfl
              · rw [upd_ne _ _ hg]
            · rfl
          refine ⟨fun rest hst l => pop_inv S hi hst _ _ _ l hscgf (fun g => Or.inl ⟨rfl, hout g⟩) ?_, rfl, hscgf',
            rfl, by simp, fun hl => ?_⟩
          · split
            · next hcond =>
              simp only [Bool.and_eq_true, Bool.not_eq_true', decide_eq_true_eq, List.isEmpty_iff] at hcond
              obtain ⟨⟨hempty, hl⟩, hiv⟩ := hcond
              apply stableOK_set S hi.stable
              intro e' he'
              simp only [Prod.mk.injEq, true_and] at he'
              subst he'
              obtain ⟨j, hj, hjid, hs⟩ := hi.scg _ hm
              have hji : j = i := hi.uniq j hj i hmem hjid
              subst hji
              obtain ⟨ci, hci⟩ := Option.isSome_iff_exists.1 hs
              have hcall := hi.inCall j hj hiv ci hci
              obtain ⟨J, hJa, hJ⟩ := key hl
              refine ⟨ci, hci, J, dischargeAll S (hJ s₁.out) ?_, ⟨j.call, r, hcall ▸ le_refl _, hJa, hre⟩⟩
              intro x y ⟨id, hid, _⟩
              dsimp only at hid
              rw [hempty] at hid
              exact nomatch hid
            · exact hi.stable
          · obtain ⟨J, hJa, hJ⟩ := key hl
            exact ⟨J, hJ _, covered_of_mem (Or.inl hJa)⟩
        · simp only [popFrame, if_pos hm, ho, if_pos hre, if_neg hv]
          refine ⟨fun rest hst l => pop_inv S hi hst _ _ _ l hscgf ?_ (stableOK_set S hi.stable _ _ (hfalse e)),
            rfl, hscgf', rfl, by simp, fun h => by simp at h⟩
          intro g
          left
          refine ⟨rfl, ?_⟩
          dsimp only
          by_cases hg : g = i.key
          · subst hg; rw [upd_self, ho]; rfl
          · rw [upd_ne _ _ hg]
      · simp only [popFrame, if_pos hm, ho, if_neg hre]
        refine ⟨fun rest hst l => pop_inv S hi hst _ _ _ l hscgf ?_
          (stableOK_set S hi.stable _ _ (hfalse (c.widenB.op e r))), rfl, hscgf', rfl, by simp, fun h => by simp at h⟩
        intro g
        dsimp only
        by_cases hg : g = i.key
        · subst hg; right; rw [upd_self]
        · left; rw [upd_ne _ _ hg, upd_ne _ _ hg]; exact ⟨rfl, rfl⟩
  · simp only [popFrame, if_neg hm]
    refine ⟨fun rest hst l => pop_inv S hi hst _ _ _ l (fun id h => ⟨h, fun e => hm (e ▸ h)⟩)
      (fun g => Or.inl ⟨rfl, rfl⟩) hi.stable, rfl, fun id h _ => h, rfl, by simp, fun hl => ?_⟩
    obtain ⟨J, hJ, hJa⟩ := hins hl
    exact ⟨J, hJ, covered_of_mem (Or.inl hJa)⟩

/-! ### Answering requests -/

theorem stableOK_newIn {out : F → Option (Bool × B)} {inC : F → Option A} (h : StableOK S out inC) {f : F}
    (hn : inC f = none) (w : A) : StableOK S out (upd inC f (some w)) := by
  intro g e hg
  obtain ⟨ci, hci, hJ⟩ := h g e hg
  by_cases hgf : g = f
  · subst hgf; rw [hn] at hci; exact nomatch hci
  · exact ⟨ci, by rw [upd_ne _ _ hgf]; exact hci, hJ⟩

theorem stableVal_of_if {b : Bool} {x : Option (Bool × B)} {e : B}
    (h : (if b = true then stableVal x else none) = some e) : x = some (true, e) := by
  split at h
  · match x, h with
    | some (true, _), h => simp only [stableVal, Option.some.injEq] at h; rw [h]
    | some (false, _), h => simp [stableVal] at h
    | none, h => simp [stableVal] at h
  · exact nomatch h

theorem step_caches (s : State A B F) (inC' : F → Option A) (inV' : F → Nat) (out' : F → Option (Bool × B)) :
    Step s { s with inCache := inC', inVer := inV', out := out' } :=
  ⟨rfl, Nat.le_refl _, fun _ h => h, fun _ h => h, id⟩

theorem frame_succ {n : Nat} (hc : CallOK S c n) : FrameOK S c (n + 1) := by
  intro a₀ a s b s' h hi hle hca
  simp only [frame] at h
  split at h
  · contradiction
  · rename_i r s₁ hbody
    have hi₀ := inv_push S (c.key a₀) a hi hca
    obtain ⟨hi₁, hf₁, hc₁⟩ := runBody_ok S c hc (S.prog a) _ r s₁ hbody hi₀
    have hst₁ : s₁.stack = ⟨s.cnt, c.key a₀, a, s.ver (c.key a₀), s.inVer (c.key a₀)⟩ :: s.stack := hf₁.stack
    have hp := pop_ok S c hi₁ (hst₁ ▸ List.mem_cons_self) hc₁
    generalize popFrame c ⟨s.cnt, c.key a₀, a, s.ver (c.key a₀), s.inVer (c.key a₀)⟩ r s₁ = p at h hp
    obtain ⟨v, grown, s₂⟩ := p
    simp only at h hp
    have hscg : ∀ id, id ∈ s.scg → id ∈ s₂.scg := by
      intro id hid
      obtain ⟨j, hj, hjid, _⟩ := hi.scg id hid
      have hlt := hi.cnt j hj
      dsimp only at hlt hjid
      exact hp.scg id (hf₁.scg id hid) (by simp only; exact Nat.ne_of_lt (hjid ▸ hlt))
    have hstep : ∀ l, (s.looping = true → l = true) → Step s { s₂ with stack := s.stack, looping := l } :=
      fun l hl => ⟨rfl, by have := hf₁.cnt; simp only at this ⊢; rw [hp.cnt]; exact Nat.le_of_succ_le this, hscg,
        fun x hx => hp.hyps ▸ hf₁.hyps x hx, hl⟩
    split at h
    · obtain ⟨hi', hf', hc'⟩ := hc a₀ _ b s' h (hp.inv s.stack hst₁ s.looping)
      exact ⟨hi', (hstep s.looping id).trans hf', hc'⟩
    · simp only [Option.some.injEq, Prod.mk.injEq] at h
      obtain ⟨rfl, rfl⟩ := h
      refine ⟨hp.inv s.stack hst₁ _, hstep _ (fun h => by simp [h]), fun hl => ?_⟩
      simp only [Bool.or_eq_false_iff] at hl
      obtain ⟨J, hJ, hcov⟩ := hp.cert hl.2
      exact ⟨J, hJ, covered_le_call hle hcov⟩

theorem call_succ {n : Nat} (hfr : FrameOK S c n) : CallOK S c (n + 1) := by
  intro a₀ s b s' h hi
  simp only [fixCall] at h
  -- the outcome of a new instance
  have hnew : ∀ a (s₀ : State A B F), frame c S.prog n a₀ a s₀ = some (b, s') →
      Inv S { s₀ with topId := upd s₀.topId (c.key a₀) none } → a₀ ≤ a →
      (∀ ci, s₀.inCache (c.key a₀) = some ci → ci = a) → Step s s₀ →
      Inv S s' ∧ Step s s' ∧ Cert S s' a₀ b := by
    intro a s₀ h hi₀ hle hca hs₀
    obtain ⟨hi', hf', hc'⟩ := hfr a₀ a s₀ b s' h hi₀ hle hca
    exact ⟨hi', hs₀.trans hf', hc'⟩
  have hunst : ∀ g, outVal (upd s.out (c.key a₀) (unstable (s.out (c.key a₀))) g) = outVal (s.out g) := by
    intro g
    by_cases hg : g = c.key a₀
    · subst hg; rw [upd_self, outVal_unstable]
    · rw [upd_ne _ _ hg]
  have hwiden : ∀ ci, Inv S
      { s with inCache := upd s.inCache (c.key a₀) (some (c.widenIn.op ci a₀)),
               inVer := upd s.inVer (c.key a₀) (s.inVer (c.key a₀) + 1),
               out := upd s.out (c.key a₀) (unstable (s.out (c.key a₀))),
               topId := upd s.topId (c.key a₀) none } := by
    intro ci
    exact inv_update S hi (c.key a₀) (upd s.inCache (c.key a₀) (some (c.widenIn.op ci a₀)))
      (upd s.inVer (c.key a₀) (s.inVer (c.key a₀) + 1)) _ (fun g hg => ⟨upd_ne _ _ hg, upd_ne _ _ hg⟩)
      (Or.inr ⟨by rw [upd_self]; rfl, upd_self _ _ _⟩) hunst
      (stableOK_unstable S hi.stable _ (fun g hg => upd_ne _ _ hg))
  have hfirst : s.inCache (c.key a₀) = none → Inv S
      { s with inCache := upd s.inCache (c.key a₀) (some a₀),
               inVer := upd s.inVer (c.key a₀) (s.inVer (c.key a₀) + 1),
               topId := upd s.topId (c.key a₀) none } := by
    intro hn
    exact inv_update S hi (c.key a₀) (upd s.inCache (c.key a₀) (some a₀))
      (upd s.inVer (c.key a₀) (s.inVer (c.key a₀) + 1)) s.out (fun g hg => ⟨upd_ne _ _ hg, upd_ne _ _ hg⟩)
      (Or.inr ⟨by rw [upd_self]; rfl, upd_self _ _ _⟩) (fun _ => rfl) (stableOK_newIn S hi.stable hn a₀)
  split at h
  · -- an instance of the frame is active
    split at h
    · rename_i hn
      exact hnew a₀ _ h (hfirst hn) (le_refl a₀)
        (fun ci hci => by simp only [upd_self] at hci; exact (Option.some.inj hci).symm)
        (step_caches _ _ _ _)
    · rename_i ci hci
      split at h
      · rename_i hle
        cases hk : s.topId (c.key a₀) with
        | some k =>
          -- recurrent
          simp only [hk, Option.some.injEq, Prod.mk.injEq] at h
          obtain ⟨rfl, rfl⟩ := h
          obtain ⟨i, hi', hiid, hik, hic⟩ := hi.top _ k hk
          refine ⟨⟨hi.uniq, hi.cnt, ?_, hi.ver, hi.inVer, hi.inCall, hi.top, ?_, hi.stable⟩,
            ⟨rfl, Nat.le_refl _, fun x hx => mem_ins.2 (Or.inr hx), fun x hx => List.mem_cons_of_mem _ hx, id⟩,
            fun _ => ⟨REmpty, justifiedRel_empty _,
              ⟨ci, _, hle, Or.inr ⟨k, mem_ins.2 (Or.inl rfl), List.mem_cons_self⟩, le_refl _⟩⟩⟩
          · intro x hx
            rcases mem_ins.1 hx with rfl | hx
            · exact ⟨i, hi', hiid, by rw [hik, hci]; rfl⟩
            · exact hi.scg x hx
          · intro x a' b' hx
            simp only [List.mem_cons] at hx
            rcases hx with hx | hx
            · simp only [Prod.mk.injEq] at hx
              obtain ⟨rfl, rfl, rfl⟩ := hx
              refine ⟨hiid ▸ hi.cnt i hi', fun j hj hjid => ?_⟩
              have hji : j = i := hi.uniq j hj i hi' (hjid.trans hiid.symm)
              subst hji
              exact ⟨hic _ hci, fun _ => by rw [hik]⟩
            · exact hi.hyps x a' b' hx
        | none =>
          -- semi-recurrent with the in-state of the in-cache
          simp only [hk] at h
          exact hnew ci _ h
            (inv_update S hi (c.key a₀) s.inCache s.inVer _ (fun _ _ => ⟨rfl, rfl⟩) (Or.inl ⟨rfl, rfl⟩) hunst
              (stableOK_unstable S hi.stable _ (fun _ _ => rfl)))
            hle (fun ci' hci' => by simp only at hci'; rw [hci] at hci'; exact (Option.some.inj hci').symm)
            (step_caches _ _ _ _)
      · -- semi-recurrent with the widened in-state
        exact hnew _ _ h (hwiden ci) (c.widenIn.right ci a₀)
          (fun ci' hci' => by simp only [upd_self] at hci'; exact (Option.some.inj hci').symm) (step_caches _ _ _ _)
  · -- no instance of the frame is active
    split at h
    · rename_i hn
      cases hw : c.onlyWriteInCacheWhenRecurrent
      · simp only [hw, Bool.false_eq_true, if_false] at h
        split at h
        · rename_i e he
          have := stableVal_of_if he
          obtain ⟨ci, hci, _⟩ := hi.stable _ e this
          rw [hn] at hci; exact nomatch hci
        · exact hnew a₀ _ h (hfirst hn) (le_refl a₀)
            (fun ci hci => by simp only [upd_self] at hci; exact (Option.some.inj hci).symm) (step_caches _ _ _ s.out)
      · simp only [hw, if_true] at h
        split at h
        · rename_i e he
          have := stableVal_of_if he
          obtain ⟨ci, hci, _⟩ := hi.stable _ e this
          rw [hn] at hci; exact nomatch hci
        · exact hnew a₀ _ h (inv_clearTop S hi _) (le_refl a₀) (fun ci hci => by rw [hn] at hci; exact nomatch hci)
            (Step.refl _)
    · rename_i ci hci
      split at h
      · rename_i hle
        split at h
        · -- the stable out-cache entry answers the request (`readPriorOutput`)
          rename_i e he
          simp only [Option.some.injEq, Prod.mk.injEq] at h
          obtain ⟨rfl, rfl⟩ := h
          obtain ⟨ci', hci', J, hJ, hcov⟩ := hi.stable _ e (stableVal_of_if he)
          rw [hci] at hci'
          obtain rfl := Option.some.inj hci'
          exact ⟨hi, Step.refl _, fun _ => ⟨J, justifiedRel_weaken (fun _ _ h => nomatch h) hJ,
            covered_le_call hle (covered_union_left hcov)⟩⟩
        · exact hnew ci _ h (inv_clearTop S hi _) hle
            (fun ci' hci' => by rw [hci] at hci'; exact (Option.some.inj hci').symm) (Step.refl _)
      · exact hnew _ _ h (hwiden ci) (c.widenIn.right ci a₀)
          (fun ci' hci' => by simp only [upd_self] at hci'; exact (Option.some.inj hci').symm) (step_caches _ _ _ _)

theorem ok : ∀ n, CallOK S c n ∧ FrameOK S c n
  | 0 => ⟨fun _ _ _ _ h => by simp [fixCall] at h, fun _ _ _ _ _ h => by simp [frame] at h⟩
  | n + 1 => ⟨call_succ S c (ok n).2, frame_succ S c (ok n).1⟩

/-- **Soundness of `StackedFrames`.** For every iteration strategy (in particular `innermost`, `outermost` and
`topmost`), frame abstraction, widening operators of in-states and results, and both settings of `readPriorOutput`
and `onlyWriteInCacheWhenRecurrent`, if the algorithm returns a result, it over-approximates the collecting semantics
of the initial call. -/
theorem run_sound {n : Nat} {a₀ : A} {b : B} {s' : State A B F} (h : run c S.prog n a₀ = some (b, s')) :
    lfp S.eval a₀ ≤ S.γ b := by
  unfold run at h
  split at h
  · rename_i b' s₁ hrun
    split at h
    · contradiction
    · rename_i hl
      simp only [Option.some.injEq, Prod.mk.injEq] at h
      obtain ⟨rfl, rfl⟩ := h
      have hinit : Inv S (init : State A B F) :=
        ⟨fun _ h => (nomatch h), fun _ h => (nomatch h), fun _ h => (nomatch h), fun _ h => (nomatch h),
          fun _ h => (nomatch h), fun _ h => (nomatch h), fun _ _ h => (nomatch h), fun _ _ _ h => (nomatch h),
          fun _ _ h => (nomatch h)⟩
      obtain ⟨hi', hf', hc'⟩ := (ok S c n).1 a₀ _ b' s₁ hrun hinit
      obtain ⟨J, hJ, hcov⟩ := hc' (by simpa using hl)
      -- no hypotheses are left, since the stack is empty
      have hnone : ∀ x y, Hyp s₁ x y → False := by
        intro x y ⟨id, hid, _⟩
        obtain ⟨i, hi, _⟩ := hi'.scg id hid
        rw [hf'.stack] at hi
        exact nomatch hi
      exact justified_sound S (justifiedRel_weaken (fun x y h => (hnone x y h).elim) hJ)
        (covered_mono (fun x y h => h.elim id (fun h => (hnone x y h).elim)) hcov)
  · contradiction

end Soundness


/-! ## The check of `run` succeeds for `innermost`

`Innermost` analyzes every instance again whose result is unstable, so no result that grew is used without being
iterated on, and `run` returns the result of `fixCall` (`Innermost` in Scala does not check). For `outermost` and
`topmost`, `Outermost` and `Topmost` check `someComponentIsLooping`, which is set by every unstable pop. -/

theorem popFrame_looping (c : Config A B F) (i : Inst A F) (r : B) (s : State A B F) :
    (popFrame c i r s).2.2.looping = (s.looping || (popFrame c i r s).2.1) := by
  unfold popFrame
  dsimp only
  split
  · split
    · simp
    · split
      · split <;> simp
      · simp
  · simp

theorem runBody_looping {ans : A → State A B F → Option (B × State A B F)}
    (h : ∀ a s b s', ans a s = some (b, s') → s'.looping = s.looping) (Q : Comp A B B) :
    ∀ s r s', runBody ans Q s = some (r, s') → s'.looping = s.looping := by
  induction Q with
  | ret r =>
    intro s r' s' hr
    simp only [runBody, Option.some.injEq, Prod.mk.injEq] at hr
    rw [← hr.2]
  | call a k ih =>
    intro s r s' hr
    simp only [runBody] at hr
    split at hr
    · contradiction
    · rename_i b s₁ hcall
      exact (ih b s₁ r s' hr).trans (h a s b s₁ hcall)

theorem innermost_looping (c : Config A B F) (hc : c.strategy = Iter.innermost) (P : A → Comp A B B) :
    ∀ n, (∀ a₀ s b s', fixCall c P n a₀ s = some (b, s') → s'.looping = s.looping) ∧
      (∀ a₀ a s b s', frame c P n a₀ a s = some (b, s') → s'.looping = s.looping)
  | 0 => ⟨fun _ _ _ _ h => by simp [fixCall] at h, fun _ _ _ _ _ h => by simp [frame] at h⟩
  | n + 1 => by
    have ih := innermost_looping c hc P n
    refine ⟨fun a₀ s b s' h => ?_, fun a₀ a s b s' h => ?_⟩
    · simp only [fixCall] at h
      repeat' split at h
      all_goals first
        | (have := ih.2 _ _ _ _ _ h; exact this)
        | (simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h; rfl)
        | (cases c.onlyWriteInCacheWhenRecurrent <;> simp only [Bool.false_eq_true, if_true, if_false] at h <;>
            split at h <;> first
            | (have := ih.2 _ _ _ _ _ h; exact this)
            | (simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h; rfl))
    · simp only [frame] at h
      split at h
      · contradiction
      · rename_i r s₁ hbody
        have hb := runBody_looping ih.1 _ _ _ _ hbody
        have hp := popFrame_looping c ⟨s.cnt, c.key a₀, a, s.ver (c.key a₀), s.inVer (c.key a₀)⟩ r s₁
        generalize popFrame c ⟨s.cnt, c.key a₀, a, s.ver (c.key a₀), s.inVer (c.key a₀)⟩ r s₁ = p at h hp
        obtain ⟨v, grown, s₂⟩ := p
        simp only at h hp hb
        rw [hb] at hp
        simp only [Bool.false_or] at hp
        rw [hc] at h
        simp only [Iter.innermost] at h
        cases hg : grown
        · rw [hg] at h hp
          simp only [Bool.false_eq_true, if_false, Option.some.injEq, Prod.mk.injEq] at h
          obtain ⟨rfl, rfl⟩ := h
          simp [hp]
        · rw [hg] at h
          simp only [if_true] at h
          have := ih.1 _ _ _ _ h
          simpa using this

/-- With `innermost`, `run` returns every result of the analysis, and the result is sound. -/
theorem innermost_sound {C : Type} [CompleteLattice C] (S : Semantics A B C) (c : Config A B F)
    (hc : c.strategy = Iter.innermost) {n : Nat} {a₀ : A} {b : B} {s' : State A B F}
    (h : fixCall c S.prog n a₀ init = some (b, s')) : lfp S.eval a₀ ≤ S.γ b := by
  have hl := (innermost_looping c hc S.prog n).1 _ _ _ _ h
  apply run_sound S c (s' := s')
  unfold run
  rw [h]
  simp only [hl, init, Bool.false_eq_true, if_false]

/-! ## The check of `run` succeeds for `topmost`

`topmost` analyzes the call at the bottom of the stack again whenever something in its analysis grew (`looping`), so
the analysis that the bottom call returns used no result that grew without being iterated on. In Scala, `Topmost`
repeats the bottom call while `someComponentIsLooping`, which every unstable pop sets; at the bottom of the stack this
is the `looping` flag of the model, which inner frames propagate since `topmost` never iterates them. -/

/-- A strategy that, at the empty stack, iterates whenever something grew (`topmost`). -/
def IteratesAtBottom (st : Iter.Strategy) : Prop := ∀ g l e, st.again g l e true = false → l = false

theorem topmost_iteratesAtBottom : IteratesAtBottom Iter.topmost := by
  intro g l e h; simpa [Iter.topmost] using h

theorem bottom_looping (c : Config A B F) (hc : IteratesAtBottom c.strategy) (P : A → Comp A B B) :
    ∀ n, (∀ a₀ s b s', fixCall c P n a₀ s = some (b, s') → s.stack = [] → s.looping = false → s'.looping = false) ∧
      (∀ a₀ a s b s', frame c P n a₀ a s = some (b, s') → s.stack = [] → s.looping = false → s'.looping = false)
  | 0 => ⟨fun _ _ _ _ h => by simp [fixCall] at h, fun _ _ _ _ _ h => by simp [frame] at h⟩
  | n + 1 => by
    have ih := bottom_looping c hc P n
    refine ⟨fun a₀ s b s' h hs hl => ?_, fun a₀ a s b s' h hs hl => ?_⟩
    · -- at the empty stack, no instance is active: the call is answered with a stable entry or analyzed
      have hna : active s (c.key a₀) = false := by simp [active, hs]
      simp only [fixCall, hna, Bool.false_eq_true, if_false] at h
      repeat' split at h
      all_goals first
        | exact ih.2 _ _ _ _ _ h hs hl
        | (simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h; exact hl)
        | (cases c.onlyWriteInCacheWhenRecurrent <;> simp only [Bool.false_eq_true, if_true, if_false] at h <;>
            split at h <;> first
            | exact ih.2 _ _ _ _ _ h hs hl
            | (simp only [Option.some.injEq, Prod.mk.injEq] at h; obtain ⟨rfl, rfl⟩ := h; exact hl))
    · simp only [frame] at h
      split at h
      · contradiction
      · rename_i r s₁ hbody
        generalize popFrame c ⟨s.cnt, c.key a₀, a, s.ver (c.key a₀), s.inVer (c.key a₀)⟩ r s₁ = p at h
        obtain ⟨v, grown, s₂⟩ := p
        simp only [hs, List.isEmpty_nil] at h
        split at h
        · exact ih.1 _ _ _ _ h rfl hl
        · rename_i hagain
          simp only [Option.some.injEq, Prod.mk.injEq] at h
          obtain ⟨rfl, rfl⟩ := h
          simp only [hl, Bool.false_or]
          exact hc _ _ _ (by simpa using hagain)

/-- With `topmost` (and every strategy that iterates at the empty stack whenever something grew), `run` returns every
result of the analysis, and the result is sound. -/
theorem bottom_sound {C : Type} [CompleteLattice C] (S : Semantics A B C) (c : Config A B F)
    (hc : IteratesAtBottom c.strategy) {n : Nat} {a₀ : A} {b : B} {s' : State A B F}
    (h : fixCall c S.prog n a₀ init = some (b, s')) : lfp S.eval a₀ ≤ S.γ b := by
  have hl := (bottom_looping c hc S.prog n).1 _ _ _ _ h rfl rfl
  apply run_sound S c (s' := s')
  unfold run
  rw [h]
  simp only [hl, Bool.false_eq_true, if_false]

/-- **Soundness of `StackedFrames` with `topmost`**: every result of the analysis is sound. -/
theorem topmost_sound {C : Type} [CompleteLattice C] (S : Semantics A B C) (c : Config A B F)
    (hc : c.strategy = Iter.topmost) {n : Nat} {a₀ : A} {b : B} {s' : State A B F}
    (h : fixCall c S.prog n a₀ init = some (b, s')) : lfp S.eval a₀ ≤ S.γ b :=
  bottom_sound S c (hc ▸ topmost_iteratesAtBottom) h

end Frames
end MF
