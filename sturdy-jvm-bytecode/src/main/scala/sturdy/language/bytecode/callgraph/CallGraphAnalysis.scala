package sturdy.language.bytecode.callgraph

import org.opalj.br.analyses.Project
import org.opalj.br.analyses.Project.JavaClassFileReader
import org.opalj.br.{ClassFile, ClassType, Method, MethodDescriptor}
import sturdy.effect.except.AbstractSturdyException
import sturdy.language.bytecode.abstractions
import sturdy.language.bytecode.abstractions.{Site, StaticMethodDeclaration}
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.generic.FixIn

import java.io.File
import java.net.URL
import scala.collection.mutable

// The call graph of the abstract interpreter (AbstractInterpreter.Instance with a global heap). Every invocation of a
// method by the analysis (GenericInterpreter.invoke, including the static initializers it runs and the library
// methods it resolves) at an instruction is recorded as an edge (caller, pc of the call site, callee). A call on an
// unknown object (e.g., a library object), which the analysis does not resolve, is an edge to its declared target.
//
// The analysis runs in rounds until the global heap is stable (AbstractInterpreter.inRounds). With
// Opts.cacheAcrossRounds, the final round does not recompute the reused cache entries, so the edges are recorded per
// computation of a fixpoint node and joined per cache entry; the edges of removed cache entries are removed. Without
// it, each round runs in a new instance, and the edges of the instance of the final round are the call graph.
object CallGraphAnalysis:
  // (caller, pc of the call site in the caller, callee)
  type Edge = (Method, Int, Method)

  class Instance(proj: Project[URL], initStore: Map[abstractions.Addr, AbstractInterpreter.Value] = Map())
    extends AbstractInterpreter.Instance(proj, initStore, globalHeap = true):
    private val logging = sturdy.util.Opts.cacheAcrossRounds
    private val logs = mutable.HashMap[(FixIn, Any), mutable.HashSet[Edge]]()
    // the edges of the final fixpoint (complete once the rounds finished)
    val edges: mutable.HashSet[Edge] = mutable.HashSet()
    // all edges recorded in any round (the call graph of an analysis that does not complete)
    val allEdges: mutable.HashSet[Edge] = mutable.HashSet()
    private var current: mutable.HashSet[Edge] = edges
    @volatile var round = 0
    // how the analysis of main ended (in the last round)
    var outcome = ""

    // statistics per round (see RoundStats); the round in progress is `currentRoundStats`
    val roundStats = mutable.ArrayBuffer[RoundStats]()
    private val created = System.nanoTime()
    private var roundStart = created
    // the distinct edges recorded in the current round (by computations of the round, not by reused cache entries),
    // and those of them that no earlier round recorded
    private val roundEdges = mutable.HashSet[Edge]()
    private var roundNew = 0
    private var roundRemoved = 0
    private var roundChanged = 0
    private var roundEntries = 0L

    override def roundStarted(r: Int): Unit =
      if round > 0 then roundStats += currentRoundStats
      round = r
      roundStart = System.nanoTime()
      roundEdges.clear()
      roundNew = 0
      roundRemoved = 0
      roundChanged = 0
      roundEntries = 0

    // the statistics of all rounds, including the current (or last) one
    def allRoundStats: Seq[RoundStats] = (roundStats :+ currentRoundStats).toSeq

    // the statistics of the current round so far: with the cache entries removed and the addresses changed after it
    // once the next round starts
    def currentRoundStats: RoundStats =
      RoundStats(round, (roundStart - created) / 1000000, (System.nanoTime() - roundStart) / 1000000, roundEntries,
        roundEdges.size, roundNew, allEdges.size, roundChanged, roundRemoved)

    override def startNextRound(changed: Seq[Any]): Unit =
      roundChanged = changed.size
      super.startNextRound(changed)

    private def record(e: Edge): Unit =
      current += e
      if roundEdges.add(e) && allEdges.add(e) then roundNew += 1

    // diagnostics for timeouts: how often the analysis enters each method (over all rounds), and the stack of the
    // methods it is analyzing
    val entries = mutable.HashMap[Method, Int]()
    @volatile var methodStack: List[Method] = Nil

    override def enterMethod_open(pc: Int, mth: Method)(using Fixed): Unit =
      entries(mth) = entries.getOrElse(mth, 0) + 1
      roundEntries += 1
      methodStack = mth :: methodStack
      try enterMethod_open0(pc, mth)
      finally methodStack = methodStack.drop(1)

    private def enterMethod_open0(pc: Int, mth: Method)(using Fixed): Unit =
      if !logging then super.enterMethod_open(pc, mth)
      else
        val dom = FixIn.Jump(pc, mth, invocationContext)
        val key = (dom, effectStack.getInState(dom))
        val saved = current
        current = mutable.HashSet()
        try super.enterMethod_open(pc, mth)
        finally
          val log = current
          current = saved
          logs.getOrElseUpdate(key, mutable.HashSet()) ++= log

    override protected def cacheEntryRemoved(dom: FixIn, in: Any): Unit =
      roundRemoved += 1
      if logging then logs.remove((dom, in))

    override def roundsFinished(): Unit =
      logs.valuesIterator.foreach(edges ++= _)

    override def invoke(mth: Method, args: Seq[AbstractInterpreter.Value])(using site: Site)(using Fixed): AbstractInterpreter.Value =
      site match
        case Site.Instruction(caller, pc) if caller != null =>
          record((caller, pc, mth))
        case _ => ()
      super.invoke(mth, args)

    // a call on an unknown object (e.g., println on System.out) is an edge to the method that the invoke instruction
    // resolves to (its declared target), as the analysis does not know the receiver
    override protected def unknownReceiverCall(site: Site, staticMethod: StaticMethodDeclaration): Unit =
      site match
        case Site.Instruction(caller, pc) if caller != null =>
          project.resolveMethodReference(staticMethod.declaringClass, staticMethod.name, staticMethod.descriptor,
              forceLookupInSuperinterfacesOnFailure = true).foreach: mth =>
            record((caller, pc, mth))
        case _ => ()

  // The statistics of a round: its start and duration (ms since the instance was created), the number of method
  // entries it analyzed (enterMethod_open, including reanalysis in the fixpoint iteration), the distinct edges it
  // recorded (computations of the round; with Opts.cacheAcrossRounds, the reused cache entries record none), how many
  // of them no earlier round recorded, all edges recorded so far, and, after the round, the number of addresses of the
  // global state whose value changed in it and the number of cache entries removed because they read one of them
  // (Opts.cacheAcrossRounds).
  final case class RoundStats(round: Int, startMillis: Long, millis: Long, methodEntries: Long, edges: Int,
                              newEdges: Int, allEdges: Int, changedAddresses: Int, removedEntries: Int):
    def tsv: String = productIterator.mkString("\t")

  object RoundStats:
    val header: String = "round\tstart_ms\tms\tmethod_entries\tedges\tnew_edges\tall_edges\tchanged_addresses\tremoved_cache_entries"

  enum Status:
    case Completed(rounds: Int)
    case Timeout(round: Int)
    case Crashed(reason: String)

  // the outcome of an analysis: its status, the instance of its last round (if it started), and its duration
  final case class Result[I <: Instance](status: Status, instance: Option[I], millis: Long):
    // the edges of the final fixpoint of a completed analysis, otherwise all edges of the rounds that it ran
    def edges: collection.Set[Edge] = instance match
      case None => Set.empty
      case Some(i) => status match
        case Status.Completed(_) => i.edges
        case _ => i.allEdges

  // Analyzes `main` (a method `static void main(String[])`) with an argument array of unknown length whose elements are
  // unknown non-null strings, in a thread with a stack of 1 GB, for at most `timeoutSeconds` (no limit if <= 0).
  // `sample` is called every 10 seconds while the analysis runs, with the seconds since the start and the instance of
  // the current round (e.g., to sample its methodStack).
  def analyzeMain[I <: Instance](proj: Project[URL], main: Method, timeoutSeconds: Int,
                                 mk: (Project[URL], Map[abstractions.Addr, AbstractInterpreter.Value]) => I,
                                 sample: (Long, I) => Unit = (_: Long, _: I) => ()): Result[I] =
    val start = System.nanoTime()
    @volatile var last: Option[I] = None
    def run(interp: I): Unit =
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
    def lastRound = last.map(_.round).getOrElse(0)
    @volatile var result: Option[Status] = None
    val thread = Thread(null, () => result = Some(
      try
        val rounds = AbstractInterpreter.inRounds(heap => { val i = mk(proj, heap); last = Some(i); i })(run)
        Status.Completed(rounds.rounds)
      catch
        case _: InterruptedException => Status.Timeout(lastRound)
        case t: Throwable => Status.Crashed(s"$t ${t.getStackTrace.take(8).mkString(" <- ")}".take(1500))
    ), "sturdy-callgraph", 1L << 30)
    thread.start()
    val deadline = if timeoutSeconds > 0 then start + timeoutSeconds * 1000000000L else Long.MaxValue
    while thread.isAlive && System.nanoTime() < deadline do
      thread.join(math.max(1L, math.min(10000L, (deadline - System.nanoTime()) / 1000000)))
      if thread.isAlive then last.foreach(i => sample((System.nanoTime() - start) / 1000000000, i))
    if thread.isAlive then
      thread.interrupt()
      thread.join(60000)
    val millis = (System.nanoTime() - start) / 1000000
    val timedOut = timeoutSeconds > 0 && millis >= timeoutSeconds * 1000L
    val status = result match
      case Some(Status.Crashed(_)) if thread.isInterrupted || timedOut => Status.Timeout(lastRound)
      case Some(s) => s
      case None => Status.Timeout(lastRound)
    Result(status, last, millis)

  // the method `static void main(String[])` of a class (in the notation of Java, e.g., "pkg.Main")
  def mainMethod(proj: Project[URL], mainClass: String): Method =
    proj.classFile(ClassType(mainClass.replace('.', '/'))).flatMap(_.findMethod("main", MethodDescriptor("([Ljava/lang/String;)V")))
      .getOrElse(sys.error(s"no method main(String[]) in $mainClass"))

  // The class files of a JDK, given its jar and jmod files or its directory: for a JDK with modules, the class files
  // of the java.* modules, for a JDK 8, those of rt.jar, jce.jar, jsse.jar and charsets.jar. If none of these exist,
  // those of all jars.
  def jdkFiles(jdk: File): Seq[File] =
    def all(f: File): Seq[File] =
      if f.isDirectory then Option(f.listFiles()).toSeq.flatten.sortBy(_.getName).flatMap(all)
      else if f.getName.endsWith(".jar") || f.getName.endsWith(".jmod") then Seq(f)
      else Seq()
    jdkFiles(all(jdk))

  def jdkFiles(files: Seq[File]): Seq[File] =
    val jmods = files.filter(f => f.getName.startsWith("java.") && f.getName.endsWith(".jmod")).sortBy(_.getName)
    val jdk8 = Seq("rt.jar", "jce.jar", "jsse.jar", "charsets.jar").flatMap(j => files.find(_.getName == j))
    if jmods.nonEmpty then jmods
    else if jdk8.nonEmpty then jdk8
    else files.filter(_.getName.endsWith(".jar"))

  def readClassFiles(files: Seq[File]): Seq[(ClassFile, URL)] =
    files.flatMap(f => JavaClassFileReader().ClassFiles(f))

  // The project of a program: the classes of the JDK take precedence (as on the JVM), then the classes of the jars in
  // their order. The classes of the jars for which `isApplication` holds are analyzed, all other classes are library
  // code, for which the analysis uses its models and summaries.
  def loadProject(jars: Seq[File], jdk: Seq[(ClassFile, URL)], isApplication: ClassFile => Boolean = _ => true): Project[URL] =
    jars.filterNot(_.exists).foreach(j => sys.error(s"missing jar $j"))
    val jdkTypes = jdk.iterator.map(_._1.thisType).toSet
    val seen = mutable.HashSet[ClassType]()
    val classes = jars.distinct.flatMap(j => JavaClassFileReader().ClassFiles(j)).filter: (cf, _) =>
      !jdkTypes.contains(cf.thisType) && seen.add(cf.thisType)
    val (app, lib) = classes.partition((cf, _) => isApplication(cf))
    Project(app, lib ++ jdk, true, Iterable.empty, (_, _) => ())

  // the method in the notation of the ground truths and of JCG: "pkg.Class: ret name(param,...)"
  def show(m: Method): String =
    s"${m.classFile.thisType.toJava}: ${m.returnType.toJava} ${m.name}(${m.parameterTypes.map(_.toJava).mkString(",")})"
