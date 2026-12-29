package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.lang.models.*;
import com.servpp.lang.models.app.InterfaceDeclarations;
import com.servpp.sdk.CompilationException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static com.servpp.sdk.basic.TsExpressions.numeric;

final class TsNestEmitter {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path output;
    private final String domainPath;
    private String environment = "develop";
    private final List<TargetEmitExtension.Table> manifestTables = new ArrayList<>();
    private boolean claimed;

    TsNestEmitter(Path output) {
        this(output, "");
    }

    private TsNestEmitter(Path output, String domainPath) {
        this.output = output;
        this.domainPath = domainPath;
    }

    /** The APP environment being generated, passed to a {@link TargetEmitExtension}; defaults to develop. */
    TsNestEmitter withEnvironment(String environment) {
        this.environment = environment;
        return this;
    }

    TsNestEmitter withSource(Path source) {
        TsMappedQueries.source = source;
        return this;
    }

    boolean namespaced() {
        return !domainPath.isEmpty();
    }

    String sourceImport() {
        return "../src/" + domainPath;
    }

    private record DomainOutput(SppDomain domain, TsRepository repository, TsScenarios scenarios, TsNestEmitter files) { }

    void emit(Map<String, SppDomain> domains, Path tests, Map<String, Object> report)
            throws IOException, CompilationException {
        var ordered = new TreeMap<>(domains);
        boolean multiple = ordered.size() > 1;
        var applications = new TreeMap<String, List<String>>();
        var enterpriseSettings = enterpriseSettings(ordered, applications);
        var extension = TargetEmitExtension.claiming("ts-nest", environment, enterpriseSettings);
        if (!enterpriseSettings.isEmpty() && extension == null)
            throw new CompilationException("TS_TARGET_ENTERPRISE_REQUIRED", String.join("; ", enterpriseSettings)
                    + ". ts-nest (Community) emits one process over one PostgreSQL database."
                    + " Choose a LOCAL environment with --environment, for example develop,"
                    + " or install the S++ Enterprise distributed target.");
        claimed = extension != null;
        if (multiple && !claimed) validateApplication(ordered);
        var parts = new ArrayList<DomainOutput>();
        var relationNames = new HashSet<String>();
        boolean journal = false;
        boolean requests = false;
        var schema = new StringBuilder();
        var database = new StringBuilder("export interface Database {\n");
        var repositories = new LinkedHashMap<String, TsRepository>();
        for (var domain : ordered.values()) {
            validate(domain, extension);
            repositories.put(domain.getName(), new TsRepository(domain));
        }
        for (var domain : ordered.values()) {
            var repository = repositories.get(domain.getName());
            for (String name : repository.relationNames())
                if (!relationNames.add(name)) throw unsupported("duplicate SQL relation " + name);
            var scenarios = new TsScenarios(domain, repository, new TsRoles(domain, repositories))
                    .distributedModes(claimed).localRequestClaims(claimed && extension.supportsLocalRequestClaims());
            var files = multiple ? new TsNestEmitter(output, "domains/" + domain.getName() + "/") : this;
            parts.add(new DomainOutput(domain, repository, scenarios, files));
            schema.append(repository.schema(repository.hasQuantum() && !journal));
            if (claimed) manifestTables.addAll(repository.manifest());
            database.append(repository.databaseColumns());
            journal |= repository.hasQuantum();
            requests |= scenarios.all().stream().anyMatch(TsRequests::coordinated);
        }
        var testInputs = TsTestEmitter.readSuites(tests, ordered.keySet());
        boolean providerFakes = TsTestEmitter.hasProviderFakes(testInputs);
        var peers = new LinkedHashMap<String, TsScenarios>();
        for (var part : parts) peers.put(part.domain().getName(), part.scenarios());
        for (var peer : peers.values()) peer.configure(peers, providerFakes);
        boolean orderKeys = peers.values().stream().flatMap(peer -> peer.all().stream()).anyMatch(TsOrderKeys::bound);
        var services = new LinkedHashMap<String, String>();
        for (var part : parts) services.put(part.domain().getName(), part.scenarios().emit());
        // Unit tests can register additional rules. Discover their imports before writing shared and domain helpers.
        int testCount = 0;
        for (var part : parts)
            testCount += new TsTestEmitter(part.domain(), part.repository(), part.scenarios(), multiple)
                    .emit(testInputs, part.files());
        if (requests) schema.append(TsRequests.schema());
        if (orderKeys) {
            if (relationNames.contains("\"SPP_ORDER_KEYS\"")) throw unsupported("reserved order key table");
            schema.append(TsOrderKeys.schema());
            copy("src/order-keys.ts");
        }
        write("schema.sql", schema.toString());
        if (repositories.values().stream().anyMatch(repository -> repository.members().present()))
            copy("src/member-transactions.ts");
        write("src/ibm037.ts", ibm037());
        // DateTime helpers: a file of their own, written only when some domain has a DateTime (dates.ts stays as is)
        boolean instants = ordered.values().stream().anyMatch(SppDomain::usesDateTime);
        if (instants || services.values().stream().anyMatch(TsScenarios::usesInstants)
                || parts.stream().anyMatch(part -> TsScenarios.usesInstants(part.scenarios().rules())))
            copy("src/datetimes.ts");
        boolean pathHelper = false;
        for (var part : parts) pathHelper |= TsScenarios.usesPaths(services.get(part.domain().getName())) || TsScenarios.usesPaths(part.scenarios().rules());
        if (pathHelper) copy("src/paths.ts");
        if (multiple) write("src/repository.ts", database.append("}\n").toString());
        var bindings = new ArrayList<String>();
        for (var part : parts) {
            for (var unit : new TreeMap<>(part.domain().getMapsOfClass()).values()) {
                if (unit instanceof SppService service && service.isReal() && TsTrace.durable(service))
                    bindings.add(part.repository().durableBinding(service));
            }
        }
        boolean durable = !bindings.isEmpty();
        var api = writeApplication(parts, bindings);
        var paths = new ResourceRoutes.Paths();
        paths.preferDeclared(ordered.values());
        int scenarioCount = 0;
        var testControllers = new StringBuilder();
        var testNames = new ArrayList<String>();
        for (var part : parts) {
            var controller = part.files().emitDomain(part, paths, services.get(part.domain().getName()), api, instants);
            if (!testInputs.isEmpty()) {
                String file = "test-controller";
                String name = "TestController" + testNames.size();
                part.files().write("src/" + file + ".ts", controller.envelope(true, "./"));
                testControllers.append("import { EnvelopeController as ").append(name)
                        .append(" } from '").append(part.files().sourceImport()).append(file).append("';\n");
                testNames.add(name);
            }
            scenarioCount += part.scenarios().all().size();
            part.files().write("src/rules.ts", part.scenarios().rules());
        }
        write("openapi.json", api.render());
        String indexes = SpringDomainEmitter.legacyIndexRows(repositories.values().stream().flatMap(TsRepository::mappedTables));
        String check = indexes.isEmpty() ? "" : """
                  const { sql } = await import("kysely");
                  const legacy = await sql<{ old_name: string; new_name: string }>`%s`.execute(db);
                  for (const index of legacy.rows)
                    throw new Error(`Legacy APP index ${index.old_name} must be renamed to ${index.new_name}. %s`);
                """.formatted(SpringDomainEmitter.postgresLegacyIndexes(indexes), SpringDomainEmitter.INDEX_UPGRADE_NOTE);
        String bootstrap = template("src/bootstrap.ts").replace("\r\n", "\n");
        String marker = "  /* check APP indexes */\n";
        bootstrap = replaceAnchor(bootstrap, marker, check);
        if (durable) {
            bootstrap = replaceAnchor(bootstrap, "return new Kysely<Database>({", "const db = new Kysely<Database>({");
            bootstrap = replaceAnchor(bootstrap, "  });\n}",
                    "  });\n  configureInserts(db, connectionString, schema);\n  return db;\n}");
            bootstrap = "import { configureInserts } from './durable-inserts';\n" + bootstrap;
        }
        write("src/bootstrap.ts", bootstrap);
        for (String file : List.of("package.json", "package-lock.json", "tsconfig.json", "README.md",
                "src/main.ts", "src/decimal.ts", "src/problem.ts", "src/infrastructure.ts", "src/wire.ts", "src/dates.ts", "src/text.ts", "src/collections.ts"))
            if (durable && file.equals("tsconfig.json")) {
                write(file, replaceAnchor(template(file), "\"strict\": true,", "\"strict\": true,\n    \"allowJs\": true,"));
            } else copy(file);
        if (durable) {
            copy("src/durable-inserts.ts");
            copy("src/insert-worker.cjs");
        }
        if (testCount > 0) {
            copy("src/provider-fakes.ts");
            if (durable) {
                String test = "test/database-case.ts";
                String body = replaceAnchor(template(test), "  let app:", "  const cleanup = isolateInserts(db);\n  let app:");
                body = replaceAnchor(body, "      await db.destroy();", "      cleanup();\n      await db.destroy();");
                body = replaceAnchor(body, "\n    this.response = {", "\n    await awaitInserts(this.db);\n    this.response = {");
                write(test, "import { awaitInserts, isolateInserts } from '../src/durable-inserts';\n" + body);
            } else copy("test/database-case.ts");
            copy("vitest.config.ts");
            write("test/fixture-defaults.ts", TsTestEmitter.fixtureDefaults(ordered));
            write("test/controllers.ts", testControllers.append("export const testControllers = [")
                    .append(String.join(", ", testNames)).append("];\n").toString());
        }
        report.put("target", "ts-nest");
        report.put("domainCount", ordered.size());
        report.put("scenarioCount", scenarioCount);
        report.put("testCount", testCount);
        if (extension != null) {
            String ddl = schema.toString();
            int tablesEnd = manifestTables.stream().mapToInt(table -> ddl.indexOf(table.ddl()) + table.ddl().length())
                    .max().orElse(0);
            var manifest = new TargetEmitExtension.Manifest(List.copyOf(manifestTables), Map.copyOf(applications),
                    List.copyOf(enterpriseSettings), ddl.substring(Math.max(0, tablesEnd)));
            try {
                extension.emit(new TargetEmitExtension.Context("ts-nest", environment,
                        ordered.values().iterator().next().getProject(), output, "", "", manifest, report));
            } catch (CompilationException | IOException failure) {
                throw failure;
            } catch (Exception failure) {
                throw new CompilationException("TARGET_EXTENSION_FAILED", extension.name() + ": " + failure);
            }
            report.put("extension", extension.name());
        }
    }

