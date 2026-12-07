package sturdy.language.bytecode.generic

import org.opalj.br.*
import org.opalj.br.analyses.Project
import sturdy.language.bytecode.abstractions.Site

import java.net.URL

// The interface of the models of the memory access natives of jdk.internal.misc.Unsafe, in the style of JDKModels:
// one operation for each modeled JDK method, whose default (None) means that the method has its own semantics in the
// instance. The concrete interpreter implements it (UnsafeModel). The analysis does not analyze the JDK, whose code is
// the only caller of Unsafe, and has the defaults.
//
// The natives that only differ in the type of the accessed memory (getInt, getLong, ..., getReference) or in their
// memory ordering (getInt and getIntVolatile) share an operation, since neither the type nor the ordering matters to
// a single-threaded interpreter that stores values with their types. The receiver of each operation is the Unsafe
// instance.
abstract class UnsafeModels[V](modelProject: Project[URL]) extends MethodModels[V](modelProject):
  import MethodModels.*

  def unsafeArrayBaseOffset0(unsafe: V, arrayClass: V)(using Site, Fixed): Option[V] = None
  def unsafeArrayIndexScale0(unsafe: V, arrayClass: V)(using Site, Fixed): Option[V] = None
  def unsafeObjectFieldOffset0(unsafe: V, field: V)(using Site, Fixed): Option[V] = None
  def unsafeObjectFieldOffset1(unsafe: V, cls: V, name: V)(using Site, Fixed): Option[V] = None
  def unsafeKnownObjectFieldOffset0(unsafe: V, obj: V, field: V)(using site: Site, fixed: Fixed): Option[V] = None
  def unsafeAllocateInstance(unsafe: V, cls: V)(using Site, Fixed): Option[V] = None
  def unsafeFullFence(unsafe: V)(using Site, Fixed): Option[V] = None
  // getInt, getIntVolatile, getLong, ..., getReferenceVolatile
  def unsafeGet(unsafe: V, obj: V, offset: V)(using Site, Fixed): Option[V] = None
  // putInt, putIntVolatile, putLong, ..., putReferenceVolatile
  def unsafePut(unsafe: V, obj: V, offset: V, value: V)(using Site, Fixed): Option[V] = None
  // compareAndSetInt, compareAndSetLong and compareAndSetReference
  def unsafeCompareAndSet(unsafe: V, obj: V, offset: V, expected: V, value: V)(using Site, Fixed): Option[V] = None
  // compareAndExchangeInt, compareAndExchangeLong and compareAndExchangeReference
  def unsafeCompareAndExchange(unsafe: V, obj: V, offset: V, expected: V, value: V)(using Site, Fixed): Option[V] = None

  private val Unsafe = "jdk/internal/misc/Unsafe"

  // the types of the accessed memory, by the suffixes of the names of the natives
  private val types: Seq[(String, String)] =
    accessorTypes.map((suffix, t) => suffix -> t.toJVMTypeName) :+ ("Reference" -> Obj)

  protected lazy val methodOps: Map[String, Op] = Map(
    op(s"$Unsafe.arrayBaseOffset0($Cls)I")(a => unsafeArrayBaseOffset0(a(0), a(1))),
    op(s"$Unsafe.arrayIndexScale0($Cls)I")(a => unsafeArrayIndexScale0(a(0), a(1))),
    op(s"$Unsafe.objectFieldOffset0(Ljava/lang/reflect/Field;)J")(a => unsafeObjectFieldOffset0(a(0), a(1))),
    op(s"$Unsafe.objectFieldOffset1($Cls$Str)J")(a => unsafeObjectFieldOffset1(a(0), a(1), a(2))),
    op(s"$Unsafe.allocateInstance($Cls)$Obj")(a => unsafeAllocateInstance(a(0), a(1))),
    op(s"$Unsafe.fullFence()V")(a => unsafeFullFence(a(0))),
    op(s"$Unsafe.knownObjectFieldOffset0(Ljava/lang/Class;Ljava/lang/String;)J")(a => unsafeKnownObjectFieldOffset0(a(0),a(1),a(2))),
  ) ++ types.flatMap((suffix, d) => Seq("", "Volatile").flatMap(ordering => Seq(
      op(s"$Unsafe.get$suffix$ordering(${Obj}J)$d")(a => unsafeGet(a(0), a(1), a(2))),
      op(s"$Unsafe.put$suffix$ordering(${Obj}J$d)V")(a => unsafePut(a(0), a(1), a(2), a(3))))))
    ++ types.filter((suffix, _) => Set("Int", "Long", "Reference").contains(suffix)).flatMap((suffix, d) => Seq(
      op(s"$Unsafe.compareAndSet$suffix(${Obj}J$d$d)Z")(a => unsafeCompareAndSet(a(0), a(1), a(2), a(3), a(4))),
      op(s"$Unsafe.compareAndExchange$suffix(${Obj}J$d$d)$d")(a => unsafeCompareAndExchange(a(0), a(1), a(2), a(3), a(4)))))
