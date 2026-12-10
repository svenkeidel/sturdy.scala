package sturdy.language.bytecode.programs;

import java.lang.annotation.Annotation;
import java.lang.annotation.IncompleteAnnotationException;

// methods without parameters that call library methods which throw exceptions or have side effects.
// their results are checked against the constant analysis with library summaries (LibrarySummaries).
// methods named *Precise are expected to be analyzed exactly.
public class LibraryExceptionTargets {
    // a string that is unknown to the analysis (computed by a library method)
    static String unknownString() { return String.valueOf(new StringBuilder("12").reverse()); }
    // an integer that is unknown to the analysis
    static int unknownInt() { return unknownString().length(); }

    // ---------------------------------------------------------------------------------------------
    // Integer/Long/Short/Byte

    public static int parseIntValidPrecise() { return Integer.parseInt("42"); }
    public static int parseIntInvalidPrecise() {
        try { Integer.parseInt("4x2"); return 0; } catch (NumberFormatException e) { return 1; }
    }
    public static int parseIntNullPrecise() {
        try { Integer.parseInt(null); return 0; } catch (NumberFormatException e) { return 1; }
    }
    public static int parseIntRadixPrecise() {
        try { Integer.parseInt(unknownString(), Character.MAX_RADIX + 1); return 0; } catch (NumberFormatException e) { return 1; }
    }
    public static int parseIntUnknown() {
        try { return Integer.parseInt(unknownString()); } catch (NumberFormatException e) { return -1; }
    }
    public static int parseIntRangeIndexPrecise() {
        try { Integer.parseInt("1000000", 10, 4, 10); return 0; }
        catch (IndexOutOfBoundsException e) { return 1; }
        catch (NumberFormatException e) { return 2; }
    }
    public static int parseIntRangeEmptyPrecise() {
        // a string that is not null, but whose content is unknown to the analysis
        try { Integer.parseInt(new String(unknownString()), 0, 0, 10); return 0; }
        catch (IndexOutOfBoundsException e) { return 1; }
        catch (NumberFormatException e) { return 2; }
    }
    public static int parseIntRangeNullPrecise() {
        try { Integer.parseInt(null, 0, 1, 10); return 0; } catch (NullPointerException e) { return 1; }
    }
    public static int parseIntRangeCallback() {
        CharSequence digits = new Digits();
        try { return Integer.parseInt(digits, 0, 2, 10); } catch (IllegalStateException e) { return -1; }
    }
    public static long parseLongInvalidPrecise() {
        try { Long.parseLong("--100"); return 0; } catch (NumberFormatException e) { return 1; }
    }
    public static int decodeNullPrecise() {
        try { Integer.decode(null); return 0; } catch (NullPointerException e) { return 1; }
    }
    public static int decodeInvalidPrecise() {
        try { Byte.decode("0x-10"); return 0; } catch (NumberFormatException e) { return 1; }
    }
    // decode returns a boxed value
    public static int decodeByteValid() { return Byte.decode("0x10").byteValue(); }
    public static int decodeOutOfRangePrecise() {
        try { Short.decode("32768"); return 0; } catch (NumberFormatException e) { return 1; }
    }
    public static int decodeUnknown() {
        try { Long.decode(unknownString()); return 0; } catch (NumberFormatException e) { return 1; }
    }

    // ---------------------------------------------------------------------------------------------
    // Double/Float

    public static double parseDoubleValidPrecise() { return Double.parseDouble("-Infinity"); }
    public static int parseDoubleInvalidPrecise() {
        try { Double.parseDouble("Nan"); return 0; } catch (NumberFormatException e) { return 1; }
    }
    public static int parseFloatNullPrecise() {
        try { Float.parseFloat(null); return 0; } catch (NullPointerException e) { return 1; }
    }
    public static int parseFloatUnknown() {
        try { Float.parseFloat(unknownString()); return 0; } catch (NumberFormatException e) { return 1; }
    }

    // ---------------------------------------------------------------------------------------------
    // Character, String, Runtime, IncompleteAnnotationException

    public static int unicodeBlockInvalidPrecise() {
        try { Character.UnicodeBlock.of(0x110000); return 0; } catch (IllegalArgumentException e) { return 1; }
    }
    public static int unicodeBlockUnknown() {
        try { Character.UnicodeBlock.of(-unknownInt()); return 0; } catch (IllegalArgumentException e) { return 1; }
    }
    public static int translateEscapesInvalidPrecise() {
        try { "\\q".translateEscapes(); return 0; } catch (IllegalArgumentException e) { return 1; }
    }
    public static int translateEscapesUnknownReceiver() {
        try { ("\\" + unknownString()).translateEscapes(); return 0; } catch (IllegalArgumentException e) { return 1; }
    }
    // tests the deprecated Runtime.exec(String) on purpose
    @SuppressWarnings("deprecation")
    public static int execEmptyPrecise() throws Exception {
        try { Runtime.getRuntime().exec(""); return 0; } catch (IllegalArgumentException e) { return 1; }
    }
    public static int incompleteAnnotationPrecise() {
        Class<? extends Annotation> type = Annotation.class;
        try { new IncompleteAnnotationException(type, null); return 0; } catch (NullPointerException e) { return 1; }
    }

