package com.servpp.service.runtime;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.databind.introspect.Annotated;
import com.fasterxml.jackson.databind.introspect.AnnotatedMember;
import com.fasterxml.jackson.databind.introspect.AnnotatedMethod;
import com.fasterxml.jackson.databind.introspect.NopAnnotationIntrospector;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.servpp.service.numeric.DecimalNumericAdapter;
import com.servpp.service.numeric.ExactNumbers;
import com.servpp.service.numeric.NumericAdapter;
import com.servpp.service.numeric.NumericAdapters;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.LocalDate;

/**
 * Request-side reading of a Date: text exactly YYYY-MM-DD that is a real calendar day (the rule of {@link SppDates#parse});
 * a number, an array, a timed or offset text, or "" rejects with SPP_DATE_INVALID; null stays empty. Install it only on
 * the mapper that decodes caller input, never on a mapper that reads stored facts.
 */
public final class SppDateJson {
    private SppDateJson() { }

    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    public @interface Decimal {
        int precision();
        int scale();
        RoundingMode mode();
        Class<? extends NumericAdapter<?>> adapter() default DecimalNumericAdapter.class;
    }

    /** Check the original decimal before any physical conversion can discard digits. */
    public static <T> T requestDecimal(BigDecimal input, int precision, int scale, RoundingMode mode,
                                       Class<T> target, Class<? extends NumericAdapter<?>> adapter) {
        BigDecimal value = ExactNumbers.specification(input, precision, scale, mode);
        if (value == null) return null;
        if (adapter != DecimalNumericAdapter.class)
            return target.cast(NumericAdapters.resolve(adapter).literal(value.toPlainString()));
        if (target == BigDecimal.class) return target.cast(value);
        if (target == BigInteger.class) return target.cast(value.toBigIntegerExact());
        if (target == Long.class) return target.cast(ExactNumbers.integral(value, "long"));
        if (target == Integer.class) return target.cast((int) ExactNumbers.integral(value, "int"));
        if (target == Short.class) return target.cast((short) ExactNumbers.integral(value, "short"));
        if (target == Double.class) return target.cast(ExactNumbers.doubleExact(value));
        if (target == Float.class) return target.cast(ExactNumbers.floatExact(value));
        throw new IllegalArgumentException("Unsupported physical decimal type " + target.getName());
    }

    private static Object decimalConverter(Annotated member, boolean elements) {
        var type = member.getAnnotation(Decimal.class);
        if (type == null) return null;
        // Jackson merges field annotations into the setter, whose return type is void.
        var property = member instanceof AnnotatedMethod method && method.getParameterCount() == 1
                ? method.getParameterType(0) : member.getType();
        if (property.isContainerType() != elements) return null;
        Class<?> target = (elements ? property.getContentType() : property).getRawClass();
        return new com.fasterxml.jackson.databind.util.StdConverter<BigDecimal, Object>() {
            @Override public Object convert(BigDecimal value) {
                return requestDecimal(value, type.precision(), type.scale(), type.mode(), target, type.adapter());
            }
        };
    }

    public static final class Reader extends JsonDeserializer<LocalDate> {
        @Override public LocalDate deserialize(JsonParser in, DeserializationContext context) throws IOException {
            if (in.currentToken() == JsonToken.VALUE_NULL) return null;
            if (in.currentToken() != JsonToken.VALUE_STRING)
                throw new DateRejection(DateRejection.INVALID, "A Date is a text YYYY-MM-DD, not " + in.currentToken());
            return SppDates.parse(in.getText());
        }
        @Override public LocalDate getNullValue(DeserializationContext context) { return null; }
    }

    /** Date, decimal and participant list rules for a request-side mapper copy. */
    public static com.fasterxml.jackson.databind.Module module() {
        return new SimpleModule("SppDateRequest") {
            @Override public void setupModule(SetupContext context) {
                super.setupModule(context);
                context.insertAnnotationIntrospector(new NopAnnotationIntrospector() {
                    @Override public Object findDeserializationConverter(Annotated member) {
                        return decimalConverter(member, false);
                    }

                    @Override public Object findDeserializationContentConverter(AnnotatedMember member) {
                        return decimalConverter(member, true);
                    }

                    @Override public JsonSetter.Value findSetterInfo(Annotated member) {
                        return member.hasAnnotation(ParticipantCollections.Items.class)
                                ? JsonSetter.Value.forContentNulls(Nulls.FAIL) : null;
                    }
                });
            }
        }.addDeserializer(LocalDate.class, new Reader());
    }
}
