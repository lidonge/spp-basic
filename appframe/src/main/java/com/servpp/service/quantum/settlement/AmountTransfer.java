package com.servpp.service.quantum.settlement;

import com.servpp.amount.AmountExpr;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One {@code from -> to : expression} whose amount depends on balances: the store that holds the positions
 * evaluates it itself, after it locked them, with the shared {@link AmountExpr} evaluator. {@code $name} reads the
 * balance an operand position holds when the command starts, {@code @name} is a decimal the scenario supplied.
 * Capability {@code SERVER_SIDE_AMOUNT}; see docs/server-side-amount.md.
 */
public record AmountTransfer(LogicalQuantumKey from, LogicalQuantumKey to, String expr,
                             Map<String, LogicalQuantumKey> operands, Map<String, String> params) {
    public AmountTransfer {
        from = Values.required(from, "from");
        to = Values.required(to, "to");
        AmountExpr parsed = AmountExpr.parse(expr);
        expr = parsed.canonical();
        operands = new LinkedHashMap<>(Values.required(operands, "operands"));
        params = new LinkedHashMap<>(Values.required(params, "params"));
        for (String name : parsed.operands())
            if (!operands.containsKey(name)) throw new IllegalArgumentException("expression reads $" + name + " without a position");
        for (String name : parsed.params())
            if (!params.containsKey(name)) throw new IllegalArgumentException("expression reads @" + name + " without a value");
        params.forEach((name, value) -> Values.number(value, "parameter " + name));
        operands = Map.copyOf(operands);
        params = Map.copyOf(params);
    }

    public AmountExpr expression() { return AmountExpr.parse(expr); }

    public Map<String, BigDecimal> decimalParams() {
        Map<String, BigDecimal> result = new LinkedHashMap<>();
        params.forEach((name, value) -> result.put(name, new BigDecimal(value)));
        return result;
    }
}
