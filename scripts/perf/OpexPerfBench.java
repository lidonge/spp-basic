package com.servpp.generator.openapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.generator.GeneratorUtil;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.quantum.order.InMemoryQuantumOrderPort;
import com.servpp.service.quantum.order.QuantumOrderPorts;
import com.servpp.service.quantum.order.golden.OpexGoldenDriver;
import com.servpp.service.runtime.GeneratedApplicationDeployment;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.tools.ToolProvider;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * Warmed-loop throughput of the generated OPEX placeLimitOrder scenario on the in-memory order port. Runs only with
 * -Dopex.bench=true (the loop sizes and the profiler travel to the generated-application JVM as environment variables).
 */
public class OpexPerfBench {
    private static final String JDBC = "jdbc:h2:mem:opex_perf;DB_CLOSE_DELAY=-1";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void placeLimitOrderLoop() throws Exception {
        Assume.assumeTrue(Boolean.getBoolean("opex.bench"));
        var root = temporary.newFolder().toPath();
        var source = Files.createDirectory(root.resolve("source"));
        for (String file : new String[]{"opex.spp", "opex.app", "opex.phy"}) {
            try (InputStream stream = OpexPerfBench.class.getResourceAsStream("/opex-trading/" + file)) {
                Files.writeString(source.resolve(file), new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("${JDBC}", JDBC));
            }
        }
        Path yaml = root.resolve("yaml"), services = root.resolve("java"), classes = Files.createDirectory(root.resolve("classes"));
        GeneratorUtil.execute(source.toFile(), yaml.toFile(), services.toFile(), "generated");
        Path client = root.resolve("client");
        var config = new org.openapitools.codegen.config.CodegenConfigurator().setGeneratorName("spring")
                .setInputSpec(yaml.resolve("opex.spp.yaml").toString()).setOutputDir(client.toString())
                .setModelPackage("generated.opex.model").setTemplateDir(yaml.resolve("JavaSpring").toString())
                .setValidateSpec(false).addAdditionalProperty("useSpringBoot3", true)
                .addAdditionalProperty("useBeanValidation", false).addAdditionalProperty("annotationLibrary", "none")
                .addAdditionalProperty("documentationProvider", "none").addAdditionalProperty("openApiNullable", false)
                .setGlobalProperties(Map.of("models", "", "modelTests", "false", "modelDocs", "false"));
        new org.openapitools.codegen.DefaultGenerator().opts(config.toClientOptInput()).generate();
        String classpath = System.getProperty("java.class.path");
        var args = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString()));
        for (Path generated : List.of(services, client.resolve("src/main/java")))
            try (var files = Files.walk(generated)) { files.filter(p -> p.toString().endsWith(".java")).forEach(p -> args.add(p.toString())); }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new)));
        Path log = root.resolve("runtime.log");
        var pb = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(), "-cp",
                classpath + java.io.File.pathSeparator + classes + java.io.File.pathSeparator + root.resolve("resources"),
                Fixture.class.getName()).redirectErrorStream(true).redirectOutput(log.toFile());
        var process = pb.start();
        boolean done = process.waitFor(600, java.util.concurrent.TimeUnit.SECONDS);
        System.out.println(Files.readString(log).lines().filter(l -> l.startsWith("BENCH") || l.startsWith("PROFILE")).reduce("", (a, b) -> a + b + "\n"));
        if (!done) { process.destroyForcibly(); fail("timeout"); }
        assertEquals(Files.readString(log), 0, process.exitValue());
    }

    public static class Fixture {
        public static void main(String[] args) throws Exception {
            var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", JDBC, null, null);
            var mapper = new ObjectMapper().findAndRegisterModules();
            var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(dataSource, mapper, ignored -> null);
            GeneratedApplicationDeployment.install(runtime, "opexApp");
            var port = (InMemoryQuantumOrderPort) QuantumOrderPorts.require("tradingUnits");
            int warm = Integer.parseInt(System.getenv().getOrDefault("OPEX_WARM", "300")), n = Integer.parseInt(System.getenv().getOrDefault("OPEX_N", "1000"));
            boolean profile = "1".equals(System.getenv("OPEX_PROFILE"));
            OpexGoldenDriver.bench(runtime, mapper, new OpexGoldenDriver.Engine() {
                @Override public void open(String key, String owner, String asset, BigDecimal balance) { port.open(key, owner, asset, balance); }
                @Override public BigDecimal balance(String key) { return port.balance(key); }
                @Override public BigDecimal fees(String asset) { return port.fees(asset); }
                @Override public BigDecimal total(String asset) { return port.total(asset); }
            }, warm, n, profile);
        }
    }
}
