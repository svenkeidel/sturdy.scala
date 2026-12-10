# `InstructionSoundnessTest`: property-based soundness tests per JVM instruction

Source: `InstructionSoundnessTest.scala` (object `InstructionSoundness`, class `InstructionSoundnessTest`). The
analysis is described in [`JAVA_ANALYSIS.md`](../../../../../../JAVA_ANALYSIS.md).

## What the suite tests

The suite checks, with ScalaCheck, that the abstract interpreter is sound with respect to the concrete interpreter
for each JVM instruction. The targets are the public static methods of

* `src/test/java/sturdy/language/bytecode/programs/InstructionTargets.java`, and
* `src/test/jasm/sturdy/language/bytecode/programs/StackInstructionTargets.jasm`, for instructions and forms that
  javac does not emit: `swap`, `nop`, `goto_w`, all forms of `dup_x2`, `dup2`, `dup2_x1`, `dup2_x2` and `pop2`, the
  raw results of `lcmp`/`fcmp<op>`/`dcmp<op>`, and stores of ints to `byte`/`boolean`/`char`/`short` arrays and fields
  without a narrowing conversion. The file is assembled with asmtools into the test class path when the tests are
  compiled (`Test / resourceGenerators` in `build.sbt`).

Each method exercises one instruction, or a small group that javac only emits together, on its parameters. Together
they cover all instructions except `jsr`/`ret` and `ldc` of method types and dynamic constants.

For each method `m`, the test generates concrete arguments `c` and abstract arguments `a` with `c ∈ γ(a)`. Since
numbers are abstracted by the unit domains of their types, every abstract argument is the unit value of its type
(until commit `050160b2`, it was either the constant `c` or ⊤). The generators of the concrete arguments prefer edge cases (0, ±1, `MIN_VALUE`,
`MAX_VALUE`, shift distances around 32 and 64, NaN, ±0.0, ±∞, values at the bounds of integer conversions) and small
ints, which select references and index arrays. The test then checks that the outcome of the concrete interpreter on
`c` is described by the outcome of the analysis on `a`:

* if the concrete interpreter returns `v`, the analysis may return normally with a result `r` such that `v ∈ γ(r)`;
* if the concrete interpreter throws an exception of class `C`, the analysis may throw an object of class `C` (or an
  unknown object). Exceptions that leave the method stay in the exception state of the analysis, also when the method
  may return normally.

References cannot be passed as arguments. Methods that test instructions on references therefore choose the
reference with an int parameter (`null`, an object allocated by the static initializer, or new objects of different
classes); when the analysis does not know the selector, it joins the references. Array lengths are taken modulo a
small number and loop bounds are masked, so that arbitrary arguments stay cheap for the concrete interpreter.

The tests use the flow-sensitive heap, since they inspect the state after a single instruction.

Since the concrete interpreter is the reference, a second test per method calls the method on the JVM by reflection
and checks that the concrete interpreter computes the same result or throws the same exception.

## How to run

```
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.InstructionSoundnessTest"
INSTRUCTION_TESTS_SAMPLES=1000 sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.InstructionSoundnessTest"
```

`INSTRUCTION_TESTS_SAMPLES` sets the number of samples per method (default 100).

## Results

### 2026-12-02 13:15 UTC: first run

Commit `4c061bbe` ("Add property-based soundness tests of the constant analysis for every JVM instruction"). No
switches; numbers were constants; flow-sensitive heap.

* 438 tests (two per method); all pass after the fixes below. With 100 samples per method, the suite took about 50 s;
  with 1000 samples, about 3 minutes.
* The tests found the following bugs, which the same commit fixes:

| Bug | Instructions | Effect |
|---|---|---|
| float to integer conversions used `Overflow.Fail` | `f2i`, `f2l`, `d2i`, `d2l` | the analysis failed (never returned) for NaN and values out of range, and reported a possible failure for ⊤; the JVM converts NaN to 0 and saturates at the bounds. The generic interpreter now uses `Overflow.JumpToBounds`; the concrete interpreter's overrides of the conversions were removed |
| IEEE 754 remainder | `frem`, `drem` | the analysis used sturdy-core's `Math.IEEEremainder`, whose result can differ from the JVM's `%` (e.g., in its sign); it now uses the JVM remainder like the concrete interpreter |
| no `ArrayStoreException` | `aastore` | the analysis never threw it; `AbstractArrayOps.set` now checks the classes of the stored objects against the component types of the arrays (unknown arrays and objects may always throw) |
| class initialization state not part of the analysis state | `getstatic`/`putstatic` | the static field table was part of the state of the fixpoint and of exceptions, but the table of initialized classes was not. When the fixpoint reset the state, a class could be marked as initialized while its static fields were missing, and the analysis crashed with `NoSuchElementException: key not found: ()` (also the cause of the crashes of the OpenJDK tests `TestPrivateLookup` and `WinCommand`). The table is now part of the state, with a proper join |
| no narrowing of `boolean` array elements | `bastore` | both interpreters truncated ints stored to `boolean` arrays to a byte; the JVM keeps the lowest bit |
| no narrowing of fields | `putfield`, `putstatic` | ints stored to `boolean`, `byte`, `char` and `short` fields were not narrowed (javac always emits the conversion, so only hand-written bytecode is affected) |

### 2026-12-04 08:52 UTC: default switches 1-5, 7

Commit `77e93459`. Switches: default 1-5, 7.

* All tests of the six analysis suites passed (1,012 tests; see
  [`AbstractInterpreterTest`](AbstractInterpreterTest.md)).

### 2026-12-08 18:40 UTC: unit domains for numbers

Commit `050160b2`. Switches: default 4, 5, 7, 8, 11.

* Changes: numbers became unit domains; every abstract argument is the unit value of its type. No results are
  documented for this commit alone.

### 2026-12-09 07:54 UTC: after the fixes of array reads and abandoned frames

Commit `da24f068` (documented in `217f9e1b`). Switches: default 4, 5, 7, 8, 11.

* All 1,115 tests of `JDKModelsTest`, `AbstractInterpreterTest` and this suite passed.
