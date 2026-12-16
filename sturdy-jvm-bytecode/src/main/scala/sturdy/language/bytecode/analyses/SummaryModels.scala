package sturdy.language.bytecode.analyses

import org.opalj.br.{ClassType, Method}
import org.opalj.br.analyses.Project
import sturdy.language.bytecode.abstractions.Site
import sturdy.language.bytecode.generic.MethodModels

import java.net.URL

// The summaries of library methods (LibrarySummaries) as models: the analysis chooses the semantics of a library method
// in one dispatch (AbstractInterpreter.Instance.invokeModel), which consults the instances of MethodModels in order,
// the summaries last. The models are written in two styles: the operations of the model interfaces (JDKModels,
// ReflectionModels, ...) compute on the abstract values, and the summaries describe a method declaratively (its
// exceptions under preconditions on the arguments, the methods of the program that it calls, the arrays that it
// writes), which suits the many methods that only throw exceptions and call back the program.
//
// A summarized method resolves to an operation whose key is the name of its rule (key, LibrarySummaries.summaryRule),
// so the listener of the models (MethodModels.listener) records the rules that the analysis applies, as it records the
// operations. The operation applies the summary on the arguments of the call (apply: the effects of a library call,
// then the exceptions, callbacks and the result of the summary, see AbstractInterpreter.Instance.librarySummary).
//
// The keys of the rules are not part of operationKeys: the rules are found by the methods that they summarize (the
// coverage test of the summaries, ModelCoverageTest, enumerates the methods of the JDK).
final class SummaryModels[V](project: Project[URL], isSubtype: (ClassType, ClassType) => Boolean,
                             apply: (Method, Seq[V]) => (Site, MethodModels.Fixed) ?=> V) extends MethodModels[V](project):
  protected def methodOps: Map[String, Op] = Map()

  override protected def resolve(mth: Method): Option[(String, Op)] =
    if !mth.isNative && !project.isLibraryType(mth.classFile.thisType) then None
    else LibrarySummaries.summaryRule(mth, isSubtype).map(rule => SummaryModels.key(rule) -> (args => Some(apply(mth, args))))

object SummaryModels:
  // the key of the rule of a summary among the keys of the models (MethodModels.key)
  def key(rule: String): String = s"summary $rule"
