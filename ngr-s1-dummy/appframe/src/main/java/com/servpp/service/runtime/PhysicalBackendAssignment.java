package com.servpp.service.runtime;

import java.util.Map;

public record PhysicalBackendAssignment(String serviceName,
                                        String transactionKind,
                                        String targetName,
                                        String backendName,
                                        String adapterName,
                                        boolean explicitBinding,
                                        String bindingScope,
                                        String bindingKey,
                                        boolean resolved,
                                        boolean adapterAvailable,
                                        boolean adapterSupportsTransaction,
                                        String adapterImplementationType,
                                        Map<String, String> adapterConfiguration) {
    public PhysicalBackendAssignment {
        serviceName = normalize(serviceName);
        transactionKind = normalize(transactionKind);
        targetName = normalize(targetName);
        backendName = normalizeNullable(backendName);
        adapterName = normalizeNullable(adapterName);
        bindingScope = normalizeWithDefault(bindingScope, "UNRESOLVED");
        bindingKey = normalize(bindingKey);
        adapterImplementationType = normalizeNullable(adapterImplementationType);
        adapterConfiguration = adapterConfiguration == null ? Map.of()
                : adapterConfiguration instanceof LazyConfiguration ? adapterConfiguration : Map.copyOf(adapterConfiguration);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    private static String normalizeNullable(String value) {
        return value == null ? null : value.trim();
    }

    private static String normalizeWithDefault(String value, String defaultValue) {
        String normalized = normalize(value);
        return normalized.isEmpty() ? defaultValue : normalized;
    }

    /**
     * An immutable configuration map computed on first read: the per-call resolution of the executing backend rarely
     * reads it, so it is not rebuilt on every transaction. Same content as the eager copy, taken at first use.
     */
    static final class LazyConfiguration extends java.util.AbstractMap<String, String> {
        private final java.util.function.Supplier<Map<String, String>> source;
        private volatile Map<String, String> value;

        LazyConfiguration(java.util.function.Supplier<Map<String, String>> source) {
            this.source = source;
        }

        private Map<String, String> value() {
            Map<String, String> current = value;
            if (current == null) {
                current = Map.copyOf(source.get());
                value = current;
            }
            return current;
        }

        @Override public java.util.Set<Entry<String, String>> entrySet() { return value().entrySet(); }
        @Override public String get(Object key) { return value().get(key); }
        @Override public boolean containsKey(Object key) { return value().containsKey(key); }
        @Override public int size() { return value().size(); }
    }
}
