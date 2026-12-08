import java.util.UUID;

public final class NumberService {
    private NumberService() { }

    public static String assign(String current, String prefix) {
        if (current != null && !current.isBlank()) return current;
        return prefix + "-" + UUID.randomUUID();
    }
}
