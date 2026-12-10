# Analyzing real Java programs

This document describes what was missing in the JVM bytecode interpreters (branch `jvm-2`) to execute and analyze
real Java programs, what was added for each feature, how the features are tested, and which parts of the existing
code were problematic.

## Test setup

* `src/test/java/sturdy/language/bytecode/programs/*.java`: 20 Java programs, each exercising a group of features
  (see the table below). Every program has a `main` method that prints its results.
* `RealProgramsConcreteTest` runs every program on the real JVM (`java` of the JDK that runs the tests) and with the
  `ConcreteInterpreter`, and compares the printed output **character by character**. The JDK class library is not
  stubbed: the interpreter executes the bytecode of the JDK 21 classes (`java.util.HashMap`, streams, `StringBuilder`, ...).
* `AbstractInterpreterTest` analyzes 35 methods of `AnalysisTargets.java` with the constant analysis. For each method it
  checks soundness (the result of the concrete interpreter is described by the abstract result) and, for 18 methods,
  precision (the analysis computes the exact constant).
* `AbstractInterpreterProgramsTest` runs the constant analysis on the `main` method of every program and checks that it
  terminates without crashing.
* `LibrarySummariesTest` and `ReflectionAnalysisTest` check the summaries of library methods and the models of the
  reflection API in the constant analysis (sections 11 and 12).
* `InstructionSoundnessTest` is a property-based soundness test of the constant analysis for every JVM instruction
  (see the section "Property-based soundness tests" below).
* `JDKModelsTest` checks the models of library methods that return or change objects of the program (section 13),
  one target per model.
* `NjrSoundnessTest` checks the soundness of the constant analysis on the 293 programs of the NJR-1 corpus (see the
  section "NJR-1 soundness tests" below).

Results: all 20 programs produce identical output in the concrete interpreter and on the JVM; the constant analysis
is sound on all 35 targets and exact on the 18 expected ones; it analyzes the `main` methods of 19 of the 20 programs
within the 60 s budget (`ExpressionEvaluator`, a recursive-descent parser, exceeds it and is reported as canceled).

All 20 programs produce exactly the same output in the concrete interpreter as on the JVM. Before these changes,
every one of them failed (most of them at the first `System.out.println`).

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
| `ReflectionTargets` | targets for the reflection models of the constant analysis, run by reflection |
| `AnalysisTargets` | targets for the constant analysis |

## Missing features and what was added

### 1. Method invocation: local variable layout

**Missing:** `invoke` stored the arguments in consecutive local variable slots and appended one slot per entry of the
local variable table (which is usually absent). Values of type `long` and `double` occupy two slots (JVMS §2.6.1), so
every method with a `long`/`double` parameter that is followed by another parameter read the wrong local.

**Added:** `initialLocals` lays out the arguments according to their computational type and fills the frame up to
`max_locals`. It also checks that the number of arguments matches the descriptor.

### 2. Control flow: loops and instruction lookup

**Missing:** Jumps are modeled as exceptions; the exception handler entered the jump target by a recursive call.
In the concrete interpreter every loop iteration therefore consumed several JVM stack frames, and loops with a few
thousand iterations crashed with a `StackOverflowError`. In addition, every instruction was looked up with a linear
scan of the method body.

**Added:** `runBody` indexes the instruction array directly. The concrete interpreter overrides `enterMethod` and
executes jumps in a loop (it does not need the fixpoint for jumps). The abstract interpreters keep the recursive
structure, which the fixpoint algorithm needs to detect loops.

### 3. Exceptions

**Missing / wrong:**
* exception handlers were tried in the wrong order: all typed handlers before any `finally` handler, while the JVM
  tries them in exception table order (§2.10). This broke `try`/`finally` nested in `try`/`catch`;
* the operand stack was not cleared when an exception was caught;
* exceptions raised by the JVM (e.g., `ArithmeticException`) had no message and an inconsistent `Throwable.cause`;
* exceptions thrown by static initializers were always replaced by an `ExceptionInInitializerError` without cause
  (§5.5 step 11: errors are rethrown, other exceptions become the cause);
* `Throwable.fillInStackTrace` was matched by name and returned an `int`;
* the abstract `JoinedExcept` collects exceptions and handles them after the evaluation of the current block, at which
  point `frame.data` no longer contains the pc that raised the exception. Abstract handler lookup was therefore unsound.

**Added:** handler lookup in table order (`activeExceptionHandlers`), clearing of the operand stack, `createThrowable`
with messages and initialized cause, correct initialization errors, and `JvmExcept.ThrowObject(exception, pc)`: the
pc is part of the exception, and `invoke` re-tags exceptions that leave a callee with the pc of the call site.

### 4. `monitorenter`/`monitorexit`

**Missing:** both instructions threw `UnsupportedOperationException`, so every `synchronized` block failed – also the
ones inside the JDK (e.g., `StringBuffer`, `Throwable.printStackTrace`).

**Added:** the interpreter is single-threaded, so acquiring a monitor always succeeds; only `null` monitors raise a
`NullPointerException`.

### 5. Strings

**Missing:** string literals were created with a `char[]` value, although Java 9+ uses compact strings (a `byte[]` plus
a `coder`, JEP 254), so every string method of the JDK operated on inconsistent objects. Literals were not interned
(`"a" == "a"` was `false`, which breaks string `switch`). Instance objects also contained the *static* fields of their
class.

**Added:** `createStringObj` creates LATIN1 or UTF16 strings (UTF16 byte order is fixed by modeling
`StringUTF16.isBigEndian`), `internString` interns literals in the concrete interpreter, `String.intern` is modeled,
and objects contain only instance fields.

### 6. `invokedynamic`

**Missing:** `invokedynamic` was unsupported. javac uses it for lambdas, method references, string concatenation and
records.

**Added:** OPAL already rewrites these `invokedynamic` instructions into ordinary bytecode when it loads class files
(lambdas become synthetic proxy classes, string concatenation uses `StringBuilder`, records use constant method
handles). What was missing to execute the rewritten code:
* the proxy classes invoke the private synthetic lambda bodies (access control),
* the proxies use `invokespecial` on private interface methods without the interface flag (method resolution),
* `ldc` of method handles and `MethodHandle.invokeWithArguments` (records),
* OPAL's record `toString` uses the binary name (`Outer$Point[...]`) instead of the simple name (`Point[...]`);
  the interpreter corrects the constant.

Remaining `invokedynamic` instructions (e.g., pattern-matching `switch` with `SwitchBootstraps.typeSwitch`) raise a
clear `UnsupportedOperationException`.

### 7. Linking: Java 8/11 semantics

**Missing:** method resolution and selection followed the Java 6 specification:
* default methods of interfaces were never selected (`AbstractMethodError`), and resolution did not search
  superinterfaces of classes or transitive superinterfaces of interfaces (breaks streams and most of `java.util`);
* private members of nestmates (inner classes, Java 11) were inaccessible;
* `invokevirtual`/`invokeinterface` of private methods (nestmates) performed virtual selection;
* `invokespecial` of private methods of the current class searched the superclass;
* signature-polymorphic methods (`MethodHandle`, `VarHandle`) could not be resolved;
* `putstatic` used its own field lookup instead of field resolution, and `getstatic` initialized the referenced class
  instead of the declaring class (§5.5).

**Added:** maximally-specific superinterface methods (§5.4.3.3, §5.4.6), nest-based access control, Java 11 selection
rules, `selectMethodForInvocation` (shared by the concrete interpreter and the constant analysis), signature-polymorphic
resolution, and field resolution for `putstatic`/`getstatic`.

### 8. Native methods and VM-initialized state

**Missing:** natives were matched by **name only** (any method called `isArray`, `getModifiers`, `println`, `print`
was intercepted), most of them were `???`, `System.arraycopy` was `???`, and `println` printed the internal
representation of its argument. The JDK relies on state that the VM initializes during startup
(`System.initPhase1`): `System.out` was `null`.

**Added:** `invokeModel` is a hook of the generic interpreter for models of methods. `ConcreteJDKModels` identifies
methods by class, name and descriptor and models:
* `System.out`/`System.err` (output is collected in `Instance.stdout`/`stderr`), `System.arraycopy`,
  `identityHashCode`, `nanoTime`, system properties (empty), `lineSeparator`;
* `Object.hashCode/getClass/clone` (also for arrays), canonical `Class` objects (one per type, also for `ldc`) and the
  `Class` natives used by the JDK (`isArray`, `isInstance`, `getSuperclass`, `getName`, `getSimpleName`,
  `getEnumConstantsShared`, ...), `reflect.Array.newArray`, `Reflection.getCallerClass` (for the reflection API, see
  section 12);
* `jdk.internal.misc.Unsafe` field/array access with artificial offsets (`UnsafeModel`, the concrete instance of
  `generic.UnsafeModels`), `VarHandle`s for fields and array elements (`VarHandleModel`, of `generic.VarHandleModels`),
  `MethodHandles.lookup`;
* `StrictMath` (delegated to the host JVM), float/double bit conversions, `CDS`, `VM`, `SharedSecrets`,
  `ArraysSupport.vectorizedMismatch`, `Thread.currentThread`.

The static initializers of the method handle infrastructure are not executed (`requiresInitialization`).

### 9. Arrays and objects

