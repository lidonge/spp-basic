package com.servpp.sdk.editor;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Guards the cost of Find All References without a clock: resolving a name must look the name up in tables,
 * never read the whole project's symbol list (that made one request grow with the square of the project).
 */
public class ReferencesScalingTest {
    private static List<SourceDocument> sharedProject(int files) {
        List<SourceDocument> documents = new ArrayList<>();
        documents.add(new SourceDocument("file:///scale/shared.spp", 1, "domain scale;\nRole Shared short sh { long amount; long id; }\n"));
        for (int file = 0; file < files; file++) {
            StringBuilder text = new StringBuilder("domain scale;\nRole R" + file + " { int value; }\n");
            for (int service = 0; service < 5; service++)
                text.append("atomic calculate s").append(file).append("x").append(service).append("(Shared, R").append(file)
                        .append(") { sh.amount += 1; sh.id += 1; }\n");
            documents.add(new SourceDocument("file:///scale/f" + file + ".spp", 1, text.toString()));
        }
        return documents;
    }

    @Test public void referencesReadNoWholeProjectSymbolListPerCandidate() {
        var documents = sharedProject(60);
        var project = new ProjectAnalysis(documents);
        var shared = documents.get(0);
        long before = ProjectAnalysis.WHOLE_PROJECT_SYMBOL_READS.get();
        var found = project.references(shared.uri(), shared.position(shared.text().indexOf("Shared")), true);
        long reads = ProjectAnalysis.WHOLE_PROJECT_SYMBOL_READS.get() - before;
        assertTrue("60 files give " + found.size() + " references", found.size() >= 60 * 5 * 3);
        assertTrue("whole-project scans per request: " + reads, reads <= 5);
        before = ProjectAnalysis.WHOLE_PROJECT_SYMBOL_READS.get();
        project.references(shared.uri(), shared.position(shared.text().indexOf("amount")), true);
        reads = ProjectAnalysis.WHOLE_PROJECT_SYMBOL_READS.get() - before;
        assertTrue("whole-project scans per field request: " + reads, reads <= 5);
    }

    @Test public void mappingFieldNamesResolveWithoutScanningTheProject() {
        List<SourceDocument> documents = new ArrayList<>();
        documents.add(new SourceDocument("file:///scale/model.spp", 1, "domain scale;\nEntity Account { int balance; }\n"));
        for (int file = 0; file < 40; file++)
            documents.add(new SourceDocument("file:///scale/m" + file + ".spp", 1, "domain scale;\nRole F" + file
                    + " { int amount; }\ntake Account as F" + file + " { int amount = balance; }\n"));
        var project = new ProjectAnalysis(documents);
        long before = ProjectAnalysis.WHOLE_PROJECT_SYMBOL_READS.get();
        for (int file = 1; file <= 40; file++) {
            var document = documents.get(file);
            var found = project.resolve(document.uri(), document.position(document.text().indexOf("amount = balance")));
            assertEquals(1, found.size());
            assertEquals("F" + (file - 1), found.get(0).owner().name());
        }
        long reads = ProjectAnalysis.WHOLE_PROJECT_SYMBOL_READS.get() - before;
        assertTrue("whole-project scans for 40 mapping fields: " + reads, reads <= 5);
    }

    @Test public void aReferencesRequestStopsAtItsTimeLimit() {
        var documents = sharedProject(20);
        var project = new ProjectAnalysis(documents);
        var shared = documents.get(0);
        long old = ProjectAnalysis.referenceNanos;
        try {
            ProjectAnalysis.referenceNanos = 0;
            var failure = assertThrows(ProjectAnalysis.ReferenceLimitExceeded.class,
                    () -> project.references(shared.uri(), shared.position(shared.text().indexOf("Shared")), true));
            assertTrue(failure.seconds() >= 1);
        } finally {
            ProjectAnalysis.referenceNanos = old;
        }
        assertFalse(project.references(shared.uri(), shared.position(shared.text().indexOf("Shared")), true).isEmpty());
    }
}
