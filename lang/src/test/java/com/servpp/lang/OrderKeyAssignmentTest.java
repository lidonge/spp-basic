package com.servpp.lang;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import java.nio.file.Files;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * Once a member is placed in an ordered collection, its order key must not be assigned: remove the member, assign,
 * then add it back. The compiler reports ORDER_KEY_ASSIGNED for an assignment to the order key of a member that may be
 * in such a collection, directly, through a loop or selection local, or through a Role played by the element type.
 * A fresh element (new or a take copy) may get its key before it is added; a literal element sets it on the add.
 */
public class OrderKeyAssignmentTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String CODE = "ORDER_KEY_ASSIGNED";

    private static final String MODEL = """
            domain orderkeys;
            Role Item {
                int key;
                String note;
            }
            Role Group { Item[] items ordered by key; Item[] plain; int ordinary; }
            Role Other { int key; }
            Contract Ticket short ticket { int key; String note; }
            take Ticket as Item { mapsame; }
            """;

    private List<String> errors(String model, String source, String app) throws Exception {
        var folder = temporary.newFolder().toPath();
        var spp = Files.writeString(folder.resolve("orderkeys.spp"), model + source);
        var project = new SppProject();
        new SppCompiler(spp.toFile(), project).compile();
        if (!app.isEmpty()) {
            var file = Files.writeString(folder.resolve("orderkeys.app"), "domain orderkeys;\n" + app);
            var appErrors = new java.util.ArrayList<com.servpp.lang.lint.RepairDiagnostic>();
            try (var observed = com.servpp.lang.lint.CompilerDiagnostics.observeErrors(appErrors::add)) {
                new AppCompiler(file.toFile(), project).compile();
            }
            assertTrue("APP compiles: " + appErrors, appErrors.isEmpty());
        }
        SppDomain domain = project.getSppDomainMap().get("orderkeys");
        return domain.validateBusinessCalculations();
    }

    private void rejects(String model, String source, String app) throws Exception {
        var errors = errors(model, source, app);
        assertTrue("expected " + CODE + " for:\n" + source + "\nerrors: " + errors,
                errors.stream().anyMatch(error -> error.contains(CODE)));
        assertTrue("the diagnostic names the remedy: " + errors, errors.stream().filter(error -> error.contains(CODE))
                .allMatch(error -> error.contains("-=") && error.contains("+=")));
    }

    private void rejects(String source) throws Exception { rejects(MODEL, source, ""); }

    private void accepts(String model, String source, String app) throws Exception {
        var errors = errors(model, source, app);
        assertTrue("expected no error for:\n" + source + "\nerrors: " + errors, errors.isEmpty());
    }

    private void accepts(String source) throws Exception { accepts(MODEL, source, ""); }

    // ---- rejected: the member may already be in the ordered collection

    @Test public void rejectsAssigningTheKeyOfAParticipantOfTheElementType() throws Exception {
        rejects("atomic calculate rekey(Group group, Item item) { item.key = 5; }");
        rejects("atomic calculate bump(Group group, Item item) { item.key += 1; }");
    }

    @Test public void rejectsAssigningTheKeyOfALoopMember() throws Exception {
        rejects("atomic calculate shift(Group group) { for (Item m : group.items) { m.key = 1; } }");
        rejects("atomic calculate shiftPlain(Group group) { for (Item m : group.plain) { m.key = 1; } }");
    }

    @Test public void rejectsAssigningTheKeyOfASelectedMember() throws Exception {
        rejects("atomic calculate move(Group group) { Item m = group.items[key == 1].first; m.key = 2; }");
    }

    @Test public void rejectsAssigningTheKeyAfterTheMemberIsAddedBack() throws Exception {
        rejects("atomic calculate twice(Group group, Item item) { group.items -= item; item.key = 2; group.items += item; item.key = 3; }");
        rejects("atomic calculate fresh(Group group) { Item m = new Item(); m.key = 1; group.items += m; m.key = 2; }");
    }

    @Test public void rejectsWhenTheRemovalDoesNotPrecedeTheAssignmentOnEveryPath() throws Exception {
        rejects("atomic calculate maybe(Group group, Item item) { if (group.ordinary > 0) { group.items -= item; } item.key = 2; group.items += item; }");
    }

    /** A Role played by the element type writes the player's fact: its field mapped to the key is the key. */
    @Test public void rejectsAssigningTheKeyThroughAPlayedRole() throws Exception {
        String model = """
                domain orderkeys;
                Entity Lot { String lotNo; long weight; }
                Entity Shelf { String code; Lot[] lots ordered by lotNo unique; }
                Role Tag { String code; long weight; }
                """;
        rejects(model, "atomic calculate relabel(Tag tag) { tag.code = \"L9\"; }", "play Tag by orderkeys.Lot { code = lotNo; weight = weight; }\n");
    }

    /** A field-less Role played by an Entity shares the player row's collections: their members are the same members. */
    @Test public void rejectsAssigningTheKeyOfAMemberReachedThroughAPlayedRole() throws Exception {
        String model = """
                domain orderkeys;
                Entity Pocket { String account; Block[] blocks ordered by blockNo unique; }
                Role Block { String blockNo; long blocked; }
                Role Payer;
                """;
        rejects(model, "atomic calculate renumber(Payer payer) { Block b = payer.blocks[blockNo == \"B1\"].first; b.blockNo = \"B2\"; }",
                "play Payer by orderkeys.Pocket { account = account; }\n");
    }

    // ---- accepted

    @Test public void acceptsTheRemoveAssignAddSequence() throws Exception {
        accepts("atomic calculate rekey(Group group, Item item) { group.items -= item; item.key = 9; group.items += item; }");
        accepts("atomic calculate rekeyIf(Group group, Item item) { if (group.ordinary > 0) { group.items -= item; item.key = 9; group.items += item; } }");
    }

    @Test public void acceptsAFreshElementBeforeItIsAdded() throws Exception {
        accepts("atomic calculate open(Group group) { Item m = new Item(); m.key = 4; m.note = \"n\"; group.items += m; }");
        // The shape of an order book: the local is a found member or, when there is none, a fresh one.
        accepts("atomic calculate level(Group group, Ticket ticket) { Item m = group.items[key == ticket.key].first;"
                + " if (m == null) { m = new Item(); m.key = ticket.key; group.items += m; } m.note = ticket.note; }");
        accepts("atomic calculate copied(Group group, Ticket ticket) { Item m = ticket; m.key = ticket.key + 1; group.items += m; }");
    }

    @Test public void acceptsALiteralElementThatSetsTheKeyOnTheAdd() throws Exception {
        accepts("atomic calculate literal(Group group) { group.items += {key: 3, note: \"x\"}; }");
    }

    @Test public void acceptsOtherFactsOfAMemberAndTheSameNameOnAnotherType() throws Exception {
        accepts("atomic calculate note(Group group) { for (Item m : group.items) { m.note = \"seen\"; } }");
        accepts("atomic calculate retag(Other other) { other.key = 7; }");
        accepts("atomic calculate count(Group group) { group.ordinary = group.items.length; }");
    }

    /**
     * A take used as a value adds a copy: the take source is not in the collection, so its fact of the same name may be
     * written after the add (the shape of a storage-numbered key copied back to the request).
     */
    @Test public void acceptsAssigningTheTakeSourceAfterItsCopyIsAdded() throws Exception {
        String model = """
                domain orderkeys;
                Role Details { String id; long rank; }
                Role Card { String id; long rank; }
                take Details as Card { mapsame; }
                Role Deck { Card[] cards ordered by id unique; }
                """;
        accepts(model, "atomic calculate deal(Deck deck, Details details) { Card c = details; deck.cards += c; details.id = c.id; }", "");
    }
}
