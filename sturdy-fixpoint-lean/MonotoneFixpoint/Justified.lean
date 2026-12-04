import MonotoneFixpoint.Combinators

/-!
# Soundness per call: justified sets of analysis results

The iteration strategies of `sturdy.fix.iter` are stateful: while they iterate, the same call can be answered with
different results (results of different iterations, of different stack contexts, or of a cache entry that grew in
between), and their final results do not form a single function `p̂` with `eval p̂ ⊑ p̂`. To prove them sound, this
file refines Proposition 5.1 to the level of single calls.

* The abstract interpreter is a program for every call that requests the results of recursive calls (`Comp`, a free
  monad, like `Prog` in `Algorithm.lean`). Each request may be answered differently.
* The collecting semantics `eval : (A → C) → (A → C)` maps the concrete meaning of all calls to the concrete meaning of
  all calls, `C` a complete lattice, and the abstract interpreter is sound with respect to it *per request*
  (`Semantics.sound`): if every request `a'` of the program of `a` is answered with an abstract result `b'` that
  over-approximates the meaning of `a'`, then the result over-approximates the meaning of `a`.
* A *justified set* `J` of pairs of calls and results (`Justified`) is a set in which the program of every call
  `(a, b) ∈ J` yields `b` when every request is answered with a result that is *covered* by `J` (above a result of `J`
  for an upper bound of the call). Justified sets may be cyclic, like the fixpoint iteration: a recurrent call is
  answered with a cache entry that the iteration later shows to be above the result of the call.

`justified_sound` (Knaster-Tarski, `lfp_le`): every result that is covered by a justified set over-approximates the
collecting semantics. `postfixpoint_justified` shows that post-fixpoints (Proposition 5.1) are a special case.
For the iteration strategies, it is convenient to justify sets relative to hypotheses `H` (`JustifiedRel`), the cache
entries of calls on the stack, which are discharged when the iteration of the call stabilizes (`discharge`).

The order on calls allows stack widening: a request `a` may be answered with a result for an upper bound `a' ⊒ a`,
if the collecting semantics is monotone in the call (`Semantics.callMono`; for calls without an order, choose the
discrete order).
-/

set_option linter.unusedVariables false
set_option linter.unusedSectionVars false

namespace MF

universe u v

/-! ## Computations that request recursive calls -/

/-- A computation with requests of recursive calls `A` answered by results `B`, yielding `R`. -/
inductive Comp (A B R : Type) : Type where
  | ret : R → Comp A B R
  | call : A → (B → Comp A B R) → Comp A B R

namespace Comp
variable {A B R : Type}

/-- `Runs ans P r`: the computation `P` yields `r` when each request `a` is answered with some `b` such that
`ans a b`. Different requests of the same call may be answered differently. -/
inductive Runs (ans : A → B → Prop) : Comp A B R → R → Prop where
  | ret (r : R) : Runs ans (.ret r) r
  | call (a : A) (k : B → Comp A B R) (b : B) (r : R) : ans a b → Runs ans (k b) r → Runs ans (.call a k) r

theorem Runs.mono {ans ans' : A → B → Prop} (h : ∀ a b, ans a b → ans' a b) {P : Comp A B R} {r : R}
    (hr : Runs ans P r) : Runs ans' P r := by
  induction hr with
  | ret r => exact .ret r
  | call a k b r hab _ ih => exact .call a k b r (h a b hab) ih

/-- The result of a computation whose requests are answered by a function. -/
def run (p : A → B) : Comp A B R → R
  | ret r => r
  | call a k => run p (k (p a))

theorem runs_run (p : A → B) (P : Comp A B R) : Runs (fun a b => b = p a) P (P.run p) := by
  induction P with
  | ret r => exact .ret r
  | call a k ih => exact .call a k (p a) _ rfl (ih (p a))

end Comp

/-! ## Complete lattices of functions -/

instance instCompleteLatticeFun {α : Type u} {β : Type v} [CompleteLattice β] : CompleteLattice (α → β) where
  toPoset := instPosetFun
  sInf s := fun a => CompleteLattice.sInf (fun c => ∃ f, s f ∧ f a = c)
  sInf_le s f hf a := CompleteLattice.sInf_le _ _ ⟨f, hf, rfl⟩
  le_sInf s g h a := CompleteLattice.le_sInf _ _ (fun c ⟨f, hf, e⟩ => e ▸ h f hf a)

/-! ## The collecting semantics and the abstract interpreter -/

