import MonotoneFixpoint.Justified
import MonotoneFixpoint.Algorithm

/-!
# The iteration strategies `innermost`, `outermost` and `topmost`

This file models the iteration strategies of `sturdy.fix.iter` (`Innermost.scala`, `Outermost.scala`,
`Topmost.scala`), together with the stack and cache that they use (`StackedStates.scala`) and stack widening
(`ContextualInStateWidening`, `φ_stackWiden`), as one executable algorithm, and proves it sound with respect to the
collecting semantics (`solve_sound`), as Theorems 5.7 and 5.8 of the paper state for `φ_innermost` and
`φ_outermost`.

The programs of the abstract interpreter may read a global state `g : K → V` (`RComp`), e.g., the global heap of the
constant analysis. The global state is fixed during a run of the algorithm (a round, see `Rounds.lean`). The
algorithm records which parts of the global state the analysis of every call reads (`ReadTracker`), such that cache
entries can be kept across rounds in which these parts do not change.

The algorithm answers a request of a call `a₀` (`fixCall`) as follows:
1. it widens the call to `a ⊒ a₀`, depending on the stack (`StackWidening`);
2. if `a` is on the stack, the call is recurrent: it is added to the SCG (`corecurrentCalls`) and to the dependencies
   of the current frame (`frameDeps`), and answered with its cache entry (`⊥` if there is none);
3. if `a` has a stable cache entry, it is answered with that entry (`readPriorOutput`), and the reads of the entry are
   added to the reads of the current frame (`ReadTracker.reuse`); otherwise, if `a` has an unstable entry that may be
   read (`Config.readUnstable`, `storeIntermediateOutput`), it is answered with that entry, and the dependencies and
   reads of the entry are added to those of the current frame (`dependOn(resolveDep(entry))`);
4. if the restart rule (`Restart`, `Opts.restartFrames`) chooses a frame `t` on the stack for `a` (in the analysis: the
   frame of the same method, whose in-state does not cover the in-state of `a`), `a` is not analyzed: the frames above
   `t` are abandoned (their requests are answered with `⊥` and `looping` is set, so nothing becomes stable), and when
   `t` is popped, the call `join t a ⊒ t` is requested instead and its result answers the request of `t`;
5. otherwise `a` is analyzed in a new frame (`frame`): its program runs with `a` on the stack, and when the frame is
   popped (`popFrame`) and `a` recurred, the result is widened into the cache entry of `a`. The entry grows if the
   result is not below it. If the stability rule (`Stability`) allows it and nothing grew, the entry becomes stable
   (`markPermanentlyStable`). If `a` did not recur, the result is stored as a stable entry if the stability rule
   allows it (`storeNonrecursiveOutput`). The strategy (`Strategy.again`) decides whether to analyze `a` again:
   `innermost` if its entry grew, `outermost` if something grew and no recurrent call is left on the stack (the head
   of an outermost SCG), `topmost` if something grew and the stack is empty. The dependencies and reads of the frame
   are added to those of the enclosing frame. The result of the frame becomes an unstable entry that may be read,
   with the dependencies of the frame, if nothing grew without being iterated on (`popUnstable`).

## Unstable entries

An unstable entry is justified relative to the hypotheses that the recurrent calls on which it depends are answered
by their current cache entries (`UnstableOK`), as the certificate of a frame. When the frame of such a call `a` is
popped, the entries that depend on `a` are kept only if the result of `a` is below its cache entry and justified:
then the hypothesis about `a` is discharged, and the entries depend on the dependencies of the frame of `a` instead
(`popUnstable_ok`). Otherwise (the entry of `a` grew, or the frame of `a` was abandoned or restarted, which sets
`looping`) they are removed. In particular, a restart removes the entries that depend on the restarted frame, e.g.,
those computed with a recurrent call of that frame answered with `⊥` (`IterationExample.lean`, `pprog`).

## Stability per frame

The stability rule decides with the recurrent calls that remain on the stack (`scg`) and the recurrent calls below the
frame on which the result of the frame depends (`deps`, the calls on the stack whose cache entries answered requests
of the frame or of frames above it). The rule of `Innermost` without `Opts.perFrameStability` is `Stability.global`
(no recurrent call is left on the stack, `!stack.hasRecurrentCalls`); with `Opts.perFrameStability`, it is
`Stability.perFrame` (the result of the frame does not depend on a call below it, `stack.lastPopIndependent`). Every
rule is sound that only allows stability if no dependency is left (`Stability.ok`), given that the dependencies are
recurrent calls.

## Soundness

`solve_sound`: for *every* strategy, stack widening, widening operator and stability rule, if the algorithm returns a
result, the result over-approximates the collecting semantics of the initial call. The iteration order only affects
precision and performance, as the paper states. The proof follows the argument of Theorem 5.7: unstable results only
occur within SCGs, and they are not returned until the SCG has stabilized. Formally, every result comes with a
certificate (`Cert`): a set of results that is justified relative to the hypotheses that the recurrent calls on which
the frame depends are answered correctly by their cache entries (`Hyp`), using only the parts of the global state
that the frame read (`JustifiedRelR`). When a call is popped with a result below its cache entry, its hypothesis is
discharged (`discharge`); when no dependency is left, the result is justified without hypotheses and can be marked
stable; when the stack is empty, no hypotheses remain and `justified_sound` applies. Results that grew and were not
iterated on (`outermost` and `topmost` do not iterate on inner calls) carry no certificate; they are marked by
`looping`, and the strategy must iterate before the stack is empty. `solve` checks this, and `solve_isSome` shows that
the check succeeds for the three strategies.

Every stable cache entry is justified using only the parts of the global state that it recorded as read (`Inv`):
`Rounds.lean` uses this to keep the entries whose reads did not change across rounds. The algorithm may therefore
start with a cache of such entries (`start`).

## Relation to the Scala implementation

* Calls `A` and results `B` include the in- and out-states of the analysis (`Dom` and `state.In`, `Codom` and
  `state.Out`); restoring the analysis state before an iteration (`state.setAllState`) is implicit.
* Unstable entries that may be read are kept apart from the cache entries of recurrent calls (`ucache`); in
  `StackedStates` both are the `Unstable` entries of `outCache`. The model only stores the result of a frame as an
  unstable entry if nothing grew in it without being iterated on; `StackedStates` stores it in any case, and reads
  entries computed while something was looping only in iterations whose results are not used (informal).
* The model removes the unstable entries that depend on a call whose frame is popped without discharging it, which
  needs to know exactly on which calls an entry depends. `StackedStates` only keeps the lowest stack height on which
  an entry depends (`OutCacheEntry.dep`), and the height of a popped frame only for one level (`resolveDep`, `-1`
  otherwise), and invalidates entries along `dependencies` when a frame iterates (`invalidateCache`). This does not
  meet the condition after a restart: entries that depend on the restarted frame, but whose lowest dependency is
  unknown, stay readable (the false negatives of `topmost` with restarts in javacc, see `QualitasCallGraphs.md` of sturdy-jvm-bytecode).
* The dependencies are sets of calls; `StackedStates` only keeps the lowest stack height on which a frame depends
  (`frameDeps`), which decides the same rule: a frame depends on no call below it iff the lowest height is its own.
* Entries are marked stable whenever the stability rule allows it; the Scala `Topmost` only marks entries of the
  topmost call stable.
* `looping` is saved and restored per frame, which makes the proof compositional. The Scala implementation uses a
  global flag `someComponentIsLooping`; for the three strategies, the flag is false whenever a frame starts that
  iterates, so the two should agree (argued informally, not proven).
* The algorithm takes fuel; termination (Theorem 2.1) is not formalized. Without stack widening, infinite call chains
  exhaust the fuel (`IterationExample.lean`).
-/

set_option linter.unusedVariables false
set_option linter.unusedSectionVars false

namespace MF

/-! ## Computations that read a global state -/

/-- A computation with requests of recursive calls `A` answered by results `B` and reads of a global state `K → V`,
yielding `R`. -/
inductive RComp (A B K V R : Type) : Type where
  | ret : R → RComp A B K V R
  | call : A → (B → RComp A B K V R) → RComp A B K V R
  | read : K → (V → RComp A B K V R) → RComp A B K V R

namespace RComp
variable {A B K V R : Type}

/-- The computation in the global state `g`: its reads are answered by `g`. -/
def resolve (g : K → V) : RComp A B K V R → Comp A B R
  | ret r => .ret r
  | call a k => .call a (fun b => (k b).resolve g)
  | read x k => (k (g x)).resolve g

/-- A computation without reads. -/
def ofComp : Comp A B R → RComp A B K V R
  | .ret r => ret r
  | .call a k => call a (fun b => ofComp (k b))

theorem resolve_ofComp (g : K → V) (P : Comp A B R) : (ofComp P : RComp A B K V R).resolve g = P := by
  induction P with
  | ret r => rfl
  | call a k ih => simp only [ofComp, resolve, ih]

/-- `RunsR g Rd ans P r`: the computation `P` yields `r` in the global state `g` when each request `a` is answered with
some `b` such that `ans a b`, and it only reads the parts `Rd` of the global state. -/
inductive RunsR (g : K → V) (Rd : List K) (ans : A → B → Prop) : RComp A B K V R → R → Prop where
  | ret (r : R) : RunsR g Rd ans (.ret r) r
  | call (a : A) (k : B → RComp A B K V R) (b : B) (r : R) :
      ans a b → RunsR g Rd ans (k b) r → RunsR g Rd ans (.call a k) r
  | read (x : K) (k : V → RComp A B K V R) (r : R) :
      x ∈ Rd → RunsR g Rd ans (k (g x)) r → RunsR g Rd ans (.read x k) r

