package sturdy.language.bytecode.programs;

public class Synchronized {
    private int counter = 0;
    private final Object lock = new Object();

    void inc() {
        synchronized (lock) {
            counter++;
        }
    }

    synchronized int get() { return counter; }

    static int syncThrow(Object o) {
        try {
            synchronized (o) {
                throw new IllegalStateException();
            }
        } catch (IllegalStateException e) {
            return 7;
        }
    }

    public static void main(String[] args) {
        Synchronized s = new Synchronized();
        for (int i = 0; i < 10; i++) s.inc();
        System.out.println(s.get());
        System.out.println(syncThrow(s));
        StringBuffer sb = new StringBuffer();
        sb.append("x").append(1).append('y');
        System.out.println(sb.toString());
        try {
            Object o = null;
            synchronized (o) { System.out.println("unreachable"); }
        } catch (NullPointerException e) {
            System.out.println("npe");
        }
    }
}
