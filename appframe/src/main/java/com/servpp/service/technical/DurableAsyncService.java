package com.servpp.service.technical;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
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
    private Consumer<byte[]> execute;
    private String name;
    private int pending;
    private boolean closed;
    private IOException failure;
    private RuntimeException lastError;

    @Override public synchronized <T> void bind(String service, Class<T> type, Consumer<T> proceed) {
        if (pool != null || closed) throw new IllegalStateException("Already bound");
        if (!service.matches("[A-Za-z0-9_.$-]+")) throw new IllegalArgumentException("Invalid service name");
        name = service;
        int threads = Integer.parseInt(System.getProperty("spp.async.threads", "2"));
        if (threads < 1) throw new IllegalArgumentException("spp.async.threads must be positive");
        var dir = Path.of(System.getProperty("spp.async.dir", "spp-async"));
        boolean sync = !"false".equalsIgnoreCase(System.getProperty("spp.async.fsync"));
        execute = bytes -> {
            T argument;
            try { argument = JSON.readValue(bytes, type); }
            catch (IOException error) { throw new UncheckedIOException(error); }
            proceed.accept(argument);
        };
        pool = new ScheduledThreadPoolExecutor(threads, Thread.ofPlatform().daemon()
                .inheritInheritableThreadLocals(false).name("spp-" + service + "-", 0).factory());
        pool.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        try {
            log = new CallLog(dir.resolve(service + ".calls"), sync);
            for (long offset : log.recover()) submit(offset);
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
            submit(log.append(invocation.call().snapshotArgument(JSON)));
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        invocation.call().complete(null);
    }

    private void submit(long offset) {
        pending++;
        pool.execute(() -> attempt(offset, 0));
    }

    private void attempt(long offset, int retry) {
        try {
            byte[] bytes;
            synchronized (this) {
                if (closed || failure != null) return;
                bytes = log.call(offset);
            }
            try {
                execute.accept(bytes);
            } catch (RuntimeException error) {
                if (!"PERSISTENCE_ALREADY_EXISTS".equals(error.getMessage())) {
                    retry(offset, retry, error);
                    return;
                }
            }
            synchronized (this) {
                if (failure != null) return;
                log.done(offset, pending == 1);
                if (--pending == 0) {
                    lastError = null;
                    notifyAll();
                }
            }
        } catch (IOException error) {
            synchronized (this) {
                failure = error;
                notifyAll();
            }
            LOG.severe(name + " call log I/O failure, restart required: " + error);
        }
    }

    // A bounded burst, then a cooldown and another burst. Keep even permanent failures on disk.
    private synchronized void retry(long offset, int retry, RuntimeException error) {
        if (closed || failure != null) return;
        lastError = error;
        if (retry == 0) LOG.warning(name + " pending at " + offset + " (" + error.getClass().getSimpleName() + ")");
        long delay = retry < 6 ? 50L << retry : 10_000L;
        pool.schedule(() -> attempt(offset, retry < 6 ? retry + 1 : 0), delay, TimeUnit.MILLISECONDS);
    }

    @Override public synchronized void awaitIdle() {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (pending > 0) {
            if (failure != null) throw new UncheckedIOException(failure);
            long remaining = end - System.nanoTime();
            if (closed || remaining <= 0) throw new IllegalStateException(name + " still has " + pending + " pending calls", lastError);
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
