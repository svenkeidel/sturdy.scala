package sturdy.language.bytecode

import org.opalj.br.{ClassType, MethodDescriptor}
import org.scalatest.funsuite.AnyFunSuite
import sturdy.language.bytecode.RealPrograms.*
import sturdy.language.bytecode.analyses.AbstractInterpreter

// The precision of models whose results JDKModelsTest cannot check (it checks soundness, and that the analysis
// reaches the code that the concrete interpreter runs): the abstract results of methods of JDKModelTargets
class ModelPrecisionTest extends AnyFunSuite:
  private def result(name: String, desc: String = "()Ljava/lang/String;"): String =
    val m = project.classFile(ClassType(s"$packageName/JDKModelTargets")).get
      .findMethod(name, MethodDescriptor(desc)).get
    withLargeStack(AbstractInterpreter.analyze(project)(_.invokeExternal(m)).result.toString)

  // Properties.getProperty with a key that is known exactly returns the values of the key, if the program allocated
  // the properties and every value was put with a known key (analyses.AbstractJDKModels, propertyValue)
  test("getProperty of a known key returns the value of the key"):
    val r = result("keyedProperty")
    assert(r.contains("valueA") && !r.contains("valueB"), r)

  test("getProperty of properties that are also filled otherwise returns the values of all keys"):
    val r = result("untrackedProperty")
    assert(r.contains("valueA") && r.contains("valueB"), r)

  // StringTokenizer.nextToken: the tokens of the strings that are known, even if the tokenizer may also have a string
  // whose content is not tracked (freemind's preferences: the classes of its modes)
  test("nextToken returns the tokens of the known strings"):
    val r = result("partiallyKnownTokens")
    assert(r.contains("tokenA") && r.contains("tokenB"), r)

  // the factories of the JDK that return objects from registries (AbstractInterpreter.registryFactories): objects of
  // the class (the concrete interpreter cannot run them: they need the logging configuration, the time zones and the
  // security providers of the VM)
  for (target, cls) <- Seq(("registryLogger", "java.util.logging.Logger"), ("registryCalendar", "java.util.Calendar"),
                           ("registryMessageDigest", "java.security.MessageDigest"), ("registryKeyStroke", "javax.swing.KeyStroke"),
                           ("registryCursor", "java.awt.Cursor"), ("registryBundle", "java.util.ResourceBundle")) do
    test(s"$target returns an object of $cls"):
      val r = result(target, "()Ljava/lang/Object;")
      assert(r.contains(s"$cls@"), r)
