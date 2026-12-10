package sturdy.language.bytecode.algorithms.java6

import org.opalj.bi.{ACC_PRIVATE, ACC_PROTECTED, ACC_PUBLIC, ACC_SUPER}
import org.opalj.br.analyses.Project
import org.opalj.br.{ArrayType, ClassFile, ClassType, Field, Method, MethodDescriptor, ReferenceType}
import sturdy.language.bytecode.abstractions.{FieldIdent, InvokeType, StaticMethodDeclaration}
import sturdy.language.bytecode.util.ClassTypeValues

import java.net.URL
import scala.annotation.tailrec

// note that these algorithms incorporate some of the semantics defined in §5.3 of the jvm specification
//
// The algorithms were originally implemented following the Java 6 JVM specification.
// Class files produced by modern compilers rely on features that were introduced later and that
// change the semantics of linking. The following parts follow the Java 11+ specification instead:
// - default methods in interfaces (Java 8): method resolution and selection consider the
//   maximally-specific superinterface methods (§5.4.3.3, §5.4.6)
// - nestmates (Java 11): private members are accessible within the same nest (§5.4.4) and private
//   methods are invoked with invokevirtual/invokeinterface, in which case no method selection takes place (§5.4.6)
// - invokespecial only performs a superclass lookup if the referenced class is a proper superclass (§6.5 invokespecial)

// §5.4.3.1 class and interface resolution
def resolveClass(c: ReferenceType, d: ClassType)(using throwClass: ClassType => Nothing)(using Project[URL]): ReferenceType =
  val resC = c match
    case c: ArrayType if c.componentType.isReferenceType => ArrayType(resolveClass(c.componentType.asReferenceType, d))
    case c => c
  if !accessControl(resC, d) then
    throwClass(ClassTypeValues.IllegalAccessError)
  resC

// §5.4.3.2 field resolution
def resolveField(field: FieldIdent, d: ClassType)(using throwClass: ClassType => Nothing)(using project: Project[URL]): Field =
  resolveClass(field.declaringClass, d)
  val c = getCF(field.declaringClass)
  (c.fields.find(field.matchesField).orElse:
    project.classHierarchy.directSuperinterfacesOf(c.thisType).flatMap(getCF(_).fields).find(field.matchesField).orElse:
      c.superclassType.map(superC => resolveField(FieldIdent(superC, field.name, field.fieldType), d))) match
    case None =>
      throwClass(ClassTypeValues.NoSuchFieldError)
    case Some(f) =>
      if !accessControl(f, d) then
        throwClass(ClassTypeValues.IllegalAccessError)
      f

// §5.4.3.3 method resolution
def resolveMethod(staticMethod: StaticMethodDeclaration, d: ClassType)(using throwClass: ClassType => Nothing)(using project: Project[URL]): Method =
  resolveClass(staticMethod.declaringClass, d)
  val cf = getCF(staticMethod.declaringClass)
  if cf.isInterfaceDeclaration then
    throwClass(ClassTypeValues.IncompatibleClassChangeError)
  superClassFileIterator(cf).flatMap(_.findMethod(staticMethod.name, staticMethod.descriptor))
  .nextOption().orElse:
    // signature polymorphic methods of MethodHandle and VarHandle (§2.9.3) match any descriptor
    signaturePolymorphicMethod(cf, staticMethod.name)
  .orElse:
    // §5.4.3.3 step 3: maximally-specific superinterface methods
    val candidates = maximallySpecificSuperinterfaceMethods(cf.thisType, staticMethod.name, staticMethod.descriptor)
    candidates.filter(_.isNotAbstract) match
      case Seq(m) => Some(m)
      case _ => candidates.headOption.orElse(superinterfaceMethods(cf.thisType, staticMethod.name, staticMethod.descriptor).headOption)
  match
    case None =>
      throwClass(ClassTypeValues.NoSuchMethodError)
    case Some(method) =>
      if method.isAbstract && !cf.isAbstract then
        throwClass(ClassTypeValues.AbstractMethodError)
      if !accessControl(method, d) then
        throwClass(ClassTypeValues.IllegalAccessError)
      method

