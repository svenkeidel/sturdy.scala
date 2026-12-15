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
// For the visited sites with an unknown or null receiver, receiver_origin names the root origins of the receiver (see
// rootOrigins), e.g. the return of a JDK method without a model (with <project>.unmodeled.tsv of QualitasCallGraphs:
// calls of JDK methods on unknown receivers are followed to the origins of their receivers).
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

  // an origin of a value in the backward walk of QualitasDiagnosis.diagnose (rootOrigins)
  enum Origin:
    case Leaf(desc: String)
    case Param(m: String, lv: Int)
    case Returned(m: String, pc: Int, callee: String)
    case Field(cls: String, name: String, static: Boolean)
    case Element(m: String, pc: Int)
    case JdkReturn(m: String, pc: Int, callee: String)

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
    // the library methods without a model that return unknown objects (<p>.unmodeled.tsv of QualitasCallGraphs, if present)
    val unmodeled: Map[String, Set[String]] =
      val f = dir.resolve(s"$p.unmodeled.tsv")
      if !Files.exists(f) then Map() else lines(f).drop(1).map(_.split("\t", -1)).toSeq.groupMap(_(1))(_(0)).view.mapValues(_.toSet).toMap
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

    // Where the receiver of an invoke comes from: a backward walk over the bytecode of the caller to the instructions
    // that push the receiver (through checkcast and dup, and through local variables to the values stored in them), over
    // all predecessors (localOrigins). The walk continues across methods (rootOrigins), up to 16 levels: from a
    // parameter to the arguments at the call sites of the method in the call graph of the analysis, from the return of a
    // method of the program to the values that its targets in the analysis return, and from a field of the program to
    // the values that the program stores into it. The root origins are e.g. "return of JDK method <m>", "JDK field <f>",
    // "element of array from: <origin>", "receiver of <m>: <origin>" (a call of a method of the program that the
    // analysis does not resolve), "parameter of <m>, which the analysis never calls" or "caught exception".
    // the call sites of each method in the call graph of the analysis
    lazy val callersOf: Map[String, Seq[(String, Int)]] =
      siteEdges.toSeq.flatMap((site, ts) => ts.map(_ -> site)).groupMap(_._1)(_._2)
    // the instructions that write each field of the program: (class, name) -> (method, pc)
    lazy val fieldWrites: Map[(String, String), Seq[(String, Int)]] =
      methods.toSeq.flatMap((name, m) => m.body.toSeq.flatMap(code => instructions(code).flatMap(pc => code.instructions(pc) match
        case f: org.opalj.br.instructions.FieldWriteAccess => Some((f.declaringClass.toJava, f.name) -> (name, pc))
        case _ => None))).groupMap(_._1)(_._2)
    val predsCache = mutable.HashMap[String, Map[Int, Seq[Int]]]()
    def predecessors(m: String, code: Code): Map[Int, Seq[Int]] = predsCache.getOrElseUpdate(m,
      instructions(code).flatMap(q => successors(code, q).map(_ -> q)).groupMap(_._1)(_._2))

    // the JDK is library code; the classes of the jars of the class path are analyzed ("program")
    def kind(tpe: org.opalj.br.ReferenceType): String =
      if tpe.isArrayType || proj.isLibraryType(tpe.asClassType) then "JDK" else "program"

    // the origins of the value at depth d (0 = top) of the operand stack before the instruction at pc of m
    def localOrigins(m: String, pc: Int, d: Int): Set[Origin] =
      val code = codeOf(m).get
      val preds = predecessors(m, code)
      val handlers = code.exceptionHandlers.map(_.handlerPC).toSet
      val method = methods(m)
      val paramSlots = (if method.isStatic then 0 else 1) + method.parameterTypes.map(_.computationalType.operandSize.toInt).sum
      val ctg: Int => org.opalj.br.ComputationalTypeCategory = _ => org.opalj.br.Category1ComputationalTypeCategory
      val seen = mutable.Set[(Int, Int)]()
      val result = mutable.Set[Origin]()
      def before(pc: Int, d: Int): Unit =
        if seen.add((pc, d)) && seen.size < 5000 then
          val ps = preds.getOrElse(pc, Seq())
          if handlers.contains(pc) && d == 0 then result += Origin.Leaf("caught exception")
          else if ps.isEmpty then result += Origin.Leaf("method start")
          ps.foreach(after(_, d))
      def after(q: Int, d: Int): Unit =
        val inst = code.instructions(q)
        val mn = inst.mnemonic
        mn match
          case "checkcast" if d == 0 => before(q, 0)
          case "dup" if d <= 1 => before(q, 0)
          case "dup_x1" | "dup_x2" | "dup2" | "dup2_x1" | "dup2_x2" | "swap" | "pop2" => result += Origin.Leaf(s"$mn (not followed)")
          case _ =>
            val pushed = inst.numberOfPushedOperands(ctg)
            if d >= pushed then before(q, d - pushed + inst.numberOfPoppedOperands(ctg))
            else inst match
              case i: MethodInvocationInstruction =>
                val k = kind(i.declaringClass)
                val callee = s"${i.declaringClass.toJava}.${i.name}${i.methodDescriptor.toJVMDescriptor}"
                result += (if k == "program" then Origin.Returned(m, q, callee) else Origin.JdkReturn(m, q, callee))
              case f: org.opalj.br.instructions.FieldReadAccess =>
                val k = kind(f.declaringClass)
                result += (if k == "program" then Origin.Field(f.declaringClass.toJava, f.name, mn == "getstatic")
                           else Origin.Leaf(s"$k field ${f.declaringClass.toJava}.${f.name}"))
              case l: org.opalj.br.instructions.LoadLocalVariableInstruction =>
                if l.lvIndex == 0 && !method.isStatic then result += Origin.Leaf("this")
                else
                  val stores = instructions(code).filter(s => code.instructions(s) match
                    case st: org.opalj.br.instructions.StoreLocalVariableInstruction => st.lvIndex == l.lvIndex
                    case _ => false)
                  if l.lvIndex < paramSlots then result += Origin.Param(m, l.lvIndex)
                  else if stores.isEmpty then result += Origin.Leaf("uninitialized local")
                  stores.foreach(before(_, 0))
              case _ if mn == "aaload" => result += Origin.Element(m, q)
              case _ if mn == "aconst_null" => result += Origin.Leaf("null constant")
              case _ if mn == "new" => result += Origin.Leaf("new")
              case _ => result += Origin.Leaf(mn)
      before(pc, d)
      result.toSet

    // the depth of the argument in local variable lv of the callee on the operand stack before the invoke at (c, pc)
    def argumentDepth(c: String, pc: Int, callee: String, lv: Int): Option[Int] =
      for code <- codeOf(c); inst <- Option(code.instructions(pc)).collect { case i: MethodInvocationInstruction => i }
          ; cm <- methods.get(callee) yield
        val slots = (if cm.isStatic then Seq() else Seq(1)) ++ cm.parameterTypes.map(_.computationalType.operandSize.toInt)
        val index = slots.scanLeft(0)(_ + _).indexOf(lv)
        val n = inst.methodDescriptor.parametersCount + (if inst.isInstanceOf[org.opalj.br.instructions.INVOKESTATIC] then 0 else 1)
        n - 1 - index

    // the root origins (descriptions) of the value at depth d before the instruction at pc of m
    def rootOrigins(m: String, pc: Int, d: Int): Set[String] =
      val seen = mutable.Set[Origin]()
      def expand(o: Origin, level: Int): Set[String] =
        if !seen.add(o) then Set()
        else if level >= 16 then Set(s"(not followed) $o")
        else o match
          case Origin.Leaf(desc) => Set(desc)
          case Origin.Param(pm, lv) =>
            val callers = callersOf.getOrElse(pm, Seq()).filter((c, _) => codeOf(c).isDefined)
            if callers.isEmpty then Set(s"parameter of ${pm.split(": ", 2)(0)}.${pm.split(" ").last.takeWhile(_ != '(')}, which the analysis never calls from the program")
            else callers.toSet.flatMap((c, cpc) => argumentDepth(c, cpc, pm, lv).toSet.flatMap(ad => localOrigins(c, cpc, ad).flatMap(expand(_, level + 1))))
          case Origin.Returned(rm, q, callee) =>
            val targets = siteEdges.getOrElse((rm, q), Set()).toSeq.filter(t => codeOf(t).isDefined)
            // a call that the analysis does not resolve: the receiver is unknown or null, follow its origins
            if targets.isEmpty then
              val receiverDepth = codeOf(rm).flatMap(c => Option(c.instructions(q))).collect {
                case i: MethodInvocationInstruction if !i.isInstanceOf[org.opalj.br.instructions.INVOKESTATIC] => i.methodDescriptor.parametersCount }
              receiverDepth match
                case None => Set(s"return of program method $callee, which the analysis does not call there")
                case Some(rd) => localOrigins(rm, q, rd).flatMap(expand(_, level + 1)).map(r => if r.startsWith("receiver of ") then r else s"receiver of $callee: $r")
            else targets.toSet.flatMap(t => instructions(codeOf(t).get).filter(r => op(codeOf(t).get, r) == "areturn")
              .flatMap(r => localOrigins(t, r, 0).flatMap(expand(_, level + 1))))
          case Origin.JdkReturn(jm, q, callee) =>
            // a JDK method without a model returns an unknown object. Called on an unknown receiver, the cause is the
            // receiver: follow it. A JDK method with a model is no origin of unknown objects.
            val inst = codeOf(jm).get.instructions(q).asInstanceOf[MethodInvocationInstruction]
            val key = s"${inst.declaringClass.toJava}: ${inst.methodDescriptor.returnType.toJava} ${inst.name}(${inst.methodDescriptor.parameterTypes.map(_.toJava).mkString(",")})"
            val resolved = unmodeled.get(key).exists(_.contains("resolved"))
            val unknownReceiver = receivers.get((jm, q)).exists(_.unknown)
            if unmodeled.isEmpty then Set(s"return of JDK method $callee")
            else if resolved then Set(s"return of JDK method without model $key")
            else if unknownReceiver && !inst.isInstanceOf[org.opalj.br.instructions.INVOKESTATIC] then
              localOrigins(jm, q, inst.methodDescriptor.parametersCount).flatMap(expand(_, level + 1))
                .map(r => if r.startsWith("receiver of ") then r else s"receiver of $key: $r") +
                s"(called on an unknown receiver) $key"
            // a model may return unknown objects too (e.g. reflection on an unknown class name)
            else if inst.methodDescriptor.returnType != org.opalj.br.ClassType.String then Set(s"return of JDK method with model $key")
            else Set()
          case Origin.Element(em, q) =>
            // the elements of an array: the origins of the array, and the values that the program stores into arrays of
            // these origins are not followed
            localOrigins(em, q, 1).flatMap(expand(_, level + 1)).map(r => if r.startsWith("element of ") then r else s"element of array from: $r")
          case Origin.Field(cls, name, static) =>
            val writes = fieldWrites.getOrElse((cls, name), Seq())
            if writes.isEmpty then Set(s"program field $cls.$name, never written")
            else writes.toSet.flatMap((w, wpc) => localOrigins(w, wpc, 0).flatMap(expand(_, level + 1))) +
              s"via program field $cls.$name"
      localOrigins(m, pc, d).flatMap(expand(_, 0))

    def origins(m: String, code: Code, pc: Int): Seq[String] =
      val d = code.instructions(pc) match
        case i: MethodInvocationInstruction => i.methodDescriptor.parametersCount
        case _ => 0
      rootOrigins(m, pc, d).toSeq.sorted

    def diag(site: Site): JsObject =
      val (c, pc) = (site.caller, site.line - 1)
      var d = Json.obj("caller" -> c, "line" -> site.line, "targets" -> site.targets,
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
        val origin = Option.when(receivers.get((c, pc)).exists(r => r.unknown || r.onlyNull))(origins(c, code, pc))
        return d ++ Json.obj("cause" -> cause, "receiver" -> receivers.get((c, pc)).map(_.toJson)) ++
          origin.map(o => Json.obj("receiver_origin" -> o)).getOrElse(Json.obj())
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
