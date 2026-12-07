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
  // abstract interpreters: an object that a model of a library method (analyses.ConstantJDKModels) returns and that
  // gives access to the contents of a collection, map or array, allocated at the call site
  case LibraryView(kind: ViewKind, allocation: Site)
  // abstract interpreters: the instances of a service provider class that ServiceLoader creates
  case ServiceProvider(cls: org.opalj.br.ClassType)
  // not created within the program
  case External

// the kinds of objects allocated at Site.LibraryView
enum ViewKind:
  // a collection or iterator whose elements are the elements of the backing object (the keys of a map)
  case Elements
  // a collection or iterator whose elements are the values of the backing map
  case Values
  // a collection or iterator whose elements are the entries of the backing map
  case Entries
  // a map with the keys and values of the backing map
  case Map
  // a map entry with a key and a value of the backing map
  case Entry
  // a collection with its own contents (e.g., Collections.singletonList)
  case Owned
  // a proxy (java.lang.reflect.Proxy, see analyses.ConstantReflectionModel)
  case Proxy
