import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.BeanWrapperImpl;

public final class ProviderFakes implements ProviderOverrides {
    private final Map<String, JsonNode> replies = new HashMap<>();
    private final ObjectMapper json;
    private final String domain;

    public ProviderFakes(ObjectMapper json, String domain) {
        this.json = json;
        this.domain = domain;
    }

    public void reply(String service, String document) throws IOException {
        replies.put(service, json.readTree(document));
    }

    private JsonNode requiredReply(String service) {
        var reply = replies.get(service);
        if (reply == null) throw new AssertionError("Unfaked cross-domain call " + service + " from " + domain);
        return reply;
    }

    @Override
    public boolean invoke(String caller, String service, Set<Object> confirmed, boolean query, List<Argument> arguments) {
        if (!domain.equals(caller)) return false;
        var reply = replies.get(service);
        // Without a fake the call goes to the real provider of the same application.
        if (reply == null) return false;
        var used = new HashSet<String>();
        for (var argument : arguments) {
            if (argument.participant() instanceof List<?> list) {
                String key = reply.has(argument.name()) ? argument.name() : "rows";
                if (reply.has(key)) {
                    if (!reply.path(key).isArray()) throw new AssertionError("Expected typed rows in fake " + service);
                    replace(list, reply.path(key), argument.elementType());
                    used.add(key);
                }
                if (query) {
                    confirmed.addAll(list);
                    if (!list.isEmpty()) confirmed.add(list);
                    else confirmed.remove(list);
                }
            } else {
                ObjectNode fields = json.createObjectNode();
                var bean = new BeanWrapperImpl(argument.participant());
                for (var member : reply.properties()) {
                    String name = member.getKey();
                    var value = member.getValue();
                    if ((argument.name().equalsIgnoreCase(name) || argument.elementType().getSimpleName().equalsIgnoreCase(name))
                            && value instanceof ObjectNode object) {
                        fields.setAll(object);
                        used.add(name);
                    } else if (bean.isWritableProperty(name)) {
                        fields.set(name, value);
                        used.add(name);
                    }
                }
                try {
                    json.readerForUpdating(argument.participant()).readValue(fields);
                } catch (IOException failure) {
                    throw new AssertionError("Invalid fake reply for " + service, failure);
                }
                if (query) confirmed.add(argument.participant());
            }
        }
        for (var member : reply.properties()) {
            if (!used.contains(member.getKey()))
                throw new AssertionError("Unknown result field " + member.getKey() + " in fake " + service);
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private void replace(List<?> list, JsonNode rows, Class<?> elementType) {
        var replacement = new ArrayList<>();
        rows.forEach(row -> replacement.add(json.convertValue(row, elementType)));
        var target = (List<Object>) list;
        target.clear();
        target.addAll(replacement);
    }

    @Override
    public List<Leg> transfers(String service) {
        var transfers = new ArrayList<Leg>();
        for (var move : requiredReply(service).path("transfers")) {
            var amount = move.path("amount");
            if (!amount.isNumber()) throw new AssertionError("Expected a numeric transfer amount for " + service);
            transfers.add(new Leg(move.path("from").asText(), move.path("to").asText(), amount.decimalValue()));
        }
        return transfers;
    }
}