/-- An abstract interpreter (`prog`) that is sound per request with respect to a collecting semantics (`eval`). -/
structure Semantics (A B C : Type) [Poset A] [Poset B] [CompleteLattice C] where
  /-- The abstract interpreter: the program of a call, which requests the results of recursive calls. -/
  prog : A → Comp A B B
  /-- The collecting semantics in open-recursive style; its least fixpoint is the meaning of the program. -/
  eval : (A → C) → (A → C)
  /-- The concretization of abstract results. -/
  γ : B → C
  γ_mono : Monotone γ
  /-- The collecting semantics is monotone in the call (needed for stack widening only). -/
  callMono : ∀ X : A → C, Monotone X → Monotone (eval X)
  /-- Soundness per request: if every request is answered soundly, the result is sound. -/
  sound : ∀ (X : A → C) (a : A) (b : B), Comp.Runs (fun a' b' => X a' ≤ γ b') (prog a) b → eval X a ≤ γ b

variable {A B C : Type} [Poset A] [Poset B] [CompleteLattice C]

/-! ## Justified sets -/

/-- The union of two sets of pairs. -/
def RUnion (J H : A → B → Prop) : A → B → Prop := fun a b => J a b ∨ H a b

/-- The empty set of pairs. -/
def REmpty : A → B → Prop := fun _ _ => False

/-- `(a, b)` is covered by `J` if `J` contains a result below `b` for an upper bound of `a`. -/
def Covered (J : A → B → Prop) (a : A) (b : B) : Prop := ∃ a' b', a ≤ a' ∧ J a' b' ∧ b' ≤ b

/-- `J` is justified relative to the hypotheses `H`: the program of every call in `J` yields its result in `J` when
every request is answered by a result covered by `J` or `H`. -/
def JustifiedRel (S : Semantics A B C) (J H : A → B → Prop) : Prop :=
  ∀ a b, J a b → Comp.Runs (Covered (RUnion J H)) (S.prog a) b

/-- A justified set (without hypotheses). -/
def Justified (S : Semantics A B C) (J : A → B → Prop) : Prop := JustifiedRel S J REmpty

section Lemmas
variable {S : Semantics A B C}

theorem covered_of_mem {J : A → B → Prop} {a : A} {b : B} (h : J a b) : Covered J a b :=
  ⟨a, b, le_refl a, h, le_refl b⟩

theorem covered_mono {J J' : A → B → Prop} (h : ∀ a b, J a b → J' a b) {a : A} {b : B} (hc : Covered J a b) :
    Covered J' a b :=
  match hc with | ⟨a', b', ha, hj, hb⟩ => ⟨a', b', ha, h a' b' hj, hb⟩

theorem covered_le_call {J : A → B → Prop} {a₀ a : A} {b : B} (ha : a₀ ≤ a) (hc : Covered J a b) :
    Covered J a₀ b :=
  match hc with | ⟨a', b', ha', hj, hb⟩ => ⟨a', b', le_trans ha ha', hj, hb⟩

theorem covered_le_result {J : A → B → Prop} {a : A} {b b₁ : B} (hc : Covered J a b) (hb₁ : b ≤ b₁) :
    Covered J a b₁ :=
  match hc with | ⟨a', b', ha', hj, hb⟩ => ⟨a', b', ha', hj, le_trans hb hb₁⟩

theorem covered_union_left {J H : A → B → Prop} {a : A} {b : B} (hc : Covered J a b) : Covered (RUnion J H) a b :=
  covered_mono (fun _ _ h => Or.inl h) hc

theorem covered_union_right {J H : A → B → Prop} {a : A} {b : B} (hc : Covered H a b) : Covered (RUnion J H) a b :=
  covered_mono (fun _ _ h => Or.inr h) hc

theorem justifiedRel_empty (H : A → B → Prop) : JustifiedRel S REmpty H := fun _ _ h => nomatch h

theorem justifiedRel_weaken {J H H' : A → B → Prop} (hH : ∀ a b, H a b → H' a b) (hJ : JustifiedRel S J H) :
    JustifiedRel S J H' := fun a b h =>
  Comp.Runs.mono (fun _ _ => covered_mono fun _ _ h => h.elim Or.inl (fun h => Or.inr (hH _ _ h))) (hJ a b h)

theorem justifiedRel_union {J₁ J₂ H : A → B → Prop} (h₁ : JustifiedRel S J₁ H) (h₂ : JustifiedRel S J₂ H) :
    JustifiedRel S (RUnion J₁ J₂) H := by
  intro a b h
  have mono₁ : ∀ x y, RUnion J₁ H x y → RUnion (RUnion J₁ J₂) H x y :=
    fun x y h => h.elim (fun h => Or.inl (Or.inl h)) Or.inr
  have mono₂ : ∀ x y, RUnion J₂ H x y → RUnion (RUnion J₁ J₂) H x y :=
    fun x y h => h.elim (fun h => Or.inl (Or.inr h)) Or.inr
  cases h with
  | inl h => exact Comp.Runs.mono (fun _ _ => covered_mono mono₁) (h₁ a b h)
  | inr h => exact Comp.Runs.mono (fun _ _ => covered_mono mono₂) (h₂ a b h)

