package com.servpp.sdk.editor;

import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.SymbolKind;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

/** Short names (the compiler's ParticipantNames rules) get definition links in the editor. */
public class ShortNameTest {
    static final String MODEL = "domain ledger;\n"
            + "Role TermFact { int rootPct; }\n"
            + "Role Payer short p, ps { long cap; Hold[] holds; }\n"
            + "Entity Hold { long units; }\n"
            + "Entity APIKey { String code; }\n"
            + "Reference Far from remote.Remote { long amount; }\n"
            + "Enum Kind { ALPHA, BETA }\n"
            + "const long LIMIT = 5;\n";
    static final String LOGIC = "domain ledger;\n"
            + "atomic calculate calcA(TermFact, Payer, APIKey, Hold[], long) {\n"
            + "  termFact.rootPct += 1;\n"
            + "  p.cap += 1;\n"
            + "  apiKey.code = \"x\";\n"
            + "  longValue += LIMIT;\n"
            + "  for (Hold item : holds) { item.units += 1; }\n"
            + "  int k = Kind.ALPHA;\n"
            + "  termFact.rootPct -> termFact.rootPct : 1;\n"
            + "}\n"
            + "atomic update saveTerm(TermFact);\n"
            + "Scenario scen(TermFact, Payer) {\n"
            + "  calcA(termFact, p);\n"
            + "  saveTerm;\n"
            + "  if (termFact.rootPct > 1) { calcA; }\n"
            + "}\n"
            + "atomic calculate byCaps(Payer[], Hold[]) { ps.cap += 1; holds.units += 1; }\n";
    static final String OTHER = "domain remote;\nEntity Remote { long amount; }\n";
    final SourceDocument model = doc("model.spp", MODEL);
    final SourceDocument logic = doc("logic.spp", LOGIC);
    final SourceDocument other = doc("remote.spp", OTHER);

    ProjectAnalysis project() { return new ProjectAnalysis(List.of(model, logic, other)); }

    // 1
    @Test public void defaultShortNameFirstSegmentLinksToTheRole() {
        var found = at(project(), logic, "termFact.rootPct += 1", 0);
        assertEquals(1, found.size());
        assertEquals("TermFact", found.get(0).name());
        assertEquals(SymbolKind.Interface, found.get(0).kind());
        assertEquals(model.uri(), found.get(0).document().uri());
    }

    // 2
    @Test public void fieldAfterShortNameLinksToTheField() {
        var found = at(project(), logic, "termFact.rootPct += 1", 10);
        assertEquals(1, found.size());
        assertEquals("rootPct", found.get(0).name());
        assertEquals("TermFact", found.get(0).owner().name());
    }

    // 3
    @Test public void explicitShortNameFromTheRoleDeclaration() {
        var project = project();
        assertEquals("Payer", at(project, logic, "p.cap += 1", 0).get(0).name());
        assertEquals("cap", at(project, logic, "p.cap += 1", 2).get(0).name());
    }

    // 4
    @Test public void arrayParametersUseThePluralOrTheSecondExplicitName() {
        var project = project();
        assertEquals("Hold", at(project, logic, "holds) {", 0).get(0).name());
        assertEquals("Hold", at(project, logic, "holds.units", 0).get(0).name());
        assertEquals("Payer", at(project, logic, "ps.cap", 0).get(0).name());
        assertEquals("units", at(project, logic, "holds.units", 6).get(0).name());
    }

    // 5
    @Test public void acronymTypeUsesTheCompilerDefaultRule() {
        var found = at(project(), logic, "apiKey.code", 0);
        assertEquals("APIKey", found.get(0).name());
        assertEquals("code", at(project(), logic, "apiKey.code", 7).get(0).name());
    }

    // 6
    @Test public void valueTypeParameterHasAShortNameSymbolAnchoredOnItsType() {
        var found = at(project(), logic, "longValue +=", 0);
        assertEquals(1, found.size());
        assertEquals(SymbolKind.Variable, found.get(0).kind());
        assertEquals("long", found.get(0).nameToken().getText());
        assertEquals(logic.uri(), found.get(0).document().uri());
        assertEquals(2, found.get(0).nameToken().getLine());
    }

