# OpenJDK regression tests

Sources: `OpenJdkTests.scala` (test sets `OpenJdkTests` and `OpenJdk25Tests`; suites `OpenJdkConcreteTest`,
`OpenJdkAbstractTest`, `OpenJdk25ConcreteTest`, `OpenJdk25AbstractTest`), `OpenJdkSoundnessCheck.scala`, and the
preparation in `project/OpenJdkTests.scala`. The interpreters are described in
[`JAVA_ANALYSIS.md`](../../../../../../JAVA_ANALYSIS.md).

## What the suite tests

The JCK cannot be used: its license forbids copying and running it outside of a licensed setting. The interpreters
are therefore evaluated on OpenJDK's own regression tests (GPLv2). The tests are not checked in; the directories
`openjdk-tests/` and `openjdk25-tests/` are ignored by git.

There are two test sets:

| Set | Sources | JDK of the class library and of the reference JVM | Directory |
|---|---|---|---|
| `OpenJdkTests` | OpenJDK 21 (`21.0.13.1+2`, Ubuntu archive) | the JDK that runs the tests (JDK 21) | `openjdk-tests/` |
| `OpenJdk25Tests` | `jdk25u`, tag `jdk-25.0.3+9` | Temurin 25.0.3+9 of the Qualitas projects (`java.base` read from `lib/modules`) | `openjdk25-tests/` |

The preparation (`project/OpenJdkTests.scala`) extracts `test/hotspot/jtreg/runtime`, `test/jdk/java/lang` and
`test/lib`, parses the jtreg tags, and compiles the `@run main` tests with `javac` (and `.jasm`/`.jcod` files with
asmtools). It writes `tests.tsv` (one line per run of a test) and `skipped.tsv` (tests with `@requires`, shell and
driver tests, native libraries, negative compilation tests, preview features). For the JDK 25 set, `javac` runs in a
separate JVM of JDK 25.

Every run is first executed on the reference JVM; its result is cached in `jvm-results.tsv`. Runs that do not pass
there (missing jtreg options, child JVMs, ...) are reported as *jvm-fail* and canceled. Each run of an interpreter
has a budget of 30 s (`OPENJDK_TIMEOUT`).

* **Concrete interpreter** (`OpenJdkConcreteTest`): *pass* means that `main` terminates normally, or throws for a test
  marked `@run main/fail` (jtreg semantics).
* **Abstract interpreter** (`OpenJdkAbstractTest`, which also runs the concrete interpreter): *pass* means that the
  analysis of `main` terminates without crashing. *fail* means that it is unsound: the concrete interpreter completes
  `main` normally, but the analysis concludes that `main` always throws. Since commit `d81a4221` (2026-12-10), the
  analysis gets the arguments of the run (an array of their length with the joined strings as elements).
* Other outcomes: *unsupported* (an unsupported feature, mostly unmodeled natives, or class files that OPAL rejects),
  *error* (a crash of the interpreter), *timeout*.

The reports are written to `report-concrete.md` and `report-constant-analysis.md`, and the running times of the
analysis to `timings-constant-analysis.tsv`, in the directory of the set.

`OpenJdkSoundnessCheck` (`OpenJdk21SoundnessCheck`, `OpenJdk25SoundnessCheck`) locates the cause of an unsound run.
For each selected run, the analysis records the abstract states of the test's instructions, and the concrete
interpreter checks every instruction it executes against them. The first violations show where the analysis lost
the concrete execution, typically after a library call that the analysis considers to always throw.

## How to run

```
sbt "sturdy_jvm_bytecode/prepareOpenJdkTests"                    # downloads the OpenJDK 21 sources (Ubuntu archive)
sbt "sturdy_jvm_bytecode/prepareOpenJdkTests /path/to/openjdk-21_21.0.13.1+2.orig.tar.xz"   # or a local archive
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.OpenJdkConcreteTest"
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.OpenJdkAbstractTest"   # runs both interpreters

sbt "sturdy_jvm_bytecode/prepareOpenJdk25Tests"                  # also runs prepareQualitasJdks
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.OpenJdk25AbstractTest"

OPENJDK_TESTS=<file> sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.OpenJdk25SoundnessCheck"
```

Environment variables:

