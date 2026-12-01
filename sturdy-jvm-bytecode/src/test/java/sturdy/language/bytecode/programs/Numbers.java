package sturdy.language.bytecode.programs;

public class Numbers {
    public static void main(String[] args) {
        System.out.println(Integer.MAX_VALUE + 1);
        System.out.println(-7 / 2 + " " + -7 % 2 + " " + Math.floorMod(-7, 2));
        System.out.println(1 << 33);
        System.out.println(-16 >> 2);
        System.out.println(-16 >>> 28);
        System.out.println(1L << 40);
        System.out.println((byte) 200 + " " + (short) 70000 + " " + (char) 65 + " " + (int) 'z');
        System.out.println((int) 3.99 + " " + (int) -3.99 + " " + (long) 1e19 + " " + (int) Double.NaN);
        System.out.println(0.1 + 0.2);
        System.out.println(1.0f / 3);
        System.out.println(Math.sqrt(2.0));
        System.out.println(Math.pow(2, 10));
        System.out.println(Math.abs(-5) + " " + Math.min(3, 4) + " " + Math.max(2.5, 1.5));
        System.out.println(Math.round(2.5) + " " + Math.floor(-1.5) + " " + Math.ceil(1.2));
        System.out.println(Double.compare(0.0, -0.0) + " " + (0.0 == -0.0));
        System.out.println(Float.floatToIntBits(1.0f));
        System.out.println(Double.doubleToLongBits(2.0));
        System.out.println(Double.isNaN(0.0 / 0.0) + " " + (1.0 / 0.0));
        System.out.println(Long.MAX_VALUE / 3);
        System.out.println(Integer.bitCount(255) + " " + Integer.numberOfLeadingZeros(1) + " " + Long.numberOfTrailingZeros(64L));
        System.out.println(Integer.toBinaryString(10) + " " + Long.toString(-123456789012L));
        System.out.println(Double.parseDouble("3.5") * 2);
        System.out.println(Character.isDigit('5') + " " + Character.isLetter('x') + " " + Character.toUpperCase('q'));
        System.out.println(Integer.compare(3, 7) + " " + Integer.valueOf(12).hashCode() + " " + Boolean.parseBoolean("TRUE"));
        System.out.println(Math.sin(0.0) + " " + Math.cos(0.0) + " " + Math.log(1.0) + " " + Math.exp(0.0));
        try {
            System.out.println(10 / (args.length));
        } catch (ArithmeticException e) {
            System.out.println("div by zero: " + e.getMessage());
        }
        long fact = 1;
        for (int i = 2; i <= 20; i++) fact *= i;
        System.out.println(fact);
    }
}
