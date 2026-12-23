package com.servpp.generator.openapi;

import com.servpp.generator.GeneratorUtil;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** A verified prefab becomes the typed {@code <Domain>Prefabs} class only; no {@code prefabs/*.prefab} resource is written. */
public class PrefabOutputGenerationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @BeforeClass public static void amountReadsAreWarnings() { System.setProperty("spp.rule.QUANTUM_AMOUNT_READS_POSITION", "warning"); }
    @AfterClass public static void amountReadsAreErrorsAgain() { System.clearProperty("spp.rule.QUANTUM_AMOUNT_READS_POSITION"); }

    @Test public void aPrefabIsGeneratedAsAClassAndNotAsAPrefabResource() throws Exception {
        var source = temporary.newFolder("source").toPath();
        Files.writeString(source.resolve("wallets.spp"), """
                domain wallets;
                Entity Wallet { String account; quantum decimal(15,2) funds; }
                Role DebitWallet short debit;
                Role CreditWallet short credit;
                take Wallet as DebitWallet;
                take Wallet as CreditWallet;
                prefab decimal(18,2) feeOf(decimal amount, decimal rate) { return (amount * rate).roundHalfUp(2); }
                quantum update pay(DebitWallet, CreditWallet) { debit.funds -> credit.funds : feeOf(debit.funds, 0.01); }
                """);
        Files.writeString(source.resolve("wallets.app"), """
                domain wallets;
                tables entities { table WALLETS(Wallet) { primarykey(Wallet.account); } }
                quantumStore values { attribute Wallet.funds; }
                scope { local { quantum resource(movement, Wallet.funds) pay; } }
                phy {
                    repository records {
                        adapter jdbcObjectRepository;
                        config default = true;
                        config datasourceUrl = "jdbc:h2:mem:prefab_output";
                        config driverClassName = "org.h2.Driver";
                    }
                    backend database {
                        adapter localJdbc;
                        quantum movement;
                        config datasourceUrl = "jdbc:h2:mem:prefab_output";
                        config driverClassName = "org.h2.Driver";
                    }
                    quantumStore values {
                        adapter jdbcQuantum;
                        config datasourceUrl = "jdbc:h2:mem:prefab_output";
                        config driverClassName = "org.h2.Driver";
                        config journalTable = "prefab_output_journal";
                        config valueTable = "prefab_output_value";
                        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                    }
                }
                """);
        var root = temporary.newFolder("output").toPath();
        var java = root.resolve("java");
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), java.toFile(), "generated");
        List<Path> prefabs;
        try (Stream<Path> files = Files.walk(root)) {
            prefabs = files.filter(path -> path.getFileName().toString().endsWith(".prefab")
                    || (Files.isDirectory(path) && path.getFileName().toString().equals("prefabs"))).toList();
        }
        assertEquals(List.of(), prefabs);
        Path prefabsClass;
        try (Stream<Path> files = Files.walk(java)) {
            prefabsClass = files.filter(path -> path.getFileName().toString().equals("WalletsPrefabs.java")).findFirst().orElse(null);
        }
        assertNotNull("<Domain>Prefabs is still generated", prefabsClass);
        assertTrue(Files.readString(prefabsClass).contains("feeOf("));
    }
}
