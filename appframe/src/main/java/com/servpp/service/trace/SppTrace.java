package com.servpp.service.trace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.servpp.service.runtime.SppDateTimeJson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** Portable, versioned S++ execution trace. Locations are relative to the S++ source root. */
public record SppTrace(int version, String id, List<Step> steps) {
    /** A traced participant whose facts refer back to it has the cycle cut where it closes, as in a reply. */
    static final ObjectMapper JSON = com.servpp.service.ngr.CycleCut.on(JsonMapper.builder().findAndAddModules()
            .addModule(SppDateTimeJson.outputModule())
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build());

    public SppTrace {
        if (version != 1) throw new IllegalArgumentException("Unsupported S++ trace version " + version);
        Objects.requireNonNull(id, "trace id");
        steps = List.copyOf(steps);
    }

    public record Step(String type, String service, String kind, String location, JsonNode facts) {
        public Step {
            Objects.requireNonNull(type, "step type");
            Objects.requireNonNull(service, "step service");
            Objects.requireNonNull(kind, "step service kind");
            Objects.requireNonNull(location, "step S++ location");
            Objects.requireNonNull(facts, "step facts");
        }
    }

    public static SppTrace read(Path path) throws IOException {
        try (var input = Files.newInputStream(path)) {
            return JSON.readerFor(SppTrace.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(input);
        }
    }

    public void write(Path path) throws IOException {
        try (var output = Files.newOutputStream(path)) {
            JSON.writerWithDefaultPrettyPrinter().writeValue(output, this);
        }
    }

    public boolean truncated() {
        return steps.stream().anyMatch(step -> step.type().equals("truncated"));
    }

    public String format() {
        var output = new StringBuilder("S++ trace ").append(id);
        for (int index = 0; index < steps.size(); index++) {
            var step = steps.get(index);
            output.append("\n  ").append(index + 1).append(". ").append(step.type()).append(" ")
                    .append(step.service()).append(" (").append(step.kind()).append(")");
            if (!step.location().isEmpty()) output.append(" at ").append(step.location());
            if (!step.facts().isEmpty()) output.append(" ").append(step.facts());
        }
        return output.toString();
    }
}
