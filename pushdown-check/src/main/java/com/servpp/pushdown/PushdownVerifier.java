package com.servpp.pushdown;

import com.servpp.calc.CalcInterpreter;
import com.servpp.calc.CalcTree;
import com.servpp.calc.CalcNumbers;
import com.servpp.calc.CanonicalJson;

import java.util.*;

import static com.servpp.calc.CalcTree.*;

/** Checks canonical calculate and pool objects without depending on the SPP parser or a deployment runtime. */
public final class PushdownVerifier {
    private static final Set<String> ARITHMETIC = Set.of("+", "-", "*", "/", "%");
    private static final Set<String> COMPARISON = Set.of("==", "!=", "<", "<=", ">", ">=");
    private static final Set<String> MODES = Set.of("in", "out", "inout");

    public record Cost(long steps, long legs) {
        Cost plus(Cost other) { return new Cost(steps + other.steps, legs + other.legs); }
        Cost times(int count) { return new Cost(steps * count, legs * count); }
    }

    private record Binding(Map<String, Object> type, boolean writable, boolean pool, boolean constructed) { }

    private final Map<String, Object> pool;
    private final Map<String, Binding> parameters = new LinkedHashMap<>();
    private final Map<String, Integer> reads = new LinkedHashMap<>();
    private final Map<String, Object> prefabs;
    private final String entity;

    private PushdownVerifier(Map<String, Object> calc, Map<String, Object> pool) {
        this.pool = pool;
        this.entity = text(pool, "entity");
        this.prefabs = map(calc, "prefabs");
    }

    public static Cost verify(Map<String, Object> calc, Map<String, Object> pool, int maxPoolRead, int maxSteps, int maxLegs) {
        try {
            return new PushdownVerifier(calc, pool).validate(calc, maxPoolRead, maxSteps, maxLegs);
        } catch (PushdownException failure) {
            throw failure;
        } catch (ArithmeticException failure) {
            throw fail("BUDGET", "$", failure.getMessage());
        } catch (IllegalArgumentException | ClassCastException failure) {
            throw fail("STATEMENT", "$", failure.getMessage());
        }
    }

    private Cost validate(Map<String, Object> calc, int maxPoolRead, int maxSteps, int maxLegs) {
        shape(calc, "$", "format", "name", "pool", "parameters", "queries", "prefabs", "body");
        if (!text(calc, "format").equals("spp-calc/1")) throw fail("TARGET_UNKNOWN", "$.format", "Unknown calculate format.");
        identifier(text(calc, "name"), "$.name");
        verifyPool(pool);
        var poolRef = map(calc, "pool");
        shape(poolRef, "$.pool", "name", "schemaHash");
        if (!text(pool, "name").equals(text(poolRef, "name"))
                || !CanonicalJson.hash(CanonicalJson.encode(pool)).equals(text(poolRef, "schemaHash")))
            throw fail("POOL_MISMATCH", "$.pool", "Pool name or schema hash differs from the description.");

        prefabs.forEach((name, hash) -> {
            identifier(name, "$.prefabs");
            if (!(hash instanceof String text) || !text.matches("[0-9a-f]{64}"))
                throw fail("PREFAB_UNDECLARED", "$.prefabs." + name, "Expected a prefab SHA-256 hash.");
        });
        for (Map<String, Object> parameter : CalcTree.<Map<String, Object>>list(calc, "parameters")) {
            String path = "$.parameters";
            shape(parameter, path, "name", "type", "mode");
            String name = text(parameter, "name");
            identifier(name, path);
            String mode = text(parameter, "mode");
            if (!MODES.contains(mode)) throw fail("STATEMENT", path, "Unknown parameter mode " + mode);
            var type = map(parameter, "type");
            validateType(type, path + "." + name);
            if (parameters.putIfAbsent(name, new Binding(type, !mode.equals("in"), isPool(type), false)) != null)
                throw fail("TARGET_UNKNOWN", path, "Duplicate parameter " + name);
        }
        var queries = map(calc, "queries");
        if (queries.isEmpty()) throw fail("POOL_QUERY_COUNT", "$.queries", "Expected a pool query.");
        queries.forEach((name, query) -> validateQuery(name, map(query), maxPoolRead));
        var cost = statements(list(calc, "body"), parameters, false, "$.body");
        if (cost.steps() > maxSteps || cost.legs() > maxLegs)
            throw fail("BUDGET", "$.body", "Static bound is " + cost.steps() + " steps and " + cost.legs() + " legs.");
        return cost;
    }

