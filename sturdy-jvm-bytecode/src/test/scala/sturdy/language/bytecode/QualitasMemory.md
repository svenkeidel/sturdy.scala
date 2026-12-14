# Memory pressure of the abstract interpreter on the Qualitas corpus

Sources: the harness `QualitasCallGraphs.scala` (see [`QualitasCallGraphs.md`](QualitasCallGraphs.md)), the JFR tools
[`profiling/AllocReport.java`](../../../../../../profiling/AllocReport.java) and
[`profiling/Categories.java`](../../../../../../profiling/Categories.java). The analysis is described in
[`JAVA_ANALYSIS.md`](../../../../../../JAVA_ANALYSIS.md).

This document measures which data structures of the abstract interpreter (`AbstractInterpreter`, global heap, default
switches 4, 5, 6, 7, 8, 11, 13) allocate the most and cause the garbage collections on the Qualitas projects, and
proposes more suitable data structures. Three of the proposals were prototyped and measured.

## Summary

* **The pressure is the allocation rate, not the size of the live heap.** The analysis allocates 1.0 to 1.8 GB/s. The
  live heap after a full GC is 0.83 to 1.08 GB after 300 s, most of it OPAL's representation of the class files
  (`[B`, `Instruction[]`, `String`, `LocalVariable`, ...); the state that the analysis retains grows slowly (0.3 to
  0.8 MB/s). G1 needs a young collection every 0.6 to 1.4 s, with 2 to 7 % of the wall-clock time in pauses, and the
  allocation itself costs more: the javacc prototype below saves 26 s of 80 s, of which 3 s are GC pauses.
* **Each project is dominated by one data structure, and a different one per project** (68 to 76 % of all
  allocation):

  | Project | Allocated | Dominant cause |
  |---|---|---|
  | javacc-8.1.0 (completes, 78 s) | 138 GB | 68 %: `Set[AbstractObject]` unions in the join of references (`combineRef`) |
  | hsqldb-2.7.4 (300 s, timeout) | 532 GB | 76 %: the cross product of string patterns in the model of `String.equals` |
  | proguard-7.9.1 (300 s, timeout) | 302 GB | 75 %: the write log of `ReadTracker` (immutable `HashMap`), re-recorded on every replay |
  | commons-collections-4.6.0 (300 s, timeout) | 300 GB | 44 %: the computation joiners and effect-list states of every fork |

* Three small, result-preserving changes (E1 to E3 below) together reduce the allocation by 42 to 67 %. javacc
  completes in 54 s instead of 80 s with an identical call graph; in the same 300 s, hsqldb gets 3.4 times as far
  (16,814 instead of 4,906 edges).
* The causes behind them are structural: references hold **hundreds of interned string literals** in a CHAMP
  `HashSet` that is rebuilt by a **quadratic, right-recursive fold** over the targets of an operation. The proposals
  for the data structures are in the section *Proposals*.
* Proposals 1, 3 and 4 are implemented (section *Implemented*): javacc completes in 30 to 36 s instead of 80 s with an
  identical call graph and a quarter of the allocation, and in 300 s hsqldb finds 4 times and proguard 1.7 times as
  many edges as before.

## Implemented

| Change | Where |
|---|---|
| References store their objects and arrays as sparse bitsets of interned ids (`IdSet`: the indices of the non-zero 64-bit words and the words). Union, difference and inclusion work word by word and return an operand when the result equals it. One interner per analyzed project (`AbstractInterpreter.Interners`). `combineRef` only normalizes the arrays when a new array shares the site and type of another one. Arrays, collections and maps cache their hash codes. | `IdSet.scala`, `AbstractInterpreter.scala` |
| Booleans are unit values, so the models no longer compute boolean results: `String.equals`, `isEmpty`, `startsWith`, `endsWith`, `contains`, `equalsIgnoreCase`, `Object.equals`, `Enum.equals`, the boolean queries of `Class` and `MethodType`, and reference equality (`if_acmp*`) return the unit boolean and only decide their exceptions. | `AbstractJDKModels.scala`, `AbstractReflectionModel.scala`, `AbstractMethodHandleModel.scala`, `AbstractInterpreter.scala` |
| The write log of `ReadTracker` is a `SharedMap`; replayed writes are not recorded again; a reuse does not replay a log that ran in the current round or was replayed in it already (the global tables only grow within a round); `GlobalTable.set` keeps an entry that a write does not change. | `ReadTracker.scala`, `AbstractInterpreter.scala` |
| `handleException` groups the exception objects by their handler instead of joining one reference per object. | `AbstractInterpreter.scala` |

