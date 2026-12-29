package com.servpp.sdk.basic;

import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.SppSourcePosition;
import com.servpp.lang.models.app.ReplyFormats;
import com.servpp.lang.test.SppTestCompiler;
import com.servpp.sdk.CompilationException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.Set;

final class SpringProjectEmitter {
    private final Path output;
    private Path source;
    private final Map<String, List<String>> sourceLines = new java.util.HashMap<>();
    private final String basePackage;
    private final String groupId;
    private final java.util.function.Consumer<String> diagnostics;
    private boolean multiDomain;
    private boolean qualifiesRoutes;
    private boolean collectionSettlement;
    private boolean boundMembers;

    void useBoundMembers() { boundMembers = true; }
    private boolean scalarSettlement;
    private boolean hasTransfers;
    private boolean webCallContext;
    private boolean scenarioResponses;
    final ResourceRoutes.Paths resourcePaths = new ResourceRoutes.Paths();
    private boolean sourceTransactions;
    private boolean customQueries;
    private boolean updateMerge;
    private boolean jsonColumns;
    private final Set<String> storageIdentities = new TreeSet<>();
    private boolean invocationTrace;
    private boolean scenarioTechnicalHooks;
    private boolean frameTrace;
    private boolean readCache;
    private boolean invocationReadCache;
    boolean proceeding;
    boolean orderKeys;
    private boolean providerFakes;
    private final boolean skipUnsupportedTests = Boolean.getBoolean("spp.spring.skipUnsupportedTests") || "true".equals(System.getenv("SPP_SPRING_SKIP_UNSUPPORTED_TESTS"));
    private final List<String> skippedTests = new java.util.ArrayList<>();
    private final Set<String> sqlIdentifiers = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, SpringDomainEmitter> emitters = new LinkedHashMap<>();
    private final Map<String, Map<String, Object>> requestPolicies = new TreeMap<>();
    private final Map<String, List<String>> applications = new TreeMap<>();
    private final Set<String> unitServices = new HashSet<>();
    private final HashSet<String> localProviders = new HashSet<>();
    private final Map<String, Map<String, String>> messageBundles = new TreeMap<>();
    private List<String> startupOrder;
    private final Set<String> domainUtilities = new HashSet<>();
    private final Set<String> testDomainUtilities = new HashSet<>();
    static final String JOURNAL = "\"SPP_TRANSFER_JOURNAL\"";
    private final List<TargetEmitExtension.Table> manifestTables = new java.util.ArrayList<>();
    private String environment = "develop";
    private TargetEmitExtension claimed;

    SpringProjectEmitter(Path output, String basePackage, String groupId) {
        this(output, basePackage, groupId, null);
    }

    SpringProjectEmitter(Path output, String basePackage, String groupId,
                         java.util.function.Consumer<String> diagnostics) {
        this.output = output;
        this.basePackage = basePackage;
        this.groupId = groupId;
        this.diagnostics = diagnostics;
    }

    SpringProjectEmitter withEnvironment(String environment) {
        this.environment = environment;
        return this;
    }

    // Inspect the data source before Spring's optional schema.sql initializer can run.
    private String indexUpgradeCheck() {
        String rows = SpringDomainEmitter.legacyIndexRows(emitters.values().stream().flatMap(SpringDomainEmitter::mappedTables));
        if (rows.isEmpty()) return "";
        String h2 = "select old_name, new_name from (values " + rows + ") as expected(tbl, old_name, new_name)"
                + " join information_schema.indexes on table_name = tbl and index_name = old_name"
                + " where table_schema = current_schema";
        return """

                    @org.springframework.context.annotation.Bean
                    static org.springframework.beans.factory.config.BeanPostProcessor checkAppIndexes() {
                        return new org.springframework.beans.factory.config.BeanPostProcessor() {
                            @Override public Object postProcessAfterInitialization(Object bean, String name) {
                                if (!(bean instanceof javax.sql.DataSource source)) return bean;
                                try (var connection = source.getConnection(); var statement = connection.createStatement()) {
                                    String query = switch (connection.getMetaData().getDatabaseProductName()) {
                                        case "PostgreSQL" -> "%s";
                                        case "H2" -> "%s";
                                        default -> null;
                                    };
                                    if (query == null) return bean;
                                    try (var indexes = statement.executeQuery(query)) {
                                        if (indexes.next()) throw new IllegalStateException("Legacy APP index " + indexes.getString(1)
                                                + " must be renamed to " + indexes.getString(2) + ". %s");
                                    }
                                } catch (java.sql.SQLException failure) {
                                    throw new IllegalStateException("Cannot check APP index names", failure);
                                }
                                return bean;
                            }
                        };
                    }
                """.formatted(SpringDomainEmitter.postgresLegacyIndexes(rows), h2, SpringDomainEmitter.INDEX_UPGRADE_NOTE);
    }

    /** Records a mapped table for a {@link TargetEmitExtension}; Community output does not depend on it. */
    void recordTable(TargetEmitExtension.Table table) {
        manifestTables.add(table);
    }

    /** A {@link TargetEmitExtension} generates the distribution (routes, transaction modes) of this environment. */
    boolean distributedClaimed() {
        return claimed != null;
    }

    /**
     * The claiming extension settles this domain's quantum store itself (for example a QService client): every quantum
     * update is lowered through the replaceable {@code SppScalarSettlement} helper, never as inline mapper statements.
     */
    boolean externalQuantumStore(com.servpp.lang.models.SppDomain domain) {
        return claimed != null && domain.getRuleBlock().getAppQuantumStoreAdapters().stream()
                .anyMatch(store -> !Set.of("jdbcQuantum", "jdbc-quantum").contains(store.getAdapterName())
                        && claimed.supportsQuantumStore(store.getAdapterName()));
    }

    String hostedSettlementEntry(com.servpp.lang.models.SppDomain domain) {
        return externalQuantumStore(domain) ? claimed.hostedSettlementEntry() : null;
    }

    String quantumReadEntry(com.servpp.lang.models.SppDomain domain) {
        return externalQuantumStore(domain) ? claimed.quantumReadEntry() : null;
    }

    /** Bound collections of this domain are resident (TargetEmitExtension#residentBoundCollections). */
    boolean residentBoundCollections(com.servpp.lang.models.SppDomain domain) {
        return externalQuantumStore(domain) && claimed.residentBoundCollections();
    }