    /** Validates a standalone pool deployment before calculations may refer to it. */
    public static void verifyPool(Map<String, Object> pool) {
        try {
            validatePool(pool);
        } catch (PushdownException failure) {
            throw failure;
        } catch (IllegalArgumentException | ClassCastException failure) {
            throw fail("POOL_SCHEMA", "$.pool", failure.getMessage());
        }
    }

    private static void validatePool(Map<String, Object> pool) {
        shape(pool, "$.pool", "format", "name", "entity", "sequenceDomain", "fields", "primaryKey", "indexes", "sequence");
        if (!text(pool, "format").equals("spp-pool/1")) throw fail("POOL_SCHEMA", "$.pool", "Unknown pool format.");
        identifier(text(pool, "name"), "$.pool.name");
        identifier(text(pool, "entity"), "$.pool.entity");
        text(pool, "sequenceDomain");
        var fields = map(pool, "fields");
        fields.forEach((name, field) -> {
            String path = "$.pool.fields." + name;
            identifier(name, path);
            var declaration = map(field);
            validateField(declaration, path);
            String storage = text(declaration, "storage");
            var type = map(declaration, "type");
            String kind = text(type, "kind");
            if (!Set.of("decimal", "integer", "string", "enum", "boolean", "association").contains(kind)
                    || kind.equals("association") != storage.equals("association"))
                throw fail("POOL_SCHEMA", path, "Unsupported pool field kind " + kind);
        });
        List<String> key = list(pool, "primaryKey");
        if (key.isEmpty() || Set.copyOf(key).size() != key.size() || !fields.keySet().containsAll(key))
            throw fail("POOL_SCHEMA", "$.pool.primaryKey", "Expected nonempty, distinct entity field names.");
        map(pool, "indexes").forEach((name, index) -> {
            String path = "$.pool.indexes." + name;
            var specification = map(index);
            shape(specification, path, "unique", "columns");
            if (!(specification.get("unique") instanceof Boolean) || list(specification, "columns").isEmpty())
                throw fail("POOL_SCHEMA", path, "Expected index columns and a uniqueness flag.");
            validateOrder(list(specification, "columns"), fields, path);
        });
        if (pool.get("sequence") != null) {
            var sequence = map(pool, "sequence");
            shape(sequence, "$.pool.sequence", "field", "partition");
            if (!fields.containsKey(text(sequence, "field")) || !fields.keySet().containsAll(list(sequence, "partition")))
                throw fail("POOL_SCHEMA", "$.pool.sequence", "Unknown sequence or partition field.");
        }
    }

