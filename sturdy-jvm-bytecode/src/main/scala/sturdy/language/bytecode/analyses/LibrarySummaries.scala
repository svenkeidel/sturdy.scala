package sturdy.language.bytecode.analyses

import org.opalj.br.{BooleanType, ByteType, CharType, ClassType, DoubleType, FieldType, FloatType, IntegerType, LongType, Method, MethodDescriptor, ShortType}

import java.lang.reflect.InvocationTargetException
import scala.collection.immutable.ArraySeq
import scala.collection.mutable.ListBuffer

// Summaries of JDK methods for analyses that do not analyze the bytecode of the JDK (see AbstractInterpreter).
//
// A summary describes which exceptions a library method may throw, depending on its abstract arguments, and the side
// effects of the method on the analyzed program (writes into arrays of the program, calls of methods of objects of the
// program). The exceptions and their preconditions are taken from the source code of the JDK 21 class library, which
// is the class library the analysis runs against. Exceptions that may occur in every method (StackOverflowError,
// OutOfMemoryError, ...) are ignored.
//
// Each precondition is decided in three-valued logic (Tri): the exception is thrown definitely (Must), possibly (May),
// or not at all (Never). The checks are evaluated in the order of the source code; a check that throws definitely
// ends the method, so later checks are unreachable and the method does not return.
//
// Pure methods (e.g., Integer.parseInt) are evaluated with the class library of the analysis itself if all arguments
// are known constants, which yields the exact result or the exact exception.
object LibrarySummaries:

  enum Tri:
    case Never, May, Must

    def ||(that: Tri): Tri = (this, that) match
      case (Must, _) | (_, Must) => Must
      case (Never, Never) => Never
      case _ => May

  object Tri:
    def of(b: Option[Boolean]): Tri = b match
      case Some(true) => Must
      case Some(false) => Never
      case None => May

  import Tri.*

  // abstract view of the arguments of a call. parameter indices do not include the receiver.
  trait Args:
    def int(k: Int): Option[Int]
    def long(k: Int): Option[Long]
    // whether the reference parameter is null
    def isNull(k: Int): Tri
    // the content of a string parameter, if it is a known string
    def string(k: Int): Option[String]
    // the length of an array or string parameter, if it is known
    def length(k: Int): Option[Int]
    // whether the reference parameter may point to an object of the analyzed program or an unknown object,
    // whose methods (e.g., CharSequence.length) the library method calls back
    def mayBeProgramObject(k: Int): Boolean
    // the content of the receiver, if it is a known string
    def receiverString: Option[String]

  enum Effect:
    // the method writes unknown values into the elements of an array parameter
    case WriteArray(param: Int)
    // the method calls a method of a parameter (Receiver for the receiver) if it is not null, with the parameters
    // args as its arguments. the exceptions and effects of the called method are the ones of the library method;
    // with wrap, the library method may wrap the exceptions in an exception of that class (e.g., an IOException in
    // an UncheckedIOException). optional: the method may not call it, because the call is deferred (e.g., to the
    // terminal operation of a stream that the method returns); the analysis approximates the deferred call by a call
    // in the library method.
    case CallBack(param: Int, declaringClass: ClassType, name: String, descriptor: MethodDescriptor,
                  args: Seq[Int] = Seq(), wrap: Option[ClassType] = None, optional: Boolean = false)
    // the method calls a method of the receiver operand (if it is not null) with the argument operands, which may be
    // a parameter or the elements of an array parameter (e.g., String.format calls toString of the elements of its
    // varargs array). The call may not happen if optional (e.g., the format has no %s for the element).
    case CallBackOn(receiver: Operand, declaringClass: ClassType, name: String, descriptor: MethodDescriptor,
                    args: Seq[Operand] = Seq(), optional: Boolean = true)

  // the operands of callbacks: a parameter (Receiver for the receiver), the elements of an array parameter, or an
  // unknown int
  enum Operand:
    case Param(k: Int)
    case Elements(k: Int)
    // an unknown int (e.g., the index of charAt)
    case AnyInt

  val Receiver: Int = -1

  // throws: the exceptions the method may throw.
  // returns: whether the method may return normally.
  // throwsUnknown: whether the method may throw any exception, because it calls methods of unknown objects.
  // result: the exact result computed by host evaluation (null for the null reference)
  // rule: the name of the rule that summarizes the method (see named)
  case class Summary(throws: Seq[ClassType], returns: Boolean, throwsUnknown: Boolean = false, result: Option[Any] = None, effects: Seq[Effect] = Seq(),
                     rule: Option[String] = None)

  val NullPointerException: ClassType = ClassType.NullPointerException
  val NumberFormatException: ClassType = ClassType("java/lang/NumberFormatException")
  val IllegalArgumentException: ClassType = ClassType("java/lang/IllegalArgumentException")
  val IndexOutOfBoundsException: ClassType = ClassType("java/lang/IndexOutOfBoundsException")
  val StringIndexOutOfBoundsException: ClassType = ClassType("java/lang/StringIndexOutOfBoundsException")
  val ArrayIndexOutOfBoundsException: ClassType = ClassType("java/lang/ArrayIndexOutOfBoundsException")
  val NegativeArraySizeException: ClassType = ClassType("java/lang/NegativeArraySizeException")
  val IOException: ClassType = ClassType("java/io/IOException")
  val SecurityException: ClassType = ClassType("java/lang/SecurityException")
  val UnsupportedOperationException: ClassType = ClassType("java/lang/UnsupportedOperationException")
  val UncheckedIOException: ClassType = ClassType("java/io/UncheckedIOException")

  private val toStringDescriptor = MethodDescriptor.JustReturnsString

  // ------------------------------------------------------------------------------------------------------------
  // preconditions on integers. an unknown length (None) is a non-negative integer.

  private def lt(a: Option[Int], b: Int): Tri = Tri.of(a.map(_ < b))
  private def gt(a: Option[Int], b: Int): Tri = Tri.of(a.map(_ > b))
  private def gt(a: Option[Int], b: Option[Int]): Tri = Tri.of(for x <- a; y <- b yield x > y)
  private def eq(a: Option[Int], b: Option[Int]): Tri = Tri.of(for x <- a; y <- b yield x == y)
  private def add(a: Option[Int], b: Option[Int]): Option[Int] = for x <- a; y <- b yield x + y
  private def sub(a: Option[Int], b: Option[Int]): Option[Int] = for x <- a; y <- b yield x - y

  // i >= length
  private def geLength(i: Option[Int], length: Option[Int]): Tri = (i, length) match
    case (Some(x), Some(l)) => Tri.of(Some(x >= l))
    case (Some(x), None) if x < 0 => Never
    case _ => May

  // i > length
  private def gtLength(i: Option[Int], length: Option[Int]): Tri = (i, length) match
    case (Some(x), Some(l)) => Tri.of(Some(x > l))
    case (Some(x), None) if x <= 0 => Never
    case _ => May

  // Preconditions.checkIndex(index, length): index < 0 || index >= length
  private def outOfIndex(index: Option[Int], length: Option[Int]): Tri =
    lt(index, 0) || geLength(index, length)

  // Preconditions.checkFromToIndex(from, to, length): from < 0 || from > to || to > length
  private def outOfFromTo(from: Option[Int], to: Option[Int], length: Option[Int]): Tri =
    lt(from, 0) || gt(from, to) || gtLength(to, length)

  // String.checkOffset(offset, length): offset < 0 || offset > length
  private def outOfOffset(offset: Option[Int], length: Option[Int]): Tri =
    lt(offset, 0) || gtLength(offset, length)

  // !Character.isValidCodePoint(codePoint)
  private def invalidCodePoint(codePoint: Option[Int]): Tri =
    lt(codePoint, 0) || gt(codePoint, Character.MAX_CODE_POINT)

  // the radix is not within Character.MIN_RADIX and Character.MAX_RADIX
  private def invalidRadix(radix: Option[Int]): Tri =
    lt(radix, Character.MIN_RADIX) || gt(radix, Character.MAX_RADIX)

  private class Checks:
    private val throws = ListBuffer[ClassType]()
    private var reachable = true
    private var unknown = false

    def check(cond: Tri, exc: ClassType): Unit =
      if reachable then cond match
        case Must => throws += exc; reachable = false
        case May => throws += exc
        case Never => ()

    def mayThrow(exc: ClassType): Unit = check(May, exc)

    // the method calls methods of an unknown object, which may throw any exception
    def mayThrowUnknown(cond: Boolean): Unit =
      if reachable && cond then unknown = true

    def summary(effects: Effect*): Summary = Summary(throws.distinct.toList, reachable, unknown, None, effects)

  private def checks(f: Checks => Unit): Summary =
    val c = Checks()
    f(c)
    c.summary()

  private def checksWithEffects(effects: Effect*)(f: Checks => Unit): Summary =
    val c = Checks()
    f(c)
    c.summary(effects*)

  // ------------------------------------------------------------------------------------------------------------
  // host evaluation of pure methods

  private val pureMethods: Set[(String, String)] = Set(
    "java/lang/Integer" -> "parseInt", "java/lang/Integer" -> "valueOf", "java/lang/Integer" -> "decode",
    "java/lang/Long" -> "parseLong", "java/lang/Long" -> "valueOf", "java/lang/Long" -> "decode",
    "java/lang/Short" -> "parseShort", "java/lang/Short" -> "valueOf", "java/lang/Short" -> "decode",
    "java/lang/Byte" -> "parseByte", "java/lang/Byte" -> "valueOf", "java/lang/Byte" -> "decode",
    "java/lang/Double" -> "parseDouble", "java/lang/Double" -> "valueOf",
    "java/lang/Float" -> "parseFloat", "java/lang/Float" -> "valueOf",
    "java/lang/Character$UnicodeBlock" -> "of",
    "java/lang/String" -> "translateEscapes",
  )

  private def hostClass(t: FieldType): Class[?] = t match
    case IntegerType => java.lang.Integer.TYPE
    case LongType => java.lang.Long.TYPE
    case CharType => java.lang.Character.TYPE
    case ShortType => java.lang.Short.TYPE
    case ByteType => java.lang.Byte.TYPE
    case BooleanType => java.lang.Boolean.TYPE
    case FloatType => java.lang.Float.TYPE
    case DoubleType => java.lang.Double.TYPE
    case ct: ClassType => Class.forName(ct.toJava)
    case at => Class.forName(at.toJVMTypeName.replace('/', '.'))

  // only parameters of type int, long, char and String/CharSequence with known values are evaluated
  private def hostArgument(a: Args, t: FieldType, k: Int): Option[AnyRef] = t match
    case IntegerType => a.int(k).map(Int.box)
    case LongType => a.long(k).map(Long.box)
    case CharType => a.int(k).map(i => Char.box(i.toChar))
    case ct: ClassType if ct == ClassType.String || ct.fqn == "java/lang/CharSequence" =>
      if a.isNull(k) == Must then Some(null) else a.string(k)
    case _ => None

  private def hostEval(mth: Method, a: Args): Option[Summary] =
    if !pureMethods.contains(mth.classFile.thisType.fqn -> mth.name) then return None
    val paramTypes = mth.descriptor.parameterTypes
    val args = paramTypes.zipWithIndex.map((t, k) => hostArgument(a, t, k))
    val receiver: Option[AnyRef] = if mth.isStatic then Some(null) else a.receiverString
    if !args.forall(_.isDefined) || receiver.isEmpty then return None
    val hostMethod = Class.forName(mth.classFile.thisType.toJava).getMethod(mth.name, paramTypes.map(hostClass)*)
    try
      val result = hostMethod.invoke(receiver.get, args.map(_.get)*)
      Some(Summary(Seq(), returns = true, result = Some(result)))
    catch
      case e: InvocationTargetException =>
        Some(Summary(Seq(ClassType(e.getCause.getClass.getName.replace('.', '/'))), returns = false))

  // ------------------------------------------------------------------------------------------------------------
  // summaries

  private val stringBuilders = Set("java/lang/AbstractStringBuilder", "java/lang/StringBuilder", "java/lang/StringBuffer")

  // isSubtype: the subtype relation of the class hierarchy of the analyzed project (for the summaries of the
  // classes of a family, e.g., the constructors of all exceptions of the JDK)
  def hasSummary(mth: Method, isSubtype: (ClassType, ClassType) => Boolean): Boolean =
    summaryFor(mth, NoArgs, isSubtype).isDefined

  // the name of the rule that summarizes the method, None if the method is not summarized. The rules are the cases of
  // summaryFor, commonSummary and stringBuilderSummary (and the constructors of the exceptions of the JDK); a rule may
  // summarize many methods (e.g., all methods of java.lang.Math on primitive values). Which rule summarizes a method
  // depends on the method only, not on the arguments of a call. The name identifies the rule in the keys of the models
  // (SummaryModels.key), in the coverage tests and in their lists of justified differences, independently of where the
  // rule is in this file.
  def summaryRule(mth: Method, isSubtype: (ClassType, ClassType) => Boolean): Option[String] =
    summaryFor(mth, NoArgs, isSubtype).flatMap(_.rule)

  // a rule: the summary of its case, with the name of the rule (unique among the rules, see LibrarySummariesTest)
  private def named(name: String)(summary: Option[Summary]): Option[Summary] = summary.map(_.copy(rule = Some(name)))

  private object NoArgs extends Args:
    def int(k: Int): Option[Int] = None
    def long(k: Int): Option[Long] = None
    def isNull(k: Int): Tri = May
    def string(k: Int): Option[String] = None
    def length(k: Int): Option[Int] = None
    def mayBeProgramObject(k: Int): Boolean = true
    def receiverString: Option[String] = None

  // the summary of a library method, None if the method is not summarized
  // (then it is assumed to throw no exceptions and to have no side effects).
  def summary(mth: Method, a: Args, isSubtype: (ClassType, ClassType) => Boolean): Option[Summary] =
    summaryFor(mth, a, isSubtype).map(s => hostEval(mth, a).map(_.copy(rule = s.rule)).getOrElse(s))

  private def summaryFor(mth: Method, a: Args, isSubtype: (ClassType, ClassType) => Boolean): Option[Summary] =
    val cls = mth.classFile.thisType.fqn
    val params = mth.descriptor.parameterTypes.map(_.toJava).mkString(",")
    if stringBuilders.contains(cls) then stringBuilderSummary(mth.name, params, a)
    else ((cls, mth.name, params) match

      // Integer.parseInt(String, int) (and the methods that delegate to it):
      // NumberFormatException if s is null, the radix is invalid or s is not a number in range
      case ("java/lang/Integer", "parseInt" | "valueOf", "java.lang.String" | "java.lang.String,int")
         | ("java/lang/Long", "parseLong" | "valueOf", "java.lang.String" | "java.lang.String,int")
         | ("java/lang/Short", "parseShort" | "valueOf", "java.lang.String" | "java.lang.String,int")
         | ("java/lang/Byte", "parseByte" | "valueOf", "java.lang.String" | "java.lang.String,int") => named("integer.parse(String)"):
        Some(checks: c =>
          c.check(a.isNull(0), NumberFormatException)
          if params.endsWith(",int") then c.check(invalidRadix(a.int(1)), NumberFormatException)
          c.mayThrow(NumberFormatException))

      // Integer.parseInt(CharSequence s, int beginIndex, int endIndex, int radix):
      // NullPointerException if s is null, IndexOutOfBoundsException if the indices are not within s,
      // NumberFormatException if the radix is invalid, the range is empty or does not contain a number in range.
      // s.length() and s.charAt(int) are called back.
      case ("java/lang/Integer", "parseInt", "java.lang.CharSequence,int,int,int")
         | ("java/lang/Long", "parseLong", "java.lang.CharSequence,int,int,int") => named("integer.parse(CharSequence,int,int,int)"):
        Some(checks: c =>
          c.check(a.isNull(0), NullPointerException)
          c.mayThrowUnknown(a.mayBeProgramObject(0))
          c.check(outOfFromTo(a.int(1), a.int(2), a.length(0)), IndexOutOfBoundsException)
          c.check(invalidRadix(a.int(3)), NumberFormatException)
          c.check(eq(a.int(1), a.int(2)), NumberFormatException)
          c.mayThrow(NumberFormatException))

      // Integer.decode(String nm): NullPointerException if nm is null (nm.isEmpty()), NumberFormatException otherwise
      case ("java/lang/Integer" | "java/lang/Long" | "java/lang/Short" | "java/lang/Byte", "decode", "java.lang.String") => named("integer.decode"):
        Some(checks: c =>
          c.check(a.isNull(0), NullPointerException)
          c.mayThrow(NumberFormatException))

      // FloatingDecimal.readJavaFormatString(String in): NullPointerException if in is null (in.trim()),
      // NumberFormatException if in is not a floating point number
      case ("java/lang/Double", "parseDouble" | "valueOf", "java.lang.String")
         | ("java/lang/Float", "parseFloat" | "valueOf", "java.lang.String") => named("floatingPoint.parse"):
        Some(checks: c =>
          c.check(a.isNull(0), NullPointerException)
          c.mayThrow(NumberFormatException))

      // Character.UnicodeBlock.of(int codePoint): IllegalArgumentException if the code point is invalid
      case ("java/lang/Character$UnicodeBlock", "of", "int") => named("UnicodeBlock.of"):
        Some(checks(_.check(invalidCodePoint(a.int(0)), IllegalArgumentException)))

      // String.translateEscapes(): IllegalArgumentException for an invalid escape sequence
      case ("java/lang/String", "translateEscapes", "") => named("String.translateEscapes"):
        Some(checks(_.mayThrow(IllegalArgumentException)))

      // Runtime.exec(String command) = exec(command, null, null):
      // NullPointerException if command is null (command.isEmpty()), IllegalArgumentException if it is empty,
      // ArrayIndexOutOfBoundsException if it consists of white space only (ProcessBuilder.start accesses cmdarray[0]),
      // and the exceptions of ProcessBuilder.start: SecurityException (security manager), IOException (the
      // process cannot be started), UnsupportedOperationException (the platform does not support processes)
      case ("java/lang/Runtime", "exec", "java.lang.String") => named("Runtime.exec(String)"):
        val command = a.string(0)
        Some(checks: c =>
          c.check(a.isNull(0), NullPointerException)
          c.check(Tri.of(command.map(_.isEmpty)), IllegalArgumentException)
          c.check(Tri.of(command.map(_.forall(" \t\n\r\f".contains(_)))), ArrayIndexOutOfBoundsException)
          c.mayThrow(SecurityException)
          c.mayThrow(IOException)
          c.mayThrow(UnsupportedOperationException))

      // ClassLoader.resources(String name): NullPointerException if name is null. The stream calls getResources(name)
      // of the class loader (which the program may override) when it is consumed, and wraps an IOException in an
      // UncheckedIOException.
      case ("java/lang/ClassLoader", "resources", "java.lang.String") => named("ClassLoader.resources"):
        Some(checksWithEffects(Effect.CallBack(Receiver, ClassType("java/lang/ClassLoader"), "getResources",
          MethodDescriptor(ArraySeq(ClassType.String), ClassType("java/util/Enumeration")), args = Seq(0),
          wrap = Some(UncheckedIOException), optional = true))(_.check(a.isNull(0), NullPointerException)))

      // System.setSecurityManager(SecurityManager sm): UnsupportedOperationException if the security manager is not
      // allowed (JDK 21: unless java.security.manager=allow; since JDK 24 always), SecurityException if the installed
      // security manager denies the replacement
      case ("java/lang/System", "setSecurityManager", "java.lang.SecurityManager") => named("System.setSecurityManager"):
        Some(checks: c =>
          c.mayThrow(UnsupportedOperationException)
          c.mayThrow(SecurityException))

      // IncompleteAnnotationException(Class annotationType, String elementName):
      // NullPointerException if annotationType (annotationType.getName()) or elementName (elementName.toString()) is null
      case ("java/lang/annotation/IncompleteAnnotationException", "<init>", "java.lang.Class,java.lang.String") => named("IncompleteAnnotationException.<init>"):
        Some(checks: c =>
          c.check(a.isNull(0), NullPointerException)
          c.check(a.isNull(1), NullPointerException))

      // Throwable.toString() calls getLocalizedMessage(), which subclasses may override
      case ("java/lang/Throwable", "toString", "") => named("Throwable.toString"):
        Some(checksWithEffects(Effect.CallBack(Receiver, ClassType.Throwable, "getLocalizedMessage", toStringDescriptor))(_ => ()))

      // Throwable.getLocalizedMessage() calls getMessage(), which subclasses may override
      case ("java/lang/Throwable", "getLocalizedMessage", "") => named("Throwable.getLocalizedMessage"):
        Some(checksWithEffects(Effect.CallBack(Receiver, ClassType.Throwable, "getMessage", toStringDescriptor))(_ => ()))

      case _ => None).orElse(commonSummary(mth, cls, params, a, isSubtype))

  // ------------------------------------------------------------------------------------------------------------
  // the summaries of frequently called methods of the JDK (prompted by the calls of methods without a model in the
  // NJR-1 benchmarks, see NjrSoundnessTest): the unchecked exceptions that they throw, and the methods of the program
  // that they call (toString of the arguments of String.format, compareTo of the elements of Arrays.sort, run of the
  // tasks of executors and timers, ...). The checked exceptions that a method declares are added to its summary.

  val IllegalMonitorStateException: ClassType = ClassType("java/lang/IllegalMonitorStateException")
  val InterruptedException: ClassType = ClassType("java/lang/InterruptedException")
  val CharSequenceType: ClassType = ClassType("java/lang/CharSequence")
  val IllegalFormatException: ClassType = ClassType("java/util/IllegalFormatException")
  // the exceptions of malformed format strings and of arguments that do not match them (IllegalFormatException and
  // its subclasses)
  val IllegalFormatExceptions: Seq[ClassType] = (Seq("IllegalFormatException", "DuplicateFormatFlagsException",
    "FormatFlagsConversionMismatchException", "IllegalFormatArgumentIndexException", "IllegalFormatCodePointException",
    "IllegalFormatConversionException", "IllegalFormatFlagsException", "IllegalFormatPrecisionException",
    "IllegalFormatWidthException", "MissingFormatArgumentException", "MissingFormatWidthException",
    "UnknownFormatConversionException", "UnknownFormatFlagsException")).map(n => ClassType(s"java/util/$n"))
  val ClassCastException: ClassType = ClassType.ClassCastException
  val ArithmeticException: ClassType = ClassType("java/lang/ArithmeticException")
  val UnsatisfiedLinkError: ClassType = ClassType("java/lang/UnsatisfiedLinkError")
  val IllegalStateException: ClassType = ClassType("java/lang/IllegalStateException")
  val IllegalThreadStateException: ClassType = ClassType("java/lang/IllegalThreadStateException")
  val RejectedExecutionException: ClassType = ClassType("java/util/concurrent/RejectedExecutionException")
  val NoSuchElementException: ClassType = ClassType("java/util/NoSuchElementException")
  val PatternSyntaxException: ClassType = ClassType("java/util/regex/PatternSyntaxException")
  val InvocationTargetExceptionType: ClassType = ClassType("java/lang/reflect/InvocationTargetException")

  private val ObjectType = ClassType.Object
  private val ComparableType = ClassType("java/lang/Comparable")
  private val ComparatorType = ClassType("java/util/Comparator")
  private val RunnableType = ClassType("java/lang/Runnable")
  private val CallableType = ClassType("java/util/concurrent/Callable")
  private val IterableType = ClassType("java/lang/Iterable")
  private val TimerTaskType = ClassType("java/util/TimerTask")
  private val toStringD = MethodDescriptor.JustReturnsString
  private val hashCodeD = MethodDescriptor("()I")
  private val equalsD = MethodDescriptor("(Ljava/lang/Object;)Z")
  private val compareToD = MethodDescriptor("(Ljava/lang/Object;)I")
  private val compareD = MethodDescriptor("(Ljava/lang/Object;Ljava/lang/Object;)I")
  private val runD = MethodDescriptor("()V")
  private val callD = MethodDescriptor("()Ljava/lang/Object;")

  import Operand.*

  // the callbacks of formatting the elements of an array (String.format, PrintWriter.printf): toString (%s) and
  // hashCode (%h) of each element, each of which may not happen
  private def formatsElements(k: Int): Seq[Effect] = Seq(
    Effect.CallBackOn(Elements(k), ObjectType, "toString", toStringD), Effect.CallBackOn(Elements(k), ObjectType, "hashCode", hashCodeD))

  // the comparisons of the elements of an array with each other: with the comparator (if any), or with compareTo
  private def comparesElements(k: Int, comparator: Option[Int]): Seq[Effect] =
    Effect.CallBackOn(Elements(k), ComparableType, "compareTo", compareToD, Seq(Elements(k))) +:
      comparator.toSeq.map(c => Effect.CallBackOn(Param(c), ComparatorType, "compare", compareD, Seq(Elements(k), Elements(k))))

  // the classes of the wrappers of primitive values and Character
  private val boxClasses = Set("java/lang/Integer", "java/lang/Long", "java/lang/Short", "java/lang/Byte", "java/lang/Double",
    "java/lang/Float", "java/lang/Boolean", "java/lang/Character")
  private val primitiveParams = Set("int", "long", "short", "byte", "char", "boolean", "float", "double")
  // the executors of java.util.concurrent, whose execute, submit and schedule methods run the tasks of the program
  private val executorClasses = Set("java/util/concurrent/Executor", "java/util/concurrent/ExecutorService",
    "java/util/concurrent/ScheduledExecutorService", "java/util/concurrent/AbstractExecutorService",
    "java/util/concurrent/ThreadPoolExecutor", "java/util/concurrent/ScheduledThreadPoolExecutor", "java/util/concurrent/ForkJoinPool")

  private def ltL(a: Option[Long], b: Long): Tri = Tri.of(a.map(_ < b))

  private def commonSummary(mth: Method, cls: String, params: String, a: Args, isSubtype: (ClassType, ClassType) => Boolean): Option[Summary] =
    val name = mth.name
    val paramList = if params.isEmpty then Seq() else params.split(",").toSeq
    val declared = mth.exceptionTable.toSeq.flatMap(_.exceptions)
    def nullCheck(c: Checks, ks: Int*): Unit = ks.foreach(k => c.check(a.isNull(k), NullPointerException))
    def summarize(effects: Effect*)(f: Checks => Unit): Option[Summary] =
      val c = Checks()
      f(c)
      declared.foreach(c.mayThrow)
      // the method may also throw a subclass of a declared exception (e.g., FileNotFoundException for IOException), an
      // exception that the analysis does not know (InterruptedException has no subclasses in the JDK)
      c.mayThrowUnknown(declared.exists(_ != InterruptedException))
      Some(c.summary(effects*))
    def none: Option[Summary] = summarize()(_ => ())

    // the constructors of the exceptions and errors of the JDK: Throwable(Throwable cause) sets the message to
    // cause.toString(); AssertionError(Object) to String.valueOf(detail). A constructor may check its arguments
    // (e.g., EnumConstantNotPresentException calls getName of its class).
    if name == "<init>" && isSubtype(ClassType(cls), ClassType.Throwable) then
      val causes = paramList.zipWithIndex.collect { case (t, k) if t.startsWith("java.") && !Set("java.lang.String", "java.lang.Object").contains(t) &&
        isSubtype(ClassType(t.replace('.', '/')), ClassType.Throwable) => k }
      val effects =
        if paramList.size == 1 && causes == Seq(0) then Seq(Effect.CallBack(0, ObjectType, "toString", toStringD, optional = true))
        else if cls == "java/lang/AssertionError" && params == "java.lang.Object" then Seq(Effect.CallBack(0, ObjectType, "toString", toStringD))
        else Seq()
      val checked = paramList.zipWithIndex.collect { case (t, k) if !primitiveParams.contains(t) && !causes.contains(k) &&
        !Set("java.lang.String", "java.lang.Object").contains(t) => k }
      return named("exception.<init>")(summarize(effects*)(c => checked.foreach(k => c.check(if a.isNull(k) == Must then May else a.isNull(k), NullPointerException))))

    (cls, name, params) match
      // java.lang.Object
      case ("java/lang/Object", "<init>" | "hashCode" | "getClass", "") => named("Object.accessors")(none)
      case ("java/lang/Object", "notify" | "notifyAll", "") => named("Object.notify")(summarize()(_.mayThrow(IllegalMonitorStateException)))
      case ("java/lang/Object", "wait", "") => named("Object.wait()")(summarize()(c => { c.mayThrow(IllegalMonitorStateException); c.mayThrow(InterruptedException) }))
      case ("java/lang/Object", "wait", "long" | "long,int") => named("Object.wait(long)"):
        summarize()(c =>
          c.check(ltL(a.long(0), 0), IllegalArgumentException)
          if params == "long,int" then c.mayThrow(IllegalArgumentException)
          c.mayThrow(IllegalMonitorStateException)
          c.mayThrow(InterruptedException))

      // java.lang.Throwable: printStackTrace prints String.valueOf(this), and the causes (getCause, which the program
      // may override); the accessors return the fields of the throwable
      case ("java/lang/Throwable", "printStackTrace", "" | "java.io.PrintStream" | "java.io.PrintWriter") => named("Throwable.printStackTrace"):
        summarize(Effect.CallBack(Receiver, ObjectType, "toString", toStringD),
          Effect.CallBack(Receiver, ClassType.Throwable, "getCause", MethodDescriptor("()Ljava/lang/Throwable;"), optional = true))(c =>
          if params.nonEmpty then nullCheck(c, 0))
      case ("java/lang/Throwable", "getMessage" | "getCause" | "getStackTrace" | "getSuppressed", "") => named("Throwable.accessors")(none)
      case ("java/lang/Throwable", "initCause", "java.lang.Throwable") => named("Throwable.initCause"):
        summarize()(c => { c.mayThrow(IllegalArgumentException); c.mayThrow(IllegalStateException) })
      case ("java/lang/Throwable", "addSuppressed", "java.lang.Throwable") => named("Throwable.addSuppressed"):
        summarize()(c => { nullCheck(c, 0); c.mayThrow(IllegalArgumentException) })
      case ("java/lang/Throwable", "setStackTrace", "java.lang.StackTraceElement[]") => named("Throwable.setStackTrace")(summarize()(c => { nullCheck(c, 0); c.mayThrow(NullPointerException) }))

      // java.lang.String
      case ("java/lang/String", "format", "java.lang.String,java.lang.Object[]") => named("String.format"):
        summarize(formatsElements(1)*)(c => { nullCheck(c, 0); IllegalFormatExceptions.foreach(c.mayThrow) })
      case ("java/lang/String", "format", "java.util.Locale,java.lang.String,java.lang.Object[]") => named("String.format(Locale)"):
        summarize(formatsElements(2)*)(c => { nullCheck(c, 1); IllegalFormatExceptions.foreach(c.mayThrow) })
      case ("java/lang/String", "formatted", "java.lang.Object[]") => named("String.formatted"):
        summarize(formatsElements(0)*)(c => IllegalFormatExceptions.foreach(c.mayThrow))
      case ("java/lang/String", "<init>", "") => named("String.<init>()")(none)
      case ("java/lang/String", "<init>" | "valueOf" | "copyValueOf", "char[]") | ("java/lang/String", "<init>", "java.lang.String" | "byte[]" |
           "java.lang.StringBuilder" | "java.lang.StringBuffer" | "byte[],java.lang.String" | "byte[],java.nio.charset.Charset") => named("String.ofArray"):
        summarize()(c => nullCheck(c, 0))
      case ("java/lang/String", "<init>" | "valueOf" | "copyValueOf", "char[],int,int") | ("java/lang/String", "<init>", "byte[],int,int") => named("String.ofArrayRange"):
        summarize()(c =>
          nullCheck(c, 0)
          c.check(lt(a.int(1), 0) || lt(a.int(2), 0) || gtLength(add(a.int(1), a.int(2)), a.length(0)), StringIndexOutOfBoundsException))
      case ("java/lang/String", "compareTo" | "compareToIgnoreCase", "java.lang.String") => named("String.compareTo")(summarize()(c => nullCheck(c, 0)))
      case ("java/lang/String", "join", "java.lang.CharSequence,java.lang.CharSequence[]") => named("String.join(array)"):
        summarize(Effect.CallBackOn(Elements(1), ObjectType, "toString", toStringD))(c => nullCheck(c, 0, 1))
      case ("java/lang/String", "join", "java.lang.CharSequence,java.lang.Iterable") => named("String.join(Iterable)"):
        summarize(Effect.CallBack(1, IterableType, "iterator", MethodDescriptor("()Ljava/util/Iterator;"), optional = true))(c =>
          { nullCheck(c, 0, 1); c.mayThrowUnknown(a.mayBeProgramObject(1)) })
      case ("java/lang/String", "matches" | "replaceFirst" | "replaceAll", _) => named("String.regex"):
        summarize()(c => { nullCheck(c, (0 until paramList.size)*); c.mayThrow(PatternSyntaxException); if name != "matches" then c.mayThrow(IndexOutOfBoundsException); if name != "matches" then c.mayThrow(IllegalArgumentException) })
      case ("java/lang/String", "isBlank" | "strip" | "stripLeading" | "stripTrailing" | "intern" | "toLowerCase" | "toUpperCase", "") => named("String.transformations")(none)
      case ("java/lang/String", "repeat", "int") => named("String.repeat")(summarize()(_.check(lt(a.int(0), 0), IllegalArgumentException)))

      // the wrappers of primitive values: the methods on primitive values do not throw (except the division of
      // unsigned values and the conversions of code points), equals and hashCode do not throw, compareTo throws for null
      case (c, "divideUnsigned" | "remainderUnsigned", _) if boxClasses.contains(c) => named("box.divideUnsigned"):
        summarize()(ch => ch.check(if params == "int,int" then Tri.of(a.int(1).map(_ == 0)) else Tri.of(a.long(1).map(_ == 0)), ArithmeticException))
      case ("java/lang/Character", "toChars" | "toString" | "getName", "int") => named("Character.ofCodePoint"):
        summarize()(_.check(invalidCodePoint(a.int(0)), IllegalArgumentException))
      case (c, _, _) if boxClasses.contains(c) && paramList.forall(primitiveParams.contains) && name != "<clinit>" => named("box.primitiveMethods")(none)
      case (c, "equals", "java.lang.Object") if boxClasses.contains(c) => named("box.equals")(none)
      case (c, "compareTo", _) if boxClasses.contains(c) => named("box.compareTo")(summarize()(ch => nullCheck(ch, 0)))
      case ("java/lang/Integer" | "java/lang/Long" | "java/lang/Short" | "java/lang/Byte", "<init>", "java.lang.String") => named("integer.<init>(String)"):
        summarize()(_.mayThrow(NumberFormatException))
      case ("java/lang/Double" | "java/lang/Float", "<init>", "java.lang.String") => named("floatingPoint.<init>(String)"):
        summarize()(c => { nullCheck(c, 0); c.mayThrow(NumberFormatException) })
      case ("java/lang/Boolean", "<init>" | "parseBoolean" | "valueOf" | "getBoolean", "java.lang.String") => named("Boolean.parse")(none)

      // java.lang.Math and StrictMath: the exact operations throw on overflow, the floor and ceiling divisions on a zero
      // divisor; clamp throws if min > max
      case ("java/lang/Math" | "java/lang/StrictMath", n, _) if n.endsWith("Exact") => named("Math.exact")(summarize()(_.mayThrow(ArithmeticException)))
      case ("java/lang/Math" | "java/lang/StrictMath", "floorDiv" | "floorMod" | "ceilDiv" | "ceilMod", _) => named("Math.floorDiv"):
        summarize()(_.check(if paramList.last == "int" then Tri.of(a.int(1).map(_ == 0)) else Tri.of(a.long(1).map(_ == 0)), ArithmeticException))
      case ("java/lang/Math" | "java/lang/StrictMath", "clamp", _) => named("Math.clamp")(summarize()(_.mayThrow(IllegalArgumentException)))
      case ("java/lang/Math" | "java/lang/StrictMath", _, _) if paramList.forall(primitiveParams.contains) => named("Math.primitive")(none)

      // java.lang.System and Runtime
      case ("java/lang/System", "currentTimeMillis" | "nanoTime" | "gc" | "lineSeparator" | "getSecurityManager" | "console" | "inheritedChannel", "") => named("System.accessors")(none)
      case ("java/lang/System", "getProperty", "java.lang.String" | "java.lang.String,java.lang.String") => named("System.getProperty"):
        summarize()(c => { nullCheck(c, 0); c.check(Tri.of(a.string(0).map(_.isEmpty)), IllegalArgumentException) })
      case ("java/lang/System", "clearProperty", "java.lang.String") => named("System.clearProperty"):
        summarize()(c => { nullCheck(c, 0); c.check(Tri.of(a.string(0).map(_.isEmpty)), IllegalArgumentException) })
      case ("java/lang/System", "loadLibrary" | "load", "java.lang.String") | ("java/lang/Runtime", "loadLibrary" | "load", "java.lang.String") => named("System.loadLibrary"):
        summarize()(c =>
          nullCheck(c, 0)
          c.mayThrow(UnsatisfiedLinkError)
          c.mayThrow(SecurityException))
      case ("java/lang/System", "setOut" | "setErr" | "setIn", _) => named("System.setStreams")(none)
      case ("java/lang/Runtime", "getRuntime", "") | ("java/lang/Runtime", "freeMemory" | "totalMemory" | "maxMemory" | "gc" | "availableProcessors", "") => named("Runtime.accessors")(none)

      // java.lang.Thread
      case ("java/lang/Thread", "sleep", "long" | "long,int") => named("Thread.sleep"):
        summarize()(c =>
          c.check(ltL(a.long(0), 0), IllegalArgumentException)
          if params == "long,int" then c.mayThrow(IllegalArgumentException)
          c.mayThrow(InterruptedException))
      case ("java/lang/Thread", "<init>", "" | "java.lang.String") => named("Thread.<init>")(summarize()(c => if params.nonEmpty then nullCheck(c, 0)))
      case ("java/lang/Thread", "join", "") => named("Thread.join()")(summarize()(_.mayThrow(InterruptedException)))
      case ("java/lang/Thread", "join", "long") => named("Thread.join(long)"):
        summarize()(c => { c.check(ltL(a.long(0), 0), IllegalArgumentException); c.mayThrow(InterruptedException) })
      case ("java/lang/Thread", "setDaemon", "boolean") => named("Thread.setDaemon")(summarize()(_.mayThrow(IllegalThreadStateException)))
      case ("java/lang/Thread", "setName", "java.lang.String") => named("Thread.setName")(summarize()(c => nullCheck(c, 0)))
      case ("java/lang/Thread", "setPriority", "int") => named("Thread.setPriority"):
        summarize()(_.check(lt(a.int(0), Thread.MIN_PRIORITY) || gt(a.int(0), Thread.MAX_PRIORITY), IllegalArgumentException))
      case ("java/lang/Thread", "interrupt" | "isAlive" | "isInterrupted" | "interrupted" | "isDaemon" | "getName" | "getId" | "threadId" |
            "getPriority" | "yield" | "onSpinWait" | "getThreadGroup", "") => named("Thread.accessors")(none)

      // java.lang.Class: the accessors without parameters (the reflective lookups have models)
      case ("java/lang/Class", n, "") if !Set("newInstance", "getEnumConstants", "arrayType").contains(n) => named("Class.accessors")(none)
      // (getResource and getResourceAsStream have models of the resources of the program, see AbstractJDKModels)
      case ("java/lang/Class", "getAnnotation" | "isAnnotationPresent" | "getDeclaredAnnotation", _) => named("Class.annotations"):
        summarize()(c => nullCheck(c, 0))

      // java.lang.Enum: compareTo throws for enums of different classes
      case ("java/lang/Enum", "hashCode" | "getDeclaringClass" | "describeConstable", "") => named("Enum.accessors")(none)
      case ("java/lang/Enum", "compareTo", "java.lang.Enum" | "java.lang.Object") => named("Enum.compareTo")(summarize()(c => { nullCheck(c, 0); c.mayThrow(ClassCastException) }))

      // java.util.Objects
      case ("java/util/Objects", "equals", "java.lang.Object,java.lang.Object") => named("Objects.equals"):
        summarize(Effect.CallBack(0, ObjectType, "equals", equalsD, args = Seq(1), optional = true))(_ => ())
      case ("java/util/Objects", "deepEquals", "java.lang.Object,java.lang.Object") => named("Objects.deepEquals"):
        summarize(Effect.CallBack(0, ObjectType, "equals", equalsD, args = Seq(1), optional = true),
          Effect.CallBackOn(Elements(0), ObjectType, "equals", equalsD, Seq(Elements(1))))(_ => ())
      case ("java/util/Objects", "hashCode", "java.lang.Object") => named("Objects.hashCode")(summarize(Effect.CallBack(0, ObjectType, "hashCode", hashCodeD))(_ => ()))
      case ("java/util/Objects", "hash", "java.lang.Object[]") => named("Objects.hash")(summarize(Effect.CallBackOn(Elements(0), ObjectType, "hashCode", hashCodeD))(_ => ()))
      case ("java/util/Objects", "toString", "java.lang.Object" | "java.lang.Object,java.lang.String") => named("Objects.toString"):
        summarize(Effect.CallBack(0, ObjectType, "toString", toStringD))(_ => ())
      case ("java/util/Objects", "compare", "java.lang.Object,java.lang.Object,java.util.Comparator") => named("Objects.compare"):
        summarize(Effect.CallBack(2, ComparatorType, "compare", compareD, args = Seq(0, 1), optional = true))(_.check(if a.isNull(2) == Never then Never else May, NullPointerException))
      case ("java/util/Objects", "isNull" | "nonNull", "java.lang.Object") => named("Objects.isNull")(none)
      case ("java/util/Objects", "checkIndex", "int,int") => named("Objects.checkIndex")(summarize()(_.check(outOfIndex(a.int(0), a.int(1)), IndexOutOfBoundsException)))

      // java.util.Arrays: toString, equals, hashCode and sort call the methods of the elements; the variants for
      // arrays of primitive values only throw for null arrays and invalid ranges
      case ("java/util/Arrays", "toString" | "deepToString", "java.lang.Object[]") => named("Arrays.toString(Object[])"):
        summarize(Effect.CallBackOn(Elements(0), ObjectType, "toString", toStringD))(_ => ())
      case ("java/util/Arrays", "hashCode" | "deepHashCode", "java.lang.Object[]") => named("Arrays.hashCode(Object[])"):
        summarize(Effect.CallBackOn(Elements(0), ObjectType, "hashCode", hashCodeD))(_ => ())
      case ("java/util/Arrays", "equals" | "deepEquals", "java.lang.Object[],java.lang.Object[]") => named("Arrays.equals(Object[])"):
        summarize(Effect.CallBackOn(Elements(0), ObjectType, "equals", equalsD, Seq(Elements(1))))(_ => ())
      case ("java/util/Arrays", "toString" | "hashCode", p) if p.endsWith("[]") && primitiveParams.contains(p.dropRight(2)) => named("Arrays.toString(primitive[])")(none)
      case ("java/util/Arrays", "equals", p) if paramList.size == 2 && paramList.forall(t => t.endsWith("[]") && primitiveParams.contains(t.dropRight(2))) => named("Arrays.equals(primitive[])")(none)
      case ("java/util/Arrays", "sort" | "parallelSort", p) if paramList.headOption.exists(t => t.endsWith("[]") && primitiveParams.contains(t.dropRight(2))) => named("Arrays.sort(primitive[])"):
        summarize()(c =>
          nullCheck(c, 0)
          if paramList.size == 3 then
            c.check(gt(a.int(1), a.int(2)), IllegalArgumentException)
            c.check(lt(a.int(1), 0) || gtLength(a.int(2), a.length(0)), ArrayIndexOutOfBoundsException))
      case ("java/util/Arrays", "sort", "java.lang.Object[]" | "java.lang.Object[],java.util.Comparator") => named("Arrays.sort(Object[])"):
        summarize(comparesElements(0, Option.when(paramList.size == 2)(1))*)(c =>
          nullCheck(c, 0)
          c.mayThrow(ClassCastException)
          c.mayThrow(IllegalArgumentException))
      case ("java/util/Arrays", "sort", "java.lang.Object[],int,int" | "java.lang.Object[],int,int,java.util.Comparator") => named("Arrays.sort(Object[],int,int)"):
        summarize(comparesElements(0, Option.when(paramList.size == 4)(3))*)(c =>
          nullCheck(c, 0)
          c.check(gt(a.int(1), a.int(2)), IllegalArgumentException)
          c.check(lt(a.int(1), 0) || gtLength(a.int(2), a.length(0)), ArrayIndexOutOfBoundsException)
          c.mayThrow(ClassCastException)
          c.mayThrow(IllegalArgumentException))
      case ("java/util/Arrays", "binarySearch", "java.lang.Object[],java.lang.Object") => named("Arrays.binarySearch(Object[])"):
        summarize(Effect.CallBackOn(Elements(0), ComparableType, "compareTo", compareToD, Seq(Param(1))),
          Effect.CallBackOn(Param(1), ComparableType, "compareTo", compareToD, Seq(Elements(0))))(c => { nullCheck(c, 0); c.mayThrow(ClassCastException) })

      // java.util.Random
      case ("java/util/Random", "<init>", "" | "long") => named("Random.<init>")(none)
      case ("java/util/Random", "nextInt" | "nextLong" | "nextDouble" | "nextFloat" | "nextBoolean" | "nextGaussian", "") => named("Random.next")(none)
      case ("java/util/Random", "setSeed", "long") => named("Random.setSeed")(none)
      case ("java/util/Random", "nextInt", "int") => named("Random.nextInt(int)")(summarize()(_.check(lt(a.int(0), 1), IllegalArgumentException)))
      case ("java/util/Random", "nextInt", "int,int") => named("Random.nextInt(int,int)")(summarize()(_.check(Tri.of(for o <- a.int(0); b <- a.int(1) yield o >= b), IllegalArgumentException)))
      case ("java/util/Random", "nextBytes", "byte[]") => named("Random.nextBytes")(summarize(Effect.WriteArray(0))(c => nullCheck(c, 0)))

      // java.util.Date
      case ("java/util/Date", "<init>", "" | "long") | ("java/util/Date", "getTime" | "toString" | "hashCode" | "toInstant", "") => named("Date.accessors")(none)
      case ("java/util/Date", "before" | "after" | "compareTo", "java.util.Date") => named("Date.compare")(summarize()(c => nullCheck(c, 0)))

      // java.util.StringTokenizer
      // (the constructors, nextToken() and nextElement() have models, see AbstractJDKModels)
      case ("java/util/StringTokenizer", "hasMoreTokens" | "hasMoreElements" | "countTokens", "") => named("StringTokenizer.accessors")(none)
      case ("java/util/StringTokenizer", "nextToken", "java.lang.String") => named("StringTokenizer.nextToken(String)")(summarize()(c => { nullCheck(c, 0); c.mayThrow(NoSuchElementException) }))

      // java.io: the constructors check their arguments; the methods of File do not throw unchecked exceptions
      case ("java/io/File", "<init>", "java.lang.String" | "java.net.URI") => named("File.<init>(String)")(summarize()(c => { nullCheck(c, 0); if params == "java.net.URI" then c.mayThrow(IllegalArgumentException) }))
      case ("java/io/File", "<init>", "java.lang.String,java.lang.String" | "java.io.File,java.lang.String") => named("File.<init>(parent,child)")(summarize()(c => nullCheck(c, 1)))
      case ("java/io/File", "toPath", "") => named("File.toPath")(summarize()(_.mayThrow(ClassType("java/nio/file/InvalidPathException"))))
      case ("java/io/File", _, "") => named("File.accessors")(none)
      case ("java/io/BufferedReader" | "java/io/BufferedWriter", "<init>", _) => named("BufferedReaderWriter.<init>"):
        summarize()(c => { nullCheck(c, 0); if paramList.size == 2 then c.check(lt(a.int(1), 1), IllegalArgumentException) })
      case ("java/io/InputStreamReader" | "java/io/OutputStreamWriter" | "java/io/StringReader" | "java/io/FileInputStream" |
            "java/io/FileReader" | "java/io/FileOutputStream" | "java/io/FileWriter" | "java/io/PrintWriter" | "java/io/PrintStream" |
            "java/util/Scanner", "<init>", p) if p.nonEmpty => named("readersAndStreams.<init>"):
        summarize()(c => { nullCheck(c, 0); if paramList.size > 1 && !primitiveParams.contains(paramList(1)) then nullCheck(c, 1) })
      case ("java/io/StringWriter" | "java/io/ByteArrayOutputStream" | "java/io/CharArrayWriter", "<init>", "") => named("bufferWriter.<init>()")(none)
      case ("java/io/StringWriter" | "java/io/ByteArrayOutputStream", "<init>", "int") => named("bufferWriter.<init>(int)")(summarize()(_.check(lt(a.int(0), 0), IllegalArgumentException)))
      case ("java/io/StringWriter" | "java/io/ByteArrayOutputStream" | "java/io/CharArrayWriter", "toString" | "toByteArray" | "size" | "reset" | "flush" | "getBuffer" | "toCharArray", "") => named("bufferWriter.accessors")(none)

      // java.io.PrintWriter (the PrintStreams have models): print(Object) and println(Object) print String.valueOf(obj),
      // printf and format format their arguments
      case ("java/io/PrintWriter", "print" | "println", "java.lang.Object") => named("PrintWriter.print(Object)")(summarize(Effect.CallBack(0, ObjectType, "toString", toStringD))(_ => ()))
      case ("java/io/PrintWriter", "print" | "println" | "write", p) if paramList.size <= 1 && (p.isEmpty || primitiveParams.contains(p) || p == "java.lang.String") => named("PrintWriter.print")(none)
      case ("java/io/PrintWriter", "print" | "println", "char[]") => named("PrintWriter.print(char[])")(summarize()(c => nullCheck(c, 0)))
      case ("java/io/PrintWriter", "flush" | "close" | "checkError", "") => named("PrintWriter.flush")(none)
      case ("java/io/PrintWriter", "printf" | "format", "java.lang.String,java.lang.Object[]") => named("PrintWriter.printf"):
        summarize(formatsElements(1)*)(c => { nullCheck(c, 0); IllegalFormatExceptions.foreach(c.mayThrow) })
      case ("java/io/PrintWriter", "printf" | "format", "java.util.Locale,java.lang.String,java.lang.Object[]") => named("PrintWriter.printf(Locale)"):
        summarize(formatsElements(2)*)(c => { nullCheck(c, 1); IllegalFormatExceptions.foreach(c.mayThrow) })

      // java.util.Timer: the task runs later, in the thread of the timer (the callback may not happen before the program
      // ends); java.awt.EventQueue and SwingUtilities: invokeLater runs the task later in the event dispatch thread
      case ("java/util/Timer", "<init>", _) => named("Timer.<init>")(summarize()(c => if paramList.headOption.contains("java.lang.String") then nullCheck(c, 0)))
      case ("java/util/Timer", "schedule" | "scheduleAtFixedRate", _) if paramList.headOption.contains("java.util.TimerTask") => named("Timer.schedule"):
        summarize(Effect.CallBack(0, TimerTaskType, "run", runD, optional = true))(c =>
          nullCheck(c, 0, 1)
          if paramList(1) == "long" then c.check(ltL(a.long(1), 0), IllegalArgumentException) else c.mayThrow(IllegalArgumentException)
          if paramList.size == 3 then c.check(ltL(a.long(2), 1), IllegalArgumentException)
          c.mayThrow(IllegalStateException))
      case ("java/util/Timer", "cancel" | "purge", "") => named("Timer.cancel")(none)
      case ("javax/swing/SwingUtilities" | "java/awt/EventQueue", "invokeLater", "java.lang.Runnable") => named("EventQueue.invokeLater"):
        summarize(Effect.CallBack(0, RunnableType, "run", runD, optional = true))(_ => ())
      case ("javax/swing/SwingUtilities" | "java/awt/EventQueue", "invokeAndWait", "java.lang.Runnable") => named("EventQueue.invokeAndWait"):
        summarize(Effect.CallBack(0, RunnableType, "run", runD, wrap = Some(InvocationTargetExceptionType)))(_.mayThrow(ClassType("java/lang/Error")))
      case ("javax/swing/SwingUtilities" | "java/awt/EventQueue", "isEventDispatchThread", "") => named("EventQueue.isEventDispatchThread")(none)

      // the executors of java.util.concurrent run the tasks (in other threads, later)
      case (c, "execute" | "submit" | "schedule" | "scheduleAtFixedRate" | "scheduleWithFixedDelay", _) if executorClasses.contains(c) && paramList.nonEmpty => named("executor.execute"):
        val task = if paramList.head == "java.util.concurrent.Callable" then Effect.CallBack(0, CallableType, "call", callD, optional = true)
          else Effect.CallBack(0, RunnableType, "run", runD, optional = true)
        summarize(task)(ch =>
          nullCheck(ch, 0)
          ch.mayThrow(RejectedExecutionException)
          if name.startsWith("schedule") then ch.mayThrow(IllegalArgumentException))
      case (c, "shutdown" | "shutdownNow" | "isShutdown" | "isTerminated" | "awaitTermination", _) if executorClasses.contains(c) => named("executor.shutdown")(none)
      case ("java/util/concurrent/Executors", "newFixedThreadPool" | "newScheduledThreadPool" | "newWorkStealingPool", _) => named("Executors.newFixedThreadPool"):
        summarize()(c => c.check(if paramList.headOption.contains("int") then lt(a.int(0), if name == "newFixedThreadPool" || name == "newWorkStealingPool" then 1 else 0) else Never, IllegalArgumentException))
      case ("java/util/concurrent/Executors", "newCachedThreadPool" | "newSingleThreadExecutor" | "newSingleThreadScheduledExecutor", _) => named("Executors.newCachedThreadPool"):
        summarize()(c => if paramList.nonEmpty then nullCheck(c, 0))

      case _ => None

  // AbstractStringBuilder and its subclasses StringBuilder and StringBuffer, which delegate to it.
  // the length of the receiver (count) is unknown, since the analysis does not analyze the methods that modify it.
  private def stringBuilderSummary(name: String, params: String, a: Args): Option[Summary] =
    val count: Option[Int] = None
    // the length of a CharSequence parameter that is replaced by "null" if it is null
    def lengthOrNull(k: Int): Option[Int] =
      if a.isNull(k) == Must then Some(4) else if a.isNull(k) == Never then a.length(k) else None
    // CharSequence parameters: length() and charAt(int) are called back
    def charSequence(c: Checks, k: Int): Unit =
      c.mayThrowUnknown(a.isNull(k) != Must && a.mayBeProgramObject(k))
    def charSequenceCalls(k: Int): Seq[Effect] = Seq(
      Effect.CallBackOn(Operand.Param(k), CharSequenceType, "length", MethodDescriptor("()I")),
      Effect.CallBackOn(Operand.Param(k), CharSequenceType, "charAt", MethodDescriptor("(I)C"), Seq(Operand.AnyInt)))
    def valueOf(k: Int): Effect = Effect.CallBack(k, ClassType.Object, "toString", toStringDescriptor)
    (name, params) match
      // constructors
      case ("<init>", "int") => named("StringBuilder.<init>(int)"):
        Some(checks(_.check(lt(a.int(0), 0), NegativeArraySizeException)))
      case ("<init>", "java.lang.String") => named("StringBuilder.<init>(String)"):
        Some(checks(_.check(a.isNull(0), NullPointerException)))
      case ("<init>", "java.lang.CharSequence") => named("StringBuilder.<init>(CharSequence)"):
        Some(checksWithEffects(charSequenceCalls(0)*): c =>
          c.check(a.isNull(0), NullPointerException)
          charSequence(c, 0))

      // checkIndex(index, count)
      case ("charAt" | "codePointAt" | "deleteCharAt", "int") | ("setCharAt", "int,char") => named("StringBuilder.charAt"):
        Some(checks(_.check(outOfIndex(a.int(0), count), StringIndexOutOfBoundsException)))
      // checkIndex(index - 1, count)
      case ("codePointBefore", "int") => named("StringBuilder.codePointBefore"):
        Some(checks(_.check(outOfIndex(sub(a.int(0), Some(1)), count), StringIndexOutOfBoundsException)))
      // checkFromToIndex(beginIndex, endIndex, length())
      case ("codePointCount", "int,int") => named("StringBuilder.codePointCount"):
        Some(checks(_.check(outOfFromTo(a.int(0), a.int(1), count), IndexOutOfBoundsException)))
      // index < 0 || index > count, then Character.offsetByCodePoints throws if the offset leaves the sequence
      case ("offsetByCodePoints", "int,int") => named("StringBuilder.offsetByCodePoints"):
        Some(checks: c =>
          c.check(outOfOffset(a.int(0), count), IndexOutOfBoundsException)
          c.check(if a.int(1).contains(0) then Never else May, IndexOutOfBoundsException))
      // newLength < 0
      case ("setLength", "int") => named("StringBuilder.setLength"):
        Some(checks(_.check(lt(a.int(0), 0), StringIndexOutOfBoundsException)))
      // checkFromToIndex(srcBegin, srcEnd, count), then dst.length, then checkFromToIndex(dstBegin, dstBegin + n, dst.length).
      // writes into dst.
      case ("getChars", "int,int,char[],int") => named("StringBuilder.getChars"):
        Some(checksWithEffects(Effect.WriteArray(2)): c =>
          c.check(outOfFromTo(a.int(0), a.int(1), count), StringIndexOutOfBoundsException)
          c.check(a.isNull(2), NullPointerException)
          val n = sub(a.int(1), a.int(0))
          c.check(outOfFromTo(a.int(3), add(a.int(3), n), a.length(2)), IndexOutOfBoundsException))
      // end is limited to count, then checkFromToIndex(start, end, count)
      case ("delete", "int,int") => named("StringBuilder.delete"):
        Some(checks(_.check(lt(a.int(0), 0) || gt(a.int(0), a.int(1)) || gtLength(a.int(0), count), StringIndexOutOfBoundsException)))
      case ("replace", "int,int,java.lang.String") => named("StringBuilder.replace"):
        Some(checks: c =>
          c.check(lt(a.int(0), 0) || gt(a.int(0), a.int(1)) || gtLength(a.int(0), count), StringIndexOutOfBoundsException)
          c.check(a.isNull(2), NullPointerException))
      // substring(start, count) and checkFromToIndex(start, end, count)
      case ("substring", "int") => named("StringBuilder.substring(int)"):
        Some(checks(_.check(outOfOffset(a.int(0), count), StringIndexOutOfBoundsException)))
      case ("substring" | "subSequence", "int,int") => named("StringBuilder.substring(int,int)"):
        Some(checks(_.check(outOfFromTo(a.int(0), a.int(1), count), StringIndexOutOfBoundsException)))
      // appendCodePoint: Character.toChars throws if the code point is invalid
      case ("appendCodePoint", "int") => named("StringBuilder.appendCodePoint"):
        Some(checks(_.check(invalidCodePoint(a.int(0)), IllegalArgumentException)))
      // str.length
      case ("append", "char[]") => named("StringBuilder.append(char[])"):
        Some(checks(_.check(a.isNull(0), NullPointerException)))
      // checkFromToIndex(offset, offset + len, str.length)
      case ("append", "char[],int,int") => named("StringBuilder.append(char[],int,int)"):
        Some(checks: c =>
          c.check(a.isNull(0), NullPointerException)
          c.check(outOfFromTo(a.int(1), add(a.int(1), a.int(2)), a.length(0)), IndexOutOfBoundsException))
      case ("append", "java.lang.CharSequence") => named("StringBuilder.append(CharSequence)"):
        Some(checksWithEffects(charSequenceCalls(0)*)(charSequence(_, 0)))
      // s is replaced by "null" if it is null, then checkFromToIndex(start, end, s.length())
      case ("append", "java.lang.CharSequence,int,int") => named("StringBuilder.append(CharSequence,int,int)"):
        Some(checksWithEffects(charSequenceCalls(0)*): c =>
          charSequence(c, 0)
          c.check(outOfFromTo(a.int(1), a.int(2), lengthOrNull(0)), IndexOutOfBoundsException))
      // String.valueOf(obj) calls obj.toString()
      case ("append", "java.lang.Object") => named("StringBuilder.append(Object)"):
        Some(checksWithEffects(valueOf(0))(_ => ()))
      // checkOffset(offset, count)
      case ("insert", "int,java.lang.String" | "int,char" | "int,boolean" | "int,int" | "int,long" | "int,float" | "int,double") => named("StringBuilder.insert(String or primitive)"):
        Some(checks(_.check(outOfOffset(a.int(0), count), StringIndexOutOfBoundsException)))
      case ("insert", "int,java.lang.Object") => named("StringBuilder.insert(Object)"):
        Some(checksWithEffects(valueOf(1))(_.check(outOfOffset(a.int(0), count), StringIndexOutOfBoundsException)))
      // checkOffset(offset, count), then str.length
      case ("insert", "int,char[]") => named("StringBuilder.insert(char[])"):
        Some(checks: c =>
          c.check(outOfOffset(a.int(0), count), StringIndexOutOfBoundsException)
          c.check(a.isNull(1), NullPointerException))
      // checkOffset(index, count), then checkFromToIndex(offset, offset + len, str.length)
      case ("insert", "int,char[],int,int") => named("StringBuilder.insert(char[],int,int)"):
        Some(checks: c =>
          c.check(outOfOffset(a.int(0), count), StringIndexOutOfBoundsException)
          c.check(a.isNull(1), NullPointerException)
          c.check(outOfFromTo(a.int(2), add(a.int(2), a.int(3)), a.length(1)), StringIndexOutOfBoundsException))
      // s is replaced by "null" if it is null, s.length() is called before checkOffset(dstOffset, count)
      case ("insert", "int,java.lang.CharSequence") => named("StringBuilder.insert(CharSequence)"):
        Some(checksWithEffects(charSequenceCalls(1)*): c =>
          charSequence(c, 1)
          c.check(outOfOffset(a.int(0), count), StringIndexOutOfBoundsException))
      // checkOffset(dstOffset, count), then checkFromToIndex(start, end, s.length())
      case ("insert", "int,java.lang.CharSequence,int,int") => named("StringBuilder.insert(CharSequence,int,int)"):
        Some(checksWithEffects(charSequenceCalls(1)*): c =>
          c.check(outOfOffset(a.int(0), count), StringIndexOutOfBoundsException)
          charSequence(c, 1)
          c.check(outOfFromTo(a.int(2), a.int(3), lengthOrNull(1)), IndexOutOfBoundsException))
      // String.indexOf(value, coder, count, str, fromIndex) accesses str.value
      case ("indexOf" | "lastIndexOf", "java.lang.String" | "java.lang.String,int") => named("StringBuilder.indexOf"):
        Some(checks(_.check(a.isNull(0), NullPointerException)))
      case _ => None