    /** One resident book of SppBooks: its field, member type, construction and the beans the construction uses. */
    private record ResidentBook(String field, String links, String type, String construction, Map<String, String> beans) { }

    private final Map<String, ResidentBook> residentBooks = new TreeMap<>();

    /** Registers a resident book (once per bound collection); returns its SppBooks field. */
    String residentBook(String field, String links, String type, String construction, Map<String, String> beans) {
        residentBooks.putIfAbsent(links, new ResidentBook(field, links, type, construction, beans));
        try {
            domainUtility("SppParticipants", false);
            domainUtility("SppMembers", false);
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
        return residentBooks.get(links).field();
    }

    /** SppBooks: the typed holder of the resident books, built once from the replayed member images. */
    private void emitResidentBooks() throws IOException {
        if (residentBooks.isEmpty()) return;
        var beans = new TreeMap<String, String>();
        residentBooks.values().forEach(book -> beans.putAll(book.beans()));
        var java = new StringBuilder();
        java.append("/**\n * Generated: the resident member collections of this application, one typed book per collection\n")
                .append(" * bound in APP. Built once at startup from the member images of the intent log, before any scenario runs.\n */\n");
        java.append("@org.springframework.stereotype.Component\npublic final class SppBooks {\n");
        for (var book : residentBooks.values())
            java.append("    public final SppMembers.Book<").append(book.type()).append("> ").append(book.field()).append(";\n");
        java.append("\n    public SppBooks(SppMembers.Books books");
        beans.forEach((name, type) -> java.append(", ").append(type).append(' ').append(name));
        java.append(") {\n");
        for (var book : residentBooks.values())
            java.append("        ").append(book.field()).append(" = ").append(book.construction()).append(";\n");
        java.append("        for (var member : books.replayed()) {\n            switch (member.array()) {\n");
        for (var book : residentBooks.values())
            java.append("                case \"").append(book.links()).append("\" -> ")
                    .append(book.field()).append(".restore(member);\n");
        java.append("                default -> throw new IllegalStateException(\"SPP_BOOK_UNKNOWN: the intent log holds members of \"\n")
                .append("                        + member.array() + \", which is not a resident collection of this application\");\n");
        java.append("            }\n        }\n    }\n}\n");
        javaFile(basePackage, "SppBooks", java.toString());
    }

    boolean independentGroups(com.servpp.lang.models.SppDomain domain) {
        return externalQuantumStore(domain) && claimed.supportsIndependentGroups();
    }

    SpringProjectEmitter withSource(Path source) {
        this.source = source;
        return this;
    }

    Path source() {
        return source;
    }

    void useCustomQueries() {
        customQueries = true;
    }

    void useUpdateMerge() {
        updateMerge = true;
    }

    String sourceDoc(SppSourcePosition position, String fallback) throws IOException {
        if (source == null || position == null) return fallback;
        var lines = sourceLines.get(position.file());
        if (lines == null) {
            var file = source.resolve(position.file()).normalize();
            if (!file.startsWith(source) || !Files.isRegularFile(file)) return fallback;
            lines = Files.readAllLines(file);
            sourceLines.put(position.file(), lines);
        }
        int previous = position.line() - 2;
        while (previous >= 0 && lines.get(previous).isBlank()) previous--;
        if (previous < 0 || !lines.get(previous).stripTrailing().endsWith("*/")) return fallback;
        var text = new java.util.ArrayDeque<String>();
        for (int index = previous; index >= 0; index--) {
            String line = lines.get(index).strip().replaceFirst("\\*/$", "").strip();
            if (line.startsWith("/**")) {
                String first = line.substring(3).strip();
                if (!first.isEmpty()) text.addFirst(first);
                return text.stream().takeWhile(part -> !part.startsWith("@")).findFirst()
                        .map(part -> part.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))
                        .orElse(fallback);
            }
            if (!line.isEmpty() && !line.startsWith("*")) return fallback;
            String part = line.replaceFirst("^\\*", "").strip();
            if (!part.isEmpty()) text.addFirst(part);
        }
        return fallback;
    }

    @FunctionalInterface
    interface Lowering<E extends Exception> {
        void run() throws CompilationException, E;
    }

    <E extends Exception> void lower(String location, Lowering<E> lowering) throws CompilationException, E {
        try {
            lowering.run();
        } catch (CompilationException failure) {
            reportUnsupported(location, failure);
        }
    }

    boolean skipUnsupportedTest(String location, CompilationException failure) {
        if (!skipUnsupportedTests || !"SPRING_TARGET_UNSUPPORTED".equals(failure.code())) return false;
        skippedTests.add(location + ": " + failure.getMessage());
        return true;
    }

    void reportUnsupported(String location, CompilationException failure) throws CompilationException {
        if (diagnostics == null || !Set.of("SPRING_TARGET_UNSUPPORTED", "SPRING_TARGET_ENTERPRISE_REQUIRED")
                .contains(failure.code())) throw failure;
        diagnostics.accept(location + ": " + failure.getMessage());
    }