    private void validateQuery(String name, Map<String, Object> query, int maxPoolRead) {
        String path = "$.queries." + name;
        identifier(name, path);
        shape(query, path, "target", "terms", "index", "first", "order", "forUpdate");
        String target = text(query, "target");
        var parameter = parameters.get(target);
        if (parameter == null || !parameter.pool()) throw fail("POOL_MISMATCH", path, "Expected a pool row or collection target.");
        if (!Boolean.TRUE.equals(query.get("forUpdate"))) throw fail("POOL_UNLOCKED", path, "A pool read must be locked.");
        int first = integer(query, "first");
        boolean collection = kind(parameter.type()).equals("collection");
        if (first < 1 || first > maxPoolRead || !collection && first != 1)
            throw fail("POOL_UNBOUNDED", path, "Read limit exceeds the host maximum or scalar cardinality.");
        List<String> keys = list(pool, "primaryKey");
        List<String> indexed;
        String index = text(query, "index");
        boolean unique = index.equals("$primary");
        if (unique) indexed = keys;
        else {
            var indexes = map(pool, "indexes");
            if (!indexes.containsKey(index)) throw fail("POOL_SCHEMA", path, "Unknown index " + index);
            var specification = map(indexes, index);
            unique = Boolean.TRUE.equals(specification.get("unique"));
            indexed = CalcTree.<Map<String, Object>>list(specification, "columns").stream()
                    .map(column -> text(column, "field")).toList();
        }
        var terms = new ArrayList<String>();
        String range = null;
        for (Map<String, Object> term : CalcTree.<Map<String, Object>>list(query, "terms")) {
            shape(term, path, "field", "op", "value");
            String field = text(term, "field");
            String op = text(term, "op");
            if (!Set.of("EQ", "LT", "LE", "GT", "GE").contains(op) || range != null)
                throw fail("POOL_SCHEMA", path, "Expected an equality prefix followed by at most one range.");
            if (!op.equals("EQ")) range = field;
            if (terms.size() >= indexed.size() || !indexed.get(terms.size()).equals(field))
                throw fail("POOL_SCHEMA", path, "Terms must match the selected index in column order.");
            terms.add(field);
            var value = map(term, "value");
            if (!Set.of("ref", "literal").contains(text(value, "kind")))
                throw fail("POOL_SCHEMA", path, "Expected a literal or parameter field operand.");
            var operand = expression(value, parameters, false, path);
            if (!compatible(map(map(map(pool, "fields"), field), "type"), operand))
                throw fail("POOL_SCHEMA", path, "Query operand type differs from " + field);
        }
        if (!collection && (!unique || range != null || terms.size() != indexed.size()))
            throw fail("POOL_UNBOUNDED", path, "A scalar pool read must bind every column of a unique key with equality.");
        List<Map<String, Object>> order = list(query, "order");
        validateOrder(order, map(pool, "fields"), path);
        var expected = new ArrayList<String>();
        if (range != null) expected.add(range);
        for (String key : keys) if (!key.equals(range)) expected.add(key);
        if (!order.stream().map(entry -> text(entry, "field")).toList().equals(expected))
            throw fail("POOL_SCHEMA", path, "Ordering must cover the range and then the primary key.");
        for (int i = range == null ? 0 : 1; i < order.size(); i++)
            if (!"ASC".equals(order.get(i).get("direction"))) throw fail("POOL_SCHEMA", path, "Primary key tie order must be ascending.");
        reads.merge(target, first, Math::max);
        parameters.put(target, new Binding(parameter.type(), parameter.writable(), true, false));
    }

    private static void validateOrder(List<Map<String, Object>> fields, Map<String, Object> schema, String path) {
        var seen = new HashSet<String>();
        for (var column : fields) {
            shape(column, path, "field", "direction");
            String name = text(column, "field");
            if (!seen.add(name) || !schema.containsKey(name) || !Set.of("ASC", "DESC").contains(text(column, "direction")))
                throw fail("POOL_SCHEMA", path, "Invalid ordered column " + name);
        }
    }

    private static void validateField(Map<String, Object> field, String path) {
        String storage = text(field, "storage");
        if (storage.equals("quantum")) shape(field, path, "type", "nullable", "storage", "attributeType");
        else shape(field, path, "type", "nullable", "storage");
        if (!(field.get("nullable") instanceof Boolean) || !Set.of("ordinary", "quantum", "association").contains(storage))
            throw fail("POOL_SCHEMA", path, "Unknown field storage or nullability.");
        var type = map(field, "type");
        validateType(type, path);
        if (storage.equals("quantum") && (!text(type, "kind").equals("decimal") || !type.containsKey("precision")
                || Boolean.TRUE.equals(field.get("nullable")) || text(field, "attributeType").isBlank()))
            throw fail("POOL_SCHEMA", path, "Quantum storage requires a fixed decimal and an attribute type.");
    }

    private static void validateType(Map<String, Object> type, String path) {
        switch (kind(type)) {
            case "boolean", "integer", "null" -> shape(type, path, "kind");
            case "string" -> {
                shape(type, path, "kind", "length");
                if (integer(type, "length") < 1 || integer(type, "length") > 4096)
                    throw fail("POOL_SCHEMA", path, "String length exceeds the hosted limit.");
            }
            case "decimal" -> {
                if (!type.containsKey("precision")) shape(type, path, "kind");
                else {
                    shape(type, path, "kind", "precision", "scale");
                    int precision = integer(type, "precision");
                    if (precision < 1 || precision > CalcNumbers.LIMIT || Math.abs((long) integer(type, "scale")) > CalcNumbers.LIMIT)
                        throw fail("POOL_SCHEMA", path, "Decimal specification exceeds the hosted limit.");
                }
            }
            case "enum" -> {
                shape(type, path, "kind", "name", "members");
                identifier(text(type, "name"), path);
                if (list(type, "members").stream().anyMatch(member -> !(member instanceof String)))
                    throw fail("POOL_SCHEMA", path, "Enum members must have string wire values.");
            }
            case "collection" -> {
                shape(type, path, "kind", "element");
                validateType(map(type, "element"), path);
            }
            case "record" -> {
                if (type.containsKey("fields")) {
                    shape(type, path, "kind", "name", "fields");
                    map(type, "fields").forEach((name, field) -> validateField(map(field), path + "." + name));
                } else shape(type, path, "kind", "name");
                identifier(text(type, "name"), path);
            }
            case "association" -> {
                shape(type, path, "kind", "entity", "key");
                identifier(text(type, "entity"), path);
                if (list(type, "key").isEmpty()) throw fail("POOL_SCHEMA", path, "An association requires an entity key.");
            }
            default -> throw fail("POOL_SCHEMA", path, "Unknown type " + type.get("kind"));
        }
    }

