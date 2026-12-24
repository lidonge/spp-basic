package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeNotNull;

public class TsCaseNumberCompareEmitTest {
    private static final String NUMERIC_CASE = "Numeric case values compare with a stored decimal";
    private static final String TEXT_CASE = "Text case values compare with stored text";

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void numericCaseValuesAreDecimalsOnlyInComparisons() throws Exception {
        Path output = build();
        String suite = Files.readString(output.resolve("test/suite-numbers-1-numbers-spptest.test.ts"));
        assertTrue(suite, suite.contains("repository.findReading, \"value\"), \"==\", decimal(\"1\"))"));
        assertTrue(suite, suite.contains("repository.findReading, \"value\"), \"==\", decimal(\"2.5\"))"));
        assertTrue(suite, suite.contains("repository.findReading, \"label\"), \"==\", \"ready\")"));
        assertTrue(suite, suite.contains("\\\"code\\\":\\\"sample\\\",\\\"value\\\":2.5,"));
    }

    @Test public void numericCaseRowsPassOnPostgres() throws Exception {
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        assumeNotNull(url);
        // Removing the case-number wrapper in TsTestEmitter.value makes 10 > 2.5
        // a lexical comparison and fails the second numeric row in Vitest.
        var results = UnitTechKeyTsTest.run(build(), url);
        assertEquals(results.toString(), Map.of(
                NUMERIC_CASE + " [1]", new UnitTechKeyTsTest.Outcome("passed", ""),
                NUMERIC_CASE + " [2]", new UnitTechKeyTsTest.Outcome("passed", ""),
                TEXT_CASE + " [1]", new UnitTechKeyTsTest.Outcome("passed", "")), results);
    }

    private Path build() throws Exception {
        Path source = temporary.newFolder("source").toPath();
        Files.writeString(source.resolve("numbers.spp"), """
                domain numbers;
                Entity Reading { String code; decimal(12,2) value; decimal(12,2) upper; String label; }
                Contract SampleRequest { String trace; }
                Scenario recordSample(Reading, SampleRequest) { transaction { insertReading; } }
                """);
        Files.writeString(source.resolve("numbers.app"), """
                domain numbers;
                application numbersApp {
                    environment testing { deploy numbers; transactions { mode: LOCAL; resource: numbersDb; } }
                }
                transactions { default at resource numbersDb; }
                tables entities { table READING(Reading) { primarykey(Reading.code); } }
                scope { local { findReading; } }
                """);
        Files.writeString(source.resolve("numbers.phy"), """
                domain numbers;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:numbercases;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver"; config table = "records"; }
                    backend numbersDb { adapter localJdbc; at numbersDb; repository records;
                        config datasourceUrl = "jdbc:h2:mem:numbercases;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver"; }
                } }
                """);
        Files.writeString(source.resolve("numbers.spptest"), """
                domain numbers;
                application numbersApp;

                unit test "Numeric case values compare with a stored decimal" for insertReading {
                    cases (n) { (1) (2.5) }
                    given reading { code = "sample"; value = n; upper = 10; label = "ready" };
                    expect accepted;
                    expect Reading "sample".value == n;
                    expect Reading "sample".upper > n;
                }

                unit test "Text case values compare with stored text" for insertReading {
                    cases (word) { ("ready") }
                    given reading { code = "sample"; value = 1; upper = 10; label = word };
                    expect accepted;
                    expect Reading "sample".label == word;
                }
                """);
        Path output = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        return output;
    }
}
