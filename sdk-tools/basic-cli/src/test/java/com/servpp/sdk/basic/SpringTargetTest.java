package com.servpp.sdk.basic;

import com.servpp.sdk.CompilationException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

import static org.junit.Assert.*;

public class SpringTargetTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void emitsStandaloneServiceMapperAndTranslatedSuite() throws Exception {
        Path source = temporary.newFolder("source").toPath();
        for (String name : List.of("transfercase.spp", "transfercase.app", "transfercase.phy", "transfer.spptest")) {
            try (var input = getClass().getResourceAsStream("/spring-mybatis/transfer/" + name)) {
                Files.copy(Objects.requireNonNull(input, name), source.resolve(name));
            }
        }
        Path output = temporary.getRoot().toPath().resolve("emitted");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--out", output.toString(), "--package", "example.client", "--group-id", "example.group"});
        String pom = Files.readString(output.resolve("pom.xml"));
        assertTrue(pom.contains("<groupId>example.group</groupId>"));
        assertTrue(pom.contains("<java.version>21</java.version>"));
        assertFalse(pom.contains("appframe"));
        String service = Files.readString(output.resolve("src/main/java/example/client/transfercase/TransfercaseService.java"));
        assertTrue(service.contains("@Transactional\n    public SubmitPaymentRequest submitPayment"));
        assertTrue(service.indexOf(".debitBalance(") < service.indexOf(".creditBalance("));
        String xml = Files.readString(output.resolve("src/main/resources/mappers/DebitAccountMapper.xml"));
        assertTrue(xml.contains("WHERE \"ACCOUNTID\" = #{id}"));
        assertTrue(xml.contains("\"BALANCE\" - #{amount} >= #{minimum"));
        String tests = Files.readString(output.resolve("src/test/java/example/client/transfercase/Scenario1Test.java"));
        assertTrue(tests.contains("Destination ceiling rolls the debit back"));
        assertTrue(tests.contains("SELECT \\\"BALANCE\\\" FROM \\\"SOURCE_ACCOUNTS\\\""));
    }

    @Test public void rejectsParallelScenariosWithoutPublishingOutput() throws Exception {
        Path source = temporary.newFolder("source").toPath();
        Files.writeString(source.resolve("example.spp"), """
                domain example;
                Role Input { int amount; }
                atomic calculate setAmount(Input) { Input.amount = 1; }
                Scenario parallel settle(Input) { setAmount; }
                """);
        Path output = temporary.getRoot().toPath().resolve("emitted");
        var failure = assertThrows(CompilationException.class, () -> Main.run(new String[]{
                "build", "--target", "spring-mybatis", "--source", source.toString(), "--out", output.toString()}));
        assertEquals("SPRING_TARGET_UNSUPPORTED", failure.code());
        assertTrue(failure.getMessage().contains("scenario execution mode on settle"));
        assertFalse(Files.exists(output));
    }
}
