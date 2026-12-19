import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.runtime.InvocationContext;
import com.servpp.service.technical.ReadSource;
import com.servpp.service.transaction.ScenarioCommitEvidence;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Adapts the Spring scenario entry and rejection to the shared Java technical frame. */
public final class ScenarioTechnicalHooks {
    private ScenarioTechnicalHooks() {}

    public static <T> T invoke(Class<T> resultType, T request,
                               BiFunction<Object[], Function<ReadSource, Object>, Object> intercept,
                               Supplier<T> body) {
        var previous = BusinessChecks.scenarioResult();
        try {
            if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                    && attributes.getResponse() != null) {
                var web = WebCallContext.from(attributes.getRequest(), attributes.getResponse());
                return InvocationContext.remote(InvocationContext.Origin.valueOf(web.origin()), web.callerId(),
                        web.requestSerialNumber(), () -> dispatch(resultType, request, intercept, body));
            }
            return dispatch(resultType, request, intercept, body);
        } finally {
            BusinessChecks.restoreScenarioResult(previous);
        }
    }

    private static <T> T dispatch(Class<T> resultType, T request,
                                  BiFunction<Object[], Function<ReadSource, Object>, Object> intercept,
                                  Supplier<T> body) {
        BusinessException[] rejection = new BusinessException[1];
        Object result = intercept.apply(new Object[]{request}, source -> {
            try {
                return body.get();
            } catch (BusinessException failure) {
                if (!failure.isBusinessRejection() || failure.getSuppressed().length != 0) throw failure;
                rejection[0] = failure;
                BusinessChecks.restoreScenarioResult(new BusinessChecks.Result(false, failure.getMessage()));
                return request;
            }
        });
        // The frame has delivered after. Preserve Spring's existing rejection path.
        if (rejection[0] != null) throw rejection[0];
        var business = BusinessChecks.scenarioResult();
        if (!business.passed()) throw BusinessException.checkRejection(business.code());
        return resultType.cast(result);
    }

    public static void observeCommit() {
        Runnable committed = ScenarioCommitEvidence.bind(ScenarioCommitEvidence::committed);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { committed.run(); }
        });
    }
}
