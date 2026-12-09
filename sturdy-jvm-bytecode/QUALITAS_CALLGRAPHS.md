# Call-graph precision and recall of the constant analysis on the Qualitas corpus

This file reports how precise and complete the call-site edges of the JVM bytecode constant analysis
(`AbstractInterpreter.Instance`, with a global heap) are. They are compared with the dynamic call graphs in
`src/test/resources/qualitas/<project>/`.

## Setup

* **Program.**
  * The analysis starts at `Entrypoint.main(String[])` in `entrypoint.jar`. Its classpath is the jars listed in
    the project's `.conf` file, followed by the JDK.
  * Java 25 projects use the class files from the jmods of JDK 25. Java 8 projects use JDK 8's `rt.jar`, `jce.jar`,
    `jsse.jar` and `charsets.jar`.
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
  * The jars are preprocessed so that line = pc + 1. The pcs of OPAL and of the ground truth agree.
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

### Fixpoint algorithm: restarts instead of unfolding (`Opts` 8, 10 and 11)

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
  0.43 to 0.13, see "Loop heads: restarts within an invocation" below). Without 11, `Opts` 10 widens the request of a
  loop head with the in-state of its active frame and pushes a new frame with the joined in-state, keeping the frames
  above (a stack widening).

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

## Changes to the analysis needed for the corpus

* `GenericInterpreter.createStringObj` builds JDK 8 strings (`char[] value`) when `String` has no `coder` field.
  Without this, every Java 8 project failed at its first string literal.
* `jsr`, `jsr_w` and `ret` are implemented. `jsr` pushes the return address as an int. `ret` jumps to the return
  sites of the subroutine that contains it, choosing among them by the address in the local variable. When the
  address is unknown (a join of addresses), all of these return sites are possible. batik-1.7 then reports a
  harmless "may fail: Expected ref but got Int32(0)" on such an infeasible path.

## Reproducing

Requirements: the LFS files of `src/test/resources/qualitas`, a JDK 25 and a JDK 8 installation, and OPAL
7.0.1-SNAPSHOT, the version of JCG, in the local ivy repository:

```bash
git clone https://github.com/opalj/opal && cd opal && git checkout develop && sbt publishLocal
```

```bash
# export the test classpath once (then run the projects with plain java, in parallel if you like)
sbt "project sturdy_jvm_bytecode" "export Test/fullClasspath" | tail -1 > cp.txt
```

```bash
# analyze (one or more projects; output: <p>-callgraph.csv.gz, <p>.meta.tsv, and the diagnostics <p>.visited.tsv,
# <p>.receivers.tsv, <p>.entries.tsv)
JDK8_HOME=/usr/lib/jvm/java-8-openjdk-amd64 JDK25_HOME=/usr/lib/jvm/java-25-openjdk-amd64 CG_TIMEOUT=600 \
  java -Xmx4g -Xss64m -cp "$(cat cp.txt)" sturdy.language.bytecode.QualitasCallGraphs out antlr-4.13.2
```

```bash
# precision/recall as JCG computes it (<p>-package-precision-recall.json, the classifications
# <p>-package-<scope>-<metric>.csv.gz, and the summary precision-recall-package.json in out/)
JDK8_HOME=/usr/lib/jvm/java-8-openjdk-amd64 JDK25_HOME=/usr/lib/jvm/java-25-openjdk-amd64 \
  java -Xmx8g -cp "$(cat cp.txt)" sturdy.language.bytecode.jcg.QualitasPrecisionRecall out --false-negative-closure-size
```

```bash
# the diagnosis of the call sites at the false-negative boundary (out/diagnosis-package.json)
java -Xmx8g -cp "$(cat cp.txt)" sturdy.language.bytecode.jcg.QualitasDiagnosis out
```
