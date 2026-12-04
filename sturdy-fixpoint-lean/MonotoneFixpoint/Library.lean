import MonotoneFixpoint.Combinators

/-!
# The fixpoint combinators of `sturdy.fix` (Section 4)

This file formalizes the combinators of `sturdy-core/src/main/scala/sturdy/fix` that do not iterate (`Combinators.scala`,
`Logger.scala`, `Contextual.scala`) and the corresponding combinators of Section 4 of the paper, and proves them sound
in the sense of Section 5 (`SoundCombinator`). The iteration strategies `innermost`, `outermost` and `topmost`
(`iter/*.scala`), and the stack widening that they perform, are formalized in `Iteration.lean`.

## Soundness is inflationarity

The soundness of an atomic combinator, `∀ monotone f̂, x̂. φ (f̂ x̂) ⊑ x̂ ⟹ f̂ x̂ ⊑ x̂`, is equivalent to
`∀ y. y ⊑ φ y` (`sound_iff_inflationary`): instantiating `f̂` with the constant function `fun _ => y`, which is
monotone, and `x̂` with `φ y` yields `y ⊑ φ y`; the converse is Theorem 5.3. Consequently, a combinator is sound if and
only if it is extensive (`extensive_iff_sound`), sound combinators compose without the monotonicity assumption of
`sound_comp` (`sound_comp'`), and a combinator is sound if, at every call, its result is above the result of a sound
combinator (`pointwise_sound`). This covers all higher-order combinators that choose between combinators per call:
`filter`, `conditional`, `dispatch`, `unwind`, `φ_unroll`, `φ_unfold`, and `select` (`φ_alternative` with an effectful
predicate).

## Stateful combinators

Several Scala combinators keep mutable state (the step counter of `Unwind`, the logger of `Log`, the current context
of `ContextSensitive`, the predecessor of the control-flow graph). As in the paper (which threads such state through
the arrow computation), the state is modelled as information that is available at the call: the choice of a combinator
may depend on arbitrary information, even on the function `f` itself (`select`), so the theorems hold for every
behavior of the state.
-/

set_option linter.unusedVariables false

namespace MF

universe u v w

/-! ## Soundness and inflationarity -/

section General
variable {D : Type u} [Poset D]

/-- An inflationary combinator: `y ⊑ φ y` for all `y`. -/
def Inflationary (φ : D → D) : Prop := ∀ y : D, y ≤ φ y

/-- A sound combinator is inflationary: instantiate the monotone function with the constant function `fun _ => y`. -/
theorem inflationary_of_sound {φ : D → D} (h : SoundCombinator φ) : Inflationary φ :=
  fun y => h (fun _ => y) (fun _ _ _ => le_refl y) (φ y) (le_refl _)

theorem sound_of_inflationary {φ : D → D} (h : Inflationary φ) : SoundCombinator φ :=
  extensive_sound (fun f _ x => h (f x))

/-- The soundness of an atomic combinator (Section 5) is inflationarity. -/
theorem sound_iff_inflationary (φ : D → D) : SoundCombinator φ ↔ Inflationary φ :=
  ⟨inflationary_of_sound, sound_of_inflationary⟩

/-- The converse of Theorem 5.3: a combinator is sound if and only if it is extensive. -/
theorem extensive_iff_sound (φ : D → D) : Extensive φ ↔ SoundCombinator φ :=
  ⟨extensive_sound, fun h f _ x => inflationary_of_sound h (f x)⟩

/-- The composition of sound combinators is sound, without monotonicity assumptions (cf. `sound_comp`). -/
theorem sound_comp' {φ₁ φ₂ : D → D} (h₁ : SoundCombinator φ₁) (h₂ : SoundCombinator φ₂) :
    SoundCombinator (φ₁ ∘ φ₂) :=
  sound_of_inflationary fun y => le_trans (inflationary_of_sound h₂ y) (inflationary_of_sound h₁ (φ₂ y))

/-- A combinator that is above a sound combinator is sound. -/
theorem sound_of_le {φ ψ : D → D} (h : SoundCombinator ψ) (hle : ∀ y, ψ y ≤ φ y) : SoundCombinator φ :=
  sound_of_inflationary fun y => le_trans (inflationary_of_sound h y) (hle y)

end General

