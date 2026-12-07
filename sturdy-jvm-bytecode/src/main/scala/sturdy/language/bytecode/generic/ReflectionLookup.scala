package sturdy.language.bytecode.generic

import org.opalj.br.*
import org.opalj.br.analyses.Project
import sturdy.language.bytecode.util.ClassTypeValues

import java.net.URL

// The lookup of classes and class members by the reflection API (java.lang.Class, java.lang.reflect), shared by the
// concrete interpreter and the abstract interpreters. The functions only depend on the class hierarchy of the project.
object ReflectionLookup:
  val MethodClass: ClassType = ClassType("java/lang/reflect/Method")
  val ConstructorClass: ClassType = ClassType("java/lang/reflect/Constructor")
  val FieldClass: ClassType = ClassType("java/lang/reflect/Field")
  val AccessibleObjectClass: ClassType = ClassType("java/lang/reflect/AccessibleObject")
  val ExecutableClass: ClassType = ClassType("java/lang/reflect/Executable")
  val ArrayClass: ClassType = ClassType("java/lang/reflect/Array")

  val ClassNotFoundException: ClassType = ClassType("java/lang/ClassNotFoundException")
  val NoSuchMethodException: ClassType = ClassType("java/lang/NoSuchMethodException")
  val NoSuchFieldException: ClassType = ClassType("java/lang/NoSuchFieldException")
  val InstantiationException: ClassType = ClassType("java/lang/InstantiationException")
  val IllegalAccessException: ClassType = ClassType("java/lang/IllegalAccessException")
  val IllegalArgumentException: ClassType = ClassType("java/lang/IllegalArgumentException")
  val InvocationTargetException: ClassType = ClassType("java/lang/reflect/InvocationTargetException")

  // the modifiers the JVM reports for members (JVM_RECOGNIZED_METHOD_MODIFIERS and JVM_RECOGNIZED_FIELD_MODIFIERS)
  def methodModifiers(m: Method): Int = m.accessFlags & 0x1dff

  def fieldModifiers(f: Field): Int = f.accessFlags & 0x50df

  // the modifiers of a class as reported by Class.getModifiers: the flags of the InnerClasses attribute for member
  // classes, otherwise the flags of the class file without ACC_SUPER
  def classModifiers(cf: ClassFile): Int =
    val inner = cf.innerClasses.flatMap(_.find(ic => ic.innerClassType == cf.thisType).map(_.innerClassAccessFlags))
    inner.getOrElse(cf.accessFlags) & 0xffdf

  // the access flags of a class as reported by Reflection.getClassAccessFlags: the flags of its class file (for arrays
  // and primitive types, public, final and abstract)
  def classAccessFlags(t: Type)(using project: Project[URL]): Int = t match
    case ct: ClassType => project.classFile(ct).map(_.accessFlags & 0xffff).getOrElse(0)
    case _ => 0x1 | 0x10 | 0x400

  // the type named by the argument of Class.forName: a binary name (java.lang.String) or the descriptor of an array
  // type ([I, [Ljava.lang.String;). primitive types cannot be loaded by name.
  def typeForName(name: String)(using project: Project[URL]): Option[ReferenceType] =
    if name.isEmpty || name.contains('/') then None
    else if name.startsWith("[") then
      try
        FieldType(name.replace('.', '/')) match
          case at: ArrayType if exists(at.elementType) => Some(at)
          case _ => None
      catch case _: Throwable => None
    else
      val ct = ClassType(name.replace('.', '/'))
      Option.when(project.classFile(ct).isDefined)(ct)

  private def exists(t: Type)(using project: Project[URL]): Boolean = t match
    case ct: ClassType => project.classFile(ct).isDefined
    case _ => true

  // the types in a parameter list of a NoSuchMethodException message: java.lang.String, int, [I
  def javaName(t: Type): String = t match
    case ct: ClassType => ct.toJava
    case at: ArrayType => at.toJVMTypeName.replace('/', '.')
    case bt => bt.toJava

  // Class.getSimpleName
  def simpleName(t: Type): String = t match
    case at: ArrayType => simpleName(at.componentType) + "[]"
    case ct: ClassType =>
      val name = ct.simpleName
      val inner = name.substring(name.lastIndexOf('$') + 1)
      if inner.nonEmpty && inner.forall(_.isDigit) then "" else inner
    case bt => bt.toJava

  def methodToString(cls: ReferenceType, name: String, params: Seq[Type]): String =
    s"${javaName(cls)}.$name(${params.map(javaName).mkString(",")})"

  // Class.getDeclaredMethods: all methods except constructors and static initializers
  def declaredMethods(cf: ClassFile): Seq[Method] =
    cf.methods.filter(m => !m.isInitializer && !m.isStaticInitializer).toSeq

  def declaredConstructors(cf: ClassFile): Seq[Method] =
    if cf.isInterfaceDeclaration then Seq() else cf.methods.filter(_.isConstructor).toSeq

  def publicConstructors(cf: ClassFile): Seq[Method] =
    declaredConstructors(cf).filter(_.isPublic)

  // Class.getMethods: the public methods of the class and its superclasses, and the public non-static methods of its
  // superinterfaces that are not overridden. among methods with the same signature, the one of the most specific class
  // is kept; interface methods are only kept if no class declares the signature (JDK PublicMethods).
  def publicMethods(ct: Type)(using project: Project[URL]): Seq[Method] = ct match
    case ct: ClassType => project.classFile(ct) match
      case None => Seq()
      case Some(cf) =>
        val hierarchy = project.classHierarchy
        val classMethods = classChain(cf).flatMap(c => declaredMethods(c).filter(_.isPublic))
        // methods of the class chain hide the ones of superclasses with the same signature and return type
        val fromClasses = classMethods.foldLeft(Vector[Method]()): (acc, m) =>
          if acc.exists(o => o.name == m.name && o.descriptor == m.descriptor) then acc else acc :+ m
        val interfaces = hierarchy.allSupertypes(ct, reflexive = true).iterator
          .filter(t => hierarchy.isInterface(t).isYes)
          .flatMap(project.classFile).toSeq.distinct
        val interfaceMethods = interfaces.flatMap(i => declaredMethods(i).filter(m => m.isPublic && (!m.isStatic || i.thisType == ct)))
          .filterNot(m => fromClasses.exists(o => o.name == m.name && o.descriptor == m.descriptor && !o.isStatic))
        // an interface method is hidden by a method with the same signature of a subinterface
        val specific = interfaceMethods.filterNot: m =>
          interfaceMethods.exists: o =>
            (o ne m) && o.name == m.name && o.descriptor == m.descriptor && o.classFile.thisType != m.classFile.thisType &&
              hierarchy.isSubtypeOf(o.classFile.thisType, m.classFile.thisType)
        fromClasses ++ specific.distinct
    // arrays have the public methods of java.lang.Object, except clone
    case _: ArrayType => publicMethods(ClassType.Object).filter(_.name != "clone")
    case _ => Seq()

  private def classChain(cf: ClassFile)(using project: Project[URL]): Seq[ClassFile] =
    Iterator.iterate(Option(cf))(_.flatMap(_.superclassType).flatMap(project.classFile)).takeWhile(_.isDefined).map(_.get).toSeq

  // the method with the given name and parameter types among the candidates. if several methods match (bridge
  // methods), the one with the most specific return type is chosen.
  def selectMethod(candidates: Seq[Method], name: String, params: Seq[Type])(using project: Project[URL]): Option[Method] =
    val matching = candidates.filter(m => m.name == name && m.parameterTypes == params)
    matching.find: m =>
      matching.forall(o => (o eq m) || isSubtypeOrEqual(m.returnType, o.returnType))
    .orElse(matching.headOption)

  private def isSubtypeOrEqual(t1: Type, t2: Type)(using project: Project[URL]): Boolean = (t1, t2) match
    case (r1: ReferenceType, r2: ReferenceType) => project.classHierarchy.isSubtypeOf(r1, r2)
    case _ => t1 == t2

  def declaredFields(cf: ClassFile): Seq[Field] = cf.fields.toSeq

  // Class.getField: a public field of the class, of its superinterfaces (recursively) or of its superclasses (JLS §8.3)
  def findPublicField(ct: Type, name: String)(using project: Project[URL]): Option[Field] = ct match
    case ct: ClassType => project.classFile(ct).flatMap: cf =>
      cf.fields.find(f => f.name == name && f.isPublic)
        .orElse(cf.interfaceTypes.iterator.flatMap(findPublicField(_, name)).nextOption())
        .orElse(cf.superclassType.flatMap(findPublicField(_, name)))
    case _ => None

  // Class.getFields: the public fields of the class, its superinterfaces and its superclasses
  def publicFields(ct: Type)(using project: Project[URL]): Seq[Field] = ct match
    case ct: ClassType =>
      val fields = project.classFile(ct).toSeq.flatMap: cf =>
        cf.fields.filter(_.isPublic) ++ cf.interfaceTypes.flatMap(publicFields) ++ cf.superclassType.toSeq.flatMap(publicFields)
      fields.distinct
    case _ => Seq()

  // Class.getDeclaredClasses: the member classes declared by the class (InnerClasses attribute)
  def declaredClasses(cf: ClassFile)(using project: Project[URL]): Seq[ClassType] =
    cf.innerClasses.toSeq.flatten.filter(ic => ic.outerClassType.contains(cf.thisType) && ic.innerName.isDefined)
      .map(_.innerClassType).filter(t => project.classFile(t).isDefined).distinct

  // Class.getDeclaringClass: the class that declares a member class
  def declaringClass(cf: ClassFile): Option[ClassType] =
    cf.innerClasses.flatMap(_.find(ic => ic.innerClassType == cf.thisType)).flatMap(_.outerClassType)

  // Reflection.verifyMemberAccess: whether the caller may access the member without setAccessible
  def mayAccess(caller: ClassType, member: Method | Field)(using project: Project[URL]): Boolean =
    val declaring = member match
      case m: Method => m.classFile
      case f: Field => f.classFile
    if caller == declaring.thisType then return true
    val classAccessible = declaring.isPublic || caller.packageName == declaring.thisType.packageName
    given (ClassType => Nothing) = c => throw IllegalStateException(s"unexpected linkage error $c")
    classAccessible && sturdy.language.bytecode.algorithms.java6.accessControl(member, caller)

  // the widening primitive conversions (JLS §5.1.2) used by reflective invocations and field accesses
  def isWidening(from: BaseType, to: BaseType): Boolean = (from, to) match
    case _ if from == to => true
    case (ByteType, ShortType | IntegerType | LongType | FloatType | DoubleType) => true
    case (ShortType | CharType, IntegerType | LongType | FloatType | DoubleType) => true
    case (IntegerType, LongType | FloatType | DoubleType) => true
    case (LongType, FloatType | DoubleType) => true
    case (FloatType, DoubleType) => true
    case _ => false

  val wrapperTypes: Map[BaseType, ClassType] = Map(
    BooleanType -> ClassType.Boolean, ByteType -> ClassType.Byte, CharType -> ClassType.Character, ShortType -> ClassType.Short,
    IntegerType -> ClassType.Integer, LongType -> ClassType.Long, FloatType -> ClassType.Float, DoubleType -> ClassType.Double)

  // the primitive type of a wrapper class
  val unwrappedTypes: Map[ClassType, BaseType] = wrapperTypes.map(_.swap)

  // the primitive type named by the suffix of the getters and setters of Field and Array (getInt, setBoolean, ...)
  def accessorType(suffix: String): Option[BaseType] = suffix match
    case "Boolean" => Some(BooleanType)
    case "Byte" => Some(ByteType)
    case "Char" => Some(CharType)
    case "Short" => Some(ShortType)
    case "Int" => Some(IntegerType)
    case "Long" => Some(LongType)
    case "Float" => Some(FloatType)
    case "Double" => Some(DoubleType)
    case _ => None
