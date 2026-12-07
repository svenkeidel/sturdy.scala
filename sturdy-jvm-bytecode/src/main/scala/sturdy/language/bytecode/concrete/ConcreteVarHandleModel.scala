package sturdy.language.bytecode.concrete

import org.opalj.br.*
import sturdy.data.noJoin
import sturdy.language.bytecode.abstractions.{FieldIdent, Site}
import sturdy.language.bytecode.concrete.ConcreteInterpreter.{Addr, RefValue, Value}
import sturdy.language.bytecode.concrete.{ConcreteInterpreter, ConcreteJDKModels}
import sturdy.language.bytecode.generic.VarHandleModels

import scala.collection.mutable

// Model of java.lang.invoke.VarHandle for fields and array elements in the concrete interpreter: the concrete instance
// of the interface generic.VarHandleModels.
//
// The access methods of VarHandle (get, set, compareAndSet, getAndAdd, ...) are signature polymorphic (JVM spec §2.9.3):
// the descriptor of the invocation determines the arguments. Since the interpreter is single-threaded, all access
// modes (plain, opaque, acquire/release, volatile) behave the same.
class ConcreteVarHandleModel(natives: ConcreteJDKModels) extends VarHandleModels[Value](natives.interp.project):
  import natives.*
  import natives.interp.{createObject, store, staticFieldTable, ensureInitialization}
  import sturdy.language.bytecode.generic.MethodModels.Fixed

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

  private def fieldHandle(cls: Value, name: Value, isStatic: Boolean)(using site: Site): Value =
    val ct = classType(cls).asInstanceOf[ClassType]
    val fieldName = hostString(name)
    if isStatic then
      val field = interp.project.classFile(ct).flatMap(_.fields.find(f => f.name == fieldName && f.isStatic)).getOrElse:
        interp.throwClass(site)(ClassType("java/lang/NoSuchFieldException"))
      register(Handle.StaticField(FieldIdent(ct, fieldName, field.fieldType)))
    else
      register(Handle.InstanceField(ct, fieldName))

  private def arrayHandle(arrayClass: Value)(using site: Site): Value =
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

  // the access by the handle to its variable: f gets the current value of the variable, the arguments after its
  // coordinates and a function to write the variable
  private def access(handle: Value, args: Seq[Value])(f: (Value, Seq[Value], Value => Unit) => Value)(using site: Site, fixed: Fixed): Option[Value] =
    val h = ref(handle) match
      case RefValue.Object(oid, _, _) => handles.getOrElse(oid, throw UnsupportedOperationException(s"unknown VarHandle $handle"))
      case _ => interp.throwClass(site)(ClassType.NullPointerException)
    val (addr, rest) = target(h, args)
    Some(f(store.read(addr).get, rest, store.write(addr, _)))

  // the var handles that the JDK creates itself, which the models above do not register (e.g., the byte array views of
  // MethodHandles.byteArrayViewVarHandle, which jdk.internal.util.ByteArray uses, and their copies with
  // withInvokeExactBehavior): their access methods call the implementation of the access mode in the class of the
  // handle, a static method with the name of the access method that takes the handle, the coordinates and the values
  // (e.g., VarHandleByteArrayAsInts.ArrayHandle.get(VarHandle, Object, int)), as the access methods do in the JDK
  override def invoke(mth: Method, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    if mth.classFile.thisType == VarHandleClass && mth.isNative && mth.isNotStatic then
      ref(args.head) match
        case RefValue.Object(oid, cf, _) if !handles.contains(oid) && cf.thisType != VarHandleClass =>
          implementation(cf, mth.name, args.size) match
            case Some(impl) =>
              ensureInitialization(impl)(impl.classFile.thisType)
              Some(natives.interp.invoke(impl, args))
            case None => super.invoke(mth, args)
        case _ => super.invoke(mth, args)
    else super.invoke(mth, args)

  private def implementation(handleClass: ClassFile, accessMode: String, arity: Int): Option[Method] =
    Iterator.iterate(Option(handleClass))(_.flatMap(_.superclassType).flatMap(interp.project.classFile)).takeWhile(_.isDefined).flatten
      .flatMap(_.methods.find(m => m.isStatic && m.name == accessMode && m.parameterTypes.size == arity &&
        m.parameterTypes.headOption.contains(VarHandleClass)))
      .nextOption()

  override def methodHandlesArrayElementVarHandle(arrayClass: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(arrayHandle(arrayClass))
  override def lookupFindVarHandle(lookup: Value, declaringClass: Value, name: Value, fieldType: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(fieldHandle(declaringClass, name, isStatic = false))
  override def lookupFindStaticVarHandle(lookup: Value, declaringClass: Value, name: Value, fieldType: Value)(using site: Site, fixed: Fixed): Option[Value] =
    Some(fieldHandle(declaringClass, name, isStatic = true))

  override def varHandleFence()(using site: Site, fixed: Fixed): Option[Value] = Some(void)

  override def varHandleGet(handle: Value, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    access(handle, args)((current, _, _) => current)
  override def varHandleSet(handle: Value, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    access(handle, args)((_, rest, write) => { write(rest.head); void })
  override def varHandleCompareAndSet(handle: Value, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    access(handle, args): (current, rest, write) =>
      val matches = sameValue(current, rest.head)
      if matches then write(rest(1))
      bool(matches)
  override def varHandleCompareAndExchange(handle: Value, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    access(handle, args): (current, rest, write) =>
      if sameValue(current, rest.head) then write(rest(1))
      current
  override def varHandleGetAndSet(handle: Value, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    access(handle, args)((current, rest, write) => { write(rest.head); current })
  override def varHandleGetAndAdd(handle: Value, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    access(handle, args)((current, rest, write) => { write(add(current, rest.head)); current })
  override def varHandleGetAndBitwiseOr(handle: Value, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    access(handle, args)((current, rest, write) => { write(bitwise("Or", current, rest.head)); current })
  override def varHandleGetAndBitwiseAnd(handle: Value, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    access(handle, args)((current, rest, write) => { write(bitwise("And", current, rest.head)); current })
  override def varHandleGetAndBitwiseXor(handle: Value, args: Seq[Value])(using site: Site, fixed: Fixed): Option[Value] =
    access(handle, args)((current, rest, write) => { write(bitwise("Xor", current, rest.head)); current })
