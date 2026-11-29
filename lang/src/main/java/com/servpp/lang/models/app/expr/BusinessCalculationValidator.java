package com.servpp.lang.models.app.expr;

import com.servpp.lang.general.IConstance;
import com.servpp.lang.models.*;
import com.servpp.lang.models.app.NumericBinding;
import java.util.*;

/** Validates mathematical types without imposing the selected machine representation. */
public final class BusinessCalculationValidator {
    private final SppService service;
    private final List<String> errors = new ArrayList<>();
    private List<String> roundingWarnings;
    private List<String> migrationWarnings;
    private final Deque<Map<String, SppLocalVar>> scopes = new ArrayDeque<>();
    private int loops, switches;
    /** For-each elements that range over a top-level participant collection of the service, by element name. */
    private final Map<String, SppLocalVar> elementCollections = new HashMap<>();
    /** Locals declared by pick: aliases of collection elements that must never be reassigned. */
    private final Set<String> pickLocals = new HashSet<>();
    private boolean reportOrderingInfo = true;
    private enum Kind { NUMBER, BOOLEAN, STRING, CHAR, ENUM, OBJECT, NULL, UNKNOWN }
    public BusinessCalculationValidator(SppService service) { this.service = service; }
    public List<String> validateCondition(IExpression condition) {
        scopes.push(new HashMap<>());
        bool(condition);
        scopes.pop();
        return errors;
    }
    public List<String> validateBoundEndpoint(IExpression expression) {
        scopes.push(new HashMap<>());
        Kind kind = type(expression);
        if (kind != Kind.NUMBER && kind != Kind.NULL) error("Quantum interval endpoint must be a number or null.");
        scopes.pop(); return errors;
    }
    public List<String> validate() { return validate(true); }

    public List<String> validate(boolean reportOrderingInfo) {
        this.reportOrderingInfo = reportOrderingInfo;
        if (service.getServiceType() != IConstance.ServiceType.calculate && service.getServiceType() != IConstance.ServiceType.check && !service.isDeclaredQuantumService()) {
            error("Business implementation bodies are only allowed for calculate/check services.");
        }

        scopes.push(new HashMap<>());
        statements(service.getDeclaredJavaStatements());
        scopes.pop();
        return errors;
    }
    public List<String> collectRoundingWarnings() {
        roundingWarnings = new ArrayList<>();
        validate(false);
        return roundingWarnings;
    }

    public List<String> collectMigrationWarnings() {
        migrationWarnings = new ArrayList<>();
        validate(false);
        return migrationWarnings;
    }

    private void checkRounding(SppLocalVar target, String name, IExpression value, String compound, String source) {
        if (roundingWarnings != null && new NumericRoundingWarnings(this::resolve).needsRounding(target, value, compound)) {
            String location = source == null ? "" : source + " ";
            String effect = target.getDeclaredNumericScale() == null ? "" : " Default rounding is DOWN.";
            roundingWarnings.add(location + "Calculation " + service.getFuncName() + ": numeric target "
                    + name + " may need rounding. Declare a rounding mode." + effect);
        }
    }
    private void statements(List<IJavaStatement> statements) {
        for (IJavaStatement statement : statements) {
            if (statement instanceof OrderStatement order) { validateOrder(order); continue; }
            if (service.isDeclaredQuantumService() && !(statement instanceof IOperationExpression)
                    && !(statement instanceof CalculationServiceCall)
                    && !(statement instanceof CalculationControl) && !(statement instanceof CalculationRule)
                    && !(statement instanceof QuantumTransferStatement)
                    && (!(statement instanceof RequireStatement constraint) || !constraint.isQuantumConstraint())) {
                error("Quantum service bodies declare quantum attribute updates and check(expression) constraints."); continue;
            }
            if (statement instanceof RequireStatement constraint && constraint.isQuantumConstraint() && !service.isDeclaredQuantumService())
                error("check(expression) constraints belong to quantum service definitions.");
            if (statement instanceof QuantumTransferStatement transfer) { validateTransfer(transfer); }
            else if (statement instanceof CalculationServiceCall call) { validateCall(call); }
            else if (statement instanceof CalculationControl control) { control(control); }
            else if (statement instanceof RequireStatement require) {
                if (service.getServiceType() != IConstance.ServiceType.check && !service.isDeclaredQuantumService())
                    error("Business validation belongs in an atomic check explicitly called by a scenario; calculate cannot require.");
                bool(require.getCondition());
                if (require.getRejectionCode() != null && !enumCode(require.getRejectionCode())) {
                    String hint = "A named rejection code must be a scalar enum value. Declare an enum member.";
                    if (require.getRejectionCode() instanceof Literal literal && literal.getValue().startsWith("\"")) {
                        rule("require-enum", require.sourceLocation, hint);
                    } else {
                        error(require.sourceLocation + " [require-enum] " + hint);
                    }
                }
                if (service.isDeclaredQuantumService()) validateQuantumCondition(require.getCondition());
            }
            else if (statement instanceof CalculationRule rule) {
                bool(rule.getCondition()); scoped(rule.getWhenTrue()); scoped(rule.getWhenFalse());
            } else if (statement instanceof IOperationExpression assignment && assignment.getOperation() instanceof IAssignOperation operator) {
                if (assignment.getLeft() instanceof Reference ref && resolve(ref.getValue()) instanceof SppField field && field.isQuantum()) {
                    rule("P0-a", ((AssignExpression) assignment).sourceLocation, "Quantum assignment is forbidden. Use a -> b : x.");
                }
                if (service.isDeclaredQuantumService()) {
                    var target = assignment.getLeft() instanceof Reference reference ? resolve(reference.getValue()) : null;
                    if (!(target instanceof SppField field) || !field.isQuantum())
                        error("Quantum updates can change only quantum participant attributes.");
                }
                if (assignment.getLeft() instanceof Reference picked && !picked.getValue().contains(".")
                        && pickLocals.contains(picked.getValue()) && lookupLocal(picked.getValue()) != null) {
                    rule("PICK_REASSIGNED", ((AssignExpression) assignment).sourceLocation, "Local " + picked.getValue()
                            + " is the element a pick chose, so it cannot be assigned another value. Run spp-basic explain PICK_REASSIGNED.");
                }
                boolean local = assignment.getLeft() instanceof CalculationReference ref && lookupLocal(ref.getValue()) != null && !ref.getValue().contains(".");
                if (service.getServiceType() == IConstance.ServiceType.check && !local) { error("Check services cannot assign business attributes."); }
                Kind left = type(assignment.getLeft());
                Kind right = assignmentType(assignment.getRight(), assignment.getLeft() instanceof CalculationReference ref ? ref.field : null);
                validateEnumLiteral(assignment.getLeft(), assignment.getRight());
                boolean entranceCollection = assignment.getLeft() instanceof Reference ref
                        && service.getServiceBody().getSppLocalVarList().stream().anyMatch(parameter ->
                            parameter.getName().equals(ref.getValue()) && parameter.isParticipantCollection());
                if (!(assignment.getLeft() instanceof Reference reference) || !reference.getValue().contains(".") && !local && !entranceCollection) {
                    error("Assign a participant attribute or collection contents, not a scalar entrance participant.");
                }
                boolean absentNumericFact = left == Kind.NUMBER && right == Kind.NULL
                        && assignment.getLeft() instanceof CalculationReference ref && ref.field instanceof SppField f && !f.isQuantum();
                if (!compatible(left, right) && !absentNumericFact) { error("Assignment type mismatch: " + left + " and " + right); }
                if (left == Kind.OBJECT && right == Kind.OBJECT && assignment.getLeft().getReturnType() != null
                        && assignment.getRight().getReturnType() != null
                        && !compatibleParticipants(assignment.getRight().getReturnType(), assignment.getLeft().getReturnType())) {
                    error("Participant assignment requires the same declared object type.");
                }
                if (left == Kind.OBJECT && right == Kind.OBJECT
                        && dimensions(assignment.getLeft()) != dimensions(assignment.getRight())) {
                    error("Participant assignment requires the same collection dimension.");
                }
                String compound = operator.getAssocOperation();
                if (compound != null && left != Kind.NUMBER) { error("Compound assignment requires numeric operands."); }
                if (roundingWarnings != null && left == Kind.NUMBER && right == Kind.NUMBER
                        && assignment.getLeft() instanceof Reference ref) {
                    checkRounding(resolve(ref.getValue()), ref.getValue(), assignment.getRight(), compound,
                            assignment instanceof AssignExpression source ? source.sourceLocation : null);
                }
            }
        }
    }

