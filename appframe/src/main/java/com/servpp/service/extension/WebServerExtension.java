package com.servpp.service.extension;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

/**
 * Adds endpoints to the generated application web server, for example the internal multi-process endpoints
 * {@code /spp/atomic} and {@code /spp/deployment} of spp-distributed. Found through {@link java.util.ServiceLoader}.
 */
public interface WebServerExtension {
    void register(HttpServer server, ObjectMapper mapper);
}
