package com.servpp.sdk.basic;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** A generated model with Date fields has no Spring import and reads and writes ISO-8601 dates as JSON without Spring on the class path. */
public class GeneratedModelDateJsonTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void dateFieldsAreSpringFreeAndRoundTripAsIsoJson() throws Exception {
        var input = temporary.newFolder().toPath();
        Files.writeString(input.resolve("sample.spp"), """
                domain sample;
                Role Loan short loan { Date start; Date maturity; String name; }
                atomic calculate touch(Loan) { Date d = loan.start + 1 day; loan.maturity = d; }
                """);
        var output = temporary.getRoot().toPath().resolve("out");
        Main.run(new String[]{"generate", "--source", input.toString(), "--output", output.toString()});
        Path model;
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            model = files.filter(p -> p.getFileName().toString().equals("Loan.java")).findFirst().orElseThrow();
        }
        String source = Files.readString(model);
        assertFalse(source, source.contains("springframework") || source.contains("DateTimeFormat"));
        assertTrue(source, source.contains("JsonFormat"));
        // every Spring jar removed from the class path: compile and run the model alone
        String classpath = Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator))
                .filter(entry -> !Path.of(entry).getFileName().toString().toLowerCase(Locale.ROOT).contains("spring"))
                .collect(Collectors.joining(File.pathSeparator));
        Path classes = temporary.newFolder().toPath();
        var out = new java.io.ByteArrayOutputStream();
        int compiled = ToolProvider.getSystemJavaCompiler().run(null, out, out, "-classpath", classpath, "-d", classes.toString(), model.toString());
        assertEquals(source + "\n" + out, 0, compiled);
        List<URL> urls = new ArrayList<>(List.of(classes.toUri().toURL()));
        for (String entry : classpath.split(File.pathSeparator)) urls.add(new File(entry).toURI().toURL());
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(new URL[0]), ClassLoader.getPlatformClassLoader())) {
            assertNull("Spring must not be reachable", loader.getResource("org/springframework/format/annotation/DateTimeFormat.class"));
            Class<?> type;
            try (var classFiles = Files.walk(classes)) {
                String name = classes.relativize(classFiles.filter(p -> p.getFileName().toString().equals("Loan.class")).findFirst().orElseThrow())
                        .toString().replace(File.separatorChar, '.');
                type = loader.loadClass(name.substring(0, name.length() - ".class".length()));
            }
            Class<?> mapperType = loader.loadClass("com.fasterxml.jackson.databind.ObjectMapper");
            Object mapper = mapperType.getConstructor().newInstance();
            // a plain mapper with only the JavaTimeModule: dates must still be strings, not timestamp arrays
            mapperType.getMethod("registerModule", loader.loadClass("com.fasterxml.jackson.databind.Module"))
                    .invoke(mapper, loader.loadClass("com.fasterxml.jackson.datatype.jsr310.JavaTimeModule").getConstructor().newInstance());
            Object read = mapperType.getMethod("readValue", String.class, Class.class)
                    .invoke(mapper, "{\"start\":\"2026-12-07\",\"maturity\":\"2027-02-28\",\"name\":\"n\"}", type);
            assertEquals(java.time.LocalDate.of(2026, 12, 7), type.getMethod("getStart").invoke(read));
            assertEquals(java.time.LocalDate.of(2027, 2, 28), type.getMethod("getMaturity").invoke(read));
            String json = (String) mapperType.getMethod("writeValueAsString", Object.class).invoke(mapper, read);
            assertTrue(json, json.contains("\"start\":\"2026-12-07\"") && json.contains("\"maturity\":\"2027-02-28\""));
        }
    }
}
