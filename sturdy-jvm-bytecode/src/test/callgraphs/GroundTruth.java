import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

// Extracts the call-site edges of a dynamic call graph (<project>-callgraph.json.gz, a calling-context tree of call
// sites) and inlines the frames of the JVM's method handle and lambda machinery: an edge whose caller is such an
// internal frame is attributed to the nearest call site in a non-internal method on the same calling context, and
// edges whose callee is internal are dropped. A call site from which a lambda is invoked therefore gets an edge
// directly to the body of the lambda (call site -> X$$Lambda.run -> body becomes call site -> body), and the same
// holds for method references and method handles (call site -> Invokers$Holder/LambdaForm$MH/DMH... -> target).
//
// The file is streamed twice (the trees are too large to load): first the tables callSites and methods, then the
// tree callTree. Output (TSV): caller, pc, callee, and for edges that pass through internal frames the kind of the
// frame that calls the callee (see kind).
//
// With a regular expression for the application classes (and a second output file), it also writes for every edge from
// a library method to an application method the nearest call site in an application method on the same calling
// context (the call site whose call into the library led to the callback; "-" if there is none). Default-package
// classes count as application classes.
//
// Usage: java GroundTruth.java <callgraph.json.gz> <out.tsv> [<application regex> <owners.tsv>]
public class GroundTruth {
    // internal frames of the JVM: lambda proxies, hidden classes of lambda forms, and the holders of the
    // pregenerated lambda forms and the signature-polymorphic methods of MethodHandle
    static boolean internalClass(String cls) {
        return cls.contains("$$Lambda")
            || cls.startsWith("java.lang.invoke.LambdaForm$")
            || cls.contains("$$StringConcat")
            || (cls.startsWith("java.lang.invoke.") && cls.endsWith("$Holder"))
            || cls.startsWith("java.lang.invoke.BoundMethodHandle$Species_");
    }

    static final Set<String> polymorphic = Set.of("invokeExact", "invoke", "invokeBasic", "linkToVirtual",
        "linkToStatic", "linkToSpecial", "linkToInterface", "linkToNative");

    static boolean internal(Meth m) {
        return internalClass(m.cls) || (m.cls.equals("java.lang.invoke.MethodHandle") && polymorphic.contains(m.name));
    }

    // the kind of an inlined edge, by the internal frame that calls the callee: "lambda" for a lambda proxy (the body
    // of the lambda or the target of the method reference), "handle" for the invoker of a direct method handle (the
    // target of a method handle, e.g., of reflection since JDK 18), "machinery" otherwise (e.g., the helpers of
    // lambda forms and of string concatenation)
    static String kind(Meth caller) {
        if (caller.cls.contains("$$Lambda")) return "lambda";
        if (caller.cls.startsWith("java.lang.invoke.LambdaForm$DMH")) return "handle";
        return "machinery";
    }

    static final List<String> RANK = List.of("lambda", "handle", "machinery");

    record Meth(String cls, String name, String text) {}
    record Site(String method, int pc) {}

    // ---------------------------------------------------------------------------------------------------------
    // a minimal streaming tokenizer for JSON

