package com.servpp.service.runtime;

import com.servpp.service.repository.ServiceWiring;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The generated index of one generated project's applications (NGR): names, domains and one typed constructor call
 * per application. A host that is not compiled against the generated code (spptest, APP examples, the shared test
 * entry point) loads it once at boot by its fixed name ({@link #load()}); everything after that is generated code.
 */
public interface GeneratedApplications {
    /** Declared applications in declaration order: name to deployed domains. */
    Map<String, List<String>> applications();

    /** Constructs application {@code name}; every service is built and wired by the generated code. */
    GeneratedApplication boot(String name, ServiceWiring wiring);

    /** True when the generator wrote per-domain catalogs (catalog folders domains/DOMAIN/): several domains or declared applications. */
    boolean domainCatalogs();

    /** The deployment names of every generated service of the project, in every domain (test diagnostics only). */
    Set<String> sourceServices();

    /** The application deploying {@code domain}, or the only application when {@code domain} is null. */
    default String applicationOf(String domain) {
        String found = null;
        for (var entry : applications().entrySet()) {
            if (domain != null && !entry.getValue().contains(domain)) continue;
            if (found != null) throw new IllegalArgumentException(domain == null
                    ? "APP_APPLICATION_NAME_REQUIRED: the project declares several applications"
                    : "Domain " + domain + " has multiple deployments. Declare application <name> in the test file.");
            found = entry.getKey();
        }
        if (found == null) throw new IllegalArgumentException(domain == null
                ? "APP_APPLICATION_NOT_DECLARED" : "No application deploys domain " + domain);
        return found;
    }

    /** The fixed name of the generated index class (one generated project per class loader). */
    String INDEX_CLASS = "com.servpp.generated.SppApplications";

    /**
     * The generated index on the classpath: the one class the generator writes at a fixed name, loaded once at boot
     * (the way a launcher names a main class). Everything after this call is generated code.
     */
    static GeneratedApplications load() {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) loader = GeneratedApplications.class.getClassLoader();
        try {
            return (GeneratedApplications) Class.forName(INDEX_CLASS, true, loader).getConstructor().newInstance();
        } catch (ClassNotFoundException missing) {
            throw new IllegalStateException("APP_GENERATED_APPLICATIONS_MISSING: no generated application index "
                    + INDEX_CLASS + " on the classpath", missing);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("APP_GENERATED_APPLICATIONS_INVALID: " + INDEX_CLASS, failure);
        }
    }
}