Results (same setup as below; javacc analysis time of four runs, which vary by about 15 %):

| Project | Before: time or edges in 300 s | Before: allocated | After: time or edges in 300 s | After: allocated | GC pauses before → after |
|---|---|---|---|---|---|
| javacc-8.1.0 | 80.4 s, 13,238 edges | 128 GB | 29.6 to 35.6 s, the identical call graph | 33 GB | 7.5 s → 2.8 s |
| hsqldb-2.7.4 | 4,906 edges | 547 GB | 19,664 edges | 326 GB | 8.8 s → 11.9 s |
| proguard-7.9.1 | 24,290 edges | 320 GB | 40,203 edges | 223 GB | 10.4 s → 10.7 s |

The causes of findings 1 to 3 are gone: the union of references, the string models and `ReadTracker` together
allocate below 5 % on each project (from 68 to 76 %). hsqldb and proguard now get far enough in 300 s to analyze more
code, so their totals are not comparable with the baseline per unit of work. The largest remaining cause is finding 4:
the computation joiners and effect-list states (35 to 38 % on hsqldb and proguard), followed by the joins of the maps
of pending exceptions (5 to 24 %; 24 % on javacc). Proposals 2 and 5 address them.

Choices that differ from the proposals:

* The sets are always bitsets, without a sorted-array representation for small sets, to keep the code simple. Sparse
  words keep a singleton with a large id small (one key and one word).
* String literals have no field of their own: with bitsets, large sets of literals are cheap to join.
* Since booleans are unit values, the string models do not decide anything instead of deciding with an early-exit
  iterator. Some precision is lost: `==` on literals and `String.equals` no longer prune branches, which the unit
  domain could not represent anyway. The models of methods that return an int (`length`, `indexOf`, ...) still
  compute their results with `decided`, which is the same unnecessary work for the unit domain of integers.

## Setup

Commit `b12626e`. 4 cores, 15 GB, OpenJDK 21.0.13 with G1, `-Xmx4g -Xss64m` (commons-collections `-Xmx11g`), JDKs of
the projects as `prepareQualitasJdks` installs them, `CG_TIMEOUT=300` (javacc: 600, completes). Each run records JFR
with `settings=profile` (allocation samples with stacks, GC events) and, for the first runs, a class histogram of the
live heap (`jcmd <pid> GC.class_histogram`, a full GC) every 60 s.

```bash
CG_TIMEOUT=300 java -Xmx4g -Xss64m \
  -XX:StartFlightRecording=settings=profile,filename=rec.jfr,dumponexit=true \
  -cp "$(cat cp.txt)" sturdy.language.bytecode.QualitasCallGraphs out hsqldb-2.7.4
java sturdy-jvm-bytecode/profiling/AllocReport.java rec.jfr 40      # by class, frame, (class, frame), GC summary
java sturdy-jvm-bytecode/profiling/Categories.java rec.jfr          # the categories below
java sturdy-jvm-bytecode/profiling/AllocReport.java rec.jfr 10 joinFoldIt 3   # who calls a frame
```

The allocation weights are JFR's estimates from the samples (`jdk.ObjectAllocationSample`, weight = bytes allocated
since the last sample of the thread). Stacks deeper than JFR's default of 64 frames are truncated; the recursion of
`joinFoldIt` exceeds it, so its callers were measured in an extra run with
`-XX:FlightRecorderOptions:stackdepth=2048`. To find the sizes of the sets, a copy of `AbstractInterpreter.scala` with
counters in `combineRef` was compiled separately and put in front of the class path (not committed).

## Allocation by category

The first non-library frame of each sample (the first frame outside of `java.*`, `jdk.*`, `sun.*` and `scala.*`)
decides its category (`Categories.java`):

