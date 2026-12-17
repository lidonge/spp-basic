package com.servpp.generator.openapi;

import org.junit.rules.ExternalResource;

/**
 * A-534 makes every non-transfer statement inside a quantum update a compile error. The OPEX matcher fixtures
 * (opex-trading, opex-trading-v011, v011-two-books) still write order and report facts inside the update; their
 * migration waits for the owner decision on the hosted matcher, so these tests compile them with the staged-migration
 * setting {@code spp.rule.QUANTUM_UPDATE_STATEMENT=warning}.
 */
final class MatcherMigrationPending extends ExternalResource {
    private static final String KEY = "spp.rule.QUANTUM_UPDATE_STATEMENT";
    private String previous;

    @Override protected void before() { previous = System.setProperty(KEY, "warning"); }

    @Override protected void after() {
        if (previous == null) System.clearProperty(KEY); else System.setProperty(KEY, previous);
    }
}
