package com.servpp.service.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import com.servpp.service.Scenario;
import com.servpp.service.ngr.ParallelGroup;
import com.servpp.service.server.DefaultServiceContainer;
import java.util.function.Supplier;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Entry scope (A half): the front-end entry opens the ScheduledServices Scope when its thread has none, so a scheduled
 * run's published result reaches the request; a Scope the caller already opened stays the current one, and the entry
 * never leaves a Scope on its (pooled) thread. The entry opens one only in a container holding a scheduling service.
 */
public class GeneratedServiceEntryScheduleScopeTest {
    /** A trigger with APP after-schedules: its registration makes the container a scheduling one. */
    private static final class Trigger implements com.servpp.service.Service, ScheduledServices {
        public void runScheduledServices(Object[] arguments) { }
        public Object execute(Object... role) { throw new AssertionError("not called"); }
        public String getName() { return "d.trigger"; }
    }

    private static final Trigger TRIGGER = new Trigger();

    @BeforeClass public static void registerATrigger() {
        DefaultServiceContainer.getInstance().registerService(TRIGGER.getName(), TRIGGER);
    }

    @AfterClass public static void clearTheContainer() {
        DefaultServiceContainer.getInstance().clear();
    }

    private static Scenario scenario(Supplier<Object> body) {
        return new Scenario() {
            public String getName() { return "d.run"; }
            public String startTransaction() { return null; }
            public void endTransaction(String id) { }
            public Object execute(Object... args) {
                GeneratedServiceEntry.enterScenario(this);
                return body.get();
            }
        };
    }

    private static Object enter(Scenario scenario) {
        return GeneratedServiceEntry.dispatch(scenario, scenario::execute);
    }

    private static Object published(String name) {
        return ScheduledServices.Invocation.result("d", name, Object.class);
    }

    /** Whether a publish on this thread lands anywhere (a Scope is current). */
    private static boolean threadHasScope() {
        ScheduledServices.publish("d", "probe", "probe");
        return published("probe") != null;
    }

    @Test public void a1_theEntryOpensAScopeWhenTheThreadHasNone() {
        assertFalse(threadHasScope());
        Object report = new Object();
        Object seen = HttpRouteServer.enter(scenario(() -> {
            ScheduledServices.publish("d", "report", report);
            return published("report");
        }), null);
        assertSame("the scheduled result is visible inside the request", report, seen);
    }

    @Test public void a2_anOuterScopeIsNotShadowed() {
        Object report = new Object();
        try (var outer = ScheduledServices.open()) {
            enter(scenario(() -> {
                ScheduledServices.publish("d", "report", report);
                return null;
            }));
            assertSame("the harness reads the report on its own Scope", report, outer.result("d", "report", Object.class));
        }
    }

    @Test public void a3_theEntryLeavesNoScopeBehind() {
        enter(scenario(() -> {
            ScheduledServices.publish("d", "report", "r");
            return null;
        }));
        assertFalse(threadHasScope());
    }

    @Test public void a4_aFailingScenarioLeavesNoScopeBehind() {
        var failure = assertThrows(IllegalArgumentException.class, () -> enter(scenario(() -> {
            ScheduledServices.publish("d", "report", "r");
            throw new IllegalArgumentException("scenario failed");
        })));
        assertEquals("scenario failed", failure.getMessage());
        assertFalse(threadHasScope());
    }

    @Test public void a5_theOuterScopeIsCurrentAgainAfterTheEntry() {
        Object after = new Object();
        try (var outer = ScheduledServices.open()) {
            enter(scenario(() -> null));
            ScheduledServices.publish("d", "after", after);
            assertSame(after, outer.result("d", "after", Object.class));
        }
        assertFalse(threadHasScope());
    }

    @Test public void a6_aScopeLeftOpenInsideTheEntryIsClearedFromTheThread() {
        ScheduledServices.Scope[] leaked = new ScheduledServices.Scope[1];
        try {
            var order = assertThrows(IllegalStateException.class, () -> enter(scenario(() -> {
                leaked[0] = ScheduledServices.open();
                ScheduledServices.publish("d", "inner", "leaked");
                return null;
            })));
            assertEquals("SCHEDULE_SCOPE_ORDER", order.getMessage());
            assertFalse("no Scope stays on the thread", threadHasScope());
            Object next = new Object();
            Object[] seen = (Object[]) enter(scenario(() -> {
                ScheduledServices.publish("d", "next", next);
                return new Object[] { published("inner"), published("next") };
            }));
            assertNull("the next request does not see the leaked Scope", seen[0]);
            assertSame("the next request gets a Scope of its own", next, seen[1]);
        } finally {
            // Without the fix the leaked Scope is still current here; close it so later tests start clean.
            if (leaked[0] != null) try { leaked[0].close(); } catch (IllegalStateException alreadyCleared) { }
        }
    }

    @Test public void a7_aParallelGroupMemberPublishesIntoTheEntryScope() {
        Object left = new Object();
        Object right = new Object();
        Object[] seen = (Object[]) enter(scenario(() -> {
            ParallelGroup.concurrently(
                    () -> ScheduledServices.publish("d", "left", left),
                    () -> ScheduledServices.publish("d", "right", right));
            return new Object[] { published("left"), published("right") };
        }));
        assertNotNull(seen);
        assertSame(left, seen[0]);
        assertSame(right, seen[1]);
        assertFalse(threadHasScope());
    }

    @Test public void a8_aContainerWithoutSchedulingServicesOpensNoScope() {
        var container = DefaultServiceContainer.getInstance();
        container.clear();
        try {
            Object seen = enter(scenario(() -> {
                ScheduledServices.publish("d", "report", "r");
                return published("report");
            }));
            assertNull("no Scope: nothing in the container publishes", seen);
            assertFalse(threadHasScope());
        } finally {
            container.registerService(TRIGGER.getName(), TRIGGER);
        }
    }

    @Test public void a9_registeringASchedulingServiceAgainOpensTheScopeAgain() {
        var container = DefaultServiceContainer.getInstance();
        container.clear();
        try {
            assertNull(enter(scenario(() -> {
                ScheduledServices.publish("d", "report", "r");
                return published("report");
            })));
        } finally {
            container.registerService(TRIGGER.getName(), TRIGGER);
        }
        Object report = new Object();
        assertSame("the next entry opens a Scope again", report, enter(scenario(() -> {
            ScheduledServices.publish("d", "report", report);
            return published("report");
        })));
        assertFalse(threadHasScope());
    }
}
