package sturdy.language.bytecode

import org.scalatest.funsuite.AnyFunSuite

// Locates the cause of unsound results of the constant analysis on OpenJDK tests: for each selected run (the
// environment variable OPENJDK_TESTS, see OpenJdkTestSet), the analysis records the abstract states of the
// instructions of the test (RecordingAnalysis), then the concrete interpreter runs the test and checks every
// instruction it executes against them (CheckingInterpreter). The first violations show where the analysis lost the
// concrete execution: typically, an instruction after a library call that the analysis considers to always throw,
// or a handler of an exception that it considers to be never thrown.
//   OPENJDK_TESTS=<file> sbt "sturdy_jvm_bytecode/testOnly sturdy.language.bytecode.OpenJdk25SoundnessCheck"
abstract class OpenJdkSoundnessCheck(set: OpenJdkTestSet) extends AnyFunSuite:
  import set.*

  if selection.isEmpty then
    test("selection"):
      cancel("select the runs to check with OPENJDK_TESTS")
  else for run <- runs do
    test(run.id):
      val proj = project(run)
      val main = mainMethod(proj, run).getOrElse(cancel(s"no main method in ${run.mainClass}"))
      NjrTests.runAnalysis(proj, main, args = run.args) match
        case NjrTests.AnalysisResult.Completed(analysis, outcome, millis, rounds) =>
          info(s"analysis: $millis ms, $rounds rounds, returns: ${outcome.returned.isDefined}, throws: ${outcome.thrown.mkString(", ").take(500)}")
          // OPENJDK_STATES=<name>: the recorded states of the methods of the test with that name
          for name <- sys.env.get("OPENJDK_STATES") do
            analysis.states.forEach: (m, pcs) =>
              if m.name == name then
                for (pc, st) <- pcs.toSeq.sortBy(_._1) do
                  info(s"state ${m.classFile.thisType.toJava}.${m.name} pc=$pc ${m.body.get.instructions(pc)}: stack ${st.stack.mkString(" | ").take(1500)}")
          val interp = CheckingInterpreter(proj, analysis)
          val concrete = NjrTests.withTimeout(runConcreteIn(run, proj, interp))
          info(s"concrete: $concrete")
          // the violations outside of callbacks first: they show where the analysis lost the execution of the test
          val (direct, callbacks) = interp.violations.valuesIterator.toSeq.partition(!_._1.underCallback)
          val shown = direct.take(12) ++ callbacks.take(6)
          for (v, n) <- shown do
            info(s"${v.kindLabel} ${v.method} pc=${v.pc} ${v.instruction} (x$n)${if v.underCallback then " [callback]" else ""}: ${v.detail.take(1200)}")
          if shown.nonEmpty then fail(s"${interp.violations.size} violations")
        case r =>
          // the stack trace of a crash of the analysis
          if r.label == "error" then
            try sturdy.language.bytecode.analyses.AbstractInterpreter.analyze(proj): interp =>
              given sturdy.language.bytecode.abstractions.Site = sturdy.language.bytecode.abstractions.Site.External
              interp.stack.push(interp.createArray(sturdy.language.bytecode.analyses.AbstractInterpreter.Value.Int32(sturdy.language.bytecode.analyses.AbstractInterpreter.topI32), org.opalj.br.ClassType.String))
              try interp.invokeExternal(main) catch case sturdy.effect.except.AbstractSturdyException => ()
            catch case e: Throwable =>
              info(s"crash: $e\n${e.getStackTrace.take(40).mkString("\n")}")
          cancel(s"analysis: ${r.label} $r".take(500))

class OpenJdk25SoundnessCheck extends OpenJdkSoundnessCheck(OpenJdk25Tests)
class OpenJdk21SoundnessCheck extends OpenJdkSoundnessCheck(OpenJdkTests)
