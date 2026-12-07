package com.servpp.sdk.basic;

import java.util.Map;

/**
 * A command supplied by a closed module, for example {@code calc deploy} and {@code prefab deploy}, which publish to
 * QService (spp-distributed QService tools). Found through {@link java.util.ServiceLoader}.
 */
public interface CliExtension {
    /** The first command word, for example {@code calc}. */
    String command();

    Map<String, Object> run(String[] arguments) throws Exception;
}
