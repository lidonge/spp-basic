package com.servpp.calc;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.servpp.calc.CalcTree.*;

/** Compiles a checked tree and evaluates it against already locked rows. The host owns identity, bounds and atomic commit. */
public final class CalcInterpreter {
    public static final Set<String> ROUNDING = Set.of("roundUp", "roundDown", "roundHalfUp", "roundHalfEven", "floor", "ceil");
    public static final Set<String> NUMERIC = Set.of("roundUp", "roundDown", "roundHalfUp", "roundHalfEven",
            "floor", "ceil", "abs", "min", "max");

    public static int numericArity(String name) {
        if (NUMERIC.contains(name)) return Set.of("abs", "floor", "ceil").contains(name) ? 1 : 2;
        return com.servpp.amount.DecimalMath.arity(name);
    }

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
    private final IdentityHashMap<Map<String, Object>, Map<String, Object>> rowTypes;
    private final Prefabs prefabs;
    private final CalcBudget budget;
    private final List<Transfer> transfers = new ArrayList<>();

    private record Slot(int index, Map<String, Object> type) { }
    private record Parameter(String name, Slot slot, boolean output) { }

    private static final class Slots {
        private int size;

        Slot allocate(Map<String, Object> type) {
            return new Slot(size++, type);
        }
    }

    private record Scope(Map<String, Slot> names, Slots slots) {
        Scope() { this(new HashMap<>(), new Slots()); }

        Scope child() { return new Scope(new HashMap<>(names), slots); }

        Slot declare(String name, Map<String, Object> type) {
            Slot slot = slots.allocate(type);
            names.put(name, slot);
            return slot;
        }

        Slot resolve(String name) {
            var slot = names.get(name);
            if (slot == null) throw new IllegalArgumentException("Unknown binding " + name);
            return slot;
        }
    }
    private record Query(String target, int limit) { }

    @FunctionalInterface
    private interface Expression {
        Object evaluate(CalcInterpreter engine, Object[] frame);

        default boolean test(CalcInterpreter engine, Object[] frame) {
            return (Boolean) evaluate(engine, frame);
        }

        default BigDecimal decimal(CalcInterpreter engine, Object[] frame) {
            return number(evaluate(engine, frame));
        }
    }

    @FunctionalInterface
    private interface Statement {
        boolean execute(CalcInterpreter engine, Object[] frame);
    }

    /** An execution plan shared across invocations. The checked artifact must be read-only. */
    public static final class Plan {
        private final List<Parameter> parameters;
        private final Map<String, Query> queries;
        private final Map<String, Object> types;
        private final List<Statement> body;
        private final int slots;

        private Plan(Map<String, Object> calc, Map<String, Object> pool) {
            var scope = new Scope();
            parameters = CalcTree.<Map<String, Object>>list(calc, "parameters").stream().map(parameter -> {
                String name = text(parameter, "name");
                return new Parameter(name, scope.declare(name, map(parameter, "type")), "out".equals(parameter.get("mode")));
            }).toList();
            var declarations = new HashMap<String, Query>();
            map(calc, "queries").forEach((name, value) -> {
                var query = map(value);
                declarations.put(name, new Query(text(query, "target"), integer(query, "first")));
            });
            queries = Map.copyOf(declarations);
            var knownTypes = new LinkedHashMap<String, Object>();
            var entity = text(pool, "entity");
            knownTypes.put(entity, object("kind", "record", "name", entity, "fields", map(pool, "fields")));
            for (var parameter : parameters) register(parameter.slot().type(), knownTypes);
            types = Map.copyOf(knownTypes);
            body = compileStatements(list(calc, "body"), map(calc, "prefabs"), scope);
            slots = scope.slots().size;
        }

        public Result execute(String query, Map<String, Object> arguments, Prefabs prefabs,
                              CalcBudget budget, RowCopies rowCopies) {
            return execute(query, arguments, prefabs, budget, Objects.requireNonNull(rowCopies), new IdentityHashMap<>());
        }