    private boolean enumCode(IExpression code) {
        if (type(code) != Kind.ENUM) return false;
        if (code instanceof ConditionalExpression choice) {
            return enumCode(choice.getWhenTrue()) && enumCode(choice.getWhenFalse())
                    && choice.getWhenTrue().getReturnType() == choice.getWhenFalse().getReturnType();
        }
        if (code instanceof IOperationExpression operation && "(".equals(operation.getOperation().getOperator()))
            return enumCode(operation.getRight());
        return true;
    }

    private void validateTransfer(QuantumTransferStatement transfer) {
        if (!service.isDeclaredQuantumService() || service.getServiceType() != IConstance.ServiceType.update) {
            error("A transfer belongs to a quantum update service.");
            return;
        }
        currentTransfer = transfer;
        type(transfer.source());
        type(transfer.destination());
        if (type(transfer.amount()) != Kind.NUMBER) {
            error("A quantum transfer amount must be numeric.");
        }
        String source = transferAttribute(transfer.source());
        String destination = transferAttribute(transfer.destination());
        if (source != null && transfer.source().getValue().equals(transfer.destination().getValue())) {
            error("Self-transfer: two distinct quantum attributes are required when using the same participant.");
        }
        var scope = service.getScopeItem();
        if (scope != null && ("$state".equals(scope.getResourceId())
                || scope.hasQuantumConservationAttributes() && source != null && destination != null
                && !(service.conservesQuantumAttribute(source)
                     && service.conservesQuantumAttribute(destination)))) {
            error("Both quantum transfer endpoints must belong to the service's conserved group.");
        }
    }

    private static final java.util.Map<OrderStatement.Kind, java.util.List<String>> ORDER_REQUIRED = java.util.Map.of(
            OrderStatement.Kind.LIMIT, java.util.List.of("quantity", "price", "tif", "makerRate", "takerRate", "result"),
            OrderStatement.Kind.MARKET, java.util.List.of("takerRate", "result"),
            OrderStatement.Kind.CANCEL, java.util.List.of("order", "owner", "result"));
    private static final java.util.Map<OrderStatement.Kind, java.util.List<String>> ORDER_OPTIONAL = java.util.Map.of(
            OrderStatement.Kind.LIMIT, java.util.List.<String>of(),
            OrderStatement.Kind.MARKET, java.util.List.of("quantity", "budget"),
            OrderStatement.Kind.CANCEL, java.util.List.<String>of());

    private void orderRule(String code, String location, String message) {
        rule(code, location, message + " Run spp-basic explain " + code + ".");
    }