/-! ## Combinators on abstract interpreters `α → β` (namespace `MF.Fix`, after `sturdy.fix`) -/

namespace Fix

/-- Fixpoint combinators as in `sturdy.fix.Combinator[Dom, Codom]`: functions `(Dom => Codom) => (Dom => Codom)`. -/
abbrev Comb (α : Type u) (β : Type v) := (α → β) → (α → β)

section Pointwise
variable {α : Type u} {β : Type v} [Poset β]

/-- **Pointwise interleaving.** A combinator that, at every call, yields a result above the result of one of a family
of sound combinators is sound. Which combinator is chosen may depend on the call and on the function. -/
theorem pointwise_sound {ι : Type w} {φ : Comb α β} (φs : ι → Comb α β) (hs : ∀ i, SoundCombinator (φs i))
    (h : ∀ (f : α → β) (a : α), ∃ i, φs i f a ≤ φ f a) : SoundCombinator φ := by
  apply sound_of_inflationary
  intro y a
  obtain ⟨i, hi⟩ := h y a
  exact le_trans (inflationary_of_sound (hs i) y a) hi

/-- `sturdy.fix.identity`. -/
def identity : Comb α β := fun f => f

theorem identity_sound : SoundCombinator (identity : Comb α β) := sound_id

/-- `sturdy.fix.filter`: applies `φ` to calls that satisfy the predicate and skips it otherwise. Unlike
`MF.alternative`, the predicate is evaluated on the call, as in the Scala implementation and in the paper. -/
def filter (pred : α → Bool) (φ : Comb α β) : Comb α β := fun f a => if pred a then φ f a else f a

theorem filter_sound (pred : α → Bool) {φ : Comb α β} (h : SoundCombinator φ) : SoundCombinator (filter pred φ) := by
  apply pointwise_sound (fun b : Bool => if b then φ else identity)
  · intro b; cases b
    · exact identity_sound
    · exact h
  · intro f a
    refine ⟨pred a, ?_⟩
    unfold filter; cases pred a <;> exact le_refl _

/-- `sturdy.fix.conditional`. -/
def conditional (cond : α → Bool) (φ₁ φ₂ : Comb α β) : Comb α β := fun f a => if cond a then φ₁ f a else φ₂ f a

theorem conditional_sound (cond : α → Bool) {φ₁ φ₂ : Comb α β} (h₁ : SoundCombinator φ₁) (h₂ : SoundCombinator φ₂) :
    SoundCombinator (conditional cond φ₁ φ₂) := by
  apply pointwise_sound (fun b : Bool => if b then φ₁ else φ₂)
  · intro b; cases b
    · exact h₂
    · exact h₁
  · intro f a
    refine ⟨cond a, ?_⟩
    unfold conditional; cases cond a <;> exact le_refl _

/-- `sturdy.fix.dispatch`: chooses one of several combinators (`none` corresponds to a negative index in Scala). -/
def dispatch {ι : Type w} (choose : α → Option ι) (φs : ι → Comb α β) : Comb α β := fun f a =>
  match choose a with
  | some i => φs i f a
  | none => f a

theorem dispatch_sound {ι : Type w} (choose : α → Option ι) {φs : ι → Comb α β} (h : ∀ i, SoundCombinator (φs i)) :
    SoundCombinator (dispatch choose φs) := by
  apply pointwise_sound (fun o : Option ι => match o with | some i => φs i | none => identity)
  · intro o; cases o
    · exact identity_sound
    · exact h _
  · intro f a
    refine ⟨choose a, ?_⟩
    unfold dispatch; cases choose a <;> exact le_refl _

/-- `φ_alternative` with an effectful predicate (Section 4.1): the choice may depend on arbitrary information, here
even on the function itself. Stateful choices (counters, performance metrics) are instances. -/
def select (choose : (α → β) → α → Bool) (φ₁ φ₂ : Comb α β) : Comb α β := fun f a =>
  if choose f a then φ₁ f a else φ₂ f a

theorem select_sound (choose : (α → β) → α → Bool) {φ₁ φ₂ : Comb α β} (h₁ : SoundCombinator φ₁)
    (h₂ : SoundCombinator φ₂) : SoundCombinator (select choose φ₁ φ₂) := by
  apply pointwise_sound (fun b : Bool => if b then φ₁ else φ₂)
  · intro b; cases b
    · exact h₂
    · exact h₁
  · intro f a
    refine ⟨choose f a, ?_⟩
    unfold select; cases choose f a <;> exact le_refl _

