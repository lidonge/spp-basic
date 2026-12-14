package com.servpp.service.runtime;

import com.servpp.service.Service;
import java.util.List;
import java.util.Map;

/**
 * A generated {@code <App>Application} (NGR): every service of the application constructed with its callees and
 * wired in generated code. Nothing is discovered from metadata; a host registers {@link #services()} as they are.
 */
public interface GeneratedApplication {
    /** The APP application name. */
    String name();

    /** The domains the application deploys, in declaration order. */
    List<String> domains();

    /** Every service of the application by deployment name ({@code <domain>.<service>}), in construction order. */
    Map<String, Service> services();

    GeneratedServiceKind serviceKind(String qualifiedName);

    /** The generated request type of service {@code qualifiedName}, or null when the application has no such service. */
    Class<?> requestType(String qualifiedName);
}