        /**
         * Runs with invocation-owned, mutable rows that the host has already bound to the checked types.
         * The identity map associates each bound row with its field declarations. The engine may modify both.
         */
        public Result executeOwned(String query, Map<String, Object> arguments, Prefabs prefabs, CalcBudget budget,
                                   IdentityHashMap<Map<String, Object>, Map<String, Object>> rowTypes) {
            return execute(query, arguments, prefabs, budget, null, Objects.requireNonNull(rowTypes));
        }

        private Result execute(String query, Map<String, Object> arguments, Prefabs prefabs, CalcBudget budget,
                               RowCopies rowCopies, IdentityHashMap<Map<String, Object>, Map<String, Object>> rowTypes) {
            var interpreter = new CalcInterpreter(types, prefabs, budget, rowTypes);
            var frame = new Object[slots];
            var copies = rowCopies == null ? null : new IdentityHashMap<Object, Object>();
            var declaration = queries.get(query);
            if (declaration == null) throw new IllegalArgumentException("Unknown query " + query);
            for (var parameter : parameters) {
                String name = parameter.name();
                var type = parameter.slot().type();
                Object input = arguments.get(name);
                if (name.equals(declaration.target()) && input instanceof List<?> rows)
                    budget.pool(rows, rows.size(), declaration.limit());
                if (input == null && parameter.output()) input = interpreter.construct(type);
                else if (rowCopies != null) input = interpreter.copy(input, type, copies, rowCopies);
                frame[parameter.slot().index()] = input;
            }
            interpreter.statements(body, frame);
            var values = new LinkedHashMap<String, Object>();
            for (var parameter : parameters) values.put(parameter.name(), frame[parameter.slot().index()]);
            return new Result(values, List.copyOf(interpreter.transfers), interpreter.netChanges());
        }
    }

    private CalcInterpreter(Map<String, Object> types, Prefabs prefabs, CalcBudget budget,
                            IdentityHashMap<Map<String, Object>, Map<String, Object>> rowTypes) {
        this.types.putAll(types);
        this.prefabs = prefabs;
        this.budget = budget;
        this.rowTypes = rowTypes;
    }

    public static Plan compile(Map<String, Object> calc, Map<String, Object> pool) {
        return new Plan(calc, pool);
    }

    public static Result execute(Map<String, Object> calc, Map<String, Object> pool, String query,
                                 Map<String, Object> arguments, Prefabs prefabs, CalcBudget budget) {
        return execute(calc, pool, query, arguments, prefabs, budget, (original, working) -> { });
    }

    public static Result execute(Map<String, Object> calc, Map<String, Object> pool, String query,
                                 Map<String, Object> arguments, Prefabs prefabs, CalcBudget budget, RowCopies rowCopies) {
        return compile(calc, pool).execute(query, arguments, prefabs, budget, rowCopies);
    }

    /** Operator-level entry point used by the generated-Java consistency tests. */
    public static Object evaluate(Map<String, Object> expression, Map<String, Object> inputs) {
        var engine = new CalcInterpreter(Map.of(), (name, hash, values) -> {
            throw new IllegalArgumentException("Unknown prefab " + name);
        }, new CalcBudget(0, 0), new IdentityHashMap<>());
        var scope = new Scope();
        var frame = new Object[inputs.size()];
        inputs.forEach((name, value) -> frame[scope.declare(name, null).index()] = value);
        return compileExpression(expression, Map.of(), scope).evaluate(engine, frame);
    }

    /** Prepares a checked query operand, which can only be a literal or a reference. */
    public static java.util.function.Function<Map<String, Object>, Object> compileQueryOperand(Map<String, Object> operand) {
        return switch (text(operand, "kind")) {
            case "literal" -> {
                Object value = literal(operand);
                yield inputs -> value;
            }
            case "ref" -> {
                List<String> path = list(operand, "path");
                String root = path.getFirst();
                yield inputs -> {
                    if (!inputs.containsKey(root)) throw new IllegalArgumentException("Unknown binding " + root);
                    return boundedReference(readPath(inputs.get(root), path, path.size()));
                };
            }
            default -> throw new IllegalArgumentException("Unsupported query operand");
        };
    }

