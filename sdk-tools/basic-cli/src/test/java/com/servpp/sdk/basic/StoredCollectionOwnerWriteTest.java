package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * multiowner-members, step 1: a stored member collection is wired only on a service parameter that is its owner.
 * Writing it through an array element, a local, a loop variable, a longer path or a takeall/mapsame Role would lose the
 * members silently (A-580) or only worked through a later update; the compiler refuses it for now with STORED_COLLECTION_OWNER_UNSUPPORTED. The cases below are
 * what is refused (step 1, until steps 2-3 wire them) and what must keep compiling.
 */
public class StoredCollectionOwnerWriteTest {
    private static final String CODE = "STORED_COLLECTION_OWNER_UNSUPPORTED";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String QUANTUM_PHY = """
            domain book;
            phy { environment testing {
                repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                    config datasourceUrl = "jdbc:h2:mem:book;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver"; config table = "records"; }
                backend bookDb { adapter localJdbc; at bookDb; repository records; quantumStore q;
                    config datasourceUrl = "jdbc:h2:mem:book;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver"; }
                quantumStore q { adapter jdbcQuantum; config datasourceUrl = "jdbc:h2:mem:book;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver";
                    config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore"; config journalTable = "journal"; config valueTable = "vals"; }
            } }
            """;

    private static final String PLAIN_PHY = """
            domain book;
            phy { environment testing {
                repository bookRecords {
                    adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                    config datasourceUrl = "jdbc:h2:mem:book;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver";
                }
                backend bookDatabase {
                    adapter localJdbc; at bookDb; repository bookRecords;
                    config datasourceUrl = "jdbc:h2:mem:book;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver";
                }
            } }
            """;

    private static String app(String extra) {
        return """
                domain book;
                application bookApp { environment testing { deploy book; transactions { mode: LOCAL; resource: bookDb; } } }
                tables entities { table ACCOUNT(Account) { primarykey(Account.code); } }
                transactions { default at resource bookDb; }
                scope { local {
                    at resource(bookDb) persist account insert keys (code) insertAccount;
                    %s
                } }
                """.formatted(extra);
    }

    private static final String ARRAY_READ = "optional repository accounts where (code == accounts.code) for update lockAccounts;";

    private static String model(boolean quantum, String body) {
        return """
                domain book;
                Entity Account short account, accounts { String code; Hold[] holds ordered by id unique; }
                Role Hold { business("Hold number") String id; long amount; %s }
                Contract Request { String code; business("Hold number") String id; }
                %s
                """.formatted(quantum ? "quantum long reserved;" : "", body);
    }

    private static final String PARAMETER_WRITER = """
            atomic calculate seedHold(Account, Request) {
                Hold h = new Hold();
                h.id = request.id;
                account.holds += h;
            }
            """;

