# `JDKModelsTest`: soundness of the models of JDK methods

Source: `JDKModelsTest.scala` (object `JDKModelTargets`, class `JDKModelsTest`), with the instrumented interpreters
`RecordingAnalysis.scala` and `CheckingInterpreter.scala`. The models are described in
[`LIBRARY_MODELS.md`](../../../../../../LIBRARY_MODELS.md#models-of-jdk-methods).

## What the suite tests

The targets are the public static methods of `src/test/java/sturdy/language/bytecode/programs/JDKModelTargets.java`
and `ModelTargets.java` (test names `ModelTargets.<target>`), one or more per model of a JDK method (or per exception
case of a model). `JDKModelTargets` also has targets for the summaries of frequently called JDK methods (exceptions,
`String.format`, boxes, `Math`, `Thread`, `Arrays`, `Objects`, executors, ...); `ModelTargets` applies the operations
that no other target applied, so that every model and summary has a test (checked by
[`ModelCoverageTest`](ModelCoverageTest.md)). A typical target stores objects of the
program in a library data structure, gets them back and calls a method of the program on them. Other targets
exercise the reflection API, method handles and lambdas, var handles, `Unsafe`, threads, the file system, child
processes, proxies, string builders, the XML parsers and `ServiceLoader`.

For each target there are two tests:

1. **Soundness of the analysis.** The analysis of the target (`RecordingAnalysis`) records, for every instruction of
   the program, the join of the abstract states in which it was evaluated. The concrete interpreter
   (`CheckingInterpreter`) then runs the target and checks, before every instruction it executes, that the analysis
   reached it in an abstract state that describes the concrete state (operand stack and locals; objects are
   identified by allocation site). This includes the methods of the program that the JDK calls (`hashCode`,
   `equals`, `compareTo`, `compare`, ...). Finally, the abstract result must describe the concrete result. Each target
   runs with the global heap and with the flow-sensitive heap.
2. **The concrete interpreter against the JVM.** The concrete interpreter, which is the reference of the first test,
   must return the same result as the JVM.

A target that calls a native or library method that the concrete interpreter cannot run (e.g., `System.setOut0`, pipes,
`FileChannel.map`) cannot be a target; its operation is listed as untested in `ModelCoverageTest`. The result of a
target must not depend on behavior that the concrete interpreter does not reproduce (e.g., `wait` outside of a
`synchronized` block, which the JVM rejects).

A further test checks that the interfaces of the models (`JDKModels`, `ReflectionModels`, `UnsafeModels`,
`VarHandleModels`) cover disjoint sets of JDK methods, and that every operation names a method of the JDK.

Most results of the analysis are ⊤, because heap updates are weak: fields of objects are joined with their default
value. The test checks that the analysis knows which objects of the program the library returns, not the values of
their fields. Some natives (the stack walker, `Thread.sleep`, reference natives) differ between JDK 21 and JDK 25;
their targets are version-specific.

## How to run

```
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.JDKModelsTest"
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.JDKModelsTest -- -z programLambdas"   # one target
```

## Results

### 2026-12-02 23:29 UTC: first run (88 targets)

Commit `67855439` ("Document the NJR-1 soundness tests and the models of library methods"; the test was then called
`LibraryModelsTest`). No switches; flow-sensitive heap.

* Changes: the models of library methods that return or change objects of the program (collections, maps, iterators,
  `Object.clone`, `ThreadLocal`, `Reference`, `System.arraycopy`, `Arrays.fill`) were added, prompted by the
  unsound NJR-1 benchmarks (see [`NjrSoundnessTest`](NjrSoundnessTest.md)).
* All 176 tests (88 targets × 2) passed.
* Without the new models and effects, 77 of the first 85 soundness tests failed. The others return results that do
  not depend on the objects (sizes, `null` checks, arrays of primitive values).

### 2026-12-03 10:51 UTC: global heap and flow-sensitive heap

Commit `e124b2fe`. No switches.

* Changes: the global heap became the default; every target runs with both heaps.
* Sound with both heaps.

### 2026-12-04 08:52 UTC: default switches 1-5, 7

Commit `77e93459`. Switches: default 1-5, 7.

* All tests of the six analysis suites passed (1,012 tests; see
  [`AbstractInterpreterTest`](AbstractInterpreterTest.md)).

### 2026-12-09 07:54 UTC: after the fixes of array reads and abandoned frames

Commit `da24f068` (documented in `217f9e1b`). Switches: default 4, 5, 7, 8, 11.

* Changes since the previous documented run: the model interfaces were shared between the two interpreters and made
  disjoint (`e3e55236`, `13c152d8`, with the disjointness test), and many targets were added with new models: JDK
  natives such as threads, `Runtime` and `Unsafe` (`bc990563`); the file system, stack walker, proxies and lookups
  (`885e4d68`); var handles created by the JDK (`28704128`); child processes (`393a7a5f`); method handles and lambda
  metafactories (`782e06d3`); collections and maps as abstract values (`6f2f63fb`); callbacks that may not happen
  (`1a8cd3bc`).
* All 1,115 tests of this suite, `AbstractInterpreterTest` and `InstructionSoundnessTest` passed.

### 2026-12-10 13:33 to 14:53 UTC: models for strings, enums, printing; JDK 25 natives

Commits `bb708ba9` (11 new targets for the models of strings, enums, identity, printing and class-loader natives),
`aa81a4c0` (JDK 25 natives in both interpreters) and `4784b593` (the JDK 25 stack walker, `sleep` and reference
natives are version-specific). Switches: default 4, 5, 6, 7, 8, 11, 13. No results are documented for these commits.

### 2026-12-14: models prompted by NJR-1; ModelCoverageTest

On branch `claude/relaxed-cerf-hbzyi7`. Switches: default 4, 5, 6, 7, 8, 11, 13.

* New models: `Arrays.copyOf`/`copyOfRange`, `Vector.copyInto`, `Properties`, `Class.getEnumConstants`, `EnumSet`
  of the JDK's classes, program subclasses of containers calling overridden methods, comparisons in both directions,
  `toString` of views, `AtomicReference`, `AbstractMap.SimpleEntry`, `requireNonNull` with a supplier,
  `DriverAction.deregister`; summaries of about 1,800 frequently called JDK methods (`commonSummary`).
* New targets: 27 in `JDKModelTargets` and 53 in `ModelTargets`.
* An earlier run of the six suites had 23 failing tests (6 unsound models or summaries, and 5 targets that the
  concrete interpreter cannot run). After the fixes, all 1,649 tests of `JDKModelsTest`, `LibrarySummariesTest`,
  `ModelCoverageTest`, `AbstractInterpreterTest`, `ReflectionAnalysisTest` and `InstructionSoundnessTest` passed
  (6 min 52 s, 2026-12-14 12:10 UTC).


### 2026-12-15: models prompted by the Qualitas corpus

On branch `claude/elegant-bardeen-zh21z2`. The project of the tests now also loads `java.desktop` and
`java.datatransfer` (AWT and Java 2D).

* New models: the private classes of the JDK's views (`ArrayList$Itr`, `HashMap$KeySet`, ...;
  `analyses.LibraryAllocations`), the inferred results of unmodeled JDK methods (`allocatedResults`),
  `RenderingHints(null)`, the resources of the program (`Class`/`ClassLoader.getResource(AsStream)`,
  `getSystemResource(AsStream)`, `URL.openStream`, `Class.getClassLoader`), `Properties.load`, `Properties(defaults)`,
  `propertyNames`, `stringPropertyNames`, `StringTokenizer`, `AccessController.doPrivileged` (all variants) and
  `ClassLoader.loadClass`. The concrete interpreter models `doPrivileged` and `loadClass` too (the JDK's
  implementations need natives).