| Category | javacc | hsqldb | proguard | commons-coll. |
|---|---|---|---|---|
| Reference join: union of the object sets (`combineRef`) | **68.0 %** | 4.6 % | 6.2 % | 3.0 % |
| Reference join: `normalizeArrays`, `mergeComputedStrings` | 4.4 % | 0.5 % | 1.5 % | 1.2 % |
| String model (`stringEquals`, `literal`, `stringPattern`) | 1.5 % | **76.3 %** | 0.1 % | 1.6 % |
| `ReadTracker` and replayed global tables | 3.9 % | 0.1 % | **75.4 %** | 0.7 % |
| Joins of pending exceptions (`JoinedExcept`, `JoinMap`) | 5.2 % | 1.8 % | 0.5 % | 3.2 % |
| Computation joiners and effect-list states | 6.9 % | 6.6 % | 5.3 % | **44.3 %** |
| Joins of locals and operand stacks | 1.1 % | 2.2 % | 0.7 % | 7.0 % |
| Store (`SharedMap`, `AStoreMonotone`, `PowersetAddr`) | 0.8 % | 0.9 % | 1.9 % | 1.9 % |
| Fixpoint stack (`StackedStates`, in-state widening) | 0.6 % | 0.4 % | 0.5 % | 4.8 % |
| OPAL (loading the class files) | 4.0 % | 1.4 % | 2.2 % | 4.2 % |
| other | 3.5 % | 5.1 % | 5.3 % | 27.6 % |
| **Total allocated** | 138 GB in 88 s | 532 GB in 300 s | 302 GB in 300 s | 300 GB in 300 s |
| GC pauses (count, sum) | 136, 4.3 s | 505, 11.5 s | 392, 10.1 s | 227, 6.6 s |
| Live heap after a full GC at 60 s → 300 s | 0.91 GB (60 s) | 0.75 → 0.94 GB | 0.89 → 1.08 GB | 0.75 → 0.83 GB |

The "other" of commons-collections is spread over many small sites of the models (`callBack`, `sources`, `viewKind`,
`initialLocals`, `invokeMethod`, ...), none above 1.3 %.

## Findings

### 1. References: large `Set[AbstractObject]`s joined by a quadratic fold (javacc: 68 %)

`AbstractReference(objects: Set[AbstractObject], arrays: Set[AbstractArray], ...)` holds the abstract objects as a
Scala `Set`, i.e., `Set1` to `Set4` and a CHAMP `HashSet` above four elements. In javacc, 67 % of all allocation is
the line `val objects = v1.objects ++ v2.objects` of `combineRef`: the node copies of the CHAMP set
(`BitmapIndexedSetNode.copyAndSetNode`, `copyAndInsertValue`, `mergeTwoKeyValPairs`, `HashSetBuilder`, the `Object[]`
and `int[]` of the nodes).

The counters in `combineRef` (javacc, one complete run) show why:

* 5.7 M joins of references, 70 % of which change the first reference. Their results are large: 685,000 joins yield
  references with 257 to 512 objects, 245,000 with 129 to 256.
* The typical join is **a small `v1` (often one object) with a large `v2`**. `Set1 ++ HashSet` has no structural
  fast path: it inserts every element of the large set into a new set, so each join copies the whole set.
* The joins come from `EffectStack.joinFoldIt` (67 % of all allocation), the fold of `joinAll`/`mapJoin` over the
  targets of an operation. It is right-recursive, `f(a1) ⊔ (f(a2) ⊔ (... ⊔ f(an)))`, so `v1` is always the one new
  result and `v2` the growing accumulator: **a fold over n targets copies O(n²) set elements**, and it also creates a
  computation joiner (snapshots of all effects) per target and recurses n frames deep.
* The largest caller (47 % of all allocation in the run with full stacks) is `AbstractArrayOps.withArrays`: a load
  from a reference to many arrays forks one alternative per array (and, since `inBounds` is never decided with the
  unit domain of numbers, one `ArrayIndexOutOfBoundsException` per array). Some references hold up to 4,096 arrays,
  and every changed join re-runs `normalizeArrays` (`groupBy` and a new `AbstractArray` for every array).
* **94 % of the elements of the large sets are interned string literals** (`Site.StringLiteral`, e.g. the token
  tables of the parser), each a `PlainObject` of its own; most of the rest are the per-class `Site.VMException`
  objects, which appear in every large set. The objects of a set are unique per allocation site (in 99.98 % of the
  joins), so the sets are large because of many sites, not because of duplicates.
* At 60 s, the live heap of javacc holds 2.98 M `AbstractArray`s but only 95,000 `AbstractReference`s: the
  normalized copies of arrays are not shared.

### 2. The model of `String.equals` (hsqldb: 76 %)

