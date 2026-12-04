# Call-graph precision and recall of the constant analysis on the Qualitas corpus

This file reports how precise and complete the call-site edges of the JVM bytecode constant analysis
(`ConstantAnalysis.Instance`, with a global heap) are. They are compared with the dynamic call graphs in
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
* **Budget.**
  * 600 s per project, with the rounds of the global heap run until a fixpoint or the timeout.
  * A timed-out project reports the edges of the rounds it finished, plus those of the round that was running.
  * 4 GB heap per project; commons-collections needs 11 GB.
* **Ground truth.**
  * `GroundTruth.java` reads the edges from the calling-context tree in `<project>-callgraph.json.gz`.
    These edges are the same as those in the CSV.
  * The jars are preprocessed so that line = pc + 1. The pcs of OPAL and of the ground truth agree.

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

`boundary.py` and `diagnose.py` rank the causes of false negatives by their impact.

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

## Changes to the analysis needed for the corpus

* `GenericInterpreter.createStringObj` builds JDK 8 strings (`char[] value`) when `String` has no `coder` field.
  Without this, every Java 8 project failed at its first string literal.
* `jsr`, `jsr_w` and `ret` are implemented. `jsr` pushes the return address as an int. `ret` jumps to the return
  sites of the subroutine that contains it, choosing among them by the address in the local variable. When the
  address is unknown (a join of addresses), all of these return sites are possible. batik-1.7 then reports a
  harmless "may fail: Expected ref but got Int32(0)" on such an infeasible path.

## Reproducing

Requirements: the LFS files of `src/test/resources/qualitas`, a JDK 25 and a JDK 8 installation, and Python 3.

```bash
# export the test classpath once (then run the projects with plain java, in parallel if you like)
sbt "project sturdy_jvm_bytecode" "export Test/fullClasspath" | tail -1 > cp.txt
```

```bash
# analyze (one or more projects; output: <p>.edges.tsv, <p>.meta.tsv, and the diagnostics <p>.visited.tsv,
# <p>.receivers.tsv, <p>.entries.tsv)
JDK8_HOME=/usr/lib/jvm/java-8-openjdk-amd64 JDK25_HOME=/usr/lib/jvm/java-25-openjdk-amd64 CG_TIMEOUT=600 \
  java -Xmx4g -Xss64m -cp "$(cat cp.txt)" sturdy.language.bytecode.QualitasCallGraphs out antlr-4.13.2
```

```bash
# ground truth (per project: the edges, and the application call sites that own the callbacks from the library)
Q=sturdy-jvm-bytecode/src/test/resources/qualitas
for p in $(ls $Q); do
  re=$(python3 -I -c "import json,sys;print(json.load(open(sys.argv[1]))['compare_package'])" $Q/$p/$p.conf)
  java sturdy-jvm-bytecode/src/test/callgraphs/GroundTruth.java $Q/$p/Dynamic/$p-callgraph.json.gz gt/$p.tsv "$re" gt/$p.owners.tsv
done
```

```bash
# precision/recall (results.json plus <p>.tp/fp/fn.tsv in out/) and the FP/FN reasons
python3 -I sturdy-jvm-bytecode/src/test/callgraphs/evaluate.py sturdy-jvm-bytecode/src/test/resources/qualitas gt out out/results.json
# the FN boundary with the closures (boundary.py) and the diagnosis of its call sites (needs javap)
python3 -I sturdy-jvm-bytecode/src/test/callgraphs/boundary.py sturdy-jvm-bytecode/src/test/resources/qualitas gt out out/boundary.json
python3 -I sturdy-jvm-bytecode/src/test/callgraphs/diagnose.py sturdy-jvm-bytecode/src/test/resources/qualitas gt out out/diagnosis.json
python3 -I sturdy-jvm-bytecode/src/test/callgraphs/breakdown.py out out/breakdown.json $(ls sturdy-jvm-bytecode/src/test/resources/qualitas)
```