    private Cost statements(List<Map<String, Object>> body, Map<String, Binding> parent, boolean loop, String path) {
        var bindings = new LinkedHashMap<>(parent);
        var cost = new Cost(0, 0);
        for (int i = 0; i < body.size(); i++) {
            var node = body.get(i);
            String at = path + "[" + i + "]";
            cost = cost.plus(new Cost(1, 0));
            switch (text(node, "op")) {
                case "let" -> {
                    shape(node, at, "op", "name", "type", "value");
                    String name = text(node, "name");
                    var type = map(node, "type");
                    validateType(type, at);
                    var value = map(node, "value");
                    var actual = expression(value, bindings, false, at);
                    if (!compatible(type, actual)) throw fail("STATEMENT", at, "Initializer type differs from " + name);
                    identifier(name, at);
                    if (bindings.containsKey(name)) throw fail("STATEMENT", at, "Duplicate local binding " + name);
                    bindings.put(name, new Binding(type, true, isPool(type), "new".equals(value.get("kind"))));
                }
                case "set" -> {
                    shape(node, at, "op", "target", "value");
                    var type = write(list(node, "target"), bindings, at);
                    if (!compatible(type, expression(map(node, "value"), bindings, false, at)))
                        throw fail("WRITE_TARGET", at, "Assignment type differs from the target.");
                }
                case "if" -> {
                    shape(node, at, "op", "test", "then", "else");
                    var type = expression(map(node, "test"), bindings, false, at);
                    if (!kind(type).equals("boolean")) throw fail("STATEMENT", at, "Expected a boolean condition.");
                    var left = statements(list(node, "then"), bindings, loop, at + ".then");
                    var right = statements(list(node, "else"), bindings, loop, at + ".else");
                    cost = cost.plus(new Cost(Math.max(left.steps(), right.steps()), Math.max(left.legs(), right.legs())));
                }
                case "require" -> {
                    shape(node, at, "op", "cond", "code");
                    var type = expression(map(node, "cond"), bindings, false, at);
                    if (!kind(type).equals("boolean") || text(node, "code").isBlank())
                        throw fail("STATEMENT", at, "A require needs a boolean condition and a rejection code.");
                }
                case "for" -> {
                    shape(node, at, "op", "name", "source", "body");
                    List<String> source = list(node, "source");
                    if (loop || source.size() != 1 || !reads.containsKey(source.getFirst()))
                        throw fail("LOOP_UNBOUNDED", at, "Only a top-level iteration over a locked pool read is allowed.");
                    String name = text(node, "name");
                    identifier(name, at);
                    var type = bindings.get(source.getFirst()).type();
                    if (!kind(type).equals("collection")) throw fail("LOOP_UNBOUNDED", at, "Pool iteration needs a collection.");
                    var locals = new LinkedHashMap<>(bindings);
                    if (locals.putIfAbsent(name, new Binding(map(type, "element"), true, true, false)) != null)
                        throw fail("STATEMENT", at, "Loop name shadows a binding.");
                    cost = cost.plus(statements(list(node, "body"), locals, true, at + ".body").times(reads.get(source.getFirst())));
                }
                case "break" -> {
                    shape(node, at, "op");
                    if (!loop) throw fail("STATEMENT", at, "break requires a pool loop.");
                }
                case "append" -> {
                    shape(node, at, "op", "target", "value");
                    append(write(list(node, "target"), bindings, at), expression(map(node, "value"), bindings, false, at), at);
                }
                case "transfer" -> {
                    shape(node, at, "op", "from", "to", "amount");
                    endpoint(list(node, "from"), bindings, at);
                    endpoint(list(node, "to"), bindings, at);
                    if (!numeric(expression(map(node, "amount"), bindings, true, at)))
                        throw fail("AMOUNT", at, "An amount must be a decimal expression.");
                    cost = cost.plus(new Cost(0, 2));
                }
                default -> throw fail("STATEMENT", at, "Unknown statement " + node.get("op"));
            }
        }
        return cost;
    }

