package sturdy.language.bytecode.abstractions

import sturdy.effect.failure.Failure
import sturdy.language.bytecode.Interpreter
import sturdy.values.types.BaseType

// The numeric values of the analyses are abstracted by the unit domains of their types (sturdy.values.types.BaseType):
// a single abstract value per numeric type, which describes every number of the type. The results of comparisons
// (Bool) are unit values as well, so every branch on a number may go either way.
//
// The extractors IntConst, LongConst, FloatConst and DoubleConst give the constant that an abstract number describes.
// In the unit domains, an abstract number describes no single constant, so they never match; the models keep their
// cases for known constants (e.g., the length of an array of parameter types), such that a numeric domain with
// constants can be used again by changing this trait only.
trait Numbers extends Interpreter:
  final type I8 = BaseType[Byte]
  final type I16 = BaseType[Short]
  final type U16 = BaseType[Char]
  final type I32 = BaseType[Int]
  final type I64 = BaseType[Long]
  final type F32 = BaseType[Float]
  final type F64 = BaseType[Double]
  final type Bool = BaseType[Boolean]

  final val topI32: I32 = BaseType[Int]
  final val topI64: I64 = BaseType[Long]
  final val topF32: F32 = BaseType[Float]
  final val topF64: F64 = BaseType[Double]
  final val topBool: Bool = BaseType[Boolean]

  // the abstract numbers of constants
  final def int32(i: Int): I32 = topI32
  final def int64(l: Long): I64 = topI64
  final def float32(f: Float): F32 = topF32
  final def float64(d: Double): F64 = topF64
  final def bool(b: Boolean): Bool = topBool

  object IntConst:
    def unapply(i: I32): Option[Int] = None
  object LongConst:
    def unapply(l: I64): Option[Long] = None
  object FloatConst:
    def unapply(f: F32): Option[Float] = None
  object DoubleConst:
    def unapply(d: F64): Option[Double] = None
  object BoolConst:
    def unapply(b: Bool): Option[Boolean] = None

  final def asBoolean(v: Value)(using Failure): Bool =
    v.asInt32
    topBool

  final def boolean(b: Bool): Value = Value.Int32(topI32)
