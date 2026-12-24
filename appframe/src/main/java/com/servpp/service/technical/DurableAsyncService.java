package com.servpp.service.technical;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.runtime.SppDateTimeJson;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Logger;

/** Durable, at-least-once invocation of an idempotent service with a stable unique key. */
public final class DurableAsyncService implements ProceedingService {
    private static final Logger LOG = Logger.getLogger(DurableAsyncService.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private ScheduledThreadPoolExecutor pool;
    private CallLog log;
    private Consumer<List<byte[]>> execute;
    private final ArrayDeque<Long> pending = new ArrayDeque<>();
    private String fsync;
    private int batchSize;
    private int batchMillis;
    private String name;
    private boolean closed;
    private IOException failure;
    private RuntimeException lastError;

    @Override public synchronized void configure(Map<String, String> configuration) {
        if (pool != null || closed) throw new IllegalStateException("Already bound");
        for (String key : configuration.keySet())
            if (!key.equals("fsync")) throw new IllegalArgumentException("Unknown durable insert option: " + key);
        fsync = configuration.get("fsync");
    }

    @Override public synchronized <T> void bind(String service, Class<T> type, Consumer<T> proceed) {
        start(service, type, rows -> proceed.accept(rows.getFirst()), 1);
    }

    @Override public synchronized <T> void bindBatch(String service, Class<T> type, Consumer<List<T>> proceed) {
        start(service, type, proceed, Integer.parseInt(System.getProperty("spp.async.batchSize", "64")));
    }

    private <T> void start(String service, Class<T> type, Consumer<List<T>> proceed, int size) {
        if (pool != null || closed) throw new IllegalStateException("Already bound");
        if (!service.matches("[A-Za-z0-9_.$-]+")) throw new IllegalArgumentException("Invalid service name");
        name = service;
        batchSize = size;
        batchMillis = size == 1 ? 0 : Integer.parseInt(System.getProperty("spp.async.batchMillis", "10"));
        if (size < 1 || batchMillis < 0) throw new IllegalArgumentException("Invalid durable insert batch settings");
        var dir = Path.of(System.getProperty("spp.async.dir", "spp-async"));
        String policy = fsync == null ? System.getProperty("spp.async.fsync", "true") : fsync;
        if (!"true".equalsIgnoreCase(policy) && !"false".equalsIgnoreCase(policy))
            throw new IllegalArgumentException("fsync must be true or false");
        boolean sync = Boolean.parseBoolean(policy);
        var stored = SppDateTimeJson.storedReader(JSON.readerFor(type));
        execute = frames -> {
            var rows = new ArrayList<T>(frames.size());
            try {
                for (byte[] bytes : frames) rows.add(stored.readValue(bytes));
            } catch (IOException error) { throw new UncheckedIOException(error); }
            proceed.accept(rows);
        };
        // Only the head may run, including during retry backoff and startup replay.
        pool = new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().daemon()
                .inheritInheritableThreadLocals(false).name("spp-" + service + "-", 0).factory());
        pool.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        try {
            log = new CallLog(dir.resolve(service + ".calls"), sync);
            pending.addAll(log.recover());
            if (!pending.isEmpty()) pool.execute(() -> attempt(0));
        } catch (IOException error) {
            close();
            throw new UncheckedIOException(error);
        } catch (RuntimeException error) {
            close();
            throw error;
        }
    }

    @Override public boolean critical() { return true; }

    @Override public synchronized void handle(TechnicalInvocation invocation) {
        if (closed || log == null || !invocation.serviceName().equals(name)
                || invocation.phase() != TechnicalInvocation.Phase.BEFORE || invocation.call().replayed())
            throw new IllegalStateException("Expected a bound before hook");
        if (failure != null) throw new UncheckedIOException(failure);
        try {
            pending.addLast(log.append(invocation.call().snapshotArgument(JSON)));
            if (pending.size() == 1) pool.schedule(() -> attempt(0), batchMillis, TimeUnit.MILLISECONDS);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        invocation.call().complete(null);
    }

    private void attempt(int retry) {
        var offsets = new ArrayList<Long>();
        var frames = new ArrayList<byte[]>();
        try {
            synchronized (this) {
                if (closed || failure != null) return;
                int bytes = 0;
                for (long offset : pending) {
                    offsets.add(offset);
                    byte[] frame = log.call(offset);
                    frames.add(frame);
                    bytes += frame.length;
                    if (frames.size() == batchSize || bytes >= 16 * 1024 * 1024) break;
                }
            }
            try {
                deliver(frames);
            } catch (RuntimeException error) {
                retry(offsets.getFirst(), retry, error);
                return;
            }
            synchronized (this) {
                log.done(offsets, offsets.size() == pending.size());
                for (long offset : offsets) pending.removeFirst();
                lastError = null;
                if (pending.isEmpty()) notifyAll();
                else if (!closed) pool.execute(() -> attempt(0));
            }
        } catch (IOException error) {
            synchronized (this) {
                failure = error;
                notifyAll();
            }
            LOG.severe(name + " call log I/O failure, restart required: " + error);
        }
    }

    private void deliver(List<byte[]> frames) {
        try {
            execute.accept(frames);
        } catch (RuntimeException error) {
            if (!"PERSISTENCE_ALREADY_EXISTS".equals(error.getMessage())) throw error;
            // A duplicate rolls back the entire statement. Only a singleton is known to exist.
            if (frames.size() == 1) return;
            int mid = frames.size() / 2;
            deliver(frames.subList(0, mid));
            deliver(frames.subList(mid, frames.size()));
        }
    }

    // A bounded burst, then a cooldown and another burst. Keep even permanent failures on disk.
    private synchronized void retry(long offset, int retry, RuntimeException error) {
        if (closed || failure != null) return;
        lastError = error;
        if (retry == 0) LOG.warning(name + " pending at " + offset + " (" + error.getClass().getSimpleName() + ")");
        long delay = retry < 6 ? 50L << retry : 10_000L;
        pool.schedule(() -> attempt(retry < 6 ? retry + 1 : 0), delay, TimeUnit.MILLISECONDS);
    }

    @Override public synchronized void awaitIdle() {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!pending.isEmpty()) {
            if (failure != null) throw new UncheckedIOException(failure);
            long remaining = end - System.nanoTime();
            if (closed || remaining <= 0) throw new IllegalStateException(name + " still has " + pending.size() + " pending calls", lastError);
            try { TimeUnit.NANOSECONDS.timedWait(this, remaining); }
            catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(error);
            }
        }
    }

    @Override public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
            notifyAll();
            if (pool == null) return;
            pool.shutdown();
        }
        try {
            if (!pool.awaitTermination(30, TimeUnit.SECONDS)) throw new IllegalStateException(name + " worker still running");
            if (log != null) log.close();
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(error);
        }
    }
}
