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
 *     {@code QueryTimeoutException}). Other driver failures are internal errors.</li>
 * </ul>
 * The unknown outcome wins when both are in the chain. The chain is followed through the causes; a circular chain
 * ends.
 *
 * <p>The envelope route ({@code /api/...}) gets {@code {error, detail, retry}}, every other route a problem+json with
 * {@code code} and {@code retry}. {@code retry: "same-request-key"} only says that a resend must carry the same
 * {@code X-SPP-Request-Serial}; it does not make the resend safe: only a scenario that claims its request key meets
 * the earlier attempt, any other resend may run again. {@code detail} is the simple class name of the root cause,
 * never a message (a driver message names hosts, URLs and SQL text).
 *
 * <p>Business and arithmetic rejections and MVC request errors keep their handlers. Unclassified failures are
 * logged and answered with a fixed JSON error. An edition resolver at the highest order is asked first.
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
        // Servlet and converter failures describe the HTTP exchange, not an unreachable data store.
        Verdict verdict = failure instanceof jakarta.servlet.ServletException
                || failure instanceof org.springframework.http.converter.HttpMessageConversionException ? null : classify(failure);
        if (verdict == null) {
            String code = rejectionCode(failure);
            if (code == null) LOG.error("Request failed with an internal error", failure);
            return write(response, code == null ? 500 : 400, "application/json",
                    java.util.Map.of("error", code == null ? "INTERNAL_ERROR" : code));
        }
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
        return write(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                envelope ? "application/json" : "application/problem+json", body);
    }

    private static ModelAndView write(HttpServletResponse response, int status, String contentType, Object body) {
        try {
            byte[] bytes = JSON.writeValueAsBytes(body);
            response.setStatus(status);
            if (status == 503) response.setHeader("Retry-After", "1");
            response.setContentType(contentType);
            response.setCharacterEncoding("UTF-8");
            response.getOutputStream().write(bytes);
            response.flushBuffer();
        } catch (IOException written) {
            return null; // the answer cannot be written: leave the failure to the other resolvers
        }
        return new ModelAndView();
    }

    /** Plain adapter failures carry a stable code before any diagnostic text. */
    private static String rejectionCode(Exception failure) {
        if (!(failure instanceof RuntimeException) || failure.getMessage() == null) return null;
        String message = failure.getMessage();
        int colon = message.indexOf(':');
        String code = colon < 0 ? message : message.substring(0, colon);
        return switch (code) {
            case "SPP_REQUEST_ALREADY_COMPLETED", "PERSISTENCE_VERSION_CONFLICT", "PERSISTENCE_NOT_FOUND",
                 "LOCAL_COLLECTION_IDENTITY_DUPLICATE", "PARTICIPANT_APPEND_REQUIRES_VALUES",
                 "QUANTUM_TRANSFER_INVALID_AMOUNT", "QUANTUM_AMOUNT_ARITHMETIC", "QUANTUM_AMOUNT_SCALE" -> code;
            default -> null;
        };
    }

    /** Failures that keep their own handlers whatever their causes. */
    private static boolean passedOn(Exception failure) {
        // Some runtime invariants travel through the same transaction machinery as business rejections.
        if (failure instanceof BusinessException rejected) {
            if (rejected.isCheckRejection()) return true;
            return switch (String.valueOf(rejected.getMessage())) {
                case "LOCAL_PROVIDER_COLLECTION_IDENTITY_DUPLICATE", "MEMBER_SHARED_WITHOUT_GLOBAL_KEY",
                    "MEMBER_TRANSACTION_REQUIRED", "PERSISTENCE_READ_REVISION_REQUIRED" -> false;
                default -> true;
            };
        }
        return failure instanceof ArithmeticException
                || failure instanceof org.springframework.web.ErrorResponse response && response.getStatusCode().is4xxClientError()
                || failure instanceof org.springframework.http.converter.HttpMessageNotReadableException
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
