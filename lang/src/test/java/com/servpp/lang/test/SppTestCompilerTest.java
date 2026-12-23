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

    @Test public void givenArrayCompilesToListOfObjects() {
        var suite = SppTestCompiler.compile("bands.spptest", """
                domain banking;
                unit test "Band lookup" for checkBands {
                    cases (rate) { (1.35) }
                    given agreementBands [ { code = "A"; rate = rate }, { code = "B"; rate = 1.50 } ];
                    given accrual { startDate = "2026-01-01" };
                    expect accepted;
                }
                """);
        String java = suite.javaSource();
        assertTrue(java, java.contains("t.at(4).givenParticipant(\"agreementBands\", list(obj(\"code\", \"A\", \"rate\", "
                + "new java.math.BigDecimal(\"1.35\")), obj(\"code\", \"B\", \"rate\", new java.math.BigDecimal(\"1.50\"))))"));
        assertTrue(java, java.contains("givenParticipant(\"accrual\", obj("));
    }

    @Test public void givenEmptyArrayAndTrailingCommaCompile() {
        var suite = SppTestCompiler.compile("bands.spptest", """
                domain banking;
                unit test "Empty" for checkBands {
                    given agreementBands [];
                    given otherBands [ { code = "A" }, ];
                    expect accepted;
                }
                """);
        String java = suite.javaSource();
        assertTrue(java, java.contains("givenParticipant(\"agreementBands\", list())"));
        assertTrue(java, java.contains("givenParticipant(\"otherBands\", list(obj(\"code\", \"A\")))"));
    }

    @Test public void givenArrayWithKeyIsRejected() {
        var failure = assertThrows(IllegalArgumentException.class, () -> SppTestCompiler.compile("bad.spptest", """
                domain banking;
                unit test "Keyed" for checkBands {
                    given agreementBands "K" [ { code = "A" } ];
                    expect accepted;
                }
                """));
        assertTrue(failure.getMessage(), failure.getMessage().startsWith("bad.spptest:3:"));
    }

    @Test public void functionalGivenArrayIsRejected() {
        var failure = assertThrows(IllegalArgumentException.class, () -> SppTestCompiler.compile("bad.spptest", """
                domain banking;
                test "Functional" scenario withdraw {
                    given Account "A1" [ { balance = 1 } ];
                    request { }
                    expect accepted;
                }
                """));
        assertTrue(failure.getMessage(), failure.getMessage().startsWith("bad.spptest:3:"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("Functional given takes one object per key"));
    }

    @Test public void givenArrayHoldsOnlyObjects() {
        var failure = assertThrows(IllegalArgumentException.class, () -> SppTestCompiler.compile("bad.spptest", """
                domain banking;
                unit test "Scalars" for checkBands {
                    given agreementBands [ 1, 2 ];
                    expect accepted;
                }
                """));
        assertTrue(failure.getMessage(), failure.getMessage().startsWith("bad.spptest:3:"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("holds objects"));
    }

    @Test public void repeatedGivenOfAnArrayIsRejectedAndNotMerged() {
        var failure = assertThrows(IllegalArgumentException.class, () -> SppTestCompiler.compile("bad.spptest", """
                domain banking;
                unit test "Twice" for checkBands {
                    given agreementBands [ { code = "A" } ];
                    given agreementBands [ { code = "B" } ];
                    expect accepted;
                }
                """));
        assertTrue(failure.getMessage(), failure.getMessage().startsWith("bad.spptest:4:"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("repeated given agreementBands"));
        // An object given of the same name still merges field by field, as before.
        SppTestCompiler.compile("ok.spptest", """
                domain banking;
                unit test "Merged" for checkBands {
                    given accrual { a = 1 };
                    given accrual { b = 2 };
                    expect accepted;
                }
                """);
    }
}
