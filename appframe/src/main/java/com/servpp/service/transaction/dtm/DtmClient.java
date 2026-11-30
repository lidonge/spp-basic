package com.servpp.service.transaction.dtm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/** The part of DTM's HTTP API a saga needs (newGid, submit, query); no dtmcli dependency. */
public final class DtmClient {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final String server;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public DtmClient(String server) { this.server = server.endsWith("/") ? server.substring(0, server.length() - 1) : server; }

    public String newGid() {
        JsonNode body = get("/api/dtmsvr/newGid");
        if (!"SUCCESS".equals(body.path("dtm_result").asText())) throw new IllegalStateException("DTM_NEW_GID_FAILED: " + body);
        return body.path("gid").asText();
    }

    /** Registers the saga; DTM then drives actions and, on a refusal, compensations. Returns after persisting. */
    public void submitSaga(String gid, List<String> actions, List<String> compensations, List<String> payloads,
                           int retryIntervalSeconds, int timeoutToFailSeconds, int requestTimeoutSeconds) {
        ObjectNode body = JSON.createObjectNode();
        body.put("gid", gid); body.put("trans_type", "saga"); body.put("wait_result", false);
        var steps = body.putArray("steps");
        for (int index = 0; index < actions.size(); index++)
            steps.addObject().put("action", actions.get(index)).put("compensate", compensations.get(index));
        var packed = body.putArray("payloads"); payloads.forEach(packed::add);
        if (retryIntervalSeconds > 0) body.put("retry_interval", retryIntervalSeconds);
        if (timeoutToFailSeconds > 0) body.put("timeout_to_fail", timeoutToFailSeconds);
        if (requestTimeoutSeconds > 0) body.put("request_timeout", requestTimeoutSeconds);
        JsonNode result = post("/api/dtmsvr/submit", body.toString());
        if (!"SUCCESS".equals(result.path("dtm_result").asText())) throw new IllegalStateException("DTM_SUBMIT_FAILED: " + result);
    }

    /** Global status: prepared, submitted, succeed, aborting or failed; empty when unknown to DTM. */
    public String status(String gid) {
        JsonNode body = get("/api/dtmsvr/query?gid=" + gid);
        return body.path("transaction").path("status").asText("");
    }

    public JsonNode query(String gid) { return get("/api/dtmsvr/query?gid=" + gid); }

    private JsonNode get(String path) {
        return send(HttpRequest.newBuilder(URI.create(server + path)).timeout(Duration.ofSeconds(10)).GET().build());
    }

    private JsonNode post(String path, String json) {
        return send(HttpRequest.newBuilder(URI.create(server + path)).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build());
    }

    private JsonNode send(HttpRequest request) {
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return JSON.readTree(response.body().isBlank() ? "{}" : response.body());
        } catch (IOException failure) {
            throw new IllegalStateException("DTM_UNREACHABLE: " + server, failure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("DTM_INTERRUPTED", interrupted);
        }
    }
}
