# Library code in the analysis: models and summaries

This document describes how the abstract interpreter of `sturdy-jvm-bytecode` treats library code: the interfaces
of the models of JDK methods, the rule for unmodeled library methods, the summaries of library methods, and the
models of the JDK, reflection and method handles. The interpreters themselves are described in
[`JAVA_ANALYSIS.md`](JAVA_ANALYSIS.md) (the natives and VM state that the concrete interpreter models in [The concrete
interpreter](JAVA_ANALYSIS.md#the-concrete-interpreter), the assumptions of the analysis in [Soundness
assumptions](JAVA_ANALYSIS.md#soundness-assumptions)).

The models are tested by [`JDKModelsTest`](src/test/scala/sturdy/language/bytecode/JDKModelsTest.md),
[`LibrarySummariesTest`](src/test/scala/sturdy/language/bytecode/LibrarySummariesTest.md) and
[`ReflectionAnalysisTest`](src/test/scala/sturdy/language/bytecode/ReflectionAnalysisTest.md);
[`ModelCorrectnessTest`](src/test/scala/sturdy/language/bytecode/ModelCorrectnessTest.md) compares the models of JDK
methods with a deep analysis of their bytecode (`ModelCorrectnessCoverageTest` for every model and summary);
[`ModelCoverageTest`](src/test/scala/sturdy/language/bytecode/ModelCoverageTest.md) checks that every model and summary
is applied by a test.

## Interfaces of the JDK models

Both interpreters model JDK methods through interfaces with one operation per modeled method:

| Interface | Covers |
|---|---|
| `generic.JDKModels` | the bulk of the JDK: `System`, `Object`, `Thread`, strings, collections, XML, `ServiceLoader`, ... |
| `generic.ReflectionModels` | `java.lang.Class`, `java.lang.reflect`, boxing |
| `generic.UnsafeModels` | `jdk.internal.misc.Unsafe` |
| `generic.VarHandleModels` | `java.lang.invoke.VarHandle` |
| `generic.MethodHandleModels` | method handle lookup, invocation and adaptation, `LambdaMetafactory`, `StringConcatFactory` |
| `generic.FileSystemModels` | the natives of `java.io`, `sun.nio.fs` and `sun.nio.ch` |

Methods are identified by class, name and descriptor; the dispatch from a method to its operation is shared
(`generic.MethodModels`), and the first four interfaces cover disjoint sets of methods. The result of an operation is
`None` if an interpreter does not model the method on its arguments: the concrete interpreter then executes the
method's bytecode, and the analysis treats it as an unmodeled library method (`GenericInterpreter.invokeModel`).
Overloads share an operation when neither interpreter distinguishes them. The concrete interpreter mainly models
natives and VM state; the analysis mainly models the methods that the program calls, since it does not analyze the
JDK.

## Library code

The analysis does not analyze the bytecode of library classes (the JDK, and in the NJR-1 tests the third-party
libraries) or native methods. Static initializers of library classes are not executed, and their static fields are
unknown. A call of a library method uses, in this order: a model (see [Models of JDK methods](#models-of-jdk-methods)), a
summary (see [Summaries of library methods](#summaries-of-library-methods)), or the generic rule for unmodeled methods.

Models and summaries are two styles of one dispatch. `AbstractInterpreter.Instance.invokeModel` asks the chain of
`MethodModels` (reflection, method handles, the JDK models, the file system, and last the summaries) for the first one
that resolves the method; the summaries are a `MethodModels` too (`analyses/SummaryModels.scala`), which builds the
operation of a method from its declarative description in `LibrarySummaries`. So there is one place where the semantics
of a library method is chosen, while the many simple methods keep the cheap declarative style. Every applied model, of
either style, is reported to `MethodModels.listener`: an operation by its key (`MethodModels.key`), a summary by the
name of its rule (`SummaryModels.key`, e.g. `summary String.join(Iterable)`).

**Unmodeled library methods** return an unknown value of their return type; a method declared to return a `String`
returns a computed string or `null` (a string only, for the methods in `LibraryResults`). They may throw the
exceptions of their `throws` clause, including any subclass. If the method returns an object of a library class,
`LibraryAllocations` (strict mode) reads the bytecode of the method (and of the library methods it calls, the
constructors of the receiver's class and the static initializers) to find what it returns: new objects of a class
(with exact receivers, e.g., the `Rectangle2D.Double` of `Rectangle2D.Double.createIntersection` or the `Path2D.Double`
of `AffineTransform.createTransformedShape`), the receiver or arguments (e.g., `Container.add` returns its argument,
`PrintWriter.append` the receiver), and `null`. The result is then an object of the class at a view site of the call
(`ViewKind.Returned`, the fields unknown) joined with the returned receiver and arguments, instead of an unknown value.
Factories that return objects from registries or caches (`Logger.getLogger`, `Calendar.getInstance`,
`MessageDigest.getInstance`, `ResourceBundle.getBundle`, `Cursor.getPredefinedCursor`, `KeyStroke.getKeyStroke`,
`NumberFormat`/`DateFormat`/`Collator.getInstance`, `AbstractInterpreter.registryFactories`) return an object of the
declared class (or a subclass) at a view site of the call.

**Fields of JDK objects**: the analysis tracks what unmodeled setters and constructors store from their arguments in a
field of the receiver (`LibraryAllocations.parameterStores`, also through the constructors and methods that they call
on the receiver, e.g., `PropertyChangeEvent(source, ...)` stores `source` through the constructor of `EventObject`):
the arguments are joined in a synthetic field of the receiver objects. A getter that returns the field
(`returnedFields`, e.g., `EventObject.getSource`, `AbstractButton.getIcon`, `JComboBox.getModel`) returns these values
in addition to its other result (the field may also hold values that the library stores itself).

**Listeners**: an unmodeled library method that registers a listener (a method `add...` or `set...`, or a constructor,
with a parameter whose type is an `EventListener`: `addActionListener`, `addPropertyChangeListener`,
`EventListenerList.add`, the constructor of `javax.swing.Timer`, ...) may call it when the event happens (in Swing and
AWT, in the event dispatch thread): the methods of the listener interfaces (for a parameter of type `EventListener`,
the listener interfaces of the object) are called on the listeners of the program, lambdas and proxies as
alternatives at the registration, with unknown events. Their exceptions do not propagate to the registration.

**Static fields of JDK classes**: the static initializers of library classes are not run; a static final field of a
reference type is an object of the class that the static initializer stores in it (`LibraryAllocations.
staticFieldClass`, e.g., `Collections.EMPTY_LIST` is a `Collections$EmptyList`), at a view site of the field, if the
class is known; otherwise it is unknown.

Their effects on the program:

* the contents of the collections and maps they get as arguments become unknown, since they may add anything (except
  for methods of immutable value classes such as boxes, `String`, `BigInteger`, `UUID`, and Guava's immutable
  collections);
* the fields that library classes declare in the program's objects passed to them become unknown
  (`writeLibraryFields`, e.g., the constructor of a library superclass);
* the elements of the arrays they get become unknown, unless the method only reads them (`String` except
  `getChars`/`getBytes`, `Arrays` except `fill`/`setAll`, print streams and writers).

Calls on unknown receivers use the summary or model of the statically resolved library method (models of final
library methods apply to unknown receivers), and apply the same effects to the arguments. Methods of the program
called by unmodeled library methods are not analyzed.

### Summaries of library methods

`analyses/LibrarySummaries.scala` describes, per library method, which exceptions it may throw under which
preconditions on its arguments, and its side effects. The exceptions and preconditions are taken from the JDK 21
sources; checked exceptions are included, and errors that can occur everywhere (`StackOverflowError`,
`OutOfMemoryError`) are ignored. Each precondition is decided in three-valued logic: the exception is thrown
definitely, possibly, or not at all, based on known constants, array lengths, nullness and known string contents.
The checks are evaluated in source order, so a definite exception makes later checks unreachable. Pure methods
(`parseInt`, `decode`, `parseDouble`, `UnicodeBlock.of`, `translateEscapes`, ...) are evaluated on the host when all
arguments are known, giving the exact result or exception. The length of a `StringBuilder` is unknown, so
preconditions on it are decided only when the arguments alone decide them.

Each `case` of `LibrarySummaries` is a rule with an explicit, stable name (`named("Thread.setDaemon")`); a rule may
summarize many methods (e.g., `Math.primitive` for all methods of `Math` on primitive values). The names identify the
rules in the coverage and correctness tests and in their lists of justified differences and untested rules,
independently of where a rule is in the file; `LibrarySummariesTest` checks that they are distinct.

| Method(s) | Exceptions and preconditions |
|---|---|
| `Integer.parseInt(String[, int])`, `valueOf`, and the same for `Long`, `Short`, `Byte` | `NumberFormatException` if the string is null, the radix is not in `[2, 36]`, or the string is not a number in range |
| `Integer/Long.parseInt/parseLong(CharSequence, int, int, int)` | `NullPointerException` if `s` is null; `IndexOutOfBoundsException` if not `0 <= begin <= end <= s.length()`; `NumberFormatException` if the radix is invalid, `begin == end`, or the range is not a number; any exception if `s` is an object of the program (`length()`/`charAt()` are called back) |
| `Integer/Long/Short/Byte.decode(String)` | `NullPointerException` if null; `NumberFormatException` otherwise possible |
| `Double.parseDouble`, `Float.parseFloat`, `valueOf(String)` | `NullPointerException` if null; `NumberFormatException` otherwise possible |
| `Character.UnicodeBlock.of(int)` | `IllegalArgumentException` if the code point is not in `[0, 0x10FFFF]` |
| `String.translateEscapes()` | `IllegalArgumentException` for an invalid escape |
| `Runtime.exec(String)` | `NullPointerException` if null; `IllegalArgumentException` if empty; `ArrayIndexOutOfBoundsException` if white space only; possibly `SecurityException`, `IOException`, `UnsupportedOperationException` |
| `IncompleteAnnotationException(Class, String)` | `NullPointerException` if either argument is null |
| `Throwable.toString()`, `getLocalizedMessage()` | calls `getLocalizedMessage()`/`getMessage()` of the receiver, which the program may override |
| `StringBuilder`/`StringBuffer`: `charAt`, `codePointAt`, `deleteCharAt`, `setCharAt`, `codePointBefore` | `StringIndexOutOfBoundsException` if the index (`index - 1` for `codePointBefore`) is not in `[0, length)` |
| `codePointCount(int, int)`, `offsetByCodePoints(int, int)` | `IndexOutOfBoundsException` for indices outside the sequence |
| `getChars(int, int, char[], int)` | `StringIndexOutOfBoundsException` if not `0 <= srcBegin <= srcEnd <= length`; `NullPointerException` if `dst` is null; `IndexOutOfBoundsException` if the destination range is not within `dst`; writes into `dst` |
| `setLength(int)`, `delete`, `replace`, `substring`, `subSequence` | `StringIndexOutOfBoundsException` for invalid indices; `replace` also `NullPointerException` |
| `appendCodePoint(int)` | `IllegalArgumentException` for an invalid code point |
| `append(char[])`, `append(char[], int, int)`, `append(CharSequence[, int, int])`, `append(Object)` | `NullPointerException` for a null array; `IndexOutOfBoundsException` if the range is not within the array or sequence; `append(Object)` calls `toString()` of the argument; the variants with a `CharSequence` (also `insert` and the constructor) may call its `length()` and `charAt(int)` |
| `insert(int, ...)` (all overloads) | `StringIndexOutOfBoundsException` if the offset is not in `[0, length]`; the variants with ranges and arrays as for `append`; `insert(int, Object)` calls `toString()` first |
| `indexOf`/`lastIndexOf(String[, int])` | `NullPointerException` if the string is null |
| constructors `StringBuilder/StringBuffer(int / String / CharSequence)` | `NegativeArraySizeException` for a negative capacity, `NullPointerException` for null |
| `ClassLoader.resources`, `System.setSecurityManager` | the exceptions of the JDK; `resources` is a deferred callback that wraps `IOException`s |

The methods of the JDK that the NJR-1 benchmarks call most often without a model (`commonSummary`, prompted by the
report of unmodeled calls in [`NjrSoundnessTest`](src/test/scala/sturdy/language/bytecode/NjrSoundnessTest.md)) have
summaries too. They describe the unchecked exceptions that the methods throw, add the checked exceptions that they
declare, and call back the methods of the program that the JDK calls:

| Classes | Summarized methods |
|---|---|
| exceptions and errors of the JDK | the constructors (`Throwable(Throwable)` calls `toString` of the cause, `AssertionError(Object)` `String.valueOf` of the detail); `printStackTrace` calls `toString` and `getCause`; the accessors; `initCause`, `addSuppressed`, `setStackTrace` with their checks |
| `Object` | `notify`, `notifyAll` and `wait` (`IllegalMonitorStateException`, `InterruptedException`, `IllegalArgumentException` for a negative timeout) |
| `String` | `format` and `formatted` (call `toString` (`%s`) and `hashCode` (`%h`) of each argument, each of which may not happen; `IllegalFormatException` and its subclasses), the constructors and `valueOf`/`copyValueOf` of arrays (`StringIndexOutOfBoundsException`), `join`, the regular expression methods, `repeat` |
| boxes, `Character`, `Math`, `StrictMath` | the methods on primitive values (`*Exact` throw `ArithmeticException`, `floorDiv`/`floorMod`/`ceilDiv`/`ceilMod` on a zero divisor, `clamp` if `min > max`), the constructors from strings, `compareTo`, `equals` |
| `System`, `Runtime`, `Thread`, `Class`, `Enum` | the accessors and property methods; `sleep`, `join`, `setDaemon`, `setPriority`, `setName`; the accessors of `Class` without parameters; `Enum.compareTo` (`ClassCastException` for enums of different classes, also through the bridge `compareTo(Object)`) |
| `Objects`, `Arrays` | `equals`, `hashCode`, `hash`, `toString`, `compare`, `checkIndex`; `Arrays.toString`, `equals`, `hashCode`, `sort` and `binarySearch` call the methods of the elements (`toString`, `equals`, `hashCode`, `compareTo` or the comparator) |
| `Random`, `Date`, `StringTokenizer`, `java.io` | the constructors and accessors; `PrintWriter.print(Object)` calls `toString`, `printf` and `format` format their arguments |
| `Timer`, `EventQueue`, `SwingUtilities`, the executors of `java.util.concurrent` | `schedule`, `invokeLater`, `execute`, `scheduleAtFixedRate`, ... run the task of the program (the run may not happen before the program ends); `submit` and `schedule` of the executors have models (below) |

The callbacks of a summary are effects (`Effect.CallBack` on a parameter, `Effect.CallBackOn` on a parameter, the
elements of an array parameter, or an unknown `int`), which the analysis applies before the result: the methods of
the program are analyzed with the arguments of the library method. Each exception of a summary is an object of its
exact class (`Site.VMException`), so a summary lists the subclasses that the JDK throws (e.g.,
`StringIndexOutOfBoundsException` rather than `IndexOutOfBoundsException` for the constructors of `String`).

### Models of JDK methods

`analyses/AbstractJDKModels.scala` (with `AbstractReflectionModel`, `AbstractMethodHandleModel` and
`AbstractFileSystemModel`) models the library methods that return or change objects of the program, or call its
methods. Without these models, a program that stores its own objects in a library data structure and gets them back
calls its methods on unknown objects, which the analysis cannot dispatch.

* **Collections and maps**: `add`, `put`, `addAll`, `set`, `push`, `offer`, the copy constructors, ... join values into
  the contents; `get`, `remove`, `poll`, `pop`, `peek`, `first`, `floorKey`, `getOrDefault`, `toArray`, `next`, ...
  return them, with the exceptions of the JDK (`IndexOutOfBoundsException`, `NoSuchElementException`,
  `UnsupportedOperationException` for writes through views or to immutable collections, ...). The methods that take
  functions of the program (`forEach`, `forEachRemaining`, `removeIf`, `replaceAll`, `sort`, `computeIfAbsent`,
  `compute`, `merge`, ...) call them on the contents. The models call the program's `hashCode` and `equals` of keys of
  hash-based collections (and `compareTo` of `Comparable` keys of `HashMap`, `HashSet` and `ConcurrentHashMap`, whose
  bins of colliding keys are trees, and of `Set.copyOf`, which copies into a `HashSet`), `compareTo` or the comparator
  of sorted collections and priority queues (and of their views with the bounds of the view), `equals` for
  `contains`/`indexOf`/`remove`, and `toString`, `equals` and `hashCode` of the contents (each nested container is
  visited once per call). Immutable factories (`List.of`, `Set.of`, `Map.of`, `Map.entry`, `copyOf`), `EnumMap`,
  `EnumSet` and Guava's `Lists`/`Sets`/`Maps` factories allocate collections of the model. Callbacks may not happen
  when the receiver may also be a library or unknown object.
  * A comparison of two elements is modeled in either direction, with the comparator if it is not null and otherwise
    with `compareTo`, as separate alternatives, so a comparison that always throws does not cut off the others.
  * The views of the JDK (entries, key sets, value collections, ...) override `toString`, which calls `toString` of
    the contents; `Object.toString` (identity string and `hashCode`) applies to the other objects only. `containsValue`
    calls `equals` of the argument, and `Hashtable.contains`/`containsValue` `equals` of the stored values.
  * The immutable factories throw `IllegalArgumentException("duplicate element: " + e)` for duplicates, which calls
    `toString` of the element. `EnumSet` has the class of the JDK (`RegularEnumSet` for enums with at most 64
    constants, `JumboEnumSet` for larger ones, both if the enum is not known), and its factories call `values()` of
    the enum of the program (after its initialization).
  * Classes of the program that extend a concrete collection or map of the JDK are containers: the models apply to the
    methods that they inherit, and their own methods are analyzed. A library method on such a container may call the
    methods of the receiver that the program overrides: the analysis scans the bytecode of the library method (and of
    the methods of the receiver's library classes that it calls, breadth first, up to depth 3 and 128 methods) for
    calls of public or protected methods that the program overrides, and calls each of them as an alternative, with
    the references of the arguments and contents (an entry of the container for a `Map.Entry` parameter, e.g.,
    `removeEldestEntry` of a `LinkedHashMap` subclass, called by `put`).
  * `AbstractMap.SimpleEntry` and `SimpleImmutableEntry` are maps with one key and one value; the copy constructors
    call `getKey` and `getValue` of the other entry.
  * `Arrays.copyOf` and `copyOfRange` allocate a copy at the call site with the elements of the original, the type of
    the original or of the `Class` argument, and the new length if it is known; `Vector.copyInto` stores the elements
    in the array (`ArrayIndexOutOfBoundsException` if it is too short); `Properties.getProperty` returns the values
    that are strings (or the default value), `setProperty` puts the key and value.
* **Other containers**: `Object.clone` (a shallow copy at the call site); `ThreadLocal` (the value at a synthetic
  field; `get` also returns the initial value, which the program may override); `Reference` (the referent and the queue at
  synthetic fields; `get` may also return `null`); `AtomicReference` (the value at a synthetic field; `get`, `set`,
  `getAndSet`, `compareAndSet`, `compareAndExchange` and their variants of the memory order; `updateAndGet`,
  `accumulateAndGet`, ... call the function of the program once; a value stored in an unknown `AtomicReference`
  becomes unknown); `System.arraycopy` and `Arrays.fill` (write only compatible elements;
  an unknown source writes the top of the destination's component type).
* **Strings**: `concat`, `substring`, `valueOf`, `trim`, case conversions, `replace`, `split`, `toCharArray`,
  `getBytes`, the `toString` methods of primitives and boxes, `toHexString`, and string builders compute patterns.
  The models of methods that return a boolean (`isEmpty`, `equals`, `startsWith`, `endsWith`, `contains`,
  `equalsIgnoreCase`, ...) or a number (`length`, `hashCode`, `indexOf`, `charAt`, the `length` of builders) return
  the unit value and only decide their exceptions (`charAt` by the index and the prefixes of the patterns), because
  the unit domains cannot represent a decision or a number. `toCharArray` keeps the length of the array if the
  patterns agree on it (array lengths are tracked separately). `String.valueOf(obj)` and `Object.toString` call the program's `toString` and `hashCode`.
* **Enums**: the constructor stores name and ordinal, and `name`, `toString` and `ordinal` read them.
* **Printing**: `print`, `println`, `printf` and `format` of `PrintStream`, also on unknown receivers such as
  `System.out`; `print(Object)` calls the program's `toString`.
* **Entry points behind library code**: SAX/DOM parsers call the registered handlers (`setContentHandler`, ...) from
  `parse`, each callback may or may not happen, until the heap is stable; `ServiceLoader` returns the providers of
  `META-INF/services` of the program (`ServiceProviders`); JAXP/StAX factories return the class named by a recorded
  system property, a provider of the program, or the JDK's implementation; `DriverManager` calls `connect` of the
  registered drivers and `deregister` of the `DriverAction` that `deregisterDriver` finds; template methods of the JDK (`AbstractCollection`, `AbstractList`, default methods,
  `InputStream.read(byte[])`, `DocumentBuilder.parse(InputStream)`, ...) are analyzed when the receiver only points to
  objects of the program.
* **Views of the JDK**: the objects that the models allocate for the views of the JDK (iterators, key sets, entry
  sets, enumerations, the wrappers of `Collections`, ...) have the private class of the JDK that the method returns,
  e.g., `ArrayList.iterator()` returns an `ArrayList$Itr`, `HashMap.keySet()` a `HashMap$KeySet` and
  `LinkedHashSet.iterator()` a `LinkedHashMap$LinkedKeyIterator`. `LibraryAllocations` (lenient mode) finds the class
  from the bytecode of the method, following the fields that the receiver's constructors store; if the method may
  return objects of several classes without a common subclass of the declared type (e.g., `Hashtable.keys` of an empty
  table), the view has the declared type.
* **Resources and properties**: `Class.getResourceAsStream`, `ClassLoader.getResourceAsStream`,
  `getSystemResourceAsStream`, `getResource`, `getSystemResource` and `URL.openStream` of such URLs find the resources
  of the program (`ProjectResources`, the class path of the project) and return a stream with their content (a view
  `ViewKind.Resource`), or `null` if there is none. `Class.getClassLoader` returns one view of the abstract class
  `ClassLoader` (`ViewKind.ClassLoader`) or `null`, so these models also apply to `getClass().getClassLoader()`;
  `Thread.getContextClassLoader` returns the same loader or `null`, `ClassLoader.getSystemClassLoader` the loader.
  `Properties.load` of such a stream parses the properties and puts the keys and values as string literals (one
  abstract object per string, so that hundreds of values do not widen to an unknown string), so `getProperty` returns
  the strings of the file (e.g., class names for `Class.forName`); other streams make the properties unknown (the
  values already put are kept). The `Properties` objects that the program allocates also store the values of keys
  that are known exactly per key; as long as no value was added otherwise (with a key that is not known exactly, by
  `load` of an unknown stream, by an unmodeled method), `getProperty` of a known key returns the values of the key
  only. `Properties(Properties defaults)`: `getProperty` also looks up the defaults;
  `propertyNames` and `stringPropertyNames` return the keys.
* **`StringTokenizer`**: the constructors store the string and the delimiters; `nextToken` and `nextElement` return
  the tokens (string literals) of the strings that are known exactly (with or without the delimiters as tokens), any
  string if the string may also be unknown, or `NoSuchElementException`. `nextToken(String)` changes the delimiters:
  the later tokens are any string.
* **`AccessController.doPrivileged`** (and `doPrivilegedWithCombiner`, with or without context and permissions): the
  result of the action's `run`; the checked exceptions of a `PrivilegedExceptionAction` are wrapped in a
  `PrivilegedActionException`, unchecked exceptions propagate.
* **Threads**: `Thread.start` runs the `run` method of the program's thread or of its task, as an alternative.
* **Executors and futures**: `ExecutorService.submit` (with a `Callable`, a `Runnable`, or a `Runnable` and a result)
  and `ScheduledExecutorService.schedule` run the task when it is submitted, as `Thread.start` runs a thread, or not
  at all (the task is queued for a worker that never takes it), or throw `RejectedExecutionException` (and
  `NullPointerException` for a null task or time unit). They return a future (a view of the class that the executor
  returns, `FutureTask` for a `ThreadPoolExecutor`, or the interface `Future`) that records the result or the
  exception of the task, or the task if it did not run. `Future.get` returns the result, throws
  `ExecutionException` if the task threw, and if the task did not run, never returns normally but throws
  `InterruptedException`, `CancellationException` or, with a timeout, `TimeoutException`. The library fields of the
  executor become unknown. The futures of other library methods (e.g., `CompletableFuture`) have no model.
* **`Enum.valueOf`**: the constants of the enum of the program (from `values()`, after the enum's initialization)
  whose name may be the given name, `IllegalArgumentException` if no constant may have the name or the class is no
  enum (also a constant's class with a body), `NullPointerException` for a null class or name. The constants of the
  JDK's enums are unknown.
* **`Objects.requireNonNull`**: the argument, or a `NullPointerException`; with a `Supplier` of the message, the
  supplier is called before the exception is thrown.
* **Proxies**: `Proxy.newProxyInstance` and `getProxyClass` give views that call the invocation handler at the calls
  of their methods.
* **File system**: the analysis does not know the file system; the natives return unknown values and may throw.

### Assumptions of the models

The models describe the JDK's methods under assumptions that hold for the programs the analysis targets. The
exceptions that the JDK throws only when an assumption is broken are not part of the models
(`ModelCorrectness.infeasibleThrows` lists the JDK methods that throw them, and `ModelCorrectnessTest` checks that the
models describe everything else):

* **No concurrent modification.** No other thread, and no callback of the program (`equals`, `hashCode`,
  `compareTo`, a comparator, `toString`), modifies a collection or map while the JDK iterates over it: the JDK's
  fail-fast `ConcurrentModificationException` of its iterators, `sort`, `equals` and `hashCode`, and the
  `IllegalStateException("Recursive update")` of `ConcurrentHashMap` (from other threads), are not modeled. The
  exception is modeled where a function of the program that the method calls is expected to be able to modify the
  map: `computeIfAbsent`, `computeIfPresent`, `compute` and `merge` throw `ConcurrentModificationException`, and
  `IllegalStateException` for a `ConcurrentHashMap`.
* **Bounded sizes.** Collections have fewer than `Integer.MAX_VALUE` elements (`ArrayDeque`'s "Sorry, deque too big").
* **An initialized VM.** The program runs after the VM's initialization: the system class loader exists, the working
  directory is absolute, the default charset has a legal name, and the threads that the JDK creates are platform
  threads.
* **Tasks run when they start.** A started thread, and a task that an executor accepts, runs to completion before
  the program continues, or never (as in the single-threaded concrete interpreter): the models do not interleave a
  task with the code that follows `start` or `submit`.

### Reflection

`AbstractReflectionModel` (the analysis' instance of `ReflectionModels`, member lookup shared with the concrete
interpreter in `ReflectionLookup`):

* `getName`, `getSimpleName`, `getSuperclass`, `getComponentType` and `cast` of known classes are exact. The boolean
  queries (`isInstance`, `isAssignableFrom`, `isInterface`, `isArray`, `isPrimitive`, ...) and the numeric ones
  (`getModifiers`, `getParameterCount`, the access flags of classes) only decide their exceptions and return the unit
  value, without an alternative per reflective object.
* `Class.getEnumConstants` returns a copy of the array that `values()` of the enum of the program returns, `null` for
  classes that are no enums, and an unknown array for the enums of the library.
* `Class.forName`, `getMethod`, `getDeclaredMethod`, `getField` and `getDeclaredField` resolve names that are string
  literals, several literals, or computed patterns to all classes and members of the program whose names match (at
  most 64 classes for a pattern). Lookups with a known class and name are exact for methods without parameters;
  otherwise the parameter types only exclude candidates, and `NoSuchMethodException` is possible.
* `ClassLoader.loadClass(String)` resolves the name as `Class.forName`, without initializing the class (the analysis
  has a single class namespace). For class loaders of the program, their `findClass` is called as an alternative.
* `Method.invoke`, `Constructor.newInstance`, `Class.newInstance`, `Field.get/set` (and the primitive variants),
  `setAccessible` and `Array.newInstance/getLength/get/set` access the reflected members with the checks of the JVM,
  decided in three-valued logic, pass only arguments of the parameter type, and wrap the exceptions of invoked methods
  in `InvocationTargetException`.
* Operations on reflective objects that the analysis does not know (e.g., a class loaded by an unknown name) return
  an unknown value and may throw any exception.

### Method handles and lambdas

`AbstractMethodHandleModel` models `MethodType`, lookups and their accessors, the `find*`/`unreflect*` lookups
(including special callers of interface methods), handle invocation (`invokeExact` with its type check, `invoke` with
`asType` conversions and varargs collection), the combinators (which store their inner handles in synthetic fields and
enumerate the positions of their int arguments within the handle's arity), `ConstantCallSite.dynamicInvoker` and
`CallSite.getTarget`. Lambdas of `LambdaMetafactory` are views of the functional interface whose method calls the
implementation handle, with the arguments cast to the instantiated method type. An unknown handle calls every
compatible member of the program. The access methods of `VarHandle` may throw the JDK's runtime exceptions.
`MethodType.parameterCount`, `hasPrimitives` and `Lookup.lookupModes` return the unit value of their type without
an alternative per method type or lookup.