**Missing:** methods could not be invoked on arrays (`array.clone()`, used by every `enum`'s `values()`), all
sub-arrays of `multianewarray` were the same object, and `ldc` of a class created a new object every time.

**Added:** arrays have the methods of `java.lang.Object` (JLS §10.7), `createMultiArray` creates separate sub-arrays,
canonical class objects.

### 10. The constant analysis

**Missing:** `AbstractInterpreter` crashed on the first jump (`exceptionHandler = ???`); `getField`, `invokeMethod`,
`ifInstanceOf`, `typeOf` of null, arrays with unknown size and the join of two objects were `???` or returned `Top`
for identical objects. `JvmExceptAbstract.handle` evaluated the handlers of all pending exceptions eagerly one after
another and only joined their values, so the effects of one branch (operand stack, locals, heap) leaked into the next.
`CFAAnalysis` is a stub.

**Unsound effect handling of abstract jumps, returns and exceptions:** sturdy's computation joiners keep only the
effect state of the branch that continues when the other branch throws, and `JoinedExcept` only stores exception
*values*. Since jumps and returns are exceptions, the state of a branch that jumps was replaced by the state of the
branch that falls through. For `int y = 0; if (x != 3) { y = 1; } return y;` with unknown `x`, the analysis
reported `y == 1` (the concrete result is 0).

The fix follows the WebAssembly interpreter: `JvmExcept.Jump`, `Return` and `ThrowObject` carry the effect state at
the throw, which the generic interpreter captures with `effectStack.getOutState(FixIn.Exception)` (the effects of
`FixIn.Exception` are the operand stack, the locals, the store and the static fields). Every handler continues in the
state of its exception with `effectStack.setOutState(FixIn.Exception, state)`. The abstract exception domain is
`ExceptionalByTarget` (`abstractions/Exceptions.scala`): exceptions with the same target (jump target, return, or pc
that raised an exception) are joined, including their effect states, using `joinOut`/`widenOut` of the effect stack.
When an exception leaves a callee, it keeps the callee's heap but gets the caller's operand stack and locals. For the
concrete interpreter the effects are stateless, so the captured state is `()`.

The switch instructions had a related problem: `tableswitch` assigned the target to a variable inside joined branches
and jumped once afterwards, and both switches compared abstract values with `==`. Now every case is a branch with
its own jump.
Additionally, abstract basic blocks end before control-flow join points (`endsBlockBefore`), so the states of all
paths are joined there instead of analyzing the rest of the method once per path.

**Added:** a new reference domain: a reference is a set of abstract objects and arrays (identified by allocation
site), plus flags for "may be null" and "may be unknown". Field accesses, virtual calls (dispatch on each possible
receiver class), array operations (one summary element per array, bounds checks with constant lengths/indices),
`instanceof`, reference equality and exception dispatch (each abstract exception goes to the first matching handler)
are implemented on this domain. Heap updates are weak. Handlers are applied lazily per exception target.
Library (JDK) and native methods are not analyzed: they return an unknown value and are assumed not to modify the
analyzed program's state; static initializers of library classes are not executed.

### 11. Summaries of library methods

**Missing:** library methods were assumed to throw no exceptions, to have no side effects on the program and to
call no methods of the program. On the OpenJDK tests this made the analysis unsound for 22 tests (see the OpenJDK section). The
test pattern `try { libraryCall(); throw new RuntimeException("failed"); } catch (ExpectedException e) {}` made it
conclude that `main` always throws. 20 of the 22 tests check library methods that throw. The other two have
different causes:
`OverrideSealedTest` compares string literals with `!=`, and string literals of different `ldc` instructions were
different abstract objects; `LocalizedMessage` relies on `Throwable.toString()` calling the overridden
`getLocalizedMessage()` of the program.

**Added:** `analyses/LibrarySummaries.scala` describes, per library method, which exceptions it may throw under
which preconditions on its arguments, and its side effects. The exceptions and preconditions are taken from the
source code of the JDK 21 class library, which is the class library the analysis runs against (checked exceptions
are included, e.g., `IOException` of `Runtime.exec`; errors that can occur in every method, such as
`StackOverflowError` and `OutOfMemoryError`, are ignored). Each precondition is decided in three-valued logic:
the exception is thrown definitely, possibly, or not at all, based on constant integers, array lengths, nullness and
known string contents. The checks are evaluated in source order, so a definite exception makes the later checks
unreachable. Pure methods (`parseInt`, `decode`, `parseDouble`, `UnicodeBlock.of`, `translateEscapes`, ...) are
evaluated with the analysis's own class library when all arguments are known, which gives the exact result or the
exact exception. The length of a `StringBuilder`/`StringBuffer` is unknown to the analysis, since it does not
analyze the methods that change it. Preconditions on the length are therefore decided only when the arguments alone
decide them (a negative index, `begin > end`, an overflowing `offset + len`, ...); otherwise the exception is
possible.

| Method(s) | Exceptions and preconditions |
|---|---|
| `Integer.parseInt(String[, int])`, `valueOf`, and the same for `Long`, `Short`, `Byte` | `NumberFormatException` if the string is null, the radix is not in `[2, 36]`, or the string is not a number in range |
| `Integer/Long.parseInt/parseLong(CharSequence, int, int, int)` | `NullPointerException` if `s` is null; `IndexOutOfBoundsException` if not `0 <= begin <= end <= s.length()`; `NumberFormatException` if the radix is invalid, `begin == end`, or the range is not a number; any exception if `s` is an object of the program (`length()`/`charAt()` are called back) |
| `Integer/Long/Short/Byte.decode(String)` | `NullPointerException` if null; `NumberFormatException` otherwise possible |
| `Double.parseDouble`, `Float.parseFloat`, `valueOf(String)` | `NullPointerException` if null (`trim()`); `NumberFormatException` otherwise possible |
| `Character.UnicodeBlock.of(int)` | `IllegalArgumentException` if the code point is not in `[0, 0x10FFFF]` |
| `String.translateEscapes()` | `IllegalArgumentException` for an invalid escape |
| `Runtime.exec(String)` | `NullPointerException` if null; `IllegalArgumentException` if empty; `ArrayIndexOutOfBoundsException` if white space only; possibly `SecurityException`, `IOException`, `UnsupportedOperationException` |
| `IncompleteAnnotationException(Class, String)` | `NullPointerException` if either argument is null |
| `Throwable.toString()`, `getLocalizedMessage()` | calls `getLocalizedMessage()`/`getMessage()` of the receiver, which the program may override |
| `StringBuilder`/`StringBuffer`: `charAt`, `codePointAt`, `deleteCharAt`, `setCharAt`, `codePointBefore` | `StringIndexOutOfBoundsException` if the index (`index - 1` for `codePointBefore`) is not in `[0, length)` |
| `codePointCount(int, int)`, `offsetByCodePoints(int, int)` | `IndexOutOfBoundsException` for indices outside the sequence (and offsets that leave it) |
| `getChars(int, int, char[], int)` | `StringIndexOutOfBoundsException` if not `0 <= srcBegin <= srcEnd <= length`; `NullPointerException` if `dst` is null; `IndexOutOfBoundsException` if the destination range is not within `dst`; writes into `dst` |
| `setLength(int)`, `delete`, `replace`, `substring`, `subSequence` | `StringIndexOutOfBoundsException` for invalid indices; `replace` also `NullPointerException` |
| `appendCodePoint(int)` | `IllegalArgumentException` for an invalid code point |
| `append(char[])`, `append(char[], int, int)`, `append(CharSequence[, int, int])`, `append(Object)` | `NullPointerException` for a null array; `IndexOutOfBoundsException` if the range is not within the array/sequence (null is `"null"`); `append(Object)` calls `toString()` of the argument |
| `insert(int, ...)` (all overloads) | `StringIndexOutOfBoundsException` if the offset is not in `[0, length]`; the variants with ranges and arrays as for `append`; `insert(int, Object)` calls `toString()` first |
| `indexOf`/`lastIndexOf(String[, int])` | `NullPointerException` if the string is null |
| constructors `StringBuilder/StringBuffer(int / String / CharSequence)` | `NegativeArraySizeException` for a negative capacity, `NullPointerException` for null |

Calls on unknown receivers (e.g., `("\\" + s).translateEscapes()`, where the concatenation is unknown) also use the
summary of the statically resolved library method. String literals are now interned: all literals with the same
content are one abstract object (`Site.StringLiteral`), which makes `==` on literals sound (and exact), and gives
the summaries the content of literal arguments.

`LibrarySummariesTest` checks 46 target methods in `programs/LibraryExceptionTargets.java` (soundness against the
concrete interpreter, and exact results for the 33 methods whose preconditions the analysis can decide).

### 12. Reflection

**Missing:** the reflection API was not supported. In the concrete interpreter, `Class.forName` reached the native
`forName0`, and the member lookups (`getDeclaredMethods`, `getMethod`, `getDeclaredConstructors`, ...) ended in the
natives `getDeclaredMethods0/Fields0/Constructors0` (140 OpenJDK runs were *unsupported* because of these natives).
`Method.invoke`, `Constructor.newInstance` and `Field.get/set` use method accessors that the JDK generates at run time
with method handles. The constant analysis treated all of it as opaque library code: `Class.forName`, `getMethod` and
`invoke` returned unknown values, and a reflective call neither executed the invoked method nor had its side effects
or exceptions; every `ldc` of a class allocated a separate abstract object, so class literals could not be compared.

**Added (concrete interpreter):** `ReflectionModel` (the concrete instance of the interface `generic.ReflectionModels`,
called from `ConcreteJDKModels`) models the most common operations:
* class lookup: `Class.forName0` (all variants of `forName`: binary names and array descriptors, initialization on
  request, `ClassNotFoundException`), `getInterfaces`, `getDeclaredClasses`, `getDeclaringClass0`,
  `getEnclosingMethod0`; `Class.getModifiers` now uses the flags of the `InnerClasses` attribute for member classes;
* member lookup (`ReflectionLookup`, shared with the analysis): `getDeclaredMethods/getMethods`,
  `getDeclaredConstructors/getConstructors`, `getDeclaredFields/getFields`, `getDeclaredMethod/getMethod`,
  `getDeclaredConstructor/getConstructor`, `getDeclaredField/getField`, with the JDK semantics for inherited and
  interface members (`getMethods` keeps the most specific methods, `getField` searches superinterfaces before
  superclasses, bridge methods are resolved by the most specific return type) and the JDK's exception messages;
* `Method.invoke`, `Constructor.newInstance`, `Class.newInstance`: access checks (`Reflection.verifyMemberAccess`,
  skipped after `setAccessible(true)`), virtual dispatch, receiver checks, argument count and unboxing with widening
  conversions (`IllegalArgumentException`), `InstantiationException` for abstract classes, and
  `InvocationTargetException` for exceptions of the invoked method (`Class.newInstance` rethrows them unwrapped);
* `Field.get/set` and the primitive getters and setters (`getInt`, `setLong`, ...) for static and instance fields,
  with widening conversions and the checks for `final` fields; `setAccessible`, `trySetAccessible`;
* `java.lang.reflect.Array`: `get/set`, the primitive getters and setters, and `multiNewArray`.

The `Method`, `Constructor` and `Field` objects are allocated with the fields the JDK's Java code reads (`clazz`, `name`,
`returnType`, `parameterTypes`, `modifiers`, ...), so `getName`, `getParameterTypes`, `toString`, `equals` or
`Modifier.isStatic(m.getModifiers())` are interpreted from the bytecode of the JDK; the reflected member is recovered
from these fields. `getSimpleName` is now cached per class and only interned for top-level classes in the unnamed
package (as on HotSpot, where it is a substring of the name). Annotations, generic signatures and the module system
(`InaccessibleObjectException`) are not modeled.

