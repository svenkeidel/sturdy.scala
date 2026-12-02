package sturdy.language.bytecode.programs;

import java.util.function.IntBinaryOperator;
import java.util.function.IntUnaryOperator;

// Targets of the property-based soundness tests (InstructionSoundnessTest): every public static method exercises
// one JVM instruction (or a small group of instructions that javac only emits together) on its parameters. The tests
// generate concrete arguments and abstract arguments that describe them and check that the result of the constant
// analysis describes the result of the concrete interpreter. The comment before each method names the instructions
// it tests. Instructions that javac does not emit (e.g., swap and most forms of dup2) are tested by
// StackInstructionTargets (src/test/jasm).
//
// References cannot be passed as arguments. Methods that test instructions on references choose the reference with
// an int parameter `sel` instead: when the analysis does not know `sel`, it joins the references of all choices.
// Array lengths are taken modulo a small number and loop bounds are masked, so that the concrete interpreter stays
// fast for arbitrary arguments.
public class InstructionTargets {

    // ---------------------------------------------------------------------------------------------
    // helper classes

    public static class Box {
        int i; long l; float f; double d; byte b; char c; short s; boolean z; Object o;
        Box() {}
        Box(int i) { this.i = i; }
        private int privateGet() { return i; }
        int get() { return privateGet(); }
    }
    public static class SubBox extends Box {
        SubBox(int i) { super(i); }
    }

    public abstract static class Shape {
        abstract int area(int x);
        int scaled(int x) { return 2 * area(x); }
    }
    public static class Square extends Shape {
        int area(int x) { return x * x; }
    }
    public static class Rect extends Square {
        int area(int x) { return x * (x + 1); }
        // invokespecial of a method of the superclass
        int superArea(int x) { return super.area(x); }
    }

    public interface Op { int apply(int x); }
    public static class Inc implements Op { public int apply(int x) { return x + 1; } }
    public static class Twice implements Op { public int apply(int x) { return 2 * x; } }

    public static class CheckedException extends Exception {
        final int value;
        CheckedException(int value) { this.value = value; }
    }

    // a reference chosen by sel: null, an object allocated in the static initializer, a new Box or a new SubBox
    static final Object SHARED = new Box(42);
    static Object pick(int sel) {
        if (sel == 0) return null;
        if (sel == 1) return SHARED;
        if (sel == 2) return new SubBox(sel);
        return new Box(sel);
    }
    static Box box(int sel) { return sel == 0 ? null : new Box(); }

    static int add(int a, int b) { return a + b; }
    static long addLong(long a, long b) { return a + b; }
    static double mixed(long a, int b, double c, float d) { return a * 1000.0 + b * 100.0 + c * 10.0 + d; }
    static int fact(int n) { return n <= 1 ? 1 : n * fact(n - 1); }

    // throws an exception chosen by sel, or returns normally
    static void throwSel(int sel) throws CheckedException {
        if (sel == 0) throw new IllegalStateException();
        if (sel == 1) throw new IllegalArgumentException();
        if (sel == 2) throw new CheckedException(sel);
    }

    // ---------------------------------------------------------------------------------------------
    // constants

    // iconst_<i>, bipush, sipush, ldc (int)
    public static int intConstants(int sel) {
        if (sel == 0) return -1;
        if (sel == 1) return 0;
        if (sel == 2) return 1;
        if (sel == 3) return 5;
        if (sel == 4) return 100;
        if (sel == 5) return -1000;
        return 100000;
    }
    // lconst_<l>, ldc2_w (long)
    public static long longConstants(int sel) {
        if (sel == 0) return 0L;
        if (sel == 1) return 1L;
        return 1L << 40;
    }
    // fconst_<f>, ldc (float)
    public static float floatConstants(int sel) {
        if (sel == 0) return 0.0f;
        if (sel == 1) return 2.0f;
        if (sel == 2) return -0.0f;
        if (sel == 3) return Float.NaN;
        return 0.1f;
    }
    // dconst_<d>, ldc2_w (double)
    public static double doubleConstants(int sel) {
        if (sel == 0) return 1.0;
        if (sel == 1) return -0.0;
        if (sel == 2) return Double.NaN;
        if (sel == 3) return Double.NEGATIVE_INFINITY;
        return 0.1;
    }
    // aconst_null
    public static Object aconstNull() { return null; }
    // ldc (string)
    public static String ldcString() { return "constant"; }
    // ldc (string), if_acmpeq: string literals are interned
    public static boolean ldcStringIdentity(int sel) {
        String s = sel == 0 ? "a" : "b";
        return s == "a";
    }

