package sturdy.language.bytecode

import org.opalj.br.analyses.Project
import org.opalj.br.{ClassType, Method, MethodDescriptor}
import sturdy.language.bytecode.QualitasCallGraphs.*
import sturdy.language.bytecode.abstractions.{Addr, Site}
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.analyses.AbstractInterpreter.{AbstractObject, Value}

import java.io.{File, PrintWriter}
import java.net.URL
import scala.collection.mutable

// The composition of the heap of the constant analysis on Qualitas projects (diagnostics for trimming the heap).
// For every address of the final heap: what it is (kind of address, allocation site, field), its value, how often the
// analysis read it (over all rounds) and in which rounds it changed. Also the call graph, as QualitasCallGraphs.
//
// Usage: Test/runMain sturdy.language.bytecode.HeapComposition <out-dir> <project>...
object HeapComposition:
  class HeapStatsAnalysis(proj: Project[URL], initStore: Map[abstractions.Addr, Value]) extends CallGraphAnalysis(proj, initStore):
    val reads = mutable.HashMap[Addr, Long]()
    private val previous = store.readListener
    store.readListener = a =>
      reads(a) = reads.getOrElse(a, 0L) + 1
      if previous != null then previous(a)
    // the heap at the end of each round
    val snapshots = mutable.ArrayBuffer[Map[Addr, Value]]()
    override def roundStarted(r: Int): Unit =
      if r > 1 then snapshots += store.getState
      super.roundStarted(r)
    override def roundsFinished(): Unit =
      snapshots += store.getState
      super.roundsFinished()

  def isLib(proj: Project[URL], ct: ClassType): Boolean = proj.isLibraryType(ct)

  // the allocation site of an object or array, classified
  def siteCategory(proj: Project[URL], s: Site): String = s match
    case Site.Instruction(m, pc) if m != null =>
      val owner = if isLib(proj, m.classFile.thisType) then "lib" else "app"
      val mnemonic = m.body.flatMap(b => Option(b.instructions(pc))).map(_.mnemonic).getOrElse("?")
      s"Instruction[$owner:$mnemonic]"
    case Site.Instruction(_, _) => "Instruction[null]"
    case Site.FieldInitialization(s, _) => siteCategory(proj, s)
    case Site.ArrayElementInitialization(s, _) => siteCategory(proj, s)
    case Site.Box(a) => s"Box/${siteCategory(proj, a)}"
    case Site.LibraryView(k, a) => s"LibraryView[${k.productPrefix}]/${siteCategory(proj, a)}"
    case Site.BuilderVersion(b, _) => s"BuilderVersion/${siteCategory(proj, b)}"
    case Site.MethodHandleObject(k, _, _, _) => s"MethodHandleObject[${k.productPrefix}]"
    case s => s.productPrefix

  def valueKind(v: Value): String = v match
    // the numbers are unit values (abstractions.Numbers)
    case Value.Int32(_) | Value.Int64(_) | Value.Float32(_) | Value.Float64(_) => "num:top"
    case Value.TopValue => "top"
    case Value.Void => "void"
    case Value.ReferenceValue(r) =>
      if r.objects.isEmpty && r.arrays.isEmpty then
        if r.unknown then (if r.maybeNull then "ref:unknown+null" else "ref:unknown") else "ref:null"
      else
        val n = r.objects.size + r.arrays.size
        val size = if n == 1 then "1" else if n <= 4 then "2-4" else if n <= 16 then "5-16" else ">16"
        s"ref:pts$size${if r.unknown then "+unknown" else ""}"

  def main(argv: Array[String]): Unit =
    val out = File(argv.head)
    out.mkdirs()
    for p <- argv.tail do
      val conf = readConf(p)
      val proj = loadProject(conf)
      val main = proj.classFile(ClassType(conf.main.replace('.', '/'))).flatMap(_.findMethod("main", MethodDescriptor("([Ljava/lang/String;)V"))).get
      val (status, interpOpt, millis) = analyze(proj, main, HeapStatsAnalysis(_, _))
      val interp = interpOpt.get.asInstanceOf[HeapStatsAnalysis]
      status match
        case Status.Completed(_) => if interp.snapshots.isEmpty then interp.snapshots += interp.store.getState
        case _ => interp.snapshots += interp.store.getState
      println(s"[$p] $status after $millis ms, ${interp.snapshots.size} snapshots")
      val heap = interp.snapshots.last
      // the first round in which the address had its final value / appeared
      def firstRound(a: Addr) = interp.snapshots.indexWhere(_.contains(a)) + 1
      def changes(a: Addr) = interp.snapshots.indices.drop(1).count(i => interp.snapshots(i - 1).get(a) != interp.snapshots(i).get(a))
      def lastChange(a: Addr) =
        val v = heap(a)
        interp.snapshots.indexWhere(_.get(a).contains(v)) + 1

      val w = PrintWriter(File(out, s"$p.heap.tsv"))
      try
        w.println("addr\tsite\tdeclClass\tdeclLib\tfield\tfieldType\tvalue\treads\tfirstRound\tfinalRound\tchanges\tobjects\tarrays\tunknown\tnull\tobjClasses\taddr")
        for (a, v) <- heap do
          val (kind, site, decl, field, ftype) = a match
            case Addr.Field(s, id) => ("Field", siteCategory(proj, s), id.declaringClass, id.name, id.fieldType.toJava)
            case Addr.Static(id) => ("Static", "-", id.declaringClass, id.name, id.fieldType.toJava)
            case Addr.Contents(s, slot) => ("Contents", siteCategory(proj, s), null, slot.toString, "")
            case Addr.ArrayElement(s, d) => ("ArrayElement", siteCategory(proj, s), null, s"[dim $d]", "")
            case Addr.Object(s) => ("Object", siteCategory(proj, s), null, "", "")
            case Addr.Array(s) => ("Array", siteCategory(proj, s), null, "", "")
          val (no, na, unk, nul, classes) = v match
            case Value.ReferenceValue(r) => (r.objects.size, r.arrays.size, r.unknown, r.maybeNull,
              (r.objects.map(_.cls.thisType.toJava) ++ r.arrays.map(_.arrayType.toJava)).toSeq.sorted.take(5).mkString(","))
            case _ => (0, 0, false, false, "")
          w.println(Seq(kind, site, Option(decl).map(_.toJava).getOrElse(""), Option(decl).map(isLib(proj, _)).getOrElse(""),
            field, ftype, valueKind(v), interp.reads.getOrElse(a, 0L), firstRound(a), lastChange(a), changes(a),
            no, na, unk, nul, classes, a.toString.take(400).replace('\t', ' ').replace('\n', ' ')).mkString("\t"))
      finally w.close()

      // the abstract objects that the values of the heap point to
      val objects = mutable.HashSet[AbstractObject]()
      heap.valuesIterator.foreach:
        case Value.ReferenceValue(r) => objects ++= r.objects
        case _ => ()
      val ow = PrintWriter(File(out, s"$p.objects.tsv"))
      try
        ow.println("site\tclass\tclassLib\tfields")
        for o <- objects do
          val site = o.oid.addrs.toSeq match
            case Seq(Addr.Object(s)) => siteCategory(proj, s)
            case as => s"joined(${as.size})"
          ow.println(Seq(site, o.cls.thisType.toJava, isLib(proj, o.cls.thisType), o.fields.size).mkString("\t"))
      finally ow.close()

      val rw = PrintWriter(File(out, s"$p.rounds.tsv"))
      try
        rw.println("round\tentries\tchanged")
        var prev = Map[Addr, Value]()
        for (s, i) <- interp.snapshots.zipWithIndex do
          rw.println(s"${i + 1}\t${s.size}\t${s.count((a, v) => !prev.get(a).contains(v))}")
          prev = s
      finally rw.close()

      val ew = PrintWriter(File(out, s"$p.edges.tsv"))
      try
        val edges = status match
          case Status.Completed(_) => interp.edges
          case _ => interp.allEdges
        for (caller, pc, callee, abs) <- edges.toSeq.map(e => (show(e._1), e._2, show(e._3), e._3.isAbstract)).distinct.sorted do
          ew.println(s"$caller\t$pc\t$callee\t${if abs then "abstract" else ""}")
      finally ew.close()
      // the edges of all rounds (diagnostics for the edges of the final round)
      val aw = PrintWriter(File(out, s"$p.alledges.tsv"))
      try
        for (caller, pc, callee, abs) <- interp.allEdges.toSeq.map(e => (show(e._1), e._2, show(e._3), e._3.isAbstract)).distinct.sorted do
          aw.println(s"$caller\t$pc\t$callee\t${if abs then "abstract" else ""}")
      finally aw.close()
      // what the invoke instructions saw as receivers (all rounds)
      val vw = PrintWriter(File(out, s"$p.receivers.tsv"))
      try
        for ((m, pc), r) <- interp.receivers.toSeq.sortBy((k, _) => (show(k._1), k._2)) do
          vw.println(Seq(show(m), pc, r.declared, r.unknown, r.maybeNull, r.onlyNull, r.objects, r.views).mkString("\t"))
      finally vw.close()
      val mw = PrintWriter(File(out, s"$p.meta.tsv"))
      try
        mw.println(s"status\t$status")
        mw.println(s"millis\t$millis")
        mw.println(s"outcome\t${interp.outcome}")
        mw.println(s"heapEntries\t${heap.size}")
        mw.println(s"objects\t${objects.size}")
      finally mw.close()
