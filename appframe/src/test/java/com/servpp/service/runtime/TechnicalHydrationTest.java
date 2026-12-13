package com.servpp.service.runtime;

import com.servpp.service.Service;
import com.servpp.service.server.DefaultServiceContainer;
import org.junit.Test;
import static org.junit.Assert.*;

/** Repository hydration outside a scenario needs an explicit technical scope; atomic services stay scenario-only. */
public class TechnicalHydrationTest {
    public static class Doc extends com.servpp.service.ngr.TestModel { private String name; public String getName() { return name; } public void setName(String v) { name = v; } }
    public interface Find extends Service { void find(Doc doc); }
    public static class Finder implements Find, com.servpp.service.ngr.GeneratedCall { @SuppressWarnings("unchecked") @Override public void $call(Object[] a) { find((Doc) a[0]); } @Override public java.lang.reflect.Type[] $parameterTypes() { return new java.lang.reflect.Type[]{ Doc.class }; }
        int calls;
        public String getName() { return "hydration.find"; }
        public Object execute(Object... args) { find((Doc) args[0]); return null; }
        public void find(Doc doc) { GeneratedServiceEntry.requireAtomicCaller(); calls++; doc.setName("hydrated"); }
    }

    private static void hydrate(Doc doc, boolean query) {
        LocalDomainServices.invoke("hydration.find", new Object[] { doc }, new Class<?>[] { Doc.class },
                new String[][] { { "name" } }, new String[][] { {} }, new boolean[] { false }, query);
    }

    @Test public void hydrationWithoutScenarioNeedsTheTechnicalScope() {
        var container = DefaultServiceContainer.getInstance(); container.clear();
        var finder = new Finder(); container.registerService("hydration.find", finder);
        try {
            ParticipantIdentity.execute(() -> {
                var refused = assertThrows(IllegalStateException.class, () -> hydrate(new Doc(), true));
                assertTrue(refused.getMessage().contains("P0-b"));
                var doc = new Doc();
                TechnicalHydration.run(() -> hydrate(doc, true));
                assertEquals("hydrated", doc.getName());
                assertEquals(1, finder.calls);
                // the scope ends with the block
                assertThrows(IllegalStateException.class, () -> hydrate(new Doc(), true));
                assertThrows(IllegalStateException.class, () -> GeneratedServiceEntry.requireAtomicCaller());
            });
        } finally { container.clear(); }
    }

    @Test public void technicalScopeDoesNotAdmitUpdatesOrDirectAtomicCalls() {
        var container = DefaultServiceContainer.getInstance(); container.clear();
        var finder = new Finder(); container.registerService("hydration.find", finder);
        try {
            ParticipantIdentity.execute(() -> TechnicalHydration.run(() -> {
                assertTrue(assertThrows(IllegalStateException.class, () -> hydrate(new Doc(), false)).getMessage().contains("P0-b"));
                assertTrue(assertThrows(IllegalStateException.class, () -> finder.execute(new Doc())).getMessage().contains("P0-b"));
                assertThrows(IllegalStateException.class, () -> GeneratedServiceEntry.requireAtomicCaller());
            }));
            assertEquals(0, finder.calls);
        } finally { container.clear(); }
    }
}
