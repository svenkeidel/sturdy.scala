package sturdy.language.bytecode.programs;

// methods without parameters whose results are checked against the constant analysis
public class AnalysisTargets {
    interface Shape { int area(); }
    static class Square implements Shape {
        final int side;
        Square(int side) { this.side = side; }
        public int area() { return side * side; }
    }
    static class Unit implements Shape { public int area() { return 1; } }

    static int counter = 42;

    static int add(int a, int b) { return a + b; }
    static int fact(int n) { return n <= 1 ? 1 : n * fact(n - 1); }
    static void thrower() { throw new IllegalArgumentException("thrown"); }
    static int unknownInt() { int x = 0; for (int i = 0; i < 3; i++) x += i; return x; }

    public static int constantArith() { int x = 3; int y = x * 7 + 1; return y - 2; }
    public static long longArith() { long a = 1L << 40; return a / 1024 + 3; }
    public static double doubleArith() { double d = 1.5; return d * 4 - 0.5; }
    public static int loopSum() { int sum = 0; for (int i = 0; i < 10; i++) sum += i; return sum; }
    public static int loopInvariant() { int c = 5; for (int i = 0; i < 10; i++) c = 5; return c; }
    public static int callChain() { return add(2, 3) * add(1, 1); }
    public static int recursion() { return fact(5); }
    public static int staticField() { counter = counter + 1; return counter; }
    public static int virtualCall() { Shape s = new Square(3); return s.area(); }
    public static int virtualCallConst() { Shape s = new Unit(); return s.area() + 1; }
    public static int polymorphicCall() {
        Shape[] shapes = { new Unit(), new Square(2) };
        int total = 0;
        for (Shape s : shapes) total += s.area();
        return total;
    }
    public static int exceptionCaught() {
        try { throw new IllegalStateException(); } catch (IllegalStateException e) { return 1; }
    }
    public static int exceptionFromCallee() {
        try { thrower(); return 0; } catch (RuntimeException e) { return 7; }
    }
    public static int divByZeroCaught() {
        int z = 0;
        try { return 10 / z; } catch (ArithmeticException e) { return -1; }
    }
    public static int maybeDivByZero() {
        int z = unknownInt() - 3;
        int r;
        try { r = 10 / z; } catch (ArithmeticException e) { r = -1; }
        return r + 1;
    }
    public static int npeCaught() {
        Shape s = null;
        try { return s.area(); } catch (NullPointerException e) { return 3; }
    }
    public static int arrayLength() { return new int[5].length; }
    public static int arrayStoreLoad() { int[] a = new int[3]; a[2] = 7; return a[2]; }
    public static int arrayIndexCaught() {
        int[] a = new int[2];
        try { a[5] = 1; return 0; } catch (ArrayIndexOutOfBoundsException e) { return 4; }
    }
    public static int multiArray() { int[][] m = new int[2][3]; m[1][2] = 5; return m.length + m[1].length; }
    public static int nullCheck() { Object o = null; return o == null ? 1 : 0; }
    public static int instanceofCheck() { Object o = new Square(1); return o instanceof Shape ? 1 : 0; }
    public static int finallyBlock() { int x; try { x = 1; } finally { x = 11; } return x; }
    public static int switchConst() {
        int k = 3;
        switch (k) { case 1: return 10; case 3: return 30; default: return 0; }
    }
    public static int libraryCall() { return "hello".length() + Math.max(1, 2); }
    public static int stringBuilder() { return new StringBuilder("ab").append("cd").length(); }
    public static int objectField() { Square s = new Square(4); return s.side; }
    // the concrete execution takes the branch, the abstract one has to consider both
    public static int branchTaken() { int x = unknownInt(); int y = 0; if (x != 3) { y = 1; } return y; }
    public static int branchNotTaken() { int x = unknownInt(); int y = 0; if (x == 3) { y = 1; } return y; }
    public static int ifElse() { int x = unknownInt(); int y; if (x == 3) { y = 10; } else { y = 20; } return y + 1; }
    // mutually recursive methods whose in-states differ (the skip flag), as in javacc's TemplateBuilder.process and
    // processIf: the return is reachable only through the code after the recursive call of process in processIf
    private static String[] templateLines;
    private static int templatePos;
    private static boolean templateIfDone;
    private static String peekTemplateLine() { return templatePos < templateLines.length ? templateLines[templatePos] : null; }
    private static String getTemplateLine() { String l = peekTemplateLine(); templatePos++; return l; }
    private static void processTemplate(boolean skip) {
        while (peekTemplateLine() != null) {
            String line = peekTemplateLine();
            if (line.startsWith("#if")) processTemplateIf(skip);
            else if (line.startsWith("#")) return;
            else getTemplateLine();
        }
    }
    private static void processTemplateIf(boolean skip) {
        String line = getTemplateLine();
        boolean cond = line.length() > 3;
        processTemplate(skip || !cond);
        if (peekTemplateLine() != null && peekTemplateLine().startsWith("#else")) {
            getTemplateLine();
            processTemplate(skip || cond);
        }
        if (peekTemplateLine() != null && peekTemplateLine().startsWith("#fi")) getTemplateLine();
        templateIfDone = true;
    }
    public static int mutualRecursionTemplate() {
        templateLines = new String[] { "a", "#if x", "b", "#if", "c", "#else", "d", "#fi", "#fi", "e" };
        templatePos = 0;
        templateIfDone = false;
        processTemplate(false);
        if (!templateIfDone) throw new IllegalStateException();
        return templatePos;
    }
    public static int ifElseFlipped() { int x = unknownInt(); int y; if (x != 3) { y = 10; } else { y = 20; } return y + 1; }
    public static int loopBreak() {
        int r = -1;
        for (int i = 0; i < unknownInt() + 5; i++) { if (i == 4) { r = i; break; } }
        return r;
    }
    public static int tableSwitchUnknown() {
        switch (unknownInt()) { case 1: return 10; case 2: return 20; case 3: return 30; case 4: return 40; default: return 0; }
    }
    public static int lookupSwitchUnknown() {
        switch (unknownInt() * 100) { case 100: return 1; case 300: return 3; case 7000: return 7; default: return -1; }
    }
    public static boolean booleanLogic() { int a = 3, b = 4; return a < b && b < 5; }

    public static void main(String[] args) {
        System.out.println(constantArith());
        System.out.println(longArith());
        System.out.println(doubleArith());
        System.out.println(loopSum());
        System.out.println(loopInvariant());
        System.out.println(callChain());
        System.out.println(recursion());
        System.out.println(staticField());
        System.out.println(virtualCall());
        System.out.println(virtualCallConst());
        System.out.println(polymorphicCall());
        System.out.println(exceptionCaught());
        System.out.println(exceptionFromCallee());
        System.out.println(divByZeroCaught());
        System.out.println(maybeDivByZero());
        System.out.println(npeCaught());
        System.out.println(arrayLength());
        System.out.println(arrayStoreLoad());
        System.out.println(arrayIndexCaught());
        System.out.println(multiArray());
        System.out.println(nullCheck());
        System.out.println(instanceofCheck());
        System.out.println(finallyBlock());
        System.out.println(switchConst());
        System.out.println(libraryCall());
        System.out.println(stringBuilder());
        System.out.println(objectField());
        System.out.println(branchTaken());
        System.out.println(branchNotTaken());
        System.out.println(ifElse());
        System.out.println(ifElseFlipped());
        System.out.println(loopBreak());
        System.out.println(tableSwitchUnknown());
        System.out.println(lookupSwitchUnknown());
        System.out.println(booleanLogic());
        System.out.println(mutualRecursionTemplate());
    }
}
