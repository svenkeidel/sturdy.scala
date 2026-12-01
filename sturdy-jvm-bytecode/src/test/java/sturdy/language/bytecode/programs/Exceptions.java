package sturdy.language.bytecode.programs;

public class Exceptions {
    static class MyException extends Exception {
        final int code;
        MyException(String msg, int code) { super(msg); this.code = code; }
    }

    static int thrower(int x) throws MyException {
        if (x > 2) throw new MyException("too big: " + x, x);
        return x * 10;
    }

    static String finallyOrder() {
        StringBuilder sb = new StringBuilder();
        try {
            try {
                sb.append("a");
                throw new IllegalStateException("inner");
            } finally {
                sb.append("b");
            }
        } catch (IllegalStateException e) {
            sb.append("c").append(e.getMessage());
        } finally {
            sb.append("d");
        }
        return sb.toString();
    }

    @SuppressWarnings("finally")
    static int finallyOverridesReturn() {
        try {
            return 1;
        } finally {
            return 2;
        }
    }

    static int nestedRethrow() {
        try {
            try {
                int[] a = new int[2];
                return a[5];
            } catch (ArrayIndexOutOfBoundsException e) {
                throw new RuntimeException("wrapped", e);
            }
        } catch (RuntimeException e) {
            return e.getCause() instanceof ArrayIndexOutOfBoundsException ? 42 : -1;
        }
    }

    static int stackClearedOnCatch(int[] arr) {
        int r = 0;
        for (int i = 0; i < 4; i++) {
            try {
                r = r + 100 / arr[i];
            } catch (ArithmeticException e) {
                r = r + 1;
            }
        }
        return r;
    }

    public static void main(String[] args) {
        int total = 0;
        for (int i = 0; i < 5; i++) {
            try {
                total += thrower(i);
            } catch (MyException e) {
                total += e.code;
                System.out.println(e.getMessage());
            }
        }
        System.out.println(total);
        System.out.println(finallyOrder());
        System.out.println(finallyOverridesReturn());
        System.out.println(nestedRethrow());
        System.out.println(stackClearedOnCatch(new int[]{1, 0, 5, 0}));
        try {
            Object o = "string";
            Integer i = (Integer) o;
            System.out.println(i);
        } catch (ClassCastException e) {
            System.out.println("cce");
        }
        try {
            String s = null;
            s.length();
        } catch (NullPointerException e) {
            System.out.println("npe");
        }
        try {
            throw new UnsupportedOperationException("uoe");
        } catch (IllegalArgumentException | UnsupportedOperationException e) {
            System.out.println(e.getMessage());
        }
    }
}
