import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

public interface ProviderOverrides {
    record Argument(String name, Object participant, Class<?> elementType) { }

    record Leg(String from, String to, BigDecimal amount) {
        public int member(String collection, String source, String destination) {
            String prefix = Pattern.quote(collection) + "\\[(\\d+)]\\.";
            var matchFrom = Pattern.compile(prefix + Pattern.quote(source)).matcher(from);
            var matchTo = Pattern.compile(prefix + Pattern.quote(destination)).matcher(to);
            if (!matchFrom.matches() || !matchTo.matches() || !matchFrom.group(1).equals(matchTo.group(1)))
                throw new IllegalArgumentException("Fake transfer does not match the provider movement: " + from + " -> " + to);
            return Integer.parseInt(matchFrom.group(1));
        }
    }

    boolean invoke(String caller, String service, Set<Object> confirmed, boolean query, List<Argument> arguments);

    /** A null return selects the declared provider computation. */
    List<Leg> transfers(String service);
}
