package com.servpp.service.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.interfaces.InterfaceCatalog;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/** The typed request and reply of an HTTP operation with an APP payload mapping. */
public record HttpPayloadRoute(String method, String path, HttpRouteServer.Route service,
                               InterfaceCatalog catalog, Request request, Reply reply) {
    @FunctionalInterface
    public interface Request {
        Object bind(ObjectMapper json, Map<String, String> path, Map<String, String> query, JsonNode body)
                throws IOException;
    }

    @FunctionalInterface
    public interface Reply {
        Object project(Object request, String language);
    }

    record Template(HttpPayloadRoute route, Pattern pattern, List<String> names) {
        Template(HttpPayloadRoute route) {
            this(route, pattern(route.path()), PLACEHOLDER.matcher(route.path()).results().map(m -> m.group(1)).toList());
        }

        private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\w+)\\}");

        private static Pattern pattern(String path) {
            var pattern = new StringBuilder();
            int offset = 0;
            for (MatchResult placeholder : PLACEHOLDER.matcher(path).results().toList()) {
                pattern.append(Pattern.quote(path.substring(offset, placeholder.start()))).append("([^/]+)");
                offset = placeholder.end();
            }
            return Pattern.compile(pattern.append(Pattern.quote(path.substring(offset))).toString());
        }

        Map<String, String> match(String path) {
            var match = pattern.matcher(path);
            if (!match.matches()) return null;
            if (names.isEmpty()) return Map.of();
            var values = new LinkedHashMap<String, String>();
            for (int i = 0; i < names.size(); i++) values.put(names.get(i), match.group(i + 1));
            return values;
        }
    }
}
