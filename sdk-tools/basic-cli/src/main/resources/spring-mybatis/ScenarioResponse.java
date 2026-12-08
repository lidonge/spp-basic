import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.function.Supplier;

/** Response envelope for a scenario entry with the standard participant mapping. */
public record ScenarioResponse<T>(T participants, Object result, boolean replayed) {
    private record Result(String technicalStatus) {}
    private record AppResult(@JsonProperty("AppHeader") Object appHeader) {}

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