/-- `sturdy.fix.unwind steps φ`: the first `steps - 1` invocations call the abstract interpreter directly, all later
ones go through `φ`. `count a` is the number of earlier invocations (the mutable counter `stepsLeft` of the Scala
implementation). -/
def unwind (steps : Nat) (count : α → Nat) (φ : Comb α β) : Comb α β := fun f a =>
  if count a + 1 < steps then f a else φ f a

theorem unwind_sound (steps : Nat) (count : α → Nat) {φ : Comb α β} (h : SoundCombinator φ) :
    SoundCombinator (unwind steps count φ) := by
  apply sound_of_le (select_sound (fun _ a => decide (count a + 1 < steps)) identity_sound h)
  intro y a
  simp only [select, unwind, identity]
  by_cases hc : count a + 1 < steps <;> simp [hc] <;> exact le_refl _

/-- `φ_unroll limit φ` (Section 4.2): calls the abstract interpreter directly as long as the call occurs at most
`limit` times on the stack (`callCount`, part of the input). -/
def unroll (limit : Nat) (callCount : α → Nat) (φ : Comb α β) : Comb α β := fun f a =>
  if callCount a ≤ limit then f a else φ f a

theorem unroll_sound (limit : Nat) (callCount : α → Nat) {φ : Comb α β} (h : SoundCombinator φ) :
    SoundCombinator (unroll limit callCount φ) := by
  apply sound_of_le (select_sound (fun _ a => decide (callCount a ≤ limit)) identity_sound h)
  intro y a
  simp only [select, unroll, identity]
  by_cases hc : callCount a ≤ limit <;> simp [hc] <;> exact le_refl _

/-- `φ_unfold limit φ` (Section 4.2): calls the abstract interpreter directly as long as the stack is small. -/
def unfold (limit : Nat) (stackSize : α → Nat) (φ : Comb α β) : Comb α β := unroll limit stackSize φ

theorem unfold_sound (limit : Nat) (stackSize : α → Nat) {φ : Comb α β} (h : SoundCombinator φ) :
    SoundCombinator (unfold limit stackSize φ) :=
  unroll_sound limit stackSize h

/-- Tracing combinators (Section 4.3): run `φ` and post-process its result with an extensive function `t`, e.g.,
add the edge from the predecessor to the call to the control-flow graph that is part of the output (`φ_CFG`).
`sturdy.fix.log` (`Log`, `ControlLogger`, `φ_debug`), `ContextSensitive` (which only switches the context that inner
combinators read), and `CheckThreadInterrupted` (when it does not abort the analysis) return the result of `φ`
unchanged, i.e., `t a b = b`. -/
def trace (t : α → β → β) (φ : Comb α β) : Comb α β := fun f a => t a (φ f a)

theorem trace_sound {t : α → β → β} (ht : ∀ a b, b ≤ t a b) {φ : Comb α β} (h : SoundCombinator φ) :
    SoundCombinator (trace t φ) :=
  sound_of_le h fun y a => ht a (φ y a)

/-- `sturdy.fix.log`, `contextSensitive`, `checkThreadInterrupted`: result-preserving wrappers. -/
def wrap (φ : Comb α β) : Comb α β := trace (fun _ b => b) φ

theorem wrap_sound {φ : Comb α β} (h : SoundCombinator φ) : SoundCombinator (wrap φ) :=
  trace_sound (fun _ b => le_refl b) h

end Pointwise

section Const
variable {α : Type u} {β : Type v} [Lattice β]

/-- `sturdy.fix.const`: ignores the abstract interpreter. -/
def const (c : α → β) : Comb α β := fun _ => c

/-- `const c` is sound if and only if `c` answers every call with `⊤`; in particular `const` is not a sound
combinator in general (it may only be used where soundness is not required, e.g., in tests). -/
theorem const_sound_iff (c : α → β) : SoundCombinator (const c) ↔ ∀ a, c a = ⊤ := by
  rw [sound_iff_inflationary]
  constructor
  · intro h a
    exact le_antisymm (le_top _) (h (fun _ => ⊤) a)
  · intro h y a
    simp only [const, h]
    exact le_top _