    // Collection mode exercises the real lowering paths but never publishes output.
    void emit(SppProject project, Path tests, Map<String, Object> report) throws IOException, CompilationException {
        referenceCycles = com.servpp.generator.openapi.OpenApiGenerator.referenceCycles(project.getSppDomainMap().values());
        var domains = new TreeMap<>(project.getSppDomainMap());
        resourcePaths.preferDeclared(domains.values());
        findUnitServices(tests);
        var datasources = new HashSet<List<String>>();
        for (var domain : domains.values()) {
            var rules = domain.getRuleBlock();
            applications.putAll(rules.getApplicationDeployments());
            rules.getLocalServiceBindings().forEach(binding -> localProviders.add(binding.getTarget()));
            for (var unit : domain.getMapsOfClass().values())
                if (unit instanceof SppService service)
                    service.getRoleHydrations().forEach(step -> localProviders.add(step.binding().getTarget()));
            rules.getAppRepositoryAdapters().forEach(adapter -> addDatasource(datasources, adapter.getConfiguration()));
            rules.getAppPhysicalBackends().forEach(backend -> addDatasource(datasources, backend.getConfiguration()));
            rules.getAppQuantumStoreAdapters().forEach(store -> addDatasource(datasources, store.getConfiguration()));
        }
        var enterpriseSettings = new java.util.ArrayList<String>();
        var quantumStoreAdapters = new java.util.TreeSet<String>();
        for (var domain : domains.values())
            for (var store : domain.getRuleBlock().getAppQuantumStoreAdapters())
                if (!Set.of("jdbcQuantum", "jdbc-quantum").contains(store.getAdapterName()))
                    quantumStoreAdapters.add(store.getAdapterName());
        if (datasources.size() > 1)
            enterpriseSettings.add("APP environment `" + environment + "` uses " + datasources.size()
                    + " JDBC datasources or schemas");
        if (applications.size() > 1)
            enterpriseSettings.add("APP environment `" + environment + "` deploys " + applications.size()
                    + " applications " + applications.keySet());
        for (String adapter : quantumStoreAdapters) enterpriseSettings.add("quantumStore adapter " + adapter);
        var extension = TargetEmitExtension.claiming("spring-mybatis", environment, enterpriseSettings);
        claimed = extension;
        lower("project", () -> {
            if (!enterpriseSettings.isEmpty() && extension == null)
                throw new CompilationException("SPRING_TARGET_ENTERPRISE_REQUIRED", String.join("; ", enterpriseSettings)
                        + ". spring-mybatis (Community) emits one process with one JDBC transaction manager."
                        + " Choose a LOCAL environment with --environment, for example develop,"
                        + " or install the S++ Enterprise distributed target.");
        });
        var order = new LinkedHashSet<String>();
        applications.values().stream().filter(members -> members.containsAll(domains.keySet())).findFirst().ifPresent(order::addAll);
        order.addAll(domains.keySet());
        startupOrder = List.copyOf(order);
        multiDomain = domains.size() > 1;
        qualifiesRoutes = multiDomain || domains.values().stream()
                .anyMatch(domain -> !domain.getRuleBlock().getApplicationDeployments().isEmpty());
        var schema = new StringBuilder();
        var physicalTables = new HashSet<String>();
        int scenarios = 0;
        for (var domain : domains.values())
            emitters.put(domain.getName(), new SpringDomainEmitter(this, domain, basePackage));
        // Resolve all player tables before lowering calls, including players declared after their consumers.
        for (var emitter : emitters.values()) {
            emitter.prepareTables(physicalTables);
            emitter.collectIdentifiers(sqlIdentifiers);
        }
        for (var domain : domains.values()) {
            var emitter = emitters.get(domain.getName());
            try {
                emitter.emit();
            } catch (CompilationException limitation) {
                throw new CompilationException(limitation.code(), domain.getName() + ": " + limitation.getMessage());
            }
            scenarios += emitter.scenarioCount();
        }
        // A later consumer may also journal a debit through an earlier provider's mapper.
        for (var emitter : emitters.values()) emitter.emitMappers(schema);
        if (scenarios == 0) throw unsupported("a project without a scenario");
        if (hasTransfers) {
            if (physicalTables.contains(JOURNAL)) throw unsupported("APP table name " + JOURNAL + " reserved for transfers");
            schema.append("""
                    CREATE TABLE "SPP_TRANSFER_JOURNAL" (
                        "ID" BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                        "SOURCE_ATTRIBUTE" VARCHAR NOT NULL,
                        "SOURCE_KEY" VARCHAR NOT NULL,
                        "DESTINATION_ATTRIBUTE" VARCHAR NOT NULL,
                        "DESTINATION_KEY" VARCHAR NOT NULL,
                        "AMOUNT" VARCHAR NOT NULL
                    );
                    """);
        }
        if (!requestPolicies.isEmpty()) {
            if (physicalTables.contains("\"SPP_REQUEST_OUTCOMES\""))
                throw unsupported("APP table SPP_REQUEST_OUTCOMES reserved for request coordination");
            schema.append("""
                    CREATE TABLE "SPP_REQUEST_OUTCOMES" (
                        request_key VARCHAR(64) PRIMARY KEY,
                        owner VARCHAR(36) NOT NULL,
                        fingerprint VARCHAR(64) NOT NULL,
                        response TEXT,
                        expires_at BIGINT
                    );
                    """);
            helper(basePackage, "RequestCoordinator");
        }
        if (!schema.isEmpty()) resource("schema.sql", schema.toString());
        emitResidentBooks();
        emitBusinessErrors();
        if (webCallContext) helper(basePackage, "WebCallContext");
        if (scenarioResponses) helper(basePackage, "ScenarioResponse");
        helper(basePackage, "RestProblems");
        helper(basePackage, "InfrastructureFailures");
        // Replies cut a reference cycle where it closes and a stored participant with one is refused; only where a
        // model can form such a cycle.
        if (referenceCycles()) helper(basePackage, "SppReferenceCycles");
        if (collectionSettlement) helper(basePackage, "SppCollectionSettlement");
        if (scalarSettlement) helper(basePackage, "SppScalarSettlement");
        if (sourceTransactions) {
            helper(basePackage, "SourceTransactions");
            domainUtility("SppTxRows", false);
        }
        if (jsonColumns) helper(basePackage, "JsonColumnHandler");
        if (invocationTrace) helper(basePackage, "InvocationTrace");
        if (scenarioTechnicalHooks) helper(basePackage, "ScenarioTechnicalHooks");
        if (readCache) helper(basePackage, "SppReadCache");
        if (invocationReadCache) helper(basePackage, "SppInvocationReadCache");
        if (!messageBundles.isEmpty()) helper(basePackage, "LocalizedReplies");
        emitMessages();
        report.put("domainCount", emitters.size());
        report.put("scenarioCount", scenarios);
        report.put("target", "spring-mybatis");
        if (providerFakes) testHelper(basePackage, "ProviderOverrides");
        if (hasTestServiceVariants()) {
            for (var emitter : emitters.values()) emitter.emitTestService();
            if (collectionSettlement) testHelper(basePackage, "SppCollectionSettlement");
            if (scalarSettlement) testHelper(basePackage, "SppScalarSettlement");
            if (sourceTransactions) {
                testHelper(basePackage, "SourceTransactions");
                domainUtility("SppTxRows", true);
            }
            if (invocationTrace) testHelper(basePackage, "InvocationTrace");
        }
        if (readCache) testHelper(basePackage, "SppCacheAudit");
        report.put("testCount", emitTests(tests, emitters));
        // The row helper depends on the query calls emitted across all domains and test services.
        if (domainUtilities.contains("SppTxRows")) helper(basePackage, "SppTxRows");
        if (testDomainUtilities.contains("SppTxRows")) testHelper(basePackage, "SppTxRows");
        if (updateMerge) helper(basePackage, "SppUpdateBoundary");
        if (!skippedTests.isEmpty()) report.put("skippedTests", skippedTests);
        if (!requestPolicies.isEmpty()) {
            var json = new com.fasterxml.jackson.databind.ObjectMapper();
            resource("spp-request-policies.json", json.writerWithDefaultPrettyPrinter().writeValueAsString(requestPolicies));
            report.put("coordinatedRequests", requestPolicies.keySet());
        }

        String artifactId = multiDomain ? basePackage.substring(basePackage.lastIndexOf('.') + 1) : domains.firstKey();
        String pom = """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <parent>
                        <groupId>org.springframework.boot</groupId>
                        <artifactId>spring-boot-starter-parent</artifactId>
                        <version>3.5.16</version>
                        <relativePath/>
                    </parent>
                    <groupId>%s</groupId>
                    <artifactId>%s</artifactId>
                    <version>1.0.0</version>
                    <properties>
                        <java.version>21</java.version>
                    </properties>
                    <dependencies>
                        <dependency>
                            <groupId>org.springframework.boot</groupId>
                            <artifactId>spring-boot-starter-web</artifactId>
                        </dependency>
                        <dependency>
                            <groupId>org.springdoc</groupId>
                            <artifactId>springdoc-openapi-starter-webmvc-ui</artifactId>
                            <version>2.8.17</version>
                        </dependency>
                        <dependency>
                            <groupId>org.mybatis.spring.boot</groupId>
                            <artifactId>mybatis-spring-boot-starter</artifactId>
                            <version>3.0.5</version>
                        </dependency>
                        <dependency>
                            <groupId>com.h2database</groupId>
                            <artifactId>h2</artifactId>
                            <scope>runtime</scope>
                        </dependency>
                        <dependency>
                            <groupId>org.postgresql</groupId>
                            <artifactId>postgresql</artifactId>
                            <scope>runtime</scope>
                        </dependency>
                        <dependency>
                            <groupId>org.springframework.boot</groupId>
                            <artifactId>spring-boot-test</artifactId>
                            <scope>test</scope>
                        </dependency>
                        <dependency>
                            <groupId>org.springframework.boot</groupId>
                            <artifactId>spring-boot-test-autoconfigure</artifactId>
                            <scope>test</scope>
                        </dependency>
                        <dependency>
                            <groupId>org.springframework</groupId>
                            <artifactId>spring-test</artifactId>
                            <scope>test</scope>
                        </dependency>
                        <dependency>
                            <groupId>org.junit.jupiter</groupId>
                            <artifactId>junit-jupiter</artifactId>
                            <scope>test</scope>
                        </dependency>
                    </dependencies>
                    <build>
                        <plugins>
                            <plugin>
                                <groupId>org.springframework.boot</groupId>
                                <artifactId>spring-boot-maven-plugin</artifactId>
                            </plugin>
                        </plugins>
                    </build>
                </project>
                """.formatted(groupId, artifactId);
        if (boundMembers || scenarioTechnicalHooks) pom = pom.replace("    </dependencies>", "        <dependency>\n"
                + "            <groupId>com.servpp</groupId>\n            <artifactId>calc-engine</artifactId>\n"
                + "            <version>" + Main.RELEASE_VERSION + "</version>\n        </dependency>\n    </dependencies>");
        if (readCache) pom = pom.replace("    </dependencies>", "        <dependency>\n            <groupId>com.github.ben-manes.caffeine</groupId>\n"
                + "            <artifactId>caffeine</artifactId>\n        </dependency>\n    </dependencies>");
        if (proceeding || orderKeys || scenarioTechnicalHooks) {
            // Extensions consume the baseline POM before applying their own Java version.
            if ((!orderKeys && !scenarioTechnicalHooks) || extension == null || diagnostics != null)
                pom = pom.replace("<java.version>21", "<java.version>25");
            pom = pom.replace("    </dependencies>", """
                            <dependency>
                                <groupId>com.servpp</groupId>
                                <artifactId>appframe</artifactId>
                                <version>%s</version>
                                <exclusions><exclusion><groupId>*</groupId><artifactId>*</artifactId></exclusion></exclusions>
                            </dependency>
                        </dependencies>""".formatted(Main.RELEASE_VERSION).indent(4).stripTrailing());
        }
        write("pom.xml", pom);
        javaFile(basePackage, "Application", """
                import org.springframework.boot.SpringApplication;
                import org.springframework.boot.autoconfigure.SpringBootApplication;

                @SpringBootApplication%s
                public class Application {
                    public static void main(String[] args) {
                        SpringApplication.run(Application.class, args);
                    }
                %s}
                """.formatted(multiDomain
                        ? "(nameGenerator = org.springframework.context.annotation.FullyQualifiedAnnotationBeanNameGenerator.class)"
                        : "", indexUpgradeCheck()));
        resource("application.properties", """
                spring.datasource.generate-unique-name=true
                spring.sql.init.mode=embedded
                spring.jackson.deserialization.fail-on-unknown-properties=true
                spring.jackson.deserialization.use-big-decimal-for-floats=true
                spring.jackson.generator.write-bigdecimal-as-plain=true
                spring.jackson.datatype.json-node.strip-trailing-big-decimal-zeroes=false
                spring.messages.fallback-to-system-locale=false
                # Use DataSourceTransactionManager so a JDBC commit exception reports STATUS_UNKNOWN.
                spring.dao.exceptiontranslation.enabled=false
                mybatis.mapper-locations=classpath*:mappers/**/*.xml
                spp.web.envelope-enabled=false
                spring.mvc.problemdetails.enabled=true
                """ + (customQueries ? """
                mybatis.configuration.map-underscore-to-camel-case=true
                mybatis.configuration.return-instance-for-empty-row=true
                mybatis.configuration.jdbc-type-for-null=NULL
                """ : ""));
        write("README.md", """
                # %s

                Open the Maven project in IntelliJ with Java 21 or later.
                Run `mvn verify` and launch it with `mvn spring-boot:run`.
                Open `/swagger-ui.html` to try the REST API or download the definition from `/v3/api-docs`.
                Enable `spp.web.envelope-enabled=true` for legacy scenario envelope clients.
                The default database is in-memory H2 and its contents expire when the application stops.
                To use PostgreSQL 16, configure SPRING_DATASOURCE_URL, SPRING_DATASOURCE_USERNAME,
                and SPRING_DATASOURCE_PASSWORD. Apply schema.sql on a fresh database or set
                SPRING_SQL_INIT_MODE=always on its first launch. For .spptest cases run against
                PostgreSQL, use a fresh schema or database for each case.

                The application runs in one process with one relational database and one JDBC
                transaction manager. Each supported transfer commits both balance movements and
                its journal entry in the same JDBC transaction.
                Distributed transaction modes (AT, XA, TCC and Saga), QService and the central quantum
                store are unavailable in this project. Each balance is an ordinary relational column.

                %sThis project is emitted by the experimental spring-mybatis compiler target.
                """.formatted(artifactId, requestPolicies.isEmpty() ? "" : """
                Coordinated HTTP scenarios are listed in `spp-request-policies.json`.
                Supply `X-SPP-Request-Serial` to retry a request with the same browser identity.
                Browser ingress generates a serial when the header is missing or blank.
                Authenticated service ingress requires a nonblank serial before dispatch.
                A recorded outcome is returned with `replayed: true`, including its original participants
                and result. A serial reused with different input returns `REQUEST_ID_REUSED`.
                APP duplicate keys and facts also allow repeated submissions within their configured window.
                Claims and replies are stored in `SPP_REQUEST_OUTCOMES`. A claim with an uncertain
                outcome returns `REQUEST_RECOVERY_REQUIRED` until reconciled. Pending claims are
                retained even after the completed reply retention period. Local service calls retain their
                source transaction boundaries.

                """));
        if (extension != null && diagnostics == null) {
            var schemaFile = output.resolve("src/main/resources/schema.sql");
            String ddl = Files.exists(schemaFile) ? Files.readString(schemaFile) : "";
            int tablesEnd = manifestTables.stream().mapToInt(table -> ddl.indexOf(table.ddl()) + table.ddl().length())
                    .max().orElse(0);
            var manifest = new TargetEmitExtension.Manifest(List.copyOf(manifestTables), Map.copyOf(applications),
                    List.copyOf(enterpriseSettings), ddl.substring(Math.max(0, tablesEnd)));
            try {
                extension.emit(new TargetEmitExtension.Context("spring-mybatis", environment, project, output,
                        basePackage, groupId, manifest, report));
            } catch (CompilationException | IOException failure) {
                throw failure;
            } catch (Exception failure) {
                throw new CompilationException("TARGET_EXTENSION_FAILED", extension.name() + ": " + failure);
            }
            if (orderKeys || scenarioTechnicalHooks) {
                var file = output.resolve("pom.xml");
                String extended = Files.readString(file);
                if (extended.contains("<java.version>21</java.version>"))
                    Files.writeString(file, extended.replace("<java.version>21", "<java.version>25"));
            }
            report.put("extension", extension.name());
        }
    }

