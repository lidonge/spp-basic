package com.servpp.lang.emit.native_;

import com.servpp.lang.models.app.RuleBlock;

/**
 * NGR seam (docs/ngr/extension-points.md). S8: .spptest to JUnit, generated provider fakes and fault injection.
 * Owned by one slice; SppService/SppDomain keep only one-line hook getters delegating here.
 */
public final class TestEmit {
    private TestEmit() { }

    /**
     * Test probes are present only when PHY says {@code config testHooks = "on"} or the domain's APP declares example
     * runs (faults, barriers, JDBC faults). Both are generation-time facts; a domain without them has no probe code.
     */
    public static boolean probes(RuleBlock rules) {
        if (rules == null) return false;
        return "on".equalsIgnoreCase(rules.getPhysicalConfiguration().getOrDefault("testHooks", "off").strip())
                || !rules.getExampleFaults().isEmpty() || !rules.getExampleBarriers().isEmpty()
                || !rules.getExampleJdbcFaults().isEmpty();
    }

    /** First statement of an atomic service body: barrier, gate and before-fault of the test probe. */
    public static String probeEntry(RuleBlock rules, String serviceName) {
        return probes(rules) ? "        com.servpp.service.runtime.ExampleServiceFaults.enter(\"" + serviceName + "\");\n" : "";
    }

    /** Statement run after the service completed normally: JDBC fault arming, after-fault, follow-up arming. */
    public static String probeExit(RuleBlock rules, String serviceName) {
        return probes(rules) ? "        com.servpp.service.runtime.ExampleServiceFaults.exit(\"" + serviceName + "\");\n" : "";
    }
}
