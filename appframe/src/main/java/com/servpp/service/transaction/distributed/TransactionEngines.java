package com.servpp.service.transaction.distributed;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;

/** ServiceLoader registry of {@link TransactionEngineProvider}, keyed by name. */
public final class TransactionEngines {
    private TransactionEngines() { }

    public static List<TransactionEngineProvider> available() {
        List<TransactionEngineProvider> engines = new ArrayList<>();
        for (var engine : ServiceLoader.load(TransactionEngineProvider.class)) engines.add(engine);
        return engines;
    }

    public static Optional<TransactionEngineProvider> find(String name) {
        return available().stream().filter(engine -> engine.name().equals(name)).findFirst();
    }
}
