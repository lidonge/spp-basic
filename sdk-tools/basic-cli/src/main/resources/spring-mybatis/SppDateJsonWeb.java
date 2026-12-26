import com.fasterxml.jackson.databind.module.SimpleModule;
import java.time.LocalDate;
import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** The request bodies read a Date strictly (SppDateJson); the mapper that reads and writes stored facts is not touched. */
@Configuration
public class SppDateJsonWeb implements WebMvcConfigurer {
    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        for (int index = 0; index < converters.size(); index++) {
            if (!(converters.get(index) instanceof MappingJackson2HttpMessageConverter json)) continue;
            var strict = json.getObjectMapper().copy()
                    .registerModule(new SimpleModule("SppDateRequest").addDeserializer(LocalDate.class, new SppDateJson.Reader()));
            converters.set(index, new MappingJackson2HttpMessageConverter(strict));
        }
    }
}