    private static void register(Map<String, Object> type, Map<String, Object> types) {
        switch (text(type, "kind")) {
            case "record" -> {
                if (types.putIfAbsent(text(type, "name"), type) == null)
                    map(type, "fields").values().forEach(field -> register(map(map(field), "type"), types));
            }
            case "collection" -> register(map(type, "element"), types);
            default -> { }
        }
    }

    private Object copy(Object value, Map<String, Object> type, IdentityHashMap<Object, Object> copies, RowCopies rowCopies) {
        if (value == null) return null;
        Object previous = copies.get(value);
        if (previous != null) return previous;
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
        Object kind = type.get("kind");
        if ("decimal".equals(kind) || "integer".equals(kind)) {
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

    private boolean statements(List<Statement> body, Object[] frame) {
        for (var statement : body) {
            budget.step();
            if (statement.execute(this, frame)) return true;
        }
        return false;
    }

    private static List<Statement> compileStatements(List<Map<String, Object>> body, Map<String, Object> prefabs,
                                                     Scope scope) {
        var statements = new ArrayList<Statement>(body.size());
        for (var node : body) statements.add(compileStatement(node, prefabs, scope));
        return List.copyOf(statements);
    }

    private static Statement compileStatement(Map<String, Object> node, Map<String, Object> prefabs, Scope scope) {
        return switch (text(node, "op")) {
            case "let" -> {
                var name = text(node, "name");
                var type = map(node, "type");
                var value = compileExpression(map(node, "value"), prefabs, scope);
                var slot = scope.declare(name, type);
                yield (engine, frame) -> {
                    frame[slot.index()] = store(value.evaluate(engine, frame), type);
                    return false;
                };
            }
            case "set" -> {
                var target = path(list(node, "target"), scope);
                var value = compileExpression(map(node, "value"), prefabs, scope);
                yield (engine, frame) -> {
                    engine.assign(target, value.evaluate(engine, frame), frame);
                    return false;
                };
            }
            case "if" -> {
                var test = compileExpression(map(node, "test"), prefabs, scope);
                var yes = compileStatements(list(node, "then"), prefabs, scope.child());
                var no = compileStatements(list(node, "else"), prefabs, scope.child());
                yield (engine, frame) -> engine.statements(test.test(engine, frame) ? yes : no, frame);
            }
            case "require" -> {
                var condition = compileExpression(map(node, "cond"), prefabs, scope);
                var code = text(node, "code");
                yield (engine, frame) -> {
                    if (!condition.test(engine, frame)) throw new CalcRejection(code);
                    return false;
                };
            }
            case "for" -> {
                var source = path(list(node, "source"), scope);
                var local = scope.child();
                var rowSlot = local.declare(text(node, "name"), map(source.root().type(), "element"));
                var body = compileStatements(list(node, "body"), prefabs, local);
                yield (engine, frame) -> {
                    if (source.read(frame) instanceof List<?> rows) {
                        for (Object row : List.copyOf(rows)) {
                            frame[rowSlot.index()] = row;
                            if (engine.statements(body, frame)) break;
                        }
                    }
                    return false;
                };
            }
            case "break" -> (engine, frame) -> true;
            case "append" -> {
                var target = path(list(node, "target"), scope);
                var value = compileExpression(map(node, "value"), prefabs, scope);
                yield (engine, frame) -> {
                    engine.assign(target, append(target.read(frame), value.evaluate(engine, frame)), frame);
                    return false;
                };
            }
            case "transfer" -> {
                var from = path(list(node, "from"), scope);
                var to = path(list(node, "to"), scope);
                var amount = compileExpression(map(node, "amount"), prefabs, scope);
                yield (engine, frame) -> {
                    engine.transfer(from.endpoint(frame), to.endpoint(frame), amount.decimal(engine, frame));
                    return false;
                };
            }
            default -> throw new IllegalArgumentException("Unknown statement " + node.get("op"));
        };
    }

    private void transfer(Endpoint from, Endpoint to, BigDecimal amount) {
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

    private record Path(Slot root, List<String> fields) {
        Object read(Object[] frame) {
            return readPath(frame[root.index()], fields, fields.size());
        }

        Endpoint endpoint(Object[] frame) {
            return new Endpoint(map(readPath(frame[root.index()], fields, fields.size() - 1)), fields.getLast());
        }
    }

    private static Path path(List<String> path, Scope scope) {
        return new Path(scope.resolve(path.getFirst()), path);
    }

    private void assign(Path path, Object value, Object[] frame) {
        if (path.fields().size() == 1) {
            frame[path.root().index()] = store(value, path.root().type());
        } else {
            Endpoint target = path.endpoint(frame);
            target.row.put(target.field, store(value, map(map(rowTypes.get(target.row), target.field), "type")));
        }
    }

    private static Object store(Object value, Map<String, Object> type) {
        if (value instanceof BigDecimal number && type != null) {
            if ("integer".equals(type.get("kind"))) return BigDecimal.valueOf(CalcNumbers.longExact(number));
            if (type.containsKey("precision"))
                return CalcNumbers.checkedStorage(number, integer(type, "precision"), integer(type, "scale"));
            return CalcNumbers.bounded(number);
        }
        return value;
    }

    private static Object readPath(Object value, List<String> path, int size) {
        for (int part = 1; part < size; part++) value = map(value).get(path.get(part));
        return value;
    }

    private static Object boundedReference(Object value) {
        return value instanceof BigDecimal number ? CalcNumbers.bounded(number) : value;
    }

    private static Object literal(Map<String, Object> node) {
        return text(map(node, "type"), "kind").equals("decimal")
                ? CalcNumbers.literal(text(node, "value")) : node.get("value");
    }

    private static Expression compileExpression(Map<String, Object> node, Map<String, Object> prefabs, Scope scope) {
        return switch (text(node, "kind")) {
            case "literal" -> {
                Object value = literal(node);
                yield (engine, frame) -> value;
            }
            case "ref" -> {
                var path = path(list(node, "path"), scope);
                yield (engine, frame) -> boundedReference(path.read(frame));
            }
            case "unary" -> {
                var operand = compileExpression(map(node, "value"), prefabs, scope);
                yield switch (text(node, "op")) {
                    case "!" -> (engine, frame) -> !operand.test(engine, frame);
                    case "-" -> (engine, frame) -> operand.decimal(engine, frame).negate();
                    case "+" -> operand::decimal;
                    default -> throw new IllegalArgumentException("Unknown unary operator");
                };
            }
            case "binary" -> compileBinary(text(node, "op"), compileExpression(map(node, "left"), prefabs, scope),
                    compileExpression(map(node, "right"), prefabs, scope));
            case "call" -> compileCall(node, prefabs, scope);
            case "new" -> {
                var type = map(node, "type");
                yield (engine, frame) -> engine.construct(type);
            }
            case "append" -> {
                var target = compileExpression(map(node, "target"), prefabs, scope);
                var value = compileExpression(map(node, "value"), prefabs, scope);
                yield (engine, frame) -> append(target.evaluate(engine, frame), value.evaluate(engine, frame));
            }
            default -> throw new IllegalArgumentException("Unknown expression " + node.get("kind"));
        };
    }

    private Object construct(Map<String, Object> type) {
        if (text(type, "kind").equals("collection")) return new ArrayList<>();
        register(type, types);
        var row = new LinkedHashMap<String, Object>();
        var fields = map(resolve(type), "fields");
        rowTypes.put(row, fields);
        fields.forEach((name, field) -> {
            if ("quantum".equals(map(field).get("storage"))) row.put(name, BigDecimal.ZERO);
        });
        return row;
    }

    private static Expression compileBinary(String operator, Expression left, Expression right) {
        return switch (operator) {
            case "&&" -> (engine, frame) -> left.test(engine, frame) && right.test(engine, frame);
            case "||" -> (engine, frame) -> left.test(engine, frame) || right.test(engine, frame);
            case "==" -> (engine, frame) -> equal(left.evaluate(engine, frame), right.evaluate(engine, frame));
            case "!=" -> (engine, frame) -> !equal(left.evaluate(engine, frame), right.evaluate(engine, frame));
            case "<" -> (engine, frame) -> left.decimal(engine, frame).compareTo(right.decimal(engine, frame)) < 0;
            case "<=" -> (engine, frame) -> left.decimal(engine, frame).compareTo(right.decimal(engine, frame)) <= 0;
            case ">" -> (engine, frame) -> left.decimal(engine, frame).compareTo(right.decimal(engine, frame)) > 0;
            case ">=" -> (engine, frame) -> left.decimal(engine, frame).compareTo(right.decimal(engine, frame)) >= 0;
            default -> (engine, frame) -> CalcNumbers.binary(operator, left.decimal(engine, frame), right.decimal(engine, frame));
        };
    }

    private static boolean equal(Object a, Object b) {
        return a instanceof BigDecimal left && b instanceof BigDecimal right ? left.compareTo(right) == 0 : Objects.equals(a, b);
    }

    private static Expression compileCall(Map<String, Object> node, Map<String, Object> prefabs, Scope scope) {
        String name = text(node, "name");
        List<Map<String, Object>> args = list(node, "args");
        if (ROUNDING.contains(name)) {
            var input = args.getFirst();
            var mode = CalcNumbers.rounding(name);
            Expression places = args.size() == 1 ? (engine, frame) -> BigDecimal.ZERO : compileExpression(args.get(1), prefabs, scope);
            if (args.size() == 2 && "binary".equals(input.get("kind")) && "/".equals(input.get("op"))) {
                var left = compileExpression(map(input, "left"), prefabs, scope);
                var right = compileExpression(map(input, "right"), prefabs, scope);
                return (engine, frame) -> {
                    var scale = places.decimal(engine, frame);
                    return CalcNumbers.divideRounded(left.decimal(engine, frame), right.decimal(engine, frame), scale, mode);
                };
            }
            var value = compileExpression(input, prefabs, scope);
            return (engine, frame) -> {
                var scale = places.decimal(engine, frame);
                return CalcNumbers.round(value.decimal(engine, frame), scale, mode);
            };
        }
        var operands = args.stream().map(arg -> compileExpression(arg, prefabs, scope)).toList();
        if (com.servpp.amount.DecimalMath.arity(name) >= 0) return (engine, frame) -> {
            var values = new BigDecimal[operands.size()];
            for (int i = 0; i < values.length; i++) values[i] = operands.get(i).decimal(engine, frame);
            return CalcNumbers.math(name, values);
        };
        return switch (name) {
            case "abs" -> (engine, frame) -> operands.getFirst().decimal(engine, frame).abs();
            case "min" -> (engine, frame) -> operands.getFirst().decimal(engine, frame).min(operands.get(1).decimal(engine, frame));
            case "max" -> (engine, frame) -> operands.getFirst().decimal(engine, frame).max(operands.get(1).decimal(engine, frame));
            default -> {
                String hash = text(prefabs, name);
                yield (engine, frame) -> {
                    var values = new ArrayList<BigDecimal>(operands.size());
                    for (var operand : operands) values.add(operand.decimal(engine, frame));
                    return CalcNumbers.bounded(engine.prefabs.evaluate(name, hash, values));
                };
            }
        };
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

}