    /** The compile-time checks of a quantum order statement: SPP_ORDER_* (design OPEX2SPP V0.8 section 14.7). */
    private void validateOrder(OrderStatement order) {
        String where = order.sourceLocation();
        if (!service.isOrderService()) {
            orderRule("SPP_ORDER_STATEMENT_PLACE", where, "An order statement belongs only to the one-statement body of a quantum order service, not to "
                    + service.getFuncName() + ".");
            return;
        }
        normalizeOrderParticipants(order);
        var marketVar = service.getLocalVar(order.market());
        if (marketVar == null || marketVar.getArrayDimension() != 0 || !(marketVar.getType() instanceof SppClass))
            orderRule("SPP_ORDER_STATEMENT_PLACE", where, "The market after on must be a participant parameter of " + service.getFuncName()
                    + ", but " + order.market() + " is not.");
        // Clause shape.
        var required = ORDER_REQUIRED.get(order.kind());
        var allowed = new java.util.ArrayList<>(required);
        allowed.addAll(ORDER_OPTIONAL.get(order.kind()));
        var seen = new java.util.HashSet<String>();
        for (var clause : order.clauses()) {
            if (!allowed.contains(clause.name))
                orderRule("SPP_ORDER_CLAUSE_UNKNOWN", clause.sourceLocation, "A " + order.kind().name().toLowerCase() + " order has no clause "
                        + clause.name + "; its clauses are " + String.join(", ", allowed) + ".");
            else if (!seen.add(clause.name))
                orderRule("SPP_ORDER_CLAUSE_UNKNOWN", clause.sourceLocation, "Clause " + clause.name + " is written twice.");
        }
        for (String name : required) if (!seen.contains(name))
            orderRule("SPP_ORDER_CLAUSE_MISSING", where, "A " + order.kind().name().toLowerCase() + " order requires the clause " + name + ".");
        if (order.kind() == OrderStatement.Kind.MARKET && !seen.contains("quantity") && !seen.contains("budget"))
            orderRule("SPP_ORDER_CLAUSE_EXCLUSIVE", where, "A market order needs a quantity clause or a budget clause. Write at least one;"
                    + " the engine requires exactly one of them to have a value at run time.");
        // Clause types.
        for (var clause : order.clauses()) {
            if (!allowed.contains(clause.name) || clause.name.equals("result")) continue;
            if (clause.name.equals("tif")) {
                if (clause.expression == null) {
                    if (!clause.text.equals("gtc") && !clause.text.equals("ioc"))
                        orderRule("SPP_ORDER_TIF_LITERAL", clause.sourceLocation, "The tif literal " + clause.text + " is not gtc or ioc.");
                } else {
                    Kind kind = type(clause.expression);
                    var enumeration = clause.expression.getReturnType() instanceof SppEnum e ? e : null;
                    if (kind != Kind.ENUM || enumeration == null
                            || enumeration.getItems().stream().noneMatch(item -> item.getName().equals("GTC"))
                            || enumeration.getItems().stream().noneMatch(item -> item.getName().equals("IOC")))
                        orderRule("SPP_ORDER_CLAUSE_TYPE", clause.sourceLocation,
                                "The tif clause must be gtc, ioc or an enum value whose enum has the members GTC and IOC.");
                }
                continue;
            }
            Kind kind = type(clause.expression);
            boolean numeric = !clause.name.equals("order") && !clause.name.equals("owner");
            boolean ok = numeric ? kind == Kind.NUMBER : clause.name.equals("order") ? kind == Kind.STRING : kind == Kind.STRING || kind == Kind.NUMBER;
            if (!ok) orderRule("SPP_ORDER_CLAUSE_TYPE", clause.sourceLocation, "The " + clause.name + " clause must be "
                    + (numeric ? "a number" : clause.name.equals("order") ? "a String order id" : "a String or number owner")
                    + ", but " + kind.name().toLowerCase() + " was written.");
        }
        // Endpoints.
        if (!order.isCancel()) {
            SppLocalVar payOwner = orderEndpoint(order.pay(), "pay", where);
            SppLocalVar receiveOwner = orderEndpoint(order.receive(), "receive", where);
            if (payOwner != null && receiveOwner != null) {
                if (order.pay().getValue().equals(order.receive().getValue()) || payOwner == receiveOwner)
                    orderRule("SPP_ORDER_ENDPOINT", where, "The pay and receive endpoints are the same participant. Use two roles of the position,"
                            + " one for the pay account and one for the receive account.");
                else if (payOwner.getType().getName().equals(receiveOwner.getType().getName()))
                    orderRule("SPP_ORDER_ENDPOINT", where, "The pay and receive endpoints have the same participant type "
                            + payOwner.getType().getName() + ". Declare two roles over the position so the accounts are told apart.");
            }
        }
        // Result slots.
        var resultClause = order.clause("result");
        if (resultClause != null) validateOrderResult(resultClause);
    }

    /** A participant is written by short name or by type name; later steps see the short name of the parameter. */
    private String participantName(String name) {
        if (service.getLocalVar(name) != null) return name;
        var matches = service.getServiceBody().getSppLocalVarList().stream()
                .filter(local -> local.getArrayDimension() == 0 && local.getType() != null && local.getType().getName().equals(name)).toList();
        return matches.size() == 1 ? matches.get(0).getName() : name;
    }
    private void normalizeOrderParticipants(OrderStatement order) {
        order.setMarket(participantName(order.market()));
        if (order.pay() != null) { normalizeReference(order.pay()); normalizeReference(order.receive()); }
        for (var clause : order.clauses()) {
            if (clause.name.equals("result")) clause.text = participantName(clause.text);
            else if (clause.expression != null) normalizeExpression(clause.expression);
        }
    }
    private void normalizeReference(Reference reference) {
        String value = reference.getValue();
        int dot = value.indexOf('.');
        String root = dot < 0 ? value : value.substring(0, dot);
        String name = participantName(root);
        if (!name.equals(root)) reference.setValue(name + (dot < 0 ? "" : value.substring(dot)));
    }
    private void normalizeExpression(IExpression expression) {
        if (expression instanceof Reference reference) normalizeReference(reference);
        else if (expression instanceof ConditionalExpression choice) {
            normalizeExpression(choice.getCondition()); normalizeExpression(choice.getWhenTrue()); normalizeExpression(choice.getWhenFalse());
        } else if (expression instanceof CalculationFunction function) function.getArguments().forEach(this::normalizeExpression);
        else if (expression instanceof IOperationExpression operation) {
            if (operation.getLeft() != null) normalizeExpression(operation.getLeft());
            if (operation.getRight() != null) normalizeExpression(operation.getRight());
        }
    }

    private SppLocalVar orderEndpoint(Reference reference, String role, String where) {
        String[] path = reference.getValue().split("\\.");
        var participant = path.length == 2 ? service.getLocalVar(path[0]) : null;
        type(reference);
        if (participant != null && participant.getArrayDimension() == 0
                && resolve(reference.getValue()) instanceof SppField field && field.isQuantum()
                && field.getArrayDimension() == 0 && NumericBinding.isNumeric(field.getType().getName()))
            return participant;
        orderRule("SPP_ORDER_ENDPOINT", where, "The " + role + " endpoint " + reference.getValue()
                + " must be a scalar numeric quantum fact of a participant parameter.");
        return null;
    }

    private void validateOrderResult(OrderStatement.Clause clause) {
        var result = service.getLocalVar(clause.text);
        if (result == null || result.getArrayDimension() != 0 || !(result.getType() instanceof SppClass type)) {
            orderRule("SPP_ORDER_RESULT_SLOT", clause.sourceLocation, "The result " + clause.text + " must be a participant parameter of "
                    + service.getFuncName() + ".");
            return;
        }
        slot(type, "orderId", "String", clause);
        slot(type, "remaining", "decimal", clause);
        var status = type.getField("status");
        if (status == null || status.getArrayDimension() != 0 || !(status.getType() instanceof SppEnum enumeration)) {
            orderRule("SPP_ORDER_RESULT_SLOT", clause.sourceLocation, type.getName() + " needs the slot status of an enum type.");
        } else for (String member : java.util.List.of("NEW", "PARTIALLY_FILLED", "FILLED", "CANCELED", "REJECTED"))
            if (enumeration.getItems().stream().noneMatch(item -> item.getName().equals(member)))
                orderRule("SPP_ORDER_RESULT_SLOT", clause.sourceLocation, "The status enum " + enumeration.getName() + " lacks the member " + member + ".");
        var fills = type.getField("fills");
        if (fills == null || fills.getArrayDimension() != 1 || !(fills.getType() instanceof SppClass fill)) {
            orderRule("SPP_ORDER_RESULT_SLOT", clause.sourceLocation, type.getName() + " needs the slot fills, a collection of fill participants.");
        } else {
            for (String name : java.util.List.of("price", "quantity", "amount", "fee")) slot(fill, name, "decimal", clause);
            slot(fill, "feeAsset", "String", clause);
        }
    }

