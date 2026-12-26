package com.servpp.service.runtime;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.module.SimpleModule;
import java.io.IOException;
import java.time.LocalDate;

/**
 * Request-side reading of a Date: text exactly YYYY-MM-DD that is a real calendar day (the rule of {@link SppDates#parse});
 * a number, an array, a timed or offset text, or "" rejects with SPP_DATE_INVALID; null stays empty. Install it only on
 * the mapper that decodes caller input, never on a mapper that reads stored facts.
 */
public final class SppDateJson {
    private SppDateJson() { }

    public static final class Reader extends JsonDeserializer<LocalDate> {
        @Override public LocalDate deserialize(JsonParser in, DeserializationContext context) throws IOException {
            if (in.currentToken() == JsonToken.VALUE_NULL) return null;
            if (in.currentToken() != JsonToken.VALUE_STRING)
                throw new DateRejection(DateRejection.INVALID, "A Date is a text YYYY-MM-DD, not " + in.currentToken());
            return SppDates.parse(in.getText());
        }
        @Override public LocalDate getNullValue(DeserializationContext context) { return null; }
    }

    /** The strict Date reader for a request-side mapper copy. */
    public static com.fasterxml.jackson.databind.Module module() {
        return new SimpleModule("SppDateRequest").addDeserializer(LocalDate.class, new Reader());
    }
}