    /** What the Community target cannot lower: several JDBC datasources, several applications, a distributed mode. */
    private List<String> enterpriseSettings(Map<String, SppDomain> domains, Map<String, List<String>> applications) {
        var datasources = new HashSet<List<String>>();
        var modes = new TreeSet<String>();
        var adapters = new TreeSet<String>();
        for (var domain : domains.values()) {
            var rules = domain.getRuleBlock();
            applications.putAll(rules.getApplicationDeployments());
            var configurations = new ArrayList<Map<String, String>>();
            rules.getAppRepositoryAdapters().forEach(adapter -> configurations.add(adapter.getConfiguration()));
            rules.getAppPhysicalBackends().forEach(backend -> configurations.add(backend.getConfiguration()));
            for (var store : rules.getAppQuantumStoreAdapters()) {
                configurations.add(store.getConfiguration());
                if (!"jdbcQuantum".equals(store.getAdapterName())) adapters.add(store.getAdapterName());
            }
            for (var configuration : configurations) {
                String url = configuration.get("datasourceUrl");
                if (url != null && !url.isBlank())
                    datasources.add(List.of(url, configuration.getOrDefault("schema", "")));
            }
            rules.getDeploymentEnvironments().values().stream()
                    .map(environments -> environments.get(rules.getDeploymentEnvironment()))
                    .filter(Objects::nonNull).map(selected -> selected.getTransactionMode())
                    .filter(mode -> mode != null && !"LOCAL".equals(mode)).forEach(modes::add);
        }
        var settings = new ArrayList<String>();
        if (datasources.size() > 1)
            settings.add("APP environment `" + environment + "` uses " + datasources.size()
                    + " JDBC datasources or schemas");
        if (applications.size() > 1)
            settings.add("APP environment `" + environment + "` deploys " + applications.size()
                    + " applications " + applications.keySet());
        if (!modes.isEmpty())
            settings.add("APP environment `" + environment + "` uses transaction mode " + String.join(", ", modes));
        for (String adapter : adapters) settings.add("quantumStore adapter " + adapter);
        return settings;
    }

