package com.servpp.generator.hosted;

import com.servpp.amount.PrefabArtifact;
import com.servpp.calc.CalcBudget;
import com.servpp.calc.CalcNumbers;
import com.servpp.calc.CanonicalJson;
import com.servpp.pushdown.PushdownVerifier;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import com.servpp.calc.CalcTree;

import static com.servpp.calc.CalcTree.*;

/** Java source generator for the checked spp-calc/1 representation. */
public final class HostedJavaGenerator {
    public static final String VERSION = "7";

    public record Source(String className, String java) {
        public Path write(Path root) throws IOException {
            Path output = root.resolve(className.replace('.', '/') + ".java");
            Files.createDirectories(output.getParent());
            return Files.writeString(output, java);
        }
    }

    private record Value(String java, Map<String, Object> type) { }
    private record Member(int index, String java, Map<String, Object> type, boolean quantum, boolean nullable) { }
    private record Row(String java, Map<String, Member> fields) { }
    private record Reservation(String type, String initializer) { }

    private final boolean sinkBound;
    private final String participantClass;
    private final Map<String, Row> rows = new LinkedHashMap<>();
    private final Map<String, PrefabArtifact> prefabs;
    private final Map<String, String> literals = new LinkedHashMap<>();
    private final Map<String, String> prefabLiterals = new LinkedHashMap<>();
    private final Set<Map<String, Object>> ownedAppends = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Member> roundedProducts = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Member> roundingPlaces = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<Reservation> reservations = new ArrayList<>();
    private final StringBuilder source = new StringBuilder();
    private int depth = 1;
    private int locals;
    private boolean fixedExecution;

    private HostedJavaGenerator(Map<String, PrefabArtifact> prefabs, boolean sinkBound) {
        this.prefabs = prefabs;
        this.sinkBound = sinkBound;
        participantClass = sinkBound ? "HostedParticipant" : "HostedRow";
    }

    public static Source generate(String domain, Map<String, Object> calc, Map<String, Object> pool,
                                  Map<String, PrefabArtifact> prefabs) {
        return generate(domain, calc, pool, prefabs, Map.of());
    }

    public static Source generate(String domain, Map<String, Object> calc, Map<String, Object> pool,
                                  Map<String, PrefabArtifact> prefabs, Map<String, Object> sink) {
        PushdownVerifier.verify(calc, pool, CalcBudget.MAX_POOL_READ, CalcBudget.MAX_STEPS, CalcBudget.MAX_LEGS);
        String calcHash = hash(calc);
        String poolHash = hash(pool);
        // The slot cursor contract applies to collection queries. Scalar reads
        // keep the existing generated entry point and hosted SPI.
        var collections = CalcTree.<Map<String, Object>>list(calc, "parameters").stream()
                .filter(parameter -> "collection".equals(map(parameter, "type").get("kind")))
                .map(parameter -> text(parameter, "name")).collect(java.util.stream.Collectors.toSet());
        boolean sinkBound = !sink.isEmpty() && map(calc, "queries").values().stream()
                .anyMatch(query -> collections.contains(text(map(query), "target")));
        String inputHash = hash(sinkBound ? List.of(calcHash, poolHash, VERSION, sink) : List.of(calcHash, poolHash, VERSION));
        String pkg = "spp.gen.d" + escapeName(domain) + ".h" + inputHash.substring(0, 8);
        String name = "Unit_" + escapeName(text(calc, "name"));
        var usedPrefabs = new TreeMap<String, PrefabArtifact>();
        map(calc, "prefabs").forEach((key, hash) -> {
            var prefab = prefabs.get(key);
            if (prefab == null || !prefab.name().equals(key) || !prefab.hash().equals(hash))
                throw new IllegalArgumentException("Missing or mismatched prefab " + key);
            usedPrefabs.put(key, prefab);
        });
        var emitter = new HostedJavaGenerator(usedPrefabs, sinkBound);
        return new Source(pkg + "." + name, emitter.unit(pkg, name, calc, pool, calcHash, poolHash));
    }

    private static String hash(Object value) {
        return CanonicalJson.hash(CanonicalJson.encode(value));
    }

    private static String escapeName(String value) {
        // Hex escaping also disambiguates DSL identifiers that differ only in punctuation.
        return java.util.HexFormat.of().formatHex(value.getBytes(StandardCharsets.UTF_8));
    }

