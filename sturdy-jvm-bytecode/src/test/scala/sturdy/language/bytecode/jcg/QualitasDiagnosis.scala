package sturdy.language.bytecode.jcg

import org.opalj.br.{Code, Method => OpalMethod}
import org.opalj.br.analyses.Project
import org.opalj.br.instructions.{Instruction, MethodInvocationInstruction}
import play.api.libs.json.{JsArray, JsNull, JsNumber, JsObject, JsString, JsValue, Json}
import sturdy.language.bytecode.QualitasCallGraphs
import sturdy.language.bytecode.callgraph.JcgCallGraph

import java.io.{BufferedReader, File, FileInputStream, InputStreamReader}
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.zip.GZIPInputStream
import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.matching.Regex

// Why the analysis misses the edges at the false-negative boundary of JCG (the false negatives with the line numbers
// of their call sites whose caller is a true-positive method, written by QualitasPrecisionRecall to
// <project>-<name>-edges-with-line-numbers-false-negative-boundary.csv.gz, with the sizes of their transitive closures
// if it ran with --false-negative-closure-size).
//
// Usage: Test/runMain sturdy.language.bytecode.jcg.QualitasDiagnosis <analysis-dir> [--comparison-name <name>] [project...]
//
// Needs, besides the boundary, the call graph <project>-callgraph.csv.gz, the pcs that the analysis evaluated per
// method (<project>.visited.tsv) and what the analysis knew about the receivers at invoke instructions
// (<project>.receivers.tsv), written by QualitasCallGraphs. The bytecode of the callers is read with OPAL.
//
// For every call site at the boundary: if the analysis has edges at the site, it resolves other targets. Otherwise:
//   * site visited: the receiver was unknown (an object the analysis does not track, e.g., returned by a library
//     method without a model), only null, or objects of other classes ('other targets')
//   * site not visited: the *stop*, i.e., the visited instruction closest before the site whose successors were not
//     all visited. An invoke there never returned normally in the analysis (then the chain of callees that never
//     return is followed to the instruction where the analysis gets stuck); a branch there only took one side; any
//     other instruction always threw (e.g., a null pointer).
//
// Output: <analysis-dir>/diagnosis-<name>.json with, per project, the number of boundary edges and sites, the causes
// of the sites (count and the sum of the largest closure of each site, an upper bound since closures overlap), the
// diagnosis of the 50 sites with the largest closures, and that of all sites.
object QualitasDiagnosis:
  private val Branch = "^(if\\w*|goto(_w)?|jsr(_w)?)$".r
  private val Returns = Set("return", "ireturn", "lreturn", "freturn", "dreturn", "areturn")
  private val topN = 50

  case class Receiver(declared: String, unknown: Boolean, maybeNull: Boolean, onlyNull: Boolean, objects: Int, views: Boolean):
    def toJson: JsObject = Json.obj("declared" -> declared, "unknown" -> unknown, "maybeNull" -> maybeNull,
      "onlyNull" -> onlyNull, "objects" -> objects, "views" -> views)

  // a call site at the boundary: its targets that the analysis misses and the largest closure behind them
  case class Site(caller: String, line: Int, targets: Seq[String], closureMethods: Long, closureEdges: Long)

  def lines(path: Path): Iterator[String] =
    val in = FileInputStream(path.toFile)
    val stream = if path.toString.endsWith(".gz") then GZIPInputStream(in) else in
    Using(BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)))(_.lines().iterator().asScala.toVector).get.iterator

  def main(argv: Array[String]): Unit =
    val dir = File(argv.head).toPath
    var name = "package"
    var projects = Seq[String]()
    var rest = argv.toList.tail
    while rest.nonEmpty do rest match
      case "--comparison-name" :: n :: r => name = n; rest = r
      case p :: r => projects :+= p; rest = r
      case Nil => ()
    if projects.isEmpty then
      projects = QualitasCallGraphs.root.listFiles().filter(_.isDirectory).map(_.getName).sorted.toSeq
        .filter(p => Files.exists(boundaryFile(dir, p, name)))
    val report = projects.map(p => p -> diagnose(dir, p, name))
    Files.write(dir.resolve(s"diagnosis-$name.json"), Json.prettyPrint(JsObject(report)).getBytes(StandardCharsets.UTF_8))

  def boundaryFile(dir: Path, project: String, name: String): Path =
    dir.resolve(s"$project-$name-edges-with-line-numbers-false-negative-boundary.csv.gz")

  def diagnose(dir: Path, p: String, name: String): JsValue =
    val conf = QualitasCallGraphs.readConf(p)
    val app: Regex = conf.appPackage
    def isApp(m: String): Boolean =
      val cls = m.split(": ", 2)(0)
      app.matches(cls) || !cls.contains('.')

    // the boundary: closure-methods|closure-edges|caller|line|declared-target|target
    val boundary = lines(boundaryFile(dir, p, name)).drop(1).map(_.split("\\|", -1)).toSeq
    val sites = boundary.groupBy(b => (b(2), b(3).toInt)).toSeq.map { case ((caller, line), bs) =>
      Site(caller, line, bs.sortBy(b => -b(1).toLong).map(_(5)).distinct, bs.map(_(0).toLong).max, bs.map(_(1).toLong).max)
    }.sortBy(s => (-s.closureEdges, -s.closureMethods, s.caller, s.line))

    // the call graph of the analysis (with the edges of the lambda proxies): (caller, pc) -> targets
    val siteEdges = mutable.HashMap[(String, Int), mutable.Set[String]]()
    lines(QualitasPrecisionRecall.findCallGraphFile(dir, p)).drop(1).foreach: l =>
      val c = l.split("\\|", -1)
      siteEdges.getOrElseUpdate((c(0), c(2).toInt), mutable.LinkedHashSet()) += c(5)
    val visited: Map[String, Set[Int]] = lines(dir.resolve(s"$p.visited.tsv")).map: l =>
      val Array(m, pcs) = l.split("\t", 2): @unchecked
      m -> (if pcs.isEmpty then Set[Int]() else pcs.split(",").map(_.toInt).toSet)
    .toMap
    val receivers: Map[(String, Int), Receiver] = lines(dir.resolve(s"$p.receivers.tsv")).drop(1).map: l =>
      val Array(c, pc, decl, unk, mn, on, objs, views) = l.split("\t", -1): @unchecked
      (c, pc.toInt) -> Receiver(decl, unk == "true", mn == "true", on == "true", objs.toInt, views == "true")
    .toMap
    val timedOut = QualitasPrecisionRecall.readMeta(dir.resolve(s"$p.meta.tsv")).getOrElse("status", "").startsWith("Timeout")

    // the bytecode of the methods, by their names in the call graphs
    val proj: Project[URL] = QualitasCallGraphs.loadProject(conf)
    val methods = mutable.HashMap[String, OpalMethod]()
    for cf <- proj.allClassFiles; m <- cf.methods if m.body.isDefined do
      methods(JcgCallGraph.method(m).toString) = m
    def codeOf(m: String): Option[Code] = methods.get(m).flatMap(_.body)
    def op(code: Code, pc: Int): String = Option(code.instructions.lift(pc).orNull).map(_.mnemonic).getOrElse("?")
    def text(code: Code, pc: Int): String = Option(code.instructions.lift(pc).orNull).map(_.toString(pc)).getOrElse("?").take(120)
    def successors(code: Code, pc: Int): List[Int] =
      try code.instructions(pc).nextInstructions(pc, regularSuccessorsOnly = true)(using code, proj.classHierarchy)
      catch case _: Throwable => Nil
    def instructions(code: Code): Seq[Int] = code.programCounters.toSeq
    def returnsNormally(m: String): Boolean =
      val vt = visited.getOrElse(m, Set())
      codeOf(m).forall(code => instructions(code).exists(pc => vt.contains(pc) && Returns.contains(op(code, pc))))

    // the visited instructions with a successor that was not visited
    def frontier(code: Code, vt: Set[Int]): Seq[Int] =
      instructions(code).filter(pc => vt.contains(pc) && successors(code, pc).exists(s => !vt.contains(s)))

    // whether some target of the invoke at (m, pc) returns normally in the analysis
    def returns(m: String, pc: Int): Boolean =
      siteEdges.get((m, pc)).map(_.toSet).getOrElse(Set[String]()).exists(t => !isApp(t) || codeOf(t).isEmpty || returnsNormally(t))

    // calls of methods that always throw by design (e.g., helpers that create and throw an exception) are no stop
    def throwsByDesign(m: String, pc: Int): Boolean =
      val ts = siteEdges.get((m, pc)).map(_.toSet).getOrElse(Set[String]())
      ts.nonEmpty && ts.forall(t => codeOf(t).exists(code => !instructions(code).exists(q => Returns.contains(op(code, q)))))

    // why the invoke at (c, s) does not continue: follow the callees that never return normally to the instruction
    // where the analysis gets stuck
    def chain(c: String, s: Int, depth: Int = 0, seen: Set[String] = Set()): List[JsObject] =
      val rv = receivers.get((c, s))
      val targets = siteEdges.get((c, s)).map(_.toSet).getOrElse(Set[String]()).toSeq.filterNot(seen).sorted
      val step = Json.obj("method" -> c, "pc" -> s, "inst" -> codeOf(c).map(text(_, s)), "targets" -> targets.take(3))
      def stop(why: String) = List(step + ("why" -> JsString(why)))
      if rv.exists(r => r.onlyNull && !r.unknown && r.objects == 0) then return stop("receiver always null")
      if targets.isEmpty then return stop(s"no target (receiver unknown: ${rv.map(_.unknown.toString).getOrElse("-")})")
      val appTargets = targets.filter(isApp)
      if appTargets.isEmpty then return stop(s"library method that never returns: ${targets.head}")
      // the first application target that never returns normally
      def follow(ts: List[String]): List[JsObject] = ts match
        case Nil => stop(if timedOut then "callees return (in progress at the timeout?)" else "callees return")
        case t :: rest =>
          val vt = visited.getOrElse(t, Set())
          codeOf(t) match
            case None => stop(s"callee not evaluated: $t")
            case Some(_) if vt.isEmpty => stop(s"callee not evaluated: $t")
            case Some(code) if !returnsNormally(t) =>
              val front = frontier(code, vt).filterNot(throwsByDesign(t, _))
              if front.isEmpty then stop(s"callee without stop: $t")
              else
                // prefer calls that do not return (a branch that only takes one side is often their consequence)
                val stuck = front.filter(pc => op(code, pc).startsWith("invoke") && !returns(t, pc))
                val f = if stuck.nonEmpty then stuck.min else front.max
                val o = op(code, f)
                if o.startsWith("invoke") && depth < 40 then step :: chain(t, f, depth + 1, seen + c)
                else List(step ++ Json.obj("why" -> s"${if Branch.matches(o) then "branch" else o} in $t @$f: ${text(code, f).take(100)}", "callee" -> t))
            case _ => follow(rest)
      follow(appTargets.toList)

    def diag(site: Site): JsObject =
      val (c, pc) = (site.caller, site.line - 1)
      var d = Json.obj("caller" -> c, "line" -> site.line, "targets" -> site.targets.take(5),
        "closure_methods" -> site.closureMethods, "closure_edges" -> site.closureEdges)
      val analysisTargets = siteEdges.get((c, pc)).map(_.toSet).getOrElse(Set[String]()).toSeq.sorted
      if analysisTargets.nonEmpty then
        return d ++ Json.obj("analysis_targets" -> analysisTargets.take(5), "cause" -> "other targets")
      if !visited.contains(c) then return d + ("cause" -> JsString("caller not evaluated"))
      val code = codeOf(c) match
        case None => return d + ("cause" -> JsString("not visited (no code)"))
        case Some(code) => code
      d += "site" -> JsString(text(code, pc))
      val vt = visited(c)
      if vt.contains(pc) then
        val cause = receivers.get((c, pc)) match
          case None => s"visited, ${op(code, pc)} without edge"
          case Some(r) if r.unknown && r.objects == 0 => "visited, receiver unknown"
          case Some(r) if r.onlyNull && r.objects == 0 && !r.unknown => "visited, receiver null"
          case Some(r) if r.unknown => "visited, receiver objects and unknown"
          case Some(_) => "visited, receiver of other classes"
        return d ++ Json.obj("cause" -> cause, "receiver" -> receivers.get((c, pc)).map(_.toJson))
      frontier(code, vt).filter(_ < pc).maxOption match
        case None => d + ("cause" -> JsString("not visited (no stop before site)"))
        case Some(s) =>
          val o = op(code, s)
          d ++= Json.obj("stop_pc" -> s, "stop" -> text(code, s))
          if o.startsWith("invoke") then
            val ch = chain(c, s)
            d ++ Json.obj("cause" -> "not visited, stop at invoke", "stop_receiver" -> receivers.get((c, s)).map(_.toJson),
              "chain" -> JsArray(ch), "leaf" -> ch.lastOption.flatMap(_.value.get("why")).getOrElse(JsNull))
          else if Branch.matches(o) then d + ("cause" -> JsString("not visited, stop at branch"))
          else d + ("cause" -> JsString(s"not visited, stop at $o"))

    val diags = sites.map(s => (s, diag(s)))
    val causes = diags.groupBy(_._2.value("cause").as[String]).toSeq.sortBy(-_._2.size)
    System.err.println(s"$p ${causes.map((c, ds) => s"$c: ${ds.size}").mkString(", ")}")
    Json.obj(
      "boundary_edges" -> boundary.size,
      "boundary_sites" -> sites.size,
      "causes" -> JsObject(causes.map((c, ds) => c -> JsNumber(ds.size))),
      "cause_edges" -> JsObject(causes.map((c, ds) => c -> JsNumber(ds.map(_._1.closureEdges max 0).sum))),
      "top" -> JsArray(diags.take(topN).map(_._2)),
      "sites" -> JsArray(diags.map(_._2))
    )
