import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import java.io.IOException;
import java.time.DateTimeException;
import java.time.LocalDate;

/**
 * A Date a caller sends: text exactly YYYY-MM-DD that is a real calendar day. A number, an array, a timed or offset
 * text, "" or a day that does not exist rejects with SPP_DATE_INVALID; null stays empty. Only the request-side reader
 * (SppDateJsonWeb) and the route decoders use it; stored facts are read by the project's own mappers.
 */
public final class SppDateJson {
    private SppDateJson() { }

    public static LocalDate parse(String text) {
        if (text == null) return null;
        if (text.length() != 10) throw new BusinessException("SPP_DATE_INVALID");
        try { return LocalDate.parse(text); }
        catch (DateTimeException invalid) { throw new BusinessException("SPP_DATE_INVALID"); }
    }

    public static final class Reader extends JsonDeserializer<LocalDate> {
        @Override public LocalDate deserialize(JsonParser in, DeserializationContext context) throws IOException {
            if (in.currentToken() == JsonToken.VALUE_NULL) return null;
            if (in.currentToken() != JsonToken.VALUE_STRING) throw new BusinessException("SPP_DATE_INVALID");
            return parse(in.getText());
        }
        @Override public LocalDate getNullValue(DeserializationContext context) { return null; }
    }

    /** The Date or decimal rejection behind a request that could not be read, or null. */
    public static String rejection(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause())
            if (cause instanceof BusinessException rejected && ("SPP_DATE_INVALID".equals(rejected.getMessage())
                    || "QUANTUM_AMOUNT_ARITHMETIC".equals(rejected.getMessage()))) return rejected.getMessage();
        return null;
    }
}
