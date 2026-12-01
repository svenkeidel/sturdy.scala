package sturdy.language.bytecode.programs;

import java.util.function.*;

public class Lambdas {
    interface IntOp { int apply(int a, int b); }

    static int fold(int[] xs, int init, IntOp op) {
        int acc = init;
        for (int x : xs) acc = op.apply(acc, x);
        return acc;
    }

    static int twice(int x) { return 2 * x; }

    int base = 100;
    int addBase(int x) { return base + x; }

    public static void main(String[] args) {
        int[] xs = {1, 2, 3, 4, 5};
        System.out.println(fold(xs, 0, (a, b) -> a + b));
        System.out.println(fold(xs, 1, (a, b) -> a * b));
        int offset = 10;
        System.out.println(fold(xs, 0, (a, b) -> a + b + offset));
        Function<Integer, Integer> f = Lambdas::twice;
        Function<Integer, Integer> g = f.andThen(x -> x + 1);
        System.out.println(g.apply(20));
        Lambdas l = new Lambdas();
        IntUnaryOperator h = l::addBase;
        System.out.println(h.applyAsInt(5));
        Supplier<StringBuilder> sup = StringBuilder::new;
        System.out.println(sup.get().append("supplied"));
        BiFunction<String, String, String> concat = String::concat;
        System.out.println(concat.apply("con", "cat"));
        Runnable r = () -> System.out.println("run");
        r.run();
        Predicate<String> empty = String::isEmpty;
        System.out.println(empty.negate().test(""));
    }
}
