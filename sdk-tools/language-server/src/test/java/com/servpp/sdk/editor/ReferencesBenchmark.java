package com.servpp.sdk.editor;

import java.util.ArrayList;
import java.util.List;

/** Measures one Find All References over synthetic projects. Run by hand: java -cp ... com.servpp.sdk.editor.ReferencesBenchmark */
public final class ReferencesBenchmark {
    private ReferencesBenchmark() { }

    public static void main(String[] arguments) {
        System.out.println("files | symbols | type Shared (ms) | field amount (ms) | refs | resolve (ms)");
        for (int files : new int[] {50, 200, 500, 1000}) {
            List<SourceDocument> documents = new ArrayList<>();
            documents.add(new SourceDocument("file:///bench/shared.spp", 1, "domain bench;\nRole Shared short sh { long amount; long id; }\n"));
            for (int file = 0; file < files; file++) documents.add(new SourceDocument("file:///bench/f" + file + ".spp", 1, fixture(file)));
            var project = new ProjectAnalysis(documents);
            var shared = documents.get(0);
            var type = shared.position(shared.text().indexOf("Shared"));
            var field = shared.position(shared.text().indexOf("amount"));
            project.references(shared.uri(), type, true); // warm up
            long start = System.nanoTime();
            int refs = project.references(shared.uri(), type, true).size();
            double typeMillis = (System.nanoTime() - start) / 1e6;
            start = System.nanoTime();
            project.references(shared.uri(), field, true);
            double fieldMillis = (System.nanoTime() - start) / 1e6;
            var use = documents.get(files / 2 + 1);
            var at = use.position(use.text().indexOf("sh.amount"));
            start = System.nanoTime();
            for (int i = 0; i < 200; i++) project.resolve(use.uri(), at);
            double resolveMillis = (System.nanoTime() - start) / 1e6 / 200;
            System.out.printf("%d | %d | %.0f | %.0f | %d | %.3f%n", files, project.symbols().size(), typeMillis, fieldMillis, refs, resolveMillis);
        }
    }

    private static String fixture(int file) {
        StringBuilder source = new StringBuilder("domain bench;\nRole R" + file + " { int value; }\n");
        for (int service = 0; service < 10; service++)
            source.append("atomic calculate svc").append(file).append("x").append(service)
                    .append("(Shared, R").append(file).append(") {\n    sh.amount += 1;\n    sh.id += 1;\n}\n");
        return source.toString();
    }
}