    private static void addDatasource(HashSet<List<String>> datasources, Map<String, String> configuration) {
        String url = configuration.get("datasourceUrl");
        if (url != null && !url.isBlank())
            datasources.add(List.of(url, configuration.getOrDefault("schema", "")));
    }

    boolean applicationContains(String application, String domain) {
        return applications.getOrDefault(application, List.of()).contains(domain);
    }

    boolean isLocalProvider(String domain, String service) {
        return localProviders.contains(domain + "." + service);
    }

    boolean sharesApplication(String caller, String provider) {
        return applications.values().stream().anyMatch(domains -> domains.contains(caller) && domains.contains(provider));
    }

    void useReplyMessages(SppDomain domain) {
        var rules = domain.getRuleBlock();
        String prefix = "reply." + domain.getName() + ".";
        var defaults = messageBundles.computeIfAbsent("", ignored -> new TreeMap<>());
        rules.getReplyFormats().defaults(domain).forEach((key, value) -> defaults.put(prefix + key, value));
        rules.getConstantTranslations().forEach((tag, values) -> {
            if (tag.equals(rules.getDefaultLocale())) return;
            var bundle = messageBundles.computeIfAbsent(Locale.forLanguageTag(tag).toString(), ignored -> new TreeMap<>());
            values.forEach((key, value) -> bundle.put(prefix + key, ReplyFormats.text(value)));
        });
        rules.getReplyFormats().presentation().forEach((tag, settings) -> {
            var bundle = messageBundles.computeIfAbsent(Locale.forLanguageTag(tag).toString(), ignored -> new TreeMap<>());
            settings.forEach((kind, pattern) -> bundle.put(prefix + "presentation." + kind, pattern));
        });
    }

