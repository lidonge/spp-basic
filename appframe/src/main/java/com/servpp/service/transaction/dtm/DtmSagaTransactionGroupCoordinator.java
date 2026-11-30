package com.servpp.service.transaction.dtm;

import com.servpp.service.scenario.IExecutor;
import com.servpp.service.transaction.DefaultTransactionManager;
import com.servpp.service.transaction.SagaExecutionScope;
import com.servpp.service.transaction.SagaLogManager;
import com.servpp.service.transaction.SagaTransactionGroupCoordinator;
import com.servpp.service.transaction.SourceSagaStage;
import com.servpp.service.transaction.TransactionFailureHandling;
import com.servpp.service.transaction.TransactionOutcomes;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Saga coordinator that delegates the durable saga to a DTM server (open source, HTTP API).
 *
 * <p>Each source stage is one DTM branch. DTM owns the branch log, retry with backoff, resumption after a crash
 * and the decision to compensate. This adapter owns what only the JVM can do: it runs the stage (the forward
 * action) and its technical compensation (a quantum stage through the committed boundary reversal, a record stage
 * through its declared compensators) when DTM calls the branch ingress, guarded by a durable barrier so every
 * branch runs at most once per operation. While the request is alive, stages run on the request thread
 * (thread-bound transaction context); after a crash any node can compensate from the persisted evidence.
 * Stages that only call irreversible externals are never compensated here: the SPP {@code fail} block does that.
 *
 * <p>PHY: {@code coordinator dtm; config dtmServer = "http://dtm:36789";} plus optional
 * {@code dtmCallbackHost}, {@code dtmIngressPort}, {@code dtmRetryIntervalSeconds}, {@code dtmTimeoutToFailSeconds},
 * {@code dtmRequestTimeoutSeconds}, {@code dtmWaitMillis} and the barrier store
 * {@code dtmStoreDatasourceUrl} (+ user, password, table, evidenceType).
 */
public final class DtmSagaTransactionGroupCoordinator implements SagaTransactionGroupCoordinator, AutoCloseable {
    enum Result {
        SUCCESS(200), FAILURE(409), ONGOING(425), ERROR(500);
        final int status;
        Result(int status) { this.status = status; }
    }

    private record Task(int stage, String op, CompletableFuture<Result> result) { }

    /** A request that is alive in this JVM and executes its stages on its own thread. */
    private static final class Run {
        final List<SourceSagaStage> stages;
        final LinkedBlockingQueue<Task> queue = new LinkedBlockingQueue<>();
        private boolean closed;
        volatile Throwable failure;
        volatile boolean unknown;
        Run(List<SourceSagaStage> stages) { this.stages = stages; }

        synchronized Task dispatch(int stage, String op) {
            if (closed) return null;
            Task task = new Task(stage, op, new CompletableFuture<>());
            queue.add(task);
            return task;
        }
        synchronized void close() {
            closed = true;
            Task task;
            while ((task = queue.poll()) != null) task.result().complete(null);
        }
    }

