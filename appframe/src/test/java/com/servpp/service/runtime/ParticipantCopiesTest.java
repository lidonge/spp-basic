package com.servpp.service.runtime;

import java.math.BigDecimal;
import java.util.List;
import com.servpp.service.repository.RepositoryParticipantSnapshots;
import org.junit.Test;
import static org.junit.Assert.*;

public class ParticipantCopiesTest {
    public static class Value extends com.servpp.service.ngr.TestModel {
        public BigDecimal amount;
        public List<Value> children;
    }
    @Test public void copyingPreservesNestedIdentityAndExplicitRejection() {
        ParticipantIdentity.execute(() -> {
            Value original = new Value();
            Value child = new Value();
            original.children = List.of(child);
            ParticipantIdentity.confirmFacts(original);
            ParticipantIdentity.confirm(child, false);
            RepositoryParticipantSnapshots.attachIdentity(child, "Value", "row-1");
            RoleIdentityContext.attachPerformers(original, "Value", child);

            Value copy = ParticipantCopies.copy(original);
            assertNotSame(original.children, copy.children);
            assertTrue(ParticipantIdentity.isIdentified(copy.children));
            assertEquals(Boolean.FALSE, ParticipantIdentity.snapshot(copy).get("children[0]"));
            Value copiedChild = copy.children.get(0);
            assertSame(copiedChild, RoleIdentityContext.performers(copy, "Value").orElseThrow().get(0));
            assertEquals("row-1", RepositoryParticipantSnapshots.objectIdentity(copiedChild, "Value").orElseThrow());
        });
    }

    @Test public void copyingKeepsRoleBindingsWithoutRepositoryOrConfirmationMetadata() {
        ParticipantIdentity.execute(() -> {
            Value role = new Value();
            Value performer = new Value();
            performer.amount = BigDecimal.TEN;
            RoleIdentityContext.attachPerformers(role, "Value", performer);
            try {
                Value copy = ParticipantCopies.copy(role);
                try {
                    Value copiedPerformer = (Value) RoleIdentityContext.performers(copy, "Value").orElseThrow().getFirst();
                    assertNotSame(performer, copiedPerformer);
                    assertEquals(BigDecimal.TEN, copiedPerformer.amount);
                } finally {
                    RoleIdentityContext.clear(copy);
                }
            } finally {
                RoleIdentityContext.clear(role);
            }
        });
    }
    @Test public void nestedParticipantsAndPhysicalNumbersAreIndependent() {
        Value child=new Value();child.amount=new BigDecimal("12345678901234567890.12345678901234567890");
        Value original=new Value();original.children=List.of(child);
        Value copied=ParticipantCopies.copy(original);
        assertNotSame(original,copied);assertNotSame(child,copied.children.get(0));
        assertEquals(child.amount,copied.children.get(0).amount);
        child.amount=BigDecimal.ZERO;
        assertEquals(new BigDecimal("12345678901234567890.12345678901234567890"),copied.children.get(0).amount);
    }
    @Test public void topLevelCollectionsRetainElementTypesAndNulls() {
        Value original=new Value();original.amount=BigDecimal.TEN;
        List<Value> copied=ParticipantCopies.copy(List.of(original));
        assertNotSame(original,copied.get(0));assertEquals(BigDecimal.TEN,copied.get(0).amount);
        Value[] array=ParticipantCopies.copy(new Value[]{original,null});
        assertNotSame(original,array[0]);assertNull(array[1]);
        assertNull(ParticipantCopies.copy(null));
    }
}