**Added (constant analysis):** `analyses/ReflectionModel` (the abstract instance of `generic.ReflectionModels`, one
operation per JDK method like `generic.JDKModels`) models the same operations abstractly:
* every type has a single abstract class object (`Site.ClassObject`), which is the result of class literals,
  `getClass`, `Class.forName` with a known name and the `TYPE` fields of the wrapper classes (`int.class`). Comparisons
  of class objects are decided, and `getName`, `getSimpleName`, `isInstance`, `isAssignableFrom`, `isInterface`,
  `isArray`, `isPrimitive`, `getSuperclass`, `getComponentType` and `cast` of known classes are exact;
* every member has a single abstract `Method`/`Constructor`/`Field` object (`Site.ReflectiveMember`). Lookups with a known
  class and name are exact for methods without parameters; since the analysis summarizes the elements of the `Class[]`
  array of the parameter types (joined with the default value `null`), they only exclude candidates otherwise, and
  `NoSuchMethodException` is possible;
* `Method.invoke`, `Constructor.newInstance`, `Class.newInstance`, `Field.get/set` (and the primitive variants),
  `setAccessible`, `Array.newInstance/getLength/get/set` invoke and access the reflected members with the checks of the
  JVM, decided in three-valued logic, and wrap the exceptions of invoked methods in `InvocationTargetException`s
  (`GenericInterpreter.catchThrown`);
* boxing: `valueOf` of the wrapper classes allocates boxes that hold their value, at `Site.BoxedConstant(type, value)`
  for the values cached by the JDK (so `==` on boxes stays sound) and at `Site.Box(site)` otherwise; `intValue` and its
  siblings read the value. Without this, the arguments and results of reflective invocations would be unknown.

Operations on reflective objects that are unknown to the analysis (e.g., the class loaded by an unknown name) return an
unknown value and may throw any exception; their side effects on the analyzed program are not analyzed (as for other
library methods).

`Reflection.java` exercises the concrete model and is compared with the JVM like the other programs.
`ReflectionAnalysisTest` checks 65 target methods in `programs/ReflectionTargets.java` (soundness against the concrete
interpreter, and exact results for the 43 methods whose name ends with `Precise`); the `main` method of
`ReflectionTargets` runs all targets by reflection, which compares their concrete results with the JVM.

### 13. Models of library methods that return or change objects of the program

**Missing:** the NJR-1 soundness tests (below) showed that the analysis was unsound for programs that get their own
objects back from library methods. A library method returned an unknown value, and a call of a method of the program
on an unknown object was not analyzed, because the analysis cannot know which method is called. For example,
`PieceType.values()` returns `$VALUES.clone()` (a native method), and the program then calls `isPromotable()` on the
elements; a parser stores its nodes in an `ArrayList` and calls `setValid` on the nodes it gets back from the iterator.
In both programs, the analysis did not analyze these calls, and everything that depends on them was unsound. Further
causes were library methods that change objects of the program: the constructor of the library superclass
`org.antlr.runtime.Parser` initializes the field `input` of the parser of the program (the analysis assumed `null`),
`String.getChars` writes into an array of the program (the analysis assumed `'\0'`), and library constructors
initialize the public fields of library objects that the program reads.

**Added:** `analyses/AbstractJDKModels.scala` (the instance of the analysis of the interface `generic/JDKModels.scala`,
which has one operation per modeled JDK method; `ConcreteJDKModels.scala` is the instance of the concrete interpreter):

* `Object.clone` (also of collections): a shallow copy allocated at the call site, as in the concrete interpreter.
* `java.util` collections and maps allocated by the program have abstract contents, stored at synthetic fields of the
  object: the elements, or the keys and values. The models of `add`, `put`, `addAll`, `set`, `push`, `offer`, the
  copy constructors, ... join the values into the contents (weak updates), the models of `get`, `remove`, `poll`, `pop`,
  `peek`, `first`, `floorKey`, `getOrDefault`, `toArray`, ... return them, with the exceptions of the JDK
  (`IndexOutOfBoundsException`, `NoSuchElementException`, `EmptyStackException`, `NullPointerException` for null keys of
  sorted maps and Hashtables, `UnsupportedOperationException` for writes through views, ...). Iterators, views
  (`keySet`, `values`, `entrySet`, `subList`, `headMap`, ...), map entries, `Arrays.asList`, the wrappers of `Collections`
  (`unmodifiable*`, `synchronized*`, `singleton*`, `empty*`) are abstract objects allocated at `Site.LibraryView(kind,
  call site)` that refer to the object whose contents they give access to. Their class is the interface that the
  library method declares, since their concrete class is unknown; `instanceof` checks on them are only decided for
  supertypes of that interface, and calls on them are dispatched to the method of the interface.
* the models call the methods of the program that the JDK calls: `hashCode` and `equals` of the keys of hash-based
  collections, `compareTo` or the comparator of sorted collections and priority queues (in both directions), `equals`
  for `contains`/`indexOf`/`remove`, `compareTo`/`compare` for `Collections.sort/max/min`.
* `ThreadLocal`: the value is stored at a synthetic field; `get` also returns the initial value (`initialValue`, which
  the program may override, or the supplier of `withInitial`).
* `java.lang.ref.Reference`: the referent is stored at a synthetic field; `get` may also return `null`.
* `System.arraycopy` and `Arrays.fill` write the copied values into the destination array.
* library methods without a model or summary may throw the exceptions of their `throws` clause.
* effects of library methods without a model: the contents of the collections that they get become unknown (they may
  add anything), the fields that library classes declare in the objects that the program allocated and passes to them
  become unknown (e.g., the constructor of a library superclass), and the elements of the arrays that they get become
  unknown, unless the method only reads them (`String` except `getChars`/`getBytes`, `Arrays` except `fill`/`setAll`,
  print streams and writers).

The concrete interpreter executes the bytecode of the JDK for these methods; for `ThreadLocal` and weak references it
needed models of the native methods `Reference.refersTo0`, `get0` and `clear0` (there is no garbage collector, so
references are only cleared explicitly).

Remaining soundness assumptions: contents are only tracked for collections of library classes that the program
allocates (not for subclasses in the program, whose methods may be overridden, and not for collections that library
methods create); collections that are reachable from the arguments of an unmodeled library method only through other
objects keep their contents; methods of the program called by unmodeled library methods (e.g., the consumer of
`forEach`, `toString` called by `println`) are not analyzed.

`JDKModelsTest` checks the models with the 88 targets of `programs/JDKModelTargets.java` (one per model or
exception case). Each target stores objects of the program in a library data structure, gets them back and calls a
method of the program on them. The test checks, with the instrumented interpreters of the NJR-1 tests, that the analysis
evaluated every instruction that the concrete interpreter executes (including `hashCode`, `compareTo`, ... called by
the JDK) in an abstract state that describes the concrete state, and that the abstract result describes the concrete
result; a second test per target checks the concrete interpreter against the JVM. All 176 tests pass. Without the new
models and effects, 77 of the first 85 soundness tests fail; the others return results that do not depend on the objects
(sizes, `null` checks, arrays of primitive values). The results are mostly `⊤`, because of the weak heap updates
(fields of objects are joined with their default value): the tests check that the analysis knows which objects of the
program the library returns, not the values of their fields.

## Problematic existing code

* **Jumps as recursive calls** (concrete interpreter): see 2. The design is needed for the abstract fixpoint, but the
  concrete interpreter should not pay for it; it now overrides `enterMethod`.
* **`JoinedExcept` + `frame.data`**: deferred exception handling and per-frame mutable "current pc" do not fit
  together; the pc is now part of `ThrowObject`.
* **Eager `handle` in `Exceptions.scala`** and **stateless abstract exceptions**: unsound for abstract interpreters,
  see 10. Every sturdy language that models control flow with `JoinedExcept` has to capture the effect state in the
  exception; the JVM interpreters now do this the same way as the WebAssembly interpreter. The redundant object-level
  `except` of `Interpreter` was removed, since the abstract exceptions need the effect stack of an instance.
* **Name-based native dispatch** (`GenericInterpreterNativeMethods`): matched user methods with the same names and
  was mostly unimplemented. It was removed in favor of `invokeModel`/`ConcreteJDKModels`.
* **Java 6 linking**: modern class files (version ≥ 52) need Java 8/11 semantics; the Java 24 variant in
  `algorithms/java24` is unused and incomplete. The used algorithms in `algorithms/java6` were updated in place (and
  should probably be renamed).
* **Separate allocators sharing one store** (concrete interpreter): `objAlloc`, `arrayAlloc`, ... are independent
  counters over the same address space `(Site, Int)`. Object ids and array ids collide (harmless today, since they are
  only compared within their kind), which is fragile.
* **Value-level performance**: the concrete store is an immutable `Map` keyed by `(Site, Int)` whose hash includes
  OPAL `Method` objects, every instruction allocates a `FixIn`, field accesses resolve the field every time. Programs
  with millions of instructions take seconds; a mutable store and caching of resolution results would help.
* **`TypeOps.ifInstanceOf[A]`** has no `Join[A]`, so abstract interpreters cannot join the two branches. The generic
  interpreter now only uses it to compute an `int` (0/1) and branches on that value.
* **Test suites depending on missing resources**: `FullConcreteSuite`/`FullAbstractSuite` expect test cases in
  `src/test/resources`, which are not in the repository.

## Property-based soundness tests