    private static void validateApplication(Map<String, SppDomain> domains) throws CompilationException {
        boolean sharedApplication = domains.values().stream().map(SppDomain::getRuleBlock)
                .flatMap(rules -> rules.getApplicationDeployments().values().stream())
                .anyMatch(members -> Set.copyOf(members).equals(domains.keySet()));
        if (!sharedApplication || domains.values().stream()
                .anyMatch(domain -> !"LOCAL".equals(domain.getRuleBlock().getDeploymentTransactionMode())
                        || !domain.getName().matches("[A-Za-z_][A-Za-z_0-9]*")))
            throw unsupported("multiple domains outside one LOCAL application");
    }

    static Map<String, Integer> restStatuses(SppDomain domain) {
        var statuses = InterfaceDeclarations.rejectionStatuses(domain);
        statuses.values().removeIf(status -> status < 400 || status >= 500);
        return statuses;
    }

    static Integer restFallback(SppDomain domain) {
        Integer fallback = InterfaceDeclarations.fallbackStatus(domain);
        return fallback != null && fallback >= 400 && fallback < 500 ? fallback : null;
    }

    private TsOpenApi writeApplication(List<DomainOutput> parts, List<String> bindings) throws IOException, CompilationException {
        var ts = new StringBuilder("import type { Kysely } from 'kysely';\nimport type { Database } from './repository';\n");
        var providers = new ArrayList<String>();
        var controllers = new ArrayList<String>();
        var envelopes = new ArrayList<String>();
        // In a multi-domain project the controller owns its domain's table.
        var statuses = parts.size() == 1 ? restStatuses(parts.getFirst().domain()) : Map.of();
        int fallback = parts.size() == 1 ? Objects.requireNonNullElse(restFallback(parts.getFirst().domain()), 0) : 0;
        int ordinal = 0;
        for (var part : parts) {
            String suffix = Integer.toString(++ordinal);
            String path = "./" + part.files().domainPath;
            ts.append("import { Service as Service").append(suffix).append(" } from '").append(path).append("service';\n");
            ts.append("import { Controller as Controller").append(suffix).append(" } from '").append(path).append("controller';\n");
            ts.append("import { EnvelopeController as Envelope").append(suffix).append(" } from '").append(path)
                    .append("envelope-controller';\n");
            providers.add("{ provide: Service" + suffix + ", useFactory: () => new Service" + suffix + "(db) }");
            controllers.add("Controller" + suffix);
            envelopes.add("Envelope" + suffix);
        }
        if (!bindings.isEmpty()) {
            ts.append("import { DurableInserts } from './durable-inserts';\n");
            providers.add("{ provide: DurableInserts, useValue: new DurableInserts(db, [" + String.join(", ", bindings) + "]) }");
        }
        ts.append("export const controllers = [").append(String.join(", ", controllers)).append("];\n")
                .append("export const envelopeControllers = [").append(String.join(", ", envelopes)).append("];\n")
                .append("export const providers = (db: Kysely<Database>) => [").append(String.join(", ", providers)).append("];\n")
                .append("export const rejectionStatuses = ").append(json(statuses)).append(";\n")
                .append("export const fallbackStatus = ").append(fallback).append(";\n");
        write("src/application.ts", ts.toString());
        return new TsOpenApi();
    }

