package com.servpp.service.transaction.dtm;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Runs the official DTM image (BoltDB store) through the docker CLI; tests skip when docker is unavailable. */
final class DtmServerFixture implements AutoCloseable {
    static final String IMAGE = System.getProperty("spp.dtm.image", "yedf/dtm:1.19.0");
    final String name = "spp-dtm-test-" + UUID.randomUUID().toString().substring(0, 8);
    final int port;

    private DtmServerFixture(int port) { this.port = port; }

    static boolean dockerAvailable() {
        try {
            Process process = new ProcessBuilder("docker", "image", "inspect", IMAGE).redirectErrorStream(true).start();
            process.getInputStream().readAllBytes();
            if (process.waitFor(20, TimeUnit.SECONDS) && process.exitValue() == 0) return true;
            Process pull = new ProcessBuilder("docker", "pull", IMAGE).redirectErrorStream(true).start();
            pull.getInputStream().readAllBytes();
            return pull.waitFor(300, TimeUnit.SECONDS) && pull.exitValue() == 0;
        } catch (IOException | InterruptedException unavailable) { return false; }
    }

    static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) { return socket.getLocalPort(); }
    }

    static DtmServerFixture start() throws Exception {
        var fixture = new DtmServerFixture(freePort());
        Process process = new ProcessBuilder("docker", "run", "-d", "--rm", "--name", fixture.name,
                "--add-host", "host.docker.internal:host-gateway", "-p", "127.0.0.1:" + fixture.port + ":36789",
                "-e", "STORE_DRIVER=boltdb", "-e", "TRANS_CRON_INTERVAL=1", "-e", "TIMEOUT_TO_FAIL=20",
                IMAGE).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        if (process.waitFor() != 0) throw new IllegalStateException("docker run failed: " + output);
        var http = HttpClient.newHttpClient();
        for (int attempt = 0; attempt < 100; attempt++) {
            try {
                var response = http.send(HttpRequest.newBuilder(URI.create(fixture.server() + "/api/dtmsvr/version")).build(),
                        HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200) return fixture;
            } catch (IOException notYet) { Thread.sleep(100); }
        }
        fixture.close();
        throw new IllegalStateException("DTM did not start");
    }

    String server() { return "http://127.0.0.1:" + port; }

    @Override public void close() {
        try { new ProcessBuilder("docker", "rm", "-f", name).redirectErrorStream(true).start().waitFor(30, TimeUnit.SECONDS); }
        catch (IOException | InterruptedException ignored) { }
    }
}