    // 7
    @Test public void scenarioArgumentsConditionsAndQuantumTransferEnds() {
        var project = project();
        assertEquals("TermFact", at(project, logic, "calcA(termFact", 6).get(0).name());
        assertEquals("Payer", at(project, logic, ", p);", 2).get(0).name());
        assertEquals("TermFact", at(project, logic, "if (termFact", 4).get(0).name());
        assertEquals("rootPct", at(project, logic, "termFact.rootPct > 1", 10).get(0).name());
        assertEquals("TermFact", at(project, logic, "termFact.rootPct -> ", 0).get(0).name());
        assertEquals("TermFact", at(project, logic, "-> termFact.rootPct", 3).get(0).name());
        assertEquals("rootPct", at(project, logic, "-> termFact.rootPct", 12).get(0).name());
    }

    // 8
    @Test public void appImplementationUsesShortNames() {
        var app = doc("ledger.app", "domain ledger;\nservices { calcA { termFact.rootPct += 1; } }\n");
        var project = new ProjectAnalysis(List.of(model, logic, other, app));
        assertEquals("TermFact", at(project, app, "termFact.rootPct", 0).get(0).name());
        assertEquals("rootPct", at(project, app, "termFact.rootPct", 10).get(0).name());
    }

    // 9
    @Test public void shortNameTableIsDomainWideAcrossFiles() {
        // p / ps are declared in model.spp and used in logic.spp (test 3/4 already); an unrelated file alone cannot see them
        var alone = new ProjectAnalysis(List.of(logic, other));
        assertTrue(at(alone, logic, "p.cap += 1", 0).isEmpty());
        assertEquals("Payer", at(project(), logic, "p.cap += 1", 0).get(0).name());
    }

    // 10
    @Test public void shortNamesDoNotCrossDomains() {
        var foreign = doc("foreign.spp", "domain elsewhere;\nRole Payer short q { long cap; }\n");
        var use = doc("use.spp", "domain elsewhere;\natomic calculate go(Payer) { q.cap += 1; p.cap += 1; }\n");
        var project = new ProjectAnalysis(List.of(model, logic, foreign, use));
        assertEquals(foreign.uri(), at(project, use, "q.cap", 0).get(0).document().uri());
        assertTrue("ledger's short name p must not apply in domain elsewhere", at(project, use, "p.cap", 0).isEmpty());
        assertEquals(model.uri(), at(project, logic, "p.cap += 1", 0).get(0).document().uri());
    }

    // 11 (C3): declared before use -> local; declared after use -> parameter; for variable -> for variable
    @Test public void localAndForVariablesShadowShortNamesOnlyInScope() {
        var shadow = doc("shadow.spp", "domain ledger;\n"
                + "atomic calculate sh(TermFact, Hold) {\n"
                + "  termFact.rootPct += 1;\n"
                + "  int termFact = 1;\n"
                + "  termFact += 1;\n"
                + "  for (Hold hold : holds) { hold.units += 1; }\n"
                + "  hold.units += 1;\n"
                + "}\n");
        var project = new ProjectAnalysis(List.of(model, shadow, other));
        var before = at(project, shadow, "termFact.rootPct", 0);
        assertEquals("TermFact", before.get(0).name());
        var after = at(project, shadow, "termFact += 1", 0);
        assertEquals(1, after.size());
        assertEquals("termFact", after.get(0).name());
        assertEquals(SymbolKind.Variable, after.get(0).kind());
        assertFalse(after.get(0).implicit());
        var inFor = at(project, shadow, "hold.units += 1; }", 0);
        assertEquals(1, inFor.size());
        assertEquals(SymbolKind.Variable, inFor.get(0).kind());
        assertFalse(inFor.get(0).implicit());
        var outside = at(project, shadow, "hold.units += 1;\n}", 0);
        assertEquals("Hold", outside.get(0).name());
        assertEquals(SymbolKind.Class, outside.get(0).kind());
    }

