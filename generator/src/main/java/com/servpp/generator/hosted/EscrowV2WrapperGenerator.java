package com.servpp.generator.hosted;

import com.servpp.amount.PrefabArtifact;
import com.servpp.calc.CanonicalJson;

import java.util.List;
import java.util.Map;

/** Emits the escrow SPI entry point around an ordinary checked hosted calculation. */
public final class EscrowV2WrapperGenerator {
    private static final String SPI_MODE = "escrow-v2";
    private static final String VERSION = "2";

    public record Sources(HostedJavaGenerator.Source calculation, HostedJavaGenerator.Source wrapper) { }

    private EscrowV2WrapperGenerator() { }

    public static Sources generate(String domain, Map<String, Object> calc, Map<String, Object> pool,
                                   Map<String, PrefabArtifact> prefabs) {
        return generate(domain, calc, pool, prefabs, Map.of());
    }

    public static Sources generate(String domain, Map<String, Object> calc, Map<String, Object> pool,
                                   Map<String, PrefabArtifact> prefabs, Map<String, Object> sink) {
        var calculation = HostedJavaGenerator.generate(domain, calc, pool, prefabs, sink);
        String inputHash = hash(List.of(calculation.java(), SPI_MODE, VERSION));
        String className = calculation.className();
        String domainPackage = className.substring(0, className.lastIndexOf(".h"));
        String pkg = domainPackage + ".h" + inputHash;
        String name = "Escrow_" + className.substring(className.lastIndexOf('.') + 1);
        String source = """
                package %s;

                import com.servpp.calc.CalcBudget;
                import com.servpp.hosted.spi.BookView;
                import com.servpp.hosted.spi.CanonicalWriter;
                import com.servpp.hosted.spi.EscrowCalculationBinding;
                import com.servpp.hosted.spi.EscrowCalculationBinding.Call;
                import com.servpp.hosted.spi.MatchUnit;
                import com.servpp.hosted.spi.HostedNumbers;
                import java.util.Objects;
                import java.util.Set;

                public final class %s<O> implements MatchUnit<Call<O>> {
                    private final %s calculation = new %s();
                    private final EscrowCalculationBinding<O> binding;

                    public %s(EscrowCalculationBinding<O> binding) {
                        this.binding = Objects.requireNonNull(binding);
                    }

                    @Override
                    public String calcRef() { return calculation.calcRef(); }

                    @Override
                    public String poolRef() { return calculation.poolRef(); }

                    @Override
                    public Call<O> decode(byte[] payload) {
                        return new Call<>(binding.decode(payload));
                    }

                    @Override
                    public Outcome match(Call<O> order, BookView view, Funds funds, CalcBudget budget,
                                         int attempt, Set<QRef> excluded) {
                        order.reset();
                        if (calculation.usesSlotParticipants() && calculation.supportsFixedPoint()) {
                            var rollback = budget.checkpoint();
                            try {
                                return run(order, binding.begin(order.order(), view, funds, budget, attempt, excluded),
                                           budget, true);
                            } catch (HostedNumbers.RetryDecimal retry) {
                                rollback.run();
                            }
                        }
                        return run(order, binding.begin(order.order(), view, funds, budget, attempt, excluded),
                                   budget, false);
                    }

                    private Outcome run(Call<O> order, EscrowCalculationBinding.Invocation invocation,
                                        CalcBudget budget, boolean fixed) {
                        var call = calculation.bind(invocation);
                        if (fixed) {
                            calculation.lockReadFixed(call, invocation.query(), invocation);
                            calculation.executeFixed(call, invocation, budget);
                        } else {
                            calculation.lockRead(call, invocation.query(), invocation);
                            calculation.execute(call, invocation, budget);
                        }
                        calculation.results(call, invocation);
                        var writer = new CanonicalWriter();
                        calculation.encodeResults(call, writer);
                        return order.complete(invocation.outcome(), writer);
                    }

                    @Override
                    public void encodeReply(Call<O> order, Outcome outcome, CanonicalWriter writer) {
                        order.encode(outcome, writer);
                    }
                }
                """.formatted(pkg, name, className, className, name);
        return new Sources(calculation, new HostedJavaGenerator.Source(pkg + "." + name, source));
    }

    private static String hash(Object value) {
        return CanonicalJson.hash(CanonicalJson.encode(value));
    }
}
