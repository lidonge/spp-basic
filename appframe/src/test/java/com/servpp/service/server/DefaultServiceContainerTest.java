package com.servpp.service.server;

import org.junit.Test;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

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
