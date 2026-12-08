import java.util.UUID;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

public record WebCallContext(String callerId, String requestSerialNumber, String origin) {
    public WebCallContext {
        if (callerId == null || callerId.isBlank())
            throw BusinessException.executionFailure("CALLER_ID_REQUIRED");
        if (requestSerialNumber == null || requestSerialNumber.isBlank())
            throw BusinessException.executionFailure("REQUEST_SERIAL_NUMBER_REQUIRED");
    }

    public static WebCallContext remote(String trustedCallerId, String trustedSerial) {
        return new WebCallContext(trustedCallerId, trustedSerial, "SERVICE");
    }

    public static WebCallContext from(HttpServletRequest request, HttpServletResponse response) {
        String attribute = WebCallContext.class.getName();
        if (request.getAttribute(attribute) instanceof WebCallContext existing) return existing;
        String serial = request.getHeader("X-SPP-Request-Serial");
        if (request.getUserPrincipal() != null) {
            var context = remote(request.getUserPrincipal().getName(), serial);
            request.setAttribute(attribute, context);
            return context;
        }
        if (serial == null || serial.isBlank()) serial = UUID.randomUUID().toString();
        var context = new WebCallContext("browser:" + browserId(request, response), serial, "USER");
        request.setAttribute(attribute, context);
        return context;
    }

    public String uniqueKey(String supplied, String service) {
        return supplied == null || supplied.isBlank() ? service + ":" + UUID.randomUUID() : supplied;
    }

    private static String browserId(HttpServletRequest request, HttpServletResponse response) {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (cookie.getName().equals("spp-client") && cookie.getValue().matches("[a-fA-F0-9-]{36}"))
                    return cookie.getValue();
            }
        }
        String id = UUID.randomUUID().toString();
        response.addHeader("Set-Cookie", "spp-client=" + id + "; Path=/; HttpOnly; SameSite=Lax");
        return id;
    }
}