    /** Returns the failure text, or null when generation succeeded. */
    private String generate(String name, String spp, String app) throws Exception {
        var source = temporary.newFolder(name).toPath();
        Files.writeString(source.resolve("book.spp"), spp);
        Files.writeString(source.resolve("book.app"), app);
        Files.writeString(source.resolve("book.phy"), spp.contains("quantum long") ? QUANTUM_PHY : PLAIN_PHY);
        // The build reports diagnostics from a worker process, so run the CLI as a process and read its output.
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), "com.servpp.sdk.basic.Main", "generate",
                "--source", source.toString(), "--output", temporary.getRoot().toPath().resolve("out-" + name).toString(),
                "--environment", "testing").redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        return process.waitFor() == 0 ? null : output;
    }

    private void rejected(String name, String spp, String app) throws Exception {
        String failure = generate(name, spp, app);
        if (failure == null) fail(name + ": expected " + CODE + " but generation succeeded");
        assertTrue(name + ": " + failure, failure.contains(CODE));
    }

    private void accepted(String name, String spp, String app) throws Exception {
        String failure = generate(name, spp, app);
        assertTrue(name + ": " + failure, failure == null);
    }

    private static final String PICK_LOCAL = """
            atomic query lockAccounts(Account[]);
            atomic calculate put(Request, Account[]) {
                Account a = accounts[code == request.code].first;
                Hold h = new Hold();
                h.id = request.id;
                a.holds += h;
            }
            """;
    private static final String LOOP_VARIABLE = """
            atomic query lockAccounts(Account[]);
            atomic calculate put(Request, Account[]) {
                for (Account a : accounts) {
                    Hold h = new Hold();
                    h.id = request.id;
                    a.holds += h;
                }
            }
            """;
    private static final String LONG_PATH = """
            Role Selection { Account owner; }
            atomic calculate put(Request, Selection) {
                Hold h = new Hold();
                h.id = request.id;
                selection.owner.holds += h;
            }
            """;
    private static final String TAKEALL_ROLE = """
            Role Dest;
            take Account as Dest { takeall; }
            atomic calculate put(Request, Dest) {
                Hold h = new Hold();
                h.id = request.id;
                dest.holds += h;
            }
            """;
    private static final String MAPSAME_ROLE = """
            Role Dest { String code; Hold[] holds ordered by id unique; }
            take Account as Dest { mapsame; }
            atomic calculate put(Request, Dest) {
                Hold h = new Hold();
                h.id = request.id;
                dest.holds += h;
            }
            """;

    private static final String ASSIGN_PLUS = """
            atomic query lockAccounts(Account[]);
            atomic calculate put(Request, Account[]) {
                Account a = accounts[code == request.code].first;
                Hold h = new Hold();
                h.id = request.id;
                a.holds = a.holds + h;
            }
            """;
    private static final String ASSIGN_MINUS = ASSIGN_PLUS.replace("a.holds + h", "a.holds - h");
    private static final String ALIAS = """
            atomic calculate put(Request, Account) {
                Account x = account;
                Hold h = new Hold();
                h.id = request.id;
                x.holds += h;
            }
            """;
    private static final String CHAIN = """
            Role Dest;
            take Account as Dest { takeall; }
            Role Far;
            take Dest as Far { takeall; }
            atomic calculate put(Request, Far) {
                Hold h = new Hold();
                h.id = request.id;
                far.holds += h;
            }
            """;
    private static final String OWN_TABLE_ROLE = """
            Role Dest { String code; Hold[] holds ordered by id unique; }
            take Account as Dest { mapsame; }
            atomic calculate put(Request, Dest) {
                Hold h = new Hold();
                h.id = request.id;
                dest.holds += h;
            }
            """;
    private static final String ROLE_TABLE = "tables roles { table DEST(Dest) { primarykey(Dest.code); } }";

    @Test public void collectionAssignedFromItselfPlusAnElementIsRefusedLikeAnAppend() throws Exception {
        rejected("assign-plus", model(false, ASSIGN_PLUS), app(ARRAY_READ));
        rejected("assign-minus", model(false, ASSIGN_MINUS), app(ARRAY_READ));
        rejected("assign-plus-quantum", model(true, ASSIGN_PLUS), app(ARRAY_READ));
    }

    /** Pins today's behaviour: the validator cannot tell an alias of the owner parameter from another account (residual). */
    @Test public void aLocalThatIsOnlyAnAliasOfTheOwnerParameterIsRefusedToo() throws Exception {
        rejected("alias", model(false, ALIAS), app(""));
    }

    @Test public void takeallChainIsRefused() throws Exception {
        rejected("chain", model(false, CHAIN), app(""));
        rejected("chain-quantum", model(true, CHAIN), app(""));
    }

    @Test public void aRoleWithItsOwnTableOwnsItsCollection() throws Exception {
        accepted("role-table", model(false, OWN_TABLE_ROLE), app("").replace("\ntransactions {", "\n" + ROLE_TABLE + "\ntransactions {"));
        accepted("role-table-quantum", model(true, OWN_TABLE_ROLE), app("").replace("\ntransactions {", "\n" + ROLE_TABLE + "\ntransactions {"));
    }

    @Test public void aRoleWithTheDefaultProjectionTableOwnsItsCollection() throws Exception {
        accepted("role-default-table", model(true, """
                Role Dest { String code; Hold[] holds ordered by id unique; }
                take Account as Dest { mapsame; }
                take Request as Dest { mapsame; }
                atomic calculate put(Request, Dest) {
                    Hold h = new Hold();
                    h.id = request.id;
                    dest.holds += h;
                }
                Scenario open(Request, Dest) { findDest by request; transaction { put; } }
                """), app("open;"));
    }

    @Test public void braceLessTakeIsRefusedLikeTakeall() throws Exception {
        rejected("brace-less", model(false, "Role Dest;\ntake Account as Dest;\n" + TAKEALL_ROLE.substring(TAKEALL_ROLE.indexOf("atomic"))), app(""));
    }

    @Test public void takeWithSeveralPlayersIsRefused() throws Exception {
        String several = """
                Entity Branch short branch, branches { String name; }
                Role Dest;
                take Account, Branch as Dest { takeall; }
                atomic calculate put(Request, Dest) {
                    Hold h = new Hold();
                    h.id = request.id;
                    dest.holds += h;
                }
                """;
        rejected("several-players", model(false, several), app("").replace("\ntransactions {", "\ntables entities { table BRANCH(Branch) { primarykey(Branch.name); } }\ntransactions {"));
    }

    @Test public void assigningTheOwnerCollectionFromItselfIsRefusedWhenItIsStored() throws Exception {
        String plus = """
                atomic calculate put(Request, Account) {
                    Hold h = new Hold();
                    h.id = request.id;
                    account.holds = account.holds + h;
                }
                """;
        // The += in another service opens the layout; the assignment form would then drop the link rows.
        rejected("owner-assign", model(false, plus + PARAMETER_WRITER), app(""));
        rejected("owner-assign-quantum", model(true, plus + PARAMETER_WRITER), app(""));
        rejected("owner-assign-minus", model(false, plus.replace("holds + h", "holds - h") + PARAMETER_WRITER), app(""));
    }

    @Test public void aCollectionReachedThroughASameTypeFieldOfTheOwnerIsRefused() throws Exception {
        String via = """
                atomic calculate put(Request, Account) {
                    Hold h = new Hold();
                    h.id = request.id;
                    account.guarantor.holds += h;
                }
                """;
        rejected("via-field", model(false, via + PARAMETER_WRITER).replace("String code; Hold[] holds", "String code; Account guarantor; Hold[] holds"), app(""));
    }

    @Test public void arrayElementLocalIsRefusedWithAndWithoutAParameterWriter() throws Exception {
        rejected("pick-alone", model(false, PICK_LOCAL), app(ARRAY_READ));
        rejected("pick-with-writer", model(false, PICK_LOCAL + PARAMETER_WRITER), app(ARRAY_READ));
        rejected("pick-quantum", model(true, PICK_LOCAL), app(ARRAY_READ));
    }

    @Test public void loopVariableIsRefused() throws Exception {
        rejected("loop", model(false, LOOP_VARIABLE), app(ARRAY_READ));
        rejected("loop-with-writer", model(true, LOOP_VARIABLE + PARAMETER_WRITER), app(ARRAY_READ));
    }

    @Test public void longPathThroughAScalarParticipantFieldIsRefused() throws Exception {
        rejected("path", model(false, LONG_PATH), app(""));
        rejected("path-with-writer", model(true, LONG_PATH + PARAMETER_WRITER), app(""));
    }

    @Test public void takeallRoleCollectionIsRefusedForPlainAndQuantumMembers() throws Exception {
        rejected("takeall-plain", model(false, TAKEALL_ROLE), app(""));
        rejected("takeall-quantum", model(true, TAKEALL_ROLE), app(""));
        rejected("takeall-with-writer", model(true, TAKEALL_ROLE + PARAMETER_WRITER), app(""));
    }

    @Test public void roleDeclaringTheCollectionItselfAndMappedFromThePlayerIsRefused() throws Exception {
        rejected("mapsame", model(false, MAPSAME_ROLE), app(""));
        rejected("mapsame-quantum", model(true, MAPSAME_ROLE), app(""));
    }

    @Test public void ownerParameterAndInMemoryCollectionsStillCompile() throws Exception {
        accepted("owner-parameter", model(false, PARAMETER_WRITER), app(""));
        accepted("owner-parameter-quantum", model(true, PARAMETER_WRITER), app(""));
        // An answer Role keeps an ordinary in-memory collection, and a Contract line is assembled before its owner exists.
        accepted("page", """
                domain book;
                Entity Account short account, accounts { String code; }
                Role Line { business("Line number") String number; long debit; }
                Role Page { Line[] lines; }
                Contract Request { String code; }
                atomic calculate fill(Request, Page) { page.lines += { number: "1", debit: 1 }; }
                """, app(""));
    }
}
