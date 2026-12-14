package example.technical;

import example.generated.ledger.model.Facts;
import example.generated.ledger.service.SimplePreview;
import example.generated.ledger.service.SimpleTwice;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.technical.TechnicalInvocation.Phase;
import org.junit.Test;
import static org.junit.Assert.*;

public class CustomServiceTest {
    @Test public void typedAndExecuteEntriesEachRunOneSetOfHooks() {
        var twice = new SimpleTwice();
        var facts = new Facts().amount(2);
        CallCounter.reset();
        com.servpp.service.runtime.GeneratedServiceEntry.inTestScenario(() -> {
            twice.twice(facts);
            twice.execute(new example.generated.ledger.model.TwiceRequest().facts(facts));
            assertThrows(ClassCastException.class, () -> twice.execute(facts));
            return null;
        });
        assertEquals(Integer.valueOf(8), facts.getAmount());
        assertEquals(3, CallCounter.count("ledger.twice", Phase.BEFORE));
        assertEquals(2, CallCounter.count("ledger.twice", Phase.AFTER));
        assertEquals(1, CallCounter.count("ledger.twice", Phase.FAILURE));
    }

    @Test public void generatedScenarioUsesOnlyExplicitCustomBindings()throws Exception {
        var container=DefaultServiceContainer.getInstance();container.clear();CallCounter.reset();
        try {
            try{Class.forName("com.servpp.service.runtime.OfficialPropertyChanges");fail("Commercial implementation installed");}
            catch(ClassNotFoundException expected){}
            var twice=new SimpleTwice();
            container.registerService("ledger.twice",twice);
            var facts=new Facts().amount(7);
            var scenario = new SimplePreview((example.generated.ledger.handler.Twice) twice);
            var request = new example.generated.ledger.model.PreviewRequest().facts(facts);
            com.servpp.service.runtime.RemoteServiceIngress.execute(scenario, request, "fixture", "preview");
            assertEquals(Integer.valueOf(14),facts.getAmount());
            assertEquals(1,CallCounter.count("ledger.preview",Phase.BEFORE));
            assertEquals(1,CallCounter.count("ledger.preview",Phase.AFTER));
            assertEquals(1,CallCounter.count("ledger.twice",Phase.BEFORE));
            assertEquals(1,CallCounter.count("ledger.twice",Phase.AFTER));
            assertEquals(0,CallCounter.count("ledger.preview",Phase.FAILURE));
        } finally {container.clear();CallCounter.reset();}
    }
}