`AbstractJDKModels.stringEquals` builds the decisions of all pairs of the patterns of the receiver and the objects
of the argument as a `List[Option[Boolean]]`, and decides only at the end (`forall`, `distinct`). For references with
hundreds of literals, these are hundreds of thousands of `Option`s, `::` cells and `StringPattern.Exact`s per call.
`literal` (and `objectSite`) convert the address set of every object to a `List` (`o.oid.addrs.toSeq match case
Seq(...)`) just to test for a single address.

The result is decided as soon as one pair is undecided or two pairs differ, so almost all of this work is wasted. With
the unit domain of numbers it is wasted entirely: `bool(...)` returns `Value.Int32(topI32)` whatever the decision.

### 3. The write log of `ReadTracker` (proguard: 75 %)

With switches 5 and 7, `ReadTracker` records the writes of each computation to the global class-state tables in an
immutable `Map[Any, Any]` per collector, which `end` merges into the parent (`p.writes ++ c.writes`). Every reuse of a
cache entry merges its writes (`c.writes ++ r.writes`) **and then replays them**: `replay` → `GlobalTable.set` →
`readTracker.write`, which records every write a second time, one `updated` on the immutable map at a time. Since each
log contains the writes of the whole subtree, every cache hit replays (and re-records) all static-field and class-
initialization writes below it. All 193 GB of `ReadTracker.write` in proguard come from replays. The replay also
rebuilds the table maps for writes that do not change them (`DecidableSymbolTable.set`, `MaybeChanged.Unchanged`,
`JOptionC.Some`, `SharedMap.get`).

The logs are also kept: every cache entry holds the log of its subtree (`OutCacheEntry.reads`), as a separate
immutable map. In proguard, the live heap grows by 195 MB between 60 s and 300 s, mostly in the nodes of immutable
hash maps (`BitmapIndexedMapNode` 28 → 89 MB, `Object[]` 55 → 135 MB), which are likely these logs (the objects were
not traced to their owners).

### 4. Forking and joining computations (commons-collections: 44 %, elsewhere 5 to 7 %)

Every fork (`joinComputations`) allocates:

* an `EffectListJoiner`, which rebuilds its `Seq` of per-effect joiners with `flatMap` over `Option`s
  (`EffectListJoiner.<init>`, 10.6 % in commons-collections);
* a joiner for every effect, also for the stateless ones (the failure effect and the allocators get the default
  joiner of `Effect`, which snapshots and joins `Unit` states; 4.7 %);
* new `EffectListState`s for the in- and out-states (`Array.from` of a view, 6.5 %);
* in the joins: a new `MaybeChanged.Unchanged` per unchanged value (4.1 %), and new instances of the givens
  `CombineUnit` and `CombineEquiArraySeq`, which take type parameters and are therefore allocated on every summon
  (2.3 % and 0.9 %);
* the join of locals (`CombineEquiArraySeq`) zips two views and builds a new `ArraySeq` even when nothing changes
  (4.1 %).

### 5. Smaller items

* Pending exceptions are a `Map[ExceptionTarget, ExceptionState]` joined by `combineInto` (`JoinedExcept`, 5 % in
  javacc).
* `PowersetAddr` (a case class over a `Set`) recomputes its hash code with an iterator every time (0.6 % in javacc);
  `AbstractArray`, `AbstractCollection` and `AbstractMap` do not cache their hash codes (`PlainObject` and
  `AbstractReference` do).
* `ContextualInStateWidening` keeps an immutable `Map[(Dom, Ctx), ContextEntry]` in a `var` and rebuilds it with a new
  tuple on every push and pop (2.9 % in commons-collections).
* `Profiler.addData` (string concatenation and a new immutable map on every push and pop) is negligible
  (≤ 0.2 %).

## Prototypes

Three changes that do not change the results were compiled separately and put in front of the class path; they are
not committed. Each pair of runs (baseline and change) ran concurrently with 2 CPUs each
(`-XX:ActiveProcessorCount=2`), so their running times are comparable with each other only. For the projects that
time out, the number of edges after 300 s measures how far the analysis got.

**E1: union into the larger set** (`combineRef`):

```scala
val objects =
  if v2.objects.isEmpty || (v2.objects eq v1.objects) then v1.objects
  else if v1.objects.isEmpty then v2.objects
  else if v1.objects.size >= v2.objects.size then v1.objects ++ v2.objects
  else if v1.objects.subsetOf(v2.objects) then v2.objects
  else v2.objects ++ v1.objects
val arrays =
  if v2.arrays.isEmpty || v2.arrays.subsetOf(v1.arrays) then v1.arrays
  else if v1.arrays.isEmpty then v2.arrays
  else normalizeArrays(if v1.arrays.size >= v2.arrays.size then v1.arrays ++ v2.arrays else v2.arrays ++ v1.arrays)
```