    // 12
    @Test public void collidingParameterShortNamesDoNotThrow() {
        var clash = doc("clash.spp", "domain ledger;\natomic calculate cl(Hold, Hold) { hold.units += 1; }\n");
        var project = new ProjectAnalysis(List.of(model, clash));
        var found = at(project, clash, "hold.units", 0);
        assertEquals(1, found.size());   // both parameters bear the same name; they link to the one type
        assertEquals("Hold", found.get(0).name());
        at(project, clash, "hold.units", 5);
    }

    // 13
    @Test public void typeSpellingStillLinks() {
        var spelled = doc("typespell.spp", "domain ledger;\natomic calculate ts(TermFact) { TermFact.rootPct += 1; }\n");
        var project = new ProjectAnalysis(List.of(model, spelled));
        assertEquals("TermFact", at(project, spelled, "TermFact.rootPct", 0).get(0).name());
        assertEquals("rootPct", at(project, spelled, "TermFact.rootPct", 9).get(0).name());
    }

    // C2: only the compiler's names resolve
    @Test public void onlyTheCompilersNamesResolve() {
        var neg = doc("neg.spp", "domain ledger;\natomic calculate ng(Payer) { payer.cap += 1; }\n"
                + "atomic calculate ex(TermFact fact) { termFact.rootPct += 1; fact.rootPct += 1; }\n");
        var project = new ProjectAnalysis(List.of(model, neg));
        assertTrue("Role Payer short p, ps: payer is not a name", at(project, neg, "payer.cap", 0).isEmpty());
        assertTrue("an explicitly named parameter has no short name", at(project, neg, "termFact.rootPct", 0).isEmpty());
        var explicit = at(project, neg, "fact.rootPct", 0);
        assertEquals("fact", explicit.get(0).name());
        assertEquals("rootPct", at(project, neg, "fact.rootPct", 5).get(0).name());
    }

    // 14
    @Test public void shortNameInsideItsDeclarationLinksToTheRole() {
        var found = at(project(), model, "short p, ps", 6);
        assertEquals(1, found.size());
        assertEquals("Payer", found.get(0).name());
        assertEquals("Payer", at(project(), model, "short p, ps", 9).get(0).name());
    }

    // 15
    @Test public void existingNameKindsKeepLinking() {
        var project = project();
        assertEquals("LIMIT", at(project, logic, "LIMIT;\n  for", 0).get(0).name());
        assertEquals("Kind", at(project, logic, "Kind.ALPHA", 0).get(0).name());
        assertEquals("ALPHA", at(project, logic, "Kind.ALPHA", 5).get(0).name());
        assertEquals("units", at(project, logic, "item.units", 5).get(0).name());
        assertEquals("item", at(project, logic, "item.units", 0).get(0).name());
        assertEquals("calcA", at(project, logic, "calcA;", 0).get(0).name());
        assertEquals("TermFact", at(project, logic, "calcA(TermFact", 6).get(0).name());
        assertEquals(other.uri(), at(project, model, "remote.Remote", 7).get(0).document().uri());
        assertEquals("remote", at(project, model, "remote.Remote", 0).get(0).domain());
        assertEquals("Hold", at(project, model, "Hold[] holds", 0).get(0).name());
    }

    // by-key (C4)
    @Test public void readKeyNamesAfterByAreShortNames() {
        var by = doc("by.spp", "domain ledger;\nRole Acct short ac { long id; }\n"
                + "Scenario sc(Acct) { findAcct by ac; }\n");
        var project = new ProjectAnalysis(List.of(model, by));
        var found = at(project, by, "by ac", 3);
        assertEquals(1, found.size());
        assertEquals("Acct", found.get(0).name());
    }

    // C1: partial trees must neither throw nor kill good files
    @Test public void halfTypedFilesDoNotBreakTheProject() {
        for (String broken : List.of("Role Foo { int a; }\natomic calculate x(Foo) { foo.a += 1; }\n", // no domain line
                "domain ledger;\nRole\n", "domain ledger;\nRole { int a; }\n", "domain ledger;\nRole Q short\n",
                "domain ledger;\nRole Q short ,\n", "domain ledger;\natomic calculate run(\n", "domain ledger;\natomic calculate run(Term",
                "domain\n", "", "domain ledger;\nEntity short a, b;\n")) {
            var partial = doc("partial.spp", broken);
            var project = new ProjectAnalysis(List.of(model, logic, other, partial));
            assertEquals(broken, "Payer", at(project, logic, "p.cap += 1", 0).get(0).name());
            assertEquals(broken, "TermFact", at(project, logic, "termFact.rootPct += 1", 0).get(0).name());
        }
    }

