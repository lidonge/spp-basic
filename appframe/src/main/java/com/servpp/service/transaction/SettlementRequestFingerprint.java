package com.servpp.service.transaction;

import com.servpp.service.quantum.settlement.LogicalQuantumKey;
import com.servpp.service.quantum.settlement.SettlementCommand;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.TreeMap;

/** Stable identity of a JDBC settlement request before any balances are read. */
final class SettlementRequestFingerprint {
    static final Comparator<LogicalQuantumKey> POSITION_ORDER = Comparator.comparing(LogicalQuantumKey::attributeId)
            .thenComparing(LogicalQuantumKey::objectId).thenComparing(LogicalQuantumKey::namespace);

    private SettlementRequestFingerprint() { }

    /** A reversal must identify its original even when another payment had identical deltas. */
    static String reversalOf(String originalId) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return "r1:" + HexFormat.of().formatHex(digest.digest(originalId.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Cannot fingerprint the original settlement", impossible);
        }
    }

    static String of(SettlementCommand command) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
                text(out, command.key().namespace());
                text(out, command.key().requestKey());
                text(out, command.resourceName());
                text(out, command.shape().name());
                text(out, command.requestTimeMicros().isPresent()
                        ? Long.toString(command.requestTimeMicros().getAsLong()) : null);

                var mutations = command.mutations().stream()
                        .sorted(Comparator.comparing(mutation -> mutation.key(), POSITION_ORDER)).toList();
                out.writeInt(mutations.size());
                for (var mutation : mutations) {
                    position(out, mutation.key());
                    decimal(out, mutation.delta());
                    var definition = mutation.definition();
                    text(out, definition.numberType().name());
                    out.writeInt(definition.scale());
                    decimal(out, definition.minValue());
                    decimal(out, definition.maxValue());
                    var bounds = mutation.invocationBounds().orElse(null);
                    decimal(out, bounds == null ? null : bounds.min());
                    decimal(out, bounds == null ? null : bounds.max());
                }

                out.writeInt(command.transfers().size());
                for (var transfer : command.transfers()) {
                    position(out, transfer.from());
                    position(out, transfer.to());
                    text(out, transfer.expr());
                    out.writeInt(transfer.operands().size());
                    for (var operand : new TreeMap<>(transfer.operands()).entrySet()) {
                        text(out, operand.getKey());
                        position(out, operand.getValue());
                    }
                    out.writeInt(transfer.params().size());
                    for (var param : new TreeMap<>(transfer.params()).entrySet()) {
                        text(out, param.getKey());
                        // Amount evaluation checks intermediate precision and scale.
                        text(out, new BigDecimal(param.getValue()).toString());
                    }
                }
            }
            return "v1:" + HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Cannot fingerprint a settlement request", impossible);
        }
    }

    private static void position(DataOutputStream out, LogicalQuantumKey key) throws IOException {
        text(out, key.namespace());
        text(out, key.attributeId());
        text(out, key.objectId());
    }

    private static void decimal(DataOutputStream out, String value) throws IOException {
        text(out, value == null ? null : new BigDecimal(value).stripTrailingZeros().toString());
    }

    private static void text(DataOutputStream out, String value) throws IOException {
        if (value == null) {
            out.writeInt(-1);
            return;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }
}
