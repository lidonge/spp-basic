package com.servpp.pushdown;

import java.util.Set;

/** The capability advertisement used by deployment and by the hosted verifier. */
public record HostedCapabilities(Set<String> capabilities, Set<String> artifactVersions,
                                 int maxPoolRead, int maxSteps, int maxLegs) {
    public HostedCapabilities {
        capabilities = Set.copyOf(capabilities);
        artifactVersions = Set.copyOf(artifactVersions);
    }

    public void require(String target) {
        if (!capabilities.contains("HOSTED_CALCULATE") || !artifactVersions.contains("spp-calc/1")
                || maxPoolRead <= 0 || maxSteps <= 0 || maxLegs <= 0) {
            throw new PushdownException("BACKEND_UNSUPPORTED", target,
                    "The target must advertise HOSTED_CALCULATE, spp-calc/1 and positive execution limits.");
        }
    }
}
