package com.servpp.sdk.migrate;

import com.servpp.lang.lint.LegacySpelling;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Rewrites S++ sources to the consolidated syntax (A-369) without touching whitespace or comments.
 * Usage: spp-migrate [--dry-run] [--no-java] DIR_OR_FILE...
 * Handles .spp, .spptest, .spp.fragment, and SPP embedded in string literals / text blocks of .java files.
 */
public final class SppMigrate {
    private static final Pattern SPP_MARK = Pattern.compile(
            "\\b(Scenario|Entity|Reference|Role|Contract|Enum|calculate|query|update|quantum|domain)\\b|BigDecimal\\s*\\(\\s*\\d|(?m)^\\s*(BigDecimal|decimal)\\b.*;");
    private static final Pattern JAVA_CODE = Pattern.compile("\\b(import|package|public|private|class|new BigDecimal|BigDecimal\\.)\\b");

    private final boolean dryRun;
    private final boolean java;
    private final Map<String, String> enumRenames = new HashMap<>();
    private int changedFiles, findings, remaining;
    private final List<String> unresolved = new ArrayList<>();

    private SppMigrate(boolean dryRun, boolean java) { this.dryRun = dryRun; this.java = java; }

    public static void main(String[] args) throws IOException {
        boolean dry = false, java = true;
        var roots = new ArrayList<Path>();
        for (var a : args) {
            if (a.equals("--dry-run")) dry = true;
            else if (a.equals("--no-java")) java = false;
            else roots.add(Path.of(a));
        }
        if (roots.isEmpty()) { System.err.println("usage: spp-migrate [--dry-run] [--no-java] DIR_OR_FILE..."); System.exit(2); }
        var migrate = new SppMigrate(dry, java);
        var files = new ArrayList<Path>();
        for (var root : roots)
            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(Files::isRegularFile).filter(SppMigrate::wanted).forEach(files::add);
            }
        for (var f : files) migrate.collect(f);
        for (var f : files) migrate.migrate(f);
        System.out.println("files changed: " + migrate.changedFiles + ", rewrites/findings: " + migrate.findings
                + ", findings not auto-fixable: " + migrate.remaining + ", enum members renamed: " + migrate.enumRenames.size());
        migrate.unresolved.forEach(System.out::println);
    }

    private static boolean wanted(Path p) {
        var s = p.toString();
        if (s.contains("/target/") || s.contains("/.git/") || s.contains("/node_modules/")) return false;
        return s.endsWith(".spp") || s.endsWith(".spptest") || s.endsWith(".spp.fragment") || s.endsWith(".java") || s.endsWith(".md");
    }

    private boolean isJava(Path p) { return p.toString().endsWith(".java"); }

    private static boolean isMarkdown(Path p) { return p.toString().endsWith(".md"); }

    private static final Pattern FENCE = Pattern.compile("(?m)^([ \\t]*```[^\\n]*\\n)(.*?)(^[ \\t]*```)", Pattern.DOTALL);

    /** Fenced blocks of a Markdown document that hold SPP (tagged spp, or untagged with SPP words). */
    private static List<int[]> fences(String text) {
        var found = new ArrayList<int[]>();
        var m = FENCE.matcher(text);
        while (m.find()) {
            var tag = m.group(1).replace("`", "").strip().toLowerCase();
            if (tag.equals("spp") || (tag.isEmpty() && embedded(m.group(2)))) found.add(new int[]{m.start(2), m.end(2)});
        }
        return found;
    }

    private void collect(Path file) throws IOException {
        if (isJava(file) && !java) return;
        var text = Files.readString(file, StandardCharsets.UTF_8);
        if (isMarkdown(file)) {
            for (var f : fences(text)) enumRenames.putAll(LegacySpelling.enumRenames(text.substring(f[0], f[1])));
        } else if (isJava(file)) {
            for (var literal : JavaLiterals.find(text)) if (embedded(literal.value()))
                enumRenames.putAll(LegacySpelling.enumRenames(literal.value()));
        } else enumRenames.putAll(LegacySpelling.enumRenames(text));
    }

    private static final Pattern STRONG = Pattern.compile("\\b(Scenario|Entity|Reference|Contract|Enum)\\b|BigDecimal\\s*\\(\\s*\\d");

    private static final boolean ALL = Boolean.getBoolean("spp.migrate.allLiterals");

    private static boolean embedded(String value) {
        if (ALL) return value.contains("(") || value.contains("++") || value.contains("'");
        if (JAVA_CODE.matcher(value).find()) return false;
        return STRONG.matcher(value).find() || ((value.contains("{") || value.contains(";")) && SPP_MARK.matcher(value).find());
    }

    private void migrate(Path file) throws IOException {
        if (isJava(file) && !java) return;
        var text = Files.readString(file, StandardCharsets.UTF_8);
        String out;
        if (isMarkdown(file)) {
            var sb = new StringBuilder();
            int last = 0;
            for (var f : fences(text)) {
                var block = text.substring(f[0], f[1]);
                var result = LegacySpelling.migrate(block, enumRenames);
                account(file, result.findings(), 0);
                sb.append(text, last, f[0]).append(result.text());
                last = f[1];
            }
            out = sb.append(text.substring(last)).toString();
        } else if (isJava(file)) {
            var sb = new StringBuilder();
            int last = 0;
            for (var literal : JavaLiterals.find(text)) {
                if (!embedded(literal.value())) continue;
                var result = LegacySpelling.migrate(literal.value(), enumRenames);
                account(file, result.findings(), literal.line());
                if (result.text().equals(literal.value())) continue;
                sb.append(text, last, literal.contentStart()).append(JavaLiterals.encode(result.text(), literal.block()));
                last = literal.contentEnd();
            }
            sb.append(text.substring(last));
            out = sb.toString();
        } else {
            var result = LegacySpelling.migrate(text, enumRenames);
            account(file, result.findings(), 0);
            out = result.text();
        }
        if (!out.equals(text)) {
            changedFiles++;
            if (!dryRun) Files.writeString(file, out, StandardCharsets.UTF_8);
        }
    }

    private void account(Path file, List<LegacySpelling.Finding> found, int lineBase) {
        for (var f : found) {
            findings++;
            if (!f.fixable()) {
                remaining++;
                unresolved.add(file + ":" + (lineBase + f.line() - (lineBase > 0 ? 1 : 0)) + ":" + f.column() + " " + f.message());
            }
        }
    }
}
