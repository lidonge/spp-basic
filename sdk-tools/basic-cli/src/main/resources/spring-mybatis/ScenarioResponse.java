import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Response envelope for a scenario entry with the standard participant mapping. */
public record ScenarioResponse<T>(T participants, Object result, boolean replayed) {
    private record Result(String technicalStatus) {}
    private record AppResult(@JsonProperty("AppHeader") Object appHeader) {}

    // The controller supplies the same header and presentation mapping for both receipt and normal reply.
    static final ThreadLocal<Consumer<ScenarioResponse<?>>> receipt = new ThreadLocal<>();
    private static final ThreadLocal<Consumer<Object>> checkpoint = new ThreadLocal<>();

    public static void checkpoint(Object participants) {
        var save = checkpoint.get();
        if (save != null) save.accept(participants);
    }

    public static <P, T> ScenarioResponse<T> dispatch(Object request, boolean hasOutputHeader,
            Class<P> type, Supplier<P> action, Function<P, T> present) {
        var save = receipt.get();
        if (save != null) {
            Object result = hasOutputHeader ? new AppResult(null) : new Result(null);
            checkpoint.set(value -> save.accept(new ScenarioResponse<>(present.apply(type.cast(value)), result, false)));
        }
        try {
            return dispatch(request, hasOutputHeader, () -> present.apply(action.get()));
        } finally {
            checkpoint.remove();
        }
    }

    public static <T> ScenarioResponse<T> dispatch(Object request, boolean hasOutputHeader, Supplier<T> action) {
        Object result = hasOutputHeader ? new AppResult(null) : new Result(null);
        try {
            return new ScenarioResponse<>(action.get(), result, false);
        } catch (BusinessException rejected) {
            throw rejected.withParticipants(request).withResult(result);
        } catch (ArithmeticException rejected) {
            throw new BusinessException("QUANTUM_AMOUNT_ARITHMETIC").withParticipants(request).withResult(result);
        }
    }
}
