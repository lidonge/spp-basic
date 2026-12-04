package com.servpp.calc;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.servpp.calc.CalcTree.*;

/** Evaluates a checked tree against already locked rows. The host owns identity, bounds and atomic commit. */
public final class CalcInterpreter {
    public static final Set<String> ROUNDING = Set.of("roundUp", "roundDown", "roundHalfUp", "roundHalfEven", "floor", "ceil");
    public static final Set<String> NUMERIC = Set.of("roundUp", "roundDown", "roundHalfUp", "roundHalfEven",
            "floor", "ceil", "abs", "min", "max");

    @FunctionalInterface
    public interface Prefabs {
        BigDecimal evaluate(String name, String hash, List<BigDecimal> arguments);
    }

    /** Relates a read-only input row to its private working copy during invocation setup. */
    @FunctionalInterface
    public interface RowCopies {
        void copied(Map<String, Object> original, Map<String, Object> working);
    }

    public record Endpoint(Map<String, Object> row, String field) { }
    public record Transfer(Endpoint from, Endpoint to, BigDecimal amount) { }
    public record NetChange(Endpoint endpoint, BigDecimal delta, BigDecimal value) { }
    public record Result(Map<String, Object> parameters, List<Transfer> transfers, List<NetChange> changes) { }
    private record Delta(Endpoint endpoint, BigDecimal amount) { }

    private final Map<String, Object> types = new LinkedHashMap<>();
    private final IdentityHashMap<Map<String, Object>, Map<String, Object>> rowTypes = new IdentityHashMap<>();
    private final Map<String, Object> prefabHashes;
    private final Prefabs prefabs;
    private final CalcBudget budget;
    private final List<Transfer> transfers = new ArrayList<>();

    private CalcInterpreter(Map<String, Object> calc, Map<String, Object> pool, Prefabs prefabs, CalcBudget budget) {
        this.prefabs = prefabs;
        this.budget = budget;
        this.prefabHashes = map(calc, "prefabs");
        var entity = text(pool, "entity");
        types.put(entity, object("kind", "record", "name", entity, "fields", map(pool, "fields")));
        for (Map<String, Object> parameter : CalcTree.<Map<String, Object>>list(calc, "parameters"))
            register(map(parameter, "type"));
    }

    public static Result execute(Map<String, Object> calc, Map<String, Object> pool, String query,
                                 Map<String, Object> arguments, Prefabs prefabs, CalcBudget budget) {
        return execute(calc, pool, query, arguments, prefabs, budget, (original, working) -> { });
    }

    public static Result execute(Map<String, Object> calc, Map<String, Object> pool, String query,
                                 Map<String, Object> arguments, Prefabs prefabs, CalcBudget budget, RowCopies rowCopies) {
        var interpreter = new CalcInterpreter(calc, pool, prefabs, budget);
        var parameters = new LinkedHashMap<String, Object>();
        var parameterTypes = new LinkedHashMap<String, Map<String, Object>>();
        var copies = new IdentityHashMap<Object, Object>();
        var declaration = map(map(calc, "queries"), query);
        String readTarget = text(declaration, "target");
        for (Map<String, Object> parameter : CalcTree.<Map<String, Object>>list(calc, "parameters")) {
            String name = text(parameter, "name");
            var type = map(parameter, "type");
            Object input = arguments.get(name);
            if (name.equals(readTarget) && input instanceof List<?> rows)
                budget.pool(rows, rows.size(), integer(declaration, "first"));
            if (input == null && "out".equals(parameter.get("mode")))
                input = interpreter.construct(object("type", type));
            else input = interpreter.copy(input, type, copies, rowCopies);
            parameters.put(name, input);
            parameterTypes.put(name, type);
        }
        interpreter.statements(list(calc, "body"), new Frame(null, parameters, parameterTypes));
        return new Result(parameters, List.copyOf(interpreter.transfers), interpreter.netChanges());
    }

