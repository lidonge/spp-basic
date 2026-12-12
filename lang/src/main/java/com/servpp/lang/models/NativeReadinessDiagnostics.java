package com.servpp.lang.models;

import com.servpp.lang.models.app.AppSemanticMigrationPlan;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Compile-time home of what the generic runtime used to compute at start-up from {@code app-semantic-migration.properties}:
 * the APP semantic migration warnings (NGR slice S7). The generated application no longer reads any catalog, so the
 * generator reports these as diagnostics while it still holds the model.
 */
public final class NativeReadinessDiagnostics {
    private NativeReadinessDiagnostics() { }

    /** The migration warnings of a generated domain, in the runtime's order, without the ones the runtime suppressed. */
    public static List<String> appMigrationWarnings(SppDomain domain) {
        var suppressed = new LinkedHashSet<String>();
        for (AppSemanticMigrationPlan plan : domain.appSemanticMigrationPlans())
            // The runtime dropped the legacy contract-signer notes: they are migration bookkeeping, not findings.
            if ("CONTRACT_SIGNER_FIELD".equals(plan.migrationType()) && plan.recommendation() != null) suppressed.add(plan.recommendation());
        var result = new ArrayList<String>();
        for (String warning : domain.appSemanticMigrationWarnings())
            if (warning != null && !warning.isBlank() && !suppressed.contains(warning)) result.add(warning);
        return List.copyOf(new LinkedHashSet<>(result));
    }
}
