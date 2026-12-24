package com.servpp.service.ngr;

import static org.junit.Assert.assertEquals;

import com.servpp.service.Service;
import com.servpp.service.runtime.ScheduledServices;
import com.servpp.service.transaction.HostedPushBinding;
import org.junit.Test;

/**
 * A trigger bound to a hosted push group has its after-schedules run by QService: the local runtime does not run
 * them again (a local run would publish over the report QService returned, now that the entry of a container
 * with scheduling services has a Scope).
 */
public class LocalBlocksHostedSchedulesTest {
    private static final class Trigger implements Service, ScheduledServices, HostedPushBinding.GeneratedService {
        private final boolean hosted;
        private int runs;

        private Trigger(boolean hosted) { this.hosted = hosted; }

        @Override public boolean hasHostedPushBinding() { return hosted; }
        @Override public void runScheduledServices(Object[] arguments) { runs++; }
        @Override public Object execute(Object... role) { throw new AssertionError("not called"); }
        @Override public String getName() { return "d.recordBuy"; }
    }

    @Test public void aHostedPushTriggerDoesNotRunItsSchedulesLocally() {
        var trigger = new Trigger(true);
        LocalBlocks.schedules(trigger, new Object[] { "order" });
        assertEquals(0, trigger.runs);
    }

    @Test public void aLocalTriggerRunsItsSchedulesOnce() {
        var trigger = new Trigger(false);
        LocalBlocks.schedules(trigger, new Object[] { "order" });
        assertEquals(1, trigger.runs);
    }
}
