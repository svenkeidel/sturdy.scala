package sturdy.language.bytecode.concrete

import org.opalj.br.*

import java.io.{ByteArrayOutputStream, DataOutputStream}
import scala.collection.mutable

// The annotations of classes, methods and fields for the reflection API of the concrete interpreter
// (ConcreteReflectionModel).
//
// The VM passes the attributes that hold annotations (RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations,
// AnnotationDefault and RuntimeVisibleTypeAnnotations) to the JDK as byte arrays in the format of the class file
// (JVMS §4.7.16-4.7.22), which the JDK parses (sun.reflect.annotation.AnnotationParser, TypeAnnotationParser). Their
// indices refer to the constant pool of the class (jdk.internal.reflect.ConstantPool, Class.getConstantPool). OPAL
// does not keep the constant pools of the class files, but the parsed attributes. The interpreter therefore serializes
// the parsed attributes again, with indices into a synthetic constant pool per class that holds the constants that
// the serialized attributes refer to (UTF-8 strings and numbers). Since the JDK only reads the constant pool at the
// indices of the attributes, it cannot tell the synthetic pool from the real one.
object ConcreteAnnotations:

  // the tags of the constants (JVMS §4.4), as returned by ConstantPool.getTagAt0
  val Utf8Tag: Byte = 1
  val IntegerTag: Byte = 3
  val FloatTag: Byte = 4
  val LongTag: Byte = 5
  val DoubleTag: Byte = 6

  enum Constant:
    case Utf8(s: String)
    case Integer(i: Int)
    // floating point numbers by their bits, so that 0.0 and -0.0 (and NaNs) are different constants
    case Float(bits: Int)
    case Long(l: scala.Long)
    case Double(bits: scala.Long)

    def tag: Byte = this match
      case Utf8(_) => Utf8Tag
      case Integer(_) => IntegerTag
      case Float(_) => FloatTag
      case Long(_) => LongTag
      case Double(_) => DoubleTag

  // a constant pool with the constants that were added to it. As in a class file, index 0 is unused and long and
  // double constants take two entries (the second one is unusable).
  class SyntheticConstantPool:
    private val entries = mutable.ArrayBuffer[Option[Constant]](None)
    private val indices = mutable.Map[Constant, Int]()

    def add(c: Constant): Int = indices.getOrElseUpdate(c, {
      val index = entries.size
      entries += Some(c)
      c match
        case Constant.Long(_) | Constant.Double(_) => entries += None
        case _ => ()
      index
    })

    def size: Int = entries.size

    // the constant at the index, None for invalid indices
    def apply(index: Int): Option[Constant] = entries.lift(index).flatten

  // serializes attributes with annotations, with indices into the given constant pool
  class Writer(pool: SyntheticConstantPool):
    private val bytes = ByteArrayOutputStream()
    private val out = DataOutputStream(bytes)

    def result: Array[Byte] = bytes.toByteArray

    private def utf8(s: String): Unit = out.writeShort(pool.add(Constant.Utf8(s)))
    private def int(i: Int): Unit = out.writeShort(pool.add(Constant.Integer(i)))

    // the attribute RuntimeVisibleAnnotations (without the attribute header)
    def annotations(as: Seq[Annotation]): Writer =
      out.writeShort(as.size)
      as.foreach(a => annotation(a.annotationType, a.elementValuePairs))
      this

    // RuntimeVisibleParameterAnnotations
    def parameterAnnotations(params: Seq[Seq[Annotation]]): Writer =
      out.writeByte(params.size)
      params.foreach(annotations)
      this

    // AnnotationDefault
    def annotationDefault(v: ElementValue): Writer =
      elementValue(v)
      this

    // RuntimeVisibleTypeAnnotations, of the targets in declarations (the targets in code are in the attribute of
    // the Code attribute, which the reflection API does not read)
    def typeAnnotations(as: Seq[TypeAnnotation]): Writer =
      val declared = as.filter(a => isDeclarationTarget(a.target))
      out.writeShort(declared.size)
      declared.foreach: a =>
        target(a.target)
        path(a.path)
        annotation(a.annotationType, a.elementValuePairs)
      this

    private def annotation(annotationType: FieldType, pairs: Seq[ElementValuePair]): Unit =
      utf8(annotationType.toJVMTypeName)
      out.writeShort(pairs.size)
      pairs.foreach: p =>
        utf8(p.name)
        elementValue(p.value)

    private def elementValue(v: ElementValue): Unit = v match
      case ByteValue(b) => out.writeByte('B'); int(b)
      case CharValue(c) => out.writeByte('C'); int(c)
      case ShortValue(s) => out.writeByte('S'); int(s)
      case IntValue(i) => out.writeByte('I'); int(i)
      case BooleanValue(b) => out.writeByte('Z'); int(if b then 1 else 0)
      case LongValue(l) => out.writeByte('J'); out.writeShort(pool.add(Constant.Long(l)))
      case FloatValue(f) => out.writeByte('F'); out.writeShort(pool.add(Constant.Float(java.lang.Float.floatToRawIntBits(f))))
      case DoubleValue(d) => out.writeByte('D'); out.writeShort(pool.add(Constant.Double(java.lang.Double.doubleToRawLongBits(d))))
      case StringValue(s) => out.writeByte('s'); utf8(s)
      case EnumValue(t, name) => out.writeByte('e'); utf8(t.toJVMTypeName); utf8(name)
      case ClassValue(t) => out.writeByte('c'); utf8(t.toJVMTypeName)
      case AnnotationValue(a) => out.writeByte('@'); annotation(a.annotationType, a.elementValuePairs)
      case ArrayValue(vs) => out.writeByte('['); out.writeShort(vs.size); vs.foreach(elementValue)

    private def isDeclarationTarget(t: TypeAnnotationTarget): Boolean = t match
      case _: TAOfParameterDeclarationOfClassOrInterface | _: TAOfParameterDeclarationOfMethodOrConstructor | _: TAOfSupertype |
           _: TAOfTypeBoundOfParameterDeclarationOfClassOrInterface | _: TAOfTypeBoundOfParameterDeclarationOfMethodOrConstructor |
           TAOfFieldDeclaration | TAOfReturnType | TAOfReceiverType | _: TAOfFormalParameter | _: TAOfThrows => true
      case _ => false

    // target_type and target_info (JVMS §4.7.20.1)
    private def target(t: TypeAnnotationTarget): Unit =
      out.writeByte(t.typeId)
      t match
        case TAOfParameterDeclarationOfClassOrInterface(i) => out.writeByte(i)
        case TAOfParameterDeclarationOfMethodOrConstructor(i) => out.writeByte(i)
        case TAOfSupertype(i) => out.writeShort(i)
        case TAOfTypeBoundOfParameterDeclarationOfClassOrInterface(p, b) => out.writeByte(p); out.writeByte(b)
        case TAOfTypeBoundOfParameterDeclarationOfMethodOrConstructor(p, b) => out.writeByte(p); out.writeByte(b)
        case TAOfFormalParameter(i) => out.writeByte(i)
        case TAOfThrows(i) => out.writeShort(i)
        case _ => () // field, return and receiver types have no target_info

    // type_path (JVMS §4.7.20.2)
    private def path(p: TypeAnnotationPath): Unit = p match
      case TAOnNestedType(elements) =>
        out.writeByte(elements.size)
        elements.foreach:
          case TADeeperInArrayType => out.writeByte(0); out.writeByte(0)
          case TADeeperInNestedType => out.writeByte(1); out.writeByte(0)
          case TAOnBoundOfWildcardType => out.writeByte(2); out.writeByte(0)
          case TAOnTypeArgument(i) => out.writeByte(3); out.writeByte(i)
      case _ => out.writeByte(0) // TADirectlyOnType
