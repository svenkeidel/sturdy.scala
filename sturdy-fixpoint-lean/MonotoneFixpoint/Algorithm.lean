import MonotoneFixpoint.MonotoneState

/-!
# A fixpoint algorithm with a global monotone heap

The abstract interpreter is given as a program that requests the analysis of recursive calls: `Prog A B H R` is a
free monad over the effect `call : A → H → B × H` (a recursive call of the abstract interpreter with a call and an
input heap, returning a result and an output heap). The open-recursive abstract interpreter of the paper is the
interpretation of these programs with a function that answers the recursive calls (`Prog.run`).

The fixpoint algorithm keeps
* a cache `A → Option B` that is keyed by calls only (not by heaps),
* the list of discovered calls,
* one global heap that only grows.
It analyzes all discovered calls in passes. A call is analyzed in the current global heap; recursive calls are
answered from the cache with the current global heap as output heap; recursive calls in a heap that is not below the
global heap grow the global heap; new calls are added to the cache with `⊥`. The result of the analysis of a call is
joined (or widened) into its cache entry, its output heap into the global heap. The algorithm stops after the first
pass that changes nothing.

`solve_sound`: if the algorithm returns a state, its cache and global heap represent a post-fixpoint of the abstract
interpreter (`embed`), which is sound by Proposition 5.1, and the initial call in the initial heap is answered by the
cache.
-/

set_option linter.unusedSectionVars false
set_option linter.unusedVariables false

namespace MF

/-- Programs that request recursive calls of the abstract interpreter (a free monad). -/
inductive Prog (A B H R : Type) : Type where
  | ret : R → Prog A B H R
  | call : A → H → (B × H → Prog A B H R) → Prog A B H R

namespace Prog
variable {A B H R : Type}

/-- The meaning of a program, given a function that answers recursive calls. -/
def run (p : A → H → B × H) : Prog A B H R → R
  | ret r => r
  | call a h k => run p (k (p a h))

end Prog

variable {A B H : Type} [Lattice B] [Lattice H]

/-- A language: the program of the abstract interpreter for every call and input heap. The abstract interpreter must
be monotone and monotone in the input heap. -/
structure Language (A B H : Type) [Lattice B] [Lattice H] where
  prog : A → H → Prog A B H (B × H)
  mono : Monotone (fun (p : Dom A B H) (a : A) (h : H) => (prog a h).run p)
  heapMono : ∀ p : Dom A B H, HeapMonotone p → HeapMonotone (fun (a : A) (h : H) => (prog a h).run p)

/-- The abstract interpreter of a language in open-recursive style. -/
def Language.interp (L : Language A B H) : AbstractInterpreter A B H where
  eval p a h := (L.prog a h).run p
  mono := L.mono
  heapMono := L.heapMono

/-- An upper bound operator, e.g., a join or a widening operator. -/
structure UpperBound (α : Type) [Poset α] where
  op : α → α → α
  left : ∀ x y : α, x ≤ op x y
  right : ∀ x y : α, y ≤ op x y

def UpperBound.join (α : Type) [Lattice α] : UpperBound α :=
  ⟨Lattice.join, Lattice.le_join_left, Lattice.le_join_right⟩

/-- The operators that the algorithm uses to grow cache entries and the global heap. -/
structure Config (B H : Type) [Lattice B] [Lattice H] where
  widenB : UpperBound B
  widenH : UpperBound H

/-- The state of the algorithm. -/
structure State (A B H : Type) where
  cache : A → Option B
  calls : List A
  heap : H
  changed : Bool

variable [DecidableEq A] [∀ x y : B, Decidable (x ≤ y)] [∀ x y : H, Decidable (x ≤ y)]

def update (q : A → Option B) (a : A) (b : B) : A → Option B := fun x => if x = a then some b else q x

/-- Grows the global heap by `h` (if `h` is not below it). -/
def growHeap (c : Config B H) (s : State A B H) (h : H) : State A B H :=
  if h ≤ s.heap then s else { s with heap := c.widenH.op s.heap h, changed := true }

