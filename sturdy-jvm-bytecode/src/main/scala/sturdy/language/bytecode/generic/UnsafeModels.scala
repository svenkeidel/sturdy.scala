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
// memory ordering (getInt and getIntVolatile) share an operation, with the accessed type as a parameter (the ordering
// does not matter to a single-threaded interpreter). The receiver of each operation is the Unsafe instance. A null
// base object addresses off-heap memory (allocateMemory0), whose offset is an absolute address.
abstract class UnsafeModels[V](modelProject: Project[URL]) extends MethodModels[V](modelProject):
  import MethodModels.*

  def unsafeArrayBaseOffset0(unsafe: V, arrayClass: V)(using Site, Fixed): Option[V] = None
  def unsafeArrayIndexScale0(unsafe: V, arrayClass: V)(using Site, Fixed): Option[V] = None
  def unsafeObjectFieldOffset0(unsafe: V, field: V)(using Site, Fixed): Option[V] = None
  def unsafeObjectFieldOffset1(unsafe: V, cls: V, name: V)(using Site, Fixed): Option[V] = None
  def unsafeStaticFieldOffset0(unsafe: V, field: V)(using Site, Fixed): Option[V] = None
  def unsafeStaticFieldBase0(unsafe: V, field: V)(using Site, Fixed): Option[V] = None
  def unsafeEnsureClassInitialized0(unsafe: V, cls: V)(using Site, Fixed): Option[V] = None
  def unsafeShouldBeInitialized0(unsafe: V, cls: V)(using Site, Fixed): Option[V] = None
  def unsafeKnownObjectFieldOffset0(unsafe: V, obj: V, field: V)(using site: Site, fixed: Fixed): Option[V] = None
  def unsafeAllocateInstance(unsafe: V, cls: V)(using Site, Fixed): Option[V] = None
  def unsafeFullFence(unsafe: V)(using Site, Fixed): Option[V] = None
  def unsafePark(unsafe: V, isAbsolute: V, time: V)(using Site, Fixed): Option[V] = None
  def unsafeUnpark(unsafe: V, thread: V)(using Site, Fixed): Option[V] = None
  // getInt, getIntVolatile, getLong, ..., getReferenceVolatile, with the accessed type
  def unsafeGet(unsafe: V, obj: V, offset: V, as: FieldType)(using Site, Fixed): Option[V] = None
  // putInt, putIntVolatile, putLong, ..., putReferenceVolatile, with the accessed type
  def unsafePut(unsafe: V, obj: V, offset: V, value: V, as: FieldType)(using Site, Fixed): Option[V] = None
  // off-heap memory
  def unsafeAllocateMemory0(unsafe: V, bytes: V)(using Site, Fixed): Option[V] = None
  def unsafeReallocateMemory0(unsafe: V, address: V, bytes: V)(using Site, Fixed): Option[V] = None
  def unsafeFreeMemory0(unsafe: V, address: V)(using Site, Fixed): Option[V] = None
  // setMemory0 and copyMemory0 address on-heap (base object and offset) and off-heap memory (null and address)
  def unsafeSetMemory0(unsafe: V, obj: V, offset: V, bytes: V, value: V)(using Site, Fixed): Option[V] = None
  def unsafeCopyMemory0(unsafe: V, srcBase: V, srcOffset: V, destBase: V, destOffset: V, bytes: V)(using Site, Fixed): Option[V] = None
  // copies the bytes and reverses the bytes of each element of the size
  def unsafeCopySwapMemory0(unsafe: V, srcBase: V, srcOffset: V, destBase: V, destOffset: V, bytes: V, elemSize: V)(using Site, Fixed): Option[V] = None
  // compareAndSetInt, compareAndSetLong and compareAndSetReference
  def unsafeCompareAndSet(unsafe: V, obj: V, offset: V, expected: V, value: V)(using Site, Fixed): Option[V] = None
  // compareAndExchangeInt, compareAndExchangeLong and compareAndExchangeReference
  def unsafeCompareAndExchange(unsafe: V, obj: V, offset: V, expected: V, value: V)(using Site, Fixed): Option[V] = None

  private val Unsafe = "jdk/internal/misc/Unsafe"

  // the types of the accessed memory, by the suffixes of the names of the natives
  private val types: Seq[(String, FieldType)] = accessorTypes :+ ("Reference" -> ClassType.Object)

  protected lazy val methodOps: Map[String, Op] = Map(
    op(s"$Unsafe.arrayBaseOffset0($Cls)I")(a => unsafeArrayBaseOffset0(a(0), a(1))),
    op(s"$Unsafe.arrayIndexScale0($Cls)I")(a => unsafeArrayIndexScale0(a(0), a(1))),
    op(s"$Unsafe.objectFieldOffset0(Ljava/lang/reflect/Field;)J")(a => unsafeObjectFieldOffset0(a(0), a(1))),
    op(s"$Unsafe.objectFieldOffset1($Cls$Str)J")(a => unsafeObjectFieldOffset1(a(0), a(1), a(2))),
    op(s"$Unsafe.allocateInstance($Cls)$Obj")(a => unsafeAllocateInstance(a(0), a(1))),
    op(s"$Unsafe.fullFence()V")(a => unsafeFullFence(a(0))),
    op(s"$Unsafe.park(ZJ)V")(a => unsafePark(a(0), a(1), a(2))),
    op(s"$Unsafe.unpark($Obj)V")(a => unsafeUnpark(a(0), a(1))),
    op(s"$Unsafe.knownObjectFieldOffset0(Ljava/lang/Class;Ljava/lang/String;)J")(a => unsafeKnownObjectFieldOffset0(a(0),a(1),a(2))),
    op(s"$Unsafe.staticFieldOffset0(Ljava/lang/reflect/Field;)J")(a => unsafeStaticFieldOffset0(a(0), a(1))),
    op(s"$Unsafe.staticFieldBase0(Ljava/lang/reflect/Field;)$Obj")(a => unsafeStaticFieldBase0(a(0), a(1))),
    op(s"$Unsafe.ensureClassInitialized0($Cls)V")(a => unsafeEnsureClassInitialized0(a(0), a(1))),
    op(s"$Unsafe.shouldBeInitialized0($Cls)Z")(a => unsafeShouldBeInitialized0(a(0), a(1))),
    op(s"$Unsafe.allocateMemory0(J)J")(a => unsafeAllocateMemory0(a(0), a(1))),
    op(s"$Unsafe.reallocateMemory0(JJ)J")(a => unsafeReallocateMemory0(a(0), a(1), a(2))),
    op(s"$Unsafe.freeMemory0(J)V")(a => unsafeFreeMemory0(a(0), a(1))),
    op(s"$Unsafe.setMemory0(${Obj}JJB)V")(a => unsafeSetMemory0(a(0), a(1), a(2), a(3), a(4))),
    op(s"$Unsafe.copyMemory0(${Obj}J${Obj}JJ)V")(a => unsafeCopyMemory0(a(0), a(1), a(2), a(3), a(4), a(5))),
    op(s"$Unsafe.copySwapMemory0(${Obj}J${Obj}JJJ)V")(a => unsafeCopySwapMemory0(a(0), a(1), a(2), a(3), a(4), a(5), a(6))),
  ) ++ types.flatMap((suffix, t) => Seq("", "Volatile").flatMap(ordering => Seq(
      op(s"$Unsafe.get$suffix$ordering(${Obj}J)${t.toJVMTypeName}")(a => unsafeGet(a(0), a(1), a(2), t)),
      op(s"$Unsafe.put$suffix$ordering(${Obj}J${t.toJVMTypeName})V")(a => unsafePut(a(0), a(1), a(2), a(3), t)))))
    ++ types.filter((suffix, _) => Set("Int", "Long", "Reference").contains(suffix)).map((suffix, t) => (suffix, t.toJVMTypeName)).flatMap((suffix, d) => Seq(
      op(s"$Unsafe.compareAndSet$suffix(${Obj}J$d$d)Z")(a => unsafeCompareAndSet(a(0), a(1), a(2), a(3), a(4))),
      op(s"$Unsafe.compareAndExchange$suffix(${Obj}J$d$d)$d")(a => unsafeCompareAndExchange(a(0), a(1), a(2), a(3), a(4)))))
