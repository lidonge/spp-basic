package com.servpp.lang;

import com.servpp.lang.models.DomainDeploymentValidator;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import java.nio.file.Files;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Several S++-native domains composed in one application. A cross-domain quantum transfer is accepted
 * when every endpoint resolves to one quantum store: the shared JDBC store (LOCAL) or the same QService
 * (UNIFIED_SERVICE, one ONE_PHASE command). Endpoints on different stores remain TCC territory.
 */
public class QServiceComposedDomainsTest {
    private static final String PENDING = "distributed cross-domain quantum transfer not yet supported (APP TCC pending)";
    private static final String PLAY = "play ConsumerRole by provider.Position "
            + "{ accountCode = account; currency = currency; claim = outstanding; }";

    private static String service(String endpoint, String namespace) {
        return """
                quantumStore ledger {
                    adapter quantumService;
                    config endpoint = "%s";
                    config insecure = true;
                    config serviceProtocol = "LOGICAL_QSERVICE";
                    config namespace = "%s";
                    config reversalMode = "SERVICE_REVERSAL";
                }
                """.formatted(endpoint, namespace);
    }

    private static final String JDBC = """
            quantumStore ledger {
                adapter jdbcQuantum;
                config datasourceUrl = "jdbc:h2:mem:composed";
                config driverClassName = "org.h2.Driver";
                config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                config journalTable = "composed_journal";
                config valueTable = "composed_value";
            }
            """;

    private static final String LOCAL = "transactions { mode: LOCAL; resource: records; }";
    private static final String UNIFIED_SERVICE = "transactions { mode: SAGA; resource: records; } "
            + "quantum { system: UNIFIED_SERVICE; resource: ledger; }";

    private String extraPlay = "";

    /** The consumer moves its own Funds quantum into the provider's Position through a played role. */
    private SppProject project(String environment, String consumerStore, String providerStore) throws Exception {
        var project = new SppProject();
        parse(project, ".spp", """
                domain provider;
                Entity Position { String account; String currency; quantum decimal outstanding; String status; }
                """);
        parse(project, ".app", """
                domain provider;
                tables entities { table POSITION(Position) { primarykey(Position.account, Position.currency); } }
                """);
        parse(project, ".spp", """
                domain consumer;
                Role Funds { String wallet; quantum decimal amount; }
                Role StateView { String accountCode; String(2) currency; String state; }
                Role ConsumerRole { String accountCode; String(2) currency; quantum decimal claim; }
                quantum update moveFunds(Funds consumerFunds, ConsumerRole played) {
                    consumerFunds.amount -> played.claim : 1.125;
                }
                """);
        parse(project, ".app", """
                domain consumer;
                application transfer { environment develop {
                    deploy consumer; deploy provider;
                    %s
                } }
                tables roles { table FUNDS(Funds) { primarykey(Funds.wallet); } }
                scope { local { moveFunds; } }
                %s
                %s
                """.formatted(environment, PLAY, extraPlay));
        parse(project, ".phy", physical("consumer", consumerStore));
        parse(project, ".phy", physical("provider", providerStore));
        return project;
    }

    private static String physical(String domain, String store) {
        return """
                domain %s;
                phy {
                    repository data {
                        adapter jdbcObjectRepository;
                        config default = true;
                        config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:composed";
                        config driverClassName = "org.h2.Driver";
                    }
                    backend database {
                        adapter localJdbc;
                        config datasourceUrl = "jdbc:h2:mem:composed";
                        config driverClassName = "org.h2.Driver";
                    }
                    %s
                }
                """.formatted(domain, store);
    }

    private void parse(SppProject project, String extension, String content) throws Exception {
        var source = Files.createTempFile("qservice-composed", extension);
        try {
            Files.writeString(source, content);
            if (extension.equals(".spp")) new SppCompiler(source.toFile(), project).compile();
            else new AppCompiler(source.toFile(), project).compile();
        } finally {
            Files.deleteIfExists(source);
        }
    }

    private static List<String> errors(SppProject project) {
        return DomainDeploymentValidator.validate(project);
    }

    private static boolean pending(List<String> errors) {
        return errors.stream().anyMatch(error -> error.contains(PENDING));
    }

    @Test public void localSharedStoreIsUnchanged() throws Exception {
        var errors = errors(project(LOCAL, JDBC, JDBC));
        assertTrue(errors.toString(), errors.isEmpty());
        // A separately committed quantum system still may not be combined with LOCAL.
        errors = errors(project("transactions { mode: LOCAL; resource: records; } "
                + "quantum { system: UNIFIED_SERVICE; resource: ledger; }",
                service("http://127.0.0.1:1", "bank"), service("http://127.0.0.1:1", "bank")));
        assertTrue(errors.toString(), errors.stream().anyMatch(
                error -> error.contains("do not select a separately committed quantum system")));
    }

    @Test public void domainsOnTheSameQServiceComposeInOneTransfer() throws Exception {
        var project = project(UNIFIED_SERVICE, service("http://127.0.0.1:1", "bank"),
                service("http://127.0.0.1:1", "bank"));
        var errors = errors(project);
        assertTrue(errors.toString(), errors.isEmpty());
        var move = (SppService) project.getDomain("consumer").getSppClass("MoveFunds");
        assertTrue(move.hasMappedQuantumEndpoints());
    }

    @Test public void domainsOnDifferentStoresAreStillTccPending() throws Exception {
        assertTrue(pending(errors(project(UNIFIED_SERVICE, service("http://127.0.0.1:1", "bank"),
                service("http://127.0.0.1:1", "other")))));
        assertTrue(pending(errors(project(UNIFIED_SERVICE, service("http://127.0.0.1:1", "bank"),
                service("http://127.0.0.1:2", "bank")))));
        assertTrue(pending(errors(project(UNIFIED_SERVICE, service("http://127.0.0.1:1", "bank"), JDBC))));
        assertTrue(pending(errors(project("transactions { mode: SAGA; resource: records; }",
                service("http://127.0.0.1:1", "bank"), service("http://127.0.0.1:1", "bank")))));
    }

    /** A play that moves no quantum (a read of the provider record) needs no coordinator in any mode. */
    @Test public void aPlayWithoutQuantumIsAcceptedInEveryModeLikeLocal() throws Exception {
        extraPlay = "play StateView by provider.Position { accountCode = account; currency = currency; state = status; }";
        for (String environment : List.of(LOCAL, UNIFIED_SERVICE)) {
            var store = environment == LOCAL ? JDBC : service("http://127.0.0.1:1", "bank");
            var errors = errors(project(environment, store, store));
            assertTrue(environment + " " + errors, errors.isEmpty());
        }
    }
}
