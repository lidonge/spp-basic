package com.servpp.generator;

import com.servpp.generator.openapi.GeneratedSourceMap;
import com.servpp.generator.openapi.GeneratedSourceMap.Entry;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

@Mojo(name = "sppdebug", defaultPhase = LifecyclePhase.PROCESS_CLASSES, threadSafe = true)
public final class SppDebugPlugin extends AbstractMojo {
    private static final String COVERAGE = "com/servpp/service/test/SppCoverage";

    @Parameter(defaultValue = "target/spp/src/main/java")
    private File javaOutputDirectory;

    @Parameter(defaultValue = "${project.build.outputDirectory}", readonly = true, required = true)
    private File classesDirectory;

    @Parameter(defaultValue = "${project.build.directory}/spp-coverage", property = "spp.test.coverage.directory")
    private File coverageDirectory;

    @Parameter(defaultValue = "true", property = "spp.test.coverage")
    private boolean coverage;

    @Override public void execute() throws MojoExecutionException {
        Path sources = javaOutputDirectory.toPath();
        Path destination = coverageDirectory.toPath();
        try {
            Path hits = destination.resolve("hits");
            if (Files.isDirectory(hits)) {
                try (var paths = Files.newDirectoryStream(hits, "spp-*.hits")) {
                    for (Path path : paths) Files.delete(path);
                }
                if (!coverage) Files.delete(hits);
            }
            Files.deleteIfExists(destination.resolve("coverage.tsv"));
            Files.deleteIfExists(destination.resolve("executable.map"));
            if (!Files.isDirectory(sources)) return;
            if (coverage) Files.createDirectories(hits);
            var executable = new java.util.TreeSet<String>();
            try (var paths = Files.walk(sources)) {
                for (Path map : paths.filter(Files::isRegularFile)
                        .filter(path -> path.toString().endsWith(".java.sppmap")).sorted().toList()) {
                    weave(sources, map, executable);
                }
            }
            if (coverage) Files.write(destination.resolve("executable.map"), executable);
            getLog().info("Wrote SPP source maps to generated classes");
        } catch (IOException | RuntimeException failure) {
            throw new MojoExecutionException("Could not attach S++ source mappings", failure);
        }
    }

    private void weave(Path sources, Path map, java.util.Set<String> executable) throws IOException {
        var relative = sources.relativize(map);
        String fileName = relative.getFileName().toString();
        String simpleName = fileName.substring(0, fileName.length() - ".java.sppmap".length());
        Path output = classesDirectory.toPath();
        if (relative.getParent() != null) output = output.resolve(relative.getParent());
        if (!Files.isDirectory(output)) return;
        var entries = new LinkedHashMap<Integer, Entry>();
        for (var entry : GeneratedSourceMap.read(map)) entries.put(entry.javaLine(), entry);
        try (var classes = Files.newDirectoryStream(output, simpleName + "*.class")) {
            for (Path path : classes) {
                String name = path.getFileName().toString();
                if (!name.equals(simpleName + ".class") && !name.startsWith(simpleName + "$")) continue;
                writeClass(path, simpleName + ".java", entries, executable);
            }
        }
    }

    private void writeClass(Path path, String javaFile, LinkedHashMap<Integer, Entry> entries,
                            java.util.Set<String> executable) throws IOException {
        var bytecode = new ClassReader(Files.readAllBytes(path));
        var type = new ClassNode();
        bytecode.accept(type, 0);
        var mapped = new java.util.TreeMap<Integer, Entry>();
        boolean changed = false;
        for (var method : type.methods) {
            for (var instruction : method.instructions.toArray()) {
                if (!(instruction instanceof LineNumberNode number)) continue;
                var entry = entries.get(number.line);
                if (entry == null) continue;
                var first = number.getNext();
                while (first != null && first.getOpcode() < 0) first = first.getNext();
                if (first == null) continue;
                mapped.put(number.line, entry);
                String id = entry.source().id();
                executable.add("L " + id);
                if (entry.branch()) executable.add("B " + id);
                if (first instanceof LdcInsnNode constant
                        && first.getNext() instanceof MethodInsnNode call && call.owner.equals(COVERAGE)
                        && call.name.equals("line")) {
                    if (coverage) {
                        if (!id.equals(constant.cst)) { constant.cst = id; changed = true; }
                    } else {
                        method.instructions.remove(call);
                        method.instructions.remove(first);
                        changed = true;
                    }
                } else if (coverage) {
                    var probe = new InsnList();
                    probe.add(new LdcInsnNode(id));
                    probe.add(new MethodInsnNode(Opcodes.INVOKESTATIC, COVERAGE, "line", "(Ljava/lang/String;)V", false));
                    method.instructions.insertBefore(first, probe);
                    changed = true;
                }
            }
        }
        if (mapped.isEmpty()) return;
        String smap = smap(javaFile, new ArrayList<>(mapped.values()));
        if (changed || !smap.equals(type.sourceDebug)) {
            type.sourceDebug = smap;
            var writer = new ClassWriter(bytecode, ClassWriter.COMPUTE_MAXS);
            type.accept(writer);
            Files.write(path, writer.toByteArray());
        }
    }

    static String smap(String javaFile, List<Entry> entries) {
        var map = new StringBuilder("SMAP\n").append(javaFile).append("\nJava\n*S SPP\n*F\n");
        var files = new LinkedHashMap<String, Integer>();
        for (var entry : entries) files.computeIfAbsent(entry.source().file(), file -> files.size() + 1);
        for (var file : files.entrySet()) {
            String path = file.getKey();
            map.append("+ ").append(file.getValue()).append(' ').append(path.substring(path.lastIndexOf('/') + 1))
                    .append('\n').append(path).append('\n');
        }
        map.append("*L\n");
        for (var entry : entries) map.append(entry.source().line()).append('#').append(files.get(entry.source().file()))
                .append(':').append(entry.javaLine()).append('\n');
        return map.append("*E\n").toString();
    }
}
