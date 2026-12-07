package com.servpp.service.transaction;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** Official parallel dispatcher; joins every started write before commit or recovery. */
final class TransactionTasks {
    private TransactionTasks() { }
    static void run(List<Runnable> tasks) {
        var futures = tasks.stream().map(CompletableFuture::runAsync).toList();
        try { CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join(); }
        catch (CompletionException ignored) { }
        Throwable failure = null;
        for (var future : futures) {
            try { future.join(); }
            catch (CompletionException rejected) {
                Throwable cause = rejected.getCause();
                if (failure == null) failure = cause;
                else if (failure != cause) failure.addSuppressed(cause);
            }
        }
        if (failure instanceof Error error) throw error;
        if (failure instanceof RuntimeException runtime) throw runtime;
        if (failure != null) throw new IllegalStateException("PARALLEL_TRANSACTION_UPDATE_FAILED", failure);
    }
}
