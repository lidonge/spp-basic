package com.servpp.lang;

import com.servpp.lang.lint.CompilerDiagnostics;
import com.servpp.lang.lint.RepairDiagnostic;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.RepositoryHydrationRule.Op;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class AppRepositoryPredicateTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String TYPES = """
            domain records;
            Entity Entry { business("Entry group") String groupCode; String itemCode; int sequence; int version; boolean active; String memo; }
            Role Cursor { String groupCode; String itemCode; int sequence; }
            """;
    private static final String TABLE = """
            domain records;
            tables entities {
                table ENTRIES(Entry) {
                    primarykey(Entry.groupCode, Entry.itemCode, Entry.sequence);
                    index byActive(Entry.active);
                }
            }
            """;
    private static final String QUERY = "atomic query scan(Cursor start, String[] offices, Entry[] rows);";

    private SppDomain compile(String spp, String app, List<RepairDiagnostic> diagnostics) throws IOException {
        return compile(TABLE, spp, app, diagnostics);
    }

    private SppDomain compile(String table, String spp, String app, List<RepairDiagnostic> diagnostics) throws IOException {
        var dir = temporary.newFolder().toPath();
        var project = new SppProject();
        var sppFile = Files.writeString(dir.resolve("records.spp"), TYPES + spp);
        var appFile = Files.writeString(dir.resolve("records.app"), table + "scope { local {\n" + app + "\n} }");
        new SppCompiler(sppFile.toFile(), project).compile();
        try (var observation = CompilerDiagnostics.observe(diagnostics::add)) {
            new AppCompiler(appFile.toFile(), project).compile();
        }
        return project.getDomain("records");
    }

    @Test public void bindsScalarTupleMembershipAndUnfilteredQueries() throws Exception {
        var diagnostics = new ArrayList<RepairDiagnostic>();
        var domain = compile(QUERY + """
                atomic query scalar(Cursor, Entry selected);
                atomic query all(Entry[]);
                atomic query membership(String[] offices, Entry[] rows);
                atomic query equality(Cursor start, Entry[] rows);
                """, """
                repository rows where (groupCode == start.groupCode and (itemCode, sequence) >= (start.itemCode, start.sequence))
                    first 17 descending using records scan;
                repository selected where (groupCode < cursor.groupCode) first 1 for update optional scalar;
                repository entryArray all;
                repository rows where (groupCode in offices) first 5 membership;
                repository rows where (groupCode == start.groupCode) equality;
                """, diagnostics);
        assertTrue(diagnostics.toString(), diagnostics.isEmpty());
        var errors = domain.validateRepositoryHydrationDeclarations();
        assertTrue(errors.toString(), errors.isEmpty());
        var scan = (SppService) domain.getSppClass("Scan");
        var rule = scan.getScopeItem().getRepositoryHydrationRules().getFirst();
        assertEquals(17, rule.limit());
        assertTrue(rule.descending());
        assertEquals("records", rule.repositoryName());
        assertEquals(List.of(Op.EQ, Op.GE, Op.GE), rule.keyTargets().stream().map(key -> key.op()).toList());
        assertEquals(List.of(false, true, true), rule.keyTargets().stream().map(key -> key.tuple()).toList());
        assertEquals(List.of("Cursor.groupCode", "Cursor.itemCode", "Cursor.sequence"),
                rule.keyTargets().stream().map(key -> key.objectPath()).toList());
        assertTrue(scan.getObjectSnapshotRulesMethod().contains(".condition(\"GE\", true)"));
        assertTrue(scan.getObjectSnapshotRulesMethod().contains(".query(17, true)"));
        assertTrue(((SppService) domain.getSppClass("Scalar")).getObjectSnapshotRulesMethod()
                .contains(".query(1).asOptional().transactionRead(true).forUpdate()"));
        assertTrue(((SppService) domain.getSppClass("All")).getScopeItem()
                .getRepositoryHydrationRules().getFirst().keyTargets().isEmpty());
        assertEquals("@value", ((SppService) domain.getSppClass("Membership")).getScopeItem()
                .getRepositoryHydrationRules().getFirst().firstKey().getObjectIdPath());
    }

    @Test public void referenceKeysNeedAnAssociationAndIndexesAtBothEnds() throws Exception {
        String signature = """
                Contract Holder { String id; Entry entry; }
                atomic query related(Cursor start, Holder[] rows);
                """;
        String storage = TABLE + """
                tables contracts { table HOLDERS(Holder) {
                    primarykey(Holder.id);
                    foreignkey(Holder.entry) references Entry;
                    index byEntry(Holder.entry);
                } }
                """;
        String query = "repository rows where (entry.groupCode == start.groupCode) related;";
        for (var item : Map.of(
                storage, "",
                storage.replace("index byEntry(Holder.entry);", ""), "QUERY_NOT_INDEXED",
                storage.replace("foreignkey(Holder.entry) references Entry;", ""), "QUERY_COLUMN_UNKNOWN"
        ).entrySet()) {
            var diagnostics = new ArrayList<RepairDiagnostic>();
            var domain = compile(item.getKey(), signature, query, diagnostics);
            domain.validateAppDeclarations();
            if (item.getValue().isEmpty()) {
                assertTrue(domain.getAppParseErrors().toString(), domain.getAppParseErrors().isEmpty());
                var scope = ((SppService) domain.getSppClass("Related")).getScopeItem();
                var key = scope.getRepositoryHydrationRules().getFirst().firstKey();
                assertEquals("groupCode", scope.queryPath(key).field());
            } else assertTrue(domain.getAppParseErrors().toString(), domain.getAppParseErrors().stream()
                    .anyMatch(message -> message.contains(item.getValue())));
        }
        var missing = compile(storage, signature, query.replace("entry.groupCode", "entry.memo"), new ArrayList<>());
        missing.validateAppDeclarations();
        assertTrue(missing.getAppParseErrors().toString(), missing.getAppParseErrors().stream()
                .anyMatch(message -> message.contains("QUERY_NOT_INDEXED")));
    }

    @Test public void usesStoredPlayerColumnsForAProjectedWrite() throws Exception {
        var diagnostics = new ArrayList<RepairDiagnostic>();
        var domain = compile("""
                Role SelectedEntry short selection { String groupCode; String itemCode; int sequence; int version; boolean active; String memo; }
                take Entry as SelectedEntry;
                atomic update save(SelectedEntry);
                """, "persist selection insert keys (groupCode, itemCode, sequence) save;", diagnostics);
        assertTrue(diagnostics.toString(), diagnostics.isEmpty());
        var service = (SppService) domain.getSppClass("Save");
        var write = service.getScopeItem().getPersistenceRules().getFirst();
        assertEquals("Entry", write.objectType());
        assertEquals(0, write.argumentIndex());
    }

    /**
     * Only the declared indexes exist (no per-column index is derived from a composite one), so a query is accepted
     * only when its columns lead a declared index; a non-leading column of a composite index is a compile error
     * (never a silently unindexed query).
     */
    @Test public void aQueryMustLeadADeclaredIndexNotMerelyUseItsColumn() throws Exception {
        var table = TABLE.replace("index byActive(Entry.active);", "index byItemMemo(Entry.itemCode, Entry.memo);");
        var cases = Map.of("itemCode == start.itemCode", "", "itemCode == start.itemCode and memo == start.groupCode", "",
                "memo == start.itemCode", "QUERY_NOT_INDEXED", "itemCode == start.itemCode and sequence == start.sequence", "QUERY_NOT_INDEXED");
        for (var item : cases.entrySet()) {
            var diagnostics = new ArrayList<RepairDiagnostic>();
            compile(table, QUERY, "repository rows where (" + item.getKey() + ") scan;", diagnostics);
            var codes = diagnostics.stream().map(RepairDiagnostic::code).toList();
            if (item.getValue().isEmpty()) assertTrue(item.getKey() + " " + codes, diagnostics.isEmpty());
            else assertTrue(item.getKey() + " " + codes, codes.contains(item.getValue()) || codes.contains("QUERY_RANGE_ORDER"));
        }
    }

    @Test public void rejectsInvalidQueryDeclarationsWithLocations() throws Exception {
        var conditions = Map.ofEntries(
                Map.entry("memo == start.itemCode", "QUERY_NOT_INDEXED"),
                Map.entry("itemCode > start.itemCode", "QUERY_RANGE_ORDER"),
                Map.entry("active > start.sequence", "QUERY_RANGE_TYPE"),
                Map.entry("missing == start.itemCode", "QUERY_COLUMN_UNKNOWN"),
                Map.entry("groupCode == missing.itemCode", "QUERY_PARAMETER_UNKNOWN"),
                Map.entry("groupCode == start.sequence", "QUERY_PARAMETER_TYPE"),
                Map.entry("groupCode == itemCode", "QUERY_PARAMETER_TYPE"),
                Map.entry("groupCode in start", "QUERY_IN_ARGUMENT"),
                Map.entry("groupCode in offices and itemCode in offices", "QUERY_IN_MULTIPLE"),
                Map.entry("groupCode > start.groupCode and itemCode < start.itemCode", "QUERY_RANGE_MULTIPLE"),
                Map.entry("groupCode in offices and itemCode > start.itemCode", "QUERY_IN_RANGE_MIX"),
                Map.entry("groupCode > start.groupCode and itemCode == start.itemCode", "QUERY_RANGE_ORDER"),
                Map.entry("(itemCode, sequence) < (start.itemCode, start.sequence, start.sequence)", "QUERY_RANGE_ORDER"));
        for (var item : conditions.entrySet()) {
            var diagnostics = new ArrayList<RepairDiagnostic>();
            compile(QUERY, "repository rows where (" + item.getKey() + ") scan;", diagnostics);
            assertTrue(diagnostics.toString(), diagnostics.stream().anyMatch(diagnostic ->
                    diagnostic.code().equals(item.getValue()) && diagnostic.file().endsWith("records.app")
                    && diagnostic.line() == 9 && diagnostic.column() > 0));
        }
        for (var bad : Map.of("itemCode > start.itemCode", "QUERY_RANGE_ORDER",
                "active > start.sequence", "QUERY_RANGE_TYPE",
                "groupCode == start.groupCode", "QUERY_RANGE_ORDER").entrySet()) {
            var diagnostics = new ArrayList<RepairDiagnostic>();
            compile(QUERY, "repository rows where (" + bad.getKey() + ") first 2 descending scan;", diagnostics);
            assertEquals(bad.getValue(), diagnostics.getFirst().code());
            assertEquals(9, diagnostics.getFirst().line());
        }
        for (String suffix : List.of("first 0", "first 2147483648", "first 0x10")) {
            var diagnostics = new ArrayList<RepairDiagnostic>();
            compile(QUERY, "repository rows where (groupCode == start.groupCode) " + suffix + " scan;", diagnostics);
            assertEquals("QUERY_LIMIT", diagnostics.getFirst().code());
        }
        for (String invalid : List.of(
                "repository rows where (groupCode == start.groupCode or groupCode == start.groupCode) scan;",
                "repository rows where (groupCode == trim(start.groupCode)) scan;",
                "repository rows where (sequence > start.sequence + 1) scan;",
                "repository rows where (groupCode == start.groupCode) first start.sequence scan;")) {
            var diagnostics = new ArrayList<RepairDiagnostic>();
            assertThrows(IOException.class, () -> compile(QUERY, invalid, diagnostics));
            assertFalse(invalid, diagnostics.isEmpty());
        }
    }

    @Test public void aNamedConstantIsAWherePredicateOperand() throws Exception {
        var diagnostics = new ArrayList<RepairDiagnostic>();
        var domain = compile("const String HOME = \"H\"; const int FIRST = 1;\n" + QUERY + """
                atomic query homeRows(Cursor start, Entry[] rows);
                atomic query fromFirst(Cursor start, Entry[] rows);
                """, """
                repository rows where (groupCode == HOME and itemCode > start.itemCode) homeRows;
                repository rows where (groupCode == start.groupCode and itemCode == start.itemCode and sequence >= FIRST) fromFirst;
                """, diagnostics);
        assertTrue(diagnostics.toString(), diagnostics.isEmpty());
        var errors = domain.validateRepositoryHydrationDeclarations();
        assertTrue(errors.toString(), errors.isEmpty());
        var homeService = (SppService) domain.getSppClass("HomeRows");
        var home = homeService.getScopeItem().getRepositoryHydrationRules().getFirst();
        assertEquals(List.of("groupCode", "itemCode"), home.keyTargets().stream().map(key -> key.getRepositoryObjectIdPath()).toList());
        assertEquals(List.of(true, false), home.keyTargets().stream().map(key -> key.isConstant()).toList());
        assertEquals(List.of(Op.EQ, Op.GT), home.keyTargets().stream().map(key -> key.op()).toList());
        assertTrue(homeService.getObjectSnapshotRulesMethod().contains(".constant("));
        var from = ((SppService) domain.getSppClass("FromFirst")).getScopeItem().getRepositoryHydrationRules().getFirst();
        assertEquals(List.of(false, false, true), from.keyTargets().stream().map(key -> key.isConstant()).toList());
        assertEquals("1", from.keyTargets().getLast().constant());
    }

    @Test public void aConstantOfAnotherTypeOrAnUnknownNameIsRejected() throws Exception {
        for (var bad : Map.of("groupCode == FIRST", "QUERY_PARAMETER_TYPE", "sequence >= HOME", "QUERY_PARAMETER_TYPE",
                "groupCode == NOPE", "QUERY_PARAMETER_TYPE", "groupCode in HOME", "QUERY_PARAMETER_UNKNOWN").entrySet()) {
            var diagnostics = new ArrayList<RepairDiagnostic>();
            compile("const String HOME = \"H\"; const int FIRST = 1;\n" + QUERY, "repository rows where (" + bad.getKey() + ") scan;", diagnostics);
            assertTrue(bad + " " + diagnostics, diagnostics.stream().anyMatch(d -> d.code().equals(bad.getValue())));
        }
    }

    @Test public void resolvesWriteAndSnapshotParameterNames() throws Exception {
        var diagnostics = new ArrayList<RepairDiagnostic>();
        var domain = compile("""
                atomic update add(Entry row);
                atomic update addAbsent(Entry[] rows);
                atomic update change(Entry old, Entry currentEntry);
                atomic update store(Entry);
                atomic update remove(Entry[] rows);
                atomic query oldLookup(Entry);
                """, """
                persist row insert keys (groupCode, itemCode, sequence) number(row.groupCode, "R") add;
                persist rows insertIfAbsent keys (groupCode, itemCode, sequence) addAbsent;
                persist currentEntry update keys (groupCode, itemCode, sequence)
                    compareVersion(old.version, currentEntry.version) snapshot(currentEntry.groupCode) change;
                persist entry upsert keys (groupCode, itemCode, sequence) store;
                persist rows delete keys (groupCode, itemCode, sequence) remove;
                repository entry where (groupCode == entry.groupCode) oldLookup;
                """, diagnostics);
        assertEquals(diagnostics.toString(), 0, diagnostics.size());
        var change = ((SppService) domain.getSppClass("Change")).getScopeItem();
        assertEquals(1, change.getPersistenceRules().getFirst().argumentIndex());
        assertEquals(List.of("groupCode", "itemCode", "sequence"), change.getPersistenceRules().getFirst()
                .keys().stream().map(key -> key.getObjectIdPath()).toList());
        assertEquals(0, change.getPersistenceVersions().getFirst().expected().argumentIndex());
        assertEquals(1, change.getPersistenceVersions().getFirst().proposed().argumentIndex());
        assertEquals(1, change.getObjectSnapshotRules().getFirst().argumentIndex());
    }

    @Test public void indexedTargetsAndBracketPersistAreRetired() {
        for (String old : List.of("repository(argument(0, Entry.groupCode), entry) oldLookup;",
                "persist(update, argument(0, Entry.groupCode)) oldLookup;", "platform(0, Entry.groupCode)", "singleton(0, Entry)")) {
            var diagnostics = new ArrayList<RepairDiagnostic>();
            assertThrows(old, IOException.class, () -> compile("atomic query oldLookup(Entry);", old, diagnostics));
            assertTrue(old + diagnostics, diagnostics.stream().anyMatch(d -> d.code().equals("SPP_LEGACY_SYNTAX")));
        }
        assertTrue(com.servpp.lang.lint.LegacySpelling.checkApp("scope { local { repository argument where (platform == row.argument) lookup; } }").isEmpty());
    }
}
