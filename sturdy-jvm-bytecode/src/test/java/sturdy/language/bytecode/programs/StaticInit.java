package sturdy.language.bytecode.programs;

public class StaticInit {
    static StringBuilder log = new StringBuilder();

    static class A {
        static int x;
        static { log.append("A"); x = 5; }
        static int get() { return x; }
    }

    static class B extends A {
        static final int CONST = 7; // compile time constant: no initialization
        static int y = compute();
        static { log.append("B"); }
        static int compute() { log.append("c"); return x * 2; }
    }

    static class Lazy {
        static { log.append("L"); }
        static void touch() {}
    }

    static final int[] TABLE;
    static {
        TABLE = new int[10];
        for (int i = 0; i < TABLE.length; i++) TABLE[i] = i * i;
    }

    public static void main(String[] args) {
        System.out.println(B.CONST);
        System.out.println(log);
        System.out.println(B.y);
        System.out.println(log);
        System.out.println(A.get());
        Lazy.touch();
        Lazy.touch();
        System.out.println(log);
        System.out.println(TABLE[9]);
    }
}
