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

  val Receiver: Int = -1

  // throws: the exceptions the method may throw.
  // returns: whether the method may return normally.
  // throwsUnknown: whether the method may throw any exception, because it calls methods of unknown objects.
  // result: the exact result computed by host evaluation (null for the null reference)
  case class Summary(throws: Seq[ClassType], returns: Boolean, throwsUnknown: Boolean = false, result: Option[Any] = None, effects: Seq[Effect] = Seq())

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

  def hasSummary(mth: Method): Boolean =
    summaryFor(mth, NoArgs).isDefined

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
  def summary(mth: Method, a: Args): Option[Summary] =
    summaryFor(mth, a).map(s => hostEval(mth, a).getOrElse(s))

  private def summaryFor(mth: Method, a: Args): Option[Summary] =
    val cls = mth.classFile.thisType.fqn
    val params = mth.descriptor.parameterTypes.map(_.toJava).mkString(",")
    if stringBuilders.contains(cls) then stringBuilderSummary(mth.name, params, a)
    else (cls, mth.name, params) match

      // Integer.parseInt(String, int) (and the methods that delegate to it):
      // NumberFormatException if s is null, the radix is invalid or s is not a number in range
      case ("java/lang/Integer", "parseInt" | "valueOf", "java.lang.String" | "java.lang.String,int")
         | ("java/lang/Long", "parseLong" | "valueOf", "java.lang.String" | "java.lang.String,int")
         | ("java/lang/Short", "parseShort" | "valueOf", "java.lang.String" | "java.lang.String,int")
         | ("java/lang/Byte", "parseByte" | "valueOf", "java.lang.String" | "java.lang.String,int") =>
        Some(checks: c =>
          c.check(a.isNull(0), NumberFormatException)
          if params.endsWith(",int") then c.check(invalidRadix(a.int(1)), NumberFormatException)
          c.mayThrow(NumberFormatException))

      // Integer.parseInt(CharSequence s, int beginIndex, int endIndex, int radix):
      // NullPointerException if s is null, IndexOutOfBoundsException if the indices are not within s,
      // NumberFormatException if the radix is invalid, the range is empty or does not contain a number in range.
      // s.length() and s.charAt(int) are called back.
      case ("java/lang/Integer", "parseInt", "java.lang.CharSequence,int,int,int")
         | ("java/lang/Long", "parseLong", "java.lang.CharSequence,int,int,int") =>
        Some(checks: c =>
          c.check(a.isNull(0), NullPointerException)
          c.mayThrowUnknown(a.mayBeProgramObject(0))
          c.check(outOfFromTo(a.int(1), a.int(2), a.length(0)), IndexOutOfBoundsException)
          c.check(invalidRadix(a.int(3)), NumberFormatException)
          c.check(eq(a.int(1), a.int(2)), NumberFormatException)
          c.mayThrow(NumberFormatException))

      // Integer.decode(String nm): NullPointerException if nm is null (nm.isEmpty()), NumberFormatException otherwise
      case ("java/lang/Integer" | "java/lang/Long" | "java/lang/Short" | "java/lang/Byte", "decode", "java.lang.String") =>
        Some(checks: c =>
          c.check(a.isNull(0), NullPointerException)
          c.mayThrow(NumberFormatException))

      // FloatingDecimal.readJavaFormatString(String in): NullPointerException if in is null (in.trim()),
      // NumberFormatException if in is not a floating point number
      case ("java/lang/Double", "parseDouble" | "valueOf", "java.lang.String")
         | ("java/lang/Float", "parseFloat" | "valueOf", "java.lang.String") =>
        Some(checks: c =>
          c.check(a.isNull(0), NullPointerException)
          c.mayThrow(NumberFormatException))

      // Character.UnicodeBlock.of(int codePoint): IllegalArgumentException if the code point is invalid
      case ("java/lang/Character$UnicodeBlock", "of", "int") =>
        Some(checks(_.check(invalidCodePoint(a.int(0)), IllegalArgumentException)))

      // String.translateEscapes(): IllegalArgumentException for an invalid escape sequence
      case ("java/lang/String", "translateEscapes", "") =>
        Some(checks(_.mayThrow(IllegalArgumentException)))

      // Runtime.exec(String command) = exec(command, null, null):
      // NullPointerException if command is null (command.isEmpty()), IllegalArgumentException if it is empty,
      // ArrayIndexOutOfBoundsException if it consists of white space only (ProcessBuilder.start accesses cmdarray[0]),
      // and the exceptions of ProcessBuilder.start: SecurityException (security manager), IOException (the
      // process cannot be started), UnsupportedOperationException (the platform does not support processes)
      case ("java/lang/Runtime", "exec", "java.lang.String") =>
        val command = a.string(0)
        Some(checks: c =>
          c.check(a.isNull(0), NullPointerException)
          c.check(Tri.of(command.map(_.isEmpty)), IllegalArgumentException)
          c.check(Tri.of(command.map(_.forall(" \t\n\r\f".contains(_)))), ArrayIndexOutOfBoundsException)
          c.mayThrow(SecurityException)
          c.mayThrow(IOException)
          c.mayThrow(UnsupportedOperationException))

      // Enum.valueOf(Class enumClass, String name): NullPointerException if enumClass is null
      // (enumClass.enumConstantDirectory()) or if there is no constant of the name and the name is null,
      // IllegalArgumentException if the class is not an enum class or has no constant of the name. Reading the
      // constants calls the static method values() of the enum class, which only clones the array of the constants.
      case ("java/lang/Enum", "valueOf", "java.lang.Class,java.lang.String") =>
        Some(checks: c =>
          c.check(a.isNull(0), NullPointerException)
          c.check(a.isNull(1), NullPointerException)
          c.mayThrow(IllegalArgumentException))

      // ClassLoader.resources(String name): NullPointerException if name is null. The stream calls getResources(name)
      // of the class loader (which the program may override) when it is consumed, and wraps an IOException in an
      // UncheckedIOException.
      case ("java/lang/ClassLoader", "resources", "java.lang.String") =>
        Some(checksWithEffects(Effect.CallBack(Receiver, ClassType("java/lang/ClassLoader"), "getResources",
          MethodDescriptor(ArraySeq(ClassType.String), ClassType("java/util/Enumeration")), args = Seq(0),
          wrap = Some(UncheckedIOException), optional = true))(_.check(a.isNull(0), NullPointerException)))

      // System.setSecurityManager(SecurityManager sm): UnsupportedOperationException if the security manager is not
      // allowed (JDK 21: unless java.security.manager=allow; since JDK 24 always), SecurityException if the installed
      // security manager denies the replacement
      case ("java/lang/System", "setSecurityManager", "java.lang.SecurityManager") =>
        Some(checks: c =>
          c.mayThrow(UnsupportedOperationException)
          c.mayThrow(SecurityException))

      // IncompleteAnnotationException(Class annotationType, String elementName):
      // NullPointerException if annotationType (annotationType.getName()) or elementName (elementName.toString()) is null
      case ("java/lang/annotation/IncompleteAnnotationException", "<init>", "java.lang.Class,java.lang.String") =>
        Some(checks: c =>
          c.check(a.isNull(0), NullPointerException)
          c.check(a.isNull(1), NullPointerException))

      // Throwable.toString() calls getLocalizedMessage(), which subclasses may override
      case ("java/lang/Throwable", "toString", "") =>
        Some(checksWithEffects(Effect.CallBack(Receiver, ClassType.Throwable, "getLocalizedMessage", toStringDescriptor))(_ => ()))

      // Throwable.getLocalizedMessage() calls getMessage(), which subclasses may override
      case ("java/lang/Throwable", "getLocalizedMessage", "") =>
        Some(checksWithEffects(Effect.CallBack(Receiver, ClassType.Throwable, "getMessage", toStringDescriptor))(_ => ()))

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
    def valueOf(k: Int): Effect = Effect.CallBack(k, ClassType.Object, "toString", toStringDescriptor)
    (name, params) match
      // constructors
      case ("<init>", "int") =>
        Some(checks(_.check(lt(a.int(0), 0), NegativeArraySizeException)))
      case ("<init>", "java.lang.String") =>
        Some(checks(_.check(a.isNull(0), NullPointerException)))
      case ("<init>", "java.lang.CharSequence") =>
        Some(checks: c =>
          c.check(a.isNull(0), NullPointerException)
          charSequence(c, 0))

      // checkIndex(index, count)
      case ("charAt" | "codePointAt" | "deleteCharAt", "int") | ("setCharAt", "int,char") =>
        Some(checks(_.check(outOfIndex(a.int(0), count), StringIndexOutOfBoundsException)))
      // checkIndex(index - 1, count)
      case ("codePointBefore", "int") =>
        Some(checks(_.check(outOfIndex(sub(a.int(0), Some(1)), count), StringIndexOutOfBoundsException)))
      // checkFromToIndex(beginIndex, endIndex, length())
      case ("codePointCount", "int,int") =>
        Some(checks(_.check(outOfFromTo(a.int(0), a.int(1), count), IndexOutOfBoundsException)))
      // index < 0 || index > count, then Character.offsetByCodePoints throws if the offset leaves the sequence
      case ("offsetByCodePoints", "int,int") =>
        Some(checks: c =>
          c.check(outOfOffset(a.int(0), count), IndexOutOfBoundsException)
          c.check(if a.int(1).contains(0) then Never else May, IndexOutOfBoundsException))
      // newLength < 0
      case ("setLength", "int") =>
        Some(checks(_.check(lt(a.int(0), 0), StringIndexOutOfBoundsException)))
      // checkFromToIndex(srcBegin, srcEnd, count), then dst.length, then checkFromToIndex(dstBegin, dstBegin + n, dst.length).
      // writes into dst.
      case ("getChars", "int,int,char[],int") =>
        Some(checksWithEffects(Effect.WriteArray(2)): c =>
          c.check(outOfFromTo(a.int(0), a.int(1), count), StringIndexOutOfBoundsException)
          c.check(a.isNull(2), NullPointerException)
          val n = sub(a.int(1), a.int(0))
          c.check(outOfFromTo(a.int(3), add(a.int(3), n), a.length(2)), IndexOutOfBoundsException))
      // end is limited to count, then checkFromToIndex(start, end, count)
      case ("delete", "int,int") =>
        Some(checks(_.check(lt(a.int(0), 0) || gt(a.int(0), a.int(1)) || gtLength(a.int(0), count), StringIndexOutOfBoundsException)))
      case ("replace", "int,int,java.lang.String") =>
        Some(checks: c =>
          c.check(lt(a.int(0), 0) || gt(a.int(0), a.int(1)) || gtLength(a.int(0), count), StringIndexOutOfBoundsException)
          c.check(a.isNull(2), NullPointerException))
      // substring(start, count) and checkFromToIndex(start, end, count)
      case ("substring", "int") =>
        Some(checks(_.check(outOfOffset(a.int(0), count), StringIndexOutOfBoundsException)))
      case ("substring" | "subSequence", "int,int") =>
        Some(checks(_.check(outOfFromTo(a.int(0), a.int(1), count), StringIndexOutOfBoundsException)))
      // appendCodePoint: Character.toChars throws if the code point is invalid
      case ("appendCodePoint", "int") =>
        Some(checks(_.check(invalidCodePoint(a.int(0)), IllegalArgumentException)))
      // str.length
      case ("append", "char[]") =>
        Some(checks(_.check(a.isNull(0), NullPointerException)))
      // checkFromToIndex(offset, offset + len, str.length)
      case ("append", "char[],int,int") =>
        Some(checks: c =>
          c.check(a.isNull(0), NullPointerException)
          c.check(outOfFromTo(a.int(1), add(a.int(1), a.int(2)), a.length(0)), IndexOutOfBoundsException))
      case ("append", "java.lang.CharSequence") =>
        Some(checks(charSequence(_, 0)))
      // s is replaced by "null" if it is null, then checkFromToIndex(start, end, s.length())
      case ("append", "java.lang.CharSequence,int,int") =>
        Some(checks: c =>
          charSequence(c, 0)
          c.check(outOfFromTo(a.int(1), a.int(2), lengthOrNull(0)), IndexOutOfBoundsException))
      // String.valueOf(obj) calls obj.toString()
      case ("append", "java.lang.Object") =>
        Some(checksWithEffects(valueOf(0))(_ => ()))
      // checkOffset(offset, count)
      case ("insert", "int,java.lang.String" | "int,char" | "int,boolean" | "int,int" | "int,long" | "int,float" | "int,double") =>
        Some(checks(_.check(outOfOffset(a.int(0), count), StringIndexOutOfBoundsException)))
      case ("insert", "int,java.lang.Object") =>
        Some(checksWithEffects(valueOf(1))(_.check(outOfOffset(a.int(0), count), StringIndexOutOfBoundsException)))
      // checkOffset(offset, count), then str.length
      case ("insert", "int,char[]") =>
        Some(checks: c =>
          c.check(outOfOffset(a.int(0), count), StringIndexOutOfBoundsException)
          c.check(a.isNull(1), NullPointerException))
      // checkOffset(index, count), then checkFromToIndex(offset, offset + len, str.length)
      case ("insert", "int,char[],int,int") =>
        Some(checks: c =>
          c.check(outOfOffset(a.int(0), count), StringIndexOutOfBoundsException)
          c.check(a.isNull(1), NullPointerException)
          c.check(outOfFromTo(a.int(2), add(a.int(2), a.int(3)), a.length(1)), StringIndexOutOfBoundsException))
      // s is replaced by "null" if it is null, s.length() is called before checkOffset(dstOffset, count)
      case ("insert", "int,java.lang.CharSequence") =>
        Some(checks: c =>
          charSequence(c, 1)
          c.check(outOfOffset(a.int(0), count), StringIndexOutOfBoundsException))
      // checkOffset(dstOffset, count), then checkFromToIndex(start, end, s.length())
      case ("insert", "int,java.lang.CharSequence,int,int") =>
        Some(checks: c =>
          c.check(outOfOffset(a.int(0), count), StringIndexOutOfBoundsException)
          charSequence(c, 1)
          c.check(outOfFromTo(a.int(2), a.int(3), lengthOrNull(1)), IndexOutOfBoundsException))
      // String.indexOf(value, coder, count, str, fromIndex) accesses str.value
      case ("indexOf" | "lastIndexOf", "java.lang.String" | "java.lang.String,int") =>
        Some(checks(_.check(a.isNull(0), NullPointerException)))
      case _ => None
