package com.servpp.sdk.basic;

import com.servpp.sdk.CompilationException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.*;

/** The neutral {@link TargetEmitExtension} seam: Community refuses a distributed environment, an extension claims it. */
public class SpringEnterpriseSeamTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    /** Registered in test resources. It claims only the environment {@code enterpriseprobe}, so other tests see none. */
    public static final class ProbeExtension implements TargetEmitExtension {
        @Override public String name() { return "test-enterprise"; }
        @Override public boolean claims(String target, String environment, List<String> settings) {
            return (target.equals("spring-mybatis") || target.equals("ts-nest")) && environment.equals("enterpriseprobe");
        }
        @Override public void emit(Context context) throws Exception {
            var tables = context.manifest().tables();
            var quantum = tables.stream().flatMap(table -> table.quantumColumns().stream()
                    .map(column -> table.name() + "." + column.column() + "=" + column.attribute())).sorted().toList();
            Files.writeString(context.output().resolve("ENTERPRISE.txt"), String.join("\n",
                    context.manifest().enterpriseSettings().toString(), context.manifest().applications().toString(),
                    quantum.toString(), Boolean.toString(tables.stream().allMatch(table -> table.ddl().contains(table.name())))));
        }
    }

    /** Petstore with its {@code testing} environment: three applications, separate shop and ledger databases. */
    private Path petstore(String environment) throws Exception {
        Path demo = Path.of("../../examples/demos/petstore/src/main").toAbsolutePath().normalize();
        Path main = temporary.newFolder("main").toPath();
        try (var files = Files.walk(demo)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path target = main.resolve(demo.relativize(file).toString());
                Files.createDirectories(target.getParent());
                String name = file.getFileName().toString();
                if (name.endsWith(".app") || name.endsWith(".phy"))
                    Files.writeString(target, Files.readString(file).replace("environment testing", "environment " + environment));
                else Files.copy(file, target);
            }
        }
        return main.resolve("spp");
    }

    @Test public void communityRefusesDistributedEnvironmentWithEnterpriseCode() throws Exception {
        Path source = petstore("testing");
        Path output = temporary.getRoot().toPath().resolve("community");
        var failure = assertThrows(CompilationException.class, () -> Main.run(new String[]{"build", "--target",
                "spring-mybatis", "--environment", "testing", "--source", source.toString(), "--out", output.toString()}));
        assertEquals("SPRING_TARGET_ENTERPRISE_REQUIRED", failure.code());
        assertTrue(failure.getMessage(), failure.getMessage().contains("JDBC datasources"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("deploys 3 applications"));
        assertFalse(Files.exists(output));
    }

    @Test public void claimingExtensionRunsAfterCommunityLowering() throws Exception {
        Path source = petstore("enterpriseprobe");
        Path output = temporary.getRoot().toPath().resolve("enterprise");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--environment", "enterpriseprobe",
                "--source", source.toString(), "--out", output.toString()});
        var lines = Files.readAllLines(output.resolve("ENTERPRISE.txt"));
        assertTrue(lines.get(0), lines.get(0).contains("deploys 3 applications"));
        assertTrue(lines.get(1), lines.get(1).contains("customerService=[customer]"));
        assertTrue(lines.get(2), lines.get(2).contains("=Buyer.wallet"));
        assertEquals("true", lines.get(3));
        assertTrue(Files.exists(output.resolve("pom.xml")));
    }

    @Test public void tsNestCommunityRefusesDistributedEnvironmentWithEnterpriseCode() throws Exception {
        Path source = petstore("testing");
        Path output = temporary.getRoot().toPath().resolve("ts-community");
        var failure = assertThrows(CompilationException.class, () -> Main.run(new String[]{"build", "--target",
                "ts-nest", "--environment", "testing", "--source", source.toString(), "--out", output.toString()}));
        assertEquals("TS_TARGET_ENTERPRISE_REQUIRED", failure.code());
        assertTrue(failure.getMessage(), failure.getMessage().contains("JDBC datasources"));
        assertFalse(Files.exists(output));
    }

    /** The small TS local-application fixture, moved to AT with the second domain in its own database. */
    private Path tsTwoDatabases() throws Exception {
        Path fixture = Path.of("src/test/resources/ts-local-application/source").toAbsolutePath();
        Path source = temporary.newFolder("ts-two").toPath();
        try (var files = Files.walk(fixture)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String text = Files.readString(file);
                String name = file.getFileName().toString();
                if (name.endsWith(".app")) text = text.replace("environment develop", "environment enterpriseprobe")
                        .replace("mode: LOCAL", "mode: AT");
                if (name.equals("stock.phy")) text = text.replace("local_test", "stock_test");
                Files.writeString(source.resolve(name), text);
            }
        }
        return source;
    }

    @Test public void tsNestClaimingExtensionRunsAfterCommunityLowering() throws Exception {
        Path source = tsTwoDatabases();
        Path output = temporary.getRoot().toPath().resolve("ts-enterprise");
        Main.run(new String[]{"build", "--target", "ts-nest", "--environment", "enterpriseprobe",
                "--source", source.toString(), "--out", output.toString()});
        var lines = Files.readAllLines(output.resolve("ENTERPRISE.txt"));
        assertTrue(lines.get(0), lines.get(0).contains("2 JDBC datasources"));
        assertTrue(lines.get(0), lines.get(0).contains("transaction mode AT"));
        assertEquals("true", lines.get(3));
        assertTrue(Files.exists(output.resolve("package.json")));
        assertTrue(Files.exists(output.resolve("schema.sql")));
    }
}