    // ---------------------------------------------------------------------------------------------
    // local variables

    // iload, istore
    public static int localsInt(int a) { int b = a; int c = b; return c; }
    // lload, lstore
    public static long localsLong(long a) { long b = a; long c = b; return c; }
    // fload, fstore
    public static float localsFloat(float a) { float b = a; float c = b; return c; }
    // dload, dstore
    public static double localsDouble(double a) { double b = a; double c = b; return c; }
    // aload, astore
    public static Object localsRef(int sel) { Object a = pick(sel); Object b = a; return b; }
    // local variables of different types in the same slot
    public static int localsReuse(int a, long b) {
        int r;
        { long x = b; r = (int) x; }
        { int y = a; int z = y + r; r = z; }
        return r;
    }
    // iinc
    public static int iinc(int a) { a += 7; return a; }
    public static int iincNegative(int a) { a -= 128; return a; }
    // wide iinc
    public static int iincWide(int a) { a += 1000; return a; }
    // wide lload, wide lstore (more than 256 local variable slots)
    public static long wideLocals(int a) {
        long l0 = a;
        long l1 = l0 + 1;
        long l2 = l1 + 2;
        long l3 = l2 + 3;
        long l4 = l3 + 4;
        long l5 = l4 + 5;
        long l6 = l5 + 6;
        long l7 = l6 + 7;
        long l8 = l7 + 8;
        long l9 = l8 + 9;
        long l10 = l9 + 10;
        long l11 = l10 + 11;
        long l12 = l11 + 12;
        long l13 = l12 + 13;
        long l14 = l13 + 14;
        long l15 = l14 + 15;
        long l16 = l15 + 16;
        long l17 = l16 + 17;
        long l18 = l17 + 18;
        long l19 = l18 + 19;
        long l20 = l19 + 20;
        long l21 = l20 + 21;
        long l22 = l21 + 22;
        long l23 = l22 + 23;
        long l24 = l23 + 24;
        long l25 = l24 + 25;
        long l26 = l25 + 26;
        long l27 = l26 + 27;
        long l28 = l27 + 28;
        long l29 = l28 + 29;
        long l30 = l29 + 30;
        long l31 = l30 + 31;
        long l32 = l31 + 32;
        long l33 = l32 + 33;
        long l34 = l33 + 34;
        long l35 = l34 + 35;
        long l36 = l35 + 36;
        long l37 = l36 + 37;
        long l38 = l37 + 38;
        long l39 = l38 + 39;
        long l40 = l39 + 40;
        long l41 = l40 + 41;
        long l42 = l41 + 42;
        long l43 = l42 + 43;
        long l44 = l43 + 44;
        long l45 = l44 + 45;
        long l46 = l45 + 46;
        long l47 = l46 + 47;
        long l48 = l47 + 48;
        long l49 = l48 + 49;
        long l50 = l49 + 50;
        long l51 = l50 + 51;
        long l52 = l51 + 52;
        long l53 = l52 + 53;
        long l54 = l53 + 54;
        long l55 = l54 + 55;
        long l56 = l55 + 56;
        long l57 = l56 + 57;
        long l58 = l57 + 58;
        long l59 = l58 + 59;
        long l60 = l59 + 60;
        long l61 = l60 + 61;
        long l62 = l61 + 62;
        long l63 = l62 + 63;
        long l64 = l63 + 64;
        long l65 = l64 + 65;
        long l66 = l65 + 66;
        long l67 = l66 + 67;
        long l68 = l67 + 68;
        long l69 = l68 + 69;
        long l70 = l69 + 70;
        long l71 = l70 + 71;
        long l72 = l71 + 72;
        long l73 = l72 + 73;
        long l74 = l73 + 74;
        long l75 = l74 + 75;
        long l76 = l75 + 76;
        long l77 = l76 + 77;
        long l78 = l77 + 78;
        long l79 = l78 + 79;
        long l80 = l79 + 80;
        long l81 = l80 + 81;
        long l82 = l81 + 82;
        long l83 = l82 + 83;
        long l84 = l83 + 84;
        long l85 = l84 + 85;
        long l86 = l85 + 86;
        long l87 = l86 + 87;
        long l88 = l87 + 88;
        long l89 = l88 + 89;
        long l90 = l89 + 90;
        long l91 = l90 + 91;
        long l92 = l91 + 92;
        long l93 = l92 + 93;
        long l94 = l93 + 94;
        long l95 = l94 + 95;
        long l96 = l95 + 96;
        long l97 = l96 + 97;
        long l98 = l97 + 98;
        long l99 = l98 + 99;
        long l100 = l99 + 100;
        long l101 = l100 + 101;
        long l102 = l101 + 102;
        long l103 = l102 + 103;
        long l104 = l103 + 104;
        long l105 = l104 + 105;
        long l106 = l105 + 106;
        long l107 = l106 + 107;
        long l108 = l107 + 108;
        long l109 = l108 + 109;
        long l110 = l109 + 110;
        long l111 = l110 + 111;
        long l112 = l111 + 112;
        long l113 = l112 + 113;
        long l114 = l113 + 114;
        long l115 = l114 + 115;
        long l116 = l115 + 116;
        long l117 = l116 + 117;
        long l118 = l117 + 118;
        long l119 = l118 + 119;
        long l120 = l119 + 120;
        long l121 = l120 + 121;
        long l122 = l121 + 122;
        long l123 = l122 + 123;
        long l124 = l123 + 124;
        long l125 = l124 + 125;
        long l126 = l125 + 126;
        long l127 = l126 + 127;
        long l128 = l127 + 128;
        long l129 = l128 + 129;
        long l130 = l129 + 130;
        return l130 - l0;
    }

