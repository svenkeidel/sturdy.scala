# `AbstractInterpreterTest`: soundness of the abstract interpreter on small targets

Source: `AbstractInterpreterTest.scala` (classes `AbstractInterpreterRunner` and `AbstractInterpreterTest`). The
analysis is described in [`JAVA_ANALYSIS.md`](../../../../../../JAVA_ANALYSIS.md).

## What the suite tests

The targets are the public static methods without parameters and with a non-void result of
`src/test/java/sturdy/language/bytecode/programs/AnalysisTargets.java`. Each target exercises one feature of the
analysis: arithmetic, branches and switches on unknown values, loops, objects and arrays, virtual calls, exceptions,
static initializers, and so on.

For each target, the test runs the method on the concrete interpreter and analyzes it with the abstract interpreter
(`AbstractInterpreter.analyze`). It then checks soundness: the concrete result is described by the abstract result.
Every target is tested twice: with the global heap (the default; the analysis runs in rounds) and with the
flow-sensitive heap (tests named "... with a flow-sensitive heap").

Numbers are abstracted by the unit domains of their types (one abstract value per numeric type). Every number is
therefore described by the abstract number of its type, and the test checks that the abstract result is the unknown
value or an abstract number of the type of the concrete result. In particular, the analysis must not conclude that
the target always throws or never returns. Up to commit `050160b2` (2026-12-08), numbers were constants, and the test also
checked that the analysis computed the exact constant for a fixed set of targets.

## How to run

```
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.AbstractInterpreterTest"
STURDY_OPTS=4,5 sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.AbstractInterpreterTest"  # other switches
```

## Results

### 2026-12-01 13:00 UTC: first run (33 targets)

Commit `537b86d3` (the test was then called `ConstantAnalysisTest`). No switches. Numbers were constants (`Topped`),
and the heap was flow-sensitive.

* Sound on all 33 targets; exact on the 18 targets for which the exact constant was expected.

### 2026-12-01 13:36 UTC: effect state in exceptions (35 targets)

Commit `d49bba10`. No switches.

* Changes: jumps, returns and exceptions carry the effect state of the analysis (as in the WebAssembly interpreter),
  and switch instructions branch per case. Before this, for `int y = 0; if (x != 3) { y = 1; } return y;` with unknown
  `x`, the analysis reported `y == 1`. Two targets for switches on unknown values were added.
* Sound on all 35 targets; exact on the 18 expected ones.

### 2026-12-03 10:51 UTC: global heap and flow-sensitive heap

Commit `e124b2fe` ("Make the global monotone heap the default"). No switches.

* Changes: the global monotone heap became the default. The test now runs every target with both heaps.
* Sound with both heaps.

### 2026-12-04 08:52 UTC: default switches 1-5, 7

Commit `77e93459`. Switches: the new default 1-5, 7 (per-frame stability, cache across rounds, global class
initialization state, and the always-on join and hash changes 1-3).

* All tests of the six analysis suites passed (1,012 tests in total: this suite, `AbstractInterpreterProgramsTest`,
  `LibrarySummariesTest`, `ReflectionAnalysisTest`, `InstructionSoundnessTest` and `JDKModelsTest`).

### 2026-12-08 18:40 UTC: unit domains for numbers

Commit `050160b2`. Switches: default 4, 5, 7, 8, 11.

* Changes: numbers became unit domains of their types, so the precision checks of this suite were removed. Only
  soundness is checked since.

### 2026-12-09 07:54 UTC: after the fixes of array reads and abandoned frames

Commit `da24f068` (documented in `217f9e1b`). Switches: default 4, 5, 7, 8, 11.

* Changes: array loads read the top of the component type; restarted or abandoned fixpoint frames hand their cache
  dependencies to the frame below.
* All 1,115 tests of `JDKModelsTest`, this suite and `InstructionSoundnessTest` passed, as did the 371 tests of
  `sturdy-core`.
