# Interpreting and analyzing Java bytecode

`sturdy-jvm-bytecode` contains two interpreters of JVM bytecode that share one implementation of the semantics:

* the **concrete interpreter** (`concrete.ConcreteInterpreter`), which executes real Java programs together with the
  bytecode of the JDK class library, and
* the **abstract interpreter** (`analyses.AbstractInterpreter`), a whole-program analysis that tracks references by
  allocation site, strings by prefix/suffix patterns and the contents of JDK collections, and computes call graphs.

Class files are read with OPAL. This document describes what the two interpreters support and how they work. The
test suites, how to run them, and the results of their runs are described next to the tests:

| Suite | What it checks |
|---|---|
| [`RealProgramsConcreteTest`](src/test/scala/sturdy/language/bytecode/RealProgramsConcreteTest.md) | the concrete interpreter prints the same output as the JVM on 20 Java programs |
| [`AbstractInterpreterTest`](src/test/scala/sturdy/language/bytecode/AbstractInterpreterTest.md) | soundness of the analysis against the concrete interpreter on small targets |
| [`AbstractInterpreterProgramsTest`](src/test/scala/sturdy/language/bytecode/AbstractInterpreterProgramsTest.md) | the analysis terminates on the `main` methods of the 20 programs |
| [`LibrarySummariesTest`](src/test/scala/sturdy/language/bytecode/LibrarySummariesTest.md) | soundness of the summaries of library methods |
| [`ReflectionAnalysisTest`](src/test/scala/sturdy/language/bytecode/ReflectionAnalysisTest.md) | soundness of the reflection models of the analysis |
| [`InstructionSoundnessTest`](src/test/scala/sturdy/language/bytecode/InstructionSoundnessTest.md) | property-based soundness of the analysis for every instruction |
| [`JDKModelsTest`](src/test/scala/sturdy/language/bytecode/JDKModelsTest.md) | soundness of the models of JDK methods, instruction by instruction |
| [`ModelCoverageTest`](src/test/scala/sturdy/language/bytecode/ModelCoverageTest.md) | every model and summary of a library method is applied by a test |
| [OpenJDK tests](src/test/scala/sturdy/language/bytecode/OpenJdkTests.md) | both interpreters on OpenJDK's regression tests (JDK 21 and 25) |
| [NJR-1 tests](src/test/scala/sturdy/language/bytecode/NjrSoundnessTest.md) | soundness of the analysis on 293 programs from GitHub, instruction by instruction |
| [Qualitas call graphs](src/test/scala/sturdy/language/bytecode/QualitasCallGraphs.md) | precision and recall of the call graphs against JCG's dynamic call graphs |

`ConcreteFileSystemRootTest` tests the paths of the program's file system in the concrete interpreter. The suites
`FullConcreteSuite`, `SelectiveConcreteSuite`, `FullAbstractSuite` and `SelectiveAbstractSuite` expect test cases in
`src/test/resources` that are not in the repository.

## Architecture

### One semantics, two interpreters

`generic.GenericInterpreter` implements the semantics of JVM bytecode once. It is parameterized by an interface of
operations on values, objects, arrays and effects, which each interpreter instantiates with its own domains. This
follows Keidel, Bach Poulsen and Erdweg, *Compositional Soundness Proofs of Abstract Interpreters* (ICFP 2018): the
soundness of the abstract interpreter decomposes into one lemma per operation (the abstract operation approximates
the concrete one), and the shared code is sound by parametricity. That only holds if the shared code is independent
of the analysis:

* it uses only the operations of the interface, never the representation of values, addresses or states;
* operations that decide (`boolBranch`, `ifInstanceOf`, `ifInitializationFailed`, ...) take continuations instead of
  returning an abstract boolean, and each interpreter decides which continuations to run and how to join them;
* decisions of an analysis (which effects are global, where basic blocks end, how values are refined, how library
  methods are modeled) are operations with defaults that describe the plain JVM semantics, never tests in the shared
  code.

### Control flow

