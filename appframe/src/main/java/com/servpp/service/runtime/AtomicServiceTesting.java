package com.servpp.service.runtime;

import com.servpp.service.Service;
import com.servpp.service.repository.CurrentObjectContext;

/** Local generated atomic entry for tests using the installed application deployment. */
public final class AtomicServiceTesting {
    private AtomicServiceTesting() { }

    public static Object invokeAtomic(GeneratedApplication application, String name, Object request) {
        Service service = application.services().get(name);
        if (service == null || !isAtomic(application.serviceKind(name))) {
            throw new IllegalArgumentException("Expected a registered local generated atomic service: " + name);
        }
        if (service instanceof com.servpp.service.ngr.RoleAttaching roles) roles.sppAttachRoles(request);
        return GeneratedServiceEntry.inService(() -> CurrentObjectContext.withObjects(
                new Object[] { request }, () -> service.execute(request)));
    }

    private static boolean isAtomic(GeneratedServiceKind kind) {
        return switch (kind) {
            case ATOMIC_QUERY, ATOMIC_UPDATE, ATOMIC_CHECK, ATOMIC_CALCULATE -> true;
            default -> false;
        };
    }
}
