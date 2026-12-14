package com.servpp.service.runtime;

/** Installs the application selected from the generated index. */
public final class GeneratedApplicationDeployment {
    private GeneratedApplicationDeployment() { }

    public static GeneratedApplication install(LocalGeneratedServiceRuntime runtime, String applicationName) {
        var index = GeneratedApplications.load();
        String name = applicationName == null ? index.applicationOf(null) : applicationName;
        if (!index.applications().containsKey(name))
            throw new IllegalStateException("APP_APPLICATION_NOT_DECLARED: " + name);
        index.configure(name, runtime);
        var application = index.boot(name, runtime.wiring());
        runtime.install(application);
        return application;
    }
}
