import java.util.UUID;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

public record WebCallContext(String callerId, String requestSerialNumber) {
    public static WebCallContext from(HttpServletRequest request, HttpServletResponse response) {
        String attribute = WebCallContext.class.getName();
        if (request.getAttribute(attribute) instanceof WebCallContext existing) return existing;
        String serial = request.getHeader("X-SPP-Request-Serial");
        if (serial == null || serial.isBlank()) serial = UUID.randomUUID().toString();
        var context = new WebCallContext("browser:" + browserId(request, response), serial);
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