    private String unit(String pkg, String name, Map<String, Object> calc, Map<String, Object> pool,
                        String calcHash, String poolHash) {
        List<Map<String, Object>> parameters = list(calc, "parameters");
        for (var parameter : parameters) register(map(parameter, "type"));
        List<Map<String, Object>> body = list(calc, "body");
        collectTypes(body);
        findOwnedAppends(body);
        register(object("kind", "record", "name", text(pool, "entity"), "fields", map(pool, "fields")));

        source.append("package ").append(pkg).append(";\n\n")
                .append("import com.servpp.calc.*;\nimport com.servpp.hosted.spi.*;\n")
                .append("import java.math.BigDecimal;\nimport java.util.*;\n\n")
                .append("public final class ").append(name).append(" implements HostedUnit<").append(name).append(".Call> {\n");
        line("public String calcRef() { return " + literal(text(calc, "name") + "#" + calcHash) + "; }");
        line("public String poolRef() { return " + literal(text(pool, "name") + "#" + poolHash) + "; }");
        if (sinkBound) line("public boolean usesSlotParticipants() { return true; }");
        line("private static final Schema SCHEMA = new Schema();");
        line("public PoolSchema poolSchema() { return SCHEMA; }");
        block("public static final class Schema implements PoolSchema");
        line("public String reference() { return " + literal(text(pool, "name") + "#" + poolHash) + "; }");
        var poolFields = new TreeMap<>(map(pool, "fields"));
        block("public void encode(Map<String, Object> row, CanonicalWriter out)");
        line("out.raw(\"{\");");
        int poolSlot = 0;
        for (String field : poolFields.keySet()) {
            line("out.raw(" + literal((poolSlot == 0 ? "" : ",")
                    + new String(CanonicalJson.encode(field), StandardCharsets.UTF_8) + ":") + ");");
            line(participantClass + ".encodeField(row, " + poolSlot++ + ", " + literal(field) + ", out);");
        }
        line("out.raw(\"}\");");
        end();
        end();

        var scope = new LinkedHashMap<String, Value>();
        block("public static final class Call");
        if (sinkBound) line("private Scratch scratch;");
        for (var parameter : parameters) {
            String field = "p" + scope.size();
            String key = text(parameter, "name");
            var type = map(parameter, "type");
            scope.put(key, new Value("call." + field, type));
            line(javaType(type) + " " + field + ";");
        }
        end();
        block("public Call reserveCall()");
        line("var call = new Call();");
        if (sinkBound) line("call.scratch = new Scratch();");
        for (var parameter : parameters) {
            if (!"out".equals(parameter.get("mode"))) continue;
            var variable = scope.get(text(parameter, "name"));
            line(variable.java() + " = " + construct(variable.type()) + ";");
        }
        line("return call;");
        end();
        line("public Call bind(HostedInvocation tx) { return bindReserved(reserveCall(), tx); }");
        block("public Call bindReserved(Call call, HostedInvocation tx)");
        int parameterSlot = 0;
        for (var parameter : parameters) {
            String key = text(parameter, "name");
            var variable = scope.get(key);
            int slot = parameterSlot++;
            if ("out".equals(parameter.get("mode"))) continue;
            String value = "tx.parameter(" + slot + ", " + literal(key) + ")";
            line(variable.java() + " = " + bind(variable.type(), value, 0) + ";");
        }
        line("return call;");
        end();
        block("public void lockRead(Call call, String query, HostedInvocation tx)");
        block("switch (query)");
        new TreeMap<>(map(calc, "queries")).forEach((query, entry) -> {
            var declaration = map(entry);
            var target = scope.get(text(declaration, "target"));
            var operands = CalcTree.<Map<String, Object>>list(declaration, "terms").stream()
                    .map(term -> expr(map(term, "value"), scope)).toList();
            String operandArray = "new Object[]{" + String.join(", ", operands) + "}";
            String value;
            if ("collection".equals(target.type().get("kind"))) {
                var element = row(map(target.type(), "element"));
                value = (sinkBound ? "tx.lockParticipants(" : "tx.lockRows(") + element.java() + ".FACTORY, " + operandArray + ")";
            } else {
                value = bind(target.type(), "tx.lockRead(" + operandArray + ")", 0);
            }
            line("case " + literal(query) + " -> " + target.java() + " = " + value + ";");
        });
        line("default -> throw new IllegalArgumentException();");
        end();
        end();
        block("public void execute(Call call, HostedInvocation tx, CalcBudget budget)");
        statements(body, new HashMap<>(scope), null);
        end();
        fixedExecution = emitFixed(body, scope);
        if (fixedExecution) {
            line("public boolean supportsFixedPoint() { return true; }");
            if (reusableBindings(parameters, pool)) {
                line("public boolean supportsReusableBindings() { return true; }");
                block("public void releaseBindings(Call call)");
                if (sinkBound) line("call.scratch = null;");
                for (var parameter : parameters) {
                    var value = scope.get(text(parameter, "name"));
                    if ("in".equals(parameter.get("mode")) || poolRow(value.type(), text(pool, "entity")))
                        line(value.java() + " = null;");
                }
                end();
            }
        }
        block("public void results(Call call, HostedInvocation tx)");
        parameterSlot = 0;
        for (var parameter : parameters) {
            String key = text(parameter, "name");
            if (!"in".equals(parameter.get("mode"))) {
                var value = scope.get(key);
                if (poolRow(value.type(), text(pool, "entity")))
                    line("tx.poolResult(" + parameterSlot + ", " + literal(key) + ", " + value.java() + ");");
                else
                    line("tx.parameter(" + parameterSlot + ", " + literal(key) + ", " + participantClass + ".unwrap(" + value.java() + "));");
            }
            parameterSlot++;
        }
        end();
        block("public void encodeResults(Call call, CanonicalWriter out)");
        line("out.raw(\"{\");");
        boolean comma = false;
        for (var entry : new TreeMap<>(scope).entrySet()) {
            String key = entry.getKey();
            var parameter = parameters.stream().filter(item -> key.equals(item.get("name"))).findFirst().orElseThrow();
            var type = entry.getValue().type();
            if ("collection".equals(type.get("kind"))) type = map(type, "element");
            if ("in".equals(parameter.get("mode")) || text(pool, "entity").equals(type.get("name"))) continue;
            if (comma) line("out.raw(\",\");");
            line("out.string(" + literal(key) + ").raw(\":\").value(" + entry.getValue().java() + ");");
            comma = true;
        }
        line("out.raw(\"}\");");
        end();
        emitMatchUnit(name, parameters, scope, map(calc, "queries"));
        if (sinkBound) emitReservations();
        for (var row : rows.values()) emit(row);
        for (var prefab : prefabs.values()) emitPrefab(prefab);
        literals.forEach((value, symbol) -> line("private static final BigDecimal " + symbol
                + " = CalcNumbers.literal(" + literal(value) + ");"));
        prefabLiterals.forEach((value, symbol) -> line("private static final BigDecimal " + symbol
                + " = HostedNumbers.exactLiteral(" + literal(value) + ");"));
        source.append("}\n");
        return source.toString();
    }

    private void emitReservations() {
        block("private static final class Scratch");
        for (int i = 0; i < reservations.size(); i++) {
            var reservation = reservations.get(i);
            String field = "site" + i;
            line("private " + reservation.type() + " " + field + " = " + reservation.initializer() + ";");
            block(reservation.type() + " take" + i + "()");
            line("var value = " + field + ";");
            line(field + " = null;");
            line("return value == null ? " + reservation.initializer() + " : value;");
            end();
        }
        end();
    }

    private String reserve(Map<String, Object> type) {
        String initializer = construct(type);
        if (!sinkBound) return initializer;
        int index = reservations.size();
        reservations.add(new Reservation(javaType(type), initializer));
        return "(call.scratch == null ? " + initializer + " : call.scratch.take" + index + "())";
    }

    private void emitMatchUnit(String unit, List<Map<String, Object>> parameters, Map<String, Value> scope,
                               Map<String, Object> queries) {
        var targets = queries.values().stream().map(query -> text(map(query), "target")).distinct().toList();
        String locked = targets.size() == 1 ? targets.getFirst() : null;
        var inputs = new ArrayList<String>();
        var outputs = new ArrayList<String>();
        var results = new ArrayList<String>();
        for (var parameter : parameters) {
            String key = text(parameter, "name");
            var value = scope.get(key);
            String component = apiName("p_", key);
            String declaration = javaType(value.type()) + " " + component;
            if (!key.equals(locked) && !"out".equals(parameter.get("mode"))) inputs.add(declaration);
            if (!"in".equals(parameter.get("mode"))) {
                outputs.add(declaration);
                results.add(value.java());
            }
        }
        emitApiType("Command", inputs);
        emitApiType("Result", outputs);
        block("public static final class MatchUnit");
        line("private static final " + unit + " UNIT = new " + unit + "();");
        block("public Result execute(Command command, String query, HostedInvocation tx, CalcBudget budget)");
        line("var call = new Call();");
        for (var parameter : parameters) {
            String key = text(parameter, "name");
            var value = scope.get(key);
            if (key.equals(locked)) continue;
            String input = "out".equals(parameter.get("mode")) ? construct(value.type())
                    : "command." + apiName("p_", key) + "()";
            line(value.java() + " = " + input + ";");
        }
        line("UNIT.lockRead(call, query, tx);");
        line("UNIT.execute(call, tx, budget);");
        line("return new Result(" + String.join(", ", results) + ");");
        end();
        end();
    }

