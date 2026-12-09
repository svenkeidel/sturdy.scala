package sturdy.fix

import sturdy.effect.RecurrentCall
import sturdy.values.*

import scala.util.Random
import scala.math.Ordering.Implicits.infixOrderingOps

/** Randomized differential test of the stacks of `sturdy.fix`: random recursive programs over finite sets, analyzed
 * with an iteration strategy and compared against the least fixpoint of the collecting semantics. */
object StackedFramesSoundness:
  var N = 4
  var maxBranches = 3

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
    Vector.fill(nf)(List.fill(1 + rnd.nextInt(maxBranches)) {
      if rnd.nextInt(4) == 0 then Ret(rnd.nextInt(N))
      else Call(rnd.nextInt(nf), rnd.nextInt(N), 1 + rnd.nextInt(2), rnd.nextInt(N))
    })

  def main(args: Array[String]): Unit =
    val rnd = new Random(args.headOption.map(_.toLong).getOrElse(1L))
    if args.length > 1 then maxFuns = args(1).toInt
    if args.length > 2 then N = args(2).toInt
    if args.length > 3 then maxBranches = args(3).toInt
    val programs = if args.length > 4 then args(4).toInt else 20000
    var crashes = Map[String, Int]().withDefaultValue(0)
    val configs = List(
      "StackedCfgNodes()" -> StackConfig.StackedCfgNodes(),
      "StackedCfgNodes(readPriorOutput = false)" -> StackConfig.StackedCfgNodes(readPriorOutput = false),
      "StackedCfgNodes(onlyWriteInCacheWhenRecurrent = false)" -> StackConfig.StackedCfgNodes(onlyWriteInCacheWhenRecurrent = false),
      "StackedStates()" -> StackConfig.StackedStates())
    var found = Map[(String, String), (Program, Set[Int], Set[Int], Set[Int])]()
    for i <- 0 until programs do
      val p = randomProgram(rnd)
      val conc = concrete(p)
      val in = Set.tabulate(1 + rnd.nextInt(2))(_ => rnd.nextInt(N))
      val expected = in.flatMap(x => conc((0, x)))
      for (cname, c) <- configs; s <- List("innermost", "outermost", "topmost") do
        val res = try Some(analyze(p, c, s, 0, in)) catch { case e: Throwable => crashes += s"$cname $s: ${e.getClass.getSimpleName}" -> (crashes(s"$cname $s: ${e.getClass.getSimpleName}") + 1); None }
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
    for (k, n) <- crashes do println(s"crashed $n times: $k")

/** Counterexamples for the four bugs of `StackedFrames` that were fixed; each must now yield a sound result.
 * Run with `-DSTURDY_DEBUG_FIXPOINT=true` for a trace of the stack. */
object StackedFramesCounterexample:
  import StackedFramesSoundness.*, Branch.*
  val cases: List[(String, Program, StackConfig, String, Set[Int])] = List(
    // an out-cache entry was marked stable although its frame depended on a recurrent call of f0 further down the stack
    ("stable despite recurrent call below",
      Vector(List(Ret(2), Call(1, 0, 1, 3)), List(Call(1, 2, 2, 3), Call(0, 0, 1, 0))),
      StackConfig.StackedCfgNodes(), "topmost", Set(1)),
    // two instances of f0 share one out-cache entry: the inner one grew it after the outer one's recurrent call was answered
    ("entry shared by instances",
      Vector(List(Call(0, 0, 1, 1), Ret(0), Call(0, 2, 1, 2))),
      StackConfig.StackedCfgNodes(onlyWriteInCacheWhenRecurrent = false), "outermost", Set(1)),
    // f0 was marked stable although f1, called from it, popped unstable and was not analyzed again
    ("stable despite unstable callee",
      Vector(List(Call(1, 2, 2, 2), Ret(1), Call(0, 0, 2, 0)), List(Call(1, 0, 1, 1), Ret(3))),
      StackConfig.StackedCfgNodes(), "topmost", Set(0)),
    // a new frame of f0 ran with the current in-state {0}, but recurrent calls with in-states up to the in-cache {0,1}
    // were answered with its result
    ("frame runs with smaller in-state than the in-cache",
      Vector(List(Ret(1), Call(1, 1, 2, 2)), List(Call(0, 0, 1, 2))),
      StackConfig.StackedCfgNodes(onlyWriteInCacheWhenRecurrent = false), "topmost", Set(0)))

  def main(args: Array[String]): Unit =
    var ok = true
    for (name, p, config, strategy, in) <- cases do
      val expected = in.flatMap(x => concrete(p)((0, x)))
      val r = analyze(p, config, strategy, 0, in)
      val sound = expected.subsetOf(r)
      ok &&= sound
      println(s"--- $name: $strategy with $config, f0($in)")
      println(show(p))
      println(s"collecting semantics ${expected}, analysis $r: ${if sound then "sound" else "UNSOUND"}")
    if !ok then sys.exit(1)

/** A counterexample with an abstract interpreter whose calls depend on the answers of recursive calls (fifth bug): the
 * frame of f({1}) marked its out-cache entry stable, although a nested instance f({1,2}) grew the in-cache while it was
 * active; the request f({2}) then read the entry. */
object StackedFramesCounterexample2:
  import StackedFramesSoundness.{given, *}
  // main      = f({1}) ∪ f({2})
  // f({1})    = let a = f({1}) in {0} ∪ a ∪ (if 0 ∈ a then f({1,2}) ∩ {0} else ∅)
  // f(S ∋ 2)  = {0, 9}
  // The collecting semantics is f(1) = {0}, f(2) = {9}, main = {0, 9}.
  def run(config: StackConfig, strategy: String): Set[Int] =
    given st: ArgState = new ArgState
    val phi = notContextSensitive[Int, Set[Int], Combinator[Int, Set[Int]]] {
      strategy match
        case "innermost" => iter.innermost[Int, Set[Int], Unit](config)
        case "outermost" => iter.outermost[Int, Set[Int], Unit](config)
        case "topmost" => iter.topmost[Int, Set[Int], Unit](config)
    }
    def call(rec: Int => Set[Int], f: Int, in: Set[Int]): Set[Int] =
      val saved = st.arg
      st.arg = in
      try rec(f) catch { case _: RecurrentCall => Set() } finally st.arg = saved
    val fix = phi.fixpoint { (rec: Int => Set[Int]) ?=> (f: Int) =>
      val s = st.arg
      if f == 0 then call(rec, 1, Set(1)) ++ call(rec, 1, Set(2))
      else if s.isEmpty then Set()
      else if s == Set(1) then
        val a = call(rec, 1, Set(1))
        Set(0) ++ a ++ (if a.contains(0) then call(rec, 1, Set(1, 2)).intersect(Set(0)) else Set())
      else Set(0, 9)
    }
    fix(0)

  def main(args: Array[String]): Unit =
    var ok = true
    for (cname, c) <- List("StackedCfgNodes()" -> StackConfig.StackedCfgNodes(),
                           "StackedCfgNodes(onlyWriteInCacheWhenRecurrent = false)" -> StackConfig.StackedCfgNodes(onlyWriteInCacheWhenRecurrent = false),
                           "StackedStates()" -> StackConfig.StackedStates());
        s <- List("innermost", "outermost", "topmost") do
      val r = run(c, s)
      ok &&= Set(0, 9).subsetOf(r)
      println(s"$s with $cname: $r ${if Set(0, 9).subsetOf(r) then "sound" else "UNSOUND"}")
    if !ok then sys.exit(1)