    static final class Lexer {
        final Reader in;
        int peeked = -2;
        Lexer(Reader in) { this.in = in; }
        int read() throws IOException {
            if (peeked != -2) { int c = peeked; peeked = -2; return c; }
            return in.read();
        }
        int peek() throws IOException { if (peeked == -2) peeked = in.read(); return peeked; }
        int next() throws IOException {
            int c;
            do { c = read(); } while (c == ' ' || c == '\n' || c == '\r' || c == '\t');
            return c;
        }
        String string() throws IOException {
            StringBuilder sb = new StringBuilder();
            while (true) {
                int c = read();
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    int e = read();
                    switch (e) {
                        case 'n' -> sb.append('\n');
                        case 't' -> sb.append('\t');
                        case 'u' -> { char[] h = new char[4]; for (int i = 0; i < 4; i++) h[i] = (char) read(); sb.append((char) Integer.parseInt(new String(h), 16)); }
                        default -> sb.append((char) e);
                    }
                } else if (c < 0) throw new EOFException();
                else sb.append((char) c);
            }
        }
        // reads any value; returns String, Long, List or Map
        Object value(boolean keep) throws IOException {
            int c = next();
            switch (c) {
                case '"': return string();
                case '{': {
                    Map<String, Object> m = keep ? new HashMap<>() : null;
                    int d = next();
                    if (d == '}') return m;
                    while (true) {
                        if (d != '"') throw new IOException("key expected: " + (char) d);
                        String k = string();
                        expect(':');
                        Object v = value(keep);
                        if (keep) m.put(k, v);
                        d = next();
                        if (d == '}') return m;
                        if (d != ',') throw new IOException("',' expected");
                        d = next();
                    }
                }
                case '[': {
                    List<Object> l = keep ? new ArrayList<>() : null;
                    if (peekNonWs() == ']') { next(); return l; }
                    while (true) {
                        Object v = value(keep);
                        if (keep) l.add(v);
                        int d = next();
                        if (d == ']') return l;
                        if (d != ',') throw new IOException("',' expected in array");
                    }
                }
                default: {
                    StringBuilder sb = new StringBuilder().append((char) c);
                    while (true) {
                        int p = peek();
                        if (p == ',' || p == '}' || p == ']' || p == ' ' || p == '\n' || p < 0) break;
                        sb.append((char) read());
                    }
                    String s = sb.toString();
                    if (s.equals("null") || s.equals("true") || s.equals("false")) return s;
                    return Long.parseLong(s);
                }
            }
        }
        int peekNonWs() throws IOException {
            int c;
            while ((c = peek()) == ' ' || c == '\n' || c == '\r' || c == '\t') read();
            return c;
        }
        void expect(int ch) throws IOException {
            int c = next();
            if (c != ch) throw new IOException("expected " + (char) ch + " got " + (char) c);
        }
    }

    static Reader open(String file) throws IOException {
        return new BufferedReader(new InputStreamReader(new GZIPInputStream(new FileInputStream(file), 1 << 16), "UTF-8"), 1 << 20);
    }

    static String javaType(String t) {
        int dims = 0;
        while (t.startsWith("[")) { dims++; t = t.substring(1); }
        String n = switch (t) {
            case "V" -> "void"; case "Z" -> "boolean"; case "B" -> "byte"; case "C" -> "char"; case "S" -> "short";
            case "I" -> "int"; case "J" -> "long"; case "F" -> "float"; case "D" -> "double";
            default -> t.substring(1, t.length() - 1).replace('/', '.');
        };
        return n + "[]".repeat(dims);
    }

    static Map<String, Meth> methods = new HashMap<>();
    static Map<String, Site> sites = new HashMap<>();

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws IOException {
        // pass 1: the tables
        try (Reader r = open(args[0])) {
            Lexer lx = new Lexer(r);
            lx.expect('{');
            while (true) {
                lx.expect('"');
                String key = lx.string();
                lx.expect(':');
                Object v = lx.value(!key.equals("callTree"));
                if (key.equals("methods")) {
                    for (var e : ((Map<String, Object>) v).entrySet()) {
                        Map<String, Object> m = (Map<String, Object>) e.getValue();
                        String cls = javaType((String) m.get("declaringClass"));
                        String name = (String) m.get("name");
                        StringJoiner ps = new StringJoiner(",");
                        for (Object p : (List<Object>) m.get("parameterTypes")) ps.add(javaType((String) p));
                        methods.put(e.getKey(), new Meth(cls, name, cls + ": " + javaType((String) m.get("returnType")) + " " + name + "(" + ps + ")"));
                    }
                } else if (key.equals("callSites")) {
                    for (var e : ((Map<String, Object>) v).entrySet()) {
                        Map<String, Object> s = (Map<String, Object>) e.getValue();
                        sites.put(e.getKey(), new Site((String) s.get("method"), ((Long) s.get("pc")).intValue()));
                    }
                }
                int c = lx.next();
                if (c == '}') break;
            }
        }
        // pass 2: the tree. stack of nodes: the call site of the node and the effective call site of the calls
        // into the method of the node (null for roots)
        Set<String> out = new HashSet<>();
        Set<String> owners = new HashSet<>();
        java.util.regex.Pattern appPattern = args.length > 3 ? java.util.regex.Pattern.compile(args[2]) : null;
        Map<String, Boolean> appCache = new HashMap<>();
        java.util.function.Predicate<Meth> app = m -> appCache.computeIfAbsent(m.cls(), c ->
            appPattern != null && (appPattern.matcher(c).matches() || (!c.contains(".") && !internalClass(c))));
        try (Reader r = open(args[0])) {
            Lexer lx = new Lexer(r);
            lx.expect('{');
            while (true) {
                lx.expect('"');
                String key = lx.string();
                lx.expect(':');
                if (!key.equals("callTree")) { lx.value(false); }
                else {
                    // {siteId, effective call site "caller\tpc" or null, nearest application call site or null}
                    ArrayDeque<String[]> stack = new ArrayDeque<>();
                    lx.expect('{');
                    int c = lx.next();
                    while (true) {
                        if (c == '"') {
                            String id = lx.string();
                            lx.expect(':');
                            lx.expect('{');
                            String[] parent = stack.peek();
                            String eff = null, anc = null;
                            Site q = sites.get(id);
                            if (parent != null && q != null) {
                                Site p = sites.get(parent[0]);
                                Meth mp = methods.get(p.method());
                                Meth mq = methods.get(q.method());
                                boolean inlined = internal(mp);
                                eff = inlined ? parent[1] : mp.text() + "\t" + p.pc();
                                anc = appPattern != null && app.test(mp) ? mp.text() + "\t" + p.pc() : parent[2];
                                if (eff != null && !internal(mq)) {
                                    String kind = inlined ? kind(mp) : "";
                                    out.add(eff + "\t" + mq.text() + "\t" + kind);
                                    // the owner of an edge from a library method into the application
                                    if (appPattern != null && app.test(mq) && !app.test(methods.get(sites.get(parent[0]).method()))
                                            && !(inlined && eff.equals(parent[2]))) {
                                        owners.add((parent[2] == null ? "-\t-" : parent[2]) + "\t" + eff + "\t" + mq.text() + "\t" + kind);
                                    }
                                }
                            }
                            stack.push(new String[]{id, eff, anc});
                            c = lx.next();
                            continue;
                        } else if (c == '}') {
                            if (stack.isEmpty()) break;
                            stack.pop();
                        } else if (c != ',') throw new IOException("unexpected " + (char) c);
                        c = lx.next();
                    }
                }
                int c = lx.next();
                if (c == '}') break;
            }
        }
        // an edge can be both direct and inlined: keep one line per edge, marking it inlined only if it is never direct
        // (and of the kind that ranks first: lambda, handle, machinery)
        Map<String, String> edges = new TreeMap<>();
        for (String l : out) {
            int i = l.lastIndexOf('\t');
            String e = l.substring(0, i), kind = l.substring(i + 1);
            edges.merge(e, kind, (a, b) -> a.isEmpty() || b.isEmpty() ? "" : RANK.indexOf(a) <= RANK.indexOf(b) ? a : b);
        }
        try (PrintWriter w = new PrintWriter(new BufferedWriter(new FileWriter(args[1])))) {
            for (var e : edges.entrySet()) w.println(e.getKey() + "\t" + e.getValue());
        }
        if (appPattern != null) {
            try (PrintWriter w = new PrintWriter(new BufferedWriter(new FileWriter(args[3])))) {
                for (String o : new TreeSet<>(owners)) w.println(o);
            }
        }
        System.err.println(args[0] + ": " + edges.size() + " edges, " + owners.size() + " owners");
    }
}
