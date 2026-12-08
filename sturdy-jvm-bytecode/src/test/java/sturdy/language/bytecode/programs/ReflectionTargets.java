package sturdy.language.bytecode.programs;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Comparator;

// methods without parameters that use the reflection API. their results are checked against the constant analysis
// (soundness), methods named *Precise are expected to be analyzed exactly.
public class ReflectionTargets {
    public static class Counter {
        public static int instances = 0;
        public static final int LIMIT = 10;
        public int count;
        private int secret = 5;

        public Counter() { instances++; }
        public Counter(int start) { count = start; instances++; }

        public int next() { return ++count; }
        public static int seven() { return 7; }
        public static int twice(int x) { return 2 * x; }
        public static long widen(long x) { return x + 1; }
        public static String hello() { return "hello"; }
        private int hidden() { return 99; }
        public int fail() { throw new IllegalStateException("fail"); }
        public static void sideEffect() { instances = 1000; }
    }

    public static class Special extends Counter {
        @Override public int next() { return 42; }
    }

    public static abstract class Abstract {
        public Abstract() {}
    }

    static String unknownString() { return String.valueOf(new StringBuilder("retnuoC$stegraTnoitcelfeR.smargorp.edocetyb.egaugnal.ydruts").reverse()); }

    static String counterName() { return "sturdy.language.bytecode.programs.ReflectionTargets$Counter"; }

    // ---------------------------------------------------------------------------------------------
    // class objects

    public static int classLiteralEqualityPrecise() { return Counter.class == Counter.class ? 1 : 0; }
    public static int getClassPrecise() { return new Counter().getClass() == Counter.class ? 1 : 0; }
    public static int getClassSubclassPrecise() { Counter c = new Special(); return c.getClass() == Counter.class ? 1 : 0; }
    public static int arrayClassPrecise() { return new int[3].getClass() == int[].class ? 1 : 0; }
    public static int primitiveClassPrecise() { return int.class == Integer.TYPE ? 1 : 0; }
    // the names of classes and members are interned
    public static int classNamePrecise() { return Counter.class.getName() == counterName() ? 1 : 0; }
    // the simple names of nested classes are not interned
    public static int simpleNamePrecise() { return Counter.class.getSimpleName() == "Counter" ? 1 : 0; }
    public static int simpleNameCached() { return Counter.class.getSimpleName() == Counter.class.getSimpleName() ? 1 : 0; }
    public static int isInstancePrecise() { return Counter.class.isInstance(new Special()) ? 1 : 0; }
    public static int isAssignableFromPrecise() { return Special.class.isAssignableFrom(Counter.class) ? 1 : 0; }
    public static int isInterfacePrecise() { return Runnable.class.isInterface() && !Counter.class.isInterface() ? 1 : 0; }
    public static int superclassPrecise() { return Special.class.getSuperclass() == Counter.class ? 1 : 0; }
    public static int componentTypePrecise() { return String[].class.getComponentType() == String.class ? 1 : 0; }
    public static int castPrecise() { Object o = new Special(); return Counter.class.cast(o).next(); }
    public static int castFails() {
        try { Special.class.cast(new Counter()); return 0; } catch (ClassCastException e) { return 1; }
    }

    public static int forNamePrecise() throws Exception {
        return Class.forName("sturdy.language.bytecode.programs.ReflectionTargets$Counter") == Counter.class ? 1 : 0;
    }
    public static int forNameArrayPrecise() throws Exception { return Class.forName("[J") == long[].class ? 1 : 0; }
    public static int forNameMissingPrecise() {
        try { Class.forName("no.such.Class"); return 0; } catch (ClassNotFoundException e) { return 1; }
    }
    public static int forNameNullPrecise() throws Exception {
        try { Class.forName(null); return 0; } catch (NullPointerException e) { return 1; }
    }
    public static int forNameUnknown() {
        try { return Class.forName(unknownString()) == Counter.class ? 1 : 0; } catch (ClassNotFoundException e) { return -1; }
    }

    // ---------------------------------------------------------------------------------------------
    // methods

