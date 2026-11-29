package com.servpp.generator.openapi;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * The OPEX golden scenarios from the S++ side against the in-memory order port. The PHY of the trading domain selects the
 * port ({@code config orderPort = "memory"}); the transcript must equal the golden text that every other engine behind
 * the same S++ and APP sources, for example QService OQE, reproduces.
 */
public class OpexGoldenRuntimeTest {
    private static final String JDBC = "jdbc:h2:mem:opex_golden_runtime;DB_CLOSE_DELAY=-1";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void theGoldenScenariosMatchTheTranscriptOnTheInMemoryPort() throws Exception {
        var root = temporary.newFolder().toPath();
        var source = Files.createDirectory(root.resolve("source"));
        for (String file : new String[]{"opex.spp", "opex.app", "opex.phy"}) {
            try (InputStream stream = OpexGoldenRuntimeTest.class.getResourceAsStream("/opex-trading/" + file)) {
                Files.writeString(source.resolve(file), new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("${JDBC}", JDBC));
            }
        }
        GeneratedDatabaseFixture.run(root, source, "opex", Fixture.class, "golden");
    }

    public static class Fixture {
        public static void main(String[] args) throws Exception {
            var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", JDBC, null, null);
            var mapper = new ObjectMapper().findAndRegisterModules();
            var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(dataSource, mapper, ignored -> null);
            GeneratedApplicationDeployment.install(runtime, "opexApp");
            // The PHY chose the port: nothing is installed by hand.
            var port = (InMemoryQuantumOrderPort) QuantumOrderPorts.require("tradingUnits");
            var transcript = OpexGoldenDriver.run(runtime, mapper, new OpexGoldenDriver.Engine() {
                @Override public void open(String key, String owner, String asset, BigDecimal balance) { port.open(key, owner, asset, balance); }
                @Override public BigDecimal balance(String key) { return port.balance(key); }
                @Override public BigDecimal fees(String asset) { return port.fees(asset); }
                @Override public BigDecimal total(String asset) { return port.total(asset); }
            });
            String actual = String.join("\n", transcript) + "\n";
            Path out = Path.of("target/opex-golden-inmemory.txt");
            Files.createDirectories(out.getParent());
            Files.writeString(out, actual);
            String expected;
            try (InputStream stream = OpexGoldenDriver.class.getResourceAsStream("/opex-golden/transcript.txt")) {
                if (stream == null) throw new AssertionError("golden transcript missing; actual written to " + out.toAbsolutePath());
                expected = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
            if (!expected.equals(actual)) throw new AssertionError("transcript differs from the golden text; actual at " + out.toAbsolutePath());
        }
    }
}