Jumps, returns and thrown objects are modeled as exceptions (`JvmExcept.Jump`, `Return`, `ThrowObject`). Each carries
the state of the effects at the point where it was raised: the operand stack, the locals, the heap and the static
fields (`effectStack.getOutState(FixIn.Exception)`). A handler continues in that state (`setOutState`). For the
concrete interpreter the effects are stateless, so the captured state is `()`. A thrown object also carries the pc
that raised it; when it leaves a callee, `invoke` re-tags it with the pc of the call site, keeps the callee's heap and
restores the caller's operand stack and locals.

* Exception handlers are tried in the order of the exception table (JVMS §2.10), and catching an exception clears the
  operand stack. Exceptions raised by the JVM have messages and an initialized cause.
* The concrete interpreter runs jumps in a loop (`enterMethod`), so loops do not consume host stack frames. The
  abstract interpreter keeps the recursive structure, which the fixpoint algorithm needs to detect loops; abstract
  basic blocks end before control-flow join points (`endsBlockBefore`), so the states of all paths are joined there.
* `tableswitch` and `lookupswitch` branch per case, each case with its own jump.
* `jsr`/`ret` (old bytecode, `finally` up to Java 5): `jsr` pushes the return address as an int, and `ret` jumps to
  the return sites of the subroutine that contains it; with an unknown address, to all of them.
* Instructions are indexed directly by pc.

### Invocation and linking

* Arguments are laid out in the locals by computational type (`long` and `double` take two slots, JVMS §2.6.1), and
  the frame is filled up to `max_locals`.
* Method resolution and selection follow Java 8/11: maximally-specific superinterface methods and default methods
  (§5.4.3.3, §5.4.6), nest-based access control for nestmates, the Java 11 rules for `invokevirtual`/`invokeinterface`
  of private methods and for `invokespecial`, signature-polymorphic methods (`MethodHandle`, `VarHandle`), and field
  resolution for `getstatic`/`putstatic`. The algorithms live in `algorithms/java6` (updated in place);
  `algorithms/java24` is unused. `selectMethodForInvocation` is shared by both interpreters.
* Arrays have the methods of `java.lang.Object` (JLS §10.7), e.g., `clone` for every enum's `values()`.
* Class initialization follows §5.5: `getstatic`/`putstatic` initialize the declaring class; errors of a static
  initializer are rethrown, and other exceptions become the cause of an `ExceptionInInitializerError`. A class whose
  initialization failed, or whose superclass failed to initialize (step 7), is erroneous: a later use throws
  `NoClassDefFoundError` caused by an `ExceptionInInitializerError`. The state of
  class initialization is an abstract type of the generic interpreter (`initState`, `ifInitializationFailed`).

### `invokedynamic`

OPAL rewrites the `invokedynamic` instructions of javac when it loads the class files: lambdas become synthetic proxy
classes, string concatenation uses `StringBuilder` (or `$string_concat$` methods), and records use constant method
handles (`$object_methods$`). The interpreters execute the rewritten code; this needs access to the private synthetic
lambda bodies, `invokespecial` on private interface methods without the interface flag, and `ldc` of method handles.
OPAL's record `toString` uses the binary name (`Outer$Point[...]`), which the interpreters correct to the simple name.
Pattern-matching `switch` (`SwitchBootstraps.typeSwitch`/`enumSwitch`) is interpreted by the generic interpreter.

### Interfaces of the JDK models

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

## The concrete interpreter

The concrete interpreter executes the bytecode of the JDK class library (`java.base` of the JDK that runs it, or of
JDK 25 for the OpenJDK 25 tests) and models only natives and the state that the VM initializes at startup
(`ConcreteJDKModels` and the concrete instances of the other interfaces). It supports:

* **Strings**: compact strings (a `byte[]` plus a `coder`, JEP 254), LATIN1 or UTF16, with the UTF16 byte order of the
  JDK (big endian on JDK 21 via `StringUTF16.isBigEndian`, little endian on JDK 25 via `Unsafe`); JDK 8 strings
  (`char[] value`) when `String` has no `coder` field. Literals are interned, and `String.intern` is modeled.