/-- Grows the cache entry of `a` by `b` (if `b` is not below it). -/
def growEntry (c : Config B H) (s : State A B H) (a : A) (b : B) : State A B H :=
  if b ≤ (s.cache a).getD ⊥ then s
  else { s with cache := update s.cache a (c.widenB.op ((s.cache a).getD ⊥) b), changed := true }

/-- Adds a call to the cache (with `⊥`) if it is not cached. -/
def discover (s : State A B H) (a : A) : State A B H :=
  match s.cache a with
  | some _ => s
  | none => { s with cache := update s.cache a ⊥, calls := a :: s.calls, changed := true }

/-- Answers a recursive call `a` in heap `h`: grows the global heap by `h`, discovers `a`, and answers with the cache
entry of `a` and the global heap. -/
def answer (c : Config B H) (s : State A B H) (a : A) (h : H) : (B × H) × State A B H :=
  let s₁ := discover (growHeap c s h) a
  (((s₁.cache a).getD ⊥, s₁.heap), s₁)

/-- Runs a program, answering its recursive calls with `answer`. -/
def runI {R : Type} (c : Config B H) : Prog A B H R → State A B H → R × State A B H
  | .ret r, s => (r, s)
  | .call a h k, s => runI c (k (answer c s a h).1) (answer c s a h).2

/-- Analyzes a call in the global heap and grows its cache entry and the global heap by the result. -/
def analyze (L : Language A B H) (c : Config B H) (s : State A B H) (a : A) : State A B H :=
  let r := runI c (L.prog a s.heap) s
  growHeap c (growEntry c r.2 a r.1.1) r.1.2

/-- Analyzes all discovered calls. -/
def pass (L : Language A B H) (c : Config B H) (s : State A B H) : State A B H :=
  s.calls.foldl (analyze L c) { s with changed := false }

/-- Iterates passes until a pass changes nothing (with fuel). -/
def solve (L : Language A B H) (c : Config B H) : Nat → State A B H → Option (State A B H)
  | 0, _ => none
  | n + 1, s => if (pass L c s).changed then solve L c n (pass L c s) else some (pass L c s)

/-- The initial state for the analysis of call `a₀` in heap `h₀`. -/
def init (a₀ : A) (h₀ : H) : State A B H :=
  { cache := update (fun _ => none) a₀ ⊥, calls := [a₀], heap := h₀, changed := true }

/-! ## Monotonicity of the state -/

/-- Every cached call has been discovered. -/
def Inv (s : State A B H) : Prop := ∀ a b, s.cache a = some b → a ∈ s.calls

/-- The state grows: cached calls stay cached, discovered calls stay discovered, the heap grows, and a change is
never forgotten. -/
structure Grows (s t : State A B H) : Prop where
  cache : ∀ a b, s.cache a = some b → ∃ b', t.cache a = some b'
  calls : ∀ a, a ∈ s.calls → a ∈ t.calls
  heap : s.heap ≤ t.heap
  changed : s.changed = true → t.changed = true

theorem Grows.refl (s : State A B H) : Grows s s :=
  ⟨fun _ b h => ⟨b, h⟩, fun _ h => h, le_refl _, id⟩

theorem Grows.trans {s t u : State A B H} (h₁ : Grows s t) (h₂ : Grows t u) : Grows s u where
  cache a b h := match h₁.cache a b h with | ⟨b', h'⟩ => h₂.cache a b' h'
  calls a h := h₂.calls a (h₁.calls a h)
  heap := le_trans h₁.heap h₂.heap
  changed h := h₂.changed (h₁.changed h)

theorem update_eq (q : A → Option B) (a : A) (b : B) : update q a b a = some b := by simp [update]

theorem update_ne (q : A → Option B) {a x : A} (b : B) (h : x ≠ a) : update q a b x = q x := by simp [update, h]