    public static int invokeStaticPrecise() throws Exception {
        return (Integer) Counter.class.getMethod("seven").invoke(null);
    }
    public static int invokeStaticArgument() throws Exception {
        return (Integer) Counter.class.getMethod("twice", int.class).invoke(null, 21);
    }
    public static long invokeWidening() throws Exception {
        return (Long) Counter.class.getMethod("widen", long.class).invoke(null, 41);
    }
    public static int invokeStringPrecise() throws Exception {
        return Counter.class.getMethod("hello").invoke(null) == "hello" ? 1 : 0;
    }
    public static int invokeVirtualPrecise() throws Exception {
        Method next = Counter.class.getMethod("next");
        return (Integer) next.invoke(new Special());
    }
    public static int invokeInstance() throws Exception {
        Counter c = new Counter(10);
        return (Integer) Counter.class.getMethod("next").invoke(c);
    }
    public static int invokeSideEffect() throws Exception {
        Counter.class.getMethod("sideEffect").invoke(null);
        return Counter.instances;
    }
    public static int invokePrivate() throws Exception {
        Method hidden = Counter.class.getDeclaredMethod("hidden");
        hidden.setAccessible(true);
        return (Integer) hidden.invoke(new Counter());
    }
    public static int invokeTargetExceptionPrecise() throws Exception {
        try {
            Counter.class.getMethod("fail").invoke(new Counter());
            return 0;
        } catch (InvocationTargetException e) {
            return 1;
        }
    }
    public static int invokeNullReceiverPrecise() throws Exception {
        try { Counter.class.getMethod("next").invoke(null); return 0; } catch (NullPointerException e) { return 1; }
    }
    public static int invokeWrongReceiverPrecise() throws Exception {
        try { Counter.class.getMethod("next").invoke("x"); return 0; } catch (IllegalArgumentException e) { return 1; }
    }
    public static int invokeWrongArityPrecise() throws Exception {
        try { Counter.class.getMethod("seven").invoke(null, 1); return 0; } catch (IllegalArgumentException e) { return 1; }
    }
    public static int invokeWrongType() throws Exception {
        try { Counter.class.getMethod("twice", int.class).invoke(null, "x"); return 0; } catch (IllegalArgumentException e) { return 1; }
    }
    public static class Setters {
        public static int setArray(String[] values) { return values.length; }
    }
    // the argument is either a list or an array: the method only gets the array, the list throws
    public static int invokeArgumentOfOtherType() throws Exception {
        Object arg = opaque("a").length() == 1 ? new java.util.ArrayList<String>() : new String[2];
        try { return (Integer) Setters.class.getMethod("setArray", String[].class).invoke(null, arg); } catch (IllegalArgumentException e) { return -1; }
    }
    public static int missingMethodPrecise() {
        try { Counter.class.getMethod("missing"); return 0; } catch (NoSuchMethodException e) { return 1; }
    }
    public static int privateNotPublicPrecise() {
        try { Counter.class.getMethod("hidden"); return 0; } catch (NoSuchMethodException e) { return 1; }
    }
    public static int libraryMethod() throws Exception {
        return (Integer) Integer.class.getMethod("parseInt", String.class).invoke(null, "17");
    }
    public static int methodNamePrecise() throws Exception { return Counter.class.getMethod("seven").getName() == "seven" ? 1 : 0; }
    public static int methodModifiersPrecise() throws Exception { return Counter.class.getMethod("seven").getModifiers(); }
    public static int declaredMethodCountPrecise() { return Counter.class.getDeclaredMethods().length; }
    public static int unknownClassMethod() throws Exception {
        Class<?> c = Class.forName(unknownString());
        return (Integer) c.getMethod("seven").invoke(null);
    }

    // ---------------------------------------------------------------------------------------------
    // constructors

    public static int newInstancePrecise() throws Exception {
        return Counter.class.getConstructor().newInstance().next();
    }
    public static int newInstanceArgument() throws Exception {
        Constructor<Counter> c = Counter.class.getConstructor(int.class);
        return c.newInstance(4).next();
    }
    public static int classNewInstancePrecise() throws Exception {
        @SuppressWarnings("deprecation")
        Counter c = Counter.class.newInstance();
        return c.next();
    }
    public static int newInstanceAbstractPrecise() throws Exception {
        try { Abstract.class.getConstructor().newInstance(); return 0; } catch (InstantiationException e) { return 1; }
    }

    // ---------------------------------------------------------------------------------------------
    // fields

    public static int staticFieldGetPrecise() throws Exception {
        return (Integer) Counter.class.getField("LIMIT").get(null);
    }
    public static int staticFieldSet() throws Exception {
        Field f = Counter.class.getField("instances");
        f.setInt(null, 77);
        return Counter.instances;
    }
    public static int instanceFieldGet() throws Exception {
        Counter c = new Counter(3);
        return Counter.class.getField("count").getInt(c);
    }
    public static int instanceFieldSet() throws Exception {
        Counter c = new Counter();
        Counter.class.getField("count").set(c, 12);
        return c.count;
    }
    public static long fieldWidening() throws Exception {
        return Counter.class.getField("LIMIT").getLong(null);
    }
    public static int privateField() throws Exception {
        Field f = Counter.class.getDeclaredField("secret");
        f.setAccessible(true);
        return f.getInt(new Counter());
    }
    public static int finalFieldSetPrecise() throws Exception {
        try { Counter.class.getField("LIMIT").setInt(null, 1); return 0; } catch (IllegalAccessException e) { return 1; }
    }
    public static int missingFieldPrecise() {
        try { Counter.class.getField("secret"); return 0; } catch (NoSuchFieldException e) { return 1; }
    }
    public static int fieldTypeMismatchPrecise() throws Exception {
        try { Counter.class.getField("count").getLong(null); return 0; } catch (NullPointerException e) { return 1; }
    }
    public static int fieldNamePrecise() throws Exception { return Counter.class.getField("count").getName() == "count" ? 1 : 0; }

    // ---------------------------------------------------------------------------------------------
    // arrays

