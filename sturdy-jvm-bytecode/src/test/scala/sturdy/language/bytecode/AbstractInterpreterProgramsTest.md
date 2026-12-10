# `AbstractInterpreterProgramsTest`: the abstract interpreter on whole programs

Source: `AbstractInterpreterTest.scala` (class `AbstractInterpreterProgramsTest`). The analysis is described in
[`JAVA_ANALYSIS.md`](../../../../../../JAVA_ANALYSIS.md).

## What the suite tests

The test analyzes the `main` method of every program of [`RealProgramsConcreteTest`](RealProgramsConcreteTest.md)
with the abstract interpreter (global heap, in rounds). The argument array has an unknown length. The test checks
only robustness: the analysis must terminate without crashing. Exceptions and failures of the analyzed program are
results, not errors. Each analysis has a budget of 60 s; an analysis that exceeds it is reported as *canceled*, not
as failed.

## How to run

```
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.AbstractInterpreterProgramsTest"
```

## Results

### 2026-12-01 13:00 UTC: first run (18 programs)

Commit `537b86d3` (the test was then called `ConstantAnalysisProgramsTest`). No switches; flow-sensitive heap.

* The analysis completed on 17 of the 18 programs within 60 s. `ExpressionEvaluator`, a recursive-descent parser,
  exceeded the budget and was canceled.

### 2026-12-02 18:27 UTC: 20 programs

Commit `2608602e` (counts fixed in `fb6e0872`). No switches.

* Changes: the programs `Reflection` and `ReflectionTargets` were added, with the reflection models of the analysis.
* The analysis completed on 19 of the 20 programs; `ExpressionEvaluator` was canceled again.

### 2026-12-04 08:52 UTC: default switches 1-5, 7

Commit `77e93459`. Switches: default 1-5, 7.

* All tests of the six analysis suites passed (1,012 tests; see
  [`AbstractInterpreterTest`](AbstractInterpreterTest.md)). The documentation does not say whether
  `ExpressionEvaluator` was still canceled in this run.
