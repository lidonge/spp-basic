package com.servpp.amount;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Evaluates the amount transfers of one command against the balances its positions hold when the command starts,
 * and turns them into per-position deltas. The only place that decides the sign, the scale and the self-transfer
 * rules, so the LOCAL journal store and QService answer identically.
 *
 * <p>Every expression reads the start-of-command balances, whatever the statement order: an earlier transfer of
 * the same command does not change what a later one reads.
 */
public final class AmountResolver {
    private AmountResolver() { }

    /**
     * One {@code from -> to : expression}. {@code operands} binds each {@code $name} of the expression to a position
     * key (any string the caller uses to read balances), {@code params} supplies each {@code @name}.
     */
    public record Transfer(String from, String to, AmountExpr expression, Map<String, String> operands,
                           Map<String, BigDecimal> params) {
        public Transfer {
            operands = Map.copyOf(operands);
            params = Map.copyOf(params);
            for (String name : expression.operands())
                if (!operands.containsKey(name)) throw new AmountException(AmountException.OPERAND_MISSING, "$" + name);
            for (String name : expression.params())
                if (!params.containsKey(name)) throw new AmountException(AmountException.OPERAND_MISSING, "@" + name);
        }
    }

    public record Resolution(List<BigDecimal> amounts, Map<String, BigDecimal> deltas) { }

    /**
     * @param startValue the balance a position key holds at the start of the command, null when it does not exist
     * @param maxScale   the most decimals an amount may carry (the positions' storage scale), negative for no limit
     */
    public static Resolution resolve(List<Transfer> transfers, Function<String, BigDecimal> startValue,
                                     PrefabRegistry prefabs, int maxScale) {
        List<BigDecimal> amounts = new ArrayList<>();
        Map<String, BigDecimal> deltas = new LinkedHashMap<>();
        for (Transfer transfer : transfers) {
            if (transfer.from().equals(transfer.to())) throw new AmountException(AmountException.SELF_TRANSFER, transfer.from());
            BigDecimal amount = transfer.expression().evaluate(new AmountExpr.Env() {
                @Override public BigDecimal operand(String name) { return startValue.apply(transfer.operands().get(name)); }
                @Override public BigDecimal param(String name) { return transfer.params().get(name); }
                @Override public PrefabArtifact prefab(String name, String hash) {
                    if (prefabs == null) throw new AmountException(AmountException.FUNCTION_UNKNOWN, name);
                    return prefabs.find(name, hash);
                }
            });
            if (amount.signum() < 0) throw new AmountException(AmountException.INVALID_AMOUNT, "negative amount " + amount.toPlainString());
            amount = amount.signum() == 0 ? BigDecimal.ZERO : amount.stripTrailingZeros();
            if (amount.scale() < 0) amount = amount.setScale(0);
            if (amount.precision() > AmountExpr.MAX_AMOUNT_PRECISION)
                throw new AmountException(AmountException.ARITHMETIC, "amount exceeds " + AmountExpr.MAX_AMOUNT_PRECISION + " digits");
            if (maxScale >= 0 && amount.scale() > maxScale)
                throw new AmountException(AmountException.SCALE, "amount " + amount.toPlainString() + " has more than "
                        + maxScale + " decimals; round it explicitly");
            amounts.add(amount);
            deltas.merge(transfer.from(), amount.negate(), BigDecimal::add);
            deltas.merge(transfer.to(), amount, BigDecimal::add);
        }
        return new Resolution(List.copyOf(amounts), deltas);
    }
}
