package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertTrue;

public class TsCollectionBoundsEmitTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void bindsBoundsToTheMemberOfEachTransferLeg() throws Exception {
        Path source = Path.of("src", "test", "resources", "ts-collection-bounds").toAbsolutePath();
        Path output = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--tests", source.toString(), "--out", output.toString()});
        String service = Files.readString(output.resolve("src/service.ts"));
        assertTrue(service, service.contains("maximum: multiply(decimal($local_bucket.capacity), decimal(\"10\"))"));
        assertTrue(service, service.contains("maximum: $local_bucket.capacity"));
    }
}
