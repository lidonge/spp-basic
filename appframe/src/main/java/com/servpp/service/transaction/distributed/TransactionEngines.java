package com.servpp.service.transaction.distributed;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** ServiceLoader registry of {@link TransactionEngineProvider}, keyed by name. */
public final class TransactionEngines {
    private TransactionEngines() { }

    public static List<TransactionEngineProvider> available() {
        List<TransactionEngineProvider> engines = new ArrayList<>();
        engines.addAll(com.servpp.service.extension.DistributedExtensions.load(TransactionEngineProvider.class));
        return engines;
    }

    public static Optional<TransactionEngineProvider> find(String name) {
        return available().stream().filter(engine -> engine.name().equals(name)).findFirst();
    }

    /** The engine called {@code name}, or the clear failure that the closed module providing it is missing. */
    public static TransactionEngineProvider require(String name, String usage) {
        return find(name).orElseThrow(() -> com.servpp.service.extension.DistributedExtensions.required(
                "Transaction engine '" + name + "' (" + usage + ")"));
    }
}
