# `LibrarySummariesTest`: summaries of library methods

Source: `AbstractInterpreterTest.scala` (class `LibrarySummariesTest`). The summaries are described in
[`LIBRARY_MODELS.md`](../../../../../../LIBRARY_MODELS.md#summaries-of-library-methods).

## What the suite tests

The targets are the public static methods without parameters and with a non-void result of
`src/test/java/sturdy/language/bytecode/programs/LibraryExceptionTargets.java`. Each target calls a JDK method that
has a summary in `analyses/LibrarySummaries.scala` (`Integer.parseInt`, `StringBuilder.charAt`, `Runtime.exec`, ...),
usually in a way that makes it throw, and catches the exception.

The summaries of frequently called JDK methods (`commonSummary`) are tested by targets of
[`JDKModelsTest`](JDKModelsTest.md), and [`ModelCoverageTest`](ModelCoverageTest.md) checks that every rule of the
summaries is applied by a target of one of the suites.

For each target, the test compares the concrete interpreter with the abstract interpreter, as
[`AbstractInterpreterTest`](AbstractInterpreterTest.md) does: the abstract result must describe the concrete one.
Every target runs with the global heap and with the flow-sensitive heap. Targets whose name ends with `Precise` were
expected to be exact while numbers were constants; since numbers are unit domains (commit `050160b2`), only soundness
is checked.

## How to run

```
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.LibrarySummariesTest"
```

## Results

### 2026-12-02 08:17 UTC: first run (46 targets)

Commit `5cf28c92` ("summaries of the exceptions and side effects of library methods"). No switches; flow-sensitive
heap; numbers were constants.

* Changes: the summaries were added. Before them, the analysis assumed that library methods throw no exceptions,
  which made it unsound on 22 OpenJDK tests (see [`OpenJdkTests`](OpenJdkTests.md)).
* Sound on all 46 targets, and exact on the 33 targets whose preconditions the analysis can decide.

### 2026-12-03 10:51 UTC: global heap and flow-sensitive heap

Commit `e124b2fe`. No switches.

* Changes: the global heap became the default; every target runs with both heaps.
* Sound with both heaps.

### 2026-12-04 08:52 UTC: default switches 1-5, 7

Commit `77e93459`. Switches: default 1-5, 7.

* All tests of the six analysis suites passed (1,012 tests; see
  [`AbstractInterpreterTest`](AbstractInterpreterTest.md)).

### 2026-12-08 18:40 UTC: unit domains for numbers

Commit `050160b2`. Switches: default 4, 5, 7, 8, 11.

* Changes: numbers became unit domains; the exactness checks of the `Precise` targets were removed.
