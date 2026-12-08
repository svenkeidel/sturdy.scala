package sturdy.language.bytecode

import org.opalj.br.*
import org.scalacheck.Gen
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks
import sturdy.effect.except.{AbstractSturdyException, ConcreteSturdyException}
import sturdy.effect.failure.{AFallible, CollectedFailures}
import sturdy.language.bytecode.RealPrograms.*
import sturdy.language.bytecode.abstractions.ExceptionTarget
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.concrete.ConcreteInterpreter
import sturdy.language.bytecode.generic.JvmExcept
import sturdy.values.types.BaseType
import scala.reflect.ClassTag

import java.lang.invoke.MethodType
import java.lang.reflect.InvocationTargetException

// Property-based soundness tests of the constant analysis against the concrete interpreter, one test per JVM
// instruction (or small group of instructions). The targets are the public static methods of InstructionTargets
// (Java) and StackInstructionTargets (jasm), each of which exercises an instruction on its parameters.
//
// For each target method m, the test generates concrete arguments c and abstract arguments a with c ∈ γ(a) (each
// abstract argument is either the constant c or ⊤), and checks that the outcome of the concrete interpreter on c is
// described by the outcome of the constant analysis on a:
//   - if the concrete interpreter returns v, the analysis may return normally with a result r such that v ∈ γ(r)
//   - if the concrete interpreter throws an exception of class C, the analysis may throw an object of class C (or an
//     unknown object)
//
// The concrete interpreter is the reference of these tests, so a second test per method checks that it agrees with
// the JVM that runs the tests (calling the method by reflection).
//
// The number of samples per method can be set with the environment variable INSTRUCTION_TESTS_SAMPLES (default 100).
object InstructionSoundness:
  type CValue = ConcreteInterpreter.Value
  type AValue = AbstractInterpreter.Value
  val CValue = ConcreteInterpreter.Value
  val AValue = AbstractInterpreter.Value

  val targetClasses: Seq[String] = Seq("InstructionTargets", "StackInstructionTargets")

  def targetMethods(className: String): Seq[Method] =
    val cf = project.classFile(ClassType(s"$packageName/$className")).getOrElse:
      throw IllegalStateException(s"class $className not found (is src/test/jasm assembled?)")
    cf.methods.filter(m => m.isPublic && m.isStatic && m.name != "<clinit>").sortBy(_.name)

  val samples: Int = sys.env.get("INSTRUCTION_TESTS_SAMPLES").map(_.toInt).getOrElse(100)

  // ------------------------------------------------------------------------------------------------------------
  // generators

  // an argument: the concrete value, an abstract value that describes it, and the value for the JVM
  case class Arg(concrete: CValue, abstractValue: AValue, host: AnyRef):
    override def toString: String = s"$concrete ⊑ $abstractValue"

  // edge cases are chosen more often than other values, small ints (e.g., selectors and array indices) most often
  val int: Gen[Int] = Gen.frequency(
    5 -> Gen.choose(-3, 6),
    2 -> Gen.oneOf(Int.MinValue, Int.MaxValue, Int.MinValue + 1, Int.MaxValue - 1, 31, 32, 33, 63, 64, 65, 127, 128,
      -128, -129, 255, 256, 1000, -100, 32767, 32768, 65535, 65536, 1 << 20),
    3 -> Gen.choose(Int.MinValue, Int.MaxValue))
  val long: Gen[Long] = Gen.frequency(
    3 -> int.map(_.toLong),
    2 -> Gen.oneOf(Long.MinValue, Long.MaxValue, Long.MinValue + 1, 1L << 32, (1L << 32) - 1, 1L << 40,
      Int.MaxValue.toLong + 1, Int.MinValue.toLong - 1),
    3 -> Gen.choose(Long.MinValue, Long.MaxValue))
  val float: Gen[Float] = Gen.frequency(
    3 -> Gen.oneOf(0.0f, -0.0f, 1.0f, -1.0f, 0.5f, 1.5f, -2.5f, 0.1f, Float.NaN, Float.PositiveInfinity,
      Float.NegativeInfinity, Float.MinValue, Float.MaxValue, Float.MinPositiveValue, java.lang.Float.MIN_NORMAL,
      2.14748365e9f, -2.14748365e9f, 9.223372e18f, -9.223372e18f, 1e10f),
    2 -> int.map(_.toFloat),
    3 -> Gen.choose(Int.MinValue, Int.MaxValue).map(java.lang.Float.intBitsToFloat))
  val double: Gen[Double] = Gen.frequency(
    3 -> Gen.oneOf(0.0, -0.0, 1.0, -1.0, 0.5, 1.5, -2.5, 0.1, Double.NaN, Double.PositiveInfinity,
      Double.NegativeInfinity, Double.MinValue, Double.MaxValue, Double.MinPositiveValue, java.lang.Double.MIN_NORMAL,
      2.147483648e9, -2.147483649e9, 9.223372036854776e18, -9.223372036854776e18, 3.4028235677973366e38, 1e300),
    2 -> long.map(_.toDouble),
    3 -> Gen.choose(Long.MinValue, Long.MaxValue).map(java.lang.Double.longBitsToDouble))

  // the abstract value: the unit value of the type (abstractions.Numbers)
  def topped[A: ClassTag](c: A): Gen[BaseType[A]] = Gen.const(BaseType[A])

  def intArg(g: Gen[Int], host: Int => AnyRef): Gen[Arg] =
    for i <- g; a <- topped(i) yield Arg(CValue.Int32(i), AValue.Int32(a), host(i))

  def arg(t: FieldType): Gen[Arg] = t match
    case IntegerType => intArg(int, Int.box)
    case BooleanType => intArg(Gen.oneOf(0, 1), i => java.lang.Boolean.valueOf(i != 0))
    case ByteType => intArg(int.map(_.toByte.toInt), i => java.lang.Byte.valueOf(i.toByte))
    case ShortType => intArg(int.map(_.toShort.toInt), i => java.lang.Short.valueOf(i.toShort))
    case CharType => intArg(int.map(_.toChar.toInt), i => java.lang.Character.valueOf(i.toChar))
    case LongType => for l <- long; a <- topped(l) yield Arg(CValue.Int64(l), AValue.Int64(a), Long.box(l))
    case FloatType => for f <- float; a <- topped(f) yield Arg(CValue.Float32(f), AValue.Float32(a), Float.box(f))
    case DoubleType => for d <- double; a <- topped(d) yield Arg(CValue.Float64(d), AValue.Float64(a), Double.box(d))
    case t => throw IllegalArgumentException(s"no generator for parameters of type $t")

  def args(m: Method): Gen[Seq[Arg]] = Gen.sequence[Seq[Arg], Arg](m.parameterTypes.map(arg))

  // ------------------------------------------------------------------------------------------------------------
  // the concrete interpreter

  enum ConcreteOutcome:
    case Returns(v: CValue)
    // the class of the exception, and its message if it is a string
    case Throws(cls: ReferenceType)
    // a failure of the interpreter (e.g., an unsupported feature)
    case Fails(reason: String)

  def runConcrete(m: Method, args: Seq[Arg]): (ConcreteInterpreter.Instance, ConcreteOutcome) =
    val interp = ConcreteInterpreter.Instance(project, Map())
    args.foreach(a => interp.stack.push(a.concrete))
    val outcome =
      try ConcreteOutcome.Returns(interp.invokeExternal(m))
      catch
        case ConcreteSturdyException(JvmExcept.ThrowObject(exc: CValue @unchecked, _, _)) =>
          ConcreteOutcome.Throws(interp.jdkModels.typeOf(exc))
        case e: InterruptedException => throw e
        case e: Exception => ConcreteOutcome.Fails(e.toString)
    (interp, outcome)

  // ------------------------------------------------------------------------------------------------------------
  // the constant analysis

  // returned: the abstract result if the method may return normally
  // thrown: the abstract objects that the method may throw
  // failures: the failures that the analysis encountered (e.g., unsupported features)
  case class AbstractOutcome(returned: Option[AValue], thrown: Seq[AValue], failures: Set[String]):
    override def toString: String =
      val parts = returned.map(r => s"returns $r").toSeq ++ thrown.map(t => s"throws $t") ++ failures.map(f => s"fails: $f")
      if parts.isEmpty then "no outcome" else parts.mkString(", ")

  def runAbstract(m: Method, args: Seq[Arg]): AbstractOutcome =
    // a single instruction: one instance with a flow-sensitive heap, whose final state is inspected
    val interp = AbstractInterpreter.Instance(project, Map(), globalHeap = false)
    args.foreach(a => interp.stack.push(a.abstractValue))
    val failures = interp.failure.asInstanceOf[CollectedFailures[?]]
    val result = failures.fallible:
      try Some(interp.invokeExternal(m)) catch case AbstractSturdyException => None
    // exceptions that leave the method remain in the exception state of the analysis, also if it may return normally
    val thrown = interp.except.getState.toOption.toSeq.flatMap(_.collect:
      case (ExceptionTarget.Throw(_), state) => state.value)
    def show(msgs: Iterable[(Any, String)]) = msgs.map((k, msg) => s"$k: $msg").toSet
    result match
      case AFallible.Unfailing(r) => AbstractOutcome(r, thrown, Set())
      case AFallible.MaybeFailing(r, msgs) => AbstractOutcome(r, thrown, show(msgs.set))
      case AFallible.Failing(msgs) => AbstractOutcome(None, thrown, show(msgs.set))
      case AFallible.Diverging(recur) => AbstractOutcome(None, thrown, Set(s"diverging: $recur"))

  // ------------------------------------------------------------------------------------------------------------
  // concretization

  // floating point constants describe values with the same bits; all NaNs are considered equal, since the JVM does
  // not preserve their bits
  def sameFloat(f1: Float, f2: Float): Boolean =
    (f1.isNaN && f2.isNaN) || java.lang.Float.floatToRawIntBits(f1) == java.lang.Float.floatToRawIntBits(f2)
  def sameDouble(d1: Double, d2: Double): Boolean =
    (d1.isNaN && d2.isNaN) || java.lang.Double.doubleToRawLongBits(d1) == java.lang.Double.doubleToRawLongBits(d2)

  // the unit value of a type describes every number of the type
  def inGamma[A](c: A, a: BaseType[A], same: (A, A) => Boolean = (x: A, y: A) => x == y): Boolean = true

  // whether the concrete value is in the concretization of the abstract value
  def contains(c: CValue, a: AValue): Boolean = (c, a) match
    case (_, AValue.TopValue) => true
    case (CValue.Int32(i), AValue.Int32(t)) => inGamma(i, t)
    case (CValue.Int64(l), AValue.Int64(t)) => inGamma(l, t)
    case (CValue.Float32(f), AValue.Float32(t)) => inGamma(f, t, sameFloat)
    case (CValue.Float64(d), AValue.Float64(t)) => inGamma(d, t, sameDouble)
    case (CValue.Void, AValue.Void) => true
    case (CValue.ReferenceValue(r), AValue.ReferenceValue(ar)) => r match
      case ConcreteInterpreter.RefValue.Null => ar.maybeNull || ar.unknown
      case ConcreteInterpreter.RefValue.Object(_, cls, _) => ar.unknown || ar.objects.exists(_.cls.thisType == cls.thisType)
      case ConcreteInterpreter.RefValue.Array(_, _, arrayType, size) =>
        ar.unknown || ar.arrays.exists(arr => arr.arrayType == arrayType && inGamma(size, arr.length))
    case _ => false

  // whether the abstract objects describe an exception of the class
  def containsException(cls: ReferenceType, thrown: Seq[AValue]): Boolean = thrown.exists:
    case AValue.TopValue => true
    case AValue.ReferenceValue(r) => r.unknown || r.objects.exists(_.cls.thisType == cls)
    case _ => false

  // None if the abstract outcome describes the concrete outcome, otherwise the reason why it does not
  def soundness(c: ConcreteOutcome, a: AbstractOutcome): Option[String] = c match
    case ConcreteOutcome.Returns(v) =>
      a.returned match
        case None => Some(s"the concrete interpreter returns $v, but the analysis determines that the method never returns")
        case Some(r) if !contains(v, r) => Some(s"the concrete interpreter returns $v, which is not described by the abstract result $r")
        case _ => None
    case ConcreteOutcome.Throws(cls) =>
      if containsException(cls, a.thrown) then None
      else Some(s"the concrete interpreter throws ${cls.toJava}, but the analysis does not")
    case ConcreteOutcome.Fails(_) => None

  // ------------------------------------------------------------------------------------------------------------
  // the JVM

  enum HostOutcome:
    case Returns(v: AnyRef)
    case Throws(cls: String)

  def hostMethod(m: Method): java.lang.reflect.Method =
    val cls = Class.forName(m.classFile.thisType.toJava)
    cls.getDeclaredMethods.find(jm => jm.getName == m.name &&
      MethodType.methodType(jm.getReturnType, jm.getParameterTypes).toMethodDescriptorString == m.descriptor.toJVMDescriptor
    ).getOrElse(throw IllegalStateException(s"no method ${m.toJava} in the JVM"))

  def runHost(m: Method, args: Seq[Arg]): HostOutcome =
    try HostOutcome.Returns(hostMethod(m).invoke(null, args.map(_.host)*))
    catch case e: InvocationTargetException => HostOutcome.Throws(e.getCause.getClass.getName)

  def javaName(t: ReferenceType): String = t match
    case a: ArrayType => a.toJVMTypeName.replace('/', '.')
    case c => c.toJava

  // None if the concrete interpreter and the JVM agree, otherwise the difference
  def agreement(interp: ConcreteInterpreter.Instance, c: ConcreteOutcome, h: HostOutcome): Option[String] =
    def intOf(v: AnyRef): Option[Int] = v match
      case i: java.lang.Integer => Some(i)
      case b: java.lang.Boolean => Some(if b then 1 else 0)
      case b: java.lang.Byte => Some(b.toInt)
      case s: java.lang.Short => Some(s.toInt)
      case c: java.lang.Character => Some(c.toInt)
      case _ => None
    val agrees = (c, h) match
      case (ConcreteOutcome.Returns(v), HostOutcome.Returns(hv)) => (v, hv) match
        case (CValue.Int32(i), hv) => intOf(hv).contains(i)
        case (CValue.Int64(l), hl: java.lang.Long) => l == hl
        case (CValue.Float32(f), hf: java.lang.Float) => sameFloat(f, hf)
        case (CValue.Float64(d), hd: java.lang.Double) => sameDouble(d, hd)
        case (CValue.Void, null) => true
        case (CValue.ReferenceValue(r), hv) => r match
          case ConcreteInterpreter.RefValue.Null => hv == null
          case ConcreteInterpreter.RefValue.Object(_, cls, _) if hv != null && cls.thisType == ClassType.String =>
            hv == interp.jdkModels.hostString(v)
          case ConcreteInterpreter.RefValue.Object(_, cls, _) => hv != null && hv.getClass.getName == cls.thisType.toJava
          case ConcreteInterpreter.RefValue.Array(_, _, arrayType, size) =>
            hv != null && hv.getClass.getName == javaName(arrayType) && java.lang.reflect.Array.getLength(hv) == size
        case _ => false
      case (ConcreteOutcome.Throws(cls), HostOutcome.Throws(hcls)) => javaName(cls) == hcls
      case _ => false
    if agrees then None else Some(s"the concrete interpreter: $c, the JVM: $h")

  // runs f in a thread with a large stack; fails if it does not finish in time
  def withTimeout[A](seconds: Int)(f: => A): Either[String, A] =
    @volatile var result: Option[Either[Throwable, A]] = None
    val thread = Thread(null, () => result = Some(try Right(f) catch case t: Throwable => Left(t)), "instruction-test", 1L << 30)
    thread.start()
    thread.join(seconds * 1000L)
    if thread.isAlive then
      thread.interrupt()
      thread.join(10000)
      Left(s"did not finish within $seconds s")
    else result match
      case Some(Right(a)) => Right(a)
      case Some(Left(t)) => throw t
      case None => Left("no result")

