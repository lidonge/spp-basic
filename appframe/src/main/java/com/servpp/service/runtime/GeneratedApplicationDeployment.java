package com.servpp.service.runtime;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

/**
 * Boots a generated application in-process (NGR): loads the PHY/APP catalogs the compiler resolved for its domains,
 * then constructs the generated {@code <App>Application}, which builds and wires every service itself, and installs
 * those services. No service is discovered from metadata; no business orchestration is implemented here.
 */
public final class GeneratedApplicationDeployment {
    private GeneratedApplicationDeployment() { }

    /** Boots application {@code applicationName} (null: the only application of the generated project). */
    public static GeneratedApplication install(LocalGeneratedServiceRuntime runtime, String applicationName) {
        var index = GeneratedApplications.load();
        String name = applicationName == null ? index.applicationOf(null) : applicationName;
        List<String> domains = index.applications().get(name);
        if (domains == null) throw new IllegalStateException("APP_APPLICATION_NOT_DECLARED: " + applicationName);
        if (index.domainCatalogs()) configure(runtime, name, domains);
        else if (GeneratedApplicationDeployment.class.getResource("/META-INF/spp/physical.properties") != null)
            runtime.loadPhysicalRuntimeCatalog("/META-INF/spp/physical.properties");
        var application = index.boot(name, runtime.wiring());
        runtime.install(application);
        return application;
    }

    /** The APP/PHY catalogs of the application's domains, as the compiler resolved them per application. */
    private static void configure(LocalGeneratedServiceRuntime runtime, String name, List<String> domains) {
        Properties ddl = new Properties(), physical = new Properties(), roles = new Properties();
        roles.setProperty("roleParticipant.count", "0");
        for (String domain : domains) {
            String root = "/META-INF/spp/domains/" + domain + "/";
            Properties domainPhysical = read("/META-INF/spp/applications/" + name + "/" + domain + ".physical.properties");
            // Community runs every domain of the application in this process; multi-process routes are an Enterprise feature.
            if (!domainPhysical.getProperty("domainRoutes", "").isBlank())
                throw com.servpp.service.extension.DistributedExtensions.required("APP domainRoute (multi-process deployment) of domain " + domain);
            if (!domainPhysical.getProperty("config.domainRpcToken", "").isBlank())
                throw com.servpp.service.extension.DistributedExtensions.required("PHY domainRpcToken (multi-process deployment) of domain " + domain);
            merge(ddl, read(root + "app-ddl.properties"));
            merge(physical, domainPhysical);
            appendIndexed(roles, read(root + "role-participants.properties"), "roleParticipant");
        }
        runtime.loadAppDdlCatalog(stream(ddl));
        runtime.loadPhysicalRuntimeCatalog(stream(physical));
        runtime.loadRoleParticipantPlans(stream(roles));
    }

    private static Properties read(String resource) {
        Properties values = new Properties();
        try (var input = GeneratedApplicationDeployment.class.getResourceAsStream(resource)) {
            if (input == null) throw new IllegalStateException("APP_DOMAIN_CATALOG_MISSING: " + resource);
            values.load(input); return values;
        } catch (IOException failure) { throw new IllegalStateException("APP_DOMAIN_CATALOG_READ_FAILED: " + resource, failure); }
    }
    private static ByteArrayInputStream stream(Properties values) {
        try {
            var output = new ByteArrayOutputStream(); values.store(output, "APP deployment aggregate");
            return new ByteArrayInputStream(output.toByteArray());
        } catch (IOException failure) { throw new IllegalStateException(failure); }
    }
    static void merge(Properties target, Properties source) {
        Set<String> lists = Set.of("tables", "backends", "repositories", "remoteServices", "quantumStores", "physicalSourceFiles", "domainRoutes");
        for (String name : source.stringPropertyNames()) {
            String incoming = source.getProperty(name), current = target.getProperty(name);
            if (current == null || current.equals(incoming)) target.setProperty(name, incoming);
            else if (lists.contains(name) || name.endsWith(".bindings") || name.endsWith(".attributes")) {
                var items = new LinkedHashSet<String>();
                for (String value : (current + "," + incoming).split(",")) if (!value.isBlank()) items.add(value);
                target.setProperty(name, String.join(",", items));
            } else throw new IllegalStateException("APP_SHARED_RESOURCE_CONFIGURATION_CONFLICT: " + name);
        }
    }
    private static void appendIndexed(Properties target, Properties source, String section) {
        int offset = Integer.parseInt(target.getProperty(section + ".count", "0"));
        int count = Integer.parseInt(source.getProperty(section + ".count", "0"));
        for (int index = 0; index < count; index++) {
            String from = section + "." + index + ".", to = section + "." + (offset + index) + ".";
            for (String key : source.stringPropertyNames()) if (key.startsWith(from)) target.setProperty(to + key.substring(from.length()), source.getProperty(key));
        }
        target.setProperty(section + ".count", Integer.toString(offset + count));
    }
}