// §5.4.3.4 interface method resolution
def resolveInterfaceMethod(staticMethod: StaticMethodDeclaration, d: ClassType)(using throwClass: ClassType => Nothing)(using project: Project[URL]): Method =
  resolveClass(staticMethod.declaringClass, d)
  val cf = getCF(staticMethod.declaringClass)
  if !cf.isInterfaceDeclaration then
    throwClass(ClassTypeValues.IncompatibleClassChangeError)
  def matches(m: Method) = m.name == staticMethod.name && m.descriptor == staticMethod.descriptor
  // 1. methods declared in the interface itself
  cf.methods.find(matches)
  // 2. public instance methods of java.lang.Object
  .orElse(getCF(ClassType.Object).methods.find(m => matches(m) && m.isPublic && m.isNotStatic))
  // 3. the maximally-specific superinterface method, if there is exactly one that is not abstract
  .orElse:
    val candidates = maximallySpecificSuperinterfaceMethods(cf.thisType, staticMethod.name, staticMethod.descriptor)
    candidates.filter(_.isNotAbstract) match
      case Seq(m) => Some(m)
      // 4. any non-private, non-static superinterface method
      case _ => candidates.headOption.orElse(superinterfaceMethods(cf.thisType, staticMethod.name, staticMethod.descriptor).headOption)
  .getOrElse:
    throwClass(ClassTypeValues.NoSuchMethodError)

// §5.4.4
@tailrec
def accessControl(e: ReferenceType | Field | Method, d: ClassType)(using ClassType => Nothing)(using project: Project[URL]): Boolean = e match
  case c: ReferenceType => c match
    case classType: ClassType =>
      getCF(classType).isPublic || classType.packageName == d.packageName
    case ArrayType(c) if c.isReferenceType =>
      accessControl(c.asReferenceType, d)
    case _: ArrayType =>
      true // primitive types are always accessible
  // c.isPublic || c.thisType.packageName == d.packageName
  case r: (Field | Method) =>
    val c = (r match
      case r: Field => r.classFile
      case r: Method => r.classFile
      ).thisType
    r.visibilityModifier match
      case Some(ACC_PUBLIC) =>
        true
      case Some(ACC_PROTECTED) =>
        c.packageName == d.packageName || d.isSubtypeOf(c)(using project.classHierarchy)
      case Some(ACC_PRIVATE) =>
        // nestmates may access each other's private members (Java 11)
        c == d || nestHost(c) == nestHost(d) || getCF(d).nestedClasses.contains(c) || isSyntheticProxyFor(d, c)
      case None => // package-private
        c.packageName == d.packageName

// selection algorithm for invokeinterface, which coincides with the one of invokevirtual since Java 8 (§5.4.6)
def selectInterfaceMethod(resolvedMethod: Method, dynamicClass: ClassFile)(using throwClass: ClassType => Nothing)(using Project[URL]): Method =
  selectVirtualMethod(resolvedMethod, dynamicClass)

// §6.5 invokespecial: the lookup in the superclass only happens if the symbolic reference names a proper superclass
// of the current class; in all other cases (constructors, private methods, interface methods) the resolved method is invoked.
def selectSpecialMethod(resolvedMethod: Method, dynamicClass: ClassFile, currentClass: ClassFile)(using throwClass: ClassType => Nothing)(using project: Project[URL]): Method =
  val resolvedClass = resolvedMethod.classFile
  if ACC_SUPER.isSet(currentClass.accessFlags) && !resolvedMethod.isInitializer && !resolvedClass.isInterfaceDeclaration &&
    resolvedClass.thisType != currentClass.thisType && currentClass.thisType.isSubtypeOf(resolvedClass.thisType)(using project.classHierarchy) then
    superClassFileIterator(getCF(currentClass.superclassType.get)).flatMap(_.methods).find: m =>
      m.isNotStatic && m.name == resolvedMethod.name && m.descriptor == resolvedMethod.descriptor
    .orElse:
      maximallySpecificSuperinterfaceMethods(currentClass.superclassType.get, resolvedMethod.name, resolvedMethod.descriptor).filter(_.isNotAbstract).headOption
    .getOrElse:
      throwClass(ClassTypeValues.AbstractMethodError)
  else
    resolvedMethod

