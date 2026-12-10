package sturdy.language.bytecode.concrete

import org.opalj.br.*
import sturdy.data.noJoin
import sturdy.language.bytecode.abstractions.{FieldIdent, Site}
import sturdy.language.bytecode.concrete.ConcreteInterpreter.{Addr, RefValue, Value}
import sturdy.language.bytecode.concrete.{ConcreteInterpreter, ConcreteJDKModels}
import sturdy.language.bytecode.generic.MethodModels.Fixed
import sturdy.language.bytecode.generic.UnsafeModels

import scala.collection.mutable

// Model of the memory access methods of jdk.internal.misc.Unsafe for the concrete interpreter: the concrete instance
// of the interface generic.UnsafeModels.
//
// The JDK uses Unsafe to access fields (e.g., in atomic classes) and array elements by their memory offset.
// We assign artificial offsets to fields and model arrays with a base offset of 16 and the element sizes of HotSpot.
// Accesses of fields must be aligned with a field. The base of a static field is the class object of its class (as in
// HotSpot), with the offset of the field. Accesses of arrays of primitive types may have any type and
// alignment (e.g., getLongUnaligned on a byte array); they read and write the bytes of the elements in little-endian
// order, the byte order of the platforms of HotSpot that the JDK assumes for x86 and aarch64.
//
// Off-heap memory (allocateMemory0, and the counter of the thread identifiers, ConcreteJDKModels) is a map from
// addresses to bytes. Its blocks are allocated at increasing addresses that are never reused, and their contents are
// initially zero. Off-heap memory holds no references.
class ConcreteUnsafeModel(natives: ConcreteJDKModels) extends UnsafeModels[Value](natives.interp.project):
  import natives.*
  import natives.interp.{store, createObject}

  private given sturdy.effect.failure.Failure = natives.interp.failure

  val arrayBaseOffset = 16

  private val fieldOffsets = mutable.Map[(ClassType, String), Long]()

  // off-heap memory: the bytes and the sizes of the allocated blocks by their address
  private val offHeap = mutable.Map[Long, Byte]()
  private val blocks = mutable.Map[Long, Long]()
  private var nextAddress = 0x10000000L
  private val offsetFields = mutable.Map[Long, String]()
  // the static fields by their offsets
  private val staticOffsets = mutable.Map[Long, (ClassType, String)]()

  def indexScale(t: Type): Int = t match
    case BooleanType | ByteType => 1
    case CharType | ShortType => 2
    case IntegerType | FloatType => 4
    case LongType | DoubleType => 8
    case _ => 4 // compressed references

  private def fieldOffset(cls: ClassType, name: String): Long =
    fieldOffsets.getOrElseUpdate((cls, name), {
      val offset = 1000L + 8L * fieldOffsets.size
      offsetFields += offset -> name
      offset
    })

  // the store address of the field or array element at the given offset
  // the address of the static field at the offset, if the object is the class object of its class
  private def staticAddress(obj: Value, offset: Long): Option[Addr] =
    for
      (cls, name) <- staticOffsets.get(offset)
      if natives.interp.classObjectType(obj).contains(cls)
      field <- natives.interp.project.classFile(cls).flatMap(_.fields.find(f => f.isStatic && f.name == name))
    yield natives.staticFieldAddr(cls, name, field.fieldType).getOrElse:
      throw UnsupportedOperationException(s"Unsafe access to static field ${cls.toJava}.$name of a class that is not initialized")

  private def address(obj: Value, offset: Long)(using site: Site): Addr = ref(obj) match
    case RefValue.Object(_, _, _) if staticAddress(obj, offset).isDefined => staticAddress(obj, offset).get
    case RefValue.Object(_, _, fields) =>
      val name = offsetFields.getOrElse(offset, throw UnsupportedOperationException(s"Unsafe access with unknown field offset $offset"))
      fields.collectFirst { case (ident, addr) if ident.name == name => addr }.getOrElse:
        throw UnsupportedOperationException(s"Unsafe access to field $name of $obj")
    case RefValue.Array(_, addrs, at, _) =>
      val scale = indexScale(at.componentType)
      val rel = offset - arrayBaseOffset
      if rel < 0 || rel % scale != 0 then throw UnsupportedOperationException(s"unaligned Unsafe access at offset $offset of $at")
      addrs((rel / scale).toInt)
    case RefValue.Null => throw UnsupportedOperationException("Unsafe access to off-heap memory")

  // -------------------------------------------------------------------------------------------------------------
  // the bytes of primitive values (little-endian)

  def byteSize(t: Type): Int = t match
    case BooleanType | ByteType => 1
    case CharType | ShortType => 2
    case IntegerType | FloatType => 4
    case LongType | DoubleType => 8
    case _ => throw UnsupportedOperationException(s"Unsafe access to the bytes of a value of type $t")

  private def toBytes(v: Value, t: Type): Array[Byte] =
    val bits: Long = (v, t) match
      case (Value.Float32(f), _) => java.lang.Float.floatToRawIntBits(f).toLong
      case (Value.Float64(d), _) => java.lang.Double.doubleToRawLongBits(d)
      case (Value.Int64(l), _) => l
      case (Value.Int32(i), _) => i.toLong
      case _ => throw UnsupportedOperationException(s"Unsafe access to the bytes of $v")
    Array.tabulate(byteSize(t))(i => (bits >>> (8 * i)).toByte)

  private def fromBytes(bytes: Array[Byte], t: Type): Value =
    val bits = bytes.zipWithIndex.foldLeft(0L)((acc, bi) => acc | ((bi._1 & 0xffL) << (8 * bi._2)))
    t match
      case BooleanType => Value.Int32(if bits != 0 then 1 else 0)
      case ByteType => Value.Int32(bits.toByte.toInt)
      case CharType => Value.Int32((bits & 0xffff).toInt)
      case ShortType => Value.Int32(bits.toShort.toInt)
      case IntegerType => Value.Int32(bits.toInt)
      case LongType => Value.Int64(bits)
      case FloatType => Value.Float32(java.lang.Float.intBitsToFloat(bits.toInt))
      case DoubleType => Value.Float64(java.lang.Double.longBitsToDouble(bits))
      case _ => throw UnsupportedOperationException(s"Unsafe access to the bytes of a value of type $t")

  // -------------------------------------------------------------------------------------------------------------
  // byte-level access of off-heap memory and of arrays of primitive types

  private def checkOffHeap(address: Long, size: Long): Unit =
    if !blocks.exists((base, n) => address >= base && address + size <= base + n) then
      throw UnsupportedOperationException(s"Unsafe access to unallocated off-heap memory at $address")

  private def primitiveArray(obj: Value): Option[(Seq[Addr], Type)] = ref(obj) match
    case RefValue.Array(_, addrs, at, _) if at.componentType.isBaseType => Some((addrs, at.componentType))
    case _ => None

  private def readByte(obj: Value, offset: Long)(using Site): Byte =
    if isNull(obj) then
      checkOffHeap(offset, 1)
      offHeap.getOrElse(offset, 0)
    else primitiveArray(obj) match
      case Some((addrs, comp)) =>
        val scale = byteSize(comp)
        val rel = offset - arrayBaseOffset
        if rel < 0 || rel >= addrs.size.toLong * scale then throw UnsupportedOperationException(s"Unsafe access out of the bounds of an array at offset $offset")
        toBytes(store.read(addrs((rel / scale).toInt)).get, comp)((rel % scale).toInt)
      case None => throw UnsupportedOperationException(s"Unsafe byte access to $obj")

  private def writeByte(obj: Value, offset: Long, b: Byte)(using Site): Unit =
    if isNull(obj) then
      checkOffHeap(offset, 1)
      offHeap(offset) = b
    else primitiveArray(obj) match
      case Some((addrs, comp)) =>
        val scale = byteSize(comp)
        val rel = offset - arrayBaseOffset
        if rel < 0 || rel >= addrs.size.toLong * scale then throw UnsupportedOperationException(s"Unsafe access out of the bounds of an array at offset $offset")
        val addr = addrs((rel / scale).toInt)
        val bytes = toBytes(store.read(addr).get, comp)
        bytes((rel % scale).toInt) = b
        store.write(addr, fromBytes(bytes, comp))
      case None => throw UnsupportedOperationException(s"Unsafe byte access to $obj")

  // whether an access of the given type is an access of whole elements or fields, which hold values of any type
  private def isElementAccess(obj: Value, as: FieldType): Boolean = ref(obj) match
    case RefValue.Object(_, _, _) => true
    case RefValue.Array(_, _, at, _) => !at.componentType.isBaseType || at.componentType == as
    case RefValue.Null => false

  private def read(obj: Value, offset: Long, as: FieldType)(using Site): Value =
    if isElementAccess(obj, as) then store.read(address(obj, offset)).get
    else fromBytes(Array.tabulate(byteSize(as))(i => readByte(obj, offset + i)), as)

  private def write(obj: Value, offset: Long, v: Value, as: FieldType)(using Site): Unit =
    if isElementAccess(obj, as) then store.write(address(obj, offset), v)
    else toBytes(v, as).zipWithIndex.foreach((b, i) => writeByte(obj, offset + i, b))

  // the type of the values of compareAndSet and compareAndExchange (Int, Long or Reference)
  private def casType(v: Value): FieldType = v match
    case Value.Int32(_) => IntegerType
    case Value.Int64(_) => LongType
    case _ => ClassType.Object

  private def compareAndSwap(obj: Value, offset: Value, expected: Value, value: Value)(using Site): (Boolean, Value) =
    val t = casType(expected)
    val current = read(obj, offset.asInt64, t)
    val matches = (current, expected) match
      case (Value.ReferenceValue(r1), Value.ReferenceValue(r2)) => ConcreteInterpreter.RefEqOps.equ(r1, r2)
      case (v1, v2) => v1 == v2
    if matches then write(obj, offset.asInt64, value, t)
    (matches, current)

  // the bytes of off-heap memory at the address (for the natives that get addresses of buffers, see
  // ConcreteFileSystemModel)
  def readMemory(address: Long, n: Int): Array[Byte] =
    checkOffHeap(address, n)
    Array.tabulate(n)(i => offHeap.getOrElse(address + i, 0: Byte))

  def writeMemory(address: Long, bytes: Array[Byte]): Unit =
    checkOffHeap(address, bytes.length)
    bytes.zipWithIndex.foreach((b, i) => offHeap(address + i) = b)

  // the NUL-terminated string at the address
  def readCString(address: Long): Array[Byte] =
    Iterator.from(0).map(i => readMemory(address + i, 1)(0)).takeWhile(_ != 0).toArray

  // allocates a block of off-heap memory with the given contents, returns its address
  def allocate(size: Long, contents: Array[Byte] = Array()): Long =
    val address = nextAddress
    nextAddress += (math.max(size, 1L) + 15) / 16 * 16 + 16
    blocks(address) = size
    contents.zipWithIndex.foreach((b, i) => offHeap(address + i) = b)
    address

  private def free(address: Long): Unit =
    val size = blocks.remove(address).getOrElse(throw UnsupportedOperationException(s"freeMemory of unallocated address $address"))
    (0L until size).foreach(i => offHeap.remove(address + i))

  override def unsafeArrayBaseOffset0(unsafe: Value, arrayClass: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(Value.Int32(arrayBaseOffset))
  override def unsafeArrayIndexScale0(unsafe: Value, arrayClass: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(Value.Int32(indexScale(classType(arrayClass).asArrayType.componentType)))
  override def unsafeObjectFieldOffset1(unsafe: Value, cls: Value, name: Value)(using site: Site, fixed: Fixed): Option[Value] =
    classType(cls) match
      case ct: ClassType => Some(Value.Int64(fieldOffset(ct, hostString(name))))
      case t => throw UnsupportedOperationException(s"objectFieldOffset of $t")
  override def unsafeObjectFieldOffset0(unsafe: Value, field: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val (cls, fieldName) = reflectedField(field)
    classType(cls) match
      case ct: ClassType => Some(Value.Int64(fieldOffset(ct, fieldName)))
      case t => throw UnsupportedOperationException(s"objectFieldOffset of $t")
  override def unsafeKnownObjectFieldOffset0(unsafe: Value, cls: Value, field: Value)(using site: Site, fixed: Fixed): Option[Value] =
    unsafeObjectFieldOffset1(unsafe,cls,field)
  override def unsafeStaticFieldOffset0(unsafe: Value, field: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val (cls, fieldName) = reflectedField(field)
    classType(cls) match
      case ct: ClassType =>
        val offset = fieldOffset(ct, fieldName)
        staticOffsets(offset) = (ct, fieldName)
        Some(Value.Int64(offset))
      case t => throw UnsupportedOperationException(s"staticFieldOffset of $t")
  override def unsafeStaticFieldBase0(unsafe: Value, field: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(reflectedField(field)._1)
  override def unsafeEnsureClassInitialized0(unsafe: Value, cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    classType(cls) match
      case ct: ClassType => natives.interp.ensureInitialization(ensureClassInitializedMethod)(ct)
      case _ => ()
    Some(void)
  override def unsafeShouldBeInitialized0(unsafe: Value, cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(classType(cls) match
      case ct: ClassType => !natives.modeledClasses.contains(ct.fqn) && !natives.isInitializationStarted(ct)
      case _ => false))

  // the method that is passed to the initialization of classes by ensureClassInitialized (it identifies the cause)
  private lazy val ensureClassInitializedMethod: Method =
    natives.findMethod(ClassType("jdk/internal/misc/Unsafe"), "ensureClassInitialized", "(Ljava/lang/Class;)V")

  override def unsafeAllocateInstance(unsafe: Value, cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    classType(cls) match
      case ct: ClassType => Some(createObject(ct))
      case t => throw UnsupportedOperationException(s"allocateInstance of $t")
  override def unsafeFullFence(unsafe: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  // park may return spuriously (LockSupport.park), and the interpreter has no other thread that could unpark the
  // current one: park returns immediately, unless a child process may exit (see ConcreteProcesses), which the thread
  // waits for (until the deadline: an absolute time in milliseconds, or a relative one in nanoseconds; 0 is none)
  override def unsafePark(unsafe: Value, isAbsolute: Value, time: Value)(using site: Site, fixed: Fixed): Option[Value] =
    if natives.processes.hasPending then
      val t = time.asInt64
      val millis = if int(isAbsolute) != 0 then math.max(1, t - System.currentTimeMillis) else if t == 0 then 0 else math.max(1, t / 1000000)
      natives.processes.waitForExit(millis)
    Some(void)
  override def unsafeUnpark(unsafe: Value, thread: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def unsafeGet(unsafe: Value, obj: Value, offset: Value, as: FieldType)(using site: Site, fixed: Fixed): Option[Value] =
    Some(read(obj, offset.asInt64, as))
  override def unsafePut(unsafe: Value, obj: Value, offset: Value, value: Value, as: FieldType)(using site: Site, fixed: Fixed): Option[Value] =
    write(obj, offset.asInt64, value, as)
    Some(void)
  override def unsafeAllocateMemory0(unsafe: Value, bytes: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(Value.Int64(allocate(bytes.asInt64)))
  override def unsafeReallocateMemory0(unsafe: Value, address: Value, bytes: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val old = address.asInt64
    val size = bytes.asInt64
    val contents = if old == 0 then Array[Byte]() else
      val oldSize = blocks.getOrElse(old, throw UnsupportedOperationException(s"reallocateMemory of unallocated address $old"))
      Array.tabulate(math.min(oldSize, size).toInt)(i => offHeap.getOrElse(old + i, 0: Byte))
    val result = allocate(size, contents)
    if old != 0 then free(old)
    Some(Value.Int64(result))
  override def unsafeFreeMemory0(unsafe: Value, address: Value)(using site: Site, fixed: Fixed): Option[Value] =
    free(address.asInt64)
    Some(void)
  override def unsafeSetMemory0(unsafe: Value, obj: Value, offset: Value, bytes: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val start = offset.asInt64
    (0L until bytes.asInt64).foreach(i => writeByte(obj, start + i, int(value).toByte))
    Some(void)
  override def unsafeCopyMemory0(unsafe: Value, srcBase: Value, srcOffset: Value, destBase: Value, destOffset: Value, bytes: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val (src, dest) = (srcOffset.asInt64, destOffset.asInt64)
    // read all bytes first to support overlapping copies
    val copied = (0L until bytes.asInt64).map(i => readByte(srcBase, src + i))
    copied.zipWithIndex.foreach((b, i) => writeByte(destBase, dest + i, b))
    Some(void)
  override def unsafeCopySwapMemory0(unsafe: Value, srcBase: Value, srcOffset: Value, destBase: Value, destOffset: Value, bytes: Value, elemSize: Value)(using site: Site, fixed: Fixed): Option[Value] =
    val (src, dest, size) = (srcOffset.asInt64, destOffset.asInt64, elemSize.asInt64.toInt)
    val copied = (0L until bytes.asInt64).map(i => readByte(srcBase, src + i)).grouped(size).flatMap(_.reverse).toSeq
    copied.zipWithIndex.foreach((b, i) => writeByte(destBase, dest + i, b))
    Some(void)
  override def unsafeCompareAndSet(unsafe: Value, obj: Value, offset: Value, expected: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(compareAndSwap(obj, offset, expected, value)._1))
  override def unsafeCompareAndExchange(unsafe: Value, obj: Value, offset: Value, expected: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(compareAndSwap(obj, offset, expected, value)._2)