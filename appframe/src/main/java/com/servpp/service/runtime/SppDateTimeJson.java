package com.servpp.service.runtime;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import java.io.IOException;
import java.time.Instant;

/**
 * JSON of a DateTime field: the one decoding layer of every native request, whether it comes from the HTTP entry or the
 * .spptest runner. Text must be exactly YYYY-MM-DDTHH:MM:SS(.S{1,3})?Z; anything else (a number, an offset, a missing
 * part) rejects with SPP_DATETIME_INVALID ({@link #rejection}). Output is always YYYY-MM-DDTHH:MM:SS.SSSZ.
 */
public final class SppDateTimeJson {
    private SppDateTimeJson() { }

    public static final class Writer extends JsonSerializer<Instant> {
        @Override public void serialize(Instant value, JsonGenerator out, SerializerProvider provider) throws IOException {
            out.writeString(SppDateTimes.text(value));
        }
    }

    public static final class Reader extends JsonDeserializer<Instant> {
        @Override public Instant deserialize(JsonParser in, DeserializationContext context) throws IOException {
            if (in.currentToken() == JsonToken.VALUE_NULL) return null;
            if (in.currentToken() != JsonToken.VALUE_STRING)
                throw new DateRejection(SppDateTimes.INVALID, "A DateTime is a text YYYY-MM-DDTHH:MM:SS(.SSS)Z, not " + in.currentToken());
            return SppDateTimes.parse(in.getText());
        }
    }

    /**
     * The Writer and the Reader for every Instant a mapper meets, whatever annotations a model carries: for the runtime's
     * own mappers (stored facts, role projections), where Jackson's default would write epoch seconds that the strict
     * Reader of a generated model refuses.
     */
    public static com.fasterxml.jackson.databind.Module module() {
        return new com.fasterxml.jackson.databind.module.SimpleModule("SppDateTime")
                .addSerializer(Instant.class, new Writer())
                .addDeserializer(Instant.class, new Reader());
    }

    /** The DateTime rejection behind a decoding failure, or null when the request failed for another reason. */
    public static DateRejection rejection(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause())
            if (cause instanceof DateRejection rejection) return rejection;
        return null;
    }
}
