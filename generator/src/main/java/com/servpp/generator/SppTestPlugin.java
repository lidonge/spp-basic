package com.servpp.generator;

import com.servpp.lang.test.SppTestCompiler;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.stream.Stream;

@Mojo(name = "spptestcompile", defaultPhase = LifecyclePhase.GENERATE_TEST_SOURCES, threadSafe = true)
public final class SppTestPlugin extends AbstractMojo {
    @Parameter(defaultValue = "${project.basedir}/src/test/spp")
    private File sppTestSourceDirectory;

    @Parameter(defaultValue = "${project.build.directory}/generated-test-sources/spptest")
    private File sppTestOutputDirectory;

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    @Parameter(property = "maven.test.skip")
    private boolean skip;

    @Override public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) return;
        Path source = sppTestSourceDirectory.toPath().toAbsolutePath().normalize();
        Path base = project.getBasedir().toPath().toAbsolutePath().normalize();
        Path output = sppTestOutputDirectory.toPath().resolve(SppTestCompiler.PACKAGE.replace('.', '/'));
        Path classes = Path.of(project.getBuild().getTestOutputDirectory()).resolve(SppTestCompiler.PACKAGE.replace('.', '/'));
        try {
            var generated = new HashSet<Path>();
            if (Files.isDirectory(source)) {
                try (Stream<Path> paths = Files.walk(source)) {
                    for (Path path : paths.filter(Files::isRegularFile)
                            .filter(entry -> entry.toString().endsWith(".spptest")).sorted().toList()) {
                        String name = (path.startsWith(base) ? base.relativize(path) : path).toString().replace(File.separatorChar, '/');
                        var test = SppTestCompiler.compile(name, Files.readString(path));
                        Path destination = output.resolve(test.className() + ".java");
                        Files.createDirectories(output);
                        Files.writeString(destination, test.javaSource());
                        generated.add(destination);
                    }
                }
            }
            removeStale(output, classes, generated);
            if (!generated.isEmpty()) project.addTestCompileSourceRoot(sppTestOutputDirectory.getAbsolutePath());
        } catch (IllegalArgumentException failure) {
            throw new MojoFailureException(failure.getMessage(), failure);
        } catch (IOException failure) {
            throw new MojoExecutionException("Could not generate tests from " + source, failure);
        }
    }

    private static void removeStale(Path output, Path classes, HashSet<Path> generated) throws IOException {
        if (!Files.isDirectory(output)) return;
        try (var paths = Files.newDirectoryStream(output, "SppTest_*.java")) {
            for (Path path : paths) {
                if (generated.contains(path)) continue;
                Files.deleteIfExists(classes.resolve(path.getFileName().toString().replace(".java", ".class")));
                Files.delete(path);
            }
        }
    }
}