**E2: `String.equals` decided with an early exit, and `literal` without `toSeq`** (same decision: `Some(b)` only if
every pair decides `b`):

```scala
var result: Option[Boolean] = null
var undecided = false
def add(d: Option[Boolean]): Unit =
  if d.isEmpty then undecided = true
  else if result == null then result = d
  else if result != d then undecided = true
// iterate o.objects and c with `while !undecided && it.hasNext`, calling add(...) as before
bool(if undecided || result == null then None else result)
```

**E3: replayed writes are not recorded again** (`ReadTracker.reuse` already merged them into the collector):

```scala
private var replaying = false
def write(key: Any, value: Any): Unit = if (!replaying) collectors match ...
// in reuse:
if replay != null && r.writes.nonEmpty then
  replaying = true
  try r.writes.foreach(replay(_, _)) finally replaying = false
```

| Run | Outcome | Analysis time | Allocated | GC pauses | Peak RSS | Edges |
|---|---|---|---|---|---|---|
| javacc, baseline | Completed (6) | 76.2 s | 118 GB | 110, 6.2 s | 2.79 GB | 13,238 |
| javacc, E1 | Completed (6) | **54.0 s** | **46 GB** | 66, 4.1 s | 2.39 GB | 13,238 (identical CSV) |
| javacc, baseline (second pair) | Completed (6) | 80.4 s | 128 GB | 122, 7.5 s | 2.99 GB | 13,238 |
| javacc, E1 + E2 + E3 | Completed (6) | **53.9 s** | **42 GB** | 63, 4.5 s | 2.55 GB | 13,238 (identical CSV) |
| hsqldb, baseline | Timeout (1) | 300 s | 547 GB | 505, 8.8 s | 2.35 GB | 4,906 |
| hsqldb, E2 | Timeout (1) | 300 s | 324 GB | 391, 13.1 s | 2.92 GB | **12,518** |
| hsqldb, E1 + E2 + E3 | Timeout (1) | 300 s | 293 GB | 328, 11.4 s | 2.60 GB | **16,814** |
| proguard, baseline | Timeout (1) | 300 s | 320 GB | 328, 10.4 s | 2.60 GB | 24,290 |
| proguard, E3 | Timeout (1) | 300 s | 207 GB | 203, 6.9 s | 2.58 GB | 26,505 |
| proguard, E1 + E2 + E3 | Timeout (1) | 300 s | 185 GB | 168, 5.9 s | 2.60 GB | 25,520 |

* E1 removes 98 % of the allocation of the union (73.7 GB → 1.3 GB in javacc); `normalizeArrays` (6.4 GB) is what
  remains of the join of references.
* E2 reduces the allocation of the string model of hsqldb from 416 GB to 57 GB although the analysis does 2.6 times
  as much work. After E2, the next hotspots of hsqldb are the `ReadTracker` (62 GB) and the reference join (45 GB),
  which E3 and E1 address.
* E3 reduces the allocation of the `ReadTracker` of proguard from 239 GB to 69 GB. The rest is the replay itself (the
  merges of `reuse`, `GlobalTable.set` and `DecidableSymbolTable.set` of unchanged entries; see proposal 4).
* After all three, the computation joiners (17 to 27 %) and the remaining string model of hsqldb (22 %) lead.
* The peak RSS hardly changes: with a lower allocation rate, G1 collects less often and lets the young generation grow
  instead.

## Proposals

Ordered by expected effect. Proposals 1 to 3 are the structural versions of E1 to E3.

### Proposal 1: interned objects and integer sets in references

Implemented as bitsets only (see *Implemented*).

Hash-cons abstract objects and arrays (an `Interner` like the one of `SharedMap`, which assigns each distinct
`AbstractObject`/`AbstractArray` a dense `Int` id at creation), and represent `objects` and `arrays` of
`AbstractReference` as immutable sets of ids:

* a sorted `Array[Int]` up to ~16 elements, and a bitmap above (`scala.collection.immutable.BitSet`, or
  RoaringBitmap for sparse ids);
* union is a merge or a word-wise OR, `subsetOf` is `(a & ~b) == 0` word by word, equality compares arrays, and the
  hash code is computed once;
