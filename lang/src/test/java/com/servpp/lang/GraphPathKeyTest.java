package com.servpp.lang;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.app.TccReservations;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertTrue;

/**
 * APP declarations that name a key or field through a reference (Escrow.pay.uid). SppClass.getField does not walk
 * graph paths, so each declaration keeps the outcome it had before graph paths were resolved for SPP transfers.
 */
public class GraphPathKeyTest {
    private static final String SPP = """
            domain wallet;
            Entity Position { String uid; String currency; quantum long balance; Lot[] lots ordered by code unique; }
            Role Lot { String code; Holder holder; long size; }
            Entity Holder { String code; }
            Entity Escrow { long seq; Position pay; String referenceNumber; quantum long held; }
            Contract Reservation { long amount; }
            quantum update holdEscrow(Position, Escrow, Reservation) { position.balance -> escrow.held : reservation.amount; }
            Scenario reserveFunds(Position, Escrow, Reservation) { transaction { holdEscrow bounds { position.balance: [0, null]; }; } }
            atomic calculate attachLot(Position, Reservation) { Lot lot = new Lot(); lot.code = position.uid; lot.size = reservation.amount; position.lots += lot; }
            Scenario attach(Position, Reservation) { attachLot; }
            """;
    private static final String PHY = """
            domain wallet;
            phy {
                repository records {
                    adapter jdbcObjectRepository;
                    config default = true;
                    config datasourceUrl = "jdbc:h2:mem:wallet;DB_CLOSE_DELAY=-1";
                    config driverClassName = "org.h2.Driver";
                    config table = "wallet_records";
                }
                quantumStore positions {
                    adapter jdbcQuantum;
                    config datasourceUrl = "jdbc:h2:mem:wallet;DB_CLOSE_DELAY=-1";
                    config driverClassName = "org.h2.Driver";
                    config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                    config journalTable = "wallet_journal";
                    config valueTable = "wallet_values";
                }
            }
            """;

    private static String app(String escrowTable, String store) { return app(escrowTable, store, "Lot.code"); }

    private static String app(String escrowTable, String store, String lotKey) {
        return """
                domain wallet;
                application walletApp { environment develop { deploy wallet; } }
                tables entities {
                    table POSITIONS(Position) { primarykey(Position.uid); }
                    table HOLDERS(Holder) { primarykey(Holder.code); }
                    %s
                }
                tables roles { table LOTS(Lot) { primarykey(%s); } }
                quantumStore positions { %s }
                scope { local { quantum resource(positions, Position.balance, Escrow.held) holdEscrow; attachLot; } }
                """.formatted(escrowTable, lotKey, store);
    }

    private static final String STORE = "attribute Position.balance; attribute Escrow.held;";

    private static SppDomain compile(String app) throws Exception {
        File dir = Files.createTempDirectory("spp-graph-path-key").toFile();
        File spp = new File(dir, "wallet.spp");
        File appFile = new File(dir, "wallet.app");
        File phy = new File(dir, "wallet.phy");
        Files.writeString(spp.toPath(), SPP, StandardCharsets.UTF_8);
        Files.writeString(appFile.toPath(), app, StandardCharsets.UTF_8);
        Files.writeString(phy.toPath(), PHY, StandardCharsets.UTF_8);
        SppProject project = new SppProject();
        new SppCompiler(spp, project).compile();
        project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
        new AppCompiler(appFile, project).compile();
        new AppCompiler(phy, project).compile();
        return project.getSppDomainMap().values().iterator().next();
    }

    private static List<String> deploymentErrors(String app) throws Exception {
        var project = compile(app).getProject();
        return com.servpp.lang.models.DomainDeploymentValidator.validate(project);
    }

    private static List<String> errors(SppDomain domain) {
        var errors = new ArrayList<String>(domain.prepareDefaultParticipantBindings());
        errors.addAll(domain.validateAppDeclarations());
        return errors;
    }

    private static final String MEMBER_KEY = "needs a single owner and member key";

    private static boolean has(List<String> errors, String text) {
        return errors.stream().anyMatch(error -> error.contains(text));
    }