    /** Operator-level entry point used by hosts and the generated-Java consistency tests. */
    public static Object evaluate(Map<String, Object> expression, Map<String, Object> inputs) {
        var blank = object("prefabs", Map.of(), "parameters", List.of());
        var engine = new CalcInterpreter(blank, object("entity", "", "fields", Map.of()),
                (name, hash, values) -> { throw new IllegalArgumentException("Unknown prefab " + name); },
                new CalcBudget(0, 0));
        return engine.expression(expression, new Frame(null, inputs, Map.of()));
    }

    private void register(Map<String, Object> type) {
        switch (text(type, "kind")) {
            case "record" -> {
                if (types.putIfAbsent(text(type, "name"), type) == null)
                    map(type, "fields").values().forEach(field -> register(map(map(field), "type")));
            }
            case "collection" -> register(map(type, "element"));
            default -> { }
        }
    }

    private Object copy(Object value, Map<String, Object> type, IdentityHashMap<Object, Object> copies, RowCopies rowCopies) {
        if (value == null) return null;
        if (copies.containsKey(value)) return copies.get(value);
        if (value instanceof List<?> list) {
            var result = new ArrayList<>();
            copies.put(value, result);
            for (Object item : list) result.add(copy(item, map(type, "element"), copies, rowCopies));
            return result;
        }
        if (value instanceof Map<?, ?>) {
            var result = new LinkedHashMap<String, Object>();
            copies.put(value, result);
            Map<String, Object> resolved = resolve(type);
            var fields = map(resolved, "fields");
            rowTypes.put(result, fields);
            var original = map(value);
            original.forEach((field, content) -> result.put(field, copy(content, map(map(fields, field), "type"), copies, rowCopies)));
            rowCopies.copied(original, result);
            return result;
        }
        if (Set.of("decimal", "integer").contains(type.get("kind"))) {
            BigDecimal number = value instanceof BigDecimal decimal ? decimal : new BigDecimal(value.toString());
            return store(number, type);
        }
        return value;
    }

    private Map<String, Object> resolve(Map<String, Object> type) {
        String kind = text(type, "kind");
        if (kind.equals("record") && type.containsKey("fields")) return type;
        return map(types, text(type, kind.equals("association") ? "entity" : "name"));
    }

    private boolean statements(List<Map<String, Object>> body, Frame frame) {
        for (var node : body) {
            budget.step();
            switch (text(node, "op")) {
                case "let" -> {
                    String name = text(node, "name");
                    var type = map(node, "type");
                    frame.values.put(name, store(expression(map(node, "value"), frame), type));
                    frame.types.put(name, type);
                }
                case "set" -> assign(list(node, "target"), expression(map(node, "value"), frame), frame);
                case "if" -> {
                    if (statements(list(node, condition(map(node, "test"), frame) ? "then" : "else"), new Frame(frame)))
                        return true;
                }
                case "require" -> {
                    if (!condition(map(node, "cond"), frame)) throw new CalcRejection(text(node, "code"));
                }
                case "for" -> {
                    Object source = reference(list(node, "source"), frame);
                    if (source instanceof List<?> rows) for (Object row : List.copyOf(rows)) {
                        var local = new Frame(frame);
                        local.values.put(text(node, "name"), row);
                        if (statements(list(node, "body"), local)) break;
                    }
                }
                case "break" -> { return true; }
                case "append" -> {
                    List<String> path = list(node, "target");
                    assign(path, append(reference(path, frame), expression(map(node, "value"), frame)), frame);
                }
                case "transfer" -> transfer(node, frame);
                default -> throw new IllegalArgumentException("Unknown statement " + node.get("op"));
            }
        }
        return false;
    }

