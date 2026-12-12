package com.servpp.lang.emit.native_;

import com.servpp.lang.general.IConstance;
import com.servpp.lang.models.SppCompilationUnit;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.ScopeItem;

import java.util.ArrayList;
import java.util.List;

/**
 * NGR seam (docs/ngr/extension-points.md). S6: saga, compensation, remote compensation, TCC, remote/backend emission.
 * Owned by one slice; SppService/SppDomain keep only one-line hook getters delegating here.
 *
 * Owner decision 12-12: the Community native target is single-process. Distributed features (TCC, APP compensation
 * rules, remote or asynchronous scopes) are rejected at generation time, like the Spring Boot and TypeScript targets;
 * Enterprise regenerates them later.
 */
public final class DistEmit {
    private DistEmit() { }

    /** Generation-time diagnostics for constructs the Community native target does not generate. */
    public static List<String> communityDiagnostics(SppDomain domain) {
        List<String> errors = new ArrayList<>();
        for (SppCompilationUnit unit : domain.getMapsOfClass().values()) {
            if (!(unit instanceof SppService service) || service.getScopeItem() == null) continue;
            ScopeItem scope = service.getScopeItem();
            String at = " on " + service.getFuncName();
            if (!scope.isLocal())
                errors.add("Community native target does not generate remote scope" + at + " (Enterprise feature)");
            if (scope.isAsync())
                errors.add("Community native target does not generate async scope" + at + " (Enterprise feature)");
            if (scope.hasCompensationServices() || scope.hasRemoteCompensationServices())
                errors.add("Community native target does not generate APP compensation rules" + at + " (Enterprise feature)");
            if (scope.hasTccLifecycleServices() || scope.hasTccReservationRules()
                    || scope.getTransactionType() == IConstance.TransactionType.tcc)
                errors.add("Community native target does not generate TCC" + at + " (Enterprise feature)");
        }
        return errors;
    }
}
