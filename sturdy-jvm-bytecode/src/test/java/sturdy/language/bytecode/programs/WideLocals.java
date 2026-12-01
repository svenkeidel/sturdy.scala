package sturdy.language.bytecode.programs;

// long and double values occupy two local variable slots
public class WideLocals {
    static long mix(long a, int b, double c, int d) {
        long x = a * b;
        double y = c + d;
        int z = b - d;
        return x + (long) y + z;
    }

    long instanceMix(double a, long b, int c) {
        return (long) a + b * c;
    }

    static double sumTo(int n) {
        double acc = 0.0;
        long count = 0L;
        for (int i = 0; i < n; i++) {
            acc += i * 0.5;
            count += i;
        }
        return acc + count;
    }

    public static void main(String[] args) {
        System.out.println(mix(10000000000L, 3, 2.5, 7));
        System.out.println(new WideLocals().instanceMix(1.75, 40L, 2));
        System.out.println(sumTo(10));
        long l = Long.MAX_VALUE;
        System.out.println(l + 1);
        double d = 1.0 / 3.0;
        System.out.println(d);
    }
}
