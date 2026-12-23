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
        project.getDomain("orderkeys").dealEntityToRoleMaps();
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
    // ---- the new and removed states end where the compiler can no longer follow the element

    /** A local assigned to another local is a reference: adding the alias adds the same element. */
    @Test public void rejectsAssigningTheKeyAfterAnAliasWasAdded() throws Exception {
        rejects("atomic calculate alias(Group group) { Item m = new Item(); Item n = m; group.items += n; m.key = 9; }");
        rejects("atomic calculate rebind(Group group) { Item m = new Item(); Item n = new Item(); n = m; group.items += n; m.key = 9; }");
    }

    /** A service call binds its participants by role, so what it adds cannot be seen: a new element is no longer new. */
    @Test public void rejectsAssigningTheKeyOfANewElementAfterACall() throws Exception {
        rejects("atomic calculate touch(Group group) { group.ordinary = 1; }\n"
                + "atomic calculate after(Group group) { Item m = new Item(); touch; m.key = 9; group.items += m; }");
    }

    /** Anything added to the collection may be the removed element under another name. */
    @Test public void rejectsAssigningTheKeyAfterTheRemovedElementCameBackUnderAnotherName() throws Exception {
        rejects("atomic calculate back(Group group, Item item) { group.items -= item; Item same = item; group.items += same; item.key = 9; }");
    }

    @Test public void rejectsAssigningTheKeyOfARemovedElementAfterACall() throws Exception {
        rejects("atomic calculate touch(Group group) { group.ordinary = 1; }\n"
                + "atomic calculate later(Group group, Item item) { group.items -= item; touch; item.key = 9; group.items += item; }");
    }

    /** The receiver need not be a local: a member reached by a path is checked by the static type of the path. */
    @Test public void rejectsAssigningTheKeyThroughAPath() throws Exception {
        String model = MODEL + "Role Holder { Item item; }\n";
        rejects(model, "atomic calculate head(Group group) { group.items.first.key = 2; }", "");
        rejects(model, "atomic calculate held(Holder holder) { holder.item.key = 3; }", "");
    }

    @Test public void rejectsAssigningTheKeyInAQuantumUpdate() throws Exception {
        rejects("quantum update shift(Group group, Item item) { item.key = 2; }");
    }

    /** A whole participant assigned writes its facts: a value of the same type writes the key, a take the facts it maps. */
    @Test public void rejectsAssigningAWholeElementWhoseValueCarriesTheKey() throws Exception {
        rejects("atomic calculate replace(Group group, Item item, Ticket ticket) { item = ticket; }");
        String model = MODEL.replace("take Ticket as Item { mapsame; }", "take Ticket as Item { note = note; }");
        accepts(model, "atomic calculate renote(Group group, Item item, Ticket ticket) { item = ticket; }", "");
    }

    @Test public void loopsKeepOnlyWhatHoldsAtTheStartOfEveryIteration() throws Exception {
        // Declared before the loop and added inside it: from the second iteration on it is a member.
        rejects("atomic calculate repeat(Group group) { Item m = new Item(); for (Item x : group.plain) { m.key = x.key; group.items += m; } }");
        // Declared inside the loop: a new element on every iteration.
        accepts("atomic calculate each(Group group) { for (Item x : group.plain) { Item m = new Item(); m.key = x.key; group.items += m; } }");
        // Removed and added back inside the loop body: the removal precedes the assignment on every iteration.
        accepts("atomic calculate renumber(Group group) { for (Item x : group.plain) { group.items -= x; x.key = 0; group.items += x; } }");
    }

    // ---- several collections ordered by facts of one element type

    private static final String BOOKS = """
            domain orderkeys;
            Role Lease { long seqNo; long until; long keep; }
            Role Holder { Lease[] leases ordered by seqNo unique; Lease[] lapsed ordered by seqNo unique; }
            Role Plan { Lease[] queue ordered by until; Lease[] kept ordered by keep; }
            """;

    @Test public void theDiagnosticNamesEveryCollectionTheKeyOrders() throws Exception {
        var errors = errors(BOOKS, "atomic calculate renumber(Holder holder, Lease lease) { lease.seqNo = 7; }", "");
        assertTrue(errors.toString(), errors.stream().anyMatch(error -> error.contains(CODE)
                && error.contains("Holder.leases") && error.contains("Holder.lapsed")));
    }

    @Test public void theElementMustLeaveEveryCollectionOrderedByThatKey() throws Exception {
        rejects(BOOKS, "atomic calculate half(Holder holder, Lease lease) { holder.leases -= lease; lease.seqNo = 7; holder.leases += lease; }", "");
        accepts(BOOKS, "atomic calculate both(Holder holder, Lease lease) { holder.leases -= lease; holder.lapsed -= lease;"
                + " lease.seqNo = 7; holder.leases += lease; }", "");
        // Another key orders other collections: only those need the removal.
        accepts(BOOKS, "atomic calculate prolong(Plan plan, Lease lease) { plan.kept -= lease; lease.keep = 9; plan.kept += lease; }", "");
        rejects(BOOKS, "atomic calculate wrong(Plan plan, Lease lease) { plan.queue -= lease; lease.keep = 9; plan.queue += lease; }", "");
    }

    // ---- an element type that is a field-less Role filled by takeall, and a Role it is one of several take sources of

    /**
     * The element type is a field-less Role whose facts come from {@code takeall}; it is also the third take source of the
     * Role it copies from, whose player is the first take source. Assigning the element's key is checked by the static
     * type of the receiver (not by the class that declares the fact), and the Role it is a later take source of is not
     * the element.
     */
    private static final String TAKEALL = """
            domain orderkeys;
            Entity Station { String stationNo; long seqNo; long until; }
            Role Subscription { String subNo; long seqNo; long until; }
            Role Terms short terms { long seqNo; long until; String note; }
            Role Lease;
            take Terms as Lease { takeall; }
            Role Holder { Lease[] leases ordered by seqNo unique; Lease[] queue ordered by until; }
            take Station as Terms { mapsame; }
            take Subscription as Terms { mapsame; }
            take Lease as Terms { mapsame; }
            """;

    @Test public void rejectsAssigningTheKeyOfASelectedMemberOfAFieldlessTakeallElement() throws Exception {
        rejects(TAKEALL, "atomic calculate renumber(Holder holder, Terms terms) { Lease h = holder.leases[seqNo == terms.seqNo].first; h.seqNo = 9; }", "");
        rejects(TAKEALL, "atomic calculate requeue(Holder holder, Lease lease) { lease.until = 9; }", "");
    }

    @Test public void acceptsTheTakeSourceOfTheFieldlessElementAndTheRoleItIsALaterTakeSourceOf() throws Exception {
        // The shape of a storage-numbered placement: the copy is added, its number written back to the terms.
        accepts(TAKEALL, "atomic calculate place(Holder holder, Terms terms) { Lease h = terms; holder.leases += h; holder.queue += h;"
                + " terms.seqNo = h.seqNo; terms.until = h.until; }", "");
        accepts(TAKEALL, "atomic calculate note(Terms terms) { terms.seqNo = 1; terms.until = 2; terms.note = \"n\"; }", "");
        accepts(TAKEALL, "atomic calculate fresh(Holder holder) { Lease h = new Lease(); h.seqNo = 3; h.until = 4; holder.leases += h; holder.queue += h; }", "");
    }

    @Test public void theDiagnosticHasAnExplainPage() throws Exception {
        try (var page = OrderKeyAssignmentTest.class.getResourceAsStream("/diagnostics/" + CODE + ".md")) {
            assertNotNull("diagnostics/" + CODE + ".md", page);
            String text = new String(page.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(text, text.contains("-=") && text.contains("+="));
        }
    }
    // ---- break and continue: a path that leaves the loop or starts the next iteration early carries its facts there

    @Test public void continueCarriesAnAddedElementIntoTheNextIteration() throws Exception {
        // The local is renewed only at the end of the body; the path that continues keeps the member it added.
        rejects("atomic calculate fill(Group group) { Item m = new Item(); for (Item x : group.plain) { m.key = x.key;"
                + " if (x.note != \"skip\") { group.items += m; continue; } m = new Item(); } }");
        // The same with a classic for loop and with the loop inside another loop.
        rejects("atomic calculate count(Group group) { Item m = new Item(); for (int i = 0; i < 3; i += 1) { m.key = i;"
                + " if (i > 0) { group.items += m; continue; } m = new Item(); } }");
        rejects("atomic calculate nested(Group group) { for (Item y : group.plain) { Item m = new Item(); for (Item x : group.plain) {"
                + " m.key = x.key; if (x.key > 0) { group.items += m; continue; } m = new Item(); } } }");
    }

    @Test public void breakCarriesAnAddedElementOutOfTheLoop() throws Exception {
        rejects("atomic calculate first(Group group) { Item m = new Item(); for (Item x : group.plain) {"
                + " if (x.key > 0) { group.items += m; break; } m = new Item(); } m.key = 9; }");
        rejects("atomic calculate untilFull(Group group) { Item m = new Item(); while (group.ordinary > 0) {"
                + " if (group.ordinary > 5) { group.items += m; break; } m = new Item(); } m.key = 9; }");
    }

    @Test public void breakCarriesAnElementAddedBackOutOfTheLoop() throws Exception {
        rejects("atomic calculate back(Group group, Item item) { group.items -= item; for (Item x : group.plain) {"
                + " if (x.key > 0) { group.items += item; break; } group.items -= item; } item.key = 9; }");
    }

    @Test public void switchCasesFallThrough() throws Exception {
        rejects("atomic calculate pick(Group group) { Item m = new Item(); switch (group.ordinary) {"
                + " case 1: group.items += m; case 2: m.key = 1; break; } }");
        accepts("atomic calculate pick(Group group) { Item m = new Item(); switch (group.ordinary) {"
                + " case 1: group.items += m; break; default: m.key = 1; group.items += m; break; } }");
    }

    @Test public void breakAndContinueOnPathsThatAddNothingAreAccepted() throws Exception {
        accepts("atomic calculate skip(Group group) { for (Item x : group.plain) { if (x.key < 0) continue;"
                + " Item m = new Item(); m.key = x.key; group.items += m; } }");
        accepts("atomic calculate renew(Group group) { Item m = new Item(); for (Item x : group.plain) {"
                + " if (x.key < 0) { continue; } m.key = x.key; group.items += m; m = new Item(); } }");
        accepts("atomic calculate stop(Group group) { Item m = new Item(); for (Item x : group.plain) { if (x.key > 0) break; }"
                + " m.key = 1; group.items += m; }");
    }

    // ---- whole participants assigned: every fact the assignment writes into the existing object

    /** A take writes its expression targets too: {@code key = key + 100;} and the untyped {@code key = key;} are expressions. */
    @Test public void rejectsAWholeElementAssignedThroughATakeExpressionThatWritesTheKey() throws Exception {
        rejects(MODEL.replace("take Ticket as Item { mapsame; }", "take Ticket as Item { key = key + 100; note = note; }"),
                "atomic calculate remap(Group group, Item item, Ticket ticket) { item = ticket; }", "");
        rejects(MODEL.replace("take Ticket as Item { mapsame; }", "take Ticket as Item { key = key; }"),
                "atomic calculate remap(Group group, Item item, Ticket ticket) { item = ticket; }", "");
        rejects(MODEL.replace("take Ticket as Item { mapsame; }", "take Ticket as Item { int key = key; }"),
                "atomic calculate remap(Group group, Item item, Ticket ticket) { item = ticket; }", "");
    }

    private static final String HELD = MODEL + """
            Role Holder { Item item; String label; }
            Role Outer { Holder holder; }
            Role Shelf { Item[] loose; }
            Role Note { String text; }
            Role Box { Note note; }
            """;

    /** The in-place assignment of a whole parameter reaches nested participants and the elements of held collections. */
    @Test public void rejectsAWholeParticipantAssignedOverAnElementItHolds() throws Exception {
        rejects(HELD, "atomic calculate swap(Holder holder, Holder other) { holder = other; }", "");
        rejects(HELD, "atomic calculate swap(Shelf shelf, Shelf other) { shelf = other; }", "");
    }

    /**
     * Known limitation: a participant fact assigned through a path ({@code p.f = v}) is not checked. It is how a selected
     * member is kept for later services (select, then transfer or remove through the fact).
     */
    @Test public void aParticipantFactAssignedThroughAPathIsNotChecked() throws Exception {
        accepts(HELD, "atomic calculate hold(Group group, Holder holder) { group.items += holder.item; Item first = group.items.first; holder.item = first; }", "");
        accepts(HELD, "atomic calculate swap(Outer outer, Holder other) { outer.holder = other; }", "");
        accepts(HELD, "atomic calculate choose(Group group, Holder holder) { holder.item = group.items[key == 1].first; }", "");
        accepts(HELD, "atomic calculate renote(Box box, Note other) { box.note = other; }", "");
        accepts(MODEL.replace("take Ticket as Item { mapsame; }", "take Ticket as Item { note = note; }") + "Role Holder { Item item; }\n",
                "atomic calculate renote(Holder holder, Ticket ticket) { holder.item = ticket; }", "");
    }

    /** A take that writes a nested participant by expression writes into the object the parameter already holds. */
    @Test public void rejectsATakeThatWritesANestedElementOfAParameter() throws Exception {
        rejects(HELD + "Contract Slip short slip { Item item; }\ntake Slip as Holder { item = item; }\n",
                "atomic calculate restamp(Holder holder, Slip slip) { holder = slip; }", "");
    }

    /** A whole collection parameter replaced takes the new elements' facts into its existing elements, by position. */
    @Test public void rejectsReplacingACollectionParameterWhoseElementsMayBeMembers() throws Exception {
        String model = """
                domain orderkeys;
                Role Row short row, rows { String code; long rank; }
                Role Tag short tag, tags { String code; }
                Contract Board short board { Row[] queue ordered by rank; Row[] src; Tag[] labels; }
                """;
        rejects(model, "atomic calculate refill(Board, Row[]) { for (Row x : rows) { board.queue += x; } rows = board.src; }", "");
        rejects(model, "atomic calculate refill(Board, Row[]) { rows = board.src; }", "");
        var errors = errors(model, "atomic calculate refill(Board, Row[]) { rows = board.src; }", "");
        assertTrue(errors.toString(), errors.stream().anyMatch(error -> error.contains("Row[] next = ...;")));
        // The suggested form: the new elements in a local, the parameter's elements left as they are.
        accepts(model, "atomic calculate refill(Board, Row[]) { for (Row x : rows) { board.queue += x; } Row[] next = board.src;"
                + " for (Row y : next) { board.queue += y; } }", "");
        // A type with no order key is not checked.
        accepts(model, "atomic calculate relabel(Board, Tag[]) { tags = board.labels; }", "");
    }

    // ---- a chain of players: every hop is checked

    /** A Role taken from the element type, which is itself played by an Entity: the Role's fact is the element's key. */
    @Test public void rejectsAssigningTheKeyThroughARoleTakenFromAPlayedElementType() throws Exception {
        String model = """
                domain orderkeys;
                Entity Lot { String lotNo; long weight; }
                Role Mid { String code; long weight; }
                Entity Shelf { String name; Mid[] mids ordered by code unique; }
                Role Tag { String code; }
                take Mid as Tag { mapsame; }
                """;
        rejects(model, "atomic calculate relabel(Tag tag) { tag.code = \"L9\"; }", "play Mid by orderkeys.Lot { code = lotNo; weight = weight; }\n");
    }

    /** A selected local removed, assigned and added back; {@code e} is also a function name, so it reaches the checks wrapped. */
    @Test public void acceptsRemoveAssignAddOnASelectedLocal() throws Exception {
        String model = "domain orderkeys;\nEntity Entry { String name; long rank; }\nContract Board short board { Entry[] entries ordered by rank; String target; long newRank; }\n";
        accepts(model, "atomic calculate move(Board) { Entry e = board.entries[name == board.target].first; board.entries -= e; e.rank = board.newRank; board.entries += e; }", "");
        accepts(model, "atomic calculate shift(Board) { Entry x = board.entries[name == board.target].first; board.entries -= x; x.rank = board.newRank; board.entries += x; }", "");
        rejects(model, "atomic calculate alias(Board) { Entry e = new Entry(); Entry n = e; board.entries += n; e.rank = 1; }", "");
    }
}
