package sturdy.language.bytecode.programs;

public class ObjectOriented {
    interface Shape {
        double area();
        default String describe() { return name() + " with area " + area(); }
        String name();
    }

    static abstract class Base implements Shape {
        private static int created = 0;
        protected final int id;
        Base() { id = ++created; }
        public String name() { return getClass().getSimpleName() + "#" + id; }
    }

    static class Rect extends Base {
        final double w, h;
        Rect(double w, double h) { this.w = w; this.h = h; }
        public double area() { return w * h; }
    }

    static class Square extends Rect {
        Square(double s) { super(s, s); }
        @Override public String name() { return "Square(" + super.name() + ")"; }
    }

    static class Circle extends Base {
        final double r;
        Circle(double r) { this.r = r; }
        public double area() { return 3 * r * r; }
        @Override public String toString() { return "Circle[r=" + r + "]"; }
        @Override public boolean equals(Object o) { return o instanceof Circle c && c.r == r; }
        @Override public int hashCode() { return Double.hashCode(r); }
    }

    enum Color { RED, GREEN, BLUE; Color next() { return values()[(ordinal() + 1) % values().length]; } }

    record Point(int x, int y) {
        Point { if (x < 0) throw new IllegalArgumentException("negative"); }
        int dist() { return Math.abs(x) + Math.abs(y); }
    }

    class Inner { int get() { return outerField * 2; } }
    int outerField = 21;

    static String colorName(Color c) {
        switch (c) {
            case RED: return "r";
            case GREEN: return "g";
            default: return "b";
        }
    }

    public static void main(String[] args) {
        Shape[] shapes = { new Rect(2, 3), new Square(2), new Circle(1) };
        double total = 0;
        for (Shape s : shapes) {
            System.out.println(s.describe());
            total += s.area();
        }
        System.out.println(total);
        System.out.println(shapes[2]);
        System.out.println(shapes[2].equals(new Circle(1)));
        System.out.println(shapes[0] instanceof Rect);
        System.out.println(shapes[1] instanceof Rect);
        System.out.println(shapes[2] instanceof Rect);
        Color c = Color.BLUE;
        System.out.println(c + " " + c.ordinal() + " " + c.next() + " " + Color.values().length);
        System.out.println(colorName(Color.GREEN) + colorName(Color.BLUE));
        System.out.println(c.compareTo(Color.RED));
        Point p = new Point(3, -4);
        System.out.println(p);
        System.out.println(p.dist() + " " + p.equals(new Point(3, -4)) + " " + (p.hashCode() == new Point(3, -4).hashCode()));
        try {
            new Point(-1, 0);
        } catch (IllegalArgumentException e) {
            System.out.println(e.getMessage());
        }
        ObjectOriented o = new ObjectOriented();
        ObjectOriented.Inner in = o.new Inner();
        System.out.println(in.get());
        Object anon = new Object() { @Override public String toString() { return "anonymous"; } };
        System.out.println(anon);
    }
}
