package sturdy.language.bytecode

import org.opalj.br.analyses.Project
import org.opalj.br.analyses.Project.JavaClassFileReader
import org.opalj.br.{ClassFile, ClassType, Method, MethodDescriptor}
import org.opalj.br.instructions.{INVOKESTATIC, Instruction, MethodInvocationInstruction}
import sturdy.data.JOptionC
import sturdy.effect.SturdyThrowable
import sturdy.effect.except.AbstractSturdyException
import sturdy.language.bytecode.abstractions.Site
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.generic.FixIn

import java.io.{File, PrintWriter}
import java.net.URL
import java.nio.file.{Files, Paths}
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

// Call graphs of the constant analysis for the projects of the Qualitas corpus in src/test/resources/qualitas
// (see QUALITAS_CALLGRAPHS.md). For each project, Entrypoint.main is analyzed with an unknown argument array, and
// every invocation of a method by the analysis (GenericInterpreter.invoke, including the static initializers it
// runs and the library methods it resolves) is recorded as an edge (caller, pc of the call site, callee).
//
// All classes of the jars of the class path of the project (the project and its dependencies) are analyzed. The JDK of
// the conf file (java 8: rt.jar, otherwise the jmods of the java.* modules) is library code, which the analysis does
// not analyze: it uses the models of AbstractJDKModels and the summaries of LibrarySummaries. With CG_APP_ONLY=1, only the
// classes of the application package of the project (compare_package of the conf file) and of the default package
// (Entrypoint and the drivers of the benchmarks) are analyzed, and the other jars are library code as well. The call
// graphs are compared on the compare_package in both cases.
//
// Usage: Test/runMain sturdy.language.bytecode.QualitasCallGraphs <out-dir> <project>...
// Environment: CG_TIMEOUT (seconds per project, default 600), CG_APP_ONLY, JDK8_HOME, JDK25_HOME, and CG_TRACE: a part
// of the names of methods (as in the .tsv files, e.g. "Tool: org.antlr.v4.tool.ast.GrammarRootAST parse("), whose
// evaluated instructions are printed to stderr with the top of the operand stack. CG_PROFILE (any value): print the
// counters of sturdy.util.Profiler (fixpoint pushes, pops, cache reads, restarts, ...) after each project.
object QualitasCallGraphs:
  val root: File = File("./sturdy-jvm-bytecode/src/test/resources/qualitas")
  val timeoutSeconds: Int = sys.env.get("CG_TIMEOUT").map(_.toInt).getOrElse(600)

  case class Conf(name: String, main: String, appPackage: scala.util.matching.Regex, java: Int, cp: Seq[String])

  // the conf files are flat JSON objects, the fields are extracted with regular expressions
  def readConf(project: String): Conf =
    val text = Files.readString(File(root, s"$project/$project.conf").toPath)
    def str(key: String) = s""""$key"\\s*:\\s*"((?:[^"\\\\]|\\\\.)*)"""".r.findFirstMatchIn(text).map(_.group(1).replace("\\\\", "\\"))
      .getOrElse(sys.error(s"$key missing in $project.conf"))
    val java = """"java"\s*:\s*(\d+)""".r.findFirstMatchIn(text).map(_.group(1).toInt).getOrElse(8)
    // the paths are absolute in the container of the ground truth, where the repository is at /repo
    val cp = """"path"\s*:\s*"([^"]*)"""".r.findAllMatchIn(text).map(_.group(1).stripPrefix("/repo/")).toSeq
    Conf(str("name"), str("main"), str("compare_package").r, java, cp)

  def jdkHome(java: Int): File =
    if java <= 8 then File(sys.env.getOrElse("JDK8_HOME", "/usr/lib/jvm/java-8-openjdk-amd64"))
    else File(sys.env.getOrElse("JDK25_HOME", "/usr/lib/jvm/java-25-openjdk-amd64"))

  private val jdkCache = mutable.HashMap[Int, Seq[(ClassFile, URL)]]()

  def jdkClassFiles(java: Int): Seq[(ClassFile, URL)] = jdkCache.getOrElseUpdate(java, {
    val home = jdkHome(java)
    val files =
      if java <= 8 then Seq("rt.jar", "jce.jar", "jsse.jar", "charsets.jar").map(j => File(home, s"jre/lib/$j")).filter(_.exists)
      else Option(File(home, "jmods").listFiles()).toSeq.flatten.filter(f => f.getName.startsWith("java.") && f.getName.endsWith(".jmod")).sortBy(_.getName)
    if files.isEmpty then sys.error(s"no class files of the JDK $java in $home")
    files.flatMap(f => JavaClassFileReader().ClassFiles(f))
  })

  // the classes of the application package and the classes of the default package (Entrypoint and the drivers of
  // the benchmarks, e.g., the *TestDirectRunner classes of commons-collections, and top-level classes such as javacc)
  def isApplicationClass(conf: Conf, cf: ClassFile): Boolean =
    val name = cf.thisType.toJava
    conf.appPackage.matches(name) || (!name.contains('.') && name != "module-info")

  val appOnly: Boolean = sys.env.get("CG_APP_ONLY").contains("1")

  // as on the JVM, classes of the JDK take precedence, then the jars in class path order
  def loadProject(conf: Conf): Project[URL] =
    val jdk = jdkClassFiles(conf.java)
    val jdkTypes = jdk.iterator.map(_._1.thisType).toSet
    val repo = File(root, s"${conf.name}/repo")
    val jars = (("entrypoint.jar") +: conf.cp).distinct.map(File(repo, _))
    jars.filterNot(_.exists).foreach(j => sys.error(s"missing jar $j"))
    val seen = mutable.HashSet[ClassType]()
    val classes = jars.flatMap(j => JavaClassFileReader().ClassFiles(j)).filter: (cf, _) =>
      !jdkTypes.contains(cf.thisType) && seen.add(cf.thisType)
    val (app, lib) = classes.partition((cf, _) => !appOnly || isApplicationClass(conf, cf))
    Project(app, lib ++ jdk, true, Iterable.empty, (_, _) => ())

  type Edge = (Method, Int, Method)

  // records the invocations of the analysis. With Opts.cacheAcrossRounds, the final round does not recompute the
  // reused cache entries, so the edges are recorded per computation of a fixpoint node and joined per cache entry;
  // the edges of removed cache entries are removed (as the abstract states in RecordingAnalysis).
  class CallGraphAnalysis(proj: Project[URL], initStore: Map[abstractions.Addr, AbstractInterpreter.Value] = Map())
    extends AbstractInterpreter.Instance(proj, initStore, globalHeap = true):
    private val logging = sturdy.util.Opts.cacheAcrossRounds
    private val logs = mutable.HashMap[(FixIn, Any), mutable.HashSet[Edge]]()
    val edges: mutable.HashSet[Edge] = mutable.HashSet()
    // all edges recorded in any round (the call graph of an analysis that does not complete)
    val allEdges: mutable.HashSet[Edge] = mutable.HashSet()
    private var current: mutable.HashSet[Edge] = edges
    var round = 0
    // how the analysis of main ended (in the last round)
    var outcome = ""

    // with CG_PROFILE: the evaluated instructions, in all rounds and in the current one, and the start of the round
    private val profiling = System.getenv("CG_PROFILE") != null
    var evaluated = 0L
    private var roundEvaluated = 0L
    private var roundStart = System.nanoTime()
    def reportRound(): Unit = if profiling && round > 0 && roundStart >= 0 then
      val distinct = visited.valuesIterator.map(_.size.toLong).sum
      System.err.println(s"PROFILE round $round: ${(System.nanoTime() - roundStart) / 1000000} ms, $roundEvaluated instructions evaluated, $distinct distinct instructions so far, $roundDirtyCause")

    override def roundStarted(r: Int): Unit =
      reportRound()
      round = r
      roundEvaluated = 0
      roundStart = System.nanoTime()

    // diagnostics for timeouts: how often the analysis enters each method (over all rounds), and the stack of the
    // methods it is analyzing (sampled by analyze)
    val entries = mutable.HashMap[Method, Int]()
    @volatile var methodStack: List[Method] = Nil

    override def enterMethod_open(pc: Int, mth: Method)(using Fixed): Unit =
      entries(mth) = entries.getOrElse(mth, 0) + 1
      methodStack = mth :: methodStack
      try enterMethod_open0(pc, mth)
      finally methodStack = methodStack.drop(1)

    private def enterMethod_open0(pc: Int, mth: Method)(using Fixed): Unit =
      if !logging then super.enterMethod_open(pc, mth)
      else
        val dom = FixIn.Jump(pc, mth)
        val key = (dom, effectStack.getInState(dom))
        val saved = current
        current = mutable.HashSet()
        try super.enterMethod_open(pc, mth)
        finally
          val log = current
          current = saved
          logs.getOrElseUpdate(key, mutable.HashSet()) ++= log

    override protected def cacheEntryRemoved(dom: FixIn, in: Any): Unit =
      if logging then logs.remove((dom, in))

    override def roundsFinished(): Unit =
      reportRound()
      roundStart = -1
      logs.valuesIterator.foreach(edges ++= _)

    // diagnostics for the false negatives (all rounds): the instructions the analysis evaluated, and at invoke
    // instructions with a receiver what the analysis knows about it (see Receiver)
    val visited = mutable.HashMap[Method, mutable.BitSet]()
    private val traceMethod = Option(System.getenv("CG_TRACE")).filter(_.nonEmpty).orNull
    val receivers = mutable.HashMap[(Method, Int), Receiver]()

    override def eval(inst: Instruction, mth: Method, pc: Int)(using Fixed): Unit =
      if mth != null then
        if profiling then { evaluated += 1; roundEvaluated += 1 }
        visited.getOrElseUpdate(mth, mutable.BitSet()) += pc
        if traceMethod != null && show(mth).contains(traceMethod) then
          inst match
            case g: org.opalj.br.instructions.GETFIELD => stack.peekN(1) match
              case JOptionC.Some(Seq(AbstractInterpreter.Value.ReferenceValue(ref))) =>
                for o <- ref.objects; (f, a) <- o.fields if f.name == g.name do
                  System.err.println(s"TRACE-FIELD $pc ${o} $f -> $a = ${store.read(a).toString.take(400)}")
              case _ => ()
            case _ => ()
          System.err.println(s"TRACE ${mth.toJava} $pc $inst stack=${stack.peekN(2) match { case JOptionC.Some(vs) => vs.map(_.toString.take(600)).mkString(" | "); case _ => stack.peekN(1) match { case JOptionC.Some(vs) => vs.map(_.toString.take(1500)).mkString; case _ => "?" } }}")
        inst match
          case i: MethodInvocationInstruction if !i.isInstanceOf[INVOKESTATIC] =>
            val r = receivers.getOrElseUpdate((mth, pc), Receiver(s"${i.declaringClass.toJava}.${i.name}${i.methodDescriptor.toJVMDescriptor}"))
            stack.peekN(i.methodDescriptor.parametersCount + 1) match
              case JOptionC.Some(vs) => vs.last match
                case AbstractInterpreter.Value.ReferenceValue(ref) =>
                  r.unknown ||= ref.unknown
                  r.maybeNull ||= ref.maybeNull
                  r.onlyNull ||= ref.objects.isEmpty && ref.arrays.isEmpty && !ref.unknown
                  r.objects = r.objects max ref.objects.size
                  r.views ||= ref.objects.exists(AbstractInterpreter.isLibraryView)
                case _ => r.unknown = true
              case _ => ()
          case _ => ()
      // an error of the interpreter (e.g., an operation that is not implemented for a value) names the instruction
      try super.eval(inst, mth, pc)
      catch case e: (NotImplementedError | IllegalArgumentException | IllegalStateException | UnsupportedOperationException) =>
        val top = stack.peekN(2) match
          case JOptionC.Some(vs) => vs.map(_.toString.take(300)).mkString(" | ")
          case _ => "?"
        System.err.println(s"CRASH-AT ${if mth == null then "?" else show(mth)} $pc $inst stack=$top")
        throw e

    override def invoke(mth: Method, args: Seq[AbstractInterpreter.Value])(using site: Site)(using Fixed): AbstractInterpreter.Value =
      site match
        case Site.Instruction(caller, pc) if caller != null =>
          val e = (caller, pc, mth)
          current += e
          allEdges += e
        case _ => ()
      super.invoke(mth, args)

  // the receivers that an invoke instruction saw: unknown (not analyzed objects), possibly null, only null, the
  // maximum number of abstract objects, and views of library models
  class Receiver(val declared: String, var unknown: Boolean = false, var maybeNull: Boolean = false,
                 var onlyNull: Boolean = false, var objects: Int = 0, var views: Boolean = false)

  enum Status:
    case Completed(rounds: Int)
    case Timeout(round: Int)
    case Crashed(reason: String)

  val stackSamples = mutable.ArrayBuffer[String]()

  def analyze(proj: Project[URL], main: Method,
              mk: (Project[URL], Map[abstractions.Addr, AbstractInterpreter.Value]) => CallGraphAnalysis = CallGraphAnalysis(_, _)): (Status, Option[CallGraphAnalysis], Long) =
    stackSamples.clear()
    val start = System.nanoTime()
    @volatile var last: CallGraphAnalysis = null
    def run(interp: CallGraphAnalysis): Unit =
      given Site = Site.External
      // an argument array of unknown length with unknown (non-null) strings
      val args = interp.createArray(AbstractInterpreter.Value.Int32(AbstractInterpreter.topI32), ClassType.String)
      args match
        case AbstractInterpreter.Value.ReferenceValue(r) => r.arrays.foreach(a =>
          interp.store.write(a.elements, AbstractInterpreter.Value.ReferenceValue(AbstractInterpreter.topRef.copy(maybeNull = false))))
        case _ => ()
      interp.stack.push(args)
      val failures = interp.failure.asInstanceOf[sturdy.effect.failure.CollectedFailures[?]]
      val r = failures.fallible:
        try Some(interp.invokeExternal(main)) catch case AbstractSturdyException => None
      val thrown = interp.except.getState.toOption.toSeq.flatMap(_.collect:
        case (abstractions.ExceptionTarget.Throw(_), state) => state.value)
      interp.outcome = (r match
        case sturdy.effect.failure.AFallible.Unfailing(r) => s"returns ${r.isDefined}"
        case sturdy.effect.failure.AFallible.MaybeFailing(r, msgs) => s"returns ${r.isDefined}, may fail: ${msgs.set.map(_._2).take(5).mkString("; ")}"
        case sturdy.effect.failure.AFallible.Failing(msgs) => s"fails: ${msgs.set.map(_._2).take(5).mkString("; ")}"
        case sturdy.effect.failure.AFallible.Diverging(recur) => s"diverges") +
        (if thrown.nonEmpty then s", throws ${thrown.mkString(", ").take(300)}" else "")
    @volatile var result: Option[Status] = None
    val thread = Thread(null, () => result = Some(
      try
        val rounds = AbstractInterpreter.inRounds(heap => { last = mk(proj, heap); last })(run)
        Status.Completed(rounds.rounds)
      catch
        case _: InterruptedException => Status.Timeout(Option(last).map(_.round).getOrElse(0))
        case t: Throwable => Status.Crashed(s"$t ${t.getStackTrace.take(8).mkString(" <- ")}".take(1500))
    ), "callgraph", 1L << 30)
    thread.start()
    // samples of the stack of analyzed methods (every 10 s)
    val deadline = System.nanoTime() + timeoutSeconds * 1000000000L
    while thread.isAlive && System.nanoTime() < deadline do
      thread.join(math.max(1L, math.min(10000L, (deadline - System.nanoTime()) / 1000000)))
      if thread.isAlive && last != null then
        val st = last.methodStack
        stackSamples += s"${(System.nanoTime() - start) / 1000000000}s round ${last.round} depth ${st.size}: " +
          st.take(25).map(show).mkString(" <- ")
        // CG_FRAMES=<file>: the active frames of the fixpoint with their in-states (diagnostics of recursion)
        sys.env.get("CG_FRAMES").foreach { file =>
          val frames = try last.fixpointFrames catch case _: Throwable => Seq()
          val w = java.io.PrintWriter(java.io.FileWriter(file, true))
          try
            w.println(s"# ${(System.nanoTime() - start) / 1000000000}s depth ${frames.size}")
            frames.foreach { (dom, in) =>
              val d = dom match
                case FixIn.Jump(pc, m) => s"${show(m)} @$pc"
                case d => d.toString
              w.println(s"$d\t${String.valueOf(in).take(4000)}")
            }
          finally w.close()
        }
    if thread.isAlive then
      thread.interrupt()
      thread.join(60000)
    val millis = (System.nanoTime() - start) / 1000000
    val status = result match
      case Some(Status.Crashed(r)) if thread.isInterrupted || millis >= timeoutSeconds * 1000L => Status.Timeout(Option(last).map(_.round).getOrElse(0))
      case Some(s) => s
      case None => Status.Timeout(Option(last).map(_.round).getOrElse(0))
    (status, Option(last), millis)

  // the method in the notation of the ground truths: "pkg.Class: ret name(param,...)"
  def show(m: Method): String =
    s"${m.classFile.thisType.toJava}: ${m.returnType.toJava} ${m.name}(${m.parameterTypes.map(_.toJava).mkString(",")})"

  def main(argv: Array[String]): Unit =
    val out = File(argv.head)
    out.mkdirs()
    val projects = if argv.length > 1 then argv.tail.toSeq else root.listFiles().filter(_.isDirectory).map(_.getName).sorted.toSeq
    for p <- projects do
      val conf = readConf(p)
      println(s"[$p] loading (java ${conf.java})")
      val t0 = System.nanoTime()
      val proj = loadProject(conf)
      val appClasses = proj.allProjectClassFiles.size
      println(s"[$p] ${appClasses} application classes, ${proj.allLibraryClassFiles.size} library classes, loaded in ${(System.nanoTime() - t0) / 1000000} ms")
      val main = proj.classFile(ClassType(conf.main.replace('.', '/'))).flatMap(_.findMethod("main", MethodDescriptor("([Ljava/lang/String;)V")))
        .getOrElse(sys.error(s"no main method in ${conf.main}"))
      // only the edges and the outcome outlive the analysis (its state may fill the heap)
      val (status, millis, outcome, edges, visited, receivers) =
        val (status, interp, millis) = analyze(proj, main)
        val edges = interp.map(i => status match
          case Status.Completed(_) => i.edges
          case _ => i.allEdges).getOrElse(mutable.HashSet()).toArray
        val visited = interp.toSeq.flatMap(_.visited.toSeq.map((m, pcs) => (show(m), pcs.mkString(","))))
        val receivers = interp.toSeq.flatMap(_.receivers.toSeq.map { case ((m, pc), r) =>
          Seq(show(m), pc, r.declared, r.unknown, r.maybeNull, r.onlyNull, r.objects, r.views).mkString("\t") })
        val entries = interp.toSeq.flatMap(_.entries.toSeq.sortBy(-_._2).take(300).map((m, n) => s"$n\t${show(m)}"))
        val ew = PrintWriter(File(out, s"$p.entries.tsv"))
        try
          entries.foreach(ew.println)
          ew.println("# stack samples")
          stackSamples.foreach(ew.println)
        finally ew.close()
        interp.foreach { i => i.reportRound(); if System.getenv("CG_PROFILE") != null then println(s"[$p] profile evaluated\t${i.evaluated}") }
        (status, millis, interp.map(_.outcome).getOrElse(""), edges, visited, receivers)
      println(s"[$p] $status after $millis ms: $outcome")
      if System.getenv("CG_PROFILE") != null then
        for (k, v) <- sturdy.util.Profiler.getAllData.toSeq.sortBy(_._1) do println(s"[$p] profile $k\t$v")
      val w = PrintWriter(File(out, s"$p.edges.tsv"))
      try
        // the fourth column marks abstract callees (calls on the views of library models resolve to the method of the
        // interface, see AbstractInterpreter.AbstractObjectOps.invokeMethod)
        for (caller, pc, callee, abs) <- edges.toSeq.map(e => (show(e._1), e._2, show(e._3), e._3.isAbstract)).distinct.sorted do
          w.println(s"$caller\t$pc\t$callee\t${if abs then "abstract" else ""}")
      finally w.close()
      val vw = PrintWriter(File(out, s"$p.visited.tsv"))
      try for (m, pcs) <- visited.sorted do vw.println(s"$m\t$pcs")
      finally vw.close()
      val rw = PrintWriter(File(out, s"$p.receivers.tsv"))
      try
        rw.println("caller\tpc\tdeclared\tunknown\tmaybeNull\tonlyNull\tobjects\tviews")
        receivers.sorted.foreach(rw.println)
      finally rw.close()
      val pw = PrintWriter(File(out, s"$p.meta.tsv"))
      try
        pw.println(s"status\t$status")
        pw.println(s"millis\t$millis")
        pw.println(s"outcome\t$outcome")
        pw.println(s"edges\t${edges.length}")
      finally pw.close()
      println(s"[$p] ${edges.length} edges")
