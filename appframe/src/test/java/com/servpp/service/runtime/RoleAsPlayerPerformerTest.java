package com.servpp.service.runtime;

import com.servpp.service.repository.RepositoryParticipantSnapshots;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

/** A role handed to a call as its own player leaves the player that took part bound as the role's performer. */
public class RoleAsPlayerPerformerTest {
    public static class Subject extends com.servpp.service.ngr.TestModel {
        private String email, name;
        public String getEmail() { return email; } public void setEmail(String v) { email = v; }
        public String getName() { return name; } public void setName(String v) { name = v; }
    }
    public static class Other extends com.servpp.service.ngr.TestModel { }
    public static class Holder extends com.servpp.service.ngr.TestModel {
        private String email, name;
        public String getEmail() { return email; } public void setEmail(String v) { email = v; }
        public String getName() { return name; } public void setName(String v) { name = v; }
    }
    private static final Map<String, String> FIELDS = Map.of("email", "email", "name", "name");

    /** The call runs inside the participant scope of its scenario; checks run in it too, where identities live. */
    private static void insert(Holder holder, boolean player, java.util.function.Consumer<Subject> then) {
        ParticipantIdentity.execute(() -> {
            Subject[] inserted = new Subject[1];
            LocalDomainServices.withRoleArguments(new Object[] { holder },
                    new LocalDomainServices.RoleArgument[] { new LocalDomainServices.RoleArgument(Subject.class, Holder.class, FIELDS, player) },
                    args -> {
                        inserted[0] = (Subject) args[0];
                        RepositoryParticipantSnapshots.identityOrCreate(inserted[0], "Subject");
                        inserted[0].setName("stored");
                    });
            then.accept(inserted[0]);
        });
    }

    @Test public void insertedPlayerBecomesThePerformerOfTheRole() {
        Holder holder = new Holder(); holder.setEmail("a@example.test");
        insert(holder, true, subject -> {
            var performers = RoleIdentityContext.performers(holder, "Holder").orElseThrow();
            assertEquals(1, performers.size());
            assertSame(subject, performers.get(0));
            assertTrue(RepositoryParticipantSnapshots.objectIdentity(performers.get(0), "Subject").isPresent());
            assertEquals("stored", holder.getName());
        });
    }

    @Test public void performersOfOtherTakesAreKept() {
        Holder holder = new Holder(); Other other = new Other();
        RoleIdentityContext.attachPerformers(holder, "Holder", other);
        insert(holder, true, subject ->
                assertEquals(List.of(other, subject), RoleIdentityContext.performers(holder, "Holder").orElseThrow()));
    }

    @Test public void aRoleViewThatIsNotTheRolesPlayerBindsNoPerformer() {
        Holder holder = new Holder();
        insert(holder, false, subject -> assertTrue(RoleIdentityContext.performers(holder, "Holder").isEmpty()));
    }
}
