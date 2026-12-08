import java.util.UUID;

final class NumberService {
    private NumberService() { }

    static String assign(String current, String prefix) {
        if (current != null && !current.isBlank()) return current;
        return prefix + "-" + UUID.randomUUID();
    }
}
