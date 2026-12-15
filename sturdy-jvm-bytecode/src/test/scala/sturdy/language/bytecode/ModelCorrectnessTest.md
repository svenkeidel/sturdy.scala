# `ModelCorrectnessTest`: the models of JDK methods against a deep analysis of their bytecode

Source: `ModelCorrectnessTest.scala` (object `ModelCorrectnessTargets`, class `ModelCorrectnessTest`) and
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
  * nullness and unknown values; exceptions by their class; the program methods that are called (callbacks).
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
* **Outcomes the model does not have.** If the deep analysis throws exception classes that the model does not, its
  exceptional heap is compared only by the exceptions; the deep heap of such a path (e.g., the partial state before
  a `ConcurrentModificationException`) is inconclusive.

The remaining differences are violations. A violation that a review traced to the imprecision of the deep analysis
is listed in `ModelCorrectnessTargets.justified` with its reason (e.g., `ArrayList.sort` throws a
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
* **Allocation contexts.** The allocations in the JDK's bytecode are distinguished by the call site of the program
  that entered the JDK (`Site.InContext`), so that two `ArrayList`s of the program do not share their arrays.
* **Default values.** The heap updates of the analysis are weak, so the initial `null` of a JDK field remains after
  the constructor stored a value, and a read of an element of an `ArrayList`'s array also reads its free slots. The
  deep analysis initializes the fields of class types that the JDK declares, and the elements of arrays of objects
  that the JDK allocates, with `null` and a marker object (`ProbeAnalysis.Default`): a null that comes with the marker
  may be such a default value, and its differences are inconclusive. A call on the marker dispatches nowhere (it
  stands for null).
* **Reference tests.** The analysis abstracts booleans by the unit domain, so every branch may go either way. The deep
  analysis decides the null tests (`ifnull`, `ifnonnull`) and the reference comparisons (`if_acmpeq`, `if_acmpne`) of
  the JDK's bytecode where the abstract references decide them, e.g., `HashMap.putVal` does not take the path of an
  empty bin for a bin that holds a node.
* **Budget.** Each analysis evaluates at most 2,000,000 instructions.

`AbstractInterpreter` has two hooks for the suite: `summarizesContainers`, and arrays of length 0 (the JDK's shared
empty arrays) have no elements in `AbstractArrayOps.inBounds`, so that the deep analysis does not write into
`ArrayList`'s `EMPTY_ELEMENTDATA`.

## Results

59 targets: `ArrayList` (add, get, set, remove, contains, indexOf, toArray, copy, addAll, iterator, clear, sort,
forEach, removeIf), `LinkedList`, `ArrayDeque`, `HashMap` (put, get, remove, containsKey, getOrDefault,
putIfAbsent, keySet, values, putAll, computeIfAbsent, the entry iterator), `HashSet`, `TreeMap`, `TreeSet`,
`LinkedHashMap`, `PriorityQueue`, `Vector`, `Stack`, `Collections` (sort, unmodifiableList, singletonList), `List.of`,
`Map.of`, `Arrays` (asList, copyOf, fill), `Objects.requireNonNull`, `Optional`, `String.valueOf` and
`StringBuilder.append`.

All targets pass. The deep analysis analyzes between 2 and 57 JDK methods per probe. The suite found one bug in
the models: `PriorityQueue.poll` and `remove()` did not call `compareTo` (or the comparator) on the remaining elements,
which `siftDown` does when it restores the heap; a side effect of `compareTo` was missed. The models now compare the
elements of the queue (`AbstractJDKModels.restoreHeap`). The justified differences (`ModelCorrectnessTargets.justified`)
are in 8 targets (`arrayDequePush`, `collectionsSort`, `hashMapPutAll`, `hashMapPutIfAbsent`, `linkedHashMapPut`,
`optionalGet`, `stackPop`, `treeMapGet`).

## How to run

```
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.ModelCorrectnessTest"
```

The run takes about 15 seconds (after compilation). Each test reports the probe, the number of returns and throws and the live cells of
the garbage-collected heaps of both analyses, the number of JDK methods that the deep analysis analyzed, up to 8
inconclusive comparisons, and the justified differences. To test a further model, add a target to
`ModelCorrectnessTargets.java` whose last invoke instruction calls the modeled method.
