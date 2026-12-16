package sturdy.language.bytecode

import org.opalj.br.ClassType
import sturdy.{IsSound, Soundness}
import sturdy.language.bytecode.abstractions.{Addr, HandleKind, Site}
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.concrete.ConcreteInterpreter
import sturdy.values.types.BaseType

import scala.annotation.tailrec

object AbstractInterpreterSoundness {
  type CValue = ConcreteInterpreter.Value
  type AValue = AbstractInterpreter.Value
  val CValue = ConcreteInterpreter.Value
  val AValue = AbstractInterpreter.Value

  def inGamma[A](c: A, a: BaseType[A], same: (A, A) => Boolean = (x: A, y: A) => x == y): Boolean =
    InstructionSoundness.inGamma(c, a, same)

  // whether the concrete value is in the concretization of the abstract value; the concrete interpreter instance is
  // needed to inspect concrete objects whose abstract allocation site differs from the concrete one (see describesObject)
  given valueSoundness(using interp: ConcreteInterpreter.Instance): Soundness[CValue, AValue] with
    override def isSound(c: CValue, a: AValue): IsSound = (c, a) match
      case (_, AValue.TopValue) => IsSound.Sound
      case (CValue.Int32(i), AValue.Int32(t)) => IsSound(inGamma(i, t), s"int $i is not described by $t")
      case (CValue.Int64(l), AValue.Int64(t)) => IsSound(inGamma(l, t), s"long $l is not described by $t")
      case (CValue.Float32(f), AValue.Float32(t)) => IsSound(inGamma(f, t, InstructionSoundness.sameFloat), s"float $f is not described by $t")
      case (CValue.Float64(d), AValue.Float64(t)) => IsSound(inGamma(d, t, InstructionSoundness.sameDouble), s"double $d is not described by $t")
      case (CValue.Void, AValue.Void) => IsSound.Sound
      case (CValue.ReferenceValue(r), AValue.ReferenceValue(ar)) =>
        if ar.unknown then IsSound.Sound
        else r match
          case ConcreteInterpreter.RefValue.Null => IsSound(ar.maybeNull, "null is not described by a reference that is never null")
          case ConcreteInterpreter.RefValue.Object((site, _), cls, _) =>
            // the abstract sites are compared without their context (Site.InContext: the concrete interpreter does
            // not distinguish contexts)
            IsSound(ar.objects.exists(o => (o.cls.thisType == cls.thisType && (o.oid.addrs.contains(Addr.Object(site)) ||
              o.oid.addrs.exists:
                case Addr.Object(abstractSite) => abstractSite.base == site || describesObject(interp, c, site, abstractSite.base)
                case _ => false)) ||
              // the class of a view of a library model is the interface that the library method declares (AbstractJDKModels),
              // or Proxy for proxies, whose concrete classes are not part of the project (ConcreteProxies)
              (AbstractInterpreter.isLibraryView(o) && sturdy.language.bytecode.algorithms.java6.isSubtypeOf(cls, o.cls.thisType)(using interp.project)) ||
              // the instances of lambdas of LambdaMetafactory, whose concrete classes are synthesized (ConcreteMethodHandleModel)
              (AbstractInterpreter.isLibraryView(o) && interp.jdkModels.methodHandleModel.lambdaClassFile(cls.thisType).exists(_.interfaceTypes.exists(i => i == o.cls.thisType || interp.project.classHierarchy.isSubtypeOf(i, o.cls.thisType))))),
              s"no abstract object describes the object of class ${cls.thisType.toJava} allocated at $site")
          case ConcreteInterpreter.RefValue.Array((site, _), _, arrayType, size) =>
            IsSound(ar.arrays.exists(arr => arr.arrayType == arrayType && inGamma(size, arr.length) && (arr.aid.addrs.contains(Addr.Array(site)) ||
              arr.aid.addrs.exists:
                case Addr.Array(abstractSite) => abstractSite.base == site || isModeledLibraryAllocation(interp, site, abstractSite.base)
                case _ => false)),
              s"no abstract array describes the array ${arrayType.toJava}[$size] allocated at $site")
      case _ => IsSound.NotSound(s"$c and $a are values of different kinds")

