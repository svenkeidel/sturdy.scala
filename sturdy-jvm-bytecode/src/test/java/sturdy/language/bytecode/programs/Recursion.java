package sturdy.language.bytecode.programs;

public class Recursion {
    static int fib(int n) { return n < 2 ? n : fib(n - 1) + fib(n - 2); }

    static int ackermann(int m, int n) {
        if (m == 0) return n + 1;
        if (n == 0) return ackermann(m - 1, 1);
        return ackermann(m - 1, ackermann(m, n - 1));
    }

    static int depth(int n) { return n == 0 ? 0 : 1 + depth(n - 1); }

    static boolean isEven(int n) { return n == 0 || isOdd(n - 1); }
    static boolean isOdd(int n) { return n != 0 && isEven(n - 1); }

    static void hanoi(int n, char from, char to, char via, StringBuilder out) {
        if (n == 0) return;
        hanoi(n - 1, from, via, to, out);
        out.append(from).append(to).append(' ');
        hanoi(n - 1, via, to, from, out);
    }

    public static void main(String[] args) {
        System.out.println(fib(18));
        System.out.println(ackermann(2, 3));
        System.out.println(depth(2000));
        System.out.println(isEven(101) + " " + isOdd(101));
        StringBuilder sb = new StringBuilder();
        hanoi(3, 'A', 'C', 'B', sb);
        System.out.println(sb.toString().trim());
    }
}