    private void emitApiType(String name, List<String> fields) {
        block("public static final class " + name);
        for (String field : fields) line("private final " + field + ";");
        block("public " + name + "(" + String.join(", ", fields) + ")");
        for (String field : fields) {
            String member = field.substring(field.lastIndexOf(' ') + 1);
            line("this." + member + " = " + member + ";");
        }
        end();
        for (String field : fields) {
            String member = field.substring(field.lastIndexOf(' ') + 1);
            line("public " + field + "() { return " + member + "; }");
        }
        end();
    }

    private static String apiName(String prefix, String name) {
        if (name.matches("[A-Za-z0-9]+")) return prefix + name;
        return prefix + "_" + escapeName(name);
    }

    private void emitStorageLayout(List<Map<String, Object>> types) {
        var scales = new ArrayList<String>();
        var enums = new ArrayList<String>();
        for (var type : types) {
            scales.add("integer".equals(type.get("kind")) || type.containsKey("precision")
                    ? Integer.toString(scale(type)) : "HostedStorage.Layout.REFERENCE");
            enums.add("enum".equals(type.get("kind"))
                    ? "new String[]{" + String.join(", ", CalcTree.<String>list(type, "members").stream()
                            .map(HostedJavaGenerator::literal).toList()) + "}" : "null");
        }
        line("private static final HostedStorage.Layout STORAGE = new HostedStorage.Layout(new int[]{"
                + String.join(", ", scales) + "}, new String[][]{" + String.join(", ", enums) + "});");
    }

    private void emitPrefab(PrefabArtifact prefab) {
        block("private static final class " + prefabClass(prefab));
        var parameters = new ArrayList<String>();
        for (int i = 0; i < prefab.parameters().size(); i++) parameters.add("BigDecimal p" + i);
        block("static BigDecimal apply(" + String.join(", ", parameters) + ")");
        line("return CalcNumbers.bounded(" + HostedPrefabRenderer.render(prefab, this::prefabLiteral) + ");");
        end();
        end();
    }

    private static String prefabClass(PrefabArtifact prefab) {
        return "Prefab_" + prefab.name() + "_" + prefab.hash().substring(0, 8);
    }

    private String prefabLiteral(String literal) {
        return prefabLiterals.computeIfAbsent(literal, ignored -> "PREFAB_NUMBER_" + prefabLiterals.size());
    }

    private void collectTypes(Object node) {
        switch (node) {
            case Map<?, ?> fields -> {
                if (fields.get("type") instanceof Map<?, ?> type) register(map(type));
                fields.values().forEach(this::collectTypes);
            }
            case List<?> list -> list.forEach(this::collectTypes);
            case null -> { }
            default -> { }
        }
    }

    private void register(Map<String, Object> type) {
        if ("collection".equals(type.get("kind"))) register(map(type, "element"));
        if (!"record".equals(type.get("kind")) || !type.containsKey("fields")) return;
        String name = text(type, "name");
        if (rows.containsKey(name)) return;
        var members = new LinkedHashMap<String, Member>();
        rows.put(name, new Row("Row_" + escapeName(name), members));
        new TreeMap<>(map(type, "fields")).forEach((field, declaration) -> {
            var typeOfField = map(map(declaration), "type");
            members.put(field, new Member(members.size(), "f" + members.size(), typeOfField,
                    "quantum".equals(map(declaration).get("storage")), Boolean.TRUE.equals(map(declaration).get("nullable"))));
            register(typeOfField);
            if ("association".equals(typeOfField.get("kind")) && typeOfField.containsKey("fields")) {
                register(object("kind", "record", "name", text(typeOfField, "entity"),
                        "fields", map(typeOfField, "fields")));
            }
        });
    }

    private Row row(Map<String, Object> type) {
        String name = text(type, "association".equals(type.get("kind")) ? "entity" : "name");
        var row = rows.get(name);
        if (row == null) throw new IllegalArgumentException("Missing checked participant " + name);
        return row;
    }

    private String javaType(Map<String, Object> type) {
        return switch (text(type, "kind")) {
            case "decimal", "integer" -> "BigDecimal";
            case "boolean" -> "Boolean";
            case "enum", "string" -> "String";
            case "record", "association" -> row(type).java();
            case "collection" -> "List<" + javaType(map(type, "element")) + ">";
            case "null" -> "Object";
            default -> throw new IllegalArgumentException("Unknown checked type " + type);
        };
    }

    private static boolean poolRow(Map<String, Object> type, String entity) {
        if ("collection".equals(type.get("kind"))) type = map(type, "element");
        return "record".equals(type.get("kind")) && entity.equals(type.get("name"));
    }

    private boolean reusableBindings(List<Map<String, Object>> parameters, Map<String, Object> pool) {
        String entity = text(pool, "entity");
        for (Object declaration : map(pool, "fields").values()) {
            var type = map(map(declaration), "type");
            if (!scalar(type) && !"association".equals(type.get("kind"))) return false;
        }
        for (var parameter : parameters) {
            if ("in".equals(parameter.get("mode"))) continue;
            var type = map(parameter, "type");
            if (poolRow(type, entity)) continue;
            if (!independentOutput(type, entity)) return false;
        }
        return true;
    }

    private static boolean independentOutput(Map<String, Object> type, String entity) {
        if (scalar(type)) return true;
        if ("collection".equals(type.get("kind"))) return independentOutput(map(type, "element"), entity);
        if (!"record".equals(type.get("kind")) || poolRow(type, entity) || !type.containsKey("fields")) return false;
        // Only pool rows and position roles with quantum fields can be borrowed.
        for (var field : map(type, "fields").values()) {
            var declaration = map(field);
            if ("quantum".equals(declaration.get("storage")) || !independentOutput(map(declaration, "type"), entity))
                return false;
        }
        return true;
    }

    private String bind(Map<String, Object> type, String expression, int nesting) {
        return switch (text(type, "kind")) {
            case "record", "association" -> (sinkBound ? "HostedParticipant.bind(tx, " : "HostedRow.row(tx, ") + expression + ", " + row(type).java() + ".FACTORY)";
            case "collection" -> {
                var element = map(type, "element");
                String kind = text(element, "kind");
                if ("record".equals(kind) || "association".equals(kind)) {
                    yield (sinkBound ? "HostedParticipant.bindList(tx, " : "HostedRow.rows(tx, ") + expression + ", " + row(element).java() + ".FACTORY)";
                }
                String value = "v" + nesting;
                String java = javaType(element);
                yield participantClass + ".list(" + expression + ", new java.util.function.Function<Object, " + java + ">() { "
                        + "public " + java + " apply(Object " + value + ") { return "
                        + bind(element, value, nesting + 1) + "; } })";
            }
            default -> "(" + javaType(type) + ") " + expression;
        };
    }

