package com.servpp.lang;

import com.servpp.lang.models.DomainDeploymentValidator;
import com.servpp.lang.models.ExecuteBlock;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.SppServiceCall;
import java.nio.file.Files;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.Test;
import static org.junit.Assert.*;

public class CrossDomainQuantumTransferTest {
    private static final String FIELDS = "accountCode = account; currency = currency; claim = outstanding;";
    private static final String PLAY = "play ConsumerRole by provider.Position { " + FIELDS + " }";
    private static final String ALTERNATE =
            "play ConsumerRole by alternate.Reserve { accountCode = account; currency = currency; claim = outstanding; }";

    private SppProject project(String plays, String providerType, String providerTable, String mode) throws Exception {
        return project(plays, providerType, providerTable, mode, "", "");
    }

    private SppProject project(String plays, String providerType, String providerTable, String mode,
                               String extraService, String extraScope) throws Exception {
        var project = new SppProject();
        for (String domain : new String[]{"provider", "alternate"}) {
            String type = domain.equals("provider") ? "Position" : "Reserve";
            parse(project, ".spp", """
                    domain %s;
                    Entity %s { String account; String currency; %s outstanding; }
                    """.formatted(domain, type, providerType));
            String keys = domain.equals("provider") ? "Position.account, Position.currency" : "Reserve.currency, Reserve.account";
            parse(project, ".app", """
                    domain %s;
                    tables entities { table %s(%s) { primarykey(%s); } }
                    """.formatted(domain, type.toUpperCase(java.util.Locale.ROOT), type, keys));
        }
        parse(project, ".spp", """
                domain consumer;
                Role Funds { String wallet; quantum decimal amount; }
                Role ConsumerRole { String accountCode; String(2) currency; String(2) alternateCurrency; quantum decimal claim; }
                quantum update moveFunds(Funds consumerFunds, ConsumerRole played) {
                    consumerFunds.amount -> played.claim : 1.125;
                }
                """ + extraService);
        parse(project, ".app", """
                domain consumer;
                application transfer { environment develop {
                    deploy consumer; deploy provider; deploy alternate;
                    transactions { mode: %s; resource: records; }
                } }
                tables roles { table FUNDS(Funds) { primarykey(Funds.wallet); } }
                scope { local { moveFunds; %s } }
                %s
                """.formatted(mode, extraScope, plays));
        parse(project, ".phy", physical("consumer", "unifiedStore", "positions_value"));
        parse(project, ".phy", physical("provider", "unifiedStore", providerTable));
        parse(project, ".phy", physical("alternate", "unifiedStore", "positions_value"));
        return project;
    }

    private SppProject project(String plays, String providerType) throws Exception {
        return project(plays, providerType, "positions_value", "LOCAL");
    }

    private String physical(String domain, String store, String table) {
        return """
                domain %s;
                phy {
                    repository data {
                        adapter jdbcObjectRepository;
                        config default = true;
                        config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:cross_domain";
                        config driverClassName = "org.h2.Driver";
                    }
                    backend database {
                        adapter localJdbc;
                        config datasourceUrl = "jdbc:h2:mem:cross_domain";
                        config driverClassName = "org.h2.Driver";
                    }
                    quantumStore %s {
                        adapter jdbcQuantum;
                        config datasourceUrl = "jdbc:h2:mem:cross_domain";
                        config driverClassName = "org.h2.Driver";
                        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                        config journalTable = "positions_journal";
                        config valueTable = "%s";
                    }
                }
                """.formatted(domain, store, table);
    }

    private void parse(SppProject project, String extension, String content) throws Exception {
        var source = Files.createTempFile("cross-domain-quantum", extension);
        try {
            Files.writeString(source, content);
            if (extension.equals(".spp")) new SppCompiler(source.toFile(), project).compile();
            else new AppCompiler(source.toFile(), project).compile();
        } finally {
            Files.deleteIfExists(source);
        }
    }

