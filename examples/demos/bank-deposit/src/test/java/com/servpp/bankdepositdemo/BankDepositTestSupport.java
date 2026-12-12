package com.servpp.bankdepositdemo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.test.GeneratedApp;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;

/** Test-only input preparation and invocation. All bank rules execute in generated services. */
final class BankDepositTestSupport implements AutoCloseable {
    final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    final GeneratedApp runtime;
    final String previousUrl;
    final String previousLedgerUrl;
    BankDepositTestSupport() {
        this(2000);
    }
    BankDepositTestSupport(int lockTimeoutMillis) {
        this("jdbc:h2:mem:bankdeposit_acceptance_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=" + lockTimeoutMillis,
                "jdbc:h2:mem:bankdeposit_ledger_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=" + lockTimeoutMillis);
    }
    BankDepositTestSupport(String url, String ledgerUrl) {
        previousUrl = System.getProperty("spp.bankdeposit.datasource-url");
        previousLedgerUrl = System.getProperty("spp.bankdeposit.testing.ledger-url");
        System.setProperty("spp.bankdeposit.testing.ledger-url", ledgerUrl);
        System.setProperty("spp.bankdeposit.datasource-url", url);
        GeneratedApp.reset();
        runtime = GeneratedApp.boot(new DriverManagerJdbcDataSource("org.h2.Driver", url, null, null), mapper);
        runtime.enableExampleFaults();
        com.servpp.service.runtime.runtime.install("bankDeposit");
    }
    Object request(String service, Map<String, ?> input) throws Exception {
        Class<?> type = Class.forName("com.servpp.bankdeposit.generated.bankdeposit.model." + Character.toUpperCase(service.charAt(0)) + service.substring(1) + "Request");
        Object request = mapper.convertValue(input, type);
        for (String name : GeneratedApp.participantNames("bankdeposit", service)) {
            var setter = Arrays.stream(type.getMethods()).filter(m -> m.getName().equalsIgnoreCase("set" + name) && m.getParameterCount() == 1).findFirst().orElseThrow();
            var getter = Arrays.stream(type.getMethods()).filter(m -> m.getName().equalsIgnoreCase("get" + name) && m.getParameterCount() == 0).findFirst().orElseThrow();
            Object participant = getter.invoke(request);
            if (participant == null) { participant = List.class.isAssignableFrom(setter.getParameterTypes()[0]) ? new ArrayList<>() : setter.getParameterTypes()[0].getConstructor().newInstance(); setter.invoke(request, participant); }
            defaults(participant, Collections.newSetFromMap(new IdentityHashMap<>()));
        }
        return request;
    }
    private void defaults(Object value, Set<Object> visited) throws Exception {
        if (value == null || !visited.add(value)) return;
        if (value instanceof Iterable<?> collection) { for (Object item : collection) defaults(item, visited); return; }
        if (!value.getClass().getPackageName().contains("generated.bankdeposit.model")) return;
        for (var setter : value.getClass().getMethods()) {
            if (!setter.getName().startsWith("set") || setter.getName().length() < 4 || !Character.isUpperCase(setter.getName().charAt(3)) || setter.getParameterCount() != 1) continue;
            var getter = value.getClass().getMethod("get" + setter.getName().substring(3));
            Object existing = getter.invoke(value); Class<?> type = setter.getParameterTypes()[0];
            if (existing != null) { defaults(existing, visited); continue; }
            Object initial = type == BigDecimal.class ? BigDecimal.ZERO : type == BigInteger.class ? BigInteger.ZERO : type == Integer.class ? 0 : type == Long.class ? 0L : type == Double.class ? 0d : type == Boolean.class ? false : type == String.class ? "" : type.isEnum() ? type.getEnumConstants()[0] : null;
            if (initial != null) setter.invoke(value, initial);
        }
    }
    JsonNode execute(String service, Object request) {
        com.servpp.service.runtime.BusinessChecks.restoreScenarioResult(null);
        runtime.execute("bankdeposit." + service, request);
        var checked = com.servpp.service.runtime.BusinessChecks.scenarioResult();
        if (!checked.passed()) throw new IllegalStateException(checked.code());
        return mapper.valueToTree(request);
    }
    JsonNode call(String service, Map<String, ?> input) throws Exception { return execute(service, request(service, input)); }
    JsonNode readAccounts() throws Exception {
        return readAccounts("ACCOUNT-001", "CASH-001");
    }
    JsonNode readAccounts(String account, String settlement) throws Exception {
        return readAccounts(account, settlement, Map.of());
    }
    JsonNode readAccounts(String account, String settlement, Map<String, ?> overrides) throws Exception {
        Map<String, Object> participants = new LinkedHashMap<>();
        for (String role : List.of("depositAccount", "accountEligibility", "depositAccrualState"))
            participants.put(role, Map.of("accountNumber", account));
        participants.put("cashSettlementAccount", Map.of("accountNumber", settlement));
        participants.put("interestIncomeAccount", Map.of("accountNumber", "BANK-INTEREST"));
        participants.put("collectionInterestIncomeAccount", Map.of("accountNumber", "BANK-COLLECTION"));
        participants.put("principalRecoveryAccount", Map.of("accountNumber", "BANK-PRINCIPAL"));
        participants.putAll(overrides);
        return call("readDepositAccount", participants);
    }
    @Override public void close() {
        GeneratedApp.reset();
        if (previousUrl == null) System.clearProperty("spp.bankdeposit.datasource-url"); else System.setProperty("spp.bankdeposit.datasource-url", previousUrl);
        if (previousLedgerUrl == null) System.clearProperty("spp.bankdeposit.testing.ledger-url"); else System.setProperty("spp.bankdeposit.testing.ledger-url", previousLedgerUrl);
    }
}
