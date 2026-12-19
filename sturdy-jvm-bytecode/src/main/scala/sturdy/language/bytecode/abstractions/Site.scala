package sturdy.language.bytecode.abstractions

import org.opalj.br.{ArrayType, BaseType, ClassMember, ClassType, Field, Method, MethodDescriptor, Type}

// enum to represent different sites, replacing the old case classes
enum Site:
  case Instruction(mth: Method, pc: Int)
  case ArrayElementInitialization(s: Site, ix: Int)
  case FieldInitialization(s: Site, ident: FieldIdent)
  case StaticInitialization(ident: FieldIdent)
  // string literals are interned (JLS §3.10.5): all literals with the same content are the same object
  case StringLiteral(value: String)
  // abstract interpreters: the strings that a model of a library method (analyses.AbstractJDKModels) computes and that
  // the pattern describes (they are not interned). All computed strings of a reference are joined into one object.
  case ComputedString(pattern: StringPattern)
  // abstract interpreters: the content of a string builder allocated at the builder site, as seen through the
  // reference that the append at the call site returned (see analyses.AbstractJDKModels)
  case BuilderVersion(builder: Site, call: Site)
  // abstract interpreters: the unique java.lang.Class object of a type
  case ClassObject(t: Type)
  // abstract interpreters: the java.lang.reflect objects (Method, Constructor, Field) that reflect a class member
  case ReflectiveMember(member: ClassMember)
  // abstract interpreters: the cached box of a primitive value (Integer.valueOf(int) and its siblings)
  case BoxedConstant(t: BaseType, value: Long)
  // abstract interpreters: a box of a primitive value that is not cached, allocated at the given site
  case Box(allocation: Site)
  // abstract interpreters: an object that a model of a library method (analyses.AbstractJDKModels) returns and that
  // gives access to the contents of a collection, map or array, allocated at the call site
  case LibraryView(kind: ViewKind, allocation: Site)
  // abstract interpreters: the instances of a service provider class that ServiceLoader creates
  case ServiceProvider(cls: org.opalj.br.ClassType)
  // abstract interpreters (analyses.AbstractMethodHandleModel): the unique java.lang.invoke.MethodType object of a
  // method type (MethodType interns its instances)
  case MethodTypeObject(descriptor: MethodDescriptor)
  // abstract interpreters: a lookup (MethodHandles.Lookup) of the lookup class with the access modes
  case LookupObject(lookupClass: ClassType, modes: Int)
  // abstract interpreters: a method handle of the kind and the type (None if unknown) and whether it is a varargs
  // collector, allocated at the given site (Site.External for the handles of class members, which are shared)
  case MethodHandleObject(kind: HandleKind, tpe: Option[MethodDescriptor], varargs: Boolean, allocation: Site)
  // abstract interpreters: the exceptions of the class that the JVM (e.g., a NullPointerException of a field access)
  // or a model of a library method raises, one object per class
  case VMException(cls: ClassType)
  // not created within the program
  case External
  // object sensitivity with heap cloning (analyses.AbstractInterpreter.ObjectSensitivity): an allocation site
  // (Instruction) of the objects that methods allocate in a context: the allocation sites of the receivers of the
  // invocations that lead to the allocation, the innermost first. Also an allocation in library code, distinguished by
  // the call site in the program that entered the library (the deep analysis of the correctness tests of the models,
  // ModelCorrectnessTest, which analyzes the bytecode of the JDK: without the context, the internal objects of all
  // collections of a class, e.g., the arrays of all ArrayLists, would be one abstract object)
  case InContext(site: Site, context: List[Site])

  // the site without its context (see InContext)
  def base: Site = this match
    case InContext(s, _) => s
    case s => s

  // the hash code is computed once (addresses, sites and field identifiers are keys of the heap, of the fixpoint
  // cache and of the read tracker, and their hash codes hash the nested sites recursively). Races are benign: every
  // thread computes the same value.
  private var hash: Int = 0
  override def hashCode(): Int =
    var h = hash
    if h == 0 then
      h = scala.util.hashing.MurmurHash3.productHash(this)
      hash = h
    h

// the kinds of method handles allocated at Site.MethodHandleObject (see analyses.AbstractMethodHandleModel); the
// handles that a handle adapts and the values that it binds are stored at synthetic fields of the handle
enum HandleKind:
  // a direct handle of a method or constructor (Lookup.find*, unreflect*)
  case Invoke(method: Method, mode: HandleMode)
  case GetField(field: Field)
  case PutField(field: Field)
  // insertArguments, bindTo, Lookup.bind: count values inserted at pos
  case Insert(pos: Int, count: Int)
  // asType and explicitCastArguments
  case Convert(explicit: Boolean)
  case Drop(pos: Int, count: Int)
  case FilterReturn
  case FilterArgs(pos: Int, count: Int)
  case Catch(exType: ClassType)
  case Throw(exType: ClassType)
  case Guard
  case Permute
  case Fold
  case Spread(pos: Int, count: Int, arrayType: ArrayType)
  case Collect(pos: Int, count: Int, arrayType: ArrayType)
  case Identity
  case Constant
  case Zero
  case Invoker(exact: Boolean)
  case ArrayGet, ArraySet, ArrayLength, ArrayNew
  // the factory of a lambda (LambdaMetafactory): it creates the instances of the functional interface, whose method
  // calls the implementation handle with the captured values
  case LambdaFactory(interface: ClassType, name: String, sam: MethodDescriptor)
  // the string concatenation of StringConcatFactory
  case Concat
  // a handle of a native function (Linker.downcallHandle), which calls no code of the program
  case Native

enum HandleMode:
  case Static, Virtual, Interface, Constructor
  // invokespecial from the caller class (findSpecial, unreflectSpecial)
  case Special(caller: ClassType)

// the kinds of objects allocated at Site.LibraryView
enum ViewKind:
  // an object that a library method without a model returns: an object of the class that the method allocates (or
  // of a subclass), see analyses.LibraryAllocations; its contents are unknown
  case Returned
  // the class loader of the classes (Class.getClassLoader, see analyses.AbstractReflectionModel): an object of class
  // ClassLoader, whose methods getResource, getResourceAsStream and loadClass have models
  case ClassLoader
  // a stream of a resource of the program (the path of the resource, see ProjectResources), which
  // ClassLoader.getResourceAsStream returns and Properties.load reads
  case Resource(path: String)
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
  // the future of a task that an executor runs (ExecutorService.submit, see analyses.AbstractJDKModels): an object of
  // the class that the executor returns, or of the interface Future, whose synthetic fields record how the task ended
  case Future
  // a proxy (java.lang.reflect.Proxy, see analyses.AbstractReflectionModel)
  case Proxy
  // the class of proxies that Proxy.getProxyClass returns (a Class), and its constructor (a Constructor), whose
  // newInstance creates proxies (see analyses.AbstractReflectionModel)
  case ProxyClass
  case ProxyConstructor
  // an instance of a functional interface created by LambdaMetafactory (see analyses.AbstractMethodHandleModel),
  // whose interface method (name and erased descriptor) calls the implementation handle
  case Lambda(name: String, descriptor: MethodDescriptor)
