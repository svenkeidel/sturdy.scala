package sturdy.fix

import sturdy.effect.RecurrentCall
import sturdy.values.*

import scala.util.Random
import scala.math.Ordering.Implicits.infixOrderingOps

/** Randomized differential test of the stacks of `sturdy.fix`: random recursive programs over finite sets, analyzed
 * with an iteration strategy and compared against the least fixpoint of the collecting semantics. */
object StackedFramesSoundness:
  val N = 4

  enum Branch:
    /** returns {(x + k) % N | x ∈ in} */
    case Ret(k: Int)
    /** calls g with in-state {(x + k) % N | x ∈ in, x % m == 0} and returns the result shifted by post */
    case Call(g: Int, k: Int, m: Int, post: Int)
  import Branch.*

  type Program = Vector[List[Branch]]

  def show(p: Program): String =
    p.zipWithIndex.map { (bs, i) => s"f$i(x) = " + bs.map {
      case Ret(k) => s"x+$k"
      case Call(g, k, m, post) => s"(if x%$m==0 then f$g(x+$k)+$post)"
    }.mkString(" | ") }.mkString("\n")

  def shift(s: Set[Int], k: Int) = s.map(x => (x + k) % N)

  /** least fixpoint of the collecting semantics, per element of the in-state */
  def concrete(p: Program): Map[(Int, Int), Set[Int]] =
    var tbl = Map[(Int, Int), Set[Int]]().withDefaultValue(Set())
    var changed = true
    while changed do
      changed = false
      for f <- p.indices; x <- 0 until N do
        val r = p(f).flatMap {
          case Ret(k) => Set((x + k) % N)
          case Call(g, k, m, post) => if x % m == 0 then shift(tbl((g, (x + k) % N)), post) else Set()
        }.toSet
        if r != tbl((f, x)) then { tbl += (f, x) -> r; changed = true }
    tbl

  given Join[Set[Int]] = (a, b) => if b.subsetOf(a) then MaybeChanged.Unchanged(a) else MaybeChanged.Changed(a ++ b)
  given Widen[Set[Int]] = (a, b) => if b.subsetOf(a) then MaybeChanged.Unchanged(a) else MaybeChanged.Changed(a ++ b)
  given Finite[Int] = new Finite[Int] {}
  given Finite[Unit] = new Finite[Unit] {}

  /** In-state: the current argument. Out-state: none. */
  class ArgState extends State:
    type In = Set[Int]
    type Out = Unit
    type All = Set[Int]
    var arg: Set[Int] = Set()
    def getAllState = arg
    def setAllState(st: All) = arg = st
    def getInState(dom: Any) = arg
    def setInState(dom: Any, in: In) = arg = in
    def getOutState(dom: Any) = ()
    def setOutState(dom: Any, out: Out) = ()
    def setOutStateNonMonotonically(dom: Any, out: Out) = ()
    def joinIn[Body](using j: Join[Body])(dom: Any): Join[(Body, In)] = (a, b) =>
      val bb = Join(a._1, b._1); val ii = Join(a._2, b._2)
      if bb.hasChanged || ii.hasChanged then MaybeChanged.Changed((bb.get, ii.get)) else MaybeChanged.Unchanged((bb.get, ii.get))
    def widenIn[Body](using w: Widen[Body])(dom: Any): Widen[(Body, In)] = (a, b) =>
      val bb = Widen(a._1, b._1); val ii = Widen(a._2, b._2)
      if bb.hasChanged || ii.hasChanged then MaybeChanged.Changed((bb.get, ii.get)) else MaybeChanged.Unchanged((bb.get, ii.get))
    def stackWiden(dom: Any): StackWidening[In] = (_, call) => MaybeChanged.Unchanged(call)
    def joinOut[Body](using j: Join[Body])(dom: Any): Join[(Body, Out)] = (a, b) => Join(a._1, b._1).map((_, ()))
    def widenOut[Body](using w: Widen[Body])(dom: Any): Widen[(Body, Out)] = (a, b) => Widen(a._1, b._1).map((_, ()))

  def analyze(p: Program, config: StackConfig, strategy: String, top: Int, in: Set[Int]): Set[Int] =
    given st: ArgState = new ArgState
    val phi = notContextSensitive[Int, Set[Int], Combinator[Int, Set[Int]]] {
      strategy match
        case "innermost" => iter.innermost[Int, Set[Int], Unit](config)
        case "outermost" => iter.outermost[Int, Set[Int], Unit](config)
        case "topmost" => iter.topmost[Int, Set[Int], Unit](config)
    }
    val fix = phi.fixpoint { (rec: Int => Set[Int]) ?=> (f: Int) =>
      val myIn = st.arg
      val r = p(f).flatMap {
        case Ret(k) => shift(myIn, k)
        case Call(g, k, m, post) =>
          st.arg = shift(myIn.filter(_ % m == 0), k)
          val res = try rec(g) catch { case _: RecurrentCall => Set() }
          st.arg = myIn
          shift(res, post)
      }.toSet
      r
    }
    st.arg = in
    fix(top)

  var maxFuns = 3
  def randomProgram(rnd: Random): Program =
    val nf = 1 + rnd.nextInt(maxFuns)
    Vector.fill(nf)(List.fill(1 + rnd.nextInt(3)) {
      if rnd.nextInt(4) == 0 then Ret(rnd.nextInt(N))
      else Call(rnd.nextInt(nf), rnd.nextInt(N), 1 + rnd.nextInt(2), rnd.nextInt(N))
    })

  def main(args: Array[String]): Unit =
    val rnd = new Random(args.headOption.map(_.toLong).getOrElse(1L))
    if args.length > 1 then maxFuns = args(1).toInt
    val configs = List(
      "StackedCfgNodes()" -> StackConfig.StackedCfgNodes(),
      "StackedCfgNodes(readPriorOutput = false)" -> StackConfig.StackedCfgNodes(readPriorOutput = false),
      "StackedCfgNodes(onlyWriteInCacheWhenRecurrent = false)" -> StackConfig.StackedCfgNodes(onlyWriteInCacheWhenRecurrent = false),
      "StackedStates()" -> StackConfig.StackedStates())
    var found = Map[(String, String), (Program, Set[Int], Set[Int], Set[Int])]()
    for i <- 0 until 20000 do
      val p = randomProgram(rnd)
      val conc = concrete(p)
      val in = Set.tabulate(1 + rnd.nextInt(2))(_ => rnd.nextInt(N))
      val expected = in.flatMap(x => conc((0, x)))
      for (cname, c) <- configs; s <- List("innermost", "outermost", "topmost") do
        val res = try Some(analyze(p, c, s, 0, in)) catch { case e: Throwable => None }
        res match
          case Some(r) if !expected.subsetOf(r) =>
            val prev = found.get((cname, s))
            if prev.forall(x => (x._1.map(_.size).sum, x._1.size) > (p.map(_.size).sum, p.size)) then found += (cname, s) -> (p, in, expected, r)
          case _ =>
    for ((cname, s), (p, in, expected, r)) <- found.toList.sortBy(_._1) do
      println(s"=== UNSOUND: $s with $cname, in-state of f0 = $in")
      println(show(p))
      println(s"expected ⊇ $expected, got $r")
    if found.isEmpty then println("no counterexample found")

/** The smallest counterexample for the default configuration `StackedCfgNodes()`, with a trace of the stack. */
object StackedFramesCounterexample:
  import StackedFramesSoundness.*, Branch.*
  def main(args: Array[String]): Unit =
    // f0(x) = x+2 | f1(x)+3
    // f1(x) = (if x%2==0 then f1(x+2)+3) | f0(x)
    val p: Program = Vector(List(Ret(2), Call(1, 0, 1, 3)), List(Call(1, 2, 2, 3), Call(0, 0, 1, 0)))
    println(show(p))
    println(s"collecting semantics f0({1}) = ${concrete(p)((0, 1))}")
    for s <- List("innermost", "outermost", "topmost") do
      println(s"StackedStates   $s: ${analyze(p, StackConfig.StackedStates(), s, 0, Set(1))}")
    Fixpoint.DEBUG = true
    for s <- List("innermost", "outermost", "topmost") do
      println(s"--- StackedCfgNodes $s")
      println(s"StackedCfgNodes $s: ${analyze(p, StackConfig.StackedCfgNodes(), s, 0, Set(1))}")
