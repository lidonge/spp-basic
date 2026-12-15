package com.servpp.service.runtime;

/** Source adapter for existing callers. All application selection goes through the generated index. */
public final class GeneratedApplicationDeployment {
    private GeneratedApplicationDeployment() { }

    /** @deprecated The pinned spp-distributed client tests still reference this signature.
     * Only DeploymentCompiler can combine domain catalogs. */
    @Deprecated(forRemoval = true)
    static void merge(java.util.Properties target, java.util.Properties source) {
        throw new UnsupportedOperationException("Domain catalogs must be merged by DeploymentCompiler during generation.");
    }

    @SuppressWarnings("removal")
    public static GeneratedApplication install(LocalGeneratedServiceRuntime runtime, String applicationName) {
        return runtime.install(applicationName).application();
    }
}
