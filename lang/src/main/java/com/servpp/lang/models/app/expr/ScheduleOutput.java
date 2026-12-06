package com.servpp.lang.models.app.expr;

import com.servpp.lang.models.SppService;
import com.servpp.lang.models.SharedPlayerBinding;

import java.util.HashSet;
import java.util.Set;
import java.util.function.UnaryOperator;

/** Checks definite initialization of the fields of a fresh scheduled participant. */
public final class ScheduleOutput {
    private boolean written;
    private boolean readBeforeWrite;

    private ScheduleOutput() { }

    public static boolean isOutputOnly(SppService service, String name) {
        var checker = new ScheduleOutput();
        checker.statements(service.getDeclaredJavaStatements(), new HashSet<>(),
                path -> path.equals(name) || path.startsWith(name + ".") ? path : null);
        return checker.written && !checker.readBeforeWrite;
    }

    private void statements(java.util.List<IJavaStatement> statements, Set<String> initialized,
                            UnaryOperator<String> resolve) {
        if (statements == null) return;
        for (var statement : statements) {
            switch (statement) {
                case CalculationRule rule -> {
                    read(rule.getCondition(), initialized, resolve);
                    var whenTrue = new HashSet<>(initialized);
                    var whenFalse = new HashSet<>(initialized);
                    statements(rule.getWhenTrue(), whenTrue, resolve);
                    statements(rule.getWhenFalse(), whenFalse, resolve);
                    whenTrue.retainAll(whenFalse);
                    initialized.addAll(whenTrue);
                }
                case CalculationControl control -> {
                    statements(control.init, initialized, resolve);
                    read(control.condition, initialized, resolve);
                    control.pickKeys.forEach(key -> read(key.match(), initialized, resolve));
                    var body = control.kind == CalculationControl.Kind.BLOCK ? initialized : new HashSet<>(initialized);
                    statements(control.body, body, resolve);
                    statements(control.update, body, resolve);
                }
                case CalculationServiceCall call when call.callee != null -> {
                    var formals = call.callee.getServiceBody().getSppLocalVarList();
                    statements(call.callee.getDeclaredJavaStatements(), initialized, path -> {
                        String[] parts = path.split("\\.", 2);
                        for (int i = 0; i < formals.size(); i++) {
                            if (!formals.get(i).getName().equals(parts[0])) continue;
                            String actual = path(call.resolvedArguments.get(i), resolve);
                            if (actual == null || parts.length == 1) return actual;
                            var view = call.roleBindings.get(i);
                            String suffix = view == null ? parts[1] : SharedPlayerBinding.sourcePath(view.fields(), parts[1]);
                            return suffix == null ? null : actual + "." + suffix;
                        }
                        return null;
                    });
                }
                case RequireStatement require -> {
                    read(require.getCondition(), initialized, resolve);
                    read(require.getRejectionCode(), initialized, resolve);
                }
                case QuantumTransferStatement transfer -> {
                    read(transfer.source(), initialized, resolve);
                    read(transfer.destination(), initialized, resolve);
                    read(transfer.amount(), initialized, resolve);
                }
                case IOperationExpression operation when operation.getOperation() instanceof IAssignOperation assignment
                        && operation.getLeft() instanceof CalculationReference target -> {
                    read(operation.getRight(), initialized, resolve);
                    if (assignment.getAssocOperation() != null) read(target, initialized, resolve);
                    String path = path(target, resolve);
                    if (path != null) {
                        int separator = path.lastIndexOf('.');
                        if (separator >= 0 && path.indexOf('.') != separator)
                            check(path.substring(0, separator), initialized);
                        written = true;
                        initialized.add(path);
                    }
                }
                case IExpression expression -> read(expression, initialized, resolve);
                default -> { }
            }
        }
    }

    private void check(String path, Set<String> initialized) {
        if (path != null && initialized.stream().noneMatch(value -> path.equals(value) || path.startsWith(value + ".")))
            readBeforeWrite = true;
    }

    private void read(IExpression expression, Set<String> initialized, UnaryOperator<String> resolve) {
        switch (expression) {
            case CalculationReference reference -> check(path(reference, resolve), initialized);
            case ArrayExpression array -> {
                read(array.source, initialized, resolve);
                read(array.condition, initialized, resolve);
            }
            case IOperationExpression operation -> {
                read(operation.getLeft(), initialized, resolve);
                read(operation.getRight(), initialized, resolve);
            }
            case CalculationFunction function -> function.getArguments().forEach(value -> read(value, initialized, resolve));
            case ConditionalExpression choice -> {
                read(choice.getCondition(), initialized, resolve);
                read(choice.getWhenTrue(), initialized, resolve);
                read(choice.getWhenFalse(), initialized, resolve);
            }
            case ParticipantConstruction construction ->
                    construction.getElements().forEach(value -> read(value, initialized, resolve));
            case EnumConstruction construction -> read(construction.getCode(), initialized, resolve);
            case null, default -> { }
        }
    }

    private static String path(CalculationReference reference, UnaryOperator<String> resolve) {
        if (reference.local || reference.filterReceiver != null) return null;
        return resolve.apply(reference.getValue());
    }
}
