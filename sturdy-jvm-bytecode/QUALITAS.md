# Call-graph precision and recall of the constant analysis on the Qualitas corpus

This file reports how precise and complete the call-site edges of the JVM bytecode constant analysis
(`AbstractInterpreter.Instance`, with a global heap) are. They are compared with the dynamic call graphs in
`src/test/resources/qualitas/<project>/`.

## Setup

* **Program.**
  * The analysis starts at `Entrypoint.main(String[])` in `entrypoint.jar`. Its classpath is the jars listed in
    the project's `.conf` file, followed by the JDK.
  * The JDKs are those of the Docker image of JCG that recorded the ground truth: Temurin 25.0.3+9 for the Java 25
    projects and Temurin 8u342-b07 for the Java 8 projects, with the line numbers of their classes set to pc + 1 by
    [adjust_linenumber_to_pc](https://github.com/svenkeidel/adjust_linenumber_to_pc).
    `sbt sturdy_jvm_bytecode/prepareQualitasJdks` installs them in `qualitas-jdks/` (see Reproducing).
  * Java 25 projects use the class files of all modules of JDK 25 (`lib/rt.jar`, made from `lib/modules`: Temurin 25
    has no jmods). Java 8 projects use JDK 8's `rt.jar`, `jce.jar`, `jsse.jar` and `charsets.jar`.
  * The results below were computed with the JDKs of Ubuntu (the jmods of the `java.*` modules of JDK 25), before
    the JDKs of the Docker image were used.
  * When several jars contain the same class, the first one wins.
  * Classes that match `compare_package`, and classes in the default package, are analyzed. All other classes are
    library code: their methods are not analyzed, and only the library summaries and models apply to them.
  * The argument array of `main` has an unknown length, and its elements are unknown non-null strings.
* **Edges.**
  * An edge (caller, pc, callee) is recorded for every target that `invoke` resolves at an instruction.
  * Edges belong to the fixpoint cache entry that produced them, and they are removed together with that entry,
    so only edges of the final fixpoint remain.
  * Calls of abstract methods on views of library models are not counted (3,201 edges).
  * A call on an unknown object (e.g., `println` on `System.out`), which the analysis does not resolve, is an edge to
    the method that the invoke instruction resolves to (`CallGraphAnalysis.unknownReceiverCall`). These edges were
    added together with the JCG adapter, after the results below.
* **Budget.**
  * 600 s per project, with the rounds of the global heap run until a fixpoint or the timeout.
  * A timed-out project reports the edges of the rounds it finished, plus those of the round that was running.
  * 4 GB heap per project; commons-collections needs 11 GB.
* **Ground truth.**
  * The dynamic call graph `<project>/Dynamic/<project>-callgraph.csv.gz` of JCG.
  * The jars and the JDK are preprocessed so that line = pc + 1. The pcs of OPAL and of the ground truth agree.
* **Call graph.** `QualitasCallGraphs` writes the edges in the CSV format of JCG (`callgraph.JcgCallGraph`), as JCG's
  adapter of OPAL converts them: line = pc + 1, OPAL's lambda proxies `<class>$<method>(<desc>):<pc>$Lambda` are
  renamed to the lambda classes of the JVM `<class>_<method>_<desc>_<pc>$$Lambda`, and the edges of OPAL's
  `$string_concat$`, `$newInstance$` and `$object_methods$` are dropped. The same conversion is used by the JCG
  adapter of Sturdy (`jcg_sturdy_testadapter` in JCG).

### Comparison (JCG)

`jcg.QualitasPrecisionRecall` computes precision and recall as JCG's command `precision-recall` does: the code of
JCG (`PrecisionRecall.scala`, `CallSites.scala`, copied to `src/test/scala/sturdy/language/bytecode/jcg`) is used
unchanged. It compares the reachable methods, the edges, and the edges with the line numbers of their call sites,
with the comparison scope `package` (the methods of `compare_package`) by default, and the averages over the call
sites per call type, which `ParseCalls` reads from the bytecode with ASM. It writes, as JCG, the true positives, false
positives and false negatives, and the false-positive and false-negative boundaries (the edges whose caller is a
true-positive method) with the sizes of their transitive closures (Purdom's algorithm), and in
`precision-recall-<name>.json` a summary of all projects with the categories of the edges and the reasons for the
false positives and false negatives (formerly `breakdown.py`).

### Normalization of the results below (former Python scripts)

The results in this file were computed with the former Python scripts (`evaluate.py`, `boundary.py`,
`diagnose.py`, `breakdown.py` and `GroundTruth.java`), which normalized both sides differently from JCG:

### Normalization (both sides)

1. **Lambdas and method handles.** The frames of the JVM's lambda machinery are inlined, so a call site has a
   direct edge to the lambda body, the method reference target or the method handle target.
   * Internal frames: `$$Lambda` proxies, `LambdaForm$*`, `java.lang.invoke.*$Holder`,
     `BoundMethodHandle$Species_*`, `$$StringConcat`, and the signature-polymorphic `MethodHandle.invoke*` and
     `linkTo*`.
   * An inlined edge is kept only if its callee is called by a lambda proxy or by a `LambdaForm$DMH`. Other
     endpoints of the machinery, such as `Wrapper`, `MethodType` and `StringConcatHelper`, are dropped.
   * On the analysis side, the corresponding frames are the OPAL proxy classes `<class>$<method>(<desc>):<pc>$Lambda`
     and OPAL's `$string_concat$` methods. Their edges are followed in the same way.
   * Inlined edges into `java.lang.invoke` are dropped on both sides. As a result, string concatenation through
     invokedynamic has no edges on either side.
2. **Application package.** Only edges whose caller or callee class fully matches `compare_package` are kept.
3. **Static initializers.** Every edge to a `<clinit>` becomes `(*, *, <clinit>)`, so each class initialization
   counts once.

## Results

P is precision, R is recall, |A| is the number of analysis edges, |G| the number of ground-truth edges and TP the
number of edges in both. *R reached* is the recall restricted to ground-truth edges whose caller the analysis
reached (the caller has at least one analysis edge).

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

Summary statistics:

| Statistic | Precision | Recall |
|---|---|---|
| Pooled (TP = 119,885 of \|A\| = 151,326 and \|G\| = 371,841) | 0.792 | 0.322 |
| Macro average (precision over the 18 projects with edges) | 0.721 | 0.254 |
| Median | 0.737 | 0.213 |
| Without VM upcalls (`ClassLoader.loadClass`, `MethodHandleNatives`) | 0.792 | 0.339 |
| Within reached callers, pooled | – | 0.801 |

### By edge category (pooled)

| Category | \|A\| | \|G\| | TP | P | R |
|---|---|---|---|---|---|
| app → app | 91,250 | 215,454 | 69,947 | 0.767 | 0.325 |
| app → library | 44,476 | 129,176 | 34,450 | 0.775 | 0.267 |
| library → app | 14,726 | 24,770 | 14,701 | 0.998 | 0.594 |
| `<clinit>` of app class | 874 | 2,217 | 787 | 0.900 | 0.355 |
| `<clinit>` of library class | 0 | 224 | 0 | – | 0.000 |

### Why edges are wrong or missing (`breakdown.py`, pooled)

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

## Discussion

* **Precision** is 0.72–0.79 on average. About 80 % of the false positives come from code that the single test run
  did not execute: callers it never ran, or call sites it never reached. Only 5,471 false edges, 3.6 % of |A|, are
  call sites the run executed but that the analysis resolved to the wrong targets. A dynamic ground truth
  under-approximates the real call graph, so many of these "false positives" are probably feasible.
* **Recall** is low, mainly because the analysis never reaches large parts of the program. 88 % of the false negatives
  are in methods without any analysis edge. Within the methods the analysis reached, recall is 0.80. The main causes:
  * *Entry points that depend on library code.* Library code is not analyzed, so the application code behind
    service lookups, reflection and callbacks is never reached:
    * xerces is reached only through the JAXP factory lookup, so it has 0 edges;
    * axion is reached through JDBC `DriverManager`;
    * checkstyle's `Checker` is configured through SAX callbacks; without them the configuration is null, and the
      analysis stops before `Checker.process`;
    * freemind and batik are similar.
  * *Timeouts.* 11 of 20 projects time out at 600 s, 7 of them during the first round. Longer budgets help little:
    antlr has 4,719 edges after 120 s and 4,906 after 1,200 s.
  * *Library → app* edges, mostly callbacks such as `equals`, `hashCode`, `compareTo`, `run` and `accept`, are found
    only where a library model or summary calls back. Static initializers of library classes are never analyzed.
* **commons-collections** dominates the pooled numbers (44 % of |A| and 24 % of |G|): its test runner calls
  the application directly. The macro average is the better summary across projects.

## Where recall is lost: the false-negative boundary

`boundary.py` and `diagnose.py` ranked the causes of false negatives by their impact. They are replaced by the
false-negative boundary of JCG (`jcg.QualitasPrecisionRecall --false-negative-closure-size`) and its diagnosis
(`jcg.QualitasDiagnosis`, which reads the bytecode with OPAL instead of `javap`). The description below is that of
the former scripts.

* **Graph.** The ground truth restricted to the code the analysis analyzes: `compare_package` and the default
  package. Library code is contracted with the calling-context tree. A callback from the library into the
  application, made during the call at the application call site `(c, pc)`, becomes an edge `(c, pc, m)` "via the
  library". `GroundTruth.java` writes this nearest application call site to `<project>.owners.tsv`. Traversing the
  context-insensitive library methods instead connects almost everything through hubs such as `HashMap.get` or
  `ClassLoader.loadClass`.
* **Boundary.** A method is reached if it occurs in an analysis edge, and a false-negative (FN) method otherwise. A
  ground-truth edge is at the FN boundary if its caller is reached and its callee is an FN method.
* **Impact.** For each boundary edge, the transitive closure of FN methods behind it. Its size counts the FN
  methods and the FN edges owned by them: the edges at their call sites, and the callbacks during their library
  calls. The closures of all FN methods are computed at once with Purdom's algorithm: Tarjan's strongly connected
  components in reverse topological order, with bitsets. Call sites are ranked greedily by their marginal gain.
* **Diagnosis.** The harness records the instructions the analysis evaluates (`<p>.visited.tsv`) and what it knows
  about the receivers at invoke instructions (`<p>.receivers.tsv`). With these, `diagnose.py` classifies each
  boundary call site:
  * the analysis calls other targets there;
  * it calls a library method without the callbacks;
  * the receiver is unknown or always null;
  * the site is never reached. Then it follows the calls that never return normally down to the instruction where
    the analysis gets stuck.
* **Timeouts.** `<p>.entries.tsv` counts the method entries of the analysis and samples the stack of analyzed
  methods every 10 s.

Root causes behind the boundary sites (FN edges behind them; the closures overlap, so these are upper bounds; 1 %
of pooled recall is 3,718 edges; total FN edges 250,717):

| Root cause | FN edges behind | Projects (largest) |
|---|---|---|
| Fixpoint does not finish: recursion is unrolled | 81,725 | htmlunit 29.6k, hsqldb-2.7.4 13.0k, hsqldb-2.0.0 12.7k, antlr 11.5k, commons-collections 7.2k, javacc-8.1.0 5.1k |
| XML parser callbacks (SAX/DOM through JAXP) | 53,298 | batik-1.19 19.5k, batik-1.7 19.2k, checkstyle 14.6k |
| Service lookup (JAXP factories, `ServiceLoader`, JDBC `DriverManager`) | 22,763 | xerces 5.1k ×2, axion 5.1k, log4j 4.2k, lucene 3.3k |
| Callbacks from JDK code (Swing/AWT, inherited collection methods, serialization) | 12,454 | freemind 9.2k, commons-collections 2.2k |
| Reflective instantiation with unknown class names | 12,494 | freemind 12.5k |
| Dependency jars outside `compare_package` not analyzed (ST4, JUnit, ...) | 1,210 | antlr 0.7k |
| Symptoms with unclear root cause (other targets, unknown/null receivers) | ~70k | proguard (visitors), hsqldb, freemind |

A further 24,174 FN edges lie between reached methods, so they are not behind the boundary.

The timeouts are not a matter of budget. With 1,800 s instead of 600 s:
* htmlunit and proguard-7.9.1 are still in round 1, with the same edges;
* javacc-8.1.0 improves from recall 0.309 to 0.471.

The stack samples show the same method repeated across the analyzed call stack, up to 350 frames deep. Examples:
`AbstractJavaScriptConfiguration.process` (htmlunit), `ParserDQL.readTypeDefinition` (hsqldb) and
`BaseTree.toStringTree` (antlr). Single methods are entered hundreds of thousands of times, e.g., `FieldInfos.<init>`
739k times in lucene. Method entries are fixpoint nodes keyed by their input state, so a recursive call whose input
state differs from the enclosing one, e.g., by a constant argument, is analyzed as a new node.

The analysis of freemind without its `lib/` jars (a harness bug, fixed) had recall 0.011. With them, recall is 0.068
and precision 0.782; the pooled numbers become P 0.792, R 0.326. The table above already uses the fixed run.

## Changes after the boundary analysis

The boundary analysis above led to changes of the fixpoint algorithm, new models of JDK methods, and an analysis of
all jars of the class path. Results of the corpus with these changes are at the end of this section.

### Fixpoint algorithm: restarts instead of unfolding (`Opts` 8 and 11)

Method entries and loop heads are fixpoint nodes keyed by their in-state (`StackedStates`). A recursive call whose
in-state is not covered by the active frame of the method was analyzed in a new frame. With a growing in-state (e.g.,
the receiver of `BaseTree.toStringTree` in antlr grows by one class per level), the recursion unfolded once per element
of the ascending chain, and each of these frames iterated the frames above it.

Other Java analysis frameworks do not unfold:
* Doop and other Datalog-based analyses (Soufflé) compute a least fixpoint over relations. A method is analyzed once
  per context (k-call-site or k-object sensitivity), and all facts that reach it in that context are joined.
* WALA and Soot/SPARK build the call graph on the fly with a worklist of call-graph nodes, one per (method,
  context); new facts at an entry are joined into its node and the node is re-processed.
* OPAL's fixpoint framework (`PropertyStore`) computes one property per entity and re-runs dependers when a
  dependee's property grows.
* TAJS keeps one abstract state per (function, context) and iterates with a worklist; Infer computes one summary per
  procedure, bottom-up over the strongly connected components of the call graph.

All of them bound the number of contexts a priori and join the in-states within a context. The big-step
fixpoint of `sturdy.fix` has no worklist: the analysis is a recursive interpreter, and the stack of active frames
plays its role. The new rule joins per method entry within this design:

* **Restart frames** (`Opts` 8, default). A request of a method entry whose in-state the active frame of that
  method does not cover restarts that frame: the frames above it are abandoned, and the frame is analyzed again with
  the join of both in-states. A method has at most one active frame, whose in-state grows like the in-state of a loop
  head in a worklist algorithm. The number of restarts is bounded by the height of the in-state lattice.
* **Loop heads** (`Opts` 11, default). A loop head whose in-state the active frame of that loop head does not cover
  restarts that frame, but only if the frame belongs to the current invocation of the method: it lies above the
  innermost active frame of the method's entry. A frame of an outer invocation is kept, and a new frame is pushed.
  Restarting every active frame of a loop head (the former `Opts` 9, removed) thrashes when the same method is
  invoked again within one of its loops: the callback model of the SAX parser nests the calls of
  `SAXDocumentFactory.startElement`, the restart joined the attribute loop of an inner call with that of an outer call,
  and `setAttributeNS` was then restarted with one more element class at a time (recall of batik-1.19 dropped from
  0.43 to 0.13, see "Loop heads: restarts within an invocation" below). The former `Opts` 10 (removed, superseded by 11)
  widened the request of a loop head with the in-state of its active frame and pushed a new frame with the joined
  in-state, keeping the frames above (a stack widening).

Both are proven sound in `sturdy-fixpoint-lean` (`Iteration.lean`): the `Restart` rule of `Iter.solve` may choose
any frame on the stack and analyze the join instead, and `StackWidening.joinActive` is an instance of the stack
widening; `Iter.solve_sound` holds for every restart rule and stack widening.

### Analyzing all jars of the class path

The harness analyzes all jars of the class path of a project (`cp` in its `.conf`), not only those of
`compare_package`; only the JDK is library code, for which the models below are used.

### New models of JDK methods

The models were chosen from the library calls at the FN boundary (callbacks that the analysis misses, receivers
that it does not know). Their semantics follow the JDK sources (JDK 21 and 25). Each has a target in
`JDKModelTargets.java`. `JDKModelsTest` checks the target in two ways: the constant analysis must
over-approximate the concrete interpreter, and the concrete interpreter must agree with the JVM.

| Model | Constant analysis | Concrete interpreter |
|---|---|---|
| SAX/DOM parsers (`XMLReader`, `SAXParser`, `DocumentBuilder`, `Parser`) | the registered handlers (`setContentHandler`, `setErrorHandler`, the lexical handler property, ...) are called by `parse`, each callback may or may not happen, until the heap is stable | the JDK parser runs (`jaxp.properties`, resource bundles and the context class loader modeled) |
| `ServiceLoader` | the providers of `META-INF/services` of the program, created by their public no-arg constructors | `newLookupIterator` returns the providers of the program |
| JAXP/StAX factories (`DocumentBuilderFactory.newInstance`, `TransformerFactory`, `XMLReaderFactory.createXMLReader`, ...) | the class named by the system property (`System.setProperty`, recorded), the providers of the program, or the JDK's implementation | interpreted (`FactoryFinder`) |
| `DriverManager` | the registered drivers (`registerDriver`, `java.sql.Driver` providers); `getConnection` calls `connect` | interpreted |
| Template methods (`AbstractCollection`, `AbstractList`, `Map`/`Collection` default methods, `InputStream.read(byte[])`, `DocumentBuilder.parse(InputStream)`, ...) | analyzed when the receiver only points to objects of the program | interpreted |
| `SwitchBootstraps.typeSwitch`/`enumSwitch` (`invokedynamic` of pattern switches) | interpreted by the generic interpreter | the same |
| `Objects.requireNonNull` | the argument, or `NullPointerException` | interpreted |
| `Class.forName` | a name that is one of several string literals gives the classes of all of them | interpreted |
| Computed strings (`String.concat`, `substring`, `valueOf`, `StringBuilder`/`StringBuffer`, OPAL's `$string_concat$`) | prefix/suffix patterns (`StringPattern`, at most 8 per reference); `Class.forName`, `getMethod`, `getField`, ... with a pattern give all classes and members of the program whose names match it (at most 64 classes) | interpreted |

### Results with these changes

All 20 projects, 600 s, default switches (1-5, 7, 8); *R before* is the recall of the table at the top.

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

Pooled: TP 163,739 of |A| 240,542 and |G| 371,841, precision 0.681 (before 0.792), recall 0.440 (before 0.322).

* Recall grows most where the models open the entry points: axion (`DriverManager`), batik-1.19 and checkstyle (SAX
  callbacks), xerces (factory lookup by system property, `DocumentBuilder.parse` as a template method), proguard
  and javacc-8.1.0 (restart frames).
* Precision drops because of xerces: the analysis now runs through the whole parser, most of which the single test
  run did not execute (P 0.22; without xerces, pooled precision is 0.727).
* batik-1.7 does not improve. Its `XMLReaderFactory` now returns its own xerces parser, as at run time, so the
  analysis analyzes xerces instead of applying the handler model, and does not leave xerces' parser within 600 s:
  the regular expression matcher (`RegularExpression.matchString`, recursive with 13 call sites in a loop) is
  restarted for every new receiver set of its `Op` argument. With the handler model on an unknown parser (an
  intermediate run), recall was 0.455.
* jgrapht completed 8 rounds before and now times out in round 3 (0.632 → 0.552).

Switches 9 (since removed) and 10 compared on the same build (pooled TP): 1-5,7,8: 161,330; 1-5,7,8,10: 159,802;
1-5,7,8,9: 90,234 without commons-collections (batik-1.19 drops to 0.134, while javacc-8.1.0 reaches 0.766 and lucene
0.699).

### Loop heads: restarts within an invocation (`Opts` 11)

Every jump target is a fixpoint node (`FixIn.Jump(pc, method)`), and a jump enters its target as a nested fixpoint
call. Without restarts of loop heads, a loop whose in-state grows unfolds, and the arms of a switch that jump to the
same merge point are not joined.

* **jasml-0.10** ran out of memory with 4, 5 and 7 GB in 90 minutes. Almost all of the analysis was in
  `SourceCodeParser.parseMethodInstructions`, entered 2.9 million times: its token loop (pc 70) has an opcode switch
  with 18 arms that jump to the merge point at pc 3977, with 15 allocation sites of `Attribute_Code$Opcode`. Each
  unrolled iteration added one allocation site to the local of the current opcode and set some `int` locals from 0
  to Top, so the loop head was analyzed once per combination of these, and the cache kept all of them.
* **batik-1.19** with the former `Opts` 9: the SAX model nests the callbacks, so a call of `startElement` is analyzed
  within another one. The inner call reached the attribute loop (pc 533) of `startElement` while the outer call's
  frame of that loop was active, and the restart joined both: the element became several element classes. Then
  `setAttributeNS` was restarted 32,274 times (253 times without 9), each time with one more element class as
  receiver (`SVGOMFlowRegionBreakElement`, `+SVGOMSymbolElement`, `+SVGOMGlyphRefElement`, ...), abandoning about
  11 frames each time, which store nothing in the cache. The analysis did not get past the construction of the DOM:
  5,638 true edges were lost (CSS engine 2,032, bridge 1,408, image rendering 659, GVT 234) and none were gained.

`Opts` 11 restarts only the frames of a loop head of the current invocation (on the merged build, `Opts` 4,5,7,8 plus
the one compared; batik 600 s, jasml up to 900 s, 5 GB):

| Switches | batik-1.19 | jasml-0.10 |
|---|---|---|
| 4,5,7,8 | Timeout (2), P 0.653, R 0.407 | out of memory (90 min), P 0.805, R 0.769 |
| 4,5,7,8,9 (removed) | Timeout (2), P 0.753, R 0.138 | Completed (4) in 23 s, P 0.749, R 0.911 |
| 4,5,7,8,10 | – | Timeout (1) at 900 s, P 0.804, R 0.844 |
| 4,5,7,8,11 | Timeout (2), P 0.657, R 0.407 | Completed (4) in 14 s, P 0.749, R 0.911 |

On batik, 11 and the default differ by 190 and 178 true edges in either direction. `setAttributeNS` is still
entered 208k times with 11 (17k without), so some restarts within an invocation still repeat work there.

### Remaining causes at the FN boundary

With these changes, the causes of the boundary call sites (FN edges behind them, closures overlap; in parentheses the
first run with restart frames, before the factory, system property, template and `forName` models) are: stop at an
invoke that does not return within the budget 377k (385k), unknown receiver 96k (102k), other targets 72k (88k), stop
at a branch 70k (75k), library call without callback 39k (46k). The largest library-related ones:
* freemind: the modes are created by `Class.forName(name).newInstance()` with names read from `freemind.properties`
  (a resource loaded with `Properties.load` and split with `StringTokenizer`), and the map view is laid out and
  painted by AWT/Swing (`Container.validateTree`, `BorderLayout.layoutContainer`), ~10k edges each, overlapping.
  Both would need larger models (resources, key-precise `Properties`, the AWT component hierarchy).
* reflection with names that are not constant (checkstyle's `PackageObjectFactory` reads the module names from the
  XML configuration; htmlunit, axion); inherent to the analysis.
* hsqldb: unknown receivers in the program's own data structures (`ClobData`, `Expression`), not library models.

## The Java 25 projects after the constant-analysis changes (commit ee8c276)

The 12 Java 25 projects, 600 s each, default switches (4, 5, 7, 8, 11), at most two projects at a time on 4 cores
(commons-collections alone, with 11 GB). The harness runs on JDK 21 (the test sources use `sun.misc.Unsafe` methods that
JDK 22 removed), with `JDK25_HOME` pointing to the JDK 25 whose jmods are analyzed. *R before* is the recall of
"Results with these changes" above.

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

Pooled: TP 152,703 of |A| 258,097 and |G| 275,661, precision 0.592, recall 0.554 (macro: P 0.561, R 0.500).

* javacc-8.1.0 now completes (5 rounds in 169 s); hsqldb-2.7.4, proguard-7.9.1, xerces-2.12.2 and commons-collections
  gain most.
* batik-1.19 drops from 0.507 to 0.149, and lucene crashes (see below).

### The largest call sites at the FN boundary

The call sites with the largest FN closures (`diagnose.py`, greedy gain in FN edges), with their cause. The causes were
found with traces of the operand stack per instruction of selected methods (`CG_TRACE=<part of the method name>`) and
the instruction at which an error of the interpreter escapes (`CRASH-AT` on stderr).

| Project | Gain | Call site | Cause |
|---|---|---|---|
| htmlunit | 29,303 | `Entrypoint.entrypoint` → `WebClient.<init>` | timeout in the recursion of `AbstractJavaScriptConfiguration` (as before) |
| batik | 12,697 + 3,819 | `SVGAbstractTranscoder.transcode` → `GVTBuilder.build` | the `Document` is always null: `SAXDocumentFactory.createDocument` never returns normally |
| checkstyle | 12,153 | `Checker.processFile` @62 → `FileSetCheck.process` | unknown receiver: `createModule` resolves to 247 classes and `contextualize` on them is in progress at the timeout; the element read from the (empty) list of file-set checks is unknown, and calls of unknown receivers are not dispatched into the program |
| antlr | 8,975 + 1,934 | `Entrypoint.parse` → `Tool.process` | `Tool.parse` returns only null, `createGrammar(null)` throws |
| hsqldb | 1,762 | `Entrypoint.entrypoint` → `SqlFile.execute` | `JDBCDriver.connect` in progress at the timeout |
| log4j | 231 | `Entrypoint.createMessages` → `ThreadDumpMessage.<init>` | `FACTORY.get()` is only null |
| javacc | 102 | `JavaCCParser.BlockStatement` → `Statement` | `jj_3_8()` never returns in `jj_3R_107` (completed analysis) |

### Causes of unsoundness

**Array reads with an untyped top (lucene, confirmed).** In lucene, `laload` on the `long[]` of
`LongHashSet.allocateBuffers` (pc 33) gave the untyped `TopValue`, which has no size category, and the `dup2` of
`LongHashSet.rehash` (pc 52) failed in `sizeOps` (`???`): the whole analysis aborted after 22 s. There were two sources
of the `TopValue`. `AbstractArrayOps.get` read the element cell with `store.read(a.elements).getOrElse(Value.TopValue)`,
and the model of `System.arraycopy` wrote `TopValue` into the destination for an unknown source, and wrote the elements
of every source array into every destination array, also between arrays of different primitive types (a copy that
throws `ArrayStoreException` without writing); the join of a `long` and a `float` is `TopValue`. The trace showed only
the `long[]` as the array of the `laload`, so its element cell held `TopValue`; `float[]` from
`ArrayUtil.copyOfSubArray` are in the same frames, but which write put the `TopValue` into the cell was not traced.
Field reads already use the top of the field type.

**Cache entries of abandoned frames are never invalidated (javacc, confirmed; `Opts` 8).** In javacc, `jj_3R_107`
(the loop `while (true) { xsp = jj_scanpos; if (jj_3_8()) { ...; break; } }`) lies on a recursive cycle of 33 methods
through `jj_3_8`, and the call `jj_3_8()` never returned in any of its computations, although the analysis completed:

| Switches | Status | pc 9 of `jj_3R_107` visited | R |
|---|---|---|---|
| 4, 5, 7, 8, 11 (default) | Completed (5), 168 s | no | 0.929 |
| 4, 7, 8, 11 (without 5) | Completed (5), 168 s | no | 0.929 |
| 4, 5, 8, 11 (without 7) | Completed (3), 535 s | yes | 0.944 |

A log of the pushes, pops, cache reads, restarts and abandoned requests of `StackedStates` for the `jj_3*` methods
shows the mechanism. In the first iteration of `jj_3_8`, the recurrent call from `jj_3R_107` has no cache entry yet:
it gives no result (`RecurrentCall`), and the frames on the path from `jj_3_8` to `jj_3R_107` pop with that result
and store unstable cache entries. `jj_3_8` pops with a result and is iterated. The iteration invalidates the unstable
entries that the entry of `jj_3_8` lists as dependencies, transitively. But on the path, a loop head (`Jump(11)` of
`jj_3R_234`) had been restarted (`Opts` 8 and 11), and the pop of a restarted or abandoned frame discarded the
dependencies that its computations had collected (`popDependencyStack`). The entries stored below that frame, among
them `jj_3R_255` and `jj_3R_107` with the result of the recurrent call, were listed nowhere. They stayed unstable and
readable, and the second iteration of `jj_3_8` read `jj_3R_255` (`READ Unstable`) instead of reaching `jj_3R_107`. The
same happened in every iteration and round, so the result of `jj_3_8` never reached pc 9. Why the run without `Opts` 7
avoids it was not established: without 7 the in-states of the frames contain the class tables, so the frames, and the
places where restarts happen, differ.

(An earlier hypothesis was that `Opts` 7 leaves a class initialization state `Ongoing` after a computation of the
initialization ended without a result. Re-running the static initializer in that case did not change javacc, and the
change was dropped.)

**Reads before writes in a round that does not converge (antlr, batik, log4j).** A round reads the heap of the previous
round plus the writes of the round so far; a computation that reads a cell before a later write of the round keeps its
result until the next round. A timed-out project reports such a round. The traces show:
* antlr: `grammarSpec_return.getTree()` in `Tool.parse` gives only the `GrammarASTErrorNode` of the error recovery of
  `ANTLRParser.grammarSpec` (and null), the normal path of `grammarSpec` writes the tree with the `GrammarRootAST`
  (pc 843) later. `checkcast GrammarRootAST` leaves null, and `putfield hasErrors` (pc 107) always throws.
* batik: `AbstractDocument.getDocumentElement()` in `SAXDocumentFactory.createDocument` reads the first child of the
  document before the callbacks of the SAX model append the elements; later reads (`checkChildType` in `appendChild`)
  see the elements. `getNamespaceURI` on the null element (pc 111) always throws.
* log4j: all `Lazy` objects are allocated at one site (`Lazy.lazy`, pc 5), so their `value` and `supplier` fields are
  one cell each. The computation of `Lazy.get()` on that object is reused for `ThreadDumpMessage.FACTORY` before the
  supplier of `ThreadDumpMessage` is in the cell; it gives `{PropertiesUtil, null}`, and `checkcast ThreadInfoFactory`
  leaves null.

Whether a later round of these projects recovers is open: without `Opts` 7 or without `Opts` 5, antlr and batik do
not finish round 1 within 600 s (antlr R 0.231 and 0.136, batik 0.134 and 0.144).

### Fixes and their effect

* Array loads read the top of the component type in place of the untyped `TopValue` (also for an unknown array,
  from the load instruction), and ignore arrays whose component type the load instruction cannot read (the verifier
  excludes them, they are imprecisions). `System.arraycopy` writes only the elements of source arrays of a compatible
  component type, and the top of the destination's component type for an unknown source. The reflection and `clone`
  models read element cells the same way.
* `StackedStates.pop`: a restarted or abandoned frame hands the dependencies that its computations collected to the
  frame below (`addParentDependency`) instead of dropping them, so the iteration of the frame on which they depend
  invalidates them. (Invalidating them right away also fixes javacc, but round 1 of javacc then does not finish in
  600 s.)

The JVM unit tests (`JDKModelsTest`, `AbstractInterpreterTest`, `InstructionSoundnessTest`: 1,115) and the tests of
`sturdy-core` (371) pass. The 12 projects again, same setup (600 s, default switches, two at a time):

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

Pooled: TP 125,445 of |A| 211,112 and |G| 275,661, precision 0.594, recall 0.455 (macro: P 0.585, R 0.379); before
the fixes 0.592 and 0.554.

* javacc: pc 9 of `jj_3R_107` is visited, and the analysis completes with recall 0.955 (5 rounds in 666 s with a
  timeout of 1,800 s; it was 158 s before), above the 0.944 of the run without `Opts` 7. With 600 s it times out in
  round 5 with the same edges.
* lucene no longer crashes. Most of its false positives come from the bootstrap methods of records
  (`$object_methods$equals`, `hashCode`, `toString`), whose calls on unknown field values resolve to every
  implementation; this is a precision problem of that model, not addressed here.
* The fixpoint fix costs time: entries that the restarted computations reused are now recomputed after the iteration
  of the frame below. hsqldb, proguard, xerces, jgrapht and antlr report an earlier round than before (proguard round 1
  instead of 3), and their recall drops with it. The earlier numbers of these projects came from later rounds that read
  stale entries, so they are not sound results either, but they reached more code within 600 s. Recovering the time
  needs a cheaper invalidation (e.g., invalidating only the entries whose dependency lies at or above the restarted
  frame, or recording a reader's dependency on the unstable entries that it reads).

### The global heap is threaded, not joined

With the global heap, the store was already not forked or joined at control-flow branches:
`AbstractInterpreter.Instance.stateEffects` left it out of the effect lists, so the `ComputationJoiner` of an
alternative computation did not snapshot, restore or join it, and the fixpoint did not save it in in- or out-states.
But that was a filter of the JVM analysis, and whether a round grew the heap was decided by comparing the whole heap
with the one before (`inRounds`, `untilStable` of the JDK models).

This is now a trait of `sturdy-core`, independent of the language and the analysis: `sturdy.effect.GlobalMonotone`.
An effect with that trait is left out by `EffectList.apply`, so it is never part of a forked, joined or saved state.
At a fork, its joiner does nothing: the state is threaded through the first alternative and then the second, and it
is kept for alternatives without a result. It has a `version` that increases exactly when an operation grows the
state. `sturdy.effect.store.AStoreMonotone` is a store with that trait: writes are always weak, free does nothing, and
a write that changes no cell keeps the state object and the version. The JVM analysis uses it for the global heap,
and the rounds and `untilStable` compare versions instead of heaps (the changed cells for `Opts` 5 are still computed
from the heaps). javacc gives the same result as before (Completed (5), 12,769 edges, 695 s against 666 s).

## Why the analysis is slow

Measured on javacc-8.1.0 (completes) and proguard-7.9.1 (times out in round 1), default switches, run two at a time
on 4 cores: Java Flight Recorder (JFR) execution samples, the counters of `sturdy.util.Profiler`, and the instructions
evaluated per round (`CG_PROFILE=1` prints both). Shares are of all execution samples. A sample is attributed to the
innermost frame of sturdy or OPAL, because the interpreter is recursive and inclusive shares say nothing.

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

So the time is the product of two factors: each instruction is evaluated hundreds of times, and each evaluation costs
14 to 30 µs.

### How often: causes and fixes

1. **Every round analyzes almost everything again.** With `Opts` 5, a round keeps the cache entries that are stable
   and read no changed cell. In javacc, about a third of the entries are dropped per round because they are unstable,
   and a tenth because they read a changed cell. The dropped entries are those of the recursive cycles, which make up
   most of the work: rounds 3 to 5 cost as much as round 2. The final round, in which the heap no longer changes,
   only confirms the fixpoint and costs 132 s, a quarter of the run.
   * Fix: end without the confirming round. Record, within a round, whether a cell was read before a later write of
     the same round grew it (the reads are already tracked by the `ReadTracker`, and the store now has a version). A
     round in which no read saw a smaller value than the final one is already sound (theorem `round_sound` holds for
     it), so no further round is needed.
   * Fix: invalidate along dependencies instead of dropping every unstable entry. Drop the entries that read a changed
     cell, and the entries that depend on them through the dependency lists of `StackedStates`. Keep the rest, even if
     they were not marked stable.
   * Fix: seed the iteration of a recursive cycle in the next round with its result in the previous round, instead of
     starting from no result. The heap only grows, so the old result is a lower bound and the iteration converges in
     fewer steps.
2. **Each cache entry is recomputed about 18 times within a round** (about 1 M pushes per round for about 54 k
   entries). Iterating the head of a recursive cycle recomputes every frame of the cycle (javacc's `jj_3*` cycle has
   33 methods). Restarts (`Opts` 8 and 11) abandon the frames above the restarted one (429 k abandoned requests). Since
   the fix of the dependencies of abandoned frames, the next iteration also invalidates their entries.
   * Fix: re-evaluate by dependency (a worklist of frames whose recurrent calls or reads changed), rather than
     re-running the whole cycle.
   * Fix: measure the switches again on the runtime. For example, 4, 5, 7, 8 without 11 restarts only at method
     entries.

### How slow each evaluation is: causes and fixes

3. **Joins at control-flow merges** (javacc: 19% of the samples in the joiners of alternative computations, 14% in
   joins of fixpoint states; proguard: 23% and 13%). A jump is an exception that carries the full state
   (`JvmExcept.Jump`), and the pending exceptions of an alternative are a map from targets to states. Every fork joins
   these maps (`JoinedExcept.ExceptJoiner`: 12.6% in javacc, through `ExceptionalByTarget.handle`), and the frame and
   the operand stack are joined element by element (`CombineEquiArraySeq` 3%, `JoinMap` 6–8% self).
   * Fix: make jump targets join points of the method, with one state per target that a jump joins into, instead of
     pending-exception maps that each fork joins.
4. **Forks for alternatives that need none.** Field reads and writes on a set of objects, calls on a set of receivers,
   and every `mayThrow` of the JDK models go through `joinComputations`. Its `EffectListJoiner` snapshots and joins
   about nine effects, even when the alternative only reads the global store or only throws. proguard spends 12.7%
   in the joiners of `AbstractJDKModels.alternatives` alone (the container models: `addAll`, `get`), and 5.3% in
   constructing `EffectListJoiner`.
   * Fix: a fast path that joins the values without forking when the alternatives have no effect on forked state (the
     reads in `getField`, the writes in `setField` with the global store).
   * Fix: a non-aborting "may throw" of `Except` that adds an exception to the pending exceptions without a fork.
5. **The interpreter loop is not compiled.** `GenericInterpreter.eval` has 9,673 bytes of bytecode, more than
   HotSpot's limit of 8,000 for JIT compilation (`DontCompileHugeMethods`), so it runs in the bytecode interpreter
   (11.6% self time in javacc).
   * Fix: run with `-XX:-DontCompileHugeMethods`. javacc then completes in 558–564 s instead of 666–695 s
     (−15%); for proguard the change was within the noise of runs that share 4 cores.
   * Fix: split `eval` into methods per group of instructions.
6. **The effect list of jumps is rebuilt on every jump.** `effectStack.getOutState(FixIn.Exception)` calls
   `stateEffects(...)`, which builds a new `EffectList` each time (3–4.6%, plus `Effect[]` allocations).
   * Fix: build it once (a `lazy val`).
7. **Hashing and equality of structural values.** Every store read looks up its address in the `ConcurrentHashMap`
   of `SharedMap.Interner`, and that hashes `Addr`, `Site` and `Method` from scratch (2.5% in javacc, 8.3% in
   proguard). Generic equality (`BoxesRunTime.equals2` 9.8% self), `PowersetAddr.equals`, `FieldIdent.equals`,
   `PlainObject.equals` and the joins of reference sets (`combineRef`, 4.5–8.1%) also show up.
   * Fix: cache hash codes in `Addr`, `Site` and `FieldIdent`, as `AbstractReference` already does.
   * Fix: intern addresses to integers once, when the object is allocated.
   * Fix: hash-cons abstract objects, so that equality is reference equality.
8. **The read tracking of `Opts` 5** (6.7% in javacc, 12.5% in proguard): every store read is recorded, and every pop
   merges bit sets.
   * Fix: deduplicate the reads per frame in a mutable set, or track reads per object instead of per cell.
9. **`writeLibraryFields`** asks `Project.isLibraryType` for every field of every program object that is passed to
   an unmodelled library method (3.4% in javacc).
   * Fix: cache the answer per declaring class.
10. **Smaller items:**
    * The harness logs edges per method entry, keyed by in-state (about 2.6%, and memory).
    * GC: 25 s of CPU in 600 s, about 1 GB live.
    * `Profiler.addData` updates an immutable map on every push and pop (0.5%).

### Changes and their effect

Implemented: item 1 (ending without the confirming round; switch 13, on by default), items 5 to 7 (`eval` split into
`evalLocal` and `evalGlobal`, both below the 8,000-byte limit; the effect list of exception states built once; cached
hash codes of `Addr`, `Site` and `FieldIdent`), and for item 2 a new measurement of the switches. Not implemented:
invalidation along dependencies, seeding of recursive cycles, the worklist, and interning or hash-consing.

**Ending without the confirming round** (`Opts` 13, `ReadTracker.dirty`). The read tracker records every heap read of
a round. A round is dirty if a cell grows after the round read it, or if the round reuses a cache entry of an earlier
round that read a cell which grew in the round before the reuse. A round that is not dirty ends the rounds, with or
without `Opts` 5. Soundness: `Rounds.roundsEarly_sound` and `Iter.run_congr` in sturdy-fixpoint-lean. A run of the
fixpoint algorithm gives the same result in every global state that agrees on what it read. So a clean round is a
round in the final heap that changes nothing, which is what the confirming round would compute. The class-state tables
of `Opts` 7 do not make a round dirty. Class initialization reads an entry before it grows it, in every round (281
times in each javacc round), so the tables are still compared at the ends of two rounds, as before.

On javacc the switch saves nothing. Round 4 is dirty: 6 cells grow after the round read them (round 1: 613, round 2:
2,524, round 3: 154). The confirming round 5 is the first clean one. The early end only helps when the last round
that grows the heap writes every cell before reading it.

**Results** (javacc with an 1,800 s limit, run two at a time on 4 cores):

| | Time | Rounds | Evaluated | P | R | Edges |
|---|---|---|---|---|---|---|
| before (default switches) | 666–695 s | 5 | 41.2 M | 0.593 | 0.955 | 12,769 |
| before, `-XX:-DontCompileHugeMethods` | 558–564 s | 5 | 41.2 M | | | |
| now, default (4,5,7,8,11,13) | 551–557 s | 5 | 41.4 M | 0.593 | 0.954–0.955 | 12,761–12,769 |
| now, without 5 (4,7,8,11,13) | 519–530 s | 5 | | 0.593 | 0.955 | 12,785 |
| now, without 11 (4,5,7,8,13) | 911 s | 5 | 63.8 M | 0.594 | 0.954 | 12,751 |
| now, without 7 (4,5,8,11,13) | Timeout | 2 | | 0.593 | 0.955 | 12,785 |

proguard (still in round 1 at every limit):

| | Limit | Evaluated | P | R | Edges |
|---|---|---|---|---|---|
| before (default switches) | 600 s | 19.9 M | 0.394 | 0.090 | 4,796 |
| now, default | 600 s | 23.7 M | 0.393 | 0.091 | 4,842 |
| now, default | 1,800 s | 87.2 M | 0.395 | 0.268 | 14,250 |
| now, without 5 | 1,800 s | 73.3 M | 0.392 | 0.091 | 4,856 |

* Items 5 to 7 make each evaluation about 17–20% faster: javacc runs in 551–557 s instead of 666–695 s, and proguard
  evaluates 19% more instructions in 600 s. Most of this comes from compiling `eval`: the earlier run with
  `-XX:-DontCompileHugeMethods` alone was as fast.
* Switches (item 2): the default stays the fastest combination that uses the cache across rounds. Without 11 (restarts
  only at method entries), javacc evaluates 55% more instructions and needs 911 s. Without 7, it does not finish
  round 2 within 1,800 s. Without 5, javacc is 5–7% faster at the same recall, so the cache across rounds currently
  does not pay for its read tracking on javacc. It is kept as the default until more projects are measured.
* Precision and recall are unchanged.
* Nondeterminism: the default runs of javacc differ in 8 true edges (`RChoice.CompressChoices` after pc 55). Some runs
  find them, others do not, with the same code and switches. The iteration order depends on identity hash codes
  (e.g., of OPAL's `Method`), so the result of the cache across rounds depends on the order: an order-dependent
  unsoundness that remains to be found.

### The `topmost` fixpoint algorithm

Switch 14 analyzes JVM bytecode with `fix.iter.topmost` instead of `fix.iter.innermost`. `topmost` iterates only on
the call at the bottom of the stack: if any frame was looping (its cache entry grew) during a run, the whole run is
repeated. `innermost` repeats each looping frame on its own. `Topmost` now supports the switches of `innermost` that
make sense for it (shared in the trait `StackOptions`):

* **Restarts** (switches 8 and 11). A frame that `StackedStates` restarts is analyzed again with the joined in-state,
  from the state before the frame. The looping flag is restored to its value before the frame, because what the frame
  and the frames above it found to be looping is analyzed again.
* **Per-frame stability** (switch 4). Every frame that does not depend on a frame below it is marked stable (as in
  `innermost`), not only the bottom call. In both cases this happens only if nothing has been looping since the
  iteration of the bottom call started.
* Switches 5, 6, 7, 10 and 12 are options of `StackedStates` or the interpreter alone, and work unchanged.

Soundness: `Iter.solve_sound` in sturdy-fixpoint-lean already covers the strategy `topmost` with any `Restart` rule and
`Stability.perFrame`. The global flag `someComponentIsLooping` covers the per-frame `looping` flags of the model.

**Results** (javacc with an 1,800 s limit, two runs at a time; switches 5, 7 and 13 in every row):

| Strategy, switches | Time | Rounds | P | R | TP | Edges |
|---|---|---|---|---|---|---|
| innermost, default (4,5,7,8,11,13) | 551–557 s | 5 | 0.593 | 0.954–0.955 | 7,570–7,578 | 12,761–12,769 |
| topmost, plain (5,7,13,14) | 490 s | 2 | 0.593 | 0.955 | 7,578 | 12,785 |
| topmost, + per-frame stability (4) | 452 s | 2 | 0.593 | 0.955 | 7,578 | 12,785 |
| topmost, + restarts (8,11) | 158 s | 2 | 0.600 | 0.953 | 7,563 | 12,606 |
| topmost, all (4,5,7,8,11,13,14) | 153 s | 2 | 0.600 | 0.953 | 7,563 | 12,606 |

proguard (1,800 s limit; every run is still in round 1):

| Strategy, switches | Outcome | P | R | Edges |
|---|---|---|---|---|
| innermost, default | Timeout, 87.2 M evaluated | 0.395 | 0.268 | 14,250 |
| topmost, all | Timeout, 51.4 M evaluated | 0.395 | 0.094 | 4,991 |
| topmost, plain | out of memory after 6 min (4 GB) and 11 min (8 GB) | | | |
| topmost, + per-frame stability | out of memory after 6 min (4 GB) | | | |

* `topmost` needs 2 rounds of the global heap on javacc, `innermost` needs 5. A `topmost` round ends only when the
  whole program has converged in the round's heap, so most of the heap's growth happens within the first round.
* Restarts make `topmost` 3× faster: a loop whose head is restarted with the joined state is not repeated from the
  bottom call. With all switches, `topmost` is 3.6× faster than `innermost`.
* With restarts, `topmost` finds 179 fewer edges, the 15 true ones all in `org.javacc.utils.TemplateBuilder`. This is
  an unsoundness of restarts with cache entries that are read while unstable (`storeIntermediateOutput`). In
  `process`, pc 0 is both the method entry and a loop head, and `processIf` calls `process` recursively. The run of
  `process` that is restarted stores unstable entries for `processIf` that contain the recurrent call of `process`
  answered with ⊥. After the restart, the joined run of `process` reads these entries instead of analyzing
  `processIf` again, so the code of `processIf` after pc 77 and `process` pc 31 are never reached. `innermost` repeats
  the frame of `processIf`, so the stale entries are replaced. Two fixes were tried and reverted:
  * outdating, on a restart, the unstable entries of the abandoned run that depend on the restarted frame or above:
    the containing entries depend on a frame of unknown height (they read entries whose dependency is unknown), so
    they stay readable, and the 15 edges stay missing;
  * also outdating every unstable entry that contains an outdated one: the 15 edges are found, but javacc does not
    finish within 1,800 s with either strategy (16–23 M invalidations; `innermost` stops in round 2 with R 0.918).

  The Lean model (sturdy-fixpoint-lean, `Config.readUnstable`) now reads unstable entries, and `Iter.solve_sound`
  covers it. The model stays sound because it records the set of calls on which each entry depends, and removes the
  entries that depend on a frame that is restarted or abandoned (`popUnstable`, `popUnstable_ok`).
  `StackedStates` only records the lowest height, so it does not meet this condition. A variant of the model that keeps
  these entries returns a result below the least fixpoint on the same pattern (`IterationExample.lean`, `pprog`).
* On proguard, `topmost` is worse. Without restarts it runs out of memory. With restarts it evaluates 41% fewer
  instructions than `innermost` in the same time and reaches a third of its recall, because each iteration repeats the
  run from the bottom call. `innermost` stays the default.

### `StackedFrames` with `innermost` and `topmost`

The former switch 15 (removed after these measurements) made the analysis use the stack `StackedFrames`
(`StackConfig.StackedCfgNodes`) instead of `StackedStates`, with `innermost`, or with `topmost` when 14 was also set. `StackedFrames` keeps one in-cache and one
out-cache entry per fixpoint node, shared by all calls of the node, and supports none of the switches 5, 8 and 10.
As it does not finish the first round on javacc, the switch was removed.
Soundness: `Frames.innermost_sound` and `Frames.topmost_sound` in sturdy-fixpoint-lean.

javacc, 1,800 s limit, two runs at a time, precision and recall computed with JCG
(`jcg.QualitasPrecisionRecall`; the ground truth has 7,834 edges):

| Stack, strategy, switches | Outcome | P | R | TP | Edges |
|---|---|---|---|---|---|
| StackedFrames, innermost (7,13,15) | Timeout in round 1 | 0.454 | 0.051 | 399 | 878 |
| StackedFrames, topmost (7,13,14,15) | Timeout in round 1 | 0.454 | 0.051 | 399 | 878 |
| StackedStates, innermost (default 4,5,7,8,11,13) | Completed(5), 66 s | 0.589 | 0.973 | 7,623 | 12,932 |
| StackedStates, topmost (4,5,7,8,11,13,14) | Completed(6), 114 s | 0.587 | 0.951 | 7,448 | 12,692 |

With `StackedFrames`, the analysis reaches 16,151 distinct instructions in 30 minutes; with `StackedStates` it
reaches 89,902. The stack samples show the cause: methods with loops and recursion, such as
`JavaCharStream.UpdateLineColumn`, `FillBuff` and `JavaCCParserTokenManager.jjMoveNfa_0`, appear as 60 to 128 nested
instances of the same frame. A call whose in-state the in-cache of its frame does not cover widens the in-cache and
pushes a new instance, so the recursion is not cut off. All instances share the out-cache entry, so growth from one
instance makes the others unstable, and `innermost` iterates them again. `UpdateLineColumn` was entered 31 million
times. `topmost` does not change this: in 30 minutes it never finishes the first iteration of the bottom call.

### Recall lost between rounds (`Opts` 5): removing the callers of removed cache entries

With `StackedStates`, `topmost` found 175 fewer true edges on javacc than `innermost` (R 0.951 vs. 0.973), although
both reach the same 89,902 instructions. The edges were found in an early round and missing from the final call
graph. With `Opts` 5, the call graph logs the edges per cache entry (fixpoint node and in-state). At the end of a
round, `invalidateReads` removes the entries that are not stable or that read a changed heap value, and their logs.
The final graph is the union of the logs that remain. A stable entry that is kept is reused by the next round without
being recomputed. If its computation went through an entry that was removed, no later round reaches the removed node
in that in-state again. The logged edges of the removed node are then lost. For example, on javacc the stable entry of
the loop head at pc 347 of `ParserCodeGenerator.buildPhase1Routine` was kept after round 3, but the entry of the loop
head at pc 441 it calls was removed. Neither that entry nor anything below it (`phase1ExpansionGen`) was entered in
rounds 4 and 5. `innermost` lost edges this way as well: a diagnostic that compares the final graph with the edges of
all rounds counted 126 missing edges with `innermost`. Removing the stable entries whose `dependencies` list a removed
entry (876 such links in the last round with `topmost`) is not enough. A read of a stable entry adds no dependency,
and a later computation can replace an entry under the same key.

Fix: `StackedStates` records, per fixpoint node and in-state, the nodes and in-states its computations called directly,
whether they computed them, read their cache entries or called them recurrently. These sets accumulate until the key is
invalidated. `invalidateReads` removes every entry that can reach a removed entry in this graph, transitively and
through nodes without a cache entry. With this fix, the edges of all rounds are contained in the final call graph on
javacc for both strategies.

javacc, 1,800 s limit, two runs at a time, JCG:

| Strategy (switches) | Before: outcome | P | R | TP | After: outcome | P | R | TP |
|---|---|---|---|---|---|---|---|---|
| innermost (4,5,7,8,11,13) | Completed(5), 66 s | 0.589 | 0.973 | 7,623 | Completed(5), 96 s | 0.589 | 0.973 | 7,625 |
| topmost (4,5,7,8,11,13,14) | Completed(6), 114 s | 0.587 | 0.951 | 7,448 | Completed(4), 161 s | 0.589 | 0.973 | 7,625 |

The fix costs time: more entries are removed and recomputed in the next round (+45% for `innermost`, +41% for
`topmost`). With it, `topmost` and `innermost` compute the same call graph (12,935 edges).

## Changes to the analysis needed for the corpus

* `GenericInterpreter.createStringObj` builds JDK 8 strings (`char[] value`) when `String` has no `coder` field.
  Without this, every Java 8 project failed at its first string literal.
* `jsr`, `jsr_w` and `ret` are implemented. `jsr` pushes the return address as an int. `ret` jumps to the return
  sites of the subroutine that contains it, choosing among them by the address in the local variable. When the
  address is unknown (a join of addresses), all of these return sites are possible. batik-1.7 then reports a
  harmless "may fail: Expected ref but got Int32(0)" on such an infeasible path.

## Reproducing

Requirements: the LFS files of `src/test/resources/qualitas`, and the JDKs of the projects:

```bash
# download Temurin 8u342-b07 and 25.0.3+9 (the JDKs of the Docker image of JCG) into sturdy-jvm-bytecode/qualitas-jdks
# and set their line numbers to pc + 1 with adjust_linenumber_to_pc, as the Dockerfile of the image does
sbt sturdy_jvm_bytecode/prepareQualitasJdks
```

`JDK8_HOME` and `JDK25_HOME` default to these JDKs; in the Docker image of JCG, set them to `$JDK8` and `$JDK25`.
The harness and the test sources need JDK 21 (`sun.misc.Unsafe.shouldBeInitialized` was removed in JDK 22); the JDK 25 is only
read for its class files.

```bash
# export the test classpath once (then run the projects with plain java, in parallel if you like)
sbt "project sturdy_jvm_bytecode" "export Test/fullClasspath" | tail -1 > cp.txt
```

```bash
# analyze (one or more projects; output: <p>-callgraph.csv.gz, <p>.meta.tsv, and the diagnostics <p>.visited.tsv,
# <p>.receivers.tsv, <p>.entries.tsv)
CG_TIMEOUT=600 java -Xmx4g -Xss64m -cp "$(cat cp.txt)" sturdy.language.bytecode.QualitasCallGraphs out antlr-4.13.2
```

```bash
# precision/recall as JCG computes it (<p>-package-precision-recall.json, the classifications
# <p>-package-<scope>-<metric>.csv.gz, and the summary precision-recall-package.json in out/)
java -Xmx8g -cp "$(cat cp.txt)" sturdy.language.bytecode.jcg.QualitasPrecisionRecall out --false-negative-closure-size
```

```bash
# the diagnosis of the call sites at the false-negative boundary (out/diagnosis-package.json)
java -Xmx8g -cp "$(cat cp.txt)" sturdy.language.bytecode.jcg.QualitasDiagnosis out
```