theorem update_cached (q : A → Option B) (a : A) (b : B) (x : A) (b₀ : B) (h : q x = some b₀) :
    ∃ b', update q a b x = some b' := by
  by_cases hx : x = a
  · exact ⟨b, by simp [update, hx]⟩
  · exact ⟨b₀, by simp [update, hx, h]⟩

theorem growHeap_grows (c : Config B H) (s : State A B H) (h : H) : Grows s (growHeap c s h) := by
  unfold growHeap; split
  · exact Grows.refl s
  · exact ⟨fun _ b hb => ⟨b, hb⟩, fun _ h => h, c.widenH.left _ _, fun _ => rfl⟩

theorem growHeap_inv (c : Config B H) (s : State A B H) (h : H) (hinv : Inv s) : Inv (growHeap c s h) := by
  unfold growHeap; split
  · exact hinv
  · exact hinv

theorem growHeap_le (c : Config B H) (s : State A B H) (h : H) : h ≤ (growHeap c s h).heap := by
  unfold growHeap; split
  · assumption
  · exact c.widenH.right _ _

theorem growHeap_unchanged (c : Config B H) (s : State A B H) (h : H) (ht : (growHeap c s h).changed = false) :
    growHeap c s h = s ∧ h ≤ s.heap := by
  unfold growHeap at ht ⊢; split
  · exact ⟨rfl, by assumption⟩
  · next hh => simp [hh] at ht

theorem growEntry_grows (c : Config B H) (s : State A B H) (a : A) (b : B) : Grows s (growEntry c s a b) := by
  unfold growEntry; split
  · exact Grows.refl s
  · exact ⟨fun x b hb => update_cached _ a _ x b hb, fun _ h => h, le_refl _, fun _ => rfl⟩

theorem growEntry_inv (c : Config B H) (s : State A B H) (a : A) (b : B) (hinv : Inv s) (ha : a ∈ s.calls) :
    Inv (growEntry c s a b) := by
  unfold growEntry; split
  · exact hinv
  · intro x b' hb
    simp only at hb ⊢
    by_cases hx : x = a
    · subst hx; exact ha
    · rw [update_ne _ _ hx] at hb; exact hinv x b' hb

theorem growEntry_unchanged (c : Config B H) (s : State A B H) (a : A) (b : B)
    (ht : (growEntry c s a b).changed = false) (hs : s.changed = false) :
    growEntry c s a b = s ∧ b ≤ (s.cache a).getD ⊥ := by
  unfold growEntry at ht ⊢; split
  · exact ⟨rfl, by assumption⟩
  · next hb => simp [hb] at ht

theorem discover_grows (s : State A B H) (a : A) : Grows s (discover s a) := by
  unfold discover; split
  · exact Grows.refl s
  · exact ⟨fun x b hb => update_cached _ a ⊥ x b hb, fun x hx => List.mem_cons_of_mem a hx, le_refl _, fun _ => rfl⟩

theorem discover_inv (s : State A B H) (a : A) (hinv : Inv s) : Inv (discover s a) := by
  unfold discover; split
  · exact hinv
  · intro x b hb
    simp only at hb ⊢
    by_cases hx : x = a
    · subst hx; exact List.mem_cons_self
    · rw [update_ne _ _ hx] at hb; exact List.mem_cons_of_mem a (hinv x b hb)

theorem discover_unchanged (s : State A B H) (a : A) (ht : (discover s a).changed = false) :
    discover s a = s ∧ ∃ b, s.cache a = some b := by
  cases hc : s.cache a with
  | some b => exact ⟨by simp [discover, hc], b, rfl⟩
  | none => simp [discover, hc] at ht

theorem answer_grows (c : Config B H) (s : State A B H) (a : A) (h : H) : Grows s (answer c s a h).2 :=
  Grows.trans (growHeap_grows c s h) (discover_grows _ a)

theorem answer_inv (c : Config B H) (s : State A B H) (a : A) (h : H) (hinv : Inv s) : Inv (answer c s a h).2 :=
  discover_inv _ a (growHeap_inv c s h hinv)