    private void transfer(Map<String, Object> node, Frame frame) {
        Endpoint from = endpoint(list(node, "from"), frame);
        Endpoint to = endpoint(list(node, "to"), frame);
        BigDecimal amount = number(expression(map(node, "amount"), frame));
        if (amount.signum() < 0) throw new ArithmeticException("QUANTUM_TRANSFER_INVALID_AMOUNT");
        if (amount.signum() == 0 || from.row == to.row && from.field.equals(to.field)) return;
        budget.transfer();
        for (Endpoint endpoint : List.of(from, to)) {
            var type = map(map(rowTypes.get(endpoint.row), endpoint.field), "type");
            if (type.containsKey("precision"))
                CalcNumbers.storage(amount, integer(type, "precision"), integer(type, "scale"), true);
        }
        transfers.add(new Transfer(from, to, amount));
    }

    private List<NetChange> netChanges() {
        var byRow = new IdentityHashMap<Map<String, Object>, Map<String, Delta>>();
        var order = new ArrayList<Endpoint>();
        for (var transfer : transfers) {
            addDelta(byRow, order, transfer.from(), transfer.amount().negate());
            addDelta(byRow, order, transfer.to(), transfer.amount());
        }
        var changes = new ArrayList<NetChange>();
        for (var endpoint : order) {
            var delta = byRow.get(endpoint.row()).get(endpoint.field()).amount();
            if (delta.signum() == 0) continue;
            var type = map(map(rowTypes.get(endpoint.row()), endpoint.field()), "type");
            BigDecimal before = number(endpoint.row().get(endpoint.field()));
            BigDecimal stored = CalcNumbers.storage(before.add(delta), integer(type, "precision"), integer(type, "scale"), false);
            changes.add(new NetChange(endpoint, delta, stored));
        }
        return List.copyOf(changes);
    }

    private static void addDelta(IdentityHashMap<Map<String, Object>, Map<String, Delta>> byRow, List<Endpoint> order,
                                 Endpoint endpoint, BigDecimal amount) {
        var fields = byRow.computeIfAbsent(endpoint.row(), ignored -> new LinkedHashMap<>());
        var previous = fields.putIfAbsent(endpoint.field(), new Delta(endpoint, amount));
        if (previous == null) order.add(endpoint);
        else fields.put(endpoint.field(), new Delta(previous.endpoint(), previous.amount().add(amount)));
    }

    private Endpoint endpoint(List<String> path, Frame frame) {
        return new Endpoint(map(reference(path.subList(0, path.size() - 1), frame)), path.getLast());
    }

    private void assign(List<String> path, Object value, Frame frame) {
        if (path.size() == 1) {
            Frame target = frame.owner(path.getFirst());
            target.values.put(path.getFirst(), store(value, target.types.get(path.getFirst())));
        } else {
            Endpoint target = endpoint(path, frame);
            target.row.put(target.field, store(value, map(map(rowTypes.get(target.row), target.field), "type")));
        }
    }

    private static Object store(Object value, Map<String, Object> type) {
        if (value instanceof BigDecimal number && type != null) {
            if ("integer".equals(type.get("kind"))) return BigDecimal.valueOf(CalcNumbers.longExact(number));
            if (type.containsKey("precision"))
                return CalcNumbers.storage(number, integer(type, "precision"), integer(type, "scale"), false);
            return CalcNumbers.bounded(number);
        }
        return value;
    }

    private static Object reference(List<String> path, Frame frame) {
        Object value = frame.owner(path.getFirst()).values.get(path.getFirst());
        for (int part = 1; part < path.size(); part++) value = map(value).get(path.get(part));
        return value;
    }

    private Object expression(Map<String, Object> node, Frame frame) {
        return switch (text(node, "kind")) {
            case "literal" -> text(map(node, "type"), "kind").equals("decimal")
                    ? CalcNumbers.literal(text(node, "value")) : node.get("value");
            case "ref" -> {
                Object value = reference(list(node, "path"), frame);
                yield value instanceof BigDecimal number ? CalcNumbers.bounded(number) : value;
            }
            case "unary" -> {
                var operand = map(node, "value");
                yield switch (text(node, "op")) {
                    case "!" -> !condition(operand, frame);
                    case "-" -> number(expression(operand, frame)).negate();
                    case "+" -> number(expression(operand, frame));
                    default -> throw new IllegalArgumentException("Unknown unary operator");
                };
            }
            case "binary" -> binary(node, frame);
            case "call" -> call(node, frame);
            case "new" -> construct(node);
            case "append" -> append(expression(map(node, "target"), frame), expression(map(node, "value"), frame));
            default -> throw new IllegalArgumentException("Unknown expression " + node.get("kind"));
        };
    }