`InstructionSoundnessTest` (ScalaCheck) checks the soundness of the constant analysis against the concrete interpreter
for each JVM instruction. The targets are the public static methods of `InstructionTargets.java` (Java, 194 methods)
and `StackInstructionTargets.jasm` (25 methods for instructions and forms that javac does not emit: `swap`, `nop`,
`goto_w`, all forms of `dup_x2`, `dup2`, `dup2_x1`, `dup2_x2` and `pop2`, the raw results of `lcmp`/`fcmp<op>`/`dcmp<op>`, and
stores of ints to `byte`/`boolean`/`char`/`short` arrays and fields without a narrowing conversion). The `.jasm` file is
assembled with asmtools into the test class path when the tests are compiled (`Test / resourceGenerators` in `build.sbt`).
Each method exercises one instruction (or a small group that javac only emits together) on its parameters; together
they cover all instructions except `jsr`/`ret` (rejected by the analysis) and `ldc` of method types and dynamic
constants.

For each method `m`, the test generates concrete arguments `c` and abstract arguments `a` with `c ∈ γ(a)`: every
abstract argument is either the constant `c` or ⊤. The generators prefer edge cases (0, ±1, `MIN_VALUE`, `MAX_VALUE`,
shift distances around 32 and 64, NaN, ±0.0, ±∞, values at the bounds of integer conversions) and small ints, which
select references and index arrays. It then checks that the outcome of the concrete interpreter on `c` is described by
the outcome of the analysis on `a`:

* if the concrete interpreter returns `v`, the analysis may return normally with a result `r` such that `v ∈ γ(r)`
  (constants describe values with the same bits, except that all NaNs are equal; references describe `null` and
  objects/arrays by class, array type and length);
* if the concrete interpreter throws an exception of class `C`, the analysis may throw an object of class `C` (or an
  unknown object). Exceptions that leave the method stay in the exception state of the analysis, also when the method
  may return normally.

References cannot be passed as arguments, so methods that test instructions on references choose the reference with an
int parameter (`null`, an object allocated by the static initializer, or new objects of different classes); when the
analysis does not know the selector, it joins the references. Array lengths are taken modulo a small number and loop
bounds are masked, so that arbitrary arguments stay cheap for the concrete interpreter.

Since the concrete interpreter is the reference of the soundness test, a second test per method calls the method on the
JVM by reflection and checks that the concrete interpreter computes the same result or throws the same exception.

The number of samples per method is set with `INSTRUCTION_TESTS_SAMPLES` (default 100; all 438 tests take about 50 s,
1000 samples about 3 minutes). The tests found the following bugs, which are fixed:

| bug | instructions | effect |
|---|---|---|
| float to integer conversions used `Overflow.Fail` | `f2i`, `f2l`, `d2i`, `d2l` | the analysis failed (never returned) for NaN and values out of range, and reported a possible failure for ⊤; the JVM converts NaN to 0 and saturates at the bounds. The generic interpreter now uses `Overflow.JumpToBounds`, the concrete interpreter's overrides of the conversions were removed |
| IEEE 754 remainder | `frem`, `drem` | the analysis used sturdy-core's `Math.IEEEremainder`, whose result can differ from the JVM's `%` (e.g., in its sign); it now uses the JVM remainder like the concrete interpreter |
| no `ArrayStoreException` | `aastore` | the analysis never threw it; `AbstractArrayOps.set` now checks the classes of the stored objects against the component types of the arrays (unknown arrays and objects may always throw) |
| class initialization state not part of the analysis state | `getstatic`/`putstatic` | the static field table belongs to the state of the fixpoint and of exceptions, but the table of initialized classes did not. When the fixpoint reset the state, a class could be marked as initialized while its static fields were missing, and the analysis crashed with `NoSuchElementException: key not found: ()` (also the cause of the crashes of `TestPrivateLookup` and `WinCommand`). The table is now part of the state, and its join (which returned the first argument and reported a change if the arguments differed) is a proper join with a new `MaybeFailure` result (now `analyses/AbstractInitState`: the generic interpreter only knows the results of the JVM and branches with `ifInitializationFailed`) |
| no narrowing of `boolean` array elements | `bastore` | the concrete interpreter and the analysis truncated ints stored to `boolean` arrays to a byte; the JVM keeps the lowest bit |
| no narrowing of fields | `putfield`, `putstatic` | ints stored to `boolean`, `byte`, `char` and `short` fields were not narrowed (javac always emits the conversion, so only hand-written bytecode is affected) |

## OpenJDK tests

The JCK cannot be used (its license forbids copying and running it outside of a licensed setting), so the
interpreters are evaluated on OpenJDK's own regression tests (GPLv2, not checked in; `openjdk-tests/` is ignored by git):

```
sbt "sturdy_jvm_bytecode/prepareOpenJdkTests"            # downloads openjdk-21 21.0.13.1+2 sources (Ubuntu archive)
sbt "sturdy_jvm_bytecode/prepareOpenJdkTests /path/to/openjdk-21_21.0.13.1+2.orig.tar.xz"   # or a local archive
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.OpenJdkConcreteTest"
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.OpenJdkAbstractTest"   # runs both interpreters
```

`prepareOpenJdkTests` (`project/OpenJdkTests.scala`) extracts `test/hotspot/jtreg/runtime`, `test/jdk/java/lang` and
`test/lib`, parses the jtreg tags, compiles the `@run main` tests with `javac` (and `.jasm`/`.jcod` files with
asmtools) and writes `openjdk-tests/tests.tsv` (983 runs) and `skipped.tsv` (tests with `@requires`, shell/driver
tests, native libraries, negative compilation tests, preview features). Every run is first executed on the real JVM
(cached in `jvm-results.tsv`); runs that fail there (missing jtreg options, child JVMs, ...) are reported as
`jvm-fail`. Each run has a 30 s budget. The reports are written to `openjdk-tests/report-concrete.md` and
`openjdk-tests/report-constant-analysis.md`.

| outcome | concrete interpreter | constant analysis (before summaries) | constant analysis (with summaries) | constant analysis (with summaries and output caching) | constant analysis (current: class initialization state in the analysis state) |
|---|---|---|---|---|---|
| pass | 188 | 712 | 737 | 753 | 750 |
| fail | 193 | 22 | 0 | 0 | 0 |
| unsupported | 348 | 1 | 1 | 13 | 13 |
| error (crash of the interpreter) | 0 | 4 | 4 | 5 | 5 |
| timeout | 63 | 53 | 50 | 21 | 24 |
| jvm-fail | 191 | 191 | 191 | 191 | 191 |

Concrete interpreter: *pass* means the program terminates normally (or throws if `@run main/fail`). Almost all
*unsupported* results are native methods that are not modeled yet, mostly reflection (`Class.forName0`,
`getDeclaredMethods0/Fields0/Constructors0`, `getRawAnnotations`, 140 runs), `Thread.getNextThreadIdOffset` (38),
`java.lang.ref.Reference` (55) and `UnixFileSystem.initIDs` (26). Most *fail* results are consequences of the same
gaps: `NoClassDefFoundError`/`ExceptionInInitializerError` raised because the initialization of a JDK class
(`java.lang.management`, `java.lang.invoke.MethodHandles`, the class loaders) hit an unmodeled part of the VM.

Constant analysis: *pass* means the analysis terminates without crashing, and *fail* means it is unsound – the
concrete interpreter completes `main` normally, but the analysis concludes that `main` always throws. Before the
library summaries (section 11), 22 runs were unsound; with them, none is. The 5 crashes are `jsr`/`ret`
(`LastJsrTest`, an `ArrayIndexOutOfBoundsException` instead of an unsupported-instruction report), out-of-memory
errors in three of the `modules/AccessCheck` tests (`UmodUPkg`, `UmodUpkgDiffCL_NotExp`, `UmodDiffCL_UmodUpkg`), and
OPAL failing to read the dynamic constants of `AccModuleTest` (the concrete interpreter fails the same way).

Making the class initialization state part of the analysis state (found by the property-based tests, see below)
fixed the `NoSuchElementException: key not found: ()` crashes of `TestPrivateLookup` and `WinCommand`, which now pass.
It made the `modules/AccessCheck` tests more expensive, though: two of them that passed now run out of memory, and
three now time out (`UmodUpkgDiffCL_ExpQualOther`, `UmodUpkgDiffCL_Umod`, `UmodUpkg_ExpQualOther`). These tests
initialize many classes of the module system; the likely cause (not yet confirmed) is that in-states that differ only in which classes are initialized are no
longer merged.

### Timeouts

Of the 50 timeouts, none was a termination problem: instrumenting the widening of `StackedStates` showed no widening
step that reported `Changed` for an unchanged in-state. The causes were:

* **Recomputation of non-recursive fixpoint nodes.** Join points (jump targets) and method entries are fixpoint nodes
  whose output is the result of the rest of the method. `StackedStates` caches the output of a node only when it is part
  of a recursive component (`storeNonrecursiveOutput = false` in sturdy-core), so the analysis re-evaluated the rest
  of a method every time it reached a join point again in an in-state it had already seen, which made loops with
  many join points (e.g., `switch` statements, nested conditions) exponential. The JVM constant analysis now uses
  `StackedStates(storeNonrecursiveOutput = true)`; the sturdy-core default is unchanged.
* **Harness misclassification.** 12 runs whose class files OPAL rejects (`InconsistentProjectException`: classes defined
  twice, invalid `invokespecial` targets) were reported as timeouts. They are now reported as *unsupported*.
* **Floating point constants.** `Topped` compared `Double`/`Float` values with `==`, so `NaN` was never equal to
  itself (joining two `NaN` constants returned `Changed`), and `0.0` and `-0.0` were considered equal (unsound).
  `Topped` (sturdy-core) now compares floating point values by their raw bits.

Besides the three `AccessCheck` tests, the remaining 21 timeouts are performance problems: programs with large loops over many values (`Character/Supplementary`,
the `Math`/`StrictMath` tests, `ParseHexFloatingPoint`), many methods with large in-states (`ImplicitStringConcatShapes`,
`reflect/Parameter`, `CatchExceptionTest`) and long call chains through library-like code (`LoggerInterfaceTest`,
`annotation/UnitTest`). In these runs the in-state of each fixpoint node includes the whole heap, so hashing and
comparing in-states dominates; join points that evaluate the rest of the method also nest the fixpoint iteration
of loops. Possible next steps are a basic-block-based fixpoint structure and cheaper in-state hashing.

