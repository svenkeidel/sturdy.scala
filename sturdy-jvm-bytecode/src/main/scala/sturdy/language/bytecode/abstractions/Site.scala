package sturdy.language.bytecode.abstractions

import org.opalj.br.{BaseType, ClassMember, Method, Type}

// enum to represent different sites, replacing the old case classes
enum Site:
  case Instruction(mth: Method, pc: Int)
  case ArrayElementInitialization(s: Site, ix: Int)
  case FieldInitialization(s: Site, ident: FieldIdent)
  case StaticInitialization(ident: FieldIdent)
  // string literals are interned (JLS §3.10.5): all literals with the same content are the same object
  case StringLiteral(value: String)
  // abstract interpreters: the unique java.lang.Class object of a type
  case ClassObject(t: Type)
  // abstract interpreters: the java.lang.reflect objects (Method, Constructor, Field) that reflect a class member
  case ReflectiveMember(member: ClassMember)
  // abstract interpreters: the cached box of a primitive value (Integer.valueOf(int) and its siblings)
  case BoxedConstant(t: BaseType, value: Long)
  // abstract interpreters: a box of a primitive value that is not cached, allocated at the given site
  case Box(allocation: Site)
  // not created within the program
  case External
