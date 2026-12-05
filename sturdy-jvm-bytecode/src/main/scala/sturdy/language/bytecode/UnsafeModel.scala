package sturdy.language.bytecode

import org.opalj.br.*
import sturdy.data.noJoin
import sturdy.language.bytecode.ConcreteInterpreter.{RefValue, Value}
import sturdy.language.bytecode.abstractions.{FieldIdent, Site}

import scala.collection.mutable

// Model of the memory access methods of jdk.internal.misc.Unsafe for the concrete interpreter.
//
// The JDK uses Unsafe to access fields (e.g., in atomic classes) and array elements by their memory offset.
// We assign artificial offsets to fields and model arrays with a base offset of 16 and the element sizes of HotSpot.
// Only accesses that are aligned with a field or an array element of matching type are supported.
class UnsafeModel(natives: ConcreteJDKModels):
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

  def invoke(mth: Method, args: Seq[Value])(using site: Site): Option[Value] =
    // args.head is the Unsafe instance
    val name = mth.name
    name match
      case "arrayBaseOffset0" => Some(Value.Int32(arrayBaseOffset))
      case "arrayIndexScale0" => Some(Value.Int32(indexScale(classType(args(1)).asArrayType.componentType)))
      case "objectFieldOffset1" =>
        classType(args(1)) match
          case ct: ClassType => Some(Value.Int64(fieldOffset(ct, hostString(args(2)))))
          case t => throw UnsupportedOperationException(s"objectFieldOffset of $t")
      case "objectFieldOffset0" =>
        val (cls, fieldName) = reflectedField(args(1))
        classType(cls) match
          case ct: ClassType => Some(Value.Int64(fieldOffset(ct, fieldName)))
          case t => throw UnsupportedOperationException(s"objectFieldOffset of $t")
      case "allocateInstance" =>
        classType(args(1)) match
          case ct: ClassType => Some(createObject(ct))
          case t => throw UnsupportedOperationException(s"allocateInstance of $t")
      case "fullFence" | "loadFence" | "storeFence" => Some(void)
      case _ if name.startsWith("compareAndSet") || name.startsWith("compareAndExchange") =>
        val addr = address(args(1), args(2).asInt64)
        val current = store.read(addr).get
        val expected = args(3)
        val matches = (current, expected) match
          case (Value.ReferenceValue(r1), Value.ReferenceValue(r2)) => ConcreteInterpreter.RefEqOps.equ(r1, r2)
          case (v1, v2) => v1 == v2
        if matches then store.write(addr, args(4))
        Some(if name.startsWith("compareAndSet") then bool(matches) else current)
      case _ if name.startsWith("get") && args.size == 3 =>
        Some(store.read(address(args(1), args(2).asInt64)).get)
      case _ if name.startsWith("put") && args.size == 4 =>
        store.write(address(args(1), args(2).asInt64), args(3))
        Some(void)
      case _ => None
