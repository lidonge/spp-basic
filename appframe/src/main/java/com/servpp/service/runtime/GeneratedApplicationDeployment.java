package com.servpp.service.runtime;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/** Loads APP's declared local domains; no business orchestration is implemented here. */
public final class GeneratedApplicationDeployment {
    private GeneratedApplicationDeployment() { }
    public static Properties install(LocalGeneratedServiceRuntime runtime, String applicationName) {
        Properties applications = read("/META-INF/spp/applications.properties", true);
        String prefix = null;
        for (int index = 0; index < Integer.parseInt(applications.getProperty("application.count", "0")); index++) {
            String candidate = "application." + index + ".";
            if (applicationName == null || applicationName.equals(applications.getProperty(candidate + "name"))) {
                if (prefix != null) throw new IllegalStateException("APP_APPLICATION_NAME_REQUIRED");
                prefix = candidate;
            }
        }
        if (prefix == null) throw new IllegalStateException("APP_APPLICATION_NOT_DECLARED: " + applicationName);
        List<String> domains = List.of(applications.getProperty(prefix + "domains").split(","));
        var domainPhysical = new java.util.LinkedHashMap<String, Properties>();
        for (String domain : domains) domainPhysical.put(domain, read("/META-INF/spp/domains/" + domain + "/physical.properties", true));
        DeploymentContracts.validate(applications, prefix, domainPhysical);
        var allPhysical = new java.util.LinkedHashMap<String,Properties>(domainPhysical);
        for (String domain : applications.getProperty("sourceDomains",String.join(",",domains)).split(","))
            allPhysical.putIfAbsent(domain,read("/META-INF/spp/domains/"+domain+"/physical.properties",true));
        boolean extension = extensionCoordinated(applications, prefix, domainPhysical);
        boolean unifiedExtension = extension && "UNIFIED_SERVICE".equals(applications.getProperty(prefix + "quantumSystem"));
        boolean perDomainStores = extension && !unifiedExtension;
        if (unifiedExtension || (DeploymentContracts.usesCrossDomainQuantumTransfer(domainPhysical) && !perDomainStores))
            unifyLocalQuantumStores(domainPhysical);
        Properties ddl = new Properties(), physical = new Properties(), services = new Properties(), roles = new Properties(), web = new Properties();
        roles.setProperty("roleParticipant.count", "0");
        web.setProperty("expose.count", "0"); web.setProperty("start.count", "0");
        for (String domain : domains) {
            String root = "/META-INF/spp/domains/" + domain + "/";
            merge(ddl, read(root + "app-ddl.properties", true));
            merge(physical, perDomainStores
                    ? perDomainStore(domainPhysical.get(domain), applications.getProperty(prefix + "quantumResource"), domain)
                    : domainPhysical.get(domain));
            merge(services, read(root + "services.properties", true));
            appendIndexed(roles, read(root + "role-participants.properties", true), "roleParticipant");
            Properties entries = read(root + "web.properties", true);
            appendIndexed(web, entries, "expose"); appendIndexed(web, entries, "start");
            registerPrefabs(read(root + "prefabs.properties", false));
            InternationalizedConstants.configure(domain, read(root + "constants.properties", true));
        }
        runtime.loadAppDdlCatalog(stream(ddl));
        runtime.loadPhysicalRuntimeCatalog(stream(physical));
        runtime.loadRoleParticipantPlans(stream(roles));
        GeneratedRoleIdentityContextBinder.configure(roles);
        runtime.registerGeneratedServices(com.servpp.service.server.DefaultServiceContainer.getInstance(), stream(services));
        DomainServiceRouter.configure(applications,prefix,domains,allPhysical);
        web.setProperty("entryDomain", applications.getProperty(prefix + "entryDomain"));
        web.setProperty("domains", String.join(",", domains));
        return web;
    }
    /** The prefab functions the generated domain declares (prefab.N.name/hash/text); LOCAL evaluates them itself. */
    public static void registerPrefabs(Properties prefabs) {
        for (int index = 0; index < Integer.parseInt(prefabs.getProperty("prefab.count", "0").trim()); index++) {
            String root = "prefab." + index + ".";
            com.servpp.service.transaction.QuantumPrefabs.register(prefabs.getProperty(root + "text"), prefabs.getProperty(root + "hash"));
        }
    }
    public static boolean isPresent() { return GeneratedApplicationDeployment.class.getResource("/META-INF/spp/applications.properties") != null; }
    private static Properties read(String resource, boolean required) {
        Properties values = new Properties();
        try (var input = GeneratedApplicationDeployment.class.getResourceAsStream(resource)) {
            if (input == null) { if (required) throw new IllegalStateException("APP_DOMAIN_CATALOG_MISSING: " + resource); return values; }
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
    /**
     * True when every quantum-owning domain's store is a closed-module store that settles a cross-domain transfer itself
     * under the APP quantum system (for example per-domain TCC stores on one DTM coordinator): those stores stay per
     * domain and are not unified into one LOCAL store.
     */
    static boolean extensionCoordinated(Properties applications, String prefix, Map<String, Properties> domains) {
        String system = applications.getProperty(prefix + "quantumSystem");
        String resource = applications.getProperty(prefix + "quantumResource");
        if (system == null || resource == null) return false;
        boolean any = false;
        for (Properties domain : domains.values()) {
            if (domain.getProperty("quantumStores", "").isBlank()) continue;
            if (DeploymentContracts.extensionCoordinatorIdentity(system, domain, "quantumStore." + resource + ".") == null) return false;
            any = true;
        }
        return any;
    }

    /**
     * The domain's physical catalog with its quantum store {@code resource} renamed {@code resource_domain}: each domain
     * keeps its own store (its own database) in the merged process catalog, and the closed module binds them together.
     */
    static Properties perDomainStore(Properties domain, String resource, String domainName) {
        String renamed = resource + "_" + domainName, root = "quantumStore." + resource + ".";
        Properties result = new Properties();
        for (String key : domain.stringPropertyNames()) {
            String value = domain.getProperty(key);
            if (key.startsWith(root)) result.setProperty("quantumStore." + renamed + "." + key.substring(root.length()), value);
            else if (key.equals("quantumStores"))
                result.setProperty(key, String.join(",", java.util.Arrays.stream(value.split(","))
                        .map(name -> name.trim().equals(resource) ? renamed : name.trim()).toList()));
            else if (key.startsWith("backend.") && (key.endsWith(".quantumStore") || key.endsWith(".config.quantumStore"))
                    && resource.equals(value.trim())) result.setProperty(key, renamed);
            else result.setProperty(key, value);
        }
        return result;
    }

    /** The deployment contract has already checked that these aliases share one JDBC store or one QService. */
    static void unifyLocalQuantumStores(Map<String, Properties> domains) {
        Properties owner = domains.values().stream()
                .filter(properties -> !properties.getProperty("quantumStores", "").isBlank()).findFirst().orElseThrow();
        String canonical = owner.getProperty("quantumStores").split(",")[0];
        String canonicalRoot = "quantumStore." + canonical + ".";
        Properties configuration = new Properties();
        for (String key : owner.stringPropertyNames())
            if (key.startsWith(canonicalRoot) && !key.equals(canonicalRoot + "attributes"))
                configuration.setProperty(key, owner.getProperty(key));
        if ("jdbc-quantum".equals(owner.getProperty(canonicalRoot + "adapter")))
            configuration.setProperty(canonicalRoot + "adapter", "jdbcQuantum");

        // The one store serves every domain, so it carries the quantum definitions of all of them. Each attribute is
        // defined once under its own identity; an attribute several domains declare must be declared identically.
        var definitions = new java.util.LinkedHashMap<String, List<String>>();
        var definedBy = new java.util.LinkedHashMap<String, String>();
        for (var entry : domains.entrySet()) {
            Properties domain = entry.getValue();
            for (String name : domain.getProperty("quantumStores", "").split(",")) {
                if (name.isBlank()) continue;
                String root = "quantumStore." + name + ".";
                int count = Integer.parseInt(domain.getProperty(root + "definitionCount", "0").trim());
                for (int index = 0; index < count; index++) {
                    String from = root + "definition." + index + ".";
                    String attribute = domain.getProperty(from + "attributeId", "").trim();
                    List<String> shape = List.of(domain.getProperty(from + "numberType", ""), domain.getProperty(from + "minValue", ""),
                            domain.getProperty(from + "maxValue", ""), domain.getProperty(from + "scale", ""));
                    var previous = definitions.putIfAbsent(attribute, shape);
                    if (previous == null) definedBy.put(attribute, entry.getKey());
                    else if (!previous.equals(shape))
                        throw new IllegalStateException("QUANTUM_DEFINITION_CONFLICT: quantum attribute " + attribute
                                + " is defined by domain " + definedBy.get(attribute) + " as " + previous + " and by domain "
                                + entry.getKey() + " as " + shape + "; a shared attribute must be defined identically.");
                }
            }
        }
        configuration.keySet().removeIf(key -> key.toString().startsWith(canonicalRoot + "definition"));
        configuration.setProperty(canonicalRoot + "definitionCount", Integer.toString(definitions.size()));
        int position = 0;
        for (var definition : definitions.entrySet()) {
            String to = canonicalRoot + "definition." + position++ + ".";
            configuration.setProperty(to + "attributeId", definition.getKey());
            var shape = definition.getValue();
            configuration.setProperty(to + "numberType", shape.get(0));
            configuration.setProperty(to + "minValue", shape.get(1));
            configuration.setProperty(to + "maxValue", shape.get(2));
            configuration.setProperty(to + "scale", shape.get(3));
        }

        for (Properties domain : domains.values()) {
            var attributes = new LinkedHashSet<String>();
            for (String name : domain.getProperty("quantumStores", "").split(",")) {
                if (name.isBlank()) continue;
                String root = "quantumStore." + name + ".";
                for (String attribute : domain.getProperty(root + "attributes", "").split(","))
                    if (!attribute.isBlank()) attributes.add(attribute);
            }
            domain.keySet().removeIf(key -> key.toString().startsWith("quantumStore."));
            domain.setProperty("quantumStores", canonical);
            domain.setProperty(canonicalRoot + "attributes", String.join(",", attributes));
            for (String backend : domain.getProperty("backends", "").split(","))
                if (!backend.isBlank()) domain.setProperty("backend." + backend + ".quantumStore", canonical);
        }
        owner.putAll(configuration);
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
