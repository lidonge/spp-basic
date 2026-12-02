package com.servpp.service.trace;

import com.fasterxml.jackson.databind.JsonNode;
import com.servpp.service.runtime.GeneratedServiceKind;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** S++ failure details detached from mutable business participants. */
public record SppFailure(String traceId, boolean rejected, String message, List<Frame> frames,
                         JsonNode participants, Throwable failure) {
    public record Frame(String service, GeneratedServiceKind kind, String location, String condition) { }

    public SppFailure {
        frames = List.copyOf(frames);
        message = java.util.Objects.toString(message, "");
    }

    static SppFailure from(String id, ExecutionTrace.Frame frame, String code, Throwable failure,
                           String location, String condition) {
        var stack = new ArrayList<Frame>();
        String nextLocation = location;
        for (var current = frame; current != null; current = current.parent()) {
            var site = current.site();
            String mapped = failure == null ? "" : SppSmap.location(failure, site.implementation());
            String at = !mapped.isEmpty() ? mapped : nextLocation.isEmpty() ? current.location() : nextLocation;
            stack.add(new Frame(site.name(), site.kind(), at, current == frame ? condition : ""));
            nextLocation = current.parentLocation();
        }
        return new SppFailure(id, failure == null, code, stack.reversed(),
                frame == null ? SppTrace.JSON.createObjectNode() : ExecutionTrace.participants(frame), failure);
    }

    public String summary() {
        return "S++ failure: " + (rejected ? "rejected " : "") + message.replace('\n', ' ').replace('\r', ' ')
                + "  (trace " + traceId + ")";
    }

    public String format(boolean javaFrames) {
        var output = new StringBuilder(summary());
        for (var frame : frames) {
            output.append("\n  at ").append(frame.service()).append("  ")
                    .append(frame.kind().name().toLowerCase(Locale.ROOT).replace('_', ' '));
            if (!frame.location().isEmpty()) output.append("  ").append(frame.location());
            if (!frame.condition().isEmpty()) output.append("  ").append(frame.condition());
        }
        if (!participants.isEmpty()) {
            output.append("\n  participants: ");
            var entries = participants.fields();
            while (entries.hasNext()) {
                var participant = entries.next();
                output.append(participant.getKey()).append(' ');
                if (participant.getValue().isObject()) {
                    var fields = participant.getValue().fields();
                    output.append('{');
                    while (fields.hasNext()) {
                        var field = fields.next();
                        output.append(field.getKey()).append('=').append(field.getValue());
                        if (fields.hasNext()) output.append(", ");
                    }
                    output.append('}');
                } else output.append(participant.getValue());
                if (entries.hasNext()) output.append(", ");
            }
        }
        if (failure != null && javaFrames) {
            var java = new StringWriter();
            failure.printStackTrace(new PrintWriter(java));
            output.append("\n").append(java.toString().stripTrailing());
        } else {
            output.append("\n  (generated Java frames hidden; --java-frames to show)");
        }
        return output.toString();
    }
}
