package com.servpp.lang.emit.native_;

import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppScenario;
import com.servpp.lang.models.TransactionBlock;
import com.servpp.lang.models.app.AppPhysicalBackend;
import com.servpp.lang.spi.TransactionCoordinator;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.Test;

import static org.junit.Assert.*;

public class TransactionCoordinatorEmitTest {
    private final SppProject project = new SppProject();
    private final AppPhysicalBackend backend = new AppPhysicalBackend();
    private final SppScenario service = new SppScenario("Pay");
    private final List<TransactionCoordinator.Boundary> seen = new ArrayList<>();
    private final TransactionCoordinator.Provider provider = facts -> {
        assertEquals("test", facts.selector());
        assertThrows(UnsupportedOperationException.class, () -> facts.configuration().clear());
        return Optional.of(boundary -> {
            seen.add(boundary);
            boolean transfer = boundary.stageModes().contains("QUANTUM");
            String type = transfer ? "TransferResource" : "WriteResource";
            return new TransactionCoordinator.Call(new TransactionCoordinator.Resource(type, "new " + type + "()"),
                    transfer ? "TestStages.transfer" : "TestStages.write");
        });
    };

    public TransactionCoordinatorEmitTest() {
        var domain = project.addDomain("shop");
        backend.setName("records");
        backend.putConfiguration("coordinator", "test");
        domain.getRuleBlock().addPhysicalBackend(backend);
        service.setDeclaringDomain(domain);
        service.setFuncName("pay");
    }

    @Test public void selectsEachBoundaryOnceAndKeepsItsIdentityThroughRendering() {
        var first = new TransactionBlock();
        var second = new TransactionBlock();
        second.setPropagation("REQUIRES_NEW");
        try (var generation = TransactionCoordinatorEmit.open(project, List.of(provider))) {
            assertTrue(DistEmit.communityDiagnostics(service.getDeclaringDomain()).isEmpty());
            for (int render = 0; render < 2; render++) {
                assertEquals("TestStages.transfer(this.$sppTx0, \"pay#0\", ",
                        TransactionCoordinatorEmit.stagedCall(service, first, List.of("QUANTUM", "AT")));
                assertEquals("TestStages.write(this.$sppTx1, \"pay#1\", ",
                        TransactionCoordinatorEmit.stagedCall(service, second, List.of("SAGA")));
            }
            assertEquals(2, seen.size());
            assertEquals("REQUIRES_NEW", seen.getLast().propagation());
            assertTrue(AppWiringEmit.injectedConstructor(service).contains("SimplePay(TransferResource $sppTx0, WriteResource $sppTx1)"));
            var unit = new AppWiringEmit.DomainServices(service.getDeclaringDomain(), List.of(service));
            assertEquals(2, TransactionCoordinatorEmit.application("shop", List.of(unit)).size());
            generation.verifyWiring();
        }
        assertEquals("test", backend.getConfiguration().get("coordinator"));
        assertFalse(DistEmit.communityDiagnostics(service.getDeclaringDomain()).isEmpty());
        assertFalse(AppWiringEmit.injectedConstructor(service).contains("TransferResource"));
    }

    @Test public void rejectsCompetingAndUnusedClaims() {
        assertThrows(IllegalStateException.class, () -> TransactionCoordinatorEmit.open(project, List.of(provider, provider)));
        try (var generation = TransactionCoordinatorEmit.open(project, List.of(provider))) {
            assertThrows(IllegalStateException.class, generation::verifyWiring);
            var unit = new AppWiringEmit.DomainServices(service.getDeclaringDomain(), List.of(service));
            assertThrows(IllegalStateException.class, () -> TransactionCoordinatorEmit.application("shop", List.of(unit)));
        }
    }

    @Test public void nativeAndUnclaimedSelectorsKeepCommunityBehavior() {
        try (var ignored = TransactionCoordinatorEmit.open(project, List.of(facts -> Optional.empty()))) {
            assertFalse(DistEmit.communityDiagnostics(service.getDeclaringDomain()).isEmpty());
        }
        backend.getConfiguration().put("coordinator", "native");
        try (var generation = TransactionCoordinatorEmit.open(project, List.of(provider))) {
            assertTrue(DistEmit.communityDiagnostics(service.getDeclaringDomain()).isEmpty());
            assertTrue(TransactionCoordinatorEmit.stagedCall(service, new TransactionBlock(), List.of("SAGA"))
                    .endsWith("LocalBlocks.staged("));
            generation.verifyWiring();
        }
    }
}
