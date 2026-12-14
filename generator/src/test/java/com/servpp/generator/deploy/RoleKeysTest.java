package com.servpp.generator.deploy;

import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class RoleKeysTest {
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