* New targets: `renderingHintsNullMap`, `resourceProperties`, `resourceURLs`, `resourceDefaultsAndTokens`,
  `stringTokenizers`, `privilegedActions`, `loadClasses`, `allocatedResults`.
* The first runs found unsound inferred results: a `VarHandle` of the JDK's class taken for one of the model
  (`byteArrayViews`; the reflective and `java.lang.invoke` types are excluded), `Comparator.naturalOrder()` as a
  library comparator that does not call `compareTo` (`listsInPair`, `collectionConstructors`; library comparators
  now may call `compareTo`), and `nextToken(String)` changing the delimiters (`randomDateTokenizer`). After the
  fixes, all 1,278 tests of `JDKModelsTest`, `ModelCoverageTest`, `AbstractInterpreterTest`,
  `AbstractInterpreterProgramsTest`, `LibrarySummariesTest`, `ReflectionAnalysisTest` and `LibraryAllocationsTest`
  passed (5 min 41 s, 2026-12-15 11:10 UTC).

### 2026-12-15: listeners, fields of JDK objects, registries, static fields, keyed properties

* New models: listener callbacks at the registration (`add...Listener`, `set...Listener`, constructors with an
  `EventListener` parameter), the fields of JDK objects that setters and constructors store and getters return,
  `Thread.getContextClassLoader`, `ClassLoader.getSystemClassLoader`, factories of registries, the static final fields
  of JDK classes, and `Properties.getProperty` by key.
* New targets: `libraryFieldAccessors`, `listenerCallbacks` (both fail without the new models: the analysis does not
  reach the methods of the program that the concrete interpreter runs), `contextLoaderAndStaticFields`; the new
  `ModelPrecisionTest` checks the abstract results of `getProperty` by key and of the registry factories (which the
  concrete interpreter cannot run).
* All 1,300 tests of `JDKModelsTest`, `ModelCoverageTest`, `AbstractInterpreterTest`, `AbstractInterpreterProgramsTest`,
  `LibrarySummariesTest`, `ReflectionAnalysisTest`, `LibraryAllocationsTest` and `ModelPrecisionTest` passed (6 min
  18 s, 2026-12-15 12:27 UTC).