    private TsController emitDomain(DomainOutput part, ResourceRoutes.Paths paths, String service, TsOpenApi api,
                                    boolean instants) throws IOException, CompilationException {
        var domain = part.domain();
        var repository = part.repository();
        var scenarios = part.scenarios();
        var controller = new TsController(domain, repository, scenarios, paths, namespaced());
        if (namespaced())
            for (String name : List.of("decimal", "problem", "infrastructure", "wire", "dates", "text", "collections"))
                write("src/" + name + ".ts", "export * from '../../" + name + "';\n");
        if (TsRequests.needed(domain)) requests(domain, scenarios.all().stream().anyMatch(TsRequests::coordinated));
        if (namespaced() && service.contains("await appendInsert("))
            write("src/durable-inserts.ts", "export * from '../../durable-inserts';\n");
        if (TsTrace.enabled(domain)) copy("src/trace.ts");
        if (referenceCycles(domain)) copy("src/cycles.ts");
        if (namespaced() && repository.members().present())
            write("src/member-transactions.ts", "export * from '../../member-transactions';\n");
        if (namespaced() && (domain.usesDateTime() || TsScenarios.usesInstants(service) || TsScenarios.usesInstants(scenarios.rules())))
            write("src/datetimes.ts", "export * from '../../datetimes';\n");
        if (namespaced() && (TsScenarios.usesPaths(service) || TsScenarios.usesPaths(scenarios.rules())))
            write("src/paths.ts", "export * from '../../paths';\n");
        if (namespaced() && scenarios.all().stream().anyMatch(TsOrderKeys::bound))
            write("src/order-keys.ts", "export * from '../../order-keys';\n");
        if (scenarios.all().stream().anyMatch(SppScenario::isUsesSystemResult)) copy("src/outcome.ts");
        if (service.contains("await optimisticStep(")) copy("src/retry.ts");
        if (service.contains(" + uuid7()")) copy("src/numbers.ts");
        write("src/model.ts", models(domain, scenarios.playedFactTypes(), instants));
        repository.emit(this);
        if (repository.hasQuantum() || service.contains("new Settlement(") || repository.members().compositeOwners())
            copy("src/settlement.ts");
        write("src/service.ts", service);
        write("src/queries.ts", scenarios.queries());
        if (scenarios.hasRoleHydration()) write("src/roles.ts", scenarios.roles());
        write("src/controller.ts", controller.emit(api));
        write("src/envelope-controller.ts", controller.envelope(false, "./"));
        return controller;
    }

    /**
     * Whether a model of the domain lies on a reference cycle of its participant facts: replies then cut such cycles
     * and storage refuses them (src/cycles.ts); a domain without one is emitted as before.
     */
    static boolean referenceCycles(SppDomain domain) {
        return com.servpp.generator.openapi.OpenApiGenerator.referenceCycles(List.of(domain));
    }

