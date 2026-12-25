package com.servpp.generator.openapi;

import static org.junit.Assert.assertEquals;

import com.servpp.calc.CanonicalJson;
import com.servpp.generator.GeneratorUtil;
import com.servpp.lang.models.PushGroupProjection;
import com.servpp.lang.models.SppDomain;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * The push group projection of the hosted-members program (no array parameter) is byte for byte what it was before
 * array parameters were added: the hash below was taken from the projection of the unchanged generator.
 */
public class HostedMembersProjectionBytesTest {
    static final String BEFORE = "254b9456def5f6935dd6ed24aacc36e3978367f9a5c53a55babb619829a10e65";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void theProjectionWithoutArraysIsUnchanged() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = Files.createDirectory(root.resolve("source"));
        for (String name : new String[]{"book.spp", "book.app", "book.phy"})
            try (var input = getClass().getResourceAsStream("/hosted-members/" + name)) { Files.copy(input, source.resolve(name)); }
        var inspected = new AtomicReference<SppDomain>();
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated", null,
                project -> inspected.set(project.getDomain("book")));
        assertEquals(BEFORE, CanonicalJson.hash(CanonicalJson.encode(PushGroupProjection.describe(inspected.get()))));
    }
}
