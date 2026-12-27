import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.ConfigurableTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class RequestCoordinator {
    private static final String TABLE = "\"SPP_REQUEST_OUTCOMES\"";
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;
    private static final Supplier<ObjectNode> IN_PROGRESS = () -> {
        throw BusinessException.executionFailure("REQUEST_IN_PROGRESS");
    };
    private final java.util.concurrent.ConcurrentMap<String, Supplier<ObjectNode>> running =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final ThreadLocal<Attempt> current = new ThreadLocal<>();

    private static final class Attempt {
        boolean possiblyCommitted;
        RuntimeException encodingFailure;
    }

    private record Claim(String key, String owner, Duration retention, ObjectNode replay) { }

    public RequestCoordinator(JdbcTemplate jdbc, ObjectMapper json, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.json = json;
        transactions = new TransactionTemplate(manager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        ((ConfigurableTransactionManager) manager).addListener(new TransactionExecutionListener() {
            @Override
            public void beforeCommit(TransactionExecution execution) {
                var attempt = current.get();
                if (attempt != null && execution.isNewTransaction() && !execution.isReadOnly())
                    attempt.possiblyCommitted = true;
            }

            @Override
            public void afterRollback(TransactionExecution execution, Throwable failure) {
                var attempt = current.get();
                if (attempt != null && failure != null) attempt.possiblyCommitted = true;
            }
        });
    }

    public ObjectNode execute(WebCallContext context, String service, Object request, List<String> keys,
                              List<String> facts, String retention, String window, Supplier<?> dispatch,
                              Runnable replayed) {
        boolean browser = "USER".equals(context.origin());
        boolean guardDuplicates = browser && window != null;
        if (browser ? !guardDuplicates : retention == null) return json.valueToTree(dispatch.get());

        ObjectNode input = json.valueToTree(request);
        input.remove("AppHeader");
        Claim serial = null;
        if (retention != null) {
            serial = claim(digest("serial", context.origin(), context.callerId(), service, context.requestSerialNumber()),
                    digest(canonical(input).toString()), Duration.parse(retention));
            if (serial.replay() != null) return replay(serial.replay(), replayed);
        }
        Claim duplicate = null;
        try {
            if (guardDuplicates) {
                try {
                    duplicate = claim(digest("duplicate", context.callerId(), service, selection(input, keys)),
                            digest(selection(input, facts)), Duration.parse(window));
                } catch (RuntimeException failure) {
                    release(serial);
                    throw failure;
                }
                if (duplicate.replay() != null) {
                    if (serial != null) complete(serial, null, duplicate.replay());
                    return replay(duplicate.replay(), replayed);
                }
            }
            return dispatch(serial, duplicate, dispatch);
        } finally {
            forget(serial);
            forget(duplicate);
        }
    }

    private void forget(Claim claim) {
        if (claim != null && claim.owner() != null) running.remove(claim.owner(), IN_PROGRESS);
    }

    private ObjectNode dispatch(Claim serial, Claim duplicate, Supplier<?> dispatch) {
        var attempt = new Attempt();
        current.set(attempt);
        ScenarioResponse.receipt.set(reply -> {
            // These writes share the source transaction. A failed commit cannot publish a false success.
            if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
                return;
            String value;
            try {
                value = json.valueToTree(reply).toString();
            } catch (RuntimeException failure) {
                attempt.encodingFailure = failure;
                return;
            }
            save(serial, value);
            save(duplicate, value);
        });
        Object response;
        try {
            response = dispatch.get();
        } catch (RuntimeException | Error failure) {
            if (attempt.possiblyCommitted)
                throw new TransactionSystemException("SPP_OUTCOME_UNKNOWN", failure);
            current.remove();
            try {
                transactions.executeWithoutResult(status -> {
                    release(duplicate);
                    release(serial);
                });
            } catch (RuntimeException storeFailure) {
                failure.addSuppressed(storeFailure);
            }
            throw failure;
        } finally {
            ScenarioResponse.receipt.remove();
            current.remove();
        }
        ObjectNode outcome;
        try {
            outcome = json.valueToTree(response);
            complete(serial, duplicate, outcome);
        } catch (RuntimeException | Error failure) {
            // A later call can render this exact reply once the serializer or the database recovers.
            try {
                complete(serial, duplicate, json.valueToTree(response));
            } catch (RuntimeException | Error retry) {
                if (failure != retry) failure.addSuppressed(retry);
                retain(serial, response);
                retain(duplicate, response);
            }
            throw new TransactionSystemException("SPP_OUTCOME_UNKNOWN", failure);
        }
        if (attempt.encodingFailure != null)
            throw new TransactionSystemException("SPP_OUTCOME_UNKNOWN", attempt.encodingFailure);
        return outcome;
    }

    /** Only a successful dispatch has a result to retain. The database claim still excludes another run. */
    private void retain(Claim claim, Object response) {
        if (claim == null) return;
        String owner = claim.owner();
        running.put(owner, () -> {
            try {
                ObjectNode outcome = json.valueToTree(response);
                complete(claim, null, outcome);
                running.remove(owner);
                return outcome;
            } catch (RuntimeException | Error failure) {
                throw new TransactionSystemException("SPP_OUTCOME_UNKNOWN", failure);
            }
        });
        java.util.concurrent.CompletableFuture.delayedExecutor(claim.retention().toMillis(),
                java.util.concurrent.TimeUnit.MILLISECONDS).execute(() -> running.remove(owner));
    }

    private Claim claim(String key, String fingerprint, Duration retention) {
        String owner = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        running.put(owner, IN_PROGRESS);
        try {
            return acquire(key, fingerprint, retention, owner, now);
        } catch (RuntimeException | Error failure) {
            running.remove(owner);
            throw failure;
        }
    }

    private Claim acquire(String key, String fingerprint, Duration retention,
                          String owner, long now) {
        try {
            jdbc.update("INSERT INTO " + TABLE + " (request_key, owner, fingerprint) VALUES (?, ?, ?)",
                    key, owner, fingerprint);
            return new Claim(key, owner, retention, null);
        } catch (DuplicateKeyException existing) {
            // The INSERT ran on the controller's auto-commit connection.
        }

        if (jdbc.update("UPDATE " + TABLE + " SET owner = ?, fingerprint = ?, response = NULL, expires_at = NULL"
                + " WHERE request_key = ? AND expires_at <= ?", owner, fingerprint, key, now) == 1)
            return new Claim(key, owner, retention, null);

        running.remove(owner);
        var rows = jdbc.query("SELECT fingerprint, response, owner FROM " + TABLE + " WHERE request_key = ?",
                (rs, row) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)}, key);
        if (rows.isEmpty()) throw BusinessException.executionFailure("REQUEST_RETRY_REQUIRED");
        var stored = rows.getFirst();
        if (!stored[0].equals(fingerprint))
            throw BusinessException.executionFailure("REQUEST_ID_REUSED");
        if (stored[1] == null) {
            var pending = running.get(stored[2]);
            if (pending == null) throw new TransactionSystemException("SPP_OUTCOME_UNKNOWN");
            return new Claim(key, null, retention, pending.get());
        }
        running.remove(stored[2]);
        try {
            return new Claim(key, null, retention, (ObjectNode) json.readTree(stored[1]));
        } catch (IOException badReply) {
            throw new IllegalStateException("Stored request outcome cannot be read", badReply);
        }
    }

    private void complete(Claim serial, Claim duplicate, ObjectNode outcome) {
        String response = outcome.toString();
        transactions.executeWithoutResult(status -> {
            save(serial, response);
            save(duplicate, response);
        });
    }

    private void save(Claim claim, String response) {
        if (claim == null) return;
        long expiresAt = Math.addExact(System.currentTimeMillis(), claim.retention().toMillis());
        if (jdbc.update("UPDATE " + TABLE + " SET response = ?, expires_at = ? WHERE request_key = ? AND owner = ?",
                response, expiresAt, claim.key(), claim.owner()) != 1)
            throw new IllegalStateException("Request claim ownership changed");
    }

    private void release(Claim claim) {
        if (claim == null) return;
        jdbc.update("DELETE FROM " + TABLE + " WHERE request_key = ? AND owner = ? AND response IS NULL",
                claim.key(), claim.owner());
    }

    private static ObjectNode replay(ObjectNode outcome, Runnable replayed) {
        if (outcome.size() == 1 && "REQUEST_REPLY_UNWRITABLE".equals(outcome.path("error").asText(null)))
            throw new TransactionSystemException("SPP_OUTCOME_UNKNOWN");
        replayed.run();
        return outcome.deepCopy().put("replayed", true);
    }

    private String selection(ObjectNode input, List<String> paths) {
        ArrayNode values = json.createArrayNode();
        for (String path : paths) values.add(canonical(input.at(path)));
        return values.toString();
    }

    private JsonNode canonical(JsonNode value) {
        if (value.isObject()) {
            var fields = new TreeMap<String, JsonNode>();
            value.fields().forEachRemaining(field -> fields.put(field.getKey(), canonical(field.getValue())));
            return json.createObjectNode().setAll(fields);
        }
        if (value.isArray()) {
            var array = json.createArrayNode();
            value.forEach(item -> array.add(canonical(item)));
            return array;
        }
        return value.isMissingNode() ? json.nullNode() : value;
    }

    private String digest(String... components) {
        ArrayNode input = json.createArrayNode();
        for (String component : components) input.add(component);
        try {
            var sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha256.digest(input.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