    private void slot(SppClass type, String name, String kind, OrderStatement.Clause clause) {
        var field = type.getField(name);
        boolean ok = field != null && field.getArrayDimension() == 0 && field.getType() != null
                && (kind.equals("decimal") ? NumericBinding.isNumeric(field.getType().getName()) : field.getType().getName().equals(kind));
        if (!ok) orderRule("SPP_ORDER_RESULT_SLOT", clause.sourceLocation, type.getName() + " needs the slot " + name
                + " of type " + (kind.equals("decimal") ? "a number" : kind) + ".");
    }

    private String transferAttribute(Reference reference) {
        String[] path = reference.getValue().split("\\.");
        var participant = resolve(path[0]);
        // A loop transfer keeps its lock set known: the only locals an endpoint may name are the elements of a
        // for-each over a participant collection parameter, whose positions the transaction locks up front.
        if (lookupLocal(path[0]) != null && !elementCollections.containsKey(path[0])) {
            rule("SPP_QUANTUM_LOOP_ENDPOINT", locationOf(reference), "Transfer endpoint " + reference.getValue()
                    + " is a local value, so the positions the transaction must lock cannot be known up front. Name a participant"
                    + " parameter or an element of a for-each over a participant collection parameter. Run spp-basic explain SPP_QUANTUM_LOOP_ENDPOINT.");
            return null;
        }
        if (path.length == 2 && participant != null && participant.getArrayDimension() == 0
                && resolve(reference.getValue()) instanceof SppField field && field.isQuantum()
                && field.getArrayDimension() == 0 && NumericBinding.isNumeric(field.getType().getName())) {
            return participant.getType().getName() + "." + path[1];
        }
        error("A quantum transfer endpoint must be a scalar quantum parameter attribute: " + reference.getValue());
        return null;
    }
    private void validateCall(CalculationServiceCall call) {
        var unit = call.domain.getSppClass(com.servpp.lang.general.NameUtil.firstToLowerCase(call.name, false));
        if (!(unit instanceof SppService target)) {
            String operation = call.domain.implicitCrudOperation(call.name);
            if (operation == null) error(call.sourceLocation + " Unknown calculation service " + call.name);
            else rejectCall(call, operation.equals("find"));
            return;
        }
        call.callee = target;
        if (service.getServiceType() != IConstance.ServiceType.calculate || target instanceof SppScenario
                || target.getServiceType() != IConstance.ServiceType.calculate || target.isQuantumService()) {
            rejectCall(call, target.getServiceType() == IConstance.ServiceType.query);
            return;
        }
        if (call.implicit && call.arguments.isEmpty()) {
            for (var parameter : target.getServiceBody().getSppLocalVarList()) {
                var matches = SharedPlayerBinding.candidates(call.domain,
                        service.getServiceBody().getSppLocalVarList(), parameter);
                if (matches.size() != 1) { error("Calculation participant binding missing or ambiguous: " + parameter.getType().getName()); return; }
                call.arguments.add(matches.get(0).getName());
            }
        }
        if (call.arguments.size() != target.getServiceBody().getSppLocalVarList().size()) { error("Calculation participant count mismatch: " + call.name); return; }
        call.resolvedArguments.clear();
        call.roleBindings.clear();
        for (int i=0; i<call.arguments.size(); i++) {
            String path = call.arguments.get(i);
            var actual = resolve(path); var expected = target.getServiceBody().getSppLocalVarList().get(i);
            if (!SharedPlayerBinding.exact(actual, expected)) {
                var binding = SharedPlayerBinding.resolve(call.domain, actual, expected);
                if (binding == null) error("Calculation participant mismatch: " + path);
                else call.roleBindings.put(i, binding);
            }
            var reference = new CalculationReference(); reference.setValue(path); reference.field = actual;
            reference.local = lookupLocal(path) != null; reference.root = reference.local ? lookupLocal(path) : service.getLocalVar(path.split("\\.")[0]);
            if (actual != null) reference.setReturnType(actual.getType());
            call.resolvedArguments.add(reference);
        }
    }

    private void rejectCall(CalculationServiceCall call, boolean query) {
        if (query && (loops > 0 || service.getServiceType() == IConstance.ServiceType.calculate)) {
            rule("data-access", call.sourceLocation, (loops > 0 ? "Query inside a loop" : "Calculate invokes a query")
                    + ": " + call.name + ". Read the set with an array query in the scenario and loop in a calculate.");
        } else {
            rule("service-call", call.sourceLocation, "Calculate can only call calculate: " + call.name
                    + ". Call it from the scenario instead; scenarios are front-end entries.");
        }
    }

    private void validateQuantumCondition(IExpression expression) {
        var references = new java.util.ArrayList<Reference>(); collectConstraintReferences(expression, references);
        boolean quantum = false;
        for (var reference : references) {
            var field = resolve(reference.getValue());
            if (field instanceof SppField f && f.isQuantum()) quantum = true;
            else if (field != null && reference.getValue().contains(".")) {
                var root = service.getLocalVar(reference.getValue().split("\\.")[0]);
                if (root == null || !(root.getType().getType() == IConstance.CompilationUnitType.contract
                        || root.getType() instanceof SppClass externalContract
                        && externalContract.getReferenceSourceKind() == IConstance.CompilationUnitType.contract))
                    error("Quantum check can constrain only quantum attributes; thresholds may come from contracts: " + reference.getValue());
            }
        }
        if (!quantum) error("Quantum check must reference a quantum attribute");
    }
    private void collectConstraintReferences(IExpression expression, java.util.List<Reference> result) {
        if (expression instanceof Reference reference) result.add(reference);
        if (expression instanceof IOperationExpression operation) {
            if (operation.getLeft()!=null) collectConstraintReferences(operation.getLeft(), result);
            if (operation.getRight()!=null) collectConstraintReferences(operation.getRight(), result);
        }
        if (expression instanceof ConditionalExpression conditional) {
            collectConstraintReferences(conditional.getCondition(), result);
            collectConstraintReferences(conditional.getWhenTrue(), result);
            collectConstraintReferences(conditional.getWhenFalse(), result);
        }
        if (expression instanceof CalculationFunction function)
            function.getArguments().forEach(arg -> collectConstraintReferences(arg,result));
    }