    private String construct(Map<String, Object> type) {
        return "collection".equals(type.get("kind")) ? "new ArrayList<>()" : row(type).java() + ".create()";
    }

    private static boolean scalar(Map<String, Object> type) {
        return switch (text(type, "kind")) {
            case "record", "association", "collection" -> false;
            default -> true;
        };
    }

    private static boolean compact(Map<String, Object> type) {
        return "integer".equals(type.get("kind")) || type.containsKey("precision") && integer(type, "precision") <= 18;
    }

    private static int scale(Map<String, Object> type) {
        return type.containsKey("scale") ? integer(type, "scale") : 0;
    }

    private void emit(Row row) {
        block("public static final class " + row.java() + " extends " + participantClass);
        emitStorageLayout(row.fields().values().stream().map(Member::type).toList());
        line("private static final String[] NAMES = new String[]{" + String.join(", ", row.fields().keySet().stream()
                .map(HostedJavaGenerator::literal).toList()) + "};");
        line("static final java.util.function.Function<Map<String, Object>, " + row.java()
                + "> FACTORY = new java.util.function.Function<>() {");
        depth++;
        line("public " + row.java() + " apply(Map<String, Object> values) { return new " + row.java() + "(values); }");
        depth--;
        line("};");
        int slots = 0;
        for (var entry : row.fields().entrySet()) {
            var field = entry.getValue();
            if (field.quantum()) {
                line("static final HostedAttribute Q_" + field.java() + " = new HostedAttribute(" + slots++
                        + ", " + literal(entry.getKey()) + ", " + integer(field.type(), "precision")
                        + ", " + scale(field.type()) + ", " + field.index() + ");");
            }
            if (compact(field.type())) {
                line("private long " + field.java() + ";");
                line("private boolean " + field.java() + "Present;");
                if (scale(field.type()) != 0) line("private int " + field.java() + "Scale;");
            } else if (scalar(field.type()) && !lazyFixed(field.type())) {
                line("private " + javaType(field.type()) + " " + field.java() + ";");
                if ("enum".equals(field.type().get("kind"))) {
                    var members = CalcTree.<String>list(field.type(), "members");
                    line("private static final String[] " + field.java() + "Members = new String[]{"
                            + String.join(", ", members.stream().map(HostedJavaGenerator::literal).toList()) + "};");
                }
            }
        }
        block("public " + row.java() + "(Map<String, Object> values)");
        line("super(values, " + slots + ");");
        line("reload();");
        end();
        block("public void reload()");
        String read = sinkBound ? "readScalar(" : "read(";
        row.fields().forEach((key, field) -> {
            if (compact(field.type())) {
                String member = field.java();
                int scale = scale(field.type());
                line(member + " = readCompact(" + address(field, key) + ", " + scale + ");");
                block("if (" + member + " == Long.MIN_VALUE)");
                line(member + "Load((BigDecimal) " + read + address(field, key) + "));");
                end();
                block("else");
                line(member + "Present = true;");
                if (scale != 0) line(member + "Scale = " + scale + ";");
                end();
            }
            else if ("enum".equals(field.type().get("kind"))) {
                String member = field.java();
                line("int " + member + "Ordinal = readOrdinal(" + address(field, key) + ", " + member + "Members);");
                line(member + " = " + member + "Ordinal < 0 ? (String) " + read + address(field, key)
                        + ") : " + member + "Members[" + member + "Ordinal];");
            } else if (scalar(field.type()) && !lazyFixed(field.type())) {
                line(field.java() + " = (" + javaType(field.type()) + ") " + read + address(field, key) + ");");
            }
        });
        end();
        block("public static " + row.java() + " create()");
        line("var values = emptyValues(NAMES, STORAGE);");
        row.fields().forEach((key, field) -> {
            if (field.quantum()) line("initializeQuantum(values, " + address(field, key)
                    + (fixedExecution ? ", " + scale(field.type()) : "") + ");");
        });
        line("return new " + row.java() + "(values);");
        end();
        row.fields().forEach((key, member) -> emitField(key, member));
        block("public void encode(CanonicalWriter out)");
        line("out.raw(\"{\");");
        if (!row.fields().isEmpty()) line("boolean comma = false;");
        row.fields().forEach((key, member) -> {
            block("if (has(" + address(member, key) + "))");
            line("if (comma) out.raw(\",\");");
            line("out.string(" + literal(key) + ").raw(\":\");");
            String field = member.java();
            if (compact(member.type())) {
                String scale = scale(member.type()) == 0 ? "0" : field + "Scale";
                line("if (" + field + "Present) out.decimal(" + field + ", " + scale + ");");
                line("else out.raw(\"null\");");
            } else {
                line(participantClass + ".encodeField(values(), " + address(member, key) + ", out);");
            }
            line("comma = true;");
            end();
        });
        line("out.raw(\"}\");");
        end();
        end();
    }

    private static String address(Member field, String key) {
        return field.index() + ", " + literal(key);
    }

    private void emitField(String key, Member member) {
        var type = member.type();
        String field = member.java();
        String java = javaType(type);
        boolean compact = compact(type);
        if (compact) {
            block("private void " + field + "Load(BigDecimal decimal)");
            line(field + "Present = decimal != null;");
            block("if (" + field + "Present)");
            line(field + " = HostedNumbers.unscaled(decimal);");
            if (scale(type) != 0) line(field + "Scale = decimal.scale();");
            end();
            end();
            String actualScale = scale(type) == 0 ? "0" : field + "Scale";
            block("BigDecimal " + field + "Multiply(BigDecimal other)");
            line("return HostedNumbers.multiplyCompact(other, " + field + ", " + actualScale + ", " + field + "Present);");
            end();
            if (roundedProducts.contains(member)) {
                block("BigDecimal " + field + "RoundUpProduct(BigDecimal other, long places)");
                line("return HostedNumbers.roundUpCompactProduct(other, " + field + ", " + actualScale + ", "
                        + field + "Present, places);");
                end();
            }
            if (roundingPlaces.contains(member)) {
                block("long " + field + "Units()");
                line("if (!" + field + "Present) throw null;");
                line("return " + field + ";");
                end();
            }
        }
        block(java + " " + field + "(HostedInvocation tx)");
        if (compact) {
            String scale = scale(type) == 0 ? "0" : field + "Scale";
            line("return " + field + "Present ? BigDecimal.valueOf(" + field + ", " + scale + ") : null;");
        } else if (lazyFixed(type)) {
            line("return (BigDecimal) " + (sinkBound ? "readScalar(" : "read(") + address(member, key) + ");");
        } else if (scalar(type)) line("return " + field + ";");
        else {
            line("return " + bind(type, "read(" + address(member, key) + ")", 0) + ";");
        }
        end();
        block("void " + field + "(" + java + " value)");
        line("value = " + store(type, "value") + ";");
        if (compact) line(field + "Load(value);");
        else if (scalar(type) && !lazyFixed(type)) line("this." + field + " = value;");
        line((sinkBound && scalar(type) ? "writeScalar(" : "write(") + address(member, key) + ", value);");
        end();
        if (fixedExecution && fixedField(type)) {
            line("long " + field + "Fixed() { return readFixed(" + address(member, key) + ", "
                    + scale(type) + "); }");
            block("void " + field + "Fixed(long units)");
            line("writeFixed(" + address(member, key) + ", units, " + scale(type) + ");");
            if (compact) {
                line(field + " = units;");
                line(field + "Present = true;");
                if (scale(type) != 0) line(field + "Scale = " + scale(type) + ";");
            }
            end();
        }
        String getter = apiName("get_", key);
        if (scalar(type)) {
            line("public " + java + " " + getter + "() { return " + field + "((HostedInvocation) null); }");
        } else {
            line("public " + java + " " + getter + "(HostedInvocation tx) { return " + field + "(tx); }");
        }
        line("public void " + apiName("set_", key) + "(" + java + " value) { " + field + "(value); }");
    }