// §5.4.6 method selection (Java 11+)
def selectVirtualMethod(resolvedMethod: Method, dynamicClass: ClassFile)(using throwClass: ClassType => Nothing)(using project: Project[URL]): Method =
  // private methods are not overridden and invoked directly (nestmates, Java 11)
  if resolvedMethod.isPrivate then return resolvedMethod
  superClassFileIterator(dynamicClass).flatMap: c =>
    c.methods.find(m => canOverride(m, resolvedMethod))
  .nextOption().getOrElse:
    // default methods
    maximallySpecificSuperinterfaceMethods(dynamicClass.thisType, resolvedMethod.name, resolvedMethod.descriptor).filter(_.isNotAbstract) match
      case Seq(m) => m
      case Seq() => throwClass(ClassTypeValues.AbstractMethodError)
      case _ => throwClass(ClassTypeValues.IncompatibleClassChangeError)

// §5.4.5 whether mC can override mA
def canOverride(mC: Method, mA: Method): Boolean =
  mC.isNotStatic && !mC.isPrivate && mC.name == mA.name && mC.descriptor == mA.descriptor &&
    (mA.isPublic || mA.isProtected || mA.classFile.thisType.packageName == mC.classFile.thisType.packageName ||
      // methods of interfaces are always public, but class files may contain abstract implementations of them
      mA.classFile.isInterfaceDeclaration)

// all non-static, non-private methods with the given name and descriptor declared in a (transitive) superinterface of c
def superinterfaceMethods(c: ClassType, name: String, descriptor: MethodDescriptor)(using project: Project[URL]): Seq[Method] =
  val hierarchy = project.classHierarchy
  hierarchy.allSupertypes(c, reflexive = false).iterator
    .filter(t => hierarchy.isInterface(t).isYes)
    .flatMap(project.classFile)
    .flatMap(_.findMethod(name, descriptor))
    .filter(m => m.isNotStatic && !m.isPrivate)
    .toSeq

// §5.4.3.3 maximally-specific superinterface methods: no other candidate is declared in a subinterface
def maximallySpecificSuperinterfaceMethods(c: ClassType, name: String, descriptor: MethodDescriptor)(using project: Project[URL]): Seq[Method] =
  val candidates = superinterfaceMethods(c, name, descriptor)
  candidates.filterNot: m =>
    candidates.exists: other =>
      (other ne m) && other.classFile.thisType != m.classFile.thisType &&
        project.classHierarchy.isSubtypeOf(other.classFile.thisType, m.classFile.thisType)

