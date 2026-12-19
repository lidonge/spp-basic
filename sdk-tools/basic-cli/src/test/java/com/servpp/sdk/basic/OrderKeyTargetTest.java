package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class OrderKeyTargetTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void headerlessOrderKeyGuardsTheServiceOnBothTargets() throws Exception {
        Path fixture = Path.of("src/test/resources/order-key");
        Path out = temporary.getRoot().toPath();
        String src = fixture.resolve("src").toString();
        Main.run(new String[]{"generate", "--source", src, "--package", "org.example.stock",
                "--environment", "develop", "--output", out.resolve("native").toString()});
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", src,
                "--tests", fixture.resolve("tests").toString(), "--package", "org.example.stock",
                "--environment", "develop", "--out", out.resolve("spring").toString()});
        assertFalse(Files.exists(out.resolve("spring/src/main/java/org/example/stock/SppCollectionSettlement.java")));
        for (String path : new String[]{"native/src/main/java/org/example/stock/orders/service/SimpleReceive.java",
                "spring/src/main/java/org/example/stock/orders/ReceiveService.java"}) {
            String service = Files.readString(out.resolve(path));
            assertTrue(service, service.contains("LocalOrderKeys.begin("));
            assertTrue(service, service.contains("\"orders.receive\""));
            assertTrue(service, service.contains("\"ALREADY_RECEIVED\""));
            assertTrue(service, service.contains("\"P3D\""));
            assertTrue(service, service.contains("getReference()"));
            assertFalse(service, service.contains("BusinessIdempotencyManager.executeScenario("));
        }
    }
}
