package example.technical;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.GeneratedApplicationDeployment;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;
import example.generated.ledger.model.*;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * A key part that APP declares blankable ({@code blank X.f { ...; key; }}) is a valid key value for reads and
 * writes. An undeclared part keeps a blank as a missing key.
 */
public class BlankableKeyPartTest {
    private static final String PROPERTY = "spp.basic-ledger.datasource-url";
    private DriverManagerJdbcDataSource source;
    private LocalGeneratedServiceRuntime runtime;
    private String previous;

    @Before public void install() throws Exception {
        String url = "jdbc:h2:mem:blankable_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        source = new DriverManagerJdbcDataSource("org.h2.Driver", url, null, null);
        runtime = LocalGeneratedServiceRuntime.jsonSnapshots(source, new ObjectMapper().findAndRegisterModules(), ignored -> null);
        previous = System.setProperty(PROPERTY, url);
        DefaultServiceContainer.getInstance().clear();
        GeneratedApplicationDeployment.install(runtime, "basicLedger");
        sql("INSERT INTO QUOTES(quoteType, currency, rate) VALUES ('', '01', 1.5), ('02', '01', 2.5)",
            "INSERT INTO FEES(tier, amount) VALUES ('', 1.5), ('02', 2.5)",
            "INSERT INTO LEVIES(tier, region, factor) VALUES ('', '01', 1.5), ('02', '01', 2.5)",
            "INSERT INTO TICKETS(code, channel, amount) VALUES ('T1', '', 3.5), ('T2', 'WEB', 4.5)");
    }

    @After public void clean() {
        DefaultServiceContainer.getInstance().clear();
        if (previous == null) System.clearProperty(PROPERTY);
        else System.setProperty(PROPERTY, previous);
    }