  // whether the abstract allocation site of an object (of the same class) describes a concrete object allocated at
  // another site. The analysis allocates some objects at sites that identify what they represent:
  //   - all string literals with the same content at Site.StringLiteral (the concrete interpreter allocates a literal
  //     at the first ldc that loads it)
  //   - the strings that the models of library methods compute at Site.ComputedString, whose pattern describes their
  //     content (the concrete interpreter executes the library methods, which allocate the strings)
  //   - the class object of a type at Site.ClassObject (the concrete interpreter at the site that first needs it)
  //   - the reflective object of a class member at Site.ReflectiveMember
  //   - the cached boxes of primitive values at Site.BoxedConstant, other boxes at Site.Box(call site of valueOf)
  //   - the service providers that ServiceLoader instantiates at Site.ServiceProvider (the class is compared above)
  //   - the exceptions that the JVM and the models raise at Site.VMException (the class is compared above)
  private def describesObject(interp: ConcreteInterpreter.Instance, c: CValue, concreteSite: Site, abstractSite: Site): Boolean =
    abstractSite match
      case Site.StringLiteral(s) => s == interp.jdkModels.hostString(c)
      // the strings that the models of the analysis compute (AbstractJDKModels), described by their pattern
      case Site.ComputedString(p) => try p.contains(interp.jdkModels.hostString(c)) catch case _: Exception => false
      case Site.ClassObject(t) => try interp.typeOfClassObject(c) == t catch case _: IllegalArgumentException => false
      case Site.ReflectiveMember(m) => reflectedMember(interp, c).contains(m)
      case Site.BoxedConstant(bt, v) => boxedValue(interp, c, bt).contains(v)
      case Site.Box(_) => true
      // the exceptions of a class that the JVM or the models raise (the class is compared above)
      case Site.VMException(_) => true
      // the objects of the method handle model (AbstractMethodHandleModel)
      case Site.LookupObject(cls, modes) => lookupOf(interp, c).contains((cls, modes))
      case Site.MethodTypeObject(d) => methodTypeOf(interp, c).contains(d)
      case Site.MethodHandleObject(kind, tpe, varargs, allocation) =>
        interp.jdkModels.methodHandleModel.handleInfo(c).exists: h =>
          tpe.forall(d => d.parameterTypes == h.tpe.params && d.returnType == h.tpe.ret) && h.varargs == varargs && ((kind, h.kind) match
            case (HandleKind.Invoke(m, _), interp.jdkModels.methodHandleModel.Kind.Invoke(cm, _)) => m == cm
            case (HandleKind.GetField(f), interp.jdkModels.methodHandleModel.Kind.GetField(cf)) => f == cf
            case (HandleKind.PutField(f), interp.jdkModels.methodHandleModel.Kind.PutField(cf)) => f == cf
            case (HandleKind.Invoke(_, _) | HandleKind.GetField(_) | HandleKind.PutField(_), _) => false
            // adapted handles are allocated at the call site of the combinator (or in the library)
            case _ => allocation == concreteSite || isModeledLibraryAllocation(interp, concreteSite, allocation))
      // the instances of a service provider class that ServiceLoader creates (with reflection, in the library)
      case Site.ServiceProvider(_) => isModeledLibraryAllocation(interp, concreteSite, Site.External)
      case _ => isModeledLibraryAllocation(interp, concreteSite, abstractSite)