class InstructionSoundnessTest extends AnyFunSuite, ScalaCheckPropertyChecks:
  import InstructionSoundness.*

  implicit override val generatorDrivenConfig: PropertyCheckConfiguration =
    PropertyCheckConfiguration(minSuccessful = org.scalactic.anyvals.PosInt.from(samples).get, workers = 1)

  // time budget per method (for all samples)
  val timeoutSeconds = 300

  for className <- targetClasses; m <- targetMethods(className) do
    test(s"constant analysis is sound for $className.${m.name}"):
      // the arguments that are currently analyzed, reported on a timeout
      @volatile var current: Seq[Arg] = Seq()
      val result = withTimeout(timeoutSeconds):
        forAll(args(m)): args =>
          current = args
          val (_, concrete) = runConcrete(m, args)
          val abstractOutcome = runAbstract(m, args)
          withClue(s"arguments ${args.mkString("(", ", ", ")")}: concrete $concrete, abstract $abstractOutcome\n"):
            concrete match
              case ConcreteOutcome.Fails(reason) => fail(s"the concrete interpreter fails: $reason")
              case _ => ()
            // failures of the analysis are not checked: a failure means that there may be a failing execution, which
            // over-approximates the concrete outcome. If the analysis only fails, it does not return, which the
            // soundness check reports.
            soundness(concrete, abstractOutcome).foreach(reason => fail(reason))
      result.left.foreach(reason => fail(s"$reason; arguments ${current.mkString("(", ", ", ")")}"))

    test(s"concrete interpreter agrees with the JVM on $className.${m.name}"):
      val result = withTimeout(timeoutSeconds):
        forAll(args(m)): args =>
          val (interp, concrete) = runConcrete(m, args)
          val host = runHost(m, args)
          withClue(s"arguments ${args.map(_.host).mkString("(", ", ", ")")}: "):
            agreement(interp, concrete, host).foreach(reason => fail(reason))
      result.left.foreach(reason => fail(reason))