    // ---------------------------------------------------------------------------------------------
    // int arithmetic

    // iadd
    public static int iadd(int a, int b) { return a + b; }
    // isub
    public static int isub(int a, int b) { return a - b; }
    // imul
    public static int imul(int a, int b) { return a * b; }
    // idiv
    public static int idiv(int a, int b) { return a / b; }
    // irem
    public static int irem(int a, int b) { return a % b; }
    // ineg
    public static int ineg(int a) { return -a; }
    // ishl
    public static int ishl(int a, int b) { return a << b; }
    // ishr
    public static int ishr(int a, int b) { return a >> b; }
    // iushr
    public static int iushr(int a, int b) { return a >>> b; }
    // iand
    public static int iand(int a, int b) { return a & b; }
    // ior
    public static int ior(int a, int b) { return a | b; }
    // ixor
    public static int ixor(int a, int b) { return a ^ b; }

    // ---------------------------------------------------------------------------------------------
    // long arithmetic

    // ladd
    public static long ladd(long a, long b) { return a + b; }
    // lsub
    public static long lsub(long a, long b) { return a - b; }
    // lmul
    public static long lmul(long a, long b) { return a * b; }
    // ldiv
    public static long ldiv(long a, long b) { return a / b; }
    // lrem
    public static long lrem(long a, long b) { return a % b; }
    // lneg
    public static long lneg(long a) { return -a; }
    // lshl
    public static long lshl(long a, int b) { return a << b; }
    // lshr
    public static long lshr(long a, int b) { return a >> b; }
    // lushr
    public static long lushr(long a, int b) { return a >>> b; }
    // land
    public static long land(long a, long b) { return a & b; }
    // lor
    public static long lor(long a, long b) { return a | b; }
    // lxor
    public static long lxor(long a, long b) { return a ^ b; }

    // ---------------------------------------------------------------------------------------------
    // float arithmetic

    // fadd
    public static float fadd(float a, float b) { return a + b; }
    // fsub
    public static float fsub(float a, float b) { return a - b; }
    // fmul
    public static float fmul(float a, float b) { return a * b; }
    // fdiv
    public static float fdiv(float a, float b) { return a / b; }
    // frem
    public static float frem(float a, float b) { return a % b; }
    // fneg
    public static float fneg(float a) { return -a; }

    // ---------------------------------------------------------------------------------------------
    // double arithmetic