    private static void validate(SppDomain domain, TargetEmitExtension extension) throws CompilationException {
        boolean distributed = extension != null;
        InterfaceDeclarations.optimisticRetries(domain);
        var rules = domain.getRuleBlock();
        var deployment = rules.getDeploymentTransactionMode();
        boolean explicitDistributed = rules.getDeploymentEnvironments().values().stream()
                .map(environments -> environments.get(rules.getDeploymentEnvironment()))
                .filter(Objects::nonNull).map(environment -> environment.getTransactionMode())
                .anyMatch(mode -> mode != null && !"LOCAL".equals(mode));
        // The compiler may infer SAGA for a standalone domain with no APP tables.
        // There is no distributed transaction to realize in such a project.
        if (!distributed && (explicitDistributed || deployment != null && !"LOCAL".equals(deployment)
                && (!"SAGA".equals(deployment) || !rules.getAllTables().isEmpty())))
            throw unsupported("APP transaction mode " + deployment);
        if (!rules.getDomainRoutes().isEmpty() || !rules.getAppRemoteAdapters().isEmpty())
            throw unsupported("APP remote bindings");
        // With no hosted backend a LOCAL group executes its checked bodies in place,
        // as in native HostedPushBinding.invoke when the group has no binding.
        if (!rules.getSchedules().isEmpty() || !rules.getPushGroups().isEmpty() && distributed)
            throw unsupported("APP schedules or push groups");
        if (!rules.getForms().isEmpty()) throw unsupported("APP record forms");
        for (var play : rules.getRolePlays()) {
            var player = domain.getProject().getDomain(play.providerDomain());
            if (player == null || !distributed && !"LOCAL".equals(deployment) || !play.codeTables().isEmpty())
                throw unsupported("APP role provider play " + play.role());
        }
        if (!distributed && (rules.getAppQuantumStores().size() > 1 || rules.getAppQuantumStoreAdapters().size() > 1)
                || rules.getAppQuantumStoreAdapters().stream().anyMatch(adapter ->
                        !"jdbcQuantum".equals(adapter.getAdapterName())
                        && (!distributed || !extension.supportsQuantumStore(adapter.getAdapterName()))))
            throw unsupported("quantum storage outside a single local JDBC store");
        // Several repositories or backends are fine while they share the one JDBC datasource: enterpriseSettings()
        // already rejects a second datasource or schema, so here only the adapter kinds are checked.
        if (rules.getAppRepositoryAdapters().stream().anyMatch(adapter ->
                        !"jdbcObjectRepository".equals(adapter.getAdapterName()))
                || rules.getAppPhysicalBackends().stream().anyMatch(adapter ->
                        !"localJdbc".equals(adapter.getAdapterName()) || adapter.getBindings().stream().anyMatch(binding ->
                                !(distributed ? Set.of("at", "saga", "tcc", "repository") : Set.of("at", "repository"))
                                        .contains(binding.getKind().name())
                                && !((distributed || "LOCAL".equals(deployment)) && "quantum".equals(binding.getKind().name())
                                && rules.getAppQuantumStoreAdapters().stream().anyMatch(store ->
                                        store.getName().equals(adapter.getQuantumStoreName()))))))
            throw unsupported("PHY storage other than one local JDBC repository");
        for (var unit : domain.getMapsOfClass().values()) {
            if (!unit.isReal()) continue;
            if (unit instanceof SppClass model && model.getRetireCondition() != null)
                throw unsupported("retirement rule on " + model.getName());
            if (unit instanceof SppService service) {
                var scope = service.getScopeItem();
                TsTrace.validate(service);
                if (scope != null && (!scope.isLocal() && !scope.isImplicitDefaultBinding() || scope.isAsync()))
                    throw unsupported("scope policy on " + service.getFuncName());
                if (scope != null) for (var number : scope.getBusinessNumbers()) {
                    var key = number.target();
                    var formals = TsScenarios.parameters(service);
                    var formal = formals.get(key.argumentIndex());
                    boolean insert = service.isImplicitParticipantCrud()
                            ? formals.size() == 1 && "insert".equals(service.getPersistenceOperation())
                            : scope.getPersistenceRules().stream().anyMatch(write -> write.argumentIndex() == key.argumentIndex()
                                    && write.objectType().equals(key.getObjectType()) && "insert".equals(write.operation()));
                    var field = formal.getType() instanceof SppClass model && model.getName().equals(key.getObjectType())
                            ? model.getField(key.getObjectIdPath()) : null;
                    if (!insert || formal.getArrayDimension() > 1 || field == null || field.getArrayDimension() != 0
                            || !"String".equals(field.getType().getName()))
                        throw unsupported("APP number(...) on " + service.getFuncName()
                                + " (use persist ... insert on a stored participant with a direct String field)");
                }
            }
        }
    }

    private static String ibm037() {
        var charset = java.nio.charset.Charset.forName("IBM037");
        int[] ranks = new int[256];
        Arrays.fill(ranks, -1);
        for (int value = 0; value < ranks.length; value++) {
            int codePoint = new String(new byte[] {(byte) value}, charset).codePointAt(0);
            ranks[codePoint] = value;
        }
        return "export const ibm037Ranks: readonly number[] = " + Arrays.toString(ranks) + ";\n";
    }

