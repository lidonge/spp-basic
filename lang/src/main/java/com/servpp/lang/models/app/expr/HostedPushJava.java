package com.servpp.lang.models.app.expr;

import com.servpp.calc.CalcTree;
import com.servpp.lang.models.PushGroupProjection;
import com.servpp.lang.models.PushSchedulePlan;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppCompilationUnit;
import com.servpp.lang.models.SppConstant;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppEnum;
import com.servpp.lang.models.SppField;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.NumericBinding;
import com.servpp.lang.models.app.RuleBlock.DecimalRepresentation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.stream.Collectors;

/** Lowers checked quantum-update statements to the hosted push invocation SPI. */
public final class HostedPushJava {
    public record Source(String className, String java) { }

    private final SppDomain domain;
    private final DecimalRepresentation decimalDefault;
    private final Map<SppLocalVar, DecimalRepresentation> fixedLocals = new java.util.IdentityHashMap<>();
    private final Map<String, SppService> services = new LinkedHashMap<>();
    private final Map<String, SppClass> participants = new LinkedHashMap<>();
    private final Map<String, SppService> functions = new LinkedHashMap<>();
    private final StringBuilder helpers = new StringBuilder();
    /** Services that start a command (members that no other member schedules): their transfers are entry transfers. */
    private final java.util.Set<String> entryNames = new java.util.HashSet<>();
    private boolean entryStep;
    /** Set for exactly the next LOCAL declaration: emit the declaration only, its body is flattened by the caller. */
    private boolean flatLocals;
    private record SplitInfo(List<SppLocalVar> parameters, PushSchedulePlan plan, Map<String, SppLocalVar> scope) { }
    private final Map<String, SplitInfo> splitInfo = new LinkedHashMap<>();
    private final Map<String, Integer> splitCarry = new LinkedHashMap<>();
    private final Set<String> publishableBook = new java.util.HashSet<>();
    private boolean bookDispatch;
    private final StringBuilder entryText = new StringBuilder();
    /** Entry transfer fields as "Type_slot": the credited ones and the debited ones, and their member names. */
    private final java.util.Map<String, String> entryCredits = new LinkedHashMap<>();
    private final java.util.Set<String> entryDebits = new java.util.HashSet<>();
    /** Selected clearing fields (APP key hosted.entry.cells) that entry transfers debit or credit. */
    private final java.util.Map<String, String> entryDebitMembers = new LinkedHashMap<>();
    private final java.util.Set<String> clearingCredits = new java.util.HashSet<>();
    /**
     * Quantum moves emitted inline as a plain read-modify-write (neither both sides 64-bit words nor both wide at one
     * scale). Each one is marked in the text and resolved once the unit is generated: in a unit with split entry, a
     * move of an entry-shared field gets the row-guarded atomic form next to its plain form; otherwise the marks
     * go and the text stays as it was.
     */
    private record PlainMove(boolean entry, SppField debit, SppField credit, String atomic, String refused) { }
    private final List<PlainMove> plainMoves = new ArrayList<>();
    /** Credit and debit cell choices of the entry transfers, by "Type_slot" (filled by resolveCreditCells). */
    private final Map<String, Boolean> creditCellChoice = new java.util.HashMap<>();
    private final Map<String, Boolean> debitCellChoice = new java.util.HashMap<>();
    /** Scaled-word (not 64-bit stored) quantum fields some atomic move reaches: their rows expose them in wide form. */
    private final Set<SppField> wideForm = new java.util.LinkedHashSet<>();
    private static final java.util.regex.Pattern MOVE_REGION =
            java.util.regex.Pattern.compile("@@MOVE:(\\d+)@@.*?@@MOVEEND:\\1@@", java.util.regex.Pattern.DOTALL);
    private static final java.util.regex.Pattern MOVE_MARK = java.util.regex.Pattern.compile("@@MOVE(END)?:\\d+@@");
    private final Map<String, String> numbers = new LinkedHashMap<>();
    private final Map<SppLocalVar, WideLocal> wideLocals = new java.util.IdentityHashMap<>();
    private Set<SppLocalVar> assignedLocals = Set.of();
    private int temporary;

    private HostedPushJava(SppDomain domain) {
        this.domain = domain;
        this.decimalDefault = domain.getRuleBlock().getDecimalDefault();
        for (var unit : domain.getMapsOfClass().values()) {
            if (unit instanceof SppService service && service.hasBusinessImplementation())
                services.put(service.getFuncName(), service);
        }
        staticLadder();
        atomicSettings();
        rowColumns();
        coldArrays();
        orderIndexSettings();
    }

    public static Source generate(SppDomain domain, String group, Map<String, Object> projection) {
        var generator = new HostedPushJava(domain);
        try {
            return generator.source(domain.getName(), group, projection);
        } catch (IllegalArgumentException failure) {
            throw generator.located(group, failure);
        }
    }

    private static final String UNSUPPORTED = "PUSH_GROUP_CODEGEN_UNSUPPORTED: ";
    /** The member whose code is being generated (a called calculation or step: the member that reached it). */
    private String currentMember;
    private final Map<String, String> owners = new LinkedHashMap<>();

    /** Every refusal starts with the push group and, when known, the member: PUSH_GROUP_CODEGEN_UNSUPPORTED: push group G member S: ... */
    private IllegalArgumentException located(String group, IllegalArgumentException failure) {
        String message = failure.getMessage();
        if (message == null || !message.startsWith(UNSUPPORTED) || message.startsWith(UNSUPPORTED + "push group ")) return failure;
        String where = "push group " + group + (currentMember == null ? "" : " member " + currentMember);
        var located = new IllegalArgumentException(UNSUPPORTED + where + ": " + message.substring(UNSUPPORTED.length()), failure);
        located.setStackTrace(failure.getStackTrace());
        return located;
    }

    private void reached(String function) { owners.putIfAbsent(function, currentMember); }

    private Source source(String domain, String group, Map<String, Object> projection) {
        String packageName = "spp.gen." + javaName(domain);
        String className = "Push_" + javaName(group);
        var members = CalcTree.map(projection, "services");
        var methods = new StringBuilder();
        var counts = new StringBuilder();
        var bindingCounts = new StringBuilder();
        // Entry steps: services that start a scheduled chain (their 扎帐 steps follow on the round thread). A command
        // without a schedule (a cancel) is processed on the round thread and keeps the plain transfers.
        for (String name : members.keySet()) {
            var candidate = services.get(name);
            if (candidate != null && new PushSchedulePlan(candidate).steps().size() > 1) entryNames.add(name);
        }
        var bind = new StringBuilder();
        var dispatch = new StringBuilder();
        var results = new StringBuilder();
        for (var entry : members.entrySet()) {
            String name = entry.getKey();
            currentMember = name;
            owners.put(name, name);
            var service = services.get(name);
            if (service == null) throw unsupported("service " + name);
            functions.put(name, service);
            var parameters = service.getServiceBody().getSppLocalVarList();
            var plan = new PushSchedulePlan(service);
            refuseLanguageGaps(group, service, plan);
            refuseArrayGaps(service, plan);
            for (var step : plan.steps()) {
                functions.putIfAbsent(step.service().getFuncName(), step.service());
                reached(step.service().getFuncName());
            }
            var scope = new LinkedHashMap<String, SppLocalVar>();
            var args = new StringJoiner(", ");
            args.add("call");
            counts.append("if (").append(quote(name)).append(".equals(service)) return ").append(parameters.size()).append(";\n");
            if (plan.resultCount() > 0)
                bindingCounts.append("if (").append(quote(name)).append(".equals(service)) return ")
                        .append(parameters.size() + plan.resultCount()).append(";\n");
            int bindStart = bind.length(), resultsStart = results.length();
            bind.append("if (").append(quote(name)).append(".equals(service)) {\n");
            results.append("if (").append(quote(name)).append(".equals(service)) {\n");
            for (int i = 0; i < parameters.size(); i++) {
                var parameter = parameters.get(i);
                if (!participant(parameter.getType()) || parameter.getArrayDimension() > 1
                        || parameter.getArrayDimension() == 1 && valueArrayGap(parameter) != null)
                    throw unsupported("parameter " + parameter.getName());
                String nameInJava = variable(parameter.getName(), false);
                scope.put(nameInJava, parameter);
                String type = parameterType(parameter);
                args.add("(" + type + ") arguments[" + i + "]");
                results.append(type).append(" ").append(nameInJava).append(" = (").append(type)
                        .append(") arguments[").append(i).append("];\n");
            }
            var layout = CalcTree.map(entry.getValue());
            bind(bind, parameters, CalcTree.list(layout, "inputs"));
            for (Object input : CalcTree.list(layout, "inputs")) inputPaths.add(CalcTree.text(CalcTree.map(input), "path"));
            for (var value : plan.values()) {
                String variable = variable(value.name(), false);
                scope.put(variable, value.parameter());
                if (value.fresh()) {
                    String type = javaType(value.parameter().getType());
                    results.append(type).append(" ").append(variable).append(" = (").append(type)
                            .append(") arguments[").append(parameters.size() + value.resultIndex()).append("];\n");
                }
            }
            bind.append("Object[] arguments = call.argumentSlots(").append(parameters.size() + plan.resultCount()).append(");\n");
            for (int i = 0; i < parameters.size(); i++) bind.append("arguments[").append(i).append("] = ")
                    .append(variable(parameters.get(i).getName(), false)).append(";\n");
            bind.append("return arguments;\n}\n");
            bindTexts.put(name, bind.substring(bindStart));
            if (plan.explicit() && entryNames.contains(name)) splitInfo.put(name, new SplitInfo(parameters, plan, new LinkedHashMap<>(scope)));
            dispatch.append("if (").append(quote(name)).append(".equals(service)) {");
            if (plan.explicit()) {
                dispatch.append("\n");
                dispatch(dispatch, parameters, plan, scope);
            } else {
                dispatch.append(" run_").append(javaName(name)).append("(").append(args).append("); ");
            }
            dispatch.append("return; }\n");
            var outputSources = layout.containsKey("outputSources") ? CalcTree.map(layout, "outputSources") : Map.of();
            int outputSlot = 0;
            for (String path : CalcTree.<String>list(layout, "outputs")) {
                String[] parts = outputSources.getOrDefault(path, path).toString().split("\\.");
                var root = scope.get(variable(parts[0], false));
                if (root == null) throw unsupported("output " + path);
                results.append("call.output(").append(outputSlot++).append(", ")
                        .append(read(root, variable(parts[0], false), parts, 1)).append(");\n");
            }
            results.append("return;\n}\n");
            resultTexts.put(name, results.substring(resultsStart));
        }
        var generated = new java.util.HashSet<String>();
        while (generated.size() < functions.size()) {
            var next = functions.entrySet().stream().filter(entry -> !generated.contains(entry.getKey())).findFirst().orElseThrow();
            currentMember = owners.getOrDefault(next.getKey(), currentMember);
            int start = methods.length();
            entryStep = entryNames.contains(next.getKey());
            method(methods, next.getValue());
            if (entryStep && splitInfo.containsKey(next.getKey())) splitMethods(methods, next.getValue());
            if (entryStep) entryText.append(methods, start, methods.length());
            entryStep = false;
            generated.add(next.getKey());
        }
        currentMember = null;
        var splitText = new StringBuilder();
        var entryDispatch = new StringBuilder();
        var bookDispatchText = new StringBuilder();
        var publishDispatch = new StringBuilder();
        var splitNames = new StringBuilder();
        for (var split : splitCarry.keySet()) {
            var info = splitInfo.get(split);
            var args = new StringJoiner(", ");
            args.add("call");
            for (int i = 0; i < info.parameters().size(); i++) {
                var parameter = info.parameters().get(i);
                args.add("(" + javaType(parameter.getType()) + ") arguments[" + i + "]");
            }
            splitNames.append("if (").append(quote(split)).append(".equals(service)) return true;\n");
            entryDispatch.append("if (").append(quote(split)).append(".equals(service)) return entry_")
                    .append(javaName(split)).append("(").append(args).append(");\n");
            if (publishableBook.contains(split))
                publishDispatch.append("if (").append(quote(split)).append(".equals(service)) { book_")
                        .append(javaName(split)).append("(").append(args).append(", carry); return true; }\n");
            int bookStart = bookDispatchText.length();
            bookDispatchText.append("if (").append(quote(split)).append(".equals(service)) {\n");
            bookDispatch = true;
            dispatch(bookDispatchText, info.parameters(), info.plan(), info.scope());
            bookDispatch = false;
            bookTexts.put(split, bookDispatchText.substring(bookStart));
            bookDispatchText.append("return; }\n");
        }
        if (!splitCarry.isEmpty()) {
            splitText.append("    public boolean splitEntry(String service) {\n").append(splitNames)
                    .append("return false;\n}\n")
                    .append("    public Object[] executeEntry(String service, Object[] arguments, HostedPushInvocation call) {\n")
                    .append(entryDispatch).append("throw new IllegalArgumentException(\"PUSH_SERVICE_UNKNOWN\");\n}\n")
                    .append("    public void executeLadder(String service, Object[] arguments, Object[] carry, HostedPushInvocation call) {\n")
                    .append(bookDispatchText).append("throw new IllegalArgumentException(\"PUSH_SERVICE_UNKNOWN\");\n}\n");
            if (!publishDispatch.isEmpty()) {
                splitText.append("    public boolean publishesLadder(String service) {\n");
                for (var service : splitCarry.keySet())
                    if (publishableBook.contains(service))
                        splitText.append("if (").append(quote(service)).append(".equals(service)) return true;\n");
                splitText.append("return false;\n}\n")
                        .append("    public boolean publishLadder(String service, Object[] arguments, Object[] carry, HostedPushInvocation call) {\n")
                        .append(publishDispatch).append("return false;\n}\n");
            }
        }
        var retiring = retirementTypes();
        var retirement = retirementMethods(retiring);
        boolean splitUnit = !splitCarry.isEmpty();
        if (splitUnit) registerEntryMoves();
        resolveCreditCells(retirement, splitUnit);
        resolveSharedTransfers();
        retirement = resolveMoves(methods, retirement, splitUnit);
        var layouts = layouts(retiring);
        if (typedCalls && !publishableBook.isEmpty()) {
            var lanes = laneMethods(new ArrayList<>(members.keySet()), methods.toString());
            if (!lanes.isEmpty()) {
                splitText.append(lanes);
                layouts = laneResets(layouts);
            }
        }
        var constants = new StringBuilder();
        numbers.forEach((value, name) -> constants.append("private static final BigDecimal ").append(name)
                .append(" = HostedPushNumbers.literal(").append(quote(value)).append(");\n"));
        String badService = "throw new IllegalArgumentException(\"PUSH_SERVICE_UNKNOWN\");";
        String bindingMethod = bindingCounts.isEmpty() ? "" : """
                    public int bindingCount(String service) {
                        %s
                        return parameterCount(service);
                    }
                """.formatted(bindingCounts);
        String java = """
                package %s;

                import com.servpp.calc.CalcRejection;
                import com.servpp.hosted.spi.HostedPushInvocation;
                import com.servpp.hosted.spi.HostedPushRow;
                import com.servpp.hosted.spi.HostedPushRow.LocalArray;
                import com.servpp.hosted.spi.PushDecimal;
                import com.servpp.hosted.spi.HostedPushNumbers;
                import com.servpp.hosted.spi.HostedPushUnit;
                %simport java.math.BigDecimal;
                import java.math.RoundingMode;
                import java.util.ArrayList;
                import java.util.List;
                import java.util.Objects;

                public final class %s implements HostedPushUnit {
                    %s
                    %s
                    public int parameterCount(String service) {
                        %s
                        return -1;
                    }
                    %s
                    public Object[] bind(String service, HostedPushInvocation call) {
                        %s
                        %s
                    }
                    public void execute(String service, Object[] arguments, HostedPushInvocation call) {
                        %s
                        %s
                    }
                    public void results(String service, Object[] arguments, HostedPushInvocation call) {
                        %s
                        %s
                    }
                    %s
                    %s
                    %s
                    %s
                }
                """.formatted(packageName,
                decimalDefault == null ? "" : "import com.servpp.hosted.spi.HostedPushFixed;\n",
                className, constants, layouts, counts, bindingMethod, bind, badService, dispatch, badService,
                results, badService, splitText, methods, retirement, helpers);
        if (java.contains("@@MOVE")) throw unsupported("an unresolved quantum move mark");
        if (typedTransfers) java = resolveTyped(java);
        if (!columnFields.isEmpty()) java = resolveColumns(java);
        if (slotType != null) java = resolveSlots(java);
        String reports = this.domain.getRuleBlock().getHostedSettings().getOrDefault("hosted.reports", "rows");
        if (reports.equals("tuples")) java = reportTuples(java);
        else if (!reports.equals("rows")) throw unsupported("hosted.reports = " + reports + " (rows or tuples)");
        if (lanesFused) java = fuseLaneRounds(java);
        if (reverseRollback && reports.equals("tuples")) java = freshReportWrites(java);
        // the compiled wire decoders go in after the textual passes above, which never see them.
        String wire = PushWireJava.unitMembers(projection);
        if (!wire.isEmpty()) {
            int end = java.lastIndexOf('}');
            java = java.substring(0, end) + wire + java.substring(end);
        }
        return new Source(packageName + "." + className, java);
    }

    private void dispatch(StringBuilder out, List<SppLocalVar> parameters, PushSchedulePlan plan,
                          Map<String, SppLocalVar> scope) {
        for (int i = 0; i < parameters.size(); i++) {
            var parameter = parameters.get(i);
            String type = javaType(parameter.getType());
            out.append(type).append(" ").append(variable(parameter.getName(), false)).append(" = (").append(type)
                    .append(") arguments[").append(i).append("];\n");
        }
        for (var step : plan.steps()) {
            for (var value : step.newValues()) {
                String type = javaType(value.parameter().getType());
                String name = variable(value.name(), false);
                if (value.fresh()) {
                    out.append(type).append(" ").append(name).append(" = call.create(new ").append(type).append("());\n");
                    out.append("arguments[").append(parameters.size() + value.resultIndex()).append("] = ").append(name).append(";\n");
                } else {
                    String owner = variable(value.owner(), false);
                    var field = field((SppClass) scope.get(owner).getType(), value.resident().key());
                    String key = name + "_key";
                    out.append("Object ").append(key).append(" = ").append(owner).append(".field(")
                            .append(slot(field)).append(");\n");
                    out.append("if (").append(key).append(" == null) throw new CalcRejection(\"PUSH_PARTICIPANT_NOT_FOUND\");\n");
                    out.append(type).append(" ").append(name).append(" = (").append(type).append(") call.resident(")
                            .append(quote(value.resident().type())).append(", ").append(typeId((SppClass) value.parameter().getType()))
                            .append(", ").append(key).append(");\n");
                }
            }
            boolean first = step == plan.steps().get(0);
            if (bookDispatch && first && publishableBook.contains(step.service().getFuncName()))
                out.append("if (!call.ladderPublished()) ");
            out.append(bookDispatch && first ? "book_" : "run_").append(javaName(step.service().getFuncName())).append("(call");
            for (String name : step.arguments()) out.append(", ").append(variable(name, false));
            out.append(bookDispatch && first ? ", carry);\n" : ");\n");
            if (first && plan.steps().size() > 1 && !bookDispatch) out.append("call.entryDone();\n");
        }
    }

    private void bind(StringBuilder out, List<SppLocalVar> parameters, List<Map<String, Object>> inputs) {
        var owners = new LinkedHashMap<String, List<String>>();
        var rows = new LinkedHashMap<String, SppClass>();
        var arrays = new LinkedHashMap<String, SppLocalVar>();
        for (var parameter : parameters) {
            if (parameter.getArrayDimension() == 1) arrays.put(parameter.getName(), parameter);
            else rows.put(parameter.getName(), (SppClass) parameter.getType());
        }
        for (var input : inputs) {
            String path = CalcTree.text(input, "path");
            if (arrays.containsKey(path.split("\\.")[0])) {
                if (!arrays.containsKey(path) || CalcTree.integer(input, "dimensions") != 1)
                    throw unsupported("projected input " + path);
                continue;
            }
            String[] parts = path.split("\\.");
            String parent = parts[0];
            for (int i = 1; i <= parts.length; i++) {
                var type = rows.get(parent);
                if (input.containsKey("keyOf") && type != null && type.getName().equals(input.get("keyOf"))) {
                    owners.computeIfAbsent(parent, ignored -> new ArrayList<>()).add(path);
                    break;
                }
                if (i == parts.length - 1) break;
                var child = field(type, parts[i]);
                if (child.getArrayDimension() != 0 || !(child.getType() instanceof SppClass model))
                    throw unsupported("projected input " + path);
                parent += "." + child.getName();
                rows.putIfAbsent(parent, model);
            }
        }
        for (var row : rows.entrySet()) {
            String path = row.getKey();
            String variable = bindingVariable(path);
            var keys = owners.get(path);
            String type = javaType(row.getValue());
            out.append(type).append(" ").append(variable).append(" = ");
            if (keys == null) out.append("call.create(new ").append(type).append("());\n");
            else if (keys.size() == 1) out.append("(").append(type).append(") call.keyed(")
                    .append(indexOf(inputs, keys.get(0))).append(", ").append(typeId(row.getValue())).append(");\n");
            else out.append("(").append(type).append(") call.keyed(")
                    .append(keys.stream().map(HostedPushJava::quote).collect(Collectors.joining(", "))).append(");\n");
            int separator = path.lastIndexOf('.');
            if (separator >= 0) {
                String parent = path.substring(0, separator);
                var destination = field(rows.get(parent), path.substring(separator + 1));
                out.append(write(bindingVariable(parent), destination, variable)).append("\n");
            }
        }
        for (var array : arrays.values()) bindArray(out, array, inputs);
        for (var input : inputs) {
            if (input.containsKey("keyOf")) continue;
            String path = CalcTree.text(input, "path");
            if (arrays.containsKey(path)) continue;
            int separator = path.lastIndexOf('.');
            if (separator < 0 || CalcTree.integer(input, "dimensions") != 0) throw unsupported("projected input " + path);
            String parent = path.substring(0, separator);
            var field = field(rows.get(parent), path.substring(separator + 1));
            projectedInput = input;
            projectedIndex = indexOf(inputs, path);
            out.append(bindWrite(bindingVariable(parent), rows.get(parent), field, "call.input(" + indexOf(inputs, path) + ")"))
                    .append("\n");
        }
    }

    /**
     * An array of per-call values: a calculation-local array filled from the decoded rows (Object[][] in element-field
     * order, wire order kept), each element a fresh row written by the scalar input rules. Null and absent (the member
     * never reads the array, so it is not projected) both bind an empty array, as the local target reads them.
     */
    private void bindArray(StringBuilder out, SppLocalVar array, List<Map<String, Object>> inputs) {
        var element = (SppClass) array.getType();
        String type = javaType(element);
        String variable = bindingVariable(array.getName());
        out.append("LocalArray<").append(type).append("> ").append(variable).append(" = call.localArray();\n");
        Map<String, Object> input = null;
        for (var candidate : inputs) if (array.getName().equals(CalcTree.text(candidate, "path"))) input = candidate;
        if (input == null) return;
        int index = indexOf(inputs, array.getName());
        out.append("{ Object[][] $rows = (Object[][]) call.input(").append(index).append(");\nif ($rows != null) for (Object[] $values : $rows) {\n")
                .append(type).append(" $row = call.create(new ").append(type).append("());\n");
        var elements = CalcTree.<Map<String, Object>>list(input, "elements");
        for (int j = 0; j < elements.size(); j++) {
            projectedInput = elements.get(j);
            projectedIndex = -1;
            out.append(bindWrite("$row", element, field(element, CalcTree.text(elements.get(j), "path")), "$values[" + j + "]"))
                    .append("\n");
        }
        projectedInput = null;
        out.append(variable).append(".append($row);\n}\n}\n");
    }

    /** The Java type of a member or calculation parameter: a row, or a calculation-local array of rows. */
    private String parameterType(SppLocalVar parameter) {
        return parameter.getArrayDimension() == 1 ? "LocalArray<" + javaType(parameter.getType()) + ">" : javaType(parameter.getType());
    }

    private static int indexOf(List<Map<String, Object>> inputs, String path) {
        for (int index = 0; index < inputs.size(); index++)
            if (path.equals(CalcTree.text(inputs.get(index), "path"))) return index;
        throw new IllegalStateException("Unknown projected input " + path);
    }

    private int typeId(SppClass type) {
        int index = 0;
        for (var candidate : participants.values()) {
            if (candidate == type || candidate.getName().equals(type.getName())) return index;
            index++;
        }
        throw new IllegalStateException("Unknown participant " + type.getName());
    }

    /** A bind-time row is not linked anywhere yet, so scalar inputs are plain field stores. */
    private Map<String, Object> projectedInput;
    private int projectedIndex;

    private boolean decimalInput() {
        return projectedInput != null && projectedInput.containsKey("precision") && projectedInput.containsKey("scale")
                && !projectedInput.containsKey("members");
    }

    private String bindWrite(String owner, SppClass type, SppField field, String value) {
        boolean leaf = type != null && type.getRetireCondition() == null
                && type.getSppFieldList().stream().noneMatch(member -> participant(member.getType()) || member.getArrayDimension() != 0);
        if (!leaf || field.isQuantum() || participant(field.getType()) || field.getArrayDimension() != 0)
            return write(owner, field, value);
        String source = numeric(field.getType()) ? "HostedPushNumbers.decimal(" + value + ")" : value;
        if (compact(field) && decimalInput() && value.equals("call.input(" + projectedIndex + ")"))
            return owner + "." + member(field) + " = call.inputWord(" + projectedIndex + ", " + scale(field) + ", " + limit(field)
                    + ", RoundingMode." + rounding(field) + ");";
        if (compact(field)) return owner + "." + member(field) + " = " + word(field, source, rounding(field)) + ";";
        if (wide(field) && decimalInput() && value.equals("call.input(" + projectedIndex + ")")) {
            String member = owner + "." + member(field);
            return "if (call.inputPresent(" + projectedIndex + ")) { Object value = null; long word = call.inputCompactWide("
                    + projectedIndex + ", " + dimensions(field) + "); if (word == HostedPushNumbers.ABSENT) { value = call.input("
                    + projectedIndex + "); " + restoreAssignment(owner + ".", field) + " } else { " + member + "_hi = word >> 63; "
                    + member + "_lo = word; } }";
        }
        if (wide(field)) {
            String member = owner + "." + member(field);
            return "{ Object value = " + value + "; if (value != null) { long word = HostedPushNumbers.compactWideInput(value, "
                    + dimensions(field) + "); if (word == HostedPushNumbers.ABSENT) "
                    + restoreAssignment(owner + ".", field) + " else { " + member + "_hi = word >> 63; "
                    + member + "_lo = word; } } }";
        }
        return "{ Object value = " + value + "; " + restoreAssignment(owner + ".", field) + " }";
    }

    private void method(StringBuilder out, SppService service) {
        var scope = new LinkedHashMap<String, SppLocalVar>();
        arrayParameters = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        out.append("private static void run_").append(javaName(service.getFuncName())).append("(HostedPushInvocation call");
        for (var parameter : service.getServiceBody().getSppLocalVarList()) {
            String name = variable(parameter.getName(), false);
            if (parameter.getArrayDimension() != 0 && (parameter.getArrayDimension() > 1 || valueArrayGap(parameter) != null))
                throw unsupported("calculate collection parameter " + parameter.getName() + " of " + service.getFuncName());
            out.append(", ").append(parameterType(parameter)).append(" ").append(name);
            scope.put(name, parameter);
            if (parameter.getArrayDimension() == 1) arrayParameters.add(parameter);
            if (parameter.getType() instanceof SppClass type && participant(type)) collect(type);
        }
        out.append(") {\n");
        var parameters = List.copyOf(scope.entrySet());
        var statements = service.getDeclaredJavaStatements();
        assignedLocals = new java.util.HashSet<>();
        collectLocalAssignments(statements, assignedLocals);
        statements(out, statements, scope);
        if (service.isDeclaredQuantumService()) {
            boolean retires = parameters.stream().anyMatch(parameter -> parameter.getValue().getArrayDimension() == 0
                    && parameter.getValue().getType() instanceof SppClass type
                    && participant(type) && mayRetire(type, new java.util.HashSet<>()));
            if (retires) out.append("if (call.fast()) call.retireWritten(); else {\ncall.beginRetirement();\n");
            for (var parameter : parameters) {
                if (parameter.getValue().getArrayDimension() == 0 && parameter.getValue().getType() instanceof SppClass type
                        && participant(type) && mayRetire(type, new java.util.HashSet<>()))
                    out.append("retire_").append(javaName(type.getName())).append("(call, ").append(parameter.getKey()).append(");\n");
            }
            if (retires) out.append("}\n");
        }
        String checkName = domain.getRuleBlock().getPushRollbackChecks().get(service.getFuncName());
        if (checkName != null) {
            var check = services.get(checkName);
            functions.put(checkName, check);
            reached(checkName);
            var arguments = com.servpp.lang.models.app.ServiceScheduleBindings.arguments(service, check, new ArrayList<>());
            out.append("try { run_").append(javaName(checkName)).append("(call");
            for (int index : arguments) out.append(", ").append(parameters.get(index).getKey());
            out.append("); } catch (CalcRejection rejection) { call.rollback(); }\n");
        }
        out.append("}\n");
    }

    private boolean mayRetire(SppClass type, Set<SppClass> seen) {
        if (type.getRetireCondition() != null) return true;
        if (!seen.add(type)) return false;
        for (var field : type.getSppFieldList())
            if (field.getType() instanceof SppClass child && participant(child) && mayRetire(child, seen)) return true;
        return false;
    }

    private void collect(SppClass type) {
        if (participants.putIfAbsent(type.getName(), type) != null) return;
        for (var field : type.getSppFieldList()) {
            if (field.getType() instanceof SppClass child && participant(child)) collect(child);
        }
    }

    private Set<SppClass> retirementTypes() {
        var retiring = new java.util.HashSet<SppClass>();
        for (var type : participants.values())
            if (type.getRetireCondition() != null) retiring.add(type);
        while (retiring.addAll(participants.values().stream().filter(type -> type.getSppFieldList().stream()
                .anyMatch(field -> retiring.contains(field.getType()))).toList())) {
            // Propagate to every ancestor, including classes in mutually recursive layouts.
        }
        return retiring;
    }

    private static boolean localRetirementPredicate(IExpression expression) {
        return switch (expression) {
            case null -> true;
            case Literal ignored -> true;
            case EnumValue ignored -> true;
            case CalculationReference reference -> {
                String path = reference.getValue();
                String root = "$sppRetire.";
                if (path.startsWith(root)) path = path.substring(root.length());
                if ("length".equals(reference.collectionMember)) path = path.substring(0, path.lastIndexOf('.'));
                yield reference.filterReceiver == null && path.indexOf('.') < 0;
            }
            case ConditionalExpression choice -> localRetirementPredicate(choice.getCondition())
                    && localRetirementPredicate(choice.getWhenTrue()) && localRetirementPredicate(choice.getWhenFalse());
            case IOperationExpression operation -> localRetirementPredicate(operation.getLeft())
                    && localRetirementPredicate(operation.getRight());
            default -> false;
        };
    }

    private String retirementMethods(Set<SppClass> retiring) {
        var out = new StringBuilder();
        for (var type : participants.values()) {
            String name = "retire_" + javaName(type.getName());
            var scope = new LinkedHashMap<String, SppLocalVar>();
            var retired = new SppLocalVar(type, "$sppRetire");
            String row = variable(retired.getName(), false);
            scope.put(row, retired);
            out.append("private static boolean ").append(name).append("(HostedPushInvocation call, ").append(javaType(type)).append(" ")
                    .append(row).append(") {\nif (").append(row).append(" == null) return false;\n")
                    .append("if (call.visitRetirement(").append(row).append(")) {\n");
            for (var field : type.getSppFieldList()) {
                if (!(field.getType() instanceof SppClass child) || !retiring.contains(child)) continue;
                String function = "retire_" + javaName(child.getName());
                if (field.getArrayDimension() == 1) {
                    String childType = javaType(child);
                    out.append("for (int index = 0, count = call.retirementCount(").append(row).append(", ").append(slot(field))
                            .append("); index < count; index++) {\n").append(childType)
                            .append(" item = (").append(childType).append(") call.retirementCandidate(")
                            .append(row).append(", ").append(slot(field)).append(", index);\nif (")
                            .append(function).append("(call, item)) call.remove(")
                            .append(row).append(", ").append(slot(field)).append(", item);\n}\n");
                } else if (field.getArrayDimension() == 0) {
                    out.append(function).append("(call, ").append(readField(row, field)).append(");\n");
                }
            }
            out.append("}\n");
            if (type.getRetireCondition() == null) out.append("return false;\n");
            else {
                out.append("if (!(").append(expression(type.getRetireCondition(), scope)).append(")) return false;\n");
                checkRemovable(out, type, row);
                out.append("return true;\n");
            }
            out.append("}\n");
            if (type.getRetireCondition() != null) {
                out.append("private static boolean retirable_").append(javaName(type.getName())).append("(")
                        .append(javaType(type)).append(" ").append(row).append(") {\n");
                out.append("if (!(").append(expression(type.getRetireCondition(), scope)).append(")) return false;\n");
                checkRemovable(out, type, row);
                out.append("return true;\n}\n");
            }
        }
        return out.toString();
    }

    private void statements(StringBuilder out, List<IJavaStatement> statements, LinkedHashMap<String, SppLocalVar> scope) {
        for (var statement : statements) {
            switch (statement) {
                case CalculationRule rule -> {
                    out.append("if (").append(expression(rule.getCondition(), scope)).append(") {\n");
                    statements(out, rule.getWhenTrue(), new LinkedHashMap<>(scope));
                    out.append("} else {\n");
                    statements(out, rule.getWhenFalse(), new LinkedHashMap<>(scope));
                    out.append("}\n");
                }
                case CalculationControl control -> control(out, control, scope);
                case QuantumTransferStatement transfer -> {
                    var from = address(transfer.source(), scope);
                    var to = address(transfer.destination(), scope);
                    transfer(out, from, to, transfer.amount(), scope);
                }
                case RequireStatement require -> out.append("if (!(").append(expression(require.getCondition(), scope))
                        .append(")) throw new CalcRejection(").append(expression(require.getRejectionCode(), scope)).append(");\n");
                case CalculationServiceCall call -> {
                    if (call.callee == null || !call.roleBindings.isEmpty()) throw unsupported("calculate role binding");
                    functions.putIfAbsent(call.callee.getFuncName(), call.callee);
                    reached(call.callee.getFuncName());
                    out.append("run_").append(javaName(call.callee.getFuncName())).append("(call");
                    var formals = call.callee.getServiceBody().getSppLocalVarList();
                    for (int i = 0; i < call.resolvedArguments.size(); i++) {
                        var argument = call.resolvedArguments.get(i);
                        out.append(", ").append(i < formals.size() && formals.get(i).getArrayDimension() == 1
                                ? localArrayArgument(argument, scope, formals.get(i), call.callee) : expression(argument, scope));
                    }
                    out.append(");\n");
                }
                case IOperationExpression operation when operation.getOperation() instanceof IAssignOperation assignment
                        && operation.getLeft() instanceof Reference target ->
                        assign(out, target, operation.getRight(), assignment.getAssocOperation(), scope);
                default -> throw unsupported(statement.getClass().getSimpleName());
            }
        }
    }

    private static void collectLocalAssignments(List<IJavaStatement> statements, Set<SppLocalVar> assigned) {
        for (var statement : statements) {
            switch (statement) {
                case CalculationRule rule -> {
                    collectLocalAssignments(rule.getWhenTrue(), assigned);
                    collectLocalAssignments(rule.getWhenFalse(), assigned);
                }
                case CalculationControl control -> collectLocalAssignments(control.body, assigned);
                case IOperationExpression operation when operation.getOperation() instanceof IAssignOperation
                        && operation.getLeft() instanceof CalculationReference target && target.local
                        && target.field == target.root -> assigned.add(target.root);
                default -> { }
            }
        }
    }

    private SppLocalVar localStorage(CalculationControl control, LinkedHashMap<String, SppLocalVar> scope) {
        var local = control.local;
        if (decimalDefault != null || control.condition == null || !decimal(local.getType()) || precision(local) != 0
                || assignedLocals.contains(local)) return local;
        Integer scale = unitsScale(control.condition, scope);
        if (scale == null) return local;
        Word initializer = wordExpression(control.condition, scope, scale, true);
        if (initializer == null || initializer.digits > 18) return local;
        var storage = new SppLocalVar(local.getType(), local.getName());
        storage.setDeclaredNumericSpecification(local.getType().getName() + "(18," + scale + ")");
        return storage;
    }

    private void control(StringBuilder out, CalculationControl control, LinkedHashMap<String, SppLocalVar> scope) {
        switch (control.kind) {
            case EMPTY -> { }
            case BREAK -> {
                var ctx = loops.peek();
                if (ctx != null && ctx.extracted) out.append("return ").append(exitFlags(ctx, true)).append(";\n");
                else out.append("break;\n");
            }
            case CONTINUE -> {
                var ctx = loops.peek();
                if (ctx != null && ctx.extracted) out.append("return ").append(exitFlags(ctx, false)).append(";\n");
                else out.append("continue;\n");
            }
            case BLOCK -> {
                out.append("{\n");
                statements(out, control.body, new LinkedHashMap<>(scope));
                out.append("}\n");
            }
            case LOCAL -> {
                boolean flat = flatLocals;
                flatLocals = false;
                String name = variable(control.local.getName(), true);
                var local = control.local.getArrayDimension() == 0 ? localStorage(control, scope) : control.local;
                boolean zeroCopy = zeroCopy(local, control.condition);
                if (control.local.getArrayDimension() == 1) {
                    String element = javaType(control.local.getType());
                    out.append("LocalArray<").append(element).append("> ").append(name)
                            .append(" = call.localArray();\n");
                    if (control.condition != null)
                        replace(out, new Address(name, null), expression(control.condition, scope));
                } else if (decimalDefault != null && (decimal(local.getType()) || integerLocal(local))) {
                    int precision = precision(local);
                    // a short/int/long local (a counter, an index) is a fixed-point word of scale 0
                    var format = integerLocal(local) ? new DecimalRepresentation(18, 0, false)
                            : precision == 0 ? decimalDefault : new DecimalRepresentation(precision, scale(local),
                            precision <= 38 && (precision > 18 || !compact(local)));
                    String word = precision == 0 && control.condition != null && wordScale() != null
                            ? wordValue(control.condition, scope, wordScale()) : null;
                    if (word != null) {
                        format = new DecimalRepresentation(19, wordScale(), false);
                        out.append("long ").append(name).append(" = ").append(copyWord(word, zeroCopy)).append(";\n");
                    } else if (control.condition != null) {
                        var initial = fixedAtF(control.condition, scope, format.scale(), zeroCopy);
                        if (format.wide()) {
                            out.append("long ").append(name).append("_hi, ").append(name).append("_lo;\n{\n");
                            storeLoweredPair(out, initial, format, name);
                            out.append("}\n");
                        } else {
                            String stored = storeLowered(out, initial, format);
                            out.append("long ").append(name).append(" = ").append(stored).append(";\n");
                        }
                    } else {
                        if (format.wide())
                            out.append("long ").append(name).append("_hi = ").append(ABSENT_HIGH).append(", ").append(name)
                                    .append("_lo = 0;\n");
                        else out.append(format.wide() ? "PushDecimal.Int128 " : "long ").append(name).append(";\n");
                    }
                    fixedLocals.put(local, format);
                } else if (!compact(local) && precision(local) == 0 && decimal(local.getType()) && control.condition != null
                        && declareWideLocal(out, name, local, control.condition, scope)) {
                    // Both words and the fallback have already been declared.
                } else {
                    boolean compact = compact(local);
                    out.append(compact ? "long" : javaType(local.getType())).append(" ").append(name);
                    if (control.condition != null) {
                        String value = compact ? units(control.condition, scope, scale(local), true) : null;
                        if (value != null) value = "HostedPushNumbers.fitWord(" + copyWord(value, zeroCopy) + ", " + limit(local) + ")";
                        else {
                            value = copyValue(expression(control.condition, scope), zeroCopy, declaredScale(local));
                            value = compact ? word(local, value, rounding(local)) : convert(local, value);
                        }
                        out.append(" = ").append(value);
                    }
                    out.append(";\n");
                }
                scope.put(name, local);
                if (!flat) statements(out, control.body, scope);
            }
            case EACH -> {
                String name = variable(control.local.getName(), true);
                if (!participant(control.local.getType())) throw unsupported("non-participant foreach");
                String iterator = foreachIterator(control, scope);
                String source = iterator == null ? expression(control.condition, scope) : null;
                String single = freshField == null || source == null ? null : "HostedPushRow.elements(";
                if (single != null && source.startsWith(single) && source.endsWith("." + plainMember(freshField) + ")")
                        && source.indexOf('(', single.length()) < 0) {
                    String owner = source.substring(single.length(), source.length() - plainMember(freshField).length() - 2);
                    String type = javaType(control.local.getType());
                    // one item at most (hosted.reconcile.fresh = single): a loop that runs once, break/continue as before
                    out.append("{ ").append(type).append(" ").append(name).append(" = ").append(owner).append(".")
                            .append(freshMember(freshField)).append("; if (").append(name).append(" != null) do {\n");
                    if (cachesSlots(control)) { out.append(slotCache(name)); slotLoopLocals.add(control.local); }
                    var nested = new LinkedHashMap<>(scope);
                    nested.put(name, control.local);
                    out.append(loopBody(control, nested, scope));
                    out.append("} while (false); }\n");
                    return;
                }
                if (iterator == null && source.startsWith("HostedPushRow.elements(")
                        && source.endsWith(")") && source.indexOf('(', 23) < 0) {
                    String array = "$array" + temporary++, position = "$at" + temporary++;
                    out.append("{ var ").append(array).append(" = ").append(source, "HostedPushRow.elements(".length(), source.length() - 1)
                            .append("; if (").append(array).append(" != null) for (var ").append(position).append(" = ").append(array)
                            .append(".first(); ").append(position).append(" != null; ").append(position).append(" = ").append(array)
                            .append(".following(").append(position).append(")) {\n")
                            .append(javaType(control.local.getType())).append(" ").append(name).append(" = ").append(array)
                            .append(".value(").append(position).append(");\n");
                } else if (iterator == null) {
                    String items = "$items" + temporary++;
                    out.append("{ var ").append(items).append(" = ").append(source)
                            .append("; if (!").append(items).append(".isEmpty()) for (")
                            .append(javaType(control.local.getType())).append(" ").append(name)
                            .append(" : ").append(items).append(") {\n");
                } else if (rangeLoop != null) {
                    // static levels: walk the live bitmap from the bound, no iterator object; others fall back
                    String[] walk = rangeLoop;
                    String type = javaType(control.local.getType());
                    String o = "$levels" + temporary++, c = "$level" + temporary++, it = "$walk" + temporary++, k = "$bound" + temporary++;
                    String args = walk[1] + ", " + k + ", " + walk[3] + ", " + walk[4];
                    out.append("{ var ").append(o).append(" = ").append(walk[0]).append("; long ").append(k).append(" = ").append(walk[2])
                            .append("; Object ").append(c).append(" = ").append(o).append(" == null ? null : ").append(o)
                            .append(".rangeFirst(").append(args).append("); java.util.Iterator<").append(type).append("> ").append(it)
                            .append(" = null;\nif (").append(c).append(" == HostedPushRow.Array.NO_RANGE) { ").append(it).append(" = ")
                            .append(iterator).append("; ").append(c).append(" = ").append(it).append(".hasNext() ? ").append(it)
                            .append(".next() : null; }\nfor (; ").append(c).append(" != null; ").append(c).append(" = ").append(it)
                            .append(" != null ? (").append(it).append(".hasNext() ? ").append(it).append(".next() : null) : ")
                            .append(o).append(".rangeFollowing(").append(c).append(", ").append(args).append(")) {\n")
                            .append(type).append(" ").append(name).append(" = (").append(type).append(") ").append(c).append(";\n");
                    iterator = null;
                } else {
                    String cursor = "$cursor" + temporary++;
                    out.append("for (var ").append(cursor).append(" = ").append(iterator).append("; ")
                            .append(cursor).append(".hasNext();) {\nvar ").append(name).append(" = ")
                            .append(cursor).append(".next();\n");
                }
                if (cachesSlots(control)) {
                    out.append(slotCache(name));
                    slotLoopLocals.add(control.local);
                }
                var nested = new LinkedHashMap<>(scope);
                nested.put(name, control.local);
                out.append(loopBody(control, nested, scope));
                out.append(iterator == null ? "} }\n" : "}\n");
            }
            default -> throw unsupported(control.kind.name());
        }
    }

    /** Set by foreachIterator when the walk may run on static levels without an iterator: owner array, comparison, word, scale, reverse. */
    private String[] rangeLoop;

    private String foreachIterator(CalculationControl control, LinkedHashMap<String, SppLocalVar> scope) {
        rangeLoop = null;
        IExpression source = control.condition;
        boolean reverse = source instanceof OperationExpression operation && operation.collectionDimension == 1
                && operation.getLeft() == null && "-".equals(operation.getOperation().getOperator());
        if (reverse) source = ((OperationExpression) source).getRight();
        if (!(source instanceof ArrayExpression filter) || filter.member != null) return null;
        var range = range(filter, scope);
        if (range == null || !domain.usesRingArray(range.array.field)
                || mayModifyCollection(control.body, range.array.field)) return null;

        String method = "iterate_" + temporary++;
        String fallback = filter(filter, scope, true);
        if (reverse) fallback += ".reversed()";
        helpers.append("private static java.util.Iterator<").append(javaType(filter.getReturnType()))
                .append("> ").append(method).append("(HostedPushInvocation call");
        helperParameters(scope);
        helpers.append(") {\nvar ordered = ").append(range.array.owner).append(".").append(member(range.array.field))
                .append(";\nif (ordered == null || ordered.isEmpty()) return List.<")
                .append(javaType(filter.getReturnType())).append(">of().iterator();\n")
                .append("var cursor = ordered.orderIterator(").append(quote(range.comparison)).append(", ")
                .append(orderBound(range, scope)).append(", ").append(reverse)
                .append(");\nreturn cursor == null ? ").append(fallback).append(".iterator() : cursor; }\n");
        if (slotType != null && filter.getReturnType() == slotItems.getParent()) {
            var keyField = wordKey(range);
            String word = keyField == null ? null : units(range.bound, scope, scale(keyField), false);
            if (word != null)
                rangeLoop = new String[]{range.array.owner + "." + member(range.array.field), quote(range.comparison), word,
                        Integer.toString(scale(keyField)), Boolean.toString(reverse)};
        }
        return method + "(call, " + helperArguments(scope) + ")";
    }

    private static boolean mayModifyCollection(List<IJavaStatement> statements, SppField collection) {
        for (var statement : statements) {
            boolean modifies = switch (statement) {
                case CalculationRule rule -> mayModifyCollection(rule.getWhenTrue(), collection)
                        || mayModifyCollection(rule.getWhenFalse(), collection);
                case CalculationControl control -> mayModifyCollection(control.children(), collection);
                case CalculationServiceCall call -> true;
                case IOperationExpression operation when operation.getOperation() instanceof IAssignOperation ->
                        !(operation.getLeft() instanceof CalculationReference target) || target.field == collection;
                default -> false;
            };
            if (modifies) return true;
        }
        return false;
    }

    /** Only a plain copy to an optional field preserves a missing selection, including the chosen arm of a conditional. */
    private static boolean optionalSelection(IExpression expression) {
        var read = unwrap(expression);
        if (read instanceof ConditionalExpression choice)
            return optionalSelection(choice.getWhenTrue()) || optionalSelection(choice.getWhenFalse());
        return CollectionChain.nullableNumericRead(read) != null;
    }

    private String selectionCopy(IExpression expression, LinkedHashMap<String, SppLocalVar> scope) {
        var read = unwrap(expression);
        if (read instanceof ConditionalExpression choice)
            return "(" + expression(choice.getCondition(), scope) + " ? " + selectionCopy(choice.getWhenTrue(), scope)
                    + " : " + selectionCopy(choice.getWhenFalse(), scope) + ")";
        if (CollectionChain.nullableNumericRead(read) != null) return renderExpression(read, scope);
        return expression(expression, scope);
    }

    private void assign(StringBuilder out, Reference target, IExpression right, String compound,
                        LinkedHashMap<String, SppLocalVar> scope) {
        var address = address(target, scope);
        var field = address.field;
        var local = field == null ? scope.get(address.owner) : field;
        // An array change can also be spelled as an assignment of an array expression.
        if (local.getArrayDimension() == 1 && compound == null && right instanceof OperationExpression change
                && change.collectionDimension == 1 && change.getLeft() instanceof Reference source
                && source.getValue().equals(target.getValue())) {
            compound = change.getOperation().getOperator();
            right = change.getRight();
        }
        boolean zeroCopy = compound == null && zeroCopy(local, right);
        var fixedLocal = fixedLocals.get(local);
        if (field == null && fixedLocal != null) {
            String word = fixedLocal.wide() ? null : checkedAssignment(target, right, compound, scope, fixedLocal.scale());
            if (word != null) {
                word = copyWord(word, zeroCopy);
                out.append(address.owner).append(" = ").append(fixedLocal.precision() > 18 ? word
                        : "HostedPushNumbers.fitWord(" + word + ", 1" + "0".repeat(fixedLocal.precision()) + "L)").append(";\n");
                return;
            }
            out.append("{\n");
            var assigned = fixedAssignmentF(target, right, compound, scope, fixedLocal.scale(), zeroCopy);
            if (fixedLocal.wide()) {
                storeLoweredPair(out, assigned, fixedLocal, address.owner);
            } else {
                String stored = storeLowered(out, assigned, fixedLocal);
                out.append(address.owner).append(" = ").append(stored).append(";\n");
            }
            out.append("}\n");
        
            return;
        }
        boolean selection = compound == null && field != null && optionalSelection(right);
        if (decimalDefault != null && field != null && (compact(field) || wide(field)) && !selection) {
            String word = wide(field) ? null : stored(field) != null
                    ? checkedAssignment(target, right, compound, scope, scale(field))
                    : compound == null && wordScale() != null && (unwrap(right) instanceof Reference || wordLiteral(unwrap(right)) != null)
                    ? wordValue(right, scope, scale(field)) : null;
            if (word != null) {
                word = copyWord(word, zeroCopy);
                writeWord(out, address, field, "HostedPushNumbers.fitWord(" + word + ", " + limit(field) + ")");
                return;
            }
            var assigned = fixedAssignmentF(target, right, compound, scope, scale(field), zeroCopy);
            out.append("{\n");
            if (wide(field)) writeWideLowered(out, address.owner, field, assigned);
            else writeWord(out, address, field, narrowCode(lower(out, node(assigned)), limit(field)));
            out.append("}\n");
            return;
        
        }
        if (field == null && wideLocals.containsKey(local)) {
            writeWideLocal(out, address.owner, local, target, compound, right, scope);
            return;
        }
        if (compact(local)) {
            String value = units(right, scope, scale(local), compound == null);
            if (value != null && (compound == null || "+".equals(compound) || "-".equals(compound)
                    || "%".equals(compound))) {
                if (compound != null) {
                    String left = units(target, scope, scale(local), false);
                    value = "(" + left + " " + compound + " " + value + ")";
                }
                value = copyWord(value, zeroCopy);
                writeWord(out, address, local, "HostedPushNumbers.fitWord(" + value + ", " + limit(local) + ")");
                return;
            }
            String product = compound == null || "+".equals(compound) || "-".equals(compound)
                    ? productArguments(right, scope) : null;
            if (product != null) {
                String operation = compound == null ? "productWord(" : "accumulateProductWord("
                        + units(target, scope, scale(local), false) + ", " + "-".equals(compound) + ", ";
                writeWord(out, address, local, "HostedPushNumbers." + operation + product
                        + ", " + scale(local) + ", " + limit(local) + ", RoundingMode." + rounding(local) + ")");
                return;
            }
        }
        if (!selection && field != null && compound == null && integer(field) && !"short".equals(field.getType().getName())) {
            var source = numericField(unwrap(right), scope);
            if (source != null && field.getType().getName().equals(source.field.getType().getName())) {
                String value = source.owner + "." + member(source.field);
                if (zeroCopy)
                    value = value + " == null ? " + ("long".equals(field.getType().getName()) ? "0L" : "0") + " : " + value;
                else if (!source.field.isNullableNumeric())
                    value = "Objects.requireNonNull(" + value + ")";
                out.append("call.writeField(").append(address.owner).append(", ").append(slot(field))
                        .append(", ").append(value).append(");\n");
                return;
            }
        }
        if (!selection && field != null && wide(field) && !field.isQuantum()) {
            String mulAdd = compound == null && precision(field) == 38 && scale(field) == 0 ? wideMulAdd(right, scope) : null;
            if (mulAdd != null) {
                out.append(address.owner).append(".write_").append(plainMember(field)).append("(call, ").append(mulAdd).append(");\n");
                return;
            }
            if (compound == null && (copyWideField(out, address, right, scope)
                    || assignAbsoluteWideField(out, address, right, scope))) return;
        }
        String value = selection && field.isNullableNumeric() ? selectionCopy(right, scope) : expression(right, scope);
        value = copyValue(value, zeroCopy, declaredScale(local));
        if (local.getArrayDimension() == 1) {
            if ("+".equals(compound) || "-".equals(compound)) {
                if ("+".equals(compound)) out.append(append(address, value)).append("\n");
                else {
                    String name = "$removed" + temporary++;
                    out.append(javaType(local.getType())).append(" ").append(name).append(" = ").append(value).append(";\n");
                    checkRemovable(out, (SppClass) local.getType(), name);
                    if (field == null) out.append(address.owner).append(".remove(").append(name).append(");\n");
                    else out.append("call.remove(").append(address.owner).append(", ").append(address.arrayField())
                                .append(", ").append(name).append(");\n");
                }
            } else if (field != null && right instanceof ParticipantConstruction construction
                    && construction.isCollection() && construction.getElements().isEmpty()) {
                if (freshSingle(field))
                    out.append("if (").append(address.owner).append(".").append(freshMember(field)).append(" != null) call.writeField(")
                            .append(address.owner).append(", ").append(freshSlot(field)).append(", null);\n");
                else out.append("call.clear(").append(address.owner).append(", ").append(address.arrayField()).append(");\n");
            } else replace(out, address, value);
            return;
        }
        if (compound != null && !compound.isBlank()) value = arithmetic(compound, expression(target, scope), value);
        if (field == null && compact(local))
            writeWord(out, address, local, word(local, value, rounding(local)));
        else if (field == null) out.append(address.owner).append(" = ").append(convert(local, value)).append(";\n");
        else out.append(write(address.owner, field, value)).append("\n");
    }

    private record Scaled(String code, int scale) { }

    /**
     * A transfer amount as an exact scaled word, built from word fields and BigDecimal locals with + - * only.
     * Overflow or an inexact scale reduction throws, and the caller then evaluates the BigDecimal expression.
     */
    private String amountWord(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, int target) {
        var result = amountTerm(expr, scope, target);
        if (result == null || result.scale > target) return null;
        return rescaleWord(result, target);
    }

    private static String rescaleWord(Scaled word, int scale) {
        if (word.scale == scale) return word.code;
        return "Math.multiplyExact(" + word.code + ", 1" + "0".repeat(scale - word.scale) + "L)";
    }

    private Scaled amountTerm(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, int target) {
        expr = unwrap(expr);
        Integer sourceScale = unitsScale(expr, scope);
        if (sourceScale != null) {
            String code = units(expr, scope, sourceScale, false);
            return code == null ? null : new Scaled(code, sourceScale);
        }
        if (expr instanceof IOperationExpression operation && operation.getLeft() != null) {
            String operator = operation.getOperation().getOperator();
            var left = amountTerm(operation.getLeft(), scope, target);
            var right = amountTerm(operation.getRight(), scope, target);
            if (left == null || right == null) return null;
            switch (operator) {
                case "+", "-" -> {
                    int common = Math.max(left.scale, right.scale);
                    String method = "+".equals(operator) ? "addExact" : "subtractExact";
                    return new Scaled("Math." + method + "(" + rescaleWord(left, common) + ", " + rescaleWord(right, common) + ")", common);
                }
                case "*" -> {
                    int scale = left.scale + right.scale;
                    if (scale > target)
                        return new Scaled("HostedPushNumbers.mulDownWord(" + left.code + ", " + right.code + ", " + (scale - target) + ")", target);
                    return new Scaled("Math.multiplyExact(" + left.code + ", " + right.code + ")", scale);
                }
                default -> { return null; }
            }
        }
        if (expr instanceof Reference reference && numericExpression(reference)
                && !(reference instanceof CalculationReference resolved
                && (resolved.field instanceof SppConstant || resolved.collectionMember != null))) {
            return new Scaled("HostedPushNumbers.exactWord(" + expression(expr, scope) + ", " + target + ")", target);
        }
        return null;
    }

    private static IExpression unwrap(IExpression expr) {
        return switch (expr) {
            case CalculationFunction call when call.useQualifiedReference -> unwrap(call.substitute());
            case IOperationExpression operation when "(".equals(operation.getOperation().getOperator()) ->
                    unwrap(operation.getRight());
            case null, default -> expr;
        };
    }

    /** A long field as a Java long, or null when the expression is not a plain integer field reference. */
    private String longField(IExpression expr, LinkedHashMap<String, SppLocalVar> scope) {
        expr = unwrap(expr);
        if (!(expr instanceof Reference reference) || !numericExpression(reference)) return null;
        if (reference instanceof CalculationReference resolved
                && (resolved.field instanceof SppConstant || resolved.collectionMember != null)) return null;
        var address = address(reference, scope);
        if (address.field == null || address.field.getArrayDimension() != 0) return null;
        if (!"Long".equals(storageType(address.field))) return null;
        return address.owner + "." + member(address.field);
    }

    /** a * K + b over long fields and an unsigned 64-bit constant, evaluated in 128 bits without BigInteger. */
    private String wideMulAdd(IExpression expr, LinkedHashMap<String, SppLocalVar> scope) {
        expr = unwrap(expr);
        if (!(expr instanceof IOperationExpression sum) || sum.getLeft() == null || !"+".equals(sum.getOperation().getOperator()))
            return null;
        var product = unwrap(sum.getLeft());
        if (!(product instanceof IOperationExpression times) || times.getLeft() == null
                || !"*".equals(times.getOperation().getOperator())) return null;
        String a = longField(times.getLeft(), scope);
        String b = longField(sum.getRight(), scope);
        var constant = unwrap(times.getRight());
        String text = switch (constant) {
            case CalculationReference reference when reference.field instanceof SppConstant c && numeric(c.getType()) -> c.getLiteral();
            case Literal literal when numericExpression(literal) -> literal.getValue();
            default -> null;
        };
        if (a == null || b == null || text == null) return null;
        try {
            var base = new java.math.BigDecimal(NumericJavaRenderer.normalizeLiteral(text)).toBigIntegerExact();
            if (base.signum() < 0 || base.bitLength() > 64) return null;
            return "HostedPushNumbers.wideMulAdd(" + a + ", " + Long.toString(base.longValue()) + "L, " + b + ")";
        } catch (ArithmeticException | NumberFormatException notInteger) {
            return null;
        }
    }

    private static void writeWord(StringBuilder out, Address address, SppLocalVar target, String value) {
        if (target.isQuantum()) throw unsupported("assignment to quantum field");
        if (address.field == null) out.append(address.owner).append(" = ").append(value).append(";\n");
        else out.append(address.owner).append(".write_").append(plainMember(address.field))
                .append("(call, ").append(value).append(");\n");
    }

    private String productArguments(IExpression value, LinkedHashMap<String, SppLocalVar> scope) {
        if (!(value instanceof IOperationExpression product) || !"*".equals(product.getOperation().getOperator()))
            return null;
        var leftScale = unitsScale(product.getLeft(), scope);
        var rightScale = unitsScale(product.getRight(), scope);
        if (leftScale == null || rightScale == null) return null;
        String left = units(product.getLeft(), scope, leftScale, false);
        String right = units(product.getRight(), scope, rightScale, false);
        return left == null || right == null ? null : left + ", " + leftScale + ", " + right + ", " + rightScale;
    }

    private String append(Address array, String value) {
        var field = array.field;
        if (field == null) return array.owner + ".append(" + value + ");";
        if (freshSingle(field))
            return "call.append(" + array.owner + ", " + freshSlot(field) + ", " + value + ", null, false, true);";
        String key = field.getArrayOrderKey();
        var keyField = key == null ? null : field((SppClass) field.getType(), key);
        String order = key == null ? "null" : wide(keyField) ? boxedWide(value, keyField)
                : fieldValue(value, keyField);
        if (keyField != null && integer(keyField) && domain.usesRingArray(field)) {
            String keyMember = value + "." + member(keyField);
            String arguments = array.owner + ", " + array.arrayField() + ", " + value + ", ";
            return "if (" + keyMember + " == null) { call.append(" + arguments + "null, " + field.isArrayUnique()
                    + ", true); } else { call.appendWord(" + arguments + "HostedPushNumbers.integerWord(" + keyMember
                    + "), 0, " + field.isArrayUnique() + ", true); }";
        }
        if (keyField != null && compact(keyField) && domain.usesRingArray(field))
            return "call.appendWord(" + array.owner + ", " + array.arrayField() + ", " + value + ", HostedPushNumbers.requiredWord("
                    + value + "." + member(keyField) + "), " + scale(keyField) + ", " + field.isArrayUnique() + ", true);";
        return "call.append(" + array.owner + ", " + array.arrayField() + ", " + value + ", " + order
                + ", " + field.isArrayUnique() + ", " + domain.usesRingArray(field) + ");";
    }

    private void replace(StringBuilder out, Address array, String values) {
        if (array.field == null) {
            out.append(array.owner).append(".replace(").append(values).append(");\n");
            return;
        }
        String name = "$elements" + temporary++;
        out.append("{ var ").append(name).append(" = ").append(values).append(";\ncall.clear(")
                .append(array.owner).append(", ").append(array.arrayField()).append(");\n")
                .append("for (var item : ").append(name).append(") { ")
                .append(append(array, "item")).append(" }\n}\n");
    }

    private void checkRemovable(StringBuilder out, SppClass type, String value) {
        for (var field : type.getSppFieldList()) {
            if (!field.isQuantum()) continue;
            String quantity = compact(field) ? "HostedPushNumbers.zeroWord(" + value + "." + member(field) + ")"
                    : wide(field) ? "HostedPushNumbers.signWide(" + wideArguments(value, field) + ")"
                    : readField(value, field) + ".signum()";
            out.append("if (").append(quantity)
                    .append(" != 0) throw new CalcRejection(\"QUANTUM_ARRAY_ELEMENT_NOT_EMPTY\");\n");
        }
    }

    /** The expressions being rendered, innermost first: names the parent of a missing operand. */
    private final java.util.ArrayDeque<IExpression> rendering = new java.util.ArrayDeque<>();

    private String expression(IExpression expression, LinkedHashMap<String, SppLocalVar> scope) {
        if (expression == null)
            throw unsupported("missing operand" + (rendering.isEmpty() ? "" : " of " + rendering.peek().getExpr())
                    + "; keep the member out of the push group or spell the operand out in a local");
        rendering.push(expression);
        try {
            String value = renderExpression(expression, scope);
            var optional = CollectionChain.nullableNumericRead(expression);
            return optional == null ? value : "HostedPushNumbers.zero(" + value + ", " + declaredScale(optional) + ")";
        } finally {
            rendering.pop();
        }
    }

    /**
     * The array parameters of the method being generated. A member's array parameter holds per-call values, and a
     * calculate's array parameter only ever receives one (see localArrayArgument), so each of them is a per-call array.
     */
    private Set<SppLocalVar> arrayParameters = Set.of();

    /**
     * The argument of a calculate's array parameter: the per-call array itself, or a fresh array of the elements a
     * selection of it picks. Any other argument (a resident collection, a local array, an expression) is refused as
     * before: the calculate would get a copy, and a change it makes would not reach the collection the caller passed.
     */
    private String localArrayArgument(IExpression argument, LinkedHashMap<String, SppLocalVar> scope, SppLocalVar formal,
                                      SppService callee) {
        if (perCallArray(argument, scope)) {
            if (argument instanceof Reference reference) return address(reference, scope).owner;
            String declaration = "private static <E extends HostedPushRow> LocalArray<E> localArray(HostedPushInvocation call, List<E> values)";
            if (helpers.indexOf(declaration) < 0) helpers.append(declaration)
                    .append(" { LocalArray<E> array = call.localArray(); for (E value : values) array.append(value); return array; }\n");
            return "localArray(call, " + expression(argument, scope) + ")";
        }
        throw unsupported("calculate collection parameter " + formal.getName() + " of " + callee.getFuncName() + ": the argument "
                + (argument instanceof Reference reference ? reference.getValue() : argument.getExpr())
                + " is not an array of per-call values (a pushed calculate would change a copy of it)"
                + KEEP_OUT + "pass a per-call array parameter or a selection of one");
    }

    /** A per-call array parameter by name, or a selection (a filter, no index) of one. */
    private boolean perCallArray(IExpression argument, LinkedHashMap<String, SppLocalVar> scope) {
        if (argument instanceof ArrayExpression selection)
            return !selection.index && !selection.indexedField && selection.member == null && perCallArray(selection.source, scope);
        if (!(argument instanceof Reference reference) || reference instanceof CalculationReference resolved
                && (resolved.collectionMember != null || resolved.field instanceof SppConstant || resolved.filterReceiver != null))
            return false;
        if (reference.getValue().contains(".")) return false;
        var local = scope.get(variable(reference.getValue(), false));
        return local != null && arrayParameters.contains(local);
    }

    private String renderExpression(IExpression expression, LinkedHashMap<String, SppLocalVar> scope) {
        return switch (expression) {
            case EnumValue member -> quote(member.getValue());
            case Reference reference -> reference(reference, scope);
            case Literal literal -> literal(literal);
            case ConditionalExpression choice -> "(" + expression(choice.getCondition(), scope) + " ? "
                    + expression(choice.getWhenTrue(), scope) + " : " + expression(choice.getWhenFalse(), scope) + ")";
            case ParticipantConstruction value -> value.isCollection()
                    ? "List.<" + javaType(value.getReturnType()) + ">of(" + value.getElements().stream().map(item -> expression(item, scope))
                            .collect(Collectors.joining(", ")) + ")"
                    : "call.create(new " + javaType(value.getReturnType()) + "())";
            case ArrayExpression array -> selection(array, scope);
            case CalculationFunction function -> function.useQualifiedReference
                    ? expression(function.substitute(), scope) : function(function, scope);
            case IOperationExpression operation -> operation(operation, scope);
            case null, default -> throw unsupported("expression " + expression);
        };
    }

    private String reference(Reference reference, LinkedHashMap<String, SppLocalVar> scope) {
        if (reference instanceof CalculationReference resolved && resolved.field instanceof SppConstant constant)
            return numeric(constant.getType()) ? number(constant.getLiteral()) : constant.getLiteral();
        if (reference instanceof CalculationReference selected && selected.collectionMember != null) {
            var path = new CalculationReference();
            var chain = CollectionChain.of(selected);
            path.setValue(chain.basePath);
            path.local = selected.local;
            String values = reference(path, scope);
            if (chain.projection != null) {
                var base = address(path, scope);
                var collection = base.field == null ? scope.get(base.owner) : base.field;
                var element = (SppClass) collection.getType();
                return projectedSelection(chain, values, field(element, chain.projection), scope);
            }
            return switch (selected.collectionMember) {
                case "length" -> "BigDecimal.valueOf(" + values + ".size())";
                case "first", "last" -> first(values, selected.collectionMember.equals("last"));
                default -> throw unsupported("collection member " + selected.collectionMember);
            };
        }
        var address = address(reference, scope);
        if (address.field == null) {
            var parameter = scope.get(address.owner);
            if (parameter.getArrayDimension() == 1)
                return address.owner + ".elements()";
            var fixed = fixedLocals.get(parameter);
            if (fixed != null) {
                String value = fixed.wide() ? localObject(address.owner) : fixedCall("word", address.owner);
                return fixedCall("materialize", value, Integer.toString(fixed.scale()));
            }
            if (compact(parameter))
                return "HostedPushNumbers.decimal(" + address.owner + ", " + scale(parameter) + ")";
            var wide = wideLocals.get(parameter);
            if (wide != null) {
                String name = address.owner;
                String scale = wide.variableScale ? name + "_scale" : Integer.toString(wide.scale);
                return "HostedPushNumbers.localDecimal(" + name + ", " + name + "_hi, " + name + "_lo, "
                        + wide.scale + ", " + scale + ")";
            }
            return address.owner;
        }
        return readField(address.owner, address.field);
    }

    private String selection(ArrayExpression array, LinkedHashMap<String, SppLocalVar> scope) {
        if (array.index) return at(expression(array.source, scope), exactInt(array.condition, scope));
        if (array.indexedField && array.source instanceof ArrayExpression indexed && indexed.index
                && indexed.getReturnType() instanceof SppClass element && element.getField(array.member) != null)
            return readField(at(expression(indexed.source, scope), exactInt(indexed.condition, scope)), element.getField(array.member));
        if (array.indexedField && array.source instanceof ArrayExpression selected && !selected.index
                && selected.getReturnType() instanceof SppClass element && element.getField(array.member) != null) {
            if (selected.indexedField || !("first".equals(selected.member) || "last".equals(selected.member)))
                throw unsupported("field " + array.getExpr() + " requires first or last after a filter");
            var field = element.getField(array.member);
            if (field.getArrayDimension() != 0)
                throw unsupported("array field " + array.getExpr() + " after " + selected.member);
            return chainedField(selection(selected, scope), field, scope);
        }
        if (array.member != null) {
            if (array.source instanceof ArrayExpression projection && projection.projection) {
                var chain = CollectionChain.of(array);
                var element = (SppClass) chain.base.getReturnType();
                return projectedSelection(chain, expression(chain.base, scope), field(element, chain.projection), scope);
            }
            if (("first".equals(array.member) || "last".equals(array.member))
                    && array.source instanceof ArrayExpression filter && filter.member == null) {
                var ordered = range(filter, scope);
                if (ordered != null && "==".equals(ordered.comparison))
                    return orderLookup(filter, ordered, scope, "last".equals(array.member));
            }
            if (("first".equals(array.member) || "last".equals(array.member))
                    && array.source instanceof ArrayExpression filter && filter.member == null) {
                var equal = equality(filter, scope);
                if (equal != null)
                    return equalityLookup(filter, equal, scope, "last".equals(array.member));
            }
            String values = array.source instanceof ArrayExpression filter && filter.member == null
                    ? filter(filter, scope, false) : expression(array.source, scope);
            return switch (array.member) {
                case "length" -> "BigDecimal.valueOf(" + values + ".size())";
                case "first", "last" -> first(values, array.member.equals("last"));
                default -> throw unsupported("array member " + array.member);
            };
        }
        return filter(array, scope, true);
    }

    /**
     * xs[filter].first.f (or .last): the element by the selection's own lookup, then its field; no element reads as
     * the local target does (a non-nullable number 0, a boolean false, anything else null).
     */
    private String chainedField(String element, SppField field, LinkedHashMap<String, SppLocalVar> scope) {
        String type = numeric(field.getType()) ? "BigDecimal" : "boolean".equals(field.getType().getName()) ? "boolean"
                : javaType(field.getType());
        String absent = numeric(field.getType()) && defaultsToZero(field) ? "BigDecimal.ZERO"
                : "boolean".equals(field.getType().getName()) ? "false" : "null";
        String method = "chain_" + temporary++;
        helpers.append("private static ").append(type).append(" ").append(method).append("(HostedPushInvocation call");
        helperParameters(scope);
        helpers.append(") {\n").append(javaType(field.getParent())).append(" element = ").append(element)
                .append(";\nreturn element == null ? ").append(absent).append(" : ").append(readField("element", field))
                .append(";\n}\n");
        return method + "(call" + (scope.isEmpty() ? "" : ", " + helperArguments(scope)) + ")";
    }

    private String projectedSelection(CollectionChain chain, String values, SppField field, LinkedHashMap<String, SppLocalVar> scope) {
        if ("first".equals(chain.terminal) || "last".equals(chain.terminal)) {
            if (chain.filter != null) values = filter(chain.filter, scope, false);
            return chainedField(first(values, "last".equals(chain.terminal)), field, scope);
        }
        if (!numeric(field.getType()) || !("min".equals(chain.terminal) || "max".equals(chain.terminal)))
            throw unsupported("projected collection member " + field.getName() + "." + chain.terminal);

        // Fold the matching values in one pass. A null field cannot win, even when all matches are null.
        String method = "extreme_" + temporary++;
        String type = javaType(field.getParent());
        String item = "element";
        String predicate = null;
        if (chain.filter != null) {
            var nested = new LinkedHashMap<>(scope);
            item = variable(chain.filter.elementName, false);
            nested.put(item, new SppLocalVar(field.getParent(), chain.filter.elementName));
            predicate = expression(chain.filter.condition, nested);
        }
        helpers.append("private static BigDecimal ").append(method).append("(HostedPushInvocation call, List<")
                .append(type).append("> values");
        helperParameters(scope);
        helpers.append(") {\nBigDecimal best = null;\nfor (").append(type).append(" ").append(item).append(" : values) {\n");
        if (predicate != null) helpers.append("if (!(").append(predicate).append(")) continue;\n");
        helpers.append("BigDecimal value = ").append(fieldValue(item, field)).append(";\n")
                .append("if (value != null && (best == null || value.compareTo(best) ")
                .append("min".equals(chain.terminal) ? "<" : ">").append(" 0)) best = value;\n}\nreturn best;\n}\n");
        String result = method + "(call, " + values + (scope.isEmpty() ? "" : ", " + helperArguments(scope)) + ")";
        return defaultsToZero(field) ? "HostedPushNumbers.zero(" + result + ", " + declaredScale(field) + ")" : result;
    }

    private record Range(Address array, String comparison, IExpression bound) { }

    private record Equality(Address array, SppField field, IExpression bound) { }

    /** An equality filter on a plain text field that is not the order key: served by a host hash index. */
    private Equality equality(ArrayExpression filter, LinkedHashMap<String, SppLocalVar> scope) {
        if (!(filter.source instanceof Reference source)
                || !(filter.condition instanceof IOperationExpression condition)
                || !"==".equals(condition.getOperation().getOperator())) return null;
        var array = address(source, scope);
        if (array.field == null || !(array.field.getType() instanceof SppClass element)) return null;
        CalculationReference field;
        IExpression bound;
        if (condition.getLeft() instanceof CalculationReference left && filter.elementName.equals(left.filterReceiver)) {
            field = left;
            bound = condition.getRight();
        } else if (condition.getRight() instanceof CalculationReference right
                && filter.elementName.equals(right.filterReceiver)) {
            field = right;
            bound = condition.getLeft();
        } else return null;
        if (field.getValue().contains(".") || field.collectionMember != null || !independentBound(bound)
                || bound instanceof Literal) return null;
        if (field.getValue().equals(array.field.getArrayOrderKey())) return null;
        if (element.getField(field.getValue()) == null) return null;
        var target = element.getField(field.getValue());
        if (target.getArrayDimension() != 0 || target.isQuantum() || compact(target) || wide(target)
                || !"String".equals(javaType(target.getType())) || !immutableKey(element, target)) return null;
        return new Equality(array, target, bound);
    }

    private final Map<SppField, Boolean> immutableKeys = new java.util.IdentityHashMap<>();

    /**
     * The hash index trusts its misses, so the key may only be a field that never changes once its element is
     * appended: no service of the domain writes it except on a freshly constructed local before that local is first
     * used anywhere else, and no service receives the element type in its input layout (decoded input writes fields).
     */
    private boolean immutableKey(SppClass element, SppField key) {
        return immutableKeys.computeIfAbsent(key, ignored -> {
            for (var service : domain.getMapsOfClass().values()) {
                if (!(service instanceof SppService candidate) || !candidate.hasBusinessImplementation()) continue;
                for (var parameter : candidate.getServiceBody().getSppLocalVarList())
                    if (reaches(parameter.getType(), element, new java.util.HashSet<>())) return false;
                if (writesKey(candidate.getDeclaredJavaStatements(), key.getName(), new java.util.HashSet<>())) return false;
            }
            return true;
        });
    }

    /** Whether a value of this type carries the element by plain (non-array) containment, so input decoding can write it. */
    private static boolean reaches(Object type, SppClass element, Set<Object> seen) {
        if (type == element) return true;
        if (!(type instanceof SppClass owner) || !seen.add(type)) return false;
        for (var field : owner.getSppFieldList())
            if (field.getArrayDimension() == 0 && reaches(field.getType(), element, seen)) return true;
        return false;
    }

    /** True when a statement may write the named field of an element that is already published. */
    private static boolean writesKey(List<IJavaStatement> statements, String key, Set<String> fresh) {
        for (var statement : statements) {
            switch (statement) {
                case CalculationRule rule -> {
                    if (writesKey(rule.getWhenTrue(), key, new java.util.HashSet<>(fresh))
                            || writesKey(rule.getWhenFalse(), key, new java.util.HashSet<>(fresh))) return true;
                    escape(statement, fresh);
                }
                case CalculationControl control -> {
                    if (control.kind == CalculationControl.Kind.LOCAL) {
                        escape(statement, fresh);
                        if (control.condition instanceof ParticipantConstruction construction && !construction.isCollection())
                            fresh.add(control.local.getName());
                        else fresh.remove(control.local.getName());
                        if (writesKey(control.body, key, fresh)) return true;
                    } else {
                        var inner = control.kind == CalculationControl.Kind.BLOCK ? new java.util.HashSet<>(fresh)
                                : new java.util.HashSet<String>();
                        if (writesKey(control.children(), key, inner)) return true;
                        escape(statement, fresh);
                    }
                }
                case QuantumTransferStatement transfer -> {
                    if (endsWith(transfer.source(), key) || endsWith(transfer.destination(), key)) return true;
                    escape(statement, fresh);
                }
                case IOperationExpression operation when operation.getOperation() instanceof IAssignOperation -> {
                    if (operation.getLeft() instanceof Reference target) {
                        String[] path = target.getValue().split("\\.");
                        if (path[path.length - 1].equals(key) && (path.length != 2 || !fresh.contains(path[0]))) return true;
                    } else if (operation.getLeft() != null) return true;
                    escape(statement, fresh);
                }
                default -> escape(statement, fresh);
            }
        }
        return false;
    }

    private static boolean endsWith(Reference reference, String key) {
        String[] path = reference.getValue().split("\\.");
        return path[path.length - 1].equals(key);
    }

    /** Fresh locals that are mentioned bare (not as the base of a field access) anywhere in the statement escape. */
    private static void escape(IJavaStatement statement, Set<String> fresh) {
        if (fresh.isEmpty()) return;
        var expressions = new ArrayList<IExpression>();
        collectExpressions(statement, expressions);
        try {
            for (var expression : expressions) {
                if (expression == null) continue;
                if (expression == UNREADABLE) { fresh.clear(); return; }
                String text = expression.getExpr();
                fresh.removeIf(name -> java.util.regex.Pattern
                        .compile("(?<![\\w.])" + java.util.regex.Pattern.quote(name) + "(?![\\w.])").matcher(text).find());
            }
        } catch (RuntimeException unreadable) {
            fresh.clear();
        }
    }

    private static final IExpression UNREADABLE = new Literal();

    private static void collectExpressions(IJavaStatement statement, List<IExpression> out) {
        switch (statement) {
            case CalculationRule rule -> {
                out.add(rule.getCondition());
                rule.getWhenTrue().forEach(inner -> collectExpressions(inner, out));
                rule.getWhenFalse().forEach(inner -> collectExpressions(inner, out));
            }
            case CalculationControl control -> {
                out.add(control.condition);
                control.children().forEach(inner -> collectExpressions(inner, out));
            }
            case CalculationServiceCall call -> out.addAll(call.resolvedArguments);
            case QuantumTransferStatement transfer -> out.add(transfer.amount());
            case IOperationExpression operation -> { out.add(operation.getLeft()); out.add(operation.getRight()); }
            default -> out.add(UNREADABLE);
        }
    }

    private String equalityLookup(ArrayExpression array, Equality equal, LinkedHashMap<String, SppLocalVar> scope,
                                  boolean last) {
        String method = "lookup_" + temporary++;
        String fallback = first(filter(array, scope, false), last);
        String type = javaType(array.getReturnType());
        helpers.append("private static ").append(type).append(" ").append(method).append("(HostedPushInvocation call");
        helperParameters(scope);
        helpers.append(") {\nvar indexed = ").append(equal.array.owner).append(".").append(member(equal.array.field))
                .append(";\nif (indexed == null || indexed.isEmpty()) return null;\nif (indexed.hasEqLookup()) { Object key = ")
                .append(expression(equal.bound, scope)).append("; if (key != null) return indexed.eqLookup(")
                .append(slot(equal.field)).append(", key, ").append(last);
        if (entryKeyIndexCapacity != 0 && equal.field == leanKeyField && !last)
            helpers.append(", call.entryKeyHandle(key)");
        helpers.append("); }\nreturn ").append(fallback)
                .append("; }\n");
        return method + "(call, " + helperArguments(scope) + ")";
    }

    private Range range(ArrayExpression filter, LinkedHashMap<String, SppLocalVar> scope) {
        if (!(filter.source instanceof Reference source)
                || !(filter.condition instanceof IOperationExpression condition)) return null;
        var array = address(source, scope);
        String key = array.field == null ? null : array.field.getArrayOrderKey();
        if (key == null) return null;
        String comparison = condition.getOperation().getOperator();
        if (!List.of("==", "<", "<=", ">", ">=").contains(comparison)) return null;
        var left = condition.getLeft();
        var right = condition.getRight();
        if (isOrderKey(left, filter, key) && independentBound(right))
            return new Range(array, comparison, right);
        if (isOrderKey(right, filter, key) && independentBound(left)) {
            return new Range(array, switch (comparison) {
                case "<" -> ">";
                case "<=" -> ">=";
                case ">" -> "<";
                case ">=" -> "<=";
                default -> "==";
            }, left);
        }
        return null;
    }

    private static boolean isOrderKey(IExpression value, ArrayExpression filter, String key) {
        return value instanceof CalculationReference reference && key.equals(reference.getValue())
                && filter.elementName.equals(reference.filterReceiver);
    }

    private static boolean independentBound(IExpression value) {
        return value instanceof Literal literal && !"null".equals(literal.getValue())
                || value instanceof CalculationReference reference && reference.filterReceiver == null
                    && reference.collectionMember == null;
    }

    private String orderLookup(ArrayExpression array, Range range, LinkedHashMap<String, SppLocalVar> scope,
                               boolean last) {
        String method = "lookup_" + temporary++;
        String fallback = first(filter(array, scope, false), last);
        helpers.append("private static ").append(javaType(array.getReturnType())).append(" ").append(method)
                .append("(HostedPushInvocation call");
        helperParameters(scope);
        helpers.append(") {\nvar ordered = ").append(range.array.owner).append(".").append(member(range.array.field))
                .append(";\nif (ordered == null || ordered.isEmpty()) return null;\n")
                .append(orderLookupCode(range, scope, last))
                .append("return ").append(fallback).append("; }\n");
        return method + "(call, " + helperArguments(scope) + ")";
    }

    /** The compact order-key field of the array's element, or null when keys are not scaled words. */
    private SppField wordKey(Range range) {
        String key = range.array.field.getArrayOrderKey();
        if (key == null || !(range.array.field.getType() instanceof SppClass element)) return null;
        var keyField = field(element, key);
        return compact(keyField) ? keyField : null;
    }

    /** Bound argument(s) for orderIterator: a scaled word plus its scale when the bound is a word expression. */
    private String orderBound(Range range, LinkedHashMap<String, SppLocalVar> scope) {
        var keyField = wordKey(range);
        if (keyField != null) {
            String word = units(range.bound, scope, scale(keyField), false);
            if (word != null) return word + ", " + scale(keyField);
        }
        return expression(range.bound, scope);
    }

    private String orderLookupCode(Range range, LinkedHashMap<String, SppLocalVar> scope, boolean last) {
        var keyField = wordKey(range);
        if (keyField != null) {
            String word = units(range.bound, scope, scale(keyField), false);
            if (word != null)
                return "if (ordered.hasOrderLookup()) return ordered.orderLookup(" + word + ", " + scale(keyField) + ", " + last + ");\n";
        }
        return "if (ordered.hasOrderLookup()) { Object key = " + expression(range.bound, scope)
                + "; if (key != null) return ordered.orderLookup(key, " + last + "); }\n";
    }

    private void helperParameters(LinkedHashMap<String, SppLocalVar> scope) {
        for (var parameter : scope.entrySet()) {
            String name = parameter.getKey();
            var fixed = fixedLocals.get(parameter.getValue());
            if (fixed != null && fixed.wide()) {
                helpers.append(", long ").append(name).append("_hi, long ").append(name).append("_lo");
                continue;
            }
            helpers.append(", ").append(fixed != null ? (fixed.wide() ? "PushDecimal.Int128" : "long")
                    : parameter.getValue().getArrayDimension() == 1
                    ? "LocalArray<" + javaType(parameter.getValue().getType()) + ">"
                    : compact(parameter.getValue()) ? "long" : javaType(parameter.getValue().getType()))
                    .append(" ").append(name);
            if (slotLoopLocals.contains(parameter.getValue()))
                helpers.append(", long[] w$").append(name).append(", int a$").append(name);
            var wide = wideLocals.get(parameter.getValue());
            if (wide != null) {
                helpers.append(", long ").append(name).append("_hi, long ").append(name).append("_lo");
                if (wide.variableScale) helpers.append(", int ").append(name).append("_scale");
            }
        }
    }

    private String helperArguments(Map<String, SppLocalVar> scope) {
        var arguments = new StringJoiner(", ");
        scope.forEach((name, local) -> {
            var fixedLocal = fixedLocals.get(local);
            if (fixedLocal != null && fixedLocal.wide()) {
                arguments.add(name + "_hi").add(name + "_lo");
                return;
            }
            arguments.add(name);
            if (slotLoopLocals.contains(local)) arguments.add("w$" + name).add("a$" + name);
            var wide = wideLocals.get(local);
            if (wide != null) {
                arguments.add(name + "_hi").add(name + "_lo");
                if (wide.variableScale) arguments.add(name + "_scale");
            }
        });
        return arguments.toString();
    }

    private String filter(ArrayExpression array, LinkedHashMap<String, SppLocalVar> scope, boolean snapshot) {
        String method = "filter_" + temporary++;
        String source = expression(array.source, scope);
        var range = range(array, scope);
        var nested = new LinkedHashMap<>(scope);
        String element = variable(array.elementName, false);
        nested.put(element, new SppLocalVar(array.getReturnType(), array.elementName));
        String condition = expression(array.condition, nested);
        String type = javaType(array.getReturnType());
        helpers.append("private static List<").append(type).append("> ").append(method)
                .append("(HostedPushInvocation call, List<").append(type).append("> values");
        helperParameters(scope);
        helpers.append(") {\n");
        if (range != null) {
            helpers.append("if (values.isEmpty()) return values;\nvar range = ").append(range.array.owner)
                    .append(".").append(member(range.array.field)).append(".range(")
                    .append(quote(range.comparison)).append(", ").append(expression(range.bound, scope))
                    .append(", ").append(snapshot).append(");\nif (range != null) return range;\n");
        }
        helpers.append("var filtered = new ArrayList<").append(type).append(">();\nfor (")
                .append(type).append(" ").append(element).append(" : values) { if (").append(condition).append(") filtered.add(")
                .append(element).append("); } return filtered; }\n");
        return method + "(call, " + source + (scope.isEmpty() ? "" : ", " + helperArguments(scope)) + ")";
    }

    /** a[i]: the element at position i, or CalcRejection SPP_ARRAY_RANGE. */
    private String at(String values, String index) {
        String declaration = "private static <E extends HostedPushRow> E at(List<E> values, int index)";
        if (helpers.indexOf(declaration) < 0) helpers.append(declaration).append(" { if (index < 0 || index >= values.size())"
                + " throw new CalcRejection(\"SPP_ARRAY_RANGE\"); return values.get(index); }\n");
        return "at(" + values + ", " + index + ")";
    }

    private String first(String values, boolean last) {
        String name = last ? "last" : "first";
        String declaration = "private static <E extends HostedPushRow> E " + name + "(List<E> values)";
        if (helpers.indexOf(declaration) < 0) helpers.append(declaration).append(" { return values.isEmpty() ? null : values.")
                .append(last ? "getLast()" : "getFirst()").append("; }\n");
        return name + "(" + values + ")";
    }

    private String operation(IOperationExpression operation, LinkedHashMap<String, SppLocalVar> scope) {
        var left = operation.getLeft();
        var right = operation.getRight();
        String operator = operation.getOperation().getOperator();
        String b = expression(right, scope);
        if (left == null) return switch (operator) {
            case "(" -> "(" + b + ")";
            case "!" -> "!(" + b + ")";
            case "+" -> b;
            case "-" -> operation instanceof OperationExpression array && array.collectionDimension == 1
                    ? "(" + b + ").reversed()" : "(" + b + ").negate()";
            default -> throw unsupported("operator " + operator);
        };
        String a = expression(left, scope);
        if ("(".equals(operator)) return "(" + b + ")";
        if ("&&".equals(operator) || "||".equals(operator)) return "((" + a + ") " + operator + " (" + b + "))";
        if (List.of("==", "!=", "<", "<=", ">", ">=").contains(operator)) {
            var leftField = numericField(left, scope);
            var rightField = numericField(right, scope);
            if (leftField != null && rightField != null) {
                var x = leftField.owner + "." + member(leftField.field);
                var y = rightField.owner + "." + member(rightField.field);
                if (integer(leftField.field) && integer(rightField.field))
                    return "(HostedPushNumbers.integerWord(" + x + ") " + operator
                            + " HostedPushNumbers.integerWord(" + y + "))";
                if (wide(leftField.field) && wide(rightField.field) && scale(leftField.field) == scale(rightField.field))
                    return wideComparison(leftField, rightField, operator);
            }
            if (decimalDefault != null && wordScale() != null && numericExpression(left)
                    && numericExpression(right)) {
                int common = Math.max(operandScale(left, scope), operandScale(right, scope));
                String x = checkedWord(left, scope, common), y = x == null ? null : checkedWord(right, scope, common);
                if (y != null) return "(" + x + " " + operator + " " + y + ")";
            }
            if (leftField != null && leftField.field.isQuantum() && wide(leftField.field)
                    && "0L".equals(units(right, scope, 0, false)))
                return "(HostedPushNumbers.signWide(" + wideArguments(leftField.owner, leftField.field) + ") " + operator + " 0)";
            if (rightField != null && rightField.field.isQuantum() && wide(rightField.field)
                    && "0L".equals(units(left, scope, 0, false)))
                return "(0 " + operator + " HostedPushNumbers.signWide(" + wideArguments(rightField.owner, rightField.field) + "))";
            String leftSign = wideLocalSign(left, scope);
            if (leftSign != null && "0L".equals(units(right, scope, 0, false)))
                return "(" + leftSign + " " + operator + " 0)";
            String rightSign = wideLocalSign(right, scope);
            if (rightSign != null && "0L".equals(units(left, scope, 0, false)))
                return "(0 " + operator + " " + rightSign + ")";
            var leftScale = unitsScale(left, scope);
            var rightScale = unitsScale(right, scope);
            Integer scale = leftScale == null ? rightScale : rightScale == null ? leftScale
                    : Integer.valueOf(Math.max(leftScale, rightScale));
            if (scale != null) {
                String aUnits = units(left, scope, scale, false);
                String bUnits = units(right, scope, scale, false);
                if (aUnits != null && bUnits != null) return "(" + aUnits + " " + operator + " " + bUnits + ")";
            }
            if (decimalDefault != null && numericExpression(left) && numericExpression(right)
                    && !containsDecimalMath(left) && !containsDecimalMath(right) && !"null".equals(a) && !"null".equals(b)) {
                var first = fixed(left, scope);
                var second = fixed(right, scope);
                int common = Math.max(first.scale, second.scale);
                var pa = pureWide(node(scaledF(first, common)));
                var pb = pa == null ? null : pureWide(node(scaledF(second, common)));
                if (pb != null)
                    return "(HostedPushNumbers.compare128(" + pa[0] + ", " + pa[1] + ", " + pb[0] + ", " + pb[1] + ") "
                            + operator + " 0)";
                return "(" + fixedCall("compare", scaled(first, common), scaled(second, common))
                        + " " + operator + " 0)";
            }
            if (numericExpression(left) && numericExpression(right) && !"null".equals(a) && !"null".equals(b))
                return "((" + a + ").compareTo(" + b + ") " + operator + " 0)";
            if ("==".equals(operator) || "!=".equals(operator))
                return ("!=".equals(operator) ? "!" : "") + "Objects.equals(" + a + ", " + b + ")";
            if (operation instanceof OperationExpression order && order.ordering == OperationExpression.Ordering.TEXT)
                return "((" + a + ").compareTo(" + b + ") " + operator + " 0)";
            throw unsupported("comparison " + operator);
        }
        if (!numericExpression(left) || !numericExpression(right))
            throw unsupported("non-numeric " + operator + " (" + left.getExpr() + ", " + right.getExpr() + ")");
        if ("^".equals(operator)) {
            a = copyValue(a, optionalCopy(left), 0);
            b = copyValue(b, optionalCopy(right), 0);
        }
        return arithmetic(operator, a, b);
    }

    /** A plain numeric destination reads an optional source as zero, including at local declaration. */
    private static boolean zeroCopy(SppLocalVar target, IExpression source) {
        return source != null && target.getArrayDimension() == 0 && numeric(target.getType())
                && (!(target instanceof SppField field) || defaultsToZero(field)) && optionalCopy(source);
    }

    private static String copyWord(String value, boolean zeroCopy) {
        return zeroCopy ? "HostedPushNumbers.zeroWord(" + value + ")" : value;
    }

    private static String copyValue(String value, boolean zeroCopy, int scale) {
        return zeroCopy ? "HostedPushNumbers.zero(" + value + ", " + scale + ")" : value;
    }

    /** A plain field read can pass absence through the selected arm of a conditional. */
    private static boolean optionalCopy(IExpression expression) {
        var read = unwrap(expression);
        if (read instanceof ConditionalExpression choice)
            return optionalCopy(choice.getWhenTrue()) || optionalCopy(choice.getWhenFalse());
        return read instanceof CalculationReference ref && ref.collectionMember == null
                && ref.field instanceof SppField field && field.isNullableNumeric();
    }

    private Address numericField(IExpression expression, LinkedHashMap<String, SppLocalVar> scope) {
        if (!(expression instanceof CalculationReference ref) || ref.collectionMember != null
                || !(ref.field instanceof SppField field) || field.getArrayDimension() != 0 || !numeric(field.getType())) return null;
        return address(ref, scope);
    }

    private static boolean integer(SppField field) {
        return switch (field.getType().getName()) {
            case "short", "int", "long" -> true;
            default -> false;
        };
    }

    /**
     * The postfix decimal-math forms x.abs and x.round(n) reach the compiler as the internal operations .abs and .round.
     * Hosted push code must be exactly what the function forms abs(x) and roundHalfEven(x, n) produce: fixed-point
     * words, no CalcNumbers or BigDecimal.unscaledValue (the hosted class policy rejects both). .sign, .ln and .clamp
     * have no function form and stay on the decimal-math path.
     */
    private static String hostedName(CalculationFunction function) {
        String name = function.getName();
        return switch (name) {
            case ".abs" -> "abs";
            case ".round" -> "roundHalfEven";
            default -> name;
        };
    }

    private String function(CalculationFunction function, LinkedHashMap<String, SppLocalVar> scope) {
        var args = function.getArguments();
        String name = hostedName(function);
        if (com.servpp.amount.DecimalMath.arity(name) >= 0)
            return "com.servpp.calc.CalcNumbers.math(" + quote(name)
                    + args.stream().map(arg -> ", " + copyValue(expression(arg, scope), optionalCopy(arg), 0))
                    .collect(Collectors.joining()) + ")";
        if (List.of("abs", "min", "max").contains(name))
            return "(" + expression(args.getFirst(), scope) + ")." + name + "("
                    + (args.size() == 1 ? "" : expression(args.get(1), scope)) + ")";
        String mode = switch (name) {
            case "roundDown" -> "DOWN";
            case "roundUp" -> "UP";
            case "roundHalfUp" -> "HALF_UP";
            case "roundHalfEven" -> "HALF_EVEN";
            case "floor" -> "FLOOR";
            case "ceil" -> "CEILING";
            default -> throw unsupported("function " + name);
        };
        var value = args.getFirst();
        while (value instanceof IOperationExpression brackets && "(".equals(brackets.getOperation().getOperator()))
            value = brackets.getRight();
        String scale = args.size() == 1 ? "0" : "(" + expression(args.get(1), scope) + ").intValueExact()";
        String rounding = scale + ", RoundingMode." + mode;
        if (value instanceof IOperationExpression division && "/".equals(division.getOperation().getOperator()))
            return "(" + expression(division.getLeft(), scope) + ").divide(" + expression(division.getRight(), scope) + ", " + rounding + ")";
        return "(" + expression(value, scope) + ").setScale(" + rounding + ")";
    }

    private static String arithmetic(String operator, String a, String b) {
        if ("^".equals(operator)) return "com.servpp.calc.CalcNumbers.binary(\"^\", " + a + ", " + b + ")";
        if ("/".equals(operator)) return "HostedPushNumbers.divide(" + a + ", " + b + ")";
        String name = switch (operator) {
            case "+" -> "add";
            case "-" -> "subtract";
            case "*" -> "multiply";
            case "%" -> "remainder";
            default -> throw unsupported("arithmetic operator " + operator);
        };
        return "(" + a + ")." + name + "(" + b + ")";
    }

    private record Address(String owner, SppField field) {
        int arrayField() { return field == null ? 0 : slot(field); }
    }

    private Address address(Reference reference, LinkedHashMap<String, SppLocalVar> scope) {
        String[] path = reference.getValue().split("\\.");
        var resolved = reference instanceof CalculationReference binding ? binding : null;
        if (resolved != null && resolved.collectionMember != null)
            throw unsupported("collection member " + resolved.collectionMember);
        int start = resolved != null && resolved.filterReceiver != null ? 0 : 1;
        String root = start == 0 ? resolved.filterReceiver : path[0];
        String owner = variable(root, start != 0 && resolved != null && resolved.local);
        var parameter = scope.get(owner);
        if (parameter == null) throw unsupported("reference " + reference.getValue());
        if (start == path.length) return new Address(owner, null);
        if (slotLoopLocals.contains(parameter)) owner = "\u0002" + owner;   // words through the loop's locals
        for (int i = start; i < path.length; i++) {
            var field = field((SppClass) parameter.getType(), path[i]);
            if (i == path.length - 1) return new Address(owner, field);
            owner = readField(owner, field);
            parameter = field;
        }
        throw unsupported("reference " + reference.getValue());
    }

    private String read(SppLocalVar root, String variable, String[] parts, int start) {
        for (int i = start; i < parts.length; i++) {
            var field = field((SppClass) root.getType(), parts[i]);
            variable = readField(variable, field);
            root = field;
        }
        return variable;
    }

    private static SppField field(SppClass type, String name) {
        if (type == null || type.getField(name) == null) throw unsupported("field " + name);
        return type.getField(name);
    }

    private static int slot(SppField field) {
        return field.getParent().getSppFieldList().indexOf(field);
    }


    private String wideArguments(String owner, SppField field) {
        String path = owner + "." + member(field);
        return wide(field) ? path + "_hi, " + path + "_lo" : path;
    }

    private String boxedWide(String owner, SppField field) {
        String words = wideArguments(owner, field);
        return wide(field) ? "HostedPushNumbers.wideWords(" + words + ")" : words;
    }

    private String wideComparison(Address left, Address right, String operator) {
        return "(HostedPushNumbers.compare128(" + normalizedWideHigh(left) + ", " + left.owner + "." + member(left.field)
                + "_lo, " + normalizedWideHigh(right) + ", " + right.owner + "." + member(right.field) + "_lo) " + operator + " 0)";
    }

    private static boolean defaultsToZero(SppField field) { return field.isQuantum() || !field.isNullableNumeric(); }

    private String normalizedWideHigh(Address field) {
        return "HostedPushNumbers." + (defaultsToZero(field.field) ? "zeroWideHigh" : "requiredWideHigh")
                + "(" + field.owner + "." + member(field.field) + "_hi)";
    }

    private String readField(String owner, SppField field) {
        String value = fieldValue(owner, field);
        if (field.getArrayDimension() == 0 && numeric(field.getType()) && defaultsToZero(field))
            return "HostedPushNumbers.zero(" + value + ", " + declaredScale(field) + ")";
        return value;
    }

    /** Ordering keys retain absence even when an expression would read the field as zero. */
    private String fieldValue(String owner, SppField field) {
        String member = owner + "." + member(field);
        if (field.getArrayDimension() == 1)
            return "HostedPushRow.elements(" + member + ")";
        if (compact(field) || wide(field))
            return "HostedPushNumbers.decimal(" + wideArguments(owner, field) + ", " + scale(field)
                    + presented(field) + ")";
        if (field.isQuantum() && !integer(field)) return member;
        if ("boolean".equals(field.getType().getName())) return "HostedPushNumbers.flag(" + member + ")";
        if (numeric(field.getType())) return "HostedPushNumbers.decimal(" + member + ")";
        return member;
    }

    private String write(String owner, SppField field, String value) {
        if (field.isQuantum()) throw unsupported("assignment to quantum field");
        String source = numeric(field.getType()) ? "HostedPushNumbers.decimal(" + value + ")" : value;
        if (compact(field))
            return owner + ".write_" + plainMember(field) + "(call, " + word(field, source, rounding(field)) + ");";
        if (wide(field))
            return owner + ".write_" + plainMember(field) + "(call, HostedPushNumbers.roundedWide(" + source + ", "
                    + dimensions(field) + ", RoundingMode." + rounding(field) + "));";
        return "call.writeField(" + owner + ", " + slot(field) + ", " + convert(field, value) + ");";
    }

    private void transfer(StringBuilder out, Address from, Address to, IExpression expression,
                          LinkedHashMap<String, SppLocalVar> scope) {
        var debit = from.field;
        var credit = to.field;
        boolean sameSlot = debit.getParent() == credit.getParent() && slot(debit) == slot(credit);
        if (stored(debit) != null || stored(credit) != null) {
            // 64-bit storage: one word per value, so both sides must be stored the same way
            if (stored(debit) == null || stored(credit) == null || scale(debit) != scale(credit)
                    || decimalDefault == null)
                throw unsupported("quantum transfer " + debit.getParent().getName() + "." + debit.getName() + " -> "
                        + credit.getParent().getName() + "." + credit.getName()
                        + ": declare both sides with the same 64-bit storage (decimal ... as long(P,S))");
            transferWord(out, from, to, expression, scope, sameSlot);
            return;
        }
        if (wide(debit) && wide(credit) && scale(debit) == scale(credit)) {
            transferWide(out, from, to, expression, scope, sameSlot);
            return;
        }
        if (decimalDefault != null && (compact(debit) || wide(debit)) && (compact(credit) || wide(credit))) {
            transferFixed(out, from, to, expression, scope, sameSlot);
            return;
        }
        String primitive = null;
        if (compact(debit) && compact(credit) && scale(debit) == scale(credit)) {
            int scale = scale(debit);
            primitive = units(expression, scope, scale, false);
            String product = primitive == null && !sameSlot ? productArguments(expression, scope) : null;
            if (product != null) primitive = "HostedPushNumbers.transferProductWord(" + product + ", " + scale + ")";
        }
        String value = primitive == null ? expression(expression, scope) : primitive;
        String exact = null;
        if (primitive == null && compact(debit) && compact(credit) && scale(debit) == scale(credit))
            exact = amountWord(expression, scope, scale(debit));
        String source = "$source" + temporary++;
        String target = "$target" + temporary++;
        String amount = "$amount" + temporary++;
        out.append("{ var ").append(source).append(" = ").append(from.owner).append("; var ")
                .append(target).append(" = ").append(to.owner).append("; ");
        if (exact != null)
            out.append("long ").append(amount).append("; try { ").append(amount).append(" = ").append(exact)
                    .append("; } catch (ArithmeticException $exact) { ").append(amount)
                    .append(" = HostedPushNumbers.amountWord(").append(value).append(", ").append(scale(debit)).append("); }\n");
        else out.append("var ").append(amount).append(" = ").append(value).append(";\n");
        out.append("if (HostedPushNumbers.transferSign(").append(amount).append(") != 0");
        if (sameSlot)
            out.append(" && ").append(source).append(" != ").append(target);
        out.append(") {\n");
        String atomic = null, refused;
        if (integer(debit) || integer(credit)) refused = "an integer quantum field cannot be checked against its type"
                + " range before the first credit";
        else if (!(compact(debit) || wide(debit)) || !(compact(credit) || wide(credit)))
            refused = "a decimal of more than 38 digits (or of no declared precision) has no 128-bit form";
        else if (scale(debit) != scale(credit)) refused = "the two sides have different scales";
        else {
            refused = null;
            if (primitive != null || exact != null) atomic = atomicMove(source, debit, target, credit, "0L", amount);
            else {
                // one side is a scaled word (two wide sides of one scale take transferWide), so an amount that does
                // not fit one word cannot move: amountWord refuses it with DECIMAL_OVERFLOW, as the plain move does
                String word = "$move" + plainMoves.size();
                atomic = "long " + word + " = HostedPushNumbers.amountWord(" + amount + ", " + scale(debit) + ");\n"
                        + atomicMove(source, debit, target, credit, word + " >> 63", word);
            }
        }
        int move = plainMove(debit, credit, atomic, refused);
        out.append("@@MOVE:").append(move).append("@@");
        String nextDebit = "$debit" + temporary++;
        String nextCredit = "$credit" + temporary++;
        out.append("var ").append(nextDebit).append(" = ").append(nextQuantum(source, debit, amount, true)).append(";\n")
                .append("var ").append(nextCredit).append(" = ").append(nextQuantum(target, credit, amount, false)).append(";\n");
        if (compact(debit) && compact(credit)) {
            String debitField = source + "." + member(debit);
            String creditField = target + "." + member(credit);
            out.append("call.beforeTransfer(").append(source).append(", ").append(slot(debit)).append(", ")
                    .append(debitField).append(", ").append(target).append(", ").append(slot(credit)).append(", ")
                    .append(creditField).append(");\n")
                    .append(debitField).append(" = ").append(nextDebit).append(";\n")
                    .append(creditField).append(" = ").append(nextCredit).append(";\n");
        } else {
            quantumWrite(out, source, debit, nextDebit);
            quantumWrite(out, target, credit, nextCredit);
        }
        out.append("@@MOVEEND:").append(move).append("@@");
        out.append("} }\n");
    }

    /**
     * A transfer between two fields the APP stores as 64-bit words: the amount is computed exactly as for
     * any fixed transfer, then narrowed to one word (DECIMAL_OVERFLOW when it does not fit), and moved by a word
     * helper: single-word arithmetic, or one atomic word update per side when the host runs concurrent entry.
     */
    private void transferWord(StringBuilder out, Address from, Address to, IExpression expression,
                              LinkedHashMap<String, SppLocalVar> scope, boolean sameSlot) {
        String source = "$source" + temporary++;
        String target = "$target" + temporary++;
        int scale = scale(from.field);
        var ref = entryStep || sameSlot ? null : ITEM_REF.matcher(to.owner);
        SppField refField = ref != null && ref.matches() ? slotType.getSppFieldList().get(Integer.parseInt(ref.group(2))) : null;
        boolean atRef = refField != null && itemRefIndex(refField) >= 0 && refField.getType() == to.field.getParent()
                && columnFields.contains(to.field) && typedTransfers && typedSide(from.field) != null
                && ((SppClass) to.field.getParent()).getRetireCondition() == null;
        out.append("{ var ").append(source).append(" = ").append(from.owner).append(";");
        // hosted-performance k1: a move to a book item's cold columnar reference reads no stable row unless it falls back
        if (!atRef) out.append(" var ").append(target).append(" = ").append(to.owner).append(";");
        out.append("\n");
        String word = unwrap(expression) instanceof Reference ? rawWord(expression, scope, scale)
                : checkedWord(expression, scope, scale);
        if (atRef && word == null) throw unsupported("hosted.book.coldArrays: a move to " + to.field.getName() + " needs a 64-bit amount");
        if (word != null) {
            String amountWord = "$amount" + temporary++;
            out.append("long ").append(amountWord).append(" = ").append(word).append(";\n")
                    .append("if (HostedPushNumbers.transferSign(").append(amountWord).append(") != 0");
            if (sameSlot) out.append(" && ").append(source).append(" != ").append(target);
            out.append(") {\n");
            String helper = wordTransferHelper(from.field, to.field);
            if (entryStep) helper = entryWordTransferHelper(from.field, to.field, helper);
            if (atRef) {
                String at = "$at" + temporary++;
                out.append("@@TYPED:").append(typedSide(from.field)).append(':').append(javaType((SppClass) to.field.getParent()))
                        .append("@@int ").append(at).append(" = ").append(ref.group(1)).append(".colRef(")
                        .append(itemRefIndex(refField)).append(");\nif (").append(at).append(" >= 0) ")
                        .append(atTransferHelper(from.field, to.field)).append("(call, ").append(source).append(", ").append(at)
                        .append(", ").append(amountWord).append(");\nelse @@TYPEDEND@@");
                out.append(helper).append("(call, ").append(source).append(", ").append(to.owner).append(", ")
                        .append(amountWord).append(");\n} }\n");
                return;
            }
            out.append(helper).append("(call, ").append(source).append(", ").append(target).append(", ")
                    .append(amountWord).append(");\n} }\n");
            return;
        }
        var amount = lower(out, node(fixedAtF(expression, scope, scale)));
        if (amount.nullable)
            out.append("if (").append(amount.hi).append(" == ").append(ABSENT_HIGH)
                    .append(") throw new CalcRejection(\"QUANTUM_TRANSFER_INVALID_AMOUNT\");\n");
        out.append("if (HostedPushNumbers.transferSign(").append(amount.hi).append(", ").append(amount.lo).append(") != 0");
        if (sameSlot) out.append(" && ").append(source).append(" != ").append(target);
        out.append(") {\n");
        String helper = wordTransferHelper(from.field, to.field);
        if (entryStep) helper = entryWordTransferHelper(from.field, to.field, helper);
        out.append(helper).append("(call, ").append(source).append(", ").append(target)
                .append(", HostedPushNumbers.narrowWord(").append(amount.hi).append(", ").append(amount.lo)
                .append(", Long.MAX_VALUE));\n} }\n");
    }

    /** The word move of one (debit, credit) field pair: atomic on shared rows under concurrent entry, else plain. */
    private String wordTransferHelper(SppField debit, SppField credit) {
        String debitType = javaType(debit.getParent());
        String creditType = javaType(credit.getParent());
        String name = "transfer_" + debitType + "_" + slot(debit) + "_" + creditType + "_" + slot(credit) + "_w";
        String declaration = "private static void " + name + "(HostedPushInvocation call, " + debitType
                + " source, " + creditType + " target, ";
        if (helpers.indexOf(declaration) >= 0) return name;
        String from = "source." + member(debit);
        String to = "target." + member(credit);
        helpers.append(declaration).append("long amount) {\n")
                .append("if (call.atomicEntry() && @@SHARED:").append(debitType).append('_').append(slot(debit))
                .append(':').append(creditType).append('_').append(slot(credit)).append("@@) {\n")
                .append(typedTransfer(debit, credit, from, to))
                .append("call.atomicTransfer(source, ").append(slot(debit)).append(", target, ").append(slot(credit))
                .append(", 0L, amount, ").append(precision(debit)).append(", ").append(precision(credit))
                .append(", false);\nreturn;\n}\n")
                .append("long debit = HostedPushNumbers.moveWord(").append(from).append(", amount, ").append(scale(debit))
                .append(", ").append(limit(debit)).append(", true);\n")
                .append("long credit = HostedPushNumbers.moveWord(").append(to).append(", amount, ").append(scale(credit))
                .append(", ").append(limit(credit)).append(", false);\n")
                .append("call.beforeTransfer(source, ").append(slot(debit)).append(", ").append(from).append(", target, ")
                .append(slot(credit)).append(", ").append(to).append(");\n")
                .append(from).append(" = debit;\n").append(to).append(" = credit;\n}\n");
        return name;
    }

    /** The entry form of a word move, as {@link #entryTransferHelper} for wide fields (same cell selection). */
    private String entryWordTransferHelper(SppField debit, SppField credit, String plain) {
        String debitType = javaType(debit.getParent());
        String creditType = javaType(credit.getParent());
        String debitKey = debitType + "_" + slot(debit);
        String creditKey = creditType + "_" + slot(credit);
        entryDebits.add(debitKey);
        if (entryCells.contains(debit.getParent().getName() + "." + debit.getName()))
            entryDebitMembers.putIfAbsent(debitKey, member(debit));
        if (entryCells.contains(credit.getParent().getName() + "." + credit.getName())) clearingCredits.add(creditKey);
        entryCredits.putIfAbsent(creditKey, member(credit));
        String name = "entry_" + plain;
        String declaration = "private static void " + name + "(HostedPushInvocation call, " + debitType
                + " source, " + creditType + " target, ";
        if (helpers.indexOf(declaration) >= 0) return name;
        helpers.append(declaration).append("long amount) {\n")
                .append("if (!call.atomicEntry()) { ").append(plain).append("(call, source, target, amount); return; }\n")
                .append("call.atomicTransfer(source, ").append(slot(debit)).append(", target, ").append(slot(credit))
                .append(", 0L, amount, ").append(precision(debit)).append(", ").append(precision(credit)).append(", ")
                .append(entryCells.isEmpty() ? "" : "@@DEBITCELL:" + debitKey + "@@, ")
                .append("@@CREDITCELL:").append(creditKey).append("@@);\n}\n");
        return name;
    }

    private void transferFixed(StringBuilder out, Address from, Address to, IExpression expression,
                               LinkedHashMap<String, SppLocalVar> scope, boolean sameSlot) {
        String source = "$source" + temporary++;
        String target = "$target" + temporary++;
        int scale = Math.max(scale(from.field), scale(to.field));
        out.append("{ var ").append(source).append(" = ").append(from.owner).append("; var ")
                .append(target).append(" = ").append(to.owner).append(";\n");
        var amount = lower(out, node(fixedAtF(expression, scope, scale)));
        if (amount.nullable)
            out.append("if (").append(amount.hi).append(" == ").append(ABSENT_HIGH)
                    .append(") throw new CalcRejection(\"QUANTUM_TRANSFER_INVALID_AMOUNT\");\n");
        out.append("if (HostedPushNumbers.transferSign(").append(amount.hi).append(", ").append(amount.lo).append(") != 0");
        if (sameSlot) out.append(" && ").append(source).append(" != ").append(target);
        out.append(") {\n");
        // one amount at one scale: the atomic form exists only when both sides have the scale of the amount
        String atomic = scale(from.field) != scale(to.field) ? null
                : atomicMove(source, from.field, target, to.field, amount.hi, amount.lo);
        int move = plainMove(from.field, to.field, atomic, "the two sides have different scales");
        out.append("@@MOVE:").append(move).append("@@");
        moveLowered(out, source, from.field, new Wide(amount.hi, amount.lo, false), scale, true);
        moveLowered(out, target, to.field, new Wide(amount.hi, amount.lo, false), scale, false);
        out.append("@@MOVEEND:").append(move).append("@@");
        out.append("} }\n");
    }

    /** The atomic transfer call of one move, up to its cell or shared arguments (completed by resolveMoves). */
    private String atomicMove(String source, SppField debit, String target, SppField credit, String high, String low) {
        return "call.atomicTransfer(" + source + ", " + slot(debit) + ", " + target + ", " + slot(credit) + ", " + high
                + ", " + low + ", " + precision(debit) + ", " + precision(credit) + ", ";
    }

    /** Records an inline move (atomic: its atomic call prefix, or null with the reason it has none); returns its mark. */
    private int plainMove(SppField debit, SppField credit, String atomic, String refused) {
        plainMoves.add(new PlainMove(entryStep, debit, credit, atomic, refused));
        return plainMoves.size() - 1;
    }

    /** The "Type_slot" key of a field, as the entry transfer sets use it. */
    private String fieldKey(SppField field) {
        return javaType(field.getParent()) + "_" + slot(field);
    }

    /** Entry moves of a unit with split entry register their fields as the entry transfer helpers do. */
    private void registerEntryMoves() {
        for (var move : plainMoves) {
            if (!move.entry()) continue;
            String debitKey = fieldKey(move.debit());
            String creditKey = fieldKey(move.credit());
            entryDebits.add(debitKey);
            if (entryCells.contains(move.debit().getParent().getName() + "." + move.debit().getName()))
                entryDebitMembers.putIfAbsent(debitKey, member(move.debit()));
            if (entryCells.contains(move.credit().getParent().getName() + "." + move.credit().getName()))
                clearingCredits.add(creditKey);
            entryCredits.putIfAbsent(creditKey, member(move.credit()));
        }
    }

    /**
     * Resolves the move marks in the generated text. With split entry, a move in an entry step, or one whose debit or
     * credit field an entry step moves, must not be a plain read-modify-write while the host runs concurrent entry:
     * it gets the atomic form (the row guard of HostedPushAtomic for a scaled word), or the unit is refused.
     * Every other move keeps its text byte for byte.
     */
    private String resolveMoves(StringBuilder methods, String retirement, boolean splitUnit) {
        var retirementText = new StringBuilder(retirement);
        for (int i = 0; i < plainMoves.size(); i++) {
            String start = "@@MOVE:" + i + "@@", end = "@@MOVEEND:" + i + "@@";
            var texts = List.of(methods, helpers, retirementText);
            if (texts.stream().noneMatch(text -> text.indexOf(start) >= 0)) continue;   // text not kept
            var move = plainMoves.get(i);
            boolean shared = move.entry() || isEntryShared(move.debit()) || isEntryShared(move.credit());
            String open = "", close = "";
            if (splitUnit && shared) {
                String name = move.debit().getParent().getName() + "." + move.debit().getName() + " -> "
                        + move.credit().getParent().getName() + "." + move.credit().getName();
                if (move.atomic() == null)
                    throw unsupported("quantum move " + name + " under concurrent entry: " + move.refused()
                            + ", so it has no atomic form");
                for (var field : List.of(move.debit(), move.credit())) {
                    if (wide(field) || stored(field) != null) continue;
                    if (columnFields.contains(field))
                        throw unsupported("quantum move " + name + " under concurrent entry: " + field.getName()
                                + " has no wide form in its row layout");
                    // the host reaches the items of the static book through a cursor over the ring slots: it has no
                    // row object of its own to carry the row guard of a scaled word
                    if (slotRow((SppClass) field.getParent()))
                        throw unsupported("quantum move " + name + " under concurrent entry: " + field.getName()
                                + " is held in the static book's slot rows, which have no row-guarded wide form"
                                + "; give the field the 64-bit storage (as long) in the APP, or bind the items without the static book");
                    wideForm.add(field);
                }
                if (move.entry()) {
                    String debitCell = entryCells.isEmpty() ? ""
                            : debitCellChoice.getOrDefault(fieldKey(move.debit()), false) + ", ";
                    String call = move.atomic() + debitCell + creditCellChoice.get(fieldKey(move.credit())) + ");\n";
                    open = "if (!call.atomicEntry()) {\n";
                    close = "} else {\n" + call + "}\n";
                } else {
                    open = "if (call.atomicEntry() && true) {\n" + move.atomic() + "false);\n} else {\n";
                    close = "}\n";
                }
            }
            for (var text : texts) {
                replaceAll(text, start, open);
                replaceAll(text, end, close);
            }
        }
        var java = new StringBuilder(methods).append(helpers).append(retirementText);
        if (MOVE_MARK.matcher(java).find()) throw unsupported("an unresolved quantum move mark");
        return retirementText.toString();
    }

    private boolean isEntryShared(SppField field) {
        String key = fieldKey(field);
        return entryDebits.contains(key) || entryCredits.containsKey(key);
    }

    private static void replaceAll(StringBuilder text, String token, String replacement) {
        int at;
        while ((at = text.indexOf(token)) >= 0) text.replace(at, at + token.length(), replacement);
    }

    private String fixedQuantum(String owner, SppField field, Fixed amount, boolean debit) {
        String current = wide(field) ? fixedCall("quantum", wideArguments(owner, field))
                : fixedCall("word", "HostedPushNumbers.zeroWord(" + owner + "." + member(field) + ")");
        String result = fixedCall(debit ? "subtract" : "add", current, scaled(amount, scale(field)));
        return wide(field) ? fixedCall("checked", result, Integer.toString(precision(field)))
                : fixedCall("narrow", result, limit(field));
    }

    private String nextQuantum(String owner, SppField field, String amount, boolean debit) {
        if (compact(field))
            return "HostedPushNumbers.moveWord(" + owner + "." + member(field) + ", " + amount + ", "
                    + scale(field) + ", " + limit(field) + ", " + debit + ")";
        if (wide(field))
            return "HostedPushNumbers.moveWide(" + boxedWide(owner, field) + ", " + amount + ", "
                    + dimensions(field) + ", " + debit + ")";
        if (integer(field))
            return convert(field, readField(owner, field) + (debit ? ".subtract(" : ".add(") + amount + ")");
        return "HostedPushNumbers.store(" + readField(owner, field) + (debit ? ".subtract(" : ".add(")
                + amount + "), " + dimensions(field) + ", RoundingMode.UNNECESSARY)";
    }

    private void quantumWrite(StringBuilder out, String owner, SppField field, String value) {
        if (compact(field))
            out.append(owner).append(".write_").append(plainMember(field)).append("(call, ").append(value).append(");\n");
        else if (wide(field))
            out.append(owner).append(".write_").append(plainMember(field)).append("(call, ").append(value)
                    .append(");\n");
        else
            out.append("call.writeField(").append(owner).append(", ").append(slot(field)).append(", ").append(value).append(");\n");
    }

    private boolean copyWideField(StringBuilder out, Address target, IExpression expr,
                                  LinkedHashMap<String, SppLocalVar> scope) {
        var field = target.field;
        if (!(unwrap(expr) instanceof Reference reference) || !numericExpression(reference)
                || reference instanceof CalculationReference resolved
                && (resolved.field instanceof SppConstant || resolved.collectionMember != null)) return false;
        var source = address(reference, scope);
        if (source.field != null) {
            if (!wide(source.field) || scale(source.field) != scale(field)) return false;
            String path = source.owner + "." + member(source.field);
            String high = source.field.isQuantum() || source.field.isNullableNumeric() && defaultsToZero(field)
                    ? "HostedPushNumbers.zeroWideHigh(" + path + "_hi)" : path + "_hi";
            String low = path + "_lo";
            writeWide(out, target.owner, field, new WideTerm(checkedFieldHigh(high, low, field), low, scale(field)));
            return true;
        }
        var local = wideLocals.get(scope.get(source.owner));
        if (local == null || local.scale != scale(field)) return false;
        String high = source.owner + "_hi";
        String low = source.owner + "_lo";
        out.append("if (").append(high).append(" == HostedPushNumbers.ABSENT_HIGH && ")
                .append(low).append(" == 0) ").append(write(target.owner, field, expression(expr, scope))).append("\nelse ");
        writeWide(out, target.owner, field, new WideTerm(checkedFieldHigh(high, low, field), low, scale(field)));
        return true;
    }

    private boolean assignAbsoluteWideField(StringBuilder out, Address target, IExpression expr,
                                            LinkedHashMap<String, SppLocalVar> scope) {
        if (!(unwrap(expr) instanceof CalculationFunction function) || !"abs".equals(hostedName(function))) return false;
        var source = numericField(unwrap(function.getArguments().getFirst()), scope);
        var field = target.field;
        if (source == null || !source.field.isQuantum() || !wide(source.field) || scale(source.field) != scale(field))
            return false;
        out.append("{\n");
        String high = wideLocal(out, normalizedWideHigh(source));
        String low = wideLocal(out, source.owner + "." + member(source.field) + "_lo");
        String absHigh = wideLocal(out, high + " < 0 ? HostedPushNumbers.negateHighChecked(" + high + ", " + low + ") : " + high);
        String absLow = wideLocal(out, high + " < 0 ? -" + low + " : " + low);
        writeWide(out, target.owner, field, new WideTerm(checkedFieldHigh(absHigh, absLow, field), absLow, scale(field)));
        out.append("}\n");
        return true;
    }

    private String checkedFieldHigh(String high, String low, SppField field) {
        return "HostedPushNumbers.checkStoredWideHigh(" + high + ", " + low + ", " + precision(field) + ")";
    }

    private record Fixed(String code, int scale, Node node) {
        Fixed(String code, int scale) { this(code, scale, null); }
    }

    private static String fixedCall(String method, String... arguments) {
        return "HostedPushFixed." + method + "(" + String.join(", ", arguments) + ")";
    }

    private static String scaled(Fixed value, int scale) {
        return value.scale == scale || "null".equals(value.code) ? value.code
                : fixedCall("scale", value.code, Integer.toString(scale - value.scale), "RoundingMode.UNNECESSARY");
    }

    private static Fixed scaledF(Fixed value, int scale) {
        if (value.scale == scale || "null".equals(value.code)) return value;
        return new Fixed(scaled(value, scale), scale, new Node("scale", List.of(node(value)), null, null,
                scale - value.scale, "RoundingMode.UNNECESSARY"));
    }

    private static String storeFixed(String value, DecimalRepresentation format) {
        return format.wide() ? fixedCall("checked", value, Integer.toString(format.precision()))
                : fixedCall("narrow", value, "1" + "0".repeat(format.precision()) + "L");
    }

    private Fixed fixedAssignmentF(Reference target, IExpression right, String compound,
                                   LinkedHashMap<String, SppLocalVar> scope, int scale, boolean zeroCopy) {
        if (compound == null) return fixedAtF(right, scope, scale, zeroCopy);
        if (containsDecimalMath(right))
            return fixedDecimal(arithmetic(compound, expression(target, scope), expression(right, scope)), scale);
        var left = fixed(target, scope);
        var value = fixed(right, scope);
        return scaledF(fixedBinary(compound, left, value, scale), scale);
    }

    private String fixedAt(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, int scale) {
        return fixedAtF(expr, scope, scale).code;
    }

    private Fixed fixedAtF(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, int scale) {
        return fixedAtF(expr, scope, scale, false);
    }

    private Fixed fixedAtF(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, int scale, boolean zeroCopy) {
        if (containsDecimalMath(expr)) {
            String square = exactSquare(unwrap(expr), scope, scale);
            if (square != null) return new Fixed(fixedCall("word", square), scale, Node.of("integral", square));
            return fixedDecimal(copyValue(expression(expr, scope), zeroCopy, scale), scale);
        }
        if (unwrap(expr) instanceof IOperationExpression op && op.getLeft() != null) {
            return scaledF(fixedBinary(op.getOperation().getOperator(), fixed(op.getLeft(), scope),
                    fixed(op.getRight(), scope), scale), scale);
        }
        return scaledF(fixed(expr, scope, zeroCopy), scale);
    }

    private String exactSquare(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, int scale) {
        if (decimalDefault == null || decimalDefault.wide()
                || !(expr instanceof IOperationExpression power) || !"^".equals(power.getOperation().getOperator())
                || !(unwrap(power.getRight()) instanceof Literal exponent) || !"2".equals(exponent.getValue())
                || !(unwrap(power.getLeft()) instanceof Reference base)) return null;
        Integer sourceScale = unitsScale(base, scope);
        if (sourceScale == null || sourceScale * 2 > scale) return null;
        var word = wordExpression(base, scope, sourceScale, false);
        if (word == null || word.digits * 2 + scale - sourceScale * 2 > 18) return null;
        return rescaleWord(new Scaled("(" + word.code + " * " + word.code + ")", sourceScale * 2), scale);
    }

    private static Fixed fixedDecimal(String value, int scale) {
        String code = "PushDecimal.Int128.of(com.servpp.calc.CalcNumbers.storage("
                + value + ", 38, " + scale + ", false).unscaledValue())";
        return new Fixed(code, scale, Node.of("local", code));
    }

    private static boolean containsDecimalMath(IExpression expr) {
        return switch (expr) {
            case CalculationFunction call -> com.servpp.amount.DecimalMath.arity(hostedName(call)) >= 0
                    || call.getArguments().stream().anyMatch(HostedPushJava::containsDecimalMath);
            case IOperationExpression op -> "^".equals(op.getOperation().getOperator())
                    || containsDecimalMath(op.getLeft()) || containsDecimalMath(op.getRight());
            case ConditionalExpression choice -> containsDecimalMath(choice.getCondition())
                    || containsDecimalMath(choice.getWhenTrue()) || containsDecimalMath(choice.getWhenFalse());
            case null, default -> false;
        };
    }

    private Fixed fixed(IExpression expr, LinkedHashMap<String, SppLocalVar> scope) {
        return fixed(expr, scope, false);
    }

    private Fixed fixed(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, boolean zeroCopy) {
        expr = unwrap(expr);
        String literal = switch (expr) {
            case Literal value -> value.getValue();
            case CalculationReference reference when reference.field instanceof SppConstant constant -> constant.getLiteral();
            default -> null;
        };
        if (literal != null) {
            if ("null".equals(literal)) return new Fixed("null", 0, Node.of("null"));
            var value = new java.math.BigDecimal(NumericJavaRenderer.normalizeLiteral(literal)).stripTrailingZeros();
            if (value.scale() < 0) value = value.setScale(0);
            var raw = value.unscaledValue();
            if (raw.bitLength() > 127) throw unsupported("fixed-point literal " + literal);
            return new Fixed("new PushDecimal.Int128(" + raw.shiftRight(64).longValue()
                    + "L, " + raw.longValue() + "L)", value.scale(),
                    Node.of("lit", raw.shiftRight(64).longValue() + "L", raw.longValue() + "L"));
        }
        if (lengthExpression(expr)) return new Fixed(fixedCall("word", collectionLength(expr, scope)), 0,
                Node.of("word", collectionLength(expr, scope)));
        var selected = CollectionChain.nullableNumericRead(expr);
        if (selected != null) {
            int scale = declaredScale(selected);
            String value = "HostedPushNumbers.wide(" + expression(expr, scope) + ", 38, " + scale + ")";
            return new Fixed(value, scale, Node.of("obj", value, null));
        }
        if (expr instanceof Reference reference) {
            var address = address(reference, scope);
            if (address.field == null) {
                var format = fixedLocals.get(scope.get(address.owner));
                if (format != null) return new Fixed(format.wide() ? localObject(address.owner) : fixedCall("word", address.owner),
                        format.scale(), format.wide()
                        ? new Node("ref", List.of(), address.owner + "_hi", address.owner + "_lo", 1, null)
                        : Node.of("word", address.owner));
            } else {
                var field = address.field;
                // A required destination also reads a missing optional source as zero on a plain copy.
                boolean zero = zeroCopy || defaultsToZero(field);
                if (wide(field)) return new Fixed(fixedCall(zero ? "quantum" : "words",
                        wideArguments(address.owner, field)), scale(field),
                        Node.of(zero ? "quantum" : "words", address.owner + "." + member(field) + "_hi",
                                address.owner + "." + member(field) + "_lo"));
                String value = address.owner + "." + member(field);
                if (compact(field)) return new Fixed(fixedCall("word",
                        zero ? "HostedPushNumbers.zeroWord(" + value + ")" : value), scale(field),
                        Node.of("word", zero ? "HostedPushNumbers.zeroWord(" + value + ")" : value));
                if (integer(field)) {
                    String word = "(" + value + " == null ? 0L : " + value + ".longValue())";
                    return new Fixed(fixedCall("integral", word), 0, Node.of("integral", word));
                }
            }
        }
        if (expr instanceof ConditionalExpression choice) {
            var yes = fixed(choice.getWhenTrue(), scope, zeroCopy);
            var no = fixed(choice.getWhenFalse(), scope, zeroCopy);
            int common = Math.max(yes.scale, no.scale);
            String condition = expression(choice.getCondition(), scope);
            return new Fixed("(" + condition + " ? " + scaled(yes, common)
                    + " : " + scaled(no, common) + ")", common,
                    new Node("cond", List.of(node(scaledF(yes, common)), node(scaledF(no, common))), condition, null, 0, null));
        }
        if (expr instanceof IOperationExpression operation) {
            String operator = operation.getOperation().getOperator();
            var right = fixed(operation.getRight(), scope);
            if (operation.getLeft() == null) {
                if ("+".equals(operator)) return right;
                if ("-".equals(operator)) return new Fixed(fixedCall("negate", right.code), right.scale,
                        Node.of("negate", node(right)));
            } else {
                return fixedBinary(operator, fixed(operation.getLeft(), scope), right, decimalDefault.scale());
            }
        }
        if (expr instanceof CalculationFunction function) return fixedFunction(function, scope);
        throw unsupported("fixed-point expression " + expr.getExpr());
    }

    private static Fixed fixedBinary(String operator, Fixed left, Fixed right, int scale) {
        if ("*".equals(operator) || "/".equals(operator)) {
            int natural = "*".equals(operator) ? left.scale + right.scale : left.scale - right.scale;
            int result = "*".equals(operator) ? Math.min(natural, scale) : scale;
            String code = fixedCall("*".equals(operator) ? "multiply" : "divide", left.code, right.code,
                    Integer.toString(result - natural), "RoundingMode.UNNECESSARY");
            Node tree = "*".equals(operator)
                    ? new Node("multiply", List.of(node(left), node(right)), null, null, result - natural, "RoundingMode.UNNECESSARY")
                    : new Node("objcall", List.of(node(left), node(right)), "divide",
                            (result - natural) + ", RoundingMode.UNNECESSARY", 0, null);
            return new Fixed(code, result, tree);
        }
        int common = Math.max(left.scale, right.scale);
        String method = switch (operator) {
            case "+" -> "add";
            case "-" -> "subtract";
            case "%" -> "remainder";
            default -> throw unsupported("fixed-point operator " + operator);
        };
        Node tree = switch (operator) {
            case "+" -> Node.of("add", node(scaledF(left, common)), node(scaledF(right, common)));
            case "-" -> Node.of("subtract", node(scaledF(left, common)), node(scaledF(right, common)));
            default -> new Node("objcall", List.of(node(scaledF(left, common)), node(scaledF(right, common))),
                    "remainder", null, 0, null);
        };
        return new Fixed(fixedCall(method, scaled(left, common), scaled(right, common)), common, tree);
    }

    private Fixed fixedFunction(CalculationFunction function, LinkedHashMap<String, SppLocalVar> scope) {
        var args = function.getArguments();
        var source = unwrap(args.getFirst());
        String name = hostedName(function);
        if ("abs".equals(name)) {
            var value = fixed(source, scope);
            return new Fixed(fixedCall(name, value.code), value.scale, Node.of("abs", node(value)));
        }
        if ("min".equals(name) || "max".equals(name)) {
            var left = fixed(source, scope);
            var right = fixed(args.get(1), scope);
            int common = Math.max(left.scale, right.scale);
            return new Fixed(fixedCall(name, scaled(left, common), scaled(right, common)), common,
                    Node.of(name, node(scaledF(left, common)), node(scaledF(right, common))));
        }
        String mode = "RoundingMode." + switch (name) {
            case "roundDown" -> "DOWN";
            case "roundUp" -> "UP";
            case "roundHalfUp" -> "HALF_UP";
            case "roundHalfEven" -> "HALF_EVEN";
            case "floor" -> "FLOOR";
            case "ceil" -> "CEILING";
            default -> throw unsupported("fixed-point function " + name);
        };
        String places = args.size() == 1 ? "0" : exactInt(args.get(1), scope);
        int scale = decimalDefault.scale();
        String rounded;
        if (source instanceof IOperationExpression op && op.getLeft() != null
                && List.of("*", "/").contains(op.getOperation().getOperator())) {
            var left = fixed(op.getLeft(), scope);
            var right = fixed(op.getRight(), scope);
            boolean product = "*".equals(op.getOperation().getOperator());
            int natural = product ? left.scale + right.scale : left.scale - right.scale;
            return new Fixed(fixedCall(product ? "roundedProduct" : "roundedDivision", left.code, right.code,
                    Integer.toString(natural), places, Integer.toString(scale), mode), scale,
                    new Node("objcall", List.of(node(left), node(right)), product ? "roundedProduct" : "roundedDivision",
                            natural + ", " + places + ", " + scale + ", " + mode, 0, null));
        }
        var value = fixed(source, scope);
        rounded = fixedCall("round", value.code, Integer.toString(value.scale), places, Integer.toString(scale), mode);
        return new Fixed(rounded, scale, new Node("objcall", List.of(node(value)), "round",
                value.scale + ", " + places + ", " + scale + ", " + mode, 0, null));
    }

    /** The words use a fixed scale. Keep the expression's original scale for decimal materialization. */
    private record WideTerm(String high, String low, int scale, String preferredScale) {
        WideTerm(String high, String low, int scale) { this(high, low, scale, null); }

        String outputScale() { return preferredScale == null ? Integer.toString(scale) : preferredScale; }
    }
    private record WideLocal(int scale, boolean variableScale) { }

    private boolean declareWideLocal(StringBuilder out, String name, SppLocalVar local, IExpression initializer,
                                     LinkedHashMap<String, SppLocalVar> scope) {
        var calculation = new StringBuilder();
        var value = wideAmountTerm(calculation, initializer, scope);
        if (value == null && unwrap(initializer) instanceof CalculationFunction function
                && "roundUp".equals(hostedName(function))) {
            calculation.setLength(0);
            value = roundUpWide(calculation, function, scope);
        }
        if (value == null) return false;
        String fallback = copyValue(expression(initializer, scope), zeroCopy(local, initializer), declaredScale(local));
        boolean variableScale = value.preferredScale != null;
        wideLocals.put(local, new WideLocal(value.scale, variableScale));
        out.append("BigDecimal ").append(name).append(" = null; long ").append(name)
                .append("_hi = 0, ").append(name).append("_lo = 0;\n");
        if (variableScale) out.append("int ").append(name).append("_scale = 0;\n");
        wideLocalWrite(out, name, calculation, value, fallback, variableScale);
        return true;
    }

    private void writeWideLocal(StringBuilder out, String name, SppLocalVar local, IExpression target, String compound,
                                IExpression right, LinkedHashMap<String, SppLocalVar> scope) {
        var calculation = new StringBuilder();
        var storage = wideLocals.get(local);
        var value = compound == null ? wideAmountTerm(calculation, right, scope) : null;
        String fallback = copyValue(expression(right, scope), compound == null && zeroCopy(local, right), declaredScale(local));
        if (compound != null) fallback = arithmetic(compound, expression(target, scope), fallback);
        if (value == null || value.scale != storage.scale || (!storage.variableScale && value.preferredScale != null))
            wideLocalFallback(out, name, fallback);
        else wideLocalWrite(out, name, calculation, value, fallback, storage.variableScale);
    }

    private static void wideLocalWrite(StringBuilder out, String name, StringBuilder calculation,
                                       WideTerm value, String fallback, boolean variableScale) {
        out.append("try {\n").append(calculation).append("HostedPushNumbers.checkLocalWide(")
                .append(value.high).append(", ").append(value.low).append(");\n");
        if (variableScale) out.append(name).append("_scale = ").append(value.outputScale()).append(";\n");
        out.append(name).append("_hi = ").append(value.high).append("; ").append(name).append("_lo = ")
                .append(value.low).append("; ").append(name).append(" = null;\n")
                // A multi-catch introduces java/lang/RuntimeException in the handler's stack map.
                .append("} catch (ArithmeticException $fallback) { ");
        wideLocalFallback(out, name, fallback);
        out.append("} catch (NullPointerException $fallback) { ");
        wideLocalFallback(out, name, fallback);
        out.append("}\n");
    }

    private static void wideLocalFallback(StringBuilder out, String name, String fallback) {
        out.append(name).append(" = ").append(fallback).append("; ").append(name)
                .append("_hi = HostedPushNumbers.ABSENT_HIGH; ").append(name).append("_lo = 0;\n");
    }

    private WideTerm roundUpWide(StringBuilder out, CalculationFunction function,
                                 LinkedHashMap<String, SppLocalVar> scope) {
        var arguments = function.getArguments();
        IExpression product = unwrap(arguments.getFirst());
        if (!(product instanceof IOperationExpression operation) || !"*".equals(operation.getOperation().getOperator()))
            return null;
        IExpression factor = product;
        while (factor instanceof IOperationExpression multiply && "*".equals(multiply.getOperation().getOperator()))
            factor = unwrap(multiply.getLeft());
        var left = wideAmountTerm(new StringBuilder(), factor, scope);
        var value = wideAmountTerm(out, product, scope);
        if (left == null || value == null) return null;
        String scale = "$scale" + temporary++;
        String rounded = "$rounded" + temporary++;
        out.append("int ").append(scale).append(" = ").append(arguments.size() == 1 ? "0" : exactInt(arguments.get(1), scope))
                .append(";\nlong[] ").append(rounded).append(" = call.wideScratch();\n")
                .append("HostedPushNumbers.roundUpWide(").append(value.high).append(", ").append(value.low)
                .append(", ").append(value.scale).append(", ").append(scale).append(", ").append(left.scale)
                .append(", ").append(rounded).append(");\n");
        return new WideTerm(rounded + "[0]", rounded + "[1]", left.scale, scale);
    }

    private String wideLocalSign(IExpression expr, LinkedHashMap<String, SppLocalVar> scope) {
        if (!(unwrap(expr) instanceof CalculationReference reference) || !reference.local || reference.field != reference.root
                || reference.collectionMember != null) return null;
        String name = variable(reference.getValue(), true);
        var fixed = fixedLocals.get(scope.get(name));
        if (fixed != null && fixed.wide())
            return "HostedPushNumbers.compare128(HostedPushNumbers.requiredWideHigh(" + name + "_hi), " + name + "_lo, 0L, 0L)";
        if (fixed != null) return fixedCall("sign", fixed.wide() ? localObject(name) : fixedCall("word", name));
        return wideLocals.containsKey(scope.get(name))
                ? "HostedPushNumbers.localSign(" + name + ", " + name + "_hi, " + name + "_lo)" : null;
    }

    private String exactInt(IExpression expr, LinkedHashMap<String, SppLocalVar> scope) {
        var field = numericField(expr, scope);
        if (field != null && ("int".equals(field.field.getType().getName()) || "short".equals(field.field.getType().getName())))
            return field.owner + "." + member(field.field) + ".intValue()";
        if (decimalDefault != null) return fixedCall("integer", fixedAt(expr, scope, 0));
        return "(" + expression(expr, scope) + ").intValueExact()";
    }

    private void transferWide(StringBuilder out, Address from, Address to, IExpression expr,
                              LinkedHashMap<String, SppLocalVar> scope, boolean sameSlot) {
        int scale = scale(from.field);
        String source = "$source" + temporary++;
        String target = "$target" + temporary++;
        out.append("{ var ").append(source).append(" = ").append(from.owner).append("; var ")
                .append(target).append(" = ").append(to.owner).append(";\n");
        String transfer = wideTransferHelper(from.field, to.field, sameSlot);
        if (entryStep) transfer = entryTransferHelper(from.field, to.field, sameSlot, transfer);
        String call = transfer + "(call, " + source + ", " + target + ", ";
        if (decimalDefault != null) {
            var lowered = nonNull(out, lower(out, node(fixedAtF(expr, scope, scale))));
            out.append(call).append(lowered.hi).append(", ").append(lowered.lo).append("); }\n");
            return;
        }
        var calculation = new StringBuilder();
        var term = wideAmountTerm(calculation, expr, scope);
        if (term != null) {
            String high = "$high" + temporary++;
            String low = "$low" + temporary++;
            String fast = "$exact" + temporary++;
            term = rescaleWide(calculation, term, scale);
            out.append("long ").append(high).append(" = 0, ").append(low).append(" = 0; boolean ")
                    .append(fast).append(" = false;\ntry {\n").append(calculation)
                    .append(high).append(" = ").append(term.high).append("; ")
                    .append(low).append(" = ").append(term.low).append("; ").append(fast)
                    .append(" = true;\n} catch (ArithmeticException $overflow) { }\n");
            out.append("if (").append(fast).append(") ").append(call).append(high).append(", ").append(low)
                    .append("); else ");
        }
        out.append(call).append(expression(expr, scope)).append("); }\n");
    }

    /**
     * The entry form of a wide transfer: concurrency-safe through the host when it asks for atomic entry, otherwise
     * the plain helper. The credit target may be accumulated in per-thread cells when entry only ever credits it.
     */
    private String entryTransferHelper(SppField debit, SppField credit, boolean sameSlot, String plain) {
        String debitType = javaType(debit.getParent());
        String creditType = javaType(credit.getParent());
        String debitKey = debitType + "_" + slot(debit);
        String creditKey = creditType + "_" + slot(credit);
        entryDebits.add(debitKey);
        if (entryCells.contains(debit.getParent().getName() + "." + debit.getName()))
            entryDebitMembers.putIfAbsent(debitKey, member(debit));
        if (entryCells.contains(credit.getParent().getName() + "." + credit.getName())) clearingCredits.add(creditKey);
        entryCredits.putIfAbsent(creditKey, member(credit));
        String name = "entry_" + plain;
        String declaration = "private static void " + name + "(HostedPushInvocation call, " + debitType
                + " source, " + creditType + " target, ";
        if (helpers.indexOf(declaration) >= 0) return name;
        helpers.append(declaration).append("long high, long low) {\n")
                .append("if (!call.atomicEntry()) { ").append(plain).append("(call, source, target, high, low); return; }\n")
                .append("if (HostedPushNumbers.transferSign(high, low) != 0")
                .append(sameSlot ? " && source != target" : "").append(") call.atomicTransfer(source, ")
                .append(slot(debit)).append(", target, ").append(slot(credit)).append(", high, low, ")
                .append(precision(debit)).append(", ").append(precision(credit)).append(", ")
                .append(entryCells.isEmpty() ? "" : "@@DEBITCELL:" + debitKey + "@@, ")
                .append("@@CREDITCELL:").append(creditKey).append("@@);\n}\n");
        if (decimalDefault == null)
            helpers.append(declaration).append("BigDecimal decimal) { ").append(plain)
                    .append("(call, source, target, decimal); }\n");
        return name;
    }

    /**
     * A target is a credit cell when entry transfers only ever credit it and no entry code reads it: then the
     * order of concurrent credits is immaterial and the 扎帐 thread folds the cells before it reads the field.
     */
    private void resolveCreditCells(String retirement, boolean splitUnit) {
        var scanned = new StringBuilder(entryText).append(retirement);
        int depth = 0;
        boolean inside = false;
        for (String line : helpers.toString().split("\n")) {
            if (!inside && (line.startsWith("private static void transfer_")
                    || line.startsWith("private static void entry_transfer_"))) inside = true;
            if (inside) {
                depth += line.chars().filter(c -> c == '{').count() - line.chars().filter(c -> c == '}').count();
                if (depth <= 0) { inside = false; depth = 0; }
                continue;
            }
            scanned.append(line).append('\n');
        }
        // an inline move is a transfer, not a read, once it has its atomic form (split entry), as a helper body is
        String text = (splitUnit ? MOVE_REGION : MOVE_MARK).matcher(scanned).replaceAll("");
        for (var credit : entryCredits.entrySet()) {
            // a selected clearing field that no entry code reads is a signed cell; otherwise credit-only, as before
            boolean cell = (clearingCredits.contains(credit.getKey()) || !entryDebits.contains(credit.getKey()))
                    && !text.contains(credit.getValue());
            creditCellChoice.put(credit.getKey(), cell);
            String token = "@@CREDITCELL:" + credit.getKey() + "@@";
            int at;
            while ((at = helpers.indexOf(token)) >= 0) helpers.replace(at, at + token.length(), Boolean.toString(cell));
        }
        for (var debit : entryDebitMembers.entrySet()) {
            boolean cell = !text.contains(debit.getValue());
            debitCellChoice.put(debit.getKey(), cell);
            String token = "@@DEBITCELL:" + debit.getKey() + "@@";
            int at;
            while ((at = helpers.indexOf(token)) >= 0) helpers.replace(at, at + token.length(), Boolean.toString(cell));
        }
        // every other debit side stays on the row
        int at;
        while ((at = helpers.indexOf("@@DEBITCELL:")) >= 0) helpers.replace(at, helpers.indexOf("@@", at + 2) + 2, "false");
    }

    private void resolveSharedTransfers() {
        int at;
        while ((at = helpers.indexOf("@@SHARED:")) >= 0) {
            int end = helpers.indexOf("@@", at + 2);
            String[] keys = helpers.substring(at + "@@SHARED:".length(), end).split(":");
            boolean shared = false;
            for (String key : keys) shared |= entryDebits.contains(key) || entryCredits.containsKey(key);
            helpers.replace(at, end + 2, Boolean.toString(shared));
        }
    }

    private record Piece(String text, String declared, boolean participantDecl, boolean book) { }

    /**
     * Splits an entry service into the part that runs on the caller thread (decode-side writes and the entry transfers)
     * and the book part (level lookup and creation, ring insertion) that the 扎帐 thread runs. Statements are classified by
     * the code they generate; a service whose locals do not separate cleanly is left unsplit.
     */
    private void splitMethods(StringBuilder out, SppService service) {
        if (domain.getRuleBlock().getPushRollbackChecks().get(service.getFuncName()) != null) return;
        var scope = new LinkedHashMap<String, SppLocalVar>();
        var parameters = new StringBuilder();
        var names = new ArrayList<String>();
        for (var parameter : service.getServiceBody().getSppLocalVarList()) {
            String name = variable(parameter.getName(), false);
            parameters.append(", ").append(javaType(parameter.getType())).append(" ").append(name);
            scope.put(name, parameter);
            names.add(name);
        }
        var statements = service.getDeclaredJavaStatements();
        assignedLocals = new java.util.HashSet<>();
        collectLocalAssignments(statements, assignedLocals);
        var raw = new ArrayList<Piece>();
        flatten(statements, scope, raw);
        var bookLocals = new java.util.HashSet<String>();
        var pieces = new ArrayList<Piece>();
        for (var piece : raw) {
            boolean book = piece.text().contains("call.append(") || piece.text().contains("call.appendWord(")
                    || piece.text().contains("lookup_");
            for (String local : bookLocals) book |= mentions(piece.text(), local);
            if (book && piece.declared() != null) bookLocals.add(piece.declared());
            pieces.add(new Piece(piece.text(), piece.declared(), piece.participantDecl(), book));
        }
        var carry = new ArrayList<String>();
        var carryType = new LinkedHashMap<String, String>();
        for (var piece : pieces) {
            if (piece.book() || piece.declared() == null) continue;
            for (var later : pieces) {
                if (!later.book() || !mentions(later.text(), piece.declared())) continue;
                if (!piece.participantDecl()) return;
                if (!carry.contains(piece.declared())) {
                    carry.add(piece.declared());
                    carryType.put(piece.declared(), piece.text().substring(0, piece.text().indexOf(' ')));
                }
            }
        }
        if (pieces.stream().noneMatch(Piece::book) || pieces.stream().allMatch(Piece::book)) return;
        // A book publication consists of a price-level lookup/create, its item append and the owner's fresh append.
        // Other split shapes continue to run their book part on the matching thread.
        var book = pieces.stream().filter(Piece::book).map(Piece::text).toList();
        if (carry.size() == 1 && book.size() == 4 && book.get(0).contains(" = lookup_")
                && book.get(1).contains("call.appendWord(") && book.get(1).contains(", true, true);")
                && book.get(2).contains("call.appendWord(") && book.get(2).contains(", false, true);")
                && book.get(3).contains("call.append(") && book.get(3).contains(", null, false, true);"))
            publishableBook.add(service.getFuncName());
        String methodName = javaName(service.getFuncName());
        out.append("private static Object[] entry_").append(methodName).append("(HostedPushInvocation call").append(parameters).append(") {\n");
        for (var piece : pieces) if (!piece.book()) out.append(piece.text());
        out.append(carry.isEmpty() ? "return null;\n" : "return new Object[]{" + String.join(", ", carry) + "};\n").append("}\n");
        out.append("private static void book_").append(methodName).append("(HostedPushInvocation call").append(parameters)
                .append(", Object[] carry) {\n");
        for (int i = 0; i < carry.size(); i++)
            out.append(carryType.get(carry.get(i))).append(" ").append(carry.get(i)).append(" = (")
                    .append(carryType.get(carry.get(i))).append(") carry[").append(i).append("];\n");
        boolean publishes = publishableBook.contains(service.getFuncName());
        for (var piece : pieces) {
            if (!piece.book()) continue;
            out.append(publishes && piece.text().equals(book.getFirst())
                    ? piece.text().replace(" = lookup_", " = call.publishingLadder() ? null : lookup_")
                    : piece.text());
        }
        var typed = new ArrayList<>(scope.entrySet());
        boolean retires = typed.stream().anyMatch(parameter -> parameter.getValue().getType() instanceof SppClass type
                && participant(type) && mayRetire(type, new java.util.HashSet<>()));
        if (retires && publishes) out.append("if (!call.publishingLadder()) {\n");
        if (retires) out.append("if (call.fast()) call.retireWritten(); else {\ncall.beginRetirement();\n");
        for (var parameter : typed) {
            if (parameter.getValue().getType() instanceof SppClass type && participant(type)
                    && mayRetire(type, new java.util.HashSet<>()))
                out.append("retire_").append(javaName(type.getName())).append("(call, ").append(parameter.getKey()).append(");\n");
        }
        if (retires) out.append(publishes ? "}\n}\n" : "}\n");
        out.append("}\n");
        splitCarry.put(service.getFuncName(), carry.size());
    }

    private static boolean mentions(String text, String name) {
        return java.util.regex.Pattern.compile("(?<![\\w$])" + java.util.regex.Pattern.quote(name) + "(?![\\w$])").matcher(text).find();
    }

    private void flatten(List<IJavaStatement> statements, LinkedHashMap<String, SppLocalVar> scope, List<Piece> pieces) {
        for (var statement : statements) {
            var text = new StringBuilder();
            if (statement instanceof CalculationControl control && control.kind == CalculationControl.Kind.LOCAL) {
                flatLocals = true;
                statements(text, List.of(statement), scope);
                flatLocals = false;
                pieces.add(new Piece(text.toString(), variable(control.local.getName(), true),
                        control.local.getArrayDimension() == 0 && participant(control.local.getType()), false));
                flatten(control.body, scope, pieces);
            } else {
                statements(text, List.of(statement), scope);
                pieces.add(new Piece(text.toString(), null, false, false));
            }
        }
    }

    private String wideTransferHelper(SppField debit, SppField credit, boolean sameSlot) {
        String debitType = javaType(debit.getParent());
        String creditType = javaType(credit.getParent());
        String name = "transfer_" + debitType + "_" + slot(debit) + "_" + creditType + "_" + slot(credit);
        String declaration = "private static void " + name + "(HostedPushInvocation call, " + debitType
                + " source, " + creditType + " target, ";
        if (helpers.indexOf(declaration) >= 0) return name;
        String condition = sameSlot ? " && source != target" : "";
        helpers.append(declaration).append("long high, long low) {\n");
        helpers.append("if (call.atomicEntry() && @@SHARED:").append(javaType(debit.getParent())).append('_').append(slot(debit))
                .append(':').append(javaType(credit.getParent())).append('_').append(slot(credit)).append("@@) {\n")
                .append("if (HostedPushNumbers.transferSign(high, low) != 0").append(condition).append(") call.atomicTransfer(source, ")
                .append(slot(debit)).append(", target, ").append(slot(credit)).append(", high, low, ")
                .append(precision(debit)).append(", ").append(precision(credit)).append(", false);\nreturn;\n}\n");
        wideMove(helpers, "source", debit, "target", credit, "high", "low", condition);
        helpers.append("}\n");
        if (decimalDefault != null) return name;
        helpers.append(declaration).append("BigDecimal decimal) {\n")
                .append("if (HostedPushNumbers.transferSign(decimal) == 0")
                .append(sameSlot ? " || source == target" : "").append(") return;\n")
                .append("var amount = HostedPushNumbers.transferWideAmount(decimal, ").append(scale(debit))
                .append(");\nif (amount != null) {\n").append(name)
                .append("(call, source, target, amount.high(), amount.low()); return; }\n")
                .append("var nextDebit = HostedPushNumbers.moveBeyondWide(").append(boxedWide("source", debit))
                .append(", decimal, ").append(dimensions(debit)).append(", true);\n")
                .append("var nextCredit = HostedPushNumbers.moveBeyondWide(").append(boxedWide("target", credit))
                .append(", decimal, ").append(dimensions(credit)).append(", false);\n");
        quantumWrite(helpers, "source", debit, "nextDebit");
        quantumWrite(helpers, "target", credit, "nextCredit");
        helpers.append("}\n");
        return name;
    }

    private void wideMove(StringBuilder out, String source, SppField debit, String target, SppField credit,
                          String high, String low, String condition) {
        out.append("if (HostedPushNumbers.transferSign(").append(high).append(", ").append(low).append(") != 0")
                .append(condition).append(") {\n");
        var nextDebit = wideMoveResult(out, source, debit, high, low, true);
        var nextCredit = wideMoveResult(out, target, credit, high, low, false);
        writeWide(out, source, debit, nextDebit);
        writeWide(out, target, credit, nextCredit);
        out.append("}\n");
    }

    private WideTerm wideMoveResult(StringBuilder out, String owner, SppField field, String high, String low,
                                    boolean debit) {
        String path = owner + "." + member(field);
        String nextLow = wideLocal(out, path + "_lo" + (debit ? " - " : " + ") + low);
        String checked = "HostedPushNumbers.checkWideHigh(HostedPushNumbers."
                + (debit ? "subtractHigh" : "addHigh") + "(HostedPushNumbers.zeroWideHigh(" + path + "_hi), "
                + path + "_lo, " + high + ", " + (debit ? low : nextLow) + "), " + nextLow + ", " + precision(field) + ")";
        return new WideTerm(wideLocal(out, checked), nextLow, scale(field));
    }

    private void writeWide(StringBuilder out, String owner, SppField field, WideTerm value) {
        out.append(owner).append(".write_").append(plainMember(field)).append("(call, ")
                .append(value.high).append(", ").append(value.low).append(");\n");
    }

    private String wideLocal(StringBuilder out, String expression) {
        String name = "$word" + temporary++;
        out.append("long ").append(name).append(" = ").append(expression).append(";\n");
        return name;
    }

    private WideTerm wideAmountTerm(StringBuilder out, IExpression expr, LinkedHashMap<String, SppLocalVar> scope) {
        expr = unwrap(expr);
        if (expr instanceof CalculationReference reference && reference.local && reference.field == reference.root
                && reference.collectionMember == null) {
            String name = variable(reference.getValue(), true);
            var local = wideLocals.get(scope.get(name));
            if (local != null) {
                out.append("HostedPushNumbers.requireWideWords(").append(name).append("_hi, ")
                        .append(name).append("_lo);\n");
                return new WideTerm(name + "_hi", name + "_lo", local.scale, local.variableScale ? name + "_scale" : null);
            }
        }
        var numeric = numericField(expr, scope);
        if (numeric != null && wide(numeric.field)) {
            String value = numeric.owner + "." + member(numeric.field);
            return new WideTerm(wideLocal(out, normalizedWideHigh(numeric)), wideLocal(out, value + "_lo"),
                    scale(numeric.field));
        }
        Integer wordScale = exactWordScale(expr, scope);
        String word = wordScale == null ? null : units(expr, scope, wordScale, false);
        if (word != null) {
            String value = wideLocal(out, word);
            return new WideTerm(value + " >> 63", value, wordScale);
        }
        if (expr instanceof CalculationFunction function) {
            var args = function.getArguments();
            if ("abs".equals(hostedName(function))) {
                var value = wideAmountTerm(out, args.getFirst(), scope);
                if (value == null) return null;
                String high = wideLocal(out, value.high + " < 0 ? HostedPushNumbers.negateHighChecked("
                        + value.high + ", " + value.low + ") : " + value.high);
                return new WideTerm(high, wideLocal(out, value.high + " < 0 ? -" + value.low + " : " + value.low),
                        value.scale, value.preferredScale);
            }
            boolean min = "min".equals(hostedName(function));
            if (min || "max".equals(hostedName(function))) {
                var a = wideAmountTerm(out, args.getFirst(), scope);
                var b = wideAmountTerm(out, args.get(1), scope);
                if (a == null || b == null) return null;
                int common = Math.max(a.scale, b.scale);
                a = rescaleWide(out, a, common);
                b = rescaleWide(out, b, common);
                String first = "$first" + temporary++;
                out.append("boolean ").append(first).append(" = HostedPushNumbers.compare128(")
                        .append(a.high).append(", ").append(a.low).append(", ").append(b.high).append(", ")
                        .append(b.low).append(") ").append(min ? "<=" : ">=").append(" 0;\n");
                return new WideTerm(wideLocal(out, first + " ? " + a.high + " : " + b.high),
                        wideLocal(out, first + " ? " + a.low + " : " + b.low), common,
                        a.preferredScale == null && b.preferredScale == null ? null
                                : "(" + first + " ? " + a.outputScale() + " : " + b.outputScale() + ")");
            }
            return null;
        }
        if (!(expr instanceof IOperationExpression operation)) return null;
        if (operation.getLeft() == null) {
            if (!"-".equals(operation.getOperation().getOperator())) return null;
            var value = wideAmountTerm(out, operation.getRight(), scope);
            if (value == null) return null;
            return new WideTerm(wideLocal(out, "HostedPushNumbers.negateHighChecked(" + value.high + ", " + value.low + ")"),
                    wideLocal(out, "-" + value.low), value.scale, value.preferredScale);
        }
        var left = wideAmountTerm(out, operation.getLeft(), scope);
        var right = wideAmountTerm(out, operation.getRight(), scope);
        if (left == null || right == null) return null;
        return switch (operation.getOperation().getOperator()) {
            case "+", "-" -> combineWide(out, left, right, "+".equals(operation.getOperation().getOperator()));
            case "*" -> wideProduct(out, left, right);
            default -> null;
        };
    }

    private WideTerm combineWide(StringBuilder out, WideTerm left, WideTerm right, boolean add) {
        int common = Math.max(left.scale, right.scale);
        left = rescaleWide(out, left, common);
        right = rescaleWide(out, right, common);
        String low = wideLocal(out, left.low + (add ? " + " : " - ") + right.low);
        String high = wideLocal(out, "HostedPushNumbers." + (add ? "addHigh" : "subtractHigh")
                + "(" + left.high + ", " + left.low + ", " + right.high + ", " + (add ? low : right.low) + ")");
        String a = left.outputScale(), b = right.outputScale();
        if (a.matches("[0-9]+") && b.matches("[0-9]+")) {
            int preferred = Math.max(Integer.parseInt(a), Integer.parseInt(b));
            return new WideTerm(high, low, common, preferred == common ? null : Integer.toString(preferred));
        }
        // The sum's words already have unique names. Evaluate each display scale once, even in nested sums.
        String x = "$scaleLeft" + temporary, y = "$scaleRight" + temporary;
        out.append("int ").append(x).append(" = ").append(a).append(";\n")
                .append("int ").append(y).append(" = ").append(b).append(";\n");
        return new WideTerm(high, low, common, "(" + x + " >= " + y + " ? " + x + " : " + y + ")");
    }

    private WideTerm wideProduct(StringBuilder out, WideTerm left, WideTerm right) {
        return new WideTerm(wideLocal(out, "HostedPushNumbers.productHigh(" + left.high + ", " + left.low
                + ", " + right.high + ", " + right.low + ")"), wideLocal(out, left.low + " * " + right.low),
                left.scale + right.scale, left.preferredScale == null && right.preferredScale == null
                        ? null : "Math.addExact(" + left.outputScale() + ", " + right.outputScale() + ")");
    }

    private WideTerm rescaleWide(StringBuilder out, WideTerm value, int scale) {
        String preferredScale = value.outputScale();
        if (value.scale == scale) return value;
        while (value.scale != scale) {
            int shift = Math.clamp(scale - value.scale, -18, 18);
            String factor = "1" + "0".repeat(Math.abs(shift)) + "L";
            if (shift > 0) value = wideProduct(out, value, new WideTerm("0L", factor, shift));
            else {
                String high = wideLocal(out, "HostedPushNumbers.divideWideHigh(" + value.high + ", " + value.low
                        + ", " + factor + ")");
                String low = wideLocal(out, "HostedPushNumbers.divideWideLowExact(" + value.high + ", " + value.low
                        + ", " + factor + ")");
                value = new WideTerm(high, low, value.scale + shift);
            }
        }
        return new WideTerm(value.high, value.low, scale, preferredScale);
    }

    private Integer exactWordScale(IExpression value, LinkedHashMap<String, SppLocalVar> scope) {
        if (value instanceof ConditionalExpression choice) {
            Integer yes = exactWordScale(choice.getWhenTrue(), scope);
            Integer no = exactWordScale(choice.getWhenFalse(), scope);
            return java.util.Objects.equals(yes, no) ? yes : null;
        }
        if (value instanceof CalculationFunction || value instanceof IOperationExpression) return null;
        String literal = switch (value) {
            case Literal number when numericExpression(number) -> number.getValue();
            case CalculationReference reference when reference.field instanceof SppConstant constant
                    && numeric(constant.getType()) -> constant.getLiteral();
            default -> null;
        };
        if (literal == null) return unitsScale(value, scope);
        int scale = new java.math.BigDecimal(NumericJavaRenderer.normalizeLiteral(literal)).scale();
        return scale >= 0 && scale <= 38 ? scale : null;
    }

    private Integer unitsScale(IExpression expr, LinkedHashMap<String, SppLocalVar> scope) {
        if (lengthExpression(expr)) return 0;
        if (expr instanceof Reference reference && numericExpression(reference)
                && !(reference instanceof CalculationReference resolved
                && (resolved.field instanceof SppConstant || resolved.collectionMember != null))) {
            var address = address(reference, scope);
            var field = address.field == null ? scope.get(address.owner) : address.field;
            if (compact(field)) return scale(field);
        }
        if (expr instanceof ConditionalExpression choice) {
            var first = unitsScale(choice.getWhenTrue(), scope);
            var second = unitsScale(choice.getWhenFalse(), scope);
            return first == null || second == null ? null : Math.max(first, second);
        }
        if (expr instanceof IOperationExpression operation && operation.getLeft() == null
                && List.of("(", "+", "-").contains(operation.getOperation().getOperator())) {
            return unitsScale(operation.getRight(), scope);
        }
        if (expr instanceof CalculationFunction function && List.of("abs", "min", "max").contains(hostedName(function))) {
            Integer scale = unitsScale(function.getArguments().getFirst(), scope);
            if (function.getArguments().size() == 1) return scale;
            Integer other = unitsScale(function.getArguments().get(1), scope);
            return scale == null || other == null ? null : Math.max(scale, other);
        }
        return null;
    }

    private static boolean lengthExpression(IExpression value) {
        return value instanceof CalculationReference reference && "length".equals(reference.collectionMember)
                || value instanceof ArrayExpression array && "length".equals(array.member);
    }

    private record Word(String code, int digits) { }

    private Integer wordScaleValue;
    private boolean wordScaleKnown;

    /**
     * The one scale of the APP's 64-bit fields, or null. With it, a calculation whose every operand is a 64-bit
     * field, a compact field, a word local or a literal runs in checked longs: undeclared locals hold this scale, and
     * any intermediate that leaves the long range or needs more places is DECIMAL_OVERFLOW, never a silent wrap.
     */
    private Integer wordScale() {
        if (!wordScaleKnown) {
            wordScaleKnown = true;
            var scales = domain.getRuleBlock().getFieldStorage().values().stream().map(DecimalRepresentation::scale)
                    .distinct().toList();
            wordScaleValue = decimalDefault != null && scales.size() == 1 ? scales.getFirst() : null;
        }
        return wordScaleValue;
    }

    private record WordOperand(String code, int scale) { }

    private WordOperand wordOperand(IExpression expr, LinkedHashMap<String, SppLocalVar> scope) {
        expr = unwrap(expr);
        if (!(expr instanceof Reference reference) || lengthExpression(expr)
                || expr instanceof CalculationReference resolved
                && (resolved.field instanceof SppConstant || resolved.collectionMember != null)) return null;
        var address = address(reference, scope);
        if (address.field == null) {
            var local = scope.get(address.owner);
            var format = local == null ? null : fixedLocals.get(local);
            if (format == null || format.wide()) return null;
            return new WordOperand("HostedPushNumbers.requiredWord(" + address.owner + ")", format.scale());
        }
        var field = address.field;
        if (field.getArrayDimension() != 0 || !decimal(field.getType()) || !compact(field)) return null;
        String value = address.owner + "." + member(field);
        return new WordOperand(defaultsToZero(field) ? "HostedPushNumbers.zeroWord(" + value + ")"
                : "HostedPushNumbers.requiredWord(" + value + ")", scale(field));
    }

    /** A bare 64-bit reference at exactly this scale, unchecked for null (the caller rejects ABSENT), or null. */
    private String rawWord(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, int scale) {
        if (wordScale() == null) return null;
        var operand = wordOperand(expr, scope);
        if (operand == null || operand.scale() != scale) return null;
        String code = operand.code(), required = "HostedPushNumbers.requiredWord(";
        return code.startsWith(required) ? code.substring(required.length(), code.length() - 1) : code;
    }

    /** A value as written: a bare reference keeps null (ABSENT), as the 128-bit path; anything else checked. */
    private String wordValue(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, int scale) {
        if (unwrap(expr) instanceof ConditionalExpression choice) {
            String first = wordValue(choice.getWhenTrue(), scope, scale);
            String second = first == null ? null : wordValue(choice.getWhenFalse(), scope, scale);
            return second == null ? null : "(" + expression(choice.getCondition(), scope) + " ? " + first + " : " + second + ")";
        }
        return unwrap(expr) instanceof Reference && wordLiteral(unwrap(expr)) == null ? rawWord(expr, scope, scale)
                : checkedWord(expr, scope, scale);
    }

    private java.math.BigDecimal wordLiteral(IExpression expr) {
        String text = switch (expr) {
            case Literal literal when numericExpression(literal) -> literal.getValue();
            case CalculationReference reference when reference.field instanceof SppConstant constant
                    && numeric(constant.getType()) -> constant.getLiteral();
            default -> null;
        };
        if (text == null) return null;
        try {
            return new java.math.BigDecimal(NumericJavaRenderer.normalizeLiteral(text));
        } catch (NumberFormatException notNumeric) {
            return null;
        }
    }

    /** The scale an operand is read at: its own (field, local, literal), else the word scale. */
    private int operandScale(IExpression expr, LinkedHashMap<String, SppLocalVar> scope) {
        expr = unwrap(expr);
        var literal = wordLiteral(expr);
        if (literal != null) return Math.max(0, Math.min(wordScale(), literal.stripTrailingZeros().scale()));
        if (expr instanceof ConditionalExpression choice)
            return Math.max(operandScale(choice.getWhenTrue(), scope), operandScale(choice.getWhenFalse(), scope));
        var operand = wordOperand(expr, scope);
        return operand != null ? operand.scale() : wordScale();
    }

    /** Rounding places: a literal stays a literal (no Int128 materialized), anything else as the 128-bit path. */
    private String wordPlaces(List<IExpression> args, LinkedHashMap<String, SppLocalVar> scope) {
        if (args.size() == 1) return "0";
        var literal = wordLiteral(unwrap(args.get(1)));
        if (literal != null) {
            try {
                return Integer.toString(literal.intValueExact());
            } catch (ArithmeticException notInt) {
                return exactInt(args.get(1), scope);
            }
        }
        return exactInt(args.get(1), scope);
    }

    /** The expression as a checked long at the given scale, or null when an operand is not a 64-bit value. */
    private String checkedWord(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, int scale) {
        if (wordScale() == null) return null;
        expr = unwrap(expr);
        var literal = wordLiteral(expr);
        if (literal != null) {
            try {
                return literal.movePointRight(scale).longValueExact() + "L";
            } catch (ArithmeticException inexact) {
                return null;
            }
        }
        if (expr instanceof Reference) {
            var operand = wordOperand(expr, scope);
            if (operand == null || operand.scale() > scale) return null;
            return operand.scale() == scale ? operand.code()
                    : "com.servpp.hosted.spi.HostedPushWords.up(" + operand.code() + ", " + (scale - operand.scale()) + ")";
        }
        if (expr instanceof ConditionalExpression choice) {
            String first = checkedWord(choice.getWhenTrue(), scope, scale);
            String second = first == null ? null : checkedWord(choice.getWhenFalse(), scope, scale);
            return second == null ? null : "(" + expression(choice.getCondition(), scope) + " ? " + first + " : " + second + ")";
        }
        if (expr instanceof CalculationFunction function) return checkedFunction(function, scope, scale);
        if (expr instanceof IOperationExpression operation
                && !(operation instanceof OperationExpression change && change.collectionDimension != 0)) {
            String operator = operation.getOperation().getOperator();
            if (operation.getLeft() == null) {
                return switch (operator) {
                    case "(", "+" -> checkedWord(operation.getRight(), scope, scale);
                    case "-" -> {
                        String value = checkedWord(operation.getRight(), scope, scale);
                        yield value == null ? null : "com.servpp.hosted.spi.HostedPushWords.negate(" + value + ")";
                    }
                    default -> null;
                };
            }
            if ("+".equals(operator) || "-".equals(operator)) {
                String left = checkedWord(operation.getLeft(), scope, scale);
                String right = left == null ? null : checkedWord(operation.getRight(), scope, scale);
                return right == null ? null
                        : "com.servpp.hosted.spi.HostedPushWords." + ("+".equals(operator) ? "add(" : "subtract(") + left + ", " + right + ")";
            }
            if ("*".equals(operator)) {
                int leftScale = operandScale(operation.getLeft(), scope), rightScale = operandScale(operation.getRight(), scope);
                String left = checkedWord(operation.getLeft(), scope, leftScale);
                String right = left == null ? null : checkedWord(operation.getRight(), scope, rightScale);
                return right == null ? null : "com.servpp.hosted.spi.HostedPushWords.product(" + left + ", " + leftScale + ", " + right + ", " + rightScale
                        + ", " + scale + ", RoundingMode.UNNECESSARY)";
            }
        }
        return null;
    }

    private String checkedFunction(CalculationFunction function, LinkedHashMap<String, SppLocalVar> scope, int scale) {
        var args = function.getArguments();
        String name = hostedName(function);
        if ("abs".equals(name) && args.size() == 1) {
            String value = checkedWord(args.getFirst(), scope, scale);
            return value == null ? null : "com.servpp.hosted.spi.HostedPushWords.abs(" + value + ")";
        }
        if (("min".equals(name) || "max".equals(name)) && args.size() == 2) {
            String left = checkedWord(args.getFirst(), scope, scale);
            String right = left == null ? null : checkedWord(args.get(1), scope, scale);
            return right == null ? null : "HostedPushNumbers." + name + "Word(" + left + ", " + right + ")";
        }
        String mode = switch (name) {
            case "roundDown" -> "DOWN";
            case "roundUp" -> "UP";
            case "roundHalfUp" -> "HALF_UP";
            case "roundHalfEven" -> "HALF_EVEN";
            case "floor" -> "FLOOR";
            case "ceil" -> "CEILING";
            default -> null;
        };
        if (mode == null || args.isEmpty() || args.size() > 2) return null;
        var source = unwrap(args.getFirst());
        String places;
        if (source instanceof IOperationExpression op && op.getLeft() != null
                && List.of("*", "/").contains(op.getOperation().getOperator())) {
            int leftScale = operandScale(op.getLeft(), scope), rightScale = operandScale(op.getRight(), scope);
            String left = checkedWord(op.getLeft(), scope, leftScale);
            String right = left == null ? null : checkedWord(op.getRight(), scope, rightScale);
            if (right == null) return null;
            places = wordPlaces(args, scope);
            return "com.servpp.hosted.spi.HostedPushWords." + ("*".equals(op.getOperation().getOperator()) ? "roundedProduct(" : "roundedQuotient(")
                    + left + ", " + leftScale + ", " + right + ", " + rightScale + ", " + places + ", " + scale
                    + ", RoundingMode." + mode + ")";
        }
        int valueScale = operandScale(source, scope);
        String value = checkedWord(source, scope, valueScale);
        if (value == null) return null;
        places = wordPlaces(args, scope);
        return "com.servpp.hosted.spi.HostedPushWords.round(" + value + ", " + valueScale + ", " + places + ", " + scale + ", RoundingMode." + mode + ")";
    }

    /** An assignment (plain or compound) as a checked long at the target's scale, or null. */
    private String checkedAssignment(IExpression target, IExpression right, String compound,
                                     LinkedHashMap<String, SppLocalVar> scope, int scale) {
        if (wordScale() == null) return null;
        if (compound == null) return wordValue(right, scope, scale);
        if (!"+".equals(compound) && !"-".equals(compound)) return null;
        String left = checkedWord(target, scope, scale);
        String value = left == null ? null : checkedWord(right, scope, scale);
        return value == null ? null : "com.servpp.hosted.spi.HostedPushWords." + ("+".equals(compound) ? "add(" : "subtract(") + left + ", " + value + ")";
    }

    private String units(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, int scale, boolean nullable) {
        var result = wordExpression(expr, scope, scale, nullable);
        return result == null ? null : result.code;
    }

    private Word wordExpression(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, int scale, boolean nullable) {
        if (lengthExpression(expr)) {
            if (scale > 8) return null;
            String length = collectionLength(expr, scope);
            return new Word(scale == 0 ? "(long) (" + length + ")"
                    : "(" + length + " * 1" + "0".repeat(scale) + "L)", 10 + scale);
        }
        String text = switch (expr) {
            case Literal literal when numericExpression(literal) -> literal.getValue();
            case CalculationReference reference when reference.field instanceof SppConstant constant
                    && numeric(constant.getType()) -> constant.getLiteral();
            default -> null;
        };
        if (text != null) {
            try {
                long value = new java.math.BigDecimal(NumericJavaRenderer.normalizeLiteral(text))
                        .movePointRight(scale).longValueExact();
                if (value <= -1_000_000_000_000_000_000L || value >= 1_000_000_000_000_000_000L) return null;
                return new Word(value + "L", Long.toString(Math.abs(value)).length());
            } catch (ArithmeticException oversized) {
                return null;
            }
        }
        if (expr instanceof Reference reference) {
            Integer sourceScale = unitsScale(expr, scope);
            if (sourceScale == null || sourceScale > scale) return null;
            var address = address(reference, scope);
            var field = address.field == null ? scope.get(address.owner) : address.field;
            int extra = scale - sourceScale;
            int digits = precision(field) + extra;
            if (digits > 18) return null;
            String value = address.field == null ? address.owner : address.owner + "." + member(address.field);
            if (field.isQuantum() || address.field != null && defaultsToZero(address.field))
                value = "HostedPushNumbers.zeroWord(" + value + ")";
            else if (!nullable) value = "HostedPushNumbers.requiredWord(" + value + ")";
            if (extra != 0)
                value = "HostedPushNumbers.rescaleWord(" + value + ", 1" + "0".repeat(extra) + "L)";
            return new Word(value, digits);
        }
        if (expr instanceof ConditionalExpression choice) {
            var first = wordExpression(choice.getWhenTrue(), scope, scale, nullable);
            var second = wordExpression(choice.getWhenFalse(), scope, scale, nullable);
            if (first != null && second != null)
                return new Word("(" + expression(choice.getCondition(), scope) + " ? " + first.code + " : " + second.code + ")",
                        Math.max(first.digits, second.digits));
        }
        if (expr instanceof CalculationFunction function && List.of("abs", "min", "max").contains(hostedName(function))) {
            var first = wordExpression(function.getArguments().getFirst(), scope, scale, false);
            if (first == null) return null;
            if (hostedName(function).equals("abs")) return new Word("HostedPushNumbers.absWord(" + first.code + ")", first.digits);
            var second = wordExpression(function.getArguments().get(1), scope, scale, false);
            if (second == null) return null;
            return new Word("HostedPushNumbers." + hostedName(function) + "Word(" + first.code + ", " + second.code + ")",
                    Math.max(first.digits, second.digits));
        }
        if (expr instanceof IOperationExpression operation) {
            String operator = operation.getOperation().getOperator();
            if (operation.getLeft() != null) {
                if (!List.of("+", "-", "%").contains(operator)) return null;
                var left = wordExpression(operation.getLeft(), scope, scale, false);
                var right = wordExpression(operation.getRight(), scope, scale, false);
                if (left == null || right == null) return null;
                if (left.digits > 18 || right.digits > 18) return null;
                int digits = "%".equals(operator) ? left.digits : Math.max(left.digits, right.digits) + 1;
                return new Word("(" + left.code + " " + operator + " " + right.code + ")", digits);
            }
            return switch (operation.getOperation().getOperator()) {
                case "(", "+" -> wordExpression(operation.getRight(), scope, scale, nullable);
                case "-" -> {
                    var value = wordExpression(operation.getRight(), scope, scale, false);
                    yield value == null ? null : new Word("(-" + value.code + ")", value.digits);
                }
                default -> null;
            };
        }
        return null;
    }

    private String collectionLength(IExpression expr, LinkedHashMap<String, SppLocalVar> scope) {
        if (expr instanceof ArrayExpression array) {
            String values = array.source instanceof ArrayExpression selection && selection.member == null
                    ? filter(selection, scope, false) : expression(array.source, scope);
            return values + ".size()";
        }
        var reference = (CalculationReference) expr;
        var path = new CalculationReference();
        path.setValue(reference.getValue().substring(0, reference.getValue().lastIndexOf('.')));
        path.local = reference.local;
        return reference(path, scope) + ".size()";
    }

    private int precision(SppLocalVar field) {
        var stored = stored(field);
        if (stored != null) return stored.precision();
        var specification = PushGroupProjection.arithmeticDimensions(field);
        return specification == null || !decimal(field.getType()) ? 0 : specification[0];
    }

    private int scale(SppLocalVar field) {
        var stored = stored(field);
        if (stored != null) return stored.scale();
        var specification = PushGroupProjection.arithmeticDimensions(field);
        return specification == null ? 0 : specification[1];
    }

    /**
     * The APP's 64-bit storage for this field ({@code decimal Type.field as long(P,S);}), or null. Checked
     * once per field: a decimal of at least P digits and S places, so every stored value is the exact declared value.
     */
    private DecimalRepresentation stored(SppLocalVar field) {
        if (!(field instanceof SppField member) || field.getArrayDimension() != 0 || member.getParent() == null) return null;
        var format = domain.getRuleBlock().fieldStorage(member.getParent().getName(), member.getName());
        if (format == null) return null;
        var declared = NumericBinding.dimensions(field.getDeclaredNumericSpecification());
        if (!decimal(field.getType()) || declared == null || format.precision() - format.scale() > declared[0] - declared[1]
                || format.scale() > declared[1])
            throw unsupported("64-bit storage (" + format.precision() + "," + format.scale() + ") for "
                    + member.getParent().getName() + "." + member.getName() + ": the field must be a decimal declared"
                    + " with at least as many integer digits and places");
        return format;
    }

    /** A word stored at fewer places than declared is presented at the declared scale (outputs stay byte-exact). */
    private String presented(SppLocalVar field) {
        return narrowedScale(field) ? ", " + declaredScale(field) : "";
    }

    private int declaredScale(SppLocalVar field) {
        if (stored(field) == null) return scale(field);
        return NumericBinding.dimensions(field.getDeclaredNumericSpecification())[1];
    }

    /** True when the field stores fewer places than it declares: a value that needs them is rejected, not rounded. */
    private boolean narrowedScale(SppLocalVar field) {
        var stored = stored(field);
        if (stored == null) return false;
        return stored.scale() < NumericBinding.dimensions(field.getDeclaredNumericSpecification())[1];
    }

    private boolean compact(SppLocalVar field) {
        if (stored(field) != null) return true;
        if (field.getArrayDimension() != 0 || precision(field) == 0) return false;
        var format = domain.getRuleBlock().decimalRepresentation(precision(field), scale(field));
        return format == null ? precision(field) <= 18 : !format.wide();
    }

    private boolean wide(SppField field) {
        return field.getArrayDimension() == 0 && precision(field) > 0 && precision(field) <= 38 && !compact(field);
    }

    private String limit(SppLocalVar field) {
        return precision(field) > 18 ? "Long.MAX_VALUE" : "1" + "0".repeat(precision(field)) + "L";
    }

    private String rounding(SppLocalVar field) {
        if (narrowedScale(field)) return "UNNECESSARY";
        return field.getDeclaredRoundingMode() == null ? "DOWN" : field.getDeclaredRoundingMode().name();
    }

    private String word(SppLocalVar field, String source, String rounding) {
        return "HostedPushNumbers.word(" + source + ", " + scale(field) + ", " + limit(field)
                + ", RoundingMode." + rounding + ")";
    }

    private String storageType(SppField field) {
        if (field.getArrayDimension() == 1) return "Array<" + javaType(field.getType()) + ">";
        if (compact(field)) return "long";
        return switch (field.getType().getName()) {
            case "boolean" -> "Boolean";
            case "short", "int" -> "Integer";
            case "long" -> "Long";
            default -> javaType(field.getType());
        };
    }

    private String restoreAssignment(String owner, SppField field) {
        String member = member(field);
        String converted = restoreField(field);
        return wide(field) ? owner + "set_" + plainMember(field) + "(" + converted + ");"
                : owner + member + " = " + converted + ";";
    }

    private String restoreField(SppField field) {
        if (compact(field)) return word(field, "HostedPushNumbers.decimal(value)", "UNNECESSARY");
        if (wide(field)) return "HostedPushNumbers.wideValue(value, " + dimensions(field) + ")";
        return switch (storageType(field)) {
            case "Long" -> "HostedPushNumbers.longValue(value)";
            case "Integer" -> "HostedPushNumbers.intValue(value)";
            default -> "(" + storageType(field) + ") value";
        };
    }

    private String layouts(Set<SppClass> retiring) {
        var out = new StringBuilder("""
                public boolean typedStorage() { return true; }
                public HostedPushRow newRow(String type) {
                """);
        for (var type : participants.values())
            out.append("if (").append(quote(type.getName())).append(".equals(type)) return new ")
                    .append(javaType(type)).append("();\n");
        out.append("return null; }\npublic String[] storageTypes() { return new String[] {")
                .append(participants.values().stream().map(type -> quote(type.getName())).collect(Collectors.joining(", ")))
                .append("}; }\npublic boolean acyclicStorage() { return ").append(acyclicStorage()).append("; }\n");
        boolean localRetirement = participants.values().stream()
                .allMatch(type -> localRetirementPredicate(type.getRetireCondition()));
        var bound = boundCollections();
        // the fast engine keeps its arrays as rings of its own; a bound class is served by the generic engine
        out.append("public boolean fastStorage() { return ").append(acyclicStorage() && localRetirement && bound.isEmpty()).append("; }\n");
        if (!bound.isEmpty()) {
            out.append("public String collectionBinding(String type, String field) {\n");
            bound.forEach((name, binding) -> {
                String[] path = name.split("\\.");
                out.append("if (").append(quote(path[0])).append(".equals(type) && ").append(quote(path[1]))
                        .append(".equals(field)) return ").append(quote(binding.descriptor())).append(";\n");
            });
            out.append("return null; }\n");
        }
        for (var type : participants.values()) {
            if (slotRow(type)) slotLayout(out, type, !localRetirement || retiring.contains(type));
            else layout(out, type, !localRetirement || retiring.contains(type));
        }
        if (slotType != null) out.append(staticBookMethod());
        if (bulkRingGrowth) out.append("public boolean bulkRingGrowth() { return true; }\n");
        if (entryKeyIndexCapacity != 0) {
            out.append("public int entryKeyIndexCapacity() { return ").append(entryKeyIndexCapacity).append("; }\n")
                    .append("public String entryKeyIndexField() { return ").append(quote(leanKeyField.getName())).append("; }\n");
        }
        laneAcceptNumber(out);
        String idle = domain.getRuleBlock().getHostedSettings().getOrDefault("hosted.matcher.idle", "spinThenPark");
        switch (idle) {
            case "spin" -> out.append("public boolean spinMatcherWhenIdle() { return true; }\n");
            case "spinThenPark" -> { }
            default -> throw unsupported("hosted.matcher.idle = " + idle + " (spin or spinThenPark)");
        }
        return out.toString();
    }

    /**
     * The collections of this group's participants that APP binds to an implementation class other than the hot-book
     * library classes the static book stores itself ({@code Type.field} to binding). The host builds each of them from
     * its descriptor and the array operations of the generated unit run on that class. A binding the hosted unit cannot
     * honour (the static book, or a setting that needs the fast engine) is a compile error, never a silent default.
     */
    private Map<String, com.servpp.lang.models.app.RuleBlock.CollectionBinding> boundCollections() {
        var bound = new LinkedHashMap<String, com.servpp.lang.models.app.RuleBlock.CollectionBinding>();
        for (var entry : domain.getRuleBlock().getCollectionBindings().entrySet()) {
            String owner = entry.getKey().substring(0, entry.getKey().indexOf('.'));
            if (!participants.containsKey(owner)) continue;
            if (slotType != null && SppDomain.providesHotBook(entry.getValue().implementation())) continue;
            bound.put(entry.getKey(), entry.getValue());
        }
        for (var entry : bound.entrySet()) {
            String name = entry.getKey(), implementation = entry.getValue().implementation();
            Class<?> type;
            try {
                type = Class.forName(implementation, false, collectionLoader());
            } catch (ClassNotFoundException | LinkageError absent) {
                throw collectionBinding(name, implementation, "the class is not on the compiler classpath");
            }
            if (!spp.lib.SppCollection.class.isAssignableFrom(type))
                throw collectionBinding(name, implementation, "the class does not implement spp.lib.SppCollection");
            try {
                var collection = (spp.lib.SppCollection<?>) type.getDeclaredConstructor().newInstance();
                collection.configure(entry.getValue().params());
            } catch (ReflectiveOperationException | RuntimeException failure) {
                throw collectionBinding(name, implementation, "it needs a public no-argument constructor and valid parameters ("
                        + (failure.getCause() != null ? failure.getCause() : failure).getMessage() + ")");
            }
            String why = null;
            if (slotType != null) why = "the static book stores only collections bound to a hot-book class";
            else if (typedTransfers) why = "hosted.atomic.typedTransfers = true needs the host's fast engine";
            else if (lanesFused) why = "hosted.lanes.fused = true needs the host's fast engine";
            else if (reverseRollback) why = "hosted.rollback = reverse needs the host's fast engine";
            else if (!columnFields.isEmpty()) why = "a bound row store (columnar rows) needs the host's fast engine";
            else if ("tuples".equals(domain.getRuleBlock().getHostedSettings().get("hosted.reports")))
                why = "hosted.reports = tuples needs the host's fast engine";
            if (why != null) throw collectionBinding(name, implementation, why);
        }
        return bound;
    }

    private static ClassLoader collectionLoader() {
        var loader = Thread.currentThread().getContextClassLoader();
        return loader != null ? loader : HostedPushJava.class.getClassLoader();
    }

    private static IllegalArgumentException collectionBinding(String name, String implementation, String why) {
        return new IllegalArgumentException("PUSH_COLLECTION_BINDING_UNSUPPORTED: " + name + " is bound to \"" + implementation
                + "\" but the hosted unit cannot use it: " + why + ". Unbind the collection or bind a class the hosted unit can use.");
    }

    private boolean acyclicStorage() {
        var visited = new java.util.HashSet<SppClass>();
        var visiting = new java.util.HashSet<SppClass>();
        return participants.values().stream().allMatch(type -> acyclicStorage(type, visited, visiting));
    }

    private boolean acyclicStorage(SppClass type, java.util.Set<SppClass> visited, java.util.Set<SppClass> visiting) {
        if (visiting.contains(type)) return false;
        if (!visited.add(type)) return true;
        visiting.add(type);
        boolean acyclic = type.getSppFieldList().stream().filter(field -> participant(field.getType()))
                .allMatch(field -> acyclicStorage((SppClass) field.getType(), visited, visiting));
        visiting.remove(type);
        return acyclic;
    }

    private void layout(StringBuilder out, SppClass type, boolean tracksRetirement) {
        var fields = type.getSppFieldList();
        out.append("private static final class ").append(javaType(type)).append(" extends HostedPushRow {\n");
        if (!tracksRetirement) out.append("public boolean tracksRetirement() { return false; }\n");
        if (type.getRetireCondition() != null)
            out.append("public boolean retirable() { return retirable_").append(javaName(type.getName())).append("(this); }\n");
        else if (tracksRetirement) out.append("public boolean hasLocalRetirement() { return false; }\n");
        out.append("public String storageType() { return ").append(quote(type.getName())).append("; }\n");
        out.append("private static final String[] FIELDS = {")
                .append(fields.stream().map(field -> quote(field.getName())).collect(Collectors.joining(", ")))
                .append("};\npublic String[] fieldNames() { return FIELDS; }\n");
        out.append("private static final int[] LINKS = {")
                .append(fields.stream().filter(field -> participant(field.getType())).map(field -> Integer.toString(slot(field)))
                        .collect(Collectors.joining(", ")))
                .append("};\npublic int[] storageLinks() { return LINKS; }\n");
        columnLayout(out, type);
        for (var field : fields) {
            String member = member(field);
            if (wide(field)) {
                wideLayout(out, field, member);
                continue;
            }
            if (columnFields.contains(field)) {
                out.append("private void write_").append(plainMember(field)).append("(HostedPushInvocation call, long value) { ")
                        .append("if (").append(member).append(" == value) { call.touchRow(this); return; } call.beforeWord(this, ")
                        .append(slot(field)).append(", ").append(member).append("); ").append(member).append(" = value; }\n");
                continue;
            }
            out.append("private ").append(storageType(field)).append(" ").append(member);
            if (compact(field)) out.append(" = HostedPushNumbers.ABSENT");
            out.append(";\n");
            if (compact(field))
                out.append("private void write_").append(member).append("(HostedPushInvocation call, long value) { ")
                        .append("if (").append(member).append(" == value) { call.touchRow(this); return; } call.beforeWord(this, ")
                        .append(slot(field)).append(", ").append(member).append("); ").append(member).append(" = value; }\n");
        }
        atomicWords(out, type, fields);
        var single = fields.stream().filter(this::freshSingle).findFirst().orElse(null);
        if (single != null)
            out.append(javaType(single.getType())).append(" ").append(freshMember(single)).append(";\n");
        out.append("public Object field(int slot) { switch (slot) {\n");
        if (single != null)
            out.append("case ").append(freshSlot(single)).append(": return ").append(freshMember(single)).append(";\n");
        for (var field : fields) {
            String member = member(field);
            String value = compact(field) || wide(field)
                    ? "HostedPushNumbers.decimal(" + wideArguments("this", field) + ", " + scale(field) + presented(field) + ")"
                    : member;
            out.append("case ").append(slot(field)).append(": return ").append(value).append(";\n");
        }
        out.append("default: throw new IllegalArgumentException(); } }\n");
        if (fields.stream().anyMatch(field -> compact(field) || wide(field))) {
            out.append("public int decimalWord(int slot, long[] out) { switch (slot) {\n");
            for (var field : fields) {
                String member = member(field);
                if (compact(field))
                    out.append("case ").append(slot(field)).append(": if (").append(member)
                            .append(" == HostedPushNumbers.ABSENT) return 1; out[0] = ").append(member)
                            .append(" >> 63; out[1] = ").append(member).append("; return 2;\n");
                else if (wide(field))
                    out.append("case ").append(slot(field)).append(": if (").append(member)
                            .append("_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = ").append(member)
                            .append("_hi; out[1] = ").append(member).append("_lo; return 2;\n");
            }
            out.append("default: return 0; } }\n");
        }
        out.append("@SuppressWarnings(\"unchecked\") public void restoreField(int slot, Object value) { switch (slot) {\n");
        if (single != null)
            out.append("case ").append(freshSlot(single)).append(": ").append(freshMember(single)).append(" = (")
                    .append(javaType(single.getType())).append(") value; return;\n");
        for (var field : fields)
            out.append("case ").append(slot(field)).append(": ").append(restoreAssignment("", field)).append(" return;\n");
        out.append("default: throw new IllegalArgumentException(); } }\n");
        out.append("public void restoreWord(int slot, long value) { switch (slot) {\n");
        for (var field : fields) if (compact(field))
            out.append("case ").append(slot(field)).append(": ").append(member(field)).append(" = value; return;\n");
        out.append("default: throw new IllegalArgumentException(); } }\n");
        if (fields.stream().anyMatch(field -> wide(field) || wideForm.contains(field))) {
            out.append("public void restoreWide(int slot, long high, long low) { switch (slot) {\n");
            for (var field : fields) if (wide(field))
                out.append("case ").append(slot(field)).append(": ").append(member(field)).append("_hi = high; ")
                        .append(member(field)).append("_lo = low; return;\n");
                else if (wideForm.contains(field))
                    out.append("case ").append(slot(field)).append(": ").append(restoreWordWide(member(field)));
            out.append("default: throw new IllegalArgumentException(); } }\n");
            for (boolean high : new boolean[]{true, false}) {
                String part = high ? "High" : "Low";
                out.append("public long wide").append(part).append("(int slot) { switch (slot) {\n");
                for (var field : fields) if (wide(field))
                    out.append("case ").append(slot(field)).append(": return ").append(member(field))
                            .append(high ? "_hi" : "_lo").append(";\n");
                    else if (wideForm.contains(field))
                        out.append("case ").append(slot(field)).append(": ").append(wordWide(member(field), high));
                out.append("default: throw new IllegalArgumentException(); } }\n");
            }
        }
        metadata(out, fields, "int", "precision", "0", field -> Integer.toString(precision(field)));
        metadata(out, fields, "int", "scale", "0", field -> Integer.toString(scale(field)));
        metadata(out, fields, "boolean", "quantum", "false", field -> Boolean.toString(field.isQuantum()));
        metadata(out, fields, "int", "arrayOrderSlot", "-1", field -> field.getArrayOrderKey() == null ? "-1"
                : Integer.toString(slot(field((SppClass) field.getType(), field.getArrayOrderKey()))));
        out.append("}\n");
    }

    /**
     * A scaled-word quantum field in wide form (an atomic move reaches it): ABSENT is ABSENT_HIGH, a value is its sign
     * extension. No VarHandle and no {@code _hi/_lo} member, so HostedPushAtomic takes the row-guarded path for it.
     * The restore refuses a pair that is not one word, or is the null marker, with DECIMAL_OVERFLOW (narrowWord; the
     * fold and an exact inverse are not checked against 18 digits).
     */
    private static String restoreWordWide(String member) {
        return member + " = HostedPushNumbers.narrowWord(high, low, Long.MAX_VALUE); return;\n";
    }

    private static String wordWide(String member, boolean high) {
        String value = "{ long v = " + member + "; return v == HostedPushNumbers.ABSENT ? ";
        return value + (high ? "HostedPushNumbers.ABSENT_HIGH : v >> 63; }\n" : "0 : v; }\n");
    }

    /** CAS access to the APP's 64-bit quantum fields through constant VarHandles; none otherwise. */
    private void atomicWords(StringBuilder out, SppClass type, List<SppField> fields) {
        var words = fields.stream().filter(field -> field.isQuantum() && stored(field) != null).toList();
        if (words.isEmpty()) return;
        String row = javaType(type);
        for (var field : words) if (!columnFields.contains(field))
            out.append("private static final com.servpp.hosted.spi.HostedPushWords.Word W_").append(plainMember(field))
                    .append(" = com.servpp.hosted.spi.HostedPushWords.word(new ").append(row).append("(), \"").append(member(field)).append("\");\n");
        out.append("public boolean atomicWord(int slot) { switch (slot) {\n");
        for (var field : words) out.append("case ").append(slot(field)).append(": return true;\n");
        out.append("default: return false; } }\n");
        out.append("public long wordVolatile(int slot) { switch (slot) {\n");
        for (var field : words)
            out.append("case ").append(slot(field)).append(": return ").append(wordAccess(field, "this")).append(".get(")
                    .append(wordIndex(field, "this")).append(");\n");
        out.append("default: throw new IllegalArgumentException(); } }\n");
        out.append("public boolean casWord(int slot, long expect, long update) { switch (slot) {\n");
        for (var field : words)
            out.append("case ").append(slot(field)).append(": return ").append(wordAccess(field, "this")).append(".cas(")
                    .append(wordIndex(field, "this")).append(", expect, update);\n");
        out.append("default: throw new IllegalArgumentException(); } }\n");
        typedWords(out, type, words);
    }

    private void wideLayout(StringBuilder out, SppField field, String member) {
        out.append("private long ").append(member).append("_hi = HostedPushNumbers.ABSENT_HIGH, ")
                .append(member).append("_lo;\n");
        out.append("private void set_").append(member).append("(PushDecimal.Int128 value) { ")
                .append(member).append("_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); ")
                .append(member).append("_lo = value == null ? 0 : value.low(); }\n");
        out.append("private void write_").append(member).append("(HostedPushInvocation call, long high, long low) { ")
                .append("if (").append(member).append("_hi == high && ").append(member)
                .append("_lo == low) { call.touchRow(this); return; } ")
                .append("call.beforeWide(this, ").append(slot(field)).append(", ").append(member)
                .append("_hi, ").append(member).append("_lo); ")
                .append(member).append("_hi = high; ").append(member).append("_lo = low; }\n");
        out.append("private void write_").append(member).append("(HostedPushInvocation call, PushDecimal.Int128 value) { ")
                .append("write_").append(member).append("(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), ")
                .append("value == null ? 0 : value.low()); }\n");
    }

    private static void metadata(StringBuilder out, List<SppField> fields, String type, String name,
                                 String defaultValue, java.util.function.Function<SppField, String> read) {
        out.append("public ").append(type).append(" ").append(name).append("(int slot) { switch (slot) {\n");
        for (var field : fields) {
            String value = read.apply(field);
            if (!value.equals(defaultValue))
                out.append("case ").append(slot(field)).append(": return ").append(value).append(";\n");
        }
        out.append("default: return ").append(defaultValue).append("; } }\n");
    }

    private String convert(SppLocalVar field, String value) {
        if (!numeric(field.getType())) return value;
        String source = "HostedPushNumbers.decimal(" + value + ")";
        if (decimal(field.getType())) {
            if (PushGroupProjection.arithmeticDimensions(field) == null) return source;
            String mode = field.getDeclaredRoundingMode() == null ? "DOWN" : field.getDeclaredRoundingMode().name();
            return "HostedPushNumbers.store(" + source + ", " + dimensions(field) + ", RoundingMode." + mode + ")";
        }
        if (field instanceof SppField fact && fact.isNullableNumeric() && integer(fact) && !"short".equals(fact.getType().getName()))
            return "HostedPushNumbers." + fact.getType().getName() + "Value(" + value + ")";
        String method = switch (field.getType().getName()) {
            case "int" -> "intValueExact";
            case "long" -> "longValueExact";
            case "short" -> "shortValueExact";
            default -> throw unsupported("numeric type " + field.getType().getName());
        };
        return "BigDecimal.valueOf(" + source + "." + method + "())";
    }

    private String dimensions(SppLocalVar field) {
        int[] dimensions = PushGroupProjection.arithmeticDimensions(field);
        if (dimensions == null) throw unsupported("decimal dimensions for " + field.getName());
        return dimensions[0] + ", " + dimensions[1];
    }

    private String literal(Literal literal) {
        String value = literal.getValue();
        if (List.of("null", "true", "false").contains(value) || value.startsWith("\"")) return value;
        return number(value);
    }

    private String number(String value) {
        String normalized = NumericJavaRenderer.normalizeLiteral(value);
        return numbers.computeIfAbsent(normalized, ignored -> "$decimal" + numbers.size());
    }

    private String javaType(SppCompilationUnit type) {
        if (participant(type)) {
            collect((SppClass) type);
            return "Row_" + javaName(type.getName());
        }
        if (numeric(type)) return "BigDecimal";
        if (type instanceof SppEnum) return "String";
        return switch (type.getName()) {
            case "String", "char" -> "String";
            case "boolean" -> "boolean";
            default -> throw unsupported("type " + type.getName());
        };
    }

    private static boolean participant(SppCompilationUnit type) {
        return type instanceof SppClass && type.getType() != null;
    }
    private static boolean numeric(SppCompilationUnit type) { return type != null && NumericBinding.isNumeric(type.getName()); }
    private static boolean numericExpression(IExpression expression) {
        if (numeric(expression.getReturnType())) return true;
        return switch (expression) {
            case Literal literal -> !List.of("null", "true", "false").contains(literal.getValue())
                    && !literal.getValue().startsWith("\"") && !literal.getValue().startsWith("'");
            case CalculationFunction call -> !call.useQualifiedReference || numericExpression(call.substitute());
            case ConditionalExpression choice -> numericExpression(choice.getWhenTrue()) && numericExpression(choice.getWhenFalse());
            case IOperationExpression operation -> List.of("+", "-", "*", "/", "%", "^", "(")
                    .contains(operation.getOperation().getOperator())
                    && (!(operation instanceof OperationExpression array) || array.collectionDimension == 0)
                    && (operation.getLeft() == null || numericExpression(operation.getLeft()))
                    && numericExpression(operation.getRight());
            default -> false;
        };
    }
    private static boolean integerLocal(SppLocalVar local) {
        return local.getArrayDimension() == 0 && List.of("short", "int", "long").contains(local.getType().getName());
    }

    private static boolean decimal(SppCompilationUnit type) {
        return List.of("BigDecimal", "java.math.BigDecimal", "decimal").contains(type.getName());
    }
    private static String javaName(String name) { return name.replaceAll("[^a-zA-Z0-9_$]", "_"); }
    private static String variable(String name, boolean local) { return (local ? "local_" : "parameter_") + javaName(name); }
    private static String bindingVariable(String path) { return "parameter_" + javaName(path); }
    /** Input paths of every service of the group (the compiler projection), for the lane accept number. */
    private final java.util.Set<String> inputPaths = new java.util.TreeSet<>();

    /**
     * The entry-order key of the book items is the {@code ordered by} key of the item array that sits inside the
     * ordered level array (OPEX {@code BookQueue.items ordered by acceptNo}). The lane host sorts a round by it; the
     * request input of the same name carries its value. Emitted as the unit method laneAcceptNumber(), only when the
     * item array and a single such input are unambiguous; nothing is declared otherwise.
     */
    private void laneAcceptNumber(StringBuilder out) {
        String key = entryKeyValue();
        if (key == null) return;
        var paths = inputPaths.stream().filter(path -> path.endsWith("." + key)).toList();
        if (paths.size() == 1)
            out.append("public String laneAcceptNumber() { return ").append(quote(paths.get(0))).append("; }\n");
    }

    private String entryKeyValue() {
        if (slotItems != null) return slotItems.getArrayOrderKey();
        var levels = new java.util.HashSet<SppClass>();
        for (var unit : domain.getMapsOfClass().values())
            if (unit instanceof SppClass owner)
                for (var field : owner.getSppFieldList())
                    if (field.getArrayDimension() == 1 && field.getArrayOrderKey() != null && field.getType() instanceof SppClass element)
                        levels.add(element);
        var keys = new java.util.TreeSet<String>();
        for (var level : levels)
            for (var field : level.getSppFieldList())
                if (field.getArrayDimension() == 1 && field.getArrayOrderKey() != null && field.getType() instanceof SppClass)
                    keys.add(field.getArrayOrderKey());
        return keys.size() == 1 ? keys.first() : null;
    }

    static String quote(String value) { return EnumValue.javaLiteral(value); }
    /**
     * A filter that reads a path (items[tag.code == x]) and a DateTime fact have no hosted or push wire form yet: a
     * member that uses either is refused here instead of falling back. A member, a scheduled step or a calculation they call
     * (transitively) that computes with a DateTime local or literal is refused too. A DateTime field of a member
     * participant is refused even when the service never reads it, because the participant's facts cross the push wire as a whole.
     */
    private static void refuseLanguageGaps(String group, SppService service, PushSchedulePlan plan) {
        var reached = new java.util.LinkedHashSet<SppService>();
        var open = new java.util.ArrayDeque<SppService>();
        open.add(service);
        for (var step : plan.steps()) open.add(step.service());
        while (!open.isEmpty()) {
            var next = open.poll();
            if (reached.add(next)) open.addAll(next.calledCalculations);
        }
        var paths = new java.util.LinkedHashSet<String>();
        for (var reachedService : reached) paths.addAll(reachedService.filterPaths);
        if (!paths.isEmpty())
            throw unsupported("push group " + group + " member " + service.getFuncName() + " reads "
                    + String.join(", ", paths) + " inside a filter [...]; a path in a filter has no hosted form."
                    + " Keep the member out of the push group, or filter on a field of the element itself.");
        for (var reachedService : reached)
            if (reachedService.usesInstants)
                throw unsupported("push group " + group + " member " + service.getFuncName() + " computes with a DateTime"
                        + (reachedService == service ? "" : " in " + reachedService.getFuncName())
                        + "; a DateTime has no push wire form yet. Keep the member out of the push group.");
        var seen = new java.util.HashSet<SppClass>();
        var pending = new java.util.ArrayDeque<SppClass>();
        for (var parameter : service.getServiceBody().getSppLocalVarList())
            if (parameter.getType() instanceof SppClass type && type.getType() != null) pending.add(type);
        while (!pending.isEmpty()) {
            var type = pending.poll();
            if (!seen.add(type)) continue;
            for (var field : type.getSppFieldList()) {
                if (field.getType() != null && "DateTime".equals(field.getType().getName()))
                    throw unsupported("push group " + group + " member " + service.getFuncName() + " has the DateTime fact "
                            + type.getName() + "." + field.getName() + "; a DateTime has no push wire form yet."
                            + " Keep the member out of the push group.");
                if (field.getType() instanceof SppClass nested && nested.getType() != null && !(nested instanceof SppService))
                    pending.add(nested);
            }
        }
    }

    private static final String KEEP_OUT = "; keep the member out of the push group or ";

    /**
     * Why an array parameter cannot cross the push wire as an array of per-call values, or null when it can: one
     * dimension; the element is a role or contract without a primary key and without quantum fields; every field a
     * plain wire value (boolean, short, int, long, decimal, String, enum).
     */
    private String valueArrayGap(SppLocalVar parameter) {
        String name = parameter.getName();
        if (parameter.getArrayDimension() > 1)
            return "parameter " + name + " is a " + parameter.getArrayDimension() + "-dimensional array; only a one-dimensional"
                    + " array of values crosses the push wire" + KEEP_OUT + "pass a one-dimensional array";
        if (!(parameter.getType() instanceof SppClass element) || !participant(element))
            return "parameter " + name + " is an array of " + (parameter.getType() == null ? "?" : parameter.getType().getName())
                    + "; only an array of role or contract values crosses the push wire" + KEEP_OUT
                    + "wrap the value in a role";
        if (com.servpp.lang.models.app.ServiceScheduleBindings.primaryKeys(domain).containsKey(element.getName()))
            return "parameter " + name + " is an array of " + element.getName() + ", which has a primary key; only per-call"
                    + " values (no key, not stored) cross the push wire as an array" + KEEP_OUT + "pass the keys and look the rows up";
        for (var field : element.getSppFieldList()) {
            if (field.isSyntheticRolePerformer()) continue;
            String where = "parameter " + name + ": element field " + element.getName() + "." + field.getName();
            if (field.isQuantum())
                return where + " is a quantum field; an element of a per-call array holds no positions" + KEEP_OUT
                        + "keep the quantity on a keyed participant";
            if (field.getArrayDimension() != 0)
                return where + " is an array; an element of a pushed array holds plain values only" + KEEP_OUT
                        + "flatten the nested array into its own parameter";
            var type = field.getType();
            if (type instanceof SppClass nested && participant(nested))
                return where + " is a " + nested.getName() + "; an element of a pushed array holds plain values only" + KEEP_OUT
                        + "copy the needed fields into the element";
            if (!(type instanceof SppEnum) && (type == null || !Set.of("boolean", "short", "int", "long", "String").contains(type.getName())
                    && !decimal(type)))
                return where + " has the type " + (type == null ? "?" : type.getName()) + ", which has no push wire form" + KEEP_OUT
                        + "use boolean, short, int, long, decimal, String or an enum";
        }
        return null;
    }

    /**
     * A member with an array of per-call values: the array crosses the wire whole and nothing comes back, so the member
     * (and every calculation it calls with the array or an element) must only read it, and the array must outlive no
     * step of a schedule.
     */
    private void refuseArrayGaps(SppService service, PushSchedulePlan plan) {
        var arrays = new java.util.LinkedHashSet<String>();
        for (var parameter : service.getServiceBody().getSppLocalVarList()) {
            if (parameter.getArrayDimension() == 0) continue;
            String gap = valueArrayGap(parameter);
            if (gap != null) throw unsupported(gap);
            arrays.add(parameter.getName());
        }
        if (arrays.isEmpty()) return;
        // A write is named first, also one in a scheduled step the array is handed to, then the schedule itself.
        for (var step : plan.steps()) {
            var named = new LinkedHashMap<String, String>();
            var formals = step.service().getServiceBody().getSppLocalVarList();
            for (int i = 0; i < formals.size() && i < step.arguments().size(); i++)
                if (formals.get(i).getArrayDimension() != 0 && arrays.contains(step.arguments().get(i)))
                    named.put(formals.get(i).getName(), step.arguments().get(i));
            if (named.isEmpty()) continue;
            String write = elementWrite(step.service().getDeclaredJavaStatements(), named, new LinkedHashMap<>(),
                    new java.util.HashSet<>());
            if (write != null) throw unsupported(step.service() == service ? write
                    : "the scheduled step " + step.service().getFuncName() + " " + write);
        }
        if (plan.steps().size() > 1)
            throw unsupported("parameter " + arrays.iterator().next() + " is an array of per-call values in a member with a"
                    + " schedule; the array cannot be carried across scheduled steps" + KEEP_OUT
                    + "move the scheduled steps to a member without the array");
    }

    /**
     * The first write of a per-call array (append, remove, replace) or of an element (a field of a loop variable or of
     * a local that names an element), here or in a calculation the array or an element is passed to; null when the
     * code only reads. A local or loop variable of a participant type that is set anywhere in the code from an
     * expression that reads the array or an element is taken to name an element everywhere: in every branch, before
     * and after the assignment, in every pass of a loop (conservative). Only array parameters belong in arrays.
     * A local array has its own storage, but it can hold the caller's elements, so track it in elements along with
     * scalar aliases. Collect aliases to a fixed point before checking writes.
     */
    private static String elementWrite(List<IJavaStatement> statements, Map<String, String> arrays, Map<String, String> elements,
                                       Set<String> visited) {
        if (statements == null) return null;
        while (aliases(statements, arrays, elements)) {
            // an alias may name another alias set further down: repeat until nothing is added
        }
        return writes(statements, arrays, elements, visited);
    }

    /** Adds every local that names the array or an element, in any scope or order; true when one was added. */
    private static boolean aliases(List<IJavaStatement> statements, Map<String, String> arrays, Map<String, String> elements) {
        if (statements == null) return false;
        boolean added = false;
        for (var statement : statements) {
            switch (statement) {
                case CalculationRule rule -> {
                    added |= aliases(rule.getWhenTrue(), arrays, elements);
                    added |= aliases(rule.getWhenFalse(), arrays, elements);
                }
                case CalculationControl control -> {
                    String source = (control.kind == CalculationControl.Kind.LOCAL || control.kind == CalculationControl.Kind.EACH)
                            && control.local != null ? origin(control.condition, arrays, elements) : null;
                    if (source != null && control.local.getType() instanceof SppClass type && participant(type))
                        added |= elements.putIfAbsent(control.local.getName(), source) == null;
                    added |= aliases(control.children(), arrays, elements);
                }
                case IOperationExpression operation when operation.getOperation() instanceof IAssignOperation
                        && operation.getLeft() instanceof CalculationReference local && local.filterReceiver == null
                        && local.root != null && local.root.getType() instanceof SppClass type && participant(type)
                        && !local.getValue().contains(".") -> {
                    String source = origin(operation.getRight(), arrays, elements);
                    if (source != null && !arrays.containsKey(local.getValue()))
                        added |= elements.putIfAbsent(local.getValue(), source) == null;
                }
                default -> { }
            }
        }
        return added;
    }

    private static String writes(List<IJavaStatement> statements, Map<String, String> arrays, Map<String, String> elements,
                                 Set<String> visited) {
        if (statements == null) return null;
        for (var statement : statements) {
            String found = switch (statement) {
                case CalculationRule rule -> {
                    String inTrue = writes(rule.getWhenTrue(), arrays, elements, visited);
                    yield inTrue != null ? inTrue : writes(rule.getWhenFalse(), arrays, elements, visited);
                }
                case CalculationControl control -> writes(control.children(), arrays, elements, visited);
                case CalculationServiceCall call -> {
                    if (call.callee == null) yield null;
                    var formals = call.callee.getServiceBody().getSppLocalVarList();
                    String result = null;
                    for (int i = 0; i < call.resolvedArguments.size() && i < formals.size() && result == null; i++) {
                        String source = origin(call.resolvedArguments.get(i), arrays, elements);
                        if (source == null || !visited.add(call.callee.getFuncName() + "#" + i + "#" + source)) continue;
                        var formal = formals.get(i);
                        var calleeArrays = new LinkedHashMap<String, String>();
                        var calleeElements = new LinkedHashMap<String, String>();
                        (formal.getArrayDimension() != 0 ? calleeArrays : calleeElements).put(formal.getName(), source);
                        String inner = elementWrite(call.callee.getDeclaredJavaStatements(), calleeArrays, calleeElements, visited);
                        if (inner != null) result = "passes " + call.resolvedArguments.get(i).getExpr() + " to the calculate "
                                + call.callee.getFuncName() + ", which " + inner;
                    }
                    yield result;
                }
                case IOperationExpression operation when operation.getOperation() instanceof IAssignOperation assignment -> {
                    if (!(operation.getLeft() instanceof Reference target)) {
                        String source = operation.getLeft() == null ? null : origin(operation.getLeft(), arrays, elements);
                        yield source == null ? null : writeText(operation.getLeft().getExpr(), source);
                    }
                    String[] path = target.getValue().split("\\.");
                    String receiver = target instanceof CalculationReference resolved && resolved.filterReceiver != null
                            ? null : path[0];
                    if (receiver != null && arrays.containsKey(receiver)) {
                        String op = assignment.getAssocOperation();
                        String spelled = op == null || op.isBlank() ? "=" : op + "=";
                        yield "writes the per-call array parameter " + arrays.get(receiver) + " (" + target.getValue() + " "
                                + spelled + " ...); a pushed array is read-only, nothing comes back to the caller" + KEEP_OUT
                                + "build a local array instead";
                    }
                    if (receiver != null && elements.containsKey(receiver) && path.length > 1)
                        yield writeText(target.getValue(), elements.get(receiver));
                    // An element (or the array, or a selection of it) kept anywhere but in a local escapes the check:
                    // a field of another participant or a resident collection would hold the caller's element.
                    String kept = participantValue(operation.getRight()) ? origin(operation.getRight(), arrays, elements) : null;
                    boolean local = path.length == 1 && target instanceof CalculationReference named && named.root != null;
                    yield kept == null || local ? null : "stores " + (operation.getRight() instanceof Reference value
                            ? value.getValue() : operation.getRight().getExpr()) + ", an element of the per-call"
                            + " array parameter " + kept + ", in " + target.getValue() + "; a pushed array is read-only and its"
                            + " elements stay in the call (the caller would not see later writes)" + KEEP_OUT
                            + "store the field values the member needs instead";
                }
                default -> null;
            };
            if (found != null) return found;
        }
        return null;
    }

    /** A participant value (an element, the array or a selection of it), not a scalar read from one. */
    private static boolean participantValue(IExpression value) {
        if (value == null || value instanceof ParticipantConstruction) return false; // a new value built from fields
        if (value.getReturnType() instanceof SppClass type && participant(type)) return true;
        if (value instanceof CalculationReference reference && reference.filterReceiver == null
                && !reference.getValue().contains(".")) return true;
        return value instanceof ArrayExpression array && !array.indexedField
                && (array.member == null || "first".equals(array.member) || "last".equals(array.member));
    }

    private static String writeText(String target, String array) {
        return "writes " + target + ", a field of an element of the per-call array parameter " + array
                + "; a pushed array is read-only (the caller would not see the write)" + KEEP_OUT
                + "read the field values the member needs into number, decimal, boolean or text locals and work with those";
    }

    /** The per-call array the expression reads by name (directly, through a selection or a field path), or null. */
    private static String origin(IExpression expression, Map<String, String> arrays, Map<String, String> elements) {
        return switch (expression) {
            case null -> null;
            case CalculationReference reference when reference.filterReceiver != null -> null;
            case Reference reference -> {
                String root = reference.getValue().split("\\.")[0];
                yield arrays.containsKey(root) ? arrays.get(root) : elements.get(root);
            }
            case ArrayExpression array -> first(origin(array.source, arrays, elements), origin(array.condition, arrays, elements));
            case IOperationExpression operation -> first(origin(operation.getLeft(), arrays, elements),
                    origin(operation.getRight(), arrays, elements));
            case ConditionalExpression choice -> first(origin(choice.getCondition(), arrays, elements),
                    first(origin(choice.getWhenTrue(), arrays, elements), origin(choice.getWhenFalse(), arrays, elements)));
            case CalculationFunction function -> function.getArguments().stream().map(value -> origin(value, arrays, elements))
                    .filter(java.util.Objects::nonNull).findFirst().orElse(null);
            case ParticipantConstruction construction -> construction.getElements().stream()
                    .map(value -> origin(value, arrays, elements)).filter(java.util.Objects::nonNull).findFirst().orElse(null);
            default -> null;
        };
    }

    private static String first(String one, String other) { return one != null ? one : other; }

    private static IllegalArgumentException unsupported(String feature) {
        return new IllegalArgumentException("PUSH_GROUP_CODEGEN_UNSUPPORTED: " + feature);
    }


    // ---- hosted-performance x1: typed one-pass transfers (APP hosted.atomic.typedTransfers / hosted.atomic.coalesceCredits) ----
    //
    // Off (the default), every 64-bit move on the matching thread goes through call.atomicTransfer: the host resolves
    // shared vs private per row at run time and applies each side through HostedPushAtomic (field handle looked up per
    // call, bound list scanned, credits settled one by one). On, the generator decides at compile time:
    // - matcher-private: the static book's item type (hosted.book.items element; its quantum words live in the slot
    //   rings and only the matching thread reaches an activated item) is written in place; the undo is the old word
    //   (call.beforeWord), exactly as the host's private path.
    // - shared: a row type that no service creates and that has no 128-bit quantum field (rows only ever provisioned).
    //   The row class carries static debit_/credit_ methods: the debit is one CAS through the row's constant word
    //   handle with a branch-only precision check, logged for a rollback (call.debited); the credit is deferred
    //   (call.creditWord) with its precision precheck against the current word.
    // At run time call.typedTransfers() is true only on the matching thread for a command without request-frame
    // bounds; otherwise the general path runs unchanged. Semantics are the owner's one pass: debits first, credits
    // last, a failure re-credits the applied debits. hosted.atomic.coalesceCredits sums the deferred credits of one
    // command per (row, field) and settles each once (credits are invisible until commit, so nothing observable moves).

    private static final java.util.Set<String> ATOMIC_KEYS = java.util.Set.of("hosted.atomic.typedTransfers",
            "hosted.atomic.coalesceCredits");
    private boolean typedTransfers;
    private boolean coalesceCredits;
    /** hosted-performance hot2: APP hosted.rollback = reverse (private slot moves journaled as transfers, see typedMove). */
    private boolean reverseRollback;
    /** hosted-performance hot2: APP hosted.lanes.fused = true (typed lane round parts and the host's fused record path). */
    private boolean lanesFused;

    private void atomicSettings() {
        var settings = domain.getRuleBlock().getHostedSettings();
        for (var key : settings.keySet()) {
            if (key.startsWith("hosted.atomic.") && !ATOMIC_KEYS.contains(key)) throw unsupported("APP setting " + key);
            if (key.startsWith("hosted.lanes.") && !key.equals("hosted.lanes.fused")) throw unsupported("APP setting " + key);
            if (key.startsWith("hosted.rollback.")) throw unsupported("APP setting " + key);
            if (key.startsWith("hosted.entry.") && !key.equals("hosted.entry.cells")) throw unsupported("APP setting " + key);
        }
        typedTransfers = flag(settings, "hosted.atomic.typedTransfers");
        coalesceCredits = flag(settings, "hosted.atomic.coalesceCredits");
        if (coalesceCredits && !typedTransfers)
            throw unsupported("hosted.atomic.coalesceCredits = true needs hosted.atomic.typedTransfers = true");
        String rollback = settings.getOrDefault("hosted.rollback", "journal");
        if (!rollback.equals("journal") && !rollback.equals("reverse"))
            throw unsupported("hosted.rollback = " + rollback + " (journal or reverse)");
        reverseRollback = rollback.equals("reverse");
        if (reverseRollback && !typedTransfers)
            throw unsupported("hosted.rollback = reverse needs hosted.atomic.typedTransfers = true");
        lanesFused = flag(settings, "hosted.lanes.fused");
        entryCells = entryCells(settings.getOrDefault("hosted.entry.cells", ""));
        // default on: an ineligible service simply gets no typed lane; false opts out (byte-identical old output)
        typedCalls = flag(settings, "hosted.calls.typed", true);
    }

    /** {@code hosted.entry.cells = Type.field, ...}: each name must be a Type.field pair. */
    private static java.util.Set<String> entryCells(String list) {
        var names = new java.util.LinkedHashSet<String>();
        for (String name : list.split("\\s*,\\s*")) {
            if (name.isEmpty()) continue;
            if (!name.matches("\\w+\\.\\w+")) throw unsupported("hosted.entry.cells = " + list + " (Type.field, ...)");
            names.add(name);
        }
        return java.util.Collections.unmodifiableSet(names);
    }

    private static boolean flag(Map<String, String> settings, String key) { return flag(settings, key, false); }

    private static boolean flag(Map<String, String> settings, String key, boolean fallback) {
        String value = settings.getOrDefault(key, Boolean.toString(fallback));
        if (!value.equals("true") && !value.equals("false")) throw unsupported(key + " = " + value + " (true or false)");
        return value.equals("true");
    }

    /** "P" for a matcher-private slot word, the row type for a shared 64-bit row, or null (general path). */
    private String typedSide(SppField field) {
        var type = (SppClass) field.getParent();
        if (slotRow(type)) return slotFields.get(field) != null && slotFields.get(field).kind == 'W' ? "P" : null;
        if (stored(field) == null || !sharedWordRow(type)) return null;
        return javaType(type);
    }

    private boolean sharedWordRow(SppClass type) {
        if (slotRow(type)) return false;
        for (var field : type.getSppFieldList()) if (field.isQuantum() && stored(field) == null) return false;
        return true;
    }

    /** The typed block of one word move helper (empty when the key is off or a side is not typed). */
    private String typedTransfer(SppField debit, SppField credit, String from, String to) {
        if (!typedTransfers) return "";
        String debitSide = typedSide(debit), creditSide = typedSide(credit);
        if (debitSide == null || creditSide == null) return "";
        var out = new StringBuilder("@@TYPED:").append(debitSide).append(':').append(creditSide).append("@@")
                .append("if (call.typedTransfers()) {\n");
        typedMove(out, debit, "source", from, true);
        typedMove(out, credit, "target", to, false);
        return out.append("return;\n}\n@@TYPEDEND@@").toString();
    }

    private void typedMove(StringBuilder out, SppField field, String row, String word, boolean debit) {
        var type = (SppClass) field.getParent();
        if (slotRow(type) && reverseRollback) {
            // hosted.rollback = reverse: the word moves in place, then the host keeps the move itself (the reverse
            // transfer is the undo; a null word keeps its old value; a slot appended by this command keeps nothing)
            out.append("{ long previous = ").append(word).append(";\n").append(word)
                    .append(" = com.servpp.hosted.spi.HostedPushWords.next(previous, amount, ").append(debit).append(", ")
                    .append(limit(field)).append(");\ncall.moved(").append(row).append(", ").append(slot(field))
                    .append(", previous, amount, ").append(debit).append("); }\n");
            if (debit) out.append("call.debitDone();\n");
            return;
        }
        if (slotRow(type)) {
            out.append("{ long previous = ").append(word).append(";\nlong next = com.servpp.hosted.spi.HostedPushWords.next(previous, amount, ")
                    .append(debit).append(", ").append(limit(field)).append(");\ncall.beforeWord(").append(row).append(", ")
                    .append(slot(field)).append(", previous);\n").append(word).append(" = next; }\n");
            if (debit) out.append("call.debitDone();\n");
            return;
        }
        out.append(javaType(type)).append('.').append(debit ? "debit_" : "credit_").append(plainMember(field))
                .append("(call, ").append(row).append(", amount);\n");
        if (type.getRetireCondition() != null) out.append("call.touchRow(").append(row).append(");\n");
    }

    /** Static typed debit/credit methods of a shared 64-bit row (resolved away if the type turns out to be created). */
    private void typedWords(StringBuilder out, SppClass type, List<SppField> words) {
        if (!typedTransfers || !sharedWordRow(type)) return;
        String row = javaType(type);
        out.append("@@TYPEDROW:").append(row).append("@@");
        for (var field : words) {
            String member = plainMember(field);
            boolean column = columnFields.contains(field);
            String handle = wordAccess(field, "row");
            String index = column ? "i" : "row";
            out.append("static void debit_").append(member).append("(HostedPushInvocation call, ").append(row)
                    .append(" row, long amount) {\n").append(column ? "int i = row.column$;\n" : "").append("long old, next;\ndo { old = ")
                    .append(handle).append(".get(").append(index).append("); next = com.servpp.hosted.spi.HostedPushWords.debitWord(old, amount, ")
                    .append(limit(field)).append("); } while (!").append(handle).append(".cas(").append(index).append(", old, next));\n");
            if (column) out.append("call.debitedColumn(").append(handle).append(".id(), i, amount);\n}\n");
            else out.append("call.debited(row, ").append(slot(field)).append(", amount);\n}\n");
            out.append("static void credit_").append(member).append("(HostedPushInvocation call, ").append(row)
                    .append(" row, long amount) {\n");
            if (column && !coldArrays)
                out.append("int i = row.column$;\ncall.creditColumn(").append(handle).append(".id(), i, ").append(handle)
                        .append(".get(i), amount, ").append(precision(field)).append(", ").append(coalesceCredits).append(");\n}\n");
            else if (column) {
                out.append("credit_").append(member).append("_at(call, row.column$, amount);\n}\n");
                out.append("static void credit_").append(member).append("_at(HostedPushInvocation call, int i, long amount) {\n")
                        .append("call.creditColumn(").append(handle).append(".id(), i, ").append(handle)
                        .append(".get(i), amount, ").append(precision(field)).append(", ").append(coalesceCredits).append(");\n}\n");
            }
            else
                out.append("call.creditWord(row, ").append(slot(field)).append(", W_").append(member)
                        .append(".get(row), amount, ").append(precision(field)).append(", ").append(coalesceCredits).append(");\n}\n");
        }
        // the settle of a deferred typed credit: the same constant handle, no guard (no 128-bit field on this row)
        out.append("public void settleWord(int slot, long amount, int precision) { switch (slot) {\n");
        for (var field : words) {
            String handle = wordAccess(field, "this"), index = wordIndex(field, "this");
            out.append("case ").append(slot(field)).append(": { long old, next; do { old = ").append(handle)
                    .append(".get(").append(index).append("); next = com.servpp.hosted.spi.HostedPushWords.creditWord(old, amount, ").append(limit(field))
                    .append("); } while (!").append(handle).append(".cas(").append(index).append(", old, next)); return; }\n");
        }
        out.append("default: super.settleWord(slot, amount, precision); } }\n@@TYPEDROWEND@@");
    }

    /**
     * Keeps a typed block only when each shared side is a row type no service creates (its rows are provisioned,
     * so they are shared with the entry threads); otherwise the block is dropped and the general path stays.
     */
    private String resolveTyped(String text) {
        var shared = new java.util.HashMap<String, Boolean>();
        java.util.function.Function<String, Boolean> ok = type -> type.equals("P")
                || shared.computeIfAbsent(type, t -> !text.contains("call.create(new " + t + "())"));
        var out = new StringBuilder();
        int last = 0;
        var marker = java.util.regex.Pattern.compile("@@TYPEDROW:(\\w+)@@|@@TYPED:(\\w+):(\\w+)@@");
        var m = marker.matcher(text);
        while (m.find(last)) {
            boolean row = m.group(1) != null;
            String end = row ? "@@TYPEDROWEND@@" : "@@TYPEDEND@@";
            int close = text.indexOf(end, m.end());
            boolean keep = row ? ok.apply(m.group(1)) : ok.apply(m.group(2)) && ok.apply(m.group(3));
            out.append(text, last, m.start());
            if (keep) out.append(text, m.end(), close);
            last = close + end.length();
        }
        return out.append(text.substring(last)).toString();
    }

    // A bound word lives at the row's position in its store. resolveColumns lowers member tokens
    // to reads and writes. CAS, journal and snapshot paths use the same word and position.
    private final java.util.Set<SppField> columnFields = new java.util.LinkedHashSet<>();

    private void rowColumns() {
        domain.getRuleBlock().getRowBindings().forEach((owner, binding) -> {
            var type = domainClass(owner);
            if (type == slotType) throw unsupported("Row binding for " + owner + " overlaps the static ladder slot");
            for (String name : binding.layout().columns()) columnFields.add(type.getField(name));
        });
    }

    // hosted-performance c1 + item handles: a static book item carries the column positions of its cold references to columnar
    // rows (OPEX QueueItem.pay/receive -> Position), set when the reference is written (the entry thread) and copied
    // into the market's handle table when the item becomes resident. A typed move to such a reference then reaches the
    // column through call.itemRef(item, k) (the handle in the slot word, no stable-row or Position dereference); -1
    // (no handle, not typed) takes the row path.

    private static final java.util.regex.Pattern ITEM_REF = java.util.regex.Pattern.compile("\u0002?(\\w+)\\.\u0001C(\\d+)\u0001");

    // hosted-performance k1: APP hosted.book.coldArrays = true (default false: byte-identical output). The static book item's cold
    // references to columnar rows keep their column positions in the ring-parallel cols word (set by restoreField, on
    // the entry thread for a new order), so a typed fill credits slot -> position -> column with no stable-row or
    // referenced-row dereference; the first other cold reference (OPEX orderId) is the lean key: on the lane round
    // path the host keeps no stable row per order (the key object sits in the ring's refs), and generated reads of
    // that field go through cold$<field>() (the refs entry, or the stable row once one exists).
    private boolean coldArrays;
    private SppField leanKeyField, leanPriceField, slotLevelKey;

    private void coldArrays() {
        var settings = domain.getRuleBlock().getHostedSettings();
        coldArrays = flag(settings, "hosted.book.coldArrays");
        if (!coldArrays) return;
        if (slotType == null || columnFields.isEmpty() || !typedTransfers)
            throw unsupported("layoutColdArrays needs a static ladder, bound rows"
                    + " and hosted.atomic.typedTransfers = true");
        for (var field : slotType.getSppFieldList()) {
            var slot = slotFields.get(field);
            if (slot == null || slot.kind != 'C' || field.getArrayDimension() != 0 || itemRefIndex(field) >= 0) continue;
            if (field.getType() instanceof SppClass || "String".equals(javaType(field.getType()))) { leanKeyField = field; break; }
            if (!compact(field)) break;
        }
        // the cold item price equal to the level price (the host checks it per lean template): read from the ring
        var price = slotLevelKey == null ? null : slotType.getField(slotLevelKey.getName());
        if (price != null && slotFields.get(price) != null && slotFields.get(price).kind == 'C' && compact(price) && !wide(price)
                && scale(price) == scale(slotLevelKey)) leanPriceField = price;
    }

    private int entryKeyIndexCapacity;

    private void orderIndexSettings() {
        var settings = domain.getRuleBlock().getHostedSettings();
        boolean explicit = settings.containsKey("hosted.book.orderIndex");
        String mode = settings.getOrDefault("hosted.book.orderIndex", "entry");
        if (mode.equals("matcher")) {
            if (settings.containsKey("hosted.book.orderIndexCapacity"))
                throw unsupported("hosted.book.orderIndexCapacity needs hosted.book.orderIndex = entry");
            return;
        }
        if (!mode.equals("entry")) throw unsupported("hosted.book.orderIndex = " + mode + " (matcher or entry)");
        if (leanKeyField == null || !"String".equals(javaType(leanKeyField.getType()))) {
            // default: entry where the book qualifies, the matcher index elsewhere; an explicit entry must qualify
            if (!explicit) return;
            throw unsupported("hosted.book.orderIndex = entry needs a static book with coldArrays and a String key");
        }
        String capacity = settings.getOrDefault("hosted.book.orderIndexCapacity", "1048576");
        try {
            entryKeyIndexCapacity = Integer.parseInt(capacity);
        } catch (NumberFormatException invalid) {
            throw unsupported("hosted.book.orderIndexCapacity = " + capacity);
        }
        if (entryKeyIndexCapacity < 1 || entryKeyIndexCapacity > (1 << 24))
            throw unsupported("hosted.book.orderIndexCapacity = " + capacity);
    }

    /** 0 or 1: the k of a cold reference of the book item type to a columnar row type; -1 otherwise. */
    private int itemRefIndex(SppField field) {
        if (!coldArrays || slotType == null || field.getParent() != slotType || !(field.getType() instanceof SppClass type)
                || field.getArrayDimension() != 0 || slotFields.get(field) == null || slotFields.get(field).kind != 'C') return -1;
        if (columnFields.stream().noneMatch(column -> column.getParent() == type)) return -1;
        int k = 0;
        for (var other : slotType.getSppFieldList()) {
            if (other == field) return k < 2 ? k : -1;
            if (other.getType() instanceof SppClass t && other.getArrayDimension() == 0 && slotFields.get(other) != null
                    && slotFields.get(other).kind == 'C' && columnFields.stream().anyMatch(column -> column.getParent() == t)) k++;
        }
        return -1;
    }

    /** The typed move to a column position (the target named by its position, not its row). */
    private String atTransferHelper(SppField debit, SppField credit) {
        String debitType = javaType(debit.getParent());
        String creditType = javaType(credit.getParent());
        String name = "transferAt_" + debitType + "_" + slot(debit) + "_" + creditType + "_" + slot(credit) + "_w";
        String declaration = "private static void " + name + "(HostedPushInvocation call, " + debitType + " source, int target, ";
        if (helpers.indexOf(declaration) >= 0) return name;
        var out = new StringBuilder();
        typedMove(out, debit, "source", "source." + member(debit), true);
        helpers.append("@@TYPED:").append(typedSide(debit)).append(':').append(creditType).append("@@")
                .append(declaration).append("long amount) {\n").append(out).append(creditType).append(".credit_")
                .append(plainMember(credit)).append("_at(call, target, amount);\n}\n@@TYPEDEND@@");
        return name;
    }

    /** The word handle of a 64-bit field: its column, or its row field handle. */
    private String wordAccess(SppField field, String owner) {
        return columnFields.contains(field) ? javaType((SppClass) field.getParent()) + ".C_" + plainMember(field)
                : "W_" + plainMember(field);
    }

    /** The first argument of a word handle call: the position (columns) or the row. */
    private String wordIndex(SppField field, String owner) {
        return columnFields.contains(field) ? owner + ".column$" : owner;
    }

    /** Table, columns and position of a row type with columnar fields; nothing otherwise. */
    private void columnLayout(StringBuilder out, SppClass type) {
        var columns = type.getSppFieldList().stream().filter(columnFields::contains).toList();
        if (columns.isEmpty()) return;
        var binding = domain.getRuleBlock().getRowBindings().get(type.getName());
        int capacity = binding.layout().capacity();
        String index = capacity <= 65536 ? "char" : "int";
        out.append("private static final com.servpp.hosted.spi.HostedPushColumns.Table T$ = com.servpp.hosted.spi.HostedPushColumns.table(")
                .append(quote(type.getName())).append(", ").append(quote(binding.descriptor())).append(");\n");
        for (var field : columns)
            out.append("static final com.servpp.hosted.spi.HostedPushColumns.Column C_").append(plainMember(field))
                    .append(" = T$.column(").append(quote(field.getName())).append(");\n");
        out.append("private ").append(index).append(" column$ = (").append(index).append(") T$.allocate(this);\n");
        out.append("protected void relocatedColumns(HostedPushRow original) { var from = (").append(javaType(type))
                .append(") original; column$ = (").append(index).append(") T$.allocate(this);\n");
        for (var field : columns)
            out.append("C_").append(plainMember(field)).append(".set(column$, C_").append(plainMember(field))
                    .append(".get(from.column$));\n");
        out.append("}\n");
    }

    private static final java.util.regex.Pattern COLUMN_TOKEN = java.util.regex.Pattern.compile(
            "(?:([A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*)\\.)?\u0003(\\w+)#(\\d+)\u0003");

    /** Resolves the column tokens of the generated text (see the section comment). */
    private String resolveColumns(String text) {
        var bySlot = new java.util.HashMap<String, SppField>();
        for (var field : columnFields) bySlot.put(javaType((SppClass) field.getParent()) + "#" + slot(field), field);
        var out = new StringBuilder();
        var matcher = COLUMN_TOKEN.matcher(text);
        int last = 0;
        while (matcher.find(last)) {
            String owner = matcher.group(1) == null ? "this" : matcher.group(1);
            var field = bySlot.get(matcher.group(2) + "#" + matcher.group(3));
            if (field == null) throw unsupported("row binding: unknown column token " + matcher.group(2) + "#" + matcher.group(3));
            String column = matcher.group(2) + ".C_" + plainMember(field), position = owner + ".column$";
            out.append(text, last, matcher.start());
            int end = matcher.end();
            var assignment = java.util.regex.Pattern.compile("^\\s*=(?!=)").matcher(text.substring(end, Math.min(text.length(), end + 8)));
            if (assignment.find()) {
                int from = end + assignment.end(), at = from, depth = 0;
                for (; at < text.length(); at++) {
                    char c = text.charAt(at);
                    if (c == '"') { do at++; while (text.charAt(at) != '"' || text.charAt(at - 1) == '\\'); continue; }
                    if (c == '(' || c == '[' || c == '{') depth++;
                    else if (c == ')' || c == ']' || c == '}') depth--;
                    else if (c == ';' && depth == 0) break;
                }
                String value = resolveColumns(text.substring(from, at)).trim();
                out.append(column).append(".set(").append(position).append(", ").append(value).append(")");
                last = at;                       // the ';' stays
            } else {
                out.append(column).append(".plain(").append(position).append(")");
                last = end;
            }
        }
        out.append(text.substring(last));
        String resolved = out.toString();
        if (resolved.indexOf('\u0003') >= 0) {
            int at = resolved.indexOf('\u0003');
            throw unsupported("row binding: unresolved column access near "
                    + resolved.substring(Math.max(0, at - 80), Math.min(resolved.length(), at + 20)).replace('\u0003', '#'));
        }
        return resolved;
    }

    // ---- hosted-performance item 4: static book (APP hosted.book.layout = static) ----
    //
    // The book item type (the element of hosted.book.items) keeps its hot fields in an 8-word slot of its level's
    // long[] ring (HostedPushSlots). The generator lays the fields out (quantum words first, the ring's order key at
    // w3, small enums and booleans as codes in w7, compact decimals of at most 9 digits as int halves, the rest in
    // declaration order; what does not fit, or is named in hosted.book.cold, stays on the item's stable row).
    // Every read site names a slot field by a token that the final pass resolves: a loop variable over the items
    // indexes the ring's words through locals loaded once per item (w$x, a$x); any other row reads x.w[x.at + k].

    private static final String SLOTS = "com.servpp.hosted.spi.HostedPushSlots";
    private static final java.util.Set<String> BOOK_KEYS = java.util.Set.of("hosted.book.layout", "hosted.book.items",
            "hosted.book.band", "hosted.book.tick", "hosted.book.ringCapacity", "hosted.book.cold", "hosted.book.coldArrays",
            "hosted.book.orderIndex", "hosted.book.orderIndexCapacity", "hosted.book.ringGrowth");
    private static final int KEY_WORD = 3, FLAG_WORD = 7;

    /** kind: W word, I nullable integer word, H int half, E enum code, B boolean code, C cold (stable row). */
    private record SlotField(char kind, int word, int shift, int bits, boolean high, List<String> names) { }

    private SppClass slotType;
    private SppField slotItems;
    private long[] slotGeometry;
    private boolean bulkRingGrowth;
    private final Map<SppField, SlotField> slotFields = new java.util.IdentityHashMap<>();
    private final Set<SppLocalVar> slotLoopLocals = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    private SppClass domainClass(String name) {
        for (var unit : domain.getMapsOfClass().values())
            if (unit instanceof SppClass type && type.getName().equals(name)) return type;
        throw unsupported("hosted.book: unknown type " + name);
    }

    private void staticLadder() {
        var settings = domain.getRuleBlock().getHostedSettings();
        for (var key : settings.keySet())
            if (key.startsWith("hosted.book.") && !BOOK_KEYS.contains(key)) throw unsupported("APP setting " + key);
        for (var key : settings.keySet())
            if (key.startsWith("hosted.reconcile.") && !key.equals("hosted.reconcile.fresh")) throw unsupported("APP setting " + key);
        String layout = settings.getOrDefault("hosted.book.layout", "dynamic");
        String ringGrowth = settings.getOrDefault("hosted.book.ringGrowth", "slot");
        switch (ringGrowth) {
            case "slot" -> { }
            case "bulk" -> {
                if (!layout.equals("static"))
                    throw unsupported("hosted.book.ringGrowth = bulk needs hosted.book.layout = static");
                bulkRingGrowth = true;
            }
            default -> throw unsupported("hosted.book.ringGrowth = " + ringGrowth + " (slot or bulk)");
        }
        if (layout.equals("dynamic")) return;
        if (!layout.equals("static")) throw unsupported("hosted.book.layout = " + layout + " (static or dynamic)");
        String items = settings.get("hosted.book.items");
        String band = settings.get("hosted.book.band");
        String tick = settings.get("hosted.book.tick");
        if (items == null || band == null || tick == null)
            throw unsupported("hosted.book.layout = static needs hosted.book.items, hosted.book.band and hosted.book.tick");
        String[] path = items.split("\\.");
        if (path.length != 2) throw unsupported("hosted.book.items = Type.field: " + items);
        var level = domainClass(path[0]);
        slotItems = level.getField(path[1]);
        if (slotItems == null || slotItems.getArrayDimension() != 1 || !(slotItems.getType() instanceof SppClass item)
                || slotItems.getArrayOrderKey() == null || slotItems.isArrayUnique())
            throw unsupported("hosted.book.items must name an array ordered by a key (not unique): " + items);
        slotType = item;
        // the levels: the unique arrays of the level type ordered by one decimal key
        SppField levelKey = null;
        for (var unit : domain.getMapsOfClass().values()) {
            if (!(unit instanceof SppClass owner)) continue;
            for (var field : owner.getSppFieldList()) {
                if (field.getArrayDimension() != 1 || field.getType() != level || field.getArrayOrderKey() == null
                        || !field.isArrayUnique()) continue;
                var key = level.getField(field.getArrayOrderKey());
                if (levelKey != null && key != levelKey) throw unsupported("hosted.book: levels ordered by different keys");
                levelKey = key;
            }
        }
        if (levelKey == null || !compact(levelKey)) throw unsupported("hosted.book: no unique level array keyed by a compact decimal");
        slotLevelKey = levelKey;
        int scale = scale(levelKey);
        String[] bounds = band.split(":");
        if (bounds.length != 2) throw unsupported("hosted.book.band = low : high: " + band);
        try {
            long low = new java.math.BigDecimal(bounds[0]).movePointRight(scale).longValueExact();
            long high = new java.math.BigDecimal(bounds[1]).movePointRight(scale).longValueExact();
            long step = new java.math.BigDecimal(tick).movePointRight(scale).longValueExact();
            if (step <= 0 || high <= low || (high - low) % step != 0)
                throw unsupported("hosted.book.band must span a whole number of ticks: " + band + " / " + tick);
            long ring = Long.parseLong(settings.getOrDefault("hosted.book.ringCapacity", "64"));
            if (ring < 1 || ring > (1 << 24)) throw unsupported("hosted.book.ringCapacity = " + ring);
            slotGeometry = new long[]{low, step, (high - low) / step, ring};
        } catch (ArithmeticException | NumberFormatException error) {
            throw unsupported("hosted.book geometry is not exact at the level key scale " + scale + ": " + error.getMessage());
        }
        var cold = new java.util.HashSet<String>();
        for (String name : settings.getOrDefault("hosted.book.cold", "").split(",")) {
            if (name.isBlank()) continue;
            String field = name.startsWith(item.getName() + ".") ? name.substring(item.getName().length() + 1) : name;
            if (item.getField(field) == null) throw unsupported("hosted.book.cold: no field " + name);
            cold.add(field);
        }
        layoutSlots(item, cold);
        String fresh = settings.getOrDefault("hosted.reconcile.fresh", "array");
        if (fresh.equals("single")) {
            for (var unit : domain.getMapsOfClass().values()) {
                if (!(unit instanceof SppClass owner) || owner == level) continue;
                for (var field : owner.getSppFieldList())
                    if (field.getArrayDimension() == 1 && field.getType() == item && field.getArrayOrderKey() == null) {
                        if (freshField != null) throw unsupported("hosted.reconcile.fresh = single: more than one unordered item array");
                        freshField = field;
                    }
            }
            if (freshField == null) throw unsupported("hosted.reconcile.fresh = single: no unordered array of " + item.getName());
        } else if (!fresh.equals("array")) throw unsupported("hosted.reconcile.fresh = " + fresh + " (single or array)");
    }

    /**
     * hosted.reconcile.fresh = single (APP): the unordered item array that every command fills with at most one item
     * and the scheduled reconcile empties (OPEX MarketAccount.fresh) is one hidden row reference instead of an array;
     * a second item before the clear is PUSH_FRESH_NOT_SINGLE. Snapshots show the array empty, as at every boundary.
     */
    private SppField freshField;

    private boolean freshSingle(SppField field) { return freshField != null && field == freshField; }

    private static String freshMember(SppField field) { return "single_" + javaName(field.getName()); }

    private static int freshSlot(SppField field) { return field.getParent().getSppFieldList().size(); }

    private boolean integerField(SppField field) {
        return field.getArrayDimension() == 0 && "long".equals(field.getType().getName());
    }

    private void layoutSlots(SppClass item, Set<String> cold) {
        var key = item.getField(slotItems.getArrayOrderKey());
        if (cold.contains(key.getName()) || !(integerField(key) || compact(key) && !key.isQuantum()))
            throw unsupported("hosted.book: the items order key " + key.getName() + " must be a long or a compact decimal");
        slotFields.put(key, new SlotField(integerField(key) ? 'I' : 'W', KEY_WORD, 0, 0, false, null));
        var free = new ArrayList<>(List.of(0, 1, 2, 4, 5, 6));
        int flagBits = 0;
        var fields = new ArrayList<SppField>();
        for (var field : item.getSppFieldList()) if (field.isQuantum()) fields.add(field);
        for (var field : item.getSppFieldList()) if (!field.isQuantum()) fields.add(field);
        // codes first (they share w7), so that the words left over go to the word fields
        for (var field : fields) {
            if (field == key || cold.contains(field.getName()) || field.getArrayDimension() != 0) continue;
            List<String> names = null;
            if (field.getType() instanceof com.servpp.lang.models.SppEnum values && !values.preservesUnknownWireValues())
                names = values.getItems().stream().map(com.servpp.lang.models.SppEnumItem::getWireValue).toList();
            else if (!"boolean".equals(field.getType().getName())) continue;
            int count = names == null ? 2 : names.size();
            int bits = 32 - Integer.numberOfLeadingZeros(count);   // all ones = null
            if (flagBits + bits > 32) continue;
            slotFields.put(field, new SlotField(names == null ? 'B' : 'E', FLAG_WORD, flagBits, bits, false, names));
            flagBits += bits;
        }
        if (flagBits == 0) free.add(FLAG_WORD);
        Integer halfWord = null;
        for (var field : fields) {
            if (slotFields.containsKey(field) || cold.contains(field.getName()) || field.getArrayDimension() != 0) continue;
            boolean half = compact(field) && stored(field) == null && precision(field) <= 9 && !field.isQuantum();
            if (half && halfWord != null) {
                slotFields.put(field, new SlotField('H', halfWord, 0, 0, true, null));
                halfWord = null;
                continue;
            }
            if (free.isEmpty()) continue;
            if (half) {
                halfWord = free.remove(0);
                slotFields.put(field, new SlotField('H', halfWord, 0, 0, false, null));
            } else if (compact(field)) slotFields.put(field, new SlotField('W', free.remove(0), 0, 0, false, null));
            else if (integerField(field)) slotFields.put(field, new SlotField('I', free.remove(0), 0, 0, false, null));
        }
        for (var field : item.getSppFieldList())
            slotFields.putIfAbsent(field, new SlotField('C', -1, 0, 0, false, null));
    }

    private boolean slotRow(SppClass type) { return slotType != null && type == slotType; }

    /** The member name as declared in a row class (write methods, layouts): never a slot token. */
    private static String plainMember(SppField field) { return "field_" + javaName(field.getName()); }

    private String member(SppField field) {
        if (columnFields.contains(field))
            return "\u0003" + javaType((SppClass) field.getParent()) + "#" + slot(field) + "\u0003";
        if (slotType == null || field.getParent() != slotType) return plainMember(field);
        var slot = slotFields.get(field);
        return "\u0001" + slot.kind + slot(field) + "\u0001";
    }

    /** Loop variables over the book items whose words are indexed through locals (no appends to the items inside). */
    private boolean cachesSlots(CalculationControl control) {
        return control.local.getType() == slotType && slotType != null && !mayModifyCollection(control.body, slotItems);
    }

    private static String slotCache(String name) {
        return "long[] w$" + name + " = " + name + ".w; int a$" + name + " = " + name + ".at;\n";
    }

    private static final java.util.regex.Pattern SLOT_TOKEN = java.util.regex.Pattern.compile(
            "(\u0002?[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*)\\.\u0001([WIHEBC])(\\d+)\u0001");

    /** Resolves the slot tokens of the generated text (see the section comment). */
    private String resolveSlots(String text) {
        var fieldsBySlot = slotType.getSppFieldList();
        String row = javaType(slotType);
        var out = new StringBuilder();
        var matcher = SLOT_TOKEN.matcher(text);
        int last = 0;
        while (matcher.find()) {
            String owner = matcher.group(1);
            boolean cached = owner.startsWith("\u0002");
            String name = cached ? owner.substring(1) : owner;
            var field = fieldsBySlot.get(Integer.parseInt(matcher.group(3)));
            var slot = slotFields.get(field);
            String word = slot.word < 0 ? null : cached ? "w$" + name + "[a$" + name + " + " + slot.word + "]"
                    : name + ".w[" + name + ".at + " + slot.word + "]";
            int start = matcher.start(), end = matcher.end();
            String before = text.substring(last, start);
            String after = text.substring(end, Math.min(text.length(), end + 12));
            boolean assigned = after.matches("(?s)\\s*=[^=].*");
            String value;
            switch (slot.kind) {
                case 'W' -> value = word;
                case 'C' -> value = (field == leanKeyField || field == leanPriceField && leanKeyField != null) && !assigned
                        ? name + ".cold$" + plainMember(field) + "()" : name + ".s()." + plainMember(field);
                case 'I' -> {
                    if (assigned) throw unsupported("hosted.book: direct store to integer slot field " + field.getName());
                    String call = "HostedPushNumbers.integerWord(";
                    var nullTest = java.util.regex.Pattern.compile("^\\s*([!=])=\\s*null").matcher(text.substring(end));
                    if (before.endsWith(call) && text.startsWith(")", end)) {
                        before = before.substring(0, before.length() - call.length());
                        value = SLOTS + ".integer(" + word + ")";
                        end++;
                    } else if (nullTest.find()) {
                        value = "(" + word + " " + nullTest.group(1) + "= " + SLOTS + ".ABSENT)";
                        end += nullTest.end();
                    } else value = SLOTS + ".boxed(" + word + ")";
                }
                case 'H' -> {
                    if (assigned) throw unsupported("hosted.book: direct store to half slot field " + field.getName());
                    value = SLOTS + ".half(" + word + ", " + slot.high + ")";
                }
                default -> {
                    if (assigned) throw unsupported("hosted.book: direct store to coded slot field " + field.getName());
                    var literal = java.util.regex.Pattern.compile("^, \"([^\"\\\\]*)\"\\)").matcher(text.substring(end));
                    String equals = "Objects.equals(";
                    if (slot.kind == 'E' && before.endsWith(equals) && literal.find()) {
                        // an enum test is one int compare of the code (hosted-performance ladder: no string compare per fill)
                        before = before.substring(0, before.length() - equals.length());
                        int code = slot.names.indexOf(literal.group(1));
                        value = code < 0 ? "false" : "(" + SLOTS + ".code(" + word + ", " + slot.shift + ", " + slot.bits + ") == " + code + ")";
                        end += literal.end();
                    } else value = row + ".decode_" + plainMember(field) + "(" + word + ")";
                }
            }
            out.append(before).append(value);
            last = end;
        }
        out.append(text.substring(last));
        String resolved = out.toString();
        if (resolved.indexOf('\u0001') >= 0) {
            int at = resolved.indexOf('\u0001');
            throw unsupported("hosted.book: unresolved slot field access near "
                    + resolved.substring(Math.max(0, at - 80), Math.min(resolved.length(), at + 20)).replace('\u0001', '#'));
        }
        return resolved.replace("\u0002", "");
    }

    /** The generated unit's book geometry for the host. */
    private String staticBookMethod() {
        return "public long[] staticLadder() { return new long[]{" + slotGeometry[0] + "L, " + slotGeometry[1] + "L, "
                + slotGeometry[2] + "L, " + slotGeometry[3] + "L}; }\n";
    }

    /** The slot word expression of a field inside the row class (this row). */
    private static String own(SlotField slot) { return "w[at + " + slot.word + "]"; }

    private String slotValue(SppField field, SlotField slot) {
        return switch (slot.kind) {
            case 'W' -> own(slot);
            case 'H' -> SLOTS + ".half(" + own(slot) + ", " + slot.high + ")";
            default -> throw new IllegalStateException();
        };
    }

    private void slotLayout(StringBuilder out, SppClass type, boolean tracksRetirement) {
        var fields = type.getSppFieldList();
        String row = javaType(type);
        out.append("private static final class ").append(row).append(" extends ").append(SLOTS).append(".Row {\n");
        // initial words: every field null
        var init = new StringBuilder();
        var words = new java.util.TreeMap<Integer, Long>();
        for (var field : fields) {
            var slot = slotFields.get(field);
            switch (slot.kind) {
                case 'W', 'I' -> words.put(slot.word, Long.MIN_VALUE);
                case 'H' -> words.merge(slot.word, slot.high ? (long) Integer.MIN_VALUE << 32 : Integer.MIN_VALUE & 0xffffffffL,
                        (a, b) -> a | b);
                case 'E', 'B' -> words.merge(slot.word, ((1L << slot.bits) - 1) << slot.shift, (a, b) -> a | b);
                default -> { }
            }
        }
        words.forEach((word, value) -> init.append(" w[at + ").append(word).append("] = ").append(value).append("L;"));
        if (coldArrays) init.append(" ring.cols[(int) pos & ring.mask] = -1L;");
        out.append("public ").append(row).append("() { super(false);").append(init).append(" }\n")
                .append("private ").append(row).append("(boolean cursor) { super(cursor); }\n")
                .append("protected ").append(SLOTS).append(".Row newCursor() { return new ").append(row).append("(true); }\n")
                .append("/** The stable row (cold fields, undo, identity) of this item or of the cursor's slot. */\n")
                .append(row).append(" s() { return cursor ? (").append(row).append(") stable() : this; }\n");
        if (!tracksRetirement) out.append("public boolean tracksRetirement() { return false; }\n");
        if (type.getRetireCondition() != null)
            out.append("public boolean retirable() { return retirable_").append(javaName(type.getName())).append("(this); }\n");
        else if (tracksRetirement) out.append("public boolean hasLocalRetirement() { return false; }\n");
        out.append("public String storageType() { return ").append(quote(type.getName())).append("; }\n");
        out.append("private static final String[] FIELDS = {")
                .append(fields.stream().map(field -> quote(field.getName())).collect(Collectors.joining(", ")))
                .append("};\npublic String[] fieldNames() { return FIELDS; }\n");
        // hosted-performance round loop: which fields stay on the stable row, and the word of each field (-1: cold)
        out.append("private static final int[] COLD = {")
                .append(fields.stream().filter(field -> slotFields.get(field).kind == 'C')
                        .map(field -> Integer.toString(fields.indexOf(field))).collect(Collectors.joining(", ")))
                .append("};\npublic int[] coldSlots() { return COLD; }\n")
                .append("private static final int[] WORD_OF = {")
                .append(fields.stream().map(field -> Integer.toString(slotFields.get(field).kind == 'C' ? -1 : slotFields.get(field).word))
                        .collect(Collectors.joining(", ")))
                .append("};\npublic int slotWord(int field) { return WORD_OF[field]; }\n");
        out.append("private static final int[] LINKS = {")
                .append(fields.stream().filter(field -> participant(field.getType())).map(field -> Integer.toString(slot(field)))
                        .collect(Collectors.joining(", ")))
                .append("};\npublic int[] storageLinks() { return LINKS; }\n");
        out.append("// slot layout:");
        for (var field : fields) {
            var slot = slotFields.get(field);
            out.append(' ').append(field.getName()).append('=').append(slot.kind);
            if (slot.word >= 0) out.append(slot.word);
            if (slot.kind == 'H') out.append(slot.high ? "hi" : "lo");
            if (slot.kind == 'E' || slot.kind == 'B') out.append('@').append(slot.shift).append('/').append(slot.bits);
        }
        out.append('\n');
        for (var field : fields) {
            var slot = slotFields.get(field);
            String member = plainMember(field);
            int index = slot(field);
            switch (slot.kind) {
                case 'C' -> {
                    if (wide(field)) {
                        out.append("private long ").append(member).append("_hi = HostedPushNumbers.ABSENT_HIGH, ").append(member).append("_lo;\n")
                                .append("private void set_").append(member).append("(PushDecimal.Int128 value) { ").append(member)
                                .append("_hi = value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(); ").append(member)
                                .append("_lo = value == null ? 0 : value.low(); }\n")
                                .append("private void write_").append(member).append("(HostedPushInvocation call, long high, long low) { var t = s(); ")
                                .append("if (t.").append(member).append("_hi == high && t.").append(member)
                                .append("_lo == low) { call.touchRow(t); return; } call.beforeWide(t, ").append(index).append(", t.")
                                .append(member).append("_hi, t.").append(member).append("_lo); t.").append(member).append("_hi = high; t.")
                                .append(member).append("_lo = low; }\n")
                                .append("private void write_").append(member).append("(HostedPushInvocation call, PushDecimal.Int128 value) { write_")
                                .append(member).append("(call, value == null ? HostedPushNumbers.ABSENT_HIGH : value.high(), value == null ? 0 : value.low()); }\n");
                        continue;
                    }
                    out.append(storageType(field)).append(" ").append(member);
                    if (compact(field)) out.append(" = HostedPushNumbers.ABSENT");
                    out.append(";\n");
                    if (compact(field))
                        out.append("private void write_").append(member).append("(HostedPushInvocation call, long value) { var t = s(); ")
                                .append("if (t.").append(member).append(" == value) { call.touchRow(t); return; } call.beforeWord(t, ")
                                .append(index).append(", t.").append(member).append("); t.").append(member).append(" = value; }\n");
                }
                case 'W' -> out.append("private void write_").append(member).append("(HostedPushInvocation call, long value) { ")
                        .append("long old = ").append(own(slot)).append("; if (old == value) { call.touchRow(this); return; } ")
                        .append("call.beforeWord(this, ").append(index).append(", old); ").append(own(slot)).append(" = value; }\n");
                case 'H' -> out.append("private void write_").append(member).append("(HostedPushInvocation call, long value) { ")
                        .append("long old = ").append(slotValue(field, slot)).append("; if (old == value) { call.touchRow(this); return; } ")
                        .append("long next = ").append(SLOTS).append(".withHalf(").append(own(slot)).append(", ").append(slot.high)
                        .append(", value); call.beforeWord(this, ").append(index).append(", old); ").append(own(slot)).append(" = next; }\n");
                case 'E' -> out.append("private static final String[] NAMES_").append(member).append(" = {")
                        .append(slot.names.stream().map(HostedPushJava::quote).collect(Collectors.joining(", "))).append("};\n")
                        .append("static String decode_").append(member).append("(long word) { int code = ").append(SLOTS)
                        .append(".code(word, ").append(slot.shift).append(", ").append(slot.bits).append("); return code == ")
                        .append((1 << slot.bits) - 1).append(" ? null : NAMES_").append(member).append("[code]; }\n");
                case 'B' -> out.append("static Boolean decode_").append(member).append("(long word) { int code = ").append(SLOTS)
                        .append(".code(word, ").append(slot.shift).append(", ").append(slot.bits)
                        .append("); return code == 3 ? null : code == 1; }\n");
                default -> { }
            }
        }
        // atomic word access for the 64-bit quantum fields, on the slot words
        var atomic = fields.stream().filter(field -> field.isQuantum() && stored(field) != null
                && slotFields.get(field).kind == 'W').toList();
        if (!atomic.isEmpty()) {
            out.append("public boolean atomicWord(int slot) { switch (slot) {\n");
            for (var field : atomic) out.append("case ").append(slot(field)).append(": return true;\n");
            out.append("default: return false; } }\npublic long wordVolatile(int slot) { switch (slot) {\n");
            for (var field : atomic) out.append("case ").append(slot(field)).append(": return ").append(SLOTS)
                    .append(".getVolatile(w, at + ").append(slotFields.get(field).word).append(");\n");
            out.append("default: throw new IllegalArgumentException(); } }\npublic boolean casWord(int slot, long expect, long update) { switch (slot) {\n");
            for (var field : atomic) out.append("case ").append(slot(field)).append(": return ").append(SLOTS)
                    .append(".cas(w, at + ").append(slotFields.get(field).word).append(", expect, update);\n");
            out.append("default: throw new IllegalArgumentException(); } }\n");
        }
        out.append("public Object field(int slot) { switch (slot) {\n");
        for (var field : fields) {
            var slot = slotFields.get(field);
            String value = switch (slot.kind) {
                case 'W', 'H' -> "HostedPushNumbers.decimal(" + slotValue(field, slot) + ", " + scale(field) + presented(field) + ")";
                case 'I' -> SLOTS + ".boxed(" + own(slot) + ")";
                case 'E', 'B' -> "decode_" + plainMember(field) + "(" + own(slot) + ")";
                default -> compact(field) || wide(field)
                        ? "HostedPushNumbers.decimal(" + (wide(field) ? "s()." + plainMember(field) + "_hi, s()." + plainMember(field) + "_lo"
                        : "s()." + plainMember(field)) + ", " + scale(field) + presented(field) + ")"
                        : "s()." + plainMember(field);
            };
            out.append("case ").append(slot(field)).append(": return ").append(value).append(";\n");
        }
        out.append("default: throw new IllegalArgumentException(); } }\n");
        out.append("public int decimalWord(int slot, long[] out) { switch (slot) {\n");
        for (var field : fields) {
            var slot = slotFields.get(field);
            String member = plainMember(field);
            if (slot.kind == 'W' || slot.kind == 'H' || slot.kind == 'C' && compact(field)) {
                String value = slot.kind == 'C' ? "s()." + member : slotValue(field, slot);
                out.append("case ").append(slot(field)).append(": { long v = ").append(value)
                        .append("; if (v == HostedPushNumbers.ABSENT) return 1; out[0] = v >> 63; out[1] = v; return 2; }\n");
            } else if (slot.kind == 'C' && wide(field))
                out.append("case ").append(slot(field)).append(": { var t = s(); if (t.").append(member)
                        .append("_hi == HostedPushNumbers.ABSENT_HIGH) return 1; out[0] = t.").append(member)
                        .append("_hi; out[1] = t.").append(member).append("_lo; return 2; }\n");
        }
        out.append("default: return 0; } }\n");
        if (leanKeyField != null) {
            String member = plainMember(leanKeyField), keyType = javaType(leanKeyField.getType());
            out.append("public int leanKey() { return ").append(slot(leanKeyField)).append("; }\n")
                    .append(keyType).append(" cold$").append(member).append("() { if (!cursor) return ").append(member)
                    .append("; Object o = ring.refs[(int) pos & ring.mask]; return o instanceof ").append(row)
                    .append(" t ? t.").append(member).append(" : (").append(keyType).append(") o; }\n");
        }
        if (leanKeyField != null && leanPriceField != null) {
            String member = plainMember(leanPriceField);
            out.append("long cold$").append(member).append("() { if (!cursor) return ").append(member)
                    .append("; return ring.refs[(int) pos & ring.mask] instanceof ").append(row).append(" t ? t.").append(member)
                    .append(" : ring.levelKey; }\n");
        }
        out.append("@SuppressWarnings(\"unchecked\") public void restoreField(int slot, Object value) { var t = s(); switch (slot) {\n");
        for (var field : fields) {
            var slot = slotFields.get(field);
            String member = plainMember(field);
            out.append("case ").append(slot(field)).append(": ");
            switch (slot.kind) {
                case 'W' -> out.append(own(slot)).append(" = ").append(restoreField(field)).append(";");
                case 'H' -> out.append(own(slot)).append(" = ").append(SLOTS).append(".withHalf(").append(own(slot)).append(", ")
                        .append(slot.high).append(", ").append(restoreField(field)).append(");");
                case 'I' -> out.append(own(slot)).append(" = ").append(SLOTS).append(".word(HostedPushNumbers.longValue(value));");
                case 'E' -> out.append(own(slot)).append(" = ").append(SLOTS).append(".withCode(").append(own(slot)).append(", ")
                        .append(slot.shift).append(", ").append(slot.bits).append(", value == null ? ").append((1 << slot.bits) - 1)
                        .append(" : ").append(SLOTS).append(".index(NAMES_").append(member).append(", (String) value));");
                case 'B' -> out.append(own(slot)).append(" = ").append(SLOTS).append(".withCode(").append(own(slot)).append(", ")
                        .append(slot.shift).append(", ").append(slot.bits).append(", value == null ? 3 : (Boolean) value ? 1 : 0);");
                default -> {
                    out.append(restoreAssignment("t.", field));
                    if (itemRefIndex(field) >= 0)
                        out.append(" t.colRefSet(").append(itemRefIndex(field)).append(", value == null ? -1 : ((")
                                .append(javaType(field.getType())).append(") value).column$);");
                }
            }
            out.append(" return;\n");
        }
        out.append("default: throw new IllegalArgumentException(); } }\n");
        out.append("public void restoreWord(int slot, long value) { switch (slot) {\n");
        for (var field : fields) {
            var slot = slotFields.get(field);
            if (slot.kind == 'W') out.append("case ").append(slot(field)).append(": ").append(own(slot)).append(" = value; return;\n");
            else if (slot.kind == 'H') out.append("case ").append(slot(field)).append(": ").append(own(slot)).append(" = ").append(SLOTS)
                    .append(".withHalf(").append(own(slot)).append(", ").append(slot.high).append(", value); return;\n");
            else if (slot.kind == 'C' && compact(field))
                out.append("case ").append(slot(field)).append(": s().").append(plainMember(field)).append(" = value; return;\n");
        }
        out.append("default: throw new IllegalArgumentException(); } }\n");
        var wideCold = fields.stream().filter(field -> slotFields.get(field).kind == 'C' && wide(field)).toList();
        if (!wideCold.isEmpty()) {
            out.append("public void restoreWide(int slot, long high, long low) { var t = s(); switch (slot) {\n");
            for (var field : wideCold)
                out.append("case ").append(slot(field)).append(": t.").append(plainMember(field)).append("_hi = high; t.")
                        .append(plainMember(field)).append("_lo = low; return;\n");
            out.append("default: throw new IllegalArgumentException(); } }\n");
            for (boolean high : new boolean[]{true, false}) {
                out.append("public long wide").append(high ? "High" : "Low").append("(int slot) { switch (slot) {\n");
                for (var field : wideCold)
                    out.append("case ").append(slot(field)).append(": return s().").append(plainMember(field))
                            .append(high ? "_hi" : "_lo").append(";\n");
                out.append("default: throw new IllegalArgumentException(); } }\n");
            }
        }
        metadata(out, fields, "int", "precision", "0", field -> Integer.toString(precision(field)));
        metadata(out, fields, "int", "scale", "0", field -> Integer.toString(scale(field)));
        metadata(out, fields, "boolean", "quantum", "false", field -> Boolean.toString(field.isQuantum()));
        metadata(out, fields, "int", "arrayOrderSlot", "-1", field -> field.getArrayOrderKey() == null ? "-1"
                : Integer.toString(slot(field((SppClass) field.getType(), field.getArrayOrderKey()))));
        out.append("}\n");
    }

    // ---- hi/lo lowering of fixed-point expression trees ----


    // ---- hosted-performance typed calls (APP key hosted.calls.typed, default on since the typed-calls default) ----
    private boolean typedCalls;
    private final Map<String, String> bindTexts = new LinkedHashMap<>();
    private final Map<String, String> resultTexts = new LinkedHashMap<>();
    private final Map<String, String> bookTexts = new LinkedHashMap<>();
    private static final java.util.regex.Pattern CREATE_LINE =
            java.util.regex.Pattern.compile("^(\\w+) (\\w+) = call\\.create\\(new (\\w+)\\(\\)\\);$");

    /**
     * The typed lane entry of each publishable book service: binds into rows reused by the calling thread, runs the
     * entry part on a reused book item and returns it; the bound participant rows go to the lane slot (the created
     * ones as null: the round part of the service never reads them, checked here). Services that do not fit are
     * left out, and the runtime takes their ordinary path.
     */
    private String laneMethods(List<String> serviceOrder, String methodText) {
        var dispatch = new StringBuilder();
        var indexes = new StringBuilder();
        var bodies = new StringBuilder();
        var roundDispatch = new StringBuilder();
        var resultDispatch = new StringBuilder();
        for (String name : publishableBook) {
            String plain = javaName(name);
            String bindText = bindTexts.get(name), book = bookTexts.get(name), result = resultTexts.get(name);
            int entryStart = methodText.indexOf("private static Object[] entry_" + plain + "(HostedPushInvocation call");
            int entryEnd = methodText.indexOf("private static void book_" + plain + "(", entryStart);
            if (bindText == null || book == null || result == null || entryStart < 0 || entryEnd < 0) continue;
            var lane = new StringBuilder("private static final class Lane_" + plain + " {\n");
            var bound = new StringBuilder();
            var parameters = new ArrayList<String>();
            var created = new ArrayList<String>();
            boolean fits = true;
            String[] lines = bindText.split("\n");
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i];
                if (line.startsWith("Object[] arguments = call.argumentSlots(")) break;
                var create = CREATE_LINE.matcher(line);
                if (create.matches() && create.group(1).equals(create.group(3))) {
                    lane.append("final ").append(create.group(1)).append(" ").append(create.group(2)).append(" = new ")
                            .append(create.group(1)).append("();\n");
                    bound.append(create.group(1)).append(" ").append(create.group(2)).append(" = call.create(lane.")
                            .append(create.group(2)).append(".laneReset());\n");
                    created.add(create.group(2));
                    continue;
                }
                if (line.contains("call.create(new ")) fits = false;
                bound.append(line).append("\n");
            }
            for (String line : lines) {
                var argument = java.util.regex.Pattern.compile("^arguments\\[(\\d+)\\] = (\\w+);$").matcher(line);
                if (argument.matches()) parameters.add(argument.group(2));
            }
            // the round part (book dispatch after publication, and the results) must not read a created parameter
            for (String variable : created) {
                var use = java.util.regex.Pattern.compile("\\b" + java.util.regex.Pattern.quote(variable) + "\\b");
                for (String line : (book + result).split("\n")) {
                    if (line.matches("^\\w+ " + java.util.regex.Pattern.quote(variable) + " = \\(\\w+\\) arguments\\[\\d+\\];$")) continue;
                    if (line.startsWith("if (!call.ladderPublished()) book_" + plain + "(")) continue;
                    if (use.matcher(line).find()) fits = false;
                }
            }
            String entry = methodText.substring(entryStart, entryEnd);
            int open = entry.indexOf(") {\n");
            String header = entry.substring(0, open);
            String body = entry.substring(open + 4, entry.lastIndexOf("}"));
            var carry = java.util.regex.Pattern.compile("return new Object\\[\\]\\{(\\w+)\\};\n").matcher(body);
            if (!fits || !carry.find()) continue;
            String item = carry.group(1);
            var itemCreate = java.util.regex.Pattern.compile("(?m)^(\\w+) " + item + " = call\\.create\\(new (\\w+)\\(\\)\\);$").matcher(body);
            if (!itemCreate.find() || !itemCreate.group(1).equals(itemCreate.group(2))) continue;
            // hosted-performance life2: a nullable integer input copied whole into an integer slot word of the item ('I') goes
            // through two lane longs instead of a boxed Long on the bound request row (same null check, same word)
            if (slotType != null && itemCreate.group(1).equals("Row_" + slotType.getName())) {
                var copy = java.util.regex.Pattern.compile("(?m)^call\\.writeField\\(" + item
                        + ", (\\d+), Objects\\.requireNonNull\\((\\w+)\\.field_(\\w+)\\)\\);$").matcher(body);
                var rewritten = new StringBuilder();
                while (copy.find()) {
                    int fieldSlot = Integer.parseInt(copy.group(1));
                    String row = copy.group(2), fieldName = copy.group(3), source = row + ".field_" + fieldName;
                    SlotField target = null;
                    for (var slotEntry : slotFields.entrySet())
                        if (slot(slotEntry.getKey()) == fieldSlot && slotType.getField(slotEntry.getKey().getName()) == slotEntry.getKey()) target = slotEntry.getValue();
                    var input = java.util.regex.Pattern.compile("(?m)^\\{ Object value = call\\.input\\((\\d+)\\); "
                            + java.util.regex.Pattern.quote(source) + " = HostedPushNumbers\\.longValue\\(value\\); \\}$").matcher(bound);
                    boolean single = body.split(java.util.regex.Pattern.quote(source), -1).length == 2
                            && bound.toString().split(java.util.regex.Pattern.quote(source), -1).length == 2;
                    if (target == null || target.kind() != 'I' || !created.contains(row) || !single || !input.find()) {
                        copy.appendReplacement(rewritten, java.util.regex.Matcher.quoteReplacement(copy.group()));
                        continue;
                    }
                    String lanePresent = "lane.p$" + fieldName, laneValue = "lane.l$" + fieldName;
                    lane.append("long l$").append(fieldName).append(";\nboolean p$").append(fieldName).append(";\n");
                    String bind = lanePresent + " = call.inputPresent(" + input.group(1) + "); " + laneValue + " = " + lanePresent
                            + " ? call.inputLong(" + input.group(1) + ") : 0L;";
                    String boundText = bound.toString();
                    bound.setLength(0);
                    bound.append(boundText, 0, input.start()).append(bind).append(boundText.substring(input.end()));
                    copy.appendReplacement(rewritten, java.util.regex.Matcher.quoteReplacement("if (!" + lanePresent
                            + ") throw new NullPointerException(); call.touchRow(" + item + "); " + item + ".w[" + item + ".at + "
                            + target.word() + "] = " + laneValue + ";"));
                }
                copy.appendTail(rewritten);
                body = rewritten.toString();
            }
            lane.append("final ").append(itemCreate.group(1)).append(" item = new ").append(itemCreate.group(1)).append("();\n}\n");
            body = body.substring(0, itemCreate.start()) + itemCreate.group(1) + " " + item
                    + " = call.create(lane.item.laneReset());" + body.substring(itemCreate.end());
            body = body.replace("return new Object[]{" + item + "};\n", "return " + item + ";\n");
            String parameterList = header.substring(header.indexOf("(HostedPushInvocation call") + "(HostedPushInvocation call".length());
            int index = serviceOrder.indexOf(name);
            bodies.append(lane);
            bodies.append("private static HostedPushRow laneentry_").append(plain).append("(HostedPushInvocation call, Lane_")
                    .append(plain).append(" lane").append(parameterList).append(") {\n").append(body).append("}\n");
            bodies.append("private static HostedPushRow lane_").append(plain)
                    .append("(HostedPushInvocation call, Object[] refs, int argumentsAt) {\n")
                    .append("Lane_").append(plain).append(" lane = (Lane_").append(plain).append(") call.laneScratch(").append(index).append(");\n")
                    .append("if (lane == null) { lane = new Lane_").append(plain).append("(); call.laneScratch(").append(index).append(", lane); }\n")
                    .append(bound);
            for (int i = 0; i < parameters.size(); i++)
                bodies.append("refs[argumentsAt + ").append(i).append("] = ")
                        .append(created.contains(parameters.get(i)) ? "null" : parameters.get(i)).append(";\n");
            bodies.append("return laneentry_").append(plain).append("(call, lane");
            for (String parameter : parameters) bodies.append(", ").append(parameter);
            bodies.append(");\n}\n");
            String round = laneRound(plain, book, result, parameters.size());
            if (round != null) {
                bodies.append(round);
                roundDispatch.append("case ").append(index).append(": return laneround_").append(plain).append("(call, refs, at);\n");
                resultDispatch.append("case ").append(index).append(": laneresults_").append(plain).append("(call, refs, at, scheduled); return;\n");
            }
            dispatch.append("case ").append(index).append(": return lane_").append(plain).append("(call, refs, argumentsAt);\n");
            indexes.append("if (").append(quote(name)).append(".equals(service)) return ").append(index).append(";\n");
        }
        if (dispatch.isEmpty()) return "";
        return "    public boolean typedLanes() { return true; }\n"
                + "    public int laneIndex(String service) {\n" + indexes + "return -1;\n}\n"
                + "    public HostedPushRow laneEntry(int service, HostedPushInvocation call, Object[] refs, int argumentsAt) {\n"
                + "switch (service) {\n" + dispatch + "default: return null;\n}\n}\n"
                + (roundDispatch.isEmpty() ? "" : "    public boolean laneRounds() { return true; }\n"
                    + "    public Object laneLadder(int service, HostedPushInvocation call, Object[] refs, int at) {\n"
                    + "switch (service) {\n" + roundDispatch + "default: throw new IllegalArgumentException(\"PUSH_SERVICE_UNKNOWN\");\n}\n}\n"
                    + "    public void laneResults(int service, HostedPushInvocation call, Object[] refs, int at, Object scheduled) {\n"
                    + "switch (service) {\n" + resultDispatch + "default: throw new IllegalArgumentException(\"PUSH_SERVICE_UNKNOWN\");\n}\n}\n")
                + bodies;
    }

    /**
     * hosted-performance hot2, APP hosted.rollback = reverse with hosted.reports = tuples: a report row local (a create site that
     * reportTuples turned into a reused scratch row, so its type passed the tuple preconditions: only created,
     * written, read and appended to the result frame) is written directly. The row is created by the same command,
     * so a rollback drops it and keeps nothing of it, and its type tracks no retirement: the host write calls had
     * nothing to record. For a String field this also drops the host's type test of the value (for OPEX a load of
     * each fill's order id header). Field writes of other types and all other rows are unchanged.
     */
    private static String freshReportWrites(String src) {
        var create = java.util.regex.Pattern.compile("^(Row_\\w+) (local_\\w+) = call\\.create\\(call\\.reportTuples\\(\\) \\? scratch_\\1\\(call, \\d+\\) : new \\1\\(\\)\\);$");
        var write = java.util.regex.Pattern.compile("^call\\.writeField\\((local_\\w+), (\\d+), (.*)\\);$");
        var word = java.util.regex.Pattern.compile("^(local_\\w+)\\.write_(field_\\w+)\\(call, (.*)\\);$");
        var locals = new java.util.HashMap<String, String>();
        var classes = new java.util.HashMap<String, String>();
        var out = new StringBuilder();
        for (String line : src.split("\n", -1)) {
            if (line.startsWith("private static ") && line.endsWith("{")) locals.clear();
            var c = create.matcher(line);
            if (c.matches()) {
                String text = classes.computeIfAbsent(c.group(1), type -> rowClassText(src, type));
                if (text.contains("public boolean tracksRetirement() { return false; }") && text.contains(" extends HostedPushRow {"))
                    locals.put(c.group(2), c.group(1));
                else locals.remove(c.group(2));
                out.append(line).append("\n");
                continue;
            }
            var w = write.matcher(line);
            if (w.matches() && locals.containsKey(w.group(1))) {
                String text = classes.get(locals.get(w.group(1)));
                var names = fieldNames(text);
                int slot = Integer.parseInt(w.group(2));
                String field = slot < names.size() ? "field_" + names.get(slot) : null;
                if (field != null && text.contains("\nprivate String " + field + ";\n")) {
                    out.append(w.group(1)).append(".").append(field).append(" = ").append(w.group(3)).append(";\n");
                    continue;
                }
            }
            var v = word.matcher(line);
            if (v.matches() && locals.containsKey(v.group(1))) {
                String text = classes.get(locals.get(v.group(1)));
                String f = v.group(2);
                String plain = "private void write_" + f + "(HostedPushInvocation call, long value) { if (" + f + " == value) { call.touchRow(this); return; } call.beforeWord(this, ";
                int at = text.indexOf(plain);
                if (at >= 0 && text.startsWith(", " + f + "); " + f + " = value; }\n", text.indexOf(",", at + plain.length()))) {
                    out.append(v.group(1)).append(".").append(f).append(" = ").append(v.group(3)).append(";\n");
                    continue;
                }
            }
            out.append(line).append("\n");
        }
        return out.substring(0, out.length() - 1);
    }

    /**
     * hosted-performance hot2, APP hosted.lanes.fused = true: the typed call path of the lane round parts. A bound lane participant
     * that the round part reads only in its unpublished-book branch (the ordinary path; on the lane round the item is
     * already active) is no longer cast at the top: the cast would load the participant's header (for OPEX the
     * trader's Position, a cache miss per order) for nothing. The cast moves into that branch, so both paths see the
     * same values. The unit then reports {@code laneFused()} and the host runs its fused lane record path. A unit
     * without lane rounds is unchanged.
     */
    private static String fuseLaneRounds(String src) {
        if (!src.contains("    public boolean laneRounds() { return true; }\n")) return src;
        var method = java.util.regex.Pattern.compile("(?m)^private static Object laneround_\\w+\\(HostedPushInvocation call, Object\\[\\] refs, int at\\) \\{$");
        var m = method.matcher(src);
        var out = new StringBuilder();
        int last = 0;
        while (m.find()) {
            int end = src.indexOf("\n}\n", m.end());
            String body = src.substring(m.end(), end);
            var cast = java.util.regex.Pattern.compile("(?m)^(Row_\\w+) (parameter_\\w+) = \\(\\1\\) refs\\[at \\+ (\\d+)\\];\n").matcher(body);
            var casts = new ArrayList<String[]>();
            while (cast.find()) casts.add(new String[] {cast.group(), cast.group(1), cast.group(2), cast.group(3)});
            for (var c : casts) {
                var use = java.util.regex.Pattern.compile("\\b" + java.util.regex.Pattern.quote(c[2]) + "\\b");
                String rest = body.replace(c[0], "");
                boolean onlyBook = true;
                for (String line : rest.split("\n", -1))
                    if (use.matcher(line).find() && !line.startsWith("if (!call.ladderPublished()) ")) onlyBook = false;
                if (!onlyBook) continue;
                var lines = rest.split("\n", -1);
                for (int i = 0; i < lines.length; i++)
                    if (lines[i].startsWith("if (!call.ladderPublished()) "))
                        lines[i] = use.matcher(lines[i]).replaceAll(java.util.regex.Matcher.quoteReplacement("(" + c[1] + ") refs[at + " + c[3] + "]"));
                body = String.join("\n", lines);
            }
            out.append(src, last, m.end()).append(body);
            last = end;
        }
        out.append(src.substring(last));
        return out.toString().replace("    public boolean laneRounds() { return true; }\n",
                "    public boolean laneRounds() { return true; }\n    public boolean laneFused() { return true; }\n");
    }

    /**
     * hosted-performance round loop: the round part of a typed lane service (its book dispatch after activation, then its results)
     * over the lane slot's bound participants (refs[at + i]) instead of an argument array; the one scheduled row the
     * book part creates (the result frame) is returned and handed to the results. Null when the service does not fit
     * (more than one scheduled row, or a read of the carry).
     */
    private static String laneRound(String plain, String book, String result, int parameters) {
        var argument = java.util.regex.Pattern.compile("arguments\\[(\\d+)\\]");
        String bookBody = book.substring(book.indexOf('\n') + 1);
        String resultBody = result.substring(result.indexOf('\n') + 1);
        resultBody = resultBody.substring(0, resultBody.lastIndexOf('}'));
        bookBody = bookBody.replace(", carry);", ", null);");
        if (bookBody.contains("carry")) return null;
        int scheduled = -1;
        var assign = java.util.regex.Pattern.compile("(?m)^arguments\\[(\\d+)\\] = ([\\w$]+);$").matcher(bookBody);
        var out = new StringBuffer();
        while (assign.find()) {
            int slot = Integer.parseInt(assign.group(1));
            if (slot < parameters || scheduled >= 0 && scheduled != slot) return null;
            scheduled = slot;
            assign.appendReplacement(out, java.util.regex.Matcher.quoteReplacement("scheduled = " + assign.group(2) + ";"));
        }
        assign.appendTail(out);
        bookBody = out.toString();
        for (String text : new String[] {bookBody, resultBody}) {
            var read = argument.matcher(text);
            while (read.find()) {
                int slot = Integer.parseInt(read.group(1));
                if (slot >= parameters && slot != scheduled) return null;
            }
        }
        final int schedule = scheduled;
        java.util.function.Function<String, String> mapped = text -> argument.matcher(text).replaceAll(match -> {
            int slot = Integer.parseInt(match.group(1));
            return slot == schedule ? "scheduled" : "refs[at + " + slot + "]";
        });
        return "private static Object laneround_" + plain + "(HostedPushInvocation call, Object[] refs, int at) {\n"
                + "Object scheduled = null;\n" + mapped.apply(bookBody) + "return scheduled;\n}\n"
                + "private static void laneresults_" + plain + "(HostedPushInvocation call, Object[] refs, int at, Object scheduled) {\n"
                + mapped.apply(resultBody) + "}\n";
    }

    /** Every generated row gets laneReset(): host metadata and every field back to a new row's values. */
    private static String laneResets(String layouts) {
        var out = new StringBuilder();
        var field = java.util.regex.Pattern.compile("^private (?!static)([\\w.<>\\[\\]]+) (field_\\w+.*);$");
        var slotField = java.util.regex.Pattern.compile("^(?!private |public |static )([\\w.<>\\[\\]]+) (field_\\w+.*);$");
        String[] lines = layouts.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            out.append(lines[i]).append("\n");
            var header = java.util.regex.Pattern.compile("^private static final class (Row_\\w+) extends (HostedPushRow|com\\.servpp\\.hosted\\.spi\\.HostedPushSlots\\.Row) \\{$").matcher(lines[i]);
            if (!header.matches()) continue;
            boolean slots = !header.group(2).equals("HostedPushRow");
            var reset = new StringBuilder(header.group(1) + " laneReset() {\nresetHost();\n");
            for (int k = i + 1; k < lines.length && !lines[k].startsWith("private static final class "); k++) {
                if (slots && lines[k].startsWith("public " + header.group(1) + "() { super(false);")) {
                    // a static-book item: its own slot words back to the constructor's (hosted-performance round)
                    String body = lines[k].substring(lines[k].indexOf("super(false);") + "super(false);".length(), lines[k].lastIndexOf('}'));
                    reset.append(body.trim()).append("\n");
                    continue;
                }
                var declaration = (slots ? slotField : field).matcher(lines[k]);
                if (!declaration.matches()) continue;
                String type = declaration.group(1);
                for (String declarator : declaration.group(2).split(",\\s*(?=field_)")) {
                    int equals = declarator.indexOf(" = ");
                    String name = equals < 0 ? declarator.trim() : declarator.substring(0, equals).trim();
                    String value = equals >= 0 ? declarator.substring(equals + 3).trim()
                            : switch (type) {
                                case "long", "int", "short", "byte", "char", "double", "float" -> "0";
                                case "boolean" -> "false";
                                default -> "null";
                            };
                    reset.append(name).append(" = ").append(value).append(";\n");
                }
            }
            out.append(reset).append("return this;\n}\n");
        }
        out.setLength(out.length() - 1);
        return out.toString();
    }

    /**
     * hosted-performance concurrency option, the APP key {@code hosted.entry.cells} (default: none, credit-only cells as
     * before): a comma list of Type.field clearing fields, e.g. MarketAccount.cash. A selected field that no entry
     * code reads is accumulated in per-caller signed cells for debits and credits alike, so it is no single write point
     * for all callers. Select only fields that no request frame ever bounds: a bound is checked against the row, which
     * does not include other callers' unfolded cells.
     */
    private java.util.Set<String> entryCells = java.util.Set.of();

    private record Node(String op, List<Node> kids, String a, String b, int n, String mode) {
        static Node of(String op, String a, String b) { return new Node(op, List.of(), a, b, 0, null); }
        static Node of(String op, String a) { return new Node(op, List.of(), a, null, 0, null); }
        static Node of(String op, Node... kids) { return new Node(op, List.of(kids), null, null, 0, null); }
    }

    private record Wide(String hi, String lo, boolean nullable) { }

    private static final String ABSENT_HIGH = "HostedPushNumbers.ABSENT_HIGH";

    /** Object view of a wide fixed local; pairs are the storage when lowering is on. */
    private static String localObject(String name) {
        return "(" + name + "_hi == " + ABSENT_HIGH + " ? null : new PushDecimal.Int128(" + name
                + "_hi, " + name + "_lo))";
    }

    private static Node node(Fixed value) { return value.node != null ? value.node : Node.of("obj", value.code, null); }

    private static String objectOf(Wide w) {
        String made = "new PushDecimal.Int128(" + w.hi + ", " + w.lo + ")";
        return w.nullable ? "(" + w.hi + " == " + ABSENT_HIGH + " ? null : " + made + ")" : made;
    }

    private String fresh(String prefix) { return prefix + temporary++; }

    private Wide nonNull(StringBuilder out, Wide w) {
        if (w.nullable) out.append("if (").append(w.hi).append(" == ").append(ABSENT_HIGH)
                .append(") throw new NullPointerException();\n");
        return new Wide(w.hi, w.lo, false);
    }

    private Wide pair(StringBuilder out, String hi, String lo, boolean nullable) {
        String h = fresh("$h");
        String l = fresh("$l");
        out.append("long ").append(h).append(" = ").append(hi).append("; long ").append(l).append(" = ").append(lo).append(";\n");
        return new Wide(h, l, nullable);
    }

    private Wide lower(StringBuilder out, Node node) {
        switch (node.op) {
            case "lit": return new Wide(node.a, node.b, false);
            case "null": return new Wide(ABSENT_HIGH, "0L", true);
            case "word": {
                String w = fresh("$w");
                out.append("long ").append(w).append(" = ").append(node.a).append(";\n");
                return pair(out, w + " == HostedPushNumbers.ABSENT ? " + ABSENT_HIGH + " : " + w + " >> 63", w, true);
            }
            case "integral": {
                String l = fresh("$i");
                out.append("long ").append(l).append(" = ").append(node.a).append(";\n");
                return new Wide("(" + l + " >> 63)", l, false);
            }
            case "words": return pair(out, node.a, node.b, true);
            case "quantum": {
                String q = fresh("$q");
                out.append("long ").append(q).append(" = ").append(node.a).append(";\n");
                return pair(out, q + " == " + ABSENT_HIGH + " ? 0 : " + q, q + " == " + ABSENT_HIGH + " ? 0 : " + node.b, false);
            }
            case "local": {
                String o = fresh("$o");
                out.append("PushDecimal.Int128 ").append(o).append(" = ").append(node.a).append(";\n");
                return pair(out, o + " == null ? " + ABSENT_HIGH + " : " + o + ".high()", o + " == null ? 0 : " + o + ".low()", true);
            }
            case "ref": return new Wide(node.a, node.b, node.n != 0);
            case "cond": {
                String h = fresh("$h");
                String l = fresh("$l");
                out.append("long ").append(h).append(", ").append(l).append(";\nif (").append(node.a).append(") {\n");
                var yes = lower(out, node.kids.get(0));
                out.append(h).append(" = ").append(yes.hi).append("; ").append(l).append(" = ").append(yes.lo).append(";\n} else {\n");
                var no = lower(out, node.kids.get(1));
                out.append(h).append(" = ").append(no.hi).append("; ").append(l).append(" = ").append(no.lo).append(";\n}\n");
                return new Wide(h, l, yes.nullable || no.nullable);
            }
            case "add", "subtract": {
                var left = lower(out, node.kids.get(0));
                var right = lower(out, node.kids.get(1));
                nonNull(out, left);
                nonNull(out, right);
                String l = fresh("$l");
                String h = fresh("$h");
                if (node.op.equals("add"))
                    out.append("long ").append(l).append(" = ").append(left.lo).append(" + ").append(right.lo)
                            .append("; long ").append(h).append(" = HostedPushNumbers.addHigh(").append(left.hi).append(", ")
                            .append(left.lo).append(", ").append(right.hi).append(", ").append(l).append(");\n");
                else
                    out.append("long ").append(h).append(" = HostedPushNumbers.subtractHigh(").append(left.hi).append(", ")
                            .append(left.lo).append(", ").append(right.hi).append(", ").append(right.lo).append("); long ")
                            .append(l).append(" = ").append(left.lo).append(" - ").append(right.lo).append(";\n");
                return new Wide(h, l, false);
            }
            case "negate": {
                var v = nonNull(out, lower(out, node.kids.get(0)));
                return pair(out, "HostedPushNumbers.negateHighChecked(" + v.hi + ", " + v.lo + ")", "-" + v.lo, false);
            }
            case "abs": {
                var v = nonNull(out, lower(out, node.kids.get(0)));
                String negative = fresh("$n");
                out.append("boolean ").append(negative).append(" = ").append(v.hi).append(" < 0;\n");
                return pair(out, negative + " ? HostedPushNumbers.negateHighChecked(" + v.hi + ", " + v.lo + ") : " + v.hi,
                        negative + " ? -" + v.lo + " : " + v.lo, false);
            }
            case "min", "max": {
                var left = lower(out, node.kids.get(0));
                var right = lower(out, node.kids.get(1));
                nonNull(out, left);
                nonNull(out, right);
                String first = fresh("$c");
                out.append("boolean ").append(first).append(" = HostedPushNumbers.compare128(").append(left.hi).append(", ")
                        .append(left.lo).append(", ").append(right.hi).append(", ").append(right.lo).append(") ")
                        .append(node.op.equals("min") ? "<= 0" : ">= 0").append(";\n");
                return pair(out, first + " ? " + left.hi + " : " + right.hi, first + " ? " + left.lo + " : " + right.lo, false);
            }
            case "checked": {
                var v = lower(out, node.kids.get(0));
                out.append(v.nullable ? "if (" + v.hi + " != " + ABSENT_HIGH + ") " : "")
                        .append("HostedPushNumbers.checkWideHigh(").append(v.hi).append(", ").append(v.lo).append(", ")
                        .append(node.n).append(");\n");
                return v;
            }
            case "scale": {
                var v = lower(out, node.kids.get(0));
                int shift = node.n;
                if (shift == 0) return v;
                if (shift > 0 && shift <= 18) {
                    String factor = "1" + "0".repeat(shift) + "L";
                    String h = fresh("$h");
                    String l = fresh("$l");
                    out.append("long ").append(h).append(" = ").append(v.hi).append(", ").append(l).append(" = ")
                            .append(v.lo).append(";\n");
                    out.append(v.nullable ? "if (" + v.hi + " != " + ABSENT_HIGH + ") " : "").append("{ ").append(h)
                            .append(" = HostedPushNumbers.productHigh(").append(v.hi).append(", ").append(v.lo).append(", 0, ")
                            .append(factor).append("); ").append(l).append(" = ").append(v.lo).append(" * ").append(factor)
                            .append("; }\n");
                    return new Wide(h, l, v.nullable);
                }
                if (shift < 0 && shift >= -18 && "RoundingMode.UNNECESSARY".equals(node.mode)) {
                    String divisor = "1" + "0".repeat(-shift) + "L";
                    String h = fresh("$h");
                    String l = fresh("$l");
                    out.append("long ").append(h).append(" = ").append(v.hi).append(", ").append(l).append(" = ")
                            .append(v.lo).append(";\n");
                    out.append(v.nullable ? "if (" + v.hi + " != " + ABSENT_HIGH + ") " : "").append("{ ").append(h)
                            .append(" = HostedPushNumbers.divideWideHigh(").append(v.hi).append(", ").append(v.lo).append(", ")
                            .append(divisor).append("); ").append(l).append(" = HostedPushNumbers.divideWideLowExact(")
                            .append(v.hi).append(", ").append(v.lo).append(", ").append(divisor).append("); }\n");
                    return new Wide(h, l, v.nullable);
                }
                return objectCall(out, "scale", List.of(v), shift + ", " + node.mode);
            }
            case "multiply": {
                var left = lower(out, node.kids.get(0));
                var right = lower(out, node.kids.get(1));
                nonNull(out, left);
                nonNull(out, right);
                int shift = node.n;
                return objectCall(out, "multiply", List.of(left, right), shift + ", " + node.mode);
            }
            case "objcall": {
                var kids = new ArrayList<Wide>();
                for (var kid : node.kids) kids.add(lower(out, kid));
                return objectCall(out, node.a, kids, node.b);
            }
            case "obj": {
                String o = fresh("$o");
                out.append("PushDecimal.Int128 ").append(o).append(" = ").append(node.a).append(";\n");
                return pair(out, o + " == null ? " + ABSENT_HIGH + " : " + o + ".high()", o + " == null ? 0 : " + o + ".low()", true);
            }
            default: throw unsupported("lowering of " + node.op);
        }
    }

    private static final java.util.Set<String> NULL_PASSING = java.util.Set.of("scale", "round");

    /** Calls a primitive-argument helper (method + "W") that returns its words through the command scratch. */
    private Wide objectCall(StringBuilder out, String method, List<Wide> kids, String extra) {
        String h = fresh("$h");
        String l = fresh("$l");
        String scratch = fresh("$s");
        boolean passes = NULL_PASSING.contains(method);
        var arguments = new StringJoiner(", ");
        boolean nullable = false;
        for (var kid : kids) {
            if (!passes) nonNull(out, kid);
            nullable |= kid.nullable;
            arguments.add(kid.hi).add(kid.lo);
        }
        if (extra != null && !extra.isEmpty()) arguments.add(extra);
        out.append("long ").append(h).append(" = ").append(ABSENT_HIGH).append(", ").append(l).append(" = 0;\n");
        out.append(passes && nullable ? "if (" + kids.get(0).hi + " != " + ABSENT_HIGH + ") " : "").append("{ long[] ")
                .append(scratch).append(" = call.wideScratch(); HostedPushFixed.").append(method).append("W(")
                .append(arguments).append(", ").append(scratch).append("); ").append(h).append(" = ").append(scratch)
                .append("[0]; ").append(l).append(" = ").append(scratch).append("[1]; }\n");
        return new Wide(h, l, passes && nullable);
    }

    /** Value to store for a decimal local or field: a checked Int128 object, or a narrowed word for compact formats. */
    private String storeLowered(StringBuilder out, Fixed value, DecimalRepresentation format) {
        var w = lower(out, node(value));
        if (format.wide()) {
            out.append(w.nullable ? "if (" + w.hi + " != " + ABSENT_HIGH + ") " : "")
                    .append("HostedPushNumbers.checkWideHigh(").append(w.hi).append(", ").append(w.lo).append(", ")
                    .append(format.precision()).append(");\n");
            return objectOf(w);
        }
        return narrowCode(w, format.precision() > 18 ? "Long.MAX_VALUE" : "1" + "0".repeat(format.precision()) + "L");
    }

    /** Wide local: check, then assign the two words (name_hi, name_lo). */
    private void storeLoweredPair(StringBuilder out, Fixed value, DecimalRepresentation format, String name) {
        var w = lower(out, node(value));
        out.append(w.nullable ? "if (" + w.hi + " != " + ABSENT_HIGH + ") " : "")
                .append("HostedPushNumbers.checkWideHigh(").append(w.hi).append(", ").append(w.lo).append(", ")
                .append(format.precision()).append(");\n");
        out.append(name).append("_hi = ").append(w.hi).append("; ").append(name).append("_lo = ")
                .append(w.nullable ? w.hi + " == " + ABSENT_HIGH + " ? 0 : " + w.lo : w.lo).append(";\n");
    }

    private static String narrowCode(Wide w, String limit) {
        return "HostedPushNumbers.narrowWord(" + w.hi + ", " + w.lo + ", " + limit + ")";
    }

    /** Wide field write with primitive words. */
    private void writeWideLowered(StringBuilder out, String owner, SppField field, Fixed value) {
        var w = lower(out, node(value));
        out.append(w.nullable ? "if (" + w.hi + " != " + ABSENT_HIGH + ") " : "")
                .append("HostedPushNumbers.checkWideHigh(").append(w.hi).append(", ").append(w.lo).append(", ")
                .append(precision(field)).append(");\n");
        out.append(owner).append(".write_").append(plainMember(field)).append("(call, ").append(w.hi).append(", ")
                .append(w.nullable ? w.hi + " == " + ABSENT_HIGH + " ? 0 : " + w.lo : w.lo).append(");\n");
    }

    /** Lowered counterpart of fixedQuantum + quantumWrite: reads the field, moves the amount, writes the result. */
    private void moveLowered(StringBuilder out, String owner, SppField field, Wide amount, int amountScale, boolean debit) {
        String current = wide(field) ? "quantum" : "word";
        Node read = wide(field) ? Node.of("quantum", owner + "." + member(field) + "_hi", owner + "." + member(field) + "_lo")
                : Node.of("word", "HostedPushNumbers.zeroWord(" + owner + "." + member(field) + ")");
        Node moved = new Node("ref", List.of(), amount.hi, amount.lo, amount.nullable ? 1 : 0, null);
        int shift = scale(field) - amountScale;
        if (shift != 0) moved = new Node("scale", List.of(moved), null, null, shift, "RoundingMode.UNNECESSARY");
        Node result = Node.of(debit ? "subtract" : "add", read, moved);
        if (wide(field)) {
            var w = lower(out, new Node("checked", List.of(result), null, null, precision(field), null));
            out.append(owner).append(".write_").append(plainMember(field)).append("(call, ").append(w.hi).append(", ")
                    .append(w.lo).append(");\n");
        } else {
            var w = lower(out, result);
            out.append(owner).append(".write_").append(plainMember(field)).append("(call, ").append(narrowCode(w, limit(field)))
                    .append(");\n");
        }
    }

    // ---- loop body extraction: keeps generated methods below HotSpot's compile and inlining limits ----

    private static final int EXTRACT_THRESHOLD = 1200;

    private static final class LoopCtx {
        final boolean extracted;
        final List<String> mutated;
        LoopCtx(boolean extracted, List<String> mutated) { this.extracted = extracted; this.mutated = mutated; }
    }

    private final java.util.ArrayDeque<LoopCtx> loops = new java.util.ArrayDeque<>();

    /** Return code of an extracted body: bit 0 = break, bit k+1 = k-th mutated outer boolean. */
    private static String exitFlags(LoopCtx ctx, boolean breaks) {
        var flags = new StringBuilder(breaks ? "1" : "0");
        for (int i = 0; i < ctx.mutated.size(); i++)
            flags.append(" | (").append(ctx.mutated.get(i)).append(" ? ").append(1 << (i + 1)).append(" : 0)");
        return flags.toString();
    }

    private String loopBody(CalculationControl control, LinkedHashMap<String, SppLocalVar> nested,
                            LinkedHashMap<String, SppLocalVar> outer) {
        int helperMark = helpers.length();
        int temporaryMark = temporary;
        var probe = new StringBuilder();
        loops.push(new LoopCtx(false, List.of()));
        try {
            statements(probe, control.body, new LinkedHashMap<>(nested));
        } finally {
            loops.pop();
        }
        // the move marks are not generated text: a body is measured without them, as it was before they existed
        if (MOVE_MARK.matcher(probe).replaceAll("").length() < EXTRACT_THRESHOLD) return probe.toString();
        var assigned = new java.util.HashSet<SppLocalVar>();
        collectLocalAssignments(control.body, assigned);
        var mutated = new ArrayList<String>();
        for (var entry : outer.entrySet()) {
            var local = entry.getValue();
            if (!assigned.contains(local)) continue;
            boolean flag = "boolean".equals(javaType(local.getType())) && local.getArrayDimension() == 0
                    && fixedLocals.get(local) == null && wideLocals.get(local) == null && !compact(local);
            if (!flag || mutated.size() >= 20) return probe.toString();
            mutated.add(entry.getKey());
        }
        helpers.setLength(helperMark);
        temporary = temporaryMark;
        var body = new StringBuilder();
        var context = new LoopCtx(true, mutated);
        loops.push(context);
        try {
            statements(body, control.body, new LinkedHashMap<>(nested));
        } finally {
            loops.pop();
        }
        String method = "body_" + temporary++;
        helpers.append("private static int ").append(method).append("(HostedPushInvocation call");
        helperParameters(nested);
        helpers.append(") {\n").append(body).append("return ").append(exitFlags(context, false)).append(";\n}\n");
        String result = "$r" + temporary++;
        var call = new StringBuilder("int ").append(result).append(" = ").append(method).append("(call");
        String arguments = helperArguments(nested);
        if (!arguments.isEmpty()) call.append(", ").append(arguments);
        call.append(");\n");
        for (int i = 0; i < mutated.size(); i++)
            call.append(mutated.get(i)).append(" = (").append(result).append(" & ").append(1 << (i + 1)).append(") != 0;\n");
        call.append("if ((").append(result).append(" & 1) != 0) break;\n");
        return call.toString();
    }

    /** Side-effect-free (high, low) expressions for shallow trees, usable inside conditions; null when not expressible. */
    private static String[] pureWide(Node n) {
        switch (n.op) {
            case "lit": return new String[]{n.a, n.b};
            case "ref": return new String[]{n.n != 0 ? "HostedPushNumbers.requiredWideHigh(" + n.a + ")" : n.a, n.b};
            case "word": return new String[]{"(HostedPushNumbers.requiredWord(" + n.a + ") >> 63)", n.a};
            case "integral": return new String[]{"(" + n.a + " >> 63)", n.a};
            case "words": return new String[]{"HostedPushNumbers.requiredWideHigh(" + n.a + ")", n.b};
            case "quantum": return new String[]{"HostedPushNumbers.zeroWideHigh(" + n.a + ")",
                    "(" + n.a + " == " + ABSENT_HIGH + " ? 0 : " + n.b + ")"};
            case "scale": {
                if (n.n < 0 || n.n > 18) return null;
                var kid = n.kids.get(0);
                if (kid.op.equals("scale")) return null;
                var inner = pureWide(kid);
                if (inner == null) return null;
                if (n.n == 0) return inner;
                String factor = "1" + "0".repeat(n.n) + "L";
                return new String[]{"HostedPushNumbers.productHigh(" + inner[0] + ", " + inner[1] + ", 0, " + factor + ")",
                        "(" + inner[1] + " * " + factor + ")"};
            }
            default: return null;
        }
    }

    // ---- hosted-performance report tuples (APP hosted.reports = tuples) ----

    /**
     * {@code hosted.reports = tuples}: in the lane round of a typed static-book service, the report rows of its result
     * frame (the one scheduled row, whose results are its row arrays) are emitted as fixed tuples into the round's
     * buffers ({@code call.reportTuple}) instead of rows appended to arrays; the generated {@code laneEncode} writes
     * the same canonical reply bytes from them on the report thread. The report row locals are reused per create
     * site (their fields stay readable after the append), the result frame is a reused empty row, and the results
     * part returns at once. Outside the lane round ({@code call.reportTuples()} false) the code is the row path.
     * Preconditions, checked here (else the generator refuses the key): report element rows have only String fields
     * and 64-bit decimal words (at most 4 words and 2 strings), plain field names, a laneReset; their locals are only
     * written, read and appended to the result frame; the result frame's arrays are read only by the results part.
     */
    private String reportTuples(String src) {
        var dispatch = java.util.regex.Pattern.compile("case (\\d+): return laneround_(\\w+)\\(call, refs, at\\);").matcher(src);
        var services = new LinkedHashMap<String, Integer>();
        while (dispatch.find()) services.put(dispatch.group(2), Integer.parseInt(dispatch.group(1)));
        if (services.isEmpty()) return src + "// hosted.reports = tuples: no lane rounds in this unit (row path)\n";
        record Element(String type, List<String> names, List<Character> kinds, List<Integer> index, List<Integer> precision, List<Integer> scale) { }
        var elements = new LinkedHashMap<String, Element>();
        var reportTypes = new LinkedHashMap<String, Map<String, Object[]>>();   // R -> field -> {array slot, element type}
        var serviceOutputs = new LinkedHashMap<String, List<String[]>>();       // service -> output slot -> {R, field}
        var scheduleVars = new LinkedHashMap<String, String[]>();               // service -> {R, var}
        for (var service : services.keySet()) {
            int roundAt = src.indexOf("private static Object laneround_" + service + "(");
            int resultAt = src.indexOf("private static void laneresults_" + service + "(");
            int resultEnd = src.indexOf("\n}\n", resultAt);
            String round = src.substring(roundAt, resultAt), result = src.substring(resultAt, resultEnd);
            var schedule = java.util.regex.Pattern.compile("(?m)^(Row_\\w+) ([\\w$]+) = call\\.create\\(new \\1\\(\\)\\);\\nscheduled = \\2;$").matcher(round);
            if (!schedule.find()) throw unsupported("hosted.reports = tuples: service " + service + " has no scheduled result frame");
            String report = schedule.group(1), variable = schedule.group(2);
            var outputs = new ArrayList<String[]>();
            var output = java.util.regex.Pattern.compile("(?m)^call\\.output\\((\\d+), HostedPushRow\\.elements\\("
                    + java.util.regex.Pattern.quote(variable) + "\\.field_(\\w+)\\)\\);$").matcher(result);
            while (output.find()) {
                int slot = Integer.parseInt(output.group(1));
                while (outputs.size() <= slot) outputs.add(null);
                outputs.set(slot, new String[] {report, output.group(2)});
            }
            int count = result.split("call\\.output\\(", -1).length - 1;
            if (count != outputs.size() || outputs.contains(null))
                throw unsupported("hosted.reports = tuples: service " + service + " has results other than report arrays");
            serviceOutputs.put(service, outputs);
            scheduleVars.put(service, new String[] {report, variable});
            var arrays = reportTypes.computeIfAbsent(report, ignored -> new LinkedHashMap<>());
            String reportClass = rowClassText(src, report);
            if (!reportClass.contains(report + " laneReset() {")) throw unsupported("hosted.reports = tuples: " + report + " has no laneReset");
            var reportNames = fieldNames(reportClass);
            var array = java.util.regex.Pattern.compile("private Array<(Row_\\w+)> field_(\\w+);").matcher(reportClass);
            while (array.find()) arrays.put(array.group(2), new Object[] {reportNames.indexOf(array.group(2)), array.group(1)});
            for (var used : outputs) if (!arrays.containsKey(used[1])) throw unsupported("hosted.reports = tuples: " + report + "." + used[1] + " is not a row array");
        }
        for (var arrays : reportTypes.values()) for (var entry : arrays.values()) {
            String type = (String) entry[1];
            if (elements.containsKey(type)) continue;
            String text = rowClassText(src, type);
            if (!text.contains(type + " laneReset() {")) throw unsupported("hosted.reports = tuples: " + type + " has no laneReset");
            var names = fieldNames(text);
            var kinds = new ArrayList<Character>();
            var index = new ArrayList<Integer>();
            var precision = new ArrayList<Integer>();
            var scale = new ArrayList<Integer>();
            int words = 0, refs = 0;
            for (int slot = 0; slot < names.size(); slot++) {
                String name = names.get(slot);
                if (!name.matches("[A-Za-z0-9_]+")) throw unsupported("hosted.reports = tuples: field name " + name);
                if (text.contains("private String field_" + name + ";")) {
                    kinds.add('R');
                    index.add(refs++);
                    precision.add(0);
                    scale.add(0);
                } else if (text.contains("private long field_" + name + " = HostedPushNumbers.ABSENT;")) {
                    int p = switchValue(text, "precision", slot), s = switchValue(text, "scale", slot);
                    if (p <= 0) throw unsupported("hosted.reports = tuples: " + type + "." + name + " is not a decimal word");
                    kinds.add('W');
                    index.add(words++);
                    precision.add(p);
                    scale.add(s);
                } else throw unsupported("hosted.reports = tuples: " + type + "." + name + " is neither a String nor a 64-bit decimal word");
            }
            if (words > 4 || refs > 2) throw unsupported("hosted.reports = tuples: " + type + " needs more than 4 words or 2 references");
            elements.put(type, new Element(type, names, kinds, index, precision, scale));
        }
        // report element locals: created, written, read and appended to a result frame only
        // variables declared only with result frame types (a name shared with other row types is not one)
        var declaredTypes = new java.util.HashMap<String, java.util.Set<String>>();
        var declared = java.util.regex.Pattern.compile("\\b(Row_\\w+) ([\\w$]+)\\b").matcher(src);
        while (declared.find()) declaredTypes.computeIfAbsent(declared.group(2), ignored -> new java.util.HashSet<>()).add(declared.group(1));
        var reportVars = new java.util.HashSet<String>();
        for (var entry : declaredTypes.entrySet())
            if (reportTypes.keySet().containsAll(entry.getValue())) reportVars.add(entry.getKey());
        var reportFields = new java.util.HashSet<String>();
        for (var arrays : reportTypes.values()) reportFields.addAll(arrays.keySet());
        var locals = new LinkedHashMap<String, String>();   // local -> element type
        for (var type : elements.keySet()) {
            var create = java.util.regex.Pattern.compile("(?m)^" + type + " (local_\\w+) = call\\.create\\(new " + type + "\\(\\)\\);$").matcher(src);
            int creates = 0;
            while (create.find()) {
                String previous = locals.put(create.group(1), type);
                if (previous != null && !previous.equals(type)) throw unsupported("hosted.reports = tuples: local " + create.group(1) + " has two types");
                creates++;
            }
            int all = src.split("new " + type + "\\(\\)", -1).length - 1;
            int factory = src.split("return new " + type + "\\(\\);", -1).length - 1;
            if (creates + factory != all) throw unsupported("hosted.reports = tuples: " + type + " is created other than as a local");
        }
        var appendLine = java.util.regex.Pattern.compile("^call\\.append\\(([\\w$]+), (\\d+), (\\w+), null, false, false\\);$");
        for (String line : src.split("\n")) {
            var append = appendLine.matcher(line);
            if (append.matches() && reportVars.contains(append.group(1))) {
                String type = locals.get(append.group(3));
                if (type == null) throw unsupported("hosted.reports = tuples: result frame array filled with " + append.group(3));
                continue;
            }
            for (var variable : reportVars) for (var field : reportFields)
                if (line.contains(variable + ".field_" + field) && !line.startsWith("call.output(")) throw unsupported("hosted.reports = tuples: result frame read: " + line);
            for (var local : locals.keySet()) {
                if (!line.matches(".*\\b" + local + "\\b.*")) continue;
                String rest = line.replaceAll("^\\w+ " + local + " = call\\.create\\(new \\w+\\(\\)\\);$", "")
                        .replaceAll("call\\.writeField\\(" + local + ", \\d+, ", "(")
                        .replaceAll("\\b" + local + "\\.write_field_\\w+\\(call, ", "(")
                        .replaceAll("\\b" + local + "\\.field_\\w+", "x");
                if (rest.matches(".*\\b" + local + "\\b.*")) throw unsupported("hosted.reports = tuples: report row " + local + " escapes: " + line);
            }
        }
        // rewrite
        int[] site = {0};
        var helpers = new StringBuilder("\n// ---- hosted.reports = tuples ----\n");
        var out = new StringBuilder();
        var reportOf = new java.util.HashMap<String, String>();
        for (var entry : scheduleVars.entrySet()) reportOf.put(entry.getValue()[1], entry.getValue()[0]);
        for (String line : src.split("\n", -1)) {
            var create = java.util.regex.Pattern.compile("^(Row_\\w+) (local_\\w+) = call\\.create\\(new \\1\\(\\)\\);$").matcher(line);
            var append = appendLine.matcher(line);
            if (create.matches() && elements.containsKey(create.group(1))) {
                out.append(create.group(1)).append(" ").append(create.group(2)).append(" = call.create(call.reportTuples() ? scratch_")
                        .append(create.group(1)).append("(call, ").append(site[0]++).append(") : new ").append(create.group(1)).append("());\n");
            } else if (append.matches() && reportVars.contains(append.group(1))) {
                out.append("if (call.reportTuples()) tuple_").append(locals.get(append.group(3))).append("(call, ").append(append.group(2))
                        .append(", ").append(append.group(3)).append("); else ").append(line).append("\n");
            } else out.append(line).append("\n");
        }
        src = out.substring(0, out.length() - 1);
        for (var entry : scheduleVars.entrySet()) {
            String report = entry.getValue()[0], variable = entry.getValue()[1];
            String round = "private static Object laneround_" + entry.getKey() + "(";
            int at = src.indexOf(round);
            String create = report + " " + variable + " = call.create(new " + report + "());\nscheduled = " + variable + ";";
            int createAt = src.indexOf(create, at);
            src = src.substring(0, createAt) + report + " " + variable + " = call.create(call.reportTuples() ? scratch_" + report
                    + "(call, " + site[0]++ + ") : new " + report + "());\nscheduled = " + variable + ";" + src.substring(createAt + create.length());
            String results = "private static void laneresults_" + entry.getKey() + "(HostedPushInvocation call, Object[] refs, int at, Object scheduled) {\n";
            int resultsAt = src.indexOf(results);
            src = src.substring(0, resultsAt + results.length()) + "if (call.reportTuples()) return;\n" + src.substring(resultsAt + results.length());
        }
        var scratchTypes = new java.util.LinkedHashSet<String>(elements.keySet());
        scratchTypes.addAll(reportTypes.keySet());
        for (var type : scratchTypes)
            helpers.append("private static ").append(type).append(" scratch_").append(type).append("(HostedPushInvocation call, int site) {\n")
                    .append(type).append(" row = (").append(type).append(") call.reportScratch(site);\n")
                    .append("if (row == null) { row = new ").append(type).append("(); call.reportScratch(site, row); }\n")
                    .append("return row.laneReset();\n}\n");
        for (var element : elements.values()) {
            String type = element.type();
            String[] words = {"0L", "0L", "0L", "0L"}, refs = {"null", "null"};
            for (int slot = 0; slot < element.names().size(); slot++) {
                if (element.kinds().get(slot) == 'W') words[element.index().get(slot)] = "row.field_" + element.names().get(slot);
                else refs[element.index().get(slot)] = "row.field_" + element.names().get(slot);
            }
            helpers.append("private static void tuple_").append(type).append("(HostedPushInvocation call, int array, ").append(type)
                    .append(" row) {\ncall.reportTuple(array, ").append(String.join(", ", words)).append(", ").append(String.join(", ", refs)).append(");\n}\n");
            var sorted = new ArrayList<Integer>();
            for (int slot = 0; slot < element.names().size(); slot++) sorted.add(slot);
            sorted.sort(java.util.Comparator.comparing(slot -> element.names().get(slot)));
            for (int slot : sorted) {
                String name = element.names().get(slot), key = "TK_" + type + "_" + name;
                helpers.append("private static final byte[] ").append(key).append("_F = ").append(asciiBytes("\"" + name + "\":"))
                        .append(", ").append(key).append("_L = ").append(asciiBytes(",\"" + name + "\":")).append(";\n");
            }
            helpers.append("private static void tencode_").append(type)
                    .append("(com.servpp.hosted.spi.HostedPushReportSink out, int array, long[] w, Object[] r, int from, int to) {\n")
                    .append("out.put('[');\nboolean comma = false;\nfor (int t = from; t < to; t++) {\n")
                    .append("int b = t * com.servpp.hosted.spi.HostedPushReportSink.TUPLE_WORDS, c = t * com.servpp.hosted.spi.HostedPushReportSink.TUPLE_REFS;\n")
                    .append("if (w[b] != array) continue;\nif (comma) out.put(',');\ncomma = true;\nout.put('{');\nboolean first = true;\n");
            for (int slot : sorted) {
                String name = element.names().get(slot), key = "TK_" + type + "_" + name;
                int index = element.index().get(slot);
                if (element.kinds().get(slot) == 'R')
                    helpers.append("{ Object v = r[c + ").append(index).append("]; if (v != null) { out.raw(first ? ").append(key).append("_F : ")
                            .append(key).append("_L); first = false; out.string((String) v); } }\n");
                else
                    helpers.append("{ long v = w[b + ").append(index + 1).append("]; if (v != HostedPushNumbers.ABSENT) { out.raw(first ? ")
                            .append(key).append("_F : ").append(key).append("_L); first = false; out.unscaled(v, ")
                            .append(element.scale().get(slot)).append(", ").append(element.precision().get(slot)).append("); } }\n");
            }
            helpers.append("out.put('}');\n}\nout.put(']');\n}\n");
        }
        helpers.append("    public boolean laneTuples(int service) {\nswitch (service) {\n");
        for (var index : services.values()) helpers.append("case ").append(index).append(":\n");
        helpers.append("return true;\ndefault: return false;\n}\n}\n");
        helpers.append("    public void laneEncode(int service, int output, com.servpp.hosted.spi.HostedPushReportSink out, long[] w, Object[] r, int from, int to) {\nswitch (service) {\n");
        for (var entry : services.entrySet()) {
            helpers.append("case ").append(entry.getValue()).append(":\nswitch (output) {\n");
            var outputs = serviceOutputs.get(entry.getKey());
            for (int slot = 0; slot < outputs.size(); slot++) {
                var array = reportTypes.get(outputs.get(slot)[0]).get(outputs.get(slot)[1]);
                helpers.append("case ").append(slot).append(": tencode_").append(array[1]).append("(out, ").append(array[0])
                        .append(", w, r, from, to); return;\n");
            }
            helpers.append("default: throw new IllegalArgumentException(\"PUSH_OUTPUT_INVALID\");\n}\n");
        }
        helpers.append("default: throw new IllegalArgumentException(\"PUSH_SERVICE_UNKNOWN\");\n}\n}\n");
        int end = src.lastIndexOf("}");
        return src.substring(0, end) + helpers + src.substring(end);
    }

    /** A byte array literal of ASCII text (generated units may not call String.getBytes: SPI bytecode policy). */
    private static String asciiBytes(String text) {
        var out = new StringBuilder("new byte[] {");
        for (int i = 0; i < text.length(); i++) out.append(i == 0 ? "" : ", ").append((int) text.charAt(i));
        return out.append("}").toString();
    }

    /** The text of a generated row class (brace-matched, string literals skipped). */
    private static String rowClassText(String src, String type) {
        String head = "private static final class " + type + " extends HostedPushRow {";
        int start = src.indexOf(head);
        if (start < 0) throw unsupported("hosted.reports = tuples: no row class " + type);
        int depth = 0;
        boolean text = false;
        for (int i = start; i < src.length(); i++) {
            char c = src.charAt(i);
            if (text) {
                if (c == '\\') i++;
                else if (c == '"') text = false;
            } else if (c == '"') text = true;
            else if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return src.substring(start, i + 1);
        }
        throw unsupported("hosted.reports = tuples: unbalanced row class " + type);
    }

    private static List<String> fieldNames(String classText) {
        var names = java.util.regex.Pattern.compile("private static final String\\[\\] FIELDS = \\{([^}]*)\\};").matcher(classText);
        if (!names.find()) throw unsupported("hosted.reports = tuples: row class without FIELDS");
        var list = new ArrayList<String>();
        for (String name : names.group(1).split(",")) if (!name.isBlank()) list.add(name.trim().replace("\"", ""));
        return list;
    }

    /** {@code case slot: return N;} of a generated metadata switch (0 when absent). */
    private static int switchValue(String classText, String method, int slot) {
        int at = classText.indexOf("public int " + method + "(int slot) { switch (slot) {");
        int end = classText.indexOf("} }", at);
        var value = java.util.regex.Pattern.compile("case " + slot + ": return (-?\\d+);").matcher(classText.substring(at, end));
        return value.find() ? Integer.parseInt(value.group(1)) : 0;
    }
}
