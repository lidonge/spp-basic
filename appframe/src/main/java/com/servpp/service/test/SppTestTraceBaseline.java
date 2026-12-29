package com.servpp.service.test;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.trace.SppTrace;
import com.servpp.service.trace.TraceDiff;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.logging.Logger;

/** The most recent passing request sequence for one native test case. */
final class SppTestTraceBaseline {
    private static final Logger LOG = Logger.getLogger("spp.test");

    private final Path path;
    private final ObjectMapper mapper;

    SppTestTraceBaseline(Path directory, ObjectMapper mapper, String... identity) {
        this.mapper = mapper;
        path = directory.resolve("expected").resolve(digest(String.join("\u0000", identity)) + ".json");
    }

    String compare(List<Path> actual, SppTrace lastTrace) {
        if (!Files.isRegularFile(path)) return "No passing trace baseline for this test case.";
        boolean truncated = false;
        try (var expected = mapper.readerFor(SppTrace.class)
                .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).<SppTrace>readValues(path.toFile())) {
            for (int index = 0; index < actual.size(); index++) {
                int request = index + 1;
                if (!expected.hasNextValue()) return "First divergence at request " + request + " (no expected request).";
                Path file = actual.get(index);
                if (file == null && request != actual.size()) return "Trace unavailable for request " + request + ".";
                var trace = request == actual.size() ? lastTrace : SppTrace.read(file);
                var difference = TraceDiff.first(expected.nextValue(), trace);
                if (difference.isPresent()) return "Request " + request + "\n" + difference.orElseThrow().format();
                truncated |= trace.truncated();
            }
            if (truncated) return "Recorded steps matched through request " + actual.size() + " (trace truncated).";
            return "Execution matched the passing trace through request " + actual.size() + ".";
        } catch (IOException failure) {
            return "Could not read passing S++ trace baseline: " + failure.getMessage();
        }
    }

    void save(List<Path> traces) {
        if (traces.isEmpty()) return;
        try {
            Files.createDirectories(path.getParent());
            Path staged = Files.createTempFile(path.getParent(), "spp-", ".tmp");
            try {
                // The exported files already contain one complete JSON object each.
                try (var out = Files.newOutputStream(staged)) {
                    out.write('[');
                    for (int index = 0; index < traces.size(); index++) {
                        if (index > 0) out.write(',');
                        Path file = traces.get(index);
                        if (file == null) throw new IOException("Trace unavailable for request " + (index + 1));
                        Files.copy(file, out);
                    }
                    out.write(']');
                }
                Files.move(staged, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(staged); }
        } catch (IOException failure) {
            LOG.warning("Could not save passing S++ trace baseline: " + failure.getMessage());
        }
    }

    private static String digest(String identity) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(identity.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
