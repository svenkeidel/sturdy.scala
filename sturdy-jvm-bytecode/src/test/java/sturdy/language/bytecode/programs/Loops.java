package sturdy.language.bytecode.programs;

// long running loops must not exhaust the interpreter's stack
public class Loops {
    static int collatzSteps(long n) {
        int steps = 0;
        while (n != 1) {
            n = (n % 2 == 0) ? n / 2 : 3 * n + 1;
            steps++;
        }
        return steps;
    }

    public static void main(String[] args) {
        long sum = 0;
        for (int i = 0; i < 200000; i++) {
            sum += i % 7;
        }
        System.out.println(sum);
        int max = 0;
        for (int i = 1; i < 300; i++) {
            max = Math.max(max, collatzSteps(i));
        }
        System.out.println(max);
        int count = 0;
        outer:
        for (int i = 2; i < 200; i++) {
            for (int j = 2; j * j <= i; j++) {
                if (i % j == 0) continue outer;
            }
            count++;
        }
        System.out.println(count);
        int k = 0;
        do { k += 3; } while (k < 100);
        System.out.println(k);
    }
}