    int startupOrder(String domain, int index) {
        int order = index;
        for (String preceding : startupOrder) {
            if (preceding.equals(domain)) return order;
            order += emitters.get(preceding).startupCount();
        }
        return order;
    }

    private void findUnitServices(Path tests) throws IOException, CompilationException {
        try (var files = Files.walk(tests)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".spptest")).sorted().toList()) {
                var suite = SppTestCompiler.parse(file.getFileName().toString(), Files.readString(file));
                String domain = suite.ID(0).getText();
                providerFakes |= suite.fixture().stream().flatMap(fixture -> fixture.statement().stream())
                        .anyMatch(com.servpp.lang.antlr.SppTestParser.FakeContext.class::isInstance);
                for (var test : suite.test()) {
                    providerFakes |= test.statement().stream()
                            .anyMatch(com.servpp.lang.antlr.SppTestParser.FakeContext.class::isInstance);
                    if (!test.getStart().getText().equals("unit")) continue;
                    String name = test.qualified().getText();
                    unitServices.add(name.contains(".") ? name : domain + "." + name);
                }
            }
        }
    }

    void requestPolicy(SppDomain domain, SppService service) {
        var scope = service.getScopeItem();
        var policy = new LinkedHashMap<String, Object>();
        policy.put("mode", "LOCAL_JDBC");
        policy.put("keys", scope.getIdempotencyKeyPaths());
        policy.put("facts", scope.getIdempotencyFactsPaths());
        policy.put("duplicateWindow", scope.getDuplicateWindow());
        policy.put("defaults", new TreeMap<>(domain.getRuleBlock().getRequestPolicies()));
        requestPolicies.put(domain.getName() + "." + service.getFuncName(), policy);
    }

    boolean hasTestServiceVariants() {
        return providerFakes || !unitServices.isEmpty();
    }

    String testServiceImports() {
        return emitters.values().stream().flatMap(SpringDomainEmitter::testServiceImports)
                .collect(java.util.stream.Collectors.joining(", "));
    }

    boolean hasProviderFakes() {
        return providerFakes;
    }

    Set<String> sqlIdentifiers() {
        return sqlIdentifiers;
    }

    SpringDomainEmitter providerDomain(String name) {
        return emitters.get(name);
    }

    SpringDomainEmitter.Table fixtureTable(String name) {
        var tables = emitters.values().stream().map(domain -> domain.fixtureTable(name)).filter(java.util.Objects::nonNull).toList();
        return tables.size() == 1 ? tables.getFirst() : null;
    }

    void emitTestFakes() throws IOException {
        String file = "src/test/java/" + basePackage.replace('.', '/') + "/ProviderFakes.java";
        if (diagnostics != null || Files.exists(output.resolve(file))) return;
        try (var template = SpringProjectEmitter.class.getResourceAsStream("/spring-mybatis/ProviderFakes.java")) {
            if (template == null) throw new IOException("Missing Spring target test template ProviderFakes");
            write(file, "package " + basePackage + ";\n\n"
                    + new String(template.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    boolean isUnitService(String domain, String name) {
        return unitServices.contains(domain + "." + name);
    }

    private int emitTests(Path tests, Map<String, SpringDomainEmitter> emitters) throws IOException, CompilationException {
        try (var files = Files.walk(tests)) {
            int count = 0;
            int index = 0;
            for (var file : files.filter(path -> path.toString().endsWith(".spptest")).sorted().toList()) {
                String name = file.getFileName().toString();
                String source = Files.readString(file);
                com.servpp.lang.antlr.SppTestParser.SuiteContext suite;
                try {
                    SppTestCompiler.compile(name, source);
                    suite = SppTestCompiler.parse(name, source);
                } catch (IllegalArgumentException invalid) {
                    throw new CompilationException("INVALID_SPPTEST", invalid.getMessage());
                }
                var emitter = emitters.get(suite.ID(0).getText());
                if (emitter == null) throw unsupported("external test domain in " + name);
                count += emitter.emitTest(file, suite, ++index);
            }
            return count;
        }
    }

    String basePackage() {
        return basePackage;
    }

    boolean qualifiesRoutes() {
        return qualifiesRoutes;
    }

    boolean isMultiDomain() {
        return multiDomain;
    }

    void useScalarSettlement() {
        scalarSettlement = true;
    }

    void useCollectionSettlement() {
        collectionSettlement = true;
    }

    void useTransferJournal() {
        hasTransfers = true;
    }

    boolean hasTransfers() {
        return hasTransfers;
    }

    void useWebCallContext() {
        webCallContext = true;
    }

    void useSourceTransactions() {
        sourceTransactions = true;
    }

    void addStorageIdentity(String model) {
        storageIdentities.add(model);
    }

    void useJsonColumns() {
        jsonColumns = true;
    }

    /** A table names {@code readCache: caffeine}: the project carries the cache helper and the Caffeine dependency. */
    void useReadCache() {
        readCache = true;
    }

    void useInvocationReadCache() {
        invocationReadCache = true;
    }

    boolean usesInvocationReadCache() {
        return invocationReadCache;
    }

    boolean usesReadCache() {
        return readCache;
    }

    void useInvocationTrace() {
        invocationTrace = true;
        useWebCallContext();
    }

    void useScenarioTechnicalHooks() {
        scenarioTechnicalHooks = true;
        useWebCallContext();
    }

    void useFrameTrace() {
        frameTrace = true;
        useInvocationTrace();
    }

    String mapperDirectory(String domain) {
        return multiDomain ? "mappers/" + domain + "/" : "mappers/";
    }

    private void emitBusinessErrors() throws IOException {
        javaFile(basePackage, "BusinessException", """
                public class BusinessException extends RuntimeException {
                    private String serviceName = "";
                    private String resourceName = "";
                    private String phase = "EXECUTION";
                    private String attribute;
                    private String actualValue;
                    private String minimum;
                    private String maximum;
                    private String reason;
                    private final boolean includeParticipants;
                    private boolean checkRejection;
                    private boolean boundRejection;
                    private Object participants;
                    private Object result = java.util.Collections.singletonMap("technicalStatus", null);

                    public BusinessException(String code) {
                        this(code, true);
                    }

                    private BusinessException(String code, boolean includeParticipants) {
                        super(code);
                        this.includeParticipants = includeParticipants;
                    }

                    public static BusinessException textFailure(String code, String reason) {
                        var rejection = new BusinessException(code);
                        rejection.reason = reason;
                        return rejection;
                    }

                    public static BusinessException checkRejection(String code) {
                        var rejection = new BusinessException(code);
                        rejection.checkRejection = true;
                        return rejection;
                    }

                    public boolean isCheckRejection() {
                        return checkRejection;
                    }

                    /** A quantum transfer's bound check refused the move (never an explicit reject naming the code). */
                    public static BusinessException boundRejected() {
                        var rejection = new BusinessException("QUANTUM_BOUND_REJECTED");
                        rejection.boundRejection = true;
                        return rejection;
                    }

                    public boolean isBoundRejection() {
                        return boundRejection;
                    }

                    public static boolean checkPassed(Runnable check) {
                        try {
                            check.run();
                            return true;
                        } catch (BusinessException rejected) {
                            if (!rejected.isCheckRejection()) throw rejected;
                            return false;
                        }
                    }

                    public static BusinessException executionFailure(String detail) {
                        return new BusinessException(detail, false);
                    }

                    public static BusinessException quantumBound(String attribute, java.math.BigDecimal value,
                            java.math.BigDecimal minimum, java.math.BigDecimal maximum) {
                        var error = boundRejected();
                        error.attribute = attribute;
                        error.actualValue = number(value);
                        error.minimum = number(minimum);
                        error.maximum = number(maximum);
                        error.phase = "QUANTUM_SETTLEMENT";
                        error.reason = "Proposed value " + error.actualValue + " is outside ["
                                + java.util.Objects.toString(error.minimum, "unbounded") + ", "
                                + java.util.Objects.toString(error.maximum, "unbounded") + "] for " + attribute;
                        return error;
                    }

                    private static String number(java.math.BigDecimal value) {
                        return value == null ? null : value.stripTrailingZeros().toPlainString();
                    }

                    public static void runAtStep(String step, String resource, Runnable action) {
                        try {
                            action.run();
                        } catch (BusinessException rejected) {
                            throw rejected.atStep(step, resource);
                        }
                    }

                    public BusinessException atStep(String service, String resource) {
                        if (serviceName.isEmpty()) {
                            serviceName = service;
                            resourceName = resource;
                        }
                        return this;
                    }

                    public record Failure(String code, String reason, String serviceName, String resourceName,
                                          String phase, String attribute, String actualValue, String minimum,
                                          String maximum, String[] causes, String[] suppressedCodes) { }

                    /** A local rollback cannot settle a nested transaction whose completion failed. */
                    public static boolean uncertainOutcome(Throwable failure) {
                        var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
                        for (var at = failure; at != null && seen.add(at); at = at.getCause())
                            if (at instanceof org.springframework.transaction.TransactionSystemException) return true;
                        return false;
                    }

                    public static Failure failureOf(Throwable failure) {
                        var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
                        seen.add(failure);
                        var causes = new java.util.ArrayList<String>();
                        for (var cause = failure.getCause(); cause != null && seen.add(cause); cause = cause.getCause())
                            causes.add(message(cause));
                        var suppressed = java.util.Arrays.stream(failure.getSuppressed())
                                .map(BusinessException::message).toArray(String[]::new);
                        String code = message(failure);
                        if (!(failure instanceof BusinessException business))
                            return new Failure(code, code, "", "", "TRANSACTION", null, null, null, null,
                                    causes.toArray(String[]::new), suppressed);
                        return new Failure(code, java.util.Objects.toString(business.reason, code), business.serviceName,
                                business.resourceName, business.phase, business.attribute, business.actualValue,
                                business.minimum, business.maximum, causes.toArray(String[]::new), suppressed);
                    }

                    private static String message(Throwable failure) {
                        var code = failure.getMessage();
                        return code == null || code.isBlank() ? "TRANSACTION_FAILED" : code;
                    }

                    public Object getParticipants() {
                        return participants;
                    }

                    public boolean isBusinessRejection() {
                        return includeParticipants;
                    }

                    public BusinessException withParticipants(Object participants) {
                        if (includeParticipants) this.participants = participants;
                        return this;
                    }

                    public Object getResult() {
                        return result;
                    }

                    public BusinessException withResult(Object result) {
                        this.result = result;
                        return this;
                    }
                }
                """);
        javaFile(basePackage, "BusinessErrorAdvice", """
                import java.util.LinkedHashMap;
                import java.util.Map;

                import org.springframework.context.MessageSource;
                import org.springframework.context.i18n.LocaleContextHolder;
                import org.springframework.http.ResponseEntity;
                import org.springframework.web.bind.annotation.ExceptionHandler;
                import org.springframework.web.bind.annotation.RestControllerAdvice;

                @RestControllerAdvice
                public class BusinessErrorAdvice {
                    private final MessageSource messages;

                    public BusinessErrorAdvice(MessageSource messages) {
                        this.messages = messages;
                    }

                    @ExceptionHandler(BusinessException.class)
                    public ResponseEntity<Map<String, Object>> businessError(BusinessException failure) {
                        String code = failure.getMessage();
                        if (failure.getParticipants() == null)
                            return ResponseEntity.badRequest().body(Map.of("error", code));
                        String message = messages.getMessage(code, null, code, LocaleContextHolder.getLocale());
                        Map<String, Object> response = new LinkedHashMap<>();
                        response.put("participants", failure.getParticipants());
                        response.put("result", failure.getResult());
                        response.put("replayed", false);
                        response.put("error", code);
                        if (!message.equals(code)) response.put("message", message);
                        return ResponseEntity.badRequest().body(response);
                    }
                }
                """);
    }

    private void emitMessages() throws IOException {
        messageBundles.computeIfAbsent("", ignored -> new TreeMap<>())
                .put("QUANTUM_AMOUNT_ARITHMETIC", "QUANTUM_AMOUNT_ARITHMETIC");
        for (var entry : messageBundles.entrySet()) {
            var content = new StringBuilder();
            entry.getValue().forEach((key, value) -> content.append(key).append('=')
                    .append(value.replace("\\", "\\\\").replace("\r", "\\r").replace("\n", "\\n")
                            .replace("\t", "\\t").replace(" ", "\\ ")).append('\n'));
            String variant = entry.getKey().isEmpty() ? "" : "_" + entry.getKey();
            resource("messages" + variant + ".properties", content.toString());
        }
    }



    void useScenarioResponses() {
        scenarioResponses = true;
    }

    void domainUtility(String name, boolean test) throws IOException {
        if ("UnitOfWork".equals(name)) {
            domainUtility("SppParticipants", test);
            domainUtility("SppTxRows", test);
        }
        if ("SppCollections".equals(name)) domainUtility("SppParticipants", test);
        var utilities = test ? testDomainUtilities : domainUtilities;
        if (!utilities.add(name) || "SppTxRows".equals(name)) return;
        if (test) testHelper(basePackage, name);
        else helper(basePackage, name);
    }

    void helper(String pkg, String name) throws IOException {
        javaFile(pkg, name, helperBody(pkg, name));
    }

    void testHelper(String pkg, String name) throws IOException {
        if (diagnostics == null && !Files.exists(output.resolve(javaPath("main", pkg, name))))
            testJavaFile(pkg, name, helperBody(pkg, name));
    }

    private boolean referenceCycles;

    /** Whether a model of the project lies on a reference cycle of its participant facts (see SppClass.onReferenceCycle). */
    boolean referenceCycles() {
        return referenceCycles;
    }

    private String helperBody(String pkg, String name) throws IOException {
        try (var template = SpringProjectEmitter.class.getResourceAsStream("/spring-mybatis/" + name + ".java")) {
            if (template == null) throw new IOException("Missing Spring target template " + name);
            String body = new String(template.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            if ("SppReadCache".equals(name) && domainUtilities.contains("SppQuantumReadCache"))
                body = body.replace("A table that holds quantum facts is never cached.",
                        "Quantum-owning rows store only ordinary columns here.");
            if ("SourceTransactions".equals(name) && invocationReadCache)
                body = body.replaceAll("(?m)^( +)block\\.run\\(\\);$",
                        "$1SppInvocationReadCache.trackTransaction();\n$1block.run();");
            if ("InfrastructureFailures".equals(name) && referenceCycles()) {
                // Let the existing advice handle a stored cycle, including one wrapped by MyBatis.
                body = body.replace("            String code = rejectionCode(failure);",
                        "            if (org.springframework.core.NestedExceptionUtils.getMostSpecificCause(failure) instanceof SppReferenceCycles.Refused) return null;\n"
                        + "            String code = rejectionCode(failure);");
            }
            if ("JsonColumnHandler".equals(name) && referenceCycles()) {
                // A stored participant is a tree: one that refers back to itself is refused inside the transaction.
                body = body.replace("            statement.setString(index, JSON.writeValueAsString(value));",
                        "            SppReferenceCycles.requireAcyclic(value);\n            statement.setString(index, JSON.writeValueAsString(value));");
            }
            if ("JsonColumnHandler".equals(name)) {
                String registrations = storageIdentities.stream()
                        .map(model -> "        json.addMixIn(" + model + ".class, StorageIdentity.class);")
                        .collect(java.util.stream.Collectors.joining("\n"));
                if (domainUtilities.contains("SppDateTimes"))
                    // a DateTime in stored facts (a DateTime[] field, an element of a participant array): canonical text
                    registrations += (registrations.isEmpty() ? "" : "\n")
                            + "        json.registerModule(new com.fasterxml.jackson.databind.module.SimpleModule(\"SppDateTime\")\n"
                            + "                .addSerializer(java.time.Instant.class, new SppDateTimes.Writer())\n"
                            + "                .addDeserializer(java.time.Instant.class, new SppDateTimes.Reader()));";
                body = body.replace("        // SPP_STORAGE_MIXINS", registrations);
            }
            if ("SppTxRows".equals(name)) {
                body = updateMergeSection(body, "    ", "SPP_UPDATE_MERGE", updateMerge ? null : "");
                // A mapper statement can flush the locked image between loading the two transfer endpoints.
                body = updateMergeSection(body, "        ", "SPP_UPDATE_MERGE_MOVE",
                        updateMerge ? "        if (entry == null) throw BusinessException.executionFailure(\"PERSISTENCE_NOT_FOUND\");\n" : null);
                body = updateMergeSection(body, "            ", "SPP_UPDATE_MERGE_COMMIT",
                        updateMerge ? "            flushUpdates();\n" : null);
            }
            if (scenarioTechnicalHooks && "SourceTransactions".equals(name)) {
                body = body.replace("    @Transactional\n    public void required", """
                        @Transactional(readOnly = true)
                        public <T> T readOnly(java.util.function.Supplier<T> block) {
                            return block.get();
                        }

                        @Transactional
                        public void required""".indent(4).stripTrailing());
            }
            if (frameTrace && "InvocationTrace".equals(name)) {
                body = body.replace("    public Observation begin", """
                        public static com.servpp.service.technical.TechnicalService technicalHook(String logger) {
                            return event -> {
                                String phase = event.phase().name().toLowerCase(java.util.Locale.ROOT);
                                var header = event.header();
                                var web = header.mode() == com.servpp.service.runtime.InvocationContext.Mode.LOCAL ? null
                                        : new WebCallContext(header.callerId(), header.requestSerialNumber(), header.origin().name());
                                var observation = new Observation(event.serviceName(), event.kind().name(), List.of(new Hook(phase, logger)),
                                        web, System.nanoTime() - event.elapsedNanos());
                                String result = event.phase() == com.servpp.service.technical.TechnicalInvocation.Phase.AFTER
                                        ? (event.businessResult().passed() ? "OK" : event.businessResult().code()) : "";
                                observation.log(phase, result, event.failure());
                            };
                        }

                        public Observation begin""".indent(4).stripTrailing());
            }
            return body;
        }
    }

    private static String updateMergeSection(String body, String indent, String section, String replacement) {
        String start = indent + "// " + section + "_BEGIN\n";
        String end = indent + "// " + section + "_END\n";
        int from = body.indexOf(start);
        int to = body.indexOf(end, from);
        String content = replacement == null ? body.substring(from + start.length(), to) : replacement;
        return body.substring(0, from) + content + body.substring(to + end.length());
    }

    void javaFile(String pkg, String name, String body) throws IOException {
        write(javaPath("main", pkg, name), "package " + pkg + ";\n\n" + body);
    }

    boolean hasTestJavaFile(String pkg, String name) {
        return diagnostics == null && Files.exists(output.resolve(javaPath("test", pkg, name)));
    }

    void testJavaFile(String pkg, String name, String body) throws IOException {
        write(javaPath("test", pkg, name), "package " + pkg + ";\n\n" + body);
    }

    private static String javaPath(String sourceSet, String pkg, String name) {
        return "src/" + sourceSet + "/java/" + pkg.replace('.', '/') + "/" + name + ".java";
    }

    void resource(String relative, String content) throws IOException {
        write("src/main/resources/" + relative, content);
    }

    void write(String relative, String content) throws IOException {
        if (diagnostics != null) return;
        Path file = output.resolve(relative);
        Files.createDirectories(file.getParent());
        if (relative.endsWith(".java")) content = SpringJava.format(relative, content);
        Files.writeString(file, content, java.nio.file.StandardOpenOption.CREATE_NEW);
    }

    static CompilationException unsupported(String construct) {
        return new CompilationException("SPRING_TARGET_UNSUPPORTED", "spring-mybatis does not support " + construct + ".");
    }
}
