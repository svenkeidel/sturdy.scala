import org.opalj.br.analyses.Project
import org.scalatest.funsuite.AnyFunSuite
import sturdy.language.bytecode.analyses.AbstractInterpreter
import sturdy.language.bytecode.concrete.ConcreteInterpreter

import java.nio.file.Paths

class FullProgramTest extends AnyFunSuite:
  test("full progam test"):
    val projectURI = this.getClass.getResource("/sturdy/language/bytecode/simpleAlgorithms").toURI
    val projectPath = Paths.get(projectURI).toString

    val pWithLibrary = Project(
      new java.io.File(projectPath), // path to the JAR files/directories containing the project
      org.opalj.bytecode.JavaBase
    )

    val mainMethods = pWithLibrary.allClassFiles.flatMap(elem => elem.findMethod("main")).filter(elem => !pWithLibrary.isLibraryType(elem.classFile.thisType))
    println(mainMethods)


    for(mth <- mainMethods.filter(meth => meth.classFile.thisType.simpleName == "QuickSort")){
      val interp = new ConcreteInterpreter.Instance(pWithLibrary, Map())
      val absInterp = new AbstractInterpreter.Instance(pWithLibrary, Map(), globalHeap = false)
      println("- - - - - - - - - - - - - - - - -")
      println("Executing Method: " ++ mth.name ++ " from " ++ mth.classFile.thisType.simpleName)
      // main expects a String[] argument
      interp.stack.push(interp.createArray(ConcreteInterpreter.Value.Int32(0), org.opalj.br.ClassType.String)(using sturdy.language.bytecode.abstractions.Site.External))
      println("Concrete Interpretation: " ++ interp.invokeExternal(mth).toString)
      absInterp.stack.push(absInterp.createArray(AbstractInterpreter.Value.Int32(AbstractInterpreter.topI32), org.opalj.br.ClassType.String)(using sturdy.language.bytecode.abstractions.Site.External))
      println("Abstract Interpretation: " ++ absInterp.invokeExternal(mth).toString)
      //println(interp.arrayValStore.entries.toSeq.sortBy(_._1))
      //println(interp.objFieldStore.entries)
    }