    private SppLocalVar lookupLocal(String path) {
        String root = path.split("\\.")[0];
        for (var scope : scopes) { if (scope.containsKey(root)) { return scope.get(root); } }
        return null;
    }
    private void declare(SppLocalVar local) {
        if (lookupLocal(local.getName()) != null || service.getLocalVar(local.getName()) != null) {
            error("Duplicate local variable " + local.getName());
        }
        scopes.peek().put(local.getName(), local);
        elementCollections.remove(local.getName());
        pickLocals.remove(local.getName());
    }
    private void pick(CalculationControl pick) {
        String where = pick.sourceLocation == null ? "" : pick.sourceLocation;
        type(pick.condition);
        SppLocalVar collection = pick.condition instanceof CalculationReference ref ? ref.field : null;
        if (collection == null || collection.getArrayDimension() != 1 || !(collection.getType() instanceof SppClass element)
                || collection.getType() instanceof SppService || collection.getType().getType() == null) {
            rule("PICK_COLLECTION", where, "pick takes a one-dimensional participant collection, not " + pick.collectionName
                    + ". Run spp-basic explain PICK_COLLECTION.");
            declare(pick.local); pickLocals.add(pick.local.getName()); return;
        }
        if (!collection.getType().getName().equals(pick.local.getType().getName())) {
            rule("PICK_COLLECTION", where, "pick " + pick.collectionName + " yields " + collection.getType().getName()
                    + " elements, so the local must be declared as " + collection.getType().getName() + ", not "
                    + pick.local.getType().getName() + ". Run spp-basic explain PICK_COLLECTION.");
        }
        scopes.push(new HashMap<>());
        var hidden = new SppLocalVar(collection.getType(), CalculationControl.PICK_ELEMENT);
        scopes.peek().put(hidden.getName(), hidden);
        Set<String> seen = new HashSet<>();
        for (var key : pick.pickKeys) {
            var field = element.getField(key.field());
            if (!seen.add(key.field())) {
                rule("PICK_KEY", where, "pick keys on " + key.field() + " twice. Run spp-basic explain PICK_KEY.");
            } else if (field == null || field.getArrayDimension() != 0 || field.isQuantum()
                    || field.getType() == null || !(NumericBinding.isNumeric(field.getType().getName())
                        || Set.of("String", "boolean", "char").contains(field.getType().getName())
                        || field.getType() instanceof SppEnum)) {
                rule("PICK_KEY", where, "pick key " + key.field() + " is not a scalar fact of " + element.getName()
                        + " (number, String, boolean, char or enum). Run spp-basic explain PICK_KEY.");
            } else {
                int before = errors.size();
                Kind left = type(key.match().getLeft()), right = type(key.value());
                boolean nullKey = right == Kind.NULL;
                if (nullKey || !compatible(left, right) && !compatible(right, left)) {
                    rule("PICK_KEY", where, "pick key " + key.field() + " compares " + left.name().toLowerCase(Locale.ROOT)
                            + " with " + right.name().toLowerCase(Locale.ROOT) + ". Run spp-basic explain PICK_KEY.");
                } else {
                    validateEnumLiteral(key.match().getLeft(), key.value());
                    validateEnumLiteral(key.value(), key.match().getLeft());
                    if (errors.size() == before) type(key.match());
                }
            }
        }
        scopes.pop();
        declare(pick.local);
        pickLocals.add(pick.local.getName());
        if (pick.condition instanceof CalculationReference ref && !ref.getValue().contains(".")
                && service.getLocalVar(ref.getValue()) == collection)
            elementCollections.put(pick.local.getName(), collection);
    }
    private void scoped(List<IJavaStatement> body) {
        scopes.push(new HashMap<>()); statements(body); scopes.pop();
    }
    private void control(CalculationControl control) {
        switch (control.kind) {
            case BLOCK -> scoped(control.body);
            case LOCAL -> {
                if (control.condition != null) {
                    Kind actual = assignmentType(control.condition, control.local);
                    CalculationReference target = new CalculationReference(); target.setReturnType(control.local.getType());
                    validateEnumLiteral(target, control.condition);
                    String name = control.local.getType().getName();
                    Kind expected = control.local.getArrayDimension() > 0 ? Kind.OBJECT : NumericBinding.isNumeric(name) ? Kind.NUMBER : switch (name) {
                        case "boolean" -> Kind.BOOLEAN; case "String" -> Kind.STRING; case "char" -> Kind.CHAR;
                        default -> control.local.getType() instanceof SppEnum ? Kind.ENUM : Kind.OBJECT;
                    };
                    if (!compatible(expected, actual)) { error("Local initializer type mismatch for " + control.local.getName()); }
                    if (expected == Kind.NUMBER && actual == Kind.NUMBER)
                        checkRounding(control.local, control.local.getName(), control.condition, null, control.sourceLocation);
                    if (expected == Kind.OBJECT && actual == Kind.OBJECT && control.condition.getReturnType() != null
                            && !compatibleParticipants(control.condition.getReturnType(), control.local.getType())) {
                        error("Local initializer requires the same participant type.");
                    }
                    if (expected == Kind.OBJECT && actual == Kind.OBJECT
                            && control.local.getArrayDimension() != dimensions(control.condition)) {
                        error("Local initializer requires the same collection dimension.");
                    }
                }
                declare(control.local); statements(control.body);
            }
            case PICK -> pick(control);
            case WHILE, FOR, EACH -> {
                scopes.push(new HashMap<>()); statements(control.init);
                if (control.kind == CalculationControl.Kind.EACH) {
                    type(control.condition);
                    SppLocalVar collection = control.condition instanceof CalculationReference ref ? ref.field : null;
                    if (collection == null || collection.getArrayDimension() != 1) {
                        error("Enhanced for requires a one-dimensional participant collection.");
                    } else if (!compatibleParticipants(collection.getType(), control.local.getType())
                            && !(NumericBinding.isNumeric(collection.getType().getName()) && NumericBinding.isNumeric(control.local.getType().getName()))) {
                        error("Enhanced for element type mismatch.");
                    }
                    declare(control.local);
                    if (collection != null && control.condition instanceof CalculationReference ref
                            && !ref.getValue().contains(".") && service.getLocalVar(ref.getValue()) == collection)
                        elementCollections.put(control.local.getName(), collection);
                } else if (control.condition != null) { bool(control.condition); }
                loops++; statements(control.body); statements(control.update); loops--;
                elementCollections.remove(control.local == null ? "" : control.local.getName());
                scopes.pop();
            }
            case SWITCH -> {
                Kind selector = type(control.condition);
                if (!Set.of(Kind.NUMBER, Kind.STRING, Kind.CHAR, Kind.ENUM).contains(selector)) { error("Unsupported switch selector type."); }
                Set<String> labels = new HashSet<>(); boolean hasDefault = false;
                scopes.push(new HashMap<>()); switches++;
                for (IJavaStatement caseStatement : control.body) {
                    CalculationControl entry = (CalculationControl) caseStatement;
                    if (entry.condition == null) {
                        if (hasDefault) { error("Duplicate switch default."); } hasDefault = true;
                    } else {
                        if (selector == Kind.ENUM && entry.condition instanceof Reference label
                                && control.condition.getReturnType() instanceof SppEnum enumeration) {
                            String labelName = label.getValue();
                            var itemValue = enumeration.getItems().stream().filter(item -> item.getName().equals(labelName)
                                    || (enumeration.getName() + "." + item.getName()).equals(labelName)).findFirst();
                            if (itemValue.isPresent()) {
                                var item = itemValue.get(); Literal value = new Literal();
                                value.setValue("\"" + item.getWireValue() + "\""); entry.condition = value;
                            }
                        }
                        if (selector == Kind.NUMBER && entry.condition instanceof IOperationExpression sign
                                && sign.getLeft() == null && sign.getRight() instanceof Literal literal
                                && Set.of("+", "-").contains(sign.getOperation().getOperator())) {
                            Literal value = new Literal(); value.setValue(sign.getOperation().getOperator() + literal.getValue()); entry.condition = value;
                        }
                        if (!(entry.condition instanceof Literal) && !(entry.condition instanceof EnumValue)) { error("Switch case requires a literal or enum constant."); }
                        if (!compatible(selector, type(entry.condition))) { error("Switch case type mismatch."); }
                        validateEnumLiteral(control.condition, entry.condition);
                        if (entry.condition instanceof Literal || entry.condition instanceof EnumValue) {
                            String key = entry.condition instanceof Literal literal ? literal.getValue()
                                    : "\"" + ((EnumValue) entry.condition).getValue() + "\"";
                            if (selector == Kind.ENUM && key.startsWith("\"")
                                    && control.condition.getReturnType() instanceof SppEnum enumeration) {
                                var item = enumeration.getWireItem(key.substring(1, key.length() - 1));
                                if (item != null) key = "\"" + item.getWireValue() + "\"";
                            }
                            if (selector == Kind.NUMBER) {
                                try { key = new java.math.BigDecimal(NumericJavaRenderer.normalizeLiteral(key)).stripTrailingZeros().toPlainString(); }
                                catch (NumberFormatException ignored) { }
                            }
                            if (!labels.add(key)) { error("Duplicate switch case " + key); }
                        }
                    }
                    statements(entry.body);
                }
                switches--; scopes.pop();
            }
            case BREAK -> { if (loops == 0 && switches == 0) { error("break requires an enclosing loop or switch."); } }
            case CONTINUE -> { if (loops == 0) { error("continue requires an enclosing loop."); } }
            default -> { }
        }
    }
    private void bool(IExpression value) {
        Kind kind = type(value);
        if (kind == Kind.OBJECT && value instanceof CalculationReference ref
                && ref.field != null && ref.field.getArrayDimension() == 0) return;
        if (kind != Kind.BOOLEAN) error("Rule/require condition must be boolean or an identified scalar scenario participant.");
    }
    private boolean compatible(Kind a, Kind b) {
        return a == b || a == Kind.UNKNOWN || b == Kind.UNKNOWN || a == Kind.ENUM && b == Kind.STRING
                || b == Kind.NULL && (a == Kind.OBJECT || a == Kind.STRING || a == Kind.ENUM);
    }
    private Kind assignmentType(IExpression value, SppLocalVar target) {
        if (BlankLiteral.unwrap(value) instanceof BlankLiteral blank) {
            if (target == null || target.getArrayDimension() != 0 || !"String".equals(target.getType().getName()))
                error("BLANK requires a scalar String target.");
            else {
                try { blank.write(target, "participant"); }
                catch (IllegalArgumentException invalid) { error(invalid.getMessage()); }
            }
            return Kind.STRING;
        }
        return type(value);
    }