### Caching the hash of analysis states

`StackedStates` indexes its stack and its output cache by `(node, in-state)` and hashes the in-state of a node about
five times per visit (lookups in the stack and the cache, insertion, removal, storing the output). The in-state is the
compound state of an `EffectList` (operand stack, store, call frame, static fields, ...), and its hash code traversed
the states of all effects each time. The state of an `EffectList` is now an `EffectListState` (sturdy-core), which
computes its hash code once; equality compares the cached hash codes first.

The harness records the running time of the constant analysis per run (without loading the project) in
`openjdk-tests/timings-constant-analysis.tsv`. Full suite, before and after the change (same machine, one run each):

| runs | before | after | change |
|---|---|---|---|
| pass in both (748 runs) | 531.8 s | 462.3 s | −13 % |
| pass in both, without `modules/AccessCheck` (724 runs) | 496.8 s | 440.1 s | −11 % |
| runs that took ≥ 5 s before (32 runs) | 399.6 s | 324.5 s | −19 % |
| runs that took < 100 ms before (567 runs) | 8.6 s | 18.9 s | (noise, see below) |

To estimate the run-to-run variation, the 78 runs that took at least 1 s before (without `modules/AccessCheck`) were
analyzed twice more with each version, alternating between the versions. Their total time was 458.7 s, 445.7 s and
449.2 s before (mean 451.2 s) and 404.3 s, 405.6 s and 392.2 s after (mean 400.7 s): the variation between runs of
the same version is about 3 %, the improvement 11 %.

The gain is largest for the long-running analyses, whose in-states contain large stores (e.g., `reflect/Generics/Probe`
27.8 s → 21.0 s, `ref/ReferenceEnqueuePending` 22.5 s → 16.2 s, `annotation/TypeAnnotationReflection` 12.4 s → 8.9 s).
Analyses that are dominated by arithmetic on many values (`Math`/`StrictMath` tests) change by less than ±10 %.
Three runs that timed out before now pass (`StringBuffer/Supplementary`, `StringBuilder/Supplementary`,
`reflect/AccessFlag/MethodAccessFlagTest`, all just below the 30 s budget).

The running times of the `modules/AccessCheck` tests vary strongly between runs of the same code (from 40 ms to over
30 s, and between pass, timeout and out of memory), so they are excluded from the comparison; the sum of the runs below
100 ms is dominated by two of them (`ExpQualToM1`, `UmodDiffCL_ExpQualOther`: ~0.1 s → ~10 s).

### OpenJDK 25

The same harness runs the regression tests of OpenJDK 25 on the JDK 25 (`jdk-25.0.3+9`) that the Docker image and the
Qualitas tests use (`openjdk25-tests/`, ignored by git; 923 runs, of which 138 fail on the real JVM):

```
sbt "sturdy_jvm_bytecode/prepareOpenJdk25Tests"
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.OpenJdk25ConcreteTest"
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.OpenJdk25AbstractTest"    # runs both interpreters
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.OpenJdk25SoundnessCheck"  # where an unsound run goes wrong
```

`OPENJDK_TESTS=<file>` restricts a run to the tests listed in the file (one path per line; the reports then end in
`-selection.md`), `OPENJDK_TIMEOUT=<seconds>` changes the budget of 30 s, and `OPENJDK_DEBUG=1` prints the call stack
of the concrete interpreter when it crashes.

| outcome | constant analysis (first run) | constant analysis (current) | concrete interpreter (first run) | concrete interpreter (current) |
|---|---|---|---|---|
| pass | 747 | 755 | 350 | 396 |
| fail | 10 | 0 | 241 | 242 |
| unsupported | 11 | 5 | 94 | 38 |
| error (crash of the interpreter) | 3 | 6 | 5 | 11 |
| timeout | 14 | 19 | 95 | 98 |
| jvm-fail | 138 | 138 | 138 | 138 |

The *current* columns are from the last full run. It came before the fixes for the class initialization, `instanceof`
of arrays and private interface methods. With those fixes, `ExceptionInClassInitialization` passes, `annotation/UnitTest`
no longer crashes (it reaches `MethodHandleNatives.init`), and the five runs of `PrivateInterfaceCall` pass with a
larger budget.

The changes that JDK 25 needed:

- *VM interfaces that changed since JDK 21:* the stack walker (`ClassFrameInfo`, `StackFrameInfo.expandStackFrameInfo`,
  the new signatures of `callStackWalk` and `fetchStackFrames`), the byte order of `StringUTF16` (it now comes from
  `Unsafe`, little endian), `Unsafe.copySwapMemory0`, `Class.getSimpleBinaryName0`, `Class.getClassFileVersion0`,
  `Thread.sleepNanos0`, `PhantomReference.clear0`, `Thread.getStackTrace0`, `Finalizer.isFinalizationEnabled` and the
  package natives of `BootLoader`, which now also report the packages of the program.
- *`invokespecial` in interfaces:* the receiver must be a subtype of the interface (`IllegalAccessError`, as HotSpot
  checks it), and special method handles check that the receiver is a subtype of the caller
  (`IncompatibleClassChangeError`); `findVirtual` of a private interface method checks the interface.
- *Class initialization:* a class whose superclass fails to initialize is erroneous too (JVM spec §5.5, step 7), and a
  later use of an erroneous class throws `NoClassDefFoundError` caused by an `ExceptionInInitializerError`.
- *`instanceof` of arrays (concrete interpreter):* `int[]` is not an instance of `Object[]`, and an object is not an
  instance of an array type.
- *Unsound analysis runs (10 → 0):* lambdas whose arguments must be converted to the types of the implementation,
  `Object` methods reached through an interface handle, `ConstantCallSite.dynamicInvoker`, the varargs of bound
  handles, summaries of `Enum.valueOf`, `ClassLoader.resources` and `System.setSecurityManager`, the
  `IllegalStateException` of a stream that was already consumed, and the arguments of `main` (the analysis used to
  start with an empty argument array; it now uses the arguments of the run).
