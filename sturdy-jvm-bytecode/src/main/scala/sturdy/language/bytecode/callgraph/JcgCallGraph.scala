package sturdy.language.bytecode.callgraph

import org.opalj.br.{Method, Type}
import org.opalj.br.instructions.{INVOKEDYNAMIC, INVOKEINTERFACE, INVOKESPECIAL, INVOKESTATIC, INVOKEVIRTUAL, MethodInvocationInstruction}

import java.io.Writer

// The call graph of CallGraphAnalysis in the format of JCG (https://github.com/opalj/JCG): the CSV files
// ("caller|line|pc|call-type|declared-target|target|info") that JCG writes for its adapters and compares with the
// dynamic call graphs. The conversion follows JCG's adapter of OPAL (OpalJCGAdatper), because the analysis uses the
// class files of OPAL:
//  * the line of a call site is pc + 1 (the jars of the benchmarks are preprocessed such that line = pc + 1)
//  * the proxy classes that OPAL generates for invokedynamic (<class>$<method>(<descriptor>):<pc>$Lambda) are named
//    as the dynamic call graphs name the lambda classes of the JVM: <class>_<method>_<descriptor>_<pc>$$Lambda
//  * the edges from or to the methods into which OPAL rewrites string concatenation, the instantiation of the proxies
//    and the methods of records ($string_concat$, $newInstance$, $object_methods$) are dropped
// Additionally, the edges to abstract methods are dropped: the calls of interface methods on the views of library
// models resolve to the method of the interface (AbstractInterpreter.AbstractObjectOps.invokeMethod), which has no
// concrete target.
object JcgCallGraph:
  // a method in the notation of JCG ("pkg.Class: ret name(param,...)", empty for an unknown method)
  final case class JcgMethod(declaringClass: String, name: String, returnType: String, parameterTypes: Seq[String]):
    override def toString: String =
      if declaringClass.isEmpty then "" else s"$declaringClass: $returnType $name(${parameterTypes.mkString(",")})"

  object JcgMethod:
    val unknown: JcgMethod = JcgMethod("", "", "", Seq())

  // the call types of JCG (CallType)
  object CallType:
    val InvokeVirtual = "invokevirtual"
    val InvokeStatic = "invokestatic"
    val InvokeInterface = "invokeinterface"
    val InvokeSpecial = "invokespecial"
    val InvokeDynamic = "invokedynamic"
    val Unclassified = "unclassified"

  final case class JcgEdge(caller: JcgMethod, line: Int, pc: Int, callType: String, declaredTarget: JcgMethod, target: JcgMethod)

  private val specialMethods = Seq("$string_concat$", "$newInstance$", "$object_methods$")

  private def special(name: String): Boolean = specialMethods.exists(name.startsWith)

  def toJcg(edges: Iterable[CallGraphAnalysis.Edge]): Seq[JcgEdge] =
    edges.iterator.collect {
      case (caller, pc, callee) if !callee.isAbstract && !special(caller.name) && !special(callee.name) =>
        val (callType, declaredTarget) = callSite(caller, pc)
        JcgEdge(method(caller), pc + 1, pc, callType, declaredTarget, method(callee))
    }.toSeq.distinct

  // the call type and the declared target of the invocation instruction at pc in the method
  def callSite(caller: Method, pc: Int): (String, JcgMethod) =
    caller.body.flatMap(_.instructions.lift(pc)).flatMap(Option(_)) match
      case Some(INVOKEDYNAMIC(_, name, desc)) =>
        (CallType.InvokeDynamic, JcgMethod("<invokedynamic>", name, typeName(desc.returnType), desc.parameterTypes.map(typeName)))
      case Some(invoke @ MethodInvocationInstruction(dc, _, name, desc)) if !special(name) =>
        val callType = invoke match
          case _: INVOKESTATIC => CallType.InvokeStatic
          case _: INVOKEVIRTUAL => CallType.InvokeVirtual
          case _: INVOKEINTERFACE => CallType.InvokeInterface
          case _: INVOKESPECIAL => CallType.InvokeSpecial
          case _ => CallType.Unclassified
        (callType, JcgMethod(typeName(dc), name, typeName(desc.returnType), desc.parameterTypes.map(typeName)))
      case _ => (CallType.Unclassified, JcgMethod.unknown)

  def method(m: Method): JcgMethod =
    JcgMethod(typeName(m.classFile.thisType), m.name, typeName(m.returnType), m.parameterTypes.map(typeName))

  // the name of a type in the notation of Java, with JCG's names of lambda classes
  def typeName(tpe: Type): String = javaType(lambdaNamingConvention(tpe.toJVMTypeName))

  // Writes the edges in the CSV format of JCG (ReachableMethods.writeCsv), sorted by caller and call site.
  def writeCsv(edges: Seq[JcgEdge], writer: Writer): Unit =
    writer.write("caller|line|pc|call-type|declared-target|target|info\n")
    for e <- edges.sortBy(e => (e.caller.toString, e.line, e.pc, e.target.toString)) do
      writer.write(s"${e.caller}|${e.line}|${e.pc}|${e.callType}|${e.declaredTarget}|${e.target}|\n")

  // ---------------------------------------------------------------------------------------------------------------
  // the naming convention of lambda classes (JCG: OpalJCGAdatper.jvmTypeToLambdaNamingConvention and JVMType)

  private val LambdaName = """L(.+)[/$]([^/($]+)(\([^)]*\)[A-Z]*):(\d+)\$Lambda;""".r

  def lambdaNamingConvention(jvmType: String): String = jvmType match
    case LambdaName(className, methodName, signature, pc) =>
      val sig = fixPackageNames(signature.replace(':', ';').replace(']', '['))
      toLambdaNamingConvention(className, methodName, sig, pc.toInt)
    case _ => jvmType

  def toLambdaNamingConvention(className: String, methodName: String, methodSignature: String, pc: Int): String =
    val method = methodName.replace('<', '_').replace('>', '_')
    s"L${className}_${method}_${jvmMethodSignatureToClosureName(methodSignature)}_${pc}$$$$Lambda;"

  // OPAL's names of proxy classes contain the descriptor with '$' instead of '/': package parts are lowercase, the
  // first uppercase part is assumed to be the top-level class
  private def fixPackageNames(methodSignature: String): String =
    def fixObjectType(binaryName: String): String =
      val parts = binaryName.split("\\$", -1)
      val firstClassPart = parts.indexWhere(part => part.headOption.exists(Character.isUpperCase))
      if firstClassPart <= 0 then binaryName
      else
        val result = StringBuilder(binaryName.length)
        parts.indices.foreach: index =>
          if index > 0 then result.append(if index <= firstClassPart then '/' else '$')
          result.append(parts(index))
        result.toString
    val result = StringBuilder(methodSignature.length)
    var index = 0
    while index < methodSignature.length do
      if methodSignature.charAt(index) == 'L' then
        val end = methodSignature.indexOf(';', index)
        if end < 0 then throw IllegalArgumentException(s"Invalid JVM method signature: $methodSignature")
        result.append('L').append(fixObjectType(methodSignature.substring(index + 1, end))).append(';')
        index = end + 1
      else
        result.append(methodSignature.charAt(index))
        index += 1
    result.toString

  private def jvmTypeToClosureName(jvmType: String, prependToFirst: String = "", appendToFirst: String = ""): String =
    if jvmType.isEmpty then ""
    else if jvmType.startsWith("L") then
      val objectEnd = jvmType.indexOf(';')
      if objectEnd < 0 then throw IllegalArgumentException(s"Invalid JVM object type: $jvmType")
      val objectType = jvmType.substring(1, objectEnd).replace('/', '_').replace("$", "__")
      prependToFirst + objectType + appendToFirst + jvmTypeToClosureName(jvmType.substring(objectEnd + 1), "_")
    else if jvmType.startsWith("[") then
      jvmTypeToClosureName(jvmType.substring(1), prependToFirst, "_array")
    else
      val result = jvmType.charAt(0) match
        case 'B' => "byte"
        case 'C' => "char"
        case 'D' => "double"
        case 'F' => "float"
        case 'I' => "int"
        case 'J' => "long"
        case 'S' => "short"
        case 'V' => "void"
        case 'Z' => "boolean"
        case _ => throw IllegalArgumentException(s"Do not recognize JVM type: $jvmType")
      prependToFirst + result + appendToFirst + jvmTypeToClosureName(jvmType.substring(1), "_")

  private def jvmMethodSignatureToClosureName(methodSignature: String): String =
    val parameterEnd = methodSignature.indexOf(')')
    if parameterEnd < 0 then throw IllegalArgumentException(s"Invalid JVM method signature: $methodSignature")
    jvmTypeToClosureName(methodSignature.substring(parameterEnd + 1)) +
      jvmTypeToClosureName(methodSignature.substring(1, parameterEnd), "_")

  // a JVM type ("I", "[Ljava/lang/String;", "Ljava/lang/Object;") in the notation of Java ("int", "java.lang.String[]",
  // "java.lang.Object"), as ASM's Type.getClassName
  def javaType(jvmType: String): String =
    val dims = jvmType.takeWhile(_ == '[').length
    val t = jvmType.substring(dims)
    val name = t.charAt(0) match
      case 'V' => "void"
      case 'Z' => "boolean"
      case 'B' => "byte"
      case 'C' => "char"
      case 'S' => "short"
      case 'I' => "int"
      case 'J' => "long"
      case 'F' => "float"
      case 'D' => "double"
      case 'L' => t.substring(1, t.length - 1).replace('/', '.')
      case _ => t.replace('/', '.')
    name + "[]" * dims
