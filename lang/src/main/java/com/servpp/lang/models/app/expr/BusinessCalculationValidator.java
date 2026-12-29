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
    private final Map<SppLocalVar, ProjectionDefaults> projectionDefaults = new LinkedHashMap<>();
    private record ProjectionDefaults(int depth, String location, Set<String> fields) { }
    private int loops, switches;
    private final Deque<ArrayExpression> filters = new ArrayDeque<>();
    private final Deque<Set<String>> iterated = new ArrayDeque<>();
    /** For-each elements that range over a top-level participant collection of the service, by element name. */
    private final Map<String, SppLocalVar> elementCollections = new HashMap<>();
    /** Locals declared by pick: aliases of collection elements that must never be reassigned. */
    private final Set<String> pickLocals = new HashSet<>();
    private final Set<SppLocalVar> graphLocals = Collections.newSetFromMap(new IdentityHashMap<>());
    private boolean reportOrderingInfo = true;
    private enum Kind { NUMBER, BOOLEAN, STRING, CHAR, ENUM, OBJECT, NULL, DATE, QUANTITY, SPAN, INSTANT, INSTANT_SPAN, UNKNOWN }
    public BusinessCalculationValidator(SppService service) { this.service = service; }
    public List<String> validateTakeValue(SppField target, IExpression value) {
        scopes.push(new HashMap<>());
        var destination = new CalculationReference();
        destination.setValue("$sppTakeTarget." + target.getName());
        Kind expected = type(destination);
        Kind actual = assignmentType(value, target);
        validateEnumLiteral(destination, value);
        if (!compatible(expected, actual) || actual != Kind.NULL && target.getArrayDimension() != dimensions(value)
                || expected == Kind.OBJECT && actual == Kind.OBJECT && target.getType() != value.getReturnType()) {
            error("Take expression must match the declared fact type of " + target.getName() + ".");
        }
        scopes.pop();
        return errors;
    }
    public List<String> validateCondition(IExpression condition) {
        scopes.push(new HashMap<>());
        bool(condition);
        scopes.pop();
        return errors;
    }
    /** Scenario loop variables in scope of a scenario condition: participants of the loop body, not locals. */
    private Map<String, SppLocalVar> loopParticipants = Map.of();
    public List<String> validateCondition(IExpression condition, Map<String, SppLocalVar> loopVariables) {
        loopParticipants = loopVariables;
        try { return validateCondition(condition); } finally { loopParticipants = Map.of(); }
    }
    private SppLocalVar participant(String name) {
        SppLocalVar declared = service.getLocalVar(name);
        return declared == null ? loopParticipants.get(name) : declared;
    }
    public List<String> validateBoundEndpoint(IExpression expression) {
        scopes.push(new HashMap<>());
        Kind kind = type(expression);
        if (kind != Kind.NUMBER && kind != Kind.NULL) error("Quantum interval endpoint must be a number or null.");
        scopes.pop(); return errors;
    }
    /**
     * Endpoint of a bound on a collection participant: {@code accounts.balance: [accounts.floor, null]} reads the
     * numeric field of the member being checked. Returns the errors; sets {@code perMember} through the caller's flag.
     */
    public List<String> validateBoundEndpoint(IExpression expression, com.servpp.lang.models.QuantumCallBound bound, boolean minimum) {
        if (bound.participant != null && bound.participant.getArrayDimension() == 1
                && bound.participant.getType() instanceof SppClass element) {
            boolean[] found = {false};
            memberReferences(expression, bound.participantPath, element, found);
            if (minimum) bound.perMemberMinimum = found[0]; else bound.perMemberMaximum = found[0];
        }
        return validateBoundEndpoint(expression);
    }

    private void memberReferences(IExpression expression, String path, SppClass element, boolean[] found) {
        switch (expression) {
            case null -> { }
            case CalculationReference reference -> {
                String prefix = path + ".";
                String value = reference.getValue();
                if (value.startsWith(prefix) && value.indexOf('.', prefix.length()) < 0) {
                    String name = value.substring(prefix.length());
                    SppLocalVar field = element.getField(name);
                    if (field == null || field.getArrayDimension() != 0)
                        error("Bound endpoint " + value + ": " + element.getName() + " has no scalar field " + name + ".");
                    else if (!NumericBinding.isNumeric(field.getType().getName()))
                        error("Bound endpoint " + value + ": field " + name + " of " + element.getName() + " is not numeric.");
                    else {
                        reference.boundMemberField = field;
                        reference.setValue(name);
                        found[0] = true;
                    }
                }
            }
            case ConditionalExpression choice -> {
                memberReferences(choice.getCondition(), path, element, found);
                memberReferences(choice.getWhenTrue(), path, element, found);
                memberReferences(choice.getWhenFalse(), path, element, found);
            }
            case CalculationFunction function -> {
                var qualified = function.qualifiedReference;
                String prefix = path + ".";
                if (qualified != null && qualified.getValue().startsWith(prefix)
                        && element.getField(qualified.getValue().substring(prefix.length())) != null)
                    function.useQualifiedReference = true;
                function.getArguments().forEach(argument -> memberReferences(argument, path, element, found));
            }
            case IOperationExpression operation -> {
                memberReferences(operation.getLeft(), path, element, found);
                memberReferences(operation.getRight(), path, element, found);
            }
            default -> { }
        }
    }
    public List<String> validate() { return validate(true); }

    public List<String> validate(boolean reportOrderingInfo) {
        this.reportOrderingInfo = reportOrderingInfo;
        if (service.getServiceType() != IConstance.ServiceType.calculate && service.getServiceType() != IConstance.ServiceType.check
                && !service.isDeclaredQuantumService() && service.getRoleProviderUpdate() == null) {
            error("Business implementation bodies are only allowed for calculate/check services.");
        }

        boolean quantumUpdate = service.isDeclaredQuantumService() && service.getServiceType() == IConstance.ServiceType.update;
        if (quantumUpdate) quantumUpdateStatements(service.getDeclaredJavaStatements());
        scopes.push(new HashMap<>());
        statements(service.getDeclaredJavaStatements());
        scopes.pop();
        // Use the checker's distinction between a selected row's fields and collection operators.
        if (quantumUpdate) amountsReadingTransferredPositions(service.getDeclaredJavaStatements());
        orderKeyAssignments();
        if (migrationWarnings != null) projectionDefaults.forEach((local, projection) -> {
            if (!projection.fields().isEmpty()) migrationWarnings.add(projection.location()
                    + " [SPP_TAKE_DEFAULT] " + service.getFuncName() + " leaves " + local.getName() + ".{"
                    + String.join(", ", projection.fields()) + "} at their type defaults.");
        });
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
            if (service.isDeclaredQuantumService() && !(statement instanceof IOperationExpression)
                    && !(statement instanceof CalculationServiceCall)
                    && !(statement instanceof CalculationControl) && !(statement instanceof CalculationRule)
                    && !(statement instanceof QuantumTransferStatement)
                    && (!(statement instanceof RequireStatement constraint)
                        || !constraint.isQuantumConstraint())) {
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
                        if (ScenarioLoopRules.reservedRejectionLiteral(literal.getValue()))
                            error(require.sourceLocation + " uses reserved error code " + ScenarioLoopRules.BOUND_EXCEEDED + ".");
                        else rule("require-enum", require.sourceLocation, hint);
                    } else {
                        error(require.sourceLocation + " [require-enum] " + hint);
                    }
                }
                if (service.isDeclaredQuantumService() && require.isQuantumConstraint()) validateQuantumCondition(require);
            }
            else if (statement instanceof CalculationRule rule) {
                bool(rule.getCondition()); scoped(rule.getWhenTrue()); scoped(rule.getWhenFalse());
            } else if (statement instanceof IOperationExpression assignment && assignment.getOperation() instanceof IAssignOperation operator) {
                if (assignment.getLeft() instanceof Reference ref && resolve(ref.getValue()) instanceof SppField field) {
                    if (field.isQuantum())
                        rule("P0-a", ((AssignExpression) assignment).sourceLocation, "Quantum assignment is forbidden. Use a -> b : x.");
                    else if (service.isDeclaredQuantumService()) service.enableQuantumParticipantGraph();
                }
                if ((operator.getAssocOperation() == null || operator.getAssocOperation().isBlank())
                        && assignment.getLeft() instanceof Reference slotRef && slotRef.getValue().contains(".")
                        && resolve(slotRef.getValue()) instanceof SppField slotFact && slotFact.getArrayDimension() == 0
                        && slotFact.getType() instanceof SppClass slotModel && slotModel.getType() != null)
                    service.assignsParticipantFact = true;
                if (assignment.getLeft() instanceof Reference picked && !picked.getValue().contains(".")
                        && pickLocals.contains(picked.getValue()) && lookupLocal(picked.getValue()) != null) {
                    rule("PICK_REASSIGNED", ((AssignExpression) assignment).sourceLocation, "Local " + picked.getValue()
                            + " is the element a .one chose, so it cannot be assigned another value. Run spp-basic explain PICK_REASSIGNED.");
                }
                boolean local = assignment.getLeft() instanceof CalculationReference ref && lookupLocal(ref.getValue()) != null && !ref.getValue().contains(".");
                if (service.getServiceType() == IConstance.ServiceType.check && !local) { error("Check services cannot assign business attributes."); }
                Kind left = type(assignment.getLeft());
                if (assignment.getLeft() instanceof CalculationReference property && property.dateMember != null)
                    error("Date property ." + property.dateMember + " is read-only.");
                if (assignment.getLeft() instanceof CalculationReference property && property.instantPath != null && property.dateMember == null)
                    error("DateTime property .date is read-only.");
                if (assignment.getLeft() instanceof CalculationReference element && element.filterReceiver != null)
                    error("A filter [...] reads the element; it cannot assign " + element.getValue() + ".");
                Kind right = assignmentType(assignment.getRight(), assignment.getLeft() instanceof CalculationReference ref ? ref.field : null);
                if (local && assignment.getLeft() instanceof CalculationReference localTarget
                        && lookupLocal(localTarget.getValue()) instanceof SppLocalVar bound
                        && endpointOfParticipant(assignment.getRight(), bound)) bound.setEndpointLocal(true);
                if (migrationWarnings != null && assignment.getLeft() instanceof CalculationReference ref
                        && ref.root != null && operator.getAssocOperation() == null) {
                    var pending = projectionDefaults.get(ref.root);
                    String[] path = ref.getValue().split("\\.", 3);
                    if (pending != null && pending.depth() == scopes.size() && path.length == 2) pending.fields().remove(path[1]);
                }
                validateEnumLiteral(assignment.getLeft(), assignment.getRight());
                String compound = operator.getAssocOperation();
                if (dimensions(assignment.getLeft()) == 1 && assignment.getLeft() instanceof CalculationReference target) {
                    if ("+".equals(compound) || "-".equals(compound)) {
                        validateArrayElement(target, assignment.getRight(), right);
                        checkIterationMutation(target);
                        checkStoredOwnerWrite(target, assignment, false);
                        continue;
                    }
                    if (assignment.getRight() instanceof OperationExpression change && change.collectionDimension == 1
                            && change.getLeft() != null && Set.of("+", "-").contains(change.getOperation().getOperator())) {
                        checkIterationMutation(target);
                        checkStoredOwnerWrite(target, assignment, true);
                        if (target.field instanceof SppField field && "+".equals(change.getOperation().getOperator()))
                            change.collectionPolicy = field;
                    }
                }
                boolean entranceCollection = assignment.getLeft() instanceof Reference ref
                        && service.getServiceBody().getSppLocalVarList().stream().anyMatch(parameter ->
                            parameter.getName().equals(ref.getValue()) && parameter.isParticipantCollection());
                var take = takeMapping(assignment.getRight(), assignment.getLeft().getReturnType());
                if (take != null) reportQuantumTargets(take);
                boolean mappedScalar = take != null && right == Kind.OBJECT && dimensions(assignment.getRight()) == 0
                        && dimensions(assignment.getLeft()) == 0 && operator.getAssocOperation() == null;
                if (!(assignment.getLeft() instanceof Reference reference) || !reference.getValue().contains(".") && !local && !entranceCollection && !mappedScalar) {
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
                if (compound != null && left == Kind.INSTANT) {
                    error("Compound assignment does not take a DateTime: write t = t + 1 hour.");
                } else if (compound != null && left != Kind.NUMBER) { error("Compound assignment requires numeric operands."); }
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
        if (service.getServiceType() == IConstance.ServiceType.calculate) {
            rule("QUANTUM_TRANSFER_IN_CALCULATE", transfer.sourceLocation(),
                    "Move the transfer to a quantum update and call it from the scenario.");
            return;
        }
        if (!service.isDeclaredQuantumService() || service.getServiceType() != IConstance.ServiceType.update) {
            error("A transfer belongs to a quantum update.");
            return;
        }
        currentTransfer = transfer;
        type(transfer.source());
        type(transfer.destination());
        inTransferAmount = true;
        Kind amountKind;
        try { amountKind = type(transfer.amount()); } finally { inTransferAmount = false; }
        if (amountKind != Kind.NUMBER) {
            error("A quantum transfer amount must be numeric.");
        } else {
            String unsupported = new NumericJavaRenderer(service).amountUnsupported(transfer.amount());
            if (unsupported != null) rule("SPP_QUANTUM_AMOUNT_UNSUPPORTED", transfer.sourceLocation(),
                    unsupported.replaceFirst("^SPP_QUANTUM_AMOUNT_UNSUPPORTED: ", "")
                    + ". A transfer amount that reads a balance is evaluated by the store that holds the positions.");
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

    private String transferAttribute(Reference reference) {
        String[] path = reference.getValue().split("\\.");
        // A loop transfer keeps its lock set known: the only locals an endpoint may name are the elements of a
        // for-each over a participant collection parameter, whose positions the transaction locks up front.
        var createdLocal = service.createdTransferLocal(reference);
        boolean created = path.length == 2 && createdLocal != null && createdLocal == lookupLocal(path[0]);
        boolean graph = service.isDeclaredQuantumService()
                && (graphLocals.contains(lookupLocal(path[0])) || service.memberPath(reference) != null || path.length > 2 && service.getLocalVar(path[0]) != null);
        if (graph) service.enableQuantumParticipantGraph();
        if (lookupLocal(path[0]) != null && !elementCollections.containsKey(path[0]) && !created && !graph) {
            rule("SPP_QUANTUM_LOOP_ENDPOINT", locationOf(reference), "Transfer endpoint " + reference.getValue()
                    + " is a local value, so the positions the transaction must lock cannot be known up front. Name a participant"
                    + " parameter or an element of a for-each over a participant collection parameter. Run spp-basic explain SPP_QUANTUM_LOOP_ENDPOINT.");
            return null;
        }
        int property = reference.getValue().lastIndexOf('.');
        var owner = property < 0 ? null : resolve(reference.getValue().substring(0, property));
        if (property > 0 && (path.length == 2 || service.usesBoundTransferEndpoints() || graph)
                && owner != null
                && owner.getArrayDimension() == 0
                && resolve(reference.getValue()) instanceof SppField field && field.isQuantum()
                && field.getArrayDimension() == 0 && NumericBinding.isNumeric(field.getType().getName())) {
            return owner.getType().getName() + "." + path[path.length - 1];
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
        service.calledCalculations.add(target);
        if (service.getServiceType() != IConstance.ServiceType.calculate || target instanceof SppScenario
                || target.getServiceType() != IConstance.ServiceType.calculate || target.isQuantumService()) {
            rejectCall(call, target.getServiceType() == IConstance.ServiceType.query);
            return;
        }
        var providerUpdate = target.getRoleProviderUpdate();
        var formals = target.getServiceBody().getSppLocalVarList();
        int explicitCount = formals.size() - (providerUpdate == null ? 0 : providerUpdate.parameters().size());
        var arguments = new ArrayList<>(call.arguments);
        if (call.implicit && arguments.isEmpty()) {
            for (var parameter : formals.subList(0, explicitCount)) {
                var matches = SharedPlayerBinding.candidates(call.domain,
                        service.getServiceBody().getSppLocalVarList(), parameter);
                if (matches.size() != 1) { error("Calculation participant binding missing or ambiguous: " + parameter.getType().getName()); return; }
                arguments.add(matches.getFirst().getName());
            }
        }
        if (arguments.size() != explicitCount) { error("Calculation participant count mismatch: " + call.name); return; }
        if (providerUpdate != null) {
            var inputs = providerUpdate.bindInputs(service, target, errors);
            if (inputs.size() != providerUpdate.parameters().size()) return;
            inputs.forEach(input -> arguments.add(input.getName()));
        }
        call.resolvedArguments.clear();
        call.roleBindings.clear();
        for (int i=0; i<arguments.size(); i++) {
            String path = arguments.get(i);
            var actual = resolve(path); var expected = formals.get(i);
            if (!SharedPlayerBinding.exact(actual, expected)) {
                var binding = SharedPlayerBinding.resolve(call.domain, actual, expected);
                if (binding == null) error("Calculation participant mismatch: " + path);
                else if (i == 0 && providerUpdate != null && !providerUpdate.canWriteBack(binding))
                    error("Provider-filled role cannot write every fact back to " + path + ".");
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
                    + ": " + call.name + ". Read the set with an array query in the scenario and loop in a calculate."
                    + (loops > 0 ? " Leave query optimisation to APP/PHY." : ""));
        } else {
            rule("service-call", call.sourceLocation, "Calculate can only call calculate: " + call.name
                    + ". Call it from the scenario instead; scenarios are front-end entries.");
        }
    }

    private void validateQuantumCondition(RequireStatement require) {
        var expression = require.getCondition();
        var references = new java.util.ArrayList<Reference>(); collectConstraintReferences(expression, references);
        if (references.stream().anyMatch(ref -> ref instanceof CalculationReference r && r.local))
            require.markLocalConstraint();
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

    /** A role played from another domain does not carry a collection whose element type this domain lacks: say where it lives. */
    private String ownerCollectionHint(String path) {
        String[] parts = path.split("\\.");
        if (parts.length < 2 || !(service.getLocalVar(parts[0]) instanceof SppLocalVar root)
                || !(root.getType() instanceof SppClass type)) return "";
        String name = parts[1].replaceAll("\\[.*", "");
        String owner = type.ownerCollection(name);
        return owner == null ? "" : " (PLAY_COLLECTION_FIELD_UNSUPPORTED: " + name + " is a collection of " + owner
                + " whose element type this domain does not declare; access it through a service of that domain)";
    }

    private SppLocalVar lookupLocal(String path) {
        String root = path.split("\\.")[0];
        for (var scope : scopes) { if (scope.containsKey(root)) { return scope.get(root); } }
        return null;
    }
    /**
     * True when {@code value} selects a first or last participant or copies such a local, and {@code local} is a
     * single participant: the local then holds an element that may be absent, so a path through it is checked at its root.
     */
    private static boolean endpointOfParticipant(IExpression value, SppLocalVar local) {
        if (local == null || local.getArrayDimension() != 0 || !(local.getType() instanceof SppClass)) return false;
        String name = local.getType().getName();
        if (Set.of("Date", "DateTime", "String", "char", "boolean").contains(name) || NumericBinding.isNumeric(name)) return false;
        value = BlankLiteral.unwrap(value);
        if (value instanceof ConditionalExpression choice)
            return endpointOfParticipant(choice.getWhenTrue(), local) || endpointOfParticipant(choice.getWhenFalse(), local);
        if (value instanceof CalculationReference copy && copy.checkedRoot() && !copy.getValue().contains(".")) return true;
        if (value instanceof ArrayExpression array) {
            var chain = CollectionChain.of(array);
            return chain != null && chain.projection == null && ("first".equals(chain.terminal) || "last".equals(chain.terminal));
        }
        return value instanceof CalculationReference ref && ref.projectionField == null
                && ("first".equals(ref.collectionMember) || "last".equals(ref.collectionMember));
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
            rule("PICK_COLLECTION", where, ".one takes a one-dimensional participant collection, not " + pick.collectionName
                    + ". Run spp-basic explain PICK_COLLECTION.");
            declare(pick.local); pickLocals.add(pick.local.getName()); return;
        }
        if (!collection.getType().getName().equals(pick.local.getType().getName())) {
            rule("PICK_COLLECTION", where, pick.collectionName + "[...].one yields " + collection.getType().getName()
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
                rule("PICK_KEY", where, ".one keys on " + key.field() + " twice. Run spp-basic explain PICK_KEY.");
            } else if (field == null || field.getArrayDimension() != 0 || field.isQuantum()
                    || field.getType() == null || !(NumericBinding.isNumeric(field.getType().getName())
                        || Set.of("String", "boolean", "char").contains(field.getType().getName())
                        || field.getType() instanceof SppEnum)) {
                rule("PICK_KEY", where, ".one key " + key.field() + " is not a scalar fact of " + element.getName()
                        + " (number, String, boolean, char or enum). Run spp-basic explain PICK_KEY.");
            } else {
                int before = errors.size();
                Kind left = type(key.match().getLeft()), right = type(key.value());
                boolean nullKey = right == Kind.NULL;
                if (nullKey || !compatible(left, right) && !compatible(right, left)) {
                    rule("PICK_KEY", where, ".one key " + key.field() + " compares " + left.name().toLowerCase(Locale.ROOT)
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
    /** xs += {a: x}: the element type is the type of xs; the listed fields must exist, be scalar and not be quantum. */
    private boolean appendLiteral(CalculationControl block) {
        String where = block.sourceLocation == null ? "" : block.sourceLocation + " ";
        SppLocalVar collection = resolve(block.appendTarget);
        if (collection == null || collection.getArrayDimension() != 1 || !(collection.getType() instanceof SppClass element)
                || element.getType() == null || element instanceof SppService || collection.getType() instanceof SppEnum) {
            error(where + "xs += {...} appends to a one-dimensional collection of participants; " + block.appendTarget
                    + " is not one. For numbers or Strings write xs += value.");
            return false;
        }
        var declaration = (CalculationControl) block.body.get(0);
        declaration.local.setType(element);
        ((ParticipantConstruction) declaration.condition).setReturnType(element);
        boolean valid = true;
        for (String name : block.literalFields) {
            SppLocalVar field = element.getField(name);
            if (field == null) { error(where + "Unknown field " + name + " in the object literal for " + element.getName() + "."); valid = false; }
            else if (field.isQuantum()) {
                error(where + "Quantum field " + name + " cannot be set in an object literal; it starts at 0. Move quantity with a -> b : x.");
                valid = false;
            }
        }
        return valid;
    }
    private void scoped(List<IJavaStatement> body) {
        scopes.push(new HashMap<>()); statements(body); scopes.pop();
    }
    private void control(CalculationControl control) {
        switch (control.kind) {
            case BLOCK -> {
                if (control.appendTarget == null || appendLiteral(control)) scoped(control.body);
            }
            case LOCAL -> {
                if (control.condition != null) {
                    Kind actual;
                    inLocalInitializer = service.getServiceType() != IConstance.ServiceType.check;
                    try {
                        actual = assignmentType(control.condition, control.local);
                    } finally {
                        inLocalInitializer = false;
                    }
                    CalculationReference target = new CalculationReference(); target.setReturnType(control.local.getType());
                    validateEnumLiteral(target, control.condition);
                    String name = control.local.getType().getName();
                    Kind expected = control.local.getArrayDimension() > 0 ? Kind.OBJECT : NumericBinding.isNumeric(name) ? Kind.NUMBER : switch (name) {
                        case "boolean" -> Kind.BOOLEAN; case "String" -> Kind.STRING; case "char" -> Kind.CHAR;
                        case "Date" -> control.local.getType().getType() == null ? Kind.DATE : Kind.OBJECT;
                        case "DateTime" -> Kind.INSTANT;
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
                    if (expected == Kind.OBJECT && actual == Kind.OBJECT) {
                        var quantumTake = takeMapping(control.condition, control.local.getType());
                        if (quantumTake != null) reportQuantumTargets(quantumTake);
                    }
                    if (migrationWarnings != null && expected == Kind.OBJECT && actual == Kind.OBJECT) {
                        var take = takeMapping(control.condition, control.local.getType());
                        if (take != null && !take.unmappedValueFields().isEmpty()) {
                            projectionDefaults.put(control.local, new ProjectionDefaults(scopes.size(), control.sourceLocation,
                                    new LinkedHashSet<>(take.unmappedValueFields())));
                        }
                    }
                }
                declare(control.local);
                if (endpointOfParticipant(control.condition, control.local)) control.local.setEndpointLocal(true);
                if (service.isDeclaredQuantumService() && control.local.getArrayDimension() == 0
                        && (control.condition instanceof ParticipantConstruction
                            || control.condition instanceof ArrayExpression array && array.member != null
                            || control.condition instanceof CalculationReference ref && Set.of("first", "last").stream().anyMatch(
                                    member -> member.equals(ref.collectionMember)))) {
                    graphLocals.add(control.local);
                    service.enableQuantumParticipantGraph();
                }
                statements(control.body);
            }
            case PICK -> pick(control);
            case WHILE, FOR, EACH -> {
                scopes.push(new HashMap<>()); statements(control.init);
                if (service.isDeclaredQuantumService() && control.kind != CalculationControl.Kind.EACH)
                    error("Quantum updates only allow for-each loops. [QUANTUM_UNBOUNDED_LOOP]");
                if (control.kind == CalculationControl.Kind.EACH) {
                    type(control.condition);
                    SppLocalVar collection = control.condition instanceof CalculationReference ref ? ref.field : null;
                    if (dimensions(control.condition) != 1) {
                        error("Enhanced for requires a one-dimensional participant collection.");
                    } else if (!compatibleParticipants(control.condition.getReturnType(), control.local.getType())
                            && !(NumericBinding.isNumeric(control.condition.getReturnType().getName()) && NumericBinding.isNumeric(control.local.getType().getName()))) {
                        error("Enhanced for element type mismatch.");
                    }
                    declare(control.local);
                    if (service.isDeclaredQuantumService() && control.condition.getReturnType() instanceof SppClass element
                            && element.getType() == IConstance.CompilationUnitType.role
                            && (control.condition instanceof ArrayExpression || control.condition instanceof OperationExpression
                                || control.condition instanceof CalculationReference ref && ref.getValue().contains(".")))
                        graphLocals.add(control.local);
                    if (collection != null && control.condition instanceof CalculationReference ref
                            && !ref.getValue().contains(".") && service.getLocalVar(ref.getValue()) == collection)
                        elementCollections.put(control.local.getName(), collection);
                } else if (control.condition != null) { bool(control.condition); }
                if (control.kind == CalculationControl.Kind.EACH) iterated.push(collectionSources(control.condition));
                loops++; statements(control.body); statements(control.update); loops--;
                if (control.kind == CalculationControl.Kind.EACH) iterated.pop();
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
        boolean insideInitializer = inLocalInitializer;
        inLocalInitializer = false;
        Kind kind;
        try {
            kind = type(value);
        } finally {
            inLocalInitializer = insideInitializer;
        }
        if (kind == Kind.OBJECT && value instanceof CalculationReference ref
                && ref.field != null && ref.field.getArrayDimension() == 0) return;
        if (kind != Kind.BOOLEAN) error("Rule/require condition must be boolean or an identified scalar scenario participant.");
    }
    private boolean compatible(Kind a, Kind b) {
        return a == b || a == Kind.UNKNOWN || b == Kind.UNKNOWN || a == Kind.ENUM && b == Kind.STRING
                || b == Kind.NULL && (a == Kind.OBJECT || a == Kind.STRING || a == Kind.ENUM || a == Kind.DATE || a == Kind.INSTANT);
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
        Kind kind = kindOf(value);
        if (kind == Kind.INSTANT || kind == Kind.INSTANT_SPAN) service.usesInstants = true;
        return kind;
    }

    private Kind kindOf(IExpression value) {
        if (value instanceof ArrayExpression array) return arrayType(array);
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
            if (service.isDeclaredQuantumService()) service.enableQuantumParticipantGraph();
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
        if (value instanceof CalculationReference member && member.boundMemberField != null) {
            member.field = member.boundMemberField;
            member.filterReceiver = BOUND_MEMBER;
            member.setReturnType(member.field.getType());
            return fieldKind(member.field);
        }
        if (value instanceof Reference reference) {
            if (!(service instanceof SppScenario) && (reference.getValue().startsWith("ResultInfo")
                    || reference.getValue().contains(".resultInfo")))
                error("System result information is only accessible inside scenarios.");
            SppLocalVar field = resolve(reference.getValue());
            if (reference instanceof CalculationReference ref) {
                ref.filterReceiver = null;
                ref.instantPath = null;
                String head = reference.getValue().split("\\.")[0];
                for (var filter : filters) {
                    if (filter.source.getReturnType() instanceof SppClass element && element.getField(head) != null) {
                        if (lookupLocal(head) != null)
                            error("The name " + head + " in a filter [...] is both a field of the element and a local variable. "
                                    + "Rename the local variable; inside the brackets a bare name always means the element field.");
                        else if (reference.getValue().contains(".") && service.getLocalVar(head) != null)
                            error("The name " + head + " in a filter [...] is both a field of the element and a participant of "
                                    + service.getName() + ". Inside the brackets a bare name always means the element field: rename "
                                    + "the participant (short name) or read the element field by another path.");
                        field = reference.getValue().contains(".") ? elementPath(element, reference.getValue()) : element.getField(head);
                        if (reference.getValue().contains(".")) service.filterPaths.add(reference.getValue());
                        ref.filterReceiver = filter.elementName;
                        break;
                    }
                }
                ref.field = field; ref.root = lookupLocal(reference.getValue()); ref.local = ref.root != null;
                ref.collectionMember = field != null && field.getName().startsWith("$collection.")
                        ? field.getName().substring("$collection.".length()) : null;
                ref.projectionField = null;
                if (field != null && field.getName().startsWith("$project.")) {
                    ref.projectionField = field.getName().substring("$project.".length());
                } else if (ref.collectionMember != null && reference.getValue().indexOf('.') > 0) {
                    String prefix = reference.getValue().substring(0, reference.getValue().length() - ref.collectionMember.length() - 1);
                    var projection = resolve(prefix);
                    if (projection != null && projection.getName().startsWith("$project."))
                        ref.projectionField = projection.getName().substring("$project.".length());
                }
                ref.textMember = field != null && field.getName().startsWith("$text.")
                        ? field.getName().substring("$text.".length()) : null;
                if (ref.textMember != null) textOnly("." + ref.textMember);
                ref.dateMember = field != null && field.getName().startsWith("$date.")
                        ? field.getName().substring("$date.".length()) : null;
                if (ref.dateMember != null) dateOnly("." + ref.dateMember);
                if (ref.filterReceiver == null) ref.instantPath = instantPath(reference.getValue());
                if (ref.instantPath != null) dateOnly(".date");
                if (ref.root == null) { ref.root = participant(reference.getValue().split("\\.")[0]); }
            }
            if (field == null || field.getType() == null) {
                if (reference instanceof CalculationReference ref && ref.filterReceiver != null) return Kind.UNKNOWN;
                String instant = instantPropertyHint(reference.getValue());
                if (instant != null) { error(instant); return Kind.UNKNOWN; }
                error("Undefined participant attribute " + reference.getValue() + ownerCollectionHint(reference.getValue()));
                return Kind.UNKNOWN;
            }
            reference.setReturnType(field.getType());
            return fieldKind(field);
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
        if (value instanceof CalculationFunction done && done.useQualifiedReference && done.qualifiedReference == null
                && done.lowered != null) {
            // an element value or element field lowered earlier (days[i].iso): typed again as the lowered expression
            return type(done.lowered);
        }
        if (value instanceof CalculationFunction math && math.qualifiedReference != null) {
            var reference = math.qualifiedReference;
            math.useQualifiedReference = reference.boundMemberField != null || resolve(reference.getValue()) != null
                    || filters.stream().anyMatch(
                    filter -> filter.source.getReturnType() instanceof SppClass element && element.getField(reference.getValue()) != null);
            if (math.useQualifiedReference) {
                Kind kind = type(reference);
                math.setReturnType(reference.getReturnType());
                return kind;
            }
        }
        if (value instanceof CalculationFunction member && member.getName().startsWith(com.servpp.lang.general.expr.BusinessCalculationCompiler.ENUM_VALUE)) {
            return enumValue(member);
        }
        if (value instanceof CalculationFunction math && com.servpp.amount.DecimalMath.arity(math.getName()) >= 0) {
            String name = math.getName();
            int arity = com.servpp.amount.DecimalMath.arity(name);
            if (math.getArguments().size() != arity) error(name + " requires " + Math.max(0, arity - 1) + " argument(s).");
            for (IExpression argument : math.getArguments()) {
                Kind kind = type(argument);
                if (kind != Kind.NUMBER || dimensions(argument) != 0)
                    error(name + " requires scalar NUMBER operands. Found " + kind + ".");
            }
            math.setReturnType(new SppCompilationUnit(name.equals(".sign") ? "int" : "decimal"));
            return Kind.NUMBER;
        }
        if (value instanceof CalculationFunction function && TEXT_OPERATORS.contains(function.getName())) {
            return textOperator(function);
        }
        if (value instanceof CalculationFunction function && DATE_FUNCTIONS.contains(function.getName())) {
            return dateFunction(function);
        }
        if (value instanceof CalculationFunction function) {
            if (service instanceof SppScenario && Set.of("copy", "append").contains(function.getName())) {
                error("Scenario cannot construct participant facts using " + function.getName() + "; use an atomic service.");
            }
            var prefab = declaredPrefab(function.getName());
            if (prefab != null) return prefabCall(function, prefab);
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
            if (!Set.of("abs", "min", "max", "roundHalfUp", "roundHalfEven", "roundDown", "roundUp", "floor", "ceil")
                    .contains(function.getName())) {
                if (inTransferAmount) rule(com.servpp.lang.models.SppPrefab.UNKNOWN, function.sourceLocation == null ? "" : function.sourceLocation,
                        function.getName() + " is neither an amount built-in nor a declared prefab");
                else error("Unknown business function " + function.getName());
            }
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
        if (operation instanceof OperationExpression set && set.setSubject != null && !checkSet(set)) return Kind.BOOLEAN;
        if (Set.of("==", "!=").contains(operator)) {
            var left = BlankLiteral.unwrap(operation.getLeft());
            var right = BlankLiteral.unwrap(operation.getRight());
            if (left instanceof BlankLiteral || right instanceof BlankLiteral) {
                if (type(left instanceof BlankLiteral ? right : left) != Kind.STRING)
                    error("BLANK comparison requires a scalar String.");
                return Kind.BOOLEAN;
            }
        }
        if (operator.equals("~=")) {
            textOnly("~=");
            for (IExpression operand : List.of(operation.getLeft(), operation.getRight())) {
                if (BlankLiteral.unwrap(operand) instanceof BlankLiteral) { error("~= compares two Strings; compare BLANK with ==."); continue; }
                Kind kind = type(operand);
                if ((kind != Kind.STRING && kind != Kind.NULL) || dimensions(operand) != 0) error("~= requires two scalar String operands.");
            }
            return Kind.BOOLEAN;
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
            if (left == Kind.DATE || right == Kind.DATE || left == Kind.INSTANT || right == Kind.INSTANT)
                return dateOperation((OperationExpression) operation, operator, left, right);
            validateEnumLiteral(operation.getLeft(), operation.getRight());
            validateEnumLiteral(operation.getRight(), operation.getLeft());
            boolean boxedNullComparison = left == Kind.NULL && nullableReference(operation.getRight())
                    || right == Kind.NULL && nullableReference(operation.getLeft());
            if (!boxedNullComparison && !compatible(left, right) && !compatible(right, left)) { error("Equality operands have incompatible types."); }
            return Kind.BOOLEAN;
        }
        if (operator.equals("^")) {
            if (left != Kind.NUMBER || right != Kind.NUMBER || dimensions(operation.getLeft()) != 0
                    || dimensions(operation.getRight()) != 0)
                error("Operator ^ requires scalar NUMBER operands. Found " + left + " and " + right + ".");
            ((Expression)value).setReturnType(new SppCompilationUnit("decimal"));
            return Kind.NUMBER;
        }
        var calendar = Set.of(Kind.DATE, Kind.QUANTITY, Kind.SPAN, Kind.INSTANT, Kind.INSTANT_SPAN);
        if (calendar.contains(left) || calendar.contains(right)) {
            if (!(operator.equals("+") && (left == Kind.STRING || right == Kind.STRING)))
                return dateOperation((OperationExpression) operation, operator, left, right);
        }
        if (operation instanceof OperationExpression array && Set.of("+", "-").contains(operator)
                && operation.getLeft() != null && dimensions(operation.getLeft()) == 1) {
            validateArrayElement(operation.getLeft(), operation.getRight(), right);
            array.collectionDimension = 1;
            array.collectionPolicy = operation.getLeft() instanceof CalculationReference ref && ref.field instanceof SppField field
                    ? field : null;
            array.setReturnType(operation.getLeft().getReturnType());
            return Kind.OBJECT;
        }
        if (operation instanceof OperationExpression reverse && operator.equals("-") && operation.getLeft() == null
                && dimensions(operation.getRight()) == 1) {
            reverse.collectionDimension = 1;
            reverse.setReturnType(operation.getRight().getReturnType());
            return Kind.OBJECT;
        }
        if (operator.equals("+") && operation.getLeft() != null && (left == Kind.STRING || right == Kind.STRING)) {
            for (var side : List.of(Map.entry(left, operation.getLeft()), Map.entry(right, operation.getRight()))) {
                if (side.getKey() == Kind.INSTANT)
                    error("String + does not take a DateTime: an instant has no display text in S++; "
                            + "return the DateTime itself (replies carry it as text) or write t.date.");
                else if (!Set.of(Kind.STRING, Kind.NUMBER, Kind.NULL, Kind.CHAR, Kind.DATE).contains(side.getKey()) || dimensions(side.getValue()) != 0)
                    error("String + requires scalar String, number, char or date operands.");
            }
            ((Expression)value).setReturnType(new SppCompilationUnit("String"));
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
        if (left == Kind.DATE && right == Kind.DATE) {
            dateOnly(operator);
            operation.ordering = OperationExpression.Ordering.DATE;
            return;
        }
        if (left == Kind.INSTANT && right == Kind.INSTANT) {
            dateOnly(operator);
            operation.ordering = OperationExpression.Ordering.INSTANT;
            return;
        }
        if (left == Kind.INSTANT && right == Kind.DATE || left == Kind.DATE && right == Kind.INSTANT) {
            error("Operator " + operator + " cannot order a Date and a DateTime. " + MIXED);
            return;
        }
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
                + orderingType(rhs, right) + ". Use two numbers, two scalar strings, two dates, or two values of the same enum type.");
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
        // a bare field of the element inside a filter xs[...] reads the element like a dotted path: a boxed value that may be absent
        if (value instanceof CalculationReference element && element.filterReceiver != null && element.field != null) return true;
        if (!(value instanceof Reference reference)) { return false; }
        SppLocalVar field = resolve(reference.getValue());
        return field != null && (reference.getValue().contains(".") || field.getArrayDimension() > 0
                || !Set.of("short", "int", "long", "float", "double", "boolean", "char").contains(field.getJavaType()));
    }

    private Kind fieldKind(SppLocalVar field) {
        if (field.getArrayDimension() != 0) return Kind.OBJECT;
        String name = field.getType().getName();
        if (NumericBinding.isNumeric(name)) return Kind.NUMBER;
        if (name.equals("boolean")) return Kind.BOOLEAN;
        if (name.equals("String")) return Kind.STRING;
        if (name.equals("char")) return Kind.CHAR;
        if (name.equals("Date") && field.getType().getType() == null) return Kind.DATE;
        if (name.equals("DateTime")) return Kind.INSTANT;
        if (field.getType() instanceof SppEnum) return Kind.ENUM;
        return Kind.OBJECT;
    }

    /** A filter a[cond]: cond must be a boolean expression over the element's fields. */
    private void filterPredicate(Kind kind, IExpression condition) {
        if (kind == Kind.BOOLEAN) return;
        if (kind == Kind.NUMBER)
            error("A filter a[...] needs a boolean predicate such as a[status == OPEN].");
        else if (kind != Kind.UNKNOWN)
            error("A filter a[...] needs a boolean predicate, found " + kind + " " + condition.getExpr() + ".");
    }

    private static boolean usesFilterElement(IExpression value) {
        if (value instanceof CalculationReference reference) return reference.filterReceiver != null;
        if (value instanceof IOperationExpression operation)
            return operation.getLeft() != null && usesFilterElement(operation.getLeft())
                    || operation.getRight() != null && usesFilterElement(operation.getRight());
        if (value instanceof CalculationFunction function)
            return function.getArguments().stream().anyMatch(BusinessCalculationValidator::usesFilterElement)
                    || function.qualifiedReference != null && usesFilterElement(function.qualifiedReference);
        if (value instanceof ConditionalExpression choice)
            return usesFilterElement(choice.getCondition()) || usesFilterElement(choice.getWhenTrue()) || usesFilterElement(choice.getWhenFalse());
        return false;
    }

    private Kind arrayType(ArrayExpression array) {
        if (array.member != null && !(array.source instanceof Reference)
                && (array.member.equals("date") || DATE_PROPERTIES.contains(array.member) || INSTANT_REFUSED.contains(array.member))) {
            Kind source = type(array.source);
            if (source == Kind.INSTANT && dimensions(array.source) == 0) {
                if (!array.member.equals("date")) {
                    error(Set.of("hour", "minute", "second", "millisecond").contains(array.member)
                            ? "DateTime has no property ." + array.member + ": an instant has no clock fields in S++; the time since "
                            + "midnight UTC is (t - DateTime(t.date)) / 1 " + (array.member.equals("millisecond") ? "second" : array.member) + "."
                            : "DateTime has no property ." + array.member + ": an instant has no calendar fields in S++; write "
                            + "(...).date." + array.member + " for the UTC day.");
                    return Kind.UNKNOWN;
                }
                dateOnly(".date");
                array.instantDate = true;
                array.setReturnType(new SppCompilationUnit("Date"));
                array.field = new SppLocalVar(array.getReturnType(), "date");
                return Kind.DATE;
            }
        }
        if (array.member != null && DATE_PROPERTIES.contains(array.member) && !(array.source instanceof Reference)) {
            Kind source = type(array.source);
            if (source == Kind.DATE && dimensions(array.source) == 0) {
                dateOnly("." + array.member);
                array.dateMember = array.member;
                array.setReturnType(new SppCompilationUnit(dateProperty(array.member)));
                array.field = new SppLocalVar(array.getReturnType(), array.member);
                return fieldKind(array.field);
            }
        }
        if (array.member != null && TEXT_PROPERTIES.contains(array.member) && !(array.source instanceof Reference)) {
            Kind source = type(array.source);
            if (source == Kind.STRING && dimensions(array.source) == 0) {
                textOnly("." + array.member);
                array.textMember = array.member;
                array.setReturnType(new SppCompilationUnit(textPropertyType(array.member)));
                array.field = new SppLocalVar(array.getReturnType(), array.member);
                return fieldKind(array.field);
            }
        }
        if (service.isDeclaredQuantumService()) service.enableQuantumParticipantGraph();
        type(array.source);
        if (array.source instanceof ArrayExpression indexed && array.member != null
                && (indexed.index || "first".equals(indexed.member) || "last".equals(indexed.member))) {
            // A scalar element selector may itself own a collection.
            if (indexed.getReturnType() instanceof SppClass element && element.getField(array.member) != null) {
                var field = element.getField(array.member);
                array.indexedField = true;
                array.setReturnType(field.getType());
                array.field = new SppLocalVar(field.getType(), array.member);
                array.field.setArrayDimension(field.getArrayDimension());
                return fieldKind(array.field);
            }
            error("Unknown field " + array.member + " of the selected element.");
            return Kind.UNKNOWN;
        }
        if (array.source.getReturnType() == null) return Kind.UNKNOWN;
        if (dimensions(array.source) != 1) {
            error("Array selection requires a one-dimensional array.");
            return Kind.UNKNOWN;
        }
        if (array.member == null) {
            array.setReturnType(array.source.getReturnType());
            filters.push(array);
            try {
                Kind kind = type(array.condition);
                if (kind == Kind.NUMBER && dimensions(array.condition) == 0) {
                    // an integer expression in the brackets is a position a[i]; a boolean one is a filter
                    array.index = true;
                    if (usesFilterElement(array.condition))
                        error("An index a[i] cannot depend on the element it selects: " + array.condition.getExpr() + ".");
                    array.field = new SppLocalVar(array.source.getReturnType(), "$sppAt");
                    return fieldKind(array.field);
                }
                filterPredicate(kind, array.condition);
            } finally { filters.pop(); }
            return Kind.OBJECT;
        }
        if (!COLLECTION_MEMBERS.contains(array.member)) {
            // projection a.field: an array of the element field's values
            if (array.source.getReturnType() instanceof SppClass element && element.getField(array.member) != null
                    && element.getField(array.member).getArrayDimension() == 0 && !array.source.getReturnType().getName().isEmpty()) {
                var field = element.getField(array.member);
                array.projection = true;
                array.setReturnType(field.getType());
                array.field = new SppLocalVar(field.getType(), array.member);
                array.field.setArrayDimension(1);
                return Kind.OBJECT;
            }
            error("Unknown array property " + array.member + ". Use first, last, length, exists, empty, sum, min, max, or an element field.");
            return Kind.UNKNOWN;
        }
        if (AGGREGATES.contains(array.member) && !NumericBinding.isNumeric(array.source.getReturnType().getName())) {
            error(array.member + " needs an array of numbers, for example lines[...].amount." + array.member + ".");
            return Kind.UNKNOWN;
        }
        array.setReturnType(switch (array.member) {
            case "length" -> new SppCompilationUnit("int");
            case "exists", "empty" -> new SppCompilationUnit("boolean");
            case "sum" -> new SppCompilationUnit("decimal");
            default -> array.source.getReturnType();
        });
        array.field = new SppLocalVar(array.getReturnType(), array.member);
        return fieldKind(array.field);
    }

    private void validateArrayElement(IExpression array, IExpression element, Kind kind) {
        if (service.isDeclaredQuantumService()) service.enableQuantumParticipantGraph();
        if (kind == Kind.NULL || dimensions(element) != 0 || array.getReturnType() == null) {
            error("Array modification requires one non-null element of the declared type.");
            return;
        }
        var elementType = new SppLocalVar(array.getReturnType(), "$sppElement");
        if (kind != fieldKind(elementType) || kind == Kind.OBJECT
                && (element.getReturnType() == null || !element.getReturnType().getName().equals(array.getReturnType().getName())))
            error("Array modification requires an element of type " + array.getReturnType().getName() + ".");
    }

    /**
     * A stored member collection is wired only on a service parameter that is its owner (multiowner-members step 1).
     * A change through an array element, a local, a loop variable or a longer path, or to a Role collection that takes the
     * player's stored collection, is not supported yet and is refused here for every target. Some of these writes were stored
     * by a later update or upsert; they are refused too until steps 2-3 wire them.
     */
    private void checkStoredOwnerWrite(CalculationReference target, IOperationExpression assignment, boolean assignedFromItself) {
        if (!(target.field instanceof SppField field)
                || service.getDeclaringDomain() == null) return;
        var domain = service.getDeclaringDomain();
        boolean borrowed = MemberStorage.borrowsStoredCollection(domain, field);
        if (!borrowed && !MemberStorage.storable(domain, field)) return;
        var root = target.root;
        boolean parameterOwner = !target.local && root != null && root.getArrayDimension() == 0
                && root.getType() == field.getParent() && target.getValue().chars().filter(c -> c == '.').count() == 1;
        // c = c + h on the owner parameter replaces the wired collection by a plain list when the layout is open.
        if (!borrowed && parameterOwner && !(assignedFromItself && field.memberStorage() != null)) return;
        String location = assignment instanceof AssignExpression source && source.sourceLocation != null ? source.sourceLocation : "";
        String what = field.getParent().getName() + "." + field.getName();
        if (!borrowed && parameterOwner) {
            rule("STORED_COLLECTION_OWNER_UNSUPPORTED", location, what + " is a stored collection; assigning it from itself (c = c + h) replaces the stored members by a plain list and is not supported yet. Use c += h or c -= h on the owner parameter. Run spp-basic explain STORED_COLLECTION_OWNER_UNSUPPORTED.");
            return;
        }
        rule("STORED_COLLECTION_OWNER_UNSUPPORTED", location, borrowed
                ? what + " takes its members from the played participant's stored collection and has no storage of its own; changing it is not supported yet. Write the collection of the played participant instead."
                : what + " is a stored collection; changing it through an array element, a local, a loop variable or a longer path is not supported yet (writes that relied on a later update or upsert are refused too). Change it through a service parameter that is its owner. Run spp-basic explain STORED_COLLECTION_OWNER_UNSUPPORTED.");
    }

    private void checkIterationMutation(CalculationReference target) {
        if (iterated.stream().anyMatch(sources -> sources.contains(target.getValue())))
            error("An array cannot be modified during its iteration. [ARRAY_MODIFIED_DURING_ITERATION]");
    }

    private Set<String> collectionSources(IExpression value) {
        if (value instanceof ArrayExpression array) return collectionSources(array.source);
        if (value instanceof Reference reference) return Set.of(reference.getValue());
        if (value instanceof ConditionalExpression choice) {
            var sources = new HashSet<>(collectionSources(choice.getWhenTrue()));
            sources.addAll(collectionSources(choice.getWhenFalse()));
            return sources;
        }
        if (value instanceof IOperationExpression operation && operation.getLeft() == null)
            return collectionSources(operation.getRight());
        return Set.of();
    }

    private int dimensions(IExpression value) {
        if (value instanceof ArrayExpression array && array.indexedField) return array.field.getArrayDimension();
        if (value instanceof ArrayExpression array) return (array.member == null && !array.index) || array.projection ? 1 : 0;
        if (value instanceof OperationExpression operation) {
            if ("(".equals(operation.getOperation().getOperator())) return dimensions(operation.getRight());
            return operation.collectionDimension;
        }
        if (value instanceof ParticipantConstruction construction) { return construction.isCollection() ? 1 : 0; }
        if (value instanceof Reference reference) {
            SppLocalVar field = resolve(reference.getValue()); return field == null ? 0 : field.getArrayDimension();
        }
        if (value instanceof CalculationFunction function && Set.of("copy", "append", ".reference").contains(function.getName()) && !function.getArguments().isEmpty()) {
            return dimensions(function.getArguments().get(0));
        }
        if (value instanceof ConditionalExpression conditional) { return dimensions(conditional.getWhenTrue()); }
        return 0;
    }

    /** Members of an array that win over an element field of the same name: a.length, a.first, a.exists, a.amount.sum ... */
    public static final Set<String> COLLECTION_MEMBERS = Set.of("length", "first", "last", "exists", "empty", "sum", "min", "max");
    static final Set<String> AGGREGATES = Set.of("sum", "min", "max");

    private SppLocalVar resolve(String path) {
        String[] parts = path.split("\\.");
        SppLocalVar current = lookupLocal(path);
        if (current == null) { current = participant(parts[0]); }
        if (current == null && parts.length == 1) current = service.getBusinessConstant(path);
        for (int i = 1; i < parts.length && current != null; i++) {
            if (current.getArrayDimension() == 0 && i == parts.length - 1 && current.getType() != null
                    && "String".equals(current.getType().getName()) && TEXT_PROPERTIES.contains(parts[i]))
                return new SppLocalVar(new SppCompilationUnit(textPropertyType(parts[i])), "$text." + parts[i]);
            if (current.getArrayDimension() == 0 && i == parts.length - 1 && current.getType() != null
                    && "Date".equals(current.getType().getName()) && current.getType().getType() == null
                    && DATE_PROPERTIES.contains(parts[i]))
                return new SppLocalVar(new SppCompilationUnit(dateProperty(parts[i])), "$date." + parts[i]);
            if (current.getArrayDimension() == 0 && current.getType() != null && "DateTime".equals(current.getType().getName())) {
                if (!parts[i].equals("date")) return null;
                current = new SppLocalVar(domainDate(), "$instant.date");
                continue;
            }
            if (current.getArrayDimension() == 1 && i == parts.length - 1 && COLLECTION_MEMBERS.contains(parts[i])) {
                if (AGGREGATES.contains(parts[i]) && !NumericBinding.isNumeric(current.getType().getName())) return null;
                return new SppLocalVar(switch (parts[i]) {
                    case "length" -> new SppCompilationUnit("int");
                    case "exists", "empty" -> new SppCompilationUnit("boolean");
                    case "sum" -> new SppCompilationUnit("decimal");
                    default -> current.getType();
                }, "$collection." + parts[i]);
            }
            if (current.getArrayDimension() == 1 && !COLLECTION_MEMBERS.contains(parts[i]) && current.getType() instanceof SppClass element
                    && !current.getName().startsWith("$project.") && element.getField(parts[i]) != null
                    && element.getField(parts[i]).getArrayDimension() == 0) {
                var field = element.getField(parts[i]);
                var projected = new SppLocalVar(field.getType(), "$project." + parts[i]);
                projected.setArrayDimension(1);
                current = projected;
                continue;
            }
            current = current.getArrayDimension() == 0 && current.getType() instanceof SppClass cls ? cls.getField(parts[i]) : null;
        }
        return current;
    }
    private boolean compatibleParticipants(SppCompilationUnit source, SppCompilationUnit target) {
        return source.getName().equals(target.getName()) || source instanceof SppClass from && target instanceof SppClass to
                && (SharedPlayerBinding.resolve(service.getDeclaringDomain(), from, to) != null
                    || SppRoleMapper.valueMapping(service.getDeclaringDomain(), from, to) != null);
    }

    /** A take used as a value never copies quantum role facts (positions of the role player): name them instead of skipping them silently. */
    private void reportQuantumTargets(SppRoleMapper take) {
        for (String lost : take.quantumTargetsNotMapped())
            error("A take copies no quantum fact: " + lost + " is a position of the role player, not a value. "
                    + "Leave the quantum fact out of the take, or map it to a plain role fact.");
    }

    private SppRoleMapper takeMapping(IExpression source, SppCompilationUnit target) {
        return SppRoleMapper.valueMapping(service.getDeclaringDomain(), source.getReturnType(), target);
    }

    /** x in {A, B, C}: scalar subject, constant elements, one type. Reports once and skips the desugared equality chain on failure. */
    private boolean checkSet(OperationExpression set) {
        String where = set.setLocation == null ? "" : set.setLocation + " ";
        Kind subject = type(set.setSubject);
        if (dimensions(set.setSubject) != 0 || !Set.of(Kind.NUMBER, Kind.STRING, Kind.CHAR, Kind.ENUM, Kind.BOOLEAN).contains(subject)) {
            error(where + "in {...} tests a scalar number, String, char, boolean or enum value on the left.");
            return false;
        }
        boolean ok = true;
        for (IExpression element : set.setElements) {
            Kind kind = type(element);
            boolean constant = element instanceof Literal literal && !literal.getValue().equals("null")
                    || element instanceof EnumValue
                    || element instanceof CalculationReference reference && reference.field instanceof com.servpp.lang.models.SppConstant;
            if (!constant) {
                error(where + "A set element must be a constant (a literal, an enum value or a named constant), found " + element.getExpr() + ".");
                ok = false;
                continue;
            }
            boolean sameType = kind == subject || subject == Kind.ENUM && kind == Kind.STRING || subject == Kind.CHAR && kind == Kind.STRING
                    || subject == Kind.ENUM && kind == Kind.ENUM;
            if (!sameType) {
                error(where + "Set elements must all have the type of the left side (" + subject + "), found " + kind + " " + element.getExpr() + ".");
                ok = false;
            } else if (subject == Kind.ENUM) {
                validateEnumLiteral(set.setSubject, element);
            }
        }
        return ok;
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
    private boolean inTransferAmount;
    private boolean inLocalInitializer;

    private com.servpp.lang.models.SppPrefab declaredPrefab(String name) {
        var domain = service.getDeclaringDomain();
        return domain == null ? null : domain.findPrefab(name);
    }

    private Kind prefabCall(CalculationFunction function, com.servpp.lang.models.SppPrefab prefab) {
        String where = function.sourceLocation == null ? "" : function.sourceLocation;
        if (!inTransferAmount && !inLocalInitializer) {
            rule(com.servpp.lang.models.SppPrefab.MISUSED, where, "prefab " + function.getName()
                    + " can be called only in a local initializer or a transfer amount outside of checks");
            for (IExpression argument : function.getArguments()) type(argument);
            return Kind.NUMBER;
        }
        int expected = prefab.getParameters().size();
        if (function.getArguments().size() != expected)
            rule(com.servpp.lang.models.SppPrefab.ARGUMENTS, where, "prefab " + function.getName() + " takes " + expected
                    + " arguments, not " + function.getArguments().size());
        for (IExpression argument : function.getArguments()) {
            if (type(argument) != Kind.NUMBER)
                rule(PrefabLowering.TYPE_MISMATCH, where, "prefab " + function.getName() + " takes numeric arguments");
        }
        return Kind.NUMBER;
    }
    /**
     * a quantum update holds only transfers, the control flow that selects them (for-each, if, switch,
     * break, continue, picks), block-local variables, and new rows that are themselves transfer endpoints (with the
     * facts that initialise such a row and the append that attaches it). Every other statement is
     * {@code QUANTUM_UPDATE_STATEMENT}.
     */
    private void quantumUpdateStatements(List<IJavaStatement> body) {
        Set<String> endpointRoots = new HashSet<>();
        quantumEndpointRoots(body, endpointRoots);
        Set<String> locals = new HashSet<>(), created = new HashSet<>();
        quantumUpdateStatements(body, endpointRoots, locals, created);
    }

    /**
     * A quantum update is one complete transaction, so its amounts and the conditions that select its
     * transfers read no quantum value. A position the update transfers is ambiguous (transfers are unordered and the
     * read sees the snapshot); a position it does not transfer is neither locked nor sent with the command, so the
     * value can be stale when the transfers commit. The scan covers transfer amounts, if, loop and switch
     * conditions, for-each and pick collections, pick keys and check(...) constraints (which may read the positions
     * the update transfers), and transfer endpoints chosen by a quantum value (a local picked by a filter on a quantum
     * field). It follows block-local variables and the facts the update writes. "Quantum" is decided by the declared type of the path
     * ({@link #resolve}) in the scopes this scan pushes, and the selections resolved by arrayType.
     */
    private void amountsReadingTransferredPositions(List<IJavaStatement> body) {
        List<QuantumTransferStatement> transfers = new ArrayList<>();
        quantumTransfers(body, transfers);
        movedPositions = new HashSet<>();
        for (var transfer : transfers) {
            movedPositions.add(transfer.source().getValue());
            movedPositions.add(transfer.destination().getValue());
        }
        flow = new ReadState();
        filterElements.clear();
        int depth = scopes.size();
        scopes.push(new HashMap<>());
        try {
            scanQuantumReads(body);
        } finally {
            while (scopes.size() > depth) scopes.pop();
            flow = null;
            filterElements.clear();
        }
    }

    /** MOVED: a position this update transfers (by its endpoint text); QUANTUM: any other quantum value. */
    private enum ReadOrigin { MOVED, QUANTUM }
    /** A block-local variable assigned from a quantum read: where the value came from. */
    private record Taint(ReadOrigin origin, String source) { }
    private Set<String> movedPositions = Set.of();
    private ReadState flow;
    private final Deque<ReadState> breakReads = new ArrayDeque<>(), continueReads = new ArrayDeque<>();

    /** Paths are immutable once recorded. A join keeps one witness per key, preferring untransferred reads. */
    private static final class ReadState {
        final Map<SppLocalVar, Taint> locals = new IdentityHashMap<>();
        final Map<String, Taint> facts = new HashMap<>();
        final Map<SppLocalVar, Set<String>> aliases = new IdentityHashMap<>();

        ReadState copy() {
            ReadState result = new ReadState();
            result.locals.putAll(locals);
            result.facts.putAll(facts);
            result.aliases.putAll(aliases);
            return result;
        }

        private static <K> boolean add(Map<K, Taint> map, K key, Taint value) {
            Taint old = map.get(key);
            if (old != null && (old.origin() == ReadOrigin.QUANTUM || value.origin() == ReadOrigin.MOVED)) return false;
            map.put(key, value);
            return true;
        }

        boolean join(ReadState other) {
            boolean changed = false;
            for (var entry : other.locals.entrySet()) changed |= add(locals, entry.getKey(), entry.getValue());
            for (var entry : other.facts.entrySet()) changed |= add(facts, entry.getKey(), entry.getValue());
            for (var entry : other.aliases.entrySet()) {
                var local = entry.getKey();
                var paths = new LinkedHashSet<>(aliases.getOrDefault(local, Set.of()));
                if (paths.addAll(entry.getValue())) {
                    aliases.put(local, paths);
                    changed = true;
                }
            }
            return changed;
        }
    }

    /** Element types of the filters [...] being scanned: a bare name inside the brackets is an element field. */
    private final Deque<Optional<SppClass>> filterElements = new ArrayDeque<>();
    private boolean silentScan;

    private void scanQuantumReads(List<IJavaStatement> statements) {
        for (IJavaStatement statement : statements) {
            switch (statement) {
                case QuantumTransferStatement transfer -> {
                    String leg = transfer.source().getValue() + " -> " + transfer.destination().getValue();
                    reportEndpoint(transfer.sourceLocation(), leg, transfer.source().getValue());
                    reportEndpoint(transfer.sourceLocation(), leg, transfer.destination().getValue());
                    reportQuantumReads(transfer.sourceLocation(), "the amount of " + leg, transfer.amount(), true);
                }
                case CalculationRule rule -> {
                    reportQuantumReads(rule.sourceLocation, "an if condition", rule.getCondition(), false);
                    ReadState entry = flow;
                    flow = entry.copy();
                    scanQuantumBlock(rule.getWhenTrue());
                    ReadState whenTrue = flow;
                    flow = entry;
                    scanQuantumBlock(rule.getWhenFalse());
                    flow.join(whenTrue);
                }
                case RequireStatement require when require.isQuantumConstraint() -> reportCheckReads(require);
                case CalculationControl control -> scanQuantumControl(control);
                case IOperationExpression operation when operation.getOperation() instanceof IAssignOperation
                        && operation.getLeft() instanceof Reference target && !target.getValue().contains(".") -> {
                    SppLocalVar local = lookupLocal(target.getValue());
                    Taint taint = taintOf(operation.getRight());
                    recordAlias(local, operation.getRight());
                    if (local != null && taint != null) ReadState.add(flow.locals, local, taint);
                }
                case IOperationExpression operation when operation.getOperation() instanceof IAssignOperation
                        && operation.getLeft() instanceof Reference target -> {
                    // a fact written in the update relays the value it was given (ask.x = charge.due; ... : ask.x)
                    Taint taint = taintOf(operation.getRight());
                    if (taint != null) for (String path : canonical(target.getValue())) ReadState.add(flow.facts, path, taint);
                }
                default -> { }
            }
        }
    }

    private void scanQuantumBlock(List<IJavaStatement> body) {
        scopes.push(new HashMap<>());
        try { scanQuantumReads(body); } finally {
            for (var local : scopes.pop().values()) {
                flow.locals.remove(local);
                flow.aliases.remove(local);
            }
        }
    }

    private void declareScanned(SppLocalVar local, Taint taint) {
        if (local == null) return;
        scopes.peek().put(local.getName(), local);
        if (taint == null) flow.locals.remove(local); else flow.locals.put(local, taint);
    }

    private Set<String> canonical(String path) {
        int dot = path.indexOf('.');
        var roots = flow.aliases.get(lookupLocal(path));
        if (roots == null) return Set.of(finitePath(path));
        if (dot < 0) return roots;
        Set<String> paths = new LinkedHashSet<>();
        for (String root : roots) paths.add(finitePath(root + path.substring(dot)));
        return paths;
    }

    /** Summarize descendants of a repeated field so a recursive walk (p = p.next) has finite height. */
    private String finitePath(String path) {
        int dot = path.indexOf('.');
        if (dot < 0 || path.indexOf('.', dot + 1) < 0) return path;
        Set<SppField> fields = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<String> unresolved = new HashSet<>();
        for (int end; (end = path.indexOf('.', dot + 1)) >= 0; dot = end) {
            // A root from an inner block can be out of scope on the next iteration.
            boolean fresh = resolve(path.substring(0, end)) instanceof SppField field
                    ? fields.add(field) : unresolved.add(path.substring(dot + 1, end));
            if (!fresh) return path.substring(0, end);
        }
        return path;
    }

    /** Resolve both arms against the old binding, including a self-reference on either arm. */
    private Set<String> aliasRoots(IExpression value) {
        return switch (BlankLiteral.unwrap(value)) {
            case Reference ref -> canonical(ref.getValue());
            case ConditionalExpression choice -> {
                var roots = new LinkedHashSet<>(aliasRoots(choice.getWhenTrue()));
                roots.addAll(aliasRoots(choice.getWhenFalse()));
                yield roots;
            }
            case null, default -> Set.of();
        };
    }

    private void recordAlias(SppLocalVar local, IExpression value) {
        if (local == null || local.getArrayDimension() != 0 || !(local.getType() instanceof SppClass)
                || fieldKind(local) != Kind.OBJECT) return;
        Set<String> paths = aliasRoots(value);
        flow.aliases.put(local, paths.isEmpty() ? Set.of(local.getName()) : paths);
    }

    /** Longest fact prefix, rendered with the spelling at the read site. */
    private Taint factRead(String path) {
        Taint moved = null;
        for (String key : canonical(path)) {
            String prefix = path;
            for (int end = key.length(); end > 0; end = key.lastIndexOf('.', end - 1)) {
                Taint taint = flow.facts.get(key.substring(0, end));
                if (taint != null) {
                    var read = new Taint(taint.origin(), prefix + " (" + taint.source() + ")");
                    if (read.origin() == ReadOrigin.QUANTUM) return read;
                    moved = read;
                    break;
                }
                int dot = prefix.lastIndexOf('.');
                if (dot > 0) prefix = prefix.substring(0, dot);
            }
        }
        return moved;
    }

    private void scanQuantumIteration(CalculationControl control) {
        continueReads.push(new ReadState());
        try {
            scanQuantumBlock(control.body);
            flow.join(continueReads.peek());
            scanQuantumReads(control.update);
        } finally { continueReads.pop(); }
    }

    private void scanQuantumControl(CalculationControl control) {
        String condition = "a " + control.kind.name().toLowerCase(Locale.ROOT) + " condition";
        switch (control.kind) {
            case BLOCK -> scanQuantumBlock(control.body);
            case LOCAL -> {
                recordAlias(control.local, control.condition);
                declareScanned(control.local, taintOf(control.condition));
                scanQuantumReads(control.body);
            }
            case PICK -> {
                reportQuantumReads(control.sourceLocation, condition, control.condition, false);
                SppClass element = elementOf(control.condition);
                scopes.push(new HashMap<>());
                try {
                    if (element != null) scopes.peek().put(CalculationControl.PICK_ELEMENT,
                            new SppLocalVar(element, CalculationControl.PICK_ELEMENT));
                    for (var key : control.pickKeys)
                        reportQuantumReads(control.sourceLocation, "the key " + key.field() + " of the pick "
                                + (control.local == null ? "" : control.local.getName()), key.value(), false);
                } finally { scopes.pop(); }
                declareScanned(control.local, null);
            }
            case EACH, WHILE, FOR -> {
                if (control.kind == CalculationControl.Kind.EACH) reportQuantumReads(control.sourceLocation, condition, control.condition, false);
                scopes.push(new HashMap<>());
                breakReads.push(new ReadState());
                try {
                    scanQuantumReads(control.init);
                    if (control.kind == CalculationControl.Kind.EACH) declareScanned(control.local, null);
                    // Join the back edge with the zero-iteration state. Report only at the fixed point.
                    ReadState head = flow;
                    boolean silent = silentScan;
                    silentScan = true;
                    try {
                        do {
                            flow = head.copy();
                            scanQuantumIteration(control);
                        } while (head.join(flow));
                    } finally {
                        silentScan = silent;
                        flow = head;
                    }
                    if (!silentScan) {
                        if (control.kind != CalculationControl.Kind.EACH)
                            reportQuantumReads(control.sourceLocation, condition, control.condition, false);
                        flow = head.copy();
                        scanQuantumIteration(control);
                        flow = head;
                    }
                    flow.join(breakReads.peek());
                } finally { breakReads.pop(); scopes.pop(); }
            }
            case SWITCH -> {
                reportQuantumReads(control.sourceLocation, condition, control.condition, false);
                scopes.push(new HashMap<>());
                breakReads.push(new ReadState());
                try {
                    // A case may be skipped or fall through. Preserve all possible incoming bindings.
                    for (IJavaStatement entry : control.body) {
                        ReadState before = flow.copy();
                        if (entry instanceof CalculationControl label) scanQuantumReads(label.body);
                        else scanQuantumReads(List.of(entry));
                        flow.join(before);
                    }
                    flow.join(breakReads.peek());
                } finally { breakReads.pop(); scopes.pop(); }
            }
            case BREAK -> { if (!breakReads.isEmpty()) breakReads.peek().join(flow); }
            case CONTINUE -> { if (!continueReads.isEmpty()) continueReads.peek().join(flow); }
            case CASE -> scanQuantumReads(control.body);
            default -> { }
        }
    }

    /**
     * A transfer endpoint whose owner is a local or a fact chosen by a quantum value (accounts[cash > 5].first, a .one with a
     * quantum filter term, an alias of such a local): the read decides which position moves, so it is the same stale
     * read as a quantum condition around the transfer (a for-each over the same filter is reported as a collection).
     */
    private void reportEndpoint(String location, String leg, String endpoint) {
        if (silentScan) return;
        String head = endpoint.split("\\.")[0];
        SppLocalVar local = lookupLocal(head);
        Taint taint = local == null ? null : flow.locals.get(local);
        int dot = endpoint.lastIndexOf('.');
        if (taint != null) taint = new Taint(taint.origin(), head + " (" + taint.source() + ")");
        else if (dot > 0) taint = factRead(endpoint.substring(0, dot));
        if (taint == null) return;
        String what = "the choice of the endpoint " + endpoint + " of " + leg;
        Set<String> reads = Set.of(taint.source());
        if (taint.origin() == ReadOrigin.MOVED) amountReadsPosition(location, what, reads);
        else rule("QUANTUM_AMOUNT_READS_POSITION", location == null ? service.getFuncName() : location, untransferredRead(what, reads));
    }

    /** check(...) may read the positions the update transfers (an after-the-fact check under the lock), nothing else. */
    private void reportCheckReads(RequireStatement require) {
        if (silentScan) return;
        Map<String, ReadOrigin> reads = quantumReads(require.getCondition());
        reads.values().removeIf(origin -> origin == ReadOrigin.MOVED);
        if (!reads.isEmpty()) rule("QUANTUM_AMOUNT_READS_POSITION", require.sourceLocation == null ? service.getFuncName()
                : require.sourceLocation, untransferredRead("a check constraint", reads.keySet()));
    }

    private void reportQuantumReads(String location, String what, IExpression expression, boolean amount) {
        if (silentScan || expression == null) return;
        Map<String, ReadOrigin> reads = quantumReads(expression);
        if (reads.isEmpty()) return;
        if (reads.values().stream().allMatch(origin -> origin == ReadOrigin.MOVED)) {
            amountReadsPosition(location, what, reads.keySet());
            return;
        }
        String where = location == null ? service.getFuncName() : location;
        String message = untransferredRead(what, reads.keySet());
        // Only downgrade an amount when the generator can actually plan the update.
        if (amount && "warning".equals(System.getProperty("spp.rule.QUANTUM_AMOUNT_READS_POSITION"))
                && !com.servpp.lang.emit.native_.QuantumEmit.straight(service))
            error(where + " [QUANTUM_AMOUNT_READS_POSITION] " + message
                    + " (the migration flag does not apply: no code shape exists for this read)");
        else rule("QUANTUM_AMOUNT_READS_POSITION", where, message);
    }

    private String untransferredRead(String what, Collection<String> reads) {
        return service.getFuncName() + ": " + what + " reads " + String.join(", ", reads) + ", a quantum value (directly, or"
                + " through a block-local variable or a fact this update writes). A quantum update's amounts and conditions take parameters and precomputed"
                + " facts only: a position the update does not transfer is neither locked nor sent with the command, so its value"
                + " can be stale when the transfers commit. Compute the decision before `transaction {` and pass it in; if it must"
                + " hold at commit, make the position part of this update's transfers and express the limit as bounds or"
                + " check(...). Run spp-basic explain QUANTUM_AMOUNT_READS_POSITION.";
    }

    private Taint taintOf(IExpression expression) {
        Map<String, ReadOrigin> reads = quantumReads(expression);
        if (reads.isEmpty()) return null;
        var quantum = reads.entrySet().stream().filter(read -> read.getValue() == ReadOrigin.QUANTUM).findFirst();
        return quantum.map(read -> new Taint(ReadOrigin.QUANTUM, read.getKey()))
                .orElseGet(() -> new Taint(ReadOrigin.MOVED, reads.keySet().iterator().next()));
    }

    /** The quantum reads of an expression, by the path as written (a tainted local carries its source). */
    private Map<String, ReadOrigin> quantumReads(IExpression expression) {
        Map<String, ReadOrigin> reads = new LinkedHashMap<>();
        collectQuantumReads(expression, reads);
        return reads;
    }

    private void collectQuantumReads(IExpression expression, Map<String, ReadOrigin> out) {
        switch (expression) {
            case null -> { }
            case Literal ignored -> { }
            case EnumValue ignored -> { }
            case Reference reference -> classifyRead(reference.getValue(), out);
            case ConditionalExpression choice -> {
                collectQuantumReads(choice.getCondition(), out);
                collectQuantumReads(choice.getWhenTrue(), out);
                collectQuantumReads(choice.getWhenFalse(), out);
            }
            case CalculationFunction function -> {
                if (function.qualifiedReference != null) classifyRead(function.qualifiedReference.getValue(), out);
                function.getArguments().forEach(argument -> collectQuantumReads(argument, out));
            }
            case OperationExpression operation -> {
                if (operation.setSubject != null) collectQuantumReads(operation.setSubject, out);
                if (operation.setElements != null) operation.setElements.forEach(element -> collectQuantumReads(element, out));
                collectQuantumReads(operation.getLeft(), out);
                collectQuantumReads(operation.getRight(), out);
            }
            case IOperationExpression operation -> {
                collectQuantumReads(operation.getLeft(), out);
                collectQuantumReads(operation.getRight(), out);
            }
            case ArrayExpression array -> {
                collectQuantumReads(array.source, out);
                // A projection reads the field too, even when an aggregate consumes the result.
                if ((array.indexedField || array.projection) && array.source.getReturnType() instanceof SppClass owner) {
                    var field = owner.getField(array.member);
                    if (field != null && field.isQuantum()) out.put(owner.getName() + "." + array.member, ReadOrigin.QUANTUM);
                }
                if (array.condition != null) {
                    filterElements.push(Optional.ofNullable(elementOf(array.source)));
                    try { collectQuantumReads(array.condition, out); }
                    finally { filterElements.pop(); }
                }
            }
            case ParticipantConstruction construction -> construction.getElements().forEach(element -> collectQuantumReads(element, out));
            case EnumConstruction construction -> collectQuantumReads(construction.getCode(), out);
            default -> out.put(expression.getExpr() + " (an expression this check cannot inspect)", ReadOrigin.QUANTUM);
        }
    }

    private void classifyRead(String path, Map<String, ReadOrigin> out) {
        if (movedPositions.contains(path)) { out.putIfAbsent(path, ReadOrigin.MOVED); return; }
        String head = path.split("\\.")[0];
        for (var filter : filterElements) {
            if (filter.isEmpty()) {
                if (resolve(head) == null) {
                    out.put(path + " (this check cannot type the filter element. Use a direct collection path or "
                            + "assign the collection to a typed local before filtering)", ReadOrigin.QUANTUM);
                    return;
                }
            } else if (filter.get().getField(head) != null) {
                if (quantumElementPath(filter.get(), path)) out.put(path, ReadOrigin.QUANTUM);
                return;
            }
        }
        Taint fact = factRead(path);
        if (fact != null) {
            out.put(fact.source(), fact.origin());
            return;
        }
        SppLocalVar local = lookupLocal(head);
        if (local != null && flow.locals.containsKey(local)) {
            Taint taint = flow.locals.get(local);
            String read = path + " (" + taint.source() + ")";
            if (taint.origin() == ReadOrigin.MOVED) out.putIfAbsent(read, ReadOrigin.MOVED); else out.put(read, ReadOrigin.QUANTUM);
            return;
        }
        if (quantumPath(path)) out.put(path, ReadOrigin.QUANTUM);
    }

    /** Whether some prefix of the path is a quantum field: a participant or alias field, a role path, or an element field of a collection projection. */
    private boolean quantumPath(String path) {
        String[] parts = path.split("\\.");
        if (parts.length > 1 && Set.of("length", "exists", "empty").contains(parts[parts.length - 1])) {
            SppLocalVar owner = resolve(path.substring(0, path.lastIndexOf('.')));
            if (owner != null && owner.getArrayDimension() == 1) return false;
        }
        String prefix = parts[0];
        SppLocalVar previous = resolve(prefix);
        if (previous instanceof SppField field && field.isQuantum()) return true;
        for (int i = 1; i < parts.length; i++) {
            if (previous != null && previous.getArrayDimension() == 1 && previous.getType() instanceof SppClass element
                    && !previous.getName().startsWith("$project.") && element.getField(parts[i]) != null
                    && element.getField(parts[i]).isQuantum()) return true;
            prefix = prefix + "." + parts[i];
            previous = resolve(prefix);
            if (previous instanceof SppField field && field.isQuantum()) return true;
        }
        return false;
    }

    private static boolean quantumElementPath(SppClass element, String path) {
        SppLocalVar current = null;
        SppClass owner = element;
        for (String part : path.split("\\.")) {
            if (owner == null) return false;
            current = owner.getField(part);
            if (current == null) return false;
            if (current.isQuantum()) return true;
            owner = current.getArrayDimension() == 0 && current.getType() instanceof SppClass next ? next : null;
        }
        return false;
    }

    /** Keep unknown or conflicting element types explicit, even if one arm supplied a return type. */
    private SppClass elementOf(IExpression collection) {
        return switch (BlankLiteral.unwrap(collection)) {
            case CalculationFunction function when Set.of("copy", "append", ".reference").contains(function.getName())
                    && !function.getArguments().isEmpty() -> elementOf(function.getArguments().getFirst());
            case OperationExpression op when Set.of("+", "-").contains(op.getOperation().getOperator()) ->
                    elementOf(op.getLeft() == null ? op.getRight() : op.getLeft());
            case Reference ref -> {
                SppLocalVar field = resolve(ref.getValue());
                for (var filter : filterElements) {
                    if (filter.isPresent() && filter.get().getField(ref.getValue()) != null) {
                        field = filter.get().getField(ref.getValue());
                        break;
                    }
                }
                yield field != null && field.getArrayDimension() == 1 && field.getType() instanceof SppClass type ? type : null;
            }
            case ConditionalExpression choice -> {
                // A null alternative contributes no rows and therefore no competing element type.
                var yes = BlankLiteral.unwrap(choice.getWhenTrue());
                var no = BlankLiteral.unwrap(choice.getWhenFalse());
                if (yes instanceof Literal literal && "null".equals(literal.getValue())) yield elementOf(no);
                if (no instanceof Literal literal && "null".equals(literal.getValue())) yield elementOf(yes);
                SppClass first = elementOf(yes);
                yield first == elementOf(no) ? first : null;
            }
            case ArrayExpression array -> {
                SppClass owner = elementOf(array.source);
                if (array.member == null) yield owner;
                if (!array.indexedField && COLLECTION_MEMBERS.contains(array.member))
                    yield "first".equals(array.member) || "last".equals(array.member) ? owner : null;
                // A collection on a selected row, or a projection of a scalar participant field.
                var field = owner == null ? null : owner.getField(array.member);
                yield field != null && field.getType() instanceof SppClass type ? type : null;
            }
            case ParticipantConstruction construction when construction.isCollection()
                    && construction.getReturnType() instanceof SppClass type -> type;
            default -> null;
        };
    }

    private void amountReadsPosition(String location, String what, Collection<String> reads) {
        rule("QUANTUM_AMOUNT_READS_POSITION", location == null ? service.getFuncName() : location, service.getFuncName() + ": " + what
                + " reads " + String.join(", ", reads) + ", a balance this update also transfers (directly or through a block-local variable)."
                + " The read is ambiguous: transfers are unordered and the read sees the snapshot taken when the update starts, not the result of"
                + " an earlier transfer. Compute the intended amounts before"
                + " `transaction {` and pass it in. Run spp-basic explain QUANTUM_AMOUNT_READS_POSITION.");
    }

    private static void quantumTransfers(List<IJavaStatement> statements, List<QuantumTransferStatement> out) {
        for (IJavaStatement statement : statements) {
            if (statement instanceof QuantumTransferStatement transfer) out.add(transfer);
            else if (statement instanceof CalculationControl control) quantumTransfers(control.children(), out);
            else if (statement instanceof CalculationRule rule) {
                quantumTransfers(rule.getWhenTrue(), out);
                quantumTransfers(rule.getWhenFalse(), out);
            }
        }
    }

    private static void quantumEndpointRoots(List<IJavaStatement> statements, Set<String> roots) {
        for (IJavaStatement statement : statements) {
            if (statement instanceof QuantumTransferStatement transfer) {
                roots.add(transfer.source().getValue().split("\\.")[0]);
                roots.add(transfer.destination().getValue().split("\\.")[0]);
            } else if (statement instanceof CalculationControl control) {
                quantumEndpointRoots(control.children(), roots);
            } else if (statement instanceof CalculationRule rule) {
                quantumEndpointRoots(rule.getWhenTrue(), roots);
                quantumEndpointRoots(rule.getWhenFalse(), roots);
            }
        }
    }

    private void quantumUpdateStatements(List<IJavaStatement> statements, Set<String> endpointRoots,
                                         Set<String> locals, Set<String> created) {
        for (IJavaStatement statement : statements) {
            switch (statement) {
                case QuantumTransferStatement ignored -> { }
                case RequireStatement ignored -> { }
                case CalculationRule rule -> {
                    quantumUpdateStatements(rule.getWhenTrue(), endpointRoots, locals, created);
                    quantumUpdateStatements(rule.getWhenFalse(), endpointRoots, locals, created);
                }
                case CalculationServiceCall call -> quantumStatement(call.sourceLocation, "the call " + call.name);
                case CalculationControl control -> {
                    if (control.kind == CalculationControl.Kind.BLOCK && control.appendTarget != null) {
                        quantumStatement(control.sourceLocation, control.appendTarget + " += {...} appends a row that is not a transfer endpoint");
                        continue;
                    }
                    if (control.local != null) {
                        locals.add(control.local.getName());
                        if (control.kind == CalculationControl.Kind.LOCAL && control.condition instanceof ParticipantConstruction construction
                                && !construction.isCollection()) {
                            if (endpointRoots.contains(control.local.getName())) created.add(control.local.getName());
                            else quantumStatement(control.sourceLocation, "new " + construction.getReturnType().getName()
                                    + " creates a row that is not a transfer endpoint");
                        }
                    }
                    quantumUpdateStatements(control.children(), endpointRoots, locals, created);
                }
                case IOperationExpression operation when operation.getOperation() instanceof IAssignOperation assign
                        && operation.getLeft() instanceof Reference target -> {
                    String path = target.getValue(), root = path.split("\\.")[0];
                    String location = operation instanceof AssignExpression source ? source.sourceLocation : null;
                    if (!path.contains(".") && locals.contains(root)) continue;           // a block-local variable
                    if (path.contains(".") && created.contains(root)) continue;           // facts of a new endpoint row
                    if ("+".equals(assign.getAssocOperation()) && operation.getRight() instanceof Reference element
                            && !element.getValue().contains(".") && created.contains(element.getValue())) continue; // attach it
                    quantumStatement(location, "the assignment to " + path + " writes a fact that is not a transfer");
                }
                default -> quantumStatement(null, "a statement that is not a transfer");
            }
        }
    }

    /** A member of an APP push group (a QService-hosted matcher round): the quantum snapshot rule is pending the owner for these, so a warning. */
    private boolean hostedPushGroupMember() {
        var domain = service.getDeclaringDomain();
        return domain != null && domain.getRuleBlock() != null && domain.getRuleBlock().getPushGroups().stream()
                .anyMatch(group -> group.services().contains(service.getFuncName()));
    }

    private int detected = -1;

    /**
     * whether the quantum update holds statements other than transfers and is accepted only through the
     * migration warning (an APP push group member, or spp.rule.QUANTUM_UPDATE_STATEMENT=warning). Such a body keeps
     * its legacy semantics (running reads) until it is migrated.
     */
    public static boolean legacyQuantumBody(SppService service) {
        if (!service.isDeclaredQuantumService() || service.getServiceType() != IConstance.ServiceType.update
                || service.getDeclaredJavaStatements() == null) return false;
        var probe = new BusinessCalculationValidator(service);
        if (!probe.hostedPushGroupMember() && strictQuantumUpdates()) return false;
        probe.detected = 0;
        probe.quantumUpdateStatements(service.getDeclaredJavaStatements());
        return probe.detected > 0;
    }

    private void quantumStatement(String location, String what) {
        if (detected >= 0) { detected++; return; }
        if (hostedPushGroupMember()) {
            if (migrationWarnings != null) migrationWarnings.add((location == null ? service.getFuncName() : location)
                    + " [QUANTUM_UPDATE_STATEMENT] " + service.getFuncName() + ": " + what + " (push group member: still accepted"
                    + " until the hosted matcher is migrated; see docs/quantum-transfer.md).");
            return;
        }
        rule("QUANTUM_UPDATE_STATEMENT", location == null ? service.getFuncName() : location, service.getFuncName() + ": " + what
                + ". A quantum update holds only transfers, the control flow that selects them, block-local variables and new rows"
                + " that are transfer endpoints. Move it before the update (a calculate the scenario calls first) or after it"
                + " (a calculate or update after the quantum update). Run spp-basic explain QUANTUM_UPDATE_STATEMENT.");
    }

    /**
     * until every corpus member is migrated, QUANTUM_UPDATE_STATEMENT is a migration warning by default
     * (the body keeps its legacy running reads); -Dspp.rule.QUANTUM_UPDATE_STATEMENT=error makes it a compile error.
     */
    static boolean strictQuantumUpdates() {
        return "error".equals(System.getProperty("spp.rule.QUANTUM_UPDATE_STATEMENT"));
    }

    private void rule(String rule, String location, String message) {
        String diagnostic = location + " [" + rule + "] " + message;
        if (rule.equals("QUANTUM_UPDATE_STATEMENT") && !strictQuantumUpdates()) {
            if (migrationWarnings != null) migrationWarnings.add(diagnostic);
            return;
        }
        if (rule.equals("QUANTUM_AMOUNT_READS_POSITION")
                && "warning".equals(System.getProperty("spp.rule.QUANTUM_AMOUNT_READS_POSITION"))) {
            if (migrationWarnings != null) migrationWarnings.add(diagnostic);
            return;
        }
        if ((rule.equals("require-enum") || rule.equals("P0-a"))
                && "warning".equals(System.getProperty("spp.rule." + rule))) {
            if (migrationWarnings != null) migrationWarnings.add(diagnostic);
        } else {
            error(diagnostic);
        }
    }
    static final Set<String> TEXT_PROPERTIES = Set.of("length", "isDigital", "isAsciiDigits", "lower", "upper");

    /** The type of a text property: length is an int, lower and upper are text, the others are booleans. */
    static String textPropertyType(String member) {
        return switch (member) { case "length" -> "int"; case "lower", "upper" -> "String"; default -> "boolean"; };
    }
    private static final Set<String> TEXT_OPERATORS = Set.of(com.servpp.lang.general.expr.BusinessCalculationCompiler.TEXT_NUMBER,
            com.servpp.lang.general.expr.BusinessCalculationCompiler.TEXT_AT, com.servpp.lang.general.expr.BusinessCalculationCompiler.TEXT_SLICE,
            com.servpp.lang.general.expr.BusinessCalculationCompiler.TEXT_IN);

    private static String textSpelling(String name) {
        return switch (name) {
            case "#" -> "#text";
            case "<i>" -> "s<i>";
            case "<i:j>" -> "s<i:j>";
            default -> name.strip();
        };
    }

    /** String operators compute in ordinary calculations; quantum transfers and quantum services move amounts only. */
    private void textOnly(String spelling) {
        if (inTransferAmount) error("String operator " + spelling + " is not allowed in a quantum transfer amount. Compute the amount in a calculate.");
        else if (service.isDeclaredQuantumService()) error("String operator " + spelling + " is not allowed in a quantum service. Compute it in a calculate.");
    }

    private Kind textOperator(CalculationFunction function) {
        String name = function.getName();
        textOnly(textSpelling(name));
        var args = function.getArguments();
        String where = function.sourceLocation == null ? "" : function.sourceLocation + " ";
        if (name.equals(com.servpp.lang.general.expr.BusinessCalculationCompiler.TEXT_IN)) {
            IExpression part = args.get(0), whole = args.get(1);
            Kind wholeKind = type(whole), partKind = type(part);
            if (dimensions(whole) == 1) {
                function.membership = true;
                if (wholeKind != Kind.OBJECT || whole.getReturnType() == null) { error(where + "in requires a String or an array on the right."); return Kind.BOOLEAN; }
                var element = new SppLocalVar(whole.getReturnType(), "$sppElement");
                Kind elementKind = fieldKind(element);
                if (elementKind == Kind.OBJECT) error(where + "in tests membership in arrays of numbers, Strings, chars or enums, not participants.");
                else if (dimensions(part) != 0 || partKind != elementKind && !(elementKind == Kind.ENUM && partKind == Kind.STRING)
                        && !(elementKind == Kind.CHAR && partKind == Kind.STRING))
                    error(where + "in requires a value of the array element type " + whole.getReturnType().getName() + ".");
                if (elementKind == Kind.ENUM) validateEnumLiteral(new CalculationReferenceView(whole.getReturnType()), part);
                return Kind.BOOLEAN;
            }
            if ((wholeKind != Kind.STRING && wholeKind != Kind.NULL) || (partKind != Kind.STRING && partKind != Kind.NULL) || dimensions(part) != 0)
                error(where + "in requires two scalar Strings (substring) or a value and an array (membership).");
            return Kind.BOOLEAN;
        }
        Kind text = type(args.get(0));
        if ((text != Kind.STRING && text != Kind.NULL) || dimensions(args.get(0)) != 0) {
            error(where + textSpelling(name) + (name.equals("#") ? " converts a scalar String to a number."
                    : " takes a substring of a scalar String. To compare, write a < b without a following >, or use parentheses."));
        }
        if (name.equals(com.servpp.lang.general.expr.BusinessCalculationCompiler.TEXT_NUMBER)) return Kind.NUMBER;
        for (int i = 1; i < args.size(); i++) {
            IExpression bound = args.get(i);
            if (bound instanceof Literal literal && "null".equals(literal.getValue()) && name.equals("<i:j>")) continue;
            if (type(bound) != Kind.NUMBER) error(where + textSpelling(name) + " requires numeric indexes.");
        }
        function.setReturnType(new SppCompilationUnit("String"));
        return Kind.STRING;
    }

    /**
     * {@code period.months}: the value that a member of an enum with values carries. It is a compile-time table: a
     * member constant, or the chain {@code period == A ? a : period == B ? b : ...}; a missing (null) value reads as
     * the enum's null/other member, else the last one. Every emitter renders the chain like hand-written SPP.
     */
    private Kind enumValue(CalculationFunction function) {
        String member = function.getName().substring(com.servpp.lang.general.expr.BusinessCalculationCompiler.ENUM_VALUE.length());
        var receiver = function.getArguments().get(0);
        Kind kind = type(receiver);
        if (kind == Kind.UNKNOWN) return Kind.UNKNOWN;
        if (receiver instanceof ArrayExpression bracket && bracket.member == null
                && bracket.getReturnType() instanceof SppClass element && element.getField(member) != null) {
            // rows[i].name or rows[cond].name over participants: an ordinary element field, not an enum value
            var access = new ArrayExpression(receiver, null, member, null);
            Kind accessKind = type(access);
            function.lowered = access;
            function.useQualifiedReference = true;
            function.setReturnType(access.getReturnType());
            return accessKind;
        }
        if (kind != Kind.ENUM || dimensions(receiver) != 0 || !(receiver.getReturnType() instanceof SppEnum enumeration)
                || enumeration.valueField(member) == null) {
            error("." + member + " is not a field of the receiver; it is a value of an enum with values (Enum Period(int " + member
                    + ") { ... }), and the receiver is not a single such enum.");
            return Kind.UNKNOWN;
        }
        var field = enumeration.valueField(member);
        IExpression lowered;
        if (receiver instanceof EnumValue constant) {
            lowered = enumLiteral(enumeration.valueOf(constant.item(), member));
        } else {
            var items = enumeration.getItems();
            var fallback = enumeration.getMissingItem() != null ? enumeration.getMissingItem() : items.get(items.size() - 1);
            lowered = enumLiteral(enumeration.valueOf(fallback, member));
            for (int i = items.size() - 1; i >= 0; i--) {
                var item = items.get(i);
                if (item == fallback && i == items.size() - 1 && fallback != enumeration.getMissingItem()) continue;
                var equal = new OperationExpression();
                LogicOperation equality = new LogicOperation();
                equality.setOperator("==");
                equality.setType(IOperation.Opers_Type.Double);
                equal.setOperation(equality);
                equal.setLeft(receiver);
                equal.setRight(new EnumValue(enumeration, item));
                lowered = new ConditionalExpression(equal, enumLiteral(enumeration.valueOf(item, member)), lowered);
            }
        }
        type(lowered);
        function.lowered = lowered;
        function.useQualifiedReference = true;
        function.setReturnType(new SppCompilationUnit(field.type()));
        return switch (field.type()) {
            case "boolean" -> Kind.BOOLEAN;
            case "String" -> Kind.STRING;
            default -> Kind.NUMBER;
        };
    }

    private static IExpression enumLiteral(String text) {
        var literal = new Literal();
        literal.setValue(text);
        return literal;
    }

    /** Lambda parameter naming the collection member in a per-member quantum bound endpoint. */
    public static final String BOUND_MEMBER = "$sppMember";
    static final Set<String> DATE_PROPERTIES = Set.of("year", "month", "day", "dayOfWeek", "dayOfYear", "isLeapYear",
            "daysInMonth", "monthStart", "monthEnd", "yearStart", "yearEnd");
    private static final Set<String> DATE_FUNCTIONS = Set.of(com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_DAYS,
            com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_HOURS, com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_MINUTES,
            com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_SECONDS, com.servpp.lang.general.expr.BusinessCalculationCompiler.DATETIME_OF,
            com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_MONTHS, com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_YEARS,
            com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_IN, com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_OF,
            com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_VALID);

    private static String dateProperty(String name) {
        return switch (name) {
            case "isLeapYear" -> "boolean";
            case "monthStart", "monthEnd", "yearStart", "yearEnd" -> "Date";
            default -> "int";
        };
    }

    static final String MIXED = "Date and DateTime do not mix: write t.date to work with the UTC day of an instant, "
            + "or DateTime(d) for midnight UTC of a Date.";
    /** Calendar fields that an instant does not have: t.date.year is the spelling. */
    static final Set<String> INSTANT_REFUSED = Set.of("year", "month", "day", "hour", "minute", "second", "millisecond",
            "dayOfWeek", "dayOfYear", "isLeapYear", "daysInMonth", "monthStart", "monthEnd", "yearStart", "yearEnd");

    private SppCompilationUnit domainDate() {
        var date = service.getDeclaringDomain() == null ? null : service.getDeclaringDomain().getSppClass(null, "Date");
        return date != null ? date : new SppCompilationUnit("Date");
    }

    /** The path of the DateTime whose UTC day the reference reads (t.at for t.at.date or t.at.date.year), or null. */
    private String instantPath(String path) {
        String[] parts = path.split("\\.");
        for (int i = parts.length - 1; i >= 1; i--) {
            if (!parts[i].equals("date")) continue;
            String receiver = String.join(".", java.util.Arrays.copyOf(parts, i));
            var resolved = resolve(receiver);
            if (resolved != null && resolved.getArrayDimension() == 0 && resolved.getType() != null
                    && "DateTime".equals(resolved.getType().getName()))
                return receiver;
        }
        return null;
    }

    /** t.at.year and the like: a calendar field asked of an instant. */
    private String instantPropertyHint(String path) {
        int dot = path.lastIndexOf('.');
        if (dot < 0) return null;
        var receiver = resolve(path.substring(0, dot));
        String name = path.substring(dot + 1);
        if (receiver == null || receiver.getArrayDimension() != 0 || receiver.getType() == null
                || !"DateTime".equals(receiver.getType().getName())) return null;
        String shown = Character.toLowerCase(path.charAt(0)) + path.substring(1, dot);
        if (Set.of("hour", "minute", "second", "millisecond").contains(name))
            return "DateTime has no property ." + name + ": an instant has no clock fields in S++; the time since midnight UTC is "
                    + "(" + shown + " - DateTime(" + shown + ".date)) / 1 " + (name.equals("millisecond") ? "second" : name) + ".";
        return "DateTime has no property ." + name + ": an instant has no calendar fields in S++; write "
                + shown + ".date" + (name.equals("date") ? "" : "." + name) + " for the UTC day.";
    }

    /**
     * A path inside a filter, slot.room.code: every segment is a single-valued participant field of the element, read like
     * the same path in a loop. A segment that is an array, or a property at the end (slot.on.year), is refused.
     */
    private SppLocalVar elementPath(SppClass element, String path) {
        String[] parts = path.split("\\.");
        SppLocalVar current = element.getField(parts[0]);
        for (int i = 1; i < parts.length; i++) {
            String walked = String.join(".", java.util.Arrays.copyOf(parts, i));
            if (current.getArrayDimension() != 0) {
                error("The path " + path + " in a filter [...] goes through " + walked + ", an array: a filter reads single-valued "
                        + "participant fields only. Loop over " + walked + " with for, or filter " + walked + " itself.");
                return null;
            }
            if (!(current.getType() instanceof SppClass type) || current.getType() instanceof SppEnum) {
                error("The path " + path + " in a filter [...] reads ." + parts[i] + " of " + walked + ", which is not a participant: "
                        + "a filter path ends at a field; properties such as .year, .length or .lower of a path are not supported in a filter.");
                return null;
            }
            current = type.getField(parts[i]);
            if (current == null) {
                error("Undefined participant attribute " + path + " (in a filter [...], " + parts[i] + " is not a field of "
                        + type.getName() + ").");
                return null;
            }
        }
        if (current.getArrayDimension() != 0 && parts.length > 1) {
            error("The path " + path + " in a filter [...] ends at " + path + ", an array: a filter reads single-valued participant "
                    + "fields only; array members and filters of a path are not supported in a filter.");
            return null;
        }
        return current;
    }

    /** Date operators compute in ordinary calculations; quantum transfers and quantum services move amounts only. */
    private void dateOnly(String spelling) {
        if (inTransferAmount) error("Date operator " + spelling + " is not allowed in a quantum transfer amount. Compute the amount in a calculate.");
        else if (service.isDeclaredQuantumService()) error("Date operator " + spelling + " is not allowed in a quantum service. Compute it in a calculate.");
    }

    /** {@code n days} (also months, years, hours, minutes, seconds), {@code d in [a, b]}, Date(...), DateTime(...). */
    private Kind dateFunction(CalculationFunction function) {
        String name = function.getName();
        String where = function.sourceLocation == null ? "" : function.sourceLocation + " ";
        var args = function.getArguments();
        if (name.equals(com.servpp.lang.general.expr.BusinessCalculationCompiler.DATETIME_OF)) {
            dateOnly("DateTime(...)");
            function.setReturnType(new SppCompilationUnit("DateTime"));
            if (args.size() != 1) {
                error(where + "DateTime takes one argument: DateTime(\"2026-12-10T10:00:00Z\") or DateTime(d) of a Date d; "
                        + "an instant is not built from parts.");
                return Kind.INSTANT;
            }
            Kind kind = type(args.get(0));
            if (dimensions(args.get(0)) != 0 || kind != Kind.STRING && kind != Kind.DATE) {
                error(where + "DateTime(x) needs an ISO UTC text, DateTime(\"2026-12-10T10:00:00Z\"), or a Date d (midnight UTC of d).");
                return Kind.INSTANT;
            }
            if (args.get(0) instanceof Literal literal && literal.getValue().startsWith("\"")) {
                String problem = com.servpp.lang.general.expr.InstantText.problem(literal.getValue().substring(1, literal.getValue().length() - 1));
                if (problem != null) error(where + (problem.startsWith("SPP_DATE_RANGE") ? problem : "SPP_DATETIME_INVALID: " + problem));
            }
            return Kind.INSTANT;
        }
        if (name.equals(com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_OF)
                || name.equals(com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_VALID)) {
            boolean valid = name.equals(com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_VALID);
            dateOnly(valid ? "isDate(y, m, d)" : "Date(...)");
            if (args.size() == 1) {
                if (type(args.get(0)) != Kind.STRING || dimensions(args.get(0)) != 0)
                    error(where + "Date(text) needs an ISO date text, Date(\"2026-12-10\").");
            } else for (IExpression argument : args)
                if (type(argument) != Kind.NUMBER || dimensions(argument) != 0)
                    error(where + (valid ? "isDate" : "Date") + "(y, m, d) needs three numbers.");
            function.setReturnType(new SppCompilationUnit(valid ? "boolean" : "Date"));
            return valid ? Kind.BOOLEAN : Kind.DATE;
        }
        if (name.equals(com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_IN)) {
            dateOnly("in [a, b]");
            var kinds = new java.util.ArrayList<Kind>();
            boolean scalars = true;
            for (IExpression argument : args) { kinds.add(type(argument)); scalars &= dimensions(argument) == 0; }
            if (scalars && kinds.stream().allMatch(k -> k == Kind.INSTANT)) { function.instant = true; return Kind.BOOLEAN; }
            if (scalars && kinds.stream().allMatch(k -> k == Kind.DATE)) return Kind.BOOLEAN;
            if (scalars && kinds.stream().allMatch(k -> k == Kind.DATE || k == Kind.INSTANT))
                error(where + "x in [a, b] cannot mix Date and DateTime. " + MIXED);
            else error(where + "d in [a, b] requires three scalar Date values, or three scalar DateTime values.");
            return Kind.BOOLEAN;
        }
        String unit = name.substring(1, name.length() - 1);
        dateOnly("n " + unit + "s");
        IExpression count = args.get(0);
        if (type(count) != Kind.NUMBER || dimensions(count) != 0) error(where + "A date quantity needs a number: n " + unit + "s.");
        else if (count instanceof Literal literal && !literal.getValue().matches("[0-9]+"))
            error(where + "A date quantity is a whole number of " + unit + "s: " + literal.getValue() + ".");
        return Kind.QUANTITY;
    }

    /** The unit of a quantity operand (days, months, years, hours, minutes, seconds), or null. */
    private static String quantityUnit(IExpression value) {
        if (value instanceof OperationExpression operation && "(".equals(operation.getOperation().getOperator()))
            return quantityUnit(operation.getRight());
        if (value instanceof CalculationFunction function && function.getName().startsWith("@")
                && QUANTITY_UNITS.contains(function.getName().substring(1))) return function.getName().substring(1);
        return null;
    }

    static final Set<String> QUANTITY_UNITS = Set.of("days", "months", "years", "hours", "minutes", "seconds");
    private static final Set<String> CLOCK_UNITS = Set.of("hours", "minutes", "seconds");

    private Kind dateOperation(OperationExpression operation, String operator, Kind left, Kind right) {
        dateOnly(operator);
        operation.dateOp = null;
        operation.instant = false;
        String unit = quantityUnit(operation.getRight());
        boolean instants = left == Kind.INSTANT || right == Kind.INSTANT || left == Kind.INSTANT_SPAN;
        if (operation.getLeft() != null) {
            if ((left == Kind.INSTANT || left == Kind.INSTANT_SPAN) && right == Kind.QUANTITY && unit != null
                    && Set.of("months", "years").contains(unit) && Set.of("+", "-", "/").contains(operator)) {
                error("A DateTime moves by fixed units only (days, hours, minutes, seconds): the length of a month or a year "
                        + "varies. Write t.date + n " + unit + " for calendar arithmetic on the UTC day.");
                return Kind.UNKNOWN;
            }
            if ((left == Kind.DATE || left == Kind.SPAN) && right == Kind.QUANTITY && unit != null && CLOCK_UNITS.contains(unit)) {
                error("A Date moves by days, months and years: " + unit + " belong to a DateTime. Write DateTime(d) + n " + unit + ".");
                return Kind.UNKNOWN;
            }
            if ((left == Kind.DATE && right == Kind.INSTANT || left == Kind.INSTANT && right == Kind.DATE)
                    && Set.of("-", "==", "!=").contains(operator)) {
                error("Operator " + operator + " cannot combine a Date and a DateTime. " + MIXED);
                return Kind.UNKNOWN;
            }
            switch (operator) {
                case "+", "-" -> {
                    if (left == Kind.DATE && right == Kind.QUANTITY) {
                        operation.dateOp = operator.equals("+") ? OperationExpression.DateOp.PLUS : OperationExpression.DateOp.MINUS;
                        operation.setReturnType(new SppCompilationUnit("Date"));
                        return Kind.DATE;
                    }
                    if (left == Kind.INSTANT && right == Kind.QUANTITY) {
                        operation.dateOp = operator.equals("+") ? OperationExpression.DateOp.PLUS : OperationExpression.DateOp.MINUS;
                        operation.instant = true;
                        operation.setReturnType(new SppCompilationUnit("DateTime"));
                        return Kind.INSTANT;
                    }
                    if (operator.equals("-") && left == Kind.DATE && right == Kind.DATE) {
                        operation.dateOp = OperationExpression.DateOp.DIFFERENCE;
                        return Kind.SPAN;
                    }
                    if (operator.equals("-") && left == Kind.INSTANT && right == Kind.INSTANT) {
                        operation.dateOp = OperationExpression.DateOp.DIFFERENCE;
                        operation.instant = true;
                        return Kind.INSTANT_SPAN;
                    }
                }
                case "/" -> {
                    if (left == Kind.SPAN && right == Kind.QUANTITY) {
                        operation.dateOp = OperationExpression.DateOp.DIVIDE;
                        return Kind.NUMBER;
                    }
                    if (left == Kind.INSTANT_SPAN && right == Kind.QUANTITY) {
                        operation.dateOp = OperationExpression.DateOp.DIVIDE;
                        operation.instant = true;
                        operation.setReturnType(new SppCompilationUnit("long"));
                        return Kind.NUMBER;
                    }
                }
                case "==", "!=" -> {
                    if (left == Kind.DATE && (right == Kind.DATE || right == Kind.NULL)
                            || right == Kind.DATE && left == Kind.NULL) {
                        operation.dateOp = OperationExpression.DateOp.EQUALITY;
                        return Kind.BOOLEAN;
                    }
                    if (left == Kind.INSTANT && (right == Kind.INSTANT || right == Kind.NULL)
                            || right == Kind.INSTANT && left == Kind.NULL) {
                        operation.dateOp = OperationExpression.DateOp.EQUALITY;
                        operation.instant = true;
                        return Kind.BOOLEAN;
                    }
                }
                default -> { }
            }
        }
        if (instants) {
            error("Operator " + operator + " cannot combine " + left.name().toLowerCase(Locale.ROOT).replace("instant_span", "duration")
                    .replace("instant", "DateTime") + " and " + right.name().toLowerCase(Locale.ROOT).replace("instant_span", "duration")
                    .replace("instant", "DateTime") + ". A DateTime supports t + n hours (minutes, seconds, days), t - n hours, "
                    + "(b - a) / n minutes, == != < <= > >=, t in [a, b] and t.date; a duration b - a is only divided by a quantity.");
            return Kind.UNKNOWN;
        }
        error("Operator " + operator + " cannot combine " + left.name().toLowerCase(Locale.ROOT) + " and "
                + right.name().toLowerCase(Locale.ROOT) + ". Dates support d + n days, d - n months, d - d, (d - d) / 1 day, == != < <= > >=, d in [a, b] and the properties "
                + "year, month, day, dayOfWeek, dayOfYear, isLeapYear, daysInMonth, monthStart, monthEnd, yearStart, yearEnd.");
        return Kind.UNKNOWN;
    }

    /** A typed operand used only to check an enum literal against an enum array's element type. */
    private static final class CalculationReferenceView extends Reference {
        CalculationReferenceView(com.servpp.lang.models.SppCompilationUnit type) { setReturnType(type); }
    }


    // ---- ORDER_KEY_ASSIGNED: an element's order key is fixed while the element is in an ordered collection.
    //
    // The compiler cannot see which collection holds an element, so the rule goes by type: an assignment to an order
    // key fact of an element type of an ordered collection (or of a Role played by that type) is an error unless the
    // element is new in this body and not yet added (exemption A), or this body removed it from every collection ordered
    // by that fact and has not added it back (exemption B). Both end at any service call (a call binds its
    // participants by role, so what it adds or removes cannot be seen here).

    /** The collections an order key fact orders (ids and Owner.field names) and, for a played Role, how it aliases the key. */
    private record OrderKey(Set<String> collections, List<String> names, String alias) { }

    /** Flow facts: locals bound to a new element not yet added anywhere; receivers removed from collections (ids). */
    /**
     * Flow facts: locals bound to a new element not yet added anywhere; receivers removed from collections (ids). A path
     * that left by break or continue is ended: it joins where it jumps to, and adds nothing where the statements go on.
     */
    private static final class KeyFlow {
        final Set<SppLocalVar> fresh = Collections.newSetFromMap(new IdentityHashMap<>());
        final Map<String, Set<String>> removed = new HashMap<>();
        /**
         * SHARED_MEMBER_GLOBAL_KEY_REQUIRED: the stored arrays each named member is in, one map per distinct path (a
         * join keeps both paths' maps, so members added on exclusive branches are never in two arrays on one path).
         */
        final Set<Map<String, Set<String>>> in = new HashSet<>(Set.of(Map.of()));
        boolean ended;
        static KeyFlow empty() { return new KeyFlow(); }
        /** Applies {@code change} to the member arrays of every path. */
        void members(java.util.function.Consumer<Map<String, Set<String>>> change) {
            var next = new HashSet<Map<String, Set<String>>>();
            for (var path : in) {
                var copy = new HashMap<String, Set<String>>();
                path.forEach((member, arrays) -> copy.put(member, new HashSet<>(arrays)));
                change.accept(copy);
                copy.values().removeIf(Set::isEmpty);
                next.add(copy);
            }
            in.clear(); in.addAll(next);
        }
        Set<SppLocalVar> fresh() { return fresh; }
        Map<String, Set<String>> removed() { return removed; }
        KeyFlow copy() {
            var result = empty();
            result.set(this);
            return result;
        }
        /** Keeps what holds on both paths; an ended path holds everything. */
        void retain(KeyFlow other) {
            if (other.ended) return;
            if (ended) { set(other); return; }
            fresh.retainAll(other.fresh);
            in.addAll(other.in);
            // Past this many distinct paths the facts are dropped (the commit-time check still applies).
            if (in.size() > 64) { in.clear(); in.add(Map.of()); }
            removed.entrySet().removeIf(entry -> {
                var kept = other.removed.get(entry.getKey());
                if (kept == null) return true;
                entry.getValue().retainAll(kept);
                return entry.getValue().isEmpty();
            });
        }
        void set(KeyFlow other) {
            fresh.clear(); fresh.addAll(other.fresh);
            removed.clear(); other.removed.forEach((receiver, collections) -> removed.put(receiver, new HashSet<>(collections)));
            in.clear(); in.addAll(other.in);
            ended = other.ended;
        }
        void clear() { fresh.clear(); removed.clear(); in.clear(); in.add(Map.of()); }
        @Override public boolean equals(Object other) {
            return other instanceof KeyFlow flow && ended == flow.ended && fresh.equals(flow.fresh) && removed.equals(flow.removed)
                    && in.equals(flow.in);
        }
        @Override public int hashCode() { return Objects.hash(fresh, removed, ended, in); }
    }

    /** Where break and continue lead from inside a loop or switch: the paths that took them, joined. */
    private static final class KeyJumps {
        final boolean loop;
        KeyFlow breaks, continues;
        KeyJumps(boolean loop) { this.loop = loop; }
        static KeyFlow join(KeyFlow joined, KeyFlow path) {
            if (joined == null) return path.copy();
            joined.retain(path);
            return joined;
        }
    }

    private final Deque<KeyJumps> keyJumps = new ArrayDeque<>();

    /** Order key facts of this domain by receiver type name, then fact name. */
    private Map<String, Map<String, OrderKey>> orderKeys = Map.of();

    private static String collectionId(SppField collection) {
        return collection.getType().getName() + ":" + collection.getArrayOrderKey() + ":" + collection.getName();
    }

    private Map<String, Map<String, OrderKey>> orderKeyFacts() {
        var domain = service.getDeclaringDomain();
        Map<String, Map<String, OrderKey>> keys = new HashMap<>();
        if (domain == null) return keys;
        for (var unit : domain.getMapsOfClass().values()) {
            if (!(unit instanceof SppClass owner) || unit instanceof SppService) continue;
            for (SppField field : owner.getSppFieldList()) {
                if (field.getArrayDimension() != 1 || field.getArrayOrderKey() == null || !(field.getType() instanceof SppClass element)) continue;
                var key = keys.computeIfAbsent(element.getName(), name -> new LinkedHashMap<>())
                        .computeIfAbsent(field.getArrayOrderKey(), name -> new OrderKey(new LinkedHashSet<>(), new ArrayList<>(), null));
                if (key.collections().add(collectionId(field))) key.names().add(owner.getName() + "." + field.getName());
            }
        }
        if (keys.isEmpty()) return keys;
        // A Role played by an element type reads and writes the player's facts: its fact mapped to the order key is the
        // order key. One direction only: a take source is copied by value, so its facts are not the element's. Every hop
        // of a chain of players counts (a Role taken from a Role played by an element type, or from an element type that
        // is itself played by another type), so this repeats until no Role gains a key.
        var roles = domain.getMapsOfClass().values().stream().filter(unit -> unit instanceof SppClass && !(unit instanceof SppService)
                && ((SppClass) unit).getType() == IConstance.CompilationUnitType.role).map(SppClass.class::cast).toList();
        for (int round = 0, changed = 1; changed > 0 && round < 16; round++) {
            changed = 0;
            for (var role : roles)
                for (var player : Arrays.asList(SharedPlayerBinding.playerFacts(domain, role), SharedPlayerBinding.playerHop(domain, role))) {
                    if (player == null || player.getKey() == role || keys.get(player.getKey().getName()) == null) continue;
                    var playerKeys = keys.get(player.getKey().getName());
                    for (var mapped : player.getValue().entrySet()) {
                        var key = playerKeys.get(mapped.getValue());
                        if (key == null) continue;
                        var roleKeys = keys.computeIfAbsent(role.getName(), name -> new LinkedHashMap<>());
                        var known = roleKeys.get(mapped.getKey());
                        if (known != null && known.collections().containsAll(key.collections())) continue;
                        var collections = new LinkedHashSet<String>(known == null ? Set.of() : known.collections());
                        var names = new ArrayList<String>(known == null ? List.of() : known.names());
                        for (String id : key.collections()) if (collections.add(id)) names.add(key.names().get(new ArrayList<>(key.collections()).indexOf(id)));
                        roleKeys.put(mapped.getKey(), new OrderKey(collections, names, known != null ? known.alias()
                                : role.getName() + "." + mapped.getKey() + " is " + player.getKey().getName() + "." + mapped.getValue()
                                + " (" + role.getName() + " is played by " + player.getKey().getName() + ")"));
                        changed++;
                    }
                }
        }
        return keys;
    }

    private void orderKeyAssignments() {
        orderKeys = orderKeyFacts();
        if (orderKeys.isEmpty()) return;
        scopes.push(new HashMap<>());
        keyStatements(service.getDeclaredJavaStatements(), KeyFlow.empty(), true);
        scopes.pop();
    }

    // ---- SHARED_MEMBER_GLOBAL_KEY_REQUIRED: a member whose key is unique only within one array of one owner cannot be
    // in two arrays at once (its row has one owner). The same flow as the order key rule walks the body: a member named
    // by a local is in the arrays it was selected from or added to, less those it was removed from, per path. A member
    // in two arrays at the end of some path is an error; one moved (removed on every path) is not. A service call ends
    // what is known (what it adds cannot be seen here: the commit-time check covers it), as does a second owner of the
    // same array (a.xs += m; b.xs += m), which is one array here.

    /** Element type names whose key is unique only per array and owner; null outside this rule's walk. */
    private Set<String> sharedTypes;
    /** Where each member was last added to each array, and the array's display name, for the report. */
    private final Map<String, String> sharedAdds = new HashMap<>(), sharedNames = new HashMap<>();

    /**
     * Runs the SHARED_MEMBER_GLOBAL_KEY_REQUIRED walk of this body; {@code ownerScoped} are the stored member types whose
     * key comes from {@code ordered by K unique} alone (no number(...), no APP key), {@code keys} their key facts.
     */
    public List<String> validateSharedMembers(Map<String, String> ownerScoped) {
        if (ownerScoped.isEmpty() || service.getDeclaredJavaStatements() == null) return errors;
        sharedTypes = ownerScoped.keySet();
        orderKeys = orderKeyFacts();
        scopes.push(new HashMap<>());
        var flow = KeyFlow.empty();
        keyStatements(service.getDeclaredJavaStatements(), flow, false);
        scopes.pop();
        var reported = new HashSet<String>();
        if (!flow.ended) for (var path : flow.in)
            for (var member : path.entrySet()) {
                if (member.getValue().size() < 2 || !reported.add(member.getKey())) continue;
                var arrays = member.getValue().stream().sorted().toList();
                String type = arrays.getFirst().substring(0, arrays.getFirst().indexOf(':'));
                String location = arrays.stream().map(id -> sharedAdds.get(member.getKey() + "\u0000" + id))
                        .filter(Objects::nonNull).findFirst().orElse("");
                rule("SHARED_MEMBER_GLOBAL_KEY_REQUIRED", location, type + " is added to "
                        + arrays.stream().map(sharedNames::get).collect(java.util.stream.Collectors.joining(" and "))
                        + " at once. A member in two arrays at once needs a system-wide key: add number(" + type + "."
                        + ownerScoped.get(type) + ", \"P\") on the service that appends it, or an APP key. Run spp-basic explain"
                        + " SHARED_MEMBER_GLOBAL_KEY_REQUIRED.");
            }
        return errors;
    }

    /** The id of a stored array of an owner-scoped member type (element type and field name), else null. */
    private String sharedArray(SppLocalVar collection) {
        if (sharedTypes == null || !(collection instanceof SppField field) || field.getArrayDimension() != 1
                || !(field.getType() instanceof SppClass element) || !sharedTypes.contains(element.getName())) return null;
        String id = element.getName() + ":" + field.getName();
        sharedNames.putIfAbsent(id, (field.getParent() == null ? "" : field.getParent().getName() + ".") + field.getName());
        return id;
    }

    /** The stored array a local is bound from: a selection or iteration over it (xs[...].first, for (m : xs)). */
    private String sharedSource(IExpression value) {
        if (sharedTypes == null || value == null) return null;
        if (value instanceof ArrayExpression array) {
            var chain = CollectionChain.of(array);
            if (chain == null || chain.baseLocal || chain.projection != null) return null;
            if (chain.basePath != null) return sharedArray(resolve(chain.basePath));
            return chain.base == null ? null : sharedSource(chain.base);
        }
        return referenced(value) instanceof Reference reference ? sharedArray(resolve(reference.getValue())) : null;
    }

    private void sharedBind(SppLocalVar local, IExpression value, KeyFlow flow) {
        if (sharedTypes == null) return;
        String name = local.getName(), source = sharedSource(value);
        flow.members(arrays -> {
            arrays.remove(name);
            if (source != null) arrays.put(name, new HashSet<>(Set.of(source)));
        });
    }

    private void keyStatements(List<IJavaStatement> statements, KeyFlow flow, boolean report) {
        for (IJavaStatement statement : statements) {
            switch (statement) {
                case CalculationServiceCall call -> flow.clear();
                case CalculationRule rule -> {
                    var otherwise = flow.copy();
                    keyScoped(rule.getWhenTrue(), flow, report);
                    keyScoped(rule.getWhenFalse(), otherwise, report);
                    flow.retain(otherwise);
                }
                case CalculationControl control -> keyControl(control, flow, report);
                case IOperationExpression assignment when assignment.getOperation() instanceof IAssignOperation operator
                        && assignment.getLeft() instanceof Reference target -> keyAssignment(assignment, operator, target, flow, report);
                default -> { }
            }
        }
    }

    private void keyScoped(List<IJavaStatement> body, KeyFlow flow, boolean report) {
        scopes.push(new HashMap<>());
        keyStatements(body, flow, report);
        scopes.pop();
    }

    private void keyDeclare(SppLocalVar local, boolean fresh, KeyFlow flow) {
        scopes.peek().put(local.getName(), local);
        rebound(local.getName(), flow);
        if (fresh) flow.fresh().add(local); else flow.fresh().remove(local);
    }

    /** A local now names another value: what was known about the old one no longer applies. */
    private static void rebound(String name, KeyFlow flow) {
        flow.removed().keySet().removeIf(receiver -> receiver.equals(name) || receiver.startsWith(name + "."));
    }

    private void keyControl(CalculationControl control, KeyFlow flow, boolean report) {
        switch (control.kind) {
            case BLOCK -> keyScoped(control.body, flow, report);
            case LOCAL -> {
                if (control.local != null) {
                    boolean fresh = control.condition != null && freshValue(control.condition, control.local.getType());
                    if (control.condition != null && !fresh) endFresh(control.condition, flow);
                    keyDeclare(control.local, fresh, flow);
                    sharedBind(control.local, control.condition, flow);
                }
                keyStatements(control.body, flow, report);
            }
            case PICK -> { if (control.local != null) { keyDeclare(control.local, false, flow); sharedBind(control.local, null, flow); } }
            case WHILE, FOR, EACH -> {
                scopes.push(new HashMap<>());
                keyStatements(control.init, flow, report);
                // What holds at the start of every iteration: the entry facts minus what one iteration (including a path
                // that continues) can undo.
                var entry = flow.copy();
                for (int pass = 0; ; pass++) {
                    var end = entry.copy();
                    keyIteration(control, end, false);
                    var next = entry.copy();
                    next.retain(end);
                    if (next.equals(entry)) break;
                    entry = next;
                    if (pass > 64) { entry.clear(); break; }
                }
                var breaks = keyIteration(control, entry.copy(), report).breaks;
                // After the loop: the loop ended at its head, or a path broke out of it.
                if (breaks != null) entry.retain(breaks);
                flow.set(entry);
                scopes.pop();
            }
            case SWITCH -> {
                // Cases fall through: a case starts from the switch entry or from the end of the case before it. The
                // switch ends after the last case, at a break, or (without default) at the entry.
                scopes.push(new HashMap<>());
                var jumps = new KeyJumps(false);
                keyJumps.push(jumps);
                KeyFlow previous = null;
                boolean exhaustive = false;
                for (IJavaStatement caseStatement : control.body) {
                    if (!(caseStatement instanceof CalculationControl entry)) continue;
                    if (entry.condition == null) exhaustive = true;
                    var path = flow.copy();
                    if (previous != null) path.retain(previous);
                    keyStatements(entry.body, path, report);
                    previous = path;
                }
                keyJumps.pop();
                scopes.pop();
                var after = previous == null ? flow.copy() : previous;
                if (jumps.breaks != null) after.retain(jumps.breaks);
                if (!exhaustive) after.retain(flow);
                flow.set(after);
            }
            case BREAK -> {
                var target = keyJumps.peek();
                if (target != null) target.breaks = KeyJumps.join(target.breaks, flow);
                flow.ended = true;
            }
            case CONTINUE -> {
                var target = keyJumps.stream().filter(jumps -> jumps.loop).findFirst().orElse(null);
                if (target != null) target.continues = KeyJumps.join(target.continues, flow);
                flow.ended = true;
            }
            default -> { }
        }
    }

    /** One pass over a loop body; a path that continues rejoins before the update. */
    private KeyJumps keyIteration(CalculationControl control, KeyFlow flow, boolean report) {
        scopes.push(new HashMap<>());
        var jumps = new KeyJumps(true);
        keyJumps.push(jumps);
        if (control.kind == CalculationControl.Kind.EACH && control.local != null) {
            keyDeclare(control.local, false, flow);
            sharedBind(control.local, control.condition, flow);
        }
        keyStatements(control.body, flow, report);
        if (jumps.continues != null) flow.retain(jumps.continues);
        keyStatements(control.update, flow, report);
        keyJumps.pop();
        scopes.pop();
        return jumps;
    }

    private void keyAssignment(IOperationExpression assignment, IAssignOperation operator, Reference target, KeyFlow flow, boolean report) {
        String path = target.getValue();
        String compound = operator.getAssocOperation();
        IExpression right = assignment.getRight();
        var resolved = resolve(path);
        if (resolved != null && resolved.getArrayDimension() == 1) {
            String change = "+".equals(compound) || "-".equals(compound) ? compound : null;
            IExpression element = change == null ? null : right;
            if (compound == null && right instanceof OperationExpression operation && operation.collectionDimension == 1
                    && operation.getLeft() != null && Set.of("+", "-").contains(operation.getOperation().getOperator())) {
                change = operation.getOperation().getOperator();
                element = operation.getRight();
            }
            String id = resolved instanceof SppField field && field.getArrayOrderKey() != null ? collectionId(field) : null;
            String array = change == null ? null : sharedArray(resolved);
            if (array != null && referenced(element) instanceof Reference member && !member.getValue().contains(".")) {
                String name = member.getValue();
                boolean added = "+".equals(change);
                if (added) sharedAdds.put(name + "\u0000" + array, assignment instanceof AssignExpression source
                        && source.sourceLocation != null ? source.sourceLocation : "");
                flow.members(arrays -> {
                    if (added) arrays.computeIfAbsent(name, k -> new HashSet<>()).add(array);
                    else if (arrays.containsKey(name)) arrays.get(name).remove(array);
                });
            }
            if ("-".equals(change)) {
                if (id != null && referenced(element) instanceof Reference removed)
                    flow.removed().computeIfAbsent(removed.getValue(), receiver -> new HashSet<>()).add(id);
                return;
            }
            // Added (or the collection replaced): the element is a member now, and anything added to this collection may
            // be an element that was removed under another name.
            endFresh(change == null ? right : element, flow);
            if (id != null) flow.removed().values().forEach(collections -> collections.remove(id));
            // A whole collection parameter replaced (rows = xs;) takes the new elements' facts into its existing elements,
            // by position: those elements may be members, and they have no name to remove.
            if (report && change == null && compound == null && !path.contains(".") && lookupLocal(path) == null
                    && !(right instanceof Literal literal && "null".equals(literal.getValue()))
                    && resolved.getType() instanceof SppClass elementType && !orderKeys.isEmpty())
                wholeKeyWrite(assignment instanceof AssignExpression source && source.sourceLocation != null ? source.sourceLocation : "",
                        path + "[]", elementType, null, true, flow, new HashSet<>());
            return;
        }
        int dot = path.lastIndexOf('.');
        var local = dot < 0 ? lookupLocal(path) : null;
        if (local != null) {
            if (compound != null) return;
            boolean fresh = freshValue(right, local.getType());
            if (!fresh) endFresh(right, flow);
            rebound(path, flow);
            sharedBind(local, right, flow);
            if (fresh) flow.fresh().add(local); else flow.fresh().remove(local);
            return;
        }
        if (compound == null && !takeCopy(right, target.getReturnType() != null ? target.getReturnType()
                : resolved == null ? null : resolved.getType())) endFresh(right, flow);
        if (!report || orderKeys.isEmpty()) return;
        String location = assignment instanceof AssignExpression source && source.sourceLocation != null ? source.sourceLocation : "";
        if (dot > 0) {
            String receiver = path.substring(0, dot);
            var owner = resolve(receiver);
            var facts = owner == null || owner.getArrayDimension() != 0 || owner.getType() == null ? null : orderKeys.get(owner.getType().getName());
            var key = facts == null ? null : facts.get(path.substring(dot + 1));
            if (key != null) {
                if (!keyExempt(receiver, key, flow))
                    orderKeyAssigned(location, owner.getType().getName() + "." + path.substring(dot + 1), receiver, key);
                return;
            }
        }
        if (dot < 0 && compound == null && resolved != null && resolved.getArrayDimension() == 0 && resolved.getType() instanceof SppClass type) {
            // A whole participant parameter assigned: the existing object takes the value's facts in place, nested
            // participants and collection elements included. A value of its own type writes every fact; a take writes the
            // facts it maps, by name or by expression. A participant fact assigned through a path (p.f = v) is not checked:
            // it is the documented way to keep a selected member for later services.
            if (right instanceof Literal literal && "null".equals(literal.getValue())) return;
            Set<String> written = null;
            var take = right.getReturnType() == null || right.getReturnType().getName().equals(type.getName()) ? null : takeMapping(right, type);
            if (take != null) {
                written = new HashSet<>();
                for (var fact : take.valueFields().keySet()) written.add(fact.getName());
                for (var fact : type.getSppFieldList()) if (take.hasExpression(fact.getName())) written.add(fact.getName());
            }
            wholeKeyWrite(location, path, type, written, false, flow, new HashSet<>());
            return;
        }
    }

    /**
     * Reports the first order key a whole-object write of {@code type} at {@code receiver} reaches and does not exempt:
     * its own key facts ({@code written}, or all when null), then those of the participants it holds, recursively. An
     * element of a held collection has no name here, so its key is never exempt. Returns whether it reported.
     */
    private boolean wholeKeyWrite(String location, String receiver, SppClass type, Set<String> written, boolean element,
                                  KeyFlow flow, Set<String> visiting) {
        if (!visiting.add(type.getName())) return false;
        try {
            var facts = orderKeys.get(type.getName());
            if (facts != null) for (var fact : facts.entrySet()) {
                if (written != null && !written.contains(fact.getKey())) continue;
                if (element || !keyExempt(receiver, fact.getValue(), flow)) {
                    orderKeyAssigned(location, type.getName() + "." + fact.getKey(), receiver, fact.getValue());
                    return true;
                }
            }
            for (SppField field : type.getSppFieldList()) {
                if (written != null && !written.contains(field.getName())) continue;
                if (field.isQuantum() || field.isSyntheticRolePerformer() || field.getArrayDimension() > 1
                        || !(field.getType() instanceof SppClass nested)) continue;
                boolean many = field.getArrayDimension() == 1;
                if (wholeKeyWrite(location, receiver + "." + field.getName() + (many ? "[]" : ""), nested, null,
                        element || many, flow, visiting)) return true;
            }
            return false;
        } finally {
            visiting.remove(type.getName());
        }
    }

    private boolean keyExempt(String receiver, OrderKey key, KeyFlow flow) {
        if (!receiver.contains(".")) {
            var local = lookupLocal(receiver);
            if (local != null && flow.fresh().contains(local)) return true;
        }
        var removed = flow.removed().get(receiver);
        return removed != null && removed.containsAll(key.collections());
    }

    private void orderKeyAssigned(String location, String fact, String receiver, OrderKey key) {
        boolean several = key.names().size() > 1;
        String subject = key.alias() == null ? fact : key.alias() + ", which";
        if (receiver.contains("[]")) {
            // An element of a collection written in place has no name: no remove and add back reaches it.
            String root = receiver.split("[.\\[]", 2)[0];
            var parameter = resolve(root);
            String local = parameter == null || parameter.getType() == null ? "a local"
                    : parameter.getType().getName() + (parameter.getArrayDimension() == 1 ? "[]" : "") + " next = ...;";
            rule("ORDER_KEY_ASSIGNED", location, subject + " orders " + String.join(", ", key.names())
                    + ", and assigning " + root + " as a whole writes into the elements of " + receiver.replace("[]", "")
                    + ", which may be in " + (several ? "those collections" : "that collection")
                    + ". An element written in place has no name, so no remove (xs -= m) and add back (xs += m) reaches it."
                    + " Assign the value to a local instead (" + local + "). Run spp-basic explain ORDER_KEY_ASSIGNED.");
            return;
        }
        rule("ORDER_KEY_ASSIGNED", location, subject + " orders " + String.join(", ", key.names())
                + ", so it cannot be assigned while the element may be in " + (several ? "those collections" : "that collection")
                + ". Remove it first (xs -= " + receiver + (several ? " from each of them" : "") + "), assign the key, then add it back (xs += "
                + receiver + "), in this body. Run spp-basic explain ORDER_KEY_ASSIGNED.");
    }

    /** A value that is a new element: {@code new T()}, a copy, or a take used as a value (a copy of its source). */
    private boolean freshValue(IExpression value, SppCompilationUnit target) {
        if (value instanceof ParticipantConstruction construction) return !construction.isCollection();
        if (value instanceof CalculationFunction function && "copy".equals(function.getName())) return true;
        return takeCopy(value, target);
    }

    private boolean takeCopy(IExpression value, SppCompilationUnit target) {
        return value != null && target != null && value.getReturnType() != null
                && !value.getReturnType().getName().equals(target.getName()) && takeMapping(value, target) != null;
    }

    /** Locals the value may hand on by reference (an alias, a collection element, a conditional branch) are no longer new. */
    private void endFresh(IExpression value, KeyFlow flow) {
        Set<String> names = new HashSet<>();
        aliasedLocals(value, names);
        for (String name : names) {
            var local = lookupLocal(name);
            if (local != null) flow.fresh().remove(local);
        }
    }

    /** The expression a name stands for: a name that could also be a function is a function wrapping its reference. */
    private static IExpression referenced(IExpression value) {
        return value instanceof CalculationFunction function && ".reference".equals(function.getName())
                && function.getArguments().size() == 1 ? function.getArguments().getFirst() : value;
    }

    private static void aliasedLocals(IExpression value, Set<String> names) {
        switch (referenced(value)) {
            case null -> { }
            case Reference reference -> { if (!reference.getValue().contains(".")) names.add(reference.getValue()); }
            case ConditionalExpression choice -> { aliasedLocals(choice.getWhenTrue(), names); aliasedLocals(choice.getWhenFalse(), names); }
            case ParticipantConstruction construction -> construction.getElements().forEach(element -> aliasedLocals(element, names));
            case OperationExpression operation when operation.collectionDimension == 1 -> {
                aliasedLocals(operation.getLeft(), names); aliasedLocals(operation.getRight(), names);
            }
            case IOperationExpression operation when operation.getOperation() != null && "(".equals(operation.getOperation().getOperator()) -> aliasedLocals(operation.getRight(), names);
            default -> { }
        }
    }

    private void error(String message) { errors.add("Business calculation " + service.getName() + ": " + message); }
}
