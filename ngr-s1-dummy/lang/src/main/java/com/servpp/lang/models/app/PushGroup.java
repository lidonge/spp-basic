package com.servpp.lang.models.app;

import java.util.List;

/** APP declaration for a set of quantum updates with one deployment home. */
public record PushGroup(String name, List<String> services, String encoding) {
    public static final String DEFAULT_ENCODING = "binary";

    public PushGroup {
        services = List.copyOf(services);
        if (encoding == null) encoding = DEFAULT_ENCODING;
    }
}