    private static String models(SppDomain domain, Set<SppCompilationUnit> playedTypes, boolean instants)
            throws CompilationException {
        var ts = new StringBuilder("""
                import { inputBoolean, inputDecimal, inputInteger, inputString, type Decimal } from './decimal';
                import { inputList, inputObject } from './wire';
                import { inputDate } from './dates';
                import { Rejection as $SppRejection } from './problem';

                """);
        if (domain.usesDateTime()) {
            ts.insert(ts.indexOf("import { Rejection"), "import { inputInstant } from './datetimes';\n");
            ts.append("export { inputInstant };\n");
        }
        var exactTypes = new HashSet<SppCompilationUnit>();
        if (!playedTypes.isEmpty()) {
            playedTypes.forEach(type -> collectExactTypes(type, exactTypes));
            ts.insert(0, instants
                    ? "import { preserveNumber } from './wire';\nimport { wireFact } from '../../datetimes';\n"
                    : "import { preserveNumber, wireFact } from './wire';\n");
        }
        ts.append("export { inputBoolean, inputDate, inputDecimal, inputInteger, inputList, inputString };\n\n");
        for (var unit : new TreeMap<>(domain.getMapsOfClass()).values()) {
            if (!unit.isReal()) continue;
            if (unit instanceof SppEnum enumeration) emitEnum(ts, enumeration);
            if (unit instanceof SppClass model && !(unit instanceof SppService) && model.getType() != null) {
                ts.append("export interface ").append(model.getName()).append(" {\n");
                var fields = model.getSppFieldList();
                for (var field : fields)
                    ts.append("  ").append(field.getName()).append(": ").append(type(field, "")).append(";\n");
                ts.append("}\n\nexport function read").append(model.getName()).append("(value: unknown")
                        .append(hasRequestRules(model) ? ", request = false" : "").append("): ")
                        .append(model.getName()).append(" {\n  const input = inputObject(value);\n  return {\n");
                emitModelFields(ts, fields, false);
            }
        }
        if (!exactTypes.isEmpty()) emitExactReaders(ts, domain, exactTypes);
        if (ts.indexOf("inputRequestDecimal(") >= 0) {
            ts.insert(0, "import DecimalValue from 'decimal.js';\nimport { assignDecimal } from './decimal';\n");
            ts.append("""
                    export { DecimalValue };
                    export function inputRequestDecimal(value: unknown, request: boolean, precision: number,
                                                        scale: number, mode: Decimal.Rounding): Decimal | null {
                      const parsed = inputDecimal(value);
                      return request ? assignDecimal(parsed, precision, scale, mode) : parsed;
                    }
                    """);
        }
        return ts.toString();
    }

    private static void emitModelFields(StringBuilder ts, List<SppField> fields, boolean exact) throws CompilationException {
        for (var field : fields) {
            String source = "input." + field.getName();
            String decoded = "null";
            if (!field.isSystemResult())
                decoded = exact && exactType(field.getType()) ? readExact(field, source, "") : decode(field, source, "", exact ? null : "request");
            if (field.getArrayDimension() == 0 && "boolean".equals(field.getType().getName()))
                decoded = source + " === undefined ? false : " + decoded;
            ts.append("    ").append(field.getName()).append(": ").append(decoded).append(",\n");
        }
        ts.append("  };\n}\n\n");
    }

    private static boolean exactType(SppCompilationUnit type) {
        return type instanceof SppEnum || type instanceof SppClass model && model.getType() != null;
    }

    private static void collectExactTypes(SppCompilationUnit type, Set<SppCompilationUnit> found) {
        if (!exactType(type) || !found.add(type)) return;
        if (type instanceof SppClass model)
            for (var field : model.getSppFieldList())
                if (!field.isSystemResult()) collectExactTypes(field.getType(), found);
    }

    static String readExact(SppField fact, String value, String qualifier) {
        String reader = qualifier + "$readExact" + fact.getType().getName();
        return fact.getArrayDimension() == 0 ? reader + "(" + value + ")"
                : qualifier + "inputList(" + value + ", " + reader + (fact.getType() instanceof SppEnum ? ", true" : "") + ")";
    }

    private static void emitExactReaders(StringBuilder ts, SppDomain domain, Set<SppCompilationUnit> exactTypes)
            throws CompilationException {
        // bind the provider's wire facts to the consumer's types, preserving numeric tokens.
        ts.append("""
                export function $readPlayedFact<T>(value: unknown, fact: string, read: (input: unknown) => T): T {
                  try {
                    return read(JSON.parse(JSON.stringify(wireFact(value ?? null)), preserveNumber));
                  } catch (cause) {
                    const reason = cause instanceof $SppRejection ? 'incompatible value'
                      : cause instanceof Error ? cause.message : String(cause);
                    throw new Error(`Cannot read played fact ${fact}: ${reason}`, { cause });
                  }
                }

                """);
        for (var type : new TreeMap<>(domain.getMapsOfClass()).values()) {
            if (!exactTypes.contains(type)) continue;
            String name = type.getName();
            ts.append("export function $readExact").append(name).append("(value: unknown): ")
                    .append(name).append(" | null {\n  if (value == null) return null;\n");
            if (type instanceof SppEnum) {
                ts.append("  try {\n    return read").append(name).append("(value, true);\n")
                        .append("  } catch (cause) {\n    throw new Error(`Unexpected wire code ${JSON.stringify(value)} for enum ")
                        .append(name).append("`, { cause });\n  }\n}\n\n");
            } else if (type instanceof SppClass model) {
                var fields = model.getSppFieldList();
                ts.append("  const input = inputObject(value);\n")
                        .append("  const keys: readonly string[] = [")
                        .append(String.join(", ", fields.stream().map(field -> quote(field.getName())).toList()))
                        .append("];\n  for (const key of Object.keys(input)) {\n")
                        .append("    if (!keys.includes(key)) throw new Error(`Unknown field ${JSON.stringify(key)} in ")
                        .append(name).append("`);\n  }\n  return {\n");
                emitModelFields(ts, fields, true);
            }
        }
    }