    @Test public void aStoredCollectionMemberKeyedThroughAReferenceIsRejected() throws Exception {
        String escrows = "table ESCROWS(Escrow) { primarykey(Escrow.seq); }";
        var plain = deploymentErrors(app(escrows, STORE));
        assertTrue(plain.toString(), !has(plain, MEMBER_KEY));
        var through = deploymentErrors(app(escrows, STORE, "Lot.holder.code"));
        assertTrue(through.toString(), has(through, "Stored collection Position.lots " + MEMBER_KEY));
    }

    @Test public void aReservedFieldThroughAReferenceIsNotAQuantumFieldOfTheTable() throws Exception {
        String reserved = "@reserved(field=\"%s\", held=\"HELD\") table ESCROWS(Escrow) { primarykey(Escrow.seq); null long HELD; }";
        var plain = TccReservations.validate(compile(app(reserved.formatted("Escrow.held"), STORE)));
        assertTrue(plain.toString(), plain.isEmpty());
        var through = TccReservations.validate(compile(app(reserved.formatted("Escrow.pay.balance"), STORE)));
        assertTrue(through.toString(), has(through, "Escrow.pay.balance is not a quantum field of Escrow"));
    }

    @Test public void anAccountKeyThroughAReferenceIsRejected() throws Exception {
        var plain = errors(compile(app("table ESCROWS(Escrow) { primarykey(Escrow.seq); }",
                "attribute Position.balance account Position.uid; attribute Escrow.held account Escrow.seq;")));
        assertTrue(plain.toString(), !has(plain, "account key"));
        var through = errors(compile(app("table ESCROWS(Escrow) { primarykey(Escrow.seq); }",
                "attribute Position.balance; attribute Escrow.held account Escrow.pay.uid;")));
        assertTrue(through.toString(), has(through, "account Escrow.pay.uid"));
    }

    @Test public void autoNumberingThroughAReferenceIsRejected() throws Exception {
        var through = errors(compile(app("table ESCROWS(Escrow) { primarykey(Escrow.seq); auto Escrow.pay.uid prefix \"E\"; }", STORE)));
        // the parse-time check reports through the compiler log; the declaration must not register an auto number
        assertTrue(through.toString(), compile(app("table ESCROWS(Escrow) { primarykey(Escrow.seq); auto Escrow.pay.uid prefix \"E\"; }", STORE))
                .getRuleBlock().getAllTables().values().stream().allMatch(t -> t.getAutoNumbers().isEmpty()));
    }

    private static List<String> memberNumberErrors(String target) throws Exception {
        File dir = Files.createTempDirectory("spp-graph-path-number").toFile();
        File spp = new File(dir, "nb.spp");
        File app = new File(dir, "nb.app");
        Files.writeString(spp.toPath(), """
                domain nb;
                Entity Book { String account; Block[] blocks ordered by blockNo unique; }
                Role Block { business("Block number") String blockNo; Tag tag; long amount; }
                Entity Tag { business("Tag number") String tagNo; }
                Contract Ask { String account; long amount; }
                take Ask as Book { String account = account; }
                atomic calculate attach(Book, Ask) { Block b = new Block(); b.amount = ask.amount; book.blocks += b; }
                Scenario addBlock(Ask, Book) { findBook by ask; transaction { attach; } }
                """, StandardCharsets.UTF_8);
        Files.writeString(app.toPath(), """
                domain nb;
                application nbApp { environment testing { deploy nb; transactions { mode: LOCAL; resource: nbDb; } } }
                transactions { default at resource nbDb; }
                tables entities { table TAGS(Tag) { primarykey(Tag.tagNo); } table BOOK(Book) { primarykey(Book.account); } }
                scope { local { number(%s, "B") attach; addBlock; } }
                """.formatted(target), StandardCharsets.UTF_8);
        SppProject project = new SppProject();
        new SppCompiler(spp, project).compile();
        var errors = new ArrayList<String>();
        try (var observed = com.servpp.lang.lint.CompilerDiagnostics.observeErrors(d -> errors.add(d.toString() + d.message()))) {
            new AppCompiler(app, project).compile();
        }
        return errors;
    }

    @Test public void aMemberNumberThroughAReferenceIsRejected() throws Exception {
        var plain = memberNumberErrors("Block.blockNo");
        assertTrue(plain.toString(), !has(plain, "APP_MEMBER_NUMBER"));
        var through = memberNumberErrors("Block.tag.tagNo");
        assertTrue(through.toString(), has(through, "APP_MEMBER_NUMBER"));
    }
}