    private Map<String, Object> write(List<String> path, Map<String, Binding> bindings, String at) {
        var binding = binding(path, bindings, "WRITE_TARGET", at);
        if (!binding.writable() || path.size() > 2)
            throw fail("WRITE_TARGET", at, "Unsupported write target " + path);
        if (path.size() == 1) return binding.type();
        var field = field(binding.type(), path.getLast(), "WRITE_TARGET", at);
        if ("quantum".equals(field.get("storage"))) throw fail("WRITE_TARGET", at, "Use a transfer to update a quantum field.");
        return map(field, "type");
    }

    private void endpoint(List<String> path, Map<String, Binding> bindings, String at) {
        var binding = binding(path, bindings, "TRANSFER_ENDPOINT", at);
        if (path.size() < 2 || path.size() > 3 || binding.constructed() && !binding.pool()
                || !parameters.containsKey(path.getFirst()) && !binding.pool()
                || path.size() == 3 && !allowedAssociation(binding, path.get(1)))
            throw fail("TRANSFER_ENDPOINT", at, "Unsupported transfer endpoint " + path);
        var type = binding.type();
        if (path.size() == 3) type = map(field(type, path.get(1), "TRANSFER_ENDPOINT", at), "type");
        if (!"quantum".equals(field(type, path.getLast(), "TRANSFER_ENDPOINT", at).get("storage")))
            throw fail("TRANSFER_ENDPOINT", at, "Transfer endpoint must be a quantum decimal.");
    }

    private Map<String, Object> expression(Map<String, Object> node, Map<String, Binding> bindings, boolean amount, String at) {
        String code = amount ? "AMOUNT" : "STATEMENT";
        return switch (text(node, "kind")) {
            case "literal" -> {
                shape(node, at, "kind", "type", "value");
                var type = map(node, "type");
                validateType(type, at);
                var value = node.get("value");
                boolean valid = switch (kind(type)) {
                    case "decimal" -> value instanceof String number && CanonicalJson.decimal(
                            CalcNumbers.literal(number)).equals(number);
                    case "string" -> value instanceof String string && string.codePointCount(0, string.length()) <= integer(type, "length");
                    case "enum" -> list(type, "members").contains(value);
                    case "boolean" -> value instanceof Boolean;
                    case "null" -> value == null;
                    default -> false;
                };
                if (!valid) throw fail(code, at, "Invalid literal.");
                yield type;
            }
            case "ref" -> {
                shape(node, at, "kind", "path");
                List<String> path = list(node, "path");
                var binding = binding(path, bindings, amount ? "AMOUNT" : "FIELD_READ", at);
                if (path.size() == 3 && !allowedAssociation(binding, path.get(1)))
                    throw fail(amount ? "AMOUNT" : "FIELD_READ", at, "Only declared pool associations may be traversed.");
                var type = binding.type();
                for (int i = 1; i < path.size(); i++)
                    type = map(field(type, path.get(i), amount ? "AMOUNT" : "FIELD_READ", at), "type");
                yield type;
            }
            case "unary" -> {
                shape(node, at, "kind", "op", "value");
                String op = text(node, "op");
                var value = expression(map(node, "value"), bindings, amount, at);
                if (!(Set.of("+", "-").contains(op) && numeric(value)
                        || !amount && op.equals("!") && kind(value).equals("boolean")))
                    throw fail(code, at, "Invalid unary operation " + op);
                yield value;
            }
            case "binary" -> {
                shape(node, at, "kind", "op", "left", "right");
                String op = text(node, "op");
                var left = expression(map(node, "left"), bindings, amount, at);
                var right = expression(map(node, "right"), bindings, amount, at);
                if (ARITHMETIC.contains(op) && numeric(left) && numeric(right))
                    yield object("kind", "decimal");
                if (!amount && (Set.of("&&", "||").contains(op) && kind(left).equals("boolean") && kind(right).equals("boolean")
                        || Set.of("==", "!=").contains(op) && compatible(left, right)
                        || COMPARISON.contains(op) && numeric(left) && numeric(right)))
                    yield object("kind", "boolean");
                throw fail(code, at, "Invalid binary operation " + op);
            }
            case "call" -> {
                shape(node, at, "kind", "name", "args");
                String name = text(node, "name");
                List<Map<String, Object>> args = list(node, "args");
                if (!CalcInterpreter.NUMERIC.contains(name) && !prefabs.containsKey(name))
                    throw fail("PREFAB_UNDECLARED", at, "No verified prefab " + name);
                if (CalcInterpreter.NUMERIC.contains(name) && args.size() != (Set.of("abs", "floor", "ceil").contains(name) ? 1 : 2))
                    throw fail(code, at, "Incorrect arity for " + name);
                for (var arg : args) if (!numeric(expression(arg, bindings, amount, at)))
                    throw fail(code, at, "A decimal argument is required for " + name);
                yield object("kind", "decimal");
            }
            case "new" -> {
                shape(node, at, "kind", "type");
                var type = map(node, "type");
                validateType(type, at);
                if (amount || !Set.of("record", "collection").contains(kind(type))
                        || kind(type).equals("record") && !type.containsKey("fields"))
                    throw fail(code, at, "Construction requires a declared row or empty collection type.");
                yield type;
            }
            case "append" -> {
                shape(node, at, "kind", "target", "value");
                if (amount) throw fail(code, at, "An amount cannot append.");
                var type = expression(map(node, "target"), bindings, false, at);
                append(type, expression(map(node, "value"), bindings, false, at), at);
                yield type;
            }
            default -> throw fail(code, at, "Unknown expression " + node.get("kind"));
        };
    }

