package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class AppSyntaxMigrationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void rewritesIndexedTargetsAndUsesTheActualSignatureNames() throws Exception {
        var root = temporary.newFolder().toPath();
        var spp = Files.writeString(root.resolve("entries.spp"), """
                domain entries;
                Role Entry short row, rows { business("Entry identifier") String id; int version; }
                Entity Receipt short receipt { String id; }
                atomic query findEntry(Entry);
                atomic query scan(Entry, Entry[]);
                atomic update add(Entry rowToAdd);
                atomic update change(Entry);
                Scenario serial insertReceipts(Receipt[]) { transaction { insertReceipt(receipts); } }
                """);
        String old = """
                domain entries;
                tables roles { table ENTRIES(Entry) { primarykey(Entry.id); index byId(Entry.id); } }
                tables entities { table RECEIPTS(Receipt) { primarykey(Receipt.id); } }
                scope { local {
                    repository(argument(0, Entry.id), Entry) findEntry;
                    repository(Entry by index byId) scan;
                    at persist(insert, argument(0, Entry.id)) number(argument(0, Entry.id), "E") add;
                    at persist(update, argument(0, Entry.id)) compareVersion(argument(0, Entry.version)) change;
                    at persist(insert, argument(0, Receipt.id)) createReceipt;
                    at persist(insert, argument(0, Receipt.id)) insertReceipt;
                } }
                """;
        var app = Files.writeString(root.resolve("entries.app"), old);
        String source = Files.readString(spp);
        var dryRun = Main.run(new String[]{"migrate-app-syntax", root.toString(), "--dry-run"});
        assertEquals(Boolean.TRUE, dryRun.get("dryRun"));
        assertEquals(List.of(), dryRun.get("failures"));
        assertEquals(Map.of("repository", 2, "persist", 4, "number", 1, "compareVersion", 1), dryRun.get("converted"));
        assertEquals(old, Files.readString(app));
        assertEquals(source, Files.readString(spp));

        Main.run(new String[]{"migrate-app-syntax", root.toString()});
        String updated = Files.readString(app);
        assertTrue(updated, updated.contains("repository entry where (id == entry.id) findEntry;"));
        assertTrue(updated, updated.contains("repository entryArray where (id == entry.id) scan;"));
        assertTrue(updated, updated.contains("persist rowToAdd insert keys (id) number(rowToAdd.id, \"E\")"));
        assertTrue(updated, updated.contains("persist entry update keys (id) compareVersion(entry.version)"));
        assertTrue(updated, updated.contains("persist receipt insert keys (id) createReceipt;"));
        assertTrue(updated, updated.contains("persist receipt insert keys (id) insertReceipt;"));
        assertEquals(0, Main.run(new String[]{"migrate-app-syntax", root.toString()}).get("declarations"));
    }

    @Test public void addsAProviderToAnImplicitCallAndReportsExplicitArrayCalls() throws Exception {
        var root = temporary.newFolder().toPath();
        var spp = Files.writeString(root.resolve("entries.spp"), """
                domain entries;
                Role Selector short selector { String code; }
                Role Entry short row, rows { String id; }
                take Selector as Entry { String id = code; }
                atomic query findRows(Entry[]);
                atomic query fillRows(Entry[]);
                readonly Scenario serial read(Selector, Entry[]) { findRows; }
                readonly Scenario serial hydrate(Entry[]) { fillRows(rows); }
                """);
        var app = Files.writeString(root.resolve("entries.app"), """
                domain entries;
                tables roles { table ENTRIES(Entry) { primarykey(Entry.id); } }
                scope { local {
                    repository(argument(0, Entry.id), rows) findRows;
                    repository(argument(0, Entry.id), rows) fillRows;
                } }
                """);
        var report = Main.run(new String[]{"migrate-app-syntax", root.toString()});
        assertEquals(1, report.get("signaturesExtended"));
        assertEquals(Map.of("repository", 1), report.get("converted"));
        var issue = (AppSyntaxMigration.Failure) ((List<?>) report.get("failures")).getFirst();
        assertEquals("QUERY_ARRAY_EXPLICIT_CALL", issue.code());
        assertEquals("fillRows", issue.service());
        assertTrue(issue.line() > 0);
        assertTrue(Files.readString(spp).contains("findRows(Selector, Entry[])"));
        assertTrue(Files.readString(spp).contains("{ findRows; }"));
        assertTrue(Files.readString(app).contains("repository rows where (id == selector.code) findRows;"));
        assertTrue(Files.readString(app).contains("repository(argument(0, Entry.id), rows) fillRows;"));
    }
}
