package sturdy.language.bytecode.abstractions

import org.opalj.br.{ArrayType, ByteType, ClassType, Field, FieldType}
import sturdy.values.Finite

// type to identify fields
case class FieldIdent(declaringClass: ClassType, name: String, fieldType: FieldType):
  // check whether this identifier matches a field
  def matchesField(field: Field): Boolean =
    // TODO: figure out how handle declaring class
    name == field.name && fieldType == field.fieldType

// definitions for frequently used fields
object FieldIdent:
  final val StringValue = FieldIdent(ClassType.String, "value", ArrayType(ByteType))
  final val StringCoder = FieldIdent(ClassType.String, "coder", ByteType)
  final val ThrowableCause = FieldIdent(ClassType.Throwable, "cause", ClassType.Throwable)
  final val ThrowableDetailMessage = FieldIdent(ClassType.Throwable, "detailMessage", ClassType.String)
  final val ClassComponentType = FieldIdent(ClassType.Class, "componentType", ClassType.Class)
  final val ClassName = FieldIdent(ClassType.Class, "name", ClassType.String)

given Finite[FieldIdent] with {}

extension (field: Field)
  def getIdent: FieldIdent =
    FieldIdent(field.classFile.thisType, field.name, field.fieldType)
