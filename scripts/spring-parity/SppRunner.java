import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servpp.generated.Application;
import com.servpp.generated.BusinessException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

/** Adapts the original JSON-line differential runner protocol to emitted scenario beans. */
public final class SppRunner {
    public static void main(String[] args) throws Exception {
        String domain = args[0];
        try (var context = new SpringApplicationBuilder(Application.class)
                    .web(WebApplicationType.NONE)
                    .properties("spp.web-startup.enabled=false", "logging.level.root=ERROR")
                    .run();
             var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            var mapper = context.getBean(ObjectMapper.class);
            var methods = new HashMap<String, Method>();
            for (String line; (line = input.readLine()) != null;) {
                JsonNode envelope = mapper.readTree(line);
                String name = envelope.required("scenario").asText();
                String service = Character.toUpperCase(name.charAt(0)) + name.substring(1) + "Service";
                Method method = methods.get(name);
                if (method == null) {
                    Class<?> owner = Class.forName("com.servpp.generated." + domain + "." + service);
                    method = java.util.Arrays.stream(owner.getMethods()).filter(candidate -> candidate.getName().equals(name))
                            .findFirst().orElseThrow();
                    methods.put(name, method);
                }

                JsonNode request = envelope.required("request");
                var components = method.getReturnType().getRecordComponents();
                // The request record can end with the APP header, which the service obtains from WebCallContext.
                Object[] values = new Object[method.getParameterCount()];
                Object requestValue = mapper.treeToValue(request, method.getReturnType());
                for (int index = 0; index < values.length; index++)
                    values[index] = components[index].getAccessor().invoke(requestValue);
                ObjectNode result;
                try {
                    result = mapper.valueToTree(method.invoke(context.getBean(method.getDeclaringClass()), values));
                } catch (InvocationTargetException failure) {
                    if (!(failure.getCause() instanceof BusinessException rejection)) throw failure;
                    Object participants = rejection.getParticipants();
                    result = mapper.valueToTree(participants == null ? requestValue : participants);
                    result.put("_rejected", rejection.getMessage());
                }
                System.out.println("@RESULT " + mapper.writeValueAsString(result));
            }
        }
    }
}
