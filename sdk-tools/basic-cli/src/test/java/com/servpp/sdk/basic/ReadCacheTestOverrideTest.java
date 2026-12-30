package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The test-service variant of a Store (the {@code *StoreWithProviderOverrides} class) is generated from the same model as the
 * production Store, so the read-cache technical service is applied to it exactly as to the production Store: the
 * same write exits ({@code ReadCacheInterception.written}) and the same cached read ({@code sppRead(key, Supplier)}).
 * A variant whose body ends up equal to the production Store is not generated at all.
 */
public class ReadCacheTestOverrideTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path build(String fixture) throws Exception {
        var source = Path.of("src/test/resources", fixture).toAbsolutePath();
        var output = temporary.getRoot().toPath().resolve(fixture);
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        return output;
    }

    private static Path main(Path output, String name) { return output.resolve("src/main/java/com/servpp/generated/tally/" + name + ".java"); }

    private static Path test(Path output, String name) { return output.resolve("src/test/java/com/servpp/generated/tally/" + name + ".java"); }

    private static void verify(Path output) throws Exception {
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verifyProject(output);
    }

    private static String allTestSources(Path output) throws Exception {
        try (Stream<Path> files = Files.walk(output.resolve("src/test"))) {
            return files.filter(path -> path.toString().endsWith(".java")).map(path -> {
                try { return Files.readString(path); } catch (java.io.IOException failure) { throw new IllegalStateException(failure); }
            }).collect(Collectors.joining("\n"));
        }
    }

    /** Method name + parameter types -> the read-cache lines of its body. */
    private static Map<String, List<String>> cacheLines(String source) {
        var result = new LinkedHashMap<String, List<String>>();
        var method = Pattern.compile("(?ms)^  [^\\n]*?\\b(\\w+)\\(([^)]*)\\)[^;{\\n]*\\{\\n(.*?)^  }\\n").matcher(source);
        while (method.find()) {
            var types = new ArrayList<String>();
            for (var parameter : method.group(2).split(",")) {
                var words = parameter.trim().split("\\s+");
                if (!parameter.isBlank()) types.add(words.length > 1 ? words[words.length - 2] : words[0]);
            }
            var lines = new ArrayList<String>();
            for (var line : method.group(3).split("\\n"))
                if (line.contains("ReadCacheInterception.") || line.contains(".sppRead(")) lines.add(line.trim());
            result.put(method.group(1) + "(" + String.join(",", types) + ")", lines);
        }
        return result;
    }

    /** 2a: a variant that differed only by the lost cache calls is no longer generated, nor imported by the test configuration. */
    @Test public void aStoreVariantEqualToTheProductionStoreIsNotGenerated() throws Exception {
        var output = build("cache-testoverride-min");
        assertTrue(Files.readString(main(output, "CounterStore")).contains("CounterReadCacheInterception.written("));
        assertFalse("variant of an unchanged Store generated", Files.exists(test(output, "CounterStoreWithProviderOverrides")));
        assertFalse(allTestSources(output), allTestSources(output).contains("CounterStoreWithProviderOverrides"));
        verify(output);
    }

    private static void sameCacheCalls(Path production, Path variantFile) throws Exception {
        var original = cacheLines(Files.readString(production));
        var variant = cacheLines(Files.readString(variantFile));
        for (var entry : variant.entrySet()) {
            if (entry.getKey().contains("WithProviderOverrides(")) continue;
            var counterpart = original.get(entry.getKey());
            if (counterpart != null) assertEquals(entry.getKey(), counterpart, entry.getValue());
        }
    }

    /**
     * 2b: a variant that legitimately remains (a unit-tested insert; the variant adds the unit-of-work overload the production
     * Store does not have) carries the cache calls of the production Store.
     */
    @Test public void aRemainingStoreVariantKeepsTheReadCacheCallsOfTheProductionStore() throws Exception {
        var output = build("cache-testoverride-unit");
        var variantFile = test(output, "CounterStoreWithProviderOverrides");
        assertTrue("the unit-tested insert variant is expected to remain", Files.exists(variantFile));
        sameCacheCalls(main(output, "CounterStore"), variantFile);
        var variant = cacheLines(Files.readString(variantFile));
        assertTrue(variant.toString(), variant.values().stream().flatMap(List::stream).anyMatch(line -> line.contains(".written(")));
        verify(output);
    }

    /** 2b: a variant that remains because of a provider fake (cross-domain role find of a read-cached table): same cache calls. */
    @Test public void aProviderFakeVariantKeepsTheReadCacheCallsOfTheProductionStore() throws Exception {
        var output = build("cache-testoverride-fake");
        var variantFile = output.resolve("src/test/java/com/servpp/generated/b/PayerStoreWithProviderOverrides.java");
        assertTrue("the provider fake variant is expected to remain", Files.exists(variantFile));
        sameCacheCalls(output.resolve("src/main/java/com/servpp/generated/b/PayerStore.java"), variantFile);
        assertTrue(cacheLines(Files.readString(variantFile)).values().stream().flatMap(List::stream)
                .anyMatch(line -> line.contains("ReadCacheInterception.findById(")));
        assertFalse("variant of an unchanged Store generated",
                Files.exists(output.resolve("src/test/java/com/servpp/generated/a/PocketStoreWithProviderOverrides.java")));
        verify(output);
    }

    /** The row a provider fake receives is a copy through the mapper (stored arrays included), never the possibly cached row. */
    @Test public void aProviderFakeGetsAMapperCopyOfTheCachedRow() throws Exception {
        var output = build("cache-testoverride-fake");
        var variant = Files.readString(output.resolve("src/test/java/com/servpp/generated/b/PayerStoreWithProviderOverrides.java"))
                .replaceAll("\\s+", "");
        assertTrue(variant, variant.contains("varview=row==null?newPocket():mapperAPocketMapper.sppCopy(row);"));
        assertFalse(variant, variant.contains("row.sppShallowCopy()"));
    }

    /** 3: a read-cached table read through the role/CRUD find path: the variant never calls the single-argument sppRead. */
    @Test public void aStoreVariantNeverReadsACachedTableThroughTheUncachedMapperMethod() throws Exception {
        var output = build("cache-testoverride-single");
        verify(output);
        assertTrue(Files.readString(main(output, "SlotStore")).contains(".sppRead("));
        try (Stream<Path> files = Files.list(test(output, "X").getParent())) {
            for (var file : files.filter(path -> path.toString().endsWith("WithProviderOverrides.java")).toList()) {
                var source = Files.readString(file).replaceAll("\\s+", "");
                var read = Pattern.compile("\\.sppRead\\(([^;]*?)\\);").matcher(source);
                while (read.find()) assertTrue(file + ": " + read.group(), read.group(1).contains("()->"));
            }
        }
        assertFalse("variant of an unchanged Store generated", Files.exists(test(output, "SlotStoreWithProviderOverrides")));
    }
}
