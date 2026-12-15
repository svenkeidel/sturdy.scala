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

import java.io.File
import java.net.URL
import java.nio.file.{Files, Path}
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

// Diagnostics of the running time of the constant analysis on NJR-1 benchmarks (see NjrTests). For each selected
// benchmark (NJR_TESTS), the main method is analyzed for NJR_TIMEOUT seconds, and the test writes
// njr-tests/profile/<benchmark>.txt with
//   - the number of evaluated instructions (all, distinct, per method),
//   - the number of computations of fixpoint nodes (method entries and join points) and their distinct in-states,
//   - the size of the analysis state (store, pending exceptions) at the node computations,
// and records a CPU profile with Java Flight Recorder (njr-tests/profile/<benchmark>.jfr; aggregate it with
// `jfr print --events jdk.ExecutionSample`). The counters are updated during the analysis, so they also describe
// analyses that time out.
object NjrProfiling:
  val profileDir: File = File(NjrTests.baseDir, "profile")

  final class Counters:
    // executions of instructions per (method, pc)
    val evals: mutable.HashMap[(Method, Int), Long] = mutable.HashMap()
    // computations of fixpoint nodes (FixIn.Jump) per (method, pc): the analysis evaluates the code starting at pc
    val jumps: mutable.HashMap[(Method, Int), Long] = mutable.HashMap()
    // the hash codes of the distinct in-states of the node computations
    val jumpInStates: mutable.HashMap[(Method, Int), mutable.Set[Int]] = mutable.HashMap()
    // requests of fixpoint nodes (including cache hits and recurrent calls)
    var jumpRequests = 0L
    var maxStoreSize = 0
    var storeSizeSum = 0L
    var maxExceptStateSize = 0
    var calls = 0L
    val callsPerMethod: mutable.HashMap[Method, Long] = mutable.HashMap()
    // the number of rounds of the analysis with a global heap
    var rounds = 0

  class ProfilingAnalysis(proj: Project[URL], val counters: Counters, initStore: Map[abstractions.Addr, AbstractInterpreter.Value] = Map(),
                          globalHeap: Boolean = true) extends AbstractInterpreter.Instance(proj, initStore, globalHeap):
    override def eval(inst: Instruction, mth: Method, pc: Int)(using Fixed): Unit =
      if mth != null then counters.evals((mth, pc)) = counters.evals.getOrElse((mth, pc), 0L) + 1
      super.eval(inst, mth, pc)

    override def enterMethod(pc: Int, mth: Method)(using fixed: Fixed): Unit =
      counters.jumpRequests += 1
      super.enterMethod(pc, mth)

    // called by the fixpoint when it computes the node (not for cache hits and recurrent calls)
    override def enterMethod_open(pc: Int, mth: Method)(using Fixed): Unit =
      val key = (mth, pc)
      counters.jumps(key) = counters.jumps.getOrElse(key, 0L) + 1
      counters.jumpInStates.getOrElseUpdate(key, mutable.Set()) += effectStack.getInState(FixIn.Jump(pc, mth, invocationContext)).hashCode()
      val storeSize = if globalHeap then 0 else store.getState.size
      counters.storeSizeSum += storeSize
      counters.maxStoreSize = counters.maxStoreSize max storeSize
      val exceptStateSize = (except.getState: Any) match
        case j: sturdy.data.JOptionA[?] => j.toOption match
          case Some(m: scala.collection.Map[?, ?]) => m.size
          case _ => 0
        case _ => 0
      counters.maxExceptStateSize = counters.maxExceptStateSize max exceptStateSize
      super.enterMethod_open(pc, mth)

    override def invoke(mth: Method, args: Seq[AbstractInterpreter.Value])(using site: Site)(using Fixed): AbstractInterpreter.Value =
      counters.calls += 1
      counters.callsPerMethod(mth) = counters.callsPerMethod.getOrElse(mth, 0L) + 1
      super.invoke(mth, args)

  def describe(m: Method): String = s"${m.classFile.thisType.toJava}.${m.name}${m.descriptor.toJVMDescriptor}"

  def report(b: NjrTests.Benchmark, c: Counters, outcome: String, millis: Long, isApp: Method => Boolean): String =
    val sb = StringBuilder()
    sb.append(s"# ${b.id}\n\noutcome: $outcome after $millis ms${if NjrTests.globalHeap then s" (global heap, ${c.rounds} rounds)" else ""}\n\n")
    val evals = c.evals.values.sum
    val appEvals = c.evals.iterator.filter((k, _) => isApp(k._1)).map(_._2).sum
    sb.append(s"instructions: $evals evaluations of ${c.evals.size} distinct instructions (factor ${if c.evals.isEmpty then 0 else evals / c.evals.size})\n")
    sb.append(s"  of the application: $appEvals evaluations\n")
    val jumps = c.jumps.values.sum
    val inStates = c.jumpInStates.values.map(_.size).sum
    sb.append(s"fixpoint nodes: ${c.jumpRequests} requests, $jumps computations of ${c.jumps.size} distinct nodes with $inStates distinct in-states\n")
    sb.append(s"method calls: ${c.calls} (${c.callsPerMethod.size} distinct methods)\n")
    sb.append(s"store size at node computations: max ${c.maxStoreSize}, average ${if jumps == 0 then 0 else c.storeSizeSum / jumps}${if NjrTests.globalHeap then " (global store, not part of the state)" else ""}\n")
    sb.append(s"pending exceptions at node computations: max ${c.maxExceptStateSize}\n\n")

    val perMethod = c.evals.groupMapReduce(_._1._1)(_._2)(_ + _).toSeq.sortBy(-_._2)
    sb.append("## Methods with the most evaluated instructions\n\n| method | evaluations | instructions | computations of nodes | distinct in-states | calls |\n|---|---|---|---|---|---|\n")
    val jumpsPerMethod = c.jumps.groupMapReduce(_._1._1)(_._2)(_ + _)
    val inStatesPerMethod = c.jumpInStates.groupMapReduce(_._1._1)(_._2.size)(_ + _)
    for (m, n) <- perMethod.take(25) do
      val instructions = c.evals.keys.count(_._1 eq m)
      sb.append(s"| ${describe(m)} | $n | $instructions | ${jumpsPerMethod.getOrElse(m, 0L)} | ${inStatesPerMethod.getOrElse(m, 0)} | ${c.callsPerMethod.getOrElse(m, 0L)} |\n")
    sb.append("\n## Nodes with the most computations\n\n| node | computations | distinct in-states |\n|---|---|---|\n")
    for ((m, pc), n) <- c.jumps.toSeq.sortBy(-_._2).take(25) do
      sb.append(s"| ${describe(m)}:$pc | $n | ${c.jumpInStates.get((m, pc)).map(_.size).getOrElse(0)} |\n")
    sb.toString

  def profile(b: NjrTests.Benchmark): String =
    val proj = NjrTests.loadProject(b)
    val main = NjrTests.mainMethod(proj, b).getOrElse(throw IllegalArgumentException(s"no main method in ${b.mainClass}"))
    val counters = Counters()
    profileDir.mkdirs()
    val recording = jdk.jfr.Recording()
    recording.enable("jdk.ExecutionSample").withPeriod(java.time.Duration.ofMillis(10))
    recording.setDestination(File(profileDir, s"${b.id}.jfr").toPath)
    val start = System.nanoTime()
    recording.start()
    @volatile var interp: Option[ProfilingAnalysis] = None
    def run(analysis: ProfilingAnalysis): String =
      interp = Some(analysis)
      counters.rounds += 1
      given Site = Site.External
      analysis.stack.push(analysis.createArray(AbstractInterpreter.Value.Int32(AbstractInterpreter.topI32), ClassType.String))
      try
        analysis.invokeExternal(main)
        "completed"
      catch
        case e: InterruptedException => throw e
        case e: SturdyThrowable => "completed (throws)"
    def runAll(): String =
      if NjrTests.globalHeap then
        AbstractInterpreter.inRounds[ProfilingAnalysis, String](heap => ProfilingAnalysis(proj, counters, heap, globalHeap = true))(run).result
      else run(ProfilingAnalysis(proj, counters, globalHeap = false))
    val result = NjrTests.withTimeout(runAll())
    val millis = (System.nanoTime() - start) / 1000000
    recording.stop()
    recording.close()
    val outcome = result match
      case Right(Some(o)) => o
      case Right(None) => "timeout"
      case Left(e) => s"error: $e"
    // the counters are not synchronized with the analysis thread, which has stopped (or is about to)
    val text = report(b, counters, outcome, millis, m => !proj.isLibraryType(m.classFile.thisType))
    Files.writeString(File(profileDir, s"${b.id}.txt").toPath, text)
    text

class NjrProfilingTest extends AnyFunSuite:
  for b <- NjrTests.benchmarks if NjrTests.selection.isDefined do
    test(s"profile ${b.id}"):
      info(NjrProfiling.profile(b).linesIterator.take(9).mkString("\n"))
