package com.servpp.service.repository;

import com.servpp.service.runtime.LocalDomainServices;
import org.junit.Test;
import java.util.Map;
import static org.junit.Assert.*;

/** A participant that only has a provisional identity (no loaded facts) can still be projected to a role view. */
public class ProjectionOfIdentityOnlyBaselineTest {
    public static class Item { private String name, note;
        public String getName() { return name; } public void setName(String v) { name = v; }
        public String getNote() { return note; } public void setNote(String v) { note = v; } }
    public static class ItemView { private String name;
        public String getName() { return name; } public void setName(String v) { name = v; } }

    @Test public void projectionOfFreshParticipantWithIdentityKeepsIdentityAndHasNoBaselineFacts() {
        Item item = new Item(); item.setName("n"); item.setNote("x");
        RepositoryParticipantSnapshots.prepareTransientIdentity(item, "Item");
        ItemView view = LocalDomainServices.projectRole(item, ItemView.class, Map.of("name", "name"));
        assertEquals("n", view.getName());
        assertEquals(RepositoryParticipantSnapshots.objectIdentity(item, "Item"),
                RepositoryParticipantSnapshots.objectIdentity(view, "Item"));
    }
}
