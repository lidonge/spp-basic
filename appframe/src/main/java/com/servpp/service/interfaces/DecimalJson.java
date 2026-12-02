package com.servpp.service.interfaces;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

/**
 * Money on the wire: a BigDecimal travels as a plain decimal with its scale preserved (120.00 stays 120.00, never
 * 1.2E+2), in both directions. Every JSON path of the APP/PHY adapters (requests, responses, payloads, rejection
 * bodies, path and query values) goes through a mapper configured here.
 */
public final class DecimalJson {
    private DecimalJson() { }

    /** A copy of the mapper that keeps BigDecimal scale when writing, parsing and building trees. */
    public static ObjectMapper configure(ObjectMapper mapper) {
        ObjectMapper copy = mapper.copy()
                .configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true)
                .configure(JsonGenerator.Feature.WRITE_BIGDECIMAL_AS_PLAIN, true);
        JsonNodeFeature stripZeros;
        try {
            stripZeros = JsonNodeFeature.valueOf("STRIP_TRAILING_BIGDECIMAL_ZEROES");
        } catch (IllegalArgumentException unavailable) {
            // Jackson 2.15 applications select the same behavior through the node factory.
            return copy.setNodeFactory(JsonNodeFactory.withExactBigDecimals(true));
        }
        return copy.configure(stripZeros, false);
    }

    /** Text of a scalar for a path or query value; decimals as plain strings. */
    public static String text(JsonNode value) {
        return value.isBigDecimal() ? value.decimalValue().toPlainString() : value.asText();
    }
}
