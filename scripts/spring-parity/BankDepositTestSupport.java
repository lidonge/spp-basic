package com.servpp.bankdepositdemo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servpp.generated.Application;
import java.lang.reflect.InvocationTargetException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

final class BankDepositTestSupport implements AutoCloseable {
    final ObjectMapper mapper;
    private final ConfigurableApplicationContext spring;
    private final String url;
    private final String user;
    private final String password;

    BankDepositTestSupport() {
        this(false);
    }

    BankDepositTestSupport(int timeout) {
        this("jdbc:h2:mem:bank_spring_" + UUID.randomUUID() + ";LOCK_TIMEOUT=" + timeout, false);
    }

    BankDepositTestSupport(boolean web) {
        this("jdbc:h2:mem:bank_spring_" + UUID.randomUUID(), web);
    }

    BankDepositTestSupport(String nativeUrl) {
        this(nativeUrl, false);
    }

    BankDepositTestSupport(String nativeUrl, String ledgerUrl) {
        this(nativeUrl, false);
    }

    private BankDepositTestSupport(String nativeUrl, boolean web) {
        String pg = System.getenv("SPP_VERIFY_PG_URL");
        user = pg == null ? "sa" : System.getenv().getOrDefault("SPP_VERIFY_PG_USER", "postgres");
        password = pg == null ? "" : System.getenv("SPP_VERIFY_PG_PASSWORD");
        url = pg == null || nativeUrl.startsWith("jdbc:postgresql:") ? nativeUrl : schema(pg, user, password);
        boolean init;
        try (var connection = connection();
             var tables = connection.getMetaData().getTables(null, connection.getSchema(), "DEPOSIT_ACCOUNTS",
                     new String[]{"TABLE"})) {
            init = !tables.next();
        } catch (java.sql.SQLException failure) {
            throw new IllegalStateException(failure);
        }
        spring = new SpringApplicationBuilder(Application.class, SpringFaults.Configuration.class)
                .web(web ? WebApplicationType.SERVLET : WebApplicationType.NONE).properties(Map.of(
                        "spring.datasource.url", url, "spring.datasource.username", user,
                        "spring.datasource.password", password, "spp.web-startup.enabled", "false",
                        "spring.main.banner-mode", "off", "logging.level.root", "ERROR", "server.port", "0"))
                .run("--spring.sql.init.mode=" + (init ? "always" : "never"));
        mapper = spring.getBean(ObjectMapper.class);
    }

    int port() {
        return ((org.springframework.boot.web.context.WebServerApplicationContext) spring).getWebServer().getPort();
    }

    private static final ThreadLocal<Boolean> REPLAY = ThreadLocal.withInitial(() -> false);

    static boolean wasReplay() {
        return REPLAY.get();
    }

    JsonNode remote(String name, Map<String, ?> input, String caller, String serial) throws Exception {
        var type = requestType(name);
        var body = mapper.convertValue(request(name, input), type);
        var controller = spring.getBean(Class.forName(entryClass(name) + "Controller"));
        var http = new org.springframework.mock.web.MockHttpServletRequest();
        http.addHeader("X-SPP-Request-Serial", serial);
        http.setUserPrincipal(() -> caller);
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        REPLAY.set(false);
        try {
            var method = controller.getClass().getMethod(name, type, jakarta.servlet.http.HttpServletRequest.class,
                    jakarta.servlet.http.HttpServletResponse.class);
            JsonNode reply = mapper.valueToTree(method.invoke(controller, body, http, response));
            REPLAY.set(reply.path("replayed").asBoolean());
            return reply.path("participants");
        } catch (InvocationTargetException failure) {
            throw new IllegalStateException(failure.getCause().getMessage(), failure.getCause());
        }
    }

    static String restartUrl(java.nio.file.Path location) {
        String pg = System.getenv("SPP_VERIFY_PG_URL");
        if (pg == null) return "jdbc:h2:file:" + location + ";DB_CLOSE_DELAY=-1;WRITE_DELAY=0";
        return schema(pg, System.getenv().getOrDefault("SPP_VERIFY_PG_USER", "postgres"),
                System.getenv("SPP_VERIFY_PG_PASSWORD"));
    }

