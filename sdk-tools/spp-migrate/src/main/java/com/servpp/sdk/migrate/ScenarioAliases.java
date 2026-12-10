package com.servpp.sdk.migrate;

import com.servpp.lang.antlr.SppLexer;
import com.servpp.lang.antlr.SppParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;

/**
 * A-371: a scenario whose body only calls one calculate of its domain, with exactly the calculate's parameters, becomes
 * {@code Scenario name = calculate;}. Works on the parse tree (the calculate may be declared in another file of the
 * domain), keeps everything outside the replaced scenario byte for byte.
 */
final class ScenarioAliases {
    record Rewrite(Path file, int line, String scenario, String calculate) { }

    record Result(Map<Path, String> changed, List<Rewrite> rewrites, List<String> skipped) { }

    private record Source(Path path, String text, SppParser.ProgramContext tree) { }

    private ScenarioAliases() { }

    static Result run(List<Path> files) throws IOException {
        var sources = new ArrayList<Source>();
        var skipped = new ArrayList<String>();
        for (var path : files) {
            var text = Files.readString(path, StandardCharsets.UTF_8);
            var tree = parse(text);
            if (tree == null) { skipped.add(path + ": does not parse, left alone"); continue; }
            sources.add(new Source(path, text, tree));
        }
        // domain -> calculate -> parameter list (tokens only, so layout does not matter)
        Map<String, Map<String, String>> calculates = new HashMap<>();
        for (var source : sources)
            for (var unit : source.tree().compilationUnits().compilationUnit()) {
                var atomic = unit.atomicservice();
                if (atomic == null || atomic.quantumService() != null || !atomic.servicetype().getText().equals("calculate")) continue;
                calculates.computeIfAbsent(domain(source), d -> new HashMap<>()).put(atomic.serviceDefinition().Identifier().getText(),
                        parameters(atomic.serviceDefinition()));
            }
        var changed = new LinkedHashMap<Path, String>();
        var rewrites = new ArrayList<Rewrite>();
        for (var source : sources) {
            var edits = new ArrayList<int[]>();
            var replacements = new ArrayList<String>();
            for (var unit : source.tree().compilationUnits().compilationUnit()) {
                var scenario = unit.scenario();
                if (scenario == null || scenario.serviceDefinition() == null) continue;
                if (scenario.autosort() != null && scenario.autosort().getText().equals("parallel")) continue;
                var target = passThrough(scenario, calculates.getOrDefault(domain(source), Map.of()));
                if (target == null) continue;
                String name = scenario.serviceDefinition().Identifier().getText();
                var head = scenario.readonlyModifier() == null ? "" : scenario.readonlyModifier().getText() + " ";
                edits.add(new int[]{scenario.getStart().getStartIndex(), scenario.getStop().getStopIndex() + 1});
                replacements.add(head + "Scenario " + name + " = " + target + ";");
                rewrites.add(new Rewrite(source.path(), scenario.getStart().getLine(), name, target));
            }
            if (edits.isEmpty()) continue;
            var out = new StringBuilder(source.text());
            var order = new ArrayList<Integer>();
            for (int i = 0; i < edits.size(); i++) order.add(i);
            order.sort(Comparator.comparingInt((Integer i) -> edits.get(i)[0]).reversed());
            for (int i : order) out.replace(edits.get(i)[0], edits.get(i)[1], replacements.get(i));
            changed.put(source.path(), out.toString());
        }
        return new Result(changed, rewrites, skipped);
    }

    /** The calculate the scenario only calls, or null. */
    private static String passThrough(SppParser.ScenarioContext scenario, Map<String, String> calculates) {
        var group = scenario.scenarioDeclaration().executegroup();
        if (group.getChildCount() != 1 || group.atomiccall().size() != 1) return null;
        var call = group.atomiccall(0);
        // exactly: name ;
        if (call.Identifier() == null || call.getChildCount() != 2) return null;
        String callee = call.Identifier().getText();
        String expected = calculates.get(callee);
        if (expected == null || !expected.equals(parameters(scenario.serviceDefinition()))) return null;
        return callee;
    }

    private static String parameters(SppParser.ServiceDefinitionContext definition) {
        return definition.parameterDeclarations() == null ? "" : definition.parameterDeclarations().getText();
    }

    private static String domain(Source source) { return source.tree().servicedomain().domainname().getText(); }

    private static SppParser.ProgramContext parse(String text) {
        var failed = new boolean[1];
        var listener = new BaseErrorListener() {
            @Override public void syntaxError(Recognizer<?, ?> r, Object s, int l, int c, String m, RecognitionException e) { failed[0] = true; }
        };
        var lexer = new SppLexer(CharStreams.fromString(text));
        lexer.removeErrorListeners();
        lexer.addErrorListener(listener);
        var parser = new SppParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.addErrorListener(listener);
        var tree = parser.program();
        return failed[0] ? null : tree;
    }
}
