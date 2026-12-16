package sturdy.language.bytecode

import org.opalj.br.analyses.Project
import org.opalj.br.instructions.MethodInvocationInstruction
import org.opalj.br.{ArrayType, ClassType, Method, ReferenceType, Type}
import sturdy.data.noJoin
import sturdy.language.bytecode.abstractions.{Addr, AddrSet, Site, StringPattern}
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.analyses.AbstractInterpreter.{AbstractArray, AbstractCollection, AbstractMap, AbstractObject, Value}

import java.net.URL
import scala.collection.mutable

// The correctness of the models of JDK methods (analyses.AbstractJDKModels and the other models of the analysis)
// against a deep analysis of the same methods, see ModelCorrectnessTest.md.
//
// A probe is one call of a JDK method in a target method. Two analyses analyze the target: the analysis with the
// models, and a deep analysis that analyzes the bytecode of the JDK methods (and of all JDK methods they call; native
// methods keep their models). Both record, at the probe, the arguments and heap before the call, the outcomes of
// the call (the returned value or the thrown exception, each with the heap after the call), and the methods of the
// program that the JDK method calls back. The heaps are garbage collected with the receiver, the arguments and the
// returned value (or the thrown exception) as roots, and the observations of the two analyses are compared: the
// model must describe everything that the deep analysis computes.
object ModelCorrectness:
  type Heap = Map[Addr, Value]

  // what an analysis recorded at a probe
  final class ProbeRecord:
    // the arguments (with the receiver) and the heap before each evaluation of the call
    val before: mutable.ArrayBuffer[(Seq[Value], Heap)] = mutable.ArrayBuffer()
    // the arguments, the returned value and the heap after the call, of every evaluation that returns
    val returns: mutable.ArrayBuffer[(Seq[Value], Value, Heap)] = mutable.ArrayBuffer()
    // the arguments, the thrown exception and the heap at the throw, of every evaluation that throws
    val throws: mutable.ArrayBuffer[(Seq[Value], Value, Heap)] = mutable.ArrayBuffer()
    // the methods of the program called while the probe runs (callbacks of the JDK method)
    val callbacks: mutable.LinkedHashSet[Method] = mutable.LinkedHashSet()
    // of the deep analysis: the callbacks that the model of a nested call (a native or leaf method) made
    val callbacksOfNestedModels: mutable.LinkedHashSet[Method] = mutable.LinkedHashSet()
    // the JDK methods that the call resolved to
    val callees: mutable.LinkedHashSet[Method] = mutable.LinkedHashSet()
    // the models (keys of the operations, MethodModels.key, and rules of the summaries, SummaryModels.key) that the analysis
    // applied while the probe ran
    val models: mutable.LinkedHashSet[String] = mutable.LinkedHashSet()
    // of the deep analysis: the library methods without model and summary that it called (their results are unknown
    // library values, which may be null)
    val unmodeled: mutable.LinkedHashSet[String] = mutable.LinkedHashSet()
    // of the deep analysis: per reference test of the JDK's bytecode, the successors that it took for values other
    // than the default value of a field or array element (ProbeAnalysis.Default, and the null that comes with it): a
    // successor that is missing was taken only for a default value or not at all; and the checks of arguments
    // (ProbeAnalysis.checkClasses) on default values
    val referenceTests: mutable.Map[(Method, Int), mutable.Set[Int]] = mutable.Map()
    val defaultChecks: mutable.Set[(Method, Int)] = mutable.Set()

  // The analysis of a target with a flow-sensitive heap (the heap at the probe is the heap of the paths that reach
  // it), recording the probe. deep: the bytecode of library methods is analyzed instead of their models, and the
  // collections and maps of the JDK are plain objects with the fields of their classes. Native methods, which have no
  // bytecode, keep their models in the deep analysis.
  class ProbeAnalysis(proj: Project[URL], val deep: Boolean, probe: Site, val record: ProbeRecord = ProbeRecord())
    extends AbstractInterpreter.Instance(proj, Map(), globalHeap = false):
    // the library methods whose bytecode the deep analysis analyzed
    val analyzedLibraryMethods: mutable.LinkedHashSet[Method] = mutable.LinkedHashSet()
    private var inProbe = 0

    override protected def summarizesContainers: Boolean = !deep

    // the JDK classes whose static initializers the deep analysis analyzed
    val initializedLibraryClasses: mutable.LinkedHashSet[ClassType] = mutable.LinkedHashSet()

    // The deep analysis runs the simple static initializers of the JDK classes (their static fields are otherwise
    // unknown, e.g., the shared empty arrays of ArrayList, which would make the contents of every list unknown). The
    // other static initializers of the JDK are not analyzed (they initialize much of the JDK, e.g., System and the
    // charsets), and the static fields of their classes are unknown as in the analysis with the models.
    override protected def requiresInitialization(classType: ClassType): Boolean =
      if super.requiresInitialization(classType) then true
      else if deep && simpleInitialization(classType) then
        initializedLibraryClasses += classType
        true
      else false

    // the static initializers of the class and its superclasses only allocate objects and arrays and store constants
    // (calls of constructors and of desiredAssertionStatus, for the assertions of the class)
    private val simpleCache = mutable.HashMap[ClassType, Boolean]()
    private def simpleInitialization(ct: ClassType): Boolean = simpleCache.getOrElseUpdate(ct,
      project.classFile(ct).forall: cf =>
        cf.superclassType.forall(simpleInitialization) && cf.staticInitializer.forall(_.body.forall(_.instructions.forall:
          case i: MethodInvocationInstruction => i.name == "<init>" || i.name == "desiredAssertionStatus"
          case _ => true)))

    // the deep analysis allocates the exceptions that the JVM and the models raise at the instruction that raises them
    // (the analysis with the models at one site per class), so that the comparison knows where they come from
    override def createThrowable(c: ClassType, message: Option[String])(using site: Site): Value =
      if deep then createObject(c) else super.createThrowable(c, message)

    // the number of instructions that the analysis evaluated: a deep analysis that analyzes too much of the JDK stops
    var evaluated = 0L
    private val deadline = System.nanoTime() + ProbeAnalysis.seconds * 1_000_000_000L
    override def eval(inst: org.opalj.br.instructions.Instruction, mth: Method, pc: Int)(using Fixed): Unit =
      evaluated += 1
      if evaluated > ProbeAnalysis.budget then
        throw IllegalStateException(s"the ${if deep then "deep " else ""}analysis evaluated more than ${ProbeAnalysis.budget} instructions (at ${mth.toJava}:$pc)")
      if (evaluated & 0xfff) == 0 && System.nanoTime() > deadline then
        throw IllegalStateException(s"the ${if deep then "deep " else ""}analysis ran longer than ${ProbeAnalysis.seconds} s (at ${mth.toJava}:$pc)")
      import org.opalj.br.instructions.{IFNULL, IFNONNULL, IF_ACMPEQ, IF_ACMPNE}
      if deep && mth != null && project.isLibraryType(mth.classFile.thisType) then inst match
        case IFNULL(offset) => nullTest(inst, mth, pc, pc + offset, jumpIfNull = true)
        case IFNONNULL(offset) => nullTest(inst, mth, pc, pc + offset, jumpIfNull = false)
        case IF_ACMPEQ(offset) => referenceTest(inst, mth, pc, pc + offset, jumpIfEqual = true)
        case IF_ACMPNE(offset) => referenceTest(inst, mth, pc, pc + offset, jumpIfEqual = false)
        case _ => evalInvoke(inst, mth, pc)
      else if deep then evalInvoke(inst, mth, pc)
      else super.eval(inst, mth, pc)

    // a call in the JDK's bytecode or in the program (which receives the default values of the JDK's fields, e.g.,
    // the cached view of HashMap.entrySet)
    private def evalInvoke(inst: org.opalj.br.instructions.Instruction, mth: Method, pc: Int)(using Fixed): Unit =
      inst match
        case i: org.opalj.br.instructions.MethodInvocationInstruction if !i.isInstanceOf[org.opalj.br.instructions.INVOKESTATIC] &&
            !i.isInstanceOf[org.opalj.br.instructions.INVOKEDYNAMIC] =>
          withoutDefaultReceiver(i.methodDescriptor.parametersCount)
        case _ => ()
      super.eval(inst, mth, pc)

    // The analysis abstracts booleans by the unit domain, so every branch may go either way, also a null test of a
    // reference that is never null: the models decide the nullness of references themselves. The deep analysis
    // decides the reference tests of the JDK's bytecode where the abstract references decide them: a null test of a
    // reference that is definitely null or definitely not null, and a comparison of references that cannot point to
    // the same object (they have no abstract object or array in common, neither is unknown, and not both may be null).
    private def ref(v: Value): AbstractInterpreter.AbstractReference = v match
      case Value.ReferenceValue(r) => r
      case _ => AbstractInterpreter.topRef

    // The marker of a default value (ProbeAnalysis.Default) stands for null: a call of the JDK's bytecode does not
    // dispatch on it (the call on null raises the NullPointerException of the null that comes with the marker), as
    // the models would otherwise answer a call on an object of unknown class (e.g., the call of iterator() on the
    // marker of HashMap.entrySet, which caches its view in a field that is null initially)
    private def withoutDefaultReceiver(numArgs: Int)(using Fixed): Unit =
      val args = stack.popNOrAbort(numArgs)
      stack.popOrAbort() match
        case Value.ReferenceValue(r) if r.objects.exists(_.oid.addrs.contains(Addr.Object(ProbeAnalysis.Default))) =>
          stack.push(Value.ReferenceValue(r.copy(objects = r.objects.filterNot(_.oid.addrs.contains(Addr.Object(ProbeAnalysis.Default))), maybeNull = true)))
        case v => stack.push(v)
      args.foreach(stack.push)

    private def hasDefault(r: AbstractInterpreter.AbstractReference): Boolean =
      r.objects.exists(_.oid.addrs.contains(Addr.Object(ProbeAnalysis.Default)))

    private def nullTest(inst: org.opalj.br.instructions.Instruction, mth: Method, pc: Int, target: Int, jumpIfNull: Boolean)(using Fixed): Unit =
      val v = stack.popOrAbort()
      val r = ref(v)
      val mayBeNull = r.mayBeNull
      val mayBeNonNull = r.unknown || r.objects.nonEmpty || r.arrays.nonEmpty
      val next = inst.indexOfNextInstruction(pc)(using mth.body.get)
      val (nullSucc, nonNullSucc) = if jumpIfNull then (target, next) else (next, target)
      if mayBeNull && mayBeNonNull then
        // with a default value, its null does not count (it may stand for the value that the field has after its
        // initialization, which the deep analysis does not know)
        val default = hasDefault(r)
        tookFor(mth, pc, Option.when(!default)(nullSucc) ++
          Option.when(r.unknown || r.objects.exists(o => !isDefaultObject(o)) || r.arrays.nonEmpty)(nonNullSucc))
        stack.push(v)
        super.eval(inst, mth, pc)
      else
        if !hasDefault(r) then tookFor(mth, pc, Seq(if mayBeNull then nullSucc else nonNullSucc))
        if mayBeNull == jumpIfNull then jump(target)

    private def referenceTest(inst: org.opalj.br.instructions.Instruction, mth: Method, pc: Int, target: Int, jumpIfEqual: Boolean)(using Fixed): Unit =
      val v2 = stack.popOrAbort()
      val v1 = stack.popOrAbort()
      val (r1, r2) = (ref(v1), ref(v2))
      val mayBeEqual = r1.unknown || r2.unknown || (r1.maybeNull && r2.maybeNull) ||
        r1.objects.exists(r2.objects.contains) || r1.arrays.exists(r2.arrays.contains)
      val next = inst.indexOfNextInstruction(pc)(using mth.body.get)
      val (equalSucc, notEqualSucc) = if jumpIfEqual then (target, next) else (next, target)
      if mayBeEqual then
        if hasDefault(r1) || hasDefault(r2) then
          // equal only for the default values (the markers, or the nulls if one of them is a default value)?
          val real = r1.unknown || r2.unknown || r1.arrays.exists(r2.arrays.contains) ||
            r1.objects.exists(o => !isDefaultObject(o) && r2.objects.contains(o)) ||
            (r1.maybeNull && r2.maybeNull && !hasDefault(r1) && !hasDefault(r2))
          tookFor(mth, pc, Option.when(real)(equalSucc).toSeq :+ notEqualSucc)
        else tookFor(mth, pc, Seq(equalSucc, notEqualSucc))
        stack.push(v1)
        stack.push(v2)
        super.eval(inst, mth, pc)
      else
        tookFor(mth, pc, Seq(notEqualSucc))
        if !jumpIfEqual then jump(target)

    private def isDefaultObject(o: AbstractObject): Boolean =
      o.oid.addrs.contains(Addr.Object(ProbeAnalysis.Default))

    private def tookFor(mth: Method, pc: Int, succs: Iterable[Int]): Unit =
      if deep then record.referenceTests.getOrElseUpdate((mth, pc), mutable.Set()) ++= succs

    // The deep analysis analyzes the bytecode of the probe's JDK method and of the JDK methods that it calls, except
    // for the methods of the leaf classes (strings, boxes, Math): their models are used. Their bytecode works on the
    // bytes of strings and on numbers, which the analysis abstracts by unit values, such that it explores every path
    // of the string code (e.g., the messages of the exceptions that the JDK constructs on paths that the unit values
    // cannot exclude). The models of the leaf classes are tested against the concrete interpreter (JDKModelsTest).
    override def invokeModel(mth: Method, args: Seq[Value])(using site: Site)(using Fixed): Option[Value] =
      val keys = mutable.ArrayBuffer[String]()
      firing.push(keys)
      var applied = true
      try
        val result = invokeModelOrBytecode(mth, args)
        applied = result.isDefined
        result
      finally
        firing.pop()
        // a model that throws is applied as well
        if applied then keys.foreach: k =>
          if inProbe > 0 then record.models += k
          if context != null then
            appliedAt.getOrElseUpdate(k, mutable.LinkedHashSet()) += context
            if firing.nonEmpty then appliedInModel += ((k, context))

    // The models that the analysis applied (the keys of the operations of the interfaces of the models, MethodModels.key,
    // and the rules of the summaries, SummaryModels.key), with the call sites of the program that entered
    // the library when the analysis applied them: the probes that test them (ModelCorrectnessCoverageTest). An
    // operation that declines (returns None) is not applied: the analysis analyzes the method's bytecode, or uses
    // its summary, instead.
    val appliedAt: mutable.LinkedHashMap[String, mutable.LinkedHashSet[Site]] = mutable.LinkedHashMap()
    // the models and call sites where the analysis applied the model while it applied another model (e.g., the
    // constructor of an enum constant in the initialization of the enum that Enum.valueOf triggers): the deep analysis
    // analyzes the bytecode of the outer method instead, and may not reach them
    val appliedInModel: mutable.Set[(String, Site)] = mutable.Set()
    private val firing = mutable.Stack[mutable.ArrayBuffer[String]]()

    // called by the listeners of the models (MethodModels.listener)
    def fired(key: String): Unit = if firing.nonEmpty then firing.top += key

    private def invokeModelOrBytecode(mth: Method, args: Seq[Value])(using site: Site)(using Fixed): Option[Value] =
      if deep && ProbeAnalysis.checkClasses.contains(mth.classFile.thisType.fqn) && args.exists(a => hasDefault(ref(a))) then site match
        case Site.Instruction(m, pc) if m != null => record.defaultChecks += ((m, pc))
        case _ => ()
      if deep && project.isLibraryType(mth.classFile.thisType) && !mth.isNative && mth.body.isDefined &&
          (site == probe || !ProbeAnalysis.isLeaf(mth.classFile.thisType)) then
        analyzedLibraryMethods += mth
        None
      // the objects and arrays that the models allocate in the JDK's bytecode are distinguished by the call site of the
      // program as well (qualified; e.g., the array of Array.newInstance in Arrays.copyOf)
      else if deep && inProbe > 0 then
        nestedModels += 1
        try super.invokeModel(mth, args)(using qualified(site)) finally nestedModels -= 1
      else super.invokeModel(mth, args)(using qualified(site))

    override protected def unmodeledLibraryCall(site: Site, mth: Method): Unit =
      if deep then record.unmodeled += generic.MethodModels.key(mth)
      super.unmodeledLibraryCall(site, mth)

    // the number of models of nested calls of the deep analysis that are running
    private var nestedModels = 0

    // The default values of the cells of the JDK's objects in the deep analysis: the fields of reference types that the
    // classes of the JDK declare, and the elements of the arrays of objects that the JDK's bytecode allocates, are
    // initialized with null and a marker object (ProbeAnalysis.Default). The heap updates of the analysis are weak and
    // it does not refine values by null checks, so the initial null of a field remains after the constructor stored a
    // value, and a read of an element of the array of an ArrayList also reads its free slots (null), which the JDK
    // never returns (it checks the index against the size): a null that comes with the marker may be such a default
    // value. A null without it (e.g., the null that HashMap.get returns for a missing key) is a null of the JDK
    // method. The marker is a view of the models, which casts and instanceof checks keep (its class is unknown). Cells
    // of array types keep null alone (the array operations of the analysis do not expect objects in place of arrays).
    private def defaultReference: Value =
      val marker = createObject(ClassType.Object)(using ProbeAnalysis.Default)
      Value.ReferenceValue(marker.asRef(using failure).copy(maybeNull = true))

    // the static fields of class types of the JDK's classes have the default value as well (e.g., Collections.EMPTY_LIST
    // is null before the static initializer stores the list)
    override def fieldValue(field: org.opalj.br.Field)(using Site): Value =
      if deep && field.isStatic && field.fieldType.isClassType && field.constantFieldValue.isEmpty &&
          project.isLibraryType(field.classFile.thisType) then defaultReference
      else super.fieldValue(field)

    // The results of the library methods without model and summary that the deep analysis calls are unknown library
    // values that may be null: their null comes with the marker of the default values as well, as the JDK's code
    // usually does not return null where the analysis does not know the result
    override def unknownResult(returnType: org.opalj.br.Type, declared: Seq[ClassType], others: Seq[ClassType], nonNull: Boolean,
                               result: Option[Value])(using site: Site): Value =
      super.unknownResult(returnType, declared, others, nonNull, result) match
        case Value.ReferenceValue(r) if deep && r.mayBeNull && returnType.isClassType =>
          Value.ReferenceValue(r.copy(objects = r.objects ++ defaultReference.asRef(using failure).objects))
        case v => v

    override def buildFieldSeq(fields: Seq[org.opalj.br.Field])(using site: Site): Seq[(Value, Site, abstractions.FieldIdent)] =
      val built = super.buildFieldSeq(fields)
      if !deep then built
      else built.map: (v, fieldSite, ident) =>
        if ident.fieldType.isClassType && project.isLibraryType(ident.declaringClass) then (defaultReference, fieldSite, ident)
        else (v, fieldSite, ident)

    override def createArray(size: Value, componentType: org.opalj.br.FieldType)(using site: Site): Value = site match
      case Site.Instruction(m, pc) if deep && m != null && project.isLibraryType(m.classFile.thisType) =>
        val default = if componentType.isClassType then defaultReference else defaultValue(componentType)
        val q = qualified(site)
        makeArrayOfLength(q)(arrayAlloc(q), default, ArrayType(componentType), constantLength(m, pc))
      case _ => super.createArray(size, componentType)

    // the length of the array of a newarray or anewarray instruction that the instruction before it pushes as a
    // constant (as the analysis keeps it, see AbstractArrayOps.constantLength)
    private def constantLength(m: Method, pc: Int): Option[Int] =
      val code = m.body.get
      code.instructions(pc) match
        case _: org.opalj.br.instructions.NEWARRAY | _: org.opalj.br.instructions.ANEWARRAY if pc > 0 && !code.cfJoins.contains(pc) &&
            !code.exceptionHandlers.exists(_.handlerPC == pc) =>
          val prev = code.pcOfPreviousInstruction(pc)
          if prev < 0 then None else code.instructions(prev) match
            case c: org.opalj.br.instructions.LoadConstantInstruction[?] => c.value match
              case i: Int => Some(i)
              case _ => None
            case _ => None
        case _ => None

    // the call site in the program of the outermost call of a JDK method that is running
    private var context: Site = null

    // The deep analysis analyzes the JDK's methods separately for each call site of the program that entered the JDK:
    // otherwise the fixpoint analyzes a JDK method once for all its calls, with the join of their heaps as input, and
    // returns the join to every call (e.g., the items that a later call passes to a TreeMap would be in the map at an
    // earlier call). The analysis with the models analyzes no JDK methods. The call site is the context of the
    // invocations (GenericInterpreter.calleeContext, the context of FixIn.Jump) while the JDK method runs.
    override def calleeContext(mth: Method, args: Seq[Value]): List[Site] =
      if deep && context != null then List(context) else super.calleeContext(mth, args)

    override def invoke(mth: Method, args: Seq[Value])(using site: Site)(using Fixed): Value =
      val entersLibrary = project.isLibraryType(mth.classFile.thisType) && (site match
        case Site.Instruction(m, _) => m != null && !project.isLibraryType(m.classFile.thisType)
        case _ => false)
      if !entersLibrary then invokeInContext(mth, args)
      else
        val outer = context
        context = site
        try invokeInContext(mth, args) finally context = outer

    // the allocations of the JDK's bytecode in the deep analysis are distinguished by the call site that entered the JDK
    private def qualified(site: Site): Site = site match
      case Site.Instruction(m, _) if deep && context != null && m != null && project.isLibraryType(m.classFile.thisType) =>
        Site.InContext(site, List(context))
      case s => s

    override def createObject(classType: ClassType)(using site: Site): Value =
      super.createObject(classType)(using qualified(site))

    // the call of the invoke instruction of the probe: a method of its name (not a static initializer that the call
    // runs first, nor a method that a model of the call invokes at the same site, e.g., Method.invoke)
    private def isProbedCall(mth: Method): Boolean = probe match
      case Site.Instruction(m, pc) => m.body.get.instructions(pc) match
        case i: MethodInvocationInstruction => i.name == mth.name
        case _ => false
      case _ => false

    private def invokeInContext(mth: Method, args: Seq[Value])(using site: Site)(using Fixed): Value =
      if site == probe && inProbe == 0 && isProbedCall(mth) then
        record.callees += mth
        record.before += ((args, store.getState))
        inProbe += 1
        try
          catchThrown {
            val result = super.invoke(mth, args)
            record.returns += ((args, result, store.getState))
            result
          } { exc =>
            record.throws += ((args, exc, store.getState))
            throwValue(exc)
          }(using jvV)
        finally inProbe -= 1
      else
        // the static initializers of the program are not callbacks (the analyses initialize the classes at different calls).
        // The callbacks are the calls of the JDK's bytecode and of the models (at the probe), not the calls of the
        // program's methods among themselves, which the fixpoint does not repeat for a callback that it analyzed before
        // with the same input (e.g., the call of compareTo(Item) by the bridge method compareTo(Object))
        if inProbe > 0 && !project.isLibraryType(mth.classFile.thisType) && mth.name != "<clinit>" && (site == probe || (site match
          case Site.Instruction(m, _) => m == null || project.isLibraryType(m.classFile.thisType)
          case Site.InContext(_, _) => true
          case _ => true)) then
          if nestedModels > 0 then record.callbacksOfNestedModels += mth else record.callbacks += mth
        super.invoke(mth, args)

  object ProbeAnalysis:
    val budget: Long = 2_000_000L
    val seconds: Long = 30

    // the site of the marker of the default values of the cells of the JDK's objects (see defaultReference)
    val Default: Site = Site.LibraryView(abstractions.ViewKind.Returned, Site.External)

    // the packages of reflection and method handles, whose models the deep analysis uses (their bytecode works on
    // the VM's data structures, e.g., the generic signatures of classes)
    val leafPackages: Seq[String] = Seq("java/lang/reflect/", "java/lang/invoke/", "jdk/internal/reflect/", "sun/reflect/")

    def isLeaf(cls: ClassType): Boolean =
      leafClasses.contains(cls.fqn) || leafPackages.exists(cls.fqn.startsWith)

    lazy val leafClasses: Set[String] = (Seq("String", "StringBuilder", "StringBuffer", "AbstractStringBuilder", "StringLatin1",
      "StringUTF16", "StringConcatHelper", "Integer", "Long", "Short", "Byte", "Character", "Boolean", "Float", "Double",
      "Math", "StrictMath", "CharacterData", "CharacterDataLatin1", "Class").map("java/lang/" + _) ++
      Seq("jdk/internal/math/DoubleToDecimal", "jdk/internal/math/FloatToDecimal", "jdk/internal/math/FloatingDecimal",
        // Arrays.copyOf: its bytecode uses reflection (Array.newInstance of the component type of a class object)
        "java/util/Arrays", "jdk/internal/util/ArraysSupport")).toSet ++ checkClasses

    // the classes of the checks of arguments of the JDK, whose summaries the deep analysis uses (their bytecode
    // constructs the messages of the exceptions with String.format)
    lazy val checkClasses: Set[String] = Set("java/util/Objects", "jdk/internal/util/Preconditions")


  // the probe of a target: the last invoke instruction of the method
  def probeSite(target: Method): Site =
    val body = target.body.get
    val pc = body.programCounters.filter(pc => body.instructions(pc).isInstanceOf[MethodInvocationInstruction]).max
    Site.Instruction(target, pc)

  // ---------------------------------------------------------------------------------------------------------------
  // Abstract garbage collection

  // The cells of the abstract heap belong to the abstract objects and arrays of their allocation sites: the fields
  // (Addr.Field, also the synthetic fields that the models add, e.g., the backing collection of a view), the contents
  // of the collections and maps of the models (Addr.Contents) and the elements of arrays (Addr.ArrayElement). The
  // garbage collection keeps the cells of the objects and arrays that the roots reach.
  final class HeapIndex(heap: Heap):
    private val cellsBySite: Map[Site, Seq[Addr]] = heap.keys.toSeq.flatMap(a => owner(a).map(_ -> a)).groupMap(_._1)(_._2)

    private def owner(a: Addr): Option[Site] = a match
      case Addr.Field(s, _) => Some(s)
      case Addr.Contents(s, _) => Some(s)
      case Addr.ArrayElement(s, _) => Some(s)
      case _ => None

    private def sites(addrs: AddrSet): Iterator[Site] = addrs.addrs.iterator.collect:
      case Addr.Object(s) => s
      case Addr.Array(s) => s

    def objectCells(o: AbstractObject): Iterator[Addr] =
      val contents = o match
        case c: AbstractCollection => c.elements.addrs.iterator ++ c.comparator.addrs.iterator
        case m: AbstractMap => m.keys.addrs.iterator ++ m.values.addrs.iterator ++ m.comparator.addrs.iterator
        case _ => Iterator.empty
      (o.fields.valuesIterator.flatMap(_.addrs) ++ contents ++ sites(o.oid).flatMap(cellsBySite.getOrElse(_, Seq()))).distinct

    def arrayCells(a: AbstractArray): Iterator[Addr] =
      (a.elements.addrs.iterator ++ sites(a.aid).flatMap(cellsBySite.getOrElse(_, Seq()))).distinct

    // the cells that hold the state of the objects and arrays that a value points to
    def cellsOf(v: Value): Iterator[Addr] = v match
      case Value.ReferenceValue(r) => r.objects.iterator.flatMap(objectCells) ++ r.arrays.iterator.flatMap(arrayCells)
      case _ => Iterator.empty

  object AbstractGC:
    // the cells reachable from the roots
    def reachable(heap: Heap, roots: Seq[Value]): Set[Addr] =
      val index = HeapIndex(heap)
      val seen = mutable.HashSet[Addr]()
      val work = mutable.Stack[Addr]()
      roots.foreach(r => index.cellsOf(r).foreach(work.push))
      while work.nonEmpty do
        val a = work.pop()
        if seen.add(a) then heap.get(a).foreach(v => index.cellsOf(v).foreach(work.push))
      seen.toSet

    // the heap without the cells that the roots do not reach (the intermediate objects of the call)
    def collect(heap: Heap, roots: Seq[Value]): Heap =
      val live = reachable(heap, roots)
      heap.filter((a, _) => live.contains(a))

  // ---------------------------------------------------------------------------------------------------------------
  // Observations

  private def isAllocation(m: Method, pc: Int): Boolean = m.body.get.instructions(pc) match
    case _: org.opalj.br.instructions.NEW | _: org.opalj.br.instructions.NEWARRAY | _: org.opalj.br.instructions.ANEWARRAY |
         _: org.opalj.br.instructions.MULTIANEWARRAY => true
    case _ => false

  // The program observes a value through its objects of the program and through what the JDK's objects give back:
  //   - Ident: an object or array that the program allocated (at a new or newarray instruction of the program); its
  //     identity is its allocation site, which is the same in both analyses, and its state is compared field by field
  //   - Lib: an object or array that the JDK allocated (deep analysis: at a site in the JDK; models: at a view site, a
  //     box site, at the invoke instruction of the call), identified by its class and its contents: the objects of
  //     the program, strings, class objects and exceptions that it reaches through objects and arrays of the JDK
  //     (the representation of the JDK's objects differs: an ArrayList is an AbstractCollection with its contents
  //     for the models, and an object with an array of elements for the deep analysis)
  //   - Str: a string (literal: its content if known exactly, a pattern for the strings of the models)
  //   - ClassObj: a class object (of a known type)
  //   - Exc: an exception of a class of the JDK
  enum Atom:
    case Ident(site: Site, tpe: ReferenceType)
    case Lib(tpe: ReferenceType, content: Content)
    case Str(pattern: Option[StringPattern])
    case ClassObj(t: Option[Type])
    // at: the instruction of the deep analysis that raised it
    case Exc(cls: ClassType, origin: ExcOrigin, at: String = "")

    override def toString: String = this match
      case Ident(site, tpe) => s"${showType(tpe)}@${site match
        case Site.Instruction(m, pc) => s"${m.name}:$pc"
        case s => s.toString}"
      case Lib(tpe, content) => s"${showType(tpe)}${content}"
      case Str(None) => "String(any)"
      case Str(Some(p)) => s"String($p)"
      case ClassObj(t) => s"Class(${t.map(_.toJava).getOrElse("?")})"
      case Exc(cls, origin, at) => s"${cls.simpleName}(${origin.toString.toLowerCase}${if at.isEmpty then "" else s" at $at"})"

  // a class by its simple name (with its outer classes), an array type by its element type
  def showType(t: Type): String = t match
    case ct: ClassType => ct.fqn.substring(ct.fqn.lastIndexOf('/') + 1)
    case at: ArrayType => s"${showType(at.componentType)}[]"
    case t => t.toJava

  // The exceptions of the JDK that cannot occur at the calls of the program, but that the deep analysis throws on
  // infeasible paths: by the simple name of the exception class and the JDK method that throws it (explicitly or by a
  // check of its arguments; "Class.method", with the simple name of the class), and the reviewed reason. The paths
  // are infeasible by invariants that the deep analysis does not know (the numbers and strings that it abstracts by
  // unit values, the state of the VM, the static fields of the JDK), or by an assumption of the analysis (LIBRARY_MODELS.md,
  // "Assumptions of the models"). An entry does not apply to the probed method itself (ProbeRecord.callees), whose
  // exceptions the model must describe. ModelCorrectnessCoverageTest fails if no entry of a reason is used (the deep analysis
  // is not deterministic in every detail: the order of its sets of objects varies between runs).
  val infeasibleThrows: Seq[(String, String, String)] =
    because("VM: the program runs after the initialization of the VM: its system class loader exists "
        + "(ClassLoader.initLevel), its working directory is absolute, and its default charset has a legal name")(
      "IllegalStateException" -> "ClassLoader.getSystemClassLoader",
      "RuntimeException" -> "UnixFileSystem.<init>",
      "IllegalCharsetNameException" -> "Charset.checkName") ++
    because("assumption: no concurrent modification (no other thread, and no callback of the program, modifies a "
        + "collection while the JDK iterates over it; the JDK's modCount checks do not fail)")(
      "ConcurrentModificationException" -> "HashMap$HashIterator.nextNode",
      "ConcurrentModificationException" -> "TreeMap$PrivateEntryIterator.nextEntry",
      "ConcurrentModificationException" -> "ArrayList$Itr.next",
      "ConcurrentModificationException" -> "ArrayList$Itr.checkForComodification",
      "ConcurrentModificationException" -> "ArrayList$ListItr.set",
      "ConcurrentModificationException" -> "ArrayList.sort",
      "ConcurrentModificationException" -> "ArrayList.checkForComodification",
      "ConcurrentModificationException" -> "ArrayList.hashCodeRange",
      "ConcurrentModificationException" -> "ArrayList$ListItr.previous",
      "ConcurrentModificationException" -> "ArrayList.equalsRange",
      "ConcurrentModificationException" -> "ArrayList.equalsArrayList",
      "ConcurrentModificationException" -> "LinkedHashMap$LinkedHashIterator.nextNode",
      "ConcurrentModificationException" -> "LinkedList$ListItr.checkForComodification") ++
    because("assumption: no concurrent modification (a ConcurrentHashMap's \"Recursive update\" and resizing states come "
        + "from other threads, or from mapping functions that modify the map)")(
      "IllegalStateException" -> "ConcurrentHashMap.putVal",
      "IllegalStateException" -> "ConcurrentHashMap.transfer",
      "IllegalStateException" -> "ConcurrentHashMap.compute",
      "IllegalStateException" -> "ConcurrentHashMap.computeIfPresent",
      "IllegalStateException" -> "ConcurrentHashMap.computeIfAbsent",
      "IllegalStateException" -> "ConcurrentHashMap.replaceNode") ++
    because("assumption: the collections have fewer than Integer.MAX_VALUE elements (\"Sorry, deque too big\")")(
      "IllegalStateException" -> "ArrayDeque.newCapacity") ++
    because("the JDK's loops call next() after hasNext() (or within the size), and set() after next(): the deep "
        + "analysis abstracts the cursors and sizes by unit values")(
      "NoSuchElementException" -> "ArrayList$Itr.next",
      "NoSuchElementException" -> "ArrayDeque$DeqIterator.next",
      "NoSuchElementException" -> "ImmutableCollections$ListItr.next",
      "NoSuchElementException" -> "ImmutableCollections$Set12$1.next",
      "NoSuchElementException" -> "ImmutableCollections$MapN$MapNIterator.next",
      "NoSuchElementException" -> "Collections$EmptyIterator.next",
      "NoSuchElementException" -> "LinkedList$ListItr.next",
      "NoSuchElementException" -> "ArrayList$ListItr.previous",
      "IllegalStateException" -> "ArrayList$ListItr.set") ++
    because("the JDK's callers pass indexes within the size (Stack.pop and peek test empty(), Vector.removeElement removes "
        + "the index that indexOf found, Collections.reverse and shuffle swap within the size): the deep analysis "
        + "abstracts the sizes by unit values")(
      "ArrayIndexOutOfBoundsException" -> "Vector.removeElementAt",
      "ArrayIndexOutOfBoundsException" -> "Vector.elementAt",
      "IndexOutOfBoundsException" -> "Vector.lastIndexOf",
      "IndexOutOfBoundsException" -> "ArrayList.get",
      "IndexOutOfBoundsException" -> "ArrayList.set",
      "IndexOutOfBoundsException" -> "ArrayList.rangeCheckForAdd",
      "IndexOutOfBoundsException" -> "LinkedList.checkPositionIndex",
      "IllegalArgumentException" -> "Random.nextInt",
      "IndexOutOfBoundsException" -> "StringTokenIterator.setStart") ++
    because("the JDK passes constant capacities, sizes and names (e.g., new ArrayList<>(n) with a constant, the non-empty "
        + "names of permissions): the deep analysis abstracts numbers and strings by unit values")(
      "IllegalArgumentException" -> "ArrayList.<init>",
      "IllegalArgumentException" -> "Hashtable.<init>",
      "IllegalArgumentException" -> "WeakHashMap.<init>",
      "IllegalArgumentException" -> "ConcurrentHashMap.<init>",
      "IllegalArgumentException" -> "HashSet.newHashSet",
      "IllegalArgumentException" -> "ThreadPoolExecutor.<init>",
      "IllegalArgumentException" -> "SharedThreadContainer.create",
      "IllegalArgumentException" -> "StackStreamFactory$FrameBuffer.<init>",
      "IllegalArgumentException" -> "BasicPermission.init",
      "IllegalArgumentException" -> "PropertyPermission.init",
      "IllegalArgumentException" -> "PropertyPermission.getMask",
      "IllegalArgumentException" -> "Thread.join",
      "IllegalArgumentException" -> "InvalidPathException.<init>",
      "NullPointerException" -> "InvalidPathException.<init>",
      "IllegalArgumentException" -> "HashMap.<init>",
      "IllegalArgumentException" -> "Thread.setPriority",
      "IllegalArgumentException" -> "NativeLibraries$Unloader.<init>") ++
    because("the JDK passes non-null keys, functions and objects to its own methods, and sets the cause of its exceptions "
        + "once: the deep analysis does not know the values of the JDK's static fields and of the results of native "
        + "methods")(
      "NullPointerException" -> "ConcurrentHashMap.compute",
      "NullPointerException" -> "ConcurrentHashMap.computeIfPresent",
      "NullPointerException" -> "Cleaner.register",
      "NullPointerException" -> "PhantomCleanable.<init>",
      "IllegalStateException" -> "Throwable.initCause") ++
    because("the JDK's synchronizers override the methods of AbstractQueuedSynchronizer that they use, and the JDK "
        + "releases the locks that its thread holds: the deep analysis does not know the current thread and dispatches "
        + "on the abstract synchronizer")(
      "UnsupportedOperationException" -> "AbstractQueuedSynchronizer.tryAcquireShared",
      "IllegalMonitorStateException" -> "ReentrantLock$Sync.tryRelease",
      "IllegalMonitorStateException" -> "AbstractQueuedSynchronizer$ConditionObject.signalAll",
      "IllegalMonitorStateException" -> "AbstractQueuedSynchronizer$ConditionObject.signal") ++
    because("the threads that the JDK creates are platform threads that are not started yet, and its stack walkers are "
        + "used in their walk: the deep analysis does not know the state of threads and stack frames")(
      "IllegalThreadStateException" -> "ThreadPoolExecutor.addWorker",
      "IllegalStateException" -> "SharedThreadContainer.start",
      "IllegalArgumentException" -> "Thread.setDaemon",
      "IllegalThreadStateException" -> "Thread.setDaemon",
      "IllegalStateException" -> "StackStreamFactory$AbstractStackWalker.checkState") ++
    because("the JDK's parallel sorts do not cancel their tasks")(
      "CancellationException" -> "ForkJoinTask.uncheckedThrow") ++
    because("the JDK's maps of charsets (PreHashedMap) are only read: the deep analysis dispatches put on the abstract map")(
      "UnsupportedOperationException" -> "PreHashedMap.put")

  private def because(reason: String)(throws: (String, String)*): Seq[(String, String, String)] =
    throws.map((e, m) => (e, m, reason))

  // the entries of infeasibleThrows that the comparisons used
  val usedInfeasibleThrows: mutable.Set[(String, String, String)] = mutable.Set()

  // where the deep analysis raised an exception of the JDK
  enum ExcOrigin:
    // a new instruction of the JDK's bytecode (an exception that the JDK method throws)
    case Explicit
    // an instruction of the JDK's bytecode that the JVM checks (e.g., an array access, a cast, a dereference)
    case Jvm
    // a model of a native method or of a method of a leaf class (ProbeAnalysis.leafClasses)
    case Model
    // a check of the arguments of the JDK method (Objects.checkIndex, Preconditions, ..., ProbeAnalysis.checkClasses):
    // the JDK states the exceptions of its methods on their arguments with these checks
    case Check
    // an exception of the JDK (explicit or of a check) that the JDK's bytecode throws only after a reference test of a
    // default value (ProbeRecord.referenceTests), or a check of a default value (ProbeRecord.defaultChecks)
    case Undecided
    // an exception of the JDK on a path that is infeasible (infeasibleThrows)
    case Infeasible
    // the analysis with the models (the origin is not compared)
    case Any

  // the contents of an object of the JDK (nulls are not observations: the free slots of the JDK's arrays are null)
  final case class Content(atoms: Set[Atom], unknown: Boolean):
    override def toString: String = (atoms.toSeq.map(_.toString).sorted ++ Option.when(unknown)("?")).mkString("[", ", ", "]")

  // the observation of a reference: what it may point to
  // default: the null may be the default value of a cell of the JDK's objects (see ProbeAnalysis.defaultReference)
  final case class Obs(atoms: Set[Atom], maybeNull: Boolean, unknown: Boolean, default: Boolean = false):
    def ++(that: Obs): Obs = Obs(atoms ++ that.atoms, maybeNull || that.maybeNull, unknown || that.unknown, default || that.default)
    override def toString: String =
      (atoms.toSeq.map(_.toString).sorted ++ Option.when(maybeNull)(if default then "null (default)" else "null") ++
        Option.when(unknown)("?")).mkString("{", ", ", "}")
  object Obs:
    val empty: Obs = Obs(Set(), false, false)

  // the state of an object or array of the program: the observations of its fields (of the classes of the program) or
  // elements, and the contents that the fields of JDK classes reach (of a JDK collection that the program allocated,
  // or of the fields that a JDK superclass declares)
  final case class IdentState(fields: Map[String, Obs], content: Content)

  // The observations of the values of a (garbage-collected) heap
  // record: the record of the deep analysis whose heap it observes (null: of the analysis with the models)
  final class Observer(heap: Heap, project: Project[URL], record: ProbeRecord = null):
    private val index = HeapIndex(heap)
    // the objects and arrays of the program that the observations reached
    val idents: mutable.LinkedHashMap[Atom.Ident, mutable.Set[AbstractObject | AbstractArray]] = mutable.LinkedHashMap()

    private def read(as: AddrSet): Seq[Value] = as.addrs.toSeq.flatMap(heap.get)

    private def isProgramMethod(m: Method): Boolean = m != null && !project.isLibraryType(m.classFile.thisType)

    // allocated by an allocating instruction of the program (not by a model at an invoke instruction, and not by the
    // JVM at an instruction that raises an exception)
    private def isProgramAllocation(site: Site): Boolean = site match
      case Site.Instruction(m, pc) => isProgramMethod(m) && isAllocation(m, pc)
      case Site.BuilderVersion(b, _) => isProgramAllocation(b)
      case _ => false

    // the allocation site of the program that identifies the object (a version of a string builder is the builder)
    private def identSite(site: Site): Site = site match
      case Site.BuilderVersion(b, _) => identSite(b)
      case s => s

    // the allocation sites (without the contexts of the deep analysis, see ProbeAnalysis.qualified)
    private def sitesOf(addrs: AddrSet): Seq[Site] = addrs.addrs.toSeq.collect:
      case Addr.Object(s) => withoutContext(s)
      case Addr.Array(s) => withoutContext(s)

    private def withoutContext(s: Site): Site = s match
      case Site.InContext(a, _) => withoutContext(a)
      case s => s

    private def excOrigin(site: Site, cls: ClassType): ExcOrigin = site match
      case Site.Instruction(m, pc) if m != null && m.body.isDefined => m.body.get.instructions(pc) match
        case _: org.opalj.br.instructions.NEW =>
          if record != null && guarded(m, pc) then ExcOrigin.Undecided
          else if record != null && infeasible(cls, m) then ExcOrigin.Infeasible
          else ExcOrigin.Explicit
        case i: MethodInvocationInstruction =>
          if ProbeAnalysis.checkClasses.contains(i.declaringClass.toJava.replace('.', '/')) then
            if record != null && (record.defaultChecks.contains((m, pc)) || guarded(m, pc)) then ExcOrigin.Undecided
            else if record != null && infeasible(cls, m) then ExcOrigin.Infeasible
            else ExcOrigin.Check
          else ExcOrigin.Model
        case _ => ExcOrigin.Jvm
      case _ => ExcOrigin.Any

    // Whether every path from the entry of the method to the instruction passes a reference test that the deep analysis
    // took to the instruction's side only for a default value (ExcOrigin.Undecided): the instruction is not reachable
    // when the paths follow the reference tests only to the successors that the analysis took for other values
    // (ProbeRecord.referenceTests; a reference test that the analysis did not reach has none). The tests of numbers and booleans, which the analysis does not decide either, do not count:
    // the abstract inputs of the probe (e.g., a list of unknown size) usually allow both branches, which the model must
    // describe as well; the exceptions that the deep analysis throws on infeasible paths (e.g., after two correlated
    // tests of a size) are reviewed differences (ModelCorrectnessTest.justified).
    private def guarded(m: Method, pc: Int): Boolean =
      import org.opalj.br.instructions.*
      val code = m.body.get
      def successors(p: Int): Iterable[Int] = code.instructions(p) match
        case _: IFXNullInstruction[?] | _: IFACMPInstruction[?] => record.referenceTests.getOrElse((m, p), Set())
        case i => i.nextInstructions(p, regularSuccessorsOnly = true)(using code, project.classHierarchy)
      val seen = mutable.BitSet()
      val work = mutable.Stack(0)
      while work.nonEmpty do
        val p = work.pop()
        if !seen(p) then
          seen += p
          successors(p).foreach(work.push)
          code.exceptionHandlers.foreach(h => if h.startPC <= p && p < h.endPC then work.push(h.handlerPC))
      !seen(pc)

    private def allocates(site: Site, ct: ClassType): Boolean = identSite(site) match
      case Site.Instruction(m, pc) => m.body.get.instructions(pc) match
        case org.opalj.br.instructions.NEW(t) => t == ct
        case _ => false
      case _ => false

    private def infeasible(exception: ClassType, thrower: Method): Boolean =
      val at = s"${thrower.classFile.thisType.simpleName}.${thrower.name}"
      !record.callees.contains(thrower) && (infeasibleThrows.find((e, m, _) => e == exception.simpleName && m == at) match
        case Some(entry) => usedInfeasibleThrows += entry; true
        case None => false)

    private def isThrowable(ct: ClassType) = project.classHierarchy.isSubtypeOf(ct, ClassType.Throwable)

    private def ident(site: Site, tpe: ReferenceType, x: AbstractObject | AbstractArray): Atom.Ident =
      val id = new Atom.Ident(identSite(site), tpe)
      idents.getOrElseUpdate(id, mutable.LinkedHashSet()) += x
      id

    // the atoms of an object: per allocation site (an abstract object may have been joined from several)
    // withContents: the atoms of objects of the JDK have their contents (otherwise they are only classified, during
    // the traversal of contents, which visits the objects of the JDK that they reach)
    private def objectAtoms(o: AbstractObject, withContents: Boolean = true): Seq[Atom] =
      val ct = o.cls.thisType
      val sites = sitesOf(o.oid)
      // the exception that the JVM raises at an allocating instruction of the program (e.g., the
      // NegativeArraySizeException of a newarray instruction) is not the object that the instruction allocates
      val (program, library) = sites.partition(s => isProgramAllocation(s) && !(isThrowable(ct) && !allocates(s, ct)))
      program.map(s => ident(s, ct, o)) ++ (if library.isEmpty then Seq() else
        if ct == ClassType.String then library.map:
          case Site.StringLiteral(s) => Atom.Str(Some(StringPattern.exactly(s)))
          case Site.ComputedString(p) => Atom.Str(Some(p))
          case _ => Atom.Str(None)
        else if ct == ClassType.Class then library.map:
          case Site.ClassObject(t) => Atom.ClassObj(Some(t))
          case _ => Atom.ClassObj(None)
        else if project.isLibraryType(ct) && isThrowable(ct) then library.map(s => Atom.Exc(ct, excOrigin(s, ct), s match
          case Site.Instruction(m, pc) if m != null => s"${m.classFile.thisType.simpleName}.${m.name}:$pc"
          case _ => ""))
        else Seq(Atom.Lib(ct, if withContents then content(Seq(Left(o))) else Content(Set(), false))))

    private def arrayAtoms(a: AbstractArray, withContents: Boolean = true): Seq[Atom] =
      val (program, library) = sitesOf(a.aid).partition(isProgramAllocation)
      program.map(s => ident(s, a.arrayType, a)) ++ (if library.isEmpty then Seq() else
        Seq(Atom.Lib(a.arrayType, if withContents then content(Seq(Right(a))) else Content(Set(), false))))

    private def isDefault(o: AbstractObject): Boolean = o.oid.addrs.contains(Addr.Object(ProbeAnalysis.Default))

    def obs(v: Value): Obs = v match
      case Value.ReferenceValue(r) =>
        val (free, objects) = r.objects.toSeq.partition(isDefault)
        Obs((objects.iterator.flatMap(objectAtoms(_)) ++ r.arrays.iterator.flatMap(arrayAtoms(_))).toSet, r.maybeNull, r.unknown, free.nonEmpty)
      case Value.TopValue => Obs(Set(), true, true)
      case _ => Obs.empty

    def obs(vs: Seq[Value]): Obs = vs.map(obs).foldLeft(Obs.empty)(_ ++ _)

    // the contents of objects and arrays of the JDK: the atoms that they reach through objects and arrays of the JDK
    def content(start: Seq[Either[AbstractObject, AbstractArray]]): Content =
      val atoms = mutable.LinkedHashSet[Atom]()
      var unknown = false
      val seen = mutable.HashSet[AnyRef]()
      val work = mutable.Stack[Either[AbstractObject, AbstractArray]](start*)
      def visit(v: Value): Unit = v match
        case Value.ReferenceValue(r) =>
          if r.unknown then unknown = true
          r.objects.filterNot(isDefault).foreach: o =>
            objectAtoms(o, withContents = false).foreach:
              // the JDK's objects inside the contents are traversed: their contents are the contents
              case Atom.Lib(_, _) => work.push(Left(o))
              // an object of a JDK class that the program allocated (e.g., the HashMap of an iterator of a view of
              // the models, or of the iterator of the JDK's bytecode) is in the contents, and so are its contents
              case a @ Atom.Ident(_, t: ClassType) if project.isLibraryType(t) && !isThrowable(t) =>
                atoms += a
                work.push(Left(o))
              case a => atoms += a
          r.arrays.foreach: a =>
            arrayAtoms(a, withContents = false).foreach:
              case Atom.Lib(_, _) => work.push(Right(a))
              case x => atoms += x
        case Value.TopValue => unknown = true
        case _ => ()
      while work.nonEmpty do
        work.pop() match
          case Left(o) => if seen.add(o) then index.objectCells(o).foreach(c => heap.get(c).foreach(visit))
          case Right(a) => if seen.add(a) then index.arrayCells(a).foreach(c => heap.get(c).foreach(visit))
      Content(atoms.toSet, unknown)

    // the state of an object or array of the program
    def identState(id: Atom.Ident): IdentState =
      val xs = idents.getOrElse(id, Set()).toSeq
      val fields = mutable.LinkedHashMap[String, Obs]()
      val libraryParts = mutable.ArrayBuffer[Either[AbstractObject, AbstractArray]]()
      var unknown = false
      xs.foreach:
        case a: AbstractArray =>
          if a.arrayType.componentType.isReferenceType then
            fields("[]") = fields.getOrElse("[]", Obs.empty) ++ obs(read(a.elements))
        case o: AbstractObject =>
          if project.isLibraryType(o.cls.thisType) then libraryParts += Left(o)
          else
            o.fields.foreach: (ident, addr) =>
              if project.isLibraryType(ident.declaringClass) then
                // a field that a JDK superclass declares: part of the contents
                read(addr).foreach:
                  case Value.ReferenceValue(r) =>
                    if r.unknown then unknown = true
                    r.objects.foreach(o => libraryParts += Left(o))
                    r.arrays.foreach(a => libraryParts += Right(a))
                  case _ => ()
              else if ident.fieldType.isReferenceType then
                val key = s"${ident.declaringClass.simpleName}.${ident.name}"
                fields(key) = fields.getOrElse(key, Obs.empty) ++ obs(read(addr))
            // a collection of the program (a subclass of a JDK collection) of the models
            o match
              case _: AbstractCollection | _: AbstractMap => libraryParts += Left(o)
              case _ => ()
      // the contents of a JDK object at a site of the program, without the object itself
      val c = content(libraryParts.toSeq)
      val selfFree = Content(c.atoms.filterNot(_ == id), c.unknown || unknown)
      IdentState(fields.toMap, selfFree)

  // ---------------------------------------------------------------------------------------------------------------
  // The comparison

  enum Verdict:
    // the model does not describe what the deep analysis computes: the model is incorrect
    case Violation
    // the deep analysis computes an unknown value where the model computes a known one: the deep analysis is not
    // precise enough to decide whether the model is correct
    case Inconclusive

  final case class Finding(verdict: Verdict, where: String, detail: String):
    override def toString: String = s"${verdict.toString.toLowerCase} at $where: $detail"

  private val ErrorType = ClassType("java/lang/Error")

  // unmodeled: the library methods without model that the deep analysis called (ProbeRecord.unmodeled)
  final class Comparison(project: Project[URL], unmodeled: collection.Set[String] = Set()):
    val findings: mutable.ArrayBuffer[Finding] = mutable.ArrayBuffer()
    private def violation(where: String, detail: String): Unit = findings += Finding(Verdict.Violation, where, detail)
    private def inconclusive(where: String, detail: String): Unit = findings += Finding(Verdict.Inconclusive, where, detail)

    private def isSubtype(sub: ReferenceType, sup: ReferenceType): Boolean =
      sub == sup || project.classHierarchy.isSubtypeOf(sub, sup)

    // whether the deep atom is described by the model atom (the contents of objects of the JDK are compared by
    // contentLeq, which reports the differences)
    private def atomLeq(d: Atom, m: Atom): Boolean = (d, m) match
      case (Atom.Ident(s1, t1), Atom.Ident(s2, t2)) => s1 == s2 && t1 == t2
      case (Atom.Str(None), Atom.Str(_)) => true
      case (Atom.Str(Some(p)), Atom.Str(None)) => true
      // the contents of strings: the deep analysis does not decide the predicates of strings (isEmpty, equals, ...),
      // whose models return unit values, so a string of the deep analysis that the model does not describe is
      // reported by stringsLeq as inconclusive
      case (Atom.Str(Some(p)), Atom.Str(Some(q))) => p.subsumedBy(q) || p.exact.exists(q.contains)
      case (Atom.ClassObj(None), Atom.ClassObj(_)) => true
      case (Atom.ClassObj(t1), Atom.ClassObj(t2)) => t2.isEmpty || t1 == t2
      case (Atom.Exc(c1, _, _), Atom.Exc(c2, _, _)) => c1 == c2
      case (Atom.Lib(t1, c1), Atom.Lib(t2, c2)) => isSubtype(t1, t2) && contentCovers(c1, c2)
      case _ => false

    // the atoms of the deep contents that the model contents describe (ignoring unknowns)
    private def contentCovers(d: Content, m: Content): Boolean =
      m.unknown || d.atoms.forall(a => m.atoms.exists(atomLeq(a, _)))

    // shown: the model's observation, for the messages
    private def atomsLeq(where: String, ds: Set[Atom], m: Set[Atom], mUnknown: Boolean, shown: String): Unit =
      if !mUnknown then ds.foreach: d =>
        if !m.exists(atomLeq(d, _)) then d match
          // the class of the JDK's object fits, but the contents differ: report what the contents lack
          case Atom.Lib(t, c) if m.exists { case Atom.Lib(t2, _) => isSubtype(t, t2); case _ => false } =>
            val mc = m.collect { case Atom.Lib(t2, c2) if isSubtype(t, t2) => c2 }
            val merged = Content(mc.flatMap(_.atoms), mc.exists(_.unknown))
            contentLeq(s"$where, contents of ${t.toJava}", c, merged)
          // errors (e.g., OutOfMemoryError, ExceptionInInitializerError) can occur everywhere: the analysis ignores
          // them (LIBRARY_MODELS.md)
          case Atom.Exc(c, _, _) if isSubtype(c, ErrorType) => ()
          // raised by the JVM or by the model of a nested call in the JDK's bytecode: they depend on invariants of
          // the JDK's objects (e.g., an index within the array of an ArrayList) that the deep analysis does not know
          // any string (e.g., the contents of a builder that a library method without model made unknown)
          case Atom.Str(None) => inconclusive(where, s"the deep analysis gives an unknown string, the model $shown")
          case Atom.Str(Some(p)) if p.isTop => inconclusive(where, s"the deep analysis gives an unknown string, the model $shown")
          case Atom.Str(_) if m.exists { case Atom.Str(_) => true; case _ => false } =>
            inconclusive(where, s"the deep analysis gives $d, the model $shown")
          case Atom.Exc(c, ExcOrigin.Jvm | ExcOrigin.Model | ExcOrigin.Undecided | ExcOrigin.Infeasible, _) =>
            inconclusive(where, s"the deep analysis gives $d, the model $shown")
          case _ => violation(where, s"the deep analysis gives $d, the model $shown")

    def contentLeq(where: String, d: Content, m: Content): Unit =
      if d.unknown && !m.unknown then inconclusive(where, s"the contents are unknown to the deep analysis, the model gives $m")
      atomsLeq(where, d.atoms, m.atoms, m.unknown, m.toString)

    def obsLeq(where: String, d: Obs, m: Obs): Unit =
      if !m.unknown then
        if d.unknown then inconclusive(where, s"the value is unknown to the deep analysis, the model gives $m")
        if d.maybeNull && !m.maybeNull then
          if unmodeled.nonEmpty then inconclusive(where, s"the deep analysis gives null, maybe the result of a library method without model (${unmodeled.take(3).mkString(", ")}${if unmodeled.size > 3 then ", ..." else ""}), the model $m")
          else if d.default || d.unknown then inconclusive(where, s"the deep analysis gives null, maybe the default value of a field or array element of the JDK or an unknown value ($d), the model $m")
          else violation(where, s"the deep analysis gives null ($d), the model $m")
        atomsLeq(where, d.atoms, m.atoms, m.unknown, m.toString)

    // the states of the objects of the program that the deep observations reached (an object that the model does
    // not reach is reported where it is missing)
    def identsLeq(where: String, d: MergedObserver, m: MergedObserver): Unit =
      for id <- d.idents.keys.toSeq if m.idents.contains(id) do
        val ds = d.identState(id)
        val ms = m.identState(id)
        for (f, o) <- ds.fields do obsLeq(s"$where, $id.$f", o, ms.fields.getOrElse(f, Obs.empty))
        contentLeq(s"$where, contents of $id", ds.content, ms.content)

  // the comparison of one outcome (returning or throwing): the arguments and the value, in the garbage-collected heaps
  final case class Outcome(args: Seq[Value], value: Value, heap: Heap)

  def compareOutcome(project: Project[URL], c: Comparison, label: String, d: Seq[Outcome], m: Seq[Outcome], dRecord: ProbeRecord): Unit =
    def collected(os: Seq[Outcome]) = os.map(o => o.copy(heap = AbstractGC.collect(o.heap, o.args :+ o.value)))
    val dc = collected(d)
    val mc = collected(m)
    val dObservers = dc.map(o => Observer(o.heap, project, dRecord))
    val mObservers = mc.map(o => Observer(o.heap, project))
    // the arguments: the receiver and the parameters of the JDK method
    val arity = d.map(_.args.size).max
    for i <- 0 until arity do
      val dObs = dc.zip(dObservers).map((o, ob) => ob.obs(o.args.lift(i).toSeq)).foldLeft(Obs.empty)(_ ++ _)
      val mObs = mc.zip(mObservers).map((o, ob) => ob.obs(o.args.lift(i).toSeq)).foldLeft(Obs.empty)(_ ++ _)
      c.obsLeq(s"$label: argument $i", dObs, mObs)
    val dv = dc.zip(dObservers).map((o, ob) => ob.obs(o.value)).foldLeft(Obs.empty)(_ ++ _)
    val mv = mc.zip(mObservers).map((o, ob) => ob.obs(o.value)).foldLeft(Obs.empty)(_ ++ _)
    c.obsLeq(s"$label: ${if label == "throws" then "exception" else "result"}", dv, mv)
    // the objects of the program (merged over the evaluations)
    c.identsLeq(label, MergedObserver(dObservers), MergedObserver(mObservers))

  // the observers of several evaluations of the probe, as one (the states of an object are joined)
  final class MergedObserver(parts: Seq[Observer]):
    def idents: Map[Atom.Ident, Unit] = parts.flatMap(_.idents.keys).map(_ -> ()).toMap
    def identState(id: Atom.Ident): IdentState =
      val states = parts.filter(_.idents.contains(id)).map(_.identState(id))
      IdentState(
        states.flatMap(_.fields.keys).distinct.map(f => f -> states.flatMap(_.fields.get(f)).foldLeft(Obs.empty)(_ ++ _)).toMap,
        Content(states.flatMap(_.content.atoms).toSet, states.exists(_.content.unknown)))

  // the result of the comparison of a probe
  final case class Result(findings: Seq[Finding], inputFindings: Seq[Finding], summary: String):
    def violations: Seq[Finding] = findings.filter(_.verdict == Verdict.Violation)
    def inconclusive: Seq[Finding] = (findings ++ inputFindings).filter(_.verdict == Verdict.Inconclusive)
    def inputViolations: Seq[Finding] = inputFindings.filter(_.verdict == Verdict.Violation)

  // compares the records of the probe of the deep analysis (d) and of the analysis with the models (m)
  def compare(project: Project[URL], d: ProbeRecord, m: ProbeRecord): Result =
    val c = Comparison(project, d.unmodeled)
    // the inputs: the arguments in the heap before the call must be related, otherwise the comparison of the
    // outcomes says nothing about the model of the probe (the models of the calls before it differ)
    val inputs = Comparison(project, d.unmodeled)
    if d.before.nonEmpty && m.before.nonEmpty then
      compareOutcome(project, inputs, "before the call", d.before.toSeq.map((a, h) => Outcome(a, Value.Void, h)),
        m.before.toSeq.map((a, h) => Outcome(a, Value.Void, h)), d)
    // the outcomes
    if d.returns.nonEmpty then
      if m.returns.isEmpty then c.findings += Finding(Verdict.Violation, "returns", "the deep analysis returns, the model never returns")
      else compareOutcome(project, c, "returns", d.returns.toSeq.map(Outcome.apply), m.returns.toSeq.map(Outcome.apply), d)
    if d.throws.nonEmpty then
      if m.throws.isEmpty then
        // only the exceptions are compared (there is no heap of the model to compare with)
        val dObs = d.throws.map((a, e, h) => Observer(h, project, d).obs(e)).foldLeft(Obs.empty)(_ ++ _)
        c.obsLeq("throws: exception (the model throws nothing)", dObs.copy(maybeNull = false), Obs.empty)
      else
        // the heap at the throw is the join of the heaps of all exceptions: if the deep analysis throws exceptions
        // that the model does not throw (inconclusively, e.g., of an array access within the JDK), the heaps of their
        // paths are not heaps of the model's exceptions, and their differences are inconclusive as well
        val t = Comparison(project, d.unmodeled)
        compareOutcome(project, t, "throws", d.throws.toSeq.map(Outcome.apply), m.throws.toSeq.map(Outcome.apply), d)
        val dExc = d.throws.map((a, e, h) => Observer(h, project, d).obs(e)).foldLeft(Obs.empty)(_ ++ _)
        val mExc = m.throws.map((a, e, h) => Observer(h, project).obs(e)).foldLeft(Obs.empty)(_ ++ _)
        val excluded = !mExc.unknown && (dExc.unknown || dExc.atoms.exists:
          case Atom.Exc(cd, _, _) => !mExc.atoms.exists { case Atom.Exc(cm, _, _) => cd == cm; case _ => false }
          case _ => false)
        c.findings ++= t.findings.map(f => if excluded && f.where != "throws: exception" then f.copy(verdict = Verdict.Inconclusive) else f)
    // the callbacks: every method of the program that the JDK method calls
    d.callbacksOfNestedModels.filterNot(m.callbacks.contains).foreach(mth => c.findings += Finding(Verdict.Inconclusive, "callbacks",
      s"the model of a nested call in the deep analysis calls ${mth.classFile.thisType.simpleName}.${mth.name}${mth.descriptor.toJVMDescriptor}, the model does not"))
    val missing = d.callbacks.filterNot(m.callbacks.contains)
    missing.foreach(mth => c.findings += Finding(Verdict.Violation, "callbacks",
      s"the deep analysis calls ${mth.classFile.thisType.simpleName}.${mth.name}${mth.descriptor.toJVMDescriptor}, the model does not"))
    def heapSizes(r: ProbeRecord) =
      val all = (r.returns ++ r.throws).toSeq
      val before = all.map(_._3.size).sum
      val after = all.map((a, v, h) => AbstractGC.collect(h, a :+ v).size).sum
      s"$after of $before cells live"
    val summary =
      s"deep: returns ${d.returns.size}x, throws ${d.throws.size}x, ${heapSizes(d)}, callbacks ${d.callbacks.map(_.name).mkString(",")}; " +
      s"model: returns ${m.returns.size}x, throws ${m.throws.size}x, ${heapSizes(m)}, callbacks ${m.callbacks.map(_.name).mkString(",")}"
    Result(c.findings.toSeq.distinct, inputs.findings.toSeq.distinct, summary)
