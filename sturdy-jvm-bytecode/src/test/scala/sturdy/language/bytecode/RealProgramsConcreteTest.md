# `RealProgramsConcreteTest`: Java programs on the concrete interpreter and the JVM

Source: `RealProgramsTest.scala` (objects `RealPrograms`, class `RealProgramsConcreteTest`). The design of the
interpreters is described in [`JAVA_ANALYSIS.md`](../../../../../../JAVA_ANALYSIS.md).

## What the suite tests

The programs in `src/test/java/sturdy/language/bytecode/programs/` each have a `main` method that prints its results.
Each program exercises a group of features of the JVM and of the JDK class library. For every program, the test runs
`main` on the JVM that runs the tests and on the `ConcreteInterpreter`, and compares the printed output **character by
character**.

The JDK class library is not stubbed: the interpreter executes the bytecode of the JDK classes (`java.util.HashMap`,
streams, `StringBuilder`, ...) and models only native methods and VM-initialized state. All tests share one OPAL
project with the programs and the modules `java.base`, `java.xml`, `java.sql` and `jdk.unsupported`, because loading
the JDK is expensive.

| Program | Features |
|---|---|
| `WideLocals` | `long`/`double` arguments and locals (two local variable slots) |
| `Loops` | loops with 200 000 iterations, labeled `continue`, `do`/`while` |
| `Recursion` | deep recursion (depth 2000), mutual recursion, Ackermann |
| `Exceptions` | custom exceptions, nested `try`/`catch`/`finally`, exceptions raised by the JVM, multi-catch, rethrow with cause |
| `Synchronized` | `synchronized` blocks and methods, `StringBuffer`, null monitors |
| `Strings` | literals, interning, `equals`/`hashCode`, string `switch`, concatenation, `StringBuilder`, `split`, `join`, Unicode |
| `Numbers` | integer/floating point semantics, conversions, `Math`, `Integer`/`Long`/`Double` utilities, `parseDouble` |
| `StaticInit` | initialization order of classes, compile-time constants, static initializers |
| `ArraysTest` | `clone`, multi-dimensional arrays, `Arrays.sort/toString/copyOf/binarySearch`, `System.arraycopy`, `ArrayStoreException`, array classes |
| `ObjectOriented` | interfaces with default methods, abstract classes, `super` calls, enums, records, inner and anonymous classes, `getClass().getSimpleName()` |
| `Lambdas` | lambdas, captured variables, method references (static, bound, unbound, constructor), `java.util.function` |
| `Generics` | generic classes and methods, `Optional`, `Comparator` combinators |
| `Collections` | `ArrayList`, `HashMap`, `TreeMap`, `HashSet`, `ArrayDeque`, `LinkedList`, `PriorityQueue`, autoboxing, iterators |
| `ExpressionEvaluator` | tokenizer, recursive-descent parser and evaluator using sealed interfaces, records and pattern matching `instanceof` |
| `Simulation` | private/static interface methods, varargs, switch expressions, custom `Iterable`, nested classes accessing private members, text blocks |
| `RandomAndAtomics` | `java.util.Random`, `AtomicInteger`/`AtomicLong`/`AtomicReference`, `Collections.shuffle` |
| `Streams` | `IntStream`, `Stream`, `Collectors` (`groupingBy`, `joining`, `counting`), `sorted`, `iterate` |
| `Reflection` | `Class.forName`, member lookup, `Method.invoke`, `Constructor.newInstance`, `Field.get/set`, `setAccessible`, `reflect.Array`, `Modifier` |
| `ReflectionTargets` | the targets of [`ReflectionAnalysisTest`](ReflectionAnalysisTest.md); `main` runs all of them by reflection |
| `AnalysisTargets` | the targets of [`AbstractInterpreterTest`](AbstractInterpreterTest.md) |

Because the concrete interpreter is the reference of the soundness tests of the analysis, this suite checks the
reference itself against the JVM.

## How to run

```
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.RealProgramsConcreteTest"
```

## Results

### 2026-12-01 13:00 UTC: first run (18 programs)

Commit `537b86d3` ("make the constant analysis work on real programs"). No switches (the `STURDY_OPTS` switches did
not exist yet).

* All 18 programs printed the same output in the concrete interpreter as on the JVM.
* Before the changes of this commit, every program failed, most of them at the first `System.out.println`. The commit
  added what was needed to run them: the local variable layout of `long`/`double`, loops without recursion in the
  concrete interpreter, exception handler order, monitors, compact strings and interning, the execution of OPAL's
  rewritten `invokedynamic`, Java 8/11 linking, models of natives and VM-initialized state (`System.out`, ...), and
  methods on arrays.

### 2026-12-02 18:27 UTC: 20 programs, with reflection

Commit `2608602e` ("Support reflection in the concrete interpreter and the constant analysis"; counts fixed in
`fb6e0872`). No switches.

* Changes since the previous run: the programs `Reflection` and `ReflectionTargets` were added, together with the
  reflection model of the concrete interpreter (`ReflectionModel`).
* All 20 programs printed the same output in the concrete interpreter as on the JVM.

No later run of this suite is documented with results.
