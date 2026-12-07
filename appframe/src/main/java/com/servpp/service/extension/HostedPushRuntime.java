package com.servpp.service.extension;

/**
 * Executes a generated service whose APP push group is hosted in QService. Open Basic always runs the generated body
 * locally; the QService client of spp-distributed supplies this SPI. Found through {@link java.util.ServiceLoader}.
 */
public interface HostedPushRuntime {
    /** Whether the push group {@code domain}.{@code group} is bound to a hosted release. */
    boolean isBound(String domain, String group);

    /** Runs {@code service} in the hosted release; false when the group is unbound and the local body must run. */
    boolean invoke(String domain, String group, String service, String[] names, Object[] arguments);
}
