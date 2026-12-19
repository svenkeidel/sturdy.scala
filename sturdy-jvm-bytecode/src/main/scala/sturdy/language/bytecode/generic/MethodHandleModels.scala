package sturdy.language.bytecode.generic

import org.opalj.br.*
import org.opalj.br.analyses.Project
import sturdy.language.bytecode.abstractions.Site

import java.net.URL

// The interface of the models of method handles (java.lang.invoke): the lookup of method handles (Lookup.find*,
// unreflect*), their invocation (the signature polymorphic methods invokeExact and invoke of MethodHandle, and
// invokeWithArguments), their adaptation (asType, bindTo, the combinators of MethodHandles), and the bootstrap methods
// that create call sites of method handles (LambdaMetafactory, StringConcatFactory), in the style of JDKModels: one
// operation for each modeled JDK method, whose default (None) means that the method has its own semantics in the
// instance. The JDK implements method handles with lambda forms, whose classes it generates at run time. The concrete
// interpreter implements the interface (ConcreteMethodHandleModel), and so does the constant analysis
// (analyses.AbstractMethodHandleModel).
//
// The arguments of the signature polymorphic methods are passed as a sequence. Their types are the ones of the
// descriptor of the invoke instruction (GenericInterpreter.invokedDescriptor).
abstract class MethodHandleModels[V](modelProject: Project[URL]) extends MethodModels[V](modelProject):
  import MethodModels.*

  // MethodHandles.Lookup
  def lookupFindVirtual(lookup: V, refc: V, name: V, tpe: V)(using Site, Fixed): Option[V] = None
  def lookupFindStatic(lookup: V, refc: V, name: V, tpe: V)(using Site, Fixed): Option[V] = None
  def lookupFindSpecial(lookup: V, refc: V, name: V, tpe: V, specialCaller: V)(using Site, Fixed): Option[V] = None
  def lookupFindConstructor(lookup: V, refc: V, tpe: V)(using Site, Fixed): Option[V] = None
  def lookupBind(lookup: V, receiver: V, name: V, tpe: V)(using Site, Fixed): Option[V] = None
  def lookupFindGetter(lookup: V, refc: V, name: V, tpe: V, isStatic: Boolean)(using Site, Fixed): Option[V] = None
  def lookupFindSetter(lookup: V, refc: V, name: V, tpe: V, isStatic: Boolean)(using Site, Fixed): Option[V] = None
  def lookupUnreflect(lookup: V, method: V)(using Site, Fixed): Option[V] = None
  def lookupUnreflectSpecial(lookup: V, method: V, specialCaller: V)(using Site, Fixed): Option[V] = None
  def lookupUnreflectConstructor(lookup: V, constructor: V)(using Site, Fixed): Option[V] = None
  def lookupUnreflectGetter(lookup: V, field: V)(using Site, Fixed): Option[V] = None
  def lookupUnreflectSetter(lookup: V, field: V)(using Site, Fixed): Option[V] = None
  def methodHandlesPrivateLookupIn(targetClass: V, caller: V)(using Site, Fixed): Option[V] = None
  // Lookup.findClass: the class of the binary name, as Class.forName, without initializing it
  def lookupFindClass(lookup: V, name: V)(using Site, Fixed): Option[V] = None

  // MethodHandle
  def methodHandleInvokeExact(handle: V, args: Seq[V])(using Site, Fixed): Option[V] = None
  def methodHandleInvoke(handle: V, args: Seq[V])(using Site, Fixed): Option[V] = None
  def methodHandleInvokeWithArguments(handle: V, arguments: V)(using Site, Fixed): Option[V] = None
  def methodHandleInvokeWithArgumentList(handle: V, arguments: V)(using Site, Fixed): Option[V] = None
  def methodHandleAsType(handle: V, newType: V)(using Site, Fixed): Option[V] = None
  def methodHandleBindTo(handle: V, x: V)(using Site, Fixed): Option[V] = None
  def methodHandleAsSpreader(handle: V, spreadArgPos: Option[V], arrayType: V, arrayLength: V)(using Site, Fixed): Option[V] = None
  def methodHandleAsCollector(handle: V, collectArgPos: Option[V], arrayType: V, arrayLength: V)(using Site, Fixed): Option[V] = None
  def methodHandleAsVarargsCollector(handle: V, arrayType: V)(using Site, Fixed): Option[V] = None
  def methodHandleIsVarargsCollector(handle: V)(using Site, Fixed): Option[V] = None
  def methodHandleAsFixedArity(handle: V)(using Site, Fixed): Option[V] = None
  def methodHandleWithVarargs(handle: V, makeVarargs: V)(using Site, Fixed): Option[V] = None

  // MethodHandles: the combinators
  def methodHandlesIdentity(tpe: V)(using Site, Fixed): Option[V] = None
  def methodHandlesConstant(tpe: V, value: V)(using Site, Fixed): Option[V] = None
  def methodHandlesZero(tpe: V)(using Site, Fixed): Option[V] = None
  def methodHandlesEmpty(tpe: V)(using Site, Fixed): Option[V] = None
  def methodHandlesDropArguments(target: V, pos: V, valueTypes: V, isList: Boolean)(using Site, Fixed): Option[V] = None
  def methodHandlesInsertArguments(target: V, pos: V, values: V)(using Site, Fixed): Option[V] = None
  def methodHandlesFilterReturnValue(target: V, filter: V)(using Site, Fixed): Option[V] = None
  def methodHandlesFilterArguments(target: V, pos: V, filters: V)(using Site, Fixed): Option[V] = None
  def methodHandlesCatchException(target: V, exType: V, handler: V)(using Site, Fixed): Option[V] = None
  def methodHandlesThrowException(returnType: V, exType: V)(using Site, Fixed): Option[V] = None
  def methodHandlesGuardWithTest(test: V, target: V, fallback: V)(using Site, Fixed): Option[V] = None
  def methodHandlesPermuteArguments(target: V, newType: V, reorder: V)(using Site, Fixed): Option[V] = None
  def methodHandlesFoldArguments(target: V, combiner: V)(using Site, Fixed): Option[V] = None
  def methodHandlesInvoker(tpe: V, exact: Boolean)(using Site, Fixed): Option[V] = None
  def methodHandlesExplicitCastArguments(target: V, newType: V)(using Site, Fixed): Option[V] = None
  def methodHandlesArrayElementGetter(arrayClass: V)(using Site, Fixed): Option[V] = None
  def methodHandlesArrayElementSetter(arrayClass: V)(using Site, Fixed): Option[V] = None
  def methodHandlesArrayLength(arrayClass: V)(using Site, Fixed): Option[V] = None
  def methodHandlesArrayConstructor(arrayClass: V)(using Site, Fixed): Option[V] = None

  // the bootstrap methods: LambdaMetafactory and StringConcatFactory
  def lambdaMetafactory(caller: V, interfaceMethodName: V, factoryType: V, interfaceMethodType: V, implementation: V, dynamicMethodType: V)(using Site, Fixed): Option[V] = None
  def lambdaAltMetafactory(caller: V, interfaceMethodName: V, factoryType: V, args: V)(using Site, Fixed): Option[V] = None
  def stringConcatFactoryMakeConcat(lookup: V, name: V, concatType: V)(using Site, Fixed): Option[V] = None
  def stringConcatFactoryMakeConcatWithConstants(lookup: V, name: V, concatType: V, recipe: V, constants: V)(using Site, Fixed): Option[V] = None

  private val Lookup = "java/lang/invoke/MethodHandles$Lookup"
  private val MH = "java/lang/invoke/MethodHandle"
  private val MHD = s"L$MH;"
  private val MTD = "Ljava/lang/invoke/MethodType;"
  private val CallSiteD = "Ljava/lang/invoke/CallSite;"
  private val LookupD = s"L$Lookup;"
  private val MHs = "java/lang/invoke/MethodHandles"

  protected lazy val methodOps: Map[String, Op] = Map(
    op(s"$Lookup.findVirtual($Cls$Str$MTD)$MHD")(a => lookupFindVirtual(a(0), a(1), a(2), a(3))),
    op(s"$Lookup.findStatic($Cls$Str$MTD)$MHD")(a => lookupFindStatic(a(0), a(1), a(2), a(3))),
    op(s"$Lookup.findSpecial($Cls$Str$MTD$Cls)$MHD")(a => lookupFindSpecial(a(0), a(1), a(2), a(3), a(4))),
    op(s"$Lookup.findConstructor($Cls$MTD)$MHD")(a => lookupFindConstructor(a(0), a(1), a(2))),
    op(s"$Lookup.bind($Obj$Str$MTD)$MHD")(a => lookupBind(a(0), a(1), a(2), a(3))),
    op(s"$Lookup.findGetter($Cls$Str$Cls)$MHD")(a => lookupFindGetter(a(0), a(1), a(2), a(3), false)),
    op(s"$Lookup.findStaticGetter($Cls$Str$Cls)$MHD")(a => lookupFindGetter(a(0), a(1), a(2), a(3), true)),
    op(s"$Lookup.findSetter($Cls$Str$Cls)$MHD")(a => lookupFindSetter(a(0), a(1), a(2), a(3), false)),
    op(s"$Lookup.findStaticSetter($Cls$Str$Cls)$MHD")(a => lookupFindSetter(a(0), a(1), a(2), a(3), true)),
    op(s"$Lookup.unreflect(Ljava/lang/reflect/Method;)$MHD")(a => lookupUnreflect(a(0), a(1))),
    op(s"$Lookup.unreflectSpecial(Ljava/lang/reflect/Method;$Cls)$MHD")(a => lookupUnreflectSpecial(a(0), a(1), a(2))),
    op(s"$Lookup.unreflectConstructor(Ljava/lang/reflect/Constructor;)$MHD")(a => lookupUnreflectConstructor(a(0), a(1))),
    op(s"$Lookup.unreflectGetter(Ljava/lang/reflect/Field;)$MHD")(a => lookupUnreflectGetter(a(0), a(1))),
    op(s"$Lookup.unreflectSetter(Ljava/lang/reflect/Field;)$MHD")(a => lookupUnreflectSetter(a(0), a(1))),
    op(s"$MHs.privateLookupIn($Cls$LookupD)$LookupD")(a => methodHandlesPrivateLookupIn(a(0), a(1))),
    op(s"$Lookup.findClass($Str)$Cls")(a => lookupFindClass(a(0), a(1))),

    op(s"$MH.invokeExact([$Obj)$Obj")(a => methodHandleInvokeExact(a.head, a.tail)),
    op(s"$MH.invoke([$Obj)$Obj")(a => methodHandleInvoke(a.head, a.tail)),
    op(s"$MH.invokeWithArguments([$Obj)$Obj")(a => methodHandleInvokeWithArguments(a(0), a(1))),
    op(s"$MH.invokeWithArguments(Ljava/util/List;)$Obj")(a => methodHandleInvokeWithArgumentList(a(0), a(1))),
    op(s"$MH.asType($MTD)$MHD")(a => methodHandleAsType(a(0), a(1))),
    op(s"$MH.bindTo($Obj)$MHD")(a => methodHandleBindTo(a(0), a(1))),
    op(s"$MH.asSpreader(${Cls}I)$MHD")(a => methodHandleAsSpreader(a(0), None, a(1), a(2))),
    op(s"$MH.asSpreader(I${Cls}I)$MHD")(a => methodHandleAsSpreader(a(0), Some(a(1)), a(2), a(3))),
    op(s"$MH.asCollector(${Cls}I)$MHD")(a => methodHandleAsCollector(a(0), None, a(1), a(2))),
    op(s"$MH.asCollector(I${Cls}I)$MHD")(a => methodHandleAsCollector(a(0), Some(a(1)), a(2), a(3))),
    op(s"$MH.asVarargsCollector($Cls)$MHD")(a => methodHandleAsVarargsCollector(a(0), a(1))),
    op(s"$MH.isVarargsCollector()Z")(a => methodHandleIsVarargsCollector(a(0))),
    op(s"$MH.asFixedArity()$MHD")(a => methodHandleAsFixedArity(a(0))),
    op(s"$MH.withVarargs(Z)$MHD")(a => methodHandleWithVarargs(a(0), a(1))),

    op(s"$MHs.identity($Cls)$MHD")(a => methodHandlesIdentity(a(0))),
    op(s"$MHs.constant($Cls$Obj)$MHD")(a => methodHandlesConstant(a(0), a(1))),
    op(s"$MHs.zero($Cls)$MHD")(a => methodHandlesZero(a(0))),
    op(s"$MHs.empty($MTD)$MHD")(a => methodHandlesEmpty(a(0))),
    op(s"$MHs.dropArguments(${MHD}I[$Cls)$MHD")(a => methodHandlesDropArguments(a(0), a(1), a(2), false)),
    op(s"$MHs.dropArguments(${MHD}ILjava/util/List;)$MHD")(a => methodHandlesDropArguments(a(0), a(1), a(2), true)),
    op(s"$MHs.insertArguments(${MHD}I[$Obj)$MHD")(a => methodHandlesInsertArguments(a(0), a(1), a(2))),
    op(s"$MHs.filterReturnValue($MHD$MHD)$MHD")(a => methodHandlesFilterReturnValue(a(0), a(1))),
    op(s"$MHs.filterArguments(${MHD}I[$MHD)$MHD")(a => methodHandlesFilterArguments(a(0), a(1), a(2))),
    op(s"$MHs.catchException($MHD$Cls$MHD)$MHD")(a => methodHandlesCatchException(a(0), a(1), a(2))),
    op(s"$MHs.throwException($Cls$Cls)$MHD")(a => methodHandlesThrowException(a(0), a(1))),
    op(s"$MHs.guardWithTest($MHD$MHD$MHD)$MHD")(a => methodHandlesGuardWithTest(a(0), a(1), a(2))),
    op(s"$MHs.permuteArguments($MHD$MTD[I)$MHD")(a => methodHandlesPermuteArguments(a(0), a(1), a(2))),
    op(s"$MHs.foldArguments($MHD$MHD)$MHD")(a => methodHandlesFoldArguments(a(0), a(1))),
    op(s"$MHs.exactInvoker($MTD)$MHD")(a => methodHandlesInvoker(a(0), true)),
    op(s"$MHs.invoker($MTD)$MHD")(a => methodHandlesInvoker(a(0), false)),
    op(s"$MHs.explicitCastArguments($MHD$MTD)$MHD")(a => methodHandlesExplicitCastArguments(a(0), a(1))),
    op(s"$MHs.arrayElementGetter($Cls)$MHD")(a => methodHandlesArrayElementGetter(a(0))),
    op(s"$MHs.arrayElementSetter($Cls)$MHD")(a => methodHandlesArrayElementSetter(a(0))),
    op(s"$MHs.arrayLength($Cls)$MHD")(a => methodHandlesArrayLength(a(0))),
    op(s"$MHs.arrayConstructor($Cls)$MHD")(a => methodHandlesArrayConstructor(a(0))),

    op(s"java/lang/invoke/LambdaMetafactory.metafactory($LookupD$Str$MTD$MTD$MHD$MTD)$CallSiteD")(a => lambdaMetafactory(a(0), a(1), a(2), a(3), a(4), a(5))),
    op(s"java/lang/invoke/LambdaMetafactory.altMetafactory($LookupD$Str$MTD[$Obj)$CallSiteD")(a => lambdaAltMetafactory(a(0), a(1), a(2), a(3))),
    op(s"java/lang/invoke/StringConcatFactory.makeConcat($LookupD$Str$MTD)$CallSiteD")(a => stringConcatFactoryMakeConcat(a(0), a(1), a(2))),
    op(s"java/lang/invoke/StringConcatFactory.makeConcatWithConstants($LookupD$Str$MTD$Str[$Obj)$CallSiteD")(a => stringConcatFactoryMakeConcatWithConstants(a(0), a(1), a(2), a(3), a(4))),
  )