* **VM state and natives**: `System.out`/`System.err` (collected in `Instance.stdout`/`stderr`, including
  `printf`/`format`), `System.arraycopy`, `identityHashCode`, `nanoTime`, `lineSeparator`; `Object.hashCode`,
  `getClass` and `clone` (also of arrays); one canonical `Class` object per type (also for `ldc`) and the `Class`
  natives used by the JDK; `CDS`, `VM`, `SharedSecrets`, `ArraysSupport.vectorizedMismatch`, float and double bit
  conversions, class-loader natives. The static initializers of modeled classes (e.g., of the method handle
  infrastructure) are not executed (`requiresInitialization`).
* **`Unsafe` and var handles**: field, array and static field access with artificial offsets, off-heap memory
  (`ConcreteUnsafeModel`); var handles for fields, array elements and the byte array views that the JDK creates
  (`ConcreteVarHandleModel`).
* **Reflection** (`ConcreteReflectionModel`, member lookup shared with the analysis in `ReflectionLookup`):
  `Class.forName` (binary names and array descriptors, initialization on request, `ClassNotFoundException`), the
  member lookups with the JDK's semantics for inherited and interface members and its exception messages,
  `Method.invoke`, `Constructor.newInstance` and `Class.newInstance` with access checks (skipped after
  `setAccessible(true)`), receiver and argument checks, unboxing with widening and `InvocationTargetException`;
  `Field.get/set` and the primitive variants; `java.lang.reflect.Array`; nest hosts, records, sealed classes, generic
  signatures and annotations (`ConcreteAnnotations`). `Method`, `Constructor` and `Field` objects have the fields that
  the JDK's Java code reads, so `getName`, `toString`, `equals`, ... run from the JDK's bytecode.
* **Method handles** (`ConcreteMethodHandleModel`): the JDK implements them with lambda forms whose classes it
  generates at run time, so the interpreter keeps a description of each handle and evaluates it: lookups with the
  access checks of the lookup modes, `invokeExact`/`invoke` with the descriptor of the invoke instruction,
  `invokeWithArguments`, `asType` conversions, the combinators of `MethodHandles`, `LambdaMetafactory` (with lambda
  classes created by the interpreter) and `StringConcatFactory`.
* **Proxies** (`ConcreteProxies`): the interpreter creates the class file of a proxy class itself, as `ProxyGenerator`
  does; its native methods call the invocation handler. Annotations use these proxies.
* **Threads**: `Thread.start` runs a non-daemon thread to completion right away, including its uncaught-exception
  handler. Daemon threads never run. Monitors always succeed (only `null` monitors throw a `NullPointerException`),
  and thread ids, `sleep`, priorities, interrupts and stack dumps are modeled.
* **References**: `Reference.refersTo0`, `get0`, `clear0` and `PhantomReference.clear0`; there is no garbage
  collector, so references are only cleared explicitly.
* **File system** (`ConcreteFileSystemModel`, `ConcreteFileSystemRoot`): the natives of `java.io` and NIO. The program
  reads and writes its files in a root directory of the host, as after `chroot` (by default a temporary directory).
  The JDK's home is mounted read-only at its own path, the devices `/dev/null`, `/dev/zero`, `/dev/full`,
  `/dev/random` and `/dev/urandom` are available, and the standard input is empty.
* **Child processes** (`ConcreteProcesses`): `ProcessImpl.forkAndExec` starts host processes in the working directory
  of the program's root, with pipes in the interpreter's file descriptor table.
* **Stack walking**: `StackWalker` (including the API of JDK 25) and `Thread.getStackTrace`.

Limitations: threads do not run concurrently (threads that wait for each other do not terminate); classes cannot be
defined at run time (`ClassLoader.defineClass1`; the interpreter creates the classes of proxies and lambdas itself),
so neither can code compiled at run time; the module system is not modeled (class objects belong to the unnamed
module of the boot loader); `java.lang.management`, `Deflater`, `MethodHandleNatives.init` (method handles that the
JDK creates through `java.lang.invoke`, e.g., when serializing lambdas) and child JVMs are not supported. Unmodeled natives raise
`UnsupportedOperationException`, which the test harnesses report as *unsupported*.

Performance: the store is an immutable `Map` keyed by `(Site, Int)` whose hash includes OPAL `Method` objects, every
instruction allocates a `FixIn`, and field accesses resolve the field every time, so programs with millions of
instructions take seconds. The allocators `objAlloc`, `arrayAlloc`, ... are independent counters over the same
address space `(Site, Int)`, so object and array ids collide; this is harmless as long as they are compared only
within their kind.