  // the analysis models some library methods (e.g., reflection) and allocates their results at the call site in the
  // application, while the concrete interpreter executes the library method, which allocates the result itself
  @tailrec
  private def isModeledLibraryAllocation(interp: ConcreteInterpreter.Instance, concreteSite: Site, abstractSite: Site): Boolean =
    def inLibrary(s: Site): Boolean = s match
      case Site.Instruction(mth, _) => interp.project.isLibraryType(mth.classFile.thisType)
      case Site.FieldInitialization(s, _) => inLibrary(s)
      case Site.ArrayElementInitialization(s, _) => inLibrary(s)
      case _ => true
    abstractSite match
      case Site.Instruction(mth, pc) =>
        inLibrary(concreteSite) && mth.body.exists(_.instructions(pc).isInstanceOf[org.opalj.br.instructions.MethodInvocationInstruction])
      // objects that the reflection model allocates once per class or member (e.g., the simple name of a class); the
      // concrete interpreter allocates them in the library or at the call site
      case Site.FieldInitialization(Site.ClassObject(_) | Site.ReflectiveMember(_), _) => true
      case Site.ArrayElementInitialization(s, _) => isModeledLibraryAllocation(interp, concreteSite, s)
      // allocated by the library (e.g., the service providers)
      case Site.External => inLibrary(concreteSite)
      case _ => false

  private val LookupClass = ClassType("java/lang/invoke/MethodHandles$Lookup")
  private val MethodTypeClass = ClassType("java/lang/invoke/MethodType")

  // the lookup class and the access modes of a concrete lookup
  private def lookupOf(interp: ConcreteInterpreter.Instance, c: CValue): Option[(ClassType, Int)] =
    try
      val cls = interp.typeOfClassObject(interp.jdkModels.readField(c, abstractions.FieldIdent(LookupClass, "lookupClass", ClassType.Class)))
      val modes = interp.jdkModels.readField(c, abstractions.FieldIdent(LookupClass, "allowedModes", org.opalj.br.IntegerType)).asInt32(using interp.failure)
      Some((cls.asClassType, modes))
    catch case _: Exception => None

  // the descriptor of a concrete method type
  private def methodTypeOf(interp: ConcreteInterpreter.Instance, c: CValue): Option[org.opalj.br.MethodDescriptor] =
    try
      val ret = interp.typeOfClassObject(interp.jdkModels.readField(c, abstractions.FieldIdent(MethodTypeClass, "rtype", ClassType.Class)))
      val params = interp.jdkModels.arrayElements(interp.jdkModels.readField(c, abstractions.FieldIdent(MethodTypeClass, "ptypes", org.opalj.br.ArrayType(ClassType.Class))))
        .map(p => interp.typeOfClassObject(p).asFieldType)
      Some(org.opalj.br.MethodDescriptor(scala.collection.immutable.ArraySeq.from(params), ret))
    catch case _: Exception => None

  // the class member reflected by a concrete java.lang.reflect.Method, Constructor or Field object
  private def reflectedMember(interp: ConcreteInterpreter.Instance, c: CValue): Option[org.opalj.br.ClassMember] =
    try
      val cls = interp.jdkModels.typeOf(c).asClassType
      val clazz = interp.typeOfClassObject(interp.jdkModels.readField(c, abstractions.FieldIdent(cls, "clazz", ClassType.Class))).asClassType
      val slot = interp.jdkModels.readField(c, abstractions.FieldIdent(cls, "slot", org.opalj.br.IntegerType)).asInt32(using interp.failure)
      interp.project.classFile(clazz).flatMap: cf =>
        if cls == ClassType("java/lang/reflect/Field") then cf.fields.lift(slot) else cf.methods.lift(slot)
    catch case _: Exception => None

  // the value of a concrete box of the primitive type
  private def boxedValue(interp: ConcreteInterpreter.Instance, c: CValue, bt: org.opalj.br.BaseType): Option[Long] =
    try
      val cls = interp.jdkModels.typeOf(c).asClassType
      interp.jdkModels.readField(c, abstractions.FieldIdent(cls, "value", bt)) match
        case CValue.Int32(i) => Some(i.toLong)
        case CValue.Int64(l) => Some(l)
        case _ => None
    catch case _: Exception => None
}
