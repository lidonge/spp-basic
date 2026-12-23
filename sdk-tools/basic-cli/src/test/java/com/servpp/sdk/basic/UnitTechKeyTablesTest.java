package com.servpp.sdk.basic;

import com.servpp.generator.GeneratorUtil;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppService;
import com.servpp.lang.test.SppTestCompiler;
import com.servpp.service.repository.TableOps;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * The Spring and TypeScript test emitters decide which participants get a unit-test key, and what the key column holds,
 * from the APP tables; the native runner from the generated tables ({@code TableOps.platformKeyColumns}). Both must give
 * the same answer for every table: checked against the generated tables of a set of table shapes, the petstore demo and
 * the shop of the unit-techkey suites.
 */
public class UnitTechKeyTablesTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final Path SHAPES = Path.of("src", "test", "resources", "unit-techkey-tables").toAbsolutePath();
    private static final Path PETSTORE = Path.of("..", "..", "examples", "demos", "petstore", "src", "main", "spp").toAbsolutePath().normalize();

    @Test public void theEmittersSeeTheTableShapesAsTheGeneratedTablesDo() throws Exception {
        var compared = compare(SHAPES, "testing");
        var keyed = new TreeMap<String, TableOps.PlatformKey>();
        compared.forEach((type, columns) -> { if (!columns.isEmpty()) keyed.put(type, columns.getFirst()); });
        assertEquals(compared.toString(), Map.of(
                "Plain", new TableOps.PlatformKey("plainRowId", false, 50),
                "Narrow", new TableOps.PlatformKey("narrowRowId", false, 1),
                "Pair", new TableOps.PlatformKey("pairRowId", false, 2),
                "Counted", new TableOps.PlatformKey("countedRowNo", true, Integer.MAX_VALUE),
                "Noted", new TableOps.PlatformKey("notedRowId", false, 50),
                "Independent", new TableOps.PlatformKey("independentRowId", false, 50)), keyed);
        for (String unkeyed : List.of("Owner", "Owned", "Business", "Composite"))
            assertTrue(unkeyed + " " + compared, compared.containsKey(unkeyed) && compared.get(unkeyed).isEmpty());
    }

    @Test public void theEmittersSeeThePetstoreTablesAsTheGeneratedTablesDo() throws Exception {
        var compared = compare(PETSTORE, "develop");
        assertEquals(compared.toString(), List.of(new TableOps.PlatformKey("merchantRowId", false, 50)), compared.get("Merchant"));
        assertTrue(compared.toString(), compared.size() > 10);
    }

    @Test public void theEmittersSeeTheShopRolesPlayedByAnotherDomainAsTheGeneratedTablesDo() throws Exception {
        var compared = compare(UnitTechKeyNativeTest.fixture(), "testing");
        assertEquals(compared.toString(), List.of(new TableOps.PlatformKey("merchantRowId", false, 50)), compared.get("Merchant"));
        assertEquals(compared.toString(), List.of(new TableOps.PlatformKey("partnerRowId", false, 1)), compared.get("Partner"));
        assertEquals(compared.toString(), List.of(), compared.get("Buyer"));
    }

    /**
     * A service that reads the identity field of a keyed participant sees it as on native (unset): the test key is not
     * written into it. Spring and TypeScript have no unit dispatch for such a service yet, so this is checked here.
     */
    @Test public void theTestKeyIsNotWrittenIntoAnIdentityFieldTheServiceReads() throws Exception {
        var project = compile(UnitTechKeyNativeTest.fixture(), "testing");
        var shop = project.getSppDomainMap().get("shop");
        var suite = SppTestCompiler.parse("service-reads.spptest",
                Files.readString(UnitTechKeyNativeTest.fixture().resolve("service-reads.spptest")));
        var target = new SpringTestEmitter.UnitTestKeys.Target() {
            @Override public String identity(SpringTestEmitter.UnitTestKeys.Keyed keyed) { return "customerNumber"; }
            @Override public String given(SpringTestEmitter.UnitTestKeys.Keyed keyed, String field) { return null; }
        };
        var steps = suite.test(0).statement();
        var reads = SpringTestEmitter.UnitTestKeys.allocate(shop, service(shop, "payUnnamed"));
        reads.map(service(shop, "payUnnamed"), steps, target, "reads");
        var merchant = service(shop, "payUnnamed").getServiceBody().getSppLocalVarList().get(1);
        assertEquals("T1", reads.mapped(merchant).keyed().key());
        assertFalse(reads.mapped(merchant).injected());
        assertEquals("", reads.mapped(merchant).real());
        var pays = SpringTestEmitter.UnitTestKeys.allocate(shop, service(shop, "pay"));
        pays.map(service(shop, "pay"), steps, target, "pays");
        var payee = service(shop, "pay").getServiceBody().getSppLocalVarList().get(1);
        assertTrue(pays.mapped(payee).injected());
        assertEquals("T1", pays.mapped(payee).real());
        // A calculation keys nothing (the native runner keys only quantum services).
        assertTrue(SpringTestEmitter.UnitTestKeys.allocate(shop, service(shop, "nameMerchant")).isEmpty());
    }

    /** Compiles the sources for an APP environment, as the CLI does (the environment is a system property). */
    private static com.servpp.lang.models.SppProject compile(Path source, String environment) throws Exception {
        String previous = System.getProperty("spp.environment");
        System.setProperty("spp.environment", environment);
        try {
            return GeneratorUtil.compileProject(source.toFile(), null);
        } finally {
            if (previous == null) System.clearProperty("spp.environment");
            else System.setProperty("spp.environment", previous);
        }
    }

    private static SppService service(SppDomain domain, String name) {
        var found = domain.getMapsOfClass().values().stream().filter(SppService.class::isInstance).map(SppService.class::cast)
                .filter(service -> name.equals(service.getFuncName())).findFirst().orElse(null);
        assertNotNull(name, found);
        return found;
    }

    /** For every generated table: business type -> platform key columns, after checking emitters == generated tables. */
    private Map<String, List<TableOps.PlatformKey>> compare(Path source, String environment) throws Exception {
        var output = temporary.newFolder().toPath().resolve("out");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", environment});
        var classes = temporary.newFolder().toPath();
        var arguments = new ArrayList<>(List.of("-classpath", System.getProperty("java.class.path"), "-d", classes.toString()));
        var tableClasses = new ArrayList<String>();
        Path java = output.resolve("src/main/java");
        try (var files = Files.walk(java)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).sorted().toList()) {
                arguments.add(file.toString());
                String name = java.relativize(file).toString().replace(java.getFileSystem().getSeparator(), ".").replaceAll("\\.java$", "");
                if (name.matches(".*\\.repo\\.[A-Z][A-Za-z0-9]*Tables")) tableClasses.add(name);
            }
        }
        var diagnostics = new java.io.ByteArrayOutputStream();
        int compiled = ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, arguments.toArray(String[]::new));
        assertEquals(diagnostics.toString(), 0, compiled);
        assertFalse("no generated tables in " + output, tableClasses.isEmpty());
        var project = compile(source, environment);
        var result = new TreeMap<String, List<TableOps.PlatformKey>>();
        try (var loader = new URLClassLoader(new URL[]{classes.toUri().toURL()}, getClass().getClassLoader())) {
            for (String tablesClass : tableClasses) {
                var type = loader.loadClass(tablesClass);
                @SuppressWarnings("unchecked") var tables = (List<TableOps>) type.getMethod("tables").invoke(type.getConstructor().newInstance());
                String domainName = tablesClass.split("\\.")[3];
                SppDomain domain = project.getSppDomainMap().get(domainName);
                assertNotNull(domainName + " in " + project.getSppDomainMap().keySet(), domain);
                for (var table : tables) {
                    table.attach(null, "snapshots");
                    String businessType = table.businessType();
                    var generated = TableOps.platformKeyColumns(businessType);
                    var emitted = SpringTestEmitter.UnitTestKeys.platformKeyColumns(domain, businessType);
                    assertEquals(domainName + "." + businessType, generated, emitted);
                    result.put(businessType, generated);
                }
            }
        }
        return result;
    }
}