    // dadd
    public static double dadd(double a, double b) { return a + b; }
    // dsub
    public static double dsub(double a, double b) { return a - b; }
    // dmul
    public static double dmul(double a, double b) { return a * b; }
    // ddiv
    public static double ddiv(double a, double b) { return a / b; }
    // drem
    public static double drem(double a, double b) { return a % b; }
    // dneg
    public static double dneg(double a) { return -a; }

    // ---------------------------------------------------------------------------------------------
    // conversions

    // i2l
    public static long i2l(int a) { return a; }
    // i2f
    public static float i2f(int a) { return a; }
    // i2d
    public static double i2d(int a) { return a; }
    // l2i
    public static int l2i(long a) { return (int) a; }
    // l2f
    public static float l2f(long a) { return a; }
    // l2d
    public static double l2d(long a) { return a; }
    // f2i
    public static int f2i(float a) { return (int) a; }
    // f2l
    public static long f2l(float a) { return (long) a; }
    // f2d
    public static double f2d(float a) { return a; }
    // d2i
    public static int d2i(double a) { return (int) a; }
    // d2l
    public static long d2l(double a) { return (long) a; }
    // d2f
    public static float d2f(double a) { return (float) a; }
    // i2b
    public static byte i2b(int a) { return (byte) a; }
    // i2c
    public static char i2c(int a) { return (char) a; }
    // i2s
    public static short i2s(int a) { return (short) a; }

    // ---------------------------------------------------------------------------------------------
    // comparisons (the raw results of lcmp, fcmpl, ... are tested by StackInstructionTargets)

    // lcmp, ifge
    public static boolean lcmpLt(long a, long b) { return a < b; }
    // lcmp, ifne
    public static boolean lcmpEq(long a, long b) { return a == b; }
    // fcmpl, ifle
    public static boolean fcmplGt(float a, float b) { return a > b; }
    // fcmpg, ifge
    public static boolean fcmpgLt(float a, float b) { return a < b; }
    // fcmpl, ifne
    public static boolean fcmplEq(float a, float b) { return a == b; }
    // dcmpl, iflt
    public static boolean dcmplGe(double a, double b) { return a >= b; }
    // dcmpg, ifgt
    public static boolean dcmpgLe(double a, double b) { return a <= b; }
    // dcmpl, ifeq
    public static boolean dcmplNe(double a, double b) { return a != b; }

    // ---------------------------------------------------------------------------------------------
    // conditional branches (javac negates the condition: a == 0 compiles to ifne)

    // ifne
    public static int ifeq(int a) { return a == 0 ? 10 : 20; }
    // ifeq
    public static int ifne(int a) { return a != 0 ? 10 : 20; }
    // ifge
    public static int iflt(int a) { return a < 0 ? 10 : 20; }
    // iflt
    public static int ifge(int a) { return a >= 0 ? 10 : 20; }
    // ifle
    public static int ifgt(int a) { return a > 0 ? 10 : 20; }
    // ifgt
    public static int ifle(int a) { return a <= 0 ? 10 : 20; }
    // if_icmpne
    public static int ifIcmpeq(int a, int b) { return a == b ? 10 : 20; }
    // if_icmpeq
    public static int ifIcmpne(int a, int b) { return a != b ? 10 : 20; }
    // if_icmpge
    public static int ifIcmplt(int a, int b) { return a < b ? 10 : 20; }
    // if_icmplt
    public static int ifIcmpge(int a, int b) { return a >= b ? 10 : 20; }
    // if_icmple
    public static int ifIcmpgt(int a, int b) { return a > b ? 10 : 20; }
    // if_icmpgt
    public static int ifIcmple(int a, int b) { return a <= b ? 10 : 20; }
    // if_acmpne
    public static int ifAcmpeq(int sel1, int sel2) { return pick(sel1) == pick(sel2) ? 10 : 20; }
    // if_acmpeq
    public static int ifAcmpne(int sel1, int sel2) { return pick(sel1) != pick(sel2) ? 10 : 20; }
    // if_acmpne on the same object
    public static int ifAcmpSame(int sel) { Object o = pick(sel); Object p = o; return o == p ? 10 : 20; }
    // ifnonnull
    public static int ifnull(int sel) { return pick(sel) == null ? 10 : 20; }
    // ifnull
    public static int ifnonnull(int sel) { return pick(sel) != null ? 10 : 20; }
    // conditions on booleans (ifeq, ifne on 0/1)
    public static boolean booleanLogic(boolean a, boolean b) { return (a && !b) || (!a && b); }

