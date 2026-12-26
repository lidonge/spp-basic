import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.introspect.Annotated;
import com.fasterxml.jackson.databind.introspect.NopAnnotationIntrospector;
import com.fasterxml.jackson.databind.module.SimpleModule;
import java.time.LocalDate;
import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Strict Date and participant list decoding for HTTP input only. */
@Configuration
public class SppDateJsonWeb implements WebMvcConfigurer {
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    public @interface Items { }

    public static ObjectMapper requestMapper(ObjectMapper mapper) {
        return mapper.copy().registerModule(new SimpleModule("SppDateRequest") {
            @Override public void setupModule(SetupContext context) {
                super.setupModule(context);
                context.insertAnnotationIntrospector(new NopAnnotationIntrospector() {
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
