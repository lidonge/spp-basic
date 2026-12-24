package com.servpp.service.server;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class DefaultServiceContainerTest {
    /** The container discovers nothing (no /services.properties, NGR): it holds only what is registered. */
    @Test
    public void containerHoldsOnlyRegisteredServices() {
        DefaultServiceContainer container = new DefaultServiceContainer();
        assertNull(container.getService("test"));
        var service = new TestService();
        container.registerService("test", service);
        assertSame(service, container.getService("test"));
    }

    /** A-1224: whether the entry needs a ScheduledServices Scope is decided when services are registered. */
    @Test
    public void schedulingIsDecidedAtRegistration() {
        DefaultServiceContainer container = new DefaultServiceContainer();
        assertFalse(container.scheduling);
        container.registerService("test", new TestService());
        assertFalse("a service without schedules or push group", container.scheduling);
        container.registerService("trigger", new TriggerService());
        assertTrue("a service with APP after-schedules", container.scheduling);
        container.clear();
        assertFalse(container.scheduling);
        container.loadFromList(java.util.List.of(new TestService(), new PushMemberService()));
        assertTrue("a hosted push group member", container.scheduling);
    }

    public static class TriggerService extends TestService implements com.servpp.service.runtime.ScheduledServices {
        @Override public void runScheduledServices(Object[] arguments) { }
    }

    public static class PushMemberService extends TestService
            implements com.servpp.service.transaction.HostedPushBinding.GeneratedService {
        @Override public boolean hasHostedPushBinding() { return false; }
    }

    public static class TestService implements com.servpp.service.Service {
        @Override
        public Object execute(Object... role) {
            return null;
        }

        @Override
        public String getName() {
            return "test";
        }
    }
}
