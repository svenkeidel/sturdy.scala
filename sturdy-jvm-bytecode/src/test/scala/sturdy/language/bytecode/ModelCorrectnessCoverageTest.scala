package sturdy.language.bytecode

import org.opalj.br.{ClassType, Method}
import org.scalatest.funsuite.AnyFunSuite
import sturdy.language.bytecode.ModelCorrectness.*
import sturdy.language.bytecode.ModelCorrectnessTargets.Justified
import sturdy.language.bytecode.RealPrograms.*
import sturdy.language.bytecode.abstractions.Site

import scala.collection.mutable

// The coverage of the models of the analysis by the correctness tests (ModelCorrectnessTest.md): every model that
// the analysis applies (an operation of the interfaces of the models that does not decline, or a rule of the library
// summaries) must be tested by a probe whose deep analysis does not apply the same model.
//
// The probes are found on the targets of the coverage test of the models (ModelCoverage.targetClasses), which apply
// every operation and summary, and on ModelCorrectnessTargets: the analysis with the models runs every target and
// records, for every model that it applies, the call sites of the program that entered the library (discovery).
object ModelCorrectnessCoverage:
  val targetClasses: Seq[String] = ModelCoverage.targetClasses :+ ModelCorrectnessTargets.className

  def targets(className: String): Seq[Method] =
    project.classFile(ClassType(s"$packageName/$className")).toSeq.flatMap(_.methods)
      .filter(m => m.isPublic && m.isStatic && m.parameterTypes.isEmpty && m.body.isDefined)
      .sortBy(_.name)

  // a probe: a call site of the program in a target (the site may be in a method that the target calls). cost: the
  // time of the analysis of the target with the models in the discovery (ms), which ranks the probes of a model (the
  // deep analysis of a target that takes long with the models takes much longer)
  final case class Probe(target: Method, site: Site)(val cost: Long, val inModel: Boolean = false):
    def name: String =
      val at = site match
        case Site.Instruction(m, pc) => s"${m.classFile.thisType.simpleName}.${m.name}:$pc"
        case s => s.toString
      s"${target.classFile.thisType.simpleName}.${target.name} at $at"

    def size: Int = target.body.map(_.instructions.length).getOrElse(0)

  // the models that the analysis with the models applies on the targets, with their probes, the cheapest first (the
  // probes where the analysis applied the model only within another model, ProbeAnalysis.appliedInModel, last)
  lazy val discovered: Map[String, Seq[Probe]] =
    val found = mutable.LinkedHashMap[String, mutable.LinkedHashSet[Probe]]()
    for c <- targetClasses; t <- targets(c) do
      val t0 = System.nanoTime()
      val analysis = try Some(withLargeStack(ModelCorrectnessTargets.analyze(t, deep = false, null))) catch case _: Throwable => None
      val cost = (System.nanoTime() - t0) / 1_000_000
      // the call sites of invokedynamic instructions are no probes: the analyses invoke different methods there (the
      // bootstrap methods, the models of their method handles)
      for a <- analysis; (k, sites) <- a.appliedAt; s <- sites if !isInvokeDynamic(s) do
        found.getOrElseUpdate(k, mutable.LinkedHashSet()) += Probe(t, s)(cost, a.appliedInModel.contains((k, s)))
    found.view.mapValues(_.toSeq.sortBy(p => (p.inModel, p.cost / 50, p.size, p.name))).toMap

  private def isInvokeDynamic(s: Site): Boolean = s match
    case Site.Instruction(m, pc) => m.body.get.instructions(pc).isInstanceOf[org.opalj.br.instructions.INVOKEDYNAMIC]
    case _ => false

  // the probes of a model to try: the cheapest ones
  val attempts = 3

  // The models that the deep analysis cannot check, by the package or class of their method, with the reason. The
  // coverage test reports them; they are tested against the concrete interpreter (JDKModelsTest,
  // ReflectionAnalysisTest).
  val notDeep: Seq[(String, String)] = Seq(
    "java/lang/invoke/" -> ("method handles: their bytecode builds the VM's lambda forms and caches (class loading, " +
      "ConcurrentHashMap), the deep analysis does not finish or gives unknown values"),
    "java/lang/reflect/" -> "reflection: its bytecode works on the VM's metadata of classes (natives), the deep analysis gives unknown values",
    "jdk/internal/reflect/" -> "reflection: its bytecode works on the VM's metadata of classes",
    "sun/reflect/" -> "reflection: its bytecode works on the VM's metadata of classes",
    "java/lang/Class." -> "reflection: the methods of Class work on the VM's metadata of classes (natives)",
    "javax/xml/" -> "XML parsers: the deep analysis of the JDK's parser (Xerces) does not finish",
    "org/xml/" -> "XML parsers: the deep analysis of the JDK's parser (Xerces) does not finish",
    "org/w3c/" -> "XML parsers: the deep analysis of the JDK's parser (Xerces) does not finish")

  def notDeepReason(key: String): Option[String] = notDeep.collectFirst { case (prefix, reason) if key.startsWith(prefix) => reason }

  // the first choice of probes: for each model (those with the fewest probes first) its cheapest probe, unless a
  // chosen probe applies it already
  lazy val plan: Seq[Probe] =
    val chosen = mutable.LinkedHashSet[Probe]()
    val keysOf = discovered.toSeq.flatMap((k, ps) => ps.map(_ -> k)).groupMap(_._1)(_._2).view.mapValues(_.toSet).toMap
    for (k, ps) <- discovered.toSeq.sortBy((k, ps) => (ps.size, k)) if notDeepReason(k).isEmpty && !isNative(k) do
      if !chosen.exists(p => keysOf(p).contains(k)) then chosen += ps.head
    chosen.toSeq

  // the outcome of a probe
  enum Status:
    // the comparison found no unjustified violation
    case Ok
    // the comparison found violations that no reviewed justification (justified) justifies
    case Violation
    // the analysis with the models or the deep analysis does not reach the probe, or the deep analysis does not finish
    // (ProbeAnalysis.budget, ProbeAnalysis.seconds): the probe tests no model
    case NotReached, Failed

  // tested: the models that the probe tests (the analysis with the models applies them at the probe, the deep analysis
  // does not apply them, but analyzes the bytecode instead); same: the models that both analyses apply at the probe
  final case class ProbeOutcome(probe: Probe, status: Status, tested: Set[String], same: Set[String],
                                violations: Seq[Finding], justified: Seq[(Finding, Justified)], inconclusive: Seq[Finding],
                                detail: String)

  // the models that the analysis applies at the probe (discovered)
  def modelsAt(p: Probe): Set[String] = discovered.collect { case (k, ps) if ps.contains(p) => k }.toSet

  val outcomes: mutable.LinkedHashMap[Probe, ProbeOutcome] = mutable.LinkedHashMap()

  // analyzes the probe once (the coverage test reuses the outcomes of the tests of the probes)
  def outcome(p: Probe): ProbeOutcome = outcomes.getOrElseUpdate(p, {
    val ks = modelsAt(p)
    try
      val (result, deep, model) = ModelCorrectnessTargets.check(p.target, p.site)
      if model.record.before.isEmpty || deep.record.before.isEmpty then
        ProbeOutcome(p, Status.NotReached, Set(), Set(), Seq(), Seq(), Seq(),
          if model.record.before.isEmpty then "the analysis with the models does not reach the probe" else "the deep analysis does not reach the probe")
      else
        val same = ks.filter(deep.record.models.contains)
        val tested = ks.filter(model.record.models.contains) -- same
        val all = result.inputViolations ++ result.violations
        // the justifications of the models of the probe (also of a model that the analysis applied at the probe, but
        // that the record of the probe does not have, e.g., a summary of a leaf class)
        val justifications = (ks ++ tested).toSeq.flatMap(k => justified.getOrElse(k, Seq()))
        val (excused, violations) = all.partition(v => justifications.exists(j => v.toString.contains(j.finding)))
        ProbeOutcome(p, if violations.isEmpty then Status.Ok else Status.Violation, tested, same, violations,
          excused.map(v => v -> justifications.find(j => v.toString.contains(j.finding)).get), result.inconclusive, result.summary)
    catch case t: Throwable => ProbeOutcome(p, Status.Failed, Set(), Set(), Seq(), Seq(), Seq(), t.toString)
  })

  // The reviewed differences of the deep analysis per model (the key of the operation or of the summary rule): a
  // violation at a probe that tests the model is justified if its text contains the finding. The coverage test fails
  // if a justification justifies no violation.
  val justified: Map[String, Seq[Justified]] = Map(
    // the deep analysis does not run the tasks of a ThreadPoolExecutor (the model of Thread.start only calls run methods
    // of the program, and the worker is an object of the JDK), so the FutureTask stays NEW, and it does not decide the
    // state that the loop of FutureTask.awaitDone reads
    "java/util/concurrent/Future.get()Ljava/lang/Object;" -> Seq(Justified("ExecutionException(explicit at FutureTask.report",
      "the task does not throw, so the future does not complete exceptionally; the deep analysis does not run the task " +
        "and does not decide the state of the FutureTask")),
    "java/util/concurrent/Future.get(JLjava/util/concurrent/TimeUnit;)Ljava/lang/Object;" -> Seq(Justified("ExecutionException(explicit at FutureTask.report",
      "the task does not throw, so the future does not complete exceptionally; the deep analysis does not run the task " +
        "and does not decide the state of the FutureTask")),
    "java/util/Map.clone()Ljava/lang/Object;" -> Seq(Justified("result, contents of java.util.TreeMap: the deep analysis gives TreeMap@",
      "TreeMap.clone copies the fields of the map (Object.clone) and then sets its cached views (entrySet, navigableKeySet, " +
        "descendingMap) to null: the weak updates of the deep analysis keep the views of the original map, which reach it")),
    "java/util/Map.compute(Ljava/lang/Object;Ljava/util/function/BiFunction;)Ljava/lang/Object;" -> Seq(
      Justified("result: the deep analysis gives JDKModelTargets$Item@lambda$mapComputeIfPresentCompute$15:15",
        "the map (a ConcurrentHashMap) is empty: the deep analysis reads the bins of its table with Unsafe " +
          "(ConcurrentHashMap.tabAt), whose model gives any value, so it calls the function with a present value")),
    "java/util/Map.computeIfPresent(Ljava/lang/Object;Ljava/util/function/BiFunction;)Ljava/lang/Object;" -> Seq(
      Justified("result: the deep analysis gives JDKModelTargets$Item@lambda$mapComputeIfPresentCompute$14:0",
        "the map (a ConcurrentHashMap) is empty, the key is absent: the deep analysis reads the bins of its table with " +
          "Unsafe (ConcurrentHashMap.tabAt), whose model gives any value, so it calls the function with a present value"),
      Justified("IllegalStateException(explicit at ConcurrentHashMap.computeIfPresent",
        "the map is empty, the function is not called (and cannot cause a \"Recursive update\"): see the result"),
      Justified("callbacks: the deep analysis calls JDKModelTargets$mapComputeIfPresentCompute()I:19$Lambda.apply",
        "the map is empty, the function is not called: see the result")),
    "java/util/Map.of(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/util/Map;" -> Seq(
      Justified("callbacks: the deep analysis calls JDKModelTargets$Item.hashCode()I",
        "the keys are strings, the values are Items: MapN keeps the keys and values in one array (table), whose elements " +
          "the deep analysis does not distinguish, so it hashes the values as keys"),
      Justified("callbacks: the deep analysis calls JDKModelTargets$Item.equals(Ljava/lang/Object;)Z",
        "MapN keeps the keys and values in one array: see hashCode")),
    "summary LibrarySummaries.scala:513" -> Seq(Justified("NullPointerException(check at String.join:6)",
      "the argument is List.of(\"x\", \"y\", \"z\"): the deep analysis of List.of (ImmutableCollections.listFromTrustedArray) " +
        "does not decide the switch on the length of the array and returns ImmutableCollections.EMPTY_LIST on one path, " +
        "a static field of the JDK whose static initializer it does not run")),
    "summary LibrarySummaries.scala:651" -> Seq(Justified("IllegalArgumentException(explicit at System.checkKey",
      "File.toPath reads system properties with constant, non-empty keys: the deep analysis abstracts the strings")),
    "summary LibrarySummaries.scala:546" -> Seq(Justified("IllegalArgumentException(explicit at System.checkKey",
      "the key is a non-empty string constant: the summary decides the empty key by the string, the deep analysis " +
        "abstracts the strings")),
    "summary LibrarySummaries.scala:548" -> Seq(Justified("IllegalArgumentException(explicit at System.checkKey",
      "the key is a non-empty string constant: the summary decides the empty key by the string, the deep analysis " +
        "abstracts the strings")),
    "java/util/Map.<init>(Ljava/lang/Class;)V" -> Seq(Justified("contents of EnumMap@enumMaps:0: the deep analysis gives Class(",
      "EnumMap keeps the class of its keys in a private field (keyType) for the type checks of its keys: the model " +
        "checks the keys by their classes without keeping the class object, which the program cannot read")),
    "java/lang/System.setProperty(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;" -> Seq(
      Justified("IllegalArgumentException(explicit at System.checkKey",
        "the key is a non-empty string constant: the model decides the empty key by the string, the deep analysis " +
          "abstracts the strings")),
    "summary LibrarySummaries.scala:307" -> Seq(Justified("NumberFormatException(explicit at Byte.decode",
      "the string is a valid constant: the summary decides it, the deep analysis abstracts the strings")),
    "summary LibrarySummaries.scala:325" -> Seq(Justified("returns: the deep analysis returns, the model never returns",
      "the string is a constant with an invalid escape sequence: the summary decides it, the deep analysis abstracts " +
        "the strings")),
    "summary LibrarySummaries.scala:567" -> Seq(Justified("IllegalArgumentException(explicit at Thread.setDaemon",
      "setDaemon(false) throws only for a virtual thread: the thread is a platform thread (new Thread), which the deep " +
        "analysis does not know")),
    "java/util/Collection.element()Ljava/lang/Object;" -> Seq(Justified("returns: the deep analysis returns, the model never returns",
      "the deque is empty: the model knows it, the deep analysis reads the free slot of the deque's array, whose null " +
        "may be a default value (the test of the element does not decide)")),
    "java/util/Stack.pop()Ljava/lang/Object;" -> Seq(Justified("returns: the deep analysis returns, the model never returns",
      "the stack is empty: the model knows it, the deep analysis abstracts the size by a unit value")),
    "java/io/PrintStream.println([C)V" -> Seq(Justified("returns: the deep analysis returns, the model never returns",
      "the array is null, println(char[]) dereferences it: the model knows it, the deep analysis of the stream " +
        "(System.out, a static field that it does not initialize) does not reach the dereference on every path")),
    "java/lang/ClassLoader.loadClass(Ljava/lang/String;)Ljava/lang/Class;" -> Seq(
      Justified("ClassNotFoundException(explicit at ClassLoader.findClass",
        "the loader of the program overrides findClass: the deep analysis does not know the class of the loader at the " +
          "JDK's calls of findClass (the parent loaders) and dispatches to ClassLoader.findClass as well")),
    "java/util/Iterator.nextElement()Ljava/lang/Object;" -> Seq(
      Justified("result: the deep analysis gives JDKModelTargets$Item@hashtableKeysElements:17",
        "Hashtable.Enumerator returns the key, the value or the entry by its int field type, which the deep analysis " +
          "abstracts by a unit value"),
      Justified("result: the deep analysis gives Hashtable$Entry",
        "Hashtable.Enumerator returns the key, the value or the entry by its int field type: see the key")),
  )

  // the models that no probe tests, with the reason (besides the models of notDeep and the native methods)
  val untested: Map[String, String] =
    because("EnumSet and EnumMap get the constants of the enum from the VM (SharedSecrets.getJavaLangAccess(), a static " +
        "field of the JDK that the deep analysis does not initialize): the deep analysis does not return from their " +
        "construction, and does not reach the probes after it")(
      "java/util/EnumSet.noneOf(Ljava/lang/Class;)Ljava/util/EnumSet;",
      "java/util/EnumSet.of(Ljava/lang/Enum;)Ljava/util/EnumSet;",
      "java/util/EnumSet.of(Ljava/lang/Enum;Ljava/lang/Enum;)Ljava/util/EnumSet;",
      "java/util/EnumSet.of(Ljava/lang/Enum;Ljava/lang/Enum;Ljava/lang/Enum;Ljava/lang/Enum;)Ljava/util/EnumSet;",
      "java/util/EnumSet.of(Ljava/lang/Enum;Ljava/lang/Enum;Ljava/lang/Enum;Ljava/lang/Enum;Ljava/lang/Enum;)Ljava/util/EnumSet;",
      "java/util/EnumSet.of(Ljava/lang/Enum;[Ljava/lang/Enum;)Ljava/util/EnumSet;",
      "java/util/EnumSet.range(Ljava/lang/Enum;Ljava/lang/Enum;)Ljava/util/EnumSet;",
      "java/util/EnumSet.copyOf(Ljava/util/Collection;)Ljava/util/EnumSet;",
      "java/util/EnumSet.copyOf(Ljava/util/EnumSet;)Ljava/util/EnumSet;",
      "java/util/Map.<init>(Ljava/util/EnumMap;)V",
      "java/util/Map.put(Ljava/lang/Enum;Ljava/lang/Object;)Ljava/lang/Object;",
      "java/util/Collection.containsAll(Ljava/util/Collection;)Z") ++
    because("the providers of DriverManager and ServiceLoader are found in the files of the class path (META-INF/services), " +
        "which the deep analysis reads with the JDK's decoders of charsets: it does not finish within 30 s")(
      "java/sql/DriverManager.registerDriver(Ljava/sql/Driver;)V",
      "java/sql/DriverManager.registerDriver(Ljava/sql/Driver;Ljava/sql/DriverAction;)V",
      "java/sql/DriverManager.deregisterDriver(Ljava/sql/Driver;)V",
      "java/sql/DriverManager.getConnection(Ljava/lang/String;)Ljava/sql/Connection;",
      "java/sql/DriverManager.getConnection(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/sql/Connection;",
      "java/sql/DriverManager.getConnection(Ljava/lang/String;Ljava/util/Properties;)Ljava/sql/Connection;",
      "java/sql/DriverManager.getDriver(Ljava/lang/String;)Ljava/sql/Driver;",
      "java/sql/DriverManager.getDrivers()Ljava/util/Enumeration;",
      "java/util/ServiceLoader.load(Ljava/lang/Class;)Ljava/util/ServiceLoader;",
      "java/util/ServiceLoader.load(Ljava/lang/Class;Ljava/lang/ClassLoader;)Ljava/util/ServiceLoader;",
      "java/util/ServiceLoader.iterator()Ljava/util/Iterator;",
      "java/util/ServiceLoader.reload()V") ++
    because("formatting and printing with a PrintWriter or PrintStream runs the JDK's locale data and charset encoders: " +
        "the deep analysis does not finish within 30 s")(
      "summary LibrarySummaries.scala:498",
      "summary LibrarySummaries.scala:500",
      "summary LibrarySummaries.scala:665",
      "summary LibrarySummaries.scala:666",
      "summary LibrarySummaries.scala:667",
      "summary LibrarySummaries.scala:668",
      "summary LibrarySummaries.scala:670",
      "summary LibrarySummaries.scala:672",
      "java/io/PrintStream.println(Ljava/lang/String;)V") ++
    because("the regular expressions of the JDK compile the pattern with the Unicode properties of its character classes: " +
        "the deep analysis does not finish within 30 s")(
      "summary LibrarySummaries.scala:516") ++
    because("Runtime.exec starts a process (ProcessBuilder, the streams of the process): the deep analysis does not finish " +
        "within 30 s")(
      "summary LibrarySummaries.scala:334") ++
    because("the probes come after the reading of a resource of the class path (URL.openStream, Properties.load), from " +
        "which the deep analysis does not return")(
      "java/lang/ClassLoader.getResource(Ljava/lang/String;)Ljava/net/URL;",
      "java/lang/ClassLoader.getSystemResource(Ljava/lang/String;)Ljava/net/URL;")

  private def because(reason: String)(keys: String*): Map[String, String] = keys.map(_ -> reason).toMap

  // the native methods have no bytecode: the deep analysis applies their models as well
  def isNative(key: String): Boolean =
    val paren = key.indexOf('(')
    val dot = key.lastIndexOf('.', paren)
    paren > 0 && dot > 0 && project.classFile(ClassType(key.take(dot))).exists(cf =>
      cf.findMethod(key.substring(dot + 1, paren), org.opalj.br.MethodDescriptor(key.drop(paren))).exists(_.isNative))