    private static String store(Map<String, Object> type, String value) {
        if ("integer".equals(type.get("kind"))) return "HostedNumbers.integer(" + value + ")";
        if (!"decimal".equals(type.get("kind"))) return value;
        if (type.containsKey("precision")) return "CalcNumbers.storage(" + value + ", "
                + integer(type, "precision") + ", " + scale(type) + ", false)";
        return "CalcNumbers.bounded(" + value + ")";
    }

    private static String storeExpression(Map<String, Object> type, String value) {
        return "decimal".equals(type.get("kind")) && !type.containsKey("precision") ? value : store(type, value);
    }

    private Value path(Map<String, Value> scope, List<String> path) {
        var value = scope.get(path.getFirst());
        for (int i = 1; i < path.size(); i++) {
            var member = row(value.type()).fields().get(path.get(i));
            value = new Value(value.java() + "." + member.java() + "(tx)", member.type());
        }
        return value;
    }

    private void assign(Map<String, Value> scope, List<String> target, String value) {
        if (target.size() == 1) {
            var variable = scope.get(target.getFirst());
            line(variable.java() + " = " + storeExpression(variable.type(), value) + ";");
        } else {
            var owner = path(scope, target.subList(0, target.size() - 1));
            var member = row(owner.type()).fields().get(target.getLast());
            line(owner.java() + "." + member.java() + "(" + value + ");");
        }
    }

    // Only a fresh local which has not escaped can change membership in place.
    // Each branch or loop is scanned as a whole because its statements can run
    // repeatedly or in a different order than the top-level statements.
    private void findOwnedAppends(List<Map<String, Object>> body) {
        for (int i = 0; i < body.size(); i++) {
            var declaration = body.get(i);
            if (!"let".equals(declaration.get("op"))
                    || !"collection".equals(map(declaration, "type").get("kind"))
                    || !"new".equals(map(declaration, "value").get("kind"))) continue;
            String local = text(declaration, "name");
            for (int next = i + 1; next < body.size(); next++) {
                var appends = new ArrayList<Map<String, Object>>();
                if (!collectOwnedAppends(body.get(next), local, appends)) break;
                ownedAppends.addAll(appends);
            }
        }
    }

    private static boolean collectOwnedAppends(Object node, String local, List<Map<String, Object>> appends) {
        if (node instanceof List<?> items) {
            for (var item : items)
                if (!collectOwnedAppends(item, local, appends)) return false;
        } else if (node instanceof Map<?, ?> object) {
            if (object.get("op") instanceof String op && switch (op) {
                case "let", "for" -> local.equals(object.get("name"));
                default -> false;
            }) return false;
            if (List.of(local).equals(object.get("target"))) {
                if ("append".equals(object.get("op"))) {
                    appends.add(map(object));
                    return collectOwnedAppends(object.get("value"), local, appends);
                }
                if ("set".equals(object.get("op")) && object.get("value") instanceof Map<?, ?> value
                        && "append".equals(value.get("kind")) && value.get("target") instanceof Map<?, ?> target
                        && "ref".equals(target.get("kind")) && List.of(local).equals(target.get("path"))) {
                    appends.add(map(object));
                    return collectOwnedAppends(value.get("value"), local, appends);
                }
            }
            for (var entry : object.entrySet()) {
                var child = entry.getValue();
                if (("source".equals(entry.getKey()) || "path".equals(entry.getKey())
                        || "target".equals(entry.getKey()))
                        && child instanceof List<?> path && !path.isEmpty() && local.equals(path.getFirst()))
                    return false;
                if (!collectOwnedAppends(child, local, appends)) return false;
            }
        }
        return true;
    }

    private boolean statements(List<Map<String, Object>> body, Map<String, Value> scope, String loop) {
        for (var node : body) {
            line("budget.step();");
            switch (text(node, "op")) {
                case "let" -> {
                    var type = map(node, "type");
                    String value = expr(map(node, "value"), scope);
                    String local = "local" + locals++;
                    line(javaType(type) + " " + local + " = " + storeExpression(type, value) + ";");
                    scope.put(text(node, "name"), new Value(local, type));
                }
                case "set" -> {
                    List<String> target = list(node, "target");
                    var value = map(node, "value");
                    if (ownedAppends.contains(node))
                        appendOwned(path(scope, target), expr(map(value, "value"), scope));
                    else assign(scope, target, expr(value, scope));
                }
                case "if" -> {
                    block("if (" + expr(map(node, "test"), scope) + ")");
                    boolean thenBreaks = statements(list(node, "then"), new HashMap<>(scope), loop);
                    end();
                    List<Map<String, Object>> no = list(node, "else");
                    if (!no.isEmpty()) {
                        block("else");
                        boolean elseBreaks = statements(no, new HashMap<>(scope), loop);
                        end();
                        if (thenBreaks && elseBreaks) return true;
                    }
                }
                case "require" -> line("if (!(" + expr(map(node, "cond"), scope)
                        + ")) throw new CalcRejection(" + literal(text(node, "code")) + ");");
                case "for" -> {
                    var from = path(scope, list(node, "source"));
                    var element = map(from.type(), "element");
                    String id = "local" + locals++;
                    String label = "loop" + locals++;
                    String collection = "source" + locals++;
                    line("var " + collection + " = " + from.java() + ";");
                    block("if (" + collection + " != null)");
                    block(label + ": for (" + javaType(element) + " " + id + " : " + participantClass + ".loopSnapshot(" + collection + "))");
                    var inner = new HashMap<>(scope);
                    inner.put(text(node, "name"), new Value(id, element));
                    statements(list(node, "body"), inner, label);
                    end();
                    end();
                }
                case "break" -> {
                    line("break " + loop + ";");
                    return true;
                }
                case "append" -> {
                    List<String> target = list(node, "target");
                    String collection = path(scope, target).java();
                    String item = expr(map(node, "value"), scope);
                    if (ownedAppends.contains(node)) appendOwned(path(scope, target), item);
                    else assign(scope, target, append(collection, item));
                }
                case "transfer" -> line((sinkBound ? "tx.transferParticipants(" : "tx.transfer(") + endpoint(scope, list(node, "from")) + ", "
                        + endpoint(scope, list(node, "to")) + ", " + expr(map(node, "amount"), scope) + ");");
                default -> throw new IllegalArgumentException("Unknown checked statement " + node.get("op"));
            }
        }
        return false;
    }

