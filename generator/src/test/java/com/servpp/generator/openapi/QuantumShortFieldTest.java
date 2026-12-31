package com.servpp.generator.openapi;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * A quantum field of a narrow physical type (an {@code int} bound {@code as short}) is generated and compiled on the
 * native target like a wider one: the generated setter takes the type the model class declares.
 */
public class QuantumShortFieldTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void shortQuantumFieldCompiles() throws Exception {
        Path root = temporary.getRoot().toPath();
        Path source = Files.createDirectory(root.resolve("source"));
        Files.writeString(source.resolve("small.spp"), """
                domain small;
                Entity Account { String id; quantum int free; quantum int used; }
                Contract Input { String id; int amount; }
                quantum update move(Account, Input) { account.free -> account.used : input.amount; }
                Scenario moving(Account, Input) { transaction { move bounds { account.free: [0, null]; }; } }
                """);
        Files.writeString(source.resolve("small.app"), """
                domain small;
                application smallApp { deploy small; }
                tables entities { table ACCOUNT(Account) { primarykey(Account.id); } }
                quantumStore localValues { attribute Account.free; attribute Account.used; }
                """);
        Files.writeString(source.resolve("small.phy"), """
                domain small;
                phy {
                    numeric Account.free as short;
                    numeric Account.used as short;
                    quantumStore localValues {
                        adapter jdbcQuantum;
                        config datasourceUrl = "jdbc:h2:mem:small;DB_CLOSE_DELAY=-1";
                        config driverClassName = "org.h2.Driver";
                        config journalTable = "small_journal";
                        config valueTable = "small_values";
                        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                    }
                }
                """);
        GeneratedDatabaseFixture.run(root, source, "small", Fixture.class, "");
    }

    /** The child only has to start: the generated code must compile. */
    public static class Fixture {
        public static void main(String[] args) {
            System.out.println("DONE");
        }
    }
}