    private Object construct(Map<String, Object> node) {
        var type = map(node, "type");
        if (text(type, "kind").equals("collection")) {
            return new ArrayList<>();
        }
        register(type);
        var row = new LinkedHashMap<String, Object>();
        var fields = map(resolve(type), "fields");
        rowTypes.put(row, fields);
        fields.forEach((name, field) -> {
            if ("quantum".equals(map(field).get("storage"))) row.put(name, BigDecimal.ZERO);
        });
        return row;
    }

    private Object binary(Map<String, Object> node, Frame frame) {
        String operator = text(node, "op");
        var left = map(node, "left");
        var right = map(node, "right");
        if (operator.equals("&&")) return condition(left, frame) && condition(right, frame);
        if (operator.equals("||")) return condition(left, frame) || condition(right, frame);
        Object a = expression(left, frame);
        Object b = expression(right, frame);
        return switch (operator) {
            case "==" -> equal(a, b);
            case "!=" -> !equal(a, b);
            case "<" -> number(a).compareTo(number(b)) < 0;
            case "<=" -> number(a).compareTo(number(b)) <= 0;
            case ">" -> number(a).compareTo(number(b)) > 0;
            case ">=" -> number(a).compareTo(number(b)) >= 0;
            default -> CalcNumbers.binary(operator, number(a), number(b));
        };
    }

    private static boolean equal(Object a, Object b) {
        return a instanceof BigDecimal left && b instanceof BigDecimal right ? left.compareTo(right) == 0 : Objects.equals(a, b);
    }

    private BigDecimal call(Map<String, Object> node, Frame frame) {
        String name = text(node, "name");
        List<Map<String, Object>> args = list(node, "args");
        if (ROUNDING.contains(name)) {
            var input = args.getFirst();
            var places = args.size() == 1 ? BigDecimal.ZERO : number(expression(args.get(1), frame));
            if (args.size() == 2 && "binary".equals(input.get("kind")) && "/".equals(input.get("op")))
                return CalcNumbers.divideRounded(number(expression(map(input, "left"), frame)),
                        number(expression(map(input, "right"), frame)), places, CalcNumbers.rounding(name));
            return CalcNumbers.round(number(expression(input, frame)), places, CalcNumbers.rounding(name));
        }
        var values = args.stream().map(arg -> number(expression(arg, frame))).toList();
        return switch (name) {
            case "abs" -> values.getFirst().abs();
            case "min" -> values.getFirst().min(values.get(1));
            case "max" -> values.getFirst().max(values.get(1));
            default -> CalcNumbers.bounded(prefabs.evaluate(name, text(prefabHashes, name), values));
        };
    }

    private boolean condition(Map<String, Object> expression, Frame frame) {
        return (Boolean) expression(expression, frame);
    }

    private static BigDecimal number(Object value) {
        return (BigDecimal) value;
    }

    private static List<Object> append(Object values, Object value) {
        var result = new ArrayList<>();
        if (values instanceof List<?> list) result.addAll(list);
        result.add(value);
        return result;
    }

    private record Frame(Frame parent, Map<String, Object> values, Map<String, Map<String, Object>> types) {
        Frame(Frame parent) { this(parent, new LinkedHashMap<>(), new LinkedHashMap<>()); }

        Frame owner(String name) {
            if (values.containsKey(name)) return this;
            if (parent != null) return parent.owner(name);
            throw new IllegalArgumentException("Unknown binding " + name);
        }
    }
}