theorem RunsR.mono {g : K → V} {Rd Rd' : List K} {ans ans' : A → B → Prop} (hR : ∀ x, x ∈ Rd → x ∈ Rd')
    (h : ∀ a b, ans a b → ans' a b) {P : RComp A B K V R} {r : R} (hr : RunsR g Rd ans P r) : RunsR g Rd' ans' P r := by
  induction hr with
  | ret r => exact .ret r
  | call a k b r hab _ ih => exact .call a k b r (h a b hab) ih
  | read x k r hx _ ih => exact .read x k r (hR x hx) ih

/-- A computation that only reads `Rd` yields the same result in every global state that agrees on `Rd`. -/
theorem RunsR.transfer {g g' : K → V} {Rd : List K} {ans : A → B → Prop} (hg : ∀ x, x ∈ Rd → g x = g' x)
    {P : RComp A B K V R} {r : R} (hr : RunsR g Rd ans P r) : RunsR g' Rd ans P r := by
  induction hr with
  | ret r => exact .ret r
  | call a k b r hab _ ih => exact .call a k b r hab ih
  | read x k r hx _ ih => exact .read x k r hx (hg x hx ▸ ih)

theorem RunsR.resolve {g : K → V} {Rd : List K} {ans : A → B → Prop} {P : RComp A B K V R} {r : R}
    (hr : RunsR g Rd ans P r) : Comp.Runs ans (P.resolve g) r := by
  induction hr with
  | ret r => exact .ret r
  | call a k b r hab _ ih => exact .call a (fun b => (k b).resolve g) b r hab ih
  | read x k r hx _ ih => exact ih

end RComp

/-! ## Justified sets that read parts of the global state -/

section JustifiedR
variable {A B K V : Type} [Poset A] [Poset B]

/-- `J` is justified relative to the hypotheses `H` in the global state `g`, reading only the parts `Rd` of the global
state: the program of every call in `J` yields its result in `J` when every request is answered by a result covered
by `J` or `H`. -/
def JustifiedRelR (P : A → RComp A B K V B) (g : K → V) (Rd : List K) (J H : A → B → Prop) : Prop :=
  ∀ a b, J a b → RComp.RunsR g Rd (Covered (RUnion J H)) (P a) b

variable {P : A → RComp A B K V B} {g : K → V}

theorem justifiedRelR_empty (Rd : List K) (H : A → B → Prop) : JustifiedRelR P g Rd REmpty H := fun _ _ h => nomatch h

theorem justifiedRelR_mono {Rd Rd' : List K} {J H H' : A → B → Prop} (hR : ∀ x, x ∈ Rd → x ∈ Rd')
    (hH : ∀ a b, H a b → H' a b) (hJ : JustifiedRelR P g Rd J H) : JustifiedRelR P g Rd' J H' := fun a b h =>
  RComp.RunsR.mono hR (fun _ _ => covered_mono fun _ _ h => h.elim Or.inl (fun h => Or.inr (hH _ _ h))) (hJ a b h)

theorem justifiedRelR_union {Rd : List K} {J₁ J₂ H : A → B → Prop} (h₁ : JustifiedRelR P g Rd J₁ H)
    (h₂ : JustifiedRelR P g Rd J₂ H) : JustifiedRelR P g Rd (RUnion J₁ J₂) H := by
  intro a b h
  have mono₁ : ∀ x y, RUnion J₁ H x y → RUnion (RUnion J₁ J₂) H x y :=
    fun x y h => h.elim (fun h => Or.inl (Or.inl h)) Or.inr
  have mono₂ : ∀ x y, RUnion J₂ H x y → RUnion (RUnion J₁ J₂) H x y :=
    fun x y h => h.elim (fun h => Or.inl (Or.inr h)) Or.inr
  cases h with
  | inl h => exact RComp.RunsR.mono (fun _ h => h) (fun _ _ => covered_mono mono₁) (h₁ a b h)
  | inr h => exact RComp.RunsR.mono (fun _ h => h) (fun _ _ => covered_mono mono₂) (h₂ a b h)

theorem justifiedRelR_insert {Rd : List K} {J H : A → B → Prop} {a : A} {r : B} (hJ : JustifiedRelR P g Rd J H)
    (hr : RComp.RunsR g Rd (Covered (RUnion J H)) (P a) r) : JustifiedRelR P g Rd (RInsert J a r) H := by
  have mono : ∀ x y, RUnion J H x y → RUnion (RInsert J a r) H x y :=
    fun x y h => h.elim (fun h => Or.inl (Or.inl h)) Or.inr
  intro x y h
  cases h with
  | inl h => exact RComp.RunsR.mono (fun _ h => h) (fun _ _ => covered_mono mono) (hJ x y h)
  | inr h => obtain ⟨rfl, rfl⟩ := h; exact RComp.RunsR.mono (fun _ h => h) (fun _ _ => covered_mono mono) hr

/-- **Discharging a hypothesis** (as `discharge`). -/
theorem dischargeR {Rd : List K} {J H H' : A → B → Prop} {d : A} {e : B} (hJ : JustifiedRelR P g Rd J H')
    (hH : ∀ x y, H' x y → H x y ∨ (x = d ∧ y = e)) (hd : Covered J d e) : JustifiedRelR P g Rd J H := by
  intro a b h
  apply RComp.RunsR.mono (fun _ h => h) _ (hJ a b h)
  intro x y ⟨x', y', hx, hxy, hy⟩
  cases hxy with
  | inl hj => exact ⟨x', y', hx, Or.inl hj, hy⟩
  | inr hh =>
    cases hH x' y' hh with
    | inl hh => exact ⟨x', y', hx, Or.inr hh, hy⟩
    | inr e' =>
      obtain ⟨rfl, rfl⟩ := e'
      obtain ⟨x'', y'', hx'', hj, hy''⟩ := hd
      exact ⟨x'', y'', le_trans hx hx'', Or.inl hj, le_trans hy'' hy⟩

/-- A justified set that reads only `Rd` is justified in every global state that agrees on `Rd`. -/
theorem justifiedRelR_transfer {g' : K → V} {Rd : List K} {J H : A → B → Prop} (hg : ∀ x, x ∈ Rd → g x = g' x)
    (hJ : JustifiedRelR P g Rd J H) : JustifiedRelR P g' Rd J H := fun a b h =>
  RComp.RunsR.transfer hg (hJ a b h)

/-- A justified set in the global state `g` is justified for the abstract interpreter in the global state `g`. -/
theorem justified_of_justifiedRelR {C : Type} [CompleteLattice C] (S : Semantics A B C)
    (hprog : ∀ a, (P a).resolve g = S.prog a) {Rd : List K} {J : A → B → Prop} (hJ : JustifiedRelR P g Rd J REmpty) :
    Justified S J := fun a b h => hprog a ▸ (hJ a b h).resolve

end JustifiedR

namespace Iter

/-- The state of the algorithm (`StackedStates` and the iteration strategies of `sturdy.fix.iter`). -/
structure State (A B K W : Type) where
  /-- The calls whose analysis is in progress (`StackedStates.stack`). -/
  stack : List A
  /-- The cache, with a stability flag and the parts of the global state that the computation of the entry read
  (`StackedStates.outCache`, `OutCacheEntry.reads`). -/
  cache : A → Option (Bool × B × List K)
  /-- The calls on the stack that recurred (`StackedStates.corecurrentCalls`, the SCG of the paper). -/
  scg : List A
  /-- The recurrent calls on whose cache entries the current frame depends (`StackedStates.frameDeps`). -/
  deps : List A
  /-- The parts of the global state that the current frame read (the collector of `ReadTracker`). -/
  reads : List K
  /-- The state of the stack widening (`ContextualInStateWidening`). -/
  wst : W
  /-- Whether the current iteration produced a result that grew and was not iterated on
  (`someComponentIsLooping`). -/
  looping : Bool
  /-- A pending restart (`StackedStates.restart`): the frame on the stack whose analysis is abandoned, and the call
  with which it is analyzed again. -/
  grow : Option (A × A)
  /-- The unstable cache entries that may be read (`storeIntermediateOutput`, `OutCacheEntry.mayReadEntry`): the
  result of a popped frame, its reads, and the recurrent calls on the stack on whose cache entries it depends. -/
  ucache : A → Option (B × List K × List A)

/-- A stack widening operator (`InStateWidening`, `∇_Stack`): replaces a call by an upper bound, depending on the
stack and its own state. -/
structure StackWidening (A W : Type) [Poset A] where
  widen : W → List A → A → A × W
  le : ∀ w S a, a ≤ (widen w S a).1

/-- No stack widening (`FiniteInStateWidening`). -/
def StackWidening.none {A : Type} [Poset A] : StackWidening A Unit := ⟨fun w _ a => (a, w), fun _ _ a => le_refl a⟩

/-- The stack widening of the former `Opts` 10 (removed, superseded by 11): a call `a` is widened with the frame `t` on the stack that `pick` chooses
for it (in the analysis, the active frame of the same loop head) to an upper bound `join t a` (the join of the
in-states). A call that the frame covers is then a recurrent call of that frame, and otherwise the new frame has the
joined in-state, so the in-states of the frames of a loop head grow along the stack. -/
def StackWidening.joinActive {A : Type} [Poset A] (pick : List A → A → Option A) (join : A → A → A)
    (le : ∀ t a, a ≤ join t a) : StackWidening A Unit where
  widen w S a := match pick S a with
    | .some t => (join t a, w)
    | .none => (a, w)
  le w S a := by
    cases h : pick S a with
    | none => simp only [h]; exact le_refl a
    | some t => simp only [h]; exact le t a

/-- A restart rule (`Opts.restartFrames`): for a request of a call `a` that is not on the stack, `target` may choose a
frame `t` on the stack (the frame of the same method with an in-state that does not cover the in-state of `a`).
Instead of analyzing `a` in a new frame above `t`, the analysis of the frames above `t` is abandoned and `t` is
analyzed again with the call `join t a`, an upper bound of `t` (in the analysis, the join of the in-states). The
recursion then does not unfold: a method has at most one frame on the stack, whose in-state grows. -/
structure Restart (A : Type) [Poset A] where
  target : List A → A → Option A
  join : A → A → A
  le : ∀ t a, t ≤ join t a
  /-- Only frames on the stack are restarted. -/
  target_mem : ∀ S a t, target S a = some t → t ∈ S

/-- No restarts. -/
def Restart.none {A : Type} [Poset A] : Restart A :=
  ⟨fun _ _ => Option.none, fun t _ => t, fun t _ => le_refl t, fun _ _ _ h => nomatch h⟩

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

/-- A stability rule: decides, when a frame is popped, whether its result may become stable, depending on the
recurrent calls that remain on the stack (`scg`) and the recurrent calls on which the result depends (`deps`, a
subset of `scg`). It may only allow stability if the result depends on no recurrent call. -/
structure Stability (A : Type) where
  stable : (scg deps : List A) → Bool
  ok : ∀ scg deps, stable scg deps = true → (∀ d, d ∈ deps → d ∈ scg) → ∀ d, d ∉ deps

/-- `Innermost` without `Opts.perFrameStability`: stable if no recurrent call is left on the stack
(`!stack.hasRecurrentCalls`). -/
def Stability.global {A : Type} : Stability A where
  stable scg _ := scg.isEmpty
  ok scg deps h hsub d hd := by
    simp only [List.isEmpty_iff] at h
    exact nomatch (h ▸ hsub d hd : d ∈ ([] : List A))

/-- `Innermost` with `Opts.perFrameStability`: stable if the result does not depend on a call below the frame
(`stack.lastPopIndependent`). -/
def Stability.perFrame {A : Type} : Stability A where
  stable _ deps := deps.isEmpty
  ok scg deps h hsub d hd := by
    simp only [List.isEmpty_iff] at h
    exact nomatch (h ▸ hd : d ∈ ([] : List A))

/-- The configuration of the algorithm. -/
structure Config (A B W : Type) [Poset A] [Lattice B] where
  strategy : Strategy
  stackWiden : StackWidening A W
  /-- The widening operator of cache entries (`Widen[Codom]`, `widenOut`). -/
  widenB : UpperBound B
  /-- The stability rule (`Opts.perFrameStability`). -/
  stability : Stability A
  /-- The restart rule (`Opts.restartFrames`). -/
  restart : Restart A := Restart.none
  /-- Whether requests are answered with unstable cache entries (`storeIntermediateOutput`). -/
  readUnstable : Bool := false

variable {A B K V W : Type} [Poset A] [Lattice B] [DecidableEq A] [∀ x y : B, Decidable (x ≤ y)]

/-- The value of a cache entry; missing entries are `⊥` (a `RecurrentCall` in Scala). -/
def entryVal : Option (Bool × B × List K) → B
  | some (_, b, _) => b
  | none => ⊥

def setEntry (q : A → Option (Bool × B × List K)) (a : A) (e : Bool × B × List K) : A → Option (Bool × B × List K) :=
  fun x => if x = a then some e else q x

/-- Inserts an element into a list if it is not in it. -/
def ins (a : A) (l : List A) : List A := if a ∈ l then l else a :: l

theorem mem_ins {a d : A} {l : List A} : d ∈ ins a l ↔ d = a ∨ d ∈ l := by
  unfold ins
  split
  · constructor
    · exact Or.inr
    · rintro (rfl | h) <;> assumption
  · simp

/-- Runs the program of a call in the global state `g`, answering its requests with `ans` and recording its reads. -/
def runBody (g : K → V) (ans : A → State A B K W → Option (B × State A B K W)) :
    RComp A B K V B → State A B K W → Option (B × State A B K W)
  | .ret r, s => some (r, s)
  | .call a k, s =>
    match ans a s with
    | none => none
    | some (b, s') => runBody g ans (k b) s'
  | .read x k, s => runBody g ans (k (g x)) { s with reads := x :: s.reads }

/-- Pops the frame of call `a` with result `r` (`StackedStates.pop`): if `a` recurred, the result is widened into the
cache entry of `a`; the entry is marked stable if the stability rule allows it and nothing grew. If `a` did not recur,
the result is stored as a stable entry if the stability rule allows it and nothing grew (`storeNonrecursiveOutput`).
Entries record the reads of the frame. Returns the result, whether the cache entry grew, and the new state. -/
def popFrame (c : Config A B W) (a : A) (r : B) (s : State A B K W) : B × Bool × State A B K W :=
  if a ∈ s.scg then
    let scg' := s.scg.filter (fun x => x ≠ a)
    let deps' := s.deps.filter (fun x => x ≠ a)
    match s.cache a with
    | some (_, e, _) =>
      if r ≤ e then
        (r, false,
          { s with
            scg := scg',
            deps := deps',
            cache := if c.stability.stable scg' deps' && !s.looping then setEntry s.cache a (true, e, s.reads)
                     else s.cache })
      else
        (c.widenB.op e r, true,
          { s with
            scg := scg',
            deps := deps',
            cache := setEntry s.cache a (false, c.widenB.op e r, s.reads),
            looping := true })
    | none =>
      (r, true,
        { s with
          scg := scg',
          deps := deps',
          cache := setEntry s.cache a (false, r, s.reads),
          looping := true })
  else
    (r, false, if c.stability.stable s.scg s.deps && !s.looping then { s with cache := setEntry s.cache a (true, r, s.reads) }
               else s)

/-- The unstable entries after the frame of `a` is popped from the state `s₁` with the outcome `p` of `popFrame`
(`StackedStates.pop`, `invalidateCache`). The result of the frame becomes the unstable entry of `a` if it is justified
(nothing grew without being iterated on), depending on the dependencies of the frame. The other entries that depend
on `a` either have the hypothesis about `a` discharged, if the result of `a` is below its cache entry and justified,
and depend on the dependencies of the frame of `a` and read its reads instead, or are removed (`a` grew, or the frame
was abandoned or restarted). -/
def popUnstable (a : A) (s₁ : State A B K W) (p : B × Bool × State A B K W) : A → Option (B × List K × List A) :=
  fun x =>
    if x = a then (if p.2.2.looping then none else some (p.1, s₁.reads, p.2.2.deps))
    else match s₁.ucache x with
      | none => none
      | some (b, rd, ds) =>
        if a ∈ ds then
          (if a ∈ s₁.scg && !p.2.1 && !s₁.looping then
            some (b, rd ++ s₁.reads, ds.filter (fun d => d ≠ a) ++ p.2.2.deps)
           else none)
        else some (b, rd, ds)

mutual
/-- Answers a request of call `a₀` (`Innermost.apply`, `StackedStates.push`): widens the call; answers recurrent calls
with their cache entry and stable calls with their stable cache entry; analyzes all other calls in a new frame. -/
def fixCall (c : Config A B W) (prog : A → RComp A B K V B) (g : K → V) :
    Nat → A → State A B K W → Option (B × State A B K W)
  | 0, _, _ => none
  | n + 1, a₀, s =>
    match s.grow with
    | some _ => some (⊥, { s with looping := true })
    | none =>
    let aw := c.stackWiden.widen s.wst s.stack a₀
    let a := aw.1
    let s := { s with wst := aw.2 }
    if a ∈ s.stack then
      some (entryVal (s.cache a), { s with scg := ins a s.scg, deps := ins a s.deps })
    else
      match s.cache a with
      | some (true, b, rd) => some (b, { s with reads := rd ++ s.reads })
      | _ =>
        match (if c.readUnstable then s.ucache a else none) with
        | some (b, rd, ds) => some (b, { s with reads := rd ++ s.reads, deps := ds ++ s.deps })
        | none =>
        match c.restart.target s.stack a with
        | some t => some (⊥, { s with grow := some (t, c.restart.join t a), looping := true })
        | none => frame c prog g n a s

/-- Analyzes call `a` in a new frame, and again as long as the iteration strategy says so (`Innermost.step`). The
dependencies and reads of the frame are added to those of the enclosing frame. -/
def frame (c : Config A B W) (prog : A → RComp A B K V B) (g : K → V) :
    Nat → A → State A B K W → Option (B × State A B K W)
  | 0, _, _ => none
  | n + 1, a, s =>
    match runBody g (fixCall c prog g n) (prog a)
        { s with stack := a :: s.stack, looping := false, deps := [], reads := [] } with
    | none => none
    | some (r, s₁) =>
      let p := popFrame c a r s₁
      let s₂ := { p.2.2 with stack := s.stack, deps := s.deps ++ p.2.2.deps, reads := s.reads ++ p.2.2.reads,
                             ucache := popUnstable a s₁ p }
      match s₂.grow with
      | some (t, a') =>
        if t = a then fixCall c prog g n a' { s₂ with grow := none, looping := s.looping }
        else some (p.1, { s₂ with looping := true })
      | none =>
      if c.strategy.again p.2.1 s₂.looping s₂.scg.isEmpty s.stack.isEmpty then
        frame c prog g n a { s₂ with looping := s.looping }
      else
        some (p.1, { s₂ with looping := s.looping || s₂.looping })
end

/-- The state at the start of a run, with the cache `q` (`init` for an empty cache). -/
def start (w : W) (q : A → Option (Bool × B × List K)) : State A B K W :=
  ⟨[], q, [], [], [], w, false, none, fun _ => none⟩

/-- The initial state with an empty cache. -/
def init (w : W) : State A B K W := start w (fun _ => none)

/-- Analyzes call `a₀` with fuel `n`, starting with the cache `q`. Returns `none` if it runs out of fuel or if a result
that grew was not iterated on (which does not happen for the three strategies, see `solve_isSome`). -/
def run (c : Config A B W) (prog : A → RComp A B K V B) (g : K → V) (n : Nat) (w : W)
    (q : A → Option (Bool × B × List K)) (a₀ : A) : Option (B × State A B K W) :=
  match fixCall c prog g n a₀ (start w q) with
  | some (b, s) => if s.looping then none else some (b, s)
  | none => none

/-- The fixpoint algorithm: analyzes call `a₀` with fuel `n` and an empty cache. -/
def solve (c : Config A B W) (prog : A → RComp A B K V B) (g : K → V) (n : Nat) (w : W) (a₀ : A) : Option B :=
  (run c prog g n w (fun _ => none) a₀).map Prod.fst

/-! ## Soundness -/

section Soundness
variable (P : A → RComp A B K V B) (g : K → V) (c : Config A B W)

/-- The hypotheses of a state: recurrent calls on which the current frame depends, answered with their cache
entries. -/
def Hyp (s : State A B K W) : A → B → Prop := fun a b => a ∈ s.deps ∧ b = entryVal (s.cache a)

/-- A cache whose stable entries are justified, reading only the parts of the global state that they recorded. -/
def StableOK (q : A → Option (Bool × B × List K)) : Prop :=
  ∀ a b rd, q a = some (true, b, rd) → ∃ J, JustifiedRelR P g rd J REmpty ∧ Covered J a b

/-- The hypotheses that the recurrent calls `ds` are answered with their cache entries in `q`. -/
def HypL (ds : List A) (q : A → Option (Bool × B × List K)) : A → B → Prop := fun a b => a ∈ ds ∧ b = entryVal (q a)

/-- Unstable entries that may be read are justified relative to the hypotheses about the recurrent calls on which they
depend, which are recurrent calls on the stack (`scg`), reading only the parts of the global state that they
recorded. -/
def UnstableOK (scg : List A) (q : A → Option (Bool × B × List K)) (u : A → Option (B × List K × List A)) : Prop :=
  ∀ a b rd ds, u a = some (b, rd, ds) → (∀ d, d ∈ ds → d ∈ scg) ∧
    ∃ J, JustifiedRelR P g rd J (HypL ds q) ∧ Covered (RUnion J (HypL ds q)) a b

/-- The invariant: recurrent calls are on the stack, dependencies are recurrent calls, and stable and readable
unstable cache entries are justified. -/
structure Inv (s : State A B K W) : Prop where
  scg : ∀ a, a ∈ s.scg → a ∈ s.stack
  deps : ∀ a, a ∈ s.deps → a ∈ s.scg
  stable : StableOK P g s.cache
  /-- A pending restart analyzes the frame again with an upper bound of its call. -/
  grow : ∀ t a', s.grow = some (t, a') → t ≤ a'
  unstable : UnstableOK P g s.scg s.cache s.ucache

theorem unstableOK_mono_scg {scg scg' : List A} {q : A → Option (Bool × B × List K)}
    {u : A → Option (B × List K × List A)} (h : ∀ d, d ∈ scg → d ∈ scg') (hu : UnstableOK P g scg q u) :
    UnstableOK P g scg' q u := fun a b rd ds he =>
  let ⟨hs, hj⟩ := hu a b rd ds he
  ⟨fun d hd => h d (hs d hd), hj⟩

theorem unstableOK_empty (scg : List A) (q : A → Option (Bool × B × List K)) :
    UnstableOK P g (B := B) (K := K) scg q (fun _ => none) := fun _ _ _ _ h => nomatch h

/-- The analysis of a call from state `s` to state `s'` leaves the stack and the cache entries of calls on the stack
unchanged, and only adds recurrent calls, dependencies, reads and changes. -/
structure Frame (s s' : State A B K W) : Prop where
  stack : s'.stack = s.stack
  cache : ∀ d, d ∈ s.stack → s'.cache d = s.cache d
  scg : ∀ d, d ∈ s.scg → d ∈ s'.scg
  deps : ∀ d, d ∈ s.deps → d ∈ s'.deps
  reads : ∀ x, x ∈ s.reads → x ∈ s'.reads
  looping : s.looping = true → s'.looping = true

theorem Frame.refl (s : State A B K W) : Frame s s := ⟨rfl, fun _ _ => rfl, fun _ h => h, fun _ h => h, fun _ h => h, id⟩

theorem Frame.trans {s₁ s₂ s₃ : State A B K W} (h₁ : Frame s₁ s₂) (h₂ : Frame s₂ s₃) : Frame s₁ s₃ where
  stack := h₂.stack.trans h₁.stack
  cache d hd := (h₂.cache d (h₁.stack ▸ hd)).trans (h₁.cache d hd)
  scg d hd := h₂.scg d (h₁.scg d hd)
  deps d hd := h₂.deps d (h₁.deps d hd)
  reads x hx := h₂.reads x (h₁.reads x hx)
  looping h := h₂.looping (h₁.looping h)

theorem looping_false_of_frame {s s' : State A B K W} (hf : Frame s s') (h : s'.looping = false) :
    s.looping = false := by
  cases e : s.looping
  · rfl
  · rw [hf.looping e] at h; exact absurd h (by decide)

theorem hyp_mono {s s' : State A B K W} (hi : Inv P g s) (hf : Frame s s') : ∀ a b, Hyp s a b → Hyp s' a b :=
  fun a b ⟨ha, hb⟩ => ⟨hf.deps a ha, by rw [hb, hf.cache a (hi.scg a (hi.deps a ha))]⟩

/-- The certificate of a result `b` of a request `a`: if nothing grew without being iterated on, `b` is covered by a
set that is justified relative to the hypotheses, reading only the reads of the frame. -/
def Cert (s' : State A B K W) (a : A) (b : B) : Prop :=
  s'.looping = false → ∃ J, JustifiedRelR P g s'.reads J (Hyp s') ∧ Covered (RUnion J (Hyp s')) a b

def CallOK (n : Nat) : Prop :=
  ∀ a₀ s b s', fixCall c P g n a₀ s = some (b, s') → Inv P g s → Inv P g s' ∧ Frame s s' ∧ Cert P g s' a₀ b

def FrameOK (n : Nat) : Prop :=
  ∀ a s b s', frame c P g n a s = some (b, s') → Inv P g s → a ∉ s.stack →
    Inv P g s' ∧ Frame s s' ∧ Cert P g s' a b

theorem runBody_ok {n : Nat} (hc : CallOK P g c n) (Q : RComp A B K V B) :
    ∀ s r s', runBody g (fixCall c P g n) Q s = some (r, s') → Inv P g s → Inv P g s' ∧ Frame s s' ∧
      (s'.looping = false → ∃ J, JustifiedRelR P g s'.reads J (Hyp s') ∧
        RComp.RunsR g s'.reads (Covered (RUnion J (Hyp s'))) Q r) := by
  induction Q with
  | ret r =>
    intro s r' s' h hi
    simp only [runBody, Option.some.injEq, Prod.mk.injEq] at h
    obtain ⟨rfl, rfl⟩ := h
    exact ⟨hi, Frame.refl _, fun _ => ⟨REmpty, justifiedRelR_empty _ _, .ret _⟩⟩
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
      have hm := hyp_mono P g hi₁ hf'
      refine ⟨RUnion J₁ J₂, justifiedRelR_union (justifiedRelR_mono hf'.reads hm hJ₁) hJ₂, ?_⟩
      apply RComp.RunsR.call a k b r
      · exact covered_mono (fun x y h => h.elim (fun h => Or.inl (Or.inl h)) (fun h => Or.inr (hm x y h))) hcov₁
      · exact RComp.RunsR.mono (fun _ h => h)
          (fun _ _ => covered_mono (fun x y h => h.elim (fun h => Or.inl (Or.inr h)) Or.inr)) hruns
  | read x k ih =>
    intro s r s' h hi
    simp only [runBody] at h
    have hi₁ : Inv P g { s with reads := x :: s.reads } := ⟨hi.scg, hi.deps, hi.stable, hi.grow, hi.unstable⟩
    obtain ⟨hi', hf', hc'⟩ := ih (g x) _ r s' h hi₁
    have hf₁ : Frame s { s with reads := x :: s.reads } :=
      ⟨rfl, fun _ _ => rfl, fun _ h => h, fun _ h => h, fun _ h => List.mem_cons_of_mem x h, id⟩
    refine ⟨hi', hf₁.trans hf', fun hl => ?_⟩
    obtain ⟨J, hJ, hruns⟩ := hc' hl
    exact ⟨J, hJ, .read x k r (hf'.reads x List.mem_cons_self) hruns⟩

theorem setEntry_ne (q : A → Option (Bool × B × List K)) {a x : A} (e : Bool × B × List K) (h : x ≠ a) :
    setEntry q a e x = q x := by
  simp [setEntry, h]

/-- The result of popping a frame. -/
structure PopOK (a : A) (s₁ : State A B K W) (p : B × Bool × State A B K W) : Prop where
  stack : p.2.2.stack = s₁.stack
  scg : ∀ d, d ∈ p.2.2.scg ↔ d ∈ s₁.scg ∧ d ≠ a
  deps : ∀ d, d ∈ p.2.2.deps ↔ d ∈ s₁.deps ∧ d ≠ a
  cache : ∀ d, d ≠ a → p.2.2.cache d = s₁.cache d
  reads : p.2.2.reads = s₁.reads
  looping : p.2.2.looping = (s₁.looping || p.2.1)
  stable : StableOK P g p.2.2.cache
  cert : p.2.2.looping = false → ∃ J, JustifiedRelR P g p.2.2.reads J (Hyp p.2.2) ∧ Covered (RUnion J (Hyp p.2.2)) a p.1
  /-- If `a` recurred, its result is below its cache entry and nothing grew, the hypothesis about `a` holds: its cache
  entry is covered by a set that is justified relative to the hypotheses of the popped frame. -/
  disch : a ∈ s₁.scg → p.2.1 = false → s₁.looping = false →
    ∃ J, JustifiedRelR P g s₁.reads J (Hyp p.2.2) ∧ Covered J a (entryVal (s₁.cache a))

theorem popFrame_ok {a : A} {r : B} {s₁ : State A B K W} (hi : Inv P g s₁)
    (hc : s₁.looping = false → ∃ J, JustifiedRelR P g s₁.reads J (Hyp s₁) ∧
      RComp.RunsR g s₁.reads (Covered (RUnion J (Hyp s₁))) (P a) r) :
    PopOK P g a s₁ (popFrame c a r s₁) := by
  -- stable entries after setting the entry of `a`
  have stable_set : ∀ (q : A → Option (Bool × B × List K)) (e : Bool × B × List K), StableOK P g q →
      (e.1 = false ∨ (∃ J, JustifiedRelR P g e.2.2 J REmpty ∧ Covered J a e.2.1)) → StableOK P g (setEntry q a e) := by
    intro q e hq he d b rd hd
    by_cases hda : d = a
    · subst hda
      have he' : e = (true, b, rd) := by simpa [setEntry] using hd
      subst he'
      cases he with
      | inl h => exact absurd h (by simp)
      | inr h => exact h
    · rw [setEntry_ne q e hda] at hd; exact hq d b rd hd
  -- the result of the frame, inserted into its certificate
  have hins : s₁.looping = false → ∃ J, JustifiedRelR P g s₁.reads J (Hyp s₁) ∧ J a r := by
    intro hl
    obtain ⟨J, hJ, hruns⟩ := hc hl
    exact ⟨RInsert J a r, justifiedRelR_insert hJ hruns, rinsert_mem J a r⟩
  -- without dependencies, there are no hypotheses
  have hnodeps : ∀ (deps : List A) (s : State A B K W) (J : A → B → Prop), (∀ d, d ∉ deps) → s.deps = deps →
      JustifiedRelR P g s.reads J (Hyp s) → JustifiedRelR P g s.reads J REmpty := by
    intro deps s J hnd hs hJ
    refine justifiedRelR_mono (fun _ h => h) (fun x y ⟨hx, _⟩ => ?_) hJ
    rw [hs] at hx
    exact absurd hx (hnd x)
  by_cases hm : a ∈ s₁.scg
  · have hdeps' : ∀ d, d ∈ s₁.deps.filter (fun x => x ≠ a) → d ∈ s₁.scg.filter (fun x => x ≠ a) := by
      intro d hd
      simp only [List.mem_filter, decide_eq_true_eq] at hd ⊢
      exact ⟨hi.deps d hd.1, hd.2⟩
    cases hca : s₁.cache a with
    | none =>
      simp only [popFrame, if_pos hm, hca]
      refine ⟨rfl, fun d => by simp, fun d => by simp, fun d hd => setEntry_ne _ _ hd, rfl, by simp, ?_,
        fun h => (nomatch h), fun _ h _ => absurd h (by simp)⟩
      exact stable_set _ _ hi.stable (Or.inl rfl)
    | some e =>
      obtain ⟨st, e, rd⟩ := e
      by_cases hre : r ≤ e
      · simp only [popFrame, if_pos hm, hca, if_pos hre]
        -- the certificate of the result, discharging the hypothesis `(a, e)`
        have key : s₁.looping = false → ∃ J, JustifiedRelR P g s₁.reads J (Hyp s₁) ∧ J a r ∧
            ∀ q : A → Option (Bool × B × List K), (∀ d, d ≠ a → q d = s₁.cache d) →
              JustifiedRelR P g s₁.reads J
                (Hyp
                  { s₁ with
                    scg := s₁.scg.filter (fun x => x ≠ a),
                    deps := s₁.deps.filter (fun x => x ≠ a),
                    cache := q }) := by
          intro hl
          obtain ⟨J, hJ, hJa⟩ := hins hl
          refine ⟨J, hJ, hJa, fun q hq => ?_⟩
          apply dischargeR hJ (d := a) (e := e)
          · intro x y ⟨hx, hy⟩
            by_cases hxa : x = a
            · subst hxa; right; exact ⟨rfl, by rw [hy, hca]; rfl⟩
            · left; exact ⟨by simp [hx, hxa], by rw [hy]; simp only; rw [hq x hxa]⟩
          · exact ⟨a, r, le_refl a, hJa, hre⟩
        refine ⟨rfl, fun d => by simp, fun d => by simp, ?_, rfl, by simp, ?_, ?_, ?_⟩
        · intro d hd
          split
          · exact setEntry_ne _ _ hd
          · rfl
        · split
          · next hcond =>
            simp only [Bool.and_eq_true, Bool.not_eq_true'] at hcond
            obtain ⟨hst, hl⟩ := hcond
            apply stable_set _ _ hi.stable (Or.inr ?_)
            obtain ⟨J, _, hJa, hJ'⟩ := key hl
            refine ⟨J, ?_, ⟨a, r, le_refl a, hJa, hre⟩⟩
            exact hnodeps _
              { s₁ with
                scg := s₁.scg.filter (fun x => x ≠ a),
                deps := s₁.deps.filter (fun x => x ≠ a),
                cache := setEntry s₁.cache a (true, e, s₁.reads) } J (c.stability.ok _ _ hst hdeps') rfl
              (hJ' (setEntry s₁.cache a (true, e, s₁.reads)) (fun d hd => setEntry_ne _ _ hd))
          · exact hi.stable
        · intro hl
          obtain ⟨J, _, hJa, hJ'⟩ := key hl
          refine ⟨J, hJ' _ ?_, covered_of_mem (Or.inl hJa)⟩
          intro d hd
          split
          · exact setEntry_ne _ _ hd
          · rfl
        · intro _ _ hl
          obtain ⟨J, _, hJa, hJ'⟩ := key hl
          refine ⟨J, hJ' _ ?_, ⟨a, r, le_refl a, hJa, by simp only [hca, entryVal]; exact hre⟩⟩
          intro d hd
          split
          · exact setEntry_ne _ _ hd
          · rfl
      · simp only [popFrame, if_pos hm, hca, if_neg hre]
        refine ⟨rfl, fun d => by simp, fun d => by simp, fun d hd => setEntry_ne _ _ hd, rfl, by simp, ?_,
          fun h => (nomatch h), fun _ h _ => absurd h (by simp)⟩
        exact stable_set _ _ hi.stable (Or.inl rfl)
  · have hna : ∀ d, d ∈ s₁.deps → d ≠ a := fun d hd e => hm (e ▸ hi.deps d hd)
    simp only [popFrame, if_neg hm]
    have hscg : ∀ d, d ∈ s₁.scg ↔ d ∈ s₁.scg ∧ d ≠ a := fun d => ⟨fun h => ⟨h, fun e => hm (e ▸ h)⟩, fun h => h.1⟩
    have hdeps : ∀ d, d ∈ s₁.deps ↔ d ∈ s₁.deps ∧ d ≠ a := fun d => ⟨fun h => ⟨h, hna d h⟩, fun h => h.1⟩
    split
    · next hcond =>
      simp only [Bool.and_eq_true, Bool.not_eq_true'] at hcond
      obtain ⟨hst, hl⟩ := hcond
      obtain ⟨J, hJ, hJa⟩ := hins hl
      have hJ₀ := hnodeps _ s₁ J (c.stability.ok _ _ hst hi.deps) rfl hJ
      refine ⟨rfl, hscg, hdeps, fun d hd => setEntry_ne _ _ hd, rfl, by simp [hl], ?_, ?_, fun h => absurd h hm⟩
      · exact stable_set _ _ hi.stable (Or.inr ⟨J, hJ₀, covered_of_mem hJa⟩)
      · intro _
        refine ⟨J, ?_, covered_of_mem (Or.inl hJa)⟩
        exact justifiedRelR_mono (fun _ h => h) (fun _ _ h => nomatch h) hJ₀
    · refine ⟨rfl, hscg, hdeps, fun _ _ => rfl, rfl, by simp, hi.stable, ?_, fun h => absurd h hm⟩
      intro hl
      obtain ⟨J, hJ, hJa⟩ := hins hl
      exact ⟨J, hJ, covered_of_mem (Or.inl hJa)⟩

theorem popFrame_grow (c : Config A B W) (a : A) (r : B) (s : State A B K W) :
    (popFrame c a r s).2.2.grow = s.grow := by
  unfold popFrame
  repeat' split
  all_goals rfl

/-- A request covered by a set and hypotheses `H'` is covered by the set and the hypotheses `H`, if `H'` only adds the
hypothesis `(d, e)` to `H` and the set covers it. -/
theorem covered_discharge {J H H' : A → B → Prop} {d : A} {e : B} {x : A} {b : B}
    (hc : Covered (RUnion J H') x b) (hH : ∀ x y, H' x y → H x y ∨ (x = d ∧ y = e)) (hd : Covered J d e) :
    Covered (RUnion J H) x b := by
  obtain ⟨x', y', hx, hxy, hy⟩ := hc
  cases hxy with
  | inl hj => exact ⟨x', y', hx, Or.inl hj, hy⟩
  | inr hh =>
    cases hH x' y' hh with
    | inl hh => exact ⟨x', y', hx, Or.inr hh, hy⟩
    | inr e' =>
      obtain ⟨rfl, rfl⟩ := e'
      obtain ⟨x'', y'', hx'', hj, hy''⟩ := hd
      exact ⟨x'', y'', le_trans hx hx'', Or.inl hj, le_trans hy'' hy⟩

/-- **Unstable entries after a pop.** The unstable entries that `popUnstable` keeps, changes or adds are justified in
the state after the pop: the new entry of `a` by the certificate of the frame, the entries that depended on `a` by
discharging the hypothesis about `a` with the justification of its cache entry, and the others because the cache
entries of their dependencies did not change. -/
theorem popUnstable_ok {a : A} {s₁ : State A B K W} {p : B × Bool × State A B K W} (hi : Inv P g s₁)
    (hp : PopOK P g a s₁ p) (hdeps : ∀ d, d ∈ p.2.2.deps → d ∈ p.2.2.scg) :
    UnstableOK P g p.2.2.scg p.2.2.cache (popUnstable a s₁ p) := by
  intro x b rd ds hx
  unfold popUnstable at hx
  by_cases hxa : x = a
  · subst hxa
    rw [if_pos rfl] at hx
    split at hx
    · exact nomatch hx
    · rename_i hl
      simp only [Option.some.injEq, Prod.mk.injEq] at hx
      obtain ⟨rfl, rfl, rfl⟩ := hx
      obtain ⟨J, hJ, hcov⟩ := hp.cert (by simpa using hl)
      exact ⟨hdeps, J, hp.reads ▸ hJ, hcov⟩
  · rw [if_neg hxa] at hx
    cases hu : s₁.ucache x with
    | none => simp only [hu] at hx; exact nomatch hx
    | some e =>
      obtain ⟨b', rd', ds'⟩ := e
      simp only [hu] at hx
      obtain ⟨hs, J, hJ, hcov⟩ := hi.unstable x _ _ _ hu
      by_cases had : a ∈ ds'
      · rw [if_pos had] at hx
        split at hx
        · rename_i hcond
          simp only [Bool.and_eq_true, Bool.not_eq_true', decide_eq_true_eq] at hcond
          obtain ⟨⟨ham, hgr⟩, hl⟩ := hcond
          simp only [Option.some.injEq, Prod.mk.injEq] at hx
          obtain ⟨rfl, rfl, rfl⟩ := hx
          obtain ⟨Ja, hJa, hcova⟩ := hp.disch ham hgr hl
          -- the hypotheses before the discharge: those of the entry and those of the frame of `a`
          have hH : ∀ x y, RUnion (HypL ds' s₁.cache) (Hyp p.2.2) x y →
              HypL (ds'.filter (fun d => d ≠ a) ++ p.2.2.deps) p.2.2.cache x y ∨
                (x = a ∧ y = entryVal (s₁.cache a)) := by
            intro x y h
            cases h with
            | inl h =>
              obtain ⟨hx, hy⟩ := h
              by_cases hxa : x = a
              · right; exact ⟨hxa, hxa ▸ hy⟩
              · left
                exact ⟨List.mem_append_left _ (by simp [hx, hxa]), by rw [hy, hp.cache x hxa]⟩
            | inr h =>
              obtain ⟨hx, hy⟩ := h
              left; exact ⟨List.mem_append_right _ hx, hy⟩
          refine ⟨fun d hd => ?_, RUnion J Ja, ?_, ?_⟩
          · cases List.mem_append.1 hd with
            | inl hd =>
              simp only [List.mem_filter, decide_eq_true_eq] at hd
              exact (hp.scg d).2 ⟨hs d hd.1, hd.2⟩
            | inr hd => exact hdeps d hd
          · apply dischargeR (H' := RUnion (HypL ds' s₁.cache) (Hyp p.2.2)) _ hH (covered_union_right hcova)
            exact justifiedRelR_union (justifiedRelR_mono (fun _ h => List.mem_append_left _ h)
                (fun _ _ h => Or.inl h) hJ)
              (justifiedRelR_mono (fun _ h => List.mem_append_right _ h) (fun _ _ h => Or.inr h) hJa)
          · refine covered_discharge (H' := RUnion (HypL ds' s₁.cache) (Hyp p.2.2)) ?_ hH (covered_union_right hcova)
            exact covered_mono (fun x y h => h.elim (fun h => Or.inl (Or.inl h)) (fun h => Or.inr (Or.inl h))) hcov
        · exact nomatch hx
      · rw [if_neg had] at hx
        simp only [Option.some.injEq, Prod.mk.injEq] at hx
        obtain ⟨rfl, rfl, rfl⟩ := hx
        have hm : ∀ x y, HypL ds' s₁.cache x y → HypL ds' p.2.2.cache x y := by
          intro x y ⟨hx, hy⟩
          have hxa : x ≠ a := fun e => had (e ▸ hx)
          exact ⟨hx, by rw [hy, hp.cache x hxa]⟩
        refine ⟨fun d hd => (hp.scg d).2 ⟨hs d hd, fun e => had (e ▸ hd)⟩, J,
          justifiedRelR_mono (fun _ h => h) hm hJ, ?_⟩
        exact covered_mono (fun x y h => h.elim Or.inl (fun h => Or.inr (hm x y h))) hcov

/-- The state after a frame of `a` is popped, with the dependencies and reads of the enclosing frame added. -/
theorem after_pop {n : Nat} (hc : CallOK P g c n) {a : A} {s : State A B K W} {r : B} {s₁ : State A B K W}
    (hbody : runBody g (fixCall c P g n) (P a)
      { s with stack := a :: s.stack, looping := false, deps := [], reads := [] } = some (r, s₁))
    (hi : Inv P g s) (ha : a ∉ s.stack) :
    let p := popFrame c a r s₁
    PopOK P g a s₁ p ∧
      (∀ l, Inv P g
        { p.2.2 with stack := s.stack, deps := s.deps ++ p.2.2.deps, reads := s.reads ++ p.2.2.reads,
                     ucache := popUnstable a s₁ p, looping := l }) ∧
      (∀ l, (s.looping = true → l = true) → Frame s
        { p.2.2 with stack := s.stack, deps := s.deps ++ p.2.2.deps, reads := s.reads ++ p.2.2.reads,
                     ucache := popUnstable a s₁ p, looping := l })
      := by
  have hib : Inv P g { s with stack := a :: s.stack, looping := false, deps := [], reads := [] } :=
    ⟨fun d hd => List.mem_cons_of_mem a (hi.scg d hd), fun d hd => (nomatch hd), hi.stable, hi.grow, hi.unstable⟩
  obtain ⟨hi₁, hf₁, hc₁⟩ := runBody_ok P g c hc (P a) _ r s₁ hbody hib
  have hp := popFrame_ok P g c hi₁ hc₁
  intro p
  have hst₁ : s₁.stack = a :: s.stack := hf₁.stack
  -- calls of the enclosing frames are not `a`
  have hsa : ∀ d, d ∈ s.scg → d ∈ p.2.2.scg := by
    intro d hd
    have hda : d ≠ a := fun e => ha (e ▸ hi.scg d hd)
    exact (hp.scg d).2 ⟨hf₁.scg d hd, hda⟩
  refine ⟨hp, fun l => ⟨fun d hd => ?_, fun d hd => ?_, hp.stable, fun t a' h => hi₁.grow t a' ((popFrame_grow c a r s₁) ▸ h),
    popUnstable_ok P g hi₁ hp (fun d hd => ?_)⟩, fun l hl => ⟨rfl, fun d hd => ?_, hsa,
    fun d hd => List.mem_append_left _ hd, fun x hx => List.mem_append_left _ hx, hl⟩⟩
  · obtain ⟨hd₁, hda⟩ := (hp.scg d).1 hd
    have := hi₁.scg d hd₁
    rw [hst₁] at this
    exact (List.mem_cons.1 this).resolve_left hda
  · cases List.mem_append.1 hd with
    | inl hd => exact hsa d (hi.deps d hd)
    | inr hd =>
      obtain ⟨hd₁, hda⟩ := (hp.deps d).1 hd
      exact (hp.scg d).2 ⟨hi₁.deps d hd₁, hda⟩
  · obtain ⟨hd₁, hda⟩ := (hp.deps d).1 hd
    exact (hp.scg d).2 ⟨hi₁.deps d hd₁, hda⟩
  · have hda : d ≠ a := fun e => ha (e ▸ hd)
    exact (hp.cache d hda).trans (hf₁.cache d (List.mem_cons_of_mem a hd))

theorem frame_succ {n : Nat} (hc : CallOK P g c n) (hfr : FrameOK P g c n) : FrameOK P g c (n + 1) := by
  intro a s b s' h hi ha
  simp only [frame] at h
  split at h
  · contradiction
  · rename_i r s₁ hbody
    obtain ⟨hp, hinv, hframe⟩ := after_pop P g c hc hbody hi ha
    generalize popFrame c a r s₁ = p at h hp hinv hframe
    obtain ⟨v, grown, s₂⟩ := p
    simp only at h hp hinv hframe
    cases hg : s₂.grow with
    | some ta =>
      obtain ⟨t, a'⟩ := ta
      simp only [hg] at h
      by_cases hta : t = a
      · -- the frame is restarted with the call `a'`, an upper bound of `a`
        rw [if_pos hta] at h
        have hi₂ := hinv s.looping
        have hle : a ≤ a' := hta ▸ hi₂.grow t a' hg
        have hf₂ := hframe s.looping id
        obtain ⟨hi', hf', hc'⟩ := hc a' _ b s' h ⟨hi₂.scg, hi₂.deps, hi₂.stable, fun _ _ h => (nomatch h), hi₂.unstable⟩
        refine ⟨hi', Frame.trans (by exact ⟨hf₂.stack, hf₂.cache, hf₂.scg, hf₂.deps, hf₂.reads, hf₂.looping⟩) hf', fun hl => ?_⟩
        obtain ⟨J, hJ, hcov⟩ := hc' hl
        exact ⟨J, hJ, covered_le_call hle hcov⟩
      · -- a frame below is restarted: the analysis of this frame is abandoned
        rw [if_neg hta] at h
        simp only [Option.some.injEq, Prod.mk.injEq] at h
        obtain ⟨rfl, rfl⟩ := h
        rw [← hg]
        exact ⟨hinv true, hframe true (fun _ => rfl), fun hl => absurd hl (by simp)⟩
    | none =>
    simp only [hg] at h
    split at h
    · have hi₂ := hinv s.looping
      have hf₂ := hframe s.looping id
      obtain ⟨hi', hf', hc'⟩ := hfr a _ b s' h ⟨hi₂.scg, hi₂.deps, hi₂.stable, fun _ _ h => (nomatch h), hi₂.unstable⟩ ha
      exact ⟨hi', Frame.trans (by exact ⟨hf₂.stack, hf₂.cache, hf₂.scg, hf₂.deps, hf₂.reads, hf₂.looping⟩) hf', hc'⟩
    · simp only [Option.some.injEq, Prod.mk.injEq] at h
      obtain ⟨rfl, rfl⟩ := h
      rw [← hg]
      refine ⟨hinv _, hframe _ (fun h => by simp [h]), fun hl => ?_⟩
      simp only [Bool.or_eq_false_iff] at hl
      obtain ⟨J, hJ, hcov⟩ := hp.cert hl.2
      have hm : ∀ x y, Hyp s₂ x y →
          Hyp
            { s₂ with
              stack := s.stack,
              deps := s.deps ++ s₂.deps,
              reads := s.reads ++ s₂.reads,
              looping := s.looping || s₂.looping } x y :=
        fun x y ⟨hx, hy⟩ => ⟨List.mem_append_right _ hx, hy⟩
      exact ⟨J, justifiedRelR_mono (fun x hx => List.mem_append_right _ hx) hm hJ,
        covered_mono (fun x y h => h.elim Or.inl (fun h => Or.inr (hm x y h))) hcov⟩

theorem call_succ {n : Nat} (hfr : FrameOK P g c n) : CallOK P g c (n + 1) := by
  intro a₀ s b s' h hi
  simp only [fixCall] at h
  cases hgs : s.grow with
  | some x =>
    -- a restart is pending: the request is not analyzed
    simp only [hgs, Option.some.injEq, Prod.mk.injEq] at h
    obtain ⟨rfl, rfl⟩ := h
    exact ⟨⟨hi.scg, hi.deps, hi.stable, fun t a' h' => hi.grow t a' (hgs.trans h'), hi.unstable⟩,
      ⟨rfl, fun _ _ => rfl, fun _ h => h, fun _ h => h, fun _ h => h, fun _ => rfl⟩, fun hl => absurd hl (by simp)⟩
  | none =>
  simp only [hgs] at h
  have hle := c.stackWiden.le s.wst s.stack a₀
  generalize c.stackWiden.widen s.wst s.stack a₀ = aw at h hle
  obtain ⟨a, w'⟩ := aw
  simp only at h hle
  have hfw : Frame s { s with wst := w' } := ⟨rfl, fun _ _ => rfl, fun _ h => h, fun _ h => h, fun _ h => h, id⟩
  by_cases hs : a ∈ s.stack
  · rw [if_pos hs] at h
    simp only [Option.some.injEq, Prod.mk.injEq] at h
    obtain ⟨rfl, rfl⟩ := h
    refine ⟨⟨fun d hd => ?_, fun d hd => ?_, hi.stable, fun _ _ h' => by simp at h',
      unstableOK_mono_scg P g (fun d hd => mem_ins.2 (Or.inr hd)) hi.unstable⟩,
      ⟨rfl, fun _ _ => rfl, fun d hd => mem_ins.2 (Or.inr hd), fun d hd => mem_ins.2 (Or.inr hd), fun _ h => h, id⟩,
      fun _ => ⟨REmpty, justifiedRelR_empty _ _,
        covered_le_call hle (covered_union_right (covered_of_mem ⟨mem_ins.2 (Or.inl rfl), rfl⟩))⟩⟩
    · cases mem_ins.1 hd with
      | inl e => exact e ▸ hs
      | inr hd => exact hi.scg d hd
    · cases mem_ins.1 hd with
      | inl e => exact mem_ins.2 (Or.inl e)
      | inr hd => exact mem_ins.2 (Or.inr (hi.deps d hd))
  · rw [if_neg hs] at h
    split at h
    · rename_i b' rd hcb
      simp only [Option.some.injEq, Prod.mk.injEq] at h
      obtain ⟨rfl, rfl⟩ := h
      obtain ⟨J, hJ, hcov⟩ := hi.stable a _ _ hcb
      refine ⟨⟨hi.scg, hi.deps, hi.stable, fun _ _ h' => by simp at h', hi.unstable⟩,
        ⟨rfl, fun _ _ => rfl, fun _ h => h, fun _ h => h, fun _ h => List.mem_append_right _ h, id⟩,
        fun _ => ⟨J, justifiedRelR_mono (fun _ h => List.mem_append_left _ h) (fun _ _ h => nomatch h) hJ, ?_⟩⟩
      exact covered_le_call hle (covered_union_left hcov)
    · split at h
      · -- an unstable entry answers the request
        rename_i b' rd ds hu
        have hu' : s.ucache a = some (b', rd, ds) := by
          split at hu
          · exact hu
          · exact nomatch hu
        simp only [Option.some.injEq, Prod.mk.injEq] at h
        obtain ⟨rfl, rfl⟩ := h
        obtain ⟨hs', J, hJ, hcov⟩ := hi.unstable a _ _ _ hu'
        have hm : ∀ x y, HypL ds s.cache x y →
            Hyp { s with wst := w', reads := rd ++ s.reads, deps := ds ++ s.deps } x y :=
          fun x y ⟨hx, hy⟩ => ⟨List.mem_append_left _ hx, hy⟩
        refine ⟨⟨hi.scg, fun d hd => (List.mem_append.1 hd).elim (hs' d) (hi.deps d), hi.stable,
            fun _ _ h' => by simp at h', hi.unstable⟩,
          ⟨rfl, fun _ _ => rfl, fun _ h => h, fun _ h => List.mem_append_right _ h, fun _ h => List.mem_append_right _ h,
            id⟩,
          fun _ => ⟨J, justifiedRelR_mono (fun _ h => List.mem_append_left _ h) hm hJ,
            covered_le_call hle (covered_mono (fun x y h => h.elim Or.inl (fun h => Or.inr (hm x y h))) hcov)⟩⟩
      · split at h
        · -- a frame on the stack is restarted: the request is not analyzed
          rename_i t ht
          simp only [Option.some.injEq, Prod.mk.injEq] at h
          obtain ⟨rfl, rfl⟩ := h
          refine ⟨⟨hi.scg, hi.deps, hi.stable, fun t' a' hg => ?_, hi.unstable⟩,
            ⟨rfl, fun _ _ => rfl, fun _ h => h, fun _ h => h, fun _ h => h, fun _ => rfl⟩, fun hl => absurd hl (by simp)⟩
          simp only [Option.some.injEq, Prod.mk.injEq] at hg
          obtain ⟨rfl, rfl⟩ := hg
          exact c.restart.le _ _
        · obtain ⟨hi', hf', hc'⟩ := hfr a _ b s' h ⟨hi.scg, hi.deps, hi.stable, fun _ _ h' => by simp at h', hi.unstable⟩ hs
          refine ⟨hi', Frame.trans (by exact ⟨rfl, fun _ _ => rfl, fun _ h => h, fun _ h => h, fun _ h => h, id⟩) hf', fun hl => ?_⟩
          obtain ⟨J, hJ, hcov⟩ := hc' hl
          exact ⟨J, hJ, covered_le_call hle hcov⟩

theorem ok : ∀ n, CallOK P g c n ∧ FrameOK P g c n
  | 0 => ⟨fun _ _ _ _ h => by simp [fixCall] at h, fun _ _ _ _ h => by simp [frame] at h⟩
  | n + 1 => ⟨call_succ P g c (ok n).2, frame_succ P g c (ok n).1 (ok n).2⟩

/-- **Soundness of a run.** Starting with a cache whose stable entries are justified, if the algorithm returns a
result, the result is covered by a justified set that reads only the reads of the run, and the stable entries of the final cache are justified, reading
only the parts of the global state that they recorded. -/
theorem run_ok {n : Nat} {w : W} {q : A → Option (Bool × B × List K)} {a₀ : A} {b : B} {s' : State A B K W}
    (hq : StableOK P g q) (h : run c P g n w q a₀ = some (b, s')) :
    (∃ J, JustifiedRelR P g s'.reads J REmpty ∧ Covered J a₀ b) ∧ StableOK P g s'.cache := by
  unfold run at h
  split at h
  · rename_i b' s₁ hrun
    split at h
    · contradiction
    · rename_i hl
      simp only [Option.some.injEq, Prod.mk.injEq] at h
      obtain ⟨rfl, rfl⟩ := h
      have hinit : Inv P g (start (A := A) (B := B) (K := K) w q) :=
        ⟨fun _ h => (nomatch h), fun _ h => (nomatch h), hq, fun _ _ h => (nomatch h), unstableOK_empty P g _ _⟩
      obtain ⟨hi', hf', hc'⟩ := (ok P g c n).1 a₀ _ b' s₁ hrun hinit
      obtain ⟨J, hJ, hcov⟩ := hc' (by simpa using hl)
      have hnone : ∀ x y, Hyp s₁ x y → False := by
        intro x y ⟨hx, _⟩
        have := hi'.scg x (hi'.deps x hx)
        rw [hf'.stack] at this
        exact nomatch this
      refine ⟨⟨J, justifiedRelR_mono (fun _ h => h) (fun x y h => (hnone x y h).elim) hJ, ?_⟩, hi'.stable⟩
      exact covered_mono (fun x y h => h.elim id (fun h => (hnone x y h).elim)) hcov
  · contradiction

/-- **Soundness of the iteration strategies.** For every iteration strategy (in particular `innermost`, `outermost` and
`topmost`), every stack widening operator, every widening operator for the cache and every stability rule (in
particular `Stability.perFrame`), the result of the algorithm over-approximates the collecting semantics of the
initial call, if the programs in the global state `g` are the programs of the abstract interpreter. The algorithm may
start with a cache whose stable entries are justified (`StableOK`). -/
theorem run_sound {C : Type} [CompleteLattice C] (S : Semantics A B C) (hprog : ∀ a, (P a).resolve g = S.prog a)
    {n : Nat} {w : W} {q : A → Option (Bool × B × List K)} {a₀ : A} {b : B} {s' : State A B K W}
    (hq : StableOK P g q) (h : run c P g n w q a₀ = some (b, s')) : lfp S.eval a₀ ≤ S.γ b := by
  obtain ⟨⟨J, hJ, hcov⟩, _⟩ := run_ok P g c hq h
  exact justified_sound S (justified_of_justifiedRelR S hprog hJ) hcov

theorem solve_sound {C : Type} [CompleteLattice C] (S : Semantics A B C) (hprog : ∀ a, (P a).resolve g = S.prog a)
    (n : Nat) (w : W) (a₀ : A) (b : B) (h : solve c P g n w a₀ = some b) : lfp S.eval a₀ ≤ S.γ b := by
  unfold solve at h
  cases hr : run c P g n w (fun _ => none) a₀ with
  | none => rw [hr] at h; contradiction
  | some bs =>
    rw [hr] at h
    simp only [Option.map_some', Option.some.injEq] at h
    obtain ⟨b', s'⟩ := bs
    subst h
    exact run_sound P g c S hprog (fun _ _ _ h => by simp at h) hr

/-! ## The check of `solve` succeeds for `innermost`, `outermost` and `topmost`

`run` only returns a result if no result grew without being iterated on. The three iteration strategies of
`sturdy.fix.iter` always iterate in this case: `innermost` iterates on every call whose cache entry grew, and
`outermost` and `topmost` iterate on the topmost call whenever something grew. -/

/-- A pending restart is kept, and a new one restarts a frame on the stack. -/
def GrowLive (s s' : State A B K W) : Prop :=
  s'.stack = s.stack ∧ (∀ x, s.grow = some x → s'.grow = some x) ∧
    (s.grow = none → s'.grow = none ∨ ∃ t a', s'.grow = some (t, a') ∧ t ∈ s.stack)

theorem GrowLive.trans {s₁ s₂ s₃ : State A B K W} (h₁ : GrowLive s₁ s₂) (h₂ : GrowLive s₂ s₃) :
    GrowLive s₁ s₃ := by
  obtain ⟨hs₁, hp₁, hn₁⟩ := h₁
  obtain ⟨hs₂, hp₂, hn₂⟩ := h₂
  refine ⟨hs₂.trans hs₁, fun x hx => hp₂ x (hp₁ x hx), fun hn => ?_⟩
  rcases hn₁ hn with h | ⟨t, a', h, ht⟩
  · rcases hn₂ h with h' | ⟨t', a'', h', ht'⟩
    · exact Or.inl h'
    · exact Or.inr ⟨t', a'', h', hs₁ ▸ ht'⟩
  · exact Or.inr ⟨t, a', hp₂ _ h, ht⟩

theorem growLive_of {s s' : State A B K W} (hs : s'.stack = s.stack) (hg : s.grow = none) (hg' : s'.grow = none) :
    GrowLive s s' :=
  ⟨hs, fun x hx => (by rw [hg] at hx; exact nomatch hx), fun _ => Or.inl hg'⟩

theorem runBody_grow {n : Nat} {prog : A → RComp A B K V B}
    (hc : ∀ a₀ s b s', fixCall c prog g n a₀ s = some (b, s') → GrowLive s s') (Q : RComp A B K V B) :
    ∀ s r s', runBody g (fixCall c prog g n) Q s = some (r, s') → GrowLive s s' := by
  induction Q with
  | ret r =>
    intro s r' s' h
    simp only [runBody, Option.some.injEq, Prod.mk.injEq] at h
    rw [← h.2]
    exact ⟨rfl, fun _ h => h, fun h => Or.inl h⟩
  | call a k ih =>
    intro s r s' h
    simp only [runBody] at h
    split at h
    · contradiction
    · rename_i b s₁ hcall
      exact (hc a s b s₁ hcall).trans (ih b s₁ r s' h)
  | read x k ih =>
    intro s r s' h
    simp only [runBody] at h
    exact (show GrowLive s { s with reads := x :: s.reads } from ⟨rfl, fun _ h => h, fun h => Or.inl h⟩).trans
      (ih (g x) _ r s' h)

/-- Restarts only target frames on the stack: when the analysis of a call returns, no restart is pending. -/
theorem grow_live {prog : A → RComp A B K V B} : ∀ n,
    (∀ a₀ s b s', fixCall c prog g n a₀ s = some (b, s') → GrowLive s s') ∧
    (∀ a s b s', frame c prog g n a s = some (b, s') → s.grow = none → GrowLive s s')
  | 0 => ⟨fun _ _ _ _ h => by simp [fixCall] at h, fun _ _ _ _ h => by simp [frame] at h⟩
  | n + 1 => by
    have ih := grow_live (prog := prog) n
    refine ⟨fun a₀ s b s' h => ?_, fun a s b s' h hg => ?_⟩
    · simp only [fixCall] at h
      cases hgs : s.grow with
      | some x =>
        simp only [hgs, Option.some.injEq, Prod.mk.injEq] at h
        obtain ⟨rfl, rfl⟩ := h
        exact ⟨rfl, fun y hy => by simpa [hgs] using hy, fun h => by rw [hgs] at h; exact nomatch h⟩
      | none =>
        simp only [hgs] at h
        generalize c.stackWiden.widen s.wst s.stack a₀ = aw at h
        obtain ⟨a, w'⟩ := aw
        simp only at h
        split at h
        · simp only [Option.some.injEq, Prod.mk.injEq] at h
          obtain ⟨rfl, rfl⟩ := h
          exact growLive_of rfl hgs (by simp [hgs])
        · split at h
          · simp only [Option.some.injEq, Prod.mk.injEq] at h
            obtain ⟨rfl, rfl⟩ := h
            exact growLive_of rfl hgs (by simp [hgs])
          · split at h
            · simp only [Option.some.injEq, Prod.mk.injEq] at h
              obtain ⟨rfl, rfl⟩ := h
              exact growLive_of rfl hgs (by simp [hgs])
            · split at h
              · rename_i t ht
                simp only [Option.some.injEq, Prod.mk.injEq] at h
                obtain ⟨rfl, rfl⟩ := h
                exact ⟨rfl, fun x hx => (by rw [hgs] at hx; exact nomatch hx),
                  fun _ => Or.inr ⟨t, _, rfl, c.restart.target_mem _ _ _ ht⟩⟩
              · refine GrowLive.trans ?_ (ih.2 a _ b s' h rfl)
                exact growLive_of rfl hgs rfl
    · simp only [frame] at h
      split at h
      · contradiction
      · rename_i r s₁ hbody
        have hb := runBody_grow g c ih.1 (prog a) _ r s₁ hbody
        have hpg := popFrame_grow c a r s₁
        generalize popFrame c a r s₁ = p at h hpg
        obtain ⟨v, grown, s₂⟩ := p
        simp only at h hpg
        obtain ⟨_, _, hbn⟩ := hb
        cases hg₂ : s₂.grow with
        | some ta =>
          obtain ⟨t, a'⟩ := ta
          simp only [hg₂] at h
          have ht : t ∈ a :: s.stack := by
            rcases hbn hg with h' | ⟨t', a'', h', ht'⟩
            · rw [← hpg, hg₂] at h'; exact nomatch h'
            · rw [← hpg, hg₂] at h'
              simp only [Option.some.injEq, Prod.mk.injEq] at h'
              obtain ⟨rfl, rfl⟩ := h'
              exact ht'
          by_cases hta : t = a
          · rw [if_pos hta] at h
            refine GrowLive.trans ?_ (ih.1 a' _ b s' h)
            exact growLive_of rfl hg rfl
          · rw [if_neg hta] at h
            simp only [Option.some.injEq, Prod.mk.injEq] at h
            obtain ⟨rfl, rfl⟩ := h
            exact ⟨rfl, fun x hx => (by rw [hg] at hx; exact nomatch hx),
              fun _ => Or.inr ⟨t, a', by simp [hg₂], (List.mem_cons.1 ht).resolve_left hta⟩⟩
        | none =>
          simp only [hg₂] at h
          split at h
          · refine GrowLive.trans ?_ (ih.2 a _ b s' h rfl)
            exact growLive_of rfl hg rfl
          · simp only [Option.some.injEq, Prod.mk.injEq] at h
            obtain ⟨rfl, rfl⟩ := h
            exact growLive_of rfl hg (by simp [hg₂])

/-- At the empty stack, the strategy iterates whenever something grew. -/
def IteratesAtTop (st : Strategy) : Prop := ∀ g l, st.again g l true true = false → l = false

theorem topmost_iteratesAtTop : IteratesAtTop topmost := by
  intro g l h; simpa [topmost] using h

theorem outermost_iteratesAtTop : IteratesAtTop outermost := by
  intro g l h; simpa [outermost] using h

theorem top_ok (hst : IteratesAtTop c.strategy) : ∀ n,
    (∀ a₀ s b s', fixCall c P g n a₀ s = some (b, s') → Inv P g s → s.stack = [] → s.looping = false →
      s.grow = none → s'.looping = false) ∧
    (∀ a s b s', frame c P g n a s = some (b, s') → Inv P g s → s.stack = [] → s.looping = false →
      s.grow = none → s'.looping = false)
  | 0 => ⟨fun _ _ _ _ h => by simp [fixCall] at h, fun _ _ _ _ h => by simp [frame] at h⟩
  | n + 1 => by
    have ih := top_ok hst n
    refine ⟨fun a₀ s b s' h hi hs hl hg => ?_, fun a s b s' h hi hs hl hg => ?_⟩
    · simp only [fixCall, hg] at h
      generalize c.stackWiden.widen s.wst s.stack a₀ = aw at h
      obtain ⟨a, w'⟩ := aw
      rw [if_neg (show a ∉ s.stack by rw [hs]; exact List.not_mem_nil)] at h
      split at h
      · simp only [Option.some.injEq, Prod.mk.injEq] at h
        rw [← h.2]; exact hl
      · split at h
        · simp only [Option.some.injEq, Prod.mk.injEq] at h
          rw [← h.2]; exact hl
        · split at h
          · rename_i t ht
            have := c.restart.target_mem _ _ _ ht
            simp [hs] at this
          · exact ih.2 a _ b s' h ⟨hi.scg, hi.deps, hi.stable, fun _ _ h => by simp at h, hi.unstable⟩ hs hl rfl
    · simp only [frame] at h
      split at h
      · contradiction
      · rename_i r s₁ hbody
        have ha : a ∉ s.stack := by rw [hs]; exact List.not_mem_nil
        obtain ⟨hp, hinv, _⟩ := after_pop P g c (ok P g c n).1 hbody hi ha
        have hib : Inv P g { s with stack := a :: s.stack, looping := false, deps := [], reads := [] } :=
          ⟨fun d hd => List.mem_cons_of_mem a (hi.scg d hd), fun d hd => (nomatch hd), hi.stable, hi.grow, hi.unstable⟩
        obtain ⟨hi₁, hf₁, _⟩ := runBody_ok P g c (ok P g c n).1 (P a) _ r s₁ hbody hib
        have hb := runBody_grow g c (grow_live g c n).1 (P a) _ r s₁ hbody
        have hpg := popFrame_grow c a r s₁
        generalize popFrame c a r s₁ = p at h hp hinv hpg
        obtain ⟨v, grown, s₂⟩ := p
        simp only at h hp hinv hpg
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
        cases hg₂ : s₂.grow with
        | some ta =>
          obtain ⟨t, a'⟩ := ta
          simp only [hg₂] at h
          have hta : t = a := by
            rcases hb.2.2 hg with h' | ⟨t', a'', h', ht'⟩
            · rw [← hpg, hg₂] at h'; exact nomatch h'
            · rw [← hpg, hg₂] at h'
              simp only [Option.some.injEq, Prod.mk.injEq] at h'
              obtain ⟨rfl, rfl⟩ := h'
              simpa [hs] using ht'
          rw [if_pos hta] at h
          have hi₂ := hinv s.looping
          refine ih.1 a' _ b s' h ⟨hi₂.scg, hi₂.deps, hi₂.stable, fun _ _ h => (nomatch h), hi₂.unstable⟩ hs hl rfl
        | none =>
          simp only [hg₂, hnil, hs, List.isEmpty_nil] at h
          split at h
          · have hi₂ := hinv s.looping
            refine ih.2 a _ b s' h ?_ rfl hl (by simp [hg₂])
            have := hinv s.looping
            rw [hs, hnil, hg₂] at this
            exact this
          · rename_i hagain
            simp only [Option.some.injEq, Prod.mk.injEq] at h
            obtain ⟨rfl, rfl⟩ := h
            simp only [hl, Bool.false_or]
            exact hst _ _ (by simpa using hagain)

theorem runBody_looping {n : Nat} {prog : A → RComp A B K V B}
    (hc : ∀ a₀ s b s', fixCall c prog g n a₀ s = some (b, s') → s.grow = none → s'.grow = none →
      s'.looping = s.looping)
    (hgl : ∀ a₀ s b s', fixCall c prog g n a₀ s = some (b, s') → GrowLive s s') (Q : RComp A B K V B) :
    ∀ s r s', runBody g (fixCall c prog g n) Q s = some (r, s') → s.grow = none → s'.grow = none →
      s'.looping = s.looping := by
  induction Q with
  | ret r =>
    intro s r' s' h _ _
    simp only [runBody, Option.some.injEq, Prod.mk.injEq] at h
    rw [← h.2]
  | call a k ih =>
    intro s r s' h hg hg'
    simp only [runBody] at h
    split at h
    · contradiction
    · rename_i b s₁ hcall
      cases hg₁ : s₁.grow with
      | some x =>
        have := (runBody_grow g c hgl (k b) s₁ r s' h).2.1 x hg₁
        rw [hg'] at this; exact nomatch this
      | none => exact (ih b s₁ r s' h hg₁ hg').trans (hc a s b s₁ hcall hg hg₁)
  | read x k ih =>
    intro s r s' h hg hg'
    simp only [runBody] at h
    exact ih (g x) { s with reads := x :: s.reads } r s' h hg hg'

theorem popFrame_looping (a : A) (r : B) (s : State A B K W) :
    (popFrame c a r s).2.2.looping = (s.looping || (popFrame c a r s).2.1) := by
  unfold popFrame
  split
  · split
    · split <;> simp
    · simp
  · split <;> simp

/-- `innermost` never returns a result that grew without being iterated on. -/
theorem innermost_looping (hst : c.strategy = innermost) {prog : A → RComp A B K V B} : ∀ n,
    (∀ a₀ s b s', fixCall c prog g n a₀ s = some (b, s') → s.grow = none → s'.grow = none →
      s'.looping = s.looping) ∧
    (∀ a s b s', frame c prog g n a s = some (b, s') → s.grow = none → s'.grow = none → s'.looping = s.looping)
  | 0 => ⟨fun _ _ _ _ h => by simp [fixCall] at h, fun _ _ _ _ h => by simp [frame] at h⟩
  | n + 1 => by
    have ih := innermost_looping hst (prog := prog) n
    refine ⟨fun a₀ s b s' h hg hg' => ?_, fun a s b s' h hg hg' => ?_⟩
    · simp only [fixCall, hg] at h
      generalize c.stackWiden.widen s.wst s.stack a₀ = aw at h
      obtain ⟨a, w'⟩ := aw
      simp only at h
      split at h
      · simp only [Option.some.injEq, Prod.mk.injEq] at h
        rw [← h.2]
      · split at h
        · simp only [Option.some.injEq, Prod.mk.injEq] at h
          rw [← h.2]
        · split at h
          · simp only [Option.some.injEq, Prod.mk.injEq] at h
            rw [← h.2]
          · split at h
            · simp only [Option.some.injEq, Prod.mk.injEq] at h
              rw [← h.2] at hg'
              exact nomatch hg'
            · exact (ih.2 a _ b s' h rfl hg').trans rfl
    · simp only [frame] at h
      split at h
      · contradiction
      · rename_i r s₁ hbody
        have hpl := popFrame_looping c a r s₁
        have hpg := popFrame_grow c a r s₁
        generalize popFrame c a r s₁ = p at h hpl hpg
        obtain ⟨v, grown, s₂⟩ := p
        simp only at h hpl hpg
        cases hg₂ : s₂.grow with
        | some ta =>
          obtain ⟨t, a'⟩ := ta
          simp only [hg₂] at h
          by_cases hta : t = a
          · rw [if_pos hta] at h
            have := ih.1 a' _ b s' h rfl hg'
            exact this
          · rw [if_neg hta] at h
            simp only [Option.some.injEq, Prod.mk.injEq] at h
            obtain ⟨rfl, rfl⟩ := h
            simp [hg₂] at hg'
        | none =>
          have h₁ : s₁.looping = false :=
            runBody_looping g c ih.1 (grow_live g c n).1 (prog a) _ r s₁ hbody hg (hpg ▸ hg₂)
          simp only [hg₂, h₁, Bool.false_or] at h hpl
          rw [hst] at h
          simp only [innermost] at h
          split at h
          · exact (ih.2 a _ b s' h (by simp [hg₂]) hg').trans rfl
          · rename_i hgr
            simp only [Option.some.injEq, Prod.mk.injEq] at h
            obtain ⟨rfl, rfl⟩ := h
            simp [hpl, hgr]

/-- For `innermost`, `outermost` and `topmost`, `run` returns a result whenever the algorithm terminates within the
fuel, with or without restarts. -/
theorem run_isSome (hst : c.strategy = innermost ∨ c.strategy = outermost ∨ c.strategy = topmost)
    {n : Nat} {w : W} {q : A → Option (Bool × B × List K)} {a₀ : A} {b : B} {s' : State A B K W}
    (hq : StableOK P g q) (h : fixCall c P g n a₀ (start w q) = some (b, s')) :
    run c P g n w q a₀ = some (b, s') := by
  have hinit : Inv P g (start (A := A) (B := B) (K := K) w q) :=
    ⟨fun _ h => (nomatch h), fun _ h => (nomatch h), hq, fun _ _ h => (nomatch h), unstableOK_empty P g _ _⟩
  have hl : s'.looping = false := by
    rcases hst with hst | hst | hst
    · have hg' : s'.grow = none := by
        rcases ((grow_live g c n).1 a₀ _ b s' h).2.2 rfl with h' | ⟨_, _, _, ht⟩
        · exact h'
        · exact nomatch ht
      have := (innermost_looping g c hst n).1 a₀ _ b s' h rfl hg'
      rw [this]; rfl
    · exact (top_ok P g c (hst ▸ outermost_iteratesAtTop) n).1 a₀ _ b s' h hinit rfl rfl rfl
    · exact (top_ok P g c (hst ▸ topmost_iteratesAtTop) n).1 a₀ _ b s' h hinit rfl rfl rfl
  simp [run, h, hl]

theorem solve_isSome (hst : c.strategy = innermost ∨ c.strategy = outermost ∨ c.strategy = topmost)
    {n : Nat} {w : W} {a₀ : A} {b : B} {s' : State A B K W}
    (h : fixCall c P g n a₀ (init w) = some (b, s')) : solve c P g n w a₀ = some b := by
  simp [solve, run_isSome P g c hst (fun _ _ _ h => by simp at h) h]

end Soundness

/-! ## A run depends only on the parts of the global state that it read

`run_congr`: if the algorithm returns a result in the global state `g`, it returns the same result and final state in
every global state that agrees with `g` on the reads of the run. `Rounds.lean` uses this to end the rounds without a
confirming round (`Rounds.roundsEarly`). -/

section Congr
variable (c : Config A B W) (P : A → RComp A B K V B) (g g' : K → V)

/-- `f` (in the global state `g`) and `f'` (in `g'`) answer a request alike if `g` and `g'` agree on the reads of the
answer, and answering a request only adds reads. -/
def ReadsOK (f f' : A → State A B K W → Option (B × State A B K W)) : Prop :=
  ∀ a s b s', f a s = some (b, s') → (∀ x, x ∈ s.reads → x ∈ s'.reads) ∧
    ((∀ x, x ∈ s'.reads → g x = g' x) → f' a s = some (b, s'))

theorem runBody_congr {ans ans' : A → State A B K W → Option (B × State A B K W)} (hans : ReadsOK g g' ans ans') :
    ∀ (Q : RComp A B K V B) (s : State A B K W) (b : B) (s' : State A B K W), runBody g ans Q s = some (b, s') →
      (∀ x, x ∈ s.reads → x ∈ s'.reads) ∧ ((∀ x, x ∈ s'.reads → g x = g' x) → runBody g' ans' Q s = some (b, s')) := by
  intro Q
  induction Q with
  | ret r =>
    intro s b s' h
    simp only [runBody, Option.some.injEq, Prod.mk.injEq] at h
    obtain ⟨rfl, rfl⟩ := h
    exact ⟨fun _ h => h, fun _ => rfl⟩
  | call a k ih =>
    intro s b s' h
    simp only [runBody] at h
    split at h
    · contradiction
    · rename_i b₁ s₁ hans₁
      obtain ⟨hm₁, hc₁⟩ := hans a s b₁ s₁ hans₁
      obtain ⟨hm₂, hc₂⟩ := ih b₁ s₁ b s' h
      refine ⟨fun x hx => hm₂ x (hm₁ x hx), fun hag => ?_⟩
      simp only [runBody, hc₁ (fun x hx => hag x (hm₂ x hx))]
      exact hc₂ hag
  | read x k ih =>
    intro s b s' h
    simp only [runBody] at h
    obtain ⟨hm, hc⟩ := ih (g x) _ b s' h
    refine ⟨fun y hy => hm y (List.mem_cons_of_mem _ hy), fun hag => ?_⟩
    simp only [runBody]
    rw [← hag x (hm x (by simp))]
    exact hc hag

theorem popFrame_reads (a : A) (r : B) (s : State A B K W) : (popFrame c a r s).2.2.reads = s.reads := by
  unfold popFrame
  split
  · split
    · split <;> (try split) <;> rfl
    · rfl
  · split <;> rfl

theorem call_congr {n : Nat} (hfr : ReadsOK g g' (frame c P g n) (frame c P g' n)) :
    ReadsOK g g' (fixCall c P g (n + 1)) (fixCall c P g' (n + 1)) := by
  intro a₀ s b s' h
  cases hgs : s.grow with
  | some x =>
    simp only [fixCall, hgs, Option.some.injEq, Prod.mk.injEq] at h
    obtain ⟨rfl, rfl⟩ := h
    exact ⟨fun _ h => h, fun _ => by simp [fixCall, hgs]⟩
  | none =>
  simp only [fixCall, hgs] at h ⊢
  generalize c.stackWiden.widen s.wst s.stack a₀ = aw at h ⊢
  obtain ⟨a, w'⟩ := aw
  simp only at h ⊢
  by_cases hs : a ∈ s.stack
  · rw [if_pos hs] at h ⊢
    simp only [Option.some.injEq, Prod.mk.injEq] at h
    obtain ⟨rfl, rfl⟩ := h
    exact ⟨fun _ h => h, fun _ => rfl⟩
  · rw [if_neg hs] at h ⊢
    cases hcb : s.cache a with
    | some e =>
      obtain ⟨st, b', rd⟩ := e
      cases st with
      | true =>
        simp only [hcb, Option.some.injEq, Prod.mk.injEq] at h ⊢
        obtain ⟨rfl, rfl⟩ := h
        exact ⟨fun _ h => List.mem_append_right _ h, fun _ => ⟨rfl, rfl⟩⟩
      | false =>
        simp only [hcb] at h ⊢
        cases hu : (if c.readUnstable then s.ucache a else none) with
        | some e =>
          obtain ⟨b', rd, ds⟩ := e
          simp only [hu, Option.some.injEq, Prod.mk.injEq] at h ⊢
          obtain ⟨rfl, rfl⟩ := h
          exact ⟨fun _ h => List.mem_append_right _ h, fun _ => ⟨rfl, rfl⟩⟩
        | none =>
        simp only [hu] at h ⊢
        cases ht : c.restart.target s.stack a with
        | some t =>
          simp only [ht, Option.some.injEq, Prod.mk.injEq] at h ⊢
          obtain ⟨rfl, rfl⟩ := h
          exact ⟨fun _ h => h, fun _ => ⟨rfl, rfl⟩⟩
        | none =>
          simp only [ht] at h ⊢
          exact hfr a _ b s' h
    | none =>
      simp only [hcb] at h ⊢
      cases hu : (if c.readUnstable then s.ucache a else none) with
      | some e =>
        obtain ⟨b', rd, ds⟩ := e
        simp only [hu, Option.some.injEq, Prod.mk.injEq] at h ⊢
        obtain ⟨rfl, rfl⟩ := h
        exact ⟨fun _ h => List.mem_append_right _ h, fun _ => ⟨rfl, rfl⟩⟩
      | none =>
      simp only [hu] at h ⊢
      cases ht : c.restart.target s.stack a with
      | some t =>
        simp only [ht, Option.some.injEq, Prod.mk.injEq] at h ⊢
        obtain ⟨rfl, rfl⟩ := h
        exact ⟨fun _ h => h, fun _ => ⟨rfl, rfl⟩⟩
      | none =>
        simp only [ht] at h ⊢
        exact hfr a _ b s' h

theorem frame_congr {n : Nat} (hc : ReadsOK g g' (fixCall c P g n) (fixCall c P g' n))
    (hfr : ReadsOK g g' (frame c P g n) (frame c P g' n)) :
    ReadsOK g g' (frame c P g (n + 1)) (frame c P g' (n + 1)) := by
  intro a s b s' h
  simp only [frame] at h
  split at h
  · contradiction
  · rename_i r s₁ hbody
    obtain ⟨-, hcb⟩ := runBody_congr g g' hc (P a) _ r s₁ hbody
    have hpr := popFrame_reads c a r s₁
    generalize hp : popFrame c a r s₁ = p at h hpr
    obtain ⟨v, grown, s₂⟩ := p
    simp only at h hpr
    cases hg : s₂.grow with
    | some ta =>
      obtain ⟨t, a'⟩ := ta
      simp only [hg] at h
      by_cases hta : t = a
      · rw [if_pos hta] at h
        obtain ⟨hm, hcc⟩ := hc a' _ b s' h
        refine ⟨fun x hx => hm x (by simp [hx]), fun hag => ?_⟩
        simp only [frame, hcb (fun x hx => hag x (hm x (by simp [hpr, hx])))]
        rw [hp]
        simp only [hg, if_pos hta]
        exact hcc hag
      · rw [if_neg hta] at h
        simp only [Option.some.injEq, Prod.mk.injEq] at h
        obtain ⟨rfl, rfl⟩ := h
        refine ⟨fun x hx => by simp [hx], fun hag => ?_⟩
        simp only [frame, hcb (fun x hx => hag x (by simp [hpr, hx]))]
        rw [hp]
        simp only [hg, if_neg hta]
    | none =>
      simp only [hg] at h
      split at h
      · rename_i hag'
        obtain ⟨hm, hcc⟩ := hfr a _ b s' h
        refine ⟨fun x hx => hm x (by simp [hx]), fun hag => ?_⟩
        simp only [frame, hcb (fun x hx => hag x (hm x (by simp [hpr, hx])))]
        rw [hp]
        simp only [hg, if_pos hag']
        exact hcc hag
      · rename_i hag'
        simp only [Option.some.injEq, Prod.mk.injEq] at h
        obtain ⟨rfl, rfl⟩ := h
        refine ⟨fun x hx => by simp [hx], fun hag => ?_⟩
        simp only [frame, hcb (fun x hx => hag x (by simp [hpr, hx]))]
        rw [hp]
        simp only [hg, if_neg hag']

theorem congr : ∀ n, ReadsOK g g' (fixCall c P g n) (fixCall c P g' n) ∧ ReadsOK g g' (frame c P g n) (frame c P g' n)
  | 0 => ⟨fun _ _ _ _ h => by simp [fixCall] at h, fun _ _ _ _ h => by simp [frame] at h⟩
  | n + 1 => ⟨call_congr c P g g' (congr n).2, frame_congr c P g g' (congr n).1 (congr n).2⟩

/-- **A run depends only on what it read.** If the algorithm returns a result in the global state `g`, it returns the
same result and final state in every global state `g'` that agrees with `g` on the reads of the run. -/
theorem run_congr {n : Nat} {w : W} {q : A → Option (Bool × B × List K)} {a₀ : A} {b : B} {s : State A B K W}
    (h : run c P g n w q a₀ = some (b, s)) (hag : ∀ x, x ∈ s.reads → g x = g' x) :
    run c P g' n w q a₀ = some (b, s) := by
  unfold run at h ⊢
  split at h
  · rename_i b' s₁ hrun
    rw [(congr c P g g' n).1 a₀ _ b' s₁ hrun |>.2 (by
      split at h
      · contradiction
      · simp only [Option.some.injEq, Prod.mk.injEq] at h
        obtain ⟨rfl, rfl⟩ := h
        exact hag)]
    exact h
  · contradiction

end Congr

end Iter
end MF