- *The harness:* classes of the JDK in the class path of a test are dropped (the JDK's own versions are used), the
  `ACC_MODULE` flag of `module-info` classes is cleared, and a `main` that is inherited from a superclass is found.

What remains:

- *Constant analysis:* all *errors* are out-of-memory errors of the exhaustive `StrictMath` tests, except
  `TestSigParse`, whose malformed signatures OPAL rejects. Four of the *unsupported* runs are class files that the
  verifier would reject (`Test7116786`, `NameAndTypeSig`, `LoadHandlerInTry`,
  `TestInvokeSpecialInterface#verified`); the fifth uses dynamic constants of type `double` (`TestDynamicConstant`).
- *Concrete interpreter, failures:* most of them need parts of the VM that are not modeled:
  - `java.lang.management` (`TestVerboseClassLoading` 22 runs, `TestVerboseMemory` 16, `InputArgument` 4);
  - compiling Java code at run time (`jdk.test.lib.compiler`, 15);
  - defining classes at run time (`ClassLoader.defineClass1`, `Redefine*`);
  - class files that HotSpot's parser rejects (`Expected ClassFormatError`, 5);
  - the module system for packages of the unnamed module (`GetPackage`, package annotations);
  - starting a child JVM (`Versions`).
- *Concrete interpreter, unsupported:* `MethodHandleNatives.init` (6 runs: the serialization of lambdas and
  exceptions, which creates method handles through `java.lang.invoke` instead of the models), `Deflater.init`
  (8 runs) and `ClassLoader.defineClass1` (9 runs).
- *Timeouts:* the exhaustive `Math`/`StrictMath` and `String` tests and the tests that warm up the JIT with thousands of
  iterations (`SpecialInterfaceCall`, `PrivateInterfaceCall`, which pass with a budget of 400 s).

## NJR-1 soundness tests

NJR-1 ([Normalized Java Resource](https://zenodo.org/records/4632231)) is a corpus of 293 Java 8 programs from GitHub,
each with a main class, its compiled classes and the compiled classes of its third-party libraries. The corpus (2.6 GB)
is not checked in (`njr-tests/` is ignored by git):

```
sbt "sturdy_jvm_bytecode/prepareNjrTests"                       # downloads njr-1_dataset.zip from Zenodo (checks its MD5)
sbt "sturdy_jvm_bytecode/prepareNjrTests /path/to/njr-1_dataset.zip"   # or a local copy
sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.NjrSoundnessTest"
```

`prepareNjrTests` (`project/NjrTests.scala`) extracts the classes of every benchmark (not the sources) and writes
`njr-tests/benchmarks.tsv`. `NjrSoundnessTest` treats the classes of a benchmark as the application and its libraries
and the Java SE modules of the JDK (`jmods/java.*.jmod`) as library code. For every benchmark it

1. runs the program on the JVM (without arguments or input, 30 s, cached in `njr-tests/jvm/`),
2. analyzes `main` with the constant analysis and records, for every instruction of the application, the join of the
   abstract states (operand stack and locals) in which the analysis evaluated it,
3. runs `main` with the concrete interpreter and checks before every instruction of the application that the analysis
   reached it and that the concrete state is described by the recorded abstract state: numbers by constants or `⊤`,
   `null` by a possibly-null reference, an object by an abstract object with the same allocation site and class (or by
   an object of the models that represents it: interned string literals, class objects, reflective objects, boxes,
   views of collections, results of modeled library calls allocated at the call site), an array by an abstract array
   with the same allocation site, type and length, and everything by an unknown reference,
4. checks that the outcome of `main` (normal return, or the class of an uncaught exception) is described by the
   analysis, unless the concrete interpreter throws an exception that the JVM does not throw.

The check runs during the concrete execution, so runs that the concrete interpreter does not complete (unsupported
native methods, timeouts) are checked up to that point. The analysis must complete, since the states of an incomplete
fixpoint iteration are no over-approximation. Violations in code that runs while a library method is on the concrete
call stack (callbacks of the library into the program that the analysis does not model) are reported separately and do
not fail a test. For the other violations, the harness reports the calls of library methods that returned objects of
classes of the program while the analysis only knew an unknown value, which points to missing models. The time budget
is 60 s per run of each interpreter (`NJR_TIMEOUT`), benchmarks run in parallel with `NJR_WORKERS`, and `NJR_TESTS`
selects benchmarks. The results are written to `njr-tests/report-soundness.md`, `violations.tsv` (every violation, with
the instruction, the concrete and the abstract value) and `progress.tsv` (one line per benchmark, as soon as it is done).

**Results** (60 s per run of each interpreter; the analysis without the models of section 13 was measured on 242 of
the 293 benchmarks):

| outcome | without the models (242) | with the models (293) |
|---|---|---|
| sound | 62 | 76 |
| sound, violations only under callbacks | 4 | 8 |
| unsound | 32 | 4 |
| analysis timeout | 139 | 205 |
| analysis error | 5 | 0 |

On the 242 benchmarks of both runs: of the 32 unsound benchmarks, 9 are sound with the models, 3 remain unsound and
20 now exceed the time budget; no benchmark that was sound became unsound, and 9 sound ones now exceed the time
budget. The models make the analysis analyze the methods of the program that it skipped before (calls on objects
returned by collections), which is the main reason for the additional timeouts. With 300 s, the analyses of 5
benchmarks that were unsound before (Parse4SJM, DrunkardGame, Drunkard, design_pattern, Patterns) complete and are
sound. In the 84 sound benchmarks, the concrete interpreter checked 23.9 million executions of 33 911 instructions of
the application; it stops early on many benchmarks (mostly unsupported native methods of `java.lang.ref`, files,
threads and AWT).

Almost all violations without the models were caused by library methods that return objects of the program
(collections and their iterators, `Object.clone`) or that change objects of the program (section 13). The other
fixes found by the benchmarks:

* library methods without a model or summary, and methods called on unknown objects, may throw the exceptions of
  their `throws` clause (`jbox2dtest` catches the `ClassNotFoundException` of `UIManager.setLookAndFeel`);
* `checkcast` now narrows the abstract value to the objects and arrays that pass the check. Before, the value of a
  field of type `Object` that holds a `String` or an array reached `aaload` after `checkcast [L...;` and the analysis
  crashed (`IllegalStateException: array operation on object`, 2 benchmarks without the models, 4 with them).
* the harness skips the outcome check when the concrete interpreter throws a different exception than the JVM (it
  reads the uncaught exception from the JVM's stderr), e.g., an `ExceptionInInitializerError` of a static initializer
  of `java.awt` that uses an unsupported part of the VM.

The 4 remaining unsound benchmarks violate soundness assumptions of the analysis:

* `nuigroup`: a static initializer of an AWT class fails on the JVM as well (`HeadlessException`); the analysis
  assumes that the static initializers of library classes succeed.
* `pegmachine`: the parser of the program extends `java_cup.runtime.lr_parser` (a library), whose `parse` calls the
  actions of the program, which set a static field; callbacks of unmodeled library methods are not analyzed.
* `TrieProto`: the protobuf runtime (a library) creates the objects of the program (generated message classes).
* `protobuf2`: `Method.invoke` on `java.lang.reflect.Method` objects that the reflection model does not know.

### Running time of the constant analysis

With the models of section 13, the analysis of 205 of the 293 benchmarks exceeds the budget of 60 s. `NjrProfilingTest`
(`NJR_TESTS` selects the benchmarks) analyzes benchmarks for `NJR_TIMEOUT` seconds, counts the evaluated instructions,
the computations of fixpoint nodes and their distinct in-states, and records a CPU profile with Java Flight Recorder
(`njr-tests/profile/`). Measured on 7 benchmarks that time out, from 5 to 208 classes (60 s each):

| benchmark | classes | evaluated instructions | distinct instructions | node computations | distinct in-states (nodes) | average store size |
|---|---|---|---|---|---|---|
| pipeline_simulator | 5 | 49 066 | 2 285 | 8 153 | 3 895 (248) | 2 967 |
| nurikabe | 24 | 72 590 | 2 668 | 8 921 | 2 869 (238) | 1 526 |
| Delaunay | 33 | 77 989 | 2 590 | 9 173 | 4 207 (241) | 1 820 |
| blocks | 51 | 119 637 | 2 449 | 13 792 | 10 262 (161) | 1 314 |
| db_comparison | 65 | 48 442 | 3 422 | 5 460 | 4 859 (380) | 1 848 |
| scripty | 208 | 92 411 | 2 108 | 22 757 | 6 912 (197) | 1 577 |
| Chess | 77 | 96 054 | 1 798 | 13 314 | 6 337 (203) | 1 074 |

The analysis evaluates only 800 to 2 000 instructions per second, and evaluates every instruction 14 to 53 times.
Two causes multiply:

1. **Every instruction costs time proportional to the size of the heap.** 60 % to 85 % of the CPU time is spent in
   joins of stores (`sturdy.data.JoinMap`), which iterate over all entries of the second store, hash every key twice,
   join every pair of values (also identical ones) and rebuild the map, even if nothing changes. The joins come from
   (a) the join of the effects of alternative computations (28 % to 50 % of the time): every operation with several
   outcomes (a field access or call on a possibly-null reference, a call with several receiver classes, `mayThrow`,
   an undecided branch, the alternatives of the models) joins the complete effect states of its alternatives; and (b)
   the states that exceptions, jumps and returns carry (20 % to 38 %): every jump, return and thrown exception
   captures the complete state (operand stack, locals, store, static fields), and states with the same target are
   joined (`JoinExceptionState`). Hashing accounts for about a third of the samples (`Statics.anyHash`,
   `MurmurHash3.productHash`): the hash codes of addresses (`Addr`, `Site`, `FieldIdent`) and abstract objects are
   recomputed deeply at every lookup, and the in-states of fixpoint nodes, which contain the whole store, are hashed
   for every push (17 %).
2. **The same code is analyzed many times.** `StackedStates` caches the result of a fixpoint node (method entry or
   join point) per exact in-state, and the in-state of a node contains the whole heap, the pending exceptions and the
   initialization state. In-states are only widened against the in-states of the same node on the stack (loops and
   recursion), so a method that is called in different heaps is analyzed again for each of them, although the
   analysis is configured as context-insensitive (`notContextSensitive` does not change the key of the cache). For
   example, the 53 instructions of `AbstractDirectionalPiece.controls` in Chess are analyzed with 2 661 distinct
   in-states in 60 s (59 238 evaluations). Inside loops, cached results of inner nodes are invalidated in every
   iteration of the enclosing loop and recomputed (`IDEX.getWriteALUOp` in pipeline_simulator: 541 computations
   with 21 distinct in-states).

### A global monotone heap

Following the diagnosis above, the constant analysis keeps the heap as one global state that only grows
(`AbstractInterpreter.Instance(..., globalHeap = true)`, run in rounds by `AbstractInterpreter.analyze`): the store is not part of the in- and out-states of fixpoint
nodes, of the states of jumps, returns and exceptions, or of the joins of alternative computations, and
`AbstractInterpreter.inRounds` analyzes the program in rounds (fresh fixpoint caches, the heap of the previous round)
until a round does not grow the heap. The soundness of this algorithm is proven in Lean in `sturdy-fixpoint-lean`
(theorems `embed_postfixpoint`, `round_sound` and `solve_sound`, based on Proposition 5.1 and Theorem 5.2 of the
paper on combinator-based fixpoint algorithms): the final round is a fixpoint computation for the abstract interpreter
specialized to the final heap. The heap becomes flow-insensitive: a read sees all values written anywhere, also later.
This is the default of the constant analysis; `AbstractInterpreter.analyze(proj, globalHeap = false)` (or
`Instance(..., globalHeap = false)`) selects the flow-sensitive heap, and `NJR_GLOBAL_HEAP=false` selects it in the
NJR tests.

Measured on the 7 benchmarks of the profile above (60 s): 6 of the 7 analyses complete in 3 to 18 s with 2 to 4
rounds (all 7 exceeded 60 s before), and the analysis evaluates 17 000 to 30 000 instructions per second instead of
800 to 2 000. On all 293 benchmarks (60 s):

| outcome | flow-sensitive heap | global heap |
|---|---|---|
| sound | 76 | 167 |
| sound, violations only under callbacks | 8 | 23 |
| unsound | 4 | 15 |
| analysis timeout | 205 | 86 |
| analysis error | 0 | 2 |

Every benchmark that is sound with the flow-sensitive heap is sound with the global heap, and the 4 unsound ones are
the same. The 11 additional unsound benchmarks are all benchmarks whose analysis did not complete with the
flow-sensitive heap; their violations are caused by the soundness assumptions of section 13 (subclasses of collections
in the program, e.g., `SampleSet extends ArrayList`; collections of third-party libraries, e.g., GNU Trove and Guava;
unmodeled library methods such as `Objects.requireNonNull`, `Optional.get` and `Class.getEnumConstants`; callbacks of
library methods, e.g., `Observer.update` called by `Observable.notifyObservers`). The 2 analysis errors are crashes of
benchmarks whose analysis did not complete before: a `TopValue` on the operand stack of `pop2`/`dup2` (InterviewTraining)
and an array operation on a value that also contains objects (jcores). Both are values that verified bytecode cannot
have at these instructions, and their cause is not known yet.

The first run with the global heap found two bugs of the existing implementation, which caused operand stacks of
callees to leak into their callers (stack height violations in 3 benchmarks); they occurred more often with the global
heap because fixpoint nodes hit the cache much more often:

* `StackedStates` joined the output state of a recurrent result (bottom: the state in which the computation was cut
  off) with the outputs of other iterations. A recurrent result and its state are now treated as bottom.
* the constant analysis kept the operand frame at the point of a jump, return or exception, whose handler restores the
  state carried by the exception; this frame was joined with operand frames of other heights (the join of operand
  frames pads the shorter one). The frame is now cleared after the state has been captured (`leaveThrownState`).

The tests of the constant analysis, the library summaries, the reflection models and the library models run with the
global heap and with the flow-sensitive heap (tests named "... with a flow-sensitive heap"); the instruction soundness
tests use the flow-sensitive heap (they inspect the state after a single instruction). All are sound; two reflection targets are no longer exact with a global heap (`++count` on a new
object reads the default value 0 before the write, but the global heap also contains the written value).
The WebAssembly tests could not be run in this environment (they need the native Apron binaries).

### Joins proportional to the difference of the maps

The profiles above show that most of the time goes into joins of maps (`sturdy.data.JoinMap`): with the global heap
39 % to 89 % of the CPU samples, with the flow-sensitive heap 64 % to 85 %. The join iterated over all entries of the
second map, joined every pair of values (also identical ones) and rebuilt the first map even if nothing changed. Two
changes, measured separately:

(a) `JoinMap`, `WidenFiniteKeyMap` and `CombineFiniteKeyMap` (`combineInto`) skip values that are identical (`eq`)
and only update the first map where a value changed, so an unchanged map is returned as it is.

(b) `sturdy.data.SharedMap`: an immutable map (a `Map`, usable wherever a `Map` is) with keys interned to integers and
the entries in a little-endian Patricia trie over the integers. Since the shape of the trie only depends on the set of
keys, maps that were derived from each other share all unchanged subtrees. The join skips shared subtrees and returns
the first map itself if the second adds nothing; every node caches the hash code of its entries (computed like
`MurmurHash3.mapHash`, so it agrees with the hash code of other maps with the same entries), and equality skips shared
subtrees and compares hash codes first. The store (`AStoreThreaded`) and the tables of `JoinableDecidableSymbolTable`
(the class initialization state of the constant analysis) are `SharedMap`s; `combineInto` uses the shared-subtree join
when one of the maps is a `SharedMap`. `SharedMapTest` checks the operations, equality, hash codes and joins against
`HashMap`.

Running times on the 7 benchmarks of the profile (60 s budget; NjrProfilingTest; the global heap needs 2 to 4 rounds):

| benchmark | global heap: baseline | (a) | (b) | flow-sensitive heap: baseline | (a) | (b) |
|---|---|---|---|---|---|---|
| pipeline_simulator | 3.1 s | 3.1 s | 2.2 s | timeout (36 k instr.) | timeout (86 k) | 18.5 s |
| nurikabe | 6.4 s | 5.7 s | 4.3 s | timeout (68 k) | timeout (178 k) | 28.0 s |
| Delaunay | 9.5 s | 8.0 s | 6.9 s | timeout (62 k) | timeout (139 k) | timeout (487 k) |
| blocks | 16.3 s | 14.8 s | 14.6 s | timeout (104 k) | timeout (204 k) | 39.3 s |
| db_comparison | 3.4 s | 3.5 s | 3.3 s | timeout (43 k) | timeout (109 k) | timeout (566 k) |
| scripty | timeout (1.06 M instr.) | timeout (1.35 M) | timeout (1.77 M) | timeout (85 k) | timeout (197 k) | timeout (1.42 M) |
| Chess | 10.6 s | 10.6 s | 8.1 s | timeout (87 k) | timeout (251 k) | 49.7 s |

With the flow-sensitive heap, where every state contains the whole store, (a) evaluates 2 to 3 times and (b) 8 to 26
times as many instructions per second as the baseline, and 4 of the 7 analyses complete (none did before). With the
global heap, (b) is 1.0 to 1.4 times faster; the remaining time of the joins is spent in joining abstract references
(`combineRef`: the union of sets of `AbstractObject`s, whose hash codes are recomputed deeply for every insertion) and
in the joins of the states of pending exceptions, not in the maps themselves. Caching the hash codes of abstract
values would be the next step.

On all 293 benchmarks (global heap, 60 s, 3 workers), baseline vs. (a)+(b):

| outcome | baseline | (a)+(b) |
|---|---|---|
| sound | 169 | 173 |
| sound, violations only under callbacks | 22 | 22 |
| unsound | 15 | 17 |
| analysis timeout | 85 | 79 |
| analysis error | 2 | 2 |

6 benchmarks complete that timed out before (2 of them are unsound: JaC64 and thnaeff_Util; the baseline with a
budget of 400 s reports the same violations, so these are violations of the soundness assumptions that become visible,
not caused by the change). The 206 benchmarks that complete in both runs are analyzed 1.23 times faster (geometric
mean; 1.14 for analyses below 1 s, 1.25 to 1.29 above 5 s; total 1389 s vs. 1117 s).

Precision: the NJR test records a digest of all abstract states at the instructions of the application (operands
and locals; `precision` in `NjrTests`, `NJR_DUMP_STATES` writes the states). The states of 201 of the 206 benchmarks
are identical. Of the other 5, the baseline itself is not deterministic on one (two baseline runs give different
digests), and the other 4 are identical to the baseline when they are run on their own. The differences come from the
order of iteration: the trie iterates in the order of the interned integers, which depends on which keys the JVM has
seen before (in the parallel run, on the other benchmarks), and the results of widening and of the iteration of the
fixpoint depend on the order in which states are joined. The changes do not change the joins themselves, so they do
not lose precision.

### Running time with the global heap

With the global heap and the joins of the previous section, 77 of the 293 benchmarks still exceed 60 s (214 complete
in 1392 s in total, 2 crash). `NjrRoundsProfilingTest` runs only the analysis and records, per round, the evaluated
instructions and the computations of fixpoint nodes with their in-states; `NjrProfilingTest` records CPU profiles of
6 of the timeouts (rbn, `org.json.Test` of BaiduPicDown, KonohaScript, java_scheme, Sundial, hive_parse; 60 s each).
62 of the 77 timeouts do not complete the first round. Four causes:

1. **Joins of the states of pending jumps, returns and exceptions.** 50 % to 92 % of the CPU samples are in
   `JoinedExcept.ExceptJoiner.retainBoth`, which joins the pending exceptions (by target) of two alternative
   computations with `joinDeep`. Almost all of this time is spent in joins of references (`combineRef`), and most of
   it in hashing abstract objects (`AbstractObject.hashCode`: 76 % of the samples of java_scheme, 35 % of org.json):
   the union of two sets of objects hashes every inserted object deeply, including its map of fields (about 7
   `FieldIdent`s with strings each). Counted with an instrumented `combineRef`: 75 % to 86 % of the joins of references do not change the first
   value (equal or subsumed), but none of them is called with identical arguments (`eq`): `MaybeChanged(joined, v1)`
   returns the new value `joined` also if it is equal to `v1`, so the identity of unchanged values is lost in every join,
   and the shortcuts of the previous section (skipping identical values, shared subtrees, cached hash codes) never apply
   to them. The sets of objects contain 3 to 80 objects on average (up to 2122).
2. **Recomputation of the same in-state.** 51 % to 92 % of the computations of fixpoint nodes of the timeouts repeat an
   in-state that was already computed for the node in the same round (on all 77 timeouts: 9.8 million computations of
   1.6 million distinct pairs of node and in-state, a factor of 6; 3.3 for the analyses that complete in more than
   5 s). `Innermost` marks the result of a node as stable only if no recursion is active anywhere on the stack
   (`!stack.hasRecurrentCalls`); otherwise the result remains unstable and is invalidated and recomputed in every
   iteration of the enclosing loop or recursion, even if it did not depend on it. Programs with recursive parsers and
   interpreters (java_scheme, KonohaScript, hive_parse) are analyzed almost entirely inside of a recursion.
3. **Distinct in-states.** The in-states of nodes no longer contain the heap, but they differ in the local variables
   (on all timeouts, the locals account for 700 thousand of the 1.6 million distinct in-states, the class initialization state for 165
   thousand, the static fields for 45 thousand and the operand stack for 12 thousand). A method is analyzed again for every
   distinct value of its arguments (up to about 10 in-states per method entry), and join points in loops are computed
   for every in-state of the loop head.
4. **Rounds.** Every completed analysis needs 2 to 5 rounds, and every round starts with empty fixpoint caches. The
   last round, which only confirms that the heap does not grow anymore, takes 38 % of the total time (37 % for the
   analyses above 5 s); the first round 33 %.

Suggested changes, in the order of the expected gain per effort:

1. Keep the identity of unchanged values in joins: `combineRef`, `CombineValue` and `MaybeChanged(a, previous)`
   return the first value if the join does not change it, and `combineRef` returns early if the second reference is
   identical to or subsumed by the first.
2. Cheap hash codes and equality of abstract objects: cache the hash code of `AbstractObject` (or intern abstract
   objects), so that unions of sets of objects do not hash the maps of fields.
3. In `ExceptJoiner`, take the pending exceptions of the other alternative without joining if one alternative did not
   change the pending exceptions (they are still the snapshot taken before the alternatives).
4. Decide the stability of a result per frame: a result is stable if its computation did not depend on a frame below it
   that is still iterating (recurrent calls to such frames, or reads of unstable results that depend on them).
5. Keep the fixpoint cache across rounds: record the addresses of the heap that the computation of a node reads and, at
   the end of a round, invalidate only the results that read addresses whose values changed.
6. Analyze each node with one growing in-state (the join of all in-states with which it was requested) instead of one
   per distinct in-state.
7. Remove the class initialization state and the static field table from the in-states (global like the heap).

1 to 5 do not change the results of the analysis; 6 and 7 trade precision for speed.

### Measurements of the suggested changes

All seven changes are implemented behind switches (`sturdy.util.Opts`, read from the environment variable
`STURDY_OPTS`, e.g. `STURDY_OPTS=1-5,7`; at the time of these measurements, none was enabled without it. Since then,
1-5, 7 and 8 are the default; changes 1-3 are now always enabled and no longer switches, and `STURDY_OPTS=` with an
empty value disables the others). `NjrSoundnessTest` was run on all 293
benchmarks for the baseline and five combinations, with `NJR_TIMEOUT=60` and `NJR_WORKERS=3` on a machine with 4
cores, one run after the other. The timeout is 60 s per analysis.

| outcome | baseline | 1-3 | 1-5 | 1-6 | 1-5,7 | 1-7 |
|---|---|---|---|---|---|---|
| sound | 173 | 177 | 180 | 166 | 192 | 229 |
| sound (violations under callbacks) | 23 | 23 | 23 | 15 | 25 | 28 |
| unsound | 17 | 20 | 19 | 95 | 19 | 22 |
| analysis timeout | 78 | 71 | 69 | 12 | 55 | 9 |
| analysis error | 2 | 2 | 2 | 5 | 2 | 5 |
| previously sound benchmarks that become unsound | | 0 | 0 | 43 | 0 | 3 |

Running time and precision on the 212 benchmarks whose analysis completes in all six runs:

| | baseline | 1-3 | 1-5 | 1-6 | 1-5,7 | 1-7 |
|---|---|---|---|---|---|---|
| total analysis time (s) | 1285 | 1025 | 635 | 200 | 369 | 176 |
| speedup, geometric mean | 1.00 | 1.18 | 1.85 | 3.68 | 2.84 | 4.07 |
| speedup, geometric mean of the 128 analyses ≥ 1 s | 1.00 | 1.25 | 2.11 | 6.08 | 3.81 | 6.85 |
| mean number of rounds | 2.52 | 2.52 | 2.65 | 2.71 | 3.13 | 3.17 |
| recorded states identical to the baseline | 212 | 211 | 197 | 30 | 186 | 45 |
| share of ⊤ in the recorded values | 23.7 % | 23.7 % | 23.7 % | 24.7 % | 23.8 % | 24.1 % |

Sum of the analysis times of all 293 benchmarks (a timeout counted as 60 s): baseline 6108 s, 1-3 5743 s, 1-5
5207 s, 1-6 2233 s, 1-5,7 4513 s, 1-7 1931 s. Examples (ms, `-` = timeout):

| benchmark | baseline | 1-3 | 1-5 | 1-6 | 1-5,7 | 1-7 |
|---|---|---|---|---|---|---|
| pipeline_simulator | 2145 | 1053 | 497 | 550 | 459 | 472 |
| Chess | 4968 | 4026 | 3204 | 886 | 1327 | 560 |
| BaiduPicDown (org.json) | - | - | - | 19757 | - | 15113 |
| java_scheme | - | 47265 | - | 6309 | 17174 | 4398 |
| KonohaScript | - | - | 40311 | 6418 | 51783 | 7339 |
| hive_parse | - | - | - | - | - | - |

Notes on the measurements:

- The baseline was run twice; the first run shared the CPU with other work and was 1.36 times slower, so the tables use
  the second. The two baseline runs differ in the recorded states of one benchmark (mumps2java), whose analysis is not
  deterministic; 1-3 differs from the baseline only in this benchmark.
- **1-3** do not change the results. All benchmarks that become unsound with them (and with 1-5 and 1-5,7) timed out
  in the baseline; no benchmark that is sound in the baseline becomes unsound.
- **1-5** changes the recorded states of 15 benchmarks slightly (6 with more ⊤ values, 1 with fewer, the others
  differ in values that are not ⊤): with per-frame stability (4) and the cache kept across rounds (5), a result can be
  reused that was computed with an earlier, smaller heap of the same round. The changes are not unsound on any
  benchmark, but the analysis needs more rounds (2.65 instead of 2.52), and some analyses become slower (java_scheme
  completes with 1-3 and times out with 1-5).
- **1-6 is unsound**: 43 benchmarks that are sound in the baseline become unsound, all with instructions of static
  initializers (and of methods they call) that the analysis does not reach. The cause is the join of the class
  initialization state: `JoinableDecidableSymbolTable` joins the tables per key (a key missing on one side is taken
  from the other side), and `get` answers definitely. The join of a state in which a class is not initialized and a
  state in which it is initialized therefore says that it is initialized, and `ensureInitialization` skips the static
  initializer. The baseline has the same problem at join points, but there it rarely matters. With 6, the in-state of
  a method is the join of all its in-states, and with 5 these summaries are kept across rounds: from the second round
  on, the summary of a method already contains the classes that the first call initialized, and the static initializer
  is not evaluated anymore (traced on Chess: `chess.PieceType.<clinit>` is evaluated in round 1 and in no later round;
  with 1-4,6, which does not keep the summaries across rounds, Chess is sound). A missing key of the class
  initialization table must be joined to "maybe not initialized" (an option like `JOptionA.NoneSome`) for 6 to be
  sound. This is fixed since: a class that is initialized on one side of a join only is joined to
  `AbstractInitState.MaybeUninitialized`, and `ensureInitialization` evaluates the static initializer as one
  alternative and continues with the class initialized as the other (see "Opts 6 after the fix of the class
  initialization join" below).
- **1-7** avoids most of this, because with 7 the class initialization state is global and not part of the
  in-states. 3 benchmarks that are sound in the baseline become unsound (AlgorithmTraining, PermCode and myastro,
  instructions that the analysis does not reach, including a static initializer). With 7, a computation reads the
  global tables when it runs, and a reused result is not invalidated if the class initialization state that it read
  changes later in the same round; the results are only checked against the tables of the end of the round.
- 6 adds 3 analysis errors (in benchmarks that time out or are unsound in the baseline): `NotImplementedError` in
  two of them (code that the baseline does not reach in 60 s) and an array operation on an object that is not an
  array (lib_scripty, an imprecision of the joined in-states).
- 6 loses precision: the share of ⊤ values grows from 23.4 % to 24.7 % (1-6) and 24.1 % (1-7) on the benchmarks
  that complete in both, and fewer states are recorded (5.29 million instead of 5.52 million with 1-6).

In summary, 1-5,7 is the fastest combination without new unsoundness (2.8 times faster on the benchmarks that
complete everywhere, 23 fewer timeouts). 6 is the largest single gain (the timeouts drop from 78 to 12), but it needs
a sound join of the class initialization state first.

#### Opts 6 after the fix of the class initialization join

The NJR-1 benchmarks (293, 60 s, 2 workers) before and after the fix of the class initialization join:

| outcome | 4,5 before | 4,5,6 before | 4,5,6 after |
|---|---|---|---|
| sound | 188 | 137 | 194 |
| sound (violations under callbacks) | 37 | 21 | 39 |
| unsound | 22 | 112 | 21 |
| analysis timeout | 46 | 23 | 39 |

All 91 benchmarks that were unsound with 4,5,6 but not with 4,5 (their first violation is an instruction of a static
initializer that the analysis did not reach) are no longer unsound: 84 are sound and 7 exceed the time budget. One
benchmark (HPPPlus) is unsound in the run after the fix with a violation of the operand stack height; analyzed alone
it is sound with 4,5,6, with 4,5 and with the default, so this violation depends on the other analysis running in
parallel, not on 6. The violation of the operand stack height in Tp2 is not related to 6 either (it is unsound alone
with 4,5 and with 4,5,6). 6 is therefore no longer known to be unsound; it is not covered by the Lean proofs.

1-5,7 was therefore made the default (`sturdy.util.Opts.default`); since then, change 8 (restart frames, see
`QUALITAS.md`) is also enabled by default, so the default is now 1-5,7,8. Changes 1-3 are
now always enabled and no longer switches, so the default switches are 4,5,7,8. Since then, 11 and 13 were added to
the default, and, after the fix of the class initialization join, also 6: the default switches are now
4,5,6,7,8,11,13 (the measurements below were made with the earlier defaults). Changes 4 and 5 are proven sound in
`sturdy-fixpoint-lean` (`Iteration.lean`: per-frame stability and the reads recorded with the cache entries;
`Rounds.lean`: keeping the entries whose reads did not change across rounds). Change 7 is not covered by the proofs:
the global tables are reset at the start of every round, so a read early in the final round may see a table that later
writes of the same round grow.

With the default, the constant analysis tests (`AbstractInterpreterTest`, `AbstractInterpreterProgramsTest`,
`LibrarySummariesTest`, `ReflectionAnalysisTest`, `InstructionSoundnessTest`, `JDKModelsTest`: 1012 tests) all
pass. On the OpenJDK tests (`OpenJdkAbstractTest`, 983 runs, 30 s each), the default and the baseline
(`STURDY_OPTS=`) give the same results except that two runs that time out in the baseline pass with the default
(`Character/Supplementary`, `sealedClasses/SealedUnnamedModuleIntfTest`):

| outcome | baseline | 1-5,7 (default) |
|---|---|---|
| pass | 768 | 774 |
| fail (unsound) | 3 | 3 |
| unsupported | 13 | 9 |
| error | 2 | 2 |
| timeout | 11 | 9 |
| jvm-fail | 186 | 186 |

The 3 unsound runs are the three runs of `reflect/StaticFieldsOnInterface` in both configurations (so they are not
caused by the changes). The 4 runs that are *unsupported* only in the baseline are `instrument/Redefine*` tests whose
class files OPAL rejected as defined twice; they come from a test selection that ran at the same time in the same
directory, not from the configuration. The total running time of the suite was 66 min with the default and 60 min for
the baseline, which shared the machine with other runs.

## Limitations and next steps

* Concrete interpreter: no threads, no class loading, no annotations, generic signatures or module checks in the
  reflection API, no `String.format`
  (needs `Formatter`, regular expressions and locale data), no system properties, no files/IO, no pattern-matching
  `switch` (`invokedynamic` with `SwitchBootstraps`).
* Constant analysis: performance – recursive methods are iterated context-insensitively at the level of jump
  targets, and with the flow-sensitive heap the in-state of a fixpoint node includes the whole heap, so programs like
  `ExpressionEvaluator` take long; the global heap (see "A global monotone heap") avoids most of this cost, and
  dataflow-style iteration per basic block would be faster.
* Constant analysis: library methods without a summary or model (see sections 11 and 13) are treated optimistically
  (no exceptions, no callbacks into the program, no side effects except on the collections, arrays and library fields of
  the objects that they get), all heap updates are weak (fields of objects allocated once are still joined with their default value
  – a recency abstraction would fix this), all array elements are summarized, and the analysis is context-insensitive.
* The abstract analysis of the JDK itself (instead of treating it as opaque) would require the same models as the
  concrete interpreter, in a sound abstract form.