    private static void append(Map<String, Object> target, Map<String, Object> value, String at) {
        if (!kind(target).equals("collection") || !compatible(map(target, "element"), value))
            throw fail("WRITE_TARGET", at, "Append requires a collection of the value's type.");
    }

    private boolean allowedAssociation(Binding binding, String field) {
        var poolField = map(pool, "fields").get(field);
        return binding.pool() && poolField != null && "association".equals(map(poolField).get("storage"));
    }

    private boolean isPool(Map<String, Object> type) {
        return kind(type).equals("collection") ? isPool(map(type, "element"))
                : kind(type).equals("record") && entity.equals(type.get("name"));
    }

    private static boolean compatible(Map<String, Object> left, Map<String, Object> right) {
        String l = kind(left);
        String r = kind(right);
        if (l.equals("null") || r.equals("null")) return true;
        if (numeric(left) && numeric(right)) return true;
        if (!l.equals(r)) return false;
        return switch (l) {
            case "collection" -> compatible(map(left, "element"), map(right, "element"));
            case "record", "enum" -> left.get("name").equals(right.get("name"));
            default -> true;
        };
    }

    private static boolean numeric(Map<String, Object> type) {
        return kind(type).equals("decimal") || kind(type).equals("integer");
    }

    private static Binding binding(List<String> path, Map<String, Binding> bindings, String code, String at) {
        if (path.isEmpty() || path.size() > 3 || !bindings.containsKey(path.getFirst()))
            throw fail(code, at, "Unknown binding " + path);
        return bindings.get(path.getFirst());
    }

    private static Map<String, Object> field(Map<String, Object> type, String name, String code, String at) {
        if (!type.containsKey("fields") || !map(type, "fields").containsKey(name))
            throw fail(code, at, "Unknown field " + name);
        return map(map(type, "fields"), name);
    }

    private static String kind(Map<String, Object> type) {
        return text(type, "kind");
    }

    private static void shape(Map<String, Object> value, String path, String... fields) {
        if (!value.keySet().equals(Set.of(fields)))
            throw fail("STATEMENT", path, "Unexpected or missing wire fields. Expected " + Set.of(fields));
    }

    private static void identifier(String value, String path) {
        if (!value.matches("[A-Za-z_][A-Za-z0-9_]*"))
            throw fail("TARGET_UNKNOWN", path, "Invalid identifier " + value);
    }

    private static PushdownException fail(String code, String path, String detail) {
        return new PushdownException(code, path, detail);
    }
}
