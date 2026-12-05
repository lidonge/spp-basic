package com.servpp.calc;

/** Limits for one invocation. Each executed statement costs one step and each transfer at most two legs. */
public final class CalcBudget {
    public static final int MAX_POOL_READ = 256;
    public static final int MAX_STEPS = 65_536;
    public static final int MAX_LEGS = 4_096;
    public static final String EXCEEDED = "QUANTUM_BUDGET_EXCEEDED";

    private int steps;
    private int legs;
    private final int maxSteps;
    private final int maxLegs;

    public CalcBudget(int maxSteps, int maxLegs) {
        if (maxSteps < 0 || maxLegs < 0) throw new IllegalArgumentException("Negative budget");
        this.maxSteps = maxSteps;
        this.maxLegs = maxLegs;
    }

    /** Save the budget before a speculative execution that may retry with exact arithmetic. */
    public Runnable checkpoint() {
        int priorSteps = steps;
        int priorLegs = legs;
        return () -> {
            steps = priorSteps;
            legs = priorLegs;
        };
    }

    public void step() {
        if (steps >= maxSteps) throw new ArithmeticException(EXCEEDED);
        steps++;
    }

    public void transfer() {
        if (maxLegs - legs < 2) throw new ArithmeticException(EXCEEDED);
        legs += 2;
    }

    public <T> T pool(T collection, int size, int bound) {
        if (size > bound) throw new ArithmeticException(EXCEEDED);
        return collection;
    }
}