    private void sql(String... statements) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            for (String text : statements) statement.executeUpdate(text);
        }
    }

    private List<String> rows(String query) throws SQLException {
        var found = new ArrayList<String>();
        try (var connection = source.getConnection(); var statement = connection.createStatement();
             var result = statement.executeQuery(query)) {
            while (result.next()) {
                var row = new StringBuilder();
                for (int column = 1; column <= result.getMetaData().getColumnCount(); column++)
                    row.append(column > 1 ? "|" : "").append(result.getString(column));
                found.add(row.toString());
            }
        }
        return found;
    }

    private BigDecimal quote(String type, String how) throws Exception {
        var question = new QuoteQuestion().quoteType(type).currency("01");
        return switch (how) {
            case "entity" -> { var r = new QuoteByEntityRequest().quoteQuestion(question).quote(new Quote()).quoteAnswer(new QuoteAnswer());
                runtime.executeGeneratedService("ledger.quoteByEntity", r); yield r.getQuoteAnswer().getRate(); }
            case "role" -> { var r = new QuoteByRoleRequest().quoteQuestion(question).slot(new QuoteSlot()).quoteAnswer(new QuoteAnswer());
                runtime.executeGeneratedService("ledger.quoteByRole", r); yield r.getQuoteAnswer().getRate(); }
            default -> { var r = new QuoteByMultiTakeRoleRequest().quoteQuestion(question).choice(new QuoteChoice()).quoteAnswer(new QuoteAnswer());
                runtime.executeGeneratedService("ledger.quoteByMultiTakeRole", r); yield r.getQuoteAnswer().getRate(); }
        };
    }

    private static void assertRate(String expected, BigDecimal actual) {
        if (expected == null) assertNull("no row is found", actual);
        else { assertNotNull("a row is found", actual); assertEquals(0, new BigDecimal(expected).compareTo(actual)); }
    }

    // ---- read: every blank spelling the policy reads finds the row stored under the canonical blank

    @Test public void entityReadsEveryBlankSpelling() throws Exception {
        for (String blank : new String[] {"", null, "  "}) assertRate("1.5", quote(blank, "entity"));
        assertRate("2.5", quote("02", "entity"));
        assertRate(null, quote("03", "entity"));
    }

    @Test public void roleReadsEveryBlankSpelling() throws Exception {
        for (String blank : new String[] {"", null, "  "}) assertRate("1.5", quote(blank, "role"));
        assertRate("2.5", quote("02", "role"));
    }

    @Test public void multiTakeRoleReadsEveryBlankSpelling() throws Exception {
        for (String blank : new String[] {"", null, "  "}) assertRate("1.5", quote(blank, "multi"));
        assertRate("2.5", quote("02", "multi"));
    }

    @Test public void boundBlankPartIsAKeyValue() throws Exception {
        for (String blank : new String[] {"", null, "  "}) {
            var r = new QuoteByBindingRequest().quoteQuestion(new QuoteQuestion().quoteType(blank).currency("01"))
                    .quote(new Quote()).quoteAnswer(new QuoteAnswer());
            runtime.executeGeneratedService("ledger.quoteByBinding", r);
            assertRate("1.5", r.getQuoteAnswer().getRate());
        }
    }

    @Test public void blankIndexFieldIsAKeyValueOfANonPrimaryLookup() throws Exception {
        for (String blank : new String[] {"", null, "  ", "WEB"}) {
            var r = new TicketByChannelRequest().ticketQuestion(new TicketQuestion().channel(blank)).ticket(new Ticket()).ticketAnswer(new TicketAnswer());
            runtime.executeGeneratedService("ledger.ticketByChannel", r);
            assertEquals(0, new BigDecimal("WEB".equals(blank) ? "4.5" : "3.5").compareTo(r.getTicketAnswer().getAmount()));
        }
    }

    @Test public void singlePartKeyReadsBlank() throws Exception {
        for (String blank : new String[] {"", null, "  ", "02"}) {
            var r = new FeeByEntityRequest().feeQuestion(new FeeQuestion().tier(blank)).fee(new Fee()).feeAnswer(new FeeAnswer());
            runtime.executeGeneratedService("ledger.feeByEntity", r);
            assertEquals(0, new BigDecimal("02".equals(blank) ? "2.5" : "1.5").compareTo(r.getFeeAnswer().getAmount()));
        }
    }

    @Test public void explicitBlankBindingStillOverrides() throws Exception {
        var r = new QuoteByExplicitBlankRequest().currencyKey(new CurrencyKey().currency("01")).quote(new Quote()).quoteAnswer(new QuoteAnswer());
        runtime.executeGeneratedService("ledger.quoteByExplicitBlank", r);
        assertRate("1.5", r.getQuoteAnswer().getRate());
    }

    // ---- undeclared part: unchanged, a blank part is a missing key

    @Test public void undeclaredPartKeepsBlankAsMissingKey() throws Exception {
        for (String blank : new String[] {"", null}) {
            var r = new LevyByEntityRequest().levyQuestion(new LevyQuestion().tier(blank).region("01")).levy(new Levy()).levyAnswer(new LevyAnswer());
            runtime.executeGeneratedService("ledger.levyByEntity", r);
            assertNull("a blank undeclared part issues no query", r.getLevyAnswer().getFactor());
        }
        var r = new LevyByEntityRequest().levyQuestion(new LevyQuestion().tier("02").region("01")).levy(new Levy()).levyAnswer(new LevyAnswer());
        runtime.executeGeneratedService("ledger.levyByEntity", r);
        assertEquals(0, new BigDecimal("2.5").compareTo(r.getLevyAnswer().getFactor()));
    }

    @Test public void undeclaredPartRejectsBlankOnWrite() {
        var r = new StoreLevyRequest().levyInput(new LevyInput().tier("").region("09").factor(new BigDecimal("3"))).levy(new Levy());
        var failure = assertThrows(IllegalStateException.class, () -> runtime.executeGeneratedService("ledger.storeLevy", r));
        assertTrue(String.valueOf(failure.getMessage()), String.valueOf(failure.getMessage()).contains("PERSISTENCE_MISSING_KEY"));
    }

    // ---- write: a declared blank part is stored in its canonical form and found again

    @Test public void entityWritesBlankPartCanonically() throws Exception {
        for (String blank : new String[] {null, "  "}) {
            sql("DELETE FROM QUOTES WHERE currency = '07'");
            var r = new StoreQuoteByEntityRequest().quoteInput(new QuoteInput().quoteType(blank).currency("07").rate(new BigDecimal("4.5")))
                    .quote(new Quote());
            runtime.executeGeneratedService("ledger.storeQuoteByEntity", r);
            assertEquals(List.of("|07|4.50000"), rows("SELECT quoteType, currency, rate FROM QUOTES WHERE currency = '07'"));
        }
    }

    @Test public void roleWritesBlankPartCanonically() throws Exception {
        var r = new StoreQuoteByRoleRequest().quoteInput(new QuoteInput().quoteType("").currency("08").rate(new BigDecimal("5.5")))
                .slot(new QuoteSlot());
        runtime.executeGeneratedService("ledger.storeQuoteByRole", r);
        assertEquals(List.of("|08|5.50000"), rows("SELECT quoteType, currency, rate FROM QUOTES WHERE currency = '08'"));
    }

    @Test public void blankKeyRowIsFoundThenUpdated() throws Exception {
        var r = new ReviseQuoteByEntityRequest().quoteInput(new QuoteInput().quoteType(null).currency("01").rate(new BigDecimal("9.5")))
                .quote(new Quote());
        runtime.executeGeneratedService("ledger.reviseQuoteByEntity", r);
        assertEquals(List.of("|01|9.50000", "02|01|2.50000"),
                rows("SELECT quoteType, currency, rate FROM QUOTES ORDER BY quoteType"));
    }

    @Test public void singlePartKeyWritesBlank() throws Exception {
        sql("DELETE FROM FEES");
        var r = new StoreFeeRequest().feeInput(new FeeInput().tier(null).amount(new BigDecimal("6.5"))).fee(new Fee());
        runtime.executeGeneratedService("ledger.storeFee", r);
        assertEquals(List.of("|6.50000"), rows("SELECT tier, amount FROM FEES"));
    }

    @Test public void writtenBlankRowIsFoundByEveryBlankSpelling() throws Exception {
        var r = new StoreQuoteByEntityRequest().quoteInput(new QuoteInput().quoteType(null).currency("09").rate(new BigDecimal("7.5")))
                .quote(new Quote());
        runtime.executeGeneratedService("ledger.storeQuoteByEntity", r);
        var q = new QuoteByEntityRequest().quoteQuestion(new QuoteQuestion().quoteType("").currency("09")).quote(new Quote()).quoteAnswer(new QuoteAnswer());
        runtime.executeGeneratedService("ledger.quoteByEntity", q);
        assertRate("7.5", q.getQuoteAnswer().getRate());
    }
}
