# `ModelCorrectnessTest`: the models of JDK methods against a deep analysis of their bytecode

Source: `ModelCorrectnessTest.scala` (object `ModelCorrectnessTargets`, class `ModelCorrectnessTest`),
`ModelCorrectnessCoverageTest.scala` (every model, see [Coverage](#coverage-every-model-of-the-analysis)) and
`ModelCorrectness.scala` (the deep analysis `ProbeAnalysis`, the abstract garbage collection `AbstractGC`, the
observations `Observer` and the comparison `Comparison`). The targets are in
`src/test/java/sturdy/language/bytecode/programs/ModelCorrectnessTargets.java`. The models are described in
[`LIBRARY_MODELS.md`](../../../../../../LIBRARY_MODELS.md#models-of-jdk-methods).

[`JDKModelsTest`](JDKModelsTest.md) tests the models against the *concrete* interpreter: on the runs of its targets,
the abstract state after a model must describe the concrete state. This suite tests the models against the
*analysis of the JDK's bytecode*: the model of a JDK method must describe at least everything that the analysis
finds when it analyzes the method's bytecode instead (the "deep" analysis). It covers all inputs that the analysis
describes, not only the runs of the targets, and it checks the effects of a model that a run does not show (e.g.,
an exception that the targets never provoke, a callback that a model forgets).

## The correctness property of the models

Let `D` be the deep analysis of a JDK method `m` (the abstract interpreter on the bytecode of `m` and of the JDK
methods it calls) and `M` the model of `m`. Both map an abstract input state (receiver, arguments, heap) to abstract
outcomes: the normal return with a result and a heap, and the exceptional return with an exception and a heap, plus
the methods of the program that they call (callbacks). The deep analysis is sound by construction (the soundness of
the analysis of bytecode follows from the compositional soundness proof, see
[`JAVA_ANALYSIS.md`](../../../../../../JAVA_ANALYSIS.md)): `γ(D(σ)) ⊇ m(γ(σ))`. A model is correct if it is sound
as well, `γ(M(σ)) ⊇ m(γ(σ))`. The suite checks the sufficient condition

> for all related inputs `σd ~ σm`: `GC(M(σm)) ⊒ GC(D(σd))`

on the observations defined below, i.e., a simulation: if the inputs are related, the outcomes are related.

* **Related inputs.** The model and the deep analysis start from different representations of the same JDK objects
  (the models summarize a collection by its contents, `AbstractCollection`/`AbstractMap`, the deep analysis keeps the
  JDK's fields and arrays). Both run the same target program up to the probe, so the inputs of the probe are the
  outcomes of the calls before it (with models, or deep). The suite checks that the inputs are related (otherwise the
  test fails with "the inputs of the probe differ", which is a finding about the models of the earlier calls).
* **Abstract garbage collection.** The heaps after the call contain intermediate objects (the iterators, arrays and
  nodes that the JDK's bytecode allocates and drops). The comparison only considers the cells that are reachable
  from the GC roots: the receiver, the arguments, and the result (normal return) or the exception (exceptional
  return). Cells of the JDK's objects are reached through their fields and array elements, cells of the models'
  summaries through the container's slots (`Slot.Elements`, `Slot.Keys`, ...) and the views' backing collection.
* **Observations.** The two heaps have different shapes, so they are compared through what the program can observe:
  * objects that the *program* allocated keep their identity (allocation site) in both analyses: an observation of
    one is the object itself, and the state of its fields is compared field by field;
  * objects that the *JDK or the model* allocated are observed by their class (the deep class must be a subtype of
    the model's class) and their *contents*: the program objects, strings, class objects and exceptions that they reach
    through JDK objects (an `ArrayList` is observed by its elements, a `HashMap` by its keys and values, an iterator
    by the collection that it iterates);
  * nullness and unknown values; exceptions by their class; the program methods that are called (callbacks): the
    calls of the JDK's bytecode and of the models, not the calls of the program's methods among themselves inside a
    callback (which the fixpoint does not repeat for a callback that it analyzed before with the same input).
* **Order.** An observation of the model must describe the deep one: every program object of the deep observation is
  in the model's, every JDK object of the deep observation fits a JDK object of the model with contents that cover
  the deep contents, null only if the model may be null, an exception class only if the model may throw it, a
  callback only if the model calls it. Unknown values (⊤) of the model describe everything.

## Why some differences are not violations

The deep analysis is sound, but less precise than the models in some places: a difference that comes from its
imprecision is *inconclusive*, not a violation. The suite classifies these differences automatically:

* **Unknown and default values.** A value that is unknown to the deep analysis, or a null that may be the default
  value of a JDK field or array element (see below), is reported as inconclusive.
* **Exceptions of the JVM and of nested models.** A `NullPointerException`, `ArrayIndexOutOfBoundsException`,
  `ClassCastException`, ... that the JVM raises inside the JDK's bytecode, or that a model of a nested call throws,
  depends on invariants of the JDK's objects (an index within the array of an `ArrayList`, a non-null `table` of a
  `HashMap`) that the deep analysis does not know: inconclusive. Exceptions that the JDK throws explicitly (`new
  NoSuchElementException(...)`) are compared. `Error`s are ignored (the analysis ignores them, see
  [Soundness assumptions](../../../../../../JAVA_ANALYSIS.md#soundness-assumptions)).
* **Strings.** The deep analysis abstracts the contents of strings it computes less precisely than the models.
* **Exceptions on infeasible paths.** The deep analysis throws some exceptions of the JDK on paths that cannot be
  taken: the JDK passes constant capacities and names to its own methods, calls `next()` after `hasNext()`, indexes
  within the size, holds the locks it releases, and runs after the VM's initialization; the deep analysis abstracts
  numbers, strings and the VM's state by unit values. Other exceptions are excluded by an assumption of the models
  (no concurrent modification, bounded sizes, see
  [Assumptions of the models](../../../../../../LIBRARY_MODELS.md#assumptions-of-the-models)).
  `ModelCorrectness.infeasibleThrows` lists the JDK methods that throw these exceptions, with the reviewed reason; an
  entry does not apply to the probed method itself, whose exceptions the model must describe, only to the JDK methods
  that it calls. The coverage test fails if no entry of a reason is used (per reason, as the deep analysis is not
  deterministic in every detail: the order of its sets of objects varies between runs).
* **Outcomes the model does not have.** If the deep analysis throws exception classes that the model does not, its
  exceptional heap is compared only by the exceptions; the deep heap of such a path (e.g., the partial state before
  a `ConcurrentModificationException`) is inconclusive.

The remaining differences are violations. A violation that a review traced to the imprecision of the deep analysis
is listed in `ModelCorrectnessTargets.justified` (per target) or `ModelCorrectnessCoverage.justified` (per model) with
its reason (e.g., `ArrayList.sort` throws a
`ConcurrentModificationException` only if the comparison modifies the list, which the deep analysis cannot exclude
because it abstracts `modCount` by a unit value). A test fails on a violation that is not justified, and also on a
justification that justifies nothing (the list cannot go stale).

## The deep analysis

`ProbeAnalysis` is an `AbstractInterpreter.Instance` with a flow-sensitive heap (`globalHeap = false`), so that the
heaps before and after the probe are distinct. With `deep = false` it is the analysis with the models; with
`deep = true` it analyzes the JDK's bytecode as follows:

* **Probe.** The probe is the last invoke instruction of a target (a public static method without parameters). The
  analysis records the arguments and heap before the call, and every return (result, heap) and throw (exception,
  heap) of the call, and the program methods that it calls.
* **No models, no summaries of containers.** `invokeModel` analyzes the bytecode of every JDK method that has a body,
  except for the *leaf classes*: strings, string builders, boxes, `Math`, `Class`, `Arrays`, `Objects`, reflection
  and method handles. Their bytecode works on characters and numbers, which the analysis abstracts by unit values,
  so it would explore every path of, e.g., the formatting of an exception message. Their models are tested against
  the concrete interpreter (`JDKModelsTest`). The models' summaries of JDK containers are off
  (`summarizesContainers = false`), so a JDK collection is an object with the JDK's fields and arrays.
* **Static initializers.** Only the JDK's static initializers that only allocate (call constructors) are run; the
  others would run large parts of the JDK (e.g., the system properties).
* **Analysis contexts.** The allocations in the JDK's bytecode, and the objects and arrays that the models of nested
  calls allocate there (e.g., the array of `Array.newInstance` in `Arrays.copyOf`), are distinguished by the call
  site of the program that entered the JDK (`Site.InContext`), so that two `ArrayList`s of the program do not share
  their arrays. The fixpoint analyzes the JDK's methods separately per call site of the program as well
  (the context of the invocations, `GenericInterpreter.calleeContext`, which is the context of `FixIn.Jump`): otherwise it analyzes a JDK method once for all its
  calls, with the join of their heaps, and an item that a later call adds to a map would be in the map at an earlier
  call.
* **Default values.** The heap updates of the analysis are weak, so the initial `null` of a JDK field remains after
  the constructor stored a value, and a read of an element of an `ArrayList`'s array also reads its free slots. The
  deep analysis initializes the fields of class types that the JDK declares, the elements of arrays of objects
  that the JDK allocates, the JDK's static fields of class types (whose static initializers it does not run), and the
  results of library methods without bytecode or model, with `null` and a marker object (`ProbeAnalysis.Default`): a null that comes with the marker
  may be such a default value, and its differences are inconclusive. A call on the marker dispatches nowhere (it
  stands for null).
* **Reference tests.** The analysis abstracts booleans by the unit domain, so every branch may go either way. The deep
  analysis decides the null tests (`ifnull`, `ifnonnull`) and the reference comparisons (`if_acmpeq`, `if_acmpne`) of
  the JDK's bytecode where the abstract references decide them, e.g., `HashMap.putVal` does not take the path of an
  empty bin for a bin that holds a node. It records the successors that it takes at each reference test for values
  other than the default values (`ProbeRecord.referenceTests`): an exception that the JDK's bytecode throws only on
  paths through a successor that it took for a default value is inconclusive.
* **Budget.** Each analysis evaluates at most 2,000,000 instructions and runs at most 30 seconds.

`AbstractInterpreter` has two hooks for the suite: `summarizesContainers`, and arrays of length 0 (the JDK's shared
empty arrays) have no elements in `AbstractArrayOps.inBounds`, so that the deep analysis does not write into
`ArrayList`'s `EMPTY_ELEMENTDATA`.

## Coverage: every model of the analysis

`ModelCorrectnessCoverageTest` tests every model that the analysis applies: each operation of the interfaces of the
models that does not decline (`MethodModels.key`) and each rule of the library summaries by its name (`SummaryModels.key`,
e.g. `summary Thread.setDaemon`).

* **Discovery.** The analysis with the models runs every target of the coverage test of the models
  (`ModelCoverage.targetClasses`, which apply every operation and summary) and of `ModelCorrectnessTargets`. A
  listener of the models records, for every model that the analysis applies, the call sites of the program that
  entered the library at the time (also inside the methods that the target calls). Each such call site is a *probe*
  of the model. Calls by `invokedynamic` are no probes.
* **Plan.** For each model, the cheapest probe (by the time of the target's analysis with the models, then by the size
  of the target; probes where the model is applied only within another model, e.g., the constructor of an enum
  constant in the initialization that `Enum.valueOf` triggers, come last, as the deep analysis may not reach them), unless a probe chosen for another model applies it already. Each probe of the plan is a test ("the
  models are correct at ..."), which fails on a violation that no reviewed justification
  (`ModelCorrectnessCoverage.justified`, per model) or exception of an infeasible path
  (`ModelCorrectness.infeasibleThrows`) explains.
* **Tested.** A probe tests the models that the analysis with the models applies while it runs, and that the deep
  analysis does not apply (it analyzes their bytecode instead). A model whose probe did not test it (the deep analysis
  does not reach the probe, runs out of time, or applies the model as well) is tried at its next probes, up to three.
* **The coverage test** ("every model of the analysis is tested by a probe") fails if a model is not tested by a probe
  whose comparison found no violation, unless it is excluded with a reason: the models of method handles,
  reflection, `Class` and the XML parsers (`notDeep`: the deep analysis of their bytecode works on the VM's metadata
  or does not finish), the models of native methods (no bytecode), the models that the deep analysis applies as well
  (those of its leaf classes, at the JDK's calls of their methods), and the models in `ModelCorrectnessCoverage.untested`
  with the reason why no probe tests them. It also fails on a violation at a further probe, and on stale entries of
  `justified`, `untested` and `infeasibleThrows`.

With `-Dreport=<file>`, the coverage test writes the outcome of every probe (status, models, violations) and the
models that are not tested to a TSV file.

## Results

66 targets: `ArrayList` (add, get, set, remove, contains, indexOf, toArray, copy, addAll, iterator, clear, sort,
forEach, removeIf), `LinkedList`, `ArrayDeque`, `HashMap` (put, get, remove, containsKey, getOrDefault,
putIfAbsent, keySet, values, putAll, computeIfAbsent, the entry iterator), `HashSet`, `TreeMap`, `TreeSet`,
`LinkedHashMap`, `PriorityQueue`, `Vector`, `Stack`, `Collections` (sort, unmodifiableList, singletonList), `List.of`,
`Map.of`, `Arrays` (asList, copyOf, fill), `Objects.requireNonNull`, `Optional`, `String.valueOf`,
`StringBuilder.append`, `ExecutorService.submit`, `Future.get` and `Enum.valueOf`.

All targets pass. The deep analysis analyzes between 2 and 57 JDK methods per probe. The suite found one bug in
the models: `PriorityQueue.poll` and `remove()` did not call `compareTo` (or the comparator) on the remaining elements,
which `siftDown` does when it restores the heap; a side effect of `compareTo` was missed. The models now compare the
elements of the queue (`AbstractJDKModels.restoreHeap`). The justified differences (`ModelCorrectnessTargets.justified`)
are in 6 targets (`linkedHashMapPut`, `treeMapGet`; `futureGet`, `futureGetTimeout` and `futureGetFailing`, as the
deep analysis does not run the tasks of a `ThreadPoolExecutor`; `enumValueOfMissing`); the infeasible exceptions of the JDK in `arrayDequePush`,
`collectionsSort`, `hashMapPutAll` and `stackPop` are in `ModelCorrectness.infeasibleThrows`.

**Coverage.** The analysis applies 906 models on the targets (operations and summary rules). About 607 are tested
by a probe whose comparison passes; 218 are excluded as `notDeep` (method handles, reflection, `Class`, XML parsers),
18 are models of native methods, 29 are applied by the deep analysis as well (the leaf classes: `String`,
`StringBuilder`, `Integer`, ...), and 37 are listed in `untested` (the deep analysis does not return from the
construction of an `EnumSet` or `EnumMap`, or does not finish within 30 seconds for `DriverManager`, `ServiceLoader`,
formatting and printing, regular expressions and `Runtime.exec`). The plan has 659 probes.

The coverage test found these bugs in the models, which are fixed:

* `HashMap`, `HashSet` and `ConcurrentHashMap` call `compareTo` of `Comparable` keys when a bin of colliding keys
  is a tree; the models called only `hashCode` and `equals` (also `Set.copyOf`, which copies into a `HashSet`).
* `computeIfAbsent`, `computeIfPresent`, `compute` and `merge` of a `ConcurrentHashMap` throw
  `IllegalStateException("Recursive update")` where a `HashMap` throws `ConcurrentModificationException`.
* The views of sorted maps and sets (`subMap`, `headSet`, ...) compare the keys with their bounds; the models did not
  keep the bounds.
* `Reference(referent, queue)` dropped the queue.
* The future of `ScheduledExecutorService.schedule` (an inner class of `ScheduledThreadPoolExecutor`) refers to the
  executor.

The differences that the review traced to the deep analysis are listed in `ModelCorrectnessCoverage.justified` (about
20 models: the deep analysis is less precise for strings, the int fields of the JDK's objects, `Unsafe` accesses of
`ConcurrentHashMap`, weak updates of `clone`, and empty containers), and the exceptions on infeasible paths in
`ModelCorrectness.infeasibleThrows`.

## How to run

```
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.ModelCorrectnessTest"
```

The run takes about 15 seconds (after compilation). The coverage test takes about 30 minutes:

```
sbt -Dreport=/tmp/models.tsv "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.ModelCorrectnessCoverageTest"
```

Each test reports the probe, the number of returns and throws and the live cells of the garbage-collected heaps of
both analyses, the number of JDK methods that the deep analysis analyzed, up to 8 inconclusive comparisons, and the
justified differences. A new model is tested by the coverage test once a target of the coverage test of the models
applies it; to test a model in detail, add a target to `ModelCorrectnessTargets.java` whose last invoke instruction
calls the modeled method.