    // ---------------------------------------------------------------------------------------------
    // loops (goto)

    // goto, if_icmpge
    public static int loopSum(int n) {
        int sum = 0;
        for (int i = 0; i < (n & 15); i++) sum += i;
        return sum;
    }
    // a loop whose result does not depend on the number of iterations
    public static int loopInvariant(int n, int v) {
        int x = v;
        for (int i = 0; i < (n & 15); i++) x = v;
        return x;
    }
    // nested loops
    public static long loopNested(int n, int m) {
        long sum = 0;
        for (int i = 0; i < (n & 7); i++)
            for (int j = 0; j < (m & 7); j++)
                sum += i * j + 1;
        return sum;
    }
    // a loop with a break and a continue
    public static int loopBreakContinue(int n, int stop) {
        int sum = 0;
        for (int i = 0; i < (n & 15); i++) {
            if (i == stop) break;
            if ((i & 1) == 0) continue;
            sum += i;
        }
        return sum;
    }
    // a do-while loop over doubles
    public static double loopDouble(double start, int n) {
        double x = start;
        int i = n & 7;
        do { x = x * 0.5 + 1.0; i--; } while (i > 0);
        return x;
    }

    // ---------------------------------------------------------------------------------------------
    // switch

    // tableswitch
    public static int tableswitch(int a) {
        switch (a) {
            case 0: return 10;
            case 1: return 11;
            case 2: return 12;
            case 3: return 13;
            default: return -1;
        }
    }
    // tableswitch with fall through
    public static int tableswitchFallThrough(int a) {
        int r = 0;
        switch (a) {
            case 1: r += 1;
            case 2: r += 2;
            case 3: r += 3; break;
            case 4: r += 4;
            default: r += 100;
        }
        return r;
    }
    // lookupswitch
    public static int lookupswitch(int a) {
        switch (a) {
            case -100: return 1;
            case 0: return 2;
            case 1000: return 3;
            case 1 << 20: return 4;
            case Integer.MIN_VALUE: return 5;
            default: return -1;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // static fields

    static int staticInt;
    static long staticLong;
    static float staticFloat;
    static double staticDouble;
    static byte staticByte;
    static char staticChar;
    static short staticShort;
    static boolean staticBoolean;
    static Object staticRef;
    // initialized by the static initializer (not a compile-time constant)
    static int initialized = add(20, 22);

    // putstatic, getstatic (int)
    public static int staticFieldInt(int v) { staticInt = v; return staticInt; }
    // putstatic, getstatic (long)
    public static long staticFieldLong(long v) { staticLong = v; return staticLong; }
    // putstatic, getstatic (float)
    public static float staticFieldFloat(float v) { staticFloat = v; return staticFloat; }
    // putstatic, getstatic (double)
    public static double staticFieldDouble(double v) { staticDouble = v; return staticDouble; }
    // putstatic, getstatic (byte)
    public static byte staticFieldByte(int v) { staticByte = (byte) v; return staticByte; }
    // putstatic, getstatic (char)
    public static char staticFieldChar(int v) { staticChar = (char) v; return staticChar; }
    // putstatic, getstatic (short)
    public static short staticFieldShort(int v) { staticShort = (short) v; return staticShort; }
    // putstatic, getstatic (boolean)
    public static boolean staticFieldBoolean(boolean v) { staticBoolean = v; return staticBoolean; }
    // putstatic, getstatic (reference)
    public static Object staticFieldRef(int sel) { staticRef = pick(sel); return staticRef; }
    // getstatic of a field written by the static initializer
    public static int staticFieldInitialized() { return initialized; }
    // getstatic of a field of an object allocated by the static initializer
    public static int staticFieldShared() { return ((Box) SHARED).i; }

    // ---------------------------------------------------------------------------------------------
    // instance fields (putfield, getfield; the object is null if sel == 0)

    public static int fieldInt(int sel, int v) { Box b = box(sel); b.i = v; return b.i; }
    public static long fieldLong(int sel, long v) { Box b = box(sel); b.l = v; return b.l; }
    public static float fieldFloat(int sel, float v) { Box b = box(sel); b.f = v; return b.f; }
    public static double fieldDouble(int sel, double v) { Box b = box(sel); b.d = v; return b.d; }
    public static byte fieldByte(int sel, int v) { Box b = box(sel); b.b = (byte) v; return b.b; }
    public static char fieldChar(int sel, int v) { Box b = box(sel); b.c = (char) v; return b.c; }
    public static short fieldShort(int sel, int v) { Box b = box(sel); b.s = (short) v; return b.s; }
    public static boolean fieldBoolean(int sel, boolean v) { Box b = box(sel); b.z = v; return b.z; }
    public static Object fieldRef(int sel, int sel2) { Box b = box(sel); b.o = pick(sel2); return b.o; }
    // getfield of the default value
    public static int fieldDefault(int sel) { Box b = new Box(); if (sel == 0) b.i = 5; return b.i; }
    public static double fieldDefaultDouble(int sel) { Box b = new Box(); if (sel == 0) b.d = 5.0; return b.d; }
    public static Object fieldDefaultRef(int sel) { Box b = new Box(); if (sel == 0) b.o = b; return b.o; }
    // a write through an alias
    public static int fieldAlias(int sel, int v) {
        Box a = new Box(1);
        Box b = sel == 0 ? a : new Box(2);
        b.i = v;
        return a.i;
    }
    // two objects allocated at the same site
    public static int fieldSameSite(int n, int v) {
        Box first = null, last = null;
        for (int i = 0; i <= (n & 3); i++) {
            last = new Box(i);
            if (first == null) first = last;
        }
        last.i = v;
        return first.i;
    }

    // ---------------------------------------------------------------------------------------------
    // arrays (newarray, anewarray, <t>aload, <t>astore, arraylength)

    // newarray int, iastore, iaload
    public static int arrayInt(int n, int i, int v) { int[] a = new int[n % 6]; a[i] = v; return a[i]; }
    // newarray long, lastore, laload
    public static long arrayLong(int n, int i, long v) { long[] a = new long[n % 6]; a[i] = v; return a[i]; }
    // newarray float, fastore, faload
    public static float arrayFloat(int n, int i, float v) { float[] a = new float[n % 6]; a[i] = v; return a[i]; }
    // newarray double, dastore, daload
    public static double arrayDouble(int n, int i, double v) { double[] a = new double[n % 6]; a[i] = v; return a[i]; }
    // newarray byte, bastore, baload
    public static byte arrayByte(int n, int i, int v) { byte[] a = new byte[n % 6]; a[i] = (byte) v; return a[i]; }
    // newarray boolean, bastore, baload
    public static boolean arrayBoolean(int n, int i, boolean v) { boolean[] a = new boolean[n % 6]; a[i] = v; return a[i]; }
    // newarray char, castore, caload
    public static char arrayChar(int n, int i, int v) { char[] a = new char[n % 6]; a[i] = (char) v; return a[i]; }
    // newarray short, sastore, saload
    public static short arrayShort(int n, int i, int v) { short[] a = new short[n % 6]; a[i] = (short) v; return a[i]; }
    // anewarray, aastore, aaload
    public static Object arrayRef(int n, int i, int sel) { Object[] a = new Object[n % 6]; a[i] = pick(sel); return a[i]; }
    // the default values of array elements
    public static int arrayDefault(int n, int i) { int[] a = new int[n % 6]; return a[i]; }
    public static Object arrayDefaultRef(int n, int i) { Box[] a = new Box[n % 6]; return a[i]; }
    // an element that is written, then read at another index
    public static int arrayOtherIndex(int i, int j, int v) { int[] a = new int[4]; a[i] = v; return a[j]; }
    // array initializer (dup, iastore)
    public static int arrayInitializer(int i) { int[] a = {3, 1, 4, 1, 5}; return a[i]; }
    // arraylength
    public static int arraylength(int sel, int n) { int[] a = sel == 0 ? null : new int[n % 6]; return a.length; }
    // iaload of null
    public static int arrayLoadNull(int sel, int i) { int[] a = sel == 0 ? null : new int[2]; return a[i]; }
    // iastore of null
    public static int arrayStoreNull(int sel, int i, int v) { int[] a = sel == 0 ? null : new int[2]; a[i] = v; return v; }
    // aastore of an object whose type is incompatible with the array (ArrayStoreException)
    public static int arrayStoreIncompatible(int sel, int sel2) {
        Object[] a = sel == 0 ? new String[1] : sel == 1 ? new SubBox[1] : new Box[1];
        a[0] = pick(sel2);
        return a.length;
    }
    // a write through an alias
    public static int arrayAlias(int sel, int v) {
        int[] a = new int[2];
        int[] b = sel == 0 ? a : new int[2];
        b[0] = v;
        return a[0];
    }
    // multianewarray
    public static int multianewarray(int n, int m, int i, int j, int v) {
        int[][] a = new int[n % 4][m % 4];
        a[i][j] = v;
        return a[i][j];
    }
    // multianewarray with three dimensions
    public static long multianewarray3(int n, int i, int j, int k) {
        long[][][] a = new long[n % 3][2][n % 3];
        a[i][j][k] = 7;
        return a[i][j][k] + a[i].length;
    }
    // anewarray of an array type, the elements are null
    public static int anewarrayOfArrays(int n, int i) { int[][] a = new int[n % 4][]; return a[i] == null ? 1 : 0; }
    // the array returned as a reference
    public static int[] arrayResult(int n) { return new int[n % 6]; }

    // ---------------------------------------------------------------------------------------------
    // objects and method invocations

    // new, dup, invokespecial (constructor)
    public static int newObject(int v) { return new Box(v).i; }
    // new returned as a reference
    public static Object newObjectResult(int sel) { return sel == 0 ? new Box() : new SubBox(sel); }
    // invokestatic
    public static int invokestatic(int a, int b) { return add(a, b); }
    // invokestatic with category 2 arguments
    public static double invokestaticMixed(long a, int b, double c, float d) { return mixed(a, b, c, d); }
    // invokestatic, recursion
    public static int invokestaticRecursive(int n) { return fact(n & 7); }
    // invokevirtual, dispatch on the receiver (NullPointerException if the receiver is null)
    public static int invokevirtual(int sel, int v) {
        Shape s = sel == 0 ? null : sel == 1 ? new Square() : new Rect();
        return s.area(v);
    }
    // invokevirtual of an inherited method that calls an overridden method
    public static int invokevirtualInherited(int sel, int v) {
        Shape s = sel == 1 ? new Square() : new Rect();
        return s.scaled(v);
    }
    // invokespecial of a superclass method
    public static int invokespecialSuper(int v) { return new Rect().superArea(v); }
    // invocation of a private method
    public static int invokePrivate(int v) { return new Box(v).get(); }
    // invokeinterface
    public static int invokeinterface(int sel, int v) {
        Op op = sel == 0 ? null : sel == 1 ? new Inc() : new Twice();
        return op.apply(v);
    }
    // pop (an ignored int result)
    public static int pop(int a) { add(a, 1); return a; }
    // pop2 (an ignored long result)
    public static long pop2(long a) { addLong(a, 1); return a; }

    // ---------------------------------------------------------------------------------------------
    // type checks

    // checkcast (ClassCastException if the object is not a Box)
    public static int checkcast(int sel) {
        Object o = sel == 4 ? "string" : pick(sel);
        Box b = (Box) o;
        return b == null ? -1 : b.i;
    }
    // checkcast to an array type
    public static int checkcastArray(int sel) {
        Object o = sel == 0 ? new int[1] : sel == 1 ? new long[2] : null;
        int[] a = (int[]) o;
        return a == null ? -1 : a.length;
    }
    // checkcast to an interface
    public static int checkcastInterface(int sel, int v) {
        Object o = sel == 0 ? new Inc() : sel == 1 ? new Twice() : new Box();
        return ((Op) o).apply(v);
    }
    // instanceof
    public static boolean instanceofClass(int sel) { return pick(sel) instanceof Box; }
    public static boolean instanceofSubclass(int sel) { return pick(sel) instanceof SubBox; }
    public static boolean instanceofInterface(int sel) {
        Object o = sel == 0 ? new Inc() : sel == 1 ? null : new Box();
        return o instanceof Op;
    }
    public static boolean instanceofArray(int sel) {
        Object o = sel == 0 ? new Box[1] : sel == 1 ? new SubBox[1] : new Object[1];
        return o instanceof Box[];
    }

    // ---------------------------------------------------------------------------------------------
    // exceptions

    // athrow, exception handlers that are chosen by the type of the exception
    public static int athrowCaught(int sel) {
        try { throwSel(sel); return 0; }
        catch (IllegalStateException e) { return 1; }
        catch (RuntimeException e) { return 2; }
        catch (CheckedException e) { return 3 + e.value; }
    }
    // athrow, the exception leaves the method
    public static int athrowUncaught(int sel) throws CheckedException { throwSel(sel); return 4; }
    // athrow of null (NullPointerException)
    public static int athrowNull(int sel) {
        RuntimeException e = sel == 0 ? null : new IllegalStateException();
        throw e;
    }
    // finally: the handler that rethrows the exception
    public static int tryFinally(int sel, int v) throws CheckedException {
        int r = v;
        try {
            throwSel(sel);
            r += 1;
        } finally {
            r *= 2;
            staticInt = r;
        }
        return r;
    }
    // nested handlers, the inner handler throws a new exception
    public static int nestedHandlers(int sel) {
        try {
            try { throwSel(sel); return 0; }
            catch (IllegalStateException e) { throw new IllegalArgumentException(); }
        } catch (IllegalArgumentException e) { return 1; }
        catch (CheckedException e) { return 2; }
    }
    // the state of the program after the exception (the handler reads a value written before the throw)
    public static int stateAfterException(int sel, int v) {
        Box b = new Box(0);
        try {
            b.i = v;
            throwSel(sel);
            b.i = v + 1;
        } catch (Exception e) {
            return b.i * 10;
        }
        return b.i;
    }
    // exceptions raised by instructions, caught by the method
    public static int divisionByZeroCaught(int a, int b) {
        try { return a / b; } catch (ArithmeticException e) { return -1; }
    }
    public static int nullPointerCaught(int sel) {
        try { return box(sel).i; } catch (NullPointerException e) { return -1; }
    }
    public static int arrayIndexCaught(int i) {
        try { return (new int[3])[i]; } catch (ArrayIndexOutOfBoundsException e) { return -1; }
    }
    public static int negativeArraySizeCaught(int n) {
        try { return new int[n % 6].length; } catch (NegativeArraySizeException e) { return -1; }
    }
    public static int classCastCaught(int sel) {
        try { return ((Box) (sel == 4 ? "string" : pick(sel))).i; } catch (ClassCastException e) { return -1; }
    }

    // ---------------------------------------------------------------------------------------------
    // monitors

    // monitorenter, monitorexit (NullPointerException if the lock is null)
    public static int monitor(int sel, int v) {
        Object lock = pick(sel);
        synchronized (lock) { return v + 1; }
    }
    // monitorexit in the exception handler of a synchronized block
    public static int monitorException(int sel) throws CheckedException {
        Object lock = new Object();
        synchronized (lock) {
            throwSel(sel);
            return 1;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // invokedynamic

    // a lambda that captures a local variable
    public static int invokedynamicLambda(int k, int v) {
        IntUnaryOperator f = x -> x + k;
        return f.applyAsInt(v);
    }
    // a method reference
    public static int invokedynamicMethodRef(int a, int b) {
        IntBinaryOperator f = InstructionTargets::add;
        return f.applyAsInt(a, b);
    }
    // string concatenation
    public static String invokedynamicConcat(int v) { return "v=" + v; }

    // ---------------------------------------------------------------------------------------------
    // dup_x1, dup_x2, dup2, dup2_x1, dup2_x2 as emitted by javac (the other forms are tested by StackInstructionTargets)

    // dup_x1 (value of an assignment to a field)
    public static int dupX1(int v) { Box b = new Box(); return b.i = v; }
    // dup_x2 (value of an assignment to an array element)
    public static int dupX2(int i, int v) { int[] a = new int[3]; return a[i] = v; }
    // dup2 (value of a compound assignment to a long static field)
    public static long dup2(long v) { staticLong = 1; return staticLong += v; }
    // dup2_x1 (value of an assignment to a long field)
    public static long dup2X1(long v) { Box b = new Box(); return b.l = v; }
    // dup2_x2 (value of an assignment to an element of a long array)
    public static long dup2X2(int i, long v) { long[] a = new long[3]; return a[i] = v; }
}