    private record FixedValue(String java, int scale) {
        FixedValue(String java) { this(java, -1); }

        boolean numeric() { return scale >= 0; }

        String atScale(int target) {
            if (!numeric()) throw new UnsupportedFixed();
            return scale == target ? java : "HostedNumbers.fixedScale(" + java + ", " + scale + ", " + target + ")";
        }
    }

    private static final class UnsupportedFixed extends RuntimeException { }

    private static boolean numeric(Map<String, Object> type) {
        return "decimal".equals(type.get("kind")) || "integer".equals(type.get("kind"));
    }

    private boolean lazyFixed(Map<String, Object> type) {
        return fixedExecution && fixedField(type) && !compact(type);
    }

    private static boolean fixedField(Map<String, Object> type) {
        return "integer".equals(type.get("kind")) || "decimal".equals(type.get("kind")) && type.containsKey("scale");
    }

    private boolean emitFixed(List<Map<String, Object>> body, Map<String, Value> scope) {
        int scale = rows.values().stream().flatMap(row -> row.fields().values().stream())
                .mapToInt(member -> scale(member.type())).max().orElse(0);
        if (scale > 18 || scale == 0) return false;
        int position = source.length();
        int indentation = depth;
        try {
            block("public void executeFixed(Call call, HostedInvocation tx, CalcBudget budget)");
            fixedStatements(body, new HashMap<>(scope), null, scale);
            end();
            return true;
        } catch (UnsupportedFixed unsupported) {
            source.setLength(position);
            depth = indentation;
            reservations.clear();
            return false;
        }
    }

    private boolean fixedStatements(List<Map<String, Object>> body, Map<String, Value> scope, String loop, int scale) {
        for (var node : body) {
            line("budget.step();");
            switch (text(node, "op")) {
                case "let" -> {
                    var type = map(node, "type");
                    var value = fixedExpression(map(node, "value"), scope, scale);
                    String local = "local" + locals++;
                    line((numeric(type) ? "long" : javaType(type)) + " " + local + " = "
                            + fixedStore(type, value, scale) + ";");
                    scope.put(text(node, "name"), new Value(local, type));
                }
                case "set", "append" -> {
                    List<String> target = list(node, "target");
                    var value = map(node, "value");
                    if (ownedAppends.contains(node)) {
                        var item = "append".equals(node.get("op")) ? value : map(value, "value");
                        var entry = fixedExpression(item, scope, scale);
                        if (entry.numeric()) throw new UnsupportedFixed();
                        appendOwned(path(scope, target), entry.java());
                    } else if (!emitFixedFieldAppend(node, target, value, scope, scale)) {
                        var result = fixedExpression(value, scope, scale);
                        if ("append".equals(node.get("op"))) {
                            if (result.numeric()) throw new UnsupportedFixed();
                            result = new FixedValue(append(path(scope, target).java(), result.java()));
                        }
                        fixedAssign(scope, target, result, scale);
                    }
                }
                case "if" -> {
                    block("if (" + fixedExpression(map(node, "test"), scope, scale).java() + ")");
                    boolean terminal = fixedStatements(list(node, "then"), new HashMap<>(scope), loop, scale);
                    end();
                    List<Map<String, Object>> alternative = list(node, "else");
                    if (!alternative.isEmpty()) {
                        block("else");
                        boolean otherTerminal = fixedStatements(alternative, new HashMap<>(scope), loop, scale);
                        end();
                        if (terminal && otherTerminal) return true;
                    }
                }
                case "require" -> line("if (!(" + fixedExpression(map(node, "cond"), scope, scale).java()
                        + ")) throw new CalcRejection(" + literal(text(node, "code")) + ");");
                case "for" -> {
                    var from = path(scope, list(node, "source"));
                    var type = map(from.type(), "element");
                    if (numeric(type)) throw new UnsupportedFixed();
                    String item = "local" + locals++;
                    String label = "loop" + locals++;
                    String collection = "source" + locals++;
                    line("var " + collection + " = " + from.java() + ";");
                    block("if (" + collection + " != null)");
                    String snapshot = "snapshot" + locals++;
                    String index = "index" + locals++;
                    line("var " + snapshot + " = " + participantClass + ".loopSnapshot(" + collection + ");");
                    block(label + ": for (int " + index + " = 0; " + participantClass + ".loopHas(" + snapshot
                            + ", " + index + "); " + index + "++)");
                    line("var " + item + " = " + snapshot + ".get(" + index + ");");
                    var inner = new HashMap<>(scope);
                    inner.put(text(node, "name"), new Value(item, type));
                    fixedStatements(list(node, "body"), inner, label, scale);
                    end();
                    end();
                }
                case "break" -> {
                    line("break " + loop + ";");
                    return true;
                }
                case "transfer" -> {
                    var amount = fixedExpression(map(node, "amount"), scope, scale);
                    if (!amount.numeric()) throw new UnsupportedFixed();
                    line((sinkBound ? "tx.transferParticipantsFixed(" : "tx.transferFixed(") + endpoint(scope, list(node, "from")) + ", "
                            + endpoint(scope, list(node, "to")) + ", " + amount.java() + ", " + amount.scale() + ");");
                }
                default -> throw new UnsupportedFixed();
            }
        }
        return false;
    }

    private boolean emitFixedFieldAppend(Map<String, Object> node, List<String> target,
                                         Map<String, Object> value, Map<String, Value> scope, int scale) {
        if (target.size() != 2) return false;
        Map<String, Object> item;
        if ("append".equals(node.get("op"))) {
            item = value;
        } else {
            if (!"append".equals(value.get("kind"))) return false;
            var previous = map(value, "target");
            if (!"ref".equals(previous.get("kind")) || !target.equals(previous.get("path"))) return false;
            item = map(value, "value");
        }
        var owner = scope.get(target.getFirst());
        var field = row(owner.type()).fields().get(target.getLast());
        if (!"collection".equals(field.type().get("kind"))) return false;
        var element = map(field.type(), "element");
        if (!"record".equals(element.get("kind")) && !"association".equals(element.get("kind"))) return false;
        var entry = fixedExpression(item, scope, scale);
        if (entry.numeric()) return false;
        line(participantClass + ".appendField(" + owner.java() + ", " + address(field, target.getLast())
                + ", " + entry.java() + ", budget);");
        return true;
    }