    private Kind type(IExpression value) {
        if (value instanceof BlankLiteral) {
            error("BLANK requires assignment to or comparison with a scalar String.");
            return Kind.UNKNOWN;
        }
        if (value instanceof EnumValue) return Kind.ENUM;
        if (value instanceof EnumConstruction construction) {
            Kind code = type(construction.getCode());
            if (code != Kind.STRING) {
                error("Enum " + construction.getReturnType().getName() + " requires one scalar String argument.");
            }
            return Kind.ENUM;
        }
        if (value instanceof ParticipantConstruction construction) {
            if (service.isDeclaredQuantumService()) error("Quantum services cannot construct participants.");
            if (service instanceof SppScenario) {
                error("Scenario cannot construct participants or participant collections; create them in an atomic service.");
            }
            for (IExpression element : construction.getElements()) {
                Kind kind=type(element);
                if (kind != Kind.NULL && (kind != Kind.OBJECT || dimensions(element) != 0 || element.getReturnType() == null
                        || !construction.getReturnType().getName().equals(element.getReturnType().getName()))) {
                    error("Participant collection elements require the declared scalar object type.");
                }
            }
            return Kind.OBJECT;
        }
        if (value instanceof Reference reference) {
            if (!(service instanceof SppScenario) && (reference.getValue().startsWith("ResultInfo")
                    || reference.getValue().contains(".resultInfo")))
                error("System result information is only accessible inside scenarios.");
            SppLocalVar field = resolve(reference.getValue());
            if (reference instanceof CalculationReference ref) {
                ref.field = field; ref.root = lookupLocal(reference.getValue()); ref.local = ref.root != null;
                ref.collectionLength = field != null && "$collectionLength".equals(field.getName());
                if (ref.root == null) { ref.root = service.getLocalVar(reference.getValue().split("\\.")[0]); }
            }
            if (field == null || field.getType() == null) { error("Undefined participant attribute " + reference.getValue()); return Kind.UNKNOWN; }
            reference.setReturnType(field.getType());
            if (field.getArrayDimension() != 0) { return Kind.OBJECT; }
            String name = field.getType().getName();
            if (NumericBinding.isNumeric(name)) { return Kind.NUMBER; }
            if (name.equals("boolean")) { return Kind.BOOLEAN; }
            if (name.equals("String")) { return Kind.STRING; }
            if (name.equals("char")) { return Kind.CHAR; }
            if (field.getType() instanceof SppEnum) { return Kind.ENUM; }
            return Kind.OBJECT;
        }
        if (value instanceof Literal literal) {
            String text = literal.getValue();
            if (text.equals("true") || text.equals("false")) { return Kind.BOOLEAN; }
            if (text.equals("null")) { return Kind.NULL; }
            if (text.startsWith("\"")) { return Kind.STRING; }
            if (text.startsWith("'")) { return Kind.CHAR; }
            return Kind.NUMBER;
        }
        if (value instanceof ConditionalExpression conditional) {
            bool(conditional.getCondition());
            Kind a = type(conditional.getWhenTrue()), b = type(conditional.getWhenFalse());
            if (!compatible(a, b) && !compatible(b, a)) { error("Conditional branches must have compatible types."); }
            conditional.setReturnType(conditional.getWhenTrue().getReturnType() != null
                    ? conditional.getWhenTrue().getReturnType() : conditional.getWhenFalse().getReturnType());
            return a == Kind.NULL ? b : a;
        }
        if (value instanceof CalculationFunction function) {
            if (service instanceof SppScenario && Set.of("copy", "append").contains(function.getName())) {
                error("Scenario cannot construct participant facts using " + function.getName() + "; use an atomic service.");
            }
            if (function.getName().equals("append")) {
                if (function.getArguments().size() != 2) { error("append requires a collection and one participant."); return Kind.UNKNOWN; }
                IExpression collection = function.getArguments().get(0), element = function.getArguments().get(1);
                Kind a = type(collection), b = type(element);
                if (a != Kind.OBJECT || b != Kind.OBJECT || dimensions(collection) != 1 || dimensions(element) != 0
                        || !(collection.getReturnType() instanceof SppClass) || collection.getReturnType() instanceof SppService
                        || element.getReturnType() == null || !compatibleParticipants(element.getReturnType(), collection.getReturnType())) {
                    error("append requires a one-dimensional collection and a participant of its element type.");
                }
                function.setReturnType(collection.getReturnType()); return Kind.OBJECT;
            }
            if (function.getName().equals("sameFacts")) {
                if (function.getArguments().size() != 2) {
                    error("sameFacts requires two participants or ordered participant collections."); return Kind.UNKNOWN;
                }
                IExpression left = function.getArguments().get(0), right = function.getArguments().get(1);
                Kind leftKind = type(left), rightKind = type(right);
                if (leftKind != Kind.OBJECT || rightKind != Kind.OBJECT
                        || !(left.getReturnType() instanceof SppClass) || left.getReturnType() instanceof SppService
                        || !(right.getReturnType() instanceof SppClass) || right.getReturnType() instanceof SppService
                        || !left.getReturnType().getName().equals(right.getReturnType().getName())
                        || dimensions(left) != dimensions(right)) {
                    error("sameFacts requires the same declared participant type and collection dimensions.");
                }
                return Kind.BOOLEAN;
            }
            if (function.getName().equals("copy")) {
                if (function.getArguments().size() != 1) { error("copy requires one participant or collection argument."); return Kind.UNKNOWN; }
                IExpression source = function.getArguments().get(0);
                Kind kind = type(source);
                if (kind != Kind.OBJECT && kind != Kind.NULL) { error("copy requires a participant or collection."); }
                function.setReturnType(source.getReturnType());
                return kind;
            }
            if (Set.of("isAsciiDigits", "parseUnsignedInteger").contains(function.getName())) {
                if (function.getArguments().size() != 1) { error(function.getName() + " requires one String argument."); }
                for (IExpression argument : function.getArguments()) {
                    Kind kind = type(argument);
                    if ((kind != Kind.STRING && kind != Kind.NULL) || dimensions(argument) != 0) {
                        error(function.getName() + " requires one scalar String argument.");
                    }
                }
                return function.getName().equals("isAsciiDigits") ? Kind.BOOLEAN : Kind.NUMBER;
            }
            if (function.getName().equals("addUtcMonths")) {
                if (function.getArguments().size() != 2) error("addUtcMonths requires epoch seconds and calendar months.");
                for (IExpression argument : function.getArguments()) {
                    if (type(argument) != Kind.NUMBER) error("addUtcMonths requires numeric arguments.");
                }
                return Kind.NUMBER;
            }
            if (Set.of("isGregorianDate", "dateYear", "dateMonth", "dateDay", "dateEpochDay").contains(function.getName())) {
                if (function.getArguments().size() != 1) { error(function.getName() + " requires one encoded date."); }
                for (IExpression argument : function.getArguments()) {
                    if (type(argument) != Kind.NUMBER) { error("Gregorian date representation must be numeric."); }
                }
                return function.getName().equals("isGregorianDate") ? Kind.BOOLEAN : Kind.NUMBER;
            }
            if (!Set.of("abs", "min", "max", "roundHalfUp", "roundHalfEven", "roundDown", "roundUp", "floor", "ceil")
                    .contains(function.getName())) { error("Unknown business function " + function.getName()); }
            int expected = Set.of("abs", "floor", "ceil").contains(function.getName()) ? 1 : 2;
            if (function.getArguments().size() != expected) { error(function.getName() + " requires " + expected + " arguments."); }
            for (IExpression argument : function.getArguments()) {
                if (type(argument) != Kind.NUMBER) { error(function.getName() + " requires numeric arguments."); }
            }
            return Kind.NUMBER;
        }
        IOperationExpression operation = (IOperationExpression) value;
        String operator = operation.getOperation().getOperator();
        if (operator.equals("(")) {
            Kind kind = type(operation.getRight());
            ((Expression)value).setReturnType(operation.getRight().getReturnType()); return kind;
        }
        if (operator.equals("!")) { bool(operation.getRight()); return Kind.BOOLEAN; }
        if (Set.of("==", "!=").contains(operator)) {
            var left = BlankLiteral.unwrap(operation.getLeft());
            var right = BlankLiteral.unwrap(operation.getRight());
            if (left instanceof BlankLiteral || right instanceof BlankLiteral) {
                if (type(left instanceof BlankLiteral ? right : left) != Kind.STRING)
                    error("BLANK comparison requires a scalar String.");
                return Kind.BOOLEAN;
            }
        }
        if (operator.equals("&&") || operator.equals("||")) {
            bool(operation.getLeft()); bool(operation.getRight());
            return Kind.BOOLEAN;
        }
        if (OperationExpression.isOrderingOperator(operator)) {
            validateOrdering((OperationExpression) operation, operator);
            return Kind.BOOLEAN;
        }
        Kind right = type(operation.getRight());
        Kind left = operation.getLeft() == null ? right : type(operation.getLeft());
        if (Set.of("==", "!=").contains(operator)) {
            validateEnumLiteral(operation.getLeft(), operation.getRight());
            validateEnumLiteral(operation.getRight(), operation.getLeft());
            boolean boxedNullComparison = left == Kind.NULL && nullableReference(operation.getRight())
                    || right == Kind.NULL && nullableReference(operation.getLeft());
            if (!boxedNullComparison && !compatible(left, right) && !compatible(right, left)) { error("Equality operands have incompatible types."); }
            return Kind.BOOLEAN;
        }
        if (operator.equals("+") && left == Kind.STRING && right == Kind.STRING) {
            ((Expression)value).setReturnType(operation.getLeft().getReturnType());
            return Kind.STRING;
        }
        if (left != Kind.NUMBER || right != Kind.NUMBER) { error("Operator " + operator + " requires numeric operands."); }
        return Kind.NUMBER;
    }