theorem runI_grows {R : Type} (c : Config B H) (P : Prog A B H R) (s : State A B H) :
    Grows s (runI c P s).2 := by
  induction P generalizing s with
  | ret r => exact Grows.refl s
  | call a h k ih => exact Grows.trans (answer_grows c s a h) (ih _ _)

theorem runI_inv {R : Type} (c : Config B H) (P : Prog A B H R) (s : State A B H) (hinv : Inv s) :
    Inv (runI c P s).2 := by
  induction P generalizing s with
  | ret r => exact hinv
  | call a h k ih => exact ih _ _ (answer_inv c s a h hinv)

theorem analyze_grows (L : Language A B H) (c : Config B H) (s : State A B H) (a : A) :
    Grows s (analyze L c s a) :=
  Grows.trans (runI_grows c _ s) (Grows.trans (growEntry_grows c _ a _) (growHeap_grows c _ _))

theorem analyze_inv (L : Language A B H) (c : Config B H) (s : State A B H) (a : A) (hinv : Inv s)
    (ha : a ∈ s.calls) : Inv (analyze L c s a) :=
  growHeap_inv c _ _ (growEntry_inv c _ a _ (runI_inv c _ s hinv) ((runI_grows c _ s).calls a ha))

theorem foldl_grows (L : Language A B H) (c : Config B H) (l : List A) (s : State A B H) :
    Grows s (l.foldl (analyze L c) s) := by
  induction l generalizing s with
  | nil => exact Grows.refl s
  | cons a l ih => exact Grows.trans (analyze_grows L c s a) (ih _)

theorem foldl_inv (L : Language A B H) (c : Config B H) (l : List A) (s : State A B H) (hinv : Inv s)
    (hl : ∀ a, a ∈ l → a ∈ s.calls) : Inv (l.foldl (analyze L c) s) := by
  induction l generalizing s with
  | nil => exact hinv
  | cons a l ih =>
    apply ih _ (analyze_inv L c s a hinv (hl a List.mem_cons_self))
    intro x hx
    exact (analyze_grows L c s a).calls x (hl x (List.mem_cons_of_mem a hx))

theorem pass_inv (L : Language A B H) (c : Config B H) (s : State A B H) (hinv : Inv s) : Inv (pass L c s) :=
  foldl_inv L c s.calls _ hinv (fun _ h => h)

theorem pass_grows (L : Language A B H) (c : Config B H) (s : State A B H) :
    Grows { s with changed := false } (pass L c s) :=
  foldl_grows L c s.calls _

/-! ## A pass that changes nothing -/

/-- A step that ends without the change flag set started without it. -/
theorem unchanged_of_grows {s t : State A B H} (g : Grows s t) (ht : t.changed = false) : s.changed = false := by
  cases e : s.changed
  · rfl
  · rw [g.changed e] at ht; exact absurd ht (by decide)

/-- If answering a call changes nothing, the answer is the one of `embed`. -/
theorem answer_unchanged (c : Config B H) (s : State A B H) (a : A) (h : H)
    (ht : (answer c s a h).2.changed = false) :
    (answer c s a h).2 = s ∧ (answer c s a h).1 = embed s.cache s.heap a h := by
  simp only [answer] at ht ⊢
  obtain ⟨e₁, b, hb⟩ := discover_unchanged _ a ht
  rw [e₁] at ht ⊢
  obtain ⟨e₂, hh⟩ := growHeap_unchanged c s h ht
  rw [e₂] at hb ⊢
  refine ⟨rfl, ?_⟩
  rw [embed_some hb hh, hb]
  rfl