    public static int arrayNewInstancePrecise() { return Array.getLength(Array.newInstance(int.class, 4)); }
    public static int arrayGetSet() {
        Object a = Array.newInstance(int.class, 2);
        Array.set(a, 1, 9);
        return (Integer) Array.get(a, 1);
    }
    public static int arrayIndexPrecise() {
        try { Array.get(new int[2], 2); return 0; } catch (ArrayIndexOutOfBoundsException e) { return 1; }
    }
    public static int arrayNotArrayPrecise() {
        try { Array.getLength("x"); return 0; } catch (IllegalArgumentException e) { return 1; }
    }

    // ---------------------------------------------------------------------------------------------
    // names computed by string operations: the constant analysis resolves them by their prefix/suffix patterns

    static final String PACKAGE = "sturdy.language.bytecode.programs.";

    // a string whose content the analysis does not know (StringBuilder.reverse is not modeled)
    static String opaque(String reversed) { return new StringBuilder(reversed).reverse().toString(); }

    static String counterSimpleName() { return "ReflectionTargets$Counter"; }

    public static int forNameConcatPrecise() throws Exception {
        return Class.forName(PACKAGE + counterSimpleName()) == Counter.class ? 1 : 0;
    }
    // the classes whose names start with the prefix: the nested classes of ReflectionTargets
    public static int forNamePrefixPrecise() throws Exception {
        return (Integer) Class.forName(PACKAGE + "ReflectionTargets$" + opaque("retnuoC")).getMethod("seven").invoke(null);
    }
    // the classes whose names end with the suffix
    public static int forNameSuffixPrecise() throws Exception {
        return (Integer) Class.forName(opaque(".smargorp.edocetyb.egaugnal.ydruts") + "ReflectionTargets$Counter").getMethod("seven").invoke(null);
    }
    public static int forNamePrefixMissing() {
        try { return Class.forName(PACKAGE + "NoSuchClass" + opaque("x")) == null ? 0 : 1; } catch (ClassNotFoundException e) { return -1; }
    }
    // a name chosen by a condition
    public static int forNameJoinedPrecise() throws Exception {
        String simple = Counter.LIMIT > Counter.instances - 100 ? "Counter" : "Special";
        return (Integer) Class.forName(PACKAGE + "ReflectionTargets$" + simple).getMethod("seven").invoke(null);
    }
    public static int forNameStringBuilderPrecise() throws Exception {
        StringBuilder sb = new StringBuilder(PACKAGE);
        sb.append("ReflectionTargets").append('$').append(opaque("retnuoC"));
        return (Integer) Class.forName(sb.toString()).getMethod("seven").invoke(null);
    }
    public static int getMethodPrefixPrecise() throws Exception {
        return (Integer) Counter.class.getMethod("sev" + opaque("ne")).invoke(null);
    }
    public static int getDeclaredMethodSuffixPrecise() throws Exception {
        Method m = Counter.class.getDeclaredMethod(opaque("dih") + "den");
        m.setAccessible(true);
        return (Integer) m.invoke(new Counter());
    }
    public static int getFieldSuffixPrecise() throws Exception {
        return Counter.class.getField(opaque("IL") + "MIT").getInt(null);
    }
    public static int getDeclaredFieldPrefix() throws Exception {
        Field f = Counter.class.getDeclaredField("sec" + opaque("ter"));
        f.setAccessible(true);
        return f.getInt(new Counter());
    }
    // the content of computed strings decides comparisons
    public static int computedNameEqualsPrecise() { return (PACKAGE + counterSimpleName()).equals(Counter.class.getName()) ? 1 : 0; }
    public static int computedNameStartsWithPrecise() { return (PACKAGE + opaque("x")).startsWith("sturdy.") ? 1 : 0; }
    public static int computedNameEndsWithPrecise() { return (opaque("x") + "Counter").endsWith("Counter") ? 1 : 0; }

    // ---------------------------------------------------------------------------------------------
    // boxing

    public static int boxingPrecise() { Integer i = 5; return i + 1; }
    public static int boxedIdentity() { Integer a = 100, b = 100; return a == b ? 1 : 0; }
    public static int boxedIdentityLarge() { Integer a = 1000, b = 1000; return a == b ? 1 : 0; }
    public static double boxedDoublePrecise() { Double d = 1.5; return d * 2; }
    // the analysis does not analyze the constructor of Integer
    @SuppressWarnings("removal")
    public static int boxConstructor() { Integer i = new Integer(5); return i.intValue(); }
    public static int boxedArgumentsPrecise() throws Exception {
        return (Integer) Counter.class.getMethod("twice", int.class).invoke(null, (Object) Integer.valueOf(4)) / 8;
    }

    // runs all targets by reflection, which compares the concrete interpreter with the JVM
    public static void main(String[] args) throws Exception {
        Method[] targets = ReflectionTargets.class.getDeclaredMethods();
        Arrays.sort(targets, Comparator.comparing(Method::getName));
        for (Method m : targets) {
            if (!Modifier.isPublic(m.getModifiers()) || !Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 0 || m.getReturnType() == void.class)
                continue;
            Object result;
            try {
                result = m.invoke(null);
            } catch (InvocationTargetException e) {
                result = "throws " + e.getCause().getClass().getName();
            }
            System.out.println(m.getName() + " " + result);
        }
    }
}
