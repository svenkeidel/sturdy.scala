package sturdy.language.bytecode

import org.opalj.br.analyses.Project
import org.opalj.br.{ClassFile, ClassType, Method}
import org.opalj.br.instructions.{INVOKESTATIC, Instruction, MethodInvocationInstruction}
import sturdy.data.JOptionC
import sturdy.language.bytecode.abstractions.Site
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.callgraph.{CallGraphAnalysis as CG, JcgCallGraph}
import sturdy.language.bytecode.generic.FixIn

import java.io.{File, OutputStreamWriter, PrintWriter}
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}
import java.util.zip.GZIPOutputStream
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

// Call graphs of the constant analysis for the projects of the Qualitas corpus in src/test/resources/qualitas
// (see QualitasCallGraphs.md). For each project, Entrypoint.main is analyzed with an unknown argument array, and
// every invocation of a method by the analysis is recorded as an edge (caller, pc of the call site, callee), see
// callgraph.CallGraphAnalysis. The call graph is written in the CSV format of JCG (callgraph.JcgCallGraph), which
// QualitasPrecisionRecall compares with the dynamic call graph of the project as JCG does.
//
// All classes of the jars of the class path of the project (the project and its dependencies) are analyzed. The JDK of
// the conf file (java 8: rt.jar, jce.jar, jsse.jar and charsets.jar, java 25: rt.jar, see jdkHome) is library code, which the analysis does
// not analyze: it uses the models of AbstractJDKModels and the summaries of LibrarySummaries. With CG_APP_ONLY=1, only the
// classes of the application package of the project (compare_package of the conf file) and of the default package
// (Entrypoint and the drivers of the benchmarks) are analyzed, and the other jars are library code as well. The call
// graphs are compared on the compare_package in both cases.
//
// Usage: Test/runMain sturdy.language.bytecode.QualitasCallGraphs <out-dir> <project>...
// Output in <out-dir>: <project>-callgraph.csv.gz (the call graph, JCG format), <project>.meta.tsv (status), and the
// statistics <project>.rounds.tsv (per round) and <project>.progress.tsv (every 10 s), see
// callgraph.CallGraphAnalysis.RoundStats, and the diagnostics <project>.visited.tsv, <project>.receivers.tsv, <project>.entries.tsv, <project>.unmodeled.tsv (the
// library methods without a model or summary that return unknown objects, with their call sites) and <project>.unknown.tsv
// (the causes that made the contents of collections and maps unknown). With STURDY_UNKNOWN_ORIGINS (see
// AbstractInterpreter.trackOrigins): <project>.receiver-origins.tsv (per call on an unknown receiver, the origins of
// the receiver and the number of call sites), <project>.origin-roots.tsv (the root origins that the receivers of the
// calls on unknown receivers derive from, with the number of call sites) and <project>.origin-graph.tsv (the origins
// and the origins they derive from).
// Environment: CG_TIMEOUT (seconds per project, default 600), CG_APP_ONLY, JDK8_HOME, JDK25_HOME, STURDY_REDUNDANCY
// (=1: <project>.redundancy.tsv, the computations of the fixpoint that repeat an earlier one with the same inputs).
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

  // The JDKs of the Docker image of JCG that recorded the dynamic call graphs, with their line numbers set to pc + 1,
  // as `sbt sturdy_jvm_bytecode/prepareQualitasJdks` installs them (project/QualitasJdks.scala). In the Docker image,
  // JDK8_HOME=$JDK8 and JDK25_HOME=$JDK25 are the same JDKs.
  val jdkDir: File = File("./sturdy-jvm-bytecode/qualitas-jdks")

  def jdkHome(java: Int): File =
    val (variable, default) =
      if java <= 8 then ("JDK8_HOME", File(jdkDir, "jdk8u342-b07"))
      else ("JDK25_HOME", File(jdkDir, "jdk-25.0.3+9"))
    val home = sys.env.get(variable).map(File(_)).getOrElse(default)
    if !home.isDirectory then
      sys.error(s"no JDK $java in $home: run `sbt sturdy_jvm_bytecode/prepareQualitasJdks` or set $variable")
    home

  private val jdkCache = mutable.HashMap[Int, Seq[(ClassFile, URL)]]()

  def jdkClassFiles(java: Int): Seq[(ClassFile, URL)] = jdkCache.getOrElseUpdate(java, {
    val home = jdkHome(java)
    val files = CG.jdkFiles(home)
    if files.isEmpty then sys.error(s"no class files of the JDK $java in $home")
    CG.readClassFiles(files)
  })

  // the classes of the application package and the classes of the default package (Entrypoint and the drivers of
  // the benchmarks, e.g., the *TestDirectRunner classes of commons-collections, and top-level classes such as javacc)
  def isApplicationClass(conf: Conf, cf: ClassFile): Boolean =
    val name = cf.thisType.toJava
    conf.appPackage.matches(name) || (!name.contains('.') && name != "module-info")

  val appOnly: Boolean = sys.env.get("CG_APP_ONLY").contains("1")

  // as on the JVM, classes of the JDK take precedence, then the jars in class path order
  def loadProject(conf: Conf): Project[URL] =
    val repo = File(root, s"${conf.name}/repo")
    val jars = ("entrypoint.jar" +: conf.cp).map(File(repo, _))
    CG.loadProject(jars, jdkClassFiles(conf.java), cf => !appOnly || isApplicationClass(conf, cf))

  type Edge = CG.Edge
  type Status = CG.Status
  val Status = CG.Status

  // the analysis of callgraph.CallGraphAnalysis with diagnostics
  class CallGraphAnalysis(proj: Project[URL], initStore: Map[abstractions.Addr, AbstractInterpreter.Value] = Map())
    extends CG.Instance(proj, initStore):
    // diagnostics for the false negatives (all rounds): the instructions the analysis evaluated, and at invoke
    // instructions with a receiver what the analysis knows about it (see Receiver)
    val visited = mutable.HashMap[Method, mutable.BitSet]()
    private val traceMethod = Option(System.getenv("CG_TRACE")).filter(_.nonEmpty).orNull
    val receivers = mutable.HashMap[(Method, Int), Receiver]()

    override def eval(inst: Instruction, mth: Method, pc: Int)(using Fixed): Unit =
      if mth != null then
        visited.getOrElseUpdate(mth, mutable.BitSet()) += pc
        if traceMethod != null && mth.toJava.contains(traceMethod) then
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
      super.eval(inst, mth, pc)

    // the library methods without a model or summary whose result is an unknown object (a reference type other than
    // String, whose results are computed strings), with the call sites where the analysis called them (all rounds):
    // "resolved" are library methods that a call resolves to (AbstractInterpreter.Instance.unmodeledLibraryMethod), "unknown
    // receiver" are the declared targets of calls on unknown objects that are not summarized
    val unmodeled = mutable.HashMap[(String, String), mutable.HashSet[(Method, Int)]]()

    private def recordUnmodeled(kind: String, site: Site, method: String, returnType: org.opalj.br.Type): Unit =
      if returnType.isReferenceType && returnType != ClassType.String then
        val sites = unmodeled.getOrElseUpdate((kind, method), mutable.HashSet())
        site match
          case Site.Instruction(caller, pc) if caller != null => sites += ((caller, pc))
          case _ => ()

    override protected def unmodeledLibraryCall(site: Site, mth: Method): Unit =
      recordUnmodeled("resolved", site, show(mth), mth.returnType)
      super.unmodeledLibraryCall(site, mth)

    override protected def unknownReceiverCall(site: Site, staticMethod: abstractions.StaticMethodDeclaration): Unit =
      recordUnmodeled("unknown receiver", site,
        s"${staticMethod.declaringClass.toJava}: ${staticMethod.descriptor.returnType.toJava} ${staticMethod.name}(${staticMethod.descriptor.parameterTypes.map(_.toJava).mkString(",")})",
        staticMethod.descriptor.returnType)
      super.unknownReceiverCall(site, staticMethod)

    // the causes that made the contents of collections and maps unknown (AbstractJDKModels.makeUnknown): the number of
    // calls and the containers per cause
    val madeUnknown = mutable.HashMap[String, (Long, mutable.HashSet[AbstractInterpreter.AbstractObject])]()
    override def contentsMadeUnknown(cause: String, containers: Set[AbstractInterpreter.AbstractObject]): Unit =
      val (n, cs) = madeUnknown.getOrElse(cause, (0L, mutable.HashSet()))
      cs ++= containers
      madeUnknown(cause) = (n + 1, cs)

  // the receivers that an invoke instruction saw: unknown (not analyzed objects), possibly null, only null, the
  // maximum number of abstract objects, and views of library models
  class Receiver(val declared: String, var unknown: Boolean = false, var maybeNull: Boolean = false,
                 var onlyNull: Boolean = false, var objects: Int = 0, var views: Boolean = false)

  val stackSamples = mutable.ArrayBuffer[String]()

  def analyze(proj: Project[URL], main: Method,
              mk: (Project[URL], Map[abstractions.Addr, AbstractInterpreter.Value]) => CallGraphAnalysis = CallGraphAnalysis(_, _),
              progress: Option[File] = None): (Status, Option[CallGraphAnalysis], Long) =
    stackSamples.clear()
    // the progress of the analysis every 10 s (written as it runs, so that it survives a crash of the JVM): the
    // statistics of the current round so far (callgraph.CallGraphAnalysis.RoundStats) and the used heap
    val progressWriter = progress.map { f =>
      val w = PrintWriter(java.io.FileWriter(f))
      w.println(s"seconds\t${CG.RoundStats.header}\tused_heap_mb")
      w.flush()
      w
    }
    // samples of the stack of analyzed methods (every 10 s)
    def sample(seconds: Long, interp: CallGraphAnalysis): Unit =
      progressWriter.foreach { w =>
        val rt = Runtime.getRuntime
        val stats = try interp.currentRoundStats.tsv catch case _: Throwable => ""
        w.println(s"$seconds\t$stats\t${(rt.totalMemory() - rt.freeMemory()) / (1 << 20)}")
        w.flush()
      }
      val st = interp.methodStack
      stackSamples += s"${seconds}s round ${interp.round} depth ${st.size}: " + st.take(25).map(show).mkString(" <- ")
      // CG_FRAMES=<file>: the active frames of the fixpoint with their in-states (diagnostics of recursion)
      sys.env.get("CG_FRAMES").foreach { file =>
        val frames = try interp.fixpointFrames catch case _: Throwable => Seq()
        val w = java.io.PrintWriter(java.io.FileWriter(file, true))
        try
          w.println(s"# ${seconds}s depth ${frames.size}")
          frames.foreach { (dom, in) =>
            val d = dom match
              case FixIn.Jump(pc, m, ctx) => s"${show(m)} @$pc${if ctx.isEmpty then "" else ctx.mkString(" [", ", ", "]")}"
              case d => d.toString
            w.println(s"$d\t${String.valueOf(in).take(4000)}")
          }
        finally w.close()
      }
    val r = try CG.analyzeMain(proj, main, timeoutSeconds, mk, sample) finally progressWriter.foreach(_.close())
    (r.status, r.instance, r.millis)

  def show(m: Method): String = CG.show(m)

  // writes the call graph in the CSV format of JCG, gzipped
  def writeCallGraph(file: File, edges: Iterable[Edge]): Int =
    val jcg = JcgCallGraph.toJcg(edges)
    val w = OutputStreamWriter(GZIPOutputStream(Files.newOutputStream(file.toPath)), StandardCharsets.UTF_8)
    try JcgCallGraph.writeCsv(jcg, w) finally w.close()
    jcg.size

  // the origins of the receivers of the calls on unknown receivers and their root causes (AbstractInterpreter.trackOrigins)
  private def writeOrigins(out: File, p: String): Unit =
    import scala.jdk.CollectionConverters.*
    val parents: Map[String, Set[String]] = AbstractInterpreter.originParents.asScala.view.mapValues(_.asScala.toSet).toMap
    val rootCache = mutable.HashMap[String, Set[String]]()
    def roots(o: String): Set[String] = rootCache.getOrElseUpdate(o, {
      val seen = mutable.HashSet[String]()
      val found = mutable.HashSet[String]()
      val todo = mutable.Stack(o)
      while todo.nonEmpty do
        val x = todo.pop()
        if seen.add(x) then
          val ps = parents.getOrElse(x, Set())
          if ps.isEmpty then found += x else ps.foreach(todo.push)
      if found.isEmpty then Set(o) else found.toSet
    })
    // call -> origin -> sites
    val calls = AbstractInterpreter.receiverOrigins.asScala.toSeq.map((c, m) => c -> m.asScala.toSeq.map((o, s) => o -> s.asScala.toSet))
    val rw = PrintWriter(File(out, s"$p.receiver-origins.tsv"))
    try
      rw.println("sites\tcall\torigin")
      for (c, os) <- calls; (o, sites) <- os.sortBy(-_._2.size) do rw.println(s"${sites.size}\t$c\t$o")
    finally rw.close()
    // root -> (call sites, calls)
    val byRoot = mutable.HashMap[String, (mutable.HashSet[String], mutable.HashSet[String])]()
    for (c, os) <- calls; (o, sites) <- os; r <- roots(o) do
      val (ss, cs) = byRoot.getOrElseUpdate(r, (mutable.HashSet(), mutable.HashSet()))
      ss ++= sites.map(s => s"$c@$s")
      cs += c
    val ow = PrintWriter(File(out, s"$p.origin-roots.tsv"))
    try
      ow.println("call_sites\tcalls\troot\texample_calls")
      for (r, (ss, cs)) <- byRoot.toSeq.sortBy(-_._2._1.size) do
        ow.println(s"${ss.size}\t${cs.size}\t$r\t${cs.toSeq.sorted.take(5).mkString("; ")}")
    finally ow.close()
    val gw = PrintWriter(File(out, s"$p.origin-graph.tsv"))
    try
      gw.println("origin\tparents")
      for (o, ps) <- parents.toSeq.sortBy(_._1) do gw.println(s"$o\t${ps.toSeq.sorted.mkString(" | ")}")
    finally gw.close()

  def main(argv: Array[String]): Unit =
    val out = File(argv.head)
    out.mkdirs()
    val projects = if argv.length > 1 then argv.tail.toSeq else root.listFiles().filter(_.isDirectory).map(_.getName).sorted.toSeq
    for p <- projects do
      val conf = readConf(p)
      println(s"[$p] loading (java ${conf.java}), ${AbstractInterpreter.ObjectSensitivity.configured}")
      val t0 = System.nanoTime()
      val proj = loadProject(conf)
      val appClasses = proj.allProjectClassFiles.size
      println(s"[$p] ${appClasses} application classes, ${proj.allLibraryClassFiles.size} library classes, loaded in ${(System.nanoTime() - t0) / 1000000} ms")
      val main = CG.mainMethod(proj, conf.main)
      // only the edges and the outcome outlive the analysis (its state may fill the heap)
      val (status, millis, outcome, edges, visited, receivers) =
        val (status, interp, millis) = analyze(proj, main, progress = Some(File(out, s"$p.progress.tsv")))
        // the statistics of each round, the last one up to the end of the analysis (e.g., the timeout)
        interp.foreach { i =>
          val w = PrintWriter(File(out, s"$p.rounds.tsv"))
          try
            w.println(CG.RoundStats.header)
            i.allRoundStats.foreach(r => w.println(r.tsv))
          finally w.close()
        }
        val edges = interp.map(i => status match
          case Status.Completed(_) => i.edges
          case _ => i.allEdges).getOrElse(mutable.HashSet()).toArray
        val visited = interp.toSeq.flatMap(_.visited.toSeq.map((m, pcs) => (show(m), pcs.mkString(","))))
        val receivers = interp.toSeq.flatMap(_.receivers.toSeq.map { case ((m, pc), r) =>
          Seq(show(m), pc, r.declared, r.unknown, r.maybeNull, r.onlyNull, r.objects, r.views).mkString("\t") })
        // STURDY_REDUNDANCY=1: the redundant computations of the fixpoint (fix.RedundancyTracker)
        interp.foreach(i => if i.redundancy != null then
          val w = PrintWriter(File(out, s"$p.redundancy.tsv"))
          try i.redundancy.report(w) finally w.close())
        // the library methods without a model that return unknown objects, with their number of call sites and the
        // number of call sites in the application package
        interp.foreach: i =>
          val w = PrintWriter(File(out, s"$p.unmodeled.tsv"))
          try
            w.println("kind\tmethod\tsites\tapp_sites\texample_site")
            for ((kind, m), sites) <- i.unmodeled.toSeq.sortBy((k, s) => (-s.size, k)) do
              val app = sites.filter((c, _) => isApplicationClass(conf, c.classFile))
              val example = (if app.nonEmpty then app else sites).headOption.map((c, pc) => s"${show(c)}@$pc").getOrElse("")
              w.println(s"$kind\t$m\t${sites.size}\t${app.size}\t$example")
          finally w.close()
        // the causes that made the contents of containers unknown, with the number of calls and of containers
        interp.foreach: i =>
          val w = PrintWriter(File(out, s"$p.unknown.tsv"))
          try
            w.println("calls\tcontainers\tcause")
            for (c, (n, cs)) <- i.madeUnknown.toSeq.sortBy(-_._2._1) do w.println(s"$n\t${cs.size}\t$c")
          finally w.close()
        if AbstractInterpreter.trackOrigins then writeOrigins(out, p)
        val entries = interp.toSeq.flatMap(_.entries.toSeq.sortBy(-_._2).take(300).map((m, n) => s"$n\t${show(m)}"))
        val ew = PrintWriter(File(out, s"$p.entries.tsv"))
        try
          entries.foreach(ew.println)
          ew.println("# stack samples")
          stackSamples.foreach(ew.println)
        finally ew.close()
        (status, millis, interp.map(_.outcome).getOrElse(""), edges, visited, receivers)
      println(s"[$p] $status after $millis ms: $outcome")
      // the call graph without the calls of abstract methods on views of library models (see JcgCallGraph)
      val jcgEdges = writeCallGraph(File(out, s"$p-callgraph.csv.gz"), edges)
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
        pw.println(s"sensitivity\t${AbstractInterpreter.ObjectSensitivity.configured}")
        pw.println(s"outcome\t$outcome")
        pw.println(s"edges\t${edges.length}")
        pw.println(s"abstract_callees_dropped\t${edges.count(_._3.isAbstract)}")
        pw.println(s"jcg_edges\t$jcgEdges")
      finally pw.close()
      println(s"[$p] ${edges.length} edges, $jcgEdges in the JCG call graph")
