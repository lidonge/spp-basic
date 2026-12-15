package com.servpp.service.runtime;

import com.servpp.service.repository.ServiceWiring;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The generated index of one generated project's applications (NGR): names, domains and one typed constructor call
 * per application. A host that is not compiled against the generated code (spptest, APP examples, the shared test
 * entry point) loads it once at boot ({@link #load()}); everything after that is generated code.
 */
public interface GeneratedApplications {
    /** Declared applications in declaration order: name to deployed domains. */
    Map<String, List<String>> applications();

    /** Constructs the application with its generated JDBC bindings and the host's technical handles. */
    GeneratedApplication bootLocal(String name, LocalResources runtime);

    /** Hosts that keep the test entry point can supply its JDBC handles directly. */
    default GeneratedApplication bootLocal(String name, com.servpp.service.test.GeneratedApp app) {
        return bootLocal(name, app.resources());
    }

    GeneratedExamples examples(String name);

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

    /** The one-line boot pointer the generator writes next to its catalogs: the name of the generated index class. */
    String INDEX_RESOURCE = "META-INF/spp/application-index";

    /**
     * The generated index on the classpath: the generator writes {@code <basePackage>.SppApplications} and names it in
     * {@link #INDEX_RESOURCE} (like a launcher's main-class entry); it is loaded once at boot. Everything after this
     * call is generated code.
     */
    static GeneratedApplications load() {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) loader = GeneratedApplications.class.getClassLoader();
        String name;
        try (var input = loader.getResourceAsStream(INDEX_RESOURCE)) {
            if (input == null) throw new IllegalStateException(
                    "APP_GENERATED_APPLICATIONS_MISSING: no " + INDEX_RESOURCE + " on the classpath (regenerate the S++ sources)");
            name = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("APP_GENERATED_APPLICATIONS_UNREADABLE: " + INDEX_RESOURCE, failure);
        }
        try {
            return (GeneratedApplications) Class.forName(name, true, loader).getConstructor().newInstance();
        } catch (ReflectiveOperationException | ClassCastException failure) {
            throw new IllegalStateException("APP_GENERATED_APPLICATIONS_INVALID: " + name, failure);
        }
    }
}