## The abstract interpreter

### Abstract domains

* **Numbers** are abstracted by the unit domains of their types (`abstractions.Numbers`): one abstract value per
  numeric type, which describes every number of the type. Every branch on a number may go either way. The extractors
  `IntConst`, ... of the models keep their cases for known constants, so a domain with constants can be used again by
  changing that trait only. The category of a value (for `pop2`, `dup2`, ...) is a property of its kind.
* **References** are sets of abstract objects and arrays, identified by allocation site (`abstractions.Site`), plus
  flags for "may be null" and "may be unknown" (objects the analysis does not know, e.g., returned by unmodeled library
  methods). Field accesses, virtual calls (dispatch on every possible receiver class), array operations, `instanceof`,
  `checkcast` (which narrows the value to the objects that pass) and exception dispatch (each abstract exception goes
  to the first matching handler) work on this domain. Reference equality (`if_acmpeq`, `if_acmpne`) is not decided:
  its boolean is the unit value like all numbers. A reference stores its objects and arrays as sparse bitsets
  (`IdSet`) of integer ids that an interner (`AbstractInterpreter.Interners`, one per analyzed project) gives each
  distinct abstract object and array, so joins and inclusion tests of references work on 64-bit words.
* **Objects and arrays**: an abstract object summarizes all objects of its allocation site, so all heap updates are
  weak and fields are joined with their default value. All elements of an array are summarized by one abstract
  element. An array keeps the length that is known at its allocation (the constant pushed right before
  `newarray`/`anewarray`, or the number of elements of an array that a model allocates).
* **Strings** have no fields and no backing arrays; their sites describe their contents. Literals are interned
  (`Site.StringLiteral`: all literals with the same content are one object). Strings
  that the models compute are `Site.ComputedString` objects with a prefix/suffix pattern (`StringPattern`: an exact
  string, or all strings with a given prefix and suffix). A reference holds at most 8 computed strings, none of which
  subsumes another; joins keep the longest common prefix and suffix, and strings are truncated, so ascending chains
  are finite.
* **String builders**: the content of a builder is stored at a synthetic field. Every append returns a version of
  the builder (`Site.BuilderVersion`) with its own content, and writes the new content weakly into all versions. An
  append whose receiver is provably the only reference to the builder (`BuilderChains`: the chains that javac and OPAL
  emit for concatenation) only creates the version it returns, which keeps concatenations precise.
* **Collections and maps** of the JDK are abstract values of their own (`AbstractCollection`, `AbstractMap`) without
  the fields of their library classes. All elements of a collection are summarized in one location per allocation
  site, and the keys and values of a map in one location each (`Addr.Contents`). Iterators, views (`keySet`,
  `values`, `entrySet`, `subList`, `headMap`, unmodifiable and synchronized wrappers, `Arrays.asList`) and map entries
  are objects at `Site.LibraryView(kind, call site)` that refer to the object whose contents they show. Their class is
  the interface that the library method declares, so `instanceof` on them is only decided for supertypes of that
  interface. Program classes that extend a concrete JDK collection without overriding its methods are modeled as
  collections too.
* **Class objects and reflective members**: one abstract class object per type (`Site.ClassObject`: class literals,
  `getClass`, `Class.forName` with a known name, `int.class`), and one abstract `Method`/`Constructor`/`Field` per
  member (`Site.ReflectiveMember`).
* **Boxes**: `valueOf` of the wrapper classes allocates boxes that hold their value, at `Site.BoxedConstant` for the
  values the JDK caches (so `==` on boxes stays sound) and at `Site.Box(site)` otherwise.
* **Method types, lookups and method handles** are objects at sites that identify them; constant handles (`ldc`) refer
  to the member they name.
* **Exceptions**: exceptions with the same target (jump target, return, or the pc that raised them) are joined,
  including their effect states (`ExceptionalByTarget`). Exceptions that the JVM and the models raise are one object
  per class without fields (`Site.VMException`).
* **Class initialization** (`AbstractInitState`): a class that is initialized on one side of a join only is
  *maybe uninitialized*; `ensureInitialization` then runs the static initializer as one alternative and continues with
  the class initialized as the other.

