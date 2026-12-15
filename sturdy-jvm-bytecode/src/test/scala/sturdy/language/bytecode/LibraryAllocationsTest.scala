package sturdy.language.bytecode

import org.opalj.br.{ClassType, MethodDescriptor}
import org.scalatest.funsuite.AnyFunSuite
import sturdy.language.bytecode.RealPrograms.project
import sturdy.language.bytecode.analyses.LibraryAllocations

// The classes of the views that the models of the analysis allocate (analyses.LibraryAllocations): the class of the
// object that the method of the JDK returns, read from its bytecode
class LibraryAllocationsTest extends AnyFunSuite:
  private def returned(cls: String, name: String, desc: String, receiver: Option[String], result: String): Option[String] =
    val mth = project.classFile(ClassType(cls)).flatMap(_.findMethod(name, MethodDescriptor(desc))).getOrElse(fail(s"no method $cls.$name$desc"))
    LibraryAllocations.of(project).returnedClass(mth, receiver.map(ClassType(_)), ClassType(result)).map(_.fqn)

  private val cases = Seq(
    ("java/util/ArrayList", "iterator", "()Ljava/util/Iterator;", Some("java/util/ArrayList"), "java/util/Iterator", Some("java/util/ArrayList$Itr")),
    ("java/util/ArrayList", "listIterator", "()Ljava/util/ListIterator;", Some("java/util/ArrayList"), "java/util/ListIterator", Some("java/util/ArrayList$ListItr")),
    ("java/util/HashMap", "keySet", "()Ljava/util/Set;", Some("java/util/HashMap"), "java/util/Set", Some("java/util/HashMap$KeySet")),
    ("java/util/HashMap", "entrySet", "()Ljava/util/Set;", Some("java/util/HashMap"), "java/util/Set", Some("java/util/HashMap$EntrySet")),
    ("java/util/HashMap$KeySet", "iterator", "()Ljava/util/Iterator;", Some("java/util/HashMap$KeySet"), "java/util/Iterator", Some("java/util/HashMap$KeyIterator")),
    ("java/util/HashMap$EntryIterator", "next", "()Ljava/lang/Object;", Some("java/util/HashMap$EntryIterator"), "java/util/Map$Entry", Some("java/util/HashMap$Node")),
    ("java/util/TreeMap", "values", "()Ljava/util/Collection;", Some("java/util/TreeMap"), "java/util/Collection", Some("java/util/TreeMap$Values")),
    ("java/util/HashSet", "iterator", "()Ljava/util/Iterator;", Some("java/util/HashSet"), "java/util/Iterator", Some("java/util/HashMap$KeyIterator")),
    // the constructors of HashSet store a HashMap in the field map, those of LinkedHashSet a LinkedHashMap
    ("java/util/HashSet", "iterator", "()Ljava/util/Iterator;", Some("java/util/LinkedHashSet"), "java/util/Iterator", Some("java/util/LinkedHashMap$LinkedKeyIterator")),
    ("java/util/HashMap", "keySet", "()Ljava/util/Set;", Some("java/util/LinkedHashMap"), "java/util/Set", Some("java/util/HashMap$KeySet")),
    ("java/util/LinkedHashMap", "keySet", "()Ljava/util/Set;", Some("java/util/LinkedHashMap"), "java/util/Set", Some("java/util/LinkedHashMap$LinkedKeySet")),
    // an empty Hashtable returns the empty enumeration of Collections, which has no common superclass with Enumerator
    ("java/util/Hashtable", "keys", "()Ljava/util/Enumeration;", Some("java/util/Hashtable"), "java/util/Enumeration", None),
    ("java/util/Vector", "elements", "()Ljava/util/Enumeration;", Some("java/util/Vector"), "java/util/Enumeration", Some("java/util/Vector$1")),
    // LinkedList inherits iterator from AbstractSequentialList, which calls listIterator(0)
    ("java/util/AbstractSequentialList", "iterator", "()Ljava/util/Iterator;", Some("java/util/LinkedList"), "java/util/Iterator", Some("java/util/LinkedList$ListItr")),
    // the unmodifiable list of a random access list is an UnmodifiableRandomAccessList, a subclass of UnmodifiableList
    ("java/util/Collections", "unmodifiableList", "(Ljava/util/List;)Ljava/util/List;", None, "java/util/List", Some("java/util/Collections$UnmodifiableList")),
    ("java/util/Arrays", "asList", "([Ljava/lang/Object;)Ljava/util/List;", None, "java/util/List", Some("java/util/Arrays$ArrayList")),
    ("java/util/Collections", "emptyList", "()Ljava/util/List;", None, "java/util/List", Some("java/util/Collections$EmptyList")),
    // the result must be a subtype of the expected type
    ("java/util/ArrayList", "iterator", "()Ljava/util/Iterator;", Some("java/util/ArrayList"), "java/util/Map$Entry", None))

  for (cls, name, desc, receiver, result, expected) <- cases do
    test(s"$cls.$name$desc on ${receiver.getOrElse("no receiver")} returns ${expected.getOrElse("an unknown class")}"):
      assert(returned(cls, name, desc, receiver, result) == expected)

  // the results of library methods without a model (AbstractInterpreter.allocatedResult): the class of the allocated
  // object (with exact receivers), the parameters that may be returned (-1 the receiver), and whether null may be
  // returned
  private def strict(cls: String, name: String, desc: String, receiver: Option[String], result: String): Option[LibraryAllocations.Returned] =
    val mth = project.classFile(ClassType(cls)).flatMap(_.findMethod(name, MethodDescriptor(desc))).getOrElse(fail(s"no method $cls.$name$desc"))
    LibraryAllocations.strict(project).returnedObject(mth, receiver.map(ClassType(_)), true, ClassType(result))

  private def returns(cls: String, params: Set[Int] = Set(), nullable: Boolean = false) =
    Some(LibraryAllocations.Returned(Some(ClassType(cls)), params, nullable))

  private val strictCases = Seq(
    ("java/awt/geom/Rectangle2D$Double", "createIntersection", "(Ljava/awt/geom/Rectangle2D;)Ljava/awt/geom/Rectangle2D;",
      Some("java/awt/geom/Rectangle2D$Double"), "java/awt/geom/Rectangle2D", returns("java/awt/geom/Rectangle2D$Double")),
    ("java/awt/geom/AffineTransform", "createTransformedShape", "(Ljava/awt/Shape;)Ljava/awt/Shape;",
      Some("java/awt/geom/AffineTransform"), "java/awt/Shape", returns("java/awt/geom/Path2D$Double", nullable = true)),
    // transform returns its second argument, or a clone of the first if it is null (a Point2D or a subclass; the
    // arguments may be null)
    ("java/awt/geom/AffineTransform", "transform", "(Ljava/awt/geom/Point2D;Ljava/awt/geom/Point2D;)Ljava/awt/geom/Point2D;",
      Some("java/awt/geom/AffineTransform"), "java/awt/geom/Point2D", returns("java/awt/geom/Point2D", Set(1), nullable = true)),
    // Container.add returns its argument
    ("java/awt/Container", "add", "(Ljava/awt/Component;)Ljava/awt/Component;",
      Some("java/awt/Container"), "java/awt/Component", Some(LibraryAllocations.Returned(None, Set(0), false))),
    // append returns the receiver
    ("java/io/PrintWriter", "append", "(Ljava/lang/CharSequence;)Ljava/io/PrintWriter;",
      Some("java/io/PrintWriter"), "java/io/PrintWriter", Some(LibraryAllocations.Returned(None, Set(-1), false))))

  for (cls, name, desc, receiver, result, expected) <- strictCases do
    test(s"the result of $cls.$name$desc on ${receiver.getOrElse("no receiver")} is ${expected.getOrElse("unknown")}"):
      val actual = strict(cls, name, desc, receiver, result)
      assert(actual == expected)