* a union returns one of its operands when the other adds nothing (`a | b == a`), which keeps the identity of
  unchanged values that the fixpoint relies on.

This turns the joins of javacc from rebuilding CHAMP tries of 500 elements into ORs of 8 to 16 words, removes the
duplicate `AbstractArray`s (2.98 M live in javacc), and makes `normalizeArrays` unnecessary when arrays with the same
site, elements and type are interned to the same id (the known length then has to be joined into the interned array,
or kept in a small side map per reference).

Literals deserve a field of their own, since they dominate the large sets: `AbstractReference.literals` as a set of
interned literal ids. `stringPatterns`, `stringEquals` and the reflection models then work on the literals directly
instead of matching `PlainObject`s. If the precision of `==` on literals is not needed beyond some size, more than K
literals could also be joined into a `ComputedString` pattern, like `MaxComputedStrings` does for computed strings (a
precision trade-off that would need the soundness and precision suites).

### Proposal 2: fold the alternatives of an operation without forking per target, and from the left

* `EffectStack.joinFoldIt`: fold from the left with an accumulator (`acc = join(acc, f(a_i))`), which keeps the large
  value on the receiving side of the union (and avoids n recursive frames), or join pairwise in a balanced tree.
* Operations whose alternatives only compute a value (array loads in `withArrays`, `getField` on object sets) do not
  need a computation joiner per target: read the cells of all targets and join the values in one pass (the store
  already does this for a `PowersetAddr`), and fork only into the value and the exceptions. This is the "fast path
  that joins values without forking" of [`JAVA_ANALYSIS.md`](../../../../../../JAVA_ANALYSIS.md#known-performance-problems-and-possible-next-steps).
  For javacc, this is 47 % of all allocation.

### Proposal 3: no materialized cross products in the string models

Implemented differently: the boolean models no longer compute anything (see *Implemented*).

E2 for `stringEquals`, and the same for the other models that compare contents (`decided` builds `c.map(f)` and
`distinct`; `startsWith`/`endsWith` build the product of two contents first): decide with an iterator that stops at
the first undecided result. `literal` and `objectSite` should test `addrs.size == 1` and use `addrs.head` instead of
`toSeq match`. With proposal 1, the patterns of a reference could be cached in the reference.

### Proposal 4: a shared, mergeable write log in `ReadTracker`

Implemented, together with skipping the replays that cannot change the tables (see *Implemented*).

* Keep E3: replayed writes are already part of the collector.
* Store the writes as a `SharedMap` (interned keys, Patricia trie): `p.writes ++ c.writes` and the merges of `reuse`
  become `SharedMap.combine`, which skips the subtrees that both logs share (the logs of nested computations are
  mostly the same), and the logs that the cache entries keep share their common parts instead of being copies.
* Replay as one merge of the log into the table, skipping entries whose value the table already holds
  (`old eq joined`), and make `GlobalTable.set` return without updating the table when the joined entry is unchanged.

### Proposal 5: cheaper computation joiners

* Compute once, in `EffectList`, the array of effects that need a joiner; stateless effects (`Stateless`, the
  allocators and the failure effect) return `None` from `makeComputationJoiner`.
* One joiner object per fork that keeps the snapshots of all effects in an `Array[Any]`, instead of one object per
  effect plus the `Seq` of `EffectListJoiner`.
* Make the givens that take no values singletons: `CombineUnit` (one `object` cast to `Combine[Unit, W]`) and a cached
  `Unchanged(())`.
* `CombineEquiArraySeq`: a `while` loop that copies the array only at the first changed element, and returns the first
  sequence without allocation otherwise.

### Proposal 6: smaller items

* Cache the hash codes of `PowersetAddr`, `AbstractArray`, `AbstractCollection` and `AbstractMap` (like `PlainObject`),
  or specialize `PowersetAddr` for a single address, which is the common case.
* `ContextualInStateWidening`: a mutable `HashMap[Dom, ContextEntry]` (the analysis is not context-sensitive).
* Pending exceptions (`ExcV`): a `SharedMap` (or a small array map, since a method has few exception targets) so that
  the joins of the alternatives skip the shared parts.

## Note on the setup

`prepareQualitasJdks` failed here: GitHub answers the download of the source archive of `adjust_linenumber_to_pc`
(`/archive/<sha256>.zip`) with HTTP 403. The repository uses SHA-256 object names, and the download of archives seems
not to be offered for them. The JDKs were prepared with the same steps, with the tool cloned with `git` at the same
revision.
