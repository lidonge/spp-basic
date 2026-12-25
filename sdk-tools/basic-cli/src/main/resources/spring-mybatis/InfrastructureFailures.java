import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.util.UrlPathHelper;

/**
 * Answers a request that failed because the database or the network failed, in the shape of the native target:
 * 503 with {@code Retry-After: 1}.
 *
 * <ul>
 * <li>{@code SPP_OUTCOME_UNKNOWN}: the database did not confirm a commit or a rollback (Spring's
 *     {@code TransactionSystemException}, which the JDBC transaction manager throws when the commit or the rollback
 *     call fails). The work may have been committed.</li>
 * <li>{@code SPP_INFRA_UNAVAILABLE}: the failure carries the evidence the native target uses (an {@code IOException}
 *     other than a Jackson one, a {@code TimeoutException}, a transient, recoverable or connection
 *     {@code SQLException}, or an SQLState of class 08, 53, 57 or 40), or, when no {@code SQLException} is in the
 *     chain at all, one of Spring's own connection and timeout failures
 *     ({@code DataAccessResourceFailureException}, {@code CannotCreateTransactionException},
 *     {@code QueryTimeoutException}). Other Spring data failures (a version conflict, a lock failure without such an
 *     SQLState, a constraint violation) are not answered here.</li>
 * </ul>
 * The unknown outcome wins when both are in the chain. The chain is followed through the causes and through the
 * application exception a failed rollback keeps; a circular chain ends.
 *
 * <p>The envelope route ({@code /api/...}) gets {@code {error, detail, retry}}, every other route a problem+json with
 * {@code code} and {@code retry}. {@code retry: "same-request-key"} only says that a resend must carry the same
 * {@code X-SPP-Request-Serial}; it does not make the resend safe: only a scenario that claims its request key meets
 * the earlier attempt, any other resend may run again. {@code detail} is the simple class name of the root cause,
 * never a message (a driver message names hosts, URLs and SQL text).
 *
 * <p>A resolver that returns {@code null} for anything else: a business rejection, an arithmetic rejection and
 * Spring MVC's own request failures (an unreadable body, a type mismatch, a servlet or error-response exception) keep
 * their handlers and statuses, whatever their causes; any other failure goes on unchanged. Its order is just below
 * the highest, so a resolver an edition registers at the highest order is asked first.
 */
@Component
public class InfrastructureFailures implements HandlerExceptionResolver, Ordered {
    public static final String OUTCOME_UNKNOWN = "SPP_OUTCOME_UNKNOWN";
    public static final String INFRA_UNAVAILABLE = "SPP_INFRA_UNAVAILABLE";

    /** What a failure means to the client: its code and the failure in the chain that showed it. */
    public record Verdict(String code, Throwable evidence, String detail) { }

    private static final Logger LOG = LoggerFactory.getLogger(InfrastructureFailures.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }

    @Override
    public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response, Object handler,
                                         Exception failure) {
        if (passedOn(failure)) return null;
        Verdict verdict = classify(failure);
        if (verdict == null) return null;
        // The container no longer logs the failure (it is answered here): one line, no message, for reconciliation.
        LOG.warn("Request answered 503 {} ({})", verdict.code(), verdict.evidence().getClass().getName());
        var body = new LinkedHashMap<String, Object>();
        boolean envelope = UrlPathHelper.defaultInstance.getPathWithinApplication(request).startsWith("/api/");
        if (envelope) {
            body.put("error", verdict.code());
            body.put("detail", verdict.detail());
        } else {
            body.put("type", "about:blank");
            body.put("title", "Service unavailable");
            body.put("status", HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            body.put("detail", verdict.detail());
            body.put("instance", request.getRequestURI());
            body.put("code", verdict.code());
        }
        body.put("retry", "same-request-key");
        try {
            byte[] bytes = JSON.writeValueAsBytes(body);
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setHeader("Retry-After", "1");
            response.setContentType(envelope ? "application/json" : "application/problem+json");
            response.setCharacterEncoding("UTF-8");
            response.getOutputStream().write(bytes);
            response.flushBuffer();
        } catch (IOException written) {
            return null; // the answer cannot be written: leave the failure to the other resolvers
        }
        return new ModelAndView();
    }

    /** Failures that keep their own handlers whatever their causes. */
    private static boolean passedOn(Exception failure) {
        return failure instanceof BusinessException || failure instanceof ArithmeticException
                || failure instanceof jakarta.servlet.ServletException
                || failure instanceof org.springframework.web.ErrorResponse
                || failure instanceof org.springframework.http.converter.HttpMessageConversionException
                || failure instanceof org.springframework.beans.TypeMismatchException
                || failure instanceof org.springframework.web.context.request.async.AsyncRequestNotUsableException;
    }

    /** The meaning of {@code failure}, or {@code null} when it is neither an unknown outcome nor unavailable. */
    public static Verdict classify(Throwable failure) {
        if (failure == null || failure instanceof BusinessException) return null;
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        var pending = new ArrayDeque<Throwable>();
        pending.add(failure);
        Throwable infrastructure = null, spring = null;
        boolean driver = false;
        while (!pending.isEmpty()) {
            Throwable at = pending.poll();
            if (!seen.add(at)) continue;
            if (at instanceof org.springframework.transaction.TransactionSystemException)
                return verdict(OUTCOME_UNKNOWN, at);
            if (infrastructure == null && infrastructure(at)) infrastructure = at;
            if (spring == null && springUnavailable(at)) spring = at;
            driver |= at instanceof java.sql.SQLException;
            if (at.getCause() != null) pending.add(at.getCause());
        }
        if (infrastructure != null) return verdict(INFRA_UNAVAILABLE, infrastructure);
        return spring != null && !driver ? verdict(INFRA_UNAVAILABLE, spring) : null;
    }

    /** The rule of the native target, node by node. */
    private static boolean infrastructure(Throwable at) {
        // Jackson's exceptions extend IOException but are data errors.
        if (at instanceof com.fasterxml.jackson.core.JsonProcessingException) return false;
        if (at instanceof IOException || at instanceof java.util.concurrent.TimeoutException
                || at instanceof java.sql.SQLTransientException || at instanceof java.sql.SQLRecoverableException
                || at instanceof java.sql.SQLNonTransientConnectionException) return true;
        if (at instanceof java.sql.SQLException sql && sql.getSQLState() != null) {
            String state = sql.getSQLState();
            // 08 connection, 53 insufficient resources, 57 operator intervention, 40 transaction rollback
            return state.startsWith("08") || state.startsWith("53") || state.startsWith("57") || state.startsWith("40");
        }
        return false;
    }

    /** Spring's own connection and timeout failures, used only when no driver exception says more. */
    private static boolean springUnavailable(Throwable at) {
        return at instanceof org.springframework.dao.DataAccessResourceFailureException
                || at instanceof org.springframework.transaction.CannotCreateTransactionException
                || at instanceof org.springframework.dao.QueryTimeoutException;
    }

    private static Verdict verdict(String code, Throwable evidence) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable root = evidence;
        while (seen.add(root) && root.getCause() != null && !seen.contains(root.getCause())) root = root.getCause();
        return new Verdict(code, evidence, root.getClass().getSimpleName());
    }
}
