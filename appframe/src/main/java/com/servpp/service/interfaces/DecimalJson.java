package com.servpp.service.interfaces;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;

/**
 * Money on the wire: a BigDecimal travels as a plain decimal with its scale preserved (120.00 stays 120.00, never
 * 1.2E+2), in both directions. Every JSON path of the APP/PHY adapters (requests, responses, payloads, rejection
 * bodies, path and query values) goes through a mapper configured here.
 */
public final class DecimalJson {
    private DecimalJson() { }

    /** A copy of the mapper that keeps BigDecimal scale when writing, parsing and building trees. */
    public static ObjectMapper configure(ObjectMapper mapper) {
        return mapper.copy()
                .configure(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES, false)
                .configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true)
                .configure(JsonGenerator.Feature.WRITE_BIGDECIMAL_AS_PLAIN, true);
    }

    /** Text of a scalar for a path or query value; decimals as plain strings. */
    public static String text(JsonNode value) {
        return value.isBigDecimal() ? value.decimalValue().toPlainString() : value.asText();
    }
}
