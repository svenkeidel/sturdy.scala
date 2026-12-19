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
  // the objects of the result of a target, None if it may be an unknown object or null
  private def objects(name: String): Option[Set[String]] =
    val m = project.classFile(ClassType(s"$packageName/JDKModelTargets")).get
      .findMethod(name, MethodDescriptor("()Ljava/lang/Object;")).get
    withLargeStack(AbstractInterpreter.analyze(project)(_.invokeExternal(m)).result) match
      case AbstractInterpreter.Value.ReferenceValue(r) if !r.unknown && !r.maybeNull && r.arrays.isEmpty =>
        Some(r.objects.map(o => s"${o.cls.thisType.simpleName}@${o.oid.addrs.mkString(",")}"))
      case _ => None

  // ExecutorService.submit runs the task and Future.get returns its result (AbstractJDKModels.executorSubmit), also
  // for an executor that the analysis does not know
  test("Future.get returns the result of the task"):
    val r = objects("futureResult")
    assert(r.exists(os => os.size == 1 && os.head.startsWith("JDKModelTargets$Eq@") && os.head.contains("lambda$futureResult")), r)

  // the sized factories of Java 19 (HashMap.newHashMap, ...) create collections and maps of the model
  test("the sized factories of HashMap and HashSet keep the contents"):
    val r = objects("sizedFactories")
    assert(r.exists(os => os.nonEmpty && os.forall(_.startsWith("JDKModelTargets$Item@"))), r)

  // Lookup.findClass of a known name gives the class (as Class.forName), not an unknown class whose constructor
  // handles create objects of every class of the program
  test("the constructor handle of a class of Lookup.findClass creates objects of the class"):
    val r = objects("lookupFindClassConstructor")
    assert(r.exists(os => os.nonEmpty && os.forall(_.startsWith("JDKModelTargets$Item@"))), r)

  // Enum.valueOf returns the constants of the enum (the analysis does not distinguish their names: the constructor of
  // Enum is analyzed once for all constants)
  test("Enum.valueOf returns the constants of the enum"):
    val r = objects("enumConstantOfName")
    assert(r.exists(os => os.nonEmpty && os.forall(_.startsWith("JDKModelTargets$Hue@"))), r)

  // the iterators of HashMap declare hasNext in HashMap$HashIterator, which does not implement Iterator (JDKModels.resolve)
  test("hasNext of an iterator of a HashSet keeps the contents of the set"):
    val r = objects("hashSetIteratorHasNext")
    assert(r.exists(os => os.nonEmpty && os.forall(_.startsWith("JDKModelTargets$Item@"))), r)

  // views of the contents of collections are not instances of the interfaces of the program (AbstractInterpreter.viewMayBe)
  test("a cast to an interface of the program removes the views of collections"):
    val r = objects("viewCastToProgramInterface")
    assert(r.exists(os => os.nonEmpty && os.forall(_.startsWith("JDKModelTargets$Item@"))), r)

  // calls of library methods that only read their arguments (LibraryResults.keepsArguments) and of the methods of
  // Object on views do not make the contents of collections unknown
  for (target, what) <- Seq(("objectsEqualsKeepsContents", "Objects.equals"),
                            ("viewCastToString", "a cast of an iterator to String"),
                            ("viewHashCode", "hashCode of an iterator"),
                            ("streamKeepsContents", "stream()"),
                            ("nCopiesElement", "nCopies (its element)"),
                            ("maxWithComparator", "Collections.max with a comparator (its element)")) do
    test(s"$what keeps the contents of the list"):
      val r = objects(target)
      assert(r.exists(os => os.nonEmpty && os.forall(_.startsWith("JDKModelTargets$Item@"))), r)

  // streams, optionals and collectors return the elements of their sources and the results of the functions
  for target <- Seq("streamFilterMap", "streamCollectToList", "streamGroupingBy", "optionalOrElse",
                    "programListIterator", "programSubList", "programSetCopy", "programSelfSetCopy", "programMapPutAll", "programSetStream",
                    "programIteratorSpliterator", "streamIteratorNext", "predicateNegateCalls", "comparatorComparingCalls",
                    "functionAndThenCalls") do
    test(s"$target returns items"):
      val r = objects(target)
      assert(r.exists(os => os.nonEmpty && os.forall(_.startsWith("JDKModelTargets$Item@"))), r)

  test("the result of map is the result of the function"):
    val r = objects("streamFilterMap")
    assert(r.exists(_.exists(_.contains("lambda$streamFilterMap"))), r)

  // the elements of the varargs array (which may be null: the array is filled with null before the stores)
  test("Stream.of returns the elements of the array"):
    val r = result("streamOfElements", "()Ljava/lang/Object;")
    assert(r.contains("JDKModelTargets$Item@") && !r.contains("?"), r)

  test("Boolean.TRUE is a box"):
    val r = objects("booleanTrue")
    assert(r.exists(os => os.nonEmpty && os.forall(_.startsWith("Boolean@"))), r)

  test("the methods of BigDecimal return BigDecimals"):
    val r = result("bigDecimalSum", "()Ljava/lang/Object;")
    assert(r.contains("java.math.BigDecimal@") && !r.contains("?"), r)

  test("comparator of a TreeMap returns its comparator"):
    val r = result("treeMapComparator", "()Ljava/lang/Object;")
    assert(r.contains("treeMapComparator") && r.contains("Lambda") && !r.contains("?"), r)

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