    private void fixedAssign(Map<String, Value> scope, List<String> target, FixedValue value, int scale) {
        if (target.size() == 1) {
            var local = scope.get(target.getFirst());
            if (numeric(local.type()) && local.java().startsWith("call.")) throw new UnsupportedFixed();
            line(local.java() + " = " + fixedStore(local.type(), value, scale) + ";");
            return;
        }
        if (target.size() > 2) throw new UnsupportedFixed();
        var owner = scope.get(target.getFirst());
        var field = row(owner.type()).fields().get(target.getLast());
        if (numeric(field.type()) && !fixedField(field.type())) throw new UnsupportedFixed();
        line(owner.java() + "." + field.java() + (numeric(field.type()) ? "Fixed" : "")
                + "(" + fixedStore(field.type(), value, scale) + ");");
    }

    private static String fixedStore(Map<String, Object> type, FixedValue value, int scale) {
        if (!numeric(type)) {
            if (value.numeric()) throw new UnsupportedFixed();
            return value.java();
        }
        String units = value.atScale(localScale(type, scale));
        return type.containsKey("precision") && integer(type, "precision") < 19
                ? "HostedNumbers.fixedStorage(" + units + ", " + integer(type, "precision") + ")" : units;
    }

    private static int localScale(Map<String, Object> type, int scale) {
        return fixedField(type) ? scale(type) : scale;
    }

    private FixedValue fixedExpression(Map<String, Object> node, Map<String, Value> scope, int scale) {
        return switch (text(node, "kind")) {
            case "literal" -> {
                if (node.get("value") == null || !numeric(map(node, "type"))) yield new FixedValue(expr(node, scope));
                try {
                    var number = CalcNumbers.literal(text(node, "value"));
                    int places = Math.max(0, number.scale());
                    yield new FixedValue(number.setScale(places).longValueExact() + "L", places);
                } catch (ArithmeticException wide) {
                    throw new UnsupportedFixed();
                }
            }
            case "ref" -> {
                List<String> fields = list(node, "path");
                var value = path(scope, fields);
                if (!numeric(value.type())) yield new FixedValue(value.java());
                if (fields.size() == 1) {
                    if (value.java().startsWith("call.")) throw new UnsupportedFixed();
                    yield new FixedValue(value.java(), localScale(value.type(), scale));
                }
                if (!fixedField(value.type())) throw new UnsupportedFixed();
                var owner = path(scope, fields.subList(0, fields.size() - 1));
                var field = row(owner.type()).fields().get(fields.getLast());
                yield new FixedValue(owner.java() + "." + field.java() + "Fixed()", scale(field.type()));
            }
            case "binary" -> fixedBinary(text(node, "op"), fixedExpression(map(node, "left"), scope, scale),
                    fixedExpression(map(node, "right"), scope, scale), scale);
            case "unary" -> {
                var item = fixedExpression(map(node, "value"), scope, scale);
                yield switch (text(node, "op")) {
                    case "!" -> new FixedValue("!(" + item.java() + ")");
                    case "+" -> item;
                    case "-" -> new FixedValue("HostedNumbers.fixedSubtract(0, " + item.java() + ")", item.scale());
                    default -> throw new UnsupportedFixed();
                };
            }
            case "call" -> fixedPrefab(node, scope, scale);
            case "new" -> new FixedValue(reserve(map(node, "type")));
            case "append" -> {
                var collection = fixedExpression(map(node, "target"), scope, scale);
                var item = fixedExpression(map(node, "value"), scope, scale);
                if (collection.numeric() || item.numeric()) throw new UnsupportedFixed();
                yield new FixedValue(append(collection.java(), item.java()));
            }
            default -> throw new UnsupportedFixed();
        };
    }

    private static FixedValue fixedBinary(String op, FixedValue left, FixedValue right, int scale) {
        if (!left.numeric() && !right.numeric()) return new FixedValue(binary(op, left.java(), right.java()));
        if (!left.numeric() || !right.numeric()) throw new UnsupportedFixed();
        if ("*".equals(op)) {
            int productScale = Math.min(left.scale() + right.scale(), scale);
            return new FixedValue("HostedNumbers.fixedProduct(" + left.java() + ", " + left.scale() + ", "
                    + right.java() + ", " + right.scale() + ", " + productScale + ")", productScale);
        }
        int common = Math.max(left.scale(), right.scale());
        String a = left.atScale(common);
        String b = right.atScale(common);
        return switch (op) {
            case "+", "-" -> new FixedValue("HostedNumbers." + ("+".equals(op) ? "fixedAdd" : "fixedSubtract")
                    + "(" + a + ", " + b + ")", common);
            case "<", "<=", ">", ">=", "==", "!=" -> new FixedValue("(" + a + " " + op + " " + b + ")");
            default -> throw new UnsupportedFixed();
        };
    }

    private FixedValue fixedPrefab(Map<String, Object> node, Map<String, Value> scope, int scale) {
        var prefab = prefabs.get(text(node, "name"));
        if (prefab == null) throw new UnsupportedFixed();
        var product = HostedPrefabRenderer.roundedProduct(prefab);
        if (product == null || !"UP".equals(product.mode())
                || product.left() != 0 || product.right() != 1 || product.places() != 2)
            throw new UnsupportedFixed();
        List<Map<String, Object>> args = list(node, "args");
        var left = fixedExpression(args.get(0), scope, scale);
        var right = fixedExpression(args.get(1), scope, scale);
        var places = fixedExpression(args.get(2), scope, scale);
        if (!left.numeric() || !right.numeric()) throw new UnsupportedFixed();
        return new FixedValue("HostedNumbers.fixedRoundUpProduct(" + left.java() + ", " + left.scale() + ", "
                + right.java() + ", " + right.scale() + ", " + places.atScale(0) + ", " + scale + ")", scale);
    }

    private String endpoint(Map<String, Value> scope, List<String> path) {
        var owner = path(scope, path.subList(0, path.size() - 1));
        var row = row(owner.type());
        return owner.java() + ", " + row.java() + ".Q_" + row.fields().get(path.getLast()).java();
    }

