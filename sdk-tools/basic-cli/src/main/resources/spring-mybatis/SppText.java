import java.lang.reflect.Array;
import java.nio.charset.Charset;
import java.math.BigDecimal;
import java.util.Objects;

/**
 * Runtime of the SPP string operators (string operators v1). Lengths and indexes count Unicode code points; nothing
 * depends on the default Locale. A null String operand is the empty text unless stated otherwise.
 */
public final class SppText {
    private SppText() { }

    private static String text(String value) { return value == null ? "" : value; }

    /** {@code s.length}: code points, null is 0. */
    public static int length(String value) {
        return value == null ? 0 : value.codePointCount(0, value.length());
    }

    /** {@code s.lower}: ASCII A-Z become a-z, every other character is unchanged; null is the empty text. */
    public static String lower(String value) {
        if (value == null) return "";
        StringBuilder out = null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 'A' && c <= 'Z') { if (out == null) out = new StringBuilder(value); out.setCharAt(i, (char) (c + 32)); }
        }
        return out == null ? value : out.toString();
    }

    /** {@code s.upper}: ASCII a-z become A-Z, every other character is unchanged; null is the empty text. */
    public static String upper(String value) {
        if (value == null) return "";
        StringBuilder out = null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 'a' && c <= 'z') { if (out == null) out = new StringBuilder(value); out.setCharAt(i, (char) (c - 32)); }
        }
        return out == null ? value : out.toString();
    }

    /** {@code s.isDigital}: strict ASCII decimal number {@code -?d+(.d+)?}. */
    public static boolean isDigital(String value) {
        if (value == null || value.isEmpty()) return false;
        int i = value.charAt(0) == '-' ? 1 : 0;
        int digits = 0;
        while (i < value.length() && ascii(value.charAt(i))) { i++; digits++; }
        if (digits == 0) return false;
        if (i == value.length()) return true;
        if (value.charAt(i) != '.') return false;
        i++;
        int fraction = 0;
        while (i < value.length() && ascii(value.charAt(i))) { i++; fraction++; }
        return fraction > 0 && i == value.length();
    }

    private static boolean ascii(char c) { return c >= '0' && c <= '9'; }

    /** {@code #s}: the exact decimal value of the text; the scale is the number of written fraction digits. */
    public static BigDecimal number(String value) {
        if (!isDigital(value)) throw BusinessException.textFailure("SPP_TEXT_NOT_NUMBER", "Not a decimal number: " + quote(value));
        return new BigDecimal(value);
    }

    /** An integer target of an expression that uses {@code #}: a fractional value is not a number of that type. */
    public static BigDecimal integral(BigDecimal value) {
        if (value == null) return null;
        if (value.signum() != 0 && value.stripTrailingZeros().scale() > 0)
            throw BusinessException.textFailure("SPP_TEXT_NOT_NUMBER", "Not an integer: " + value.toPlainString());
        return value;
    }

    /** {@code a ~= b}: {@code ==} after folding ASCII A-Z to a-z. */
    public static boolean equalsAsciiIgnoreCase(String left, String right) {
        if (left == null || right == null) return left == right;
        if (left.length() != right.length()) return false;
        for (int i = 0; i < left.length(); i++) {
            char a = left.charAt(i), b = right.charAt(i);
            if (a != b && fold(a) != fold(b)) return false;
        }
        return true;
    }

    private static char fold(char c) { return c >= 'A' && c <= 'Z' ? (char) (c + 32) : c; }

    /** {@code s[from:to]}; a null bound means the start or the end of the text. */
    public static String slice(String value, BigDecimal from, BigDecimal to) {
        String text = text(value);
        int length = length(text);
        int start = from == null ? 0 : index(from);
        int end = to == null ? length : index(to);
        if (start < 0 || end > length || start > end)
            throw BusinessException.textFailure("SPP_TEXT_RANGE", "Range [" + start + ":" + end + "] outside text of length " + length);
        return text.substring(text.offsetByCodePoints(0, start), text.offsetByCodePoints(0, end));
    }

    /** {@code s[i]}: the code point at i as a String. */
    public static String at(String value, BigDecimal index) {
        String text = text(value);
        int i = index(index);
        int length = length(text);
        if (i < 0 || i >= length)
            throw BusinessException.textFailure("SPP_TEXT_RANGE", "Index " + i + " outside text of length " + length);
        int offset = text.offsetByCodePoints(0, i);
        return text.substring(offset, text.offsetByCodePoints(offset, 1));
    }

    private static int index(BigDecimal index) {
        if (index == null) throw BusinessException.textFailure("SPP_TEXT_RANGE", "Null index");
        try {
            return index.intValueExact();
        } catch (ArithmeticException notInteger) {
            throw BusinessException.textFailure("SPP_TEXT_RANGE", "Index " + index.toPlainString() + " is not an integer");
        }
    }

    /** {@code a in b} with a String b: a is a contiguous part of b. */
    public static boolean contains(String whole, String part) {
        return text(whole).contains(text(part));
    }

    /** {@code a in b} with an array b: some element equals a (numbers by value). */
    public static boolean member(Object collection, Object value) {
        if (collection == null) return false;
        if (collection instanceof Iterable<?> values) {
            for (Object element : values) if (same(element, value)) return true;
            return false;
        }
        if (collection.getClass().isArray()) {
            for (int i = 0; i < Array.getLength(collection); i++) if (same(Array.get(collection, i), value)) return true;
            return false;
        }
        throw new IllegalArgumentException("PARTICIPANT_COLLECTION_REQUIRED");
    }

    private static boolean same(Object element, Object value) {
        if (element instanceof Number a && value instanceof Number b)
            return new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString())) == 0;
        if (element instanceof Character c && value instanceof String s) return s.equals(String.valueOf(c));
        if (element instanceof Enum<?> member && value instanceof String s) return member.name().equals(s) || member.toString().equals(s);
        return Objects.equals(element, value);
    }

    private static String quote(String value) { return value == null ? "null" : "\"" + value + "\""; }
    public static String canonicalBlank(String value, boolean readNull, boolean readEmpty, boolean readSpaces,
                                        String canonical) {
        return matches(value, readNull, readEmpty, readSpaces) ? canonical : value;
    }

    /** Normalizes the null representation when APP accepts it at an ordering comparison with BLANK. */
    public static String orderingValue(String value) {
        return value == null ? "" : value;
    }

    public static boolean matches(String value, boolean readNull, boolean readEmpty, boolean readSpaces) {
        if (value == null) return readNull;
        if (value.isEmpty()) return readEmpty;
        return readSpaces && value.chars().allMatch(character -> character == ' ');
    }

    public enum Collation { BINARY, EBCDIC }

    public static int compareText(String left, String right, Collation collation) {
        if (left == null || right == null) {
            throw BusinessException.textFailure("SPP_TEXT_NULL", "String ordering requires non-null operands.");
        }
        int leftOffset = 0;
        int rightOffset = 0;
        while (leftOffset < left.length() || rightOffset < right.length()) {
            int a = ' ';
            int b = ' ';
            if (leftOffset < left.length()) {
                a = left.codePointAt(leftOffset);
                leftOffset += Character.charCount(a);
            }
            if (rightOffset < right.length()) {
                b = right.codePointAt(rightOffset);
                rightOffset += Character.charCount(b);
            }
            int comparison = collation == Collation.EBCDIC
                    ? Integer.compare(Ibm037.rank(a), Ibm037.rank(b))
                    : Integer.compare(a, b);
            if (comparison != 0) return comparison;
        }
        return 0;
    }

    private static final class Ibm037 {
        private static final int SIZE = 256;
        private static final int[] RANKS = ranks();

        private static int rank(int codePoint) {
            if (codePoint < RANKS.length && RANKS[codePoint] >= 0) return RANKS[codePoint];
            return SIZE + codePoint;
        }

        private static int[] ranks() {
            // IBM-037 is a single-byte code page whose characters are all in Latin-1.
            var charset = Charset.forName("IBM037");
            int[] ranks = new int[SIZE];
            java.util.Arrays.fill(ranks, -1);
            for (int value = 0; value < SIZE; value++) {
                int codePoint = new String(new byte[] {(byte) value}, charset).codePointAt(0);
                ranks[codePoint] = value;
            }
            return ranks;
        }
    }
}
