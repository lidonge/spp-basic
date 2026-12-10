package com.servpp.generator.openapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.lang.SppCompiler;
import com.servpp.lang.models.SppProject;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.GeneratedApplicationDeployment;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class TakeProjectionGenerationTest {
    private static final String JDBC_URL = "jdbc:h2:mem:take_projection;DB_CLOSE_DELAY=-1";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void generatedLocalSaveAndRestorePreserveRowIdentityAndPatchOnlyMappedFacts() throws Exception {
        Path root = temporary.getRoot().toPath();
        Path source = Files.createDirectory(root.resolve("source"));
        Files.writeString(source.resolve("takes.spp"), """
                domain takes;
                const String DEBIT_MARK = "D";
                Entity Account short account { String accountNumber; int businessVersion; decimal balance; String direction; String office; }
                Entity Image short image { String accountNumber; int businessVersion; decimal balance; }
                take Account as Image { mapsame; }
                take Image as Account { mapsame; }
                Role Stamp short stamp { int businessVersion; String direction; decimal balance; }
                take Account as Stamp { mapsame; }
                Contract Change short change { int nextVersion; }
                Contract Posting short posting { String direction; }
                take Change as Stamp { businessVersion = nextVersion; }
                take Posting as Stamp { mapsame; }
                Role AccountView short accountView { String accountNumber; String banner; }
                take Account as AccountView { mapsame; }
                Role BannerPatch { String banner; }
                take AccountView as BannerPatch { mapsame; }
                take Posting as BannerPatch { banner = direction; }
                atomic calculate applyBanner(BannerPatch) by Posting;
                Role Line { String accountNumber; decimal debitAmount; String label; int sequence; }
                take Account as Line { mapsame; debitAmount = direction == DEBIT_MARK ? balance : 0.00; }
                Contract Page short page { Line[] lines; }
                atomic calculate capture(Account, Image) { image = account; }
                atomic calculate stampVersion(Stamp) by Change, Posting, self(balance);
                atomic update updateStamp(Stamp) by Change, Posting, self(balance);
                atomic calculate applyStamp(Account, Change, Posting) { stampVersion(account); }
                atomic calculate changeBalance(Account) { account.balance = 15.00; }
                atomic calculate restoreFacts(Account, Image) { account = image; }
                atomic calculate prepareLine(Account, Page) {
                    Line line = account;
                    line.label = DEBIT_MARK;
                    page.lines = new Line[] {line};
                }
                atomic query findAccount(Account);
                atomic query findImage(Image);
                atomic insert insertImage(Image);
                atomic update updateAccount(Account);
                atomic delete deleteImage(Image);
                Scenario save(Account, Image, Page, Change, Posting) {
                    findAccount(account);
                    capture(account, image);
                    applyStamp(account, change, posting);
                    changeBalance(account);
                    prepareLine(account, page);
                    transaction { insertImage(image); updateAccount(account); }
                }
                Scenario restore(Account, Image, Page) {
                    findAccount(account);
                    findImage(image);
                    transaction { restoreFacts(account, image); updateAccount(account); deleteImage(image); }
                }
                Scenario restamp(Account, Change, Posting) {
                    findAccount(account);
                    transaction { updateStamp(account); updateStamp(account); }
                }
                readonly Scenario stampView(AccountView, Posting) {
                    applyBanner(accountView);
                }
                """);
        Files.writeString(source.resolve("takes.app"), """
                domain takes;
                application takeProjection { deploy takes; }
                transactions { default at resource records; }
                tables entities {
                    table ACCOUNTS(Account) { primarykey(Account.accountNumber); }
                    table IMAGES(Image) { primarykey(Image.accountNumber, Image.businessVersion); }
                }
                scope { local {
                    repository(argument(0, Account.accountNumber), account) using records findAccount;
                    repository(argument(0, Image.accountNumber), argument(0, Image.businessVersion), image) using records findImage;
                    persist(insert, argument(0, Image.accountNumber), argument(0, Image.businessVersion)) insertImage;
                    persist(update, argument(0, Account.accountNumber)) updateAccount;
                    persist(update, argument(0, Account.accountNumber)) updateStamp;
                    persist(delete, argument(0, Image.accountNumber), argument(0, Image.businessVersion)) deleteImage;
                } }
                phy { repository records {
                    adapter jdbcObjectRepository;
                    config default = true; config appDdlTables = true;
                    config persistenceMode = LOCAL; config persistenceResource = records;
                    config datasourceUrl = "%s"; config driverClassName = "org.h2.Driver";
                } }
                """.formatted(JDBC_URL));
        GeneratedDatabaseFixture.run(root, source, "takes", Fixture.class, "");
    }

    @Test public void takeExpressionsRejectCallsAndWrongFactTypes() throws Exception {
        Path source = temporary.newFile("takes.spp").toPath();
        Files.writeString(source, """
                domain takes;
                Entity Account { String id; }
                Role Line { int number; String code; String note; }
                take Account as Line { number = id; code = max(1, 2); note = id.copy; }
                """);
        var project = new SppProject();
        new SppCompiler(source.toFile(), project).compile();
        var errors = project.getDomain("takes").validateBusinessCalculations().toString();
        assertTrue(errors, errors.contains("must match the declared fact type of number"));
        assertTrue(errors, errors.contains("cannot use calls"));
        assertTrue(errors, errors.contains("copy requires a participant or collection"));
    }

    @Test public void providerUpdatesRequireExactlyOneSourceForEachRoleFact() throws Exception {
        Path source = temporary.newFile("providers.spp").toPath();
        Files.writeString(source, """
                domain takes;
                Entity Account { String office; int count; }
                Contract Screen { String office; }
                Contract Clerk { String office; }
                Role Patch { String office; int count; }
                take Account as Patch { mapsame; }
                take Screen as Patch { mapsame; }
                take Clerk as Patch { mapsame; }
                atomic calculate duplicate(Patch) by Screen, Clerk;
                atomic calculate ownConflict(Patch) by Screen, self(office, count);
                atomic calculate valid(Patch) by Screen, self(count);
                """);
        var project = new SppProject();
        new SppCompiler(source.toFile(), project).compile();
        String errors = project.getDomain("takes").validateBusinessCalculations().toString();
        assertTrue(errors, errors.contains("duplicate: role fact office supplied more than once"));
        assertTrue(errors, errors.contains("duplicate: unsupplied role fact count"));
        assertTrue(errors, errors.contains("ownConflict: role fact office supplied more than once"));
        assertFalse(errors, errors.contains("valid:"));
    }

    public static class Fixture {
        public static void main(String[] args) throws Exception {
            var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", JDBC_URL, null, null);
            var mapper = new ObjectMapper().findAndRegisterModules();
            var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(dataSource, mapper, ignored -> null);
            GeneratedApplicationDeployment.install(runtime, "takeProjection");
            try (var connection = dataSource.getConnection(); var sql = connection.createStatement()) {
                assertEquals(1, sql.executeUpdate("INSERT INTO ACCOUNTS (accountNumber,businessVersion,balance,direction,office) VALUES ('A',7,10,'C','HQ')"));
                var account = Map.of("accountNumber", "A");
                var save = mapper.convertValue(Map.of("account", account, "image", Map.of(), "page", Map.of(),
                                "change", Map.of("nextVersion", 8), "posting", Map.of("direction", "D")),
                        Class.forName("generated.takes.model.SaveRequest"));
                runtime.executeGeneratedService("takes.save", save);
                assertTrue(com.servpp.service.runtime.BusinessChecks.scenarioResult().passed());
                var line = mapper.valueToTree(save).path("page").path("lines").path(0);
                assertEquals("A", line.path("accountNumber").asText());
                assertEquals(15, line.path("debitAmount").asInt());
                assertEquals("D", line.path("label").asText());
                assertTrue(line.path("sequence").isNull() || line.path("sequence").isMissingNode());
                assertRow(sql, "ACCOUNTS", 8, 15);
                assertRow(sql, "IMAGES", 7, 10);

                var restore = mapper.convertValue(Map.of("account", account, "image", Map.of("accountNumber", "A", "businessVersion", 7), "page", Map.of()),
                        Class.forName("generated.takes.model.RestoreRequest"));
                runtime.executeGeneratedService("takes.restore", restore);
                assertTrue(com.servpp.service.runtime.BusinessChecks.scenarioResult().passed());
                assertRow(sql, "ACCOUNTS", 7, 10);
                try (var rows = sql.executeQuery("SELECT direction FROM ACCOUNTS")) {
                    assertTrue(rows.next());
                    assertEquals("D", rows.getString(1));
                }
                try (var rows = sql.executeQuery("SELECT accountNumber FROM IMAGES")) {
                    assertFalse(rows.next());
                }

                var restamp = mapper.convertValue(Map.of("account", account, "change", Map.of("nextVersion", 9),
                                "posting", Map.of("direction", "C")), Class.forName("generated.takes.model.RestampRequest"));
                runtime.executeGeneratedService("takes.restamp", restamp);
                assertTrue(com.servpp.service.runtime.BusinessChecks.scenarioResult().passed());
                assertRow(sql, "ACCOUNTS", 9, 10);
                try (var rows = sql.executeQuery("SELECT direction,office FROM ACCOUNTS")) {
                    assertTrue(rows.next());
                    assertEquals("C", rows.getString(1));
                    assertEquals("HQ", rows.getString(2));
                }

                var view = mapper.convertValue(Map.of("accountView", account, "posting", Map.of("direction", "D")),
                        Class.forName("generated.takes.model.StampViewRequest"));
                runtime.executeGeneratedService("takes.stampView", view);
                assertTrue(com.servpp.service.runtime.BusinessChecks.scenarioResult().passed());
                var viewFacts = mapper.valueToTree(view).path("accountView");
                assertEquals("A", viewFacts.path("accountNumber").asText());
                assertEquals("D", viewFacts.path("banner").asText());
            }
        }

        private static void assertRow(java.sql.Statement sql, String table, int version, int balance) throws Exception {
            try (var rows = sql.executeQuery("SELECT accountNumber,businessVersion,balance FROM " + table)) {
                assertTrue(rows.next());
                assertEquals("A", rows.getString(1));
                assertEquals(version, rows.getInt(2));
                assertEquals(balance, rows.getInt(3));
                assertFalse(rows.next());
            }
        }
    }
}
