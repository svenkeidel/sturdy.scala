package sturdy.language.bytecode.analyses

import org.opalj.br.{BooleanType, ClassType, MethodDescriptor}

// The library methods of the JDK that are declared to return a String and never return null (from the source code of
// the JDK 21 class library). A library method without a model that is declared to return a String returns a string or
// null (AbstractInterpreter.Instance.libraryResultOf); for these methods, it returns a string.
//
// The methods are those of the named classes themselves: a call of a method of an unknown object only uses them if the
// class is final, since a subclass of the program may override the method and return null.
object LibraryResults:

  // the classes all of whose methods that return a String never return null (except the listed ones)
  private val allMethods: Map[String, Set[String]] = Map(
    "java/lang/String" -> Set(),
    "java/lang/AbstractStringBuilder" -> Set(),
    "java/lang/StringBuilder" -> Set(),
    "java/lang/StringBuffer" -> Set(),
    "java/lang/Integer" -> Set(),
    "java/lang/Long" -> Set(),
    "java/lang/Short" -> Set(),
    "java/lang/Byte" -> Set(),
    "java/lang/Double" -> Set(),
    "java/lang/Float" -> Set(),
    "java/lang/Boolean" -> Set(),
    // Character.getName returns null for unassigned code points
    "java/lang/Character" -> Set("getName"),
    "java/math/BigInteger" -> Set(),
    "java/math/BigDecimal" -> Set(),
    "java/util/UUID" -> Set(),
    "java/util/StringJoiner" -> Set(),
    "java/util/Arrays" -> Set(),
    "java/util/Base64$Encoder" -> Set())

  // the methods of the classes that never return null, by name
  private val methods: Map[String, Set[String]] = Map(
    "java/lang/Enum" -> Set("name", "toString"),
    "java/lang/Class" -> Set("getName", "toString", "getTypeName", "toGenericString", "getPackageName", "getSimpleName"),
    "java/lang/Throwable" -> Set("toString"),
    "java/lang/StackTraceElement" -> Set("toString"),
    "java/lang/Thread" -> Set("getName", "toString"),
    "java/lang/System" -> Set("lineSeparator"),
    "java/util/Objects" -> Set("toIdentityString"),
    "java/util/AbstractCollection" -> Set("toString"),
    "java/util/AbstractMap" -> Set("toString"),
    "java/util/Date" -> Set("toString"),
    "java/util/regex/Pattern" -> Set("pattern", "toString", "quote"),
    "java/util/regex/Matcher" -> Set("replaceAll", "replaceFirst", "quoteReplacement"),
    "java/io/File" -> Set("getName", "getPath", "getAbsolutePath", "getCanonicalPath", "toString"),
    "java/io/StringWriter" -> Set("toString"),
    "java/io/ByteArrayOutputStream" -> Set("toString"),
    "java/net/URL" -> Set("toString", "toExternalForm", "getProtocol"),
    "java/text/Format" -> Set("format"),
    "java/text/NumberFormat" -> Set("format"),
    "java/text/DecimalFormat" -> Set("format", "toPattern"),
    "java/text/DateFormat" -> Set("format"),
    "java/text/SimpleDateFormat" -> Set("format", "toPattern"),
    "java/text/MessageFormat" -> Set("format"))

  def neverNull(cls: ClassType, name: String, descriptor: MethodDescriptor): Boolean =
    descriptor.returnType == ClassType.String && (allMethods.get(cls.fqn) match
      case Some(except) => !except.contains(name)
      case None => methods.get(cls.fqn).exists(_.contains(name)) ||
        // Objects.toString(Object) returns "null" for null (toString(Object, String) returns the default)
        (cls.fqn == "java/util/Objects" && name == "toString" && descriptor.parametersCount == 1))

  // the classes of immutable values whose methods do not change the collections, maps and string builders that they
  // get (they only read them, e.g., String.join, String.contentEquals, Integer.equals): a call of one of their methods
  // without a model does not make the contents of its arguments unknown (AbstractJDKModels.makeUnknown)
  private val keepsArgumentClasses: Set[String] = Set(
    "java/lang/String", "java/lang/Integer", "java/lang/Long", "java/lang/Short", "java/lang/Byte", "java/lang/Double",
    "java/lang/Float", "java/lang/Boolean", "java/lang/Character", "java/math/BigInteger", "java/math/BigDecimal",
    "java/util/UUID",
    // the static helpers of Objects (equals, hashCode, toString, compare, requireNonNull) only call methods of their
    // arguments (the summaries of the callbacks are in LibrarySummaries)
    "java/util/Objects",
    // the immutable collections of Guava, whose factories (copyOf, of, sortedCopyOf) only read the collections that
    // they get (the builders are not immutable)
    "com/google/common/collect/ImmutableCollection", "com/google/common/collect/ImmutableList",
    "com/google/common/collect/ImmutableSet", "com/google/common/collect/ImmutableSortedSet",
    "com/google/common/collect/ImmutableMap", "com/google/common/collect/ImmutableSortedMap",
    "com/google/common/collect/ImmutableBiMap", "com/google/common/collect/ImmutableMultiset",
    "com/google/common/collect/ImmutableMultimap", "com/google/common/collect/ImmutableListMultimap",
    "com/google/common/collect/ImmutableSetMultimap", "com/google/common/collect/RegularImmutableList",
    "com/google/common/collect/RegularImmutableSet", "com/google/common/collect/RegularImmutableMap",
    "com/google/common/collect/SingletonImmutableList", "com/google/common/collect/SingletonImmutableSet")

  // single methods of other classes that only read their arguments
  private val keepsArgumentMethods: Map[String, Set[String]] = Map(
    "java/lang/System" -> Set("identityHashCode"),
    "java/lang/Enum" -> Set("compareTo", "equals", "hashCode", "name", "ordinal", "toString", "getDeclaringClass"),
    "java/util/BitSet" -> Set("equals", "hashCode", "intersects", "get", "cardinality", "length", "size", "isEmpty",
      "nextSetBit", "nextClearBit", "previousSetBit", "previousClearBit", "toString", "stream", "toByteArray", "toLongArray"),
    "java/util/Collections" -> Set("frequency", "disjoint", "shuffle", "reverse", "swap", "rotate", "sort", "max", "min",
      "binarySearch", "indexOfSubList", "lastIndexOfSubList"),
    // removals do not add elements
    "java/util/ArrayDeque" -> Set("removeFirstOccurrence", "removeLastOccurrence", "contains", "size", "isEmpty"),
    "java/util/TreeMap" -> Set("comparator"),
    "java/util/TreeSet" -> Set("comparator"))

  // the methods that the analysis assumes to only read their arguments when it calls them on an unknown receiver or a
  // view without a model, whichever class implements them: equals, Comparable.compareTo, Map.get and Map.containsKey.
  // An implementation of the program is analyzed as usual when the receiver is one of its objects; an unknown
  // implementation is assumed not to store its arguments in collections or fields (an unsound assumption that keeps
  // the contents of collections compared with or looked up in unknown objects).
  def readsArguments(cls: ClassType, name: String, descriptor: MethodDescriptor): Boolean =
    (name == "equals" && descriptor == MethodDescriptor(ClassType.Object, BooleanType)) ||
      (cls.fqn == "java/lang/Comparable" && name == "compareTo") ||
      (cls.fqn == "java/util/Map" && (name == "get" || name == "containsKey") && descriptor.parametersCount == 1) ||
      // the streams and spliterators of collections read their elements (a stream without a model is unknown, but
      // creating it does not change the collection)
      ((name == "stream" || name == "parallelStream" || name == "spliterator") && descriptor.parametersCount == 0)

  // the methods that do not write the arrays that they get (the single methods above; the classes above have methods
  // that do, e.g., String.getChars)
  def keepsArrayArguments(cls: ClassType, name: String): Boolean =
    keepsArgumentMethods.get(cls.fqn).exists(_.contains(name))

  def keepsArguments(cls: ClassType, name: String): Boolean =
    keepsArgumentClasses.contains(cls.fqn) || keepsArgumentMethods.get(cls.fqn).exists(_.contains(name))
