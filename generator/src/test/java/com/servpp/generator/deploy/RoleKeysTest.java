package com.servpp.generator.deploy;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class RoleKeysTest {
    @org.junit.Rule public final org.junit.rules.TemporaryFolder temp = new org.junit.rules.TemporaryFolder();

    public static final class Payment extends com.servpp.service.ngr.TestModel {
        public String accountId;
        public String status;
        public String due;
    }

    @Test public void identityFallbackFindsTheFirstArgumentWithACompleteKey() throws Exception {
        var ddl = new java.util.Properties();
        ddl.setProperty("tables", "PAYMENT");
        ddl.setProperty("table.PAYMENT.category", "entities");
        ddl.setProperty("table.PAYMENT.businessType", "Payment");
        ddl.setProperty("table.PAYMENT.indexNames", "byAccount,byDue");
        ddl.setProperty("table.PAYMENT.index.byAccount.paths", "Payment.accountId");
        ddl.setProperty("table.PAYMENT.index.byDue.paths", "Payment.status,Payment.due");
        var catalog = com.servpp.service.runtime.AppDdlCatalog.fromProperties(ddl);
        var root = temp.getRoot().toPath();
        var source = root.resolve("Keys.java");
        java.nio.file.Files.writeString(source, "public class Keys { "
                + new IdentityEmitter(catalog, new java.util.Properties()).methods()
                + "public static Object resolve(Object[] args) { return identity(\"Payment\", args).orElseThrow(); }}");
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, source.toString()));
        try (var loader = new java.net.URLClassLoader(new java.net.URL[]{root.toUri().toURL()}, getClass().getClassLoader())) {
            var method = loader.loadClass("Keys").getMethod("resolve", Object[].class);
            var incomplete = new Payment();
            incomplete.accountId = " ";
            incomplete.status = "OPEN";
            var chosen = new Payment();
            chosen.status = "PAID";
            chosen.due = "2026-12-14";
            var later = new Payment();
            later.accountId = "later";
            var key = (com.servpp.service.repository.RepositoryHydratingServiceProxy.RoleIdentity)
                    method.invoke(null, (Object) new Object[]{null, incomplete, "unrelated", chosen, later});
            assertEquals(java.util.List.of("PAID", "2026-12-14"), key.keyValues());
        }
    }

    @Test public void identityFallbackFollowsDeclaredIndexOrder() {
        var ddl = new java.util.Properties();
        ddl.setProperty("tables", "PAYMENT");
        ddl.setProperty("table.PAYMENT.category", "entities");
        ddl.setProperty("table.PAYMENT.businessType", "Payment");
        ddl.setProperty("table.PAYMENT.index.byAccount.paths", "Payment.accountId");
        ddl.setProperty("table.PAYMENT.index.byDue.paths", "Payment.status,Payment.due");
        for (String order : java.util.List.of("byAccount,byDue", "byDue,byAccount")) {
            ddl.setProperty("table.PAYMENT.indexNames", order);
            var catalog = com.servpp.service.runtime.AppDdlCatalog.fromProperties(ddl);
            var code = new IdentityEmitter(catalog, new java.util.Properties()).methods();
            int account = code.indexOf("\"accountId\""), due = code.indexOf("\"status\"");
            assertTrue(code, account >= 0 && due >= 0);
            assertEquals(order.startsWith("byAccount"), account < due);
        }
    }

    private void parse(ByteArrayInputStream input) throws Exception {
        var properties = new java.util.Properties();
        properties.load(input);
        new RoleKeys().parse(properties);
    }

    @Test
    public void generatedRoleParticipantBooleanPropertiesFailFastOnInvalidValues() {

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> parse(new ByteArrayInputStream(
                        ("roleParticipant.count=1\n"
                                + "roleParticipant.0.roleType=Inventory\n"
                                + "roleParticipant.0.performerTypes=Store,Goods\n"
                                + "roleParticipant.0.complete=maybe\n")
                                .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated APP semantic migration catalog roleParticipant.0.complete"
                        + " must be true or false, but was maybe"));
    }

    @Test
    public void generatedRoleParticipantCountsFailFastOnNegativeValues() {

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> parse(new ByteArrayInputStream(
                        "roleParticipant.count=-1\n".getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated APP semantic migration catalog roleParticipant.count"
                        + " must be non-negative, but was -1"));
    }

    @Test
    public void generatedRoleParticipantPerformerCountMustMatchTypes() {

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> parse(new ByteArrayInputStream(
                        ("roleParticipant.count=1\n"
                                + "roleParticipant.0.roleType=Inventory\n"
                                + "roleParticipant.0.performerTypes=Store,Goods\n"
                                + "roleParticipant.0.performerCount=1\n")
                                .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated APP semantic migration catalog roleParticipant.0.performerCount"
                        + " must match performerTypes size 2, but was 1"));
    }

    @Test
    public void generatedRoleParticipantJointFlagMustMatchPerformerCount() {

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> parse(new ByteArrayInputStream(
                        ("roleParticipant.count=1\n"
                                + "roleParticipant.0.roleType=Inventory\n"
                                + "roleParticipant.0.performerTypes=Store,Goods\n"
                                + "roleParticipant.0.performerCount=2\n"
                                + "roleParticipant.0.jointPerformer=false\n")
                                .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated APP semantic migration catalog roleParticipant.0.jointPerformer"
                        + " must be true when performerCount is 2, but was false"));
    }



    @Test
    public void roleParticipantCatalogRejectsPerformerCountMismatch() {

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> parse(new ByteArrayInputStream(("roleParticipant.count=1\n"
                        + "roleParticipant.0.roleType=Inventory\n"
                        + "roleParticipant.0.performerTypes=Store,Goods\n"
                        + "roleParticipant.0.performerCount=1\n"
                        + "roleParticipant.0.jointPerformer=true\n")
                        .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated APP semantic migration catalog roleParticipant.0.performerCount"
                        + " must match performerTypes size 2, but was 1"));
    }

    @Test
    public void roleParticipantCatalogRejectsInvalidJointPerformerFlag() {

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> parse(new ByteArrayInputStream(("roleParticipant.count=1\n"
                        + "roleParticipant.0.roleType=Inventory\n"
                        + "roleParticipant.0.performerTypes=Store,Goods\n"
                        + "roleParticipant.0.performerCount=2\n"
                        + "roleParticipant.0.jointPerformer=maybe\n")
                        .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "roleParticipant.0.jointPerformer must be true or false, but was maybe"));
    }
}
