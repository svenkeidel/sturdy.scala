package sturdy.language.bytecode

import org.opalj.br.{ClassType, MethodDescriptor}
import org.scalatest.funsuite.AnyFunSuite
import sturdy.language.bytecode.RealPrograms.*
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.analyses.AbstractInterpreter.ObjectSensitivity

// The object-sensitive analysis (AbstractInterpreter.ObjectSensitivity): the results of the methods of
// ObjectSensitivityTargets with and without object sensitivity
class ObjectSensitivityTest extends AnyFunSuite:
  private def result(name: String, sensitivity: ObjectSensitivity): String =
    val m = project.classFile(ClassType(s"$packageName/ObjectSensitivityTargets")).get
      .findMethod(name, MethodDescriptor("()Ljava/lang/Object;")).get
    withLargeStack(AbstractInterpreter.analyze(project, objectSensitivity = sensitivity)(_.invokeExternal(m)).result.toString)

  private def classes(r: String): Set[String] = Set("A", "B").filter(c => r.contains(s"$$$c@"))

  test("the specification of the option"):
    assert(ObjectSensitivity.parse("") == ObjectSensitivity.none)
    assert(ObjectSensitivity.parse("1") == ObjectSensitivity(1, 0))
    assert(ObjectSensitivity.parse("2") == ObjectSensitivity(2, 1))
    assert(ObjectSensitivity.parse("2,2") == ObjectSensitivity(2, 2))

  test("the context-insensitive analysis merges the invocations on different receivers"):
    assert(classes(result("identity", ObjectSensitivity.none)) == Set("A", "B"))
    assert(classes(result("wrapped", ObjectSensitivity.none)) == Set("A", "B"))

  test("1-object sensitivity distinguishes the invocations by the allocation sites of their receivers"):
    assert(classes(result("identity", ObjectSensitivity(1, 0))) == Set("A"))
    // the holders of both wrappers have the same allocation site
    assert(classes(result("wrapped", ObjectSensitivity(1, 0))) == Set("A", "B"))

  test("heap cloning distinguishes the objects that methods allocate in different contexts"):
    assert(classes(result("identity", ObjectSensitivity(2, 1))) == Set("A"))
    assert(classes(result("wrapped", ObjectSensitivity(2, 1))) == Set("A"))
