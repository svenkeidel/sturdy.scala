package sturdy.language.bytecode.concrete

import org.opalj.bi.{ACC_FINAL, ACC_NATIVE, ACC_PUBLIC, ACC_SUPER}
import org.opalj.br.*
import sturdy.language.bytecode.abstractions.{FieldIdent, Site}
import sturdy.language.bytecode.algorithms.java6.{isSubtypeOf, selectVirtualMethod}
import sturdy.language.bytecode.concrete.ConcreteInterpreter.{RefValue, Value}
import sturdy.language.bytecode.generic.MethodModels.Fixed

import scala.collection.immutable.ArraySeq
import scala.collection.mutable

// Proxies (java.lang.reflect.Proxy) in the concrete interpreter, which the JDK creates for annotations
// (AnnotationParser.annotationForMap) and the program creates with Proxy.newProxyInstance.
//
// The JDK generates the class of a proxy (ProxyGenerator) and defines it in a dynamic module, which requires the
// module system and the definition of classes at run time. Instead, the interpreter creates the class file of a proxy
// class itself, as ProxyGenerator does: a final class $ProxyN (public in package jdk.proxy1, or, if an interface is
// not public, not public in its package) that extends Proxy, implements the interfaces, has a constructor that takes
// the invocation handler, and overrides hashCode, equals, toString and all methods of the interfaces. The class file is
// not part of the project; the interpreter looks it up here (ConcreteInterpreter.getClassFile and createObject,
// ConcreteJDKModels.classFileOf).
// The methods of the class are native, so the interpreter invokes them through the models (invokeProxyMethod), which
// call InvocationHandler.invoke with the proxy, the Method of the interface (or of Object) and the boxed arguments (null
// without arguments), and unbox and check the result.
//
// Unlike generated proxies, the methods do not wrap checked exceptions that the method of the interface does not
// declare in an UndeclaredThrowableException.
class ConcreteProxies(natives: ConcreteJDKModels):
  import natives.*
  import natives.interp.throwClass

  private given sturdy.effect.failure.Failure = natives.interp.failure
  private given project: org.opalj.br.analyses.Project[java.net.URL] = natives.interp.project

  private val ProxyClass = ClassType("java/lang/reflect/Proxy")
  private val InvocationHandlerClass = ClassType("java/lang/reflect/InvocationHandler")
  private val ProxyHandler = FieldIdent(ProxyClass, "h", InvocationHandlerClass)

  // a proxy class: its class file, and the method of an interface (or of Object) that each of its methods implements
  private case class ProxyClassInfo(classFile: ClassFile, implemented: Map[MethodSignature, Method])

  // the proxy classes by their interfaces (in order), as the JDK caches them per class loader
  private val byInterfaces = mutable.Map[Seq[ClassType], ProxyClassInfo]()
  private val byType = mutable.Map[ClassType, ProxyClassInfo]()

  // the Method objects passed to the invocation handlers, one per method, as the static fields of a generated class
  private val methodObjects = mutable.Map[Method, Value]()

  def classFile(t: ClassType): Option[ClassFile] = byType.get(t).map(_.classFile)

  def isProxyClass(t: Type): Boolean = t match
    case ct: ClassType => byType.contains(ct)
    case _ => false

  def newProxyInstance(interfaces: Value, handler: Value)(using site: Site, fixed: Fixed): Value =
    if isNull(handler) then throwNPE
    val proxy = createInstance(validProxyClass(interfaces).classFile)
    writeField(proxy, ProxyHandler, handler)
    proxy

  // Proxy.getProxyClass: the class object of the proxy class of the interfaces
  def getProxyClass(interfaces: Value)(using site: Site, fixed: Fixed): Value =
    interp.classObject(validProxyClass(interfaces).classFile.thisType)

  // the proxy class of the interfaces (an array of class objects), which must be distinct interfaces, whose
  // non-public interfaces are in the same package (Proxy.ProxyBuilder.validateProxyInterfaces), and whose methods
  // with the same name and parameters have compatible return types (ProxyGenerator.checkReturnTypes)
  private def validProxyClass(interfaces: Value)(using site: Site): ProxyClassInfo =
    if isNull(interfaces) then throwNPE
    val types = arrayElements(interfaces).map: c =>
      if isNull(c) then throwNPE
      classType(c)
    def iae: Nothing = throwClass(site)(ClassType("java/lang/IllegalArgumentException"))
    if types.distinct.size != types.size || types.exists(t => !classFileOf(t).exists(_.isInterfaceDeclaration)) then iae
    val classTypes = types.map(_.asClassType)
    if classTypes.filterNot(t => project.classFile(t).exists(_.isPublic)).map(_.packageName).distinct.size > 1 then iae
    val info = proxyClass(classTypes)
    info.implemented.values.groupBy(m => (m.name, m.parameterTypes)).values.foreach: ms =>
      val returnTypes = ms.map(_.returnType).toSeq.distinct
      if returnTypes.size > 1 && (returnTypes.exists(!_.isReferenceType) ||
          !returnTypes.exists(r => returnTypes.forall(o => isSubtype(r, o)))) then iae
    info

  // an instance of a proxy class without a handler (its constructor sets the handler), with the fields of Proxy
  def createInstance(cf: ClassFile)(using site: Site): Value =
    interp.objectOps.makeObject(interp.objAlloc(site), cf, interp.buildFieldSeq(
      project.classFile(ProxyClass).toSeq.flatMap(_.fields.filter(_.isNotStatic))))

  // Proxy.getInvocationHandler
  def invocationHandler(proxy: Value)(using site: Site): Value =
    if isNull(proxy) then throwNPE
    if !isProxyClass(typeOf(proxy)) then throwClass(site)(ClassType("java/lang/IllegalArgumentException"))
    readField(proxy, ProxyHandler)

  // the invocation of a method of a proxy class
  def invokeProxyMethod(mth: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    byType.get(mth.classFile.thisType).filter(_.classFile eq mth.classFile).map: info =>
      if mth.isConstructor then
        // the constructor Proxy(InvocationHandler) requires a handler
        if isNull(args(1)) then throwNPE
        writeField(args.head, ProxyHandler, args(1))
        void
      else callHandler(info.implemented(mth.signature), mth, args)

  private def callHandler(implemented: Method, mth: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Value =
    val proxy = args.head
    val handler = readField(proxy, ProxyHandler)
    val params = args.tail.zip(mth.parameterTypes).map((v, t) => box(t, v))
    val argArray = if params.isEmpty then nullValue else newArray(ClassType.Object, params)
    val invoke = findMethod(InvocationHandlerClass, "invoke", "(Ljava/lang/Object;Ljava/lang/reflect/Method;[Ljava/lang/Object;)Ljava/lang/Object;")
    if isNull(handler) then throwNPE
    val selected = selectVirtualMethod(invoke, interp.getClassFile(typeOf(handler).mostPreciseClassType))(using throwClass(site))
    val result = interp.invoke(selected, Seq(handler, proxy, methodObject(implemented), argArray))
    mth.returnType match
      case VoidType => void
      case bt: BaseType =>
        if isNull(result) then throwNPE
        if typeOf(result) != wrapper(bt) then throwClass(site)(ClassType("java/lang/ClassCastException"))
        unbox(bt, result)
      case rt: ReferenceType =>
        if !isNull(result) && !isSubtype(typeOf(result), rt) then throwClass(site)(ClassType("java/lang/ClassCastException"))
        result
      case CTIntType => throw IllegalArgumentException("CTIntType is not the return type of a method")

  private def wrapper(bt: BaseType): ClassType = bt match
    case BooleanType => ClassType.Boolean
    case ByteType => ClassType.Byte
    case CharType => ClassType.Character
    case ShortType => ClassType.Short
    case IntegerType => ClassType.Integer
    case LongType => ClassType.Long
    case FloatType => ClassType.Float
    case DoubleType => ClassType.Double

  private def methodObject(m: Method)(using Site, Fixed): Value =
    methodObjects.getOrElseUpdate(m, reflection.methodObject(m))

  private def proxyClass(interfaces: Seq[ClassType]): ProxyClassInfo = byInterfaces.getOrElseUpdate(interfaces, {
    // the proxy class of non-public interfaces is in their package and not public (Proxy.ProxyBuilder.mapToModule)
    val nonPublicPackage = interfaces.filterNot(t => project.classFile(t).exists(_.isPublic)).map(_.packageName).headOption
    val thisType = ClassType(s"${nonPublicPackage.getOrElse("jdk/proxy1")}/$$Proxy${byInterfaces.size}".stripPrefix("/"))
    // hashCode, equals and toString of Object, then the methods of the interfaces and their superinterfaces, the first
    // declaration of each signature (ProxyGenerator.generateClassFile)
    val objectMethods = Seq("hashCode" -> "()I", "equals" -> "(Ljava/lang/Object;)Z", "toString" -> "()Ljava/lang/String;")
      .map((n, d) => findMethod(ClassType.Object, n, d))
    val interfaceMethods = interfaces.flatMap: i =>
      (Iterator(i) ++ project.classHierarchy.allSuperinterfacetypes(i, reflexive = false).iterator).flatMap(project.classFile)
        .flatMap(_.methods.filter(m => m.isNotStatic && !m.isPrivate && m.name != "<clinit>"))
    val implemented = mutable.LinkedHashMap[MethodSignature, Method]()
    (objectMethods ++ interfaceMethods).foreach(m => if !implemented.contains(m.signature) then implemented += m.signature -> m)
    // the constructor of the proxy class takes the invocation handler (Proxy.getProxyClass, Constructor.newInstance)
    val constructor = Method(ACC_PUBLIC.mask | ACC_NATIVE.mask, "<init>", MethodDescriptor(s"(L${InvocationHandlerClass.fqn};)V"), ArraySeq.empty[Attribute])
    val methods = constructor +: implemented.values.toSeq.map: m =>
      Method(ACC_PUBLIC.mask | ACC_FINAL.mask | ACC_NATIVE.mask, m.name, m.descriptor, ArraySeq.empty[Attribute])
    val cf = ClassFile(0, 65, (if nonPublicPackage.isDefined then 0 else ACC_PUBLIC.mask) | ACC_FINAL.mask | ACC_SUPER.mask, thisType, Some(ProxyClass),
      ArraySeq.from(interfaces), ArraySeq.empty[FieldTemplate], ArraySeq.from(methods), ArraySeq.empty[Attribute])
    val info = ProxyClassInfo(cf, implemented.toMap)
    byType += thisType -> info
    info
  })