    // 23 (project level): the order does not depend on the order the index hands over its files
    @Test public void referencesAreOrderedByFileAndPositionWhateverTheDocumentOrder() {
        var more = doc("more.spp", "domain ledger;\natomic calculate more(TermFact) { termFact.rootPct += 2; }\n");
        var project = new ProjectAnalysis(List.of(more, logic, model, other));
        var found = project.references(model.uri(), model.position(model.text().indexOf("TermFact {")), true);
        assertTrue(found.size() > 5);
        for (int i = 1; i < found.size(); i++) {
            var a = found.get(i - 1);
            var b = found.get(i);
            int byUri = a.getUri().compareTo(b.getUri());
            assertTrue(byUri < 0 || byUri == 0 && (a.getRange().getStart().getLine() < b.getRange().getStart().getLine()
                    || a.getRange().getStart().getLine() == b.getRange().getStart().getLine()
                    && a.getRange().getStart().getCharacter() < b.getRange().getStart().getCharacter()));
        }
    }

    // references of a value-type short name: the target is the parameter itself
    @Test public void referencesOfAValueTypeShortName() {
        var project = project();
        var found = project.references(logic.uri(), logic.position(logic.text().indexOf("longValue +=")), true);
        assertEquals(1, found.size());
        assertEquals(5, found.get(0).getRange().getStart().getLine());
    }

    // references of a role with declared short names: p and ps are found although they look nothing like Payer
    @Test public void referencesOfARoleIncludeItsDeclaredShortNames() {
        var found = project().references(model.uri(), model.position(model.text().indexOf("Payer short")), true);
        var lines = found.stream().filter(l -> l.getUri().equals(logic.uri())).map(l -> l.getRange().getStart().getLine()).toList();
        assertTrue(lines.toString(), lines.contains(3));   // p.cap += 1;
        assertTrue(lines.toString(), lines.contains(16));  // ps.cap += 1;
    }

    // R3: a half-typed Role with no name and no short names does not hide the other short names of its file
    @Test public void aNamelessRoleDoesNotHideTheShortNamesOfItsFile() {
        var partial = doc("partial.spp", "domain ledger;\nRole Payer short p { long cap; }\nRole\n");
        var use = doc("use.spp", "domain ledger;\natomic calculate go(Payer) { p.cap += 1; }\n");
        var project = new ProjectAnalysis(List.of(partial, use, other));
        assertEquals("Payer", at(project, use, "p.cap", 0).get(0).name());
        assertEquals("cap", at(project, use, "p.cap", 2).get(0).name());
    }

    // R2: the cap counts names only, and a request past the cap fails instead of occupying the worker
    @Test public void referenceCapCountsNamesNotKeywordsAndStopsOversizedRequests() {
        int old = ProjectAnalysis.referenceLimit;
        try {
            ProjectAnalysis.referenceLimit = 1;
            var project = project();   // many int/long keywords, but one use of longValue
            var found = project.references(logic.uri(), logic.position(logic.text().indexOf("longValue +=")), true);
            assertEquals(1, found.size());
            var failure = assertThrows(ProjectAnalysis.ReferenceLimitExceeded.class,
                    () -> project.references(model.uri(), model.position(model.text().indexOf("TermFact {")), true));
            assertEquals(1, failure.limit());
        } finally {
            ProjectAnalysis.referenceLimit = old;
        }
    }

    // helpers
    static SourceDocument doc(String name, String text) { return new SourceDocument("file:///project/" + name, 1, text); }

    static List<SourceSymbol> at(ProjectAnalysis project, SourceDocument document, String fragment, int offset) {
        int index = document.text().indexOf(fragment);
        assertTrue(fragment, index >= 0);
        return project.resolve(document.uri(), document.position(index + offset));
    }
}