### The global monotone heap and rounds

By default the heap is one global state that only grows (`AbstractInterpreter.analyze(proj)`, `Instance(...,
globalHeap = true)`). It is a `GlobalMonotone` effect of sturdy-core (`AStoreMonotone`): it is left out of effect lists,
so it is not part of the in- and out-states of fixpoint nodes, of the states of jumps, returns and exceptions, or of
the joins of alternative computations. Its writes are weak, and it has a version that increases exactly when a write
grows it. The heap is therefore flow-insensitive: a read sees all values written anywhere, also later.

`AbstractInterpreter.inRounds` analyzes the program in rounds, each with the heap of the previous round, until a round
does not grow the heap. The final round is a fixpoint computation for the abstract interpreter specialized to the
final heap, which is sound (theorems `embed_postfixpoint`, `round_sound` and `solve_sound` in `sturdy-fixpoint-lean`,
based on Proposition 5.1 and Theorem 5.2 of the paper on combinator-based fixpoint algorithms). With switch 7, the
class initialization state and the static field table are global as well, and reset at the start of every round.

`analyze(proj, globalHeap = false)` selects the flow-sensitive heap, where the store is part of every state; it is much
slower and used by the property-based tests, which inspect the state after a single instruction.

### The fixpoint algorithm

Method entries and jump targets are fixpoint nodes (`FixIn.Jump(pc, method)`, pc 0 for the entry). The analysis is
context-insensitive (`fix.notContextSensitive`) and uses `fix.iter.innermost` with the stack `StackedStates`, which
caches the output of a node per in-state, also for non-recursive nodes (`storeNonrecursiveOutput = true`; otherwise
the rest of a method is re-evaluated every time it reaches a join point again). In-states are widened against the
in-states of the same node on the stack, and states cache their hash codes (`EffectListState`).

The switches (below) refine this:

