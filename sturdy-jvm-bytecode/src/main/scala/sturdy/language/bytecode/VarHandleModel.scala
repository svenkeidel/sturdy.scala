package sturdy.language.bytecode

import org.opalj.br.*
import sturdy.data.noJoin
import sturdy.language.bytecode.ConcreteInterpreter.{Addr, RefValue, Value}
import sturdy.language.bytecode.abstractions.{FieldIdent, Site}

import scala.collection.mutable

// Model of java.lang.invoke.VarHandle for fields and array elements in the concrete interpreter.
//
// The access methods of VarHandle (get, set, compareAndSet, getAndAdd, ...) are signature polymorphic (JVM spec §2.9.3):
// the descriptor of the invocation determines the arguments. Since the interpreter is single-threaded, all access
// modes (plain, opaque, acquire/release, volatile) behave the same.
class VarHandleModel(natives: ConcreteJDKModels):
  import natives.*
  import natives.interp.{createObject, store, staticFieldTable, ensureInitialization, Fixed}

  private given sturdy.effect.failure.Failure = natives.interp.failure

  private enum Handle:
    case InstanceField(cls: ClassType, name: String)
    case StaticField(ident: FieldIdent)
    case ArrayElement(componentType: Type)

  private val handles = mutable.Map[Any, Handle]()

  private val VarHandleClass = ClassType("java/lang/invoke/VarHandle")

  private def register(handle: Handle)(using Site): Value =
    val obj = createObject(VarHandleClass)
    ref(obj) match
      case RefValue.Object(oid, _, _) => handles += oid -> handle
      case _ => ()
    obj

  def fieldHandle(cls: Value, name: Value, isStatic: Boolean)(using site: Site): Value =
    val ct = classType(cls).asInstanceOf[ClassType]
    val fieldName = hostString(name)
    if isStatic then
      val field = interp.project.classFile(ct).flatMap(_.fields.find(f => f.name == fieldName && f.isStatic)).getOrElse:
        interp.throwClass(site)(ClassType("java/lang/NoSuchFieldException"))
      register(Handle.StaticField(FieldIdent(ct, fieldName, field.fieldType)))
    else
      register(Handle.InstanceField(ct, fieldName))

  def arrayHandle(arrayClass: Value)(using site: Site): Value =
    register(Handle.ArrayElement(classType(arrayClass).asArrayType.componentType))

  // returns the address accessed by the handle and the remaining arguments
  private def target(handle: Handle, args: Seq[Value])(using site: Site, fixed: Fixed): (Addr, Seq[Value]) = handle match
    case Handle.InstanceField(_, name) =>
      ref(args.head) match
        case RefValue.Object(_, _, fields) =>
          (fields.collectFirst { case (ident, addr) if ident.name == name => addr }.get, args.tail)
        case RefValue.Null => interp.throwClass(site)(ClassType.NullPointerException)
        case other => throw IllegalArgumentException(s"VarHandle access to $other")
    case Handle.StaticField(ident) =>
      val m = interp.project.classFile(ident.declaringClass).get.methods.head
      ensureInitialization(m)(ident.declaringClass)
      (staticFieldTable.get((), ident).option(throw IllegalStateException(s"static field $ident not found"))(identity), args)
    case Handle.ArrayElement(_) =>
      ref(args.head) match
        case RefValue.Array(_, addrs, _, size) =>
          val idx = int(args(1))
          if idx < 0 || idx >= size then interp.throwClass(site)(ClassType.ArrayIndexOutOfBoundsException)
          (addrs(idx), args.drop(2))
        case RefValue.Null => interp.throwClass(site)(ClassType.NullPointerException)
        case other => throw IllegalArgumentException(s"VarHandle access to $other")

  private def sameValue(v1: Value, v2: Value): Boolean = (v1, v2) match
    case (Value.ReferenceValue(r1), Value.ReferenceValue(r2)) => ConcreteInterpreter.RefEqOps.equ(r1, r2)
    case (Value.Float32(f1), Value.Float32(f2)) => java.lang.Float.floatToRawIntBits(f1) == java.lang.Float.floatToRawIntBits(f2)
    case (Value.Float64(d1), Value.Float64(d2)) => java.lang.Double.doubleToRawLongBits(d1) == java.lang.Double.doubleToRawLongBits(d2)
    case _ => v1 == v2

  private def add(v1: Value, v2: Value): Value = (v1, v2) match
    case (Value.Int32(a), Value.Int32(b)) => Value.Int32(a + b)
    case (Value.Int64(a), Value.Int64(b)) => Value.Int64(a + b)
    case (Value.Float32(a), Value.Float32(b)) => Value.Float32(a + b)
    case (Value.Float64(a), Value.Float64(b)) => Value.Float64(a + b)
    case _ => throw IllegalArgumentException(s"cannot add $v1 and $v2")

  private def bitwise(op: String, v1: Value, v2: Value): Value = (v1, v2) match
    case (Value.Int32(a), Value.Int32(b)) => Value.Int32(if op == "Or" then a | b else if op == "And" then a & b else a ^ b)
    case (Value.Int64(a), Value.Int64(b)) => Value.Int64(if op == "Or" then a | b else if op == "And" then a & b else a ^ b)
    case _ => throw IllegalArgumentException(s"cannot combine $v1 and $v2")

  def invoke(mth: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    val name = mth.name
    if Set("fullFence", "acquireFence", "releaseFence", "loadLoadFence", "storeStoreFence").contains(name) then return Some(void)
    // only the signature polymorphic access methods are modeled
    if !mth.isNative then return None
    val handle = ref(args.head) match
      case RefValue.Object(oid, _, _) => handles.getOrElse(oid, throw UnsupportedOperationException(s"unknown VarHandle ${args.head}"))
      case _ => interp.throwClass(site)(ClassType.NullPointerException)
    val (addr, rest) = target(handle, args.tail)
    val current = store.read(addr).get
    def write(v: Value): Unit = store.write(addr, v)
    val result =
      if name.startsWith("get") && !name.startsWith("getAnd") then current
      else if name.startsWith("set") then { write(rest.head); void }
      else if name.startsWith("compareAndSet") || name.startsWith("weakCompareAndSet") then
        val matches = sameValue(current, rest.head)
        if matches then write(rest(1))
        bool(matches)
      else if name.startsWith("compareAndExchange") then
        if sameValue(current, rest.head) then write(rest(1))
        current
      else if name.startsWith("getAndSet") then { write(rest.head); current }
      else if name.startsWith("getAndAdd") then { write(add(current, rest.head)); current }
      else if name.startsWith("getAndBitwise") then
        val op = Seq("Or", "And", "Xor").find(o => name.startsWith("getAndBitwise" + o)).get
        write(bitwise(op, current, rest.head))
        current
      else throw UnsupportedOperationException(s"unsupported VarHandle method $name")
    Some(result)