// resolution and selection of the method invoked by invokevirtual, invokeinterface or invokespecial on an object of
// the given class, including the checks that may raise linkage errors (§6.5)
def selectMethodForInvocation(invokeType: InvokeType, staticMethod: StaticMethodDeclaration, receiverClass: ClassFile, callingClass: ClassFile)(using throwClass: ClassType => Nothing)(using project: Project[URL]): Method =
  // the code generated by OPAL's invokedynamic rewriting does not always set the isInterface flag of method references
  // correctly, so we decide based on the referenced class whether to use method or interface method resolution
  def resolve(): Method =
    if project.classHierarchy.isInterface(staticMethod.declaringClass).isYes then resolveInterfaceMethod(staticMethod, callingClass.thisType)
    else resolveMethod(staticMethod, callingClass.thisType)
  invokeType match
    case InvokeType.Interface =>
      if !isSubtypeOf(receiverClass, staticMethod.declaringClass) then
        throwClass(ClassTypeValues.IncompatibleClassChangeError)
      val resolvedMethod = resolveInterfaceMethod(staticMethod, callingClass.thisType)
      val selectedMethod = selectInterfaceMethod(resolvedMethod, receiverClass)
      // java 6 requires the method to be public; since java 11 private methods are allowed as well (nestmates)
      if !selectedMethod.isPublic && !selectedMethod.isPrivate then
        throwClass(ClassTypeValues.IllegalAccessError)
      if selectedMethod.isAbstract then
        throwClass(ClassTypeValues.AbstractMethodError)
      selectedMethod
    case InvokeType.Virtual =>
      val resolvedMethod = resolve()
      if resolvedMethod.isStatic then
        throwClass(ClassTypeValues.IncompatibleClassChangeError)
      val selectedMethod = selectVirtualMethod(resolvedMethod, receiverClass)
      if selectedMethod.isAbstract then
        throwClass(ClassTypeValues.AbstractMethodError)
      selectedMethod
    // invokespecial may refer to interface methods (super calls of default methods and private interface methods)
    case InvokeType.Special(_) =>
      val resolvedMethod = resolve()
      if resolvedMethod.isConstructor && resolvedMethod.classFile.thisType != staticMethod.declaringClass then
        throwClass(ClassTypeValues.NoSuchMethodError)
      if resolvedMethod.isStatic then
        throwClass(ClassTypeValues.IncompatibleClassChangeError)
      // the verifier cannot check the receiver of invokespecial in interfaces, so the VM checks that it is a subtype
      // of the calling interface (since Java 11, LinkResolver::runtime_resolve_special_method)
      if callingClass.isInterfaceDeclaration && !resolvedMethod.isConstructor && !isSubtypeOf(receiverClass, callingClass.thisType) then
        throwClass(ClassTypeValues.IllegalAccessError)
      val selectedMethod = selectSpecialMethod(resolvedMethod, receiverClass, callingClass)
      if selectedMethod.isAbstract then
        throwClass(ClassTypeValues.AbstractMethodError)
      selectedMethod

private val signaturePolymorphicClasses = Set("java/lang/invoke/MethodHandle", "java/lang/invoke/VarHandle")

def signaturePolymorphicMethod(cf: ClassFile, name: String): Option[Method] =
  if !signaturePolymorphicClasses.contains(cf.thisType.fqn) then None
  else cf.methods.find: m =>
    m.name == name && m.isNative && m.isVarargs && m.parameterTypes == Seq(ArrayType(ClassType.Object))

private def nestHost(c: ClassType)(using project: Project[URL]): ClassType =
  project.nests.getOrElse(c, c)

// OPAL rewrites invokedynamic-based lambdas into synthetic proxy classes, whose methods invoke the
// private synthetic lambda bodies of the class that contains the lambda expression.
private def isSyntheticProxyFor(d: ClassType, c: ClassType)(using project: Project[URL]): Boolean =
  d.fqn.startsWith(c.fqn + "$") && d.fqn.endsWith("$Lambda")

// throws scala exception on failure
def getCFUnchecked(c: ReferenceType)(using project: Project[URL]): ClassFile =
  project.classFile(c.mostPreciseClassType).get

// throws NoClassDefFoundError on failure
def getCF(c: ReferenceType)(using project: Project[URL], throwClass: ClassType => Nothing): ClassFile =
  project.classFile(c.mostPreciseClassType).getOrElse:
    throwClass(ClassTypeValues.NoClassDefFoundError)

// the iterator is reflexive
def superClassFileIterator(cf: ClassFile)(using Project[URL], ClassType => Nothing): Iterator[ClassFile] = new Iterator[ClassFile]:
  var state: Option[ClassFile] = Some(cf)

  override def hasNext: Boolean = state.isDefined

  override def next(): ClassFile =
    val cf = state.get
    state = cf.superclassType.map(getCF)
    cf

// whether the class of the class file is a subtype of t, also for a class file that is not part of the project (the
// proxy classes that the concrete interpreter defines at run time, whose superclass and interfaces are in the project)
def isSubtypeOf(cf: ClassFile, t: ReferenceType)(using project: Project[URL]): Boolean =
  val hierarchy = project.classHierarchy
  if project.classFile(cf.thisType).isDefined then hierarchy.isSubtypeOf(cf.thisType, t)
  else cf.thisType == t || (cf.superclassType.toSeq ++ cf.interfaceTypes).exists(s => hierarchy.isSubtypeOf(s, t))