    private void validateOrdering(OperationExpression operation, String operator) {
        IExpression lhs = BlankLiteral.unwrap(operation.getLeft());
        IExpression rhs = BlankLiteral.unwrap(operation.getRight());
        Kind left = orderingOperand(lhs);
        Kind right = orderingOperand(rhs);
        operation.ordering = null;
        if (left == Kind.NUMBER && right == Kind.NUMBER) return;
        if (left == Kind.STRING && right == Kind.STRING) {
            operation.ordering = OperationExpression.Ordering.TEXT;
            return;
        }
        if (left == Kind.ENUM && right == Kind.ENUM && lhs.getReturnType() == rhs.getReturnType()) {
            operation.ordering = OperationExpression.Ordering.ENUM;
            if (reportOrderingInfo && operation.getOperatorLocation() != null) {
                com.servpp.lang.lint.CompilerDiagnostics.info("SPP_ENUM_ORDER_COMPARE", operation.getOperatorLocation(),
                        "ordering by enum declaration order; confirm the order is intended");
            }
            return;
        }
        var location = operation.getOperatorLocation();
        String source = location == null ? "" : location.file() + ":" + location.line() + ":" + location.column() + " ";
        error(source + "Operator " + operator + " cannot order " + orderingType(lhs, left) + " and "
                + orderingType(rhs, right) + ". Use two numbers, two scalar strings, or two values of the same enum type.");
    }

