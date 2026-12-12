package com.servpp.generator;

import com.servpp.lang.models.SppSourcePosition;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.TreeMap;

@Mojo(name = "sppcoverage", defaultPhase = LifecyclePhase.TEST, threadSafe = true)
public final class SppCoveragePlugin extends AbstractMojo {
    @Parameter(defaultValue = "${project.build.directory}/spp-coverage", property = "spp.test.coverage.directory")
    private File coverageDirectory;

    @Parameter(defaultValue = "true", property = "spp.test.coverage")
    private boolean coverage;

    @Parameter(property = "skipTests")
    private boolean skipTests;

    @Parameter(property = "maven.test.skip")
    private boolean skipCompile;

    @Override public void execute() throws MojoExecutionException {
        if (!coverage || skipTests || skipCompile) return;
        var directory = coverageDirectory.toPath();
        var executable = directory.resolve("executable.map");
        if (!Files.isRegularFile(executable)) return;
        try {
            var hits = new HashSet<String>();
            try (var paths = Files.newDirectoryStream(directory.resolve("hits"), "spp-*.hits")) {
                for (var path : paths) hits.addAll(Files.readAllLines(path));
            }
            var lines = new HashMap<String, Boolean>();
            var report = new TreeMap<SppSourcePosition, String>(Comparator.comparing(SppSourcePosition::file)
                    .thenComparingInt(SppSourcePosition::line).thenComparingInt(SppSourcePosition::column));
            int branches = 0, branchesHit = 0;
            for (String item : Files.readAllLines(executable)) {
                String id = item.substring(2);
                var source = SppSourcePosition.fromMarker(id);
                if (item.startsWith("L ")) {
                    lines.merge(source.file() + ":" + source.line(), hits.contains(item), Boolean::logicalOr);
                } else {
                    boolean yes = hits.contains("T " + id), no = hits.contains("F " + id);
                    branches += 2;
                    branchesHit += (yes ? 1 : 0) + (no ? 1 : 0);
                    report.put(source, "branch\t" + (yes ? "hit" : "miss") + "\t" + (no ? "hit" : "miss"));
                }
            }
            long linesHit = lines.values().stream().filter(Boolean::booleanValue).count();
            var text = new StringBuilder("file\tline\tcolumn\tkind\thit or true\tfalse\n");
            lines.forEach((key, hit) -> {
                int separator = key.lastIndexOf(':');
                report.put(new SppSourcePosition(key.substring(0, separator), Integer.parseInt(key.substring(separator + 1)), 0),
                        "line\t" + (hit ? "hit" : "miss"));
            });
            report.forEach((position, result) -> text.append(position.file()).append('\t').append(position.line())
                    .append('\t').append(position.column()).append('\t').append(result).append('\n'));
            var output = directory.resolve("coverage.tsv");
            Files.writeString(output, text);
            getLog().info("S++ coverage: " + linesHit + "/" + lines.size() + " lines, "
                    + branchesHit + "/" + branches + " branch outcomes. " + output);
        } catch (IOException | RuntimeException failure) {
            throw new MojoExecutionException("Could not report S++ source coverage", failure);
        }
    }
}