    // ---------------------------------------------------------------------------------------------
    // StringBuilder/StringBuffer

    public static int getCharsDstOutOfBoundsPrecise() {
        char[] dst = new char[30];
        try { new StringBuffer("sample").getChars(0, 0, dst, 31); return 0; } catch (IndexOutOfBoundsException e) { return 1; }
    }
    public static int getCharsSrcEndLargerPrecise() {
        try { new StringBuffer("abc").getChars(1, 0, new char[10], 0); return 0; }
        catch (StringIndexOutOfBoundsException e) { return 1; }
    }
    // getChars writes into dst: the analysis must not assume that dst still contains the default value
    public static int getCharsWritesDst() {
        char[] dst = new char[3];
        new StringBuilder("abc").getChars(0, 3, dst, 0);
        return dst[1];
    }
    public static int insertOverflowPrecise() {
        try { new StringBuffer("").insert(0, new char[5], 1, Integer.MAX_VALUE); return 0; }
        catch (StringIndexOutOfBoundsException e) { return 1; }
    }
    public static int codePointAtNegativePrecise() {
        try { new StringBuilder("abc").codePointAt(-1); return 0; } catch (StringIndexOutOfBoundsException e) { return 1; }
    }
    // the length of the string builder is unknown to the analysis
    public static int codePointAtBeyondLength() {
        try { new StringBuilder("abc").codePointAt(3); return 0; } catch (StringIndexOutOfBoundsException e) { return 1; }
    }
    public static int codePointBeforeZeroPrecise() {
        try { new StringBuffer("abc").codePointBefore(0); return 0; } catch (StringIndexOutOfBoundsException e) { return 1; }
    }
    public static int codePointCountPrecise() {
        try { new StringBuilder("abc").codePointCount(2, 1); return 0; } catch (IndexOutOfBoundsException e) { return 1; }
    }
    public static int offsetByCodePointsPrecise() {
        try { new StringBuilder("abc").offsetByCodePoints(-1, 0); return 0; } catch (IndexOutOfBoundsException e) { return 1; }
    }
    public static int appendCodePointInvalidPrecise() {
        try { new StringBuffer().appendCodePoint(-1); return 0; } catch (IllegalArgumentException e) { return 1; }
    }
    public static int appendCharsOutOfBoundsPrecise() {
        char[] str = {'a', 'b', 'c', 'd'};
        try { new StringBuilder("abc").append(str, 0, Integer.MIN_VALUE + 10); return 0; }
        catch (IndexOutOfBoundsException e) { return 1; }
    }
    public static int insertStringNegativePrecise() {
        try { new StringBuilder("abc").insert(-1, "x"); return 0; } catch (StringIndexOutOfBoundsException e) { return 1; }
    }
    public static int indexOfNullPrecise() {
        try { new StringBuilder("abc").indexOf(null); return 0; } catch (NullPointerException e) { return 1; }
    }
    public static int setLengthNegativePrecise() {
        try { new StringBuilder("abc").setLength(-1); return 0; } catch (StringIndexOutOfBoundsException e) { return 1; }
    }
    public static int newStringBuilderNullPrecise() {
        try { new StringBuilder((String) null); return 0; } catch (NullPointerException e) { return 1; }
    }
    public static int substringUnknown() {
        try { new StringBuilder("abc").substring(unknownInt()); return 0; } catch (StringIndexOutOfBoundsException e) { return 1; }
    }

    // ---------------------------------------------------------------------------------------------
    // call backs into the program

    static class Counter {
        int calls = 0;
        public String toString() { calls++; return "counter"; }
    }
    // StringBuilder.append(Object) calls toString() of the argument
    public static int appendObjectCallback() {
        Counter c = new Counter();
        new StringBuilder().append(c);
        return c.calls;
    }
    // StringBuilder.insert(int, Object) calls toString() before it checks the offset
    public static int insertObjectCallback() {
        Counter c = new Counter();
        try { new StringBuilder().insert(-1, c); } catch (StringIndexOutOfBoundsException e) { return c.calls + 10; }
        return c.calls;
    }
    // a CharSequence of the program whose methods throw
    static class Digits implements CharSequence {
        public int length() { throw new IllegalStateException(); }
        public char charAt(int index) { return '1'; }
        public CharSequence subSequence(int start, int end) { return this; }
        public String toString() { return "11"; }
    }
    static class LocalizedException extends Exception {
        boolean called = false;
        public String getLocalizedMessage() { called = true; return "localized"; }
    }
    // Throwable.toString() calls getLocalizedMessage()
    public static int throwableToStringCallback() {
        LocalizedException e = new LocalizedException();
        e.toString();
        return e.called ? 1 : 0;
    }

    // ---------------------------------------------------------------------------------------------
    // string literals are interned

    static String literal() { return "interned"; }
    public static int literalIdentityPrecise() { return literal() == "interned" ? 1 : 0; }
    public static int literalDifferentPrecise() { return literal() == "other" ? 1 : 0; }
}
