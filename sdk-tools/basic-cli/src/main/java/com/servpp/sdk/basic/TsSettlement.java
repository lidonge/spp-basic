package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.lang.models.app.expr.*;
import com.servpp.sdk.CompilationException;

import java.util.*;

import static com.servpp.sdk.basic.SpringDomainEmitter.variable;
import static com.servpp.sdk.basic.TsNestEmitter.*;

final class TsSettlement {
    private final TsRepository repository;

    TsSettlement(TsRepository repository) {
        this.repository = repository;
    }

    void emit(StringBuilder ts, String indent, SppScenario scenario, SppServiceCall call)
            throws CompilationException {
        var atomic = call.getCallee();
        var body = atomic.getDeclaredJavaStatements();
        if (body == null || body.size() != 1 || !(body.getFirst() instanceof QuantumTransferStatement transfer))
            throw unsupported("quantum update other than one two-leg transfer in " + atomic.getFuncName());

        var bounds = new HashMap<String, QuantumCallBound>();
        for (var bound : call.getQuantumBounds()) {
            if (bound.perMemberMinimum || bound.perMemberMaximum || bounds.putIfAbsent(bound.path, bound) != null)
                throw unsupported("collection or repeated bounds in " + scenario.getFuncName());
        }
        var aliases = new HashMap<String, String>();
        var parameters = TsScenarios.parameters(atomic);
        for (int index = 0; index < parameters.size(); index++)
            aliases.put(parameters.get(index).getName(), call.getSppParameterList().get(index).getName());

        ts.append(indent).append("await settle(trx,\n");
        int debitScale = leg(ts, indent + "  ", scenario, call, transfer.source(), aliases, bounds);
        int creditScale = leg(ts, indent + "  ", scenario, call, transfer.destination(), aliases, bounds);
        if (debitScale != creditScale || !bounds.isEmpty())
            throw unsupported("different balance scales or a bound outside the transfer in " + scenario.getFuncName());
        var amount = new TsExpressions(atomic, aliases).value(transfer.amount());
        ts.append(indent).append("  ").append(debitScale).append(", () => ").append(amount).append(",\n")
                .append(indent).append(");\n");
    }

    private int leg(StringBuilder ts, String indent, SppScenario scenario, SppServiceCall call, Reference endpoint,
                    Map<String, String> aliases, Map<String, QuantumCallBound> bounds) throws CompilationException {
        String[] path = endpoint.getValue().split("\\.");
        String argument = path.length == 2 ? aliases.get(path[0]) : null;
        var participant = call.getSppParameterList().stream().filter(parameter -> parameter.getName().equals(argument))
                .findFirst().orElse(null);
        var table = participant != null && participant.getType() instanceof SppClass model
                ? repository.playerTable(model) : null;
        var column = table == null ? null : table.column(path[1]);
        if (table == null || table.keys().size() != 1 || column == null || !column.field().isQuantum()
                || !column.type().startsWith("DECIMAL(")
                || !Set.of("int", "long", "String").contains(table.key().field().getType().getName()))
            throw unsupported("transfer endpoint without a scalar key and fixed-scale balance " + endpoint.getValue());
        var bound = bounds.remove(argument + "." + path[1]);
        var expressions = new TsExpressions(scenario);
        String name = variable(argument);
        ts.append(indent).append("{\n");
        property(ts, indent, "table", table.name());
        property(ts, indent, "keyColumn", table.key().name());
        property(ts, indent, "balanceColumn", column.name());
        property(ts, indent, "attribute", quote(table.model().getName() + "." + column.property()));
        property(ts, indent, "key", name + "." + table.key().property());
        property(ts, indent, "minimum", bound == null || bound.minimum == null ? "null" : expressions.value(bound.minimum));
        property(ts, indent, "maximum", bound == null || bound.maximum == null ? "null" : expressions.value(bound.maximum));
        property(ts, indent, "hydrate", "(balance) => { " + name + "." + path[1] + " = balance; }");
        ts.append(indent).append("},\n");
        return Integer.parseInt(column.type().substring(column.type().indexOf(',') + 1, column.type().length() - 1).trim());
    }

    private static void property(StringBuilder ts, String indent, String key, String value) {
        ts.append(indent).append("  ").append(key).append(": ").append(value).append(",\n");
    }
}