    private static void emitEnum(StringBuilder ts, SppEnum enumeration) {
        String name = enumeration.getName();
        ts.append("export const ").append(name).append(" = {\n");
        for (var item : enumeration.getItems()) {
            ts.append("  ").append(item.getName()).append(": ").append(quote(item.getWireValue())).append(",\n");
        }
        ts.append("} as const;\nexport type ").append(name).append(" = ");
        if (enumeration.preservesUnknownWireValues()) ts.append("string;\n\n");
        else ts.append("typeof ").append(name).append("[keyof typeof ").append(name).append("];\n\n");
        ts.append("export function read").append(name).append("(input: unknown, classify = false): ")
                .append(name).append(" | null {\n");
        var missing = enumeration.getMissingItem();
        if (missing == null)
            ts.append("  if (input == null) { if (classify) throw new $SppRejection('INVALID_REQUEST'); return null; }\n");
        else ts.append("  if (input == null) return ").append(name).append(".").append(missing.getName()).append(";\n");
        ts.append("  switch (input) {\n");
        var seen = new HashSet<String>();
        for (var item : enumeration.getItems())
            for (String wire : item.getWireValues())
                if (seen.add(wire)) ts.append("    case ").append(quote(wire)).append(": return ")
                        .append(name).append(".").append(item.getName()).append(";\n");
        ts.append("  }\n  if (!classify) switch (input) {\n");
        for (var item : enumeration.getItems())
            if (seen.add(item.getName())) ts.append("    case ").append(quote(item.getName())).append(": return ")
                    .append(name).append(".").append(item.getName()).append(";\n");
        ts.append("  }\n");
        if (enumeration.preservesUnknownWireValues())
            ts.append("  if (typeof input === 'string') return input;\n");
        ts.append("  throw new $SppRejection('INVALID_REQUEST');\n}\n\n");
        if (enumeration.preservesUnknownWireValues()) {
            ts.append("export function member").append(name).append("(value: ").append(name).append(" | null) {\n")
                    .append("  if (value === null) return null;\n  switch (value) {\n");
            for (var item : enumeration.getItems())
                if (item != enumeration.getOtherItem())
                    ts.append("    case ").append(name).append(".").append(item.getName()).append(": return value;\n");
            ts.append("    default: return ").append(name).append(".").append(enumeration.getOtherItem().getName())
                    .append(";\n  }\n}\n\n");
        }
    }

    static String type(SppLocalVar field, String qualifier) throws CompilationException {
        String scalar = scalarType(field, qualifier);
        if (field.getArrayDimension() == 1)
            return field.isParticipantCollection() ? scalar + "[]" : "(" + scalar + " | null)[]";
        if (field.getArrayDimension() != 0) throw unsupported("multidimensional field " + field.getName());
        return scalar + " | null";
    }

    private static String scalarType(SppLocalVar field, String qualifier) throws CompilationException {
        if (field instanceof SppField member && (member.isSyntheticRolePerformer()))
            throw unsupported("system field " + field.getName());
        if (TsExpressions.numericType(field.getType().getName())) return "Decimal";
        if (field.getType() instanceof SppEnum enumeration) return qualifier + enumeration.getName();
        if (field.getType() instanceof SppClass model && model.getType() != null)
            return qualifier + model.getName();
        return switch (field.getType().getName()) {
            case "String", "char", "Date" -> "string";
            // a DateTime: whole epoch milliseconds; JSON text only at the boundary helpers (datetimes.ts)
            case "DateTime" -> "number";
            case "boolean", "Boolean" -> "boolean";
            default -> throw unsupported("field type " + field.getType().getName());
        };
    }

    static boolean hasRequestRules(SppCompilationUnit type) {
        return hasRequestRules(type, new HashSet<>());
    }

    private static boolean hasRequestRules(SppCompilationUnit type, Set<SppCompilationUnit> seen) {
        if (!(type instanceof SppClass model) || model.getType() == null || !seen.add(type)) return false;
        for (var field : model.getSppFieldList())
            if (!field.isSystemResult() && (field.isParticipantCollection()
                    || field.requestDecimalDimensions() != null || hasRequestRules(field.getType(), seen)))
                return true;
        return false;
    }

    static String decode(SppLocalVar field, String value, String qualifier) throws CompilationException {
        return decode(field, value, qualifier, null);
    }

    // Only controller inputs opt in. Propagate that choice through nested models and list elements.
    static String decode(SppLocalVar field, String value, String qualifier, String request) throws CompilationException {
        if (field.getArrayDimension() == 1) {
            if ("DateTime".equals(field.getType().getName())) return qualifier + "inputList(" + value + ", " + qualifier + "inputInstant, true)";
            // Scalar arrays preserve null positions. Participant arrays require an object at every position.
            return qualifier + "inputList(" + value + ", (item) => " + decodeScalar(field, "item", qualifier, request)
                    + (!field.isParticipantCollection() ? ", true" : request == null ? "" : ", false, " + request) + ")";
        }
        if (field instanceof SppField fact && fact.defaultsToZero()) value = "(" + value + " ?? 0)";
        return decodeScalar(field, value, qualifier, request);
    }


