package com.servpp.generator.openapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.generator.GeneratorUtil;
import com.servpp.service.repository.*;
import com.servpp.service.runtime.*;
import com.servpp.service.transaction.*;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.util.*;
import javax.tools.ToolProvider;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;
import org.openapitools.codegen.DefaultGenerator;
import org.openapitools.codegen.config.CodegenConfigurator;
import static org.junit.Assert.*;

/** A field with one lower-case letter before an upper-case one (cProduct, aFound) is the JavaBeans naming edge case:
 *  the model accessors must be the ones the generated service and the runtime derive (getCProduct, setAFound). */
public class AccessorNamingGenerationTest {
    @Test public void modelAccessorsMatchTheNamesTheGeneratedServiceCallsAndTheRepositoryRoundTrips() throws Exception {
        Path source = Files.createTempDirectory("accessor-source"), root = Files.createTempDirectory("accessor-generated");
        Files.writeString(source.resolve("acc.spp"), """
                domain acc;
                Entity Account { String(20) accountNumber; String(20) cProduct; int aFound; int total; }
                atomic calculate bump(Account) {
                    account.aFound = account.aFound + 1;
                    account.total = account.aFound;
                    account.cProduct = BLANK;
                }
                """);
        Files.writeString(source.resolve("acc.app"), "domain acc;\ntables entities { table ACCOUNTS(Account) { primarykey(Account.accountNumber); } }\n");
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated");
        String service = Files.readString(root.resolve("java/generated/acc/service/SimpleBump.java"));
        assertTrue(service, service.contains("Account.getAFound()") && service.contains("Account.setCProduct("));
        var config = new CodegenConfigurator().setGeneratorName("spring").setInputSpec(root.resolve("yaml/acc.spp.yaml").toString())
                .setOutputDir(root.resolve("client").toString()).setModelPackage("generated.acc.model")
                .setTemplateDir(root.resolve("yaml/JavaSpring").toString()).setValidateSpec(false)
                .addAdditionalProperty("useSpringBoot3", true).addAdditionalProperty("useBeanValidation", false)
                .addAdditionalProperty("annotationLibrary", "none").addAdditionalProperty("documentationProvider", "none")
                .addAdditionalProperty("openApiNullable", false).addAdditionalProperty("hideGenerationTimestamp", true)
                .setGlobalProperties(Map.of("models", "", "modelTests", "false", "modelDocs", "false"));
        new DefaultGenerator().opts(config.toClientOptInput()).generate();
        Path classes = Files.createDirectory(root.resolve("classes"));
        List<String> args = new ArrayList<>(List.of("-classpath", System.getProperty("java.class.path"), "-d", classes.toString()));
        try (var files = Files.walk(root.resolve("client/src/main/java"))) { files.filter(p -> p.toString().endsWith(".java")).forEach(p -> args.add(p.toString())); }
        if (Files.isDirectory(root.resolve("java/generated/acc/model"))) { try (var files = Files.walk(root.resolve("java/generated/acc/model"))) { files.filter(p -> p.toString().endsWith(".java")).forEach(p -> args.add(p.toString())); } }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new)));
        // Compile the actual TableOps class as well as the public model.
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-classpath", classes + java.io.File.pathSeparator + System.getProperty("java.class.path"),
                "-d", classes.toString(), root.resolve("java/generated/acc/repo/AccountTable.java").toString()));
        try (var loader = new URLClassLoader(new java.net.URL[]{classes.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> type = loader.loadClass("generated.acc.model.Account");
            for (String name : List.of("getCProduct", "getAFound", "getTotal")) assertNotNull(name, type.getMethod(name));
            for (String name : List.of("getcProduct", "getaFound")) assertThrows(NoSuchMethodException.class, () -> type.getMethod(name));
            // Unquoted names fold to lower case on PostgreSQL. A mapper reads the quoted schema names.
            var folded = new JdbcDataSource();
            folded.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
            var table = ((TableOps) loader.loadClass("generated.acc.repo.AccountTable").getConstructor().newInstance())
                    .attach(null, "snapshots");
            try (var connection = folded.getConnection(); var sql = connection.createStatement()) {
                for (String ddl : table.ddl(true)) sql.execute(ddl);
                sql.executeUpdate("insert into \"ACCOUNTS\" (\"ACCOUNTNUMBER\", \"CPRODUCT\") values ('X', 'A')");
                assertEquals(1, table.rowsByKey(connection, List.of("X"), false).size());
                var update = new NativeUpdate("ACCOUNTS", List.of(new NativeUpdate.Value("cProduct", "B")),
                        List.of(new NativeUpdate.Value("accountNumber", "X")), Set.of("cProduct"), 0L);
                try (var statement = connection.prepareStatement(update.sql())) {
                    int index = 1;
                    for (var value : update.parameters()) statement.setObject(index++, value.value());
                    assertEquals(1, statement.executeUpdate());
                }
                try (var rows = sql.executeQuery("select \"CPRODUCT\" from \"ACCOUNTS\" where \"ACCOUNTNUMBER\" = 'X'")) {
                    assertTrue(rows.next());
                    assertEquals("B", rows.getString(1));
                }
            }
            var mapper = new ObjectMapper();
            var ds = new JdbcDataSource(); ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
            Properties properties = new Properties();
            try (var in = Files.newInputStream(root.resolve("resources/META-INF/spp/app-ddl.properties"))) { properties.load(in); }
            var catalog = AppDdlCatalog.fromProperties(properties);
            try (var c = ds.getConnection(); var st = c.createStatement()) { for (var t : catalog.tables()) for (String d : com.servpp.generator.RepositoryDdl.statements(t, catalog)) st.execute(d); }
            var repository = new JdbcObjectRepository(new JdbcObjectSnapshotStore(ds, value -> mapper.valueToTree(value).toString()), mapper).useAppDdlCatalog(catalog);
            Object account = type.getConstructor().newInstance();
            type.getMethod("setAccountNumber", String.class).invoke(account, "A");
            type.getMethod("setCProduct", String.class).invoke(account, "P1");
            type.getMethod("setAFound", Integer.class).invoke(account, 7);
            DeclaredTransactionContext.execute(TransactionMode.LOCAL, () -> repository.executeInTransaction(() -> repository.insert("Account", "A", account)));
            Object loaded = repository.require("Account", "A", type);
            assertEquals("P1", type.getMethod("getCProduct").invoke(loaded));
            assertEquals(7, type.getMethod("getAFound").invoke(loaded));
            assertEquals("P1", mapper.readTree(mapper.writeValueAsString(loaded)).get("cProduct").asText());
        }
    }
}
