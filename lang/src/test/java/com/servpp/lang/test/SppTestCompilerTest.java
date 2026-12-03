package com.servpp.lang.test;

import org.junit.Test;
import static org.junit.Assert.*;

public class SppTestCompilerTest {
    @Test public void emitsIndependentJUnitMethodsAndSourceLocationsForCaseRows() {
        var suite = SppTestCompiler.compile("src/test/spp/fee.spptest", """
                domain banking;
                unit test "Fee in USD" for calculateFee {
                    cases (amount, want) {
                        (100.00, 5.00)
                        (20000, 20)
                    }
                    given account { balance = amount }
                    expect fee.amount == want
                }
                """);

        String java = suite.javaSource();
        assertTrue(suite.className().endsWith("Test"));
        assertTrue(java.contains("@Tag(\"unit\")"));
        assertTrue(java.contains("void test1_1()"));
        assertTrue(java.contains("void test1_2()"));
        assertTrue(java.contains("t.at(7).givenParticipant(\"account\", obj(\"balance\", new java.math.BigDecimal(\"100.00\")))"));
        assertTrue(java.contains("t.at(8).expectValue(\"fee\", null, \"amount\", \"==\", new java.math.BigDecimal(\"20\"))"));
    }

    @Test public void expandsFixturesAndLowersStoredAndReplyAssertions() {
        var suite = SppTestCompiler.compile("withdraw.spptest", """
                domain banking;
                fixture opening {
                    given Account A1 { balance = 500.00 }
                    fake teller.lookup returns { rows = [{ available = true }] }
                }
                test "withdraw" scenario withdraw {
                    use opening;
                    request { accountNo = "A1"; amount = 150.00 }
                    expect accepted;
                    expect Account A1.balance == 350;
                    expect reply.receipts[0].amount == 150;
                    expect transfer Account A1.balance -> Till T1.cash : 150
                    expect journal count 1
                }
                """);
        String java = suite.javaSource();
        assertTrue(java.contains("t.at(3).given(\"Account\", \"A1\""));
        assertTrue(java.contains("t.at(8).request(\"withdraw\""));
        assertTrue(java.contains("\"receipts.0.amount\""));
        assertTrue(java.contains("\"Account\", \"A1\", \"balance\", \"Till\", \"T1\", \"cash\""));
    }

    @Test public void localeStatementKeepsLocaleAvailableAsAName() {
        var suite = SppTestCompiler.compile("receipt.spptest", """
                domain locale;
                fixture locale { locale "zh-CN"; }
                test "localized receipt" scenario show {
                    use locale;
                    request {};
                    expect reply.text == "完成";
                }
                """);
        assertTrue(suite.javaSource().contains("t.at(2).locale(\"zh-CN\")"));
        assertTrue(suite.javaSource().contains("expectValue(\"reply\", null, \"text\""));
    }

    @Test public void reportsMalformedCaseAndScenarioSetupAtOriginalLines() {
        var width = assertThrows(IllegalArgumentException.class, () -> SppTestCompiler.compile("bad.spptest", """
                domain banking;
                unit test "fee" for calculateFee {
                    cases (amount, want) { (100) }
                    expect accepted;
                }
                """));
        assertTrue(width.getMessage(), width.getMessage().startsWith("bad.spptest:3:"));
        var setup = assertThrows(IllegalArgumentException.class, () -> SppTestCompiler.compile("bad.spptest", """
                domain banking;
                test "withdraw" scenario withdraw {
                    expect accepted;
                }
                """));
        assertTrue(setup.getMessage(), setup.getMessage().startsWith("bad.spptest:3:"));
    }
}
