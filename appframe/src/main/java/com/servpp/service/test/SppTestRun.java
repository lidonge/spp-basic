package com.servpp.service.test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servpp.service.Service;
import com.servpp.service.repository.JdbcObjectRepository;
import com.servpp.service.repository.RepositoryWriteRule;
import com.servpp.service.repository.RepositoryWriteRuleProvider;
import com.servpp.service.repository.RepositoryWriteSession;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.runtime.CrossDomainHook;
import com.servpp.service.runtime.GeneratedServiceEntry;
import com.servpp.service.runtime.ParticipantIdentity;
import com.servpp.service.runtime.ScopeMetadataProvider;
import com.servpp.service.server.DefaultServiceContainer;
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
    private final Set<String> seenJournal = new HashSet<>();
    private boolean requested;
    private Set<String> baselineJournal = Set.of();
    private boolean closed;

    // outcome of the most recent request / unit execution
    private String lastScenario;
    private int lastRequestLine;
    private boolean lastAccepted;
    private String lastCode = "";
    private Throwable lastFailure;
    private JsonNode reply;
    private List<QuantumJournalEntry> lastJournal = List.of();
    private final Map<String, Map<String, Object>> unitParticipants = new LinkedHashMap<>();
    private Object unitRequest;
    private boolean unitExecuted;

    private SppTestRun(SppTestApp app, String file, String testName, boolean unit, String unitService) {
        this.app = app; this.file = file; this.testName = testName; this.unit = unit; this.unitService = unitService;
        CrossDomainHook.install(new Faker());
    }

    public static SppTestRun functional(String file, String testName, String domain, String application, String urlProperty) {
        return new SppTestRun(SppTestApp.start(domain, application, urlProperty), file, testName, false, null);
    }

    public static SppTestRun unit(String file, String testName, String domain, String application, String urlProperty,
                                  String atomicService) {
        return new SppTestRun(SppTestApp.start(domain, application, urlProperty), file, testName, true, atomicService);
    }

    public SppTestRun at(int sourceLine) { this.line = sourceLine; return this; }

    private SppTestFailure fail(String statement, String expected, String actual) {
        return new SppTestFailure(file, line, statement, expected, actual);
    }

    // ------------------------------------------------------------------ data builders for the lowered code
    public static Map<String, Object> obj(Object... keyValues) {
        var map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < keyValues.length; i += 2) map.put((String) keyValues[i], keyValues[i + 1]);
        return map;
    }

    public static List<Object> list(Object... values) { return new ArrayList<>(List.of(values)); }

    // ------------------------------------------------------------------ given / fake
    /** Seed a stored entity through the same repository write rule the generated insert service uses. */
    public void given(String entity, String key, Map<String, Object> values) {
        if (unit) throw fail("given " + entity + " <key> is a stored fixture; a unit test only sets participant fields "
                + "(use: given <participant> { ... })", null, null);
        var found = insertRule(entity);
        Map<String, Object> facts = new LinkedHashMap<>(values);
        if (key != null && !found.rule.keyPaths().isEmpty() && found.rule.keyPaths().size() == 1) {
            String path = found.rule.keyPaths().get(0);
            if (!path.startsWith("@") && !path.contains(".")) facts.putIfAbsent(path, key);
        }
        Object value;
        try { value = app.mapper.convertValue(facts, found.type); }
        catch (IllegalArgumentException bad) {
            throw fail("given " + entity + ": unknown or mistyped field", "fields of " + found.type.getSimpleName(), rootMessage(bad));
        }
        var rule = new RepositoryWriteRule(found.rule.operation(), 0, found.rule.objectType(), found.rule.keyPaths(), null,
                null, found.rule.blankKeys());
        var repository = app.runtime.objectRepository();
        try {
            GeneratedServiceEntry.inTestScenario(() -> {
                try {
                    return com.servpp.service.jdbc.JdbcTransactionScope.execute(
                            ((JdbcObjectRepository) repository).getStore().getDataSource(), connection -> {
                                DeclaredTransactionContext.execute(TransactionMode.AT, () ->
                                        RepositoryWriteSession.prepare(() -> repository, List.of(rule), new Object[] {value}).persist());
                                return null;
                            });
                } catch (java.sql.SQLException failure) { throw new IllegalStateException(failure); }
            });
        } catch (RuntimeException failure) {
            throw new SppTestFailure(file, line, "given " + entity + " could not be stored: " + rootMessage(failure), failure);
        }
    }

    private record InsertRule(RepositoryWriteRule rule, Class<?> type) { }

    private InsertRule insertRule(String entity) {
        for (Service service : app.runtime.getRegisteredGeneratedServices()) {
            if (!(service instanceof RepositoryWriteRuleProvider provider)) continue;
            for (var rule : provider.getRepositoryWriteRules()) {
                if (rule.argumentIndex() != 0 || rule.projection() != null || rule.versionCheck() != null) continue;
                if (rule.operation() != RepositoryWriteRule.Operation.INSERT
                        && rule.operation() != RepositoryWriteRule.Operation.INSERT_IF_ABSENT) continue;
                if (!rule.objectType().equalsIgnoreCase(entity)) continue;
                String serviceClass = service.getClass().getName();
                int cut = serviceClass.lastIndexOf(".service.");
                try {
                    return new InsertRule(rule, Class.forName(serviceClass.substring(0, cut) + ".model." + rule.objectType()));
                } catch (ClassNotFoundException missing) { /* try the next provider */ }
            }
        }
        throw fail("given " + entity + ": no insert service persists entity '" + entity + "' in this application",
                "an entity with an insert service", "none; prepare this data with a request step instead");
    }

    /** {@code fake domain.service returns {...}}: serves calls into another domain (E5). */
    public void fake(String qualifiedService, Map<String, Object> returns) {
        var catalogue = SppTestApp.catalogue(qualifiedService.substring(0, Math.max(0, qualifiedService.indexOf('.'))));
        if (!qualifiedService.contains(".") || !catalogue.containsKey(qualifiedService))
            throw fail("fake " + qualifiedService + ": no such service", "an existing <domain>.<service>", "unknown");
        if (qualifiedService.startsWith(app.domain + "."))
            throw fail("fake " + qualifiedService + " is in the domain under test", "a service of another domain",
                    "same domain " + app.domain + "; only cross-domain calls are faked");
        fakes.put(qualifiedService, returns);
    }

    private final class Faker implements CrossDomainHook.Handler {
        @Override public boolean intercepts(String qualifiedService) {
            return !qualifiedService.startsWith(app.domain + ".");
        }

        @Override public void call(String qualifiedService, Object[] participants, boolean query) {
            var returns = fakes.get(qualifiedService);
            if (returns == null) throw new SppTestFailure(file, lastRequestLine > 0 ? lastRequestLine : line,
                    "unfaked cross-domain call " + qualifiedService + " from domain " + app.domain,
                    "a `fake " + qualifiedService + " returns { ... }` in this test",
                    "the scenario called " + qualifiedService + " (functional tests run one domain; "
                            + "add the fake, or move this test to an integration test)");
            var method = providerMethod(qualifiedService, participants.length);
            for (int index = 0; index < participants.length; index++) {
                Object participant = participants[index];
                if (participant instanceof Collection<?>) {
                    fillRows(qualifiedService, returns, participant, method == null ? null : method.getGenericParameterTypes()[index]);
                    continue;
                }
                if (participant == null) continue;
                Map<String, Object> mine = new LinkedHashMap<>();
                String simple = participant.getClass().getSimpleName();
                for (var entry : returns.entrySet()) {
                    if (entry.getKey().equalsIgnoreCase(simple) && entry.getValue() instanceof Map<?, ?> nested) {
                        nested.forEach((k, v) -> mine.put(String.valueOf(k), v));
                    } else if (!(entry.getValue() instanceof Map<?, ?>) && hasProperty(participant, entry.getKey())) {
                        mine.put(entry.getKey(), entry.getValue());
                    }
                }
                if (!mine.isEmpty()) {
                    try { app.mapper.updateValue(participant, mine); }
                    catch (Exception bad) { throw new IllegalStateException("fake " + qualifiedService + ": " + rootMessage(bad), bad); }
                }
                if (query) ParticipantIdentity.confirm(participant, true);
            }
        }
    }

    private java.lang.reflect.Method providerMethod(String qualified, int count) {
        var service = DefaultServiceContainer.getInstance().getService(qualified);
        if (service == null) return null;
        String name = qualified.substring(qualified.indexOf('.') + 1);
        for (var method : service.getClass().getDeclaredMethods())
            if (method.getName().equals(name) && method.getParameterCount() == count) return method;
        return null;
    }

    /** A collection participant is filled from {@code rows = [ {...}, ... ]} of the fake. */
    @SuppressWarnings("unchecked")
    private void fillRows(String qualified, Map<String, Object> returns, Object participant, java.lang.reflect.Type type) {
        Object rows = returns.get("rows");
        if (rows == null) return;
        if (!(rows instanceof List<?> list)) throw new IllegalStateException("fake " + qualified + ": rows must be a list");
        var element = type == null ? Object.class : app.mapper.getTypeFactory().constructType(type).getContentType().getRawClass();
        for (Object row : list) ((Collection<Object>) participant).add(app.mapper.convertValue(row, element));
    }

    private static boolean hasProperty(Object bean, String name) {
        for (var method : bean.getClass().getMethods())
            if (method.getName().equals("get" + Character.toUpperCase(name.charAt(0)) + name.substring(1))) return true;
        return false;
    }

    // ------------------------------------------------------------------ request
    private String resolveService(String name) {
        String qualified = name.contains(".") ? name : app.domain + "." + name;
        if (!SppTestApp.catalogue(qualified.substring(0, qualified.indexOf('.'))).containsKey(qualified))
            throw fail("unknown service " + qualified, "a service declared in the S++ sources", "not found");
        return qualified;
    }

    private Object buildRequest(String qualified, Map<String, Object> participants) {
        String serviceClass = SppTestApp.catalogue(qualified.substring(0, qualified.indexOf('.'))).getProperty(qualified);
        String name = qualified.substring(qualified.indexOf('.') + 1);
        int cut = serviceClass.lastIndexOf(".service.");
        Class<?> type;
        try { type = Class.forName(serviceClass.substring(0, cut) + ".model." + Character.toUpperCase(name.charAt(0)) + name.substring(1) + "Request"); }
        catch (ClassNotFoundException missing) { throw fail("no generated request type for " + qualified, null, null); }
        var service = DefaultServiceContainer.getInstance().getService(qualified);
        if (!(service instanceof ScopeMetadataProvider metadata))
            throw fail(qualified + " is not deployed in this application", null, null);
        List<String> declared = new ArrayList<>(metadata.getServiceParameterNames());
        Map<String, Object> arguments = new LinkedHashMap<>();
        for (var entry : participants.entrySet()) {
            String property = declared.stream().filter(d -> d.equalsIgnoreCase(entry.getKey())).findFirst()
                    .orElse(entry.getKey().equalsIgnoreCase("appHeader") ? "AppHeader" : null);
            if (property == null)
                throw fail("unknown participant '" + entry.getKey() + "' for " + qualified, "one of " + declared, entry.getKey());
            arguments.put(property, entry.getValue());
        }
        arguments.putIfAbsent("AppHeader", Map.of("globalSerialNumber", UUID.randomUUID().toString()));
        for (String declaredName : declared) {
            boolean collection = java.util.Arrays.stream(type.getMethods()).anyMatch(m -> m.getName().equalsIgnoreCase("get" + declaredName)
                    && List.class.isAssignableFrom(m.getReturnType()));
            arguments.putIfAbsent(declaredName, collection ? List.of() : Map.of());
        }
        try { return app.mapper.convertValue(arguments, type); }
        catch (IllegalArgumentException bad) { throw fail("bad request for " + qualified, "values matching the participant fields", rootMessage(bad)); }
    }

    /** {@code request <scenario> { participants }}; the outcome is checked by the following expect statements. */
    public void request(String scenario, Map<String, Object> participants) {
        if (unit) throw fail("request is for functional tests; a unit test runs its atomic service directly", null, null);
        String qualified = resolveService(scenario);
        Object request = buildRequest(qualified, participants);
        lastScenario = qualified; lastRequestLine = line;
        var before = totalsByGroup();
        markJournalSeen();
        if (!requested) baselineJournal = new HashSet<>(seenJournal);
        requested = true;
        execute(qualified, request, false);
        checkConservation(before, "after request " + scenario);
    }

    private void markJournalSeen() {
        for (var entry : app.runtime.findQuantumJournalEntries()) seenJournal.add(entry.getTransactionId() + "#" + entry.getSequence());
    }

    private void execute(String qualified, Object request, boolean atomic) {
        lastAccepted = true; lastCode = ""; lastFailure = null; reply = null;
        BusinessChecks.restoreScenarioResult(null);
        try {
            var service = DefaultServiceContainer.getInstance().getService(qualified);
            app.runtime.install();
            if (atomic) {
                GeneratedServiceEntry.inTestScenario(() -> service.execute(request));
            } else {
                String serial = com.servpp.service.idempotency.BusinessIdempotencyManager.businessTraceId(request).orElse("");
                com.servpp.service.runtime.RemoteServiceIngress.execute(service, request, "spp-test", serial);
            }
            var checked = BusinessChecks.scenarioResult();
            if (!checked.passed()) { lastAccepted = false; lastCode = checked.code(); }
        } catch (RuntimeException | Error failure) {
            for (Throwable t = failure; t != null; t = t.getCause()) if (t instanceof SppTestFailure known) throw known;
            lastAccepted = false; lastFailure = failure; lastCode = codeOf(failure);
        } finally {
            reply = app.mapper.valueToTree(request);
            var all = app.runtime.findQuantumJournalEntries();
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
        unitParticipants.merge(participant, new LinkedHashMap<>(values), (a, b) -> { a.putAll(b); return a; });
    }

    /** Runs the atomic service once on the given participants; later calls are no-ops. */
    public void run() {
        if (!unit || unitExecuted) return;
        unitExecuted = true;
        String qualified = resolveService(unitService);
        var service = DefaultServiceContainer.getInstance().getService(qualified);
        if (service instanceof com.servpp.service.runtime.GeneratedServiceKindProvider kind) {
            String k = String.valueOf(kind.getGeneratedServiceKind());
            if (service instanceof RepositoryWriteRuleProvider || k.contains("UPDATE") || k.contains("QUANTUM"))
                throw fail("unit test of " + unitService + " (" + k + "): update services write the store; test the scenario that "
                        + "uses it with a functional test", "an atomic check/calculate service", k);
        }
        unitRequest = buildRequest(qualified, new LinkedHashMap<String, Object>(unitParticipants));
        lastRequestLine = line;
        execute(qualified, unitRequest, true);
    }

    // ------------------------------------------------------------------ expectations
    public void expectAccepted() {
        run();
        if (!lastAccepted) throw fail("expect accepted", "accepted", "rejected " + lastCode);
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

    private JsonNode lookup(String root, String key, String path) {
        JsonNode base;
        if (unit) {
            base = reply == null ? null : participantNode(reply, root);
            if (base == null || base.isMissingNode()) throw fail("expect " + root + "." + path, "participant " + root + " of " + unitService,
                    "no such participant; have " + unitParticipants.keySet());
        } else if (root.equals("reply")) {
            if (reply == null) throw fail("expect reply." + path, "a reply", "no request has run yet");
            base = reply;
        } else base = storedEntity(root, key, path);
        JsonNode node = base;
        for (String part : path.split("\\.")) {
            if (node == null || node.isMissingNode() || node.isNull()) return node;
            node = part.matches("\\d+") ? node.path(Integer.parseInt(part)) : node.path(part);
        }
        return node;
    }

    private static JsonNode participantNode(JsonNode tree, String name) {
        var fields = tree.fieldNames();
        while (fields.hasNext()) { String f = fields.next(); if (f.equalsIgnoreCase(name)) return tree.get(f); }
        return null;
    }

    private JsonNode storedEntity(String entity, String key, String firstPath) {
        var store = ((JdbcObjectRepository) app.runtime.objectRepository()).getStore();
        var snapshots = new ArrayList<>(store.findByType(canonicalType(entity)));
        if (snapshots.isEmpty()) throw fail("expect " + entity + (key == null ? "" : " " + key) + "." + firstPath,
                "a stored " + entity, "no stored " + entity + " at all");
        JsonNode chosen = null; String objectId = null; int matches = 0;
        for (var snapshot : snapshots) {
            try {
                JsonNode payload = app.mapper.readTree(snapshot.payloadJson());
                if (key == null || snapshot.objectId().equals(key) || containsValue(payload, key)) {
                    if (chosen == null) { chosen = payload; objectId = snapshot.objectId(); }
                    matches++;
                }
            } catch (java.io.IOException bad) { throw new IllegalStateException(bad); }
        }
        if (chosen == null) throw fail("expect " + entity + " " + key + "." + firstPath, "a stored " + entity + " with key " + key,
                "stored keys: " + snapshots.stream().map(s -> s.objectId()).toList());
        if (matches > 1 && key == null) throw fail("expect " + entity + "." + firstPath, "one stored " + entity + "; name its key",
                matches + " stored");
        // quantum attributes live in the ledger, not in the snapshot
        String top = firstPath.split("\\.")[0];
        for (QuantumAttributeValue value : app.runtime.findCurrentQuantumValues()) {
            if (value.attributeId().equalsIgnoreCase(canonicalType(entity) + "." + top) && objectId.equals(value.objectId())) {
                ObjectNode copy = ((ObjectNode) chosen).deepCopy();
                copy.put(top, value.currentValue());
                return copy;
            }
        }
        return chosen;
    }

    private String canonicalType(String entity) {
        var store = ((JdbcObjectRepository) app.runtime.objectRepository()).getStore();
        for (var snapshot : store.findAll()) if (snapshot.objectType().equalsIgnoreCase(entity)) return snapshot.objectType();
        return entity;
    }

    private static boolean containsValue(JsonNode payload, String key) {
        var it = payload.elements();
        while (it.hasNext()) { JsonNode v = it.next(); if (v.isValueNode() && v.asText().equals(key)) return true; }
        return false;
    }

    private static boolean compare(JsonNode actual, String op, Object expected) {
        boolean missing = actual == null || actual.isMissingNode() || actual.isNull();
        if (expected == null) return op.equals("==") ? missing : !missing;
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
                               String toAttr, BigDecimal amount) {
        run();
        String statement = "expect transfer " + fromEntity + " " + fromKey + "." + fromAttr + " -> "
                + toEntity + " " + toKey + "." + toAttr + " : " + amount.toPlainString();
        boolean debit = false, credit = false;
        for (var entry : lastJournal) {
            if (matchesAttribute(entry, fromEntity, fromKey, fromAttr) && entry.getDeltaValue().compareTo(amount.negate()) == 0) debit = true;
            if (matchesAttribute(entry, toEntity, toKey, toAttr) && entry.getDeltaValue().compareTo(amount) == 0) credit = true;
        }
        if (!(debit && credit)) throw fail(statement, "journal: " + fromEntity + " " + fromKey + "." + fromAttr + " -" + amount.toPlainString()
                + ", " + toEntity + " " + toKey + "." + toAttr + " +" + amount.toPlainString(), "journal of the last request: " + journalText());
    }

    private boolean matchesAttribute(QuantumJournalEntry entry, String entity, String key, String attr) {
        return entry.getAttributeId().equalsIgnoreCase(entity + "." + attr)
                && (entry.getObjectId() == null || entry.getObjectId().equals(key) || entry.getObjectId().endsWith(key)
                || entry.getObjectId().contains(key));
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
        Set<String> transactions = new HashSet<>();
        for (var entry : lastJournal) transactions.add(entry.getTransactionId());
        if (transactions.size() != expected) throw fail("expect journal count " + expected, String.valueOf(expected),
                transactions.size() + " (" + journalText() + ")");
    }

    // ------------------------------------------------------------------ quantum conservation (E4)
    private Map<String, BigDecimal> totalsByGroup() {
        Map<String, BigDecimal> totals = new HashMap<>();
        for (var value : app.runtime.findCurrentQuantumValues())
            if (value.currentValue() != null) totals.merge(String.valueOf(value.groupId()), value.currentValue(), BigDecimal::add);
        return totals;
    }

    private void checkConservation(Map<String, BigDecimal> before, String when) {
        // 1. every committed quantum transaction nets to zero per group
        Map<String, BigDecimal> perGroup = new LinkedHashMap<>();
        for (var entry : lastJournal) perGroup.merge(entry.getTransactionId() + " group " + entry.getGroupId(), entry.getDeltaValue(), BigDecimal::add);
        for (var net : perGroup.entrySet())
            if (net.getValue().signum() != 0) throw new SppTestFailure(file, lastRequestLine,
                    "quantum conservation violated " + when, "net 0 in " + net.getKey(), "net " + net.getValue().toPlainString());
        // 2. the total of each quantum group is the same before and after the request
        var after = totalsByGroup();
        for (var group : after.entrySet()) {
            BigDecimal was = before.getOrDefault(group.getKey(), group.getValue());
            if (before.containsKey(group.getKey()) && was.compareTo(group.getValue()) != 0) throw new SppTestFailure(file, lastRequestLine,
                    "quantum conservation violated " + when, "total of group " + group.getKey() + " unchanged at " + was.toPlainString(),
                    "total " + group.getValue().toPlainString());
        }
    }

    /** Final automatic check (E4): every quantum transaction of the whole test nets to zero per group. */
    public void finish() {
        if (closed || !requested) return;
        Map<String, BigDecimal> perGroup = new LinkedHashMap<>();
        for (var entry : app.runtime.findQuantumJournalEntries())
            if (entry.getStatus() == QuantumEntanglementBoundary.Status.COMMITTED
                    && !baselineJournal.contains(entry.getTransactionId() + "#" + entry.getSequence()))
                perGroup.merge(entry.getTransactionId() + " group " + entry.getGroupId(), entry.getDeltaValue(), BigDecimal::add);
        for (var net : perGroup.entrySet())
            if (net.getValue().signum() != 0) throw new SppTestFailure(file, line,
                    "quantum conservation violated at the end of the test", "net 0 in " + net.getKey(), "net " + net.getValue().toPlainString());
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        app.close();
    }

    private static String rootMessage(Throwable failure) {
        Throwable t = failure;
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        return String.valueOf(t.getMessage());
    }
}
