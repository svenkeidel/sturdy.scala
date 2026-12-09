package sturdy.language.bytecode.jcg

import play.api.libs.json.{JsNull, JsNumber, JsObject, JsString, JsValue, Json}
import sturdy.language.bytecode.QualitasCallGraphs
import sturdy.language.bytecode.callgraph.CallGraphAnalysis

import java.io.{BufferedInputStream, BufferedOutputStream, BufferedReader, File, FileInputStream, FileOutputStream, InputStreamReader, OutputStream}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.zip.{GZIPInputStream, GZIPOutputStream}
import scala.collection.immutable.SortedMap
import scala.util.Using
import scala.util.matching.Regex

// Precision and recall of the call graphs of QualitasCallGraphs with respect to the dynamic call graphs of the Qualitas
// corpus (src/test/resources/qualitas/<project>/Dynamic/<project>-callgraph.csv.gz), computed as JCG's command
// `precision-recall` computes them (jcg_evaluation/src/main/scala/Commandline.scala, computePrecisionRecall): the code
// of JCG is in this package (PrecisionRecall.scala, CallSites.scala).
//
// Usage: Test/runMain sturdy.language.bytecode.jcg.QualitasPrecisionRecall <analysis-dir> [option...] [project...]
// with the options of JCG's precision-recall:
//   --comparison-name <name>                 appended to the names of the output files (default "package")
//   --comparison-scope all|package           compare all methods or those of compare_package of the conf (default package)
//   --reachable-methods-include <regex>      reachable methods to include (default .*)
//   --reachable-methods-exclude <regex>      reachable methods to exclude (default: none)
//   --edge-include <regex>                   edges "CallerClass -> TargetClass" to include (default .* -> .*)
//   --edge-exclude <regex>                   edges to exclude (default: none)
//   --false-positive-closure-size            compute the closures of the false-positive boundary
//   --false-negative-closure-size            compute the closures of the false-negative boundary
// Without projects, all projects with a call graph <analysis-dir>/<project>-callgraph.csv[.gz] are compared.
//
// Output in <analysis-dir>, per project (as JCG):
//   <project>-<name>-precision-recall.json          precision, recall and F1 of methods, edges, and edges with the line
//                                                   numbers of the call sites, and their averages over the call sites
//                                                   per call type
//   <project>-<name>-<scope>-<metric>.csv.gz        the true positives, false positives and false negatives of each scope
//                                                   (methods, edges, edges-with-line-numbers), and the false-positive and
//                                                   false-negative boundaries (edges whose caller is a true-positive
//                                                   method) with the sizes of their transitive closures
// and for all projects:
//   precision-recall-<name>.json                    per project: status of the analysis, the numbers of the JSON file
//                                                   above, the edges with line numbers per category of edge (app -> app,
//                                                   app -> library, library -> app, <clinit>), and why edges are false
//                                                   positives or false negatives (the former breakdown.py)
object QualitasPrecisionRecall:
  case class Options(comparisonName: String = "package",
                     comparisonScope: String = "package",
                     reachableMethodsInclude: Regex = Regex(".*"),
                     edgesInclude: Regex = Regex(".* -> .*"),
                     reachableMethodsExclude: Regex = Regex("(?!)"),
                     edgesExclude: Regex = Regex("(?!)"),
                     falsePositiveClosureSize: Boolean = false,
                     falseNegativeClosureSize: Boolean = false,
                     projects: Seq[String] = Seq())

  def parseOptions(args: List[String], o: Options = Options()): Options = args match
    case Nil => o
    case "--comparison-name" :: v :: rest => parseOptions(rest, o.copy(comparisonName = v))
    case "--comparison-scope" :: v :: rest =>
      require(Set("all", "package").contains(v.toLowerCase), s"scope $v must be all or package")
      parseOptions(rest, o.copy(comparisonScope = v.toLowerCase))
    case "--reachable-methods-include" :: v :: rest => parseOptions(rest, o.copy(reachableMethodsInclude = Regex(v)))
    case "--reachable-methods-exclude" :: v :: rest => parseOptions(rest, o.copy(reachableMethodsExclude = Regex(v)))
    case "--edge-include" :: v :: rest => parseOptions(rest, o.copy(edgesInclude = Regex(v)))
    case "--edge-exclude" :: v :: rest => parseOptions(rest, o.copy(edgesExclude = Regex(v)))
    case "--false-positive-closure-size" :: rest => parseOptions(rest, o.copy(falsePositiveClosureSize = true))
    case "--false-negative-closure-size" :: rest => parseOptions(rest, o.copy(falseNegativeClosureSize = true))
    case opt :: _ if opt.startsWith("--") => throw IllegalArgumentException(s"unknown option $opt")
    case p :: rest => parseOptions(rest, o.copy(projects = o.projects :+ p))

  def findCallGraphFile(dir: Path, name: String): Path =
    val plain = dir.resolve(s"$name-callgraph.csv")
    val gz = dir.resolve(s"$name-callgraph.csv.gz")
    if Files.exists(plain) then plain
    else if Files.exists(gz) then gz
    else throw java.io.IOException(s"Cannot find call graphs files $plain or $gz")

  def readReachableMethods(path: Path): ReachableMethods =
    val in = BufferedInputStream(FileInputStream(path.toFile))
    val stream = if path.toString.endsWith(".gz") then GZIPInputStream(in) else in
    Using(BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)))(ReachableMethods.readCsv).get

  def groundTruthDirectory(project: String): Path =
    File(QualitasCallGraphs.root, s"$project/Dynamic").toPath

  // the jars of a project (entrypoint.jar and the jars of its class path) and of its JDK, for the call types of the
  // call sites (ParseCalls). JCG passes the jars of the class path and the directory of the JDK, which ParseCalls skips.
  def classPath(conf: QualitasCallGraphs.Conf): Seq[Path] =
    val repo = File(QualitasCallGraphs.root, s"${conf.name}/repo")
    ("entrypoint.jar" +: conf.cp).distinct.map(j => File(repo, j).toPath) ++
      CallGraphAnalysis.jdkFiles(QualitasCallGraphs.jdkHome(conf.java)).map(_.toPath)

  def main(argv: Array[String]): Unit =
    val dir = File(argv.head).toPath
    val options = parseOptions(argv.toList.tail)
    val projects =
      if options.projects.nonEmpty then options.projects
      else QualitasCallGraphs.root.listFiles().filter(_.isDirectory).map(_.getName).sorted.toSeq
          .filter(p => Files.exists(dir.resolve(s"$p-callgraph.csv")) || Files.exists(dir.resolve(s"$p-callgraph.csv.gz")))
    // the strongly connected components of Purdom's algorithm are computed recursively
    var summaries = Seq[(String, JsValue)]()
    val thread = Thread(null, () =>
      summaries = projects.flatMap: p =>
        try Some(p -> computePrecisionRecall(options, dir, p))
        catch case e: Throwable =>
          System.err.println(s"Error while processing $p")
          e.printStackTrace()
          None
    , "precision-recall", 1L << 30)
    thread.start()
    thread.join()
    Files.write(dir.resolve(s"precision-recall-${options.comparisonName}.json"),
      Json.prettyPrint(JsObject(summaries)).getBytes(StandardCharsets.UTF_8))

  // JCG's Commandline.computePrecisionRecall for a project of the Qualitas corpus; returns the summary of the project
  def computePrecisionRecall(options: Options, callGraphDirectory: Path, testCase: String): JsValue =
    val conf = QualitasCallGraphs.readConf(testCase)
    val predictedCallGraphPath = findCallGraphFile(callGraphDirectory, testCase)
    val truthCallGraphPath = findCallGraphFile(groundTruthDirectory(testCase), testCase)

    println(f"Compare $predictedCallGraphPath (${Files.size(predictedCallGraphPath) / (1024.0 * 1024.0)}%.2fmb) against $truthCallGraphPath (${Files.size(truthCallGraphPath) / (1024.0 * 1024.0)}%.2fmb)")

    val predictedCallGraph = try { readReachableMethods(predictedCallGraphPath) } catch { case exc: Exception => throw new RuntimeException(s"Error while parsing static call graph $predictedCallGraphPath", exc) }
    val truthCallGraph = try { readReachableMethods(truthCallGraphPath) } catch { case exc: Exception => throw new RuntimeException(s"Error while parsing dynamic call graph $truthCallGraphPath", exc) }

    val calls = ParseCalls(classPath(conf))

    val packageScope = options.comparisonScope match
      case "all" => Regex(".*")
      case _ => Regex(conf.appPackage.regex)

    val precisionRecall = PrecisionRecallJava(
      calls = calls,
      actualCallGraph = truthCallGraph.reachableMethods,
      predictedCallGraph = predictedCallGraph.reachableMethods,
      packageScope = packageScope,
      reachableMethodsInclude = options.reachableMethodsInclude,
      edgeInclude = options.edgesInclude,
      reachableMethodsExclude = options.reachableMethodsExclude,
      edgeExclude = options.edgesExclude,
      computeFalsePositiveClosureSize = options.falsePositiveClosureSize,
      computeFalseNegativeClosureSize = options.falseNegativeClosureSize
    )

    def classification(c: Classification[?]): JsObject = Json.obj(
      "precision" -> c.precision,
      "recall" -> c.recall,
      "f1-score" -> c.f1Score,
      "true_positive" -> c.truePositive.size,
      "false_positive" -> c.falsePositive.size,
      "false_negative" -> c.falseNegative.size
    )

    val result = JsObject(SortedMap(
      "methods" -> classification(precisionRecall.methods),
      "edges" -> classification(precisionRecall.edges),
      "edges-with-callsite-line-numbers" -> classification(precisionRecall.edgesWithCallSiteLineNumbers),
    ) ++ precisionRecall.averagePerCallType.toJson)

    val outputPath = callGraphDirectory.resolve(s"$testCase-${options.comparisonName}-precision-recall.json")
    Files.write(outputPath, Json.prettyPrint(result).getBytes(StandardCharsets.UTF_8))

    for(scope <- List("methods", "edges", "edges-with-line-numbers");
        metric <- List("true-positives", "false-positives", "false-negatives", "false-positive-boundary", "false-negative-boundary")
        if(!(scope == "methods" && metric == "false-negative-boundary") && !(scope == "methods" && metric == "false-positive-boundary"))
        ) {

      val classification = callGraphDirectory.resolve(s"$testCase-${options.comparisonName}-$scope-$metric.csv.gz")
      Using((GZIPOutputStream(BufferedOutputStream(FileOutputStream(classification.toFile))))) { writer =>
        scope match {
          case "methods" =>
            writeMethods(precisionRecall.methods, metric, writer)
          case "edges" =>
            metric match
              case "false-positive-boundary" => writeBoundary(precisionRecall.edges.falsePositiveBoundary, scope, writer)
              case "false-negative-boundary" => writeBoundary(precisionRecall.edges.falseNegativeBoundary, scope, writer)
              case _                         => writeEdges(precisionRecall.edges, scope, metric, writer)
          case "edges-with-line-numbers" =>
            metric match
              case "false-positive-boundary" => writeBoundary(precisionRecall.edgesWithCallSiteLineNumbers.falsePositiveBoundary, scope, writer)
              case "false-negative-boundary" => writeBoundary(precisionRecall.edgesWithCallSiteLineNumbers.falseNegativeBoundary, scope, writer)
              case _                         => writeEdges(precisionRecall.edgesWithCallSiteLineNumbers, scope, metric, writer)
        }
      }.get
    }

    // the summary of the project
    val meta = readMeta(callGraphDirectory.resolve(s"$testCase.meta.tsv"))
    val edges = precisionRecall.edgesWithCallSiteLineNumbers
    val summary = Json.obj(
      "java" -> conf.java,
      "status" -> meta.getOrElse("status", "missing"),
      "millis" -> meta.get("millis").map(m => JsNumber(m.toLong)).getOrElse(JsNull),
      "abstract_callees_dropped" -> meta.get("abstract_callees_dropped").map(m => JsNumber(m.toLong)).getOrElse(JsNull),
      "precision-recall" -> result,
      "categories" -> JsObject(categories.map(c =>
        c -> classification(Classification(edges.actualPositive.filter(category(_, packageScope) == c),
          edges.predictedPositive.filter(category(_, packageScope) == c))))),
      "breakdown" -> breakdown(edges, packageScope)
    )
    val e = precisionRecall.edgesWithCallSiteLineNumbers
    println(f"$testCase%-28s ${meta.getOrElse("status", "missing")}%-22s P=${e.precision}%.3f R=${e.recall}%.3f |A|=${e.predictedPositive.size} |G|=${e.actualPositive.size} TP=${e.truePositive.size}")
    summary

  def readMeta(path: Path): Map[String, String] =
    if !Files.exists(path) then Map()
    else Files.readAllLines(path).toArray(Array[String]()).toSeq.filter(_.contains('\t')).map: l =>
      val Array(k, v) = l.split("\t", 2): @unchecked
      k -> v
    .toMap

  // ---------------------------------------------------------------------------------------------------------------
  // categories of edges and the reasons of false positives and false negatives

  val categories: Seq[String] = Seq("app -> app", "app -> library", "library -> app", "clinit (app)", "clinit (library)")

  // the edges to static initializers have no caller (PrecisionRecallJava.removeCallerAndLineNumberOfStaticInitializers)
  def category(edge: Edge, app: Regex): String =
    if edge.caller.declaringClass.isEmpty then
      if app.matches(edge.target.declaringClass) then "clinit (app)" else "clinit (library)"
    else (app.matches(edge.caller.declaringClass), app.matches(edge.target.declaringClass)) match
      case (true, true) => "app -> app"
      case (true, false) => "app -> library"
      case _ => "library -> app"

  // Why the edges (with the line numbers of their call sites) are false positives or false negatives:
  //   false positives:  caller not executed   the caller has no edge in the ground truth (the analysis assumes it
  //                                           may be executed)
  //                     site not executed     the caller has edges in the ground truth, but not at this call site
  //                     other target          the call site has edges in the ground truth, but not to this callee
  //                                           (imprecise dispatch)
  //   false negatives:  caller not reached    the analysis has no edge in the caller (incl. library callers:
  //                                           callbacks)
  //                     site not reached      the analysis has edges in the caller, but not at this call site
  //                     target missing        the analysis has edges at the call site, but not to this callee
  def breakdown(edges: EdgeClassification, app: Regex): JsObject =
    def callers(es: Set[Edge]) = es.map(_.caller)
    def sites(es: Set[Edge]) = es.map(e => (e.caller, e.line))
    val (gCallers, gSites) = (callers(edges.actualPositive), sites(edges.actualPositive))
    val (aCallers, aSites) = (callers(edges.predictedPositive), sites(edges.predictedPositive))
    val fp = edges.falsePositive.toSeq.map: e =>
      if e.caller.declaringClass.isEmpty then "static initializer not executed"
      else if !gCallers.contains(e.caller) then "caller not executed"
      else if !gSites.contains((e.caller, e.line)) then "site not executed"
      else "other target"
    val fn = edges.falseNegative.toSeq.map: e =>
      if e.caller.declaringClass.isEmpty then "static initializer not analyzed"
      else if !aCallers.contains(e.caller) then
        if category(e, app) == "library -> app" then "caller not reached (library caller)" else "caller not reached"
      else if !aSites.contains((e.caller, e.line)) then "site not reached"
      else "target missing"
    def counts(reasons: Seq[String]) = JsObject(reasons.groupBy(identity).toSeq.sortBy(_._1).map((r, rs) => r -> JsNumber(rs.size)))
    Json.obj("false_positives" -> counts(fp), "false_negatives" -> counts(fn))

  // ---------------------------------------------------------------------------------------------------------------
  // JCG's writers of the classification files (Commandline.scala)

  private def writeMethods(classification: Classification[Method], metric: String, writer: OutputStream): Unit =
    writer.write("method\n".getBytes(StandardCharsets.UTF_8))
    val result = metric match
      case "true-positives"  => classification.truePositive
      case "false-positives" => classification.falsePositive
      case "false-negatives" => classification.falseNegative

    result
      .view
      .toArray
      .sortBy(method => method.toString)
      .foreach(method => writer.write((method.toString + "\n").getBytes(StandardCharsets.UTF_8)))

  private def writeEdges(classification: Classification[Edge], scope: String, metric: String, writer: OutputStream): Unit =
    if(scope.contains("with-line-numbers"))
      writer.write("caller|line|declared-target|target\n".getBytes(StandardCharsets.UTF_8))
    else
      writer.write("caller|declared-target|target\n".getBytes(StandardCharsets.UTF_8))

    val result = metric match
      case "true-positives" => classification.truePositive
      case "false-positives" => classification.falsePositive
      case "false-negatives" => classification.falseNegative

    result
      .view
      .toArray
      .sortBy(edge => (edge.caller.toString, edge.line, edge.target.toString))
      .foreach(edge =>
        if (scope.contains("with-line-numbers"))
          writer.write(s"${edge.caller}|${edge.line.mkString("")}|${edge.declaredTarget}|${edge.target}\n".getBytes(StandardCharsets.UTF_8))
        else
          writer.write(s"${edge.caller}|${edge.declaredTarget}|${edge.target}\n".getBytes(StandardCharsets.UTF_8))
      )

  private def writeBoundary(boundary: Map[Edge, TransitiveClosureSize], scope: String, writer: OutputStream): Unit =
    if (scope.contains("with-line-numbers"))
      writer.write("closure-methods|closure-edges|caller|line|declared-target|target\n".getBytes(StandardCharsets.UTF_8))
    else
      writer.write("closure-methods|closure-edges|caller|declared-target|target\n".getBytes(StandardCharsets.UTF_8))

    boundary
      .view
      .toArray
      .sortBy((edge, closureSize) => (closureSize.methods, closureSize.edges, edge.caller.toString, edge.line))(using Ordering[(Long, Long, String, Option[Int])].reverse)
      .foreach((edge, closureSize) =>
        if (scope.contains("with-line-numbers"))
          writer.write(s"${closureSize.methods}|${closureSize.edges}|${edge.caller}|${edge.line.mkString("")}|${edge.declaredTarget}|${edge.target}\n".getBytes(StandardCharsets.UTF_8))
        else
          writer.write(s"${closureSize.methods}|${closureSize.edges}|${edge.caller}|${edge.declaredTarget}|${edge.target}\n".getBytes(StandardCharsets.UTF_8))
      )
