package sturdy.language.bytecode.generic

import org.opalj.br.*
import org.opalj.br.analyses.Project
import sturdy.language.bytecode.abstractions.Site

import java.net.URL
import scala.collection.mutable

// The shared dispatch of the interfaces of the models of JDK methods (JDKModels, ReflectionModels, UnsafeModels and
// VarHandleModels): an interface declares one operation for each JDK method that it covers, and maps the methods to
// their operations. The concrete interpreter and the analyses implement the operations; the dispatch from a method to
// its operation is the same for all of them. The interfaces cover disjoint sets of methods, so each JDK method has
// at most one operation, and an interpreter consults its instances of the interfaces in any order.
abstract class MethodModels[V](modelProject: Project[URL]):
  import MethodModels.Fixed

  // the model of the method on the arguments (the receiver first), None if the method has its own semantics
  def invoke(mth: Method, args: Seq[V])(using Site, Fixed): Option[V] =
    resolved.getOrElseUpdate(mth, resolve(mth)) match
      case Some((key, op)) =>
        MethodModels.listener.get().foreach(_(key))
        op(args)
      case None => None

  protected type Op = Seq[V] => (Site, Fixed) ?=> Option[V]

  private val resolved = mutable.HashMap[Method, Option[(String, Op)]]()

  // the operations of the methods of the JDK, by their declaring class, name and descriptor (MethodModels.key)
  protected def methodOps: Map[String, Op]

  // the operation of the method and its key (see operationKeys)
  protected def resolve(mth: Method): Option[(String, Op)] =
    val key = MethodModels.key(mth)
    methodOps.get(key).map(key -> _)

  // the keys (MethodModels.key) of the methods that the interface maps to operations by their declaring class
  def modeledMethods: Set[String] = methodOps.keySet

  // the keys of all operations of the interface: the keys of the modeled methods, and the keys of the operations
  // that the interface maps to by the type of the receiver (the declaring class of the family, the name and the
  // descriptor). The coverage test of the models (ModelCoverageTest) checks that the tests apply each operation.
  def operationKeys: Set[String] = modeledMethods

  protected def isLibrarySubtype(sub: ClassType, sup: ClassType): Boolean = modelProject.classHierarchy.isSubtypeOf(sub, sup)

  protected def op(key: String)(f: Op): (String, Op) = key -> f
  protected def op(name: String, desc: String)(f: Op): ((String, String), Op) = (name, desc) -> f

object MethodModels:
  type Fixed = FixIn => FixOut

  // records the keys (operationKeys) of the operations that the interpreters in this thread (and the threads that it
  // starts) apply, for the coverage test of the models (ModelCoverageTest)
  val listener: InheritableThreadLocal[Option[String => Unit]] = new InheritableThreadLocal[Option[String => Unit]]:
    override def initialValue(): Option[String => Unit] = None

  def key(mth: Method): String = s"${mth.classFile.thisType.fqn}.${mth.name}${mth.descriptor.toJVMDescriptor}"

  // descriptors of frequent types
  val Obj = "Ljava/lang/Object;"
  val Str = "Ljava/lang/String;"
  val Cls = "Ljava/lang/Class;"

  // the primitive types with the suffixes of the names of the methods that access them (getInt, putInt, ...)
  val accessorTypes: Seq[(String, BaseType)] = Seq(
    "Boolean" -> BooleanType, "Byte" -> ByteType, "Char" -> CharType, "Short" -> ShortType,
    "Int" -> IntegerType, "Long" -> LongType, "Float" -> FloatType, "Double" -> DoubleType)
