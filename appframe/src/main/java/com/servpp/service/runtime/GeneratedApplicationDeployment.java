package com.servpp.service.runtime;

/** Installs the application selected from the generated index. */
public final class GeneratedApplicationDeployment {
    private GeneratedApplicationDeployment() { }

    /** @deprecated The pinned spp-distributed client tests still reference this signature.
     * Only DeploymentCompiler can combine domain catalogs. */
    @Deprecated(forRemoval = true)
    static void merge(java.util.Properties target, java.util.Properties source) {
        throw new UnsupportedOperationException("Domain catalogs must be merged by DeploymentCompiler during generation.");
    }

    public static GeneratedApplication install(LocalGeneratedServiceRuntime runtime, String applicationName) {
        var index = GeneratedApplications.load();
        String name = applicationName == null ? index.applicationOf(null) : applicationName;
        if (!index.applications().containsKey(name))
            throw new IllegalStateException("APP_APPLICATION_NOT_DECLARED: " + name);
        var application = index.bootLocal(name, runtime);
        runtime.install(application);
        return application;
    }
}