end Const

/-! ## Input widening (`φ_stackWiden`, `φ_callsiteSensitive`)

`φ_stackWiden ∇ f = f ∘ ∇` calls the abstract interpreter with an upper bound of the call. Corollary 5.4 argues that
this is extensive "by monotonicity of `f̂`". The argument needs the *results* `f̂ x̂` to be monotone in the call, which
the atomic soundness definition does not provide: `stackWiden` is not sound in the sense of `SoundCombinator`
(`stackWiden_not_sound`). It is sound for interpreters whose results are monotone in the call (`stackWiden_soundFor`),
but the fixpoint `p = φ (eval p)` of a fixpoint algorithm with stack widening is in general not monotone in the call,
so Theorem 5.2 does not apply. `WideningOrder.lean` fixes this by comparing results up to an upper bound of the call
(`⊑↑`), for which stack widening is sound (`stackWiden_soundUp`), and `Iteration.lean` proves stack widening sound for
the iteration strategies of `sturdy.fix.iter`. Both assume that the collecting semantics is monotone in the call. -/

section Widening
variable {α : Type u} {β : Type v} [Poset α] [Poset β]

/-- `φ_stackWiden ∇`: call the abstract interpreter with an upper bound of the call. -/
def stackWiden (w : α → α) : Comb α β := fun f a => f (w a)

/-- Soundness relative to a property `P` of the results of the abstract interpreter. -/
def SoundFor {D : Type u} [Poset D] (P : D → Prop) (φ : D → D) : Prop :=
  ∀ f : D → D, Monotone f → ∀ x : D, P (f x) → φ (f x) ≤ x → f x ≤ x

/-- Theorem 5.2 for `SoundFor`: if all results of the abstract interpreter satisfy `P`, a fixpoint algorithm with a
combinator that is sound for `P` computes a post-fixpoint. -/
theorem fix_postfixpoint_for {D : Type u} [Poset D] {P : D → Prop} {φ : D → D} (hφ : SoundFor P φ) {eval : D → D}
    (heval : Monotone eval) (hP : ∀ p, P (eval p)) {p : D} (hp : p = φ (eval p)) : eval p ≤ p :=
  hφ eval heval p (hP p) (le_of_eq hp.symm)

/-- Corollary 5.4 for `φ_stackWiden`, made precise: sound for abstract interpreters with results that are monotone in
the call. -/
theorem stackWiden_soundFor {w : α → α} (hw : ∀ a, a ≤ w a) :
    SoundFor (fun y : α → β => Monotone y) (stackWiden w) := by
  intro f _ x hmono hx a
  exact le_trans (hmono _ _ (hw a)) (hx a)

end Widening

section CallsiteSensitive
variable {α : Type u} {β : Type v} [Lattice α] [Poset β]

/-- `φ_callsiteSensitive`: call the abstract interpreter with the join of the call and the call that is cached for
the context of the call; as for `stackWiden`, the result is an upper bound of the call. -/
def callsiteSensitive (cached : α → α) : Comb α β := stackWiden (fun a => a ⊔ cached a)

theorem callsiteSensitive_soundFor (cached : α → α) :
    SoundFor (fun y : α → β => Monotone y) (callsiteSensitive cached) :=
  stackWiden_soundFor (fun a => le_join_left a (cached a))

end CallsiteSensitive

section Counterexample

/-- The order `false ≤ true` on `Bool`. -/
local instance : Poset Bool where
  le x y := x = false ∨ y = true
  le_refl x := by cases x <;> simp
  le_trans x y z := by cases x <;> cases y <;> cases z <;> simp
  le_antisymm x y := by cases x <;> cases y <;> simp

/-- Stack widening is not sound in the sense of `SoundCombinator`: widening the call `false` to `true` is not
inflationary for the (non-monotone) negation. -/
theorem stackWiden_not_sound : ¬ SoundCombinator (stackWiden (fun _ : Bool => true) : Comb Bool Bool) := by
  intro h
  have := inflationary_of_sound h (fun b => !b) false
  simp [stackWiden, LE.le] at this

end Counterexample

end Fix

end MF

/-- info: 'MF.Fix.dispatch_sound' depends on axioms: [Quot.sound] -/
#guard_msgs in
#print axioms MF.Fix.dispatch_sound
