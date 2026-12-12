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

    String compare(List<SppTrace> actual) {
        if (!Files.isRegularFile(path)) return "No passing trace baseline for this test case.";
        try {
            List<SppTrace> expected = mapper.readerForListOf(SppTrace.class)
                    .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readValue(path.toFile());
            for (int index = 0; index < actual.size(); index++) {
                int request = index + 1;
                if (index >= expected.size()) return "First divergence at request " + request + " (no expected request).";
                var difference = TraceDiff.first(expected.get(index), actual.get(index));
                if (difference.isPresent()) return "Request " + request + "\n" + difference.orElseThrow().format();
            }
            return "Execution matched the passing trace through request " + actual.size() + ".";
        } catch (IOException failure) {
            return "Could not read passing S++ trace baseline: " + failure.getMessage();
        }
    }

    void save(List<SppTrace> traces) {
        if (traces.isEmpty()) return;
        try {
            Files.createDirectories(path.getParent());
            Path staged = Files.createTempFile(path.getParent(), "spp-", ".tmp");
            try {
                mapper.writeValue(staged.toFile(), traces);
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
