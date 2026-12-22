package com.servpp.lang.emit.native_;

import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.AppPhysicalBinding;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Emits {@code <App>Application}, the generated bootstrap of one APP application (NGR slice S7). Everything the
 * generic runtime used to assemble from {@code META-INF/spp/**.properties} at start-up is decided here, at generation
 * time, and written out as code: the DataSource holder (PHY), the service objects wired through their constructors
 * in call-graph order, the HTTP routes (typed request class, service, header binding) and the start-up services.
 * Anything the generator cannot resolve is reported as a diagnostic and no application class is written for it.
 */
public final class AppWiringEmit {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^:}]+)(?::([^}]*))?}");

    /** One generation unit: the services of a domain that get a generated Simple class. */
    public record DomainServices(SppDomain domain, List<SppService> services) { }

    /** The result for one application: the generated source and the problems that stopped it, if any. */
    public record Emitted(String className, String source, List<String> problems) { }

    private AppWiringEmit() { }

    /** Writes one class per declared application (or one for the single-domain project) below {@code javaRoot}. */
    public static List<String> emit(SppProject project, Map<String, List<SppService>> deployed, File javaRoot,
                                    String basePackage) throws IOException {
        return emit(project, deployed, javaRoot, basePackage, Map.of());
    }

    /** {@code deploymentMembers} maps an application name to the {@code Deployment} constants the compiler resolved for it. */
    public static List<String> emit(SppProject project, Map<String, List<SppService>> deployed, File javaRoot,
                                    String basePackage, Map<String, Deployment> deploymentMembers) throws IOException {
        var diagnostics = new ArrayList<String>();
        var failed = new LinkedHashMap<String, List<String>>();
        for (var application : applications(project)) {
            var domains = new ArrayList<DomainServices>();
            for (String name : application.domains()) {
                var domain = project.getSppDomainMap().get(name);
                if (domain == null || !deployed.containsKey(name)) {
                    diagnostics.add("SPP_APP_WIRING: application " + application.name() + " names domain " + name + " that was not generated");
                    continue;
                }
                domains.add(new DomainServices(domain, deployed.get(name)));
            }
            var emitted = emit(application, domains, basePackage, deploymentMembers.get(application.name()));
            if (!emitted.problems().isEmpty() && domains.stream().flatMap(unit -> unit.services().stream())
                    .anyMatch(service -> !TransactionCoordinatorEmit.fields(service).isEmpty()))
                throw new IllegalStateException(String.join("\n", emitted.problems()));
            diagnostics.addAll(emitted.problems());
            if (!emitted.problems().isEmpty()) { failed.put(application.name(), emitted.problems()); continue; }
            File target = new File(new File(javaRoot, basePackage.replace('.', File.separatorChar)), emitted.className() + ".java");
            Files.createDirectories(target.getParentFile().toPath());
            Files.writeString(target.toPath(), emitted.source(), StandardCharsets.UTF_8);
        }
        writeIndex(project, deployed, javaRoot, basePackage, failed);
        return diagnostics;
    }

    /** The simple name of the generated application index, written in the base package and named in META-INF/spp/application-index. */
    public static final String INDEX_CLASS = "SppApplications";

    /**
     * Writes {@code <basePackage>.SppApplications}, the generated index of the project's applications, and the boot
     * pointer {@code META-INF/spp/application-index} that names it (builds that compile only the base package and copy
     * META-INF/spp keep working): a host not compiled against the generated code boots an application through it.
     * An application the generator could not wire is listed; booting it reports the wiring problems.
     */
    static void writeIndex(SppProject project, Map<String, List<SppService>> deployed, File javaRoot, String basePackage,
                           Map<String, List<String>> failed) throws IOException {
        var applications = applications(project);
        boolean domainCatalogs = project.getSppDomainMap().size() > 1 || project.getSppDomainMap().values().stream()
                .anyMatch(domain -> !domain.getRuleBlock().getApplicationDeployments().isEmpty());
        var out = new StringBuilder();
        out.append("package ").append(basePackage).append(";\n\n");
        out.append("/** Generated by S++: the applications of this project and a typed constructor call for each. */\n");
        out.append("public final class ").append(INDEX_CLASS).append(" implements com.servpp.service.runtime.GeneratedApplications {\n");
        out.append("    private static final java.util.Map<String, java.util.List<String>> APPLICATIONS = new java.util.LinkedHashMap<>();\n");
        out.append("    static {\n");
        for (var application : applications)
            out.append("        APPLICATIONS.put(").append(literal(application.name())).append(", java.util.List.of(")
                    .append(application.domains().stream().map(AppWiringEmit::literal).collect(Collectors.joining(", "))).append("));\n");
        out.append("    }\n\n");
        out.append("    @Override public java.util.Map<String, java.util.List<String>> applications() { return java.util.Collections.unmodifiableMap(APPLICATIONS); }\n\n");
        out.append("    @Override public boolean domainCatalogs() { return ").append(domainCatalogs).append("; }\n\n");
        out.append("    @Override public com.servpp.service.runtime.GeneratedApplication boot(String name, com.servpp.service.repository.ServiceWiring wiring) {\n");
        out.append("        return switch (name) {\n");
        for (var application : applications) {
            out.append("            case ").append(literal(application.name())).append(" -> ");
            var problems = failed.get(application.name());
            String type = basePackage + "." + className(application.name());
            if (problems == null) out.append("new ").append(type).append("(new ").append(type).append(".DataSources(), wiring);\n");
            else out.append("throw new IllegalStateException(").append(literal("SPP_APP_WIRING: application " + application.name()
                    + " was not generated: " + String.join("; ", problems))).append(");\n");
        }
        out.append("            default -> throw new IllegalStateException(\"APP_APPLICATION_NOT_DECLARED: \" + name);\n        };\n    }\n\n");
        out.append("    @Override public com.servpp.service.runtime.GeneratedApplication bootLocal(String name, com.servpp.service.runtime.LocalResources host) {\n");
        out.append("        return switch (name) {\n");
        for (var application : applications) {
            var problems = failed.get(application.name());
            out.append("            case ").append(literal(application.name())).append(" -> ");
            if (problems == null) out.append(className(application.name())).append(".local(host);\n");
            else out.append("throw new IllegalStateException(").append(literal("SPP_APP_WIRING: " + String.join("; ", problems))).append(");\n");
        }
        out.append("            default -> throw new IllegalStateException(\"APP_APPLICATION_NOT_DECLARED: \" + name);\n        };\n    }\n\n");
        out.append("    @Override public com.servpp.service.runtime.GeneratedExamples examples(String name) {\n        switch (name) {\n");
        for (var application : applications) {
            if (failed.containsKey(application.name())) continue;
            if (application.domains().stream().map(project.getSppDomainMap()::get)
                    .anyMatch(domain -> !domain.getRuleBlock().getExampleServiceNames().isEmpty()))
                out.append("            case ").append(literal(application.name())).append(": return ")
                        .append(className(application.name())).append(".examples();\n");
        }
        out.append("            default: throw new IllegalArgumentException(\"No APP examples are declared.\");\n        }\n    }\n\n");
        var names = new java.util.TreeSet<String>();
        for (var services : deployed.values()) for (var service : services) names.add(service.getDeploymentServiceName());
        out.append("    private static final java.util.Set<String> SOURCE_SERVICES = java.util.Set.of(")
                .append(names.stream().map(AppWiringEmit::literal).collect(Collectors.joining(",\n            "))).append(");\n\n");
        out.append("    @Override public java.util.Set<String> sourceServices() { return SOURCE_SERVICES; }\n}\n");
        File target = new File(new File(javaRoot, basePackage.replace('.', File.separatorChar)), INDEX_CLASS + ".java");
        Files.createDirectories(target.getParentFile().toPath());
        Files.writeString(target.toPath(), out.toString(), StandardCharsets.UTF_8);
        File pointer = new File(javaRoot.getParentFile(), "resources/META-INF/spp/application-index");
        Files.createDirectories(pointer.getParentFile().toPath());
        Files.writeString(pointer.toPath(), basePackage + "." + INDEX_CLASS + "\n", StandardCharsets.UTF_8);
    }

    /** The simple name of the generated bootstrap (and main class) of an APP application. */
    public static String className(String applicationName) { return pascal(applicationName) + "Application"; }

    record Application(String name, SppDomain entry, List<String> domains) { }

    static List<Application> applications(SppProject project) {
        var result = new ArrayList<Application>();
        for (var domain : project.getSppDomainMap().values().stream()
                .sorted(java.util.Comparator.comparing(SppDomain::getName)).toList()) {
            var deployments = domain.getRuleBlock().getApplicationDeployments();
            for (var entry : deployments.entrySet()) result.add(new Application(entry.getKey(), domain, entry.getValue()));
        }
        if (result.isEmpty() && project.getSppDomainMap().size() == 1) {
            var domain = project.getSppDomainMap().values().iterator().next();
            result.add(new Application(domain.getName(), domain, List.of(domain.getName())));
        }
        return result;
    }

    @FunctionalInterface
    public interface Deployment {
        String members(JdbcSources sources, List<DomainServices> domains, String basePackage);
    }

    /** Connection identities are compared during generation, before external values are read. */
    public static final class JdbcSources {
        private final Map<String, Map<String, String>> fields = new LinkedHashMap<>();
        private final Map<List<String>, String> shared = new LinkedHashMap<>();
        private final Set<String> used = new LinkedHashSet<>(Set.of("injected"));

        public String add(String name, Map<String, String> config, boolean share) {
            String url = config.get("datasourceUrl");
            if (url == null || url.isBlank())
                throw new IllegalStateException("JDBC source " + name + " requires datasourceUrl in PHY");
            var key = java.util.Arrays.asList(config.get("driverClassName"), url,
                    config.getOrDefault("username", config.get("user")), config.get("password"), config.get("schema"));
            if (share && shared.containsKey(key)) return shared.get(key);
            String field = unique(camel(name), used);
            if (share) shared.put(key, field);
            fields.put(field, config);
            return field;
        }
    }

    static Emitted emit(Application application, List<DomainServices> domains, String basePackage) {
        return emit(application, domains, basePackage, null);
    }

    private static List<SppService> scenariosOf(DomainServices unit) {
        return unit.services().stream().filter(service -> service.getType() == com.servpp.lang.general.IConstance.CompilationUnitType.scenario).toList();
    }

    static Emitted emit(Application application, List<DomainServices> domains, String basePackage, Deployment deployment) {
        String className = className(application.name());
        var problems = new ArrayList<String>();
        var out = new StringBuilder();
        var rules = application.entry().getRuleBlock();

        // 1. DataSource holder: one JDBC source per distinct physical connection of the application's domains.
        var jdbc = new JdbcSources();
        var sources = jdbc.fields;
        var sourceByResource = new LinkedHashMap<String, String>();
        for (var unit : domains) {
            for (var backend : unit.domain().getRuleBlock().getAppPhysicalBackends()) {
                var config = backend.getConfiguration();
                if (config.get("datasourceUrl") == null) continue;
                String field = jdbc.add(backend.getName(), config, true);
                for (var binding : backend.getBindings())
                    if (binding.getKind() == AppPhysicalBinding.Kind.at || binding.getKind() == AppPhysicalBinding.Kind.xa)
                        sourceByResource.putIfAbsent(binding.getTargetName(), field);
            }
        }
        String transactionResource = rules.getDefaultUpdateResource();
        String transactionSource = transactionResource == null ? null : sourceByResource.get(transactionResource);
        if (transactionSource == null && sources.size() == 1) transactionSource = sources.keySet().iterator().next();

        var txFields = TransactionCoordinatorEmit.application(application.name(), domains);
        if (!txFields.isEmpty() && transactionSource == null)
            throw new IllegalStateException("Transaction coordinator requires an unambiguous JDBC transaction resource in " + className);
        String deploymentMembers = deployment == null ? "" : deployment.members(jdbc, domains, basePackage);

        // 2. Services in call-graph order, constructor-injected.
        var nodes = new LinkedHashMap<String, Node>();                          // domain.name -> node
        for (var unit : domains) for (var service : unit.services())
            nodes.put(unit.domain().getName() + "." + service.getName(), new Node(unit.domain().getName(), service));
        for (var node : nodes.values()) {
            // Constructor parameter order: a scenario's callee fields; an atomic service's calculate callees.
            var callees = new ArrayList<String>();
            if (node.service instanceof com.servpp.lang.models.SppScenario) {
                for (var field : node.service.getSppFieldList())
                    if (field.getType() != null && field.getType().getName() != null) callees.add(node.domain + "." + field.getType().getName());
            } else {
                for (var callee : calculationCalls(node.service).values()) callees.add(callee.getDomainName() + "." + callee.getName());
            }
            for (String callee : callees) {
                var dependency = nodes.get(callee);
                if (dependency == null)
                    problems.add("SPP_APP_WIRING: " + node.domain + "." + node.service.getFuncName() + " calls "
                            + callee + " that has no generated service in the application (remote or non-local call)");
                else node.dependencies.add(dependency);
            }
        }
        if (!problems.isEmpty()) return new Emitted(className, "", problems);
        var order = new ArrayList<Node>();
        var state = new java.util.IdentityHashMap<Node, Integer>();
        for (var node : nodes.values()) if (!visit(node, state, order))
            return new Emitted(className, "", List.of("SPP_APP_WIRING: call cycle through " + node.domain + "." + node.service.getFuncName()));

        out.append("package ").append(basePackage).append(";\n\n");
        out.append("/** Generated by S++ for application ").append(application.name())
                .append(": PHY resources, service wiring, HTTP routes and start-up services, all fixed at generation time. */\n");
        out.append("public final class ").append(className).append(" implements com.servpp.service.runtime.GeneratedApplication, AutoCloseable {\n");
        out.append("    public static final String NAME = ").append(literal(application.name())).append(";\n");
        out.append("    public static final java.util.List<String> DOMAINS = java.util.List.of(")
                .append(domains.stream().map(unit -> literal(unit.domain().getName())).collect(Collectors.joining(", "))).append(");\n\n");
        boolean remoteQuantum = deployment != null && domains.stream().anyMatch(unit -> unit.domain().getRuleBlock()
                .getAppQuantumStoreAdapters().stream().anyMatch(store -> "quantumService".equals(store.getAdapterName())));
        if (remoteQuantum) out.append("    private com.servpp.service.transaction.QuantumStageStore quantumStore;\n");
        out.append(deploymentMembers);
        out.append("    static ").append(className).append(" local(com.servpp.service.runtime.LocalResources host) {\n");
        out.append("        var sources = new DataSources(host.testDataSource());\n");
        if (deployment != null) out.append("        configure(host, sources);\n");
        if (remoteQuantum) out.append("        var application = new ").append(className).append("(sources, host.wiring());\n")
                .append("        if (host.getPhysicalRuntime().getQuantumAccessAdapter() instanceof com.servpp.service.transaction.QuantumStageStore store) application.quantumStore = store;\n")
                .append("        return application;\n    }\n\n");
        else out.append("        return new ").append(className).append("(sources, host.wiring());\n    }\n\n");
        out.append("    /** The JDBC resources of this application, one per distinct physical connection (PHY). */\n");
        out.append("    public static final class DataSources {\n");
        for (var field : sources.keySet()) out.append("        public final javax.sql.DataSource ").append(field).append(";\n");
        out.append("        public DataSources() { this(null); }\n        public DataSources(javax.sql.DataSource injected) {\n");
        for (var entry : sources.entrySet()) {
            var c = entry.getValue();
            String user = c.get("username") != null ? c.get("username") : c.get("user");
            out.append("            ").append(entry.getKey()).append(" = injected != null ? injected : new com.servpp.service.jdbc.DriverManagerJdbcDataSource(")
                    .append(expr(c.get("driverClassName"))).append(", ").append(expr(c.get("datasourceUrl"))).append(", ")
                    .append(expr(user)).append(", ").append(expr(c.get("password"))).append(", ").append(expr(c.get("schema")))
                    .append(").pooling(").append(expr(c.get("connectionPool"))).append(", ").append(expr(c.get("connectionPoolMaxSize")))
                    .append(", ").append(expr(c.get("statementCacheSize"))).append(");\n");
        }
        out.append("        }\n    }\n\n");
        out.append("    public final DataSources dataSources;\n");
        for (var field : txFields) out.append("    private final ").append(field.declaration()).append(";\n");
        for (var node : order) out.append("    private final ").append(node.fieldType()).append(' ').append(node.field()).append(";\n");
        out.append("    private final java.util.Map<String, com.servpp.service.runtime.HttpRouteServer.Route> routes = new java.util.LinkedHashMap<>();\n");
        out.append("    private final java.util.Map<String, com.servpp.service.Service> services = new java.util.LinkedHashMap<>();\n\n");

        out.append("    /** Unwired: for hosts whose services take no runtime resources (see the wiring constructor). */\n");
        out.append("    public ").append(className).append("() { this(new DataSources(), (com.servpp.service.repository.ServiceWiring) null); }\n\n");
        out.append("    public ").append(className).append("(DataSources dataSources) { this(dataSources, (com.servpp.service.repository.ServiceWiring) null); }\n\n");
        // The typed wiring constructor: every service is constructed with its callees and, when its APP rules take
        // runtime resources, wired through its generated sppWire. The host only registers services(); it cannot
        // substitute or decorate them.
        out.append("    /** Constructs every service with its callees; {@code wiring} (may be null: unwired) reaches each service whose APP rules take runtime resources. */\n");
        out.append("    public ").append(className).append("(DataSources dataSources, com.servpp.service.repository.ServiceWiring wiring) {\n");
        out.append("        this.dataSources = dataSources;\n");
        for (var field : txFields)
            out.append("        this.").append(field.name()).append(" = wiring == null ? null : ")
                    .append(field.resource().initializer()).append(";\n        try {\n");
        appendCatalogRegistrations(out, domains, basePackage);
        for (var node : order) {
            var arguments = new ArrayList<String>();
            for (var field : TransactionCoordinatorEmit.fields(node.service)) arguments.add("this." + field.name());
            var callees = new ArrayList<String>();
            for (var dependency : node.dependencies) callees.add(dependency.argument());
            arguments.addAll(calleeArguments(node.simple(), arguments.size(), callees));
            String construct = "new " + node.simple() + "(" + String.join(", ", arguments) + ")";
            if (node.wired()) out.append("        { var service = ").append(construct).append("; if (wiring != null) service.sppWire(wiring); this.")
                    .append(node.field()).append(" = service; }\n");
            else out.append("        this.").append(node.field()).append(" = ").append(construct).append(";\n");
        }
        appendServicesAndRoutes(out, domains, nodes, order, basePackage, problems);
        for (var field : txFields.reversed())
            out.append("        } catch (RuntimeException | Error failure) { if (this.").append(field.name())
                    .append(" != null) this.").append(field.name()).append(".close(); throw failure; }\n");
        out.append("    }\n\n");
        if (transactionSource != null)
            out.append("    /** The DataSource of the application's transaction resource").append(transactionResource == null ? "" : " " + transactionResource)
                    .append(". */\n    public javax.sql.DataSource transactionDataSource() { return dataSources.").append(transactionSource).append("; }\n\n");
        out.append("    public java.util.Map<String, com.servpp.service.runtime.HttpRouteServer.Route> routes() { return routes; }\n\n");
        out.append("    @Override public String name() { return NAME; }\n\n");
        out.append("    @Override public java.util.List<String> domains() { return DOMAINS; }\n\n");
        out.append("    /** Every service by deployment name, as constructed above. */\n");
        out.append("    @Override public java.util.Map<String, com.servpp.service.Service> services() { return java.util.Collections.unmodifiableMap(services); }\n\n");
        out.append("    @Override public com.servpp.service.runtime.GeneratedServiceKind serviceKind(String service) {\n        switch (service) {\n");
        for (var node : order) out.append("            case ").append(literal(node.service.getDeploymentServiceName()))
                .append(": return com.servpp.service.runtime.GeneratedServiceKind.").append(node.service.getGeneratedServiceKindLiteral()).append(";\n");
        out.append("            default: return com.servpp.service.runtime.GeneratedServiceKind.UNKNOWN;\n        }\n    }\n\n");
        out.append("    @Override public Class<?> requestType(String service) {\n        return switch (service) {\n");
        for (var node : order) out.append("            case ").append(literal(node.service.getDeploymentServiceName())).append(" -> ").append(node.requestClass()).append(".class;\n");
        out.append("            default -> null;\n        };\n    }\n\n");

        appendExamples(out, domains, nodes);

        // 4. Start-up services.
        out.append("    /** Runs the APP start-up services (their participants are created here, typed). */\n");
        out.append("    public void startup() throws Exception {\n");
        for (var unit : domains) {
            for (String start : unit.domain().getRuleBlock().getWebStartupNames()) {
                var node = nodes.get(unit.domain().getName() + "." + serviceNameOf(unit, start));
                if (node == null) { problems.add("SPP_APP_WIRING: start-up service " + start + " of " + unit.domain().getName() + " was not generated"); continue; }
                out.append("        {\n");
                appendEmptyRequest(out, node);
                out.append("            com.servpp.service.runtime.DatabaseInitializationContext.execute(() -> com.servpp.service.runtime.HttpRouteServer.enter(")
                        .append(node.field()).append(", request));\n        }\n");
            }
        }
        out.append("    }\n\n");
        out.append("    /** Starts the HTTP adapter over the generated routes, runs start-up and opens the readiness gate. */\n");
        out.append("    public com.servpp.service.runtime.HttpRouteServer serve(java.net.InetSocketAddress address) throws Exception {\n");
        out.append("        var server = new com.servpp.service.runtime.HttpRouteServer(routes, new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules(), address);\n");
        appendPayloadRoutes(out, domains, basePackage);
        var extensions = new LinkedHashSet<String>();
        for (var unit : domains) extensions.addAll(unit.domain().getRuleBlock().getWebExtensionClasses());
        for (String extension : extensions) out.append("        server.register(new ").append(extension).append("());\n");
        out.append("        server.start();\n        try { startup(); server.markReady(); } catch (Exception | Error failure) { server.close(); throw failure; }\n");
        out.append("        return server;\n    }\n\n");
        var proceeding = order.stream().filter(node -> com.servpp.lang.models.app.TechnicalServices.canProceed(node.service)).toList();
        // The process entry wires the local runtime (the documented host wiring) whenever a service takes runtime
        // resources (APP repository/persist rules, RepoEmit.wiringInterface), not only for coordinators and technical proceed.
        boolean takesResources = order.stream().anyMatch(Node::wired);
        boolean wiredMain = !txFields.isEmpty() || (remoteQuantum || !proceeding.isEmpty() || takesResources) && transactionSource != null;
        if (!remoteQuantum && txFields.isEmpty() && proceeding.isEmpty()) out.append("    @Override public void close() { }\n\n");
        else {
            out.append("    @Override public void close() {\n");
            for (var node : proceeding)
                out.append("        ((").append(node.simple()).append(") ").append(node.field()).append(").closeProceed();\n");
            for (var field : txFields.reversed())
                out.append("        if (").append(field.name()).append(" != null) ").append(field.name()).append(".close();\n");
            if (remoteQuantum) out.append("        if (quantumStore != null) quantumStore.close();\n");
            out.append("    }\n\n");
        }
        if (wiredMain) out.append("    public static com.servpp.service.test.GeneratedApp createRuntime() {\n")
                .append("        return com.servpp.service.test.GeneratedApp.boot(\n")
                .append("                new DataSources().").append(transactionSource)
                .append(", new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules());\n    }\n\n");
        out.append("    private static String prop(String key, String fallback) { return com.servpp.service.runtime.PhyValue.prop(key, fallback); }\n\n");
        out.append("    public static void main(String[] args) throws Exception {\n");
        out.append("        // Send split HTTP response writes without waiting for a TCP acknowledgement.\n");
        out.append("        System.getProperties().putIfAbsent(\"sun.net.httpserver.nodelay\", \"true\");\n");
        if (!wiredMain) out.append("        var application = new ").append(className).append("();\n");
        else out.append("        var host = createRuntime();\n        var application = local(host.resources());\n        host.install(application);\n        try {\n");
        out.append("        var server = application.serve(new java.net.InetSocketAddress(prop(\"spp.web.host\", \"127.0.0.1\"), Integer.parseInt(prop(\"spp.web.port\", \"8086\"))));\n");
        out.append("        Runtime.getRuntime().addShutdownHook(new Thread(")
                .append(!wiredMain ? "server::close" : "() -> { try { server.close(); } finally { application.close(); } }")
                .append("));\n");
        out.append("        System.out.println(\"SPP web: http://\" + prop(\"spp.web.host\", \"127.0.0.1\") + \":\" + server.port());\n");
        if (wiredMain) out.append("        } catch (Exception | Error failure) { application.close(); throw failure; }\n");
        out.append("    }\n}\n");
        return new Emitted(className, out.toString(), problems);
    }

    private static void appendEmptyRequest(StringBuilder out, Node node) {
        out.append("            var request = new ").append(node.requestClass()).append("();\n");
        appendParticipants(out, node, "request", false);
    }

    private static void appendParticipants(StringBuilder out, Node node, String target, boolean missingOnly) {
        for (var participant : node.service.getServiceBody().getSppLocalVarList()) {
            String accessor = cap(participant.getParticipantWireName());
            out.append("            ");
            if (missingOnly) out.append("if (").append(target).append(".get").append(accessor).append("() == null) ");
            out.append(target).append(".set").append(accessor).append('(');
            if (participant.getArrayDimension() > 0 || participant.isParticipantCollection()) out.append("new java.util.ArrayList<>()");
            else {
                if (missingOnly) out.append("com.servpp.service.numeric.NumericDefaults.fill(");
                out.append("new ").append(node.service.getBasePackage()).append('.').append(node.domain).append(".model.")
                        .append(participant.getType().getName()).append("()");
                if (missingOnly) out.append(')');
            }
            out.append(");\n");
        }
    }

    private static final String EXAMPLES = "com.servpp.service.runtime.GeneratedExamples";

    private static void appendExamples(StringBuilder out, List<DomainServices> domains, Map<String, Node> nodes) {
        var entries = new ArrayList<String>();
        for (var unit : domains) {
            var rules = unit.domain().getRuleBlock();
            for (String name : rules.getExampleServiceNames()) {
                var restart = rules.getExampleRestarts().get(name);
                var fault = rules.getExampleFaults().get(name);
                var barrier = rules.getExampleBarriers().get(name);
                var jdbc = rules.getExampleJdbcFaults().get(name);
                var entry = new StringBuilder("new " + EXAMPLES + ".Example(");
                appendStage(entry, unit, nodes, name);
                if (restart == null) entry.append(", null");
                else {
                    entry.append(", new ").append(EXAMPLES).append(".Restart(");
                    appendStage(entry, unit, nodes, restart.serviceName());
                    String key = literal(restart.datasourceProperty());
                    entry.append(", ").append(key).append(", dir -> prop(").append(key)
                            .append(", \"jdbc:h2:file:\" + dir.resolve(\"storage\").toAbsolutePath() + \";DB_CLOSE_DELAY=-1\"), ")
                            .append("() -> new com.servpp.service.jdbc.DriverManagerJdbcDataSource(null, prop(")
                            .append(key).append(", null), null, null))");
                }
                entry.append(fault == null ? ", null, null, 1, null" : ", " + literal(fault.serviceName()) + ", "
                        + literal(fault.timing()) + ", " + fault.times() + ", "
                        + (fault.afterServiceName() == null ? "null" : literal(fault.afterServiceName())));
                entry.append(barrier == null ? ", null, 0" : ", " + literal(barrier.serviceName()) + ", " + barrier.parties());
                entry.append(jdbc == null ? ", null, null" : ", " + literal(jdbc.serviceName()) + ", " + literal(jdbc.point()));
                entries.add(entry.append(")").toString());
            }
        }
        if (entries.isEmpty()) return;
        out.append("    static ").append(EXAMPLES).append(" examples() {\n        return new ").append(EXAMPLES)
                .append("(() -> new com.servpp.service.jdbc.DriverManagerJdbcDataSource(\"org.h2.Driver\", ")
                .append("\"jdbc:h2:mem:spp_examples_\" + java.util.UUID.randomUUID() + \";DB_CLOSE_DELAY=-1\", null, null),\n")
                .append("            java.util.List.of(").append(String.join(",\n            ", entries)).append("));\n    }\n\n");
    }

    private static void appendStage(StringBuilder out, DomainServices unit, Map<String, Node> nodes, String name) {
        var node = nodes.get(unit.domain().getName() + "." + serviceNameOf(unit, name));
        if (node == null) throw new IllegalStateException("APP example service was not generated: " + name);
        String service = node.service.getDeploymentServiceName();
        out.append("new ").append(EXAMPLES).append(".Stage(").append(literal(service)).append(", () -> {\n");
        appendEmptyRequest(out, node);
        var scope = node.service.getScopeItem();
        if (scope != null && scope.getScopeDefine() != null && scope.getScopeDefine().getIn() != null) {
            var header = scope.getScopeDefine().getIn();
            out.append("            var header = new ").append(node.service.getBasePackage()).append('.').append(node.domain)
                    .append(".model.").append(cap(header.getName())).append("();\n");
            String key = header.getPreferredUniqueIdempotencyFieldName();
            if (key != null && !key.isBlank())
                out.append("            header.set").append(cap(key)).append("(").append(literal(service + ":"))
                        .append(" + java.util.UUID.randomUUID());\n");
            out.append("            request.setAppHeader(header);\n");
        }
        out.append("            return request;\n        })");
    }

    /** Typed catalogs of the domains: reply presenters registered from emitted constants. */
    private static void appendCatalogRegistrations(StringBuilder out, List<DomainServices> domains, String basePackage) {
        for (var unit : domains) {
            var domain = unit.domain();
            String catalogPackage = ReplyEmit.packageName(domain, basePackage);
            if (InterfaceEmit.source(domain, scenariosOf(unit), basePackage) != null)
                out.append("        ").append(catalogPackage).append('.').append(InterfaceEmit.className(domain)).append(".register();\n");
        }
    }

    /** The service map (deployment name to service, construction order) and the typed routes of the web-exposed services. */
    private static void appendServicesAndRoutes(StringBuilder out, List<DomainServices> domains, Map<String, Node> nodes,
                                                List<Node> order, String basePackage, List<String> problems) {
        for (var node : order)
            out.append("        services.put(").append(literal(node.service.getDeploymentServiceName())).append(", ")
                    .append(node.scenario() ? node.field() : "(com.servpp.service.Service) " + node.field()).append(");\n");
        for (var unit : domains) {
            for (String exposed : unit.domain().getRuleBlock().getWebServiceNames()) {
                var node = nodes.get(unit.domain().getName() + "." + serviceNameOf(unit, exposed));
                if (node == null) { problems.add("SPP_APP_WIRING: exposed service " + exposed + " of " + unit.domain().getName() + " was not generated"); continue; }
                out.append("        routes.put(").append(literal(node.service.getDeploymentServiceName()))
                        .append(", new com.servpp.service.runtime.HttpRouteServer.Route(").append(node.requestClass()).append(".class, ")
                        .append(node.field()).append(", ").append(requestBinding(node)).append(", ")
                        .append(ReplyEmit.hasReplies(unit.domain(), node.service)
                                ? ReplyEmit.packageName(unit.domain(), basePackage) + "." + ReplyEmit.className(unit.domain()) + "::" + node.service.getFuncName()
                                : "null").append("));\n");
            }
        }
    }

    private static void appendPayloadRoutes(StringBuilder out, List<DomainServices> domains, String basePackage) {
        for (var unit : domains) {
            var domain = unit.domain();
            String adapters = ReplyEmit.packageName(domain, basePackage) + "." + InterfaceEmit.className(domain);
            for (var service : scenariosOf(unit)) {
                if (!domain.getRuleBlock().getWebServiceNames().contains(service.getFuncName())) continue;
                for (var operation : PayloadEmit.operations(service)) {
                    var declaration = operation.declaration();
                    String method = java.util.Objects.requireNonNullElse(declaration.method(), "PUT");
                    String request = declaration.hasRequestMapping() ? adapters + "::bind" + operation.name() : "null";
                    String reply = !declaration.response().isEmpty() || ReplyEmit.hasReplies(domain, service)
                            ? adapters + "::reply" + operation.name() : "null";
                    out.append("        server.registerPayload(new com.servpp.service.runtime.HttpPayloadRoute(")
                            .append(literal(method)).append(", ").append(literal(operation.path(service))).append(", routes.get(")
                            .append(literal(service.getDeploymentServiceName())).append("), ").append(adapters).append(".CATALOG, ")
                            .append(request).append(", ").append(reply).append("));\n");
                }
            }
        }
    }

    private static String serviceNameOf(DomainServices unit, String funcName) {
        return unit.services().stream().filter(service -> funcName.equals(service.getFuncName())).map(SppService::getName)
                .findFirst().orElse(funcName);
    }

    /** Complete the web request at the boundary. Internal calls retain their caller-supplied arguments. */
    private static String requestBinding(Node node) {
        var body = new StringBuilder("(request, call) -> { var typed = (").append(node.requestClass()).append(") request;\n");
        appendParticipants(body, node, "typed", true);
        var scope = node.service.getScopeItem();
        if (scope == null || scope.getScopeDefine() == null || scope.getScopeDefine().getIn() == null)
            return body.append("        }").toString();
        var header = scope.getScopeDefine().getIn();
        String type = node.service.getBasePackage() + "." + node.domain + ".model." + cap(header.getName());
        body.append("            var header = typed.getAppHeader(); ")
                .append("if (header == null) { header = new ").append(type).append("(); typed.setAppHeader(header); } ");
        String idempotency = header.hasUniqueIdempotencyField() ? header.getPreferredUniqueIdempotencyFieldName() : null;
        if (node.service.isUpdateEntry() && idempotency != null && header.findField(idempotency) != null) {
            body.append("if (header.get").append(cap(idempotency)).append("() == null || header.get").append(cap(idempotency))
                    .append("().toString().isBlank()) header.set").append(cap(idempotency)).append("(")
                    .append(literal(node.service.getDeploymentServiceName() + ":")).append(" + java.util.UUID.randomUUID()); ");
        }
        for (String[] pair : new String[][] {{"callerId", "callerId"}, {"requestSerialNumber", "requestSerialNumber"}}) {
            if (header.findField(pair[0]) != null) body.append("header.set").append(cap(pair[0])).append("(call.").append(pair[1]).append("()); ");
        }
        if (header.findField("callMode") != null) body.append("header.setCallMode(call.mode().name()); ");
        if (header.findField("callOrigin") != null) body.append("header.setCallOrigin(call.origin().name()); ");
        return body.append("}").toString();
    }

    private static boolean visit(Node node, java.util.IdentityHashMap<Node, Integer> state, List<Node> order) {
        Integer seen = state.get(node);
        if (seen != null) return seen == 2;
        state.put(node, 1);
        for (var dependency : node.dependencies) if (!visit(dependency, state, order)) return false;
        state.put(node, 2);
        order.add(node);
        return true;
    }

    private static final class Node {
        final String domain; final SppService service; final List<Node> dependencies = new ArrayList<>();
        Node(String domain, SppService service) { this.domain = domain; this.service = service; }
        String simple() { return service.getBasePackage() + "." + domain + ".service.Simple" + service.getName(); }
        String handler() { return service.getBasePackage() + "." + domain + ".handler." + service.getName(); }
        boolean scenario() { return service instanceof com.servpp.lang.models.SppScenario; }
        /** An atomic service whose APP rules take runtime resources implements GeneratedWiring (RepoEmit). */
        boolean wired() { return !scenario() && !RepoEmit.wiringInterface(service).isEmpty(); }
        /** Atomic services are held by their handler interface (callers take it); scenarios as the Service they serve. */
        String fieldType() { return scenario() ? "com.servpp.service.Service" : handler(); }
        /** This service as a constructor argument of a caller. */
        String argument() { return scenario() ? "(" + handler() + ") " + field() : field(); }
        String field() { return camel(domain) + "_" + service.getFuncName(); }
        String requestClass() { return service.getBasePackage() + "." + domain + ".model." + service.getName() + service.getRequestSuffix(); }
    }

    /** A Java expression for a PHY value. An unset {@code ${key}} expands to an empty string, as in the PHY catalog. */
    public static String physicalValue(String value) {
        return expr(value, "com.servpp.service.runtime.PhyValue.prop");
    }

    static String expr(String value) { return expr(value, "prop"); }

    private static String expr(String value, String lookup) {
        if (value == null) return "null";
        Matcher matcher = PLACEHOLDER.matcher(value);
        var parts = new ArrayList<String>();
        int last = 0;
        while (matcher.find()) {
            if (matcher.start() > last) parts.add(literal(value.substring(last, matcher.start())));
            parts.add(lookup + "(" + literal(matcher.group(1)) + ", " + (matcher.group(2) == null ? literal("") : literal(matcher.group(2))) + ")");
            last = matcher.end();
        }
        if (parts.isEmpty()) return literal(value);
        if (last < value.length()) parts.add(literal(value.substring(last)));
        return parts.size() == 1 ? parts.get(0) : "(" + String.join(" + ", parts) + ")";
    }
    static String literal(String value) {
        return com.servpp.lang.models.app.TechnicalServices.quote(value);
    }
    private static String unique(String base, Set<String> used) {
        String name = base.isEmpty() ? "source" : base, candidate = name;
        for (int i = 2; !used.add(candidate); i++) candidate = name + i;
        return candidate;
    }
    static String cap(String value) { return value.isEmpty() ? value : Character.toUpperCase(value.charAt(0)) + value.substring(1); }
    static String camel(String value) {
        String cleaned = value.replaceAll("[^A-Za-z0-9_]", "_");
        return cleaned.isEmpty() ? cleaned : Character.toLowerCase(cleaned.charAt(0)) + cleaned.substring(1);
    }
    public static String pascal(String value) { return cap(camel(value)); }

    /**
     * The callee fields of a generated scenario service and its only constructor: every callee is a final field the
     * generated application class passes in, in declaration order. Nothing is looked up.
     */
    public static String injectedConstructor(SppClass service) {
        var fields = service.getSppFieldList().stream()
                .filter(field -> field.getType() != null && field.getType().getName() != null).toList();
        var out = new StringBuilder();
        var txFields = service instanceof SppService scenario ? TransactionCoordinatorEmit.fields(scenario)
                : List.<TransactionCoordinatorEmit.Field>of();
        for (var field : txFields) out.append("    private final ").append(field.declaration()).append(";\n");
        for (var field : fields)
            out.append("    private final ").append(field.getType().getName()).append(' ').append(field.getName()).append(";\n");
        var parameters = new ArrayList<String>();
        for (var field : txFields) parameters.add(field.declaration());
        var callees = new ArrayList<String[]>();
        for (var field : fields) callees.add(new String[] {field.getType().getName(), field.getName()});
        var assignments = calleeParameters(out, txFields.size(), callees, parameters);
        out.append("    public Simple").append(service.getName()).append('(').append(String.join(", ", parameters)).append(") {\n");
        for (var field : txFields) out.append("        this.").append(field.name()).append(" = ").append(field.name()).append(";\n");
        for (int i = 0; i < callees.size(); i++)
            out.append("        this.").append(callees.get(i)[1]).append(" = ").append(assignments.get(i)).append(";\n");
        return out.append("    }").toString();
    }

    /**
     * Constructor parameters above which a generated service takes its callees in generated holder classes: a JVM
     * method has at most 255 parameter slots (one is {@code this}). Below it the constructor lists every callee.
     */
    static final int DIRECT_PARAMETERS = 250;
    /** Callees per generated holder class ({@code Callees0}, {@code Callees1}, ...). */
    static final int CALLEE_GROUP = 200;

    private static boolean groupedCallees(int fixed, int callees) { return fixed + callees > DIRECT_PARAMETERS; }

    /**
     * Adds the callee parameters of a generated constructor and returns, per callee, the expression that reads it.
     * A wide service gets one nested {@code CalleesN} class per {@link #CALLEE_GROUP} callees, each a plain typed
     * holder with its own constructor; the generated application builds them in the same order (see
     * {@link #calleeArguments}). Nothing is looked up.
     */
    private static List<String> calleeParameters(StringBuilder out, int fixed, List<String[]> callees, List<String> parameters) {
        var reads = new ArrayList<String>();
        if (!groupedCallees(fixed, callees.size())) {
            for (var callee : callees) { parameters.add("final " + callee[0] + " " + callee[1]); reads.add(callee[1]); }
            return reads;
        }
        for (int group = 0, from = 0; from < callees.size(); group++, from += CALLEE_GROUP) {
            var part = callees.subList(from, Math.min(callees.size(), from + CALLEE_GROUP));
            String holder = "Callees" + group, parameter = "$callees" + group;
            out.append("    /** Callees ").append(from + 1).append('-').append(from + part.size())
                    .append(" of the constructor below, grouped under the JVM parameter limit; built by the generated application. */\n");
            out.append("    public static final class ").append(holder).append(" {\n");
            var holderParameters = new ArrayList<String>();
            for (var callee : part) {
                out.append("        final ").append(callee[0]).append(' ').append(callee[1]).append(";\n");
                holderParameters.add("final " + callee[0] + " " + callee[1]);
                reads.add(parameter + "." + callee[1]);
            }
            out.append("        public ").append(holder).append('(').append(String.join(", ", holderParameters)).append(") {\n");
            for (var callee : part) out.append("            this.").append(callee[1]).append(" = ").append(callee[1]).append(";\n");
            out.append("        }\n    }\n");
            parameters.add("final " + holder + " " + parameter);
        }
        return reads;
    }

    /** The callee arguments of a generated constructor call: as listed, or wrapped in the service's {@code CalleesN} holders. */
    static List<String> calleeArguments(String serviceClass, int fixed, List<String> callees) {
        if (!groupedCallees(fixed, callees.size())) return callees;
        var arguments = new ArrayList<String>();
        for (int group = 0, from = 0; from < callees.size(); group++, from += CALLEE_GROUP)
            arguments.add("new " + serviceClass + ".Callees" + group + "("
                    + String.join(", ", callees.subList(from, Math.min(callees.size(), from + CALLEE_GROUP))) + ")");
        return arguments;
    }

    /** The field of a generated atomic service that holds the calculate it calls by {@code name}. */
    public static String calculationField(String name) { return "$calc_" + name; }

    /** The calculates a generated atomic service calls, by call name, in first-call order. */
    public static Map<String, SppService> calculationCalls(SppService service) {
        var calls = new LinkedHashMap<String, SppService>();
        collectCalculationCalls(service.getDeclaredJavaStatements(), calls);
        collectCalculationCalls(service.getJavaStatements(), calls);
        return calls;
    }

    private static void collectCalculationCalls(List<com.servpp.lang.models.app.expr.IJavaStatement> statements, Map<String, SppService> calls) {
        if (statements == null) return;
        for (var statement : statements) {
            if (statement instanceof com.servpp.lang.models.app.expr.CalculationServiceCall call && call.callee != null)
                calls.putIfAbsent(call.name, call.callee);
            else if (statement instanceof com.servpp.lang.models.app.expr.CalculationControl control) collectCalculationCalls(control.children(), calls);
            else if (statement instanceof com.servpp.lang.models.app.expr.CalculationRule rule) {
                collectCalculationCalls(rule.getWhenTrue(), calls); collectCalculationCalls(rule.getWhenFalse(), calls);
            }
        }
    }

    /** Final fields and constructor of a generated atomic service for the calculates it calls; empty when it calls none. */
    public static String calculationCallees(SppService service) {
        var calls = calculationCalls(service);
        if (calls.isEmpty()) return "";
        var out = new StringBuilder();
        var parameters = new ArrayList<String>();
        var callees = new ArrayList<String[]>();
        calls.forEach((name, callee) -> {
            String type = callee.getBasePackage() + "." + callee.getDomainName() + ".handler." + callee.getName();
            out.append("    private final ").append(type).append(' ').append(calculationField(name)).append(";\n");
            callees.add(new String[] {type, calculationField(name)});
        });
        var reads = calleeParameters(out, 0, callees, parameters);
        out.append("    public Simple").append(service.getName()).append('(').append(String.join(", ", parameters)).append(") {\n");
        for (int i = 0; i < callees.size(); i++)
            out.append("        this.").append(callees.get(i)[1]).append(" = ").append(reads.get(i)).append(";\n");
        return out.append("    }\n").toString();
    }
}
