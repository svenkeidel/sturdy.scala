# Call-graph precision and recall on the Qualitas corpus

Sources: `QualitasCallGraphs.scala` (the harness), `callgraph/CallGraphAnalysis.scala` and `callgraph/JcgCallGraph.scala`
(main sources), `jcg/QualitasPrecisionRecall.scala`, `jcg/QualitasDiagnosis.scala`, `jcg/PrecisionRecall.scala` and
`jcg/CallSites.scala` (the comparison), `HeapComposition.scala` (diagnostics), and `project/QualitasJdks.scala`. The
analysis is described in [`JAVA_ANALYSIS.md`](../../../../../../JAVA_ANALYSIS.md).

## What the suite measures

The suite measures how precise and complete the call-site edges of the abstract interpreter (`AbstractInterpreter`,
global heap) are on 20 projects of the Qualitas corpus. It compares them with the dynamic call graphs that JCG
recorded, in `src/test/resources/qualitas/<project>/` (Git LFS).

**Program.**

* The analysis starts at `Entrypoint.main(String[])` in `entrypoint.jar`. Its class path is the jars of the project's
  `.conf` file, followed by the JDK. When several jars contain the same class, the first one wins.
* The JDKs are those of the Docker image of JCG that recorded the ground truth: Temurin 25.0.3+9 for the Java 25
  projects and Temurin 8u342-b07 for the Java 8 projects, with the line numbers of their classes set to pc + 1 by
  [adjust_linenumber_to_pc](https://github.com/svenkeidel/adjust_linenumber_to_pc). Java 25 projects use the class
  files of all modules of JDK 25 (`lib/rt.jar`, made from `lib/modules`; Temurin 25 has no jmods). Java 8 projects use
  `rt.jar`, `jce.jar`, `jsse.jar` and `charsets.jar` of JDK 8. The results before 2026-12-10 11:04 used the JDKs of
  Ubuntu instead (see the results).
* All classes of the jars of the class path are analyzed; only the JDK is library code, for which the summaries and
  models apply. With `CG_APP_ONLY=1`, only the classes of `compare_package` and of the default package are analyzed,
  and the other jars are library code too (the setup of the first runs).
* The argument array of `main` has an unknown length, and its elements are unknown non-null strings.

**Edges.**

* An edge (caller, pc, callee) is recorded for every target that `invoke` resolves at an instruction
  (`CallGraphAnalysis`), including the static initializers the analysis runs and the library methods it resolves.
* A call on an unknown object (e.g., `println` on `System.out`), which the analysis does not resolve, is an edge to
  the method that the invoke instruction resolves to (`CallGraphAnalysis.unknownReceiverCall`; since 2026-12-09).
* Edges belong to the fixpoint cache entry that produced them and are removed with it, so only edges of the final
  fixpoint remain.
* Calls of abstract methods on views of library models are not counted.

**Budget.** 600 s per project (`CG_TIMEOUT`), with the rounds of the global heap run until a fixpoint or the timeout.
A timed-out project reports the edges of the rounds it finished plus those of the round that was running. 4 GB heap
per project; commons-collections needs 11 GB.

**Call graph and comparison.** `QualitasCallGraphs` writes the edges in JCG's CSV format (`JcgCallGraph`), converted
as JCG's adapter of OPAL converts them: line = pc + 1; OPAL's lambda proxies `<class>$<method>(<desc>):<pc>$Lambda`
are renamed to the JVM's lambda classes `<class>_<method>_<desc>_<pc>$$Lambda`; the edges of OPAL's
`$string_concat$`, `$newInstance$` and `$object_methods$` are dropped. The JCG adapter of Sturdy
(`jcg_sturdy_testadapter` in JCG) uses the same conversion. `jcg.QualitasPrecisionRecall` computes precision and
recall as JCG's command `precision-recall` does, with JCG's code (`PrecisionRecall.scala`, `CallSites.scala`, copied
unchanged). It compares the reachable methods, the edges, and the edges with the line numbers of their call sites,
by default for the methods of `compare_package`. It also writes the false-positive and false-negative boundaries (the
edges whose caller is a true-positive method) with the sizes of their transitive closures (Purdom's algorithm), and a
summary of all projects in `precision-recall-<name>.json`.

**Diagnosis.** The harness records the instructions that the analysis evaluates (`<p>.visited.tsv`), what it knows
about the receivers at invoke instructions (`<p>.receivers.tsv`), and the method entries with stack samples every 10 s
(`<p>.entries.tsv`). `jcg.QualitasDiagnosis` classifies each call site at the false-negative boundary: the analysis
calls other targets there; the receiver is unknown or only null; or the site is not reached. In the last case it
finds the *stop*, the visited instruction closest before the site whose successors were not all visited, and follows
callees that never return down to the instruction where the analysis gets stuck. For a visited site with an unknown or
null receiver, it follows the receiver back to its *root origins* (`receiver_origin`): over the bytecode of the caller,
then across methods along the call graph of the analysis (parameters to the arguments of the callers, returns of
methods of the program to the values they return, fields to the values stored into them, calls of JDK methods on
unknown receivers to the origins of the receivers), up to e.g. a JDK method without a model or a reflective call. The
walk is static, so it may name origins on paths that the analysis does not take; with `<p>.unmodeled.tsv` it only
reports JDK methods as origins of unknown objects if they have no model, or if they return unknown objects although
they have one (`return of JDK method with model`). `QualitasCallGraphs` writes `<p>.unmodeled.tsv`: the library
methods without a model or summary whose result is an unknown object, with their call sites (see
[`QualitasUnmodeledMethods.md`](QualitasUnmodeledMethods.md)). `CG_TRACE=<part of a method name>`
traces the operand stack per instruction of matching methods, `CG_FRAMES=<file>` writes the active fixpoint frames,
`CG_PROFILE=1` prints the fixpoint counters and the instructions evaluated per round, and an error of the interpreter
prints the instruction where it escapes (`CRASH-AT` on stderr). `HeapComposition` dumps, for every address of the
final heap, its kind, allocation site, value, reads and the rounds in which it changed.
`STURDY_REDUNDANCY=1` writes `<p>.redundancy.tsv`: the computations of the fixpoint that repeat an earlier
computation of the same node with the same inputs, and their instructions, per round, per reason and per method
(`fix.RedundancyTracker`; see the results of 2026-12-14).

## How to run

Requirements: the LFS files of `src/test/resources/qualitas`, and the JDKs of the projects.

```bash
# download Temurin 8u342-b07 and 25.0.3+9 into sturdy-jvm-bytecode/qualitas-jdks and set their line numbers to
# pc + 1 with adjust_linenumber_to_pc, as the Dockerfile of JCG's image does
sbt sturdy_jvm_bytecode/prepareQualitasJdks
```

`JDK8_HOME` and `JDK25_HOME` default to these JDKs; in the Docker image of JCG, set them to `$JDK8` and `$JDK25`. The
harness and the test sources need JDK 21 (`sun.misc.Unsafe.shouldBeInitialized` was removed in JDK 22); the JDK 25 is
only read for its class files.

```bash
# export the test class path once (then run the projects with plain java, in parallel if you like)
sbt "project sturdy_jvm_bytecode" "export Test/fullClasspath" | tail -1 > cp.txt

# analyze one or more projects (output: <p>-callgraph.csv.gz, <p>.meta.tsv, <p>.visited.tsv, <p>.receivers.tsv,
# <p>.entries.tsv, <p>.unmodeled.tsv)
CG_TIMEOUT=600 java -Xmx4g -Xss64m -cp "$(cat cp.txt)" sturdy.language.bytecode.QualitasCallGraphs out antlr-4.13.2

# precision and recall as JCG computes them (<p>-package-precision-recall.json, the classifications
# <p>-package-<scope>-<metric>.csv.gz, and the summary precision-recall-package.json in out/)
java -Xmx8g -cp "$(cat cp.txt)" sturdy.language.bytecode.jcg.QualitasPrecisionRecall out --false-negative-closure-size

# the diagnosis of the call sites at the false-negative boundary (out/diagnosis-package.json)
java -Xmx8g -cp "$(cat cp.txt)" sturdy.language.bytecode.jcg.QualitasDiagnosis out
```

`STURDY_OPTS` selects the switches of the analysis (see
[`JAVA_ANALYSIS.md`](../../../../../../JAVA_ANALYSIS.md#switches)).

## Results

Notation: P is precision, R is recall, |A| the number of analysis edges, |G| the number of ground-truth edges, and TP
the number of edges in both. *Status (rounds)* is the outcome of the analysis and the number of rounds of the global
heap.

Until 2026-12-09 09:21, precision and recall were computed with Python scripts (`evaluate.py`, `boundary.py`,
`diagnose.py`, `breakdown.py`, `GroundTruth.java`), which normalized both call graphs differently from JCG:

1. **Lambdas and method handles.** The frames of the JVM's lambda machinery (`$$Lambda` proxies, `LambdaForm$*`,
   `java.lang.invoke.*$Holder`, `BoundMethodHandle$Species_*`, `$$StringConcat`, `MethodHandle.invoke*` and
   `linkTo*`) were inlined, so a call site had a direct edge to the lambda body or the target of the method reference or
   handle. An inlined edge was kept only if its callee was called by a lambda proxy or a `LambdaForm$DMH`. On the
   analysis side, OPAL's proxy classes and `$string_concat$` methods were followed in the same way. Inlined edges into
   `java.lang.invoke` were dropped on both sides, so string concatenation through `invokedynamic` had no edges.
2. **Application package.** Only edges whose caller or callee class fully matched `compare_package` were kept.
3. **Static initializers.** Every edge to a `<clinit>` became `(*, *, <clinit>)`.

The JDKs were those of Ubuntu (the jmods of the `java.*` modules of JDK 25, and JDK 8) until 2026-12-10 11:04.

### 2026-12-04 17:01 UTC: first run

Commit `11c606f9`. Switches: the default at the time, 1-5, 7. 600 s per project. Only `compare_package` and the
default package were analyzed (the other jars were library code); Python evaluation; Ubuntu JDKs. Changes needed for
the corpus: JDK 8 strings (`char[] value`; every Java 8 project failed at its first string literal before) and
`jsr`/`ret`.

*R reached* is the recall restricted to ground-truth edges whose caller the analysis reached (the caller has at least
one analysis edge).

| Project | Java | Status (rounds) | P | R | \|A\| | \|G\| | TP | R reached |
|---|---|---|---|---|---|---|---|---|
| antlr-4.13.2 | 25 | Timeout (3) | 0.688 | 0.197 | 4,738 | 16,530 | 3,262 | 0.954 |
| axion-1.0-M2 | 8 | Completed (3) | 0.683 | 0.013 | 101 | 5,217 | 69 | 0.578 |
| batik-1.19 | 25 | Completed (3) | 0.771 | 0.034 | 930 | 20,927 | 717 | 0.706 |
| batik-1.7 | 8 | Completed (3) | 0.794 | 0.036 | 936 | 20,793 | 743 | 0.660 |
| checkstyle-14.3.0 | 25 | Completed (3) | 0.866 | 0.005 | 97 | 16,668 | 84 | 0.568 |
| commons-collections-4.6.0 | 25 | Timeout (1) | 0.956 | 0.722 | 66,798 | 88,465 | 63,891 | 0.863 |
| freemind-1.0.1 | 8 | Completed (3) | 0.746 | 0.011 | 323 | 21,817 | 241 | 0.620 |
| hsqldb-2.0.0 | 8 | Timeout (1) | 0.784 | 0.228 | 5,890 | 20,275 | 4,616 | 0.748 |
| hsqldb-2.7.4 | 25 | Timeout (1) | 0.729 | 0.263 | 8,500 | 23,559 | 6,193 | 0.750 |
| htmlunit-5.5.0 | 25 | Timeout (1) | 0.955 | 0.107 | 4,370 | 38,971 | 4,174 | 0.840 |
| jasml-0.10 | 8 | Completed (3) | 0.933 | 0.537 | 1,299 | 2,256 | 1,212 | 0.756 |
| javacc-5.0 | 8 | Timeout (2) | 0.647 | 0.676 | 8,758 | 8,388 | 5,669 | 0.699 |
| javacc-8.1.0 | 25 | Timeout (3) | 0.494 | 0.309 | 4,963 | 7,935 | 2,451 | 0.858 |
| jgrapht-1.5.3 | 25 | Completed (8) | 0.784 | 0.629 | 13,907 | 17,327 | 10,899 | 0.703 |
| log4j-2.26.1 | 25 | Timeout (4) | 0.639 | 0.327 | 5,281 | 10,327 | 3,374 | 0.752 |
| lucene-10.4.0 | 25 | Timeout (1) | 0.495 | 0.408 | 7,325 | 8,885 | 3,628 | 0.732 |
| proguard-4.9 | 8 | Timeout (1) | 0.574 | 0.378 | 8,130 | 12,359 | 4,669 | 0.766 |
| proguard-7.9.1 | 25 | Timeout (1) | 0.445 | 0.190 | 8,980 | 20,969 | 3,993 | 0.612 |
| xerces-2.10.0 | 8 | Completed (2) | – | 0.000 | 0 | 5,075 | 0 | – |
| xerces-2.12.2 | 25 | Completed (2) | – | 0.000 | 0 | 5,098 | 0 | – |

The freemind row is from a run without its `lib/` jars on the class path (a harness bug, fixed in `644d701f`). With
them, freemind has precision 0.782 and recall 0.068, and the pooled numbers become P 0.792, R 0.326.

| Statistic | Precision | Recall |
|---|---|---|
| Pooled (TP = 119,885 of \|A\| = 151,326 and \|G\| = 371,841) | 0.792 | 0.322 |
| Macro average (precision over the 18 projects with edges) | 0.721 | 0.254 |
| Median | 0.737 | 0.213 |
| Without VM upcalls (`ClassLoader.loadClass`, `MethodHandleNatives`) | 0.792 | 0.339 |
| Within reached callers, pooled | – | 0.801 |

By edge category (pooled):

| Category | \|A\| | \|G\| | TP | P | R |
|---|---|---|---|---|---|
| app → app | 91,250 | 215,454 | 69,947 | 0.767 | 0.325 |
| app → library | 44,476 | 129,176 | 34,450 | 0.775 | 0.267 |
| library → app | 14,726 | 24,770 | 14,701 | 0.998 | 0.594 |
| `<clinit>` of app class | 874 | 2,217 | 787 | 0.900 | 0.355 |
| `<clinit>` of library class | 0 | 224 | 0 | – | 0.000 |

Why edges are wrong or missing (`breakdown.py`, pooled):

| False positives (31,441) | Count |
|---|---|
| Caller never executed in the run | 13,063 |
| Caller executed, call site never executed | 12,820 |
| Call site executed, but with other targets | 5,471 |
| Static initializer not executed | 87 |

| False negatives (251,956) | Count |
|---|---|
| Caller not reached by the analysis | 210,691 |
| Caller not reached, and it is library code (callback into the app) | 10,011 |
| Caller reached, call site not reached | 18,395 |
| Call site reached, target missing | 11,205 |
| Static initializer not analyzed | 1,654 |

* **Precision** is 0.72–0.79 on average. About 80 % of the false positives come from code that the single test run
  did not execute. Only 5,471 false edges (3.6 % of |A|) are at call sites that the run executed with other targets.
  A dynamic ground truth under-approximates the real call graph, so many "false positives" are probably feasible.
* **Recall** is low mainly because the analysis never reaches large parts of the program: 88 % of the false negatives
  are in methods without any analysis edge. Within reached methods, recall is 0.80. The causes:
  * entry points behind library code, which is not analyzed: xerces is reached only through the JAXP factory lookup
    (0 edges), axion through JDBC `DriverManager`, checkstyle's `Checker` is configured through SAX callbacks (without
    them the configuration is null, and the analysis stops before `Checker.process`); freemind and batik are similar;
  * timeouts: 11 of 20 projects time out, 7 in the first round; antlr has 4,719 edges after 120 s and 4,906 after
    1,200 s;
  * library → app edges (callbacks such as `equals`, `hashCode`, `compareTo`, `run`, `accept`) are found only where a
    model or summary calls back; static initializers of library classes are never analyzed.
* commons-collections dominates the pooled numbers (44 % of |A| and 24 % of |G|), since its test runner calls the
  application directly; the macro average is the better summary.

### 2026-12-04 19:53 UTC: the false-negative boundary

Commit `644d701f` (tools in `94be28e1`). Same analysis and switches as the previous run.

* Method: `GroundTruth.java` restricted the ground truth to the analyzed code and contracted library code with the
  calling-context tree (a callback from the library during the call at application call site `(c, pc)` became an
  edge `(c, pc, m)` "via the library"). A ground-truth edge is at the FN boundary if its caller is reached and its
  callee is not. `boundary.py` computed the closure of unreached methods behind each boundary edge (Purdom's
  algorithm) and ranked call sites greedily by marginal gain; `diagnose.py` classified the sites.
* Root causes behind the boundary sites (FN edges behind them; closures overlap, so these are upper bounds; 1 % of
  pooled recall is 3,718 edges; total FN edges 250,717):

| Root cause | FN edges behind | Projects (largest) |
|---|---|---|
| Fixpoint does not finish: recursion is unrolled | 81,725 | htmlunit 29.6k, hsqldb-2.7.4 13.0k, hsqldb-2.0.0 12.7k, antlr 11.5k, commons-collections 7.2k, javacc-8.1.0 5.1k |
| XML parser callbacks (SAX/DOM through JAXP) | 53,298 | batik-1.19 19.5k, batik-1.7 19.2k, checkstyle 14.6k |
| Service lookup (JAXP factories, `ServiceLoader`, JDBC `DriverManager`) | 22,763 | xerces 5.1k ×2, axion 5.1k, log4j 4.2k, lucene 3.3k |
| Callbacks from JDK code (Swing/AWT, inherited collection methods, serialization) | 12,454 | freemind 9.2k, commons-collections 2.2k |
| Reflective instantiation with unknown class names | 12,494 | freemind 12.5k |
| Dependency jars outside `compare_package` not analyzed (ST4, JUnit, ...) | 1,210 | antlr 0.7k |
| Symptoms with unclear root cause (other targets, unknown/null receivers) | ~70k | proguard (visitors), hsqldb, freemind |

* A further 24,174 FN edges lie between reached methods, so they are not behind the boundary.
* The timeouts are not a matter of budget. With 1,800 s, htmlunit and proguard-7.9.1 are still in round 1 with the
  same edges, and javacc-8.1.0 improves from recall 0.309 to 0.471.
* The stack samples show the same method repeated across the analyzed call stack, up to 350 frames deep
  (`AbstractJavaScriptConfiguration.process` in htmlunit, `ParserDQL.readTypeDefinition` in hsqldb,
  `BaseTree.toStringTree` in antlr). Single methods are entered hundreds of thousands of times (`FieldInfos.<init>`
  739k times in lucene). Method entries are fixpoint nodes keyed by their in-state, so a recursive call whose in-state
  differs from the enclosing one is analyzed as a new node.

### 2026-12-05 05:42 UTC: restart frames, all jars, new JDK models

Commit `b7248955`. Switches: 1-5, 7, 8 (the default then; 8 restarts the frame of a method entry). 600 s.

* Changes: restart frames instead of unfolding recursion (switch 8); all jars of the class path are analyzed, only
  the JDK is library code; new models chosen from the library calls at the FN boundary: SAX/DOM parsers with their
  handler callbacks, `ServiceLoader`, JAXP/StAX factories (with the system properties that name them),
  `DriverManager`, template methods of the JDK on objects of the program, `SwitchBootstraps`,
  `Objects.requireNonNull`, and `Class.forName` with one of several string literals.
* *R before* is the recall of the first run.

| Project | Status (rounds) | P | R | \|A\| | TP | R before |
|---|---|---|---|---|---|---|
| antlr-4.13.2 | Timeout (2) | 0.682 | 0.265 | 6,430 | 4,387 | 0.197 |
| axion-1.0-M2 | Timeout (5) | 0.566 | 0.692 | 6,372 | 3,608 | 0.013 |
| batik-1.19 | Timeout (2) | 0.598 | 0.507 | 17,733 | 10,602 | 0.034 |
| batik-1.7 | Timeout (1) | 0.782 | 0.035 | 927 | 725 | 0.036 |
| checkstyle-14.3.0 | Timeout (2) | 0.705 | 0.087 | 2,065 | 1,456 | 0.005 |
| commons-collections-4.6.0 | Timeout (1) | 0.949 | 0.762 | 71,082 | 67,429 | 0.722 |
| freemind-1.0.1 | Completed (4) | 0.781 | 0.069 | 1,914 | 1,495 | 0.068 |
| hsqldb-2.0.0 | Timeout (1) | 0.729 | 0.283 | 7,888 | 5,747 | 0.227 |
| hsqldb-2.7.4 | Timeout (1) | 0.713 | 0.276 | 9,119 | 6,504 | 0.276 |
| htmlunit-5.5.0 | Timeout (1) | 0.956 | 0.107 | 4,367 | 4,175 | 0.107 |
| jasml-0.10 | Completed (3) | 0.933 | 0.538 | 1,300 | 1,213 | 0.537 |
| javacc-5.0 | Timeout (3) | 0.649 | 0.679 | 8,779 | 5,694 | 0.646 |
| javacc-8.1.0 | Timeout (3) | 0.562 | 0.448 | 6,327 | 3,556 | 0.309 |
| jgrapht-1.5.3 | Timeout (3) | 0.603 | 0.552 | 15,847 | 9,563 | 0.632 |
| log4j-2.26.1 | Timeout (2) | 0.591 | 0.365 | 6,378 | 3,771 | 0.318 |
| lucene-10.4.0 | Timeout (1) | 0.514 | 0.517 | 8,935 | 4,596 | 0.408 |
| proguard-4.9 | Timeout (2) | 0.624 | 0.774 | 15,320 | 9,560 | 0.378 |
| proguard-7.9.1 | Timeout (1) | 0.530 | 0.703 | 27,788 | 14,733 | 0.190 |
| xerces-2.10.0 | Timeout (1) | 0.224 | 0.484 | 10,984 | 2,457 | 0.000 |
| xerces-2.12.2 | Timeout (1) | 0.225 | 0.484 | 10,987 | 2,468 | 0.000 |

* Pooled: TP 163,739 of |A| 240,542 and |G| 371,841; precision 0.681 (before 0.792), recall 0.440 (before 0.322).
* Recall grows most where the models open the entry points: axion (`DriverManager`), batik-1.19 and checkstyle (SAX
  callbacks), xerces (factory lookup by system property, `DocumentBuilder.parse` as a template method), proguard and
  javacc-8.1.0 (restart frames).
* Precision drops because of xerces: the analysis now runs through the whole parser, most of which the test run did
  not execute (P 0.22; without xerces, pooled precision is 0.727).
* batik-1.7 does not improve. Its `XMLReaderFactory` now returns its own xerces parser, as at run time, so the
  analysis analyzes xerces instead of applying the handler model, and does not leave the parser within 600 s: the
  regular expression matcher (`RegularExpression.matchString`, recursive with 13 call sites in a loop) is restarted
  for every new receiver set of its `Op` argument. With the handler model on an unknown parser (an intermediate run),
  recall was 0.455.
* jgrapht completed 8 rounds before and now times out in round 3 (0.632 → 0.552).
* Switches 9 (restart every active frame of a loop head; since removed) and 10 (stack widening of loop heads; since
  removed) compared on the same build, pooled TP: 1-5,7,8: 161,330; 1-5,7,8,10: 159,802; 1-5,7,8,9: 90,234 without
  commons-collections (batik-1.19 drops to 0.134, while javacc-8.1.0 reaches 0.766 and lucene 0.699).
* Remaining causes at the FN boundary (FN edges behind the sites; in parentheses the first run with restart frames,
  before the factory, system property, template and `forName` models): stop at an invoke that does not return within
  the budget 377k (385k), unknown receiver 96k (102k), other targets 72k (88k), stop at a branch 70k (75k), library
  call without callback 39k (46k). The largest library-related ones:
  * freemind: the modes are created by `Class.forName(name).newInstance()` with names read from
    `freemind.properties` (loaded with `Properties.load` and split with `StringTokenizer`), and the map view is laid
    out and painted by AWT/Swing; about 10k edges each, overlapping. Both would need larger models.
  * reflection with names that are not constant (checkstyle's `PackageObjectFactory` reads module names from the XML
    configuration; htmlunit, axion).
  * hsqldb: unknown receivers in the program's own data structures (`ClobData`, `Expression`).

### 2026-12-08 13:33 UTC: restarting loop heads within an invocation (switch 11)

Commit `4657358f`. Switches: 4, 5, 7, 8 plus the one compared (on the build with the string domain `7299dbc2`);
batik 600 s, jasml up to 900 s, 5 GB.

* Changes: switch 11 restarts the frame of a loop head only if it belongs to the current invocation of the method;
  it replaces switch 9 and became a default.

| Switches | batik-1.19 | jasml-0.10 |
|---|---|---|
| 4,5,7,8 | Timeout (2), P 0.653, R 0.407 | out of memory (90 min), P 0.805, R 0.769 |
| 4,5,7,8,9 (removed) | Timeout (2), P 0.753, R 0.138 | Completed (4) in 23 s, P 0.749, R 0.911 |
| 4,5,7,8,10 | – | Timeout (1) at 900 s, P 0.804, R 0.844 |
| 4,5,7,8,11 | Timeout (2), P 0.657, R 0.407 | Completed (4) in 14 s, P 0.749, R 0.911 |

* jasml without loop-head restarts ran out of memory with 4, 5 and 7 GB in 90 minutes. Almost all of the analysis was
  in `SourceCodeParser.parseMethodInstructions`, entered 2.9 million times: its token loop (pc 70) has an opcode switch
  with 18 arms that jump to the merge point at pc 3977, with 15 allocation sites of `Attribute_Code$Opcode`. Each
  unrolled iteration added an allocation site to the local of the current opcode and set some `int` locals to ⊤, so
  the loop head was analyzed once per combination.
* batik with switch 9: the SAX model nests the callbacks, so a call of `startElement` is analyzed within another. The
  inner call reached the attribute loop (pc 533) while the outer call's frame of that loop was active, and the restart
  joined both. `setAttributeNS` was then restarted 32,274 times (253 times without 9), each time with one more element
  class as receiver, abandoning about 11 frames each time. The analysis did not get past the construction of the
  DOM: 5,638 true edges were lost and none gained.
* On batik, 11 and the default without 11 differ by 190 and 178 true edges in either direction. `setAttributeNS` is
  still entered 208k times with 11 (17k without), so some restarts within an invocation still repeat work.

### 2026-12-09 06:39 UTC: the Java 25 projects at commit `ee8c276`

Commit `1c50c9ab`. Switches: default 4, 5, 7, 8, 11. The 12 Java 25 projects, 600 s each, at most two projects at a
time on 4 cores (commons-collections alone, with 11 GB). The harness runs on JDK 21, with `JDK25_HOME` pointing to the
JDK 25 whose jmods are analyzed.

* Changes since the previous run: the prefix/suffix string domain, unit domains for numbers, collections and maps as
  abstract values with more models, callbacks of models that may not happen, and the rename to `AbstractInterpreter`.
  *R before* is the recall of the run of 2026-12-05.

| Project | Status (rounds) | P | R | \|A\| | TP | R before |
|---|---|---|---|---|---|---|
| antlr-4.13.2 | Timeout (3) | 0.664 | 0.284 | 7,071 | 4,697 | 0.265 |
| batik-1.19 | Timeout (2) | 0.700 | 0.149 | 4,449 | 3,114 | 0.507 |
| checkstyle-14.3.0 | Timeout (2) | 0.691 | 0.089 | 2,144 | 1,482 | 0.087 |
| commons-collections-4.6.0 | Timeout (2) | 0.818 | 0.889 | 96,069 | 78,632 | 0.762 |
| hsqldb-2.7.4 | Timeout (1) | 0.557 | 0.556 | 23,495 | 13,091 | 0.276 |
| htmlunit-5.5.0 | Timeout (1) | 0.952 | 0.111 | 4,553 | 4,333 | 0.107 |
| javacc-8.1.0 | Completed (5) | 0.612 | 0.929 | 12,042 | 7,374 | 0.448 |
| jgrapht-1.5.3 | Timeout (2) | 0.452 | 0.664 | 25,434 | 11,498 | 0.552 |
| log4j-2.26.1 | Timeout (2) | 0.515 | 0.474 | 9,493 | 4,891 | 0.365 |
| lucene-10.4.0 | Crashed after 22 s | 0.120 | 0.169 | 12,480 | 1,501 | 0.517 |
| proguard-7.9.1 | Timeout (3) | 0.441 | 0.849 | 40,349 | 17,794 | 0.703 |
| xerces-2.12.2 | Timeout (2) | 0.209 | 0.843 | 20,518 | 4,296 | 0.484 |

* Pooled: TP 152,703 of |A| 258,097 and |G| 275,661; precision 0.592, recall 0.554 (macro: P 0.561, R 0.500).
* javacc-8.1.0 now completes (5 rounds in 169 s); hsqldb-2.7.4, proguard-7.9.1, xerces-2.12.2 and commons-collections
  gain most. batik-1.19 drops from 0.507 to 0.149, and lucene crashes.
* The call sites with the largest FN closures (greedy gain in FN edges), with their cause:

| Project | Gain | Call site | Cause |
|---|---|---|---|
| htmlunit | 29,303 | `Entrypoint.entrypoint` → `WebClient.<init>` | timeout in the recursion of `AbstractJavaScriptConfiguration` |
| batik | 12,697 + 3,819 | `SVGAbstractTranscoder.transcode` → `GVTBuilder.build` | the `Document` is always null: `SAXDocumentFactory.createDocument` never returns normally |
| checkstyle | 12,153 | `Checker.processFile` @62 → `FileSetCheck.process` | unknown receiver: `createModule` resolves to 247 classes and `contextualize` on them is in progress at the timeout; the element read from the (empty) list of file-set checks is unknown, and calls on unknown receivers are not dispatched into the program |
| antlr | 8,975 + 1,934 | `Entrypoint.parse` → `Tool.process` | `Tool.parse` returns only null, `createGrammar(null)` throws |
| hsqldb | 1,762 | `Entrypoint.entrypoint` → `SqlFile.execute` | `JDBCDriver.connect` in progress at the timeout |
| log4j | 231 | `Entrypoint.createMessages` → `ThreadDumpMessage.<init>` | `FACTORY.get()` is only null |
| javacc | 102 | `JavaCCParser.BlockStatement` → `Statement` | `jj_3_8()` never returns in `jj_3R_107` (completed analysis) |

* Causes of unsoundness, found with traces (`CG_TRACE`, `CRASH-AT`):
  * **Array reads with an untyped top (lucene).** `laload` on the `long[]` of `LongHashSet.allocateBuffers` gave the
    untyped `TopValue`, which has no size category, and the `dup2` of `LongHashSet.rehash` failed, aborting the
    analysis after 22 s. Array reads used `TopValue` for a missing cell, and the model of `System.arraycopy` wrote
    `TopValue` for an unknown source and copied between arrays of different primitive types.
  * **Cache entries of abandoned frames are never invalidated (javacc, switch 8).** `jj_3R_107` lies on a recursive
    cycle of 33 methods through `jj_3_8`, and the call `jj_3_8()` never returned in any of its computations although
    the analysis completed. In the first iteration of `jj_3_8`, the recurrent call has no cache entry, and the frames
    on the path store unstable entries. A loop head on the path had been restarted, and the pop of a restarted or
    abandoned frame discarded the dependencies its computations had collected, so these entries were never
    invalidated and the next iteration read them instead of reaching `jj_3R_107`.

| Switches | Status | pc 9 of `jj_3R_107` visited | R |
|---|---|---|---|
| 4, 5, 7, 8, 11 (default) | Completed (5), 168 s | no | 0.929 |
| 4, 7, 8, 11 (without 5) | Completed (5), 168 s | no | 0.929 |
| 4, 5, 8, 11 (without 7) | Completed (3), 535 s | yes | 0.944 |

  * **Reads before writes in a round that does not converge (antlr, batik, log4j).** A round reads the heap of the
    previous round plus the writes of the round so far, and a timed-out project reports such a round. antlr:
    `grammarSpec_return.getTree()` gives only the error node of the error recovery, because the normal path writes
    the tree later. batik: `getDocumentElement()` reads the first child of the document before the SAX callbacks
    append the elements. log4j: all `Lazy` objects share one allocation site, and `Lazy.get()` is reused before the
    supplier of `ThreadDumpMessage` is in the cell. Without switch 7 or 5, antlr and batik do not finish round 1 within
    600 s (antlr R 0.231 and 0.136, batik 0.134 and 0.144).

### 2026-12-09 08:55 UTC: after the soundness fixes

Commit `217f9e1b` (fixes in `da24f068`). Same setup as the previous run.

* Changes: array loads read the top of the component type and skip arrays that the instruction cannot read;
  `System.arraycopy` writes only compatible elements; a restarted or abandoned frame hands its dependencies to the
  frame below (`addParentDependency`). The unit tests pass (see [`JDKModelsTest`](JDKModelsTest.md)).

| Project | Status (rounds) | P | R | \|A\| | TP | R before the fixes |
|---|---|---|---|---|---|---|
| antlr-4.13.2 | Timeout (2) | 0.690 | 0.159 | 3,814 | 2,633 | 0.284 |
| batik-1.19 | Timeout (2) | 0.699 | 0.149 | 4,458 | 3,114 | 0.149 |
| checkstyle-14.3.0 | Timeout (1) | 0.658 | 0.083 | 2,106 | 1,386 | 0.089 |
| commons-collections-4.6.0 | Timeout (2) | 0.813 | 0.889 | 96,666 | 78,614 | 0.889 |
| hsqldb-2.7.4 | Timeout (1) | 0.817 | 0.205 | 5,920 | 4,836 | 0.556 |
| htmlunit-5.5.0 | Timeout (1) | 0.952 | 0.111 | 4,553 | 4,333 | 0.111 |
| javacc-8.1.0 | Timeout (5) | 0.593 | 0.955 | 12,785 | 7,578 | 0.929 |
| jgrapht-1.5.3 | Timeout (1) | 0.572 | 0.643 | 19,477 | 11,138 | 0.664 |
| log4j-2.26.1 | Timeout (2) | 0.509 | 0.478 | 9,686 | 4,932 | 0.474 |
| lucene-10.4.0 | Timeout (1) | 0.063 | 0.262 | 36,719 | 2,327 | 0.169 (crashed) |
| proguard-7.9.1 | Timeout (1) | 0.394 | 0.090 | 4,796 | 1,892 | 0.849 |
| xerces-2.12.2 | Timeout (1) | 0.263 | 0.522 | 10,132 | 2,662 | 0.843 |

* Pooled: TP 125,445 of |A| 211,112 and |G| 275,661; precision 0.594, recall 0.455 (macro: P 0.585, R 0.379); before
  the fixes 0.592 and 0.554.
* javacc: pc 9 of `jj_3R_107` is visited, and with 1,800 s the analysis completes with recall 0.955 (5 rounds in
  666 s; 158 s before), above the 0.944 of the run without switch 7. With 600 s it times out in round 5 with the same
  edges.
* lucene no longer crashes. Most of its false positives come from the record methods (`$object_methods$equals`,
  `hashCode`, `toString`), whose calls on unknown field values resolve to every implementation.
* The fixpoint fix costs time: entries that restarted computations reused are now recomputed. hsqldb, proguard,
  xerces, jgrapht and antlr report an earlier round than before (proguard round 1 instead of 3), and their recall
  drops. The earlier numbers came from later rounds that read stale entries, so they were not sound results either.

### 2026-12-09 12:16 UTC: the threaded global heap (`GlobalMonotone`)

Commit `2b004eaf`. Switches: default 4, 5, 7, 8, 11. javacc-8.1.0 only, 1,800 s.

* Changes: the global heap is a `GlobalMonotone` effect of sturdy-core (`AStoreMonotone`), and the rounds compare
  versions instead of heaps.
* javacc gives the same result as before: Completed (5), 12,769 edges, 695 s (666 s before).

### 2026-12-09 13:40 UTC: profile of the running time

Commit `bba0b8f3`. Switches: default 4, 5, 7, 8, 11. javacc-8.1.0 (completes) and proguard-7.9.1 (times out in round
1), two at a time on 4 cores. JFR execution samples (attributed to the innermost frame of sturdy or OPAL), the
counters of `sturdy.util.Profiler`, and the instructions evaluated per round (`CG_PROFILE=1`).

| | javacc | proguard |
|---|---|---|
| status | Completed (5) | Timeout (1) |
| instructions evaluated | 41.2 M | 19.9 M |
| distinct instructions | 89,902 | 83,856 |
| evaluations per distinct instruction | 459 | 237 |
| evaluations per second | 73 k | 33 k |
| fixpoint pushes / cache reads | 3.2 M / 7.3 M | 2.0 M / 4.9 M |
| restarts / abandoned requests | 219 k / 429 k | 87 k / 539 k |

javacc per round (with `-XX:-DontCompileHugeMethods`):

| Round | Time | Instructions evaluated | Distinct so far |
|---|---|---|---|
| 1 | 19 s | 0.95 M | 51,014 |
| 2 | 125 s | 9.08 M | 87,693 |
| 3 | 151 s | 11.18 M | 89,571 |
| 4 | 136 s | 10.39 M | 89,902 |
| 5 (heap unchanged) | 132 s | 9.64 M | 89,902 |

The time is the product of two factors: each instruction is evaluated hundreds of times, and each evaluation costs 14
to 30 µs.

* **How often.**
  1. Every round analyzes almost everything again. With switch 5, a round keeps the stable cache entries that read no
     changed cell. In javacc, about a third of the entries are dropped per round because they are unstable, and a
     tenth because they read a changed cell; these are the entries of the recursive cycles, which are most of the work.
     The final round only confirms the fixpoint and costs a quarter of the run. Suggested: end without the confirming
     round; invalidate along dependencies; seed recursive cycles with their result of the previous round.
  2. Each cache entry is recomputed about 18 times within a round (about 1 M pushes per round for about 54 k
     entries): iterating the head of a recursive cycle recomputes every frame of the cycle, and restarts abandon the
     frames above. Suggested: re-evaluate by dependency (a worklist); measure the switches again.
* **How slow each evaluation is.**
  3. Joins at control-flow merges (javacc 19 % of the samples in the joiners of alternative computations, 14 % in
     joins of fixpoint states; proguard 23 % and 13 %): a jump carries the full state, and every fork joins the maps of
     pending exceptions. Suggested: one state per jump target.
  4. Forks for alternatives that need none (field accesses on object sets, calls on receiver sets, `mayThrow` of the
     models): proguard spends 12.7 % in the joiners of `AbstractJDKModels.alternatives`. Suggested: a fast path without
     forks, and a non-aborting "may throw".
  5. `GenericInterpreter.eval` has 9,673 bytes of bytecode, above HotSpot's 8,000-byte JIT limit, so it is
     interpreted (11.6 % self time in javacc). With `-XX:-DontCompileHugeMethods`, javacc completes in 558–564 s
     instead of 666–695 s.
  6. The effect list of exception states is rebuilt on every jump (3–4.6 %).
  7. Hashing and equality of structural values (`Addr`, `Site`, `Method`, reference sets): 2.5 % to 8.3 %, plus 9.8 %
     generic equality.
  8. The read tracking of switch 5 (6.7 % in javacc, 12.5 % in proguard).
  9. `writeLibraryFields` asks `Project.isLibraryType` for every field (3.4 % in javacc).
  10. Smaller items: edge logging per method entry (2.6 %), GC (25 s of CPU in 600 s), `Profiler.addData` (0.5 %).

### 2026-12-09 16:00 UTC: effect of the running-time changes

Commit `ffa1d76e` (changes in `225e312d`, `f936ca00`, `d8b7d403`). Switches: as listed per row; the new default is
4, 5, 7, 8, 11, 13. Two runs at a time on 4 cores.

* Changes: item 1 of the profile (switch 13, end without a confirming round, on by default), items 5 to 7 (`eval`
  split into `evalLocal` and `evalGlobal`; the effect list of exception states built once; cached hash codes of
  `Addr`, `Site` and `FieldIdent`). Not implemented: invalidation along dependencies, seeding of recursive cycles, the
  worklist, interning.

javacc-8.1.0 (1,800 s limit):

| | Time | Rounds | Evaluated | P | R | Edges |
|---|---|---|---|---|---|---|
| before (default switches) | 666–695 s | 5 | 41.2 M | 0.593 | 0.955 | 12,769 |
| before, `-XX:-DontCompileHugeMethods` | 558–564 s | 5 | 41.2 M | | | |
| now, default (4,5,7,8,11,13) | 551–557 s | 5 | 41.4 M | 0.593 | 0.954–0.955 | 12,761–12,769 |
| now, without 5 (4,7,8,11,13) | 519–530 s | 5 | | 0.593 | 0.955 | 12,785 |
| now, without 11 (4,5,7,8,13) | 911 s | 5 | 63.8 M | 0.594 | 0.954 | 12,751 |
| now, without 7 (4,5,8,11,13) | Timeout | 2 | | 0.593 | 0.955 | 12,785 |

proguard-7.9.1 (still in round 1 at every limit):

| | Limit | Evaluated | P | R | Edges |
|---|---|---|---|---|---|
| before (default switches) | 600 s | 19.9 M | 0.394 | 0.090 | 4,796 |
| now, default | 600 s | 23.7 M | 0.393 | 0.091 | 4,842 |
| now, default | 1,800 s | 87.2 M | 0.395 | 0.268 | 14,250 |
| now, without 5 | 1,800 s | 73.3 M | 0.392 | 0.091 | 4,856 |

* Items 5 to 7 make each evaluation about 17–20 % faster; most of it comes from compiling `eval`.
* On javacc, switch 13 saves nothing: round 4 is dirty (6 cells grow after the round read them; round 1: 613,
  round 2: 2,524, round 3: 154), so the confirming round 5 is the first clean one. The early end only helps when the
  last round that grows the heap writes every cell before reading it.
* Without 11, javacc evaluates 55 % more instructions. Without 7, it does not finish round 2 within 1,800 s. Without
  5, javacc is 5–7 % faster at the same recall, so the cache across rounds does not pay for its read tracking on
  javacc; it stays the default until more projects are measured.
* Precision and recall are unchanged.
* Nondeterminism: the default runs of javacc differ in 8 true edges (`RChoice.CompressChoices` after pc 55). The
  iteration order depends on identity hash codes (e.g., of OPAL's `Method`), so the result of the cache across rounds
  depends on it: an order-dependent unsoundness that remains to be found.

### 2026-12-09 20:27 and 21:09 UTC: `topmost` against `innermost`

Commits `bbd7d465` (javacc) and `db296e3c` (proguard); `topmost` gained restarts and per-frame stability in
`52f9634d`. Switches: as listed per row (14 selects `topmost`); 5, 7 and 13 in every javacc row. 1,800 s, two runs at
a time.

javacc-8.1.0:

| Strategy, switches | Time | Rounds | P | R | TP | Edges |
|---|---|---|---|---|---|---|
| innermost, default (4,5,7,8,11,13) | 551–557 s | 5 | 0.593 | 0.954–0.955 | 7,570–7,578 | 12,761–12,769 |
| topmost, plain (5,7,13,14) | 490 s | 2 | 0.593 | 0.955 | 7,578 | 12,785 |
| topmost, + per-frame stability (4) | 452 s | 2 | 0.593 | 0.955 | 7,578 | 12,785 |
| topmost, + restarts (8,11) | 158 s | 2 | 0.600 | 0.953 | 7,563 | 12,606 |
| topmost, all (4,5,7,8,11,13,14) | 153 s | 2 | 0.600 | 0.953 | 7,563 | 12,606 |

proguard-7.9.1 (every run still in round 1):

| Strategy, switches | Outcome | P | R | Edges |
|---|---|---|---|---|
| innermost, default | Timeout, 87.2 M evaluated | 0.395 | 0.268 | 14,250 |
| topmost, all | Timeout, 51.4 M evaluated | 0.395 | 0.094 | 4,991 |
| topmost, plain | out of memory after 6 min (4 GB) and 11 min (8 GB) | | | |
| topmost, + per-frame stability | out of memory after 6 min (4 GB) | | | |

* `topmost` needs 2 rounds on javacc, `innermost` 5: a `topmost` round ends only when the whole program has converged
  in the round's heap. Restarts make `topmost` 3× faster; with all switches it is 3.6× faster than `innermost`.
* With restarts, `topmost` finds 179 fewer edges on javacc, among them 15 true ones in
  `org.javacc.utils.TemplateBuilder`: a restarted run of `process` stores unstable entries for `processIf` that
  contain the recurrent call answered with ⊥, and the joined run reads them instead of analyzing `processIf` again.
  `innermost` repeats the frame of `processIf`, so the stale entries are replaced. Two fixes were tried and reverted:
  outdating the unstable entries of the abandoned run that depend on the restarted frame or above (the 15 edges stay
  missing), and also outdating every unstable entry that contains an outdated one (the edges are found, but javacc
  does not finish within 1,800 s with either strategy).
* On proguard, `topmost` is worse: without restarts it runs out of memory, and with restarts it evaluates 41 % fewer
  instructions than `innermost` and reaches a third of its recall, because each iteration repeats the run from the
  bottom call. `innermost` stays the default.

### 2026-12-09 22:35 UTC: `StackedFrames` against `StackedStates`

Commit `685c89b0`. Switches: as listed per row (15 selected `StackedFrames`; removed in `a1e9bf30`). javacc-8.1.0,
1,800 s, two runs at a time.

* Changes since the previous run: precision and recall are now computed with JCG's code (`jcg.QualitasPrecisionRecall`,
  commit `0ef3deb7`; the ground truth has 7,834 edges), so they are not directly comparable with the earlier rows.
  `StackedStates` records the dependencies of unstable entries as sets of active frames (`6c365792`). The running
  time of the default dropped from about 550 s to 66 s; the documentation does not attribute this drop to a specific
  commit.

| Stack, strategy, switches | Outcome | P | R | TP | Edges |
|---|---|---|---|---|---|
| StackedFrames, innermost (7,13,15) | Timeout in round 1 | 0.454 | 0.051 | 399 | 878 |
| StackedFrames, topmost (7,13,14,15) | Timeout in round 1 | 0.454 | 0.051 | 399 | 878 |
| StackedStates, innermost (default 4,5,7,8,11,13) | Completed (5), 66 s | 0.589 | 0.973 | 7,623 | 12,932 |
| StackedStates, topmost (4,5,7,8,11,13,14) | Completed (6), 114 s | 0.587 | 0.951 | 7,448 | 12,692 |

* With `StackedFrames`, the analysis reaches 16,151 distinct instructions in 30 minutes; with `StackedStates`, 89,902.
  Methods with loops and recursion (`JavaCharStream.UpdateLineColumn`, `FillBuff`,
  `JavaCCParserTokenManager.jjMoveNfa_0`) appear as 60 to 128 nested instances of the same frame: a call whose
  in-state the in-cache of its frame does not cover widens the in-cache and pushes a new instance, so the recursion is
  not cut off, and all instances share one out-cache entry, so growth in one makes the others unstable.
  `UpdateLineColumn` was entered 31 million times.

### 2026-12-09 23:02 UTC: removing the callers of removed cache entries between rounds

Commit `aa31e82f`. Switches: as listed per row. javacc-8.1.0, 1,800 s, two runs at a time, JCG evaluation.

* Changes: with switch 5, the call graph logs edges per cache entry, and at the end of a round `invalidateReads`
  removes the entries that are unstable or read a changed heap value, with their logs. A kept stable entry is reused
  without recomputation; if its computation went through a removed entry, no later round reaches the removed node
  again, and its edges were lost (126 missing edges with `innermost`). `StackedStates` now records, per node and
  in-state, the nodes and in-states its computations called, and `invalidateReads` removes every entry that can reach
  a removed entry.

| Strategy (switches) | Before: outcome | P | R | TP | After: outcome | P | R | TP |
|---|---|---|---|---|---|---|---|---|
| innermost (4,5,7,8,11,13) | Completed (5), 66 s | 0.589 | 0.973 | 7,623 | Completed (5), 96 s | 0.589 | 0.973 | 7,625 |
| topmost (4,5,7,8,11,13,14) | Completed (6), 114 s | 0.587 | 0.951 | 7,448 | Completed (4), 161 s | 0.589 | 0.973 | 7,625 |

* The edges of all rounds are now contained in the final call graph for both strategies, and `topmost` and
  `innermost` compute the same call graph (12,935 edges).
* The fix costs time: more entries are removed and recomputed in the next round (+45 % for `innermost`, +41 % for
  `topmost`).

### 2026-12-10 11:04 UTC: the JDKs of JCG's Docker image

Commit `2e99c063`. Switches: default 4, 5, 6, 7, 8, 11, 13 (6 became a default at 10:27).

* Changes: the dynamic call graphs were recorded with Temurin 8u342-b07 and 25.0.3+9 with line numbers set to pc + 1,
  while all runs above analyzed the JDKs of Ubuntu, of other versions and with their original line numbers.
  `prepareQualitasJdks` installs the same JDKs as JCG's image, and `JDK8_HOME` and `JDK25_HOME` default to them. The
  line numbers of the dynamic call graphs of six projects were also set to pc + 1 (`dbced068`).
* No results with these JDKs are documented yet.

### 2026-12-14 07:10 UTC: redundant computations of the fixpoint

Commit `5634974`. Switches: default 4, 5, 6, 7, 8, 11, 13. 600 s per project, three at a time on 4 cores (4.5 GB each;
commons-collections alone with 11 GB), with `STURDY_REDUNDANCY=1`. JDKs of JCG's image.

**Question.** How much work repeats an earlier analysis of the same method (or loop head) although none of its
inputs changed?

**Method** (`fix.RedundancyTracker`, hooked into `StackedStates` and `ReadTracker`). A *computation* is one analysis
of a fixpoint node (a method entry or loop head, from `push` returning `Continue` to its `pop`). Its fingerprint is a
multiset hash of its inputs, including those of its nested computations:

* its node and in-state;
* every heap cell it reads, with the cell's *version*, a counter that increases whenever the cell grows;
* every value it reads from the class tables of switch 7, which every round rebuilds (hashed by value);
* every result it takes from the cache or from a recurrent call (hash of the result and out-state, or "no result").

A computation is *redundant* if an earlier, complete computation of the same node and in-state had the same
fingerprint: the analysis is deterministic, so it repeats that computation instruction by instruction. Work is
counted in evaluated instructions (`eval`), each attributed to the innermost active computation, so nested
computations are not counted twice. Computations that a restart abandons are counted separately (*abandoned*).
Check: of 708,408 redundant computations, 103 (0.015 %) produced a different result than the computation they
repeat. Correction (later on 2026-12-14): the fingerprint of this run had two flaws, so it overstates the redundancy
somewhat. It combined the in- and out-state of reused entries with xor, which cancel out for loop heads whose out-state
is their in-state, and it left out the in-states of nested computations, which depend on the active frames through
stack widening. With both fixed, javacc-8.1.0 and xerces-2.12.2 have no mismatches with all nodes tracked.

Overhead: javacc-8.1.0 takes 95 s with the tracker and 73 s without (same 13,238 edges). Projects that time out
therefore get less far than without it.

| Project | Status | Computations | Redundant | Instructions | Redundant instr. | Abandoned instr. | Method entries: redundant | Mismatches |
|---|---|---|---|---|---|---|---|---|
| antlr-4.13.2 | Timeout(2) | 36,116 | 10.5 % | 446,160 | 9.4 % | 2.4 % | 3.3 % | 0 |
| axion-1.0-M2 | Completed(6) | 121,384 | 58.9 % | 1,195,601 | 58.0 % | 0.9 % | 59.8 % | 5 |
| batik-1.19 | Timeout(1) | 220,141 | 27.3 % | 3,290,514 | 35.6 % | 5.2 % | 15.1 % | 0 |
| batik-1.7 | Timeout(2) | 255,516 | 21.7 % | 2,686,003 | 24.1 % | 2.3 % | 20.8 % | 2 |
| checkstyle-14.3.0 | Timeout(1) | 204,210 | 14.9 % | 2,140,574 | 14.8 % | 6.1 % | 12.8 % | 4 |
| commons-collections-4.6.0 | Timeout(1) | 71,480 | 1.9 % | 617,134 | 2.4 % | 1.2 % | 0.0 % | 0 |
| freemind-1.0.1 | Completed(4) | 3,916 | 12.2 % | 46,605 | 10.3 % | 3.0 % | 5.7 % | 0 |
| hsqldb-2.0.0 | Timeout(1) | 172,720 | 15.0 % | 1,761,924 | 15.0 % | 4.8 % | 8.9 % | 0 |
| hsqldb-2.7.4 | Timeout(1) | 286,454 | 12.3 % | 2,542,393 | 9.0 % | 4.1 % | 3.0 % | 0 |
| htmlunit-5.5.0 | Timeout(1) | 5,538 | 0.5 % | 64,758 | 0.1 % | 2.7 % | 0.0 % | 0 |
| jasml-0.10 | Completed(3) | 7,929 | 21.9 % | 116,096 | 17.7 % | 4.6 % | 4.8 % | 1 |
| javacc-5.0 | Completed(10) | 75,085 | 32.8 % | 794,038 | 31.6 % | 2.9 % | 26.9 % | 7 |
| javacc-8.1.0 | Completed(6) | 97,443 | 41.1 % | 952,302 | 33.0 % | 2.7 % | 29.6 % | 11 |
| jgrapht-1.5.3 | Timeout(1) | 46,279 | 6.3 % | 555,657 | 5.9 % | 8.3 % | 3.6 % | 4 |
| log4j-2.26.1 | Timeout(2) | 251,400 | 14.5 % | 2,739,293 | 12.1 % | 12.2 % | 12.2 % | 8 |
| lucene-10.4.0 | Crashed (array operation on non-arrays; also without the tracker) | 177,219 | 6.6 % | 1,945,170 | 6.1 % | 3.5 % | 1.8 % | 2 |
| proguard-4.9 | Timeout(1) | 216,495 | 31.2 % | 2,196,258 | 33.6 % | 2.4 % | 32.0 % | 8 |
| proguard-7.9.1 | Timeout(1) | 173,749 | 36.0 % | 1,703,264 | 38.2 % | 2.0 % | 42.4 % | 27 |
| xerces-2.10.0 | Completed(5) | 31,154 | 8.6 % | 393,065 | 7.4 % | 2.2 % | 4.9 % | 2 |
| xerces-2.12.2 | Completed(9) | 408,540 | 42.6 % | 5,050,019 | 43.7 % | 1.7 % | 34.5 % | 22 |
| **pooled** | | 2,862,768 | 24.7 % | 31,236,828 | 25.9 % | 4.1 % | 22.6 % | 103 of 708,408 |

*Computations* counts the complete computations; *Redundant instr.* and *Abandoned instr.* are shares of all
evaluated instructions; *Method entries* is the share of redundant computations of method entries (pc 0) only.

Why the node was analyzed again (pooled over all projects; *first* is the first computation of a node with an
in-state):

| Reason | Computations | Redundant | Instructions | Redundant instructions | Share of all redundant instructions |
|---|---|---|---|---|---|
| entry outdated (its cache entry was outdated because an enclosing recursive cycle iterated) | 1,192,249 | 666,806 (56 %) | 13,478,489 | 7,481,916 (56 %) | 92.6 % |
| first | 1,461,723 | 0 | 13,374,595 | 0 | 0.0 % |
| iterate (the node itself is iterated because its result grew) | 123,284 | 8,007 (6 %) | 1,889,192 | 127,926 (7 %) | 1.6 % |
| removed between rounds: read a changed cell | 85,502 | 33,591 (39 %) | 1,226,059 | 467,859 (38 %) | 5.8 % |
| removed between rounds: called a removed entry | 6 | 4 | 77 | 57 | 0.0 % |
| removed between rounds: unstable | 4 | 0 | 38 | 0 | 0.0 % |

Of the redundant instructions behind an outdated entry, 78 % repeat a computation of the same round and 22 % one of an
earlier round.

* **A quarter of the work is redundant**: 25.9 % of all evaluated instructions (24.7 % of the computations), and up to
  58 % (axion), 44 % (xerces-2.12.2) and 38 % (proguard-7.9.1). Another 4.1 % is abandoned by restarts.
* **The cause is the invalidation within a round, not the heap.** 93 % of the redundant instructions are
  recomputations of cache entries that `invalidateCache` outdated when an enclosing recursive cycle iterated: the
  iteration outdates every unstable entry that depends on the head, transitively, although more than half of them read
  nothing that changed (their heap cells, table values and callee results are the same). Invalidating an entry only if
  one of its inputs changed (e.g., comparing the versions of its reads and the results of its callees with the current
  ones) would avoid this work.
* **Late rounds are almost entirely redundant.** In xerces-2.12.2, rounds 5 to 9 are 84 % to 99 % redundant (by
  instructions); in axion, round 5 is 99 % redundant; in javacc-8.1.0, rounds 4 to 6 are 72 % to 76 % redundant. These
  rounds grow only a few cells, but the outdated entries are recomputed with the same inputs.
* **Removal between rounds is too coarse for 39 % of the entries it removes.** `invalidateReads` removes an entry if it
  read a cell whose value differs between the start and the end of the round; if the cell grew before the entry's
  last computation read it, the next round repeats that computation. Comparing the versions that the entry read with
  the versions at the end of the round would keep these entries (5.8 % of the redundant instructions).
* Iterating a node because its own result grew is rarely redundant (6 %), and removing the callers of removed entries
  and unstable entries hardly occurs.
* The methods with the most redundant work are recursive-descent parsers and visitors (e.g., `JavaCCParser.ForStatement`,
  `IndexJoinedRowIterator.setNextRow` in axion, `PartialEvaluator.evaluateSingleInstructionBlock` in proguard); the
  per-method numbers are in `<p>.redundancy.tsv`.

### 2026-12-14 16:00 UTC: reviving outdated cache entries (switch 16)

Commit `3b3e93a` (with the element-type filter of array loads, which fixes the crash of lucene). Switches: default
4, 5, 6, 7, 8, 11, 13 against the default plus 16. 600 s per project; both configurations of a project ran at the same
time, two projects at a time on 4 cores (3.5 GB each); commons-collections ran alone (11 GB), one configuration
after the other.

**Change.** Switch 16 (`StackedStates.revive`, see `JAVA_ANALYSIS.md`): a requested outdated cache entry is used
again if a computation now would observe the same inputs (the cells it read have the same versions, and its callees
give the same answers), instead of being recomputed.

**Redundant method computations** (javacc-8.1.0, `STURDY_REDUNDANCY=1`, method entries only):

| | Method computations | Redundant | Redundant because the entry was outdated in the same round |
|---|---|---|---|
| default | 17,057 | 5,060 | 2,394 |
| default + 16 | 12,926 | 1,696 | 3 |

The redundant computations that remain repeat computations of earlier rounds (non-stable entries are removed between
rounds, so they cannot be revived).

**Completed projects:**

| Project | Rounds | Time, default | Time, + 16 | Call graph |
|---|---|---|---|---|
| axion-1.0-M2 | 6 | 59 s | 38 s | identical |
| freemind-1.0.1 | 4 | 10 s | 10 s | identical |
| jasml-0.10 | 3 | 13 s | 12 s | identical |
| javacc-5.0 | 10 | 31 s | 27 s | identical |
| javacc-8.1.0 | 6 | 91 s | 85 s | identical |
| xerces-2.10.0 | 5 | 25 s | 27 s | identical |
| xerces-2.12.2 | 7 | 522 s | 300 s | 10 `<clinit>` edges differ |
| **total** | | **751 s** | **499 s** | |

* Switch 16 saves a third of the running time of the completed projects (751 s to 499 s), most on xerces-2.12.2
  (−43 %) and axion (−36 %), and computes the same call graphs. In xerces-2.12.2, only the sites that trigger static
  initializers differ: with switch 7 a class is initialized once per round, at the site that reaches it first, which
  depends on the order of evaluation. Precision and recall of all completed projects are unchanged.
* The 13 projects that time out reach the same round in both configurations, except log4j (round 2 instead of 1 with
  16; recall 0.431 to 0.573). Their call graphs differ with how far the analysis got in 600 s, in both directions
  (batik-1.7: recall 0.814 to 0.716; proguard-7.9.1: 0.244 to 0.289).
* lucene no longer crashes (`Timeout(1)`, recall 0.640 in both configurations).

### 2026-12-14 21:30 UTC: reusing cache entries across rounds (switches 17 and 18)

Commit `7140e41`. Switches: default 4, 5, 6, 7, 8, 11, 13 plus 16 against plus 16 and 17, 18, or both. The seven
projects that complete; 600 s per project, two configurations at a time on 4 cores (5 GB each).

**Changes** (`StackedStates`, see `JAVA_ANALYSIS.md`):

* Switch 17: the entries that `invalidateReads` removes between rounds are kept as outdated tombstones and revived like
  the outdated entries of 16 when a later round requests them (cache entries now also record the class-table values
  they read, which are compared with the current values).
* Switch 18: `invalidateReads` keeps a stable entry that read a changed cell if its direct reads still have their
  current versions and values and its callees are unchanged.
* Also: a revived entry that depends on no active frame is stable (before, it stayed unstable and was removed at the
  end of the round, with its callers). This does not change 16 measurably.

**A soundness problem, and its fix.** The first version of 17 + 18 lost the edges of
`AxionSequencesMetaTableUpdater.<clinit>` in axion (4 rounds instead of 6). An entry replays the class-table writes of
*all* its computations when it is reused (`ReadTracker.reuse`; they accumulate over its iterations). An earlier
iteration had initialized the class, but its latest computation did not call the static initializer. Reused in a later
round, the entry marked the class as initialized, and nothing computed the initializer again; its tombstone was dropped
at the end, with its edges. Without 17/18, such an entry is removed because its transitive reads include the cells the
initializer read. Entries that write to the class tables are now never revived across rounds or kept as current.
(Writes to these tables are frequent; e.g. the class-initialization state is also written by methods that only read it,
in the `MaybeUninitialized` case, so a check per written key was not reliable.)

**Redundant method computations** (javacc-8.1.0, `STURDY_REDUNDANCY=1`, method entries only):

| | Method computations | Redundant | Redundant, repeating an earlier round |
|---|---|---|---|
| + 16 | 12,940 | 1,694 | 1,691 |
| + 16, 17 | 12,493 | 1,465 | 1,462 |
| + 16, 18 | 13,983 | 1,395 | 1,392 |
| + 16, 17, 18 | 13,833 | 1,417 | 1,414 |

Why revivals of tombstones fail (javacc-8.1.0, 16 + 17, `STURDY_REVIVE_DEBUG=1`): a cell it read grew (953), a callee
was computed again with a different out-state or result, or is gone. Most entries that read a changed cell read it
before it grew, so their recorded versions are outdated, and a computation in the next round does observe different
inputs; it just computes the same result. Note that the redundancy tracker matches a computation against *any*
earlier computation of the same node and in-state, while a revival compares it with the latest one only.

Switch 18 removes redundant computations but adds more computations: the kept entries change the order of
evaluation, and more entries are outdated within the rounds (2,438 to 3,175) and removed between them (1,245 to
1,450, plus 273 callers of removed entries).

**Time** (completed projects; each pair of configurations ran at the same time):

| Project | + 16 | + 16, 17 | + 16, 18 | + 16, 17, 18 |
|---|---|---|---|---|
| jasml-0.10 | 10 s | 11 s | 11 s | 10 s |
| freemind-1.0.1 | 6 s | 6 s | 7 s | 8 s |
| javacc-5.0 | 28 s | 26 s | 33 s | 30 s |
| xerces-2.10.0 | 19 s | 19 s | 21 s | 21 s |
| axion-1.0-M2 | 33 s | 39 s | 38 s | 46 s |
| javacc-8.1.0 | 109 s | 105 s | 96 s | 95 s |
| xerces-2.12.2 | 352 s | 341 s | 298 s | 292 s |
| **total** | **557 s** | **547 s** | **504 s** | **502 s** |

The same configuration varies by about 15 % between runs (+ 16 on xerces-2.12.2: 300 s, 352 s, 348 s). A second pair
of + 16 against + 16, 17, 18: javacc-8.1.0 95 s against 93 s, xerces-2.12.2 348 s against 309 s (−11 %).

* No configuration misses an edge of the default configuration, except at the sites that trigger static
  initializers (which depend on the order of evaluation, as before). A few configurations have up to 3 more edges
  (e.g. `StringBuffer.charAt` resolved to `AbstractStringBuilder.charAt` in `XSSimpleTypeDecl.normalize`): edges of
  in-states that the order of evaluation leaves in the cache, also with 16 alone in some runs.
* The number of rounds changes with 18 (jasml 3 to 4, freemind 4 to 5, xerces-2.12.2 7 to 8): reused results of
  earlier rounds that read cells that grew before the reuse make a round dirty (switch 13), so it needs a confirming
  round.
* Conclusion: reusing entries across rounds saves at most about 10 % on the largest completed project and nothing on
  the others, so 17 and 18 stay off. Not determined: how many of the remaining redundant computations (about 1,400 on
  javacc-8.1.0) match an older computation of the node rather than its latest one, which a revival cannot see.

### 2026-12-14 15:11 UTC: 60 minutes per project

Commit `3848276`. Switches: default 4, 5, 6, 7, 8, 11, 13. 3,600 s per project (`CG_TIMEOUT=3600`), with the JDKs of
JCG's Docker image (the first results with them, see 2026-12-10). Three projects at a time on 4 cores with 4 GB
each; commons-collections ran alone with 11 GB. Precision and recall are JCG's (`jcg.QualitasPrecisionRecall`, scope
`compare_package`); P, R, |A|, |G| and TP are those of the edges with the line numbers of their call sites, *P/R
methods* those of the reachable methods. *Time* is the time of the analysis, without loading the classes.

| Project | Java | Status (rounds) | Time | P | R | \|A\| | \|G\| | TP | P methods | R methods |
|---|---|---|---|---|---|---|---|---|---|---|
| antlr-4.13.2 | 25 | Timeout (2) | 3,660 s | 0.638 | 0.142 | 3,609 | 16,207 | 2,301 | 0.846 | 0.069 |
| axion-1.0-M2 | 8 | Completed (6) | 30 s | 0.523 | 0.759 | 7,283 | 5,021 | 3,812 | 0.809 | 0.790 |
| batik-1.19 | 25 | out of memory after 42 min | | | | | | | | |
| batik-1.7 | 8 | Completed (7) | 1,817 s | 0.399 | 0.820 | 39,987 | 19,466 | 15,963 | 0.575 | 0.871 |
| checkstyle-14.3.0 | 25 | out of memory after 54 min | | | | | | | | |
| commons-collections-4.6.0 | 25 | Timeout (1) | 3,600 s | 0.657 | 0.220 | 27,569 | 82,457 | 18,126 | 0.919 | 0.258 |
| freemind-1.0.1 | 8 | Completed (4) | 6 s | 0.721 | 0.083 | 2,398 | 20,872 | 1,730 | 0.856 | 0.082 |
| hsqldb-2.0.0 | 8 | out of memory after 58 min | | | | | | | | |
| hsqldb-2.7.4 | 25 | Timeout (1) | 3,601 s | 0.408 | 0.800 | 45,268 | 23,085 | 18,469 | 0.718 | 0.814 |
| htmlunit-5.5.0 | 25 | Timeout (1) | 3,600 s | 0.389 | 0.238 | 21,893 | 35,774 | 8,515 | 0.461 | 0.200 |
| jasml-0.10 | 8 | Completed (3) | 9 s | 0.740 | 0.960 | 2,829 | 2,180 | 2,093 | 0.901 | 1.000 |
| javacc-5.0 | 8 | Completed (10) | 22 s | 0.644 | 0.981 | 12,644 | 8,295 | 8,137 | 0.731 | 1.000 |
| javacc-8.1.0 | 25 | Completed (6) | 37 s | 0.587 | 0.974 | 12,991 | 7,834 | 7,631 | 0.677 | 1.000 |
| jgrapht-1.5.3 | 25 | Timeout (1) | 3,600 s | 0.376 | 0.692 | 29,687 | 16,116 | 11,148 | 0.805 | 0.863 |
| log4j-2.26.1 | 25 | Timeout (11), out of memory writing the call graph | 3,602 s | | | | | | | |
| lucene-10.4.0 | 25 | Timeout (5) | 3,603 s | 0.067 | 0.869 | 104,684 | 8,011 | 6,963 | 0.100 | 0.980 |
| proguard-4.9 | 8 | Completed (7) | 1,366 s | 0.540 | 0.997 | 22,174 | 12,011 | 11,974 | 0.643 | 1.000 |
| proguard-7.9.1 | 25 | out of memory after 29 min | | | | | | | | |
| xerces-2.10.0 | 8 | Completed (5) | 15 s | 0.189 | 0.186 | 4,858 | 4,927 | 917 | 0.258 | 0.218 |
| xerces-2.12.2 | 25 | Completed (7) | 159 s | 0.200 | 0.986 | 24,550 | 4,981 | 4,910 | 0.261 | 0.989 |

* With 60 minutes, batik-1.7 (30 min) and proguard-4.9 (23 min) complete, which time out with 600 s; nine projects
  complete in all. The other completed projects need at most 159 s.
* The completed projects jasml, javacc-5.0, javacc-8.1.0, xerces-2.12.2 and proguard-4.9 reach a recall of
  0.96–0.997. freemind and xerces-2.10.0 complete within seconds with a recall of 0.08 and 0.19: the analysis does
  not reach most of their code, independently of the time.
* Precision is low on lucene (0.067, 104,684 analysis edges against 8,011 of the ground truth) and xerces-2.12.2
  (0.200), and about 0.4 on batik-1.7, hsqldb-2.7.4, htmlunit and jgrapht.
* antlr (round 2), htmlunit and commons-collections (round 1) still time out with a recall of 0.14–0.24.
* 4 GB are not enough for runs of 60 minutes: five projects ran out of memory, four during the analysis and log4j
  while it converted its call graph after the timeout in round 11. A rerun of these with 7 GB was interrupted
  (the machine was restarted), so they have no results.

### 2026-12-15 05:50 UTC: why the completed projects miss edges at the false-negative boundary

The diagnostics of the origins of the receivers and of the unmodeled methods (`QualitasDiagnosis`, `<p>.unmodeled.tsv`;
the analysis is that of `3848276`), for the nine projects that complete with 60 minutes (see the results of 2026-12-14 15:11). The call graphs are
those of that run; the nine projects were analyzed again for `<p>.unmodeled.tsv` with the same rounds and the same
edges (except 3 edges to `AbstractStringBuilder.charAt` in xerces-2.12.2, which depend on the order of evaluation, see
2026-12-14 21:30). `QualitasPrecisionRecall --false-negative-closure-size` and
`QualitasDiagnosis` (scope `compare_package`). An edge at the boundary is a false negative (with the line number of
its call site) whose caller is a true-positive method; *closure* is the sum, over the call sites, of the largest
transitive closure of false negatives behind the site (an upper bound, since closures overlap), i.e., how many missed
edges the site hides.

| Project | Edges | Views | Unknown receiver | Other targets | Null receiver | Not reached | Caller not analyzed | Non-invoke |
|---|---|---|---|---|---|---|---|---|
| axion-1.0-M2 | 413 | 91 | 218 | 89 | 0 | 0 | 3 | 12 |
| batik-1.7 | 1,184 | 105 | 817 | 205 | 13 | 41 | 2 | 1 |
| freemind-1.0.1 | 217 | 26 | 52 | 35 | 11 | 78 | 15 | 0 |
| jasml-0.10 | 85 | 0 | 84 | 0 | 0 | 0 | 0 | 1 |
| javacc-5.0 | 153 | 153 | 0 | 0 | 0 | 0 | 0 | 0 |
| javacc-8.1.0 | 191 | 189 | 0 | 2 | 0 | 0 | 0 | 0 |
| proguard-4.9 | 11 | 10 | 0 | 0 | 0 | 0 | 0 | 1 |
| xerces-2.10.0 | 29 | 0 | 25 | 4 | 0 | 0 | 0 | 0 |
| xerces-2.12.2 | 30 | 20 | 0 | 10 | 0 | 0 | 0 | 0 |
| **total** | **2,313** | **594** | **1,196** | **345** | **24** | **119** | **20** | **15** |

**Causes**, with the number of edges and the closure behind them:

1. **Calls on model objects (views) of JDK collections** (594 edges, 26 %, closure 0): the receiver is a model object
   of a JDK collection, map or iterator (e.g. the iterator of an `ArrayList`). The analysis evaluates the call with the
   model and records an edge to the abstract interface method, which `JcgCallGraph` drops; JCG records an edge to the
   JDK class (`ArrayList$Itr.hasNext`, `TreeMap$ValueIterator.next`, ...). No method of the program is behind these
   edges. They are all that javacc-5.0, javacc-8.1.0 and proguard-4.9 miss (besides one edge at a non-invoke
   instruction), and most of xerces-2.12.2. Recording the edge to the class of the modeled object (e.g. the JDK class
   that the model stands for) would remove them.
2. **Unknown receiver** (1,196 edges, 52 %, closure 19,741): the analysis evaluates the site, but the receiver is (also)
   unknown, so it calls nothing there. The root origins of the receivers (the primary root per edge, in this order):
   * a JDK method without a model or summary: 498 edges, closure 4,003. Mostly Java 2D in batik
     (`BufferedImage.createGraphics` 195 edges, `AffineTransform.createTransformedShape` 90,
     `AttributedString.getIterator` 70, `RectangularShape.clone` 48, `RenderContext.getAreaOfInterest`,
     `Font.createGlyphVector`/`getLineMetrics`, `GlyphMetrics.getBounds2D`), and `AccessController.doPrivileged` (25
     edges in xerces-2.10.0: its `ObjectFactory` loads the parser configuration with the class loader that a
     privileged action returns, and the analysis neither calls the action nor knows its result);
   * reflection and class loading with names that the analysis does not know: 349 edges, closure 1,051.
     `Class.forName` (333) of class names from configuration files or system properties, followed by
     `newInstance`: the data types and indices of axion (from `axiondb.properties`) and commons-logging's
     `LogFactory` in axion, the modes of freemind; `DocumentBuilderFactory.newInstance` in jasml (the JAXP lookup
     returns an unknown factory, so the parsed DOM is unknown; for most of jasml's 84 edges the walk ends in the loop
     over the child nodes and counts as not determined);
   * an element of a JDK collection whose contents are unknown (after an unmodeled method got the collection, or
     elements of unknown origin were added): 56 edges, closure 7,022. In freemind, the modes map of `Controller`
     (`Map.get`), filled with the modes that `ModesCreator` creates by reflection; its two sites
     (`Controller.createNewMode`, `FreeMind.loadMaps`) hide about 6,700 edges each, most of freemind;
   * other models that return unknown objects (`Shape.getBounds2D`, `Shape.getPathIterator` on unknown shapes, ...),
     caught exceptions thrown by unanalyzed code, uninitialized static fields of JDK classes
     (`Collections.EMPTY_LIST`), parameters of callbacks that only the JDK calls: 70 edges;
   * not determined (the static walk ends in a cycle or finds no origin of unknown objects): 223 edges, closure 7,505,
     mostly batik's CSS values and AWT shapes.
3. **Other targets** (345 edges, closure 16,088): the analysis calls other targets at the site. In 251 edges the
   receiver is also unknown, so the missing class hides in the unknown part (causes as in 2.). In 86 edges (closure
   13,129) the receiver has objects only, but not of the missing class: the call is in an inherited method whose
   receiver (`this`) is, at runtime, an object that the program creates by reflection or through a service registry
   (axion's data types `BigDecimalType`, `LOBType`, ...; batik's extension bridges; freemind's plugins and
   `XMLElementAdapter`; xerces' `XML11Configuration`). In the analysis these objects are unknown, and the methods of
   unknown objects are not analyzed, so the inherited method is never analyzed with them as receiver.
4. **Receiver only null** (24) and **site not reached** (119 edges, closure 7,704): in freemind, no map module is
   opened in the analysis (it would be opened through the modes of 2.), so `Controller.afterMapModuleChange` calls
   `getView()` on a module that is always null (75 edges, closure 7,450), and the iterator over the map modules is
   empty. In batik, `StaticRenderer.<clinit>` calls `new RenderingHints(null)`; the models of the constructors of maps
   apply to `RenderingHints` (it implements `Map`), and `containerInitFromMap` throws a `NullPointerException` for a
   null map, which the constructor of `RenderingHints` accepts. The class is never initialized (23 edges at
   `new StaticRenderer` and the edges of its callers): a soundness bug of the models.
5. **Callers that the analysis never evaluates** (20) and **edges at non-invoke instructions** (15: JCG records edges at
   `checkcast`, `arraylength`, `bastore` and `idiv`, e.g. of class loading and exceptions of the JVM).

* Most of the recall that the completed projects miss is behind few call sites: the closures of the sites with an
  unknown receiver or a receiver of other classes are 35,829 edges in all (overlapping), against 594 edges of views
  without a closure.
* The JDK methods without a model that return unknown objects are listed in
  [`QualitasUnmodeledMethods.md`](QualitasUnmodeledMethods.md): 165 methods without a model or summary, and 218
  methods that the analysis only calls on unknown receivers.


### 2026-12-15 23:49 UTC: after the new JDK models, one project at a time with 12 GB

Commit `3f9b361` (the models of `67e62b1`, `e1b4063` and `3f9b361`, see below). Default switches, 3,600 s per
project (`CG_TIMEOUT=3600`), the JDKs of JCG's Docker image. The projects ran one at a time with `-Xmx12g` (80 % of
the 15 GB of the machine). Columns as in the results of 2026-12-14 15:11.

| Project | Java | Status (rounds) | Time | P | R | \|A\| | \|G\| | TP | P methods | R methods |
|---|---|---|---|---|---|---|---|---|---|---|
| antlr-4.13.2 | 25 | Timeout (2) | 3,660 s | 0.638 | 0.142 | 3,609 | 16,207 | 2,301 | 0.846 | 0.069 |
| axion-1.0-M2 | 8 | Completed (6) | 30 s | 0.391 | 0.954 | 12,246 | 5,021 | 4,788 | 0.749 | 0.999 |
| batik-1.19 | 25 | Completed (8) | 1,448 s | 0.383 | 0.917 | 48,122 | 20,114 | 18,454 | 0.579 | 0.953 |
| batik-1.7 | 8 | Completed (12) | 2,616 s | 0.404 | 0.920 | 44,335 | 19,466 | 17,901 | 0.578 | 0.953 |
| checkstyle-14.3.0 | 25 | Timeout (1) | 3,600 s | 0.366 | 0.092 | 3,975 | 15,886 | 1,455 | 0.565 | 0.309 |
| commons-collections-4.6.0 | 25 | Timeout (1) | 3,604 s | 0.648 | 0.186 | 23,660 | 82,457 | 15,330 | 0.913 | 0.204 |
| freemind-1.0.1 | 8 | Completed (9) | 251 s | 0.575 | 0.598 | 21,702 | 20,872 | 12,477 | 0.738 | 0.632 |
| hsqldb-2.0.0 | 8 | Completed (8) | 3,045 s | 0.454 | 0.976 | 42,774 | 19,904 | 19,428 | 0.716 | 0.994 |
| hsqldb-2.7.4 | 25 | Timeout (1) | 3,600 s | 0.400 | 0.866 | 49,928 | 23,085 | 19,986 | 0.697 | 0.865 |
| htmlunit-5.5.0 | 25 | Timeout (1) | 3,600 s | 0.379 | 0.240 | 22,659 | 35,774 | 8,586 | 0.462 | 0.201 |
| jasml-0.10 | 8 | Completed (3) | 6 s | 0.740 | 0.960 | 2,829 | 2,180 | 2,093 | 0.901 | 1.000 |
| javacc-5.0 | 8 | Completed (10) | 14 s | 0.646 | 0.997 | 12,796 | 8,295 | 8,268 | 0.731 | 1.000 |
| javacc-8.1.0 | 25 | Completed (6) | 26 s | 0.591 | 0.996 | 13,203 | 7,834 | 7,804 | 0.677 | 1.000 |
| jgrapht-1.5.3 | 25 | Timeout (1) | 3,600 s | 0.399 | 0.796 | 32,185 | 16,116 | 12,827 | 0.803 | 0.864 |
| log4j-2.26.1 | 25 | Timeout (52) | 3,600 s | 0.389 | 0.684 | 16,559 | 9,421 | 6,444 | 0.583 | 0.686 |
| lucene-10.4.0 | 25 | Completed (10) | 2,650 s | 0.067 | 0.899 | 107,406 | 8,011 | 7,198 | 0.100 | 0.980 |
| proguard-4.9 | 8 | Completed (6) | 805 s | 0.539 | 0.998 | 22,215 | 12,011 | 11,984 | 0.641 | 1.000 |
| proguard-7.9.1 | 25 | Completed (11) | 2,033 s | 0.388 | 0.984 | 51,071 | 20,158 | 19,830 | 0.498 | 0.990 |
| xerces-2.10.0 | 8 | Completed (7) | 135 s | 0.197 | 0.992 | 24,867 | 4,927 | 4,890 | 0.263 | 0.998 |
| xerces-2.12.2 | 25 | Completed (7) | 130 s | 0.198 | 0.992 | 25,001 | 4,981 | 4,943 | 0.262 | 0.998 |

**Compared with 2026-12-14 15:11** (same time limit; that run had 4 GB per project, three projects at a time, so some
of the difference in time and the five runs out of memory are due to the memory):

* 13 projects complete (9 before): batik-1.19, hsqldb-2.0.0, lucene and proguard-7.9.1 now complete within the hour;
  they ran out of memory or timed out before. Nothing runs out of memory with 12 GB.
* The recall of the completed projects rose: freemind 0.083 → 0.598, xerces-2.10.0 0.186 → 0.992, axion
  0.759 → 0.954, batik-1.7 0.820 → 0.920, javacc-5.0 0.981 → 0.997, javacc-8.1.0 0.974 → 0.996. jasml (0.960) is
  unchanged: its missing edges lead into the JDK's own XML parser behind `DocumentBuilderFactory.newInstance`
  (`com.sun.org.apache.xerces.internal`), whose DOM the analysis does not model.
* Precision fell where the analysis now reaches much more code: axion 0.523 → 0.391, freemind 0.721 → 0.575. On the
  other projects it changed by at most 0.025. Precision is lowest on lucene (0.067) and xerces (0.20).
* Seven projects still time out: antlr (round 2, same result as before), checkstyle (round 1, recall 0.09),
  commons-collections (round 1, recall 0.186, 0.220 before), htmlunit (round 1, 0.240), hsqldb-2.7.4 (0.866),
  jgrapht (0.796) and log4j (round 52, 0.684). log4j now has a call graph; with 4 GB it ran out of memory writing it.

**What changed in the analysis** (details in [`LIBRARY_MODELS.md`](../../../../../../LIBRARY_MODELS.md)):

1. Calls on the model objects of JDK collections are recorded as edges to the JDK's own classes (e.g.
   `ArrayList$Itr.hasNext` for the iterator of an `ArrayList`), cause 1 of 2026-12-15 05:50.
