package com.servpp.service.transaction;

import com.servpp.service.extension.DistributedExtensions;
import com.servpp.service.extension.HostedPushRuntime;

import java.util.List;

/**
 * The generated-code entry for an APP push group. Open Basic runs the generated body locally; when the QService
 * client of spp-distributed is on the classpath and binds the group to a hosted release, the call runs there.
 */
public final class HostedPushBinding {
    public interface GeneratedService {
        boolean hasHostedPushBinding();
    }

    private static volatile List<HostedPushRuntime> runtimes;

    private HostedPushBinding() { }

    private static List<HostedPushRuntime> runtimes() {
        List<HostedPushRuntime> loaded = runtimes;
        if (loaded == null) runtimes = loaded = List.copyOf(DistributedExtensions.load(HostedPushRuntime.class));
        return loaded;
    }

    public static boolean isBound(String domain, String group) {
        for (HostedPushRuntime runtime : runtimes()) if (runtime.isBound(domain, group)) return true;
        return false;
    }

    /** Called from the normal generated atomic-service body; false runs the local body. */
    public static boolean invoke(String domain, String group, String service, String[] names, Object[] arguments) {
        for (HostedPushRuntime runtime : runtimes())
            if (runtime.invoke(domain, group, service, names, arguments)) return true;
        return false;
    }
}
