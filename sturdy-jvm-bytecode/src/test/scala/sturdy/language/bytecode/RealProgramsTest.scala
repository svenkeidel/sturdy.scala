package sturdy.language.bytecode

import org.opalj.br.analyses.Project
import org.opalj.br.analyses.Project.JavaClassFileReader
import org.opalj.br.{ArrayType, ClassType, Method}
import org.opalj.bytecode
import org.scalatest.funsuite.AnyFunSuite
import sturdy.effect.except.ConcreteSturdyException
import sturdy.effect.failure.CFailureException
import sturdy.language.bytecode.abstractions.Site
import sturdy.language.bytecode.concrete.ConcreteInterpreter
import sturdy.language.bytecode.generic.JvmExcept

import java.io.File
import java.net.URL
import java.nio.file.{Path, Paths}
import java.util.concurrent.TimeUnit

// Java programs in src/test/java/sturdy/language/bytecode/programs, each with a main method that prints its results
object RealPrograms:
  val packageName = "sturdy/language/bytecode/programs"

  val programs: Seq[String] = Seq(
    "WideLocals", "Loops", "Recursion", "Exceptions", "Synchronized", "Strings", "Numbers", "StaticInit",
    "ArraysTest", "ObjectOriented", "Lambdas", "Generics", "Collections",
    "ExpressionEvaluator", "Simulation", "RandomAndAtomics", "Streams", "Reflection", "ReflectionTargets", "AnalysisTargets"
  )

  lazy val classesDir: File = Paths.get(getClass.getResource("/" + packageName).toURI).toFile

  // the root of the class path that contains the programs
  lazy val classPathRoot: File = classesDir.getParentFile.getParentFile.getParentFile.getParentFile

  // a single project with the programs and the JDK, shared by all tests since loading the JDK is expensive
  lazy val project: Project[URL] = Project(
    JavaClassFileReader().ClassFiles(classesDir),
    // java.base, java.xml (the XML parsers of JDKModelTargets), java.sql (DriverManager), java.desktop and
    // java.datatransfer (AWT, Java 2D and Swing) and jdk.unsupported (sun.misc.Unsafe of JDKModelTargets)
    JavaClassFileReader().ClassFiles(bytecode.JavaBase) ++
      Seq("java.xml.jmod", "java.sql.jmod", "java.logging.jmod", "java.desktop.jmod", "java.datatransfer.jmod", "jdk.unsupported.jmod").flatMap(m => JavaClassFileReader().ClassFiles(java.io.File(bytecode.JavaBase.getParentFile, m))),
    true,
    Iterable.empty,
    (_, ex) => throw ex
  )

  def mainMethod(className: String): Method =
    project.classFile(ClassType(s"$packageName/$className")).flatMap(_.findMethod("main").headOption).getOrElse:
      throw IllegalArgumentException(s"no main method in $className")

  // runs the program on the JVM that runs the tests to obtain the expected output
  def runOnJvm(className: String): String =
    val java = Paths.get(System.getProperty("java.home"), "bin", "java").toString
    val process = ProcessBuilder(java, "-cp", classPathRoot.toString, s"$packageName/$className".replace('/', '.'))
      .redirectError(ProcessBuilder.Redirect.DISCARD)
      .start()
    val output = String(process.getInputStream.readAllBytes())
    process.waitFor(60, TimeUnit.SECONDS)
    output

  // runs the given code in a thread with a large stack, since the interpreter needs many stack frames per JVM frame
  def withLargeStack[A](f: => A): A =
    var result: Either[Throwable, A] = Left(IllegalStateException("thread did not finish"))
    val thread = Thread(null, () => result = try Right(f) catch case t: Throwable => Left(t), "interpreter", 1L << 30)
    thread.start()
    thread.join()
    result.fold(throw _, identity)

  enum Outcome:
    case Finished
    case UncaughtException(exception: String)
    case Error(error: Throwable, callStack: List[String])

  // runs the main method of the program with the concrete interpreter and returns its output
  def runConcrete(className: String): (String, Outcome) = withLargeStack:
    val interp = ConcreteInterpreter.Instance(project, Map())
    given Site = Site.External
    val args = interp.createArray(ConcreteInterpreter.Value.Int32(0), ClassType.String)
    interp.stack.push(args)
    val outcome =
      try
        interp.invokeExternal(mainMethod(className))
        Outcome.Finished
      catch
        case CFailureException(interp.AbortEval.Exit(_), _) => Outcome.Finished
        case ConcreteSturdyException(JvmExcept.ThrowObject(exc: ConcreteInterpreter.Value, _, _)) =>
          val message = try Option(interp.jdkModels.hostString(interp.jdkModels.readField(exc, abstractions.FieldIdent.ThrowableDetailMessage))) catch case _: Throwable => None
          val vmExceptions = interp.vmExceptionCallStacks.map((c, stack) => s"${c.toJava} at\n    ${stack.take(12).map(_.toJava).mkString("\n    ")}")
          Outcome.UncaughtException(s"${interp.jdkModels.typeOf(exc).toJava}${message.map(": " + _).getOrElse("")}\nlast exceptions raised by the JVM:\n  ${vmExceptions.mkString("\n  ")}")
        case t: Throwable => Outcome.Error(t, interp.failureCallStack.map(_.toJava))
    (interp.stdout.toString, outcome)

class RealProgramsConcreteTest extends AnyFunSuite:
  import RealPrograms.*

  for program <- programs do
    test(s"concrete: $program"):
      val expected = runOnJvm(program)
      val (actual, outcome) = runConcrete(program)
      outcome match
        case Outcome.Finished => ()
        case Outcome.UncaughtException(exc) => fail(s"uncaught exception $exc, output so far:\n$actual")
        case Outcome.Error(t, callStack) =>
          fail(s"interpreter error $t\ncall stack:\n  ${callStack.take(15).mkString("\n  ")}\noutput so far:\n$actual")
      assertResult(expected)(actual)