* **Restarts instead of unfolding** (switches 8 and 11). A request of a method entry whose in-state the active frame
  of that method does not cover restarts that frame with the join of both in-states; the frames above it are
  abandoned. A method thus has at most one active frame, whose in-state grows like the in-state of a loop head in a
  worklist algorithm, and the number of restarts is bounded by the height of the lattice. With 11, a loop head
  restarts its active frame in the same way, but only if that frame belongs to the current invocation of the method
  (it lies above the innermost active frame of the method's entry); otherwise a new frame is pushed. Restarting frames
  of outer invocations thrashed when a method is invoked again within one of its own loops (nested SAX callbacks in
  batik). A restarted or abandoned frame hands the cache dependencies of its computations to the frame below.
  Analysis frameworks such as Doop, WALA, Soot/SPARK, OPAL's `PropertyStore`, TAJS and Infer likewise bound the
  contexts and join the in-states within a context; Sturdy's big-step fixpoint has no worklist, and the stack of
  active frames plays its role. Both rules are proven sound (`Iter.solve` with the `Restart` rule in
  `Iteration.lean`).
* **Per-frame stability** (switch 4): a result is stable if its computation did not depend on a frame below it that
  is still iterating, instead of only when no recursion is active anywhere on the stack.
* **Cache across rounds** (switch 5): all rounds run in one instance. A `ReadTracker` records the heap reads of each
  cache entry (a bitset) and its writes to the global state of switch 7 (a `SharedMap`, which the entries of the callers
  share; the writes that a reused entry replays are not recorded again); at the end of a round, `invalidateReads` removes the entries that are unstable or read a cell that
  changed, and every entry that called a removed entry, transitively (`StackedStates` records the nodes and in-states
  each computation called). Kept entries read the same values as in the final round. Proven sound in `Rounds.lean`.
* **One growing in-state per node** (switch 6): each node is computed with the join of all in-states with which it was
  requested.
* **Early end** (switch 13): a round ends the analysis if no computation read a cell of the global state before a
  later write of the same round grew it (`ReadTracker.dirty`), so no confirming round is needed
  (`Rounds.roundsEarly_sound`). The class-state tables of switch 7 do not make a round dirty; they are compared at the
  ends of two rounds.
* **`topmost`** (switch 14): iterates only on the call at the bottom of the stack and repeats the whole run if any
  frame was looping, with the same restarts and stability options. It needs fewer rounds but is slower on large
  programs, so `innermost` is the default.

`StackedStates` answers requests with unstable cache entries of earlier frames (`storeIntermediateOutput`). The Lean
model (`Config.readUnstable`) is sound because it records the set of calls on which each entry depends and removes the
entries that depend on a restarted or abandoned frame; `StackedStates` records dependencies as sets of active frames
as well.

### Library code

The analysis does not analyze the bytecode of library classes (the JDK, and in the NJR-1 tests the third-party
libraries) or native methods. Static initializers of library classes are not executed, and their static fields are
unknown. A call of a library method uses, in this order: a model (below), a summary, or the generic rule for unmodeled
methods.

**Unmodeled library methods** return an unknown value of their return type; a method declared to return a `String`
returns a computed string or `null` (a string only, for the methods in `LibraryResults`). They may throw the
exceptions of their `throws` clause, including any subclass. Their effects on the program:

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

#### Summaries of library methods

`analyses/LibrarySummaries.scala` describes, per library method, which exceptions it may throw under which
preconditions on its arguments, and its side effects. The exceptions and preconditions are taken from the JDK 21
sources; checked exceptions are included, and errors that can occur everywhere (`StackOverflowError`,
`OutOfMemoryError`) are ignored. Each precondition is decided in three-valued logic: the exception is thrown
definitely, possibly, or not at all, based on known constants, array lengths, nullness and known string contents.
The checks are evaluated in source order, so a definite exception makes later checks unreachable. Pure methods
(`parseInt`, `decode`, `parseDouble`, `UnicodeBlock.of`, `translateEscapes`, ...) are evaluated on the host when all
arguments are known, giving the exact result or exception. The length of a `StringBuilder` is unknown, so
preconditions on it are decided only when the arguments alone decide them.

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
| `Enum.valueOf`, `ClassLoader.resources`, `System.setSecurityManager` | the exceptions of the JDK; `resources` is a deferred callback that wraps `IOException`s |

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
| `Timer`, `EventQueue`, `SwingUtilities`, the executors of `java.util.concurrent` | `schedule`, `invokeLater`, `execute`, `submit`, ... run the task of the program (the run may not happen before the program ends) |

The callbacks of a summary are effects (`Effect.CallBack` on a parameter, `Effect.CallBackOn` on a parameter, the
elements of an array parameter, or an unknown `int`), which the analysis applies before the result: the methods of
the program are analyzed with the arguments of the library method. Each exception of a summary is an object of its
exact class (`Site.VMException`), so a summary lists the subclasses that the JDK throws (e.g.,
`StringIndexOutOfBoundsException` rather than `IndexOutOfBoundsException` for the constructors of `String`).

#### Models of JDK methods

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
  hash-based collections, `compareTo` or the comparator of sorted collections and priority queues, `equals` for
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
  field; `get` also returns the initial value, which the program may override); `Reference` (the referent at a
  synthetic field; `get` may also return `null`); `AtomicReference` (the value at a synthetic field; `get`, `set`,
  `getAndSet`, `compareAndSet`, `compareAndExchange` and their variants of the memory order; `updateAndGet`,
  `accumulateAndGet`, ... call the function of the program once; a value stored in an unknown `AtomicReference`
  becomes unknown); `System.arraycopy` and `Arrays.fill` (write only compatible elements;
  an unknown source writes the top of the destination's component type).
* **Strings**: `concat`, `substring`, `valueOf`, `trim`, case conversions, `replace`, `split`, `toCharArray`,
  `getBytes`, the `toString` methods of primitives and boxes, `toHexString`, and string builders compute patterns.
  The models of methods that return a boolean (`isEmpty`, `equals`, `startsWith`, `endsWith`, `contains`,
  `equalsIgnoreCase`, ...) return the unit boolean and only decide their exceptions, because the unit domain cannot
  represent a decision. `String.valueOf(obj)` and `Object.toString` call the program's `toString` and `hashCode`.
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
* **Threads**: `Thread.start` runs the `run` method of the program's thread or of its task, as an alternative.
* **`Objects.requireNonNull`**: the argument, or a `NullPointerException`; with a `Supplier` of the message, the
  supplier is called before the exception is thrown.
* **Proxies**: `Proxy.newProxyInstance` and `getProxyClass` give views that call the invocation handler at the calls
  of their methods.
* **File system**: the analysis does not know the file system; the natives return unknown values and may throw.

#### Reflection

`AbstractReflectionModel` (the analysis' instance of `ReflectionModels`, member lookup shared with the concrete
interpreter in `ReflectionLookup`):

* `getName`, `getSimpleName`, `getSuperclass`, `getComponentType` and `cast` of known classes are exact. The boolean
  queries (`isInstance`, `isAssignableFrom`, `isInterface`, `isArray`, `isPrimitive`, ...) only decide their
  exceptions and return the unit boolean.
* `Class.getEnumConstants` returns a copy of the array that `values()` of the enum of the program returns, `null` for
  classes that are no enums, and an unknown array for the enums of the library.
* `Class.forName`, `getMethod`, `getDeclaredMethod`, `getField` and `getDeclaredField` resolve names that are string
  literals, several literals, or computed patterns to all classes and members of the program whose names match (at
  most 64 classes for a pattern). Lookups with a known class and name are exact for methods without parameters;
  otherwise the parameter types only exclude candidates, and `NoSuchMethodException` is possible.
* `Method.invoke`, `Constructor.newInstance`, `Class.newInstance`, `Field.get/set` (and the primitive variants),
  `setAccessible` and `Array.newInstance/getLength/get/set` access the reflected members with the checks of the JVM,
  decided in three-valued logic, pass only arguments of the parameter type, and wrap the exceptions of invoked methods
  in `InvocationTargetException`.
* Operations on reflective objects that the analysis does not know (e.g., a class loaded by an unknown name) return
  an unknown value and may throw any exception.

#### Method handles and lambdas

`AbstractMethodHandleModel` models `MethodType`, lookups and their accessors, the `find*`/`unreflect*` lookups
(including special callers of interface methods), handle invocation (`invokeExact` with its type check, `invoke` with
`asType` conversions and varargs collection), the combinators (which store their inner handles in synthetic fields and
enumerate the positions of their int arguments within the handle's arity), `ConstantCallSite.dynamicInvoker` and
`CallSite.getTarget`. Lambdas of `LambdaMetafactory` are views of the functional interface whose method calls the
implementation handle, with the arguments cast to the instantiated method type. An unknown handle calls every
compatible member of the program. The access methods of `VarHandle` may throw the JDK's runtime exceptions.

### Call graphs

`callgraph.CallGraphAnalysis` records every invocation by the analysis as an edge (caller, pc, callee), including the
static initializers it runs and the library methods it resolves; a call on an unknown object is an edge to its
declared target. With switch 5, edges are recorded per computation of a fixpoint node and kept per cache entry, so
the edges of removed entries are removed with them. `callgraph.JcgCallGraph` writes the call graph in the CSV format
of JCG, converted as JCG's OPAL adapter converts call graphs (line = pc + 1, lambda proxy names, no edges of OPAL's
synthetic `$string_concat$`, `$newInstance$` and `$object_methods$`).

### Soundness assumptions

The analysis is soundy. Besides the treatment of library code above, it assumes:

* static initializers of library classes succeed;
* methods of the program that unmodeled library methods call back are not analyzed (e.g., the consumer of an
  unmodeled `forEach`, or the actions that a parser library calls);
* contents are only tracked for collections and maps that the program allocates; collections reachable from the
  arguments of an unmodeled method only through other objects keep their contents;
* writes to fields of unknown objects are ignored;
* a library method on a container of the program calls only the overridden methods that its bytecode (or the bytecode
  of the library methods it calls, up to depth 3 and 128 methods) invokes on the receiver;
* with switch 7, a computation reads the global class tables when it runs, and a reused result is not invalidated if
  they grow later in the same round (not covered by the Lean proofs);
* with switch 5, the iteration order, which depends on identity hash codes, can change the result (observed on
  javacc as 8 edges that some runs find and others do not).

### Switches

`sturdy.util.Opts` reads the switches once from the environment variable `STURDY_OPTS` (or the system property
`sturdy.opts`): a comma-separated list of numbers and ranges, e.g. `STURDY_OPTS=4,5` or `STURDY_OPTS=4-5,7`. Without
the variable the default is used; `STURDY_OPTS=` (empty) disables all switches.

| Switch | Default | Effect |
|---|---|---|
| 4 | on | stability of fixpoint results is decided per frame |
| 5 | on | the fixpoint cache is kept across rounds |
| 6 | on | each fixpoint node is computed with one growing in-state |
| 7 | on | the class initialization state and the static field table are global, like the heap |
| 8 | on | a recursive call whose in-state the method's active frame does not cover restarts that frame |
| 11 | on | with 8, loop heads restart their active frame too, within the same invocation of the method |
| 12 | off | no heap cells for library fields that the analyzed code cannot access and no model uses |
| 13 | on | rounds end without a confirming round when no read of the round was invalidated by a later write |
| 14 | off | iterate with `topmost` instead of `innermost` |

Removed switch numbers are ignored: 1-3 (identity of unchanged values in joins, cached hash codes of abstract objects
and references, taking the other side of an except-join when one side is unchanged) are always on; 9 (restart the
active frame of any loop head, also of outer invocations) was replaced by 11; 10 (stack widening of loop heads) was
superseded by 11; 15 (the stack `StackedFrames`) did not finish the first round on javacc.

For reading the results of older runs, the default changed as follows:

| Since (UTC) | Commit | Default switches |
|---|---|---|
| 2026-12-03 18:42 | `f781a6aa` | none (switches 1-7 introduced) |
| 2026-12-04 06:26 | `e26f8fd3` | 1-5, 7 |
| 2026-12-04 22:57 | `badac8f6` | 1-5, 7, 8 |
| 2026-12-05 01:17 | `548f4bd1` | 1-5, 7, 8, 9 |
| 2026-12-05 02:21 | `477d5595` | 1-5, 7, 8 |
| 2026-12-05 06:26 | `5f44d1f7` | 4, 5, 7, 8 (1-3 always on) |
| 2026-12-08 13:33 | `4657358f` | 4, 5, 7, 8, 11 |
| 2026-12-09 14:09 | `225e312d` | 4, 5, 7, 8, 11, 13 |
| 2026-12-10 10:27 | `02aef3e6` | 4, 5, 6, 7, 8, 11, 13 |

## Known performance problems and possible next steps

Measured causes of the running time that are not addressed yet (see the profiles in the
[Qualitas](src/test/scala/sturdy/language/bytecode/QualitasCallGraphs.md) and
[NJR-1](src/test/scala/sturdy/language/bytecode/NjrSoundnessTest.md) results; the data structures that cause the
allocations and garbage collections are measured in
[`QualitasMemory.md`](src/test/scala/sturdy/language/bytecode/QualitasMemory.md)):

* Every round re-analyzes the recursive cycles, and the head of a cycle recomputes every frame of it. Possible fixes:
  invalidate cache entries along dependencies instead of dropping every unstable entry; seed a cycle with its result
  of the previous round; re-evaluate by dependency with a worklist.
* Joins at control-flow merges: every jump carries the full state, and every fork joins the maps of pending
  exceptions. Possible fix: one state per jump target that jumps join into.
* Forks for alternatives that need none (field accesses on object sets, calls on receiver sets, `mayThrow` of the
  models). Possible fixes: a fast path that joins values without forking, and a non-aborting "may throw".
* Hashing and equality of structural values: intern addresses to integers at allocation. (References already store
  their objects and arrays as bitsets of interned ids.)
* The read tracking of switch 5: deduplicate reads per frame, or track reads per object.
* `writeLibraryFields` asks OPAL whether a type is a library type for every field; cache the answer per class.
* The record methods (`$object_methods$`) on unknown field values resolve to every implementation, which hurts
  precision (lucene).
* Recursive methods are analyzed per distinct in-state; a recency abstraction would avoid joining fields of new
  objects with their default value; the analysis is context-insensitive and summarizes all array elements.
* Analyzing the JDK itself instead of treating it as library code would require the models of the concrete
  interpreter in a sound abstract form.