    private static String decodeScalar(SppLocalVar field, String value, String qualifier, String request) throws CompilationException {
        String scalar = scalarType(field, "");
        if (field.getType() instanceof SppClass model && model.getType() != null)
            return (field instanceof SppField && field.getArrayDimension() == 0 ? value + " == null ? null : " : "")
                    + qualifier + "read" + scalar + "(" + value
                    + (request != null && hasRequestRules(model) ? ", " + request : "") + ")";
        if ("Date".equals(field.getType().getName())) return qualifier + "inputDate(" + value + ")";
        if ("DateTime".equals(field.getType().getName())) return qualifier + "inputInstant(" + value + ")";
        if ("int".equals(field.getType().getName())) return qualifier + "inputInteger(" + value + ", 32)";
        if ("long".equals(field.getType().getName())) return qualifier + "inputInteger(" + value + ", 64)";
        if ("Decimal".equals(scalar) && request != null) {
            var dimensions = field.requestDecimalDimensions();
            if (dimensions != null)
                return qualifier + "inputRequestDecimal(" + value + ", " + request + ", " + dimensions[0] + ", "
                        + dimensions[1] + ", " + qualifier + TsExpressions.decimalMode(field) + ")";
        }
        return qualifier + switch (scalar) {
            case "Decimal" -> "inputDecimal(" + value + ")";
            case "string" -> "inputString(" + value + ")";
            case "boolean" -> "inputBoolean(" + value + ")";
            default -> "read" + field.getType().getName() + "(" + value + ")";
        };
    }

    void write(String file, String body) throws IOException {
        if (file.startsWith("src/")) file = "src/" + domainPath + file.substring(4);
        Path path = output.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, header(file) + body);
    }

    /** Header-only domains also emit requests.ts. Keep their output unchanged. */
    private void requests(SppDomain domain, boolean coordinated) throws IOException {
        try (var contents = TsNestEmitter.class.getResourceAsStream("/ts-nest/src/requests.ts")) {
            if (contents == null) throw new IOException("Missing ts-nest template src/requests.ts");
            String body = new String(contents.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                    .replaceAll("(?s)// @coordinated\\n(.*?)// @context\\n(.*?)// @end\\n", coordinated ? "$1" : "$2");
            boolean cycles = coordinated && referenceCycles(domain);
            String imports = cycles ? "import { cutCycles } from \"./cycles\";\n" : "";
            String writer = "JSON.stringify";
            if (domain.usesDateTime()) {
                // The strict reader of a replay expects canonical instant text, just like a stored fact.
                imports += "import { writeInstantJson } from \"./datetimes\";\n";
                writer = "writeInstantJson";
            }
            String anchor = "import { inputAt } from \"./wire\";\n";
            if (!body.contains(anchor) || body.contains("// @coordinated") || coordinated != body.contains("replyJson(value)"))
                throw new IllegalStateException("Unexpected requests.ts template");
            body = body.replaceAll("(?s)// @cycles\\n(.*?)// @endcycles\\n", cycles ? "$1" : "")
                    .replace("replyJson(value)", writer + (cycles ? "(cutCycles(value))" : "(value)"))
                    .replace("JSON.stringify(result)", writer + "(result)")
                    .replace("JSON.stringify(receipt)", writer + "(receipt)");
            if (cycles) body = body.replace("canonical(value)", "canonical(cutCycles(value))")
                    .replace("decode(JSON.parse(replay))", "decodeReply(replay, decode)");
            write("src/requests.ts", body.replace(anchor, anchor + imports));
        }
    }

    void copy(String file) throws IOException {
        write(file, template(file));
    }

    static String replaceAnchor(String body, String anchor, String replacement) {
        return replaceAnchor(body, anchor, replacement, 1);
    }

    static String replaceAnchor(String body, String anchor, String replacement, int expected) {
        int found = 0;
        for (int at = body.indexOf(anchor); at >= 0; at = body.indexOf(anchor, at + anchor.length())) found++;
        if (found == 0) throw new IllegalStateException("Missing ts-nest template anchor: " + anchor);
        if (found != expected)
            throw new IllegalStateException("ts-nest template anchor found " + found + " times, expected " + expected + ": " + anchor);
        return body.replace(anchor, replacement);
    }

    private static String template(String file) throws IOException {
        try (var contents = TsNestEmitter.class.getResourceAsStream("/ts-nest/" + file)) {
            if (contents == null) throw new IOException("Missing ts-nest template " + file);
            return new String(contents.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static String header(String file) {
        String notice = "Generated by spp ts-nest, do not edit.";
        if (file.endsWith(".ts")) return "// " + notice + "\n";
        if (file.endsWith(".sql")) return "-- " + notice + "\n";
        if (file.endsWith(".md")) return "<!-- " + notice + " -->\n";
        return ""; // JSON project manifests must remain valid JSON.
    }

    static String quote(String value) {
        return JSON.valueToTree(value).toString();
    }

    static String json(Object value) {
        return JSON.valueToTree(value).toString();
    }

    static CompilationException unsupported(String construct) {
        return new CompilationException("TS_TARGET_UNSUPPORTED", "ts-nest does not support " + construct + ".");
    }
}
