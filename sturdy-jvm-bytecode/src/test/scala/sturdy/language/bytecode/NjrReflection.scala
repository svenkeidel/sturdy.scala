package sturdy.language.bytecode

import org.opalj.br.{ClassType, Method}
import org.opalj.br.instructions.MethodInvocationInstruction
import sturdy.Soundness
import sturdy.language.bytecode.abstractions.Site
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.analyses.AbstractInterpreter.Value as AValue
import sturdy.language.bytecode.concrete.ConcreteInterpreter
import sturdy.language.bytecode.concrete.ConcreteInterpreter.Value as CValue
import sturdy.language.bytecode.ValuePrinting.*


// The reflective calls of the application of a benchmark, and how far the constant analysis resolves them (reported by
// NjrSoundnessTest in reflection.tsv and in the report).
//
// The reflective calls are the invoke instructions of application methods that call
//   - lookups by name: Class.forName, ClassLoader.loadClass, Class.getMethod/getDeclaredMethod, getField/getDeclaredField,
//     getConstructor/getDeclaredConstructor; their target is the result of the call,
//   - uses of reflective objects: Class.newInstance, Constructor.newInstance, Method.invoke; their target is the
//     receiver (the class, constructor or method object).
//
// Statically, a call is resolved if the abstract target (the join of the states that the analysis recorded) is a set of
// known objects (classes, members, or exceptions only if the call always throws), partially resolved if it may also be
// an unknown object, and unresolved if it is only an unknown object. The kind of the name of a lookup is the abstraction
// of its string argument: string literals, computed strings (Site.ComputedString), or strings whose content the analysis
// does not know.
//
// Dynamically, the concrete interpreter records for every execution of a reflective call whether the concrete target is
// described by one of the known abstract objects of the target (the recall of the resolution: the calls whose concrete
// target the analysis knows, not only as an unknown object).
object NjrReflection:
  enum Kind:
    case Lookup, Use

  case class Call(cls: String, name: String, kind: Kind):
    def label: String = s"$cls.$name"

  private val calls: Seq[Call] =
    Seq("forName", "getMethod", "getDeclaredMethod", "getField", "getDeclaredField", "getConstructor", "getDeclaredConstructor")
      .map(Call("Class", _, Kind.Lookup)) ++
    Seq(Call("ClassLoader", "loadClass", Kind.Lookup), Call("Class", "newInstance", Kind.Use),
      Call("Constructor", "newInstance", Kind.Use), Call("Method", "invoke", Kind.Use))

  private val classes = Map("Class" -> ClassType.Class, "ClassLoader" -> ClassType("java/lang/ClassLoader"),
    "Constructor" -> ClassType("java/lang/reflect/Constructor"), "Method" -> ClassType("java/lang/reflect/Method"))

  // the reflective call of an invoke instruction (loadClass also of subclasses of ClassLoader)
  def call(inst: MethodInvocationInstruction): Option[Call] =
    calls.find: c =>
      inst.name == c.name && (inst.declaringClass == classes(c.cls) ||
        (c.cls == "ClassLoader" && inst.methodDescriptor.toJVMDescriptor == "(Ljava/lang/String;)Ljava/lang/Class;"))

  // a reflective call site of the application
  case class SiteStats(method: Method, pc: Int, call: Call, nameKind: String, status: String, targets: String,
                       var executions: Long = 0, var described: Long = 0)

  private def reflectiveInstructions(m: Method): Iterator[(Int, MethodInvocationInstruction, Call)] =
    m.body.iterator.flatMap(_.iterator.collect:
      case pci if pci.instruction.isInstanceOf[MethodInvocationInstruction] =>
        val i = pci.instruction.asInstanceOf[MethodInvocationInstruction]
        call(i).map(c => (pci.pc, i, c))
    .flatten)

  // the abstract target of the call at the pc, None if the analysis did not record it
  def abstractTarget(analysis: RecordingAnalysis, m: Method, pc: Int, i: MethodInvocationInstruction, c: Call): Option[AValue] =
    val states = Option(analysis.states.get(m))
    c.kind match
      case Kind.Lookup =>
        val next = i.indexOfNextInstruction(pc)(using m.body.get)
        states.flatMap(_.get(next)).flatMap(_.stack.headOption)
      case Kind.Use =>
        states.flatMap(_.get(pc)).flatMap(_.stack.lift(i.methodDescriptor.parametersCount))

  // the abstraction of the string argument of a lookup (the first parameter of type String)
  private def nameKind(analysis: RecordingAnalysis, m: Method, pc: Int, i: MethodInvocationInstruction): String =
    val params = i.methodDescriptor.parameterTypes
    val index = params.indexWhere(_ == ClassType.String)
    if index < 0 then "-"
    else Option(analysis.states.get(m)).flatMap(_.get(pc)).flatMap(_.stack.lift(params.size - 1 - index)) match
      case None => "-"
      case Some(AValue.ReferenceValue(r)) =>
        val kinds = r.objects.toSeq.map(o => AbstractInterpreter.objectSite(o) match
          case Some(Site.StringLiteral(_)) => "literal"
          case Some(Site.ComputedString(p)) => if p.exact.isDefined then "computed exact" else "computed pattern"
          case _ => "unknown") ++ Option.when(r.unknown)("unknown")
        val distinct = kinds.distinct.sorted
        if distinct.isEmpty then "null" else distinct.mkString("+")
      case Some(_) => "unknown"

  // the known objects of an abstract target, and whether it may be an unknown object
  private def known(a: AValue): (Set[AbstractInterpreter.AbstractObject], Boolean) = a match
    case AValue.ReferenceValue(r) => (r.objects, r.unknown)
    case _ => (Set(), true)

  def analyze(analysis: RecordingAnalysis): Seq[SiteStats] =
    val methods = analysis.project.allProjectClassFiles.filterNot(cf => analysis.project.isLibraryType(cf.thisType))
      .flatMap(_.methods).toSeq
    for
      m <- methods
      (pc, i, c) <- reflectiveInstructions(m).toSeq
    yield
      val reached = Option(analysis.states.get(m)).exists(_.contains(pc))
      val target = abstractTarget(analysis, m, pc, i, c)
      val status = (reached, target) match
        case (false, _) => "unreached"
        case (true, None) => "throws"
        case (true, Some(a)) => known(a) match
          case (objs, false) if objs.nonEmpty => "resolved"
          case (objs, true) if objs.nonEmpty => "partial"
          case (_, false) => "null"
          case _ => "unresolved"
      val targets = target.map(showAbstract).getOrElse("").take(300)
      SiteStats(m, pc, c, if c.kind == Kind.Lookup then nameKind(analysis, m, pc, i) else "-", status, targets)

  // records the executions of the reflective calls in the concrete interpreter (see CheckingInterpreter.invoke)
  class Recorder(analysis: RecordingAnalysis, sites: Seq[SiteStats]):
    private val bySite = sites.map(s => (s.method, s.pc) -> s).toMap

    // a call of a use of a reflective object (before the call, which may throw)
    def recordCall(interp: ConcreteInterpreter.Instance, caller: Method, pc: Int, invoked: Method, args: Seq[CValue]): Unit =
      for s <- bySite.get((caller, pc)) if s.call.kind == Kind.Use && invoked.name == s.call.name do
        count(interp, s, caller, pc, args.headOption.getOrElse(CValue.TopValue))

    // the result of a lookup that returned normally
    def recordResult(interp: ConcreteInterpreter.Instance, caller: Method, pc: Int, invoked: Method, result: CValue): Unit =
      for s <- bySite.get((caller, pc)) if s.call.kind == Kind.Lookup && invoked.name == s.call.name do
        count(interp, s, caller, pc, result)

    private def count(interp: ConcreteInterpreter.Instance, s: SiteStats, caller: Method, pc: Int, concrete: CValue): Unit =
      s.executions += 1
      val inst = caller.body.get.instructions(pc).asInstanceOf[MethodInvocationInstruction]
      val describedByKnown = abstractTarget(analysis, caller, pc, inst, s.call).exists:
        case AValue.ReferenceValue(r) if r.objects.nonEmpty && !isNull(concrete) =>
          given Soundness[CValue, AValue] = AbstractInterpreterSoundness.valueSoundness(using interp)
          Soundness.isSound(concrete, AValue.ReferenceValue(r.copy(unknown = false, maybeNull = false))).isSound
        case _ => false
      if describedByKnown then s.described += 1

    private def isNull(c: CValue): Boolean = c match
      case CValue.ReferenceValue(ConcreteInterpreter.RefValue.Null) => true
      case CValue.ReferenceValue(_) => false
      case _ => true
