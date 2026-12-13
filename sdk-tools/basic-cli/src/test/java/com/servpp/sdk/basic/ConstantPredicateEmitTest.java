package com.servpp.sdk.basic;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** A named constant in a compound AND predicate of an APP repository query is bound as a parameter on TS and Spring. */
public class ConstantPredicateEmitTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path source() throws Exception {
        Path source = temporary.newFolder("src").toPath();
        Files.writeString(source.resolve("pay.spp"), """
                domain pay;
                const boolean NOT_RETURNED = false;
                const String KIND = "CARD";
                Contract Payment short payment { String accountId; boolean returned; String kind; String detail; }
                Role Owner { String accountId; }
                atomic query paymentsOf(Owner owner, Payment[] records);
                Scenario addPayment(Payment) { transaction { insertPayment; } }
                readonly Scenario listPayments(Owner, Payment[]) { paymentsOf; }
                """);
        Files.writeString(source.resolve("pay.app"), """
                domain pay;
                application payApp {
                    environment develop {
                        deploy pay;
                        transactions { mode: LOCAL; resource: localDatabase; }
                    }
                }
                tables contracts { table PAYMENTS(Payment) { primarykey(Payment.accountId, Payment.returned, Payment.kind, Payment.detail); } }
                scope { local {
                    repository records where (accountId == owner.accountId and returned == NOT_RETURNED and kind == KIND) using records paymentsOf;
                } }
                web { expose addPayment; expose listPayments; }
                """);
        Files.writeString(source.resolve("pay.phy"), """
                domain pay;
                phy {
                    repository records {
                        adapter jdbcObjectRepository;
                        config default = true;
                        config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:const_predicate;DB_CLOSE_DELAY=-1";
                        config driverClassName = "org.h2.Driver";
                        config table = "records";
                    }
                    backend localRecords {
                        adapter localJdbc;
                        at localDatabase;
                        repository records;
                        config datasourceUrl = "jdbc:h2:mem:const_predicate;DB_CLOSE_DELAY=-1";
                        config driverClassName = "org.h2.Driver";
                    }
                }
                """);
        return source;
    }

    @Test public void springBindsConstantsAsMapperParameters() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source().toString(),
                "--out", out.toString(), "--package", "example.client"});
        String mapper = Files.readString(out.resolve("src/main/resources/mappers/PaymentMapper.xml"));
        assertTrue(mapper, mapper.contains("#{value1"));
        assertTrue(mapper, mapper.contains("#{value2"));
        assertFalse(mapper, mapper.contains("CARD"));
        assertFalse(mapper, mapper.toLowerCase().contains("= false"));
    }

    @Test public void tsBindsConstantsAsQueryParameters() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source().toString(),
                "--out", out.toString(), "--package", "example.client"});
        String queries = Files.readString(out.resolve("src/queries.ts"));
        assertTrue(queries, queries.contains("= false;"));
        assertTrue(queries, queries.contains("= \"CARD\";"));
        assertTrue(queries, queries.contains(", '=', $key1)"));
    }
}