/-- Adds a pair to a set of pairs. -/
def RInsert (J : A → B → Prop) (a : A) (b : B) : A → B → Prop := fun x y => J x y ∨ (x = a ∧ y = b)

theorem rinsert_mem (J : A → B → Prop) (a : A) (b : B) : RInsert J a b a b := Or.inr ⟨rfl, rfl⟩

/-- A call whose program yields `r` with answers covered by `J` and `H` can be added to `J`. -/
theorem justifiedRel_insert {J H : A → B → Prop} {a : A} {r : B} (hJ : JustifiedRel S J H)
    (hr : Comp.Runs (Covered (RUnion J H)) (S.prog a) r) : JustifiedRel S (RInsert J a r) H := by
  have mono : ∀ x y, RUnion J H x y → RUnion (RInsert J a r) H x y :=
    fun x y h => h.elim (fun h => Or.inl (Or.inl h)) Or.inr
  intro x y h
  cases h with
  | inl h => exact Comp.Runs.mono (fun _ _ => covered_mono mono) (hJ x y h)
  | inr h => obtain ⟨rfl, rfl⟩ := h; exact Comp.Runs.mono (fun _ _ => covered_mono mono) hr

/-- **Discharging a hypothesis.** A hypothesis `(d, e)` (a recurrent call `d` answered with the cache entry `e`) can be
removed once `J` covers `(d, e)`, i.e., once the iteration of `d` yields a result below `e`. -/
theorem discharge {J H H' : A → B → Prop} {d : A} {e : B} (hJ : JustifiedRel S J H')
    (hH : ∀ x y, H' x y → H x y ∨ (x = d ∧ y = e)) (hd : Covered J d e) : JustifiedRel S J H := by
  intro a b h
  apply Comp.Runs.mono _ (hJ a b h)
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

end Lemmas

/-! ## Soundness of justified sets -/

/-- **Soundness of justified sets.** Every result covered by a justified set over-approximates the collecting
semantics of the call. The proof constructs the post-fixpoint `X a = ⨅ {γ b | (a', b) ∈ J, a ⊑ a'}` of the collecting
semantics, which is below the least fixpoint by Knaster-Tarski. -/
theorem justified_sound (S : Semantics A B C) {J : A → B → Prop} (hJ : Justified S J) {a : A} {b : B}
    (hc : Covered J a b) : lfp S.eval a ≤ S.γ b := by
  let X : A → C := fun a => CompleteLattice.sInf (fun c => ∃ a' b', a ≤ a' ∧ J a' b' ∧ c = S.γ b')
  have hX : ∀ a a' b', a ≤ a' → J a' b' → X a ≤ S.γ b' :=
    fun a a' b' ha hj => CompleteLattice.sInf_le _ _ ⟨a', b', ha, hj, rfl⟩
  have hXc : ∀ a b, Covered J a b → X a ≤ S.γ b :=
    fun a b ⟨a', b', ha, hj, hb⟩ => le_trans (hX a a' b' ha hj) (S.γ_mono _ _ hb)
  have hXmono : Monotone X := by
    intro a₁ a₂ h
    apply CompleteLattice.le_sInf
    intro c ⟨a', b', ha, hj, hc⟩
    exact hc ▸ hX a₁ a' b' (le_trans h ha) hj
  have hpost : S.eval X ≤ X := by
    intro a
    apply CompleteLattice.le_sInf
    intro c ⟨a', b', ha, hj, hc⟩
    rw [hc]
    have hruns : Comp.Runs (fun x y => X x ≤ S.γ y) (S.prog a') b' := by
      apply Comp.Runs.mono _ (hJ a' b' hj)
      intro x y hcov
      apply hXc
      exact covered_mono (fun _ _ h => h.elim id (fun h => nomatch h)) hcov
    exact le_trans (S.callMono X hXmono a a' ha) (S.sound X a' b' hruns)
  exact le_trans (lfp_le S.eval hpost a) (hXc a b hc)

/-- Proposition 5.1 as a special case: an abstract post-fixpoint `p̂` (the program of every call, with requests
answered by `p̂`, yields a result below `p̂`) is sound. -/
theorem postfixpoint_justified (S : Semantics A B C) (p : A → B)
    (hpost : ∀ a, (S.prog a).run p ≤ p a) (a : A) : lfp S.eval a ≤ S.γ (p a) := by
  let J : A → B → Prop := fun a b => b = (S.prog a).run p
  have hJ : Justified S J := by
    intro a b hb
    rw [hb]
    apply Comp.Runs.mono _ (Comp.runs_run p (S.prog a))
    intro x y hy
    rw [hy]
    exact ⟨x, _, le_refl x, Or.inl rfl, hpost x⟩
  exact justified_sound S hJ ⟨a, _, le_refl a, rfl, hpost a⟩

end MF
