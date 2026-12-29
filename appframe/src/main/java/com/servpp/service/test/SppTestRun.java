package com.servpp.service.test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servpp.service.Service;
import com.servpp.service.trace.ExecutionTrace;
import com.servpp.service.trace.SppTrace;
import com.servpp.service.trace.SppFailure;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import com.servpp.service.repository.JdbcObjectRepository;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.runtime.CrossDomainHook;
import com.servpp.service.runtime.GeneratedServiceEntry;
import com.servpp.service.runtime.GeneratedServiceKind;
import com.servpp.service.runtime.ParticipantIdentity;
import com.servpp.service.runtime.ScopeMetadataProvider;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.QuantumAttributeValue;
import com.servpp.service.transaction.QuantumEntanglementBoundary;
import com.servpp.service.transaction.QuantumJournalEntry;
import com.servpp.service.transaction.TransactionMode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * One running S++ test. The lowered JUnit method drives it statement by statement; every statement is tagged with its
 * .spptest line through {@link #at(int)} so a failure reports S++ source positions, expected and actual values.
 * Quantum conservation is asserted automatically after every request and when the test ends (E4).
 */
public final class SppTestRun implements AutoCloseable {
    private final SppTestApp app;
    private final String file;
    private final String testName;
    private final boolean unit;
    private final String unitService;
    private int line;
    private final Map<String, Map<String, Object>> fakes = new LinkedHashMap<>();
    private boolean journey;
    private final Set<String> seenJournal = new HashSet<>();
    private boolean requested;
    private Set<String> baselineJournal = Set.of();
    private boolean closed;

    // outcome of the most recent request / unit execution
    private int lastRequestLine;
    private boolean lastAccepted;
    private String lastCode = "";
    private Throwable lastFailure;
    private Class<?> lastRequestType;
    private SppTrace lastTrace;
    private Path lastTracePath;
    private SppFailure lastSppFailure;
    private final List<Path> requestTraces = new ArrayList<>();
    private SppTestTraceBaseline traceBaseline;
    private JsonNode reply;
    private final Map<String, JsonNode> namedReplies = new HashMap<>();
    private String locale;

    public void locale(String locale) { this.locale = locale; }
    private List<QuantumJournalEntry> lastJournal = List.of();
    /** A participant given as an object (merged field by field) or as an array of objects (a collection participant). */
    private final Map<String, Object> unitParticipants = new LinkedHashMap<>();
    private boolean unitExecuted;

    private SppTestRun(SppTestApp app, String file, String testName, boolean unit, String unitService) {
        this.app = app;
        this.file = file;
        this.testName = testName;
        this.unit = unit;
        this.unitService = unitService;
        traceCase(testName, 0);
        CrossDomainHook.install(new Faker());
        SppCoverage.begin();
    }

    public static SppTestRun functional(String file, String testName, String domain, String application, String urlProperty) {
        return open(file, testName, domain, application, urlProperty, null, 1);
    }

    public static SppTestRun functional(String file, String testName, String domain, String application,
                                        String urlProperty, int line) {
        return open(file, testName, domain, application, urlProperty, null, line);
    }

    public static SppTestRun unit(String file, String testName, String domain, String application, String urlProperty,
                                  String atomicService) {
        return open(file, testName, domain, application, urlProperty, atomicService, 1);
    }

    public static SppTestRun unit(String file, String testName, String domain, String application, String urlProperty,
                                  String atomicService, int line) {
        return open(file, testName, domain, application, urlProperty, atomicService, line);
    }

    private static SppTestRun open(String file, String testName, String domain, String application,
                                   String urlProperty, String atomicService, int line) {
        try {
            return new SppTestRun(SppTestApp.start(domain, application, urlProperty), file, testName,
                    atomicService != null, atomicService).at(line);
        } catch (RuntimeException failure) {
            throw new SppTestFailure(file, line, testName + ": application startup failed: " + rootMessage(failure), failure);
        }
    }

    public SppTestRun at(int sourceLine) { this.line = sourceLine; return this; }

    /** Stable baseline identity for a generated data row. */
    public void traceCase(String name, int row) {
        traceBaseline = new SppTestTraceBaseline(traceDirectory(), app.mapper,
                app.domain, file, unit ? "unit" : "functional", name, Integer.toString(row));
    }

    private static Path traceDirectory() {
        return Path.of(System.getProperty("spp.test.trace.directory", "target/spp-traces"));
    }

    private SppTestFailure fail(String statement, String expected, String actual) {
        return new SppTestFailure(file, line, testName + ": " + statement, expected, actual, traceReport());
    }

    // ------------------------------------------------------------------ data builders for the lowered code
    public static Map<String, Object> obj(Object... keyValues) {
        var map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < keyValues.length; i += 2) map.put((String) keyValues[i], keyValues[i + 1]);
        return map;
    }

    public static List<Object> list(Object... values) { return new ArrayList<>(java.util.Arrays.asList(values)); }

    // ------------------------------------------------------------------ given / fake
    /** Seed a stored entity through the same repository write rule the generated insert service uses. */
    public void given(String entity, String key, Map<String, Object> values) {
        if (unit) throw fail("given " + entity + " <key> is a stored fixture; a unit test only sets participant fields "
                + "(use: given <participant> { ... })", null, null);
        var found = findInsertRule(entity);
        if (found == null)
            throw fail("No generated insert rule for " + entity, "an APP-mapped stored type", entity);
        Map<String, Object> facts = new LinkedHashMap<>(values);
        if (key != null && !found.keys().isEmpty() && found.keys().size() == 1) {
            String path = found.keys().get(0);
            if (!path.startsWith("@")) {
                Map<String, Object> fields = facts;
                String[] parts = path.split("\\.");
                for (int index = 0; index < parts.length - 1; index++) {
                    Object field = fields.get(parts[index]);
                    Map<String, Object> nested = new LinkedHashMap<>();
                    if (field instanceof Map<?, ?> object) object.forEach((name, item) -> nested.put(String.valueOf(name), item));
                    else if (field != null) throw fail("Invalid fixture key path " + path, "an object at " + parts[index], display(field));
                    fields.put(parts[index], nested);
                    fields = nested;
                }
                String leaf = parts[parts.length - 1];
                Object existing = fields.get(leaf);
                if (existing != null && !key.equals(String.valueOf(existing)))
                    throw fail("Fixture key does not match " + path, key, display(existing));
                fields.putIfAbsent(leaf, key);
            }
        }
        Object value;
        try { value = app.mapper.convertValue(facts, found.model()); }
        catch (IllegalArgumentException bad) {
            throw fail("given " + entity + ": unknown or mistyped field", "fields of " + found.model().getSimpleName(), rootMessage(bad));
        }
        var repository = app.repository();
        try {
            GeneratedServiceEntry.inTestScenario(() -> {
                try {
                    return com.servpp.service.jdbc.JdbcTransactionScope.execute(
                            ((JdbcObjectRepository) repository).getStore().getDataSource(), connection -> {
                                DeclaredTransactionContext.execute(TransactionMode.AT, () ->
                                        com.servpp.service.runtime.DatabaseInitializationContext.execute(() ->
                                                com.servpp.service.runtime.TestFixtureContext.execute(() ->
                                                        found.write().accept(repository, value))));
                                return null;
                            });
                } catch (java.sql.SQLException failure) { throw new IllegalStateException(failure); }
            });
        } catch (RuntimeException failure) {
            throw new SppTestFailure(file, line, "given " + entity + " could not be stored: " + rootMessage(failure), failure);
        }
    }

    /** The generated seed write of {@code entity}: an insert rule of argument 0 without projection or version. */
    private com.servpp.service.repository.RepositoryWrites.Seed findInsertRule(String entity) {
        for (Service registered : app.application.services().values()) {
            if (!(registered instanceof com.servpp.service.repository.RepositoryWrites.SeedProvider provider)) continue;
            for (var seed : provider.repositorySeeds()) if (seed.type().equalsIgnoreCase(entity)) return seed;
        }
        return null;
    }

    /** {@code fake domain.service returns {...}}: serves calls into another domain (E5). */
    public void fake(String qualifiedService, Map<String, Object> returns) {
        if (!qualifiedService.contains(".") || !app.sourceServices.contains(qualifiedService))
            throw fail("fake " + qualifiedService + ": no such service", "an existing <domain>.<service>", "unknown");
        if (qualifiedService.startsWith(app.domain + "."))
            throw fail("fake " + qualifiedService + " is in the domain under test", "a service of another domain",
                    "same domain " + app.domain + "; only cross-domain calls are faked");
        fakes.put(qualifiedService, returns);
    }

    private final class Faker implements CrossDomainHook.Handler {
        @Override public boolean intercepts(String qualifiedService) {
            // In a journey the other deployed domains run for real; a fake still wins for the service it names.
            return !qualifiedService.startsWith(app.domain + ".") && (!journey || fakes.containsKey(qualifiedService));
        }

        @Override public void call(String qualifiedService, Object[] participants, boolean query,
                                   java.lang.reflect.Type[] parameterTypes, List<String> names) {
            var returns = fakes.get(qualifiedService);
            if (returns == null) throw new SppTestFailure(file, lastRequestLine > 0 ? lastRequestLine : line,
                    "unfaked cross-domain call " + qualifiedService + " from domain " + app.domain,
                    "a `fake " + qualifiedService + " returns { ... }` in this test",
                    "the scenario called " + qualifiedService + " (functional tests run one domain; "
                            + "add the fake, or move this test to an integration test)");
            var used = new HashSet<String>();
            for (int index = 0; index < participants.length; index++) {
                Object participant = participants[index];
                String name = index < names.size() ? names.get(index) : "";
                if (participant instanceof Collection<?>) {
                    String key = returns.containsKey(name) ? name : "rows";
                    if (returns.containsKey(key)) {
                        fillRows(qualifiedService, returns.get(key), participant,
                                parameterTypes[index]);
                        used.add(key);
                    }
                    if (query) {
                        ParticipantIdentity.confirmFacts(participant);
                        ((Collection<?>) participant).forEach(SppTestRun.this::attachFakeIdentity);
                    }
                    continue;
                }
                if (participant == null) continue;
                Map<String, Object> mine = new LinkedHashMap<>();
                String simple = participant.getClass().getSimpleName();
                for (var entry : returns.entrySet()) {
                    if ((entry.getKey().equalsIgnoreCase(simple) || entry.getKey().equalsIgnoreCase(name))
                            && entry.getValue() instanceof Map<?, ?> nested) {
                        nested.forEach((k, v) -> mine.put(String.valueOf(k), v));
                        used.add(entry.getKey());
                    } else if (hasProperty(participant, entry.getKey())) {
                        mine.put(entry.getKey(), entry.getValue());
                        used.add(entry.getKey());
                    }
                }
                if (!mine.isEmpty()) {
                    try { app.mapper.updateValue(participant, mine); }
                    catch (Exception bad) {
                        throw fail("Invalid fake result for " + qualifiedService, "fields of " + simple, rootMessage(bad));
                    }
                }
                if (query) {
                    ParticipantIdentity.confirm(participant, true);
                    attachFakeIdentity(participant);
                }
            }
            if (returns.containsKey("transfers")) {
                try { SppTestTransferFake.apply(returns.get("transfers"), names, participants, app.mapper); }
                catch (RuntimeException bad) {
                    throw fail("Invalid transfer fixture for " + qualifiedService, "a transfer inside the provider settlement", rootMessage(bad));
                }
                used.add("transfers");
            }
            var unmatched = returns.keySet().stream().filter(key -> !used.contains(key)).toList();
            if (!unmatched.isEmpty())
                throw fail("Invalid fake result for " + qualifiedService, "fields or participants of the provider", unmatched.toString());
        }
    }

    private void attachFakeIdentity(Object participant) {
        String type = participant.getClass().getSimpleName();
        var insert = findInsertRule(type);
        if (insert == null || insert.keys().isEmpty()
                || insert.keys().stream().anyMatch(path -> path.startsWith("@"))) return;
        var keys = insert.keys().stream()
                .map(path -> com.servpp.service.repository.ObjectPropertyAccess.read(participant, path)).toList();
        if (keys.stream().anyMatch(java.util.Objects::isNull)) return;
        String objectId = keys.size() == 1 ? keys.getFirst().toString()
                : com.servpp.service.repository.CompositeObjectId.encode(keys);
        var repository = (JdbcObjectRepository) app.repository();
        repository.find(type, objectId).ifPresent(snapshot ->
                com.servpp.service.repository.RepositoryParticipantSnapshots.loaded(participant, repository, snapshot));
    }

    /** A collection participant is filled from {@code rows = [ {...}, ... ]} of the fake. */
    @SuppressWarnings("unchecked")
    private void fillRows(String qualified, Object rows, Object participant, java.lang.reflect.Type type) {
        if (!(rows instanceof List<?> list) || type == null)
            throw fail("Invalid fake result for " + qualified, "a list of typed rows", display(rows));
        var element = app.mapper.getTypeFactory().constructType(type).getContentType();
        try {
            var converted = list.stream().map(row -> app.mapper.convertValue(row, element)).toList();
            var target = (Collection<Object>) participant;
            target.clear();
            target.addAll(converted);
        } catch (IllegalArgumentException bad) {
            throw fail("Invalid fake result for " + qualified, "rows of " + element, rootMessage(bad));
        }
    }

    private static boolean hasProperty(Object bean, String name) {
        if (name.isEmpty()) return false;
        String suffix = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        for (var method : bean.getClass().getMethods())
            if (method.getName().equals("get" + suffix) || method.getName().equals("is" + suffix)) return true;
        return false;
    }

    // ------------------------------------------------------------------ request
    private String resolveService(String name) {
        String qualified = name.contains(".") ? name : app.domain + "." + name;
        if (!qualified.startsWith(app.domain + ".")) {
            // A test in a deployment (an application of several domains) may run a journey across its domains.
            String other = qualified.substring(0, Math.max(0, qualified.indexOf('.')));
            if (app.deployedDomains == null || !app.deployedDomains.contains(other))
                throw fail("Service " + qualified + " is outside the test domain", app.domain, qualified);
            journey = true;
        }
        if (!app.application.services().containsKey(qualified))
            throw fail("unknown service " + qualified, "a service declared in the S++ sources", "not found");
        return qualified;
    }

    /** The test requests scenarios of several domains of its deployment: cross-domain calls run unless faked. */
    public void journey() { journey = true; }

    public void scenario(String name) {
        String qualified = resolveService(name);
        var kind = serviceKind(qualified);
        if (kind != GeneratedServiceKind.SCENARIO)
            throw fail("Functional tests can only invoke scenarios", "scenario " + qualified, kind.toString());
    }

    private GeneratedServiceKind serviceKind(String qualified) {
        var kind = app.application.serviceKind(qualified);
        if (kind != GeneratedServiceKind.UNKNOWN) return kind;
        throw fail("Service " + qualified + " is not deployed with generated service metadata", null, null);
    }

    /**
     * Test tooling, outside the request path (NGR i-4): maps the literal data of a {@code request} statement onto the
     * generated request type, the way the HTTP adapter maps JSON (Jackson binding and bean metadata of the model).
     * The request type comes from the booted application ({@link com.servpp.service.runtime.GeneratedApplication#requestType}),
     * the service runs through its generated code. Emitting typed builders per service from the spptest lowering
     * would remove this binding but touches every lowered test; it is not needed for the runtime rule (no metadata
     * reflection in the service path).
     */
    private com.fasterxml.jackson.databind.ObjectMapper requestMapper;
    private com.fasterxml.jackson.databind.ObjectMapper requestMapper() {
        if (requestMapper == null) requestMapper = app.mapper.copy().registerModule(com.servpp.service.runtime.SppDateJson.module());
        return requestMapper;
    }

    private Object buildRequest(String qualified, Map<String, Object> participants) {
        Class<?> type = app.application.requestType(qualified);
        if (type == null) throw fail("no generated request type for " + qualified, null, null);
        var service = app.application.services().get(qualified);
        if (!(service instanceof ScopeMetadataProvider metadata))
            throw fail(qualified + " is not deployed in this application", null, null);
        List<String> declared = new ArrayList<>(metadata.getServiceParameterNames());
        Map<String, Object> arguments = new LinkedHashMap<>();
        for (var entry : participants.entrySet()) {
            String property = declared.stream().filter(d -> d.equalsIgnoreCase(entry.getKey())).findFirst()
                    .orElse(entry.getKey().equalsIgnoreCase("appHeader") ? "AppHeader" : null);
            if (property != null) {
                arguments.put(property, unit ? unitGiven(type, property, entry.getValue()) : entry.getValue());
                continue;
            }
            String field = entry.getKey();
            var candidates = declared.stream().filter(participant -> java.util.Arrays.stream(type.getMethods())
                    .filter(method -> method.getName().equalsIgnoreCase("get" + participant) && method.getParameterCount() == 0)
                    .map(java.lang.reflect.Method::getReturnType)
                    .anyMatch(participantType -> app.mapper.getDeserializationConfig()
                            .introspect(app.mapper.constructType(participantType)).findProperties().stream()
                            .anyMatch(candidate -> candidate.getName().equals(field)))).toList();
            if (candidates.size() != 1)
                throw fail("Cannot bind request field " + field + " for " + qualified,
                        "a unique field or an explicit participant from " + declared, candidates.toString());
            String owner = candidates.getFirst();
            var fields = new LinkedHashMap<String, Object>();
            if (arguments.get(owner) instanceof Map<?, ?> existing)
                existing.forEach((key, value) -> fields.put(String.valueOf(key), value));
            fields.put(field, entry.getValue());
            arguments.put(owner, fields);
        }
        // An APP header declaration becomes a request property only when the service binds it as input.
        if (arguments.get("AppHeader") == null && app.mapper.getDeserializationConfig()
                .introspect(app.mapper.constructType(type)).findProperties().stream()
                .anyMatch(property -> property.getName().equals("AppHeader") && property.couldDeserialize())) {
            arguments.put("AppHeader", Map.of("globalSerialNumber", UUID.randomUUID().toString()));
        }
        for (String declaredName : declared) {
            boolean collection = java.util.Arrays.stream(type.getMethods()).anyMatch(m -> m.getName().equalsIgnoreCase("get" + declaredName)
                    && List.class.isAssignableFrom(m.getReturnType()));
            arguments.putIfAbsent(declaredName, collection ? List.of() : Map.of());
            if (unit && arguments.get(declaredName) instanceof Map<?, ?> fields) {
                var participantType = java.util.Arrays.stream(type.getMethods())
                        .filter(method -> method.getName().equalsIgnoreCase("get" + declaredName)
                                && method.getParameterCount() == 0)
                        .map(java.lang.reflect.Method::getReturnType).findFirst();
                participantType.ifPresent(participant -> arguments.put(declaredName, unitDefaults(participant, fields)));
            }
        }
        try { return requestMapper().convertValue(arguments, type); }
        catch (IllegalArgumentException bad) {
            var invalid = com.servpp.service.runtime.SppDateTimeJson.rejection(bad);
            if (invalid != null) throw invalid;
            throw fail("bad request for " + qualified, "values matching the participant fields", rootMessage(bad)); }
    }

    /**
     * The value of a {@code given} of a unit test for the declared participant: an array fits a collection participant
     * (each element gets the unit-test defaults), an object fits a scalar one; the other way round is an error.
     */
    private Object unitGiven(Class<?> requestType, String property, Object given) {
        var getter = java.util.Arrays.stream(requestType.getMethods())
                .filter(method -> method.getName().equalsIgnoreCase("get" + property) && method.getParameterCount() == 0)
                .findFirst();
        boolean collection = getter.isPresent() && List.class.isAssignableFrom(getter.get().getReturnType());
        if (given instanceof List<?> elements) {
            if (!collection) throw fail("participant " + property + " is not a collection", null, null);
            if (getter.get().getGenericReturnType() instanceof java.lang.reflect.ParameterizedType generic
                    && generic.getActualTypeArguments()[0] instanceof Class<?> element) {
                var withDefaults = new ArrayList<Object>();
                for (Object item : elements)
                    withDefaults.add(item instanceof Map<?, ?> fields ? unitDefaults(element, fields) : item);
                return withDefaults;
            }
            return elements;
        }
        if (collection) throw fail("participant " + property + " is a collection: use [ ... ]", null, null);
        return given;
    }

    private Map<String, Object> unitDefaults(Class<?> participant, Map<?, ?> fields) {
        var defaults = new LinkedHashMap<String, Object>();
        for (var property : app.mapper.getDeserializationConfig().introspect(app.mapper.constructType(participant)).findProperties()) {
            if (!property.couldDeserialize()) continue;
            Class<?> field = property.getRawPrimaryType();
            Object defaultValue = null;
            if (Number.class.isAssignableFrom(field) || field == int.class || field == long.class
                    || field == double.class || field == float.class || field == short.class || field == byte.class)
                // Generated participants apply their own field-specific defaults during decoding.
                defaultValue = com.servpp.service.ngr.SppModel.class.isAssignableFrom(participant) ? null : BigDecimal.ZERO;
            else if (field == Boolean.class || field == boolean.class) defaultValue = false;
            else if (field == String.class) defaultValue = "";
            if (defaultValue != null) defaults.put(property.getName(), defaultValue);
        }
        fields.forEach((key, value) -> defaults.put(String.valueOf(key), value));
        return defaults;
    }

    /** {@code request <scenario> { participants }}; the outcome is checked by the following expect statements. */
    public void request(String scenario, Map<String, Object> participants) {
        if (unit) throw fail("request is for functional tests; a unit test runs its atomic service directly", null, null);
        scenario(scenario);
        String qualified = resolveService(scenario);
        Object request;
        try { request = buildRequest(qualified, participants); }
        catch (com.servpp.service.runtime.DateRejection undecodable) {
            // the request text itself is not a DateTime: rejected before the scenario runs, as on the HTTP entry
            lastRequestLine = line;
            requested = true;
            lastAccepted = false; lastCode = undecodable.code(); lastFailure = undecodable; reply = null;
            return;
        }
        lastRequestLine = line;
        var before = quantumValues();
        markJournalSeen();
        if (!requested) baselineJournal = new HashSet<>(seenJournal);
        requested = true;
        execute(qualified, request, false);
        checkConservation(before, "after request " + scenario);
    }

    public void request(String scenario, Map<String, Object> participants, String alias) {
        request(scenario, participants);
        if (reply == null) throw fail("Cannot save reply " + alias, "a reply", "<absent>");
        namedReplies.put(alias, reply.deepCopy());
    }

    private void markJournalSeen() {
        var evidence = app.journal();
        if (evidence == null) return;
        for (var entry : evidence.findAll()) seenJournal.add(entry.getTransactionId() + "#" + entry.getSequence());
    }

    private void execute(String qualified, Object request, boolean atomic) {
        lastTrace = null;
        lastTracePath = null;
        lastSppFailure = null;
        try (var capture = ExecutionTrace.captureForTest()) {
            try {
                executeRequest(qualified, request, atomic);
                for (var service : app.application.services().values())
                    if (service instanceof com.servpp.service.technical.ProceedingService.Host host) host.awaitProceed();
                capture.complete(lastFailure, lastAccepted ? null : lastCode);
            } finally {
                lastSppFailure = capture.failure();
                lastTrace = capture.trace();
                saveTrace();
                requestTraces.add(lastTracePath);
            }
        } catch (SppTestFailure failure) {
            failure.appendDiagnostics(traceReport());
            throw failure;
        }
    }

    private void saveTrace() {
        try {
            Path directory = traceDirectory();
            Files.createDirectories(directory);
            Path path = directory.resolve(lastTrace.id() + ".spptrace.json");
            lastTrace.write(path);
            lastTracePath = path;
        } catch (IOException failure) {
            java.util.logging.Logger.getLogger("spp.test").warning("Could not save S++ trace: " + failure.getMessage());
        }
    }

    private String traceReport() {
        if (lastTrace == null) return "";
        String stack = lastSppFailure == null ? "" : "\n" + lastSppFailure.format(Boolean.getBoolean("spp.test.javaFrames"));
        return stack + "\n" + traceBaseline.compare(requestTraces, lastTrace) + "\n" + lastTrace.format()
                + (lastTracePath == null ? "" : "\n  Trace file " + lastTracePath);
    }

    private void executeRequest(String qualified, Object request, boolean atomic) {
        lastAccepted = true; lastCode = ""; lastFailure = null; reply = null;
        lastRequestType = request.getClass();
        BusinessChecks.restoreScenarioResult(null);
        Object result = null;
        try {
            var service = app.application.services().get(qualified);
            app.runtime.install();
            if (atomic) {
                if (serviceKind(qualified) == GeneratedServiceKind.ATOMIC_UPDATE) {
                    GeneratedServiceEntry.inTestScenario(() -> {
                        var scope = (ScopeMetadataProvider) service;
                        Object[] participants = scope.getServiceParameterNames().stream()
                                .map(name -> com.servpp.service.repository.ObjectPropertyAccess.read(request, name)).toArray();
                        com.servpp.service.transaction.SourceTransactionBoundary.execute(
                                com.servpp.service.transaction.TransactionPropagation.REQUIRED,
                                ((com.servpp.service.transaction.TransactionalService) service).getTransactionMode(),
                                // The update runs on a LocalTx of its own (NGR), its arguments restored if it fails.
                                () -> com.servpp.service.ngr.LocalBlocks.single(service, participants,
                                        com.servpp.service.transaction.QuantumInvocationBounds.current(), false, () -> service.execute(request)));
                        return null;
                    });
                } else {
                    result = GeneratedServiceEntry.inTestScenario(() -> service.execute(request));
                }
            } else {
                String serial = com.servpp.service.idempotency.BusinessIdempotencyManager.businessTraceId(request)
                        .orElseGet(() -> UUID.randomUUID().toString());
                result = com.servpp.service.runtime.RemoteServiceIngress.execute(service, request, "spp-test", serial);
            }
            var checked = BusinessChecks.scenarioResult();
            if (!checked.passed()) { lastAccepted = false; lastCode = checked.code(); }
        } catch (RuntimeException | Error failure) {
            for (Throwable t = failure; t != null; t = t.getCause()) if (t instanceof SppTestFailure known) throw known;
            lastAccepted = false; lastFailure = failure; lastCode = codeOf(failure);
        } finally {
            ObjectNode facts = app.mapper.valueToTree(request);
            if (!atomic && app.mapper.valueToTree(result) instanceof ObjectNode response)
                response.fields().forEachRemaining(field -> {
                    if (!field.getValue().isNull()) facts.set(field.getKey(), field.getValue());
                });
            reply = facts;
            if (!atomic && lastAccepted) {
                var type = request.getClass();
                var rendered = com.servpp.service.interfaces.ReplyPresentation.apply(type, qualified, locale, facts);
                var outputs = com.servpp.service.interfaces.ReplyPresentation.outputs(type, qualified);
                if (!outputs.isEmpty()) {
                    ObjectNode combined = rendered.deepCopy();
                    combined.setAll(com.servpp.service.interfaces.ReplyPresentation.shape(rendered, outputs));
                    rendered = combined;
                }
                reply = rendered;
            }
            var evidence = app.journal();
            var all = evidence == null ? List.<QuantumJournalEntry>of() : evidence.findAll();
            var fresh = new ArrayList<QuantumJournalEntry>();
            for (var entry : all) if (!seenJournal.contains(entry.getTransactionId() + "#" + entry.getSequence())
                    && entry.getStatus() == QuantumEntanglementBoundary.Status.COMMITTED) fresh.add(entry);
            lastJournal = fresh;
        }
    }

    private static String codeOf(Throwable failure) {
        String first = null;
        for (Throwable t = failure; t != null; t = t.getCause()) {
            String message = t.getMessage();
            if (message != null && message.matches("[A-Z][A-Z0-9_]+")) return message;
            if (first == null && message != null) first = message;
        }
        return first == null ? failure.getClass().getSimpleName() : first;
    }

    // ------------------------------------------------------------------ unit tests (atomic service, white box)
    /** {@code given <participant> { ... }} of a unit test. */
    public void givenParticipant(String participant, Map<String, Object> values) {
        if (!unit) throw fail("given <participant> { ... } is for unit tests; a functional test seeds stored entities: "
                + "given <Entity> <key> { ... }", null, null);
        Object previous = unitParticipants.get(participant);
        if (previous instanceof List<?>) throw fail("repeated given " + participant, null, null);
        if (previous instanceof Map<?, ?> existing) {
            @SuppressWarnings("unchecked") var merged = (Map<String, Object>) existing;
            merged.putAll(values);
        } else unitParticipants.put(participant, new LinkedHashMap<>(values));
    }

    /** {@code given <participant> [ { ... }, { ... } ]} of a unit test: the elements of a collection participant. */
    public void givenParticipant(String participant, List<Object> elements) {
        if (!unit) throw fail("given <participant> [ ... ] is for unit tests", null, null);
        if (unitParticipants.containsKey(participant)) throw fail("repeated given " + participant, null, null);
        unitParticipants.put(participant, new ArrayList<>(elements));
    }

    /**
     * Test tooling: a participant of a quantum update whose APP table has a technical (platform) primary key gets a test
     * key, in the order of the service signature, so the test writes no technical key. One sequence per test.
     */
    private void assignPlatformKeys(String qualified, Object request) {
        if (!(app.application.services().get(qualified) instanceof ScopeMetadataProvider metadata)) return;
        var keys = new SppTestPlatformKeys();
        var participants = new LinkedHashMap<String, Object>();
        for (String declared : metadata.getServiceParameterNames()) {
            var getter = java.util.Arrays.stream(request.getClass().getMethods())
                    .filter(method -> method.getName().equalsIgnoreCase("get" + declared) && method.getParameterCount() == 0)
                    .findFirst();
            if (getter.isEmpty()) continue;
            Object participant;
            try { participant = getter.get().invoke(request); }
            catch (ReflectiveOperationException failure) { throw fail("cannot read participant " + declared, null, null); }
            if (participant instanceof com.servpp.service.repository.StorageIdentified held && held.sppStorageIdentity() != null)
                keys.taken(held.sppStorageIdentity());
            else if (participant instanceof com.servpp.service.repository.StorageIdentified) participants.put(declared, participant);
        }
        participants.forEach((declared, participant) -> {
            String type = participant.getClass().getSimpleName();
            var columns = com.servpp.service.repository.TableOps.platformKeyColumns(type);
            if (columns.size() != 1) return;
            String key = keys.next(columns.getFirst());
            if (key == null)
                throw fail("the platform key column " + columns.getFirst().column() + " of " + type
                        + " is too short for a test key", null, null);
            com.servpp.service.repository.RepositoryParticipantSnapshots.attachIdentity(participant, type, key);
        });
    }

    /** Runs the atomic service once on the given participants; later calls are no-ops. */
    public void run() {
        if (!unit || unitExecuted) return;
        unitExecuted = true;
        String qualified = resolveService(unitService);
        var kind = serviceKind(qualified);
        if (kind == GeneratedServiceKind.SCENARIO || kind == GeneratedServiceKind.UNKNOWN)
            throw fail("Unit tests invoke an atomic service", "atomic service " + qualified, kind.toString());
        Object request = buildRequest(qualified, new LinkedHashMap<String, Object>(unitParticipants));
        if (app.application.services().get(qualified) instanceof com.servpp.service.runtime.QuantumServiceMetadataProvider)
            assignPlatformKeys(qualified, request);
        lastRequestLine = line;
        var before = quantumValues();
        markJournalSeen();
        baselineJournal = new HashSet<>(seenJournal);
        requested = true;
        execute(qualified, request, true);
        checkConservation(before, "after unit service " + unitService);
    }

    // ------------------------------------------------------------------ expectations
    public void expectAccepted() {
        run();
        if (!lastAccepted) {
            throw fail("expect accepted", "accepted", "rejected " + lastCode);
        }
    }

    public void expectRejected(String code) {
        run();
        if (lastAccepted) throw fail("expect rejected" + (code == null ? "" : " " + code),
                code == null ? "rejected" : "rejected " + code, "accepted");
        if (code != null && !matchesCode(code)) throw fail("expect rejected " + code, "rejected " + code, "rejected " + lastCode);
    }

    private boolean matchesCode(String code) {
        if (code.equals(lastCode)) return true;
        for (Throwable t = lastFailure; t != null; t = t.getCause()) if (code.equals(t.getMessage())) return true;
        // A declared rejection member may carry an APP-facing wire value.
        try {
            Class<?> enumType = Class.forName(lastRequestType.getPackageName() + ".RejectionCode",
                    false, lastRequestType.getClassLoader());
            Object[] members = enumType.getEnumConstants();
            if (members != null) {
                for (Object member : members) {
                    if (!((Enum<?>) member).name().equals(code)) continue;
                    var wire = app.mapper.valueToTree(member);
                    if (wire.isValueNode() && wire.asText().equals(lastCode)) return true;
                }
            }
        } catch (ClassNotFoundException noRejectionEnum) {
            // Plain technical codes are already handled above.
        }
        return false;
    }

    /** {@code expect <root>[ key].path OP value}; root is {@code reply}, a unit participant, or a stored entity. */
    public void expectValue(String root, String key, String path, String op, Object expected) {
        run();
        String subject = root + (key == null ? "" : " " + key) + "." + path;
        JsonNode actual = lookup(root, key, path);
        if (!compare(actual, op, expected))
            throw fail("expect " + subject + " " + op + " " + display(expected), op + " " + display(expected), describe(actual));
    }

    public Object replyValue(String path) {
        return replyValue(null, path);
    }

    public Object replyValue(String alias, String path) {
        JsonNode value = lookup("reply", alias, path);
        if (value == null || value.isMissingNode())
            throw fail("No previous reply value at " + path, "reply." + path, "<absent>");
        return app.mapper.convertValue(value, Object.class);
    }

    private JsonNode lookup(String root, String key, String path) {
        JsonNode base;
        if (unit && key == null) {
            base = reply == null ? null : participantNode(reply, root);
            if (base == null || base.isMissingNode()) throw fail("expect " + root + "." + path, "participant " + root + " of " + unitService,
                    "no such participant; have " + unitParticipants.keySet());
        } else if (root.equals("reply")) {
            if (key == null && reply == null) throw fail("expect reply." + path, "a reply", "no request has run yet");
            base = key == null ? reply : namedReplies.get(key);
            if (base == null) throw fail("Unknown reply " + key, "a named reply", "<absent>");
        } else base = storedEntity(root, key, path);
        JsonNode node = base;
        for (String part : path.split("\\.")) {
            if (node == null || node.isMissingNode() || node.isNull()) return node;
            if (part.equals("size") && node.isArray()) node = app.mapper.getNodeFactory().numberNode(node.size());
            else if (part.matches("\\d+")) node = node.path(Integer.parseInt(part));
            else if (node.isObject()) {
                JsonNode value = participantNode(node, part);
                node = value == null ? app.mapper.getNodeFactory().missingNode() : value;
            } else node = node.path(part);
        }
        return node;
    }

    private static JsonNode participantNode(JsonNode tree, String name) {
        var fields = tree.fieldNames();
        while (fields.hasNext()) { String f = fields.next(); if (f.equalsIgnoreCase(name)) return tree.get(f); }
        return null;
    }

    private JsonNode storedEntity(String entity, String key, String firstPath) {
        var repository = (JdbcObjectRepository) app.repository();
        var snapshots = new ArrayList<>(repository.storedSnapshots(canonicalType(entity)));
        if (snapshots.isEmpty()) throw fail("expect " + entity + (key == null ? "" : " " + key) + "." + firstPath,
                "a stored " + entity, "no stored " + entity + " at all");
        JsonNode chosen = null; String objectId = null; int matches = 0;
        for (var snapshot : snapshots) {
            try {
                JsonNode payload = app.mapper.readTree(snapshot.payloadJson());
                if (key == null || snapshot.objectId().equals(key)) {
                    if (chosen == null) { chosen = payload; objectId = snapshot.objectId(); }
                    matches++;
                }
            } catch (java.io.IOException bad) { throw new IllegalStateException(bad); }
        }
        if (chosen == null) throw fail("expect " + entity + " " + key + "." + firstPath, "a stored " + entity + " with key " + key,
                "stored keys: " + snapshots.stream().map(s -> s.objectId()).toList());
        if (matches > 1 && key == null) throw fail("expect " + entity + "." + firstPath, "one stored " + entity + "; name its key",
                matches + " stored");
        // quantum attributes live in the ledger (local journal or quantum service), not in the snapshot
        String top = firstPath.split("\\.")[0];
        var committed = ((JdbcObjectRepository) app.repository()).currentQuantumFact(canonicalType(entity), objectId, top);
        if (committed.isPresent()) {
            ObjectNode copy = ((ObjectNode) chosen).deepCopy();
            copy.put(top, committed.get());
            return copy;
        }
        return chosen;
    }

    private String canonicalType(String entity) {
        return ((JdbcObjectRepository) app.repository()).storedTypeName(entity);
    }

    private static boolean compare(JsonNode actual, String op, Object expected) {
        boolean missing = actual == null || actual.isMissingNode() || actual.isNull();
        if (expected == null) return op.equals("==") ? missing : op.equals("!=") && !missing;
        if (missing) return op.equals("!=");
        int cmp;
        if (expected instanceof BigDecimal number) {
            if (!(actual.isNumber() || actual.isTextual() && actual.asText().matches("-?\\d+(\\.\\d+)?([eE][-+]?\\d+)?")))
                return op.equals("!=");
            cmp = new BigDecimal(actual.asText()).compareTo(number);
        } else if (expected instanceof Boolean flag) {
            if (!actual.isBoolean()) return op.equals("!=");
            cmp = Boolean.compare(actual.asBoolean(), flag);
        } else {
            String left = actual.isValueNode() ? actual.asText() : actual.toString();
            cmp = left.compareTo(String.valueOf(expected));
        }
        return switch (op) {
            case "==" -> cmp == 0; case "!=" -> cmp != 0; case "<" -> cmp < 0; case "<=" -> cmp <= 0;
            case ">" -> cmp > 0; case ">=" -> cmp >= 0; default -> throw new IllegalArgumentException(op);
        };
    }

    private static String display(Object value) {
        return value instanceof String text ? "\"" + text + "\"" : String.valueOf(value);
    }

    private static String describe(JsonNode actual) {
        if (actual == null || actual.isMissingNode()) return "<absent>";
        if (actual.isNull()) return "null";
        return actual.isTextual() ? "\"" + actual.asText() + "\"" : actual.toString();
    }

    /** {@code expect transfer E1 k1.attr -> E2 k2.attr : amount}, from the quantum journal of the last request. */
    public void expectTransfer(String fromEntity, String fromKey, String fromAttr, String toEntity, String toKey,
                               String toAttr, Object quantity) {
        run();
        if (!(quantity instanceof BigDecimal amount) || amount.signum() < 0)
            throw fail("Invalid transfer amount", "a non-negative decimal", display(quantity));
        String statement = "expect transfer " + fromEntity + " " + fromKey + "." + fromAttr + " -> "
                + toEntity + " " + toKey + "." + toAttr + " : " + amount.toPlainString();
        requireEvidence(statement);
        record Settlement(String transaction, String group) { }
        var debits = new HashSet<Settlement>();
        var credits = new HashSet<Settlement>();
        for (var entry : lastJournal) {
            var settlement = new Settlement(entry.getTransactionId(), String.valueOf(entry.getGroupId()));
            if (matchesAttribute(entry, fromEntity, fromKey, fromAttr) && entry.getDeltaValue().compareTo(amount.negate()) == 0)
                debits.add(settlement);
            if (matchesAttribute(entry, toEntity, toKey, toAttr) && entry.getDeltaValue().compareTo(amount) == 0)
                credits.add(settlement);
        }
        if (java.util.Collections.disjoint(debits, credits)) throw fail(statement, "journal: " + fromEntity + " " + fromKey + "." + fromAttr + " -" + amount.toPlainString()
                + ", " + toEntity + " " + toKey + "." + toAttr + " +" + amount.toPlainString(), "journal of the last request: " + journalText());
    }

    private boolean matchesAttribute(QuantumJournalEntry entry, String entity, String key, String attr) {
        return entry.getAttributeId().equalsIgnoreCase(entity + "." + attr)
                && java.util.Objects.equals(entry.getObjectId(), key);
    }

    private String journalText() {
        if (lastJournal.isEmpty()) return "(no quantum movement)";
        var text = new StringBuilder();
        for (var e : lastJournal) text.append(e.getAttributeId()).append('[').append(e.getObjectId()).append("] ")
                .append(e.getDeltaValue().signum() >= 0 ? "+" : "").append(e.getDeltaValue().toPlainString()).append("; ");
        return text.toString();
    }

    /** {@code expect journal count N}: committed quantum transactions written by the last request. */
    public void expectJournalCount(int expected) {
        run();
        requireEvidence("expect journal count " + expected);
        Set<String> transactions = new HashSet<>();
        for (var entry : lastJournal) transactions.add(entry.getTransactionId());
        if (transactions.size() != expected) throw fail("expect journal count " + expected, String.valueOf(expected),
                transactions.size() + " (" + journalText() + ")");
    }

    // ------------------------------------------------------------------ quantum conservation (E4)
    private record Position(String attribute, String objectId) { }

    private boolean conservationNoticeShown;

    /** The quantum access adapter exposes no evidence: conservation is not checked, and the report says so. */
    private void conservationUnchecked() {
        if (conservationNoticeShown) return;
        conservationNoticeShown = true;
        System.out.println("运行器未检查守恒 (the runner did not check quantum conservation: quantum access adapter "
                + app.adapterName() + " exposes no test evidence)");
    }

    private void requireEvidence(String statement) {
        if (app.journal() == null) throw fail(statement, "quantum transfer evidence from the quantum access adapter",
                "QUANTUM_TEST_EVIDENCE_UNAVAILABLE: adapter " + app.adapterName()
                        + " settles outside the local journal and exposes no test evidence (QuantumTestEvidence)");
    }

    private Map<Position, BigDecimal> quantumValues() {
        var values = new HashMap<Position, BigDecimal>();
        var evidence = app.journal();
        if (evidence != null) for (var value : evidence.findCurrentValues())
            if (value.currentValue() != null)
                values.put(new Position(value.attributeId(), value.objectId()), value.currentValue());
        return values;
    }

    private void checkConservation(Map<Position, BigDecimal> before, String when) {
        if (app.journal() == null) { conservationUnchecked(); return; }
        var perGroup = new LinkedHashMap<String, BigDecimal>();
        var journalDeltas = new HashMap<Position, BigDecimal>();
        for (var entry : lastJournal) {
            perGroup.merge(entry.getTransactionId() + " group " + entry.getGroupId(), entry.getDeltaValue(), BigDecimal::add);
            var position = new Position(entry.getAttributeId(), entry.getObjectId());
            journalDeltas.merge(position, entry.getDeltaValue(), BigDecimal::add);
        }
        for (var net : perGroup.entrySet())
            if (net.getValue().signum() != 0) throw new SppTestFailure(file, lastRequestLine,
                    "quantum conservation violated " + when, "net 0 in " + net.getKey(), "net " + net.getValue().toPlainString());

        // A value can take part in different conservation groups in consecutive transactions.
        // Compare stable positions to the journal rather than grouping values by their last settlement.
        var after = quantumValues();
        var positions = new HashSet<>(before.keySet());
        positions.addAll(after.keySet());
        positions.addAll(journalDeltas.keySet());
        for (var position : positions) {
            BigDecimal was = before.getOrDefault(position, BigDecimal.ZERO);
            BigDecimal expected = was.add(journalDeltas.getOrDefault(position, BigDecimal.ZERO));
            BigDecimal actual = after.getOrDefault(position, BigDecimal.ZERO);
            if (expected.compareTo(actual) != 0) throw new SppTestFailure(file, lastRequestLine,
                    "quantum conservation violated " + when + " at " + position.attribute() + "[" + position.objectId() + "]",
                    expected.toPlainString() + " (opening value plus committed movements)", actual.toPlainString());
        }
    }

    /** Final automatic check (E4): every quantum transaction of the whole test nets to zero per group. */
    public void finish() {
        if (closed || !requested) return;
        var evidence = app.journal();
        if (evidence == null) conservationUnchecked();
        else {
            Map<String, BigDecimal> perGroup = new LinkedHashMap<>();
            for (var entry : evidence.findAll())
                if (entry.getStatus() == QuantumEntanglementBoundary.Status.COMMITTED
                        && !baselineJournal.contains(entry.getTransactionId() + "#" + entry.getSequence()))
                    perGroup.merge(entry.getTransactionId() + " group " + entry.getGroupId(), entry.getDeltaValue(), BigDecimal::add);
            for (var net : perGroup.entrySet())
                if (net.getValue().signum() != 0) throw fail("quantum conservation violated at the end of the test",
                        "net 0 in " + net.getKey(), "net " + net.getValue().toPlainString());
        }
        traceBaseline.save(requestTraces);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { SppCoverage.end(); }
        finally { app.close(); }
    }

    private static String rootMessage(Throwable failure) {
        Throwable t = failure;
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        return String.valueOf(t.getMessage());
    }
}