    private final Map<String, String> config;
    private final DtmClient client;
    private final DtmBranchStore store;
    private final Map<String, Run> runs = new ConcurrentHashMap<>();
    private final HttpServer ingress;
    private final ExecutorService handlers = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "spp-dtm-ingress");
        thread.setDaemon(true);
        return thread;
    });
    private final String callbackBase;
    private final java.util.function.Consumer<String> evidenceCompensator;
    private volatile String lastGid = "";
    private final int retryInterval, timeoutToFail, requestTimeout;
    private final long waitMillis;

    public DtmSagaTransactionGroupCoordinator(Map<String, String> config) {
        this(config, storeOf(config));
    }

    public DtmSagaTransactionGroupCoordinator(Map<String, String> config, DtmBranchStore store) {
        this(config, store, SourceSagaStage::compensateFromEvidence);
    }

    /** {@code evidenceCompensator} compensates a committed stage from persisted evidence in a process that never ran it. */
    public DtmSagaTransactionGroupCoordinator(Map<String, String> config, DtmBranchStore store,
                                              java.util.function.Consumer<String> evidenceCompensator) {
        this.evidenceCompensator = evidenceCompensator;
        this.config = Map.copyOf(config);
        String server = this.config.get("dtmServer");
        if (server == null || server.isBlank()) throw new IllegalArgumentException("DTM_SERVER_REQUIRED");
        this.client = new DtmClient(server.trim());
        this.store = store;
        this.retryInterval = number("dtmRetryIntervalSeconds", 0);
        this.timeoutToFail = number("dtmTimeoutToFailSeconds", 0);
        this.requestTimeout = number("dtmRequestTimeoutSeconds", 30);
        this.waitMillis = number("dtmWaitMillis", 60_000);
        try {
            ingress = HttpServer.create(new InetSocketAddress(this.config.getOrDefault("dtmIngressBind", "0.0.0.0"),
                    number("dtmIngressPort", 0)), 64);
            ingress.createContext("/spp-dtm/", this::handle);
            ingress.setExecutor(handlers);
            ingress.start();
            String host = this.config.getOrDefault("dtmCallbackHost", "");
            if (host.isBlank()) host = InetAddress.getLocalHost().getHostAddress();
            callbackBase = "http://" + host + ":" + ingress.getAddress().getPort() + "/spp-dtm/";
        } catch (IOException failure) {
            throw new IllegalStateException("DTM_INGRESS_START_FAILED", failure);
        }
    }

    private int number(String key, int fallback) {
        String value = config.get(key);
        if (value == null || value.isBlank()) return fallback;
        try { return Integer.parseInt(value.trim()); }
        catch (NumberFormatException invalid) { throw new IllegalArgumentException("DTM_CONFIG_INVALID: " + key); }
    }

    private static DtmBranchStore storeOf(Map<String, String> config) {
        String url = config.get("dtmStoreDatasourceUrl");
        if (url == null || url.isBlank()) return new InMemoryDtmBranchStore();
        String driver = config.get("dtmStoreDriverClassName");
        try { if (driver != null && !driver.isBlank()) Class.forName(driver.trim()); }
        catch (ClassNotFoundException missing) { throw new IllegalStateException("DTM_STORE_DRIVER_MISSING: " + driver, missing); }
        return new JdbcDtmBranchStore(url, config.get("dtmStoreUser"), config.get("dtmStorePassword"),
                config.get("dtmStoreTable"), config.get("dtmStoreEvidenceType"));
    }

    /** URL DTM calls for this node's branches; exposed for diagnostics and tests. */
    public String callbackBase() { return callbackBase; }

    public DtmBranchStore branchStore() { return store; }

    /** Global transaction id of the most recent saga this node submitted (diagnostics). */
    public String lastGid() { return lastGid; }

    /** DTM issues the global transaction id; the business key is only carried for traceability. */
    @Override
    public boolean requiresBusinessKey() { return false; }

    @Override
    public void execute(SagaExecutionScope scope, List<IExecutor> executors) {
        // The participant (legacy) path has no stage structure to register; it keeps the in-process manager.
        DefaultTransactionManager.getInstance().execute(executors);
    }

    @Override
    public void executeSourceStages(SagaExecutionScope scope, List<SourceSagaStage> stages) {
        if (stages.isEmpty()) return;
        String gid = client.newGid();
        lastGid = gid;
        Run run = new Run(stages);
        runs.put(gid, run);
        try {
            List<String> actions = new ArrayList<>(), compensations = new ArrayList<>(), payloads = new ArrayList<>();
            for (int index = 0; index < stages.size(); index++) {
                actions.add(callbackBase + index);
                compensations.add(callbackBase + index);
                payloads.add("{\"stage\":" + index + ",\"mode\":\"" + stages.get(index).getStageMode() + "\",\"irreversible\":"
                        + stages.get(index).isIrreversible() + ",\"key\":\"" + scope.businessKey() + "\"}");
            }
            client.submitSaga(gid, actions, compensations, payloads, retryInterval, timeoutToFail, requestTimeout);
            await(gid, run, scope);
        } finally {
            run.close();
            runs.remove(gid);
        }
    }

    private void await(String gid, Run run, SagaExecutionScope scope) {
        long deadline = System.currentTimeMillis() + waitMillis;
        long nextPoll = 0;
        String status = "";
        try {
            while (System.currentTimeMillis() < deadline) {
                Task task = run.queue.poll(50, TimeUnit.MILLISECONDS);
                if (task != null) { task.result().complete(handle(gid, run, task.stage(), task.op())); continue; }
                if (run.unknown) break;
                if (System.currentTimeMillis() >= nextPoll) {
                    status = client.status(gid);
                    nextPoll = System.currentTimeMillis() + 100;
                    if ("succeed".equals(status) || "failed".equals(status)) break;
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        run.close();
        if ("succeed".equals(status)) return;
        Throwable cause = run.failure;
        int committed = 0;
        for (int index = 0; index < run.stages.size(); index++)
            if (DtmBranchStore.DONE.equals(store.state(gid, Integer.toString(index), "action").orElse(""))) committed++;
        RuntimeException failure = cause instanceof RuntimeException runtime ? runtime
                : cause instanceof Error error ? new IllegalStateException(error.getMessage(), error)
                : new IllegalStateException("SAGA_ROLLED_BACK_BY_COORDINATOR: " + gid);
        if ("failed".equals(status) && !run.unknown) {
            if (cause == null) TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.ROLLED_BACK);
            SagaLogManager.appendCurrentTrace("dtmSaga", "REVERSED", gid);
            if (committed > 0 && TransactionOutcomes.outcome(failure) != TransactionOutcomes.Outcome.UNKNOWN)
                TransactionFailureHandling.recordReversed(failure);
            if (committed == 0 && TransactionOutcomes.outcome(failure) == TransactionOutcomes.Outcome.UNREPORTED)
                TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.ROLLED_BACK);
        } else {
            // The saga is not finished (outcome unknown or compensation still being retried by DTM).
            TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.UNKNOWN);
            SagaLogManager.appendCurrentTrace("dtmSaga", "RECOVERY_REQUIRED", gid);
        }
        throw failure;
    }

    // ---- branch ingress ----

    private void handle(HttpExchange exchange) throws IOException {
        Result result;
        try {
            exchange.getRequestBody().readAllBytes();
            String path = exchange.getRequestURI().getPath();
            int stage = Integer.parseInt(path.substring(path.lastIndexOf('/') + 1));
            Map<String, String> query = new java.util.HashMap<>();
            for (String pair : String.valueOf(exchange.getRequestURI().getRawQuery()).split("&")) {
                int at = pair.indexOf('=');
                if (at > 0) query.put(pair.substring(0, at), java.net.URLDecoder.decode(pair.substring(at + 1), StandardCharsets.UTF_8));
            }
            String gid = query.getOrDefault("gid", ""), op = query.getOrDefault("op", "");
            result = dispatch(gid, stage, op);
        } catch (RuntimeException failure) {
            result = Result.ERROR;
        }
        byte[] body = ("{\"dtm_result\":\"" + result.name() + "\"}").getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(result.status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    private Result dispatch(String gid, int stage, String op) {
        Run run = runs.get(gid);
        if (run != null) {
            Task task = run.dispatch(stage, op);
            if (task != null) {
                try {
                    Result done = task.result().get(Math.max(1, requestTimeout - 1), TimeUnit.SECONDS);
                    if (done != null) return done;
                } catch (java.util.concurrent.TimeoutException slow) {
                    return Result.ONGOING;
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return Result.ERROR;
                } catch (java.util.concurrent.ExecutionException failure) {
                    return Result.ERROR;
                }
            }
        }
        // The owning request is gone (crash, timeout, or another node): only barrier replay and evidence apply.
        return "compensate".equals(op) ? compensate(gid, stage, null) : replayOrRefuse(gid, stage);
    }

    /** A forward action cannot be resumed without its request; replay a finished one, refuse the rest. */
    private Result replayOrRefuse(String gid, int stage) {
        String state = store.state(gid, Integer.toString(stage), "action").orElse("");
        return DtmBranchStore.DONE.equals(state) ? Result.SUCCESS : Result.FAILURE;
    }

    private Result handle(String gid, Run run, int stage, String op) {
        return "compensate".equals(op) ? compensate(gid, stage, run) : action(gid, stage, run);
    }

    private Result action(String gid, int stage, Run run) {
        String branch = Integer.toString(stage);
        String existing = store.begin(gid, branch, "action", DtmBranchStore.STARTED);
        if (existing != null) {
            return switch (existing) {
                case DtmBranchStore.DONE -> Result.SUCCESS;
                case DtmBranchStore.STARTED -> Result.ONGOING;
                default -> Result.FAILURE;
            };
        }
        SourceSagaStage source = run.stages.get(stage);
        try {
            source.execute();
        } catch (RuntimeException | Error failure) {
            if (run.failure == null) run.failure = failure;
            if (TransactionOutcomes.outcome(failure) == TransactionOutcomes.Outcome.UNKNOWN) {
                // Not known whether the stage committed: stop; nothing is compensated automatically.
                store.set(gid, branch, "action", DtmBranchStore.UNKNOWN);
                run.unknown = true;
                return Result.ONGOING;
            }
            store.set(gid, branch, "action", DtmBranchStore.FAILED);
            return Result.FAILURE;
        }
        String evidence;
        try { evidence = source.compensationEvidence(); }
        catch (RuntimeException unencodable) { evidence = ""; }
        if (!evidence.isEmpty()) store.putEvidence(gid, branch, evidence);
        store.set(gid, branch, "action", DtmBranchStore.DONE);
        SagaLogManager.appendCurrentTrace("dtmSaga", "STAGE_COMMITTED", source.getStageMode().name(), source.getCommittedQuantumBoundary());
        return Result.SUCCESS;
    }

    private Result compensate(String gid, int stage, Run run) {
        String branch = Integer.toString(stage);
        if (store.any(gid, DtmBranchStore.UNKNOWN)) return Result.ERROR; // outcome unknown: manual recovery
        String action = store.state(gid, branch, "action").orElse(null);
        if (action == null) {
            // Empty compensation: the action never ran; make a late action refuse (suspension).
            if (store.begin(gid, branch, "action", DtmBranchStore.EMPTY_ROLLBACK) == null)
                store.set(gid, branch, "compensate", DtmBranchStore.DONE);
            else return compensate(gid, stage, run);
            return Result.SUCCESS;
        }
        if (DtmBranchStore.FAILED.equals(action) || DtmBranchStore.EMPTY_ROLLBACK.equals(action)) {
            store.set(gid, branch, "compensate", DtmBranchStore.DONE);
            return Result.SUCCESS;
        }
        if (DtmBranchStore.STARTED.equals(action) && (run != null)) return Result.ONGOING;
        if (DtmBranchStore.DONE.equals(store.begin(gid, branch, "compensate", DtmBranchStore.STARTED))) return Result.SUCCESS;
        try {
            if (run != null && run.stages.get(stage).isIrreversible()) {
                // Never compensated by the technical layer.
            } else if (run != null && DtmBranchStore.DONE.equals(action)) {
                run.stages.get(stage).compensate();
            } else {
                String evidence = store.evidence(gid, branch).orElse("");
                if (evidence.isEmpty()) {
                    if (DtmBranchStore.STARTED.equals(action)) return Result.ERROR; // committed or not, no evidence
                    throw new IllegalStateException("SOURCE_SAGA_EVIDENCE_REQUIRED: " + gid + "/" + branch);
                }
                evidenceCompensator.accept(evidence);
            }
        } catch (RuntimeException | Error failure) {
            SagaLogManager.appendCurrentTrace("dtmSaga", "RECOVERY_REQUIRED", String.valueOf(failure.getMessage()));
            return Result.ERROR; // DTM retries with backoff
        }
        store.set(gid, branch, "compensate", DtmBranchStore.DONE);
        SagaLogManager.appendCurrentTrace("dtmSaga", "COMPENSATION_DONE", gid + "/" + branch);
        return Result.SUCCESS;
    }

    @Override
    public void close() {
        ingress.stop(0);
        handlers.shutdownNow();
    }
}