    @Test public void playAcceptsOnlyScalarStringToWireEnumConversion() throws Exception {
        for (String type : new String[]{"Mapped", "Plain", "int", "Mapped[]"}) {
            var project = project("", "quantum decimal");
            parse(project, ".spp", """
                    domain consumer;
                    Enum Mapped { SUCCESS:"", UNKNOWN:other }
                    Enum Plain { FIRST, SECOND }
                    Role Outcome { %s code; String account; }
                    """.formatted(type));
            parse(project, ".app", """
                    domain consumer;
                    play Outcome by provider.Position { code = currency; account = account; }
                    """);
            var errors = DomainDeploymentValidator.validate(project);
            if (type.equals("Mapped")) assertTrue(errors.toString(), errors.isEmpty());
            else assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains(type.equals("Plain")
                    ? "code table required" : "type mismatch code=currency")));
        }
    }

    @Test public void validatesTheEffectiveCodeTableForEachPlay() throws Exception {
        String valid = "code = currency { SUCCESS: \"OK\", \"200\"; };";
        for (String[] example : new String[][]{
                {"Outcome", valid, ""},
                {"Outcome", "code = currency { SUCCESS: \"OK\"; SUCCESS: \"200\"; };", ""},
                {"Outcome", "code = currency;", "code table required"},
                {"Outcome", valid + " } play Result by alternate.Reserve { account = account; code = currency;", "code table required"},
                {"Outcome", "code = currency { UNKNOWN_NAME: \"x\"; };", "unknown code table member"},
                {"Outcome", "code = currency { FAILURE: \"x\"; SUCCESS: \"x\"; };", "maps to both"},
                {"Outcome", "code = currency { SUCCESS: \"ERR\"; };", "maps to both"},
                {"String", valid, "scalar consumer enum"},
                {"Outcome[]", valid, "scalar consumer enum"},
                {"Outcome", "code = outstanding { SUCCESS: \"OK\"; };", "scalar provider String"}
        }) {
            var project = project("", "quantum decimal");
            parse(project, ".spp", "domain consumer; Enum Outcome { SUCCESS, FAILURE:\"ERR\", UNKNOWN:other } "
                    + "Role Result { String account; " + example[0] + " code; }");
            parse(project, ".app", "domain consumer; play Result by provider.Position { account = account; " + example[1] + " }");
            var errors = DomainDeploymentValidator.validate(project);
            if (example[2].isEmpty()) assertTrue(errors.toString(), errors.isEmpty());
            else assertTrue(errors.toString(), errors.stream().anyMatch(error -> error.contains(example[2])));
        }
    }

    @Test public void resolvesAlternativesToCanonicalAttributesAndOrderedKeys() throws Exception {
        var project = project(PLAY + "\n" + ALTERNATE, "quantum decimal");
        assertEquals(2, project.getDomain("consumer").getRuleBlock().getRolePlays().size());
        assertNull(project.getDomain("consumer").getSppClass("Position"));
        var service = compile(project);
        assertEquals("LOCAL", service.getTransactionModeName());
        assertTrue(service.getQuantumServiceMetadataMethod().contains("\"Position.outstanding\""));
        assertTrue(service.getQuantumServiceMetadataMethod().contains("\"Reserve.outstanding\""));
        String prologue = service.getQuantumExecutionRequirementStatement();
        assertTrue(prologue, java.util.regex.Pattern.compile("(?s)\\$QT\\w+_0, \"accountCode\".*\\$QT\\w+_0, \"currency\"").matcher(prologue).find());
        assertTrue(prologue, java.util.regex.Pattern.compile("(?s)\\$QT\\w+_1, \"currency\".*\\$QT\\w+_1, \"accountCode\"").matcher(prologue).find());
        assertTrue(prologue, prologue.contains("new String[]{\"Position.outstanding\", \"Reserve.outstanding\"}"));
    }

    @Test public void bindsBothInstancesWhenOnePlayedAttributeIsTheWholeConservationGroup() throws Exception {
        var project = project(PLAY, "quantum decimal", "positions_value", "LOCAL", """
                quantum update redistribute(ConsumerRole origin, ConsumerRole destination) {
                    origin.claim -> destination.claim : 1;
                }
                """, "redistribute;");
        compile(project);
        var service = (SppService) project.getDomain("consumer").getSppClass("Redistribute");
        String prologue = service.getQuantumExecutionRequirementStatement();
        assertTrue(prologue, prologue.contains("$qc0_claim = $q.selectPlay(\"ConsumerRole.claim\", false, new String[]{\"Position.outstanding\"}"));
        assertTrue(prologue, prologue.contains("$qc1_claim = $q.selectPlay(\"ConsumerRole.claim\", false, new String[]{\"Position.outstanding\"}"));
        assertTrue(service.getQuantumServiceMetadataMethod().contains("List.of(\"Position.outstanding\")"));
    }

    @Test public void changesProviderThroughAppAlone() throws Exception {
        var first = compile(project(PLAY, "quantum decimal")).getQuantumServiceMetadataMethod();
        var second = compile(project(ALTERNATE, "quantum decimal")).getQuantumServiceMetadataMethod();
        assertTrue(first.contains("Position.outstanding"));
        assertFalse(first.contains("Reserve.outstanding"));
        assertTrue(second.contains("Reserve.outstanding"));
        assertFalse(second.contains("Position.outstanding"));
    }

    @Test public void bindsPlayedReadKeysWithConstantsAndTakeMappings() throws Exception {
        var project = project(PLAY + "\n" + ALTERNATE, "quantum decimal");
        parseRead(project, "consumerRole.accountCode = \"sample\", consumerRole.currency = \"01\"");
        compile(project);
        assertEquals(Map.of("played.accountCode", "\"sample\"", "played.currency", "\"01\""), readSources(project));

        project = project(PLAY, "quantum decimal");
        parseRead(project, "FromInput, currencyInput.code = \"01\"");
        compile(project);
        assertEquals(Map.of("played.accountCode", "fromInput.getChosen()", "played.currency", "\"01\""), readSources(project));
    }

    @Test public void rejectsMissingDuplicateMistypedAndOverwidthPlayedReadSources() throws Exception {
        rejectsRead("FromInput", "missing source for currency");
        rejectsRead("FromInput, consumerRole.accountCode = \"sample\", consumerRole.currency = \"01\"",
                "duplicate source for accountCode");
        rejectsRead("FromInput, consumerRole.currency = 1", "type mismatch for currency");
        rejectsRead("FromInput, consumerRole.currency = \"001\"", "declared-width mismatch for currency");
    }

    @Test public void rejectsPlayedReadWhenAlternativesUseDifferentConsumerKeyFields() throws Exception {
        var project = project(PLAY + "\n" + ALTERNATE.replace("currency = currency", "alternateCurrency = currency"),
                "quantum decimal");
        parseRead(project, "FromInput, consumerRole.currency = \"01\"");
        assertReadDiagnostic(project, "requires the same primary-key fields for every APP play binding");
    }

    private void parseRead(SppProject project, String operands) throws Exception {
        parse(project, ".spp", """
                domain consumer;
                Role FromInput { String chosen; }
                Role CurrencyInput { String(2) code; }
                take FromInput as ConsumerRole { String accountCode = chosen; }
                take CurrencyInput as ConsumerRole { String currency = code; }
                Scenario readClaim(ConsumerRole played, FromInput fromInput) {
                    findConsumerRole by %s;
                }
                """.formatted(operands));
    }

    private Map<String, String> readSources(SppProject project) {
        var scenario = (SppService) project.getDomain("consumer").getSppClass("ReadClaim");
        var block = (ExecuteBlock) scenario.getServiceBody().getSppServiceCallList().get(0);
        var call = (SppServiceCall) block.getExecuteCallList().get(0);
        return call.getBoundReadKeys().stream().collect(Collectors.toMap(
                SppServiceCall.BoundReadKey::target, SppServiceCall.BoundReadKey::value));
    }

    private void rejectsRead(String operands, String diagnostic) throws Exception {
        var project = project(PLAY, "quantum decimal");
        parseRead(project, operands);
        assertReadDiagnostic(project, diagnostic);
    }

    private void assertReadDiagnostic(SppProject project, String diagnostic) {
        var errors = DomainDeploymentValidator.validate(project);
        assertTrue(errors.toString(), errors.isEmpty());
        errors = project.getDomain("consumer").validateAppDeclarations();
        assertTrue(errors.toString(), errors.stream().anyMatch(error -> error.startsWith(
                "Scenario readClaim by read binding for findConsumerRole ") && error.contains(diagnostic)));
    }

    @Test public void validatesEachAlternativeAndBothDirectionsOfQuantumMismatch() throws Exception {
        rejects(project(PLAY, "decimal"), "quantum/non-quantum");
        rejects(project(PLAY + "\n" + ALTERNATE.replace("accountCode = account", "accountCode = outstanding")
                .replace("claim = outstanding", "claim = account"), "quantum decimal"), "quantum/non-quantum");
        rejects(project(PLAY, "quantum long"), "type mismatch");
        rejects(project(PLAY, "quantum decimal(12,3)"), "scale mismatch");
        rejects(project(PLAY.replace("currency = currency;", ""), "quantum decimal"), "unmapped provider primary-key field");
        rejects(project(PLAY.replace("provider.Position", "missing.Position"), "quantum decimal"), "unknown provider domain");
        rejects(project(PLAY.replace("provider.Position", "provider.Missing"), "quantum decimal"), "unknown provider type");
        rejects(project(PLAY.replace("claim = outstanding;", ""), "quantum decimal"), "unmapped consumer quantum field");
    }

    @Test public void rejectsDistributedStoresOrBackendWithoutLocalEnlistment() throws Exception {
        String pending = "distributed cross-domain quantum transfer not yet supported (APP TCC pending)";
        rejects(project(PLAY, "quantum decimal", "other_value", "LOCAL"), pending);
        rejects(project(PLAY, "quantum decimal", "positions_value", "SAGA"), pending);
        var project = project(PLAY, "quantum decimal");
        project.getDomain("consumer").getRuleBlock().getAppPhysicalBackends().get(0)
                .putConfiguration("supportedTransactions", "saga,quantum");
        rejects(project, pending);
    }

    @Test public void rejectsProviderSideQuantumTake() throws Exception {
        var project = project("", "quantum decimal");
        parse(project, ".spp", """
                domain provider;
                Reference ConsumerRole from consumer.ConsumerRole {
                    String accountCode; String currency; quantum decimal claim;
                }
                take Position as ConsumerRole {
                    String accountCode = account; mapsame; decimal claim = outstanding;
                }
                """);
        rejects(project, "cross-domain quantum roles require APP play");
    }

    private SppService compile(SppProject project) {
        var errors = DomainDeploymentValidator.validate(project);
        assertTrue(errors.toString(), errors.isEmpty());
        var domain = project.getDomain("consumer");
        errors = domain.validateAppDeclarations();
        assertTrue(errors.toString(), errors.isEmpty());
        return (SppService) domain.getSppClass("MoveFunds");
    }

    private void rejects(SppProject project, String diagnostic) {
        var errors = DomainDeploymentValidator.validate(project);
        assertTrue(errors.toString(), errors.stream().anyMatch(error -> error.contains(diagnostic)));
    }
}
