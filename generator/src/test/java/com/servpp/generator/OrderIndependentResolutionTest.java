package com.servpp.generator;

import java.nio.file.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Declarations are collected before they are resolved, so no result depends on source file names. */
public class OrderIndependentResolutionTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final String PHY = "phy { repository data { adapter jdbcObjectRepository; config default = true; "
            + "config appDdlTables = true; config datasourceUrl = \"jdbc:h2:mem:order_independent\"; "
            + "config driverClassName = \"org.h2.Driver\"; } backend database { adapter localJdbc; "
            + "config datasourceUrl = \"jdbc:h2:mem:order_independent\"; config driverClassName = \"org.h2.Driver\"; } }";

    private Path root;
    private Path source;
    private void start() throws Exception {
        root = temporary.newFolder().toPath();
        source = Files.createDirectory(root.resolve("source"));
    }
    private void write(String name, String text) throws Exception { Files.writeString(source.resolve(name), text); }
    private String generate() throws Exception {
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "example");
        return root.resolve("java/example").toString();
    }
    private static final String ENVIRONMENT = "application sample { environment develop { deploy first; deploy second; "
            + "transactions { mode: LOCAL; resource: records; } } } ";

    /** The flow file sorts before the file declaring the participant its find binding reads. */
    @Test public void findBindingParticipantDeclaredInALaterSortingFile() throws Exception {
        start();
        write("a-flow.spp", "domain shop; Scenario serial readItem(Item) { findItem by Item.code = \"sample\"; }");
        write("z-model.spp", "domain shop; Role Item { String code; String title; }");
        write("shop.app", "domain shop; tables roles { table ITEMS(Item) { primarykey(Item.code); } } scope { local {} } " + PHY);
        generate();
    }

    @Test public void findBindingParticipantDeclaredInAnEarlierSortingFile() throws Exception {
        start();
        write("a-model.spp", "domain shop; Role Item { String code; String title; }");
        write("z-flow.spp", "domain shop; Scenario serial readItem(Item) { findItem by Item.code = \"sample\"; }");
        write("shop.app", "domain shop; tables roles { table ITEMS(Item) { primarykey(Item.code); } } scope { local {} } " + PHY);
        generate();
    }

    private void playingPair(String providerFile, String consumerFile) throws Exception {
        start();
        write(providerFile, "domain provider; Entity Position { String account; String unit; }");
        write(consumerFile, "domain consumer; Role Played short played { String accountCode; String currency; } "
                + "Scenario serial readPlayed(Played) { findPlayed by Played.accountCode = \"sample\", Played.currency = \"01\"; }");
        write("provider.app", "domain provider; tables entities { table POSITIONS(Position) { primarykey(Position.unit, Position.account); } } scope { local {} }");
        write("provider.phy", "domain provider; " + PHY);
        write("consumer.app", "domain consumer; application reads { environment develop { deploy consumer; deploy provider; "
                + "transactions { mode: LOCAL; resource: records; } } } "
                + "play Played by provider.Position { accountCode = account; currency = unit; } scope { local {} }");
        generate();
    }

    /** The provider domain's file sorts before its consumer's file. */
    @Test public void crossDomainPlayWhoseProviderSortsFirst() throws Exception { playingPair("a-provider.spp", "z-consumer.spp"); }
    @Test public void crossDomainPlayWhoseProviderSortsLast() throws Exception { playingPair("z-provider.spp", "a-consumer.spp"); }

    /** Each domain reads a participant played by a record of the other. */
    @Test public void mutualPlaysBetweenTwoDomains() throws Exception {
        start();
        write("a-first.spp", "domain first; Entity Alpha { String code; String name; } Role SecondView short sview { String code; String label; } "
                + "Scenario serial readSecondView(SecondView) { findSecondView by SecondView.code = \"sample\"; }");
        write("b-second.spp", "domain second; Entity Beta { String code; String label; } Role FirstView short fview { String code; String name; } "
                + "Scenario serial readFirstView(FirstView) { findFirstView by FirstView.code = \"sample\"; }");
        write("first.app", "domain first; tables entities { table ALPHAS(Alpha) { primarykey(Alpha.code); } } "
                + "play SecondView by second.Beta { code = code; label = label; } scope { local {} } "
                + "application sample { environment develop { deploy first; deploy second; transactions { mode: LOCAL; resource: records; } } }");
        write("second.app", "domain second; tables entities { table BETAS(Beta) { primarykey(Beta.code); } } "
                + "play FirstView by first.Alpha { code = code; name = name; } scope { local {} }");
        write("first.phy", "domain first; " + PHY);
        write("second.phy", "domain second; " + PHY);
        generate();
    }

    /** Tables and scope of one domain may be split over several APP files, whichever sorts first. */
    @Test public void twoAppFilesOfOneDomainMergeIntoOneModel() throws Exception { splitAppFiles("a-items.app", "b-orders.app"); }
    @Test public void scopeFileSortingBeforeTheTableFileMerges() throws Exception { splitAppFiles("b-items.app", "a-orders.app"); }

    private void splitAppFiles(String items, String purchases) throws Exception {
        start();
        write("shop.spp", "domain shop; Role Item { String code; String title; } Role Purchase { String ref; String note; } "
                + "Scenario serial readItem(Item) { findItem by Item.code = \"sample\"; } Scenario serial readPurchase(Purchase) { findPurchase; }");
        write(items, "domain shop; tables roles { table ITEMS(Item) { primarykey(Item.code); } } scope { local { repository(Item) using data findItem; } }");
        write(purchases, "domain shop; tables roles { table ORDERS(Purchase) { primarykey(Purchase.ref); } } scope { local { repository(Purchase) using data findPurchase; } }");
        write("shop.phy", "domain shop; " + PHY);
        generate();
        String ddl = Files.readString(root.resolve("yaml/sql/ddl.sql"));
        assertTrue(ddl, ddl.contains("ITEMS") && ddl.contains("ORDERS"));
    }

    /** Scope in one APP file may name tables that only a later-sorting APP file declares. */
    @Test public void scopeMayNameTablesOfALaterSortingAppFile() throws Exception {
        start();
        write("shop.spp", "domain shop; Role Item { String code; String title; } Scenario serial readItem(Item) { findItem; }");
        write("a-scope.app", "domain shop; scope { local { repository(Item) using data findItem; } }");
        write("z-tables.app", "domain shop; tables roles { table ITEMS(Item) { primarykey(Item.code); } }");
        write("shop.phy", "domain shop; " + PHY);
        generate();
    }

    /** A table declared twice in different APP files names both files. */
    @Test public void duplicateTableDefinitionNamesBothFiles() throws Exception {
        start();
        write("shop.spp", "domain shop; Role Item { String code; }");
        write("a-items.app", "domain shop; tables roles { table ITEMS(Item) { primarykey(Item.code); } } scope { local {} }");
        write("b-items.app", "domain shop; tables roles { table ITEMS(Item) { primarykey(Item.code); } }");
        write("shop.phy", "domain shop; " + PHY);
        try { generate(); fail("duplicate table accepted"); }
        catch (org.apache.maven.plugin.MojoFailureException | org.apache.maven.plugin.MojoExecutionException failure) {
            String text = String.valueOf(failure.getMessage()) + (failure.getCause() == null ? "" : failure.getCause().getMessage());
            assertTrue(text, text.contains("a-items.app") && text.contains("b-items.app") && text.contains("ITEMS"));
        }
    }

    /** A foreign key may reference a table that a later-sorting APP file declares. */
    @Test public void foreignKeyMayReferenceATableOfALaterSortingAppFile() throws Exception {
        start();
        write("shop.spp", "domain shop; Role Item { String code; } Role Purchase { String ref; Item item; }");
        write("a-purchases.app", "domain shop; tables roles { table PURCHASES(Purchase) { primarykey(Purchase.ref); foreignkey(Purchase.item) references Item; } } scope { local {} }");
        write("z-items.app", "domain shop; tables roles { table ITEMS(Item) { primarykey(Item.code); } }");
        write("shop.phy", "domain shop; " + PHY);
        generate();
    }

    /** A service declared in the scope of two APP files names both files. */
    @Test public void duplicateScopeServiceNamesBothFiles() throws Exception {
        start();
        write("shop.spp", "domain shop; Role Item { String code; String title; } atomic calculate rename(Item) { item.title = \"x\"; }");
        write("a-one.app", "domain shop; scope { local { rename; } }");
        write("b-two.app", "domain shop; scope { local { rename; } }");
        write("shop.phy", "domain shop; " + PHY);
        try { generate(); fail("duplicate scope service accepted"); }
        catch (org.apache.maven.plugin.MojoFailureException failure) {
            String text = failure.getMessage();
            assertTrue(text, text.contains("rename") && text.contains("a-one.app") && text.contains("b-two.app"));
        }
    }
}
