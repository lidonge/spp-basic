package com.servpp.sdk.editor;

import org.eclipse.lsp4j.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

/** LSP-level behaviour for short names: hover and references. */
public class ShortNameServerTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static final String MODEL = ShortNameTest.MODEL;
    static final String LOGIC = ShortNameTest.LOGIC
            + "atomic calculate both(Hold, Hold[]) { hold.units += 1; holds.units += 1; }\n";
    static final String MORE = "domain ledger;\natomic calculate more(TermFact) { termFact.rootPct += 2; TermFact.rootPct += 3; }\n";

    private record Fixture(Path root, Path model, Path logic, Path more) {
        String uri(Path file) { return file.toUri().toString(); }
    }

    private Fixture fixture() throws Exception {
        Path root = temporary.getRoot().toPath();
        Path dir = root.resolve("src/main/spp");
        Files.createDirectories(dir);
        var fixture = new Fixture(root, dir.resolve("model.spp"), dir.resolve("logic.spp"), dir.resolve("more.spp"));
        Files.writeString(fixture.model(), MODEL);
        Files.writeString(fixture.logic(), LOGIC);
        Files.writeString(fixture.more(), MORE);
        Files.writeString(dir.resolve("remote.spp"), ShortNameTest.OTHER);
        return fixture;
    }

    private EditorServer start(Fixture fixture) throws Exception {
        var server = new EditorServer();
        var initialize = new InitializeParams();
        initialize.setWorkspaceFolders(List.of(new WorkspaceFolder(fixture.root().toUri().toString(), "test")));
        server.initialize(initialize).get(10, TimeUnit.SECONDS);
        return server;
    }

    private static Position position(String text, String fragment, int offset) {
        int index = text.indexOf(fragment);
        assertTrue(fragment, index >= 0);
        int line = (int) text.substring(0, index).chars().filter(c -> c == '\n').count();
        return new Position(line, index + offset - (text.lastIndexOf('\n', index - 1) + 1));
    }

    private String hover(EditorServer server, Fixture fixture, Path file, String text, String fragment, int offset) throws Exception {
        var hover = server.hover(new HoverParams(new TextDocumentIdentifier(fixture.uri(file)), position(text, fragment, offset)))
                .get(10, TimeUnit.SECONDS);
        assertNotNull(fragment, hover);
        return hover.getContents().getRight().getValue();
    }

    // 19
    @Test public void initializeAdvertisesReferences() throws Exception {
        var fixture = fixture();
        try (var server = new EditorServer()) {
            var initialize = new InitializeParams();
            initialize.setWorkspaceFolders(List.of(new WorkspaceFolder(fixture.root().toUri().toString(), "test")));
            var result = server.initialize(initialize).get(10, TimeUnit.SECONDS);
            assertTrue(result.getCapabilities().getReferencesProvider().getLeft());
        }
    }

    // 16
    @Test public void hoverOnShortNameShowsTheTypeAndWhereTheNameComesFrom() throws Exception {
        var fixture = fixture();
        try (var server = start(fixture)) {
            String text = hover(server, fixture, fixture.logic(), LOGIC, "termFact.rootPct += 1", 0);
            assertTrue(text, text.contains("Role TermFact"));
            assertTrue(text, text.contains("domain ledger"));
            assertTrue(text, text.contains("model.spp:2"));
            assertTrue(text, text.contains("Short name termFact"));
            assertTrue(text, text.contains("calcA"));
        }
    }

    // 17
    @Test public void hoverOnFieldAfterShortName() throws Exception {
        var fixture = fixture();
        try (var server = start(fixture)) {
            String text = hover(server, fixture, fixture.logic(), LOGIC, "termFact.rootPct += 1", 10);
            assertTrue(text, text.contains("int rootPct"));
        }
    }

    // 18
    @Test public void hoverOnValueTypeShortName() throws Exception {
        var fixture = fixture();
        try (var server = start(fixture)) {
            String text = hover(server, fixture, fixture.logic(), LOGIC, "longValue +=", 0);
            assertTrue(text, text.contains("long longValue"));
            assertTrue(text, text.contains("Short name longValue"));
        }
    }

    // C5: arrays and the Hold / Hold[] pair
    @Test public void hoverDistinguishesScalarAndArrayShortNames() throws Exception {
        var fixture = fixture();
        try (var server = start(fixture)) {
            String array = hover(server, fixture, fixture.logic(), LOGIC, "hold.units += 1; holds.units", 17);
            assertTrue(array, array.contains("Short name holds of Hold[]"));
            assertTrue(array, array.contains("parameter of both"));
            String scalar = hover(server, fixture, fixture.logic(), LOGIC, "hold.units += 1; holds", 0);
            assertTrue(scalar, scalar.contains("Short name hold of Hold "));
            assertFalse(scalar, scalar.contains("Hold[]"));
            String calc = hover(server, fixture, fixture.logic(), LOGIC, "holds) {", 0);
            assertTrue(calc, calc.contains("Hold[]"));
        }
    }

    // 19-23
    @Test public void referencesOfTheRoleCoverShortNamesAndTypeSpellings() throws Exception {
        var fixture = fixture();
        try (var server = start(fixture)) {
            var all = references(server, fixture, fixture.model(), MODEL, "TermFact {", 0, true);
            var expected = expected(fixture, "(?<![A-Za-z0-9_])[tT]ermFact(?![A-Za-z0-9_])", true);
            assertEquals(expected, all);
            assertTrue(all.size() >= 12);
            var without = references(server, fixture, fixture.model(), MODEL, "TermFact {", 0, false);
            assertEquals(all.size() - 1, without.size());
            assertTrue(without.stream().noneMatch(l -> l.getUri().endsWith("model.spp") && l.getRange().getStart().getLine() == 1
                    && l.getRange().getStart().getCharacter() == 5));
        }
    }

    @Test public void referencesOfAFieldCoverShortNameAndTypeNameWritings() throws Exception {
        var fixture = fixture();
        try (var server = start(fixture)) {
            var all = references(server, fixture, fixture.model(), MODEL, "rootPct;", 0, true);
            assertEquals(expected(fixture, "(?<![A-Za-z0-9_])rootPct(?![A-Za-z0-9_])", true), all);
            var fromUse = references(server, fixture, fixture.more(), MORE, "termFact.rootPct", 10, true);
            assertEquals(all, fromUse);
        }
    }

    @Test public void referencesFromAShortNameUseResolveTheSameAsTheRole() throws Exception {
        var fixture = fixture();
        try (var server = start(fixture)) {
            var fromUse = references(server, fixture, fixture.logic(), LOGIC, "termFact.rootPct += 1", 0, true);
            assertEquals(references(server, fixture, fixture.model(), MODEL, "TermFact {", 0, true), fromUse);
        }
    }

    // C6 support: references never returns a same-spelled but unrelated name
    @Test public void referencesAreResolvedNotMatchedByText() throws Exception {
        var fixture = fixture();
        Files.writeString(fixture.more().resolveSibling("noise.spp"), "domain elsewhere;\nRole TermFact { int rootPct; }\n"
                + "atomic calculate n(TermFact) { termFact.rootPct += 1; }\n");
        try (var server = start(fixture)) {
            var all = references(server, fixture, fixture.model(), MODEL, "rootPct;", 0, true);
            assertTrue(all.stream().noneMatch(l -> l.getUri().endsWith("noise.spp")));
        }
    }

    // R2: an oversized request fails with its own message and the server keeps answering
    @Test public void oversizedReferencesRequestFailsAndLaterRequestsStillWork() throws Exception {
        var fixture = fixture();
        int old = ProjectAnalysis.referenceLimit;
        ProjectAnalysis.referenceLimit = 2;
        try (var server = start(fixture)) {
            var failure = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> references(server, fixture, fixture.model(), MODEL, "TermFact {", 0, true));
            assertTrue(failure.getCause().getMessage(), failure.getCause().getMessage().contains("Find All References stopped"));
            var target = server.definition(new DefinitionParams(new TextDocumentIdentifier(fixture.uri(fixture.logic())),
                    position(LOGIC, "termFact.rootPct += 1", 0))).get(10, TimeUnit.SECONDS).getRight();
            assertEquals(1, target.size());
        } finally {
            ProjectAnalysis.referenceLimit = old;
        }
    }

    // R5: the time limit gives its own message and the server keeps answering
    @Test public void aSlowReferencesRequestStopsAtItsTimeLimit() throws Exception {
        var fixture = fixture();
        long old = ProjectAnalysis.referenceNanos;
        ProjectAnalysis.referenceNanos = 0;
        try (var server = start(fixture)) {
            var failure = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> references(server, fixture, fixture.model(), MODEL, "TermFact {", 0, true));
            assertTrue(failure.getCause().getMessage(), failure.getCause().getMessage().contains("took longer"));
            ProjectAnalysis.referenceNanos = old;
            assertFalse(references(server, fixture, fixture.model(), MODEL, "TermFact {", 0, true).isEmpty());
        } finally {
            ProjectAnalysis.referenceNanos = old;
        }
    }

    private List<Location> references(EditorServer server, Fixture fixture, Path file, String text, String fragment, int offset,
                                      boolean declaration) throws Exception {
        var params = new ReferenceParams(new TextDocumentIdentifier(fixture.uri(file)), position(text, fragment, offset),
                new ReferenceContext(declaration));
        return new ArrayList<>(server.references(params).get(30, TimeUnit.SECONDS));
    }

    /** Every word match of the pattern in the three project files, as start locations in the server's order (uri, position). */
    private List<Location> expected(Fixture fixture, String regex, boolean unused) throws Exception {
        List<Location> result = new ArrayList<>();
        for (Path file : List.of(fixture.model(), fixture.logic(), fixture.more())) {
            String text = Files.readString(file);
            var matcher = Pattern.compile(regex).matcher(text);
            while (matcher.find()) {
                int line = (int) text.substring(0, matcher.start()).chars().filter(c -> c == '\n').count();
                int col = matcher.start() - (text.lastIndexOf('\n', matcher.start() - 1) + 1);
                result.add(new Location(fixture.uri(file), new Range(new Position(line, col), new Position(line, col + matcher.end() - matcher.start()))));
            }
        }
        result.sort(Comparator.comparing(Location::getUri)
                .thenComparingInt((Location l) -> l.getRange().getStart().getLine())
                .thenComparingInt(l -> l.getRange().getStart().getCharacter()));
        return result;
    }
}
