package com.servpp.sdk.basic;

import java.util.Map;

/** A command-line command supplied by a closed module. Found through {@link java.util.ServiceLoader}. */
public interface CliExtension {
    /** The first command word. */
    String command();

    Map<String, Object> run(String[] arguments) throws Exception;
}
