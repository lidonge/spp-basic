package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.extension.WebServerExtension;
import com.sun.net.httpserver.HttpServer;

/** A web extension an APP declares in {@code web { extension "..."; }}; used by {@link GeneratedAppWebExtensionTest}. */
public final class PingWebExtension implements WebServerExtension {
    @Override public void register(HttpServer server, ObjectMapper mapper) {
        server.createContext("/spp/ping", exchange -> {
            byte[] body = mapper.writeValueAsBytes(java.util.Map.of("pong", true));
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
    }

}