    private static String schema(String pg, String user, String password) {
        String schema = "spp_bank_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(pg, user, password); var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
        } catch (java.sql.SQLException failure) {
            throw new IllegalStateException(failure);
        }
        return pg + (pg.contains("?") ? "&" : "?") + "currentSchema=" + schema;
    }

    Connection connection() throws java.sql.SQLException {
        var connection = DriverManager.getConnection(url, user, password);
        if (!url.startsWith("jdbc:postgresql:")) return connection;
        return (Connection) java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    Object result = invokeSql(connection, method, args);
                    if (result instanceof java.sql.Statement statement && method.getName().equals("createStatement"))
                        return java.lang.reflect.Proxy.newProxyInstance(java.sql.Statement.class.getClassLoader(),
                                new Class<?>[] {java.sql.Statement.class}, (p, m, a) -> invokeSql(statement, m, a));
                    return result;
                });
    }

    private static Object invokeSql(Object target, java.lang.reflect.Method method, Object[] arguments) throws Throwable {
        if (arguments != null && arguments.length > 0 && arguments[0] instanceof String sql
                && (method.getName().startsWith("execute") || method.getName().equals("prepareStatement"))) {
            var words = java.util.regex.Pattern.compile("'(?:''|[^'])*'|\"[^\"]*\"|[A-Za-z_][A-Za-z_0-9]*").matcher(sql);
            arguments[0] = words.replaceAll(match -> {
                String identifier = match.group().toUpperCase(java.util.Locale.ROOT);
                return BANK_IDENTIFIERS.contains(identifier)
                        ? java.util.regex.Matcher.quoteReplacement("\"" + identifier + "\"") : match.group();
            });
        }
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private static final java.util.Set<String> BANK_IDENTIFIERS = bankIdentifiers();

    private static java.util.Set<String> bankIdentifiers() {
        try (var source = BankDepositTestSupport.class.getResourceAsStream("/schema.sql")) {
            String schema = new String(source.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            return java.util.regex.Pattern.compile("\"([A-Z_][A-Z_0-9]*)\"").matcher(schema).results()
                    .map(match -> match.group(1)).collect(java.util.stream.Collectors.toUnmodifiableSet());
        } catch (java.io.IOException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    Object request(String name, Map<String, ?> input) {
        ObjectNode request = mapper.valueToTree(input);
        try {
            var type = requestType(name);
            var decoded = mapper.convertValue(request, type);
            for (var field : type.getRecordComponents()) {
                if (field.getName().equals("appHeader")) continue;
                Object value = fieldValue(field, decoded);
                defaults(value, Collections.newSetFromMap(new IdentityHashMap<>()));
                request.set(field.getName(), mapper.valueToTree(value));
            }
        } catch (ClassNotFoundException atomic) {
            // Native acceptance invokes a test-only calculation entry separately.
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
        return request;
    }

    private static Class<?> requestType(String name) throws ClassNotFoundException {
        return Class.forName(entryClass(name) + "Service$" + typeName(name) + "Request");
    }

    private static String entryClass(String name) {
        return "com.servpp.generated.bankdeposit." + typeName(name);
    }

    private static String typeName(String name) {
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    private static Object fieldValue(java.lang.reflect.RecordComponent field, Object input) throws ReflectiveOperationException {
        Object value = field.getAccessor().invoke(input);
        if (value != null) return value;
        return List.class.isAssignableFrom(field.getType()) ? new ArrayList<>() : field.getType().getConstructor().newInstance();
    }

    private void defaults(Object value, java.util.Set<Object> visited) throws ReflectiveOperationException {
        if (value == null || !visited.add(value)) return;
        if (value instanceof Iterable<?> collection) {
            for (Object item : collection) defaults(item, visited);
            return;
        }
        if (!value.getClass().getPackageName().equals("com.servpp.generated.bankdeposit")) return;
        for (var setter : value.getClass().getMethods()) {
            if (!setter.getName().startsWith("set") || setter.getName().length() < 4 || setter.getParameterCount() != 1
                    || setter.getName().startsWith("setSpp")) continue;
            var getter = value.getClass().getMethod("get" + setter.getName().substring(3));
            Object existing = getter.invoke(value);
            if (existing != null) {
                defaults(existing, visited);
                continue;
            }
            Class<?> type = setter.getParameterTypes()[0];
            Object initial = type == java.math.BigDecimal.class ? java.math.BigDecimal.ZERO
                    : type == java.math.BigInteger.class ? java.math.BigInteger.ZERO : type == Integer.class ? 0
                    : type == Long.class ? 0L : type == Double.class ? 0d : type == Boolean.class ? false
                    : type == String.class ? "" : type.isEnum() ? type.getEnumConstants()[0] : null;
            if (initial != null) setter.invoke(value, initial);
        }
    }

    JsonNode call(String name, Map<String, ?> input) throws Exception {
        return execute(name, request(name, input));
    }

    JsonNode execute(String name, Object request) throws Exception {
        REPLAY.set(false);
        Class<?> type;
        try {
            type = requestType(name);
        } catch (ClassNotFoundException failure) {
            throw new IllegalStateException("P0-b scenario entry required", failure);
        }
        var data = (ObjectNode) request;
        var decoded = mapper.convertValue(data, type);
        var arguments = new ArrayList<>();
        var types = new ArrayList<Class<?>>();
        var names = new ArrayList<String>();
        for (var field : type.getRecordComponents()) {
            if (field.getName().equals("appHeader")) continue;
            Object value = fieldValue(field, decoded);
            names.add(field.getName());
            types.add(field.getType());
            arguments.add(value);
        }
        try {
            var service = type.getDeclaringClass();
            var result = service.getMethod(name, types.toArray(Class<?>[]::new))
                    .invoke(spring.getBean(service), arguments.toArray());
            data.setAll((ObjectNode) mapper.valueToTree(result));
        } catch (InvocationTargetException failure) {
            var returned = mapper.createObjectNode();
            for (int i = 0; i < arguments.size(); i++) returned.set(names.get(i), mapper.valueToTree(arguments.get(i)));
            if (java.util.stream.StreamSupport.stream(returned.spliterator(), false)
                    .anyMatch(value -> value.path("resultInfo").path("status").asText().equals("FAILED")))
                data.setAll(returned);
            if (failure.getCause() instanceof IllegalStateException state) throw state;
            if (failure.getCause() instanceof RuntimeException error)
                throw new IllegalStateException(error.getMessage(), error);
            throw new AssertionError(failure.getCause());
        }
        return data.deepCopy();
    }

    void atomic(String qualified, Object request) throws Exception {
        String name = qualified.substring(qualified.indexOf('.') + 1);
        var method = java.util.Arrays.stream(Class.forName("com.servpp.generated.bankdeposit.DepositKernelRules").getDeclaredMethods())
                .filter(candidate -> candidate.getName().equals(name) && candidate.getParameterCount() > 0
                        && candidate.getParameterTypes()[1] == java.util.Set.class)
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Atomic calculation required"));
        var input = (ObjectNode) request;
        var arguments = new ArrayList<>();
        var keys = new ArrayList<String>();
        arguments.add(spring.getBean(com.servpp.generated.InvocationTrace.class));
        arguments.add(Collections.newSetFromMap(new IdentityHashMap<>()));
        for (var parameter : java.util.Arrays.copyOfRange(method.getParameters(), 2, method.getParameterCount())) {
            keys.add(parameter.getName());
            JsonNode fact = input.path(parameter.getName());
            arguments.add(fact.isMissingNode() ? parameter.getType().getConstructor().newInstance()
                    : mapper.treeToValue(fact, parameter.getType()));
        }
        for (Object argument : arguments.subList(2, arguments.size()))
            defaults(argument, Collections.newSetFromMap(new IdentityHashMap<>()));
        method.setAccessible(true);
        method.invoke(null, arguments.toArray());
        for (int i = 0; i < keys.size(); i++) input.set(keys.get(i), mapper.valueToTree(arguments.get(i + 2)));
    }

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
        spring.close();
    }
}
