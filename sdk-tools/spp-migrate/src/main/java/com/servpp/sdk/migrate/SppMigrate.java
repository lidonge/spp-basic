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
    private boolean structure = true;
    private final Map<String, String> enumRenames = new HashMap<>();
    private int changedFiles, findings, remaining;
    private final List<String> unresolved = new ArrayList<>();

    private SppMigrate(boolean dryRun, boolean java) { this.dryRun = dryRun; this.java = java; }

    public static void main(String[] args) throws IOException {
        boolean dry = false, java = true, noStructure = false, noApp = false;
        var roots = new ArrayList<Path>();
        for (var a : args) {
            if (a.equals("--dry-run")) dry = true;
            else if (a.equals("--no-java")) java = false;
            else if (a.equals("--no-structure")) noStructure = true;
            else if (a.equals("--no-app")) noApp = true;
            else roots.add(Path.of(a));
        }
        if (roots.isEmpty()) { System.err.println("usage: spp-migrate [--dry-run] [--no-java] [--no-app] DIR_OR_FILE..."); System.exit(2); }
        var migrate = new SppMigrate(dry, java);
        migrate.structure = !noStructure;
        var files = new ArrayList<Path>();
        for (var root : roots)
            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(Files::isRegularFile).filter(SppMigrate::wanted).forEach(files::add);
            }
        for (var f : files) migrate.collect(f);
        for (var f : files) migrate.migrate(f);
        if (migrate.structure) migrate.structure(files);
        if (migrate.structure && !noApp) for (var root : roots) if (Files.isDirectory(root)) migrate.appSyntax(root);
        System.out.println("files changed: " + migrate.changedFiles + ", rewrites/findings: " + migrate.findings
                + ", findings not auto-fixable: " + migrate.remaining + ", enum members renamed: " + migrate.enumRenames.size());
        migrate.unresolved.forEach(System.out::println);
    }

    private static boolean wanted(Path p) {
        var s = p.toString();
        if (s.contains("/target/") || s.contains("/.git/") || s.contains("/node_modules/")) return false;
        return s.endsWith(".spp") || s.endsWith(".spptest") || s.endsWith(".spp.fragment") || s.endsWith(".java") || s.endsWith(".md");
    }

    /**
     * Whole-domain rewrites on the .spp files (they need every file of the domain at once): participants by short names
     * (ParticipantMigration), then single-calculate scenarios as aliases (A-371).
     */
    private void structure(List<Path> files) throws IOException {
        var spp = files.stream().filter(f -> f.toString().endsWith(".spp") || f.toString().endsWith(".spp.fragment")).toList();
        if (spp.isEmpty()) return;
        var participants = new com.servpp.sdk.compiler.ParticipantMigration().keepExplicitNames().migrate(spp, true);
        for (var change : participants.changed().entrySet()) {
            changedFiles++;
            if (!dryRun) Files.writeString(change.getKey(), change.getValue(), StandardCharsets.UTF_8);
        }
        System.out.println("participants by short name: " + participants.servicesRewritten() + " services rewritten in "
                + participants.changed().size() + " files, " + participants.conflicts().size() + " unresolved conflicts");
        participants.conflicts().forEach(c -> System.out.println("  conflict: " + c.kind() + " " + c.detail()));
        // with --dry-run the files above were not written, so the alias scan sees the old parameter lists: still correct
        var aliases = ScenarioAliases.run(spp.stream().filter(f -> f.toString().endsWith(".spp")).toList());
        for (var change : aliases.changed().entrySet()) {
            changedFiles++;
            if (!dryRun) Files.writeString(change.getKey(), change.getValue(), StandardCharsets.UTF_8);
        }
        System.out.println("scenario aliases (A-371): " + aliases.rewrites().size() + " single-calculate scenarios rewritten in "
                + aliases.changed().size() + " files");
        aliases.rewrites().forEach(r -> System.out.println("  " + r.file() + ":" + r.line() + " " + r.scenario() + " = " + r.calculate()));
        aliases.skipped().forEach(System.out::println);
    }

    /** The retired APP forms (argument(i, ...), platform, singleton, persist(op, target), number/compareVersion keys) of one tree. */
    private void appSyntax(Path root) throws IOException {
        var report = AppSyntaxMigration.run(root, dryRun);
        System.out.println("APP forms (" + root + "): converted " + report.get("converted") + ", declarations " + report.get("declarations")
                + ", signatures extended " + report.get("signaturesExtended") + ", files changed " + report.get("filesChanged"));
        for (var failure : (List<?>) report.get("failures")) {
            remaining++;
            System.out.println("  " + failure);
        }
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

    private static final Pattern STRONG = Pattern.compile("\\b(Scenario|Entity|Reference|Contract|Enum)\\b|=\\s*pick\\b|BigDecimal\\s*\\(\\s*\\d");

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
