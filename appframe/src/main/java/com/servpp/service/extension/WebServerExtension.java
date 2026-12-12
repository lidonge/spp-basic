package com.servpp.service.extension;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

/**
 * Adds endpoints to the generated application web server, for example the internal multi-process endpoints
 * {@code /spp/atomic} and {@code /spp/deployment} of spp-distributed. Declared explicitly in APP
 * ({@code web { extension "a.b.Endpoints"; }}); the generated {@code <App>Application} constructs each declared class
 * and registers it through {@code HttpRouteServer.register} before the server starts. No ServiceLoader scan, no
 * reflection: a class that does not implement this interface fails the compile of the generated application.
 */
public interface WebServerExtension {
    void register(HttpServer server, ObjectMapper mapper);
}
