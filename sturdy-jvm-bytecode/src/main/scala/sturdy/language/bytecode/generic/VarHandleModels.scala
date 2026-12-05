package sturdy.language.bytecode.generic

import org.opalj.br.*
import org.opalj.br.analyses.Project
import sturdy.language.bytecode.abstractions.Site

import java.net.URL

// The interface of the models of java.lang.invoke.VarHandle and of the methods that create var handles, in the style
// of JDKModels: one operation for each modeled JDK method, whose default (None) means that the method has its own
// semantics in the instance. The concrete interpreter implements it (VarHandleModel). The analysis has the defaults.
//
// The access methods of VarHandle are signature polymorphic (JVM spec §2.9.3): their arguments (the coordinates of
// the variable, e.g., the receiver of a field or the array and the index of an element, followed by the values) are
// passed as a sequence. The access modes of an access method (e.g., get, getVolatile, getOpaque and getAcquire) share
// an operation, since the memory ordering does not matter to a single-threaded interpreter.
abstract class VarHandleModels[V](modelProject: Project[URL]) extends MethodModels[V](modelProject):
  import MethodModels.*

  // the creation of var handles
  def methodHandlesArrayElementVarHandle(arrayClass: V)(using Site, Fixed): Option[V] = None
  def lookupFindVarHandle(lookup: V, declaringClass: V, name: V, fieldType: V)(using Site, Fixed): Option[V] = None
  def lookupFindStaticVarHandle(lookup: V, declaringClass: V, name: V, fieldType: V)(using Site, Fixed): Option[V] = None

  // the static fences fullFence, acquireFence, releaseFence, loadLoadFence and storeStoreFence
  def varHandleFence()(using Site, Fixed): Option[V] = None

  // the access methods of the access modes: get (get, getVolatile, getOpaque, getAcquire), set (set, setVolatile,
  // setOpaque, setRelease), compareAndSet (compareAndSet, weakCompareAndSetPlain, weakCompareAndSet,
  // weakCompareAndSetAcquire, weakCompareAndSetRelease), and compareAndExchange, getAndSet, getAndAdd,
  // getAndBitwiseOr, getAndBitwiseAnd, getAndBitwiseXor (each plain, Acquire and Release)
  def varHandleGet(handle: V, args: Seq[V])(using Site, Fixed): Option[V] = None
  def varHandleSet(handle: V, args: Seq[V])(using Site, Fixed): Option[V] = None
  def varHandleCompareAndSet(handle: V, args: Seq[V])(using Site, Fixed): Option[V] = None
  def varHandleCompareAndExchange(handle: V, args: Seq[V])(using Site, Fixed): Option[V] = None
  def varHandleGetAndSet(handle: V, args: Seq[V])(using Site, Fixed): Option[V] = None
  def varHandleGetAndAdd(handle: V, args: Seq[V])(using Site, Fixed): Option[V] = None
  def varHandleGetAndBitwiseOr(handle: V, args: Seq[V])(using Site, Fixed): Option[V] = None
  def varHandleGetAndBitwiseAnd(handle: V, args: Seq[V])(using Site, Fixed): Option[V] = None
  def varHandleGetAndBitwiseXor(handle: V, args: Seq[V])(using Site, Fixed): Option[V] = None

  private val VarHandle = "java/lang/invoke/VarHandle"
  private val VarHandleD = s"L$VarHandle;"
  private val Lookup = "java/lang/invoke/MethodHandles$Lookup"

  // the access methods of VarHandle, by name, with the descriptor of their declaration ([Object) and the result type
  private def access(names: Seq[String], result: String)(f: (V, Seq[V]) => (Site, Fixed) ?=> Option[V]): Seq[(String, Op)] =
    names.map(name => op(s"$VarHandle.$name([$Obj)$result")(a => f(a.head, a.tail)))

  private def modes(name: String): Seq[String] = Seq(name, name + "Acquire", name + "Release")

  protected lazy val methodOps: Map[String, Op] = Map(
    op(s"java/lang/invoke/MethodHandles.arrayElementVarHandle($Cls)$VarHandleD")(a => methodHandlesArrayElementVarHandle(a(0))),
    op(s"$Lookup.findVarHandle($Cls$Str$Cls)$VarHandleD")(a => lookupFindVarHandle(a(0), a(1), a(2), a(3))),
    op(s"$Lookup.findStaticVarHandle($Cls$Str$Cls)$VarHandleD")(a => lookupFindStaticVarHandle(a(0), a(1), a(2), a(3))),
  ) ++ Seq("fullFence", "acquireFence", "releaseFence", "loadLoadFence", "storeStoreFence").map(name =>
      op(s"$VarHandle.$name()V")(_ => varHandleFence()))
    ++ access(Seq("get", "getVolatile", "getOpaque", "getAcquire"), Obj)(varHandleGet(_, _))
    ++ access(Seq("set", "setVolatile", "setOpaque", "setRelease"), "V")(varHandleSet(_, _))
    ++ access(Seq("compareAndSet", "weakCompareAndSetPlain", "weakCompareAndSet", "weakCompareAndSetAcquire",
      "weakCompareAndSetRelease"), "Z")(varHandleCompareAndSet(_, _))
    ++ access(Seq("compareAndExchange", "compareAndExchangeAcquire", "compareAndExchangeRelease"), Obj)(varHandleCompareAndExchange(_, _))
    ++ access(modes("getAndSet"), Obj)(varHandleGetAndSet(_, _))
    ++ access(modes("getAndAdd"), Obj)(varHandleGetAndAdd(_, _))
    ++ access(modes("getAndBitwiseOr"), Obj)(varHandleGetAndBitwiseOr(_, _))
    ++ access(modes("getAndBitwiseAnd"), Obj)(varHandleGetAndBitwiseAnd(_, _))
    ++ access(modes("getAndBitwiseXor"), Obj)(varHandleGetAndBitwiseXor(_, _))