* `OPENJDK_TIMEOUT`: the budget per run in seconds (default 30).
* `OPENJDK_TESTS`: a file with the ids of the tests to run, one per line; the reports of a selection get the suffix
  `-selection`.
* `OPENJDK_STATES`: with `OpenJdkSoundnessCheck`, print the recorded states of the methods of the named test.
* `OPENJDK_DEBUG=1`: print the call stack of the concrete interpreter when it crashes.
* `STURDY_OPTS`: the switches of the analysis (see [`JAVA_ANALYSIS.md`](../../../../../../JAVA_ANALYSIS.md#switches)).

## Results (OpenJDK 21)

983 runs in total. All runs below were made on the JDK 21 test set.

### 2026-12-01 20:29 UTC: first run

Commit `0c4eab12`. No switches; the analysis had a flow-sensitive heap and constant numbers.

| Outcome | Concrete interpreter | Abstract interpreter |
|---|---|---|
| pass | 186 | 712 |
| fail | 192 | 22 |
| unsupported | 347 | 1 |
| error (crash of the interpreter) | 0 | 4 |
| timeout | 67 | 53 |
| jvm-fail | 191 | 191 |

* Concrete interpreter: almost all *unsupported* runs hit natives that were not modeled yet, mostly reflection
  (`Class.forName0`, `getDeclaredMethods0/Fields0/Constructors0`, `getRawAnnotations`: 140 runs),
  `Thread.getNextThreadIdOffset` (38), `java.lang.ref.Reference` (55) and `UnixFileSystem.initIDs` (26). Most *fail*
  results were consequences of the same gaps: a `NoClassDefFoundError` or `ExceptionInInitializerError` because the
  initialization of a JDK class (`java.lang.management`, `java.lang.invoke.MethodHandles`, the class loaders) hit an
  unmodeled part of the VM.
* Abstract interpreter: all 22 unsound runs came from the assumption that library methods throw no exceptions. The
  tests check that JDK methods throw (`Integer.decode("bad")`, `StringBuffer.getChars` out of bounds, ...) with the
  pattern `try { libraryCall(); throw new RuntimeException("failed"); } catch (ExpectedException e) {}`, so the
  analysis concluded that `main` always throws. The 4 crashes were `jsr`/`ret` (`LastJsrTest`), a
  `NoSuchElementException: key not found: ()` in `TestPrivateLookup` and `WinCommand`, and an out-of-memory error in
  `UmodUpkgDiffCL_Umod`.

### 2026-12-02 09:25 UTC: summaries of library methods

Commit `c4bfe45e`. No switches.

* Changes: library summaries (`5cf28c92`) describe the exceptions of library methods under preconditions on their
  arguments, and string literals are interned. The concrete interpreter was run again as well.

| Outcome | Concrete interpreter | Abstract interpreter |
|---|---|---|
| pass | 188 | 737 |
| fail | 193 | 0 |
| unsupported | 348 | 1 |
| error | 0 | 4 |
| timeout | 63 | 50 |
| jvm-fail | 191 | 191 |

* No run is unsound any more. 20 of the 22 former unsound runs check library methods that throw. The other two:
  `OverrideSealedTest` compares string literals with `!=` (literals of different `ldc` instructions were different
  abstract objects), and `LocalizedMessage` relies on `Throwable.toString()` calling the overridden
  `getLocalizedMessage()` of the program.
* The timeouts vary slightly between runs: a few runs take close to 30 s (e.g., `StringBuffer/Supplementary` takes
  about 40 s).

### 2026-12-02 10:59 UTC: caching non-recursive outputs; timeout analysis

Commit `c93e093a`. No switches.

* Changes:
  * the analysis caches the output of non-recursive fixpoint nodes (`StackedStates(storeNonrecursiveOutput = true)`);
    before, it re-evaluated the rest of a method every time it reached a join point again in an in-state it had
    already seen, which made loops with many join points (`switch` statements, nested conditions) exponential;
  * runs whose class files OPAL rejects (`InconsistentProjectException`: classes defined twice, invalid
    `invokespecial` targets) are reported as *unsupported* instead of *timeout* (12 runs);
  * `Topped` (sturdy-core) compares `Double`/`Float` values by their raw bits. Before, `NaN` was never equal to itself
    (a join of two `NaN` constants reported `Changed`), and `0.0 == -0.0` (unsound).

| Outcome | Abstract interpreter |
|---|---|
| pass | 753 |
| fail | 0 |
| unsupported | 13 |
| error | 5 |
| timeout | 21 |
| jvm-fail | 191 |

* None of the 50 timeouts of the previous run was a termination problem: instrumenting the widening of
  `StackedStates` showed no widening step that reported `Changed` for an unchanged in-state.
* The remaining timeouts are performance problems: large loops over many values (`Character/Supplementary`, the
  `Math`/`StrictMath` tests, `ParseHexFloatingPoint`), many methods with large in-states (`ImplicitStringConcatShapes`,
  `reflect/Parameter`, `CatchExceptionTest`), and long call chains through library-like code (`LoggerInterfaceTest`,
  `annotation/UnitTest`). The in-state of each fixpoint node includes the whole heap, so hashing and comparing
  in-states dominates.

### 2026-12-02 14:40 UTC: class initialization state in the analysis state

Commit `a71003f2`. No switches.

* Changes: the table of initialized classes became part of the analysis state (found by
  [`InstructionSoundnessTest`](InstructionSoundnessTest.md), commit `4c061bbe`).

| Outcome | Abstract interpreter |
|---|---|
| pass | 750 |
| fail | 0 |
| unsupported | 13 |
| error | 5 |
| timeout | 24 |
| jvm-fail | 191 |

* The `NoSuchElementException: key not found: ()` crashes of `TestPrivateLookup` and `WinCommand` are fixed; both
  pass.
* The `modules/AccessCheck` tests became more expensive: two that passed now run out of memory, and three now time
  out (`UmodUpkgDiffCL_ExpQualOther`, `UmodUpkgDiffCL_Umod`, `UmodUpkg_ExpQualOther`). These tests initialize many
  classes of the module system; the likely cause (not confirmed) is that in-states that differ only in which classes
  are initialized are no longer merged.
* The 5 crashes: `jsr`/`ret` (`LastJsrTest`), out-of-memory errors in three `modules/AccessCheck` tests (`UmodUPkg`,
  `UmodUpkgDiffCL_NotExp`, `UmodDiffCL_UmodUpkg`), and OPAL failing to read the dynamic constants of `AccModuleTest`
  (the concrete interpreter fails the same way).

### 2026-12-02 20:22 UTC: cached hash codes of analysis states

Commits `11b533ba` and `452621ae`. No switches.

* Changes: the state of an `EffectList` is an `EffectListState` (sturdy-core) that computes its hash code once.
  `StackedStates` hashes the in-state of a node about five times per visit (stack and cache lookups, insertion,
  removal, storing the output), and before this change every hash traversed the states of all effects.
* Running time of the abstract interpreter on the full suite, before and after the change (same machine, one run
  each):

| Runs | Before | After | Change |
|---|---|---|---|
| pass in both (748 runs) | 531.8 s | 462.3 s | −13 % |
| pass in both, without `modules/AccessCheck` (724 runs) | 496.8 s | 440.1 s | −11 % |
| runs that took ≥ 5 s before (32 runs) | 399.6 s | 324.5 s | −19 % |
| runs that took < 100 ms before (567 runs) | 8.6 s | 18.9 s | (noise, see below) |

* Run-to-run variation: the 78 runs that took at least 1 s before (without `modules/AccessCheck`) were analyzed twice
  more with each version, alternating between the versions. Their total time was 458.7 s, 445.7 s and 449.2 s before
  (mean 451.2 s) and 404.3 s, 405.6 s and 392.2 s after (mean 400.7 s): about 3 % variation, 11 % improvement.
* The gain is largest for long analyses with large stores (`reflect/Generics/Probe` 27.8 s → 21.0 s,
  `ref/ReferenceEnqueuePending` 22.5 s → 16.2 s, `annotation/TypeAnnotationReflection` 12.4 s → 8.9 s). Analyses
  dominated by arithmetic (`Math`/`StrictMath` tests) change by less than ±10 %. Three runs that timed out now pass
  (`StringBuffer/Supplementary`, `StringBuilder/Supplementary`, `reflect/AccessFlag/MethodAccessFlagTest`, all just
  below 30 s).
* The running times of the `modules/AccessCheck` tests vary strongly between runs of the same code (from 40 ms to over
  30 s, and between pass, timeout and out of memory), so they are excluded. The sum of the runs below 100 ms is
  dominated by two of them (`ExpQualToM1`, `UmodDiffCL_ExpQualOther`: about 0.1 s → 10 s).

### 2026-12-04 08:52 UTC: baseline against the default switches 1-5, 7

Commit `77e93459`. Switches: none (`STURDY_OPTS=`, the baseline) against the new default 1-5, 7.

* Changes since the previous run: reflection in both interpreters (`2608602e`), models of library methods that
  return or change objects of the program (`67855439`), `checkcast` narrowing (`6fccc4a6`), the global monotone heap
  as the default (`e124b2fe`), joins proportional to the difference of the maps (`e48b25bd`), and the switches 1-7
  (`f781a6aa`).

| Outcome | Baseline (`STURDY_OPTS=`) | 1-5, 7 (default) |
|---|---|---|
| pass | 768 | 774 |
| fail (unsound) | 3 | 3 |
| unsupported | 13 | 9 |
| error | 2 | 2 |
| timeout | 11 | 9 |
| jvm-fail | 186 | 186 |

* Both configurations give the same results, except that two runs that time out in the baseline pass with the default
  (`Character/Supplementary`, `sealedClasses/SealedUnnamedModuleIntfTest`).
* The 3 unsound runs are the three runs of `reflect/StaticFieldsOnInterface`, in both configurations.
* The 4 runs that are *unsupported* only in the baseline are `instrument/Redefine*` tests whose class files OPAL
  rejected as defined twice. They came from a test selection that ran at the same time in the same directory, not
  from the configuration.
* The suite took 66 min with the default and 60 min with the baseline; the baseline shared the machine with other
  runs.

## Results (OpenJDK 25)

923 runs in total, of which 138 fail on the reference JVM (*jvm-fail*). The results of these runs were documented in
commit `4bf3f346` (2026-12-10 18:43), which gave the outcomes of the first and of the last full run; their exact
times are not recorded.

### 2026-12-10 11:35 UTC: first run

Commit `15611221` added the test set; the first full run happened after it and before the fixes of `aa81a4c0`.
Switches: default 4, 5, 6, 7, 8, 11, 13.

| Outcome | Abstract interpreter | Concrete interpreter |
|---|---|---|
| pass | 747 | 350 |
| fail | 10 | 241 |
| unsupported | 11 | 94 |
| error (crash of the interpreter) | 3 | 5 |
| timeout | 14 | 95 |
| jvm-fail | 138 | 138 |

### 2026-12-10 16:43 UTC: after the fixes for JDK 25

Last full run, after commits `aa81a4c0`, `d1b2bc6f`, `d81a4221` and the collection models up to `02cc6457`, and before
`4bf3f346`. Switches: default 4, 5, 6, 7, 8, 11, 13.

* Changes since the first run:
  * VM interfaces that changed since JDK 21, in both interpreters: the stack walker (`ClassFrameInfo`,
    `StackFrameInfo.expandStackFrameInfo`, the new signatures of `callStackWalk` and `fetchStackFrames`), the byte
    order of `StringUTF16` (from `Unsafe`, little endian; it garbled `Character` and string concatenation tests),
    `Unsafe.copySwapMemory0`, `Class.getSimpleBinaryName0`, `Class.getClassFileVersion0`, `Thread.sleepNanos0`,
    `PhantomReference.clear0`, `Thread.getStackTrace0`, `Finalizer.isFinalizationEnabled`, and the package natives of
    `BootLoader`, which now also report the packages of the program.
  * `invokespecial` in interfaces: the receiver must be a subtype of the interface (`IllegalAccessError`, as HotSpot
    checks it), and special method handles check that the receiver is a subtype of the caller
    (`IncompatibleClassChangeError`); `findSpecial` allows special callers that are subtypes of the interface (the
    analysis threw an unsound `IllegalAccessException`).
  * The unsound analysis runs: lambdas whose arguments must be converted to the types of the implementation, `Object`
    methods reached through an interface handle, `ConstantCallSite.dynamicInvoker`, the varargs of bound handles,
    summaries of `Enum.valueOf`, `ClassLoader.resources` and `System.setSecurityManager`, the
    `IllegalStateException` of a stream that was already consumed, annotation parsing exceptions, proxy classes,
    code that ends with `jsr`, and the arguments of `main` (the analysis used to start with an empty argument array;
    tests that read `args[0]` were reported as unsound).
  * The harness: classes of the JDK in the class path of a test are dropped (the JDK's own versions are used), the
    `ACC_MODULE` flag of `module-info` classes is cleared, a `main` inherited from a superclass is found, and
    `OpenJdkSoundnessCheck` was added.

| Outcome | Abstract interpreter | Concrete interpreter |
|---|---|---|
| pass | 755 | 396 |
| fail | 0 | 242 |
| unsupported | 5 | 38 |
| error (crash of the interpreter) | 6 | 11 |
| timeout | 19 | 98 |
| jvm-fail | 138 | 138 |

* The analysis is no longer unsound on any run (10 → 0).
* Analysis errors: all are out-of-memory errors of the exhaustive `StrictMath` tests, except `TestSigParse`, whose
  malformed signatures OPAL rejects. Four of the *unsupported* runs are class files that the verifier would reject
  (`Test7116786`, `NameAndTypeSig`, `LoadHandlerInTry`, `TestInvokeSpecialInterface#verified`); the fifth uses dynamic
  constants of type `double` (`TestDynamicConstant`).
* Concrete interpreter, failures: most need parts of the VM that are not modeled: `java.lang.management`
  (`TestVerboseClassLoading` 22 runs, `TestVerboseMemory` 16, `InputArgument` 4); compiling Java code at run time
  (`jdk.test.lib.compiler`, 15); defining classes at run time (`ClassLoader.defineClass1`, `Redefine*`); class files
  that HotSpot's parser rejects (`Expected ClassFormatError`, 5); the module system for packages of the unnamed module
  (`GetPackage`, package annotations); starting a child JVM (`Versions`).
* Concrete interpreter, unsupported: `MethodHandleNatives.init` (6 runs: the serialization of lambdas and exceptions,
  which creates method handles through `java.lang.invoke` instead of the models), `Deflater.init` (8) and
  `ClassLoader.defineClass1` (9).
* Timeouts: the exhaustive `Math`/`StrictMath` and `String` tests, and the tests that warm up the JIT with thousands
  of iterations (`SpecialInterfaceCall`, `PrivateInterfaceCall`, which pass with a budget of 400 s).

### 2026-12-10 18:43 UTC: class initialization, `instanceof` of arrays, private interface handles

Commit `4bf3f346`. Switches: default 4, 5, 6, 7, 8, 11, 13. The affected tests were run first, then the full run
below.

* Changes: a class whose superclass fails to initialize is erroneous too (JVMS §5.5, step 7), and a later use of an
  erroneous class throws `NoClassDefFoundError` caused by an `ExceptionInInitializerError`; in the concrete
  interpreter, `int[]` is not an instance of `Object[]`, and an object is not an instance of an array type;
  `findVirtual` of a private interface method checks the interface receiver; `OPENJDK_DEBUG=1` prints the call stack
  of the concrete interpreter when it crashes.
* `ExceptionInClassInitialization` passes, `annotation/UnitTest` no longer crashes (it reaches
  `MethodHandleNatives.init`), and the five runs of `PrivateInterfaceCall` pass with a larger budget.

Full run of `OpenJdk25AbstractTest` (both interpreters) on `4bf3f346`, finished 2026-12-10 20:34 UTC:

| Outcome | Abstract interpreter | Concrete interpreter |
|---|---|---|
| pass | 750 | 394 |
| fail | 0 | 240 |
| unsupported | 5 | 37 |
| error (crash of the interpreter) | 3 | 6 |
| timeout | 27 | 108 |
| jvm-fail | 138 | 138 |

* The number of timeouts depends on the load of the machine. In the run of 16:43, the abstract interpreter had 19
  timeouts and the concrete interpreter 98, and both passed correspondingly more runs.
* Abstract interpreter: the three errors are out-of-memory errors of the `StrictMath` tests (`InverseTrigTests`,
  `Log10Tests`, `Log1pTests`); no run is unsound.
* Concrete interpreter: the errors are out-of-memory errors (four `StrictMath` tests, `TestUndefinedDirectionality`)
  and `TestStaticIF`, whose invalid class file OPAL rejects. `ExceptionInClassInitialization` passes,
  `annotation/UnitTest` is unsupported (`MethodHandleNatives.init`), and `PrivateInterfaceCall` times out with the
  budget of 30 s.
