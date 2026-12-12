package com.servpp.service.interfaces;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.DeserializationConfig;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.deser.BeanDeserializerModifier;
import com.fasterxml.jackson.databind.deser.std.DelegatingDeserializer;
import com.fasterxml.jackson.core.JsonParser;
import java.io.IOException;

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
        copy.registerModule(new SimpleModule("spp-numeric-defaults").setDeserializerModifier(new NumericDefaultsModifier()));
        JsonNodeFeature stripZeros;
        try {
            stripZeros = JsonNodeFeature.valueOf("STRIP_TRAILING_BIGDECIMAL_ZEROES");
        } catch (IllegalArgumentException unavailable) {
            // Jackson 2.15 applications select the same behavior through the node factory.
            return copy.setNodeFactory(JsonNodeFactory.withExactBigDecimals(true));
        }
        return copy.configure(stripZeros, false);
    }

    /** A participant read from a request has zero in every numeric fact the request leaves out. */
    private static final class NumericDefaultsModifier extends BeanDeserializerModifier {
        @Override public JsonDeserializer<?> modifyDeserializer(DeserializationConfig config, BeanDescription description,
                                                                JsonDeserializer<?> deserializer) {
            return description.getBeanClass().getPackageName().endsWith(".model")
                    ? new Defaulting(deserializer) : deserializer;
        }
    }

    private static final class Defaulting extends DelegatingDeserializer {
        Defaulting(JsonDeserializer<?> delegatee) { super(delegatee); }
        @Override protected JsonDeserializer<?> newDelegatingInstance(JsonDeserializer<?> newDelegatee) {
            return new Defaulting(newDelegatee);
        }
        @Override public Object deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            return com.servpp.service.numeric.NumericDefaults.fill(super.deserialize(parser, context));
        }
        @Override public Object deserialize(JsonParser parser, DeserializationContext context, Object intoValue)
                throws IOException {
            return com.servpp.service.numeric.NumericDefaults.fill(super.deserialize(parser, context, intoValue));
        }
    }

    /** Text of a scalar for a path or query value; decimals as plain strings. */
    public static String text(JsonNode value) {
        return value.isBigDecimal() ? value.decimalValue().toPlainString() : value.asText();
    }
}
