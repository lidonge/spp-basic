package com.servpp.service.runtime;


/** Technical service faults, enabled only by the declarative example runtime. */
public final class ExampleServiceFaults {
    private static final ThreadLocal<Plan> CURRENT = new ThreadLocal<>();
    private ExampleServiceFaults() {}
    public static Runnable bind(Runnable action) {
        Plan captured = CURRENT.get();
        return () -> {
            Plan previous = CURRENT.get();
            if (captured == null) CURRENT.remove(); else CURRENT.set(captured);
            try { action.run(); }
            finally { if (previous == null) CURRENT.remove(); else CURRENT.set(previous); }
        };
    }

    public static Scope activate(String service, String timing) {
        return activate(service, timing, 1, null);
    }

    public static Scope activate(String service, String timing, int times, String afterService) {
        Plan plan = null;
        if (service != null) {
            if (service.isBlank() || !("before".equals(timing) || "after".equals(timing))
                    || times < 1 || (afterService != null && afterService.isBlank())) {
                throw new IllegalArgumentException("Invalid example service fault");
            }
            plan = new Plan(service, timing, times, afterService);
        } else if (timing != null || times != 1 || afterService != null) {
            throw new IllegalArgumentException("Example fault timing requires a service");
        }
        Plan previous = CURRENT.get();
        if (plan == null) CURRENT.remove(); else CURRENT.set(plan);
        return new Scope(plan, previous);
    }

    /** Emitted at the entry of every atomic service of a domain generated with PHY {@code testHooks}. */
    public static void enter(String name) {
        ExampleServiceBarrier.before(name);
        trigger(name, "before");
    }

    /** Emitted after the normal completion of such a service. */
    public static void exit(String name) {
        ExampleJdbcFaults.arm(name);
        trigger(name, "after");
        arm(name);
    }

    private static void trigger(String service, String timing) {
        Plan plan = CURRENT.get();
        if (plan == null) return;
        synchronized (plan) {
        if (plan.armed && plan.fired < plan.times
                && plan.service.equals(service) && plan.timing.equals(timing)) {
            plan.fired++;
            throw new IllegalStateException("EXAMPLE_SERVICE_FAULT");
        }
        }
    }
    private static void arm(String service) {
        Plan plan = CURRENT.get();
        if (plan != null) synchronized (plan) { if (service.equals(plan.afterService)) plan.armed = true; }
    }
    private static final class Plan {
        private final String service, timing, afterService;
        private final int times;
        private int fired;
        private boolean armed;
        private Plan(String service, String timing, int times, String afterService) {
            this.service = service; this.timing = timing; this.times = times; this.afterService = afterService;
            this.armed = afterService == null;
        }
    }
    public static final class Scope implements AutoCloseable {
        private final Plan plan, previous;
        private Scope(Plan plan, Plan previous) { this.plan = plan; this.previous = previous; }
        public void verifyTriggered() {
            if (plan != null && plan.fired != plan.times) {
                throw new IllegalStateException("EXAMPLE_FAULT_NOT_TRIGGERED: " + plan.service + " " + plan.fired + "/" + plan.times);
            }
        }
        @Override public void close() { if (previous == null) CURRENT.remove(); else CURRENT.set(previous); }
    }
}