    private String expr(Map<String, Object> node, Map<String, Value> scope) {
        return switch (text(node, "kind")) {
            case "literal" -> switch (node.get("value")) {
                case String value when "decimal".equals(map(node, "type").get("kind")) ->
                        literals.computeIfAbsent(value, ignored -> "NUMBER_" + literals.size());
                case String value -> literal(value);
                case Boolean value -> value.toString();
                case null -> "null";
                default -> throw new IllegalArgumentException("Unknown checked literal " + node);
            };
            case "ref" -> {
                List<String> fields = list(node, "path");
                var value = path(scope, fields);
                // Parameter and participant reads are checked at the expression boundary.
                // Numeric locals have already been checked by the expression assigning them.
                boolean local = fields.size() == 1 && !value.java().startsWith("call.");
                yield !local && "BigDecimal".equals(javaType(value.type()))
                        ? "CalcNumbers.bounded(" + value.java() + ")" : value.java();
            }
            case "unary" -> {
                String value = expr(map(node, "value"), scope);
                yield switch (text(node, "op")) {
                    case "-" -> "(" + value + ").negate()";
                    case "+" -> value;
                    case "!" -> "!(" + value + ")";
                    default -> throw new IllegalArgumentException("Unknown checked unary operator");
                };
            }
            case "binary" -> {
                String op = text(node, "op");
                String left = expr(map(node, "left"), scope);
                String right = expr(map(node, "right"), scope);
                // Both operands were checked by their emitters. Check the result after
                // invoking the exact operation directly, without a runtime operator switch.
                yield switch (op) {
                    case "+", "-", "*" -> {
                        String method = switch (op) {
                            case "+" -> "add";
                            case "-" -> "subtract";
                            default -> "multiply";
                        };
                        yield "HostedNumbers." + method + "(" + left + ", " + right + ")";
                    }
                    default -> binary(op, left, right);
                };
            }
            case "call" -> call(node, scope);
            case "new" -> construct(map(node, "type"));
            case "append" -> append(expr(map(node, "target"), scope), expr(map(node, "value"), scope));
            default -> throw new IllegalArgumentException("Unknown checked expression " + node.get("kind"));
        };
    }

    static String binary(String op, String left, String right) {
        return switch (op) {
            case "&&", "||" -> "((" + left + ") " + op + " (" + right + "))";
            case "<", "<=", ">", ">=" -> "(" + left + ".compareTo(" + right + ") " + op + " 0)";
            case "==" -> "HostedNumbers.equal(" + left + ", " + right + ")";
            case "!=" -> "!HostedNumbers.equal(" + left + ", " + right + ")";
            default -> "CalcNumbers.binary(" + literal(op) + ", " + left + ", " + right + ")";
        };
    }

    private String call(Map<String, Object> node, Map<String, Value> scope) {
        String name = text(node, "name");
        List<Map<String, Object>> arguments = list(node, "args");
        var values = arguments.stream().map(arg -> expr(arg, scope)).toList();
        String first = values.getFirst();
        return switch (name) {
            case "abs" -> first + ".abs()";
            case "min", "max" -> first + "." + name + "(" + values.get(1) + ")";
            case "roundUp", "roundDown", "roundHalfUp", "roundHalfEven", "floor", "ceil" -> {
                String mode = "java.math.RoundingMode." + CalcNumbers.rounding(name);
                var input = arguments.getFirst();
                if (values.size() == 2 && "binary".equals(input.get("kind")) && "/".equals(input.get("op"))) {
                    yield "HostedNumbers.divideRounded(" + values.get(1) + ", " + expr(map(input, "left"), scope)
                            + ", " + expr(map(input, "right"), scope) + ", " + mode + ")";
                }
                String places = values.size() == 2 ? values.get(1) : "BigDecimal.ZERO";
                yield "HostedNumbers.round(" + places + ", " + first + ", " + mode + ")";
            }
            default -> prefabCall(prefabs.get(name), arguments, values, scope);
        };
    }

    private String prefabCall(PrefabArtifact prefab, List<Map<String, Object>> args, List<String> values,
                              Map<String, Value> scope) {
        var product = HostedPrefabRenderer.roundedProduct(prefab);
        if (product != null) {
            if ("UP".equals(product.mode())) {
                String places = compactPlaces(args.get(product.places()), scope);
                if (places != null) {
                    String rounded = compactProduct(args.get(product.left()), values.get(product.right()), scope, places);
                    if (rounded == null)
                        rounded = compactProduct(args.get(product.right()), values.get(product.left()), scope, places);
                    if (rounded != null) return rounded;
                }
            }
            String multiply = compactProduct(args.get(product.left()), values.get(product.right()), scope, null);
            if (multiply == null) multiply = compactProduct(args.get(product.right()), values.get(product.left()), scope, null);
            if (multiply != null) return "CalcNumbers.round(" + multiply + ", " + values.get(product.places())
                    + ", java.math.RoundingMode." + product.mode() + ")";
        }
        return prefabClass(prefab) + ".apply(" + String.join(", ", values) + ")";
    }

    private String compactPlaces(Map<String, Object> operand, Map<String, Value> scope) {
        if (!"ref".equals(operand.get("kind"))) return null;
        List<String> fields = list(operand, "path");
        if (fields.size() != 2) return null;
        var owner = scope.get(fields.getFirst());
        var member = row(owner.type()).fields().get(fields.getLast());
        if (member.nullable() || !"integer".equals(member.type().get("kind"))) return null;
        roundingPlaces.add(member);
        return owner.java() + "." + member.java() + "Units()";
    }

    private String compactProduct(Map<String, Object> operand, String other, Map<String, Value> scope, String places) {
        if (!"ref".equals(operand.get("kind"))) return null;
        List<String> fields = list(operand, "path");
        if (fields.size() < 2) return null;
        var owner = path(scope, fields.subList(0, fields.size() - 1));
        var member = row(owner.type()).fields().get(fields.getLast());
        if (!compact(member.type())) return null;
        if (places == null) return owner.java() + "." + member.java() + "Multiply(" + other + ")";
        roundedProducts.add(member);
        return owner.java() + "." + member.java() + "RoundUpProduct(" + other + ", " + places + ")";
    }

    private void appendOwned(Value collection, String item) {
        String element = javaType(map(collection.type(), "element"));
        line("((ArrayList<" + element + ">) " + collection.java() + ").add(" + item + ");");
    }

    private String append(String target, String item) {
        return participantClass + ".append(" + target + ", " + item + ")";
    }

    private void line(String value) {
        source.append("    ".repeat(depth)).append(value).append('\n');
    }

    private void block(String value) {
        line(value + " {");
        depth++;
    }

    private void end() {
        depth--;
        line("}");
    }

    private static String literal(String text) {
        var java = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\\', '"' -> java.append('\\').append(c);
                case '\n' -> java.append("\\n");
                case '\r' -> java.append("\\r");
                default -> {
                    if (c < 32) java.append(String.format(Locale.ROOT, "\\%03o", (int) c));
                    else java.append(c);
                }
            }
        }
        return java.append('"').toString();
    }
}
