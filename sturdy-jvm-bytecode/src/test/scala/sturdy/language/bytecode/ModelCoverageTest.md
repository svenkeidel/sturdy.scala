# `ModelCoverageTest`: every model and summary of a library method has a test

Source: `ModelCoverageTest.scala` (object `ModelCoverage`, class `ModelCoverageTest`). The models and summaries are
described in [`LIBRARY_MODELS.md`](../../../../../../LIBRARY_MODELS.md#models-of-jdk-methods).

## What the suite tests

The suite runs every target of the soundness suites of the library models (`JDKModelTargets`, `ModelTargets`,
`LibraryExceptionTargets`, `ReflectionTargets` and `AnalysisTargets` in `src/test/java/sturdy/language/bytecode/programs`)
with the concrete interpreter and with the analysis (global and flow-sensitive heap). It records which models and
summaries the runs apply:

* `MethodModels.listener` is notified with the key (`MethodModels.key`, e.g. `java/util/ArrayList.add(Ljava/lang/Object;)Z`)
  of every operation of a model interface (`JDKModels`, `ReflectionModels`, `UnsafeModels`, `VarHandleModels`,
  `FileSystemModels`, `MethodHandleModels`) when it is invoked, also if the operation then throws or declines
  (returns `None`). The operations of the families of `JDKModels` (ops looked up by name and descriptor for the library
  subtypes of an interface, e.g. `Map.Entry`) count under the key of the family's interface.
* Summaries are applied through the same dispatch (`SummaryModels`, a `MethodModels` built from the declarative
  descriptions of `LibrarySummaries`), so the listener is also notified with `summary <rule>` (`SummaryModels.key`) for
  every summary that the analysis applies. A rule is a `case` of `summaryFor`, `commonSummary` or
  `stringBuilderSummary`, named explicitly (`named("Math.primitive")`); a rule may summarize many methods (e.g., all
  methods of `Math` on primitive values). `summaryRule` finds the rule of each public or protected method of the
  public classes of `java.` and `javax.`.

The two tests:

1. **Every operation of the models of library methods is applied by a test.** The operations whose method does not
   exist in the JDK of the tests (methods of other JDK versions and of Guava) are left out. The operations that the
   tests cannot apply are listed in `untestedOps` with the reason (mostly natives that the concrete interpreter does
   not model, or that only run in other threads or on other platforms). The test also fails if a listed operation is
   applied or does not exist (a stale entry).
2. **Every rule of the library summaries is applied by a test.** The rules that the tests cannot apply are listed in
   `untestedSummaries` by an example method, with the reason, and the same check for stale entries applies.

A new model or summary therefore needs a target that applies it, in one of the target classes; the soundness of the
target is checked by [`JDKModelsTest`](JDKModelsTest.md) (or the suite of its class).

## How to run

```
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.ModelCoverageTest"
```

## Results

### 2026-12-14 11:58 UTC: first run

Switches: default 4, 5, 6, 7, 8, 11, 13. Both tests passed in 3 min 46 s.

* 1,068 operations of the model interfaces (and 33 of methods that the JDK 21 of the tests does not have); 52 are
  listed as untested.
* 141 rules of the summaries, summarizing 1,865 methods; 9 example methods of 5 rules are listed as untested
  (string builder constructors superseded by the builder model, `Timer`, `ClassLoader.resources`, `System.setOut`/
  `setErr`/`setIn`, `System.setSecurityManager`).
* The new targets found unsound models, which were fixed: `dropParameterTypes` of method types always threw (an
  eagerly evaluated exception), `Hashtable.contains`, `Object.toString` of views, `requireNonNull` with a supplier,
  the duplicates of immutable factories, `EnumSet` factories (`values()` of the enum), `DriverAction.deregister`, the
  exception classes of the summaries of `String` constructors, `String.format` and `Vector.copyInto`, the bridge
  `Enum.compareTo(Object)`, the `CharSequence` callbacks of string builders, `AtomicReference` (contents were lost),
  `AbstractMap.SimpleEntry` (contents were lost) and the overridden `removeEldestEntry` of a `LinkedHashMap` subclass.
