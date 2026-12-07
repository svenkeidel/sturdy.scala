package sturdy.language.bytecode.concrete

import org.opalj.br.*
import sturdy.data.noJoin
import sturdy.language.bytecode.abstractions.{FieldIdent, Site}
import sturdy.language.bytecode.concrete.ConcreteInterpreter.{RefValue, Value}
import sturdy.language.bytecode.concrete.{ConcreteInterpreter, ConcreteJDKModels}
import sturdy.language.bytecode.generic.MethodModels.Fixed
import sturdy.language.bytecode.generic.UnsafeModels

import scala.collection.mutable

// Model of the memory access methods of jdk.internal.misc.Unsafe for the concrete interpreter: the concrete instance
// of the interface generic.UnsafeModels.
//
// The JDK uses Unsafe to access fields (e.g., in atomic classes) and array elements by their memory offset.
// We assign artificial offsets to fields and model arrays with a base offset of 16 and the element sizes of HotSpot.
// Only accesses that are aligned with a field or an array element of matching type are supported.
class ConcreteUnsafeModel(natives: ConcreteJDKModels) extends UnsafeModels[Value](natives.interp.project):
  import natives.*
  import natives.interp.{store, createObject}

  private given sturdy.effect.failure.Failure = natives.interp.failure

  val arrayBaseOffset = 16

  private val fieldOffsets = mutable.Map[(ClassType, String), Long]()
  private val offsetFields = mutable.Map[Long, String]()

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
  private def address(obj: Value, offset: Long)(using site: Site) = ref(obj) match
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

  private def compareAndSwap(obj: Value, offset: Value, expected: Value, value: Value)(using Site): (Boolean, Value) =
    val addr = address(obj, offset.asInt64)
    val current = store.read(addr).get
    val matches = (current, expected) match
      case (Value.ReferenceValue(r1), Value.ReferenceValue(r2)) => ConcreteInterpreter.RefEqOps.equ(r1, r2)
      case (v1, v2) => v1 == v2
    if matches then store.write(addr, value)
    (matches, current)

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
  override def unsafeAllocateInstance(unsafe: Value, cls: Value)(using site: Site, fixed: Fixed): Option[Value] =
    classType(cls) match
      case ct: ClassType => Some(createObject(ct))
      case t => throw UnsupportedOperationException(s"allocateInstance of $t")
  override def unsafeFullFence(unsafe: Value)(using site: Site, fixed: Fixed): Option[Value] = Some(void)
  override def unsafeGet(unsafe: Value, obj: Value, offset: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(store.read(address(obj, offset.asInt64)).get)
  override def unsafePut(unsafe: Value, obj: Value, offset: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    store.write(address(obj, offset.asInt64), value)
    Some(void)
  override def unsafeCompareAndSet(unsafe: Value, obj: Value, offset: Value, expected: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(bool(compareAndSwap(obj, offset, expected, value)._1))
  override def unsafeCompareAndExchange(unsafe: Value, obj: Value, offset: Value, expected: Value, value: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(compareAndSwap(obj, offset, expected, value)._2)