/-- If running a program changes nothing, its result is the result of the program with recursive calls answered by
`embed`. -/
theorem runI_unchanged {R : Type} (c : Config B H) (P : Prog A B H R) (s : State A B H)
    (ht : (runI c P s).2.changed = false) :
    (runI c P s).2 = s ∧ (runI c P s).1 = P.run (embed s.cache s.heap) := by
  induction P generalizing s with
  | ret r => exact ⟨rfl, rfl⟩
  | call a h k ih =>
    simp only [runI, Prog.run] at ht ⊢
    have hans : (answer c s a h).2.changed = false := unchanged_of_grows (runI_grows c _ _) ht
    obtain ⟨e₁, e₂⟩ := answer_unchanged c s a h hans
    have := ih (answer c s a h).1 (answer c s a h).2 ht
    rw [e₂, e₁] at this ⊢
    exact this

/-- If the analysis of a call changes nothing, the analysis of the call in the global heap, with recursive calls
answered by `embed`, is below the cache entry and the global heap. -/
theorem analyze_unchanged (L : Language A B H) (c : Config B H) (s : State A B H) (a : A)
    (ht : (analyze L c s a).changed = false) :
    analyze L c s a = s ∧
      ∀ b, s.cache a = some b → L.interp.eval (embed s.cache s.heap) a s.heap ≤ (b, s.heap) := by
  simp only [analyze] at ht ⊢
  have hrun : (runI c (L.prog a s.heap) s).2.changed = false :=
    unchanged_of_grows (Grows.trans (growEntry_grows c _ a _) (growHeap_grows c _ _)) ht
  obtain ⟨e₁, e₂⟩ := runI_unchanged c (L.prog a s.heap) s hrun
  generalize hr : runI c (L.prog a s.heap) s = r at e₁ e₂ ht hrun ⊢
  subst e₁
  obtain ⟨f₁, f₂⟩ := growHeap_unchanged c _ _ ht
  rw [f₁] at ht ⊢
  obtain ⟨g₁, g₂⟩ := growEntry_unchanged c _ a _ ht hrun
  rw [g₁] at f₂ ⊢
  refine ⟨rfl, ?_⟩
  intro b hb
  have hres : L.interp.eval (embed r.2.cache r.2.heap) a r.2.heap = r.1 := by
    simp [Language.interp, e₂]
  rw [hres]
  rw [hb] at g₂
  exact ⟨g₂, f₂⟩

theorem foldl_unchanged (L : Language A B H) (c : Config B H) (l : List A) (s : State A B H)
    (ht : (l.foldl (analyze L c) s).changed = false) :
    l.foldl (analyze L c) s = s ∧
      ∀ a, a ∈ l → ∀ b, s.cache a = some b → L.interp.eval (embed s.cache s.heap) a s.heap ≤ (b, s.heap) := by
  induction l generalizing s with
  | nil => exact ⟨rfl, fun _ h => nomatch h⟩
  | cons a l ih =>
    simp only [List.foldl] at ht ⊢
    have ha : (analyze L c s a).changed = false := unchanged_of_grows (foldl_grows L c l _) ht
    obtain ⟨e₁, e₂⟩ := analyze_unchanged L c s a ha
    rw [e₁] at ht ⊢
    obtain ⟨f₁, f₂⟩ := ih s ht
    refine ⟨f₁, ?_⟩
    intro x hx
    cases hx with
    | head => exact e₂
    | tail _ hx => exact f₂ x hx

/-! ## Soundness of the algorithm -/

/-- The cache entries and the heap of a state persist in another state. -/
structure Covers (s t : State A B H) : Prop where
  cache : ∀ a b, s.cache a = some b → ∃ b', t.cache a = some b'
  heap : s.heap ≤ t.heap

theorem Covers.trans {s t u : State A B H} (h₁ : Covers s t) (h₂ : Covers t u) : Covers s u where
  cache a b h := match h₁.cache a b h with | ⟨b', h'⟩ => h₂.cache a b' h'
  heap := le_trans h₁.heap h₂.heap

theorem Grows.covers {s t : State A B H} (g : Grows s t) : Covers s t := ⟨g.cache, g.heap⟩

theorem covers_reset (s : State A B H) : Covers s { s with changed := false } :=
  ⟨fun _ b h => ⟨b, h⟩, le_refl _⟩