class ModelCorrectnessCoverageTest extends AnyFunSuite:
  import ModelCorrectnessCoverage.*

  private def show(o: ProbeOutcome): Unit =
    info(s"models: ${o.tested.toSeq.sorted.mkString(", ")}")
    if o.same.nonEmpty then info(s"applied by the deep analysis as well: ${o.same.toSeq.sorted.mkString(", ")}")
    info(o.detail)
    o.justified.foreach((f, j) => info(s"justified: $f (${j.reason})"))
    if o.inconclusive.nonEmpty then info(s"${o.inconclusive.size} inconclusive comparisons")

  for p <- plan do
    test(s"the models are correct at ${p.name}"):
      val o = outcome(p)
      show(o)
      assert(o.status != Status.Violation, "\n  " + o.violations.mkString("\n  "))

  test("every model of the analysis is tested by a probe"):
    val out = sys.props.get("report").map(java.io.PrintWriter(_))
    val tested = mutable.Set[String]()
    def record(o: ProbeOutcome): Unit =
      if o.status == Status.Ok then tested ++= o.tested
      out.foreach: w =>
        w.println(s"${o.status}\t${o.probe.name}\t${(if o.status == Status.Ok || o.status == Status.Violation then o.tested ++ o.same else modelsAt(o.probe)).toSeq.sorted.mkString(",")}\tsame=${o.same.toSeq.sorted.mkString(",")}\t${o.violations.size}\t${o.violations.take(4).mkString(" || ").replace('\n', ' ')}\t${o.detail.take(300).replace('\n', ' ')}")
        w.flush()
    plan.foreach(p => record(outcome(p)))
    // the models whose probe of the plan does not test them: the next probes
    val fallbackViolations = mutable.ArrayBuffer[ProbeOutcome]()
    for round <- 1 until attempts do
      for (k, ps) <- discovered.toSeq.sortBy(_._1) if !tested.contains(k) && notDeepReason(k).isEmpty && !isNative(k) do
        ps.filterNot(outcomes.contains).headOption.foreach: p =>
          val o = outcome(p)
          record(o)
          if o.status == Status.Violation then fallbackViolations += o
    val models = discovered.keySet
    // the models that the deep analysis applies as well where the analysis with the models applies them (the models of
    // the leaf classes, ProbeAnalysis.isLeaf, at the JDK's calls of their methods, and of native methods): the deep
    // analysis cannot test them, they are tested against the concrete interpreter (JDKModelsTest, LibrarySummariesTest)
    val appliedByDeep = (models -- tested).filter(k => outcomes.values.exists(o => o.status == Status.Ok && o.same.contains(k)))
    val excluded = models.filter(k => notDeepReason(k).isDefined || isNative(k) || appliedByDeep.contains(k) || untested.contains(k))
    val uncovered = (models -- tested -- excluded).toSeq.sorted
    def tried(k: String): String =
      outcomes.values.filter(o => modelsAt(o.probe).contains(k)).map(o => s"${o.probe.name}: ${o.status}" +
        (if o.status == Status.Failed || o.status == Status.NotReached then s" (${o.detail.take(160)})" else "")).mkString("; ")
    info(s"${models.size} models applied by the analysis on the targets: ${tested.size} tested, " +
      s"${models.count(notDeepReason(_).isDefined)} not analyzable deeply (notDeep), " +
      s"${models.count(k => notDeepReason(k).isEmpty && isNative(k))} native, ${appliedByDeep.size} applied by the deep " +
      s"analysis as well, ${untested.size} listed as untested, ${uncovered.size} not tested")
    out.foreach: w =>
      uncovered.foreach(k => w.println(s"Uncovered\t$k\t${tried(k)}"))
      w.close()
    val usedJustifications = outcomes.values.flatMap(_.justified.map(_._2)).toSet
    val stale = justified.toSeq.flatMap((k, js) => js.filterNot(usedJustifications.contains).map(j => s"$k: ${j.finding}")) ++
      untested.keys.filter(k => tested.contains(k) || !models.contains(k)).map(k => s"$k (listed as untested)") ++
      infeasibleThrows.groupBy(_._3).collect { case (reason, entries) if !entries.exists(usedInfeasibleThrows.contains) =>
        s"${entries.map((e, m, _) => s"$e at $m").mkString(", ")} (infeasibleThrows: $reason)" }
    val problems =
      Option.when(fallbackViolations.nonEmpty)("violations at further probes:\n  " +
        fallbackViolations.map(o => s"${o.probe.name}: ${o.violations.mkString("; ")}").mkString("\n  ")) ++
      Option.when(stale.nonEmpty)(s"stale entries of justified, untested or infeasibleThrows:\n  ${stale.mkString("\n  ")}") ++
      Option.when(uncovered.nonEmpty)(s"${uncovered.size} models are not tested by any probe:\n  " +
        uncovered.map(k => s"$k [${tried(k)}]").mkString("\n  "))
    assert(problems.isEmpty, problems.mkString("\n"))
