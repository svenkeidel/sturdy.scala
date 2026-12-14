import jdk.jfr.consumer.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

// Classifies the sampled allocation weight of a JFR recording (jdk.ObjectAllocationSample) of an analysis run by the
// first non-library frame of each sample, into the categories of QualitasMemory.md (the first matching pattern wins).
//
//   java Categories.java <rec.jfr>
public class Categories {
  static final String[][] CATS = {
    {"Reference join: Set union of objects (combineRef)", "combineRef\\.apply"},
    {"Reference join: normalizeArrays / mergeComputedStrings", "normalizeArrays|mergeComputedStrings|AbstractReference\\.<init>|AbstractReference\\$\\.apply|isComputedString|computedPattern"},
    {"String model (stringEquals, literal, stringPattern, ...)", "stringEquals|AbstractInterpreter\\$\\.literal|stringPattern|StringPattern|AbstractJDKModels\\.\\$anonfun\\$74|objectSite"},
    {"ReadTracker + replayed global tables", "ReadTracker|GlobalTable|DecidableSymbolTable\\.set"},
    {"Except map joins (JoinedExcept / JoinMap)", "JoinMap|JoinedExcept|ExceptionState|Exceptions\\$"},
    {"Computation joiners + effect-list states", "ComputationJoiner|EffectListJoiner|makeComputationJoiner|EffectListState|EffectList\\.|EffectStack|OperandStackJoiner|CallFrameJoiner|TrySturdy|MaybeChanged|CombineUnit"},
    {"Locals / operand stack joins", "CombineEquiArraySeq|JoinableDecidableCallFrame|JoinableDecidableOperandStack|DecidableOperandStack"},
    {"Store (SharedMap, AStore*)", "SharedMap|AStore|PowersetAddr"},
    {"Fixpoint stack (StackedStates, in-state widening)", "StackedStates|InStateWidening|fix\\.iter|Fixpoint|Profiler"},
    {"Call graph logging", "callgraph\\.|Jcg"},
    {"OPAL (class loading, project)", "^org\\.opalj"},
  };
  static boolean lib(String c) { return c.startsWith("java.") || c.startsWith("jdk.") || c.startsWith("sun.") || c.startsWith("scala."); }
  public static void main(String[] a) throws Exception {
    Pattern[] ps = new Pattern[CATS.length];
    for (int i = 0; i < CATS.length; i++) ps[i] = Pattern.compile(CATS[i][1]);
    long[] w = new long[CATS.length + 1]; long total = 0;
    Map<String, Long> other = new HashMap<>();
    try (RecordingFile rf = new RecordingFile(Path.of(a[0]))) {
      while (rf.hasMoreEvents()) {
        RecordedEvent e = rf.readEvent();
        if (!e.getEventType().getName().equals("jdk.ObjectAllocationSample")) continue;
        long x = e.getLong("weight"); total += x;
        String site = "?";
        RecordedStackTrace st = e.getStackTrace();
        if (st != null) for (RecordedFrame f : st.getFrames()) {
          if (!f.isJavaFrame()) continue;
          String t = f.getMethod().getType().getName();
          if (!lib(t)) { site = t + "." + f.getMethod().getName(); break; }
        }
        int c = CATS.length;
        for (int i = 0; i < CATS.length; i++) if (ps[i].matcher(site).find()) { c = i; break; }
        w[c] += x;
        if (c == CATS.length) other.merge(site, x, Long::sum);
      }
    }
    System.out.printf("total sampled allocation: %.1f GB%n", total / 1e9);
    for (int i = 0; i <= CATS.length; i++)
      System.out.printf("%5.1f%%  %7.1f GB  %s%n", 100.0 * w[i] / total, w[i] / 1e9, i < CATS.length ? CATS[i][0] : "other");
    final long tot = total;
    other.entrySet().stream().sorted((x, y) -> Long.compare(y.getValue(), x.getValue())).limit(8)
      .forEach(e -> System.out.printf("        other: %5.1f%%  %s%n", 100.0 * e.getValue() / tot, e.getKey()));
  }
}
