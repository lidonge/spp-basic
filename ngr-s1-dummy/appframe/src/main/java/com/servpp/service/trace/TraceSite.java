package com.servpp.service.trace;

import com.servpp.service.DelegatingService;
import com.servpp.service.Service;
import com.servpp.service.runtime.GeneratedServiceKind;
import java.util.Base64;
import java.util.List;
import java.nio.charset.StandardCharsets;

/** Explicit S++ identity retained by generated service implementations. */
public record TraceSite(String name, GeneratedServiceKind kind, String source, List<String> participants, boolean requestEnvelope, Class<?> implementation) {
    public TraceSite {
        participants = List.copyOf(participants);
    }

    public interface Provider {
        TraceSite sppTraceSite();
        default String sppTraceLevel() { return "off"; }
    }

    public static Provider provider(Service service) {
        while (service instanceof DelegatingService wrapper) {
            Service next = wrapper.getDelegateService();
            if (next == null || next == service) break;
            service = next;
        }
        return service instanceof Provider value ? value : null;
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, String> LOCATIONS = new java.util.concurrent.ConcurrentHashMap<>();

    public static String location(String marker) {
        if (marker.isEmpty()) return "";
        String known = LOCATIONS.get(marker);
        if (known != null) return known;
        known = decode(marker);
        if (LOCATIONS.size() < 4096) LOCATIONS.putIfAbsent(marker, known);
        return known;
    }

    private static String decode(String marker) {
        String[] fields = marker.split(" ", 3);
        return new String(Base64.getUrlDecoder().decode(fields[0]), StandardCharsets.UTF_8) + ":" + fields[1];
    }
}
