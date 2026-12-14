# NJR-1 soundness tests

Sources: `NjrSoundnessTest.scala` (object `NjrTests`, class `NjrSoundnessTest`), the instrumented interpreters
`RecordingAnalysis.scala` and `CheckingInterpreter.scala`, the diagnostics `NjrProfiling.scala`
(`NjrProfilingTest`), `NjrRoundsProfiling.scala` (`NjrRoundsProfilingTest`) and `NjrReflection.scala`, and the
preparation in `project/NjrTests.scala`. The analysis is described in
[`JAVA_ANALYSIS.md`](../../../../../../JAVA_ANALYSIS.md).

## What the suite tests

NJR-1 ([Normalized Java Resource](https://zenodo.org/records/4632231)) is a corpus of 293 Java 8 programs from GitHub.
Each comes with a main class, its compiled classes and the compiled classes of its third-party libraries. The corpus
(2.6 GB) is not checked in; `njr-tests/` is ignored by git. `prepareNjrTests` extracts the classes of every benchmark
(not the sources) and writes `njr-tests/benchmarks.tsv`.

`NjrSoundnessTest` treats the classes of a benchmark as the application, and its libraries and the Java SE modules of
the JDK (`jmods/java.*.jmod`) as library code. For every benchmark it

1. runs the program on the JVM (without arguments or input; cached in `njr-tests/jvm/`),
2. analyzes `main` with the abstract interpreter and records, for every instruction of the application, the join of
   the abstract states (operand stack and locals) in which the analysis evaluated it (`RecordingAnalysis`),
3. runs `main` with the concrete interpreter (`CheckingInterpreter`) and checks before every instruction of the
   application that the analysis reached it and that the concrete state is described by the recorded abstract state:
   numbers by the abstract number of their type, `null` by a possibly-null reference, an object by an abstract object
   with the same allocation site and class, or by an object of the models that represents it (interned string
   literals, computed strings, class objects, reflective objects, boxes, views of collections, results of modeled
   library calls allocated at the call site), an array by an abstract array with the same allocation site, type and
   length, and everything by an unknown reference,
4. checks that the outcome of `main` (normal return, or the class of an uncaught exception) is described by the
   analysis, unless the concrete interpreter throws an exception that the JVM does not throw (the harness reads the
   JVM's uncaught exception from its stderr).

The check runs during the concrete execution, so runs that the concrete interpreter does not complete (unsupported
natives, timeouts) are checked up to that point. The analysis must complete, since the states of an incomplete
fixpoint iteration are no over-approximation. Violations in code that runs while a library method is on the concrete
call stack (callbacks of the library into the program that the analysis does not model) are reported separately and
do not fail a test. For the other violations, the harness reports the library calls that returned objects of the
program while the analysis only knew an unknown value, which points to missing models.

The concrete interpreter is the reference, so its output is compared with the JVM's (equal if both complete, a prefix
otherwise). The comparison is only reported.

Outcomes per benchmark: *sound*, *sound, violations only under callbacks*, *unsound*, *analysis timeout*, *analysis
error* (a crash of the analysis).

Output in `njr-tests/`: `report-soundness.md`, `violations.tsv` (every violation, with the instruction, the concrete
and the abstract value), `progress.tsv` (one line per benchmark, as soon as it is done), `reflection.tsv` (how far the
analysis resolves the reflective calls of the application, `NjrReflection`), and `progress-unmodeled.tsv` and
`unmodeled-jdk.tsv` (calls of library methods without a model or summary). The report also records a digest of all
recorded abstract states, which shows whether a change altered the precision.

Diagnostics of the running time:

* `NjrProfilingTest` analyzes the selected benchmarks for `NJR_TIMEOUT` seconds and writes
  `njr-tests/profile/<benchmark>.txt` (evaluated instructions, computations of fixpoint nodes and their distinct
  in-states, size of the states) and a Java Flight Recorder profile `njr-tests/profile/<benchmark>.jfr`.
* `NjrRoundsProfilingTest` runs only the analysis and records per round of the global heap the running time, the
  evaluated instructions, the computations of fixpoint nodes, their distinct and repeated in-states, and which
  components of the in-states vary (`njr-tests/timing/`).

## How to run

```
sbt "sturdy_jvm_bytecode/prepareNjrTests"                            # downloads njr-1_dataset.zip from Zenodo (checks its MD5)
sbt "sturdy_jvm_bytecode/prepareNjrTests /path/to/njr-1_dataset.zip"   # or a local copy
NJR_WORKERS=3 sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.NjrSoundnessTest"
NJR_TESTS=<file> sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.NjrProfilingTest"
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.NjrRoundsProfilingTest"
```

Environment variables:

* `NJR_TIMEOUT`: budget in seconds per run of each interpreter (default 60); `NJR_JVM_TIMEOUT`: budget of the JVM
  (default 30).
* `NJR_TESTS`: a file with the ids of the benchmarks to run, one per line (reports get the suffix `-selection`).
* `NJR_WORKERS`: benchmarks run in parallel (default 1).
* `NJR_GLOBAL_HEAP=false`: the flow-sensitive heap instead of the global heap.
* `NJR_DUMP_STATES`, `NJR_DUMP_OUTPUT`: directories for the recorded abstract states and for the outputs of the JVM
  and the concrete interpreter.
* `NJR_RESUME=true`: continue an interrupted run (the benchmarks already in the progress file are skipped).
* `STURDY_OPTS`: the switches of the analysis (see [`JAVA_ANALYSIS.md`](../../../../../../JAVA_ANALYSIS.md#switches)).

## Results

All runs use a budget of 60 s per run of each interpreter, unless stated otherwise.

### 2026-12-02 23:29 UTC: first run, without the models of library methods

Commit `67855439`. No switches; flow-sensitive heap; numbers were constants. Measured on 242 of the 293 benchmarks.

* The analysis completed on 98 benchmarks, 32 of which were unsound; 139 analyses timed out and 5 crashed.
* The concrete interpreter stopped early on many benchmarks (mostly unsupported natives of reflection,
  `java.lang.ref`, files and threads), so the number of checked instruction executions varied from a few to several
  hundred thousand per benchmark.
* Almost all violations were caused by library methods that return objects of the program (collections and their
  iterators, `Object.clone`) or that change objects of the program. For example, `PieceType.values()` returns
  `$VALUES.clone()` (a native), and the program calls `isPromotable()` on the elements; a parser stores its nodes in
  an `ArrayList` and calls `setValid` on the nodes it gets back from the iterator. The analysis did not analyze these
  calls on unknown objects. Further causes: the constructor of the library superclass `org.antlr.runtime.Parser`
  initializes the field `input` of the program's parser (the analysis assumed `null`), `String.getChars` writes into an
  array of the program (the analysis assumed `'\0'`), and library constructors initialize public fields of library
  objects that the program reads.
* Preliminary run with the new models (same commit) on the unsound benchmarks: Parse4SJM, DrunkardGame, Drunkard,
  design_pattern and Patterns are sound with a 300 s budget; `protobuf2` remains unsound (`Method.invoke` on `Method`
  objects that the reflection model does not know). More analyses exceed the budget, because the analysis now analyzes
  methods of the program that it skipped before (Chess, STTRJ, appliedxml, bytecast and blocks, also at 300 s).

### 2026-12-03 02:37 UTC: with the models of library methods

Commit `6fccc4a6`. No switches; flow-sensitive heap.

* Changes: models of library methods that return or change objects of the program (collections, maps, iterators,
  views, `clone`, `ThreadLocal`, `Reference`, `arraycopy`, effects of unmodeled methods on arguments); library
  methods without a model and methods called on unknown objects may throw the exceptions of their `throws` clause
  (`jbox2dtest` catches the `ClassNotFoundException` of `UIManager.setLookAndFeel`); `checkcast` narrows the abstract
  value to the objects and arrays that pass the check; the harness skips the outcome check when the concrete
  interpreter throws a different exception than the JVM.

| Outcome | Without the models (242) | With the models (293) |
|---|---|---|
| sound | 62 | 76 |
| sound, violations only under callbacks | 4 | 8 |
| unsound | 32 | 4 |
| analysis timeout | 139 | 205 |
| analysis error | 5 | 0 |

* On the 242 benchmarks of both runs: of the 32 unsound benchmarks, 9 are sound with the models, 3 remain unsound
  and 20 now exceed the budget. No sound benchmark became unsound; 9 sound ones now exceed the budget.
* Without `checkcast` narrowing, a field of type `Object` that held a `String` or an array reached `aaload` after
  `checkcast [L...;`, and the analysis crashed (`IllegalStateException: array operation on object`: 2 benchmarks
  without the models, 4 with them).
* In the 84 sound benchmarks, the concrete interpreter checked 23.9 million executions of 33,911 instructions of the
  application. It stops early on many benchmarks (mostly unsupported natives of `java.lang.ref`, files, threads and
  AWT).
* The 4 unsound benchmarks violate soundness assumptions of the analysis:
  * `nuigroup`: a static initializer of an AWT class fails on the JVM as well (`HeadlessException`); the analysis
    assumes that static initializers of library classes succeed.
  * `pegmachine`: the program's parser extends `java_cup.runtime.lr_parser` (a library), whose `parse` calls the
    program's actions, which set a static field; callbacks of unmodeled library methods are not analyzed.
  * `TrieProto`: the protobuf runtime (a library) creates the objects of the program.
  * `protobuf2`: `Method.invoke` on `Method` objects that the reflection model does not know.

### 2026-12-03 06:05 UTC: profile of the analysis timeouts

Commit `7f3029b2`. No switches; flow-sensitive heap. `NjrProfilingTest` on 7 benchmarks that time out (60 s each):

| Benchmark | Classes | Evaluated instructions | Distinct instructions | Node computations | Distinct in-states (nodes) | Average store size |
|---|---|---|---|---|---|---|
| pipeline_simulator | 5 | 49 066 | 2 285 | 8 153 | 3 895 (248) | 2 967 |
| nurikabe | 24 | 72 590 | 2 668 | 8 921 | 2 869 (238) | 1 526 |
| Delaunay | 33 | 77 989 | 2 590 | 9 173 | 4 207 (241) | 1 820 |
| blocks | 51 | 119 637 | 2 449 | 13 792 | 10 262 (161) | 1 314 |
| db_comparison | 65 | 48 442 | 3 422 | 5 460 | 4 859 (380) | 1 848 |
| scripty | 208 | 92 411 | 2 108 | 22 757 | 6 912 (197) | 1 577 |
| Chess | 77 | 96 054 | 1 798 | 13 314 | 6 337 (203) | 1 074 |

The analysis evaluated only 800 to 2,000 instructions per second, and every instruction 14 to 53 times. Two causes
multiply:

1. **Every instruction cost time proportional to the size of the heap.** 60 % to 85 % of the CPU time was in joins of
   stores (`JoinMap`), which iterated over all entries of the second store, hashed every key twice, joined every pair
   of values (also identical ones) and rebuilt the map even if nothing changed. The joins came from (a) the join of
   the effects of alternative computations (28 % to 50 %: a field access or call on a possibly-null reference, a call
   with several receiver classes, `mayThrow`, an undecided branch, the alternatives of the models), and (b) the states
   that exceptions, jumps and returns carry (20 % to 38 %). About a third of the samples were hashing: hash codes of
   addresses and abstract objects were recomputed deeply at every lookup, and in-states containing the whole store
   were hashed at every push (17 %).
2. **The same code was analyzed many times.** `StackedStates` caches the result of a fixpoint node per exact in-state,
   and the in-state contained the whole heap, so a method called in different heaps was analyzed again for each of
   them, although the analysis is context-insensitive (`notContextSensitive` does not change the cache key). For
   example, the 53 instructions of `AbstractDirectionalPiece.controls` in Chess were analyzed with 2,661 distinct
   in-states in 60 s. Inside loops, cached results of inner nodes were invalidated in every iteration of the
   enclosing loop (`IDEX.getWriteALUOp` in pipeline_simulator: 541 computations with 21 distinct in-states).

### 2026-12-03 10:19 UTC: global monotone heap against the flow-sensitive heap

Commit `b9f19aea` (made the default in `e124b2fe`). No switches.

* Changes: the analysis keeps the heap as one global state that only grows, and runs in rounds until a round does not
  grow it.
* On the 7 benchmarks of the profile, 6 analyses complete in 3 to 18 s with 2 to 4 rounds (all 7 exceeded 60 s
  before), at 17,000 to 30,000 instructions per second instead of 800 to 2,000.

| Outcome | Flow-sensitive heap | Global heap |
|---|---|---|
| sound | 76 | 167 |
| sound, violations only under callbacks | 8 | 23 |
| unsound | 4 | 15 |
| analysis timeout | 205 | 86 |
| analysis error | 0 | 2 |

* Every benchmark that is sound with the flow-sensitive heap is sound with the global heap, and the 4 unsound ones are
  the same. The 11 additional unsound benchmarks are all benchmarks whose analysis did not complete with the
  flow-sensitive heap. Their violations come from soundness assumptions of the library models: subclasses of
  collections in the program (`SampleSet extends ArrayList`), collections of third-party libraries (GNU Trove,
  Guava), unmodeled library methods (`Objects.requireNonNull`, `Optional.get`, `Class.getEnumConstants`) and callbacks
  of library methods (`Observer.update` called by `Observable.notifyObservers`).
* The 2 analysis errors are in benchmarks whose analysis did not complete before: a `TopValue` on the operand stack of
  `pop2`/`dup2` (InterviewTraining) and an array operation on a value that also contains objects (jcores). Verified
  bytecode cannot have these values; the cause was not found.
* The first run with the global heap found two bugs that leaked operand stacks of callees into their callers (stack
  height violations in 3 benchmarks), fixed in the same commit: `StackedStates` joined the output state of a recurrent
  result (bottom) with the outputs of other iterations, and the operand frame at a jump, return or exception was
  joined with frames of other heights (it is now cleared after the state is captured, `leaveThrownState`).

### 2026-12-03 13:12 UTC: joins proportional to the difference of the maps

Commit `e48b25bd`. No switches.

* Changes: (a) `JoinMap`, `WidenFiniteKeyMap` and `CombineFiniteKeyMap` skip identical values and return an unchanged
  map as it is; (b) the store and the class initialization tables are `SharedMap`s (Patricia tries over interned keys,
  whose joins skip shared subtrees).
* Running times on the 7 benchmarks of the profile (`NjrProfilingTest`, 60 s; the global heap needs 2 to 4 rounds):

| Benchmark | Global heap: baseline | (a) | (b) | Flow-sensitive heap: baseline | (a) | (b) |
|---|---|---|---|---|---|---|
| pipeline_simulator | 3.1 s | 3.1 s | 2.2 s | timeout (36 k instr.) | timeout (86 k) | 18.5 s |
| nurikabe | 6.4 s | 5.7 s | 4.3 s | timeout (68 k) | timeout (178 k) | 28.0 s |
| Delaunay | 9.5 s | 8.0 s | 6.9 s | timeout (62 k) | timeout (139 k) | timeout (487 k) |
| blocks | 16.3 s | 14.8 s | 14.6 s | timeout (104 k) | timeout (204 k) | 39.3 s |
| db_comparison | 3.4 s | 3.5 s | 3.3 s | timeout (43 k) | timeout (109 k) | timeout (566 k) |
| scripty | timeout (1.06 M instr.) | timeout (1.35 M) | timeout (1.77 M) | timeout (85 k) | timeout (197 k) | timeout (1.42 M) |
| Chess | 10.6 s | 10.6 s | 8.1 s | timeout (87 k) | timeout (251 k) | 49.7 s |

* With the flow-sensitive heap, (a) evaluates 2 to 3 times and (b) 8 to 26 times as many instructions per second as
  the baseline, and 4 of the 7 analyses complete. With the global heap, (b) is 1.0 to 1.4 times faster; the remaining
  join time is in joins of abstract references (`combineRef`, which rehashes abstract objects deeply) and of the
  states of pending exceptions.
* All 293 benchmarks (global heap, 3 workers):

| Outcome | Baseline | (a)+(b) |
|---|---|---|
| sound | 169 | 173 |
| sound, violations only under callbacks | 22 | 22 |
| unsound | 15 | 17 |
| analysis timeout | 85 | 79 |
| analysis error | 2 | 2 |

* 6 benchmarks complete that timed out before. Two of them are unsound (JaC64, thnaeff_Util); the baseline with
  400 s reports the same violations, so the change did not cause them. The 206 benchmarks that complete in both runs
  are analyzed 1.23 times faster (geometric mean; total 1,389 s against 1,117 s).
* The recorded states of 201 of the 206 benchmarks are identical. Of the other 5, the baseline itself is not
  deterministic on one, and the other 4 are identical when run on their own: the trie iterates in the order of the
  interned integers, which depends on the other benchmarks of a parallel run, and widening depends on the order of
  joins.

### 2026-12-03 17:43 UTC: running time with the global heap

Commit `295f541f`. No switches; global heap with the joins of the previous run.

* 77 of the 293 analyses exceed 60 s (214 complete in 1,392 s in total, 2 crash); 62 of the 77 timeouts do not
  complete the first round. `NjrRoundsProfilingTest` on all timeouts, and CPU profiles (`NjrProfilingTest`) of 6 of
  them (rbn, `org.json.Test` of BaiduPicDown, KonohaScript, java_scheme, Sundial, hive_parse), showed four causes:
  1. **Joins of the states of pending jumps, returns and exceptions**: 50 % to 92 % of the samples in
     `ExceptJoiner.retainBoth`, mostly in joins of references and in hashing abstract objects. 75 % to 86 % of the
     joins of references do not change the first value, but `MaybeChanged` returns a new, equal value, so the
     identity shortcuts of the previous run never apply.
  2. **Recomputation of the same in-state**: 51 % to 92 % of the computations of fixpoint nodes repeat an in-state
     already computed in the round (9.8 million computations of 1.6 million distinct node and in-state pairs). A result
     is only stable if no recursion is active anywhere on the stack, so programs that are analyzed inside a recursion
     (parsers and interpreters such as java_scheme, KonohaScript, hive_parse) recompute almost everything.
  3. **Distinct in-states**: the locals account for 700,000 of the 1.6 million distinct in-states, the class
     initialization state for 165,000, the static fields for 45,000 and the operand stack for 12,000.
  4. **Rounds**: every completed analysis needs 2 to 5 rounds, each with empty caches; the last round, which only
     confirms that the heap is stable, takes 38 % of the total time.
* These led to seven suggested changes, measured in the next run: keep the identity of unchanged values in joins (1),
  cache the hash codes of abstract objects (2), skip the join of unchanged pending exceptions (3), per-frame stability
  (4), the cache across rounds (5), one growing in-state per node (6), and a global class initialization state and
  static field table (7).

### 2026-12-04 03:05 UTC: the switches 1-7

Commit `ba7172e1`. Switches: baseline (none) and the combinations 1-3, 1-5, 1-6, 1-5,7 and 1-7 (`STURDY_OPTS`;
at the time, none was enabled by default). 3 workers on 4 cores, one configuration after the other.

| Outcome | Baseline | 1-3 | 1-5 | 1-6 | 1-5,7 | 1-7 |
|---|---|---|---|---|---|---|
| sound | 173 | 177 | 180 | 166 | 192 | 229 |
| sound (violations under callbacks) | 23 | 23 | 23 | 15 | 25 | 28 |
| unsound | 17 | 20 | 19 | 95 | 19 | 22 |
| analysis timeout | 78 | 71 | 69 | 12 | 55 | 9 |
| analysis error | 2 | 2 | 2 | 5 | 2 | 5 |
| previously sound benchmarks that become unsound | | 0 | 0 | 43 | 0 | 3 |

Running time and precision on the 212 benchmarks whose analysis completes in all six runs:

| | Baseline | 1-3 | 1-5 | 1-6 | 1-5,7 | 1-7 |
|---|---|---|---|---|---|---|
| total analysis time (s) | 1285 | 1025 | 635 | 200 | 369 | 176 |
| speedup, geometric mean | 1.00 | 1.18 | 1.85 | 3.68 | 2.84 | 4.07 |
| speedup, geometric mean of the 128 analyses ≥ 1 s | 1.00 | 1.25 | 2.11 | 6.08 | 3.81 | 6.85 |
| mean number of rounds | 2.52 | 2.52 | 2.65 | 2.71 | 3.13 | 3.17 |
| recorded states identical to the baseline | 212 | 211 | 197 | 30 | 186 | 45 |
| share of ⊤ in the recorded values | 23.7 % | 23.7 % | 23.7 % | 24.7 % | 23.8 % | 24.1 % |

Sum of the analysis times of all 293 benchmarks (a timeout counted as 60 s): baseline 6108 s, 1-3 5743 s, 1-5
5207 s, 1-6 2233 s, 1-5,7 4513 s, 1-7 1931 s. Examples (ms, `-` = timeout):

| Benchmark | Baseline | 1-3 | 1-5 | 1-6 | 1-5,7 | 1-7 |
|---|---|---|---|---|---|---|
| pipeline_simulator | 2145 | 1053 | 497 | 550 | 459 | 472 |
| Chess | 4968 | 4026 | 3204 | 886 | 1327 | 560 |
| BaiduPicDown (org.json) | - | - | - | 19757 | - | 15113 |
| java_scheme | - | 47265 | - | 6309 | 17174 | 4398 |
| KonohaScript | - | - | 40311 | 6418 | 51783 | 7339 |
| hive_parse | - | - | - | - | - | - |

* The baseline was run twice; the first run shared the CPU with other work and was 1.36 times slower, so the tables
  use the second. The two baseline runs differ in the recorded states of mumps2java, whose analysis is not
  deterministic; 1-3 differs from the baseline only there.
* **1-3** do not change the results. The benchmarks that become unsound with 1-3, 1-5 and 1-5,7 all timed out in the
  baseline.
* **1-5** changes the recorded states of 15 benchmarks slightly: a result can be reused that was computed with an
  earlier, smaller heap of the same round. None is unsound, but the analysis needs more rounds, and some analyses get
  slower (java_scheme completes with 1-3 and times out with 1-5).
* **1-6 is unsound** on 43 benchmarks that are sound in the baseline, all at instructions of static initializers that
  the analysis does not reach. The join of the class initialization state took a key missing on one side from the
  other side, so a class initialized on one side only counted as initialized, and `ensureInitialization` skipped the
  static initializer. With 6 and 5, the in-state of a method contains, from the second round on, the classes that
  the first call initialized (traced on Chess: `chess.PieceType.<clinit>` runs only in round 1).
* **1-7** avoids most of this, since with 7 the class initialization state is global. 3 sound benchmarks become
  unsound (AlgorithmTraining, PermCode, myastro): a reused result is not invalidated when the class initialization
  state that it read changes later in the same round.
* 6 adds 3 analysis errors (`NotImplementedError` in code that the baseline does not reach in 60 s, and an array
  operation on a non-array in lib_scripty) and loses precision (more ⊤, fewer recorded states).
* Conclusion: 1-5,7 is the fastest combination without new unsoundness (2.8 times faster on the benchmarks that
  complete everywhere, 23 fewer timeouts). It became the default in `e26f8fd3` (2026-12-04 06:26). 6 is the largest
  single gain but needs a sound join of the class initialization state first.

### 2026-12-10 10:20 UTC: switch 6 after the fix of the class initialization join

Commit `cc5088f0` (fix in `bcc5e8e6`). Switches: 4,5 and 4,5,6, each before and after the fix. 2 workers.

* Changes since the previous run (besides the fix): restart frames (8, 11), the end without a confirming round (13),
  the threaded global heap (`GlobalMonotone`), the prefix/suffix string domain, unit domains for numbers, collections
  and maps as abstract values, and many new models (see [`JDKModelsTest`](JDKModelsTest.md)).
* The fix: a class that is initialized on one side of a join only is joined to
  `AbstractInitState.MaybeUninitialized`, and `ensureInitialization` evaluates the static initializer as one
  alternative and continues with the class initialized as the other.

| Outcome | 4,5 before | 4,5,6 before | 4,5,6 after |
|---|---|---|---|
| sound | 188 | 137 | 194 |
| sound (violations under callbacks) | 37 | 21 | 39 |
| unsound | 22 | 112 | 21 |
| analysis timeout | 46 | 23 | 39 |

* All 91 benchmarks that were unsound with 4,5,6 but not with 4,5 (first violation at an instruction of a static
  initializer that the analysis did not reach) are no longer unsound: 84 are sound and 7 exceed the budget.
* HPPPlus is unsound in the run after the fix with a violation of the operand stack height, but sound when analyzed
  alone with 4,5,6, with 4,5 and with the default; the violation depends on the analysis that runs in parallel. Tp2's
  stack height violation is unrelated to 6 (it is unsound alone with 4,5 as well).
* 6 is therefore no longer known to be unsound, and it became a default switch in `02aef3e6` (2026-12-10 10:27).

### 2026-12-10 12:12 to 16:43 UTC: reports of unmodeled library calls; collection models

Commits `13161e91`, `7185039f`, `5c2c8c96`, `be2ca63f` (harness and report), and `073dfac0`, `7d4cb1a3`,
`d81a4221`, `02cc6457` (models). Switches: default 4, 5, 6, 7, 8, 11, 13.

* The harness records the calls of library methods without a model or summary (`progress-unmodeled.tsv`,
  `unmodeled-jdk.tsv`), the causes that make the contents of collections unknown, and where unknown receivers of
  library calls come from; `NJR_DUMP_OUTPUT` writes the outputs of the JVM and the concrete interpreter.
* New models: `toString`, `equals` and `hashCode` of collections call the methods of the program on their contents;
  `EnumMap`, `EnumSet` and Guava factories; program subclasses of JDK collections that do not override their methods
  are modeled as collections.
* No outcome table is documented for these commits.

### 2026-12-14 12:10 to 13:17 UTC: summaries of frequent JDK methods and new collection models

Branch `claude/relaxed-cerf-hbzyi7` (commits after `b12626e`). Switches: default 4, 5, 6, 7, 8, 11, 13. 3 workers.
The full run took 41 min; the 20 unsound and timed-out benchmarks were then run again after the fix of the declared
exceptions of the summaries (a declared `IOException` may be a `FileNotFoundException`).

* Changes: summaries of about 1,800 frequently called JDK methods (prompted by `unmodeled-jdk.tsv`), the models of
  [`ModelCoverageTest`](ModelCoverageTest.md)'s first run (`Arrays.copyOf`, `Vector.copyInto`, `Properties`,
  `EnumSet`, `AtomicReference`, `SimpleEntry`, comparisons in both directions, `toString` of views, overridden methods
  of program subclasses of containers, ...).

| Outcome | baseline (2026-12-10) | full run | after the fix |
|---|---|---|---|
| sound | 233 | 249 | 251 |
| sound (violations under callbacks) | 34 | 24 | 24 |
| unsound | 20 | 13 | 11 |
| analysis timeout | 6 | 7 | 7 |

* 8 of the 20 unsound benchmarks became sound (CognativeModel, hipotetizador, JANNLab, Live_Algorithm, 557_HW3,
  signatures, Dungeonator, racko), and 9 of the 34 with violations under callbacks. hobo became unsound in the full
  run (the exact class of a declared exception) and is sound after the fix; jflam is sound after the fix too (its
  `UnsatisfiedLinkError` of AWT is now described by the unknown exceptions of the summaries).
* The remaining 11 unsound benchmarks: values lost through streams and other unmodeled library code (Othello,
  nurikabe, pegmachine, craps_simulator, Sequence_Memoizer, CorrectiveEvolution, hive_parse, TrieProto, scripty), the
  `UnsatisfiedLinkError` of AWT natives that the concrete interpreter raises (tetris3d), and Tp2's known stack height
  violation.
* Running time: on the 286 benchmarks that completed in both runs, the analysis took 969 s instead of 786 s (+23%),
  since it analyzes more callbacks of the program. 5 benchmarks are more than twice as slow (CognativeModel 1.9 s to
  13.9 s, scripty 2.7 s to 10.0 s, AGP, socket_io, Mi). BACnet4J (19 s, violations under callbacks) exceeds the budget
  of 60 s: alone with a budget of 400 s it takes 337 s and is sound.
