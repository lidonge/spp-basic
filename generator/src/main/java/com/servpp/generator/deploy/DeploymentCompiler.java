package com.servpp.generator.deploy;

import com.servpp.generator.extension.GeneratorArtifactHook;
import com.servpp.lang.emit.native_.AppWiringEmit;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * Decides, at generation time, everything the generic runtime used to decide from {@code applications.properties} when an
 * application started (NGR slice S7): checks the APP deployment contract ({@link DeploymentContracts}), detects shared
 * resource conflicts between the domains of an application, selects per-domain or unified quantum stores and unifies the
 * quantum definitions. A violated contract is a generation error with the same diagnostic code the runtime used to throw.
 * The result is written as constants into the generated {@code <App>Application} ({@link #members}) and as the resolved
 * per-application physical catalogs.
 */
public final class DeploymentCompiler {
    private DeploymentCompiler() { }

    /** The resolved deployment of one application: the Java member source for {@code <App>Application} and the resolved PHY catalogs. */
    public record Resolved(String name, String members, Map<String, Properties> physicalByDomain,
                           Properties physical, Properties ddl, Properties roles, boolean perDomainStores,
                           boolean hasGenerationExtension) implements AppWiringEmit.Deployment {
        @Override public String members(AppWiringEmit.JdbcSources sources, List<AppWiringEmit.DomainServices> domains,
                                        String basePackage) {
            return members + new LocalWiringCompiler(physical, ddl, roles, perDomainStores, hasGenerationExtension)
                    .members(sources, domains, basePackage);
        }
    }

    /**
     * Resolves every application of {@code catalogRoot} ({@code META-INF/spp} below the generated resources). Includes implicit single-domain applications.
     */
    public static List<Resolved> resolve(Path catalogRoot, String implicitDomain) throws IOException {
        return resolve(catalogRoot, implicitDomain, !GeneratorArtifactHook.all().isEmpty());
    }

    public static List<Resolved> resolve(Path catalogRoot, String implicitDomain, boolean hasGenerationExtension) throws IOException {
        Path applicationsFile = catalogRoot.resolve("applications.properties");
        if (implicitDomain != null) {
            var physical = load(catalogRoot.resolve("physical.properties"));
            if (!hasGenerationExtension) requireLocal(implicitDomain, physical);
            return List.of(new Resolved(implicitDomain, "", Map.of(), physical, load(catalogRoot.resolve("app-ddl.properties")),
                    load(catalogRoot.resolve("role-participants.properties")), false, hasGenerationExtension));
        }
        Properties applications = load(applicationsFile);
        var result = new ArrayList<Resolved>();
        for (int index = 0; index < Integer.parseInt(applications.getProperty("application.count", "0")); index++) {
            String prefix = "application." + index + ".";
            List<String> domains = List.of(applications.getProperty(prefix + "domains").split(","));
            var domainPhysical = new LinkedHashMap<String, Properties>();
            for (String domain : domains) domainPhysical.put(domain, load(catalogRoot.resolve("domains/" + domain + "/physical.properties")));
            if (!hasGenerationExtension) domainPhysical.forEach(DeploymentCompiler::requireLocal);
            DeploymentContracts.validate(applications, prefix, domainPhysical);
            boolean extension = extensionCoordinated(applications, prefix, domainPhysical);
            boolean unifiedExtension = extension && "UNIFIED_SERVICE".equals(applications.getProperty(prefix + "quantumSystem"));
            boolean perDomainStores = extension && !unifiedExtension;
            if (unifiedExtension || (DeploymentContracts.usesCrossDomainQuantumTransfer(domainPhysical) && !perDomainStores))
                unifyLocalQuantumStores(domainPhysical);
            var physical = new Properties();
            var ddl = new Properties();
            var roles = new Properties();
            var services = new Properties();
            var resolved = new LinkedHashMap<String, Properties>();
            for (String domain : domains) {
                Properties own = perDomainStores
                        ? perDomainStore(domainPhysical.get(domain), applications.getProperty(prefix + "quantumResource"), domain)
                        : domainPhysical.get(domain);
                resolved.put(domain, own);
                merge(physical, own);
                merge(ddl, load(catalogRoot.resolve("domains/" + domain + "/app-ddl.properties")));
                appendIndexed(roles, load(catalogRoot.resolve("domains/" + domain + "/role-participants.properties")), "roleParticipant");
                merge(services, load(catalogRoot.resolve("domains/" + domain + "/services.properties")));
            }
            String name = applications.getProperty(prefix + "name");
            result.add(new Resolved(name, members(applications, prefix, domains, resolved, perDomainStores,
                    DeploymentContracts.usesCrossDomainQuantumTransfer(domainPhysical)), resolved, physical, ddl, roles,
                    perDomainStores, hasGenerationExtension));
        }
        return result;
    }

    private static Properties load(Path file) throws IOException {
        var properties = new Properties();
        if (!Files.isRegularFile(file)) return properties;
        try (InputStream input = Files.newInputStream(file)) { properties.load(input); }
        return properties;
    }

    // ---- constants -------------------------------------------------------------------------------------------------

    private static String members(Properties applications, String prefix, List<String> domains, Map<String, Properties> physical,
                                  boolean perDomainStores, boolean crossDomain) {
        var out = new StringBuilder();
        out.append("    /** The deployment contract of this application, checked and resolved by the compiler (APP environment, transaction mode, quantum stores). */\n");
        out.append("    public static final class Deployment {\n        private Deployment() { }\n");
        constant(out, "ENVIRONMENT", applications.getProperty(prefix + "environment"));
        constant(out, "TRANSACTION_MODE", applications.getProperty(prefix + "transactionMode"));
        constant(out, "TRANSACTION_RESOURCE", applications.getProperty(prefix + "transactionResource"));
        constant(out, "QUANTUM_SYSTEM", applications.getProperty(prefix + "quantumSystem"));
        constant(out, "QUANTUM_RESOURCE", applications.getProperty(prefix + "quantumResource"));
        constant(out, "ENTRY_DOMAIN", applications.getProperty(prefix + "entryDomain"));
        out.append("        public static final java.util.List<String> DOMAINS = java.util.List.of(")
                .append(String.join(", ", domains.stream().map(DeploymentCompiler::lit).toList())).append(");\n");
        out.append("        /** True when each domain keeps its own quantum store (closed-module coordinated stores); false when one store serves all. */\n");
        out.append("        public static final boolean PER_DOMAIN_QUANTUM_STORES = ").append(perDomainStores).append(";\n");
        out.append("        public static final boolean CROSS_DOMAIN_QUANTUM_TRANSFER = ").append(crossDomain).append(";\n");
        out.append("        public record QuantumDefinition(String attributeId, String numberType, String minValue, String maxValue, String scale) { }\n");
        var storeByDomain = new LinkedHashMap<String, String>();
        var attributesByDomain = new LinkedHashMap<String, List<String>>();
        var definitions = new LinkedHashMap<String, List<String>>();
        for (var entry : physical.entrySet()) {
            Properties domain = entry.getValue();
            var attributes = new LinkedHashSet<String>();
            for (String store : split(domain.getProperty("quantumStores", ""))) {
                storeByDomain.putIfAbsent(entry.getKey(), store);
                String root = "quantumStore." + store + ".";
                attributes.addAll(split(domain.getProperty(root + "attributes", "")));
                int count = Integer.parseInt(domain.getProperty(root + "definitionCount", "0").trim());
                for (int i = 0; i < count; i++) {
                    String from = root + "definition." + i + ".";
                    definitions.putIfAbsent(domain.getProperty(from + "attributeId", "").trim(), List.of(
                            domain.getProperty(from + "numberType", ""), domain.getProperty(from + "minValue", ""),
                            domain.getProperty(from + "maxValue", ""), domain.getProperty(from + "scale", "")));
                }
            }
            if (!attributes.isEmpty()) attributesByDomain.put(entry.getKey(), List.copyOf(attributes));
        }
        out.append("        /** The quantum store each quantum-owning domain uses (one shared name unless {@link #PER_DOMAIN_QUANTUM_STORES}). */\n");
        out.append("        public static final java.util.Map<String, String> QUANTUM_STORE_BY_DOMAIN = ");
        mapOf(out, storeByDomain, value -> lit(value));
        out.append(";\n        public static final java.util.Map<String, java.util.List<String>> QUANTUM_ATTRIBUTES_BY_DOMAIN = ");
        mapOf(out, attributesByDomain, value -> "java.util.List.of(" + String.join(", ", value.stream().map(DeploymentCompiler::lit).toList()) + ")");
        out.append(";\n        public static final java.util.List<QuantumDefinition> QUANTUM_DEFINITIONS = java.util.List.of(");
        boolean first = true;
        for (var definition : definitions.entrySet()) {
            out.append(first ? "" : ",").append("\n            new QuantumDefinition(").append(lit(definition.getKey()));
            for (String part : definition.getValue()) out.append(", ").append(lit(part));
            out.append(")");
            first = false;
        }
        out.append(");\n    }\n\n");
        return out.toString();
    }

    private static <V> void mapOf(StringBuilder out, Map<String, V> map, java.util.function.Function<V, String> value) {
        if (map.isEmpty()) { out.append("java.util.Map.of()"); return; }
        out.append("java.util.Map.ofEntries(");
        boolean first = true;
        for (var entry : map.entrySet()) {
            out.append(first ? "" : ", ").append("java.util.Map.entry(").append(lit(entry.getKey())).append(", ").append(value.apply(entry.getValue())).append(")");
            first = false;
        }
        out.append(")");
    }

    private static void constant(StringBuilder out, String name, String value) {
        out.append("        public static final String ").append(name).append(" = ").append(value == null ? "null" : lit(value)).append(";\n");
    }

    private static String lit(String value) { return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""; }

    private static List<String> split(String value) {
        return Arrays.stream(value.split(",")).map(String::trim).filter(item -> !item.isEmpty()).toList();
    }

    // ---- resolution (moved from the runtime GeneratedApplicationDeployment) ---------------------------------------

    /** Merges one domain's catalog into the application's; two domains that configure the same shared resource differently conflict. */
    public static void merge(Properties target, Properties source) {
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
    public static boolean extensionCoordinated(Properties applications, String prefix, Map<String, Properties> domains) {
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
     * keeps its own store (its own database), and the closed module binds them together.
     */
    public static Properties perDomainStore(Properties domain, String resource, String domainName) {
        String renamed = resource + "_" + domainName, root = "quantumStore." + resource + ".";
        Properties result = new Properties();
        for (String key : domain.stringPropertyNames()) {
            String value = domain.getProperty(key);
            if (key.startsWith(root)) result.setProperty("quantumStore." + renamed + "." + key.substring(root.length()), value);
            else if (key.equals("quantumStores"))
                result.setProperty(key, String.join(",", Arrays.stream(value.split(","))
                        .map(name -> name.trim().equals(resource) ? renamed : name.trim()).toList()));
            else if (key.startsWith("backend.") && (key.endsWith(".quantumStore") || key.endsWith(".config.quantumStore"))
                    && resource.equals(value.trim())) result.setProperty(key, renamed);
            else result.setProperty(key, value);
        }
        return result;
    }

    /** The deployment contract has already checked that these aliases share one JDBC store or one QService. */
    public static void unifyLocalQuantumStores(Map<String, Properties> domains) {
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
        var definitions = new LinkedHashMap<String, List<String>>();
        var definedBy = new LinkedHashMap<String, String>();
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

    private static void requireLocal(String domain, Properties physical) {
        if (!physical.getProperty("domainRoutes", "").isBlank())
            throw new IllegalStateException("PHY domainRoute of domain " + domain + " requires Enterprise (spp-distributed) at generation time");
        if (!physical.getProperty("config.domainRpcToken", "").isBlank())
            throw new IllegalStateException("PHY domainRpcToken of domain " + domain + " requires Enterprise (spp-distributed) at generation time");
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