theorem covers_pass (L : Language A B H) (c : Config B H) (s : State A B H) : Covers s (pass L c s) :=
  Covers.trans (covers_reset s) (pass_grows L c s).covers

/-- The result of `solve` is a pass that changed nothing. -/
theorem solve_result (L : Language A B H) (c : Config B H) :
    ∀ (n : Nat) (s t : State A B H), solve L c n s = some t →
      ∃ s', t = pass L c s' ∧ t.changed = false ∧ (Inv s → Inv s') ∧ Covers s s'
  | 0, s, t, h => by simp [solve] at h
  | n + 1, s, t, h => by
    simp only [solve] at h
    by_cases hc : (pass L c s).changed
    · simp only [hc, if_true] at h
      obtain ⟨s', e, hch, hinv, cov⟩ := solve_result L c n (pass L c s) t h
      exact ⟨s', e, hch, fun hi => hinv (pass_inv L c s hi), Covers.trans (covers_pass L c s) cov⟩
    · simp only [hc] at h
      simp at h
      subst h
      exact ⟨s, rfl, by simpa using hc, id, ⟨fun _ b h => ⟨b, h⟩, le_refl _⟩⟩

/-- **Soundness of the algorithm.** If the algorithm returns a state, the cache and the global heap of the state
represent a post-fixpoint of the abstract interpreter, the initial call is cached, and the initial heap is below the
global heap. With Proposition 5.1 (`solve_sound_collecting`), the analysis result is sound. -/
theorem solve_sound (L : Language A B H) (c : Config B H) (n : Nat) (a₀ : A) (h₀ : H) (t : State A B H)
    (h : solve L c n (init a₀ h₀) = some t) :
    L.interp.eval (embed t.cache t.heap) ≤ embed t.cache t.heap ∧
      (∃ b, t.cache a₀ = some b) ∧ h₀ ≤ t.heap := by
  obtain ⟨s', e, hch, hinv, cov⟩ := solve_result L c n (init a₀ h₀) t h
  have hinit : Inv (init (A := A) (B := B) a₀ h₀) := by
    intro x b hb
    by_cases hx : x = a₀
    · subst hx; exact List.mem_cons_self
    · simp [init, update, hx] at hb
  have hinv' : Inv s' := hinv hinit
  -- the final pass changed nothing
  have hpass : (s'.calls.foldl (analyze L c) { s' with changed := false }).changed = false := by
    have : pass L c s' = s'.calls.foldl (analyze L c) { s' with changed := false } := rfl
    rw [← this, ← e]; exact hch
  obtain ⟨f₁, f₂⟩ := foldl_unchanged L c s'.calls { s' with changed := false } hpass
  have et : t = { s' with changed := false } := by rw [e]; exact f₁
  have cov' : Covers (init a₀ h₀) t := by rw [et]; exact Covers.trans cov (covers_reset s')
  refine ⟨?_, ?_, ?_⟩
  · apply embed_postfixpoint
    intro a b hb
    rw [et] at hb ⊢
    exact f₂ a (hinv' a b hb) b hb
  · exact cov'.cache a₀ ⊥ (update_eq (fun _ => none) a₀ ⊥)
  · exact cov'.heap

/-- With Proposition 5.1: the result of the algorithm is a sound over-approximation of the collecting semantics. -/
theorem solve_sound_collecting {D : Type} [CompleteLattice D] (eval : D → D) (L : Language A B H)
    (γ : Dom A B H → D) (hγ : Monotone γ)
    (hsound : ∀ (x : D) (xa : Dom A B H), x ≤ γ xa → eval x ≤ γ (L.interp.eval xa))
    (c : Config B H) (n : Nat) (a₀ : A) (h₀ : H) (t : State A B H)
    (h : solve L c n (init a₀ h₀) = some t) :
    lfp eval ≤ γ (embed t.cache t.heap) :=
  postfixpoint_sound eval L.interp.eval γ hγ hsound (solve_sound L c n a₀ h₀ t h).1

end MF
