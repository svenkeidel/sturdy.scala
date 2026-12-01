package sturdy.language.bytecode.programs;

public class Strings {
    static String classify(String s) {
        switch (s) {
            case "apple": return "fruit";
            case "carrot": return "vegetable";
            default: return "unknown";
        }
    }

    public static void main(String[] args) {
        String a = "hello";
        String b = "hello";
        System.out.println(a == b);
        System.out.println(a.length());
        System.out.println(a.charAt(1));
        System.out.println(a.equals("hel" + "lo"));
        System.out.println(a.hashCode());
        System.out.println(a.substring(1, 4));
        System.out.println(a.indexOf('l'));
        System.out.println(a.toUpperCase());
        System.out.println(classify("carrot"));
        System.out.println(classify("pear"));
        int n = 42;
        String c = a + " " + n + " " + 2.5 + " " + 'c' + " " + true + " " + 7L + " " + null;
        System.out.println(c);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            sb.append(i).append(',');
        }
        sb.setLength(sb.length() - 1);
        System.out.println(sb);
        System.out.println(sb.reverse());
        System.out.println(String.valueOf(3.75f));
        System.out.println(Integer.parseInt("-1234") + 1);
        System.out.println(Integer.toHexString(255));
        System.out.println("a,b,,c".split(",").length);
        System.out.println(String.join("-", "x", "y", "z"));
        System.out.println("  trim me ".trim() + "|");
        System.out.println("abc".compareTo("abd"));
        String unicode = "ä世";
        System.out.println(unicode.length());
        System.out.println((int) unicode.charAt(1));
        System.out.println(("x" + unicode).equals("xä世"));
        char[] chars = {'c', 'h', 'a', 'r', 's'};
        System.out.println(chars);
        System.out.println(new String(chars, 1, 3));
    }
}