    private Kind orderingOperand(IExpression expression) {
        if (expression instanceof BlankLiteral) return Kind.STRING;
        if (expression instanceof ConditionalExpression conditional) {
            bool(conditional.getCondition());
            IExpression yes = BlankLiteral.unwrap(conditional.getWhenTrue());
            IExpression no = BlankLiteral.unwrap(conditional.getWhenFalse());
            Kind left = orderingOperand(yes), right = orderingOperand(no);
            conditional.setReturnType(left == Kind.NULL ? no.getReturnType() : yes.getReturnType());
            if (left == Kind.NULL && (right == Kind.STRING || right == Kind.ENUM)) return right;
            if (right == Kind.NULL && (left == Kind.STRING || left == Kind.ENUM)) return left;
            return left == right && (left != Kind.ENUM || yes.getReturnType() == no.getReturnType())
                    ? left : Kind.UNKNOWN;
        }
        return type(expression);
    }

    private String orderingType(IExpression expression, Kind kind) {
        return kind == Kind.ENUM ? expression.getReturnType().getName() : kind.name().toLowerCase(Locale.ROOT);
    }

    private boolean nullableReference(IExpression value) {
        if (!(value instanceof Reference reference)) { return false; }
        SppLocalVar field = resolve(reference.getValue());
        return field != null && (reference.getValue().contains(".") || field.getArrayDimension() > 0
                || !Set.of("short", "int", "long", "float", "double", "boolean", "char").contains(field.getJavaType()));
    }

    private int dimensions(IExpression value) {
        if (value instanceof ParticipantConstruction construction) { return construction.isCollection() ? 1 : 0; }
        if (value instanceof Reference reference) {
            SppLocalVar field = resolve(reference.getValue()); return field == null ? 0 : field.getArrayDimension();
        }
        if (value instanceof CalculationFunction function && Set.of("copy", "append").contains(function.getName()) && !function.getArguments().isEmpty()) {
            return dimensions(function.getArguments().get(0));
        }
        if (value instanceof ConditionalExpression conditional) { return dimensions(conditional.getWhenTrue()); }
        return 0;
    }

    private SppLocalVar resolve(String path) {
        String[] parts = path.split("\\.");
        SppLocalVar current = lookupLocal(path);
        if (current == null) { current = service.getLocalVar(parts[0]); }
        if (current == null && parts.length == 1) current = service.getBusinessConstant(path);
        for (int i = 1; i < parts.length && current != null; i++) {
            if (current.getArrayDimension() == 1 && "length".equals(parts[i]) && i == parts.length - 1)
                return new SppLocalVar(new SppCompilationUnit("int"), "$collectionLength");
            current = current.getArrayDimension() == 0 && current.getType() instanceof SppClass cls ? cls.getField(parts[i]) : null;
        }
        return current;
    }
    private boolean compatibleParticipants(SppCompilationUnit source, SppCompilationUnit target) {
        return source.getName().equals(target.getName()) || source instanceof SppClass from && target instanceof SppClass to
                && SharedPlayerBinding.resolve(service.getDeclaringDomain(), from, to) != null;
    }

    private void validateEnumLiteral(IExpression reference, IExpression value) {
        if (reference == null || !(reference.getReturnType() instanceof SppEnum enumeration)) { return; }
        if (value != null && value.getReturnType() instanceof SppEnum other) {
            if (!enumeration.getName().equals(other.getName())) {
                error("Enum type mismatch: " + enumeration.getName() + " and " + other.getName());
            }
            return;
        }
        if (!(value instanceof Literal literal) || !literal.getValue().startsWith("\"")) {
            if (type(value) == Kind.STRING) { error("Enum values require a declared string literal."); }
            return;
        }
        String text = literal.getValue();
        String unquoted = text.substring(1, text.length() - 1);
        if (enumeration.getWireItem(unquoted) == null) {
            error("Unknown value " + text + " for enum " + enumeration.getName());
        }
    }
    private String locationOf(Reference reference) {
        return currentTransfer == null || currentTransfer.sourceLocation() == null ? "" : currentTransfer.sourceLocation();
    }
    private QuantumTransferStatement currentTransfer;
    private void rule(String rule, String location, String message) {
        String diagnostic = location + " [" + rule + "] " + message;
        if ((rule.equals("require-enum") || rule.equals("P0-a"))
                && "warning".equals(System.getProperty("spp.rule." + rule))) {
            if (migrationWarnings != null) migrationWarnings.add(diagnostic);
        } else {
            error(diagnostic);
        }
    }
    private void error(String message) { errors.add("Business calculation " + service.getName() + ": " + message); }
}
