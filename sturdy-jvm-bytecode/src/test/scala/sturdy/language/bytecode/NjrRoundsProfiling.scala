package sturdy.language.bytecode

import org.opalj.br.analyses.Project
import org.opalj.br.instructions.Instruction
import org.opalj.br.{ClassType, Method}
import org.scalatest.funsuite.AnyFunSuite
import sturdy.effect.SturdyThrowable
import sturdy.language.bytecode.abstractions.Site
import sturdy.language.bytecode.abstractions
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.generic.FixIn

import java.io.{File, PrintWriter}
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.{Executors, TimeUnit}
import scala.collection.mutable

// Diagnostics of the running time of the constant analysis with the global heap on NJR-1 (see NjrTests): runs only
// the analysis (no JVM, no concrete interpreter) on the selected benchmarks (NJR_TESTS, all by default) in parallel
// (NJR_WORKERS) for NJR_TIMEOUT seconds each, and records per round: the running time, the evaluated instructions, the
// requests and computations of fixpoint nodes (method entries and jump targets), their distinct in-states, the
// computations that repeat an in-state already computed in the round, and for the round with the most computations
// which components of the in-states vary per node. Writes njr-tests/timing/summary.tsv (one line per benchmark) and
// njr-tests/timing/<benchmark>.txt.
object NjrRoundsProfiling:
  val outDir = File(NjrTests.baseDir, "timing")
  val componentNames = Seq("stack", "failure", "except", "objFieldAlloc", "objAlloc", "arrayValAlloc", "arrayAlloc", "frame", "staticFields", "classInit")

  final class RoundCounters:
    var evals = 0L
    var requests = 0L
    var computations = 0L
    var calls = 0L
    var millis = 0L
    var storeSize = 0
    var exceptMax = 0
    val nodeComps: mutable.HashMap[(Method, Int), Long] = mutable.HashMap()
    val nodeIn: mutable.HashMap[(Method, Int), mutable.Set[Int]] = mutable.HashMap()
    // per node, per component: distinct hashes
    val nodeComp: mutable.HashMap[(Method, Int), Array[mutable.Set[Int]]] = mutable.HashMap()
    val evalsPerMethod: mutable.HashMap[Method, Long] = mutable.HashMap()
    var repeats = 0L; var entryComps = 0L; var entryRepeats = 0L
    val seen: mutable.HashSet[(Method, Int, Int)] = mutable.HashSet()

  // newRound: the counters of a new round (with Opts.cacheAcrossRounds, all rounds run in the same instance)
  class A(proj: Project[URL], newRound: () => RoundCounters, heap: Map[abstractions.Addr, AbstractInterpreter.Value]) extends AbstractInterpreter.Instance(proj, heap, true):
    var c: RoundCounters = newRound()
    override def roundStarted(round: Int): Unit = if round > 1 then c = newRound()
    override def eval(inst: Instruction, mth: Method, pc: Int)(using Fixed): Unit =
      c.evals += 1
      if mth != null then c.evalsPerMethod(mth) = c.evalsPerMethod.getOrElse(mth, 0L) + 1
      super.eval(inst, mth, pc)
    override def enterMethod(pc: Int, mth: Method)(using fixed: Fixed): Unit =
      c.requests += 1
      super.enterMethod(pc, mth)
    override def enterMethod_open(pc: Int, mth: Method)(using Fixed): Unit =
      c.computations += 1
      val key = (mth, pc)
      c.nodeComps(key) = c.nodeComps.getOrElse(key, 0L) + 1
      val in = effectStack.getInState(FixIn.Jump(pc, mth, invocationContext))
      c.nodeIn.getOrElseUpdate(key, mutable.Set()) += in.hashCode()
      val rep = !c.seen.add((mth, pc, in.hashCode()))
      if rep then c.repeats += 1
      if pc == 0 then { c.entryComps += 1; if rep then c.entryRepeats += 1 }
      in match
        case s: scala.collection.IndexedSeq[?] if s.length == componentNames.size =>
          val arr = c.nodeComp.getOrElseUpdate(key, Array.fill(componentNames.size)(mutable.Set[Int]()))
          var i = 0
          while i < s.length do { arr(i) += s(i).hashCode(); i += 1 }
        case _ => ()
      val es = (except.getState: Any) match
        case j: sturdy.data.JOptionA[?] => j.toOption match
          case Some(m: scala.collection.Map[?, ?]) => m.size
          case _ => 0
        case _ => 0
      c.exceptMax = c.exceptMax max es
      super.enterMethod_open(pc, mth)
    override def invoke(mth: Method, args: Seq[AbstractInterpreter.Value])(using site: Site)(using Fixed): AbstractInterpreter.Value =
      c.calls += 1
      super.invoke(mth, args)

  def describe(m: Method): String = s"${m.classFile.thisType.toJava}.${m.name}${m.descriptor.toJVMDescriptor}"

  def run(b: NjrTests.Benchmark): String =
    val t0 = System.nanoTime()
    val proj = NjrTests.loadProject(b)
    val loadMs = (System.nanoTime() - t0) / 1000000
    val main = NjrTests.mainMethod(proj, b).getOrElse(throw IllegalArgumentException("no main"))
    val rounds = mutable.ArrayBuffer[RoundCounters]()
    val start = System.nanoTime()
    def body(): String =
      AbstractInterpreter.inRounds[A, String] { heap =>
        A(proj, () => { val c = RoundCounters(); rounds += c; c }, heap)
      } { a =>
        val c = rounds.last
        val rs = System.nanoTime()
        given Site = Site.External
        a.stack.push(a.createArray(AbstractInterpreter.Value.Int32(AbstractInterpreter.topI32), ClassType.String))
        try
          try { a.invokeExternal(main); "completed" }
          catch case e: SturdyThrowable => "completed (throws)"
        finally
          c.millis = (System.nanoTime() - rs) / 1000000
          c.storeSize = a.store.getState.size
      }.result
    val res = NjrTests.withTimeout(body())
    val millis = (System.nanoTime() - start) / 1000000
    val outcome = res match
      case Right(Some(o)) => o
      case Right(None) => "timeout"
      case Left(e) => s"error: ${e.getClass.getSimpleName}"
    val trace = res match
      case Left(e) =>
        val w = java.io.StringWriter(); e.printStackTrace(java.io.PrintWriter(w)); "\n```\n" + w.toString.linesIterator.take(40).mkString("\n") + "\n```\n"
      case _ => ""
    if rounds.nonEmpty && rounds.last.millis == 0 then rounds.last.millis = millis - rounds.init.map(_.millis).sum
    val sb = StringBuilder()
    sb.append(s"# ${b.id}: $outcome in $millis ms (load $loadMs ms), ${rounds.size} rounds\n\n")
    sb.append("| round | ms | evals | evals/s | requests | computations | distinct node-in-states | nodes | calls | store size | max pending exc |\n|---|---|---|---|---|---|---|---|---|---|---|\n")
    for (c, i) <- rounds.zipWithIndex do
      val ins = c.nodeIn.values.map(_.size).sum
      sb.append(s"| ${i + 1} | ${c.millis} | ${c.evals} | ${if c.millis == 0 then 0 else c.evals * 1000 / c.millis} | ${c.requests} | ${c.computations} | $ins | ${c.nodeComps.size} | ${c.calls} | ${c.storeSize} | ${c.exceptMax} |\n")
    // component attribution on the last (largest) round: for nodes computed with >1 distinct in-state,
    // how many distinct values does each component take (sum over nodes of (distinct-1))
    val c = rounds.maxBy(_.computations)
    sb.append("\nComponent variation (round with most computations), sum over nodes of (distinct values - 1):\n\n")
    val sums = Array.fill(componentNames.size)(0L)
    for (k, arr) <- c.nodeComp; i <- arr.indices do sums(i) += arr(i).size - 1
    sb.append(componentNames.zip(sums).map((n, s) => s"$n=$s").mkString(", ") + "\n")
    sb.append(s"sum over nodes of (distinct in-states - 1) = ${c.nodeIn.values.map(_.size - 1).sum}; computations - nodes = ${c.computations - c.nodeComps.size}\n")
    val entryDistinct = c.nodeIn.iterator.filter(_._1._2 == 0).map(_._2.size).sum
    val entryNodes = c.nodeIn.keys.count(_._2 == 0)
    sb.append(s"repeats of a seen (node,in): ${c.repeats} of ${c.computations}; method entries: ${c.entryComps} computations, ${c.entryRepeats} repeats, $entryDistinct distinct in-states at $entryNodes entries; inner join points: ${c.computations - c.entryComps} computations, ${c.nodeIn.values.map(_.size).sum - entryDistinct} distinct in-states at ${c.nodeIn.size - entryNodes} nodes\n")
    sb.append("\nTop nodes by computations:\n\n| node | comps | distinct in | " + componentNames.mkString(" | ") + " |\n|" + "---|" * (3 + componentNames.size) + "\n")
    for ((m, pc), n) <- c.nodeComps.toSeq.sortBy(-_._2).take(20) do
      val arr = c.nodeComp.get((m, pc))
      sb.append(s"| ${describe(m)}:$pc | $n | ${c.nodeIn((m, pc)).size} | ${arr.map(_.map(_.size).mkString(" | ")).getOrElse("")} |\n")
    sb.append(trace)
    sb.append("\nTop methods by evaluations:\n\n")
    for (m, n) <- c.evalsPerMethod.toSeq.sortBy(-_._2).take(15) do sb.append(s"- ${describe(m)}: $n (app=${!proj.isLibraryType(m.classFile.thisType)})\n")
    outDir.mkdirs()
    Files.writeString(File(outDir, s"${b.id}.txt").toPath, sb.toString)
    val last = rounds.lastOption
    Seq(b.id, outcome, millis, rounds.size, rounds.map(_.millis).mkString(","), rounds.map(_.evals).sum,
      rounds.map(_.computations).mkString(","), rounds.map(_.storeSize).mkString(","), last.map(_.exceptMax).getOrElse(0), proj.allProjectClassFiles.size).mkString("\t")

class NjrRoundsProfilingTest extends AnyFunSuite:
  test("timing"):
    NjrRoundsProfiling.outDir.mkdirs()
    val summary = PrintWriter(File(NjrRoundsProfiling.outDir, "summary.tsv"))
    summary.println("id\toutcome\tms\trounds\tround_ms\tevals\tround_computations\tround_store\tmax_exc\tapp_classes")
    summary.flush()
    val pool = Executors.newFixedThreadPool(NjrTests.workers)
    for b <- NjrTests.benchmarks do
      pool.submit((() =>
        val line = try NjrRoundsProfiling.run(b) catch case t: Throwable => s"${b.id}\terror: $t"
        summary.synchronized { summary.println(line); summary.flush() }
      ): Runnable)
    pool.shutdown()
    pool.awaitTermination(10, TimeUnit.DAYS)
    summary.close()