2. Models for the unmodeled JDK methods of [`QualitasUnmodeledMethods.md`](QualitasUnmodeledMethods.md) (Java 2D,
   `AccessController.doPrivileged`, `ClassLoader.loadClass`, resources and `Properties.load` of resources,
   `StringTokenizer`, ...), and the results of the other unmodeled methods are objects of the class that their
   bytecode allocates (`LibraryAllocations`) instead of unknown objects.
3. The fields of JDK objects that the program sets with setters and reads with getters, the listeners that the program
   registers with Swing and AWT (called as alternatives at the registration), the context and system class loaders,
   the factories of registries (`Logger.getLogger`, `Calendar.getInstance`, `KeyStroke.getKeyStroke`, ...), the
   final static fields of JDK classes, and `Properties.getProperty` per key.
4. The fix of `new RenderingHints(null)` (cause 4 of 2026-12-15 05:50; batik's `StaticRenderer`).

### 2026-12-17 06:39 UTC: 1-object sensitivity without heap context

Commit `bf10f4a`, `STURDY_OBJ_SENS=1,0`: an invocation of an instance method is analyzed in the context of the
allocation site of its receiver (1-object sensitivity), and allocations get no heap context (the option of
`8472219`/`1ec1d01`, see `AbstractInterpreter.ObjectSensitivity`). Otherwise as on 2026-12-15 23:49: default
switches, 3,600 s per project, one project at a time with `-Xmx12g`. Two container restarts interrupted hsqldb-2.0.0,
which then ran again from the start. The four projects without a call graph have no precision and recall; their time
is from the progress log.

| Project | Java | Status (rounds) | Time | P | R | \|A\| | \|G\| | TP | P methods | R methods |
|---|---|---|---|---|---|---|---|---|---|---|
| antlr-4.13.2 | 25 | Timeout (2) | 3,660 s | 0.687 | 0.163 | 3,841 | 16,207 | 2,637 | 0.878 | 0.077 |
| axion-1.0-M2 | 8 | Completed (5) | 26 s | 0.395 | 0.954 | 12,118 | 5,021 | 4,788 | 0.754 | 0.999 |
| batik-1.19 | 25 | Timeout (3) | 3,602 s | 0.417 | 0.909 | 43,853 | 20,114 | 18,282 | 0.605 | 0.950 |
| batik-1.7 | 8 | Timeout (3), out of memory writing the call graph | 3,600 s | | | | 19,466 | | | |
| checkstyle-14.3.0 | 25 | Timeout (1) | 3,600 s | 0.492 | 0.323 | 10,414 | 15,886 | 5,125 | 0.643 | 0.577 |
| commons-collections-4.6.0 | 25 | Timeout (2) | 3,600 s | 0.769 | 0.963 | 103,328 | 82,457 | 79,436 | 0.929 | 0.969 |
| freemind-1.0.1 | 8 | Completed (9) | 522 s | 0.578 | 0.597 | 21,553 | 20,872 | 12,463 | 0.740 | 0.632 |
| hsqldb-2.0.0 | 8 | Timeout (1) | 3,600 s | 0.535 | 0.350 | 13,044 | 19,904 | 6,975 | 0.840 | 0.453 |
| hsqldb-2.7.4 | 25 | Out of memory (heap) | 2,260 s | | | | 23,085 | | | |
| htmlunit-5.5.0 | 25 | Timeout (1) | 3,600 s | 0.435 | 0.282 | 23,229 | 35,774 | 10,105 | 0.570 | 0.232 |
| jasml-0.10 | 8 | Completed (2) | 5 s | 0.749 | 0.960 | 2,795 | 2,180 | 2,093 | 0.901 | 1.000 |
| javacc-5.0 | 8 | Completed (10) | 15 s | 0.646 | 0.997 | 12,801 | 8,295 | 8,268 | 0.731 | 1.000 |
| javacc-8.1.0 | 25 | Completed (6) | 27 s | 0.591 | 0.996 | 13,203 | 7,834 | 7,804 | 0.677 | 1.000 |
| jgrapht-1.5.3 | 25 | Timeout (2) | 3,600 s | 0.377 | 0.877 | 37,431 | 16,116 | 14,126 | 0.795 | 0.928 |
| log4j-2.26.1 | 25 | Killed by the memory limit of the container | 3,060 s | | | | 9,421 | | | |
| lucene-10.4.0 | 25 | Timeout (5) | 3,602 s | 0.053 | 0.911 | 137,902 | 8,011 | 7,297 | 0.099 | 0.982 |
| proguard-4.9 | 8 | Completed (6) | 229 s | 0.545 | 0.998 | 21,995 | 12,011 | 11,984 | 0.644 | 1.000 |
| proguard-7.9.1 | 25 | Out of memory (heap) | 1,140 s | | | | 20,158 | | | |
| xerces-2.10.0 | 8 | Completed (11) | 517 s | 0.199 | 0.992 | 24,632 | 4,927 | 4,890 | 0.263 | 0.998 |
| xerces-2.12.2 | 25 | Completed (10) | 529 s | 0.200 | 0.992 | 24,774 | 4,981 | 4,943 | 0.262 | 0.998 |

An earlier run with the same option (commit `1ec1d01`, 2026-12-16) differed in three projects: lucene crashed after
545 s with `NotImplementedError` (the size of an untyped value at a `pop2`, see below), batik-1.19 ran out of memory,
and log4j completed (9 rounds, 3,430 s, P 0.434, R 0.631). In this run log4j's JVM reached a resident size of 14.0 GB
(12 GB heap and the rest of the JVM) and was killed by the memory limit of the container after 51 minutes. The other
projects had the same results up to small differences (hsqldb-2.0.0 R 0.323 → 0.350, htmlunit P 0.466 → 0.435).

**Compared with the context-insensitive analysis of 2026-12-15 23:49:**

* Recall rises on the projects that time out in both: commons-collections 0.186 → 0.963 (P 0.648 → 0.769, in round 2
  instead of round 1), checkstyle 0.092 → 0.323 (P 0.366 → 0.492), htmlunit 0.240 → 0.282 (P 0.379 → 0.435), jgrapht
  0.796 → 0.877 and antlr 0.142 → 0.163 (not analyzed per edge; presumably calls on receivers that are allocated
  at different sites, which the insensitive analysis merges).
* The analysis is more expensive on the large projects: 8 projects complete instead of 13. hsqldb-2.0.0 (completed
  in 3,045 s, R 0.976), lucene (2,650 s), batik-1.19 (1,448 s) and batik-1.7 time out; hsqldb-2.7.4 and proguard-7.9.1
  run out of the 12 GB of heap, and batik-1.7 runs out writing its call graph. hsqldb-2.0.0 stays in round 1
  (R 0.350).
* The projects that complete in both have nearly the same precision and recall (jasml P 0.740 → 0.749, proguard-4.9
  0.539 → 0.545, xerces 0.197 → 0.199, the recall unchanged): their imprecision is not due to merged receivers.
  freemind (251 → 522 s) and xerces (135 → 517 s) take longer, proguard-4.9 is faster (805 → 229 s).

**The fix of `bf10f4a`.** When all alternatives of a join throw, the operand stack joiner (`retainNone` of
`JoinableDecidableOperandStack`) restores the operand stack from before the join, e.g. with the receiver of an
invocation that only throws. The fixpoint stored this state as the output of the method's jump node and joined it with
the outputs of later iterations, whose operand stacks hold other values: in lucene the receiver `IndexWriter` with the
`long` that `IndexWriter.updateDocument` returns, which yields the untyped top value, whose size `pop2` needs. A jump
node whose computation throws now leaves the operand frame cleared, the canonical form of thrown states
(`leaveThrownState`). Object sensitivity makes such first iterations that only throw more frequent (a method's first
computation in a new context), but the bug does not depend on it.

### 2026-12-19 19:00 UTC: the call sites at the false-positive boundary

The call graphs of the context-insensitive run of 2026-12-15 23:49. The false-positive boundary holds the false-positive
edges whose caller is a true-positive method: the call sites where the analysis first goes wrong. Per call site
(caller and line), the number of boundary edges, and whether the ground truth has any edge from that site (executed).

| Project | Boundary edges | Top 10 sites | At sites not executed | Top executed site |
|---|---|---|---|---|
| lucene-10.4.0 | 25,069 | 75% | 25% | `MMapDirectory.lookupProvider:34` `MethodHandle.invoke` (13,003) |
| hsqldb-2.7.4 | 19,327 | 4% | 72% | `NumberType.convertToString:86` `Object.toString` (32) |
| jgrapht-1.5.3 | 17,006 | 2% | 18% | `Pair.equals:30` `Objects.equals` (32) |
| hsqldb-2.0.0 | 15,404 | 3% | 71% | `NumberType.convertToString:86` `Object.toString` (22) |
| batik-1.19 | 10,588 | 10% | 41% | `FontFace.getFontFamily:136` `Element.getLocalName` (102) |
| batik-1.7 | 9,788 | 10% | 42% | `FontFace.getFontFamily:136` `Node.getLocalName` (102) |
| proguard-7.9.1 | 8,893 | 9% | 52% | `AttributeVisitor.visitSourceFileAttribute:4` `visitAnyAttribute` (85) |
| commons-collections-4.6.0 | 7,557 | 4% | 19% | `AbstractMultiSet$AbstractEntry.toString:24` `String.format` (34) |
| htmlunit-5.5.0 | 5,438 | 54% | 55% | `MemberBox.invoke:68` `Method.invoke` (1,357) |
| proguard-4.9 | 4,537 | 7% | 55% | `SimplifiedVisitor.visitSourceFileAttribute:4` `visitAnyAttribute` (45) |
| freemind-1.0.1 | 3,956 | 12% | 63% | `FreeMindToolBar.add:27` `JToolBar.add` (97) |
| log4j-2.26.1 | 3,752 | 5% | 83% | `StatusData.getFormattedStatus:164` `Throwable.printStackTrace` (29) |
| javacc-8.1.0 | 3,627 | 3% | 91% | `RSequence.GenerateNfa:29` `GenerateNfa` (9) |
| axion-1.0-M2 | 3,600 | 6% | 67% | `StringType.convert:21` `String.valueOf` (21) |
| javacc-5.0 | 3,391 | 3% | 96% | `RSequence.GenerateNfa:28` `GenerateNfa` (9) |
| xerces-2.12.2 | 2,593 | 4% | 69% | `XMLDTDValidator.validateDTDattribute:303` `DatatypeValidator.validate` (9) |
| xerces-2.10.0 | 2,580 | 4% | 68% | `XMLDTDValidator.validateDTDattribute:303` `DatatypeValidator.validate` (9) |
| jasml-0.10 | 472 | 7% | 90% | `JavaClassParser.readMethod:41` `StringBuffer.append` (13) |
| checkstyle-14.3.0 | 432 | 68% | 36% | `PackageObjectFactory.createObject:35` `Constructor.newInstance` (247) |
| antlr-4.13.2 | 201 | 16% | 87% | `BaseRecognizer.match:69` `recoverFromMismatchedToken` (2) |

Only lucene, htmlunit and checkstyle concentrate their false positives at a few sites. In the other projects the top
10 sites carry 2–12%, and in most of them more than half of the boundary edges are at sites that the tests never
execute (exception handlers, error reporting, unused configurations), where any sound analysis has false positives.
The root causes of the largest sites:

1. **Method handles and reflection on unknown classes.** lucene `MMapDirectory.lookupProvider` (13,003 edges) and
   `VectorizationProvider.lookup` (1,941) call `MethodHandles.lookup().findClass("org.apache.lucene…Provider")`, then
   `findConstructor` and `invoke`. `Lookup.findClass` is not modeled; its unknown `Class` gives an unknown handle,
   which calls every compatible program method and constructor. `PosixNativeAccess.<clinit>` (1,877) invokes handles
   from `Linker.downcallHandle`, i.e. native functions, which call no Java code. `AttributeFactory$1.createInstance`
   (1,878) invokes a constructor handle of a `Class` argument that is partly unknown. Fix candidates: model
   `Lookup.findClass` like `Class.forName`, and model downcall handles as handles that call nothing.
2. **Reflection over many members.** htmlunit `MemberBox.invoke` (2 × 1,357): Rhino's `Method.invoke` receives the 1,693
   `Method` objects of all host classes plus unknown. checkstyle `PackageObjectFactory.createObject` (247):
   `Constructor.newInstance` on the constructors of all 247 module classes, whose names come from the configuration
   file. Both are faithful to the program; only a string or call-site-sensitive analysis could do better.
3. **Merged receivers of program calls.** batik `getLocalName` (≈ 100 each): the DOM nodes of a document (210–230
   element objects plus unknown) are merged. proguard `visitAnyAttribute`/`visitAnyClass` (80–85 each): the default
   methods of the visitor interfaces delegate to `this.visitAnyAttribute`, and `this` merges 350–512 visitors, because
   the analysis is context-insensitive. 1-object sensitivity (2026-12-17) removes this kind. Also javacc `GenerateNfa`
   (9–15 objects), xerces `DatatypeValidator.validate` (14 objects plus unknown), log4j `LifeCycle.stop` (22–35),
   hsqldb `Expression.resolveTypes` (315 objects plus unknown).
4. **Callbacks of library methods on `Object` arguments.** `Objects.equals`, `Object.equals/hashCode/toString`,
   `String.valueOf`, `String.format` and `StringBuilder/StringBuffer.append(Object)` call `equals`, `hashCode` or
   `toString` on every object that may flow into the argument. jgrapht `Pair.equals` (32): `Pair.of` allocates all
   pairs at one site, so `first` and `second` hold any value (273 objects plus unknown). Values that are partly
   unknown add the `equals` of every JDK value class (Boolean, Byte, …). hsqldb `NumberType.convertToString` (2,655
   objects plus unknown), commons-collections `String.format` in tests (28–34), axion `DataType.convert` (21, the
   parameter merges the values of all callers). Fix candidates: fewer unknown values (see the origins below), and call
   site or object sensitivity for factory methods such as `Pair.of`.
5. **Exceptions.** log4j `StatusData.getFormattedStatus` calls `printStackTrace` on a `Throwable` with 1,138 objects
   plus unknown; the same in javacc, jasml and xerces. Exceptions are merged across the program.
6. **Listener callbacks.** freemind `JToolBar.add(Action)` and `JMenuItem(Action)` (90–97 each) call
   `actionPerformed` on every `Action` (≈ 95) that flows into the argument of the program's helper method.

**The origins of unknown objects in jgrapht** (30-minute runs with `STURDY_UNKNOWN_ORIGINS`, diagnostics removed after the run of 2026-12-20): after `6d34e22` the
largest pool of unknown receivers (177–183 call sites each) came from the elements of arrays passed to unmodeled
library methods that only read them (`BitSet.equals`, `ArrayDeque.removeLastOccurrence`, and through them the
`Graph` methods). `0fa54fe` keeps the array elements for the methods of `LibraryResults.keepsArgumentMethods`. The
call sites with an unknown receiver fall from 362 to 194, and those attributed to an origin from 1,244 to 187.
The rest: reflection on unknown objects (14), `ResourceBundle.getKeys` (17), `DirectByteBuffer.asLongBuffer`, the
`min`/`max`/`average` of primitive streams, `ManagementFactory`, `Runtime`, `Thread.currentThread`. The number of
edges after 1,800 s is unchanged (51,018 against 51,065, still in round 2).

### 2026-12-19 22:20 UTC: lucene with the models of `Lookup.findClass` and of native functions

Commits `447df03` and `5eaf297`: `Lookup.findClass` finds the class of its name as `Class.forName` does (without
initializing it), and `Linker.downcallHandle` gives the handle of a native function, which calls no code of the
program. The linker of `Linker.nativeLinker` is a view of a class of the JDK that implements `Linker`, whose
`downcallHandle` the model now also covers. Context-insensitive, default switches, 3,600 s, `-Xmx12g`.

| Run | Status (rounds) | Time | P | R | \|A\| | TP | P methods | R methods | FP boundary |
|---|---|---|---|---|---|---|---|---|---|
| 2026-12-15 23:49 | Completed | 2,650 s | 0.067 | 0.899 | 107,406 | 7,198 | 0.100 | 0.980 | 25,069 |
| `447df03` | Completed (11) | 1,152 s | 0.101 | 0.899 | 71,314 | 7,203 | 0.205 | 0.961 | |
| `5eaf297` | Completed (10) | 1,357 s | 0.109 | 0.971 | 71,561 | 7,777 | 0.209 | 0.996 | 6,223 |

The four sites with 18,700 boundary edges (`MMapDirectory.lookupProvider`, `VectorizationProvider.lookup`,
`AttributeFactory$1.createInstance`, `PosixNativeAccess.<clinit>`) have none left; the largest site of the boundary
now has 50 edges (`IOUtils.closeWhileHandlingException`, `close` on a list of `Closeable`s).

With `447df03` alone the recall of methods fell (0.980 → 0.961): the postings writers of lucene (e.g.,
`Lucene104PostingsWriter`) had only been reached through the unknown constructor handles, which call every
constructor. Their real caller, `PerFieldPostingsFormat$FieldsWriter.write`, calls `fieldsConsumer` on the keys of a
map from `buildFieldsGroupMapping`, which fills a map of `HashMap.newHashMap(int)` (Java 19). The method was not
modeled: its result was a view, whose contents became unknown when the program put entries into it, and the call
on the unknown key had no targets. `5eaf297` models the sized factories of `HashMap`, `LinkedHashMap`, `WeakHashMap`,
`HashSet` and `LinkedHashSet`; the recall rises to 0.971 (methods 0.996).

### 2026-12-20 15:05 UTC: all projects after the models of `Lookup.findClass`, native functions and sized factories

Commit `7f7437c` (log4j: `a2f3e32`, see below), context-insensitive, default switches, 3,600 s per project, one
project at a time, `-Xmx12g -Xss64m`. P and R are of the edges with line numbers; the right half repeats the run of
2026-12-15 23:49 UTC.

| Project | Status (rounds) | Time (s) | P | R | P methods | R methods | Dec 15: status | time (s) | P | R | P methods | R methods |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| antlr-4.13.2 | Completed (7) | 639 | 0.659 | 0.985 | 0.875 | 0.992 | Timeout (2) | 3,660 | 0.638 | 0.142 | 0.846 | 0.069 |
| axion-1.0-M2 | Completed (6) | 25 | 0.390 | 0.954 | 0.749 | 0.999 | Completed (6) | 30 | 0.391 | 0.954 | 0.749 | 0.999 |
| batik-1.19 | Completed (8) | 1,386 | 0.384 | 0.917 | 0.579 | 0.953 | Completed (8) | 1,448 | 0.383 | 0.917 | 0.579 | 0.953 |
| batik-1.7 | Completed (9) | 1,645 | 0.404 | 0.920 | 0.578 | 0.953 | Completed (12) | 2,616 | 0.404 | 0.920 | 0.578 | 0.953 |
| checkstyle-14.3.0 | Timeout (1) | 3,602 | 0.363 | 0.092 | 0.559 | 0.311 | Timeout (1) | 3,600 | 0.366 | 0.092 | 0.565 | 0.309 |
| commons-collections-4.6.0 | Timeout (1) | 3,600 | 0.626 | 0.228 | 0.918 | 0.255 | Timeout (1) | 3,604 | 0.648 | 0.186 | 0.913 | 0.204 |
| freemind-1.0.1 | Completed (9) | 221 | 0.575 | 0.598 | 0.738 | 0.632 | Completed (9) | 250 | 0.575 | 0.598 | 0.738 | 0.632 |
| hsqldb-2.0.0 | Completed (9) | 2,387 | 0.459 | 0.976 | 0.721 | 0.994 | Completed (8) | 3,044 | 0.454 | 0.976 | 0.716 | 0.994 |
| hsqldb-2.7.4 | Timeout (2) | 3,600 | 0.383 | 0.902 | 0.675 | 0.898 | Timeout (1) | 3,600 | 0.400 | 0.866 | 0.697 | 0.865 |
| htmlunit-5.5.0 | Timeout (1) | 3,600 | 0.381 | 0.318 | 0.491 | 0.282 | Timeout (1) | 3,600 | 0.379 | 0.240 | 0.462 | 0.201 |
| jasml-0.10 | Completed (3) | 5 | 0.746 | 0.960 | 0.901 | 1.000 | Completed (3) | 5 | 0.740 | 0.960 | 0.901 | 1.000 |
| javacc-5.0 | Completed (10) | 13 | 0.647 | 0.997 | 0.731 | 1.000 | Completed (10) | 14 | 0.646 | 0.997 | 0.731 | 1.000 |
| javacc-8.1.0 | Completed (6) | 24 | 0.591 | 0.996 | 0.677 | 1.000 | Completed (6) | 25 | 0.591 | 0.996 | 0.677 | 1.000 |
| jgrapht-1.5.3 | Timeout (2) | 3,600 | 0.275 | 0.844 | 0.771 | 0.895 | Timeout (1) | 3,600 | 0.399 | 0.796 | 0.803 | 0.864 |
| log4j-2.26.1 | Timeout (2) | 3,600 | 0.419 | 0.587 | 0.609 | 0.626 | Timeout (52) | 3,600 | 0.389 | 0.684 | 0.583 | 0.686 |
| lucene-10.4.0 | Completed (9) | 1,316 | 0.109 | 0.971 | 0.209 | 0.996 | Completed (10) | 2,650 | 0.067 | 0.899 | 0.100 | 0.980 |
| proguard-4.9 | Completed (7) | 657 | 0.540 | 0.998 | 0.643 | 1.000 | Completed (6) | 805 | 0.539 | 0.998 | 0.641 | 1.000 |
| proguard-7.9.1 | Completed (8) | 1,804 | 0.368 | 0.986 | 0.467 | 0.991 | Completed (11) | 2,032 | 0.388 | 0.984 | 0.498 | 0.990 |
| xerces-2.10.0 | Completed (7) | 135 | 0.197 | 0.992 | 0.263 | 0.998 | Completed (7) | 135 | 0.197 | 0.992 | 0.263 | 0.998 |
| xerces-2.12.2 | Completed (7) | 136 | 0.198 | 0.992 | 0.262 | 0.998 | Completed (7) | 129 | 0.198 | 0.992 | 0.262 | 0.998 |

* antlr completes in 639 s (recall 0.142 → 0.985). In the run of 2026-12-15 it timed out in round 2.
* lucene: the results of the section above (precision 0.067 → 0.109, recall 0.899 → 0.971, half the time).
* The projects that time out get further: recall of commons-collections 0.186 → 0.228, htmlunit 0.240 → 0.318,
  hsqldb-2.7.4 0.866 → 0.902 and jgrapht 0.796 → 0.844. jgrapht and hsqldb-2.7.4 reach round 2, which adds edges that
  later rounds would remove, so their precision falls (jgrapht 0.399 → 0.275); their graphs are not final.
* proguard-7.9.1 completes with 2,823 more false-positive edges (precision 0.388 → 0.368). They spread over many
  call sites, mostly the Kotlin metadata (`KotlinMetadataInitializer.convertKmProperty`, `visitAnyProperty`) and
  `ArrayUtil.hashCode`/`equal`. A guess, not checked: the array elements that `0fa54fe` keeps for the methods of
  `LibraryResults.keepsArgumentMethods` give calls on elements that were unknown (and had no targets) before.
* The other completed projects are within 0.01 and mostly faster (batik-1.7 2,616 → 1,645 s, hsqldb-2.0.0
  3,044 → 2,387 s).
* log4j crashed after 8 s in this run: `Arrays.copyOf` of an empty reference (no objects, arrays, unknown values or
  null; code that is not reachable) joined no alternatives. `a2f3e32` gives the empty reference back. The rerun with
  the fix times out in round 2 (round 1: 265 s, 48,217 edges; round 2 had not finished after 3,335 s, 84,056 edges).
  The run of 2026-12-15 was in round 52 after an hour with 86,018 edges and had the higher recall (0.684 against
  0.587). Why round 2 now takes so long is open.
