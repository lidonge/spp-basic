import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.introspect.Annotated;
import com.fasterxml.jackson.databind.introspect.AnnotatedMember;
import com.fasterxml.jackson.databind.introspect.AnnotatedMethod;
import com.fasterxml.jackson.databind.introspect.NopAnnotationIntrospector;
import com.fasterxml.jackson.databind.module.SimpleModule;
import java.time.LocalDate;
import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Strict Date, declared decimal and participant list decoding for HTTP input only. */
@Configuration
public class SppDateJsonWeb implements WebMvcConfigurer {
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    public @interface Decimal {
        int precision();
        int scale();
        java.math.RoundingMode mode();
    }

    private static Object decimalConverter(Annotated member, boolean elements) {
        var type = member.getAnnotation(Decimal.class);
        if (type == null) return null;
        // Jackson merges field annotations into the setter, whose return type is void.
        var property = member instanceof AnnotatedMethod method && method.getParameterCount() == 1
                ? method.getParameterType(0) : member.getType();
        if (property.isContainerType() != elements) return null;
        return new com.fasterxml.jackson.databind.util.StdConverter<java.math.BigDecimal, java.math.BigDecimal>() {
            @Override public java.math.BigDecimal convert(java.math.BigDecimal value) {
                return SppMath.specification(value, type.precision(), type.scale(), type.mode());
            }
        };
    }

    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    public @interface Items { }

    public static ObjectMapper requestMapper(ObjectMapper mapper) {
        return mapper.copy().registerModule(new SimpleModule("SppDateRequest") {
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
                        return member.hasAnnotation(Items.class) ? JsonSetter.Value.forContentNulls(Nulls.FAIL) : null;
                    }
                });
            }
        }.addDeserializer(LocalDate.class, new SppDateJson.Reader()));
    }

    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        for (int index = 0; index < converters.size(); index++) {
            if (!(converters.get(index) instanceof MappingJackson2HttpMessageConverter json)) continue;
            var strict = requestMapper(json.getObjectMapper());
            converters.set(index, new MappingJackson2HttpMessageConverter(strict));
        }
    }
}
