# `ReflectionAnalysisTest`: the reflection models of the abstract interpreter

Source: `AbstractInterpreterTest.scala` (class `ReflectionAnalysisTest`). The reflection models are described in
[`LIBRARY_MODELS.md`](../../../../../../LIBRARY_MODELS.md#reflection).

## What the suite tests

The targets are the public static methods without parameters and with a non-void result of
`src/test/java/sturdy/language/bytecode/programs/ReflectionTargets.java`. They look up classes and members by name,
invoke methods and constructors reflectively, read and write fields, use `java.lang.reflect.Array`, and box and unbox
values.

For each target, the test compares the concrete interpreter with the abstract interpreter, as
[`AbstractInterpreterTest`](AbstractInterpreterTest.md) does: the abstract result must describe the concrete one.
Every target runs with the global heap and with the flow-sensitive heap. The `main` method of `ReflectionTargets`
runs all targets by reflection, so [`RealProgramsConcreteTest`](RealProgramsConcreteTest.md) also checks their
concrete results against the JVM. Targets whose name ends with `Precise` were expected to be exact while numbers were
constants; since commit `050160b2`, only soundness is checked.

## How to run

```
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.ReflectionAnalysisTest"
```

## Results

### 2026-12-02 18:27 UTC: first run (65 targets)

Commit `2608602e` ("Support reflection in the concrete interpreter and the constant analysis"; counts fixed in
`fb6e0872`). No switches; flow-sensitive heap; numbers were constants.

* Sound on all 65 targets, and exact on the 43 targets whose name ends with `Precise`.

### 2026-12-03 10:51 UTC: global heap and flow-sensitive heap

Commit `e124b2fe`. No switches.

* Changes: the global heap became the default; every target runs with both heaps.
* Sound with both heaps. Two targets were no longer exact with the global heap: `++count` on a new object reads the
  default value 0 before the write, but the global heap also contains the written value.

### 2026-12-04 08:52 UTC: default switches 1-5, 7

Commit `77e93459`. Switches: default 1-5, 7.

* All tests of the six analysis suites passed (1,012 tests; see
  [`AbstractInterpreterTest`](AbstractInterpreterTest.md)).

### 2026-12-08 00:34 UTC: arguments of the parameter type only

Commit `2d8a9468`. Switches: default 4, 5, 7, 8.

* Changes: `Method.invoke` and `Field.set` pass only the objects and arrays of the parameter type to the target. The
  target `invokeArgumentOfOtherType` was added. No results are documented for this run.

### 2026-12-08 18:40 UTC: unit domains for numbers

Commit `050160b2`. Switches: default 4, 5, 7, 8, 11.

* Changes: numbers became unit domains; the exactness checks of the `Precise` targets were removed.
