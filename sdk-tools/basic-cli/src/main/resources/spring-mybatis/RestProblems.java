import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

public final class RestProblems {
    private RestProblems() {}

    /** Wire representation of ProblemDetail with the application code extension. */
    public record Problem(String type, String title, int status, String detail, String instance, String code) {}

    public static int status(String code, int configuredFallback) {
        if (configuredFallback != 0) return configuredFallback;
        if (code.equals("PERSISTENCE_NOT_FOUND")) return 400;
        if (code.equals("PARTICIPANT_NOT_IDENTIFIED") || code.endsWith("_NOT_FOUND")) return 404;
        if (code.endsWith("_ALREADY_EXISTS") || code.endsWith("_REUSED") || code.contains("STALE")
                || code.equals("REQUEST_IN_PROGRESS") || code.equals("REQUEST_RECOVERY_REQUIRED")) return 409;
        if (code.startsWith("INVALID_") || code.endsWith("_REQUIRED") || code.equals("MALFORMED_REQUEST")) return 400;
        return 400;
    }

    public static ProblemDetail rejection(int status, String code) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatusCode.valueOf(status), code);
        problem.setTitle("Business rejection");
        problem.setProperty("code", code);
        return problem;
    }
}
