import jdk.jfr.consumer.*;
import java.nio.file.*;
import java.util.*;

// Summarizes a JFR recording (settings=profile) of an analysis run: the GC events, the heap after GC, and the sampled
// allocation weight (jdk.ObjectAllocationSample) per class, per first non-library frame (the first frame outside of
// java.*, jdk.*, sun.* and scala.*), per (class, frame), and per directly allocating frame. See QualitasMemory.md.
//
//   java AllocReport.java <rec.jfr> [top=40]
//   java AllocReport.java <rec.jfr> <top> <frame> [depth=3]
//       the callers of the frames that contain <frame>: the next <depth> frames below it outside of the libraries and
//       of the generic join plumbing (sturdy.values, sturdy.data, sturdy.effect)
public class AllocReport {
  static boolean lib(String c) {
    return c.startsWith("java.") || c.startsWith("jdk.") || c.startsWith("sun.") || c.startsWith("scala.");
  }
  static String frame(RecordedFrame f) {
    return f.getMethod().getType().getName() + "." + f.getMethod().getName() + ":" + f.getLineNumber();
  }
  public static void main(String[] a) throws Exception {
    int top = a.length > 1 ? Integer.parseInt(a[1]) : 40;
    Map<String, Long> byClass = new HashMap<>(), bySite = new HashMap<>(), byPair = new HashMap<>(), byDirect = new HashMap<>();
    String callersOf = a.length > 2 ? a[2] : null; int depth = a.length > 3 ? Integer.parseInt(a[3]) : 3;
    Map<String, Long> byCaller = new HashMap<>(); long callerTotal = 0;
    long total = 0; int gcs = 0, young = 0, old = 0; double pause = 0;
    Map<String, Integer> causes = new TreeMap<>();
    long maxUsedAfter = 0; List<long[]> after = new ArrayList<>();
    try (RecordingFile rf = new RecordingFile(Path.of(a[0]))) {
      while (rf.hasMoreEvents()) {
        RecordedEvent e = rf.readEvent();
        String n = e.getEventType().getName();
        if (n.equals("jdk.ObjectAllocationSample")) {
          long w = e.getLong("weight"); total += w;
          String cls = e.getClass("objectClass").getName();
          byClass.merge(cls, w, Long::sum);
          RecordedStackTrace st = e.getStackTrace();
          String site = "?", direct = "?";
          if (st != null) {
            List<RecordedFrame> fs = st.getFrames();
            if (!fs.isEmpty()) direct = frame(fs.get(0));
            for (RecordedFrame f : fs) {
              if (!f.isJavaFrame()) continue;
              if (!lib(f.getMethod().getType().getName())) { site = frame(f); break; }
            }
          }
          bySite.merge(site, w, Long::sum);
          if (callersOf != null && st != null) {
            List<RecordedFrame> fs = st.getFrames(); int i = 0;
            while (i < fs.size() && !frame(fs.get(i)).contains(callersOf)) i++;
            if (i < fs.size()) {
              StringBuilder sb = new StringBuilder(); int k = 0;
              for (int j = i + 1; j < fs.size() && k < depth; j++) {
                String t = fs.get(j).getMethod().getType().getName();
                if (lib(t) || t.startsWith("sturdy.values.") || t.startsWith("sturdy.data.") || t.startsWith("sturdy.effect.") || t.contains("CombineValue") || t.contains("combineRef")) continue;
                sb.append(k == 0 ? "" : " <- ").append(frame(fs.get(j)).replaceAll("^sturdy\\.", "")); k++;
              }
              byCaller.merge(sb.toString(), w, Long::sum); callerTotal += w;
            }
          }
          byDirect.merge(direct, w, Long::sum);
          byPair.merge(cls + "  <-  " + site, w, Long::sum);
        } else if (n.equals("jdk.GarbageCollection")) {
          gcs++; pause += e.getDuration("sumOfPauses").toNanos() / 1e6;
          causes.merge(e.getString("name") + " / " + e.getString("cause"), 1, Integer::sum);
        } else if (n.equals("jdk.GCHeapSummary") && e.getString("when").equals("After GC")) {
          long u = e.getLong("heapUsed"); maxUsedAfter = Math.max(maxUsedAfter, u);
          after.add(new long[]{e.getStartTime().toEpochMilli(), u});
        }
      }
    }
    System.out.printf("sampled allocation weight: %.2f GB%n", total / 1e9);
    System.out.printf("GCs: %d, sum of pauses %.0f ms, max heap used after GC %.0f MB%n", gcs, pause, maxUsedAfter / 1e6);
    causes.forEach((k, v) -> System.out.println("  " + v + " x " + k));
    if (!after.isEmpty()) {
      long t0 = after.get(0)[0]; StringBuilder sb = new StringBuilder("heap after GC (s:MB):");
      int step = Math.max(1, after.size() / 25);
      for (int i = 0; i < after.size(); i += step) sb.append(String.format(" %d:%d", (after.get(i)[0] - t0) / 1000, after.get(i)[1] / 1000000));
      System.out.println(sb);
    }
    if (callersOf != null) { print("CALLERS OF " + callersOf + " (share of all allocation; total " + String.format("%.1f%%", 100.0*callerTotal/total) + ")", byCaller, total, top); return; }
    print("BY CLASS", byClass, total, top);
    print("BY FIRST STURDY/APP FRAME", bySite, total, top);
    print("BY (CLASS, FIRST STURDY FRAME)", byPair, total, top);
    print("BY DIRECT ALLOCATING FRAME", byDirect, total, top);
  }
  static void print(String h, Map<String, Long> m, long total, int top) {
    System.out.println("\n== " + h);
    m.entrySet().stream().sorted((x, y) -> Long.compare(y.getValue(), x.getValue())).limit(top)
      .forEach(e -> System.out.printf("%5.1f%%  %8.2f GB  %s%n", 100.0 * e.getValue() / total, e.getValue() / 1e9, e.getKey()));
  }
}
