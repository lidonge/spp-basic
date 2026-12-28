package com.servpp.generator.openapi;

import com.servpp.generator.GeneratorUtil;
import com.servpp.lang.AppCompiler;
import com.servpp.lang.SppCompiler;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import java.math.BigDecimal;
import java.math.MathContext;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.tools.ToolProvider;
import org.junit.Test;
import static org.junit.Assert.*;

public class NumericPhysicalGenerationTest {
    private static final String BUSINESS = """
            domain commerce;
            Role Amount short amount { decimal a; decimal b; int c; }
            atomic calculate calculateAmount(Amount);
            """;

    @Test
    public void physicalBindingGeneratesCompilableExactArithmeticWithoutChangingBusinessTypes() throws Exception {
        SppDomain domain = compile(BUSINESS, "amount.a = amount.b * amount.c + 5;", """
                numeric Amount.a as BigDecimal;
                numeric Amount.b as java.math.BigDecimal;
                """);
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        SppClass amount = (SppClass) domain.getMapsOfClass().get("Amount");
        assertEquals("decimal", amount.getField("b").getType().getName());
        assertEquals("java.math.BigDecimal", amount.getField("b").getJavaType());
        String statement = service(domain).getJavaStatements().get(0).getJavaStatement();
        assertTrue(statement, statement.contains(".multiply("));
        assertTrue(statement, statement.contains(".add("));
        assertEquals(new BigDecimal("24691357802469135785.2468"),
                execute(statement, "java.math.BigDecimal", "java.math.BigDecimal",
                        new BigDecimal("12345678901234567890.1234"), 2));
    }

    @Test
    public void unsetDecimalFieldReadsZeroInArithmetic() throws Exception {
        SppDomain domain = compile(BUSINESS, "amount.a = amount.b + 5;", "numeric double as BigDecimal;");
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        // b is never assigned (null): a decimal field reads 0 exactly like an int/long field does.
        assertEquals(0, new BigDecimal("5").compareTo((BigDecimal) execute(service(domain).getJavaStatements().get(0).getJavaStatement(),
                "java.math.BigDecimal", "java.math.BigDecimal", null, 2)));
    }

    @Test
    public void comparisonsCompoundAssignmentAndParenthesesUseNumericSemantics() throws Exception {
        SppDomain domain = compile(BUSINESS,
                "amount.a += -(amount.b * amount.c) + 5;", "numeric double as BigDecimal;");
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        assertEquals(new BigDecimal("0.50"), execute(service(domain).getJavaStatements().get(0).getJavaStatement(),
                "java.math.BigDecimal", "java.math.BigDecimal", new BigDecimal("2.25"), 2));
        SppDomain comparison = compile(BUSINESS.replace("atomic calculate", "Enum Fault { DIFFERENT } atomic check"),
                "require(amount.b == 2.250, Fault.DIFFERENT);", "numeric double as BigDecimal;");
        assertTrue(comparison.validateAppDeclarations().toString(), comparison.validateAppDeclarations().isEmpty());
        String statement = service(comparison).getJavaStatements().get(0).getJavaStatement();
        assertTrue(statement, statement.contains("compareTo"));
        execute(statement, "java.math.BigDecimal", "java.math.BigDecimal", new BigDecimal("2.25"), 2);
    }

    @Test
    public void defaultIntegerRepresentationRejectsOverflowAndWarnsOnFractionalResults() throws Exception {
        String business = BUSINESS.replace("decimal a", "int a").replace("decimal b", "int b");
        SppDomain overflow = compile(business, "amount.a = amount.b * amount.c + 5;", "");
        assertTrue(overflow.validateAppDeclarations().isEmpty());
        Throwable failure = assertThrows(java.lang.reflect.InvocationTargetException.class,
                () -> execute(service(overflow).getJavaStatements().get(0).getJavaStatement(),
                        "int", "int", Integer.MAX_VALUE, 2)).getCause();
        // A result outside the int range is the caller's amount rejection.
        assertTrue(String.valueOf(failure), failure instanceof com.servpp.amount.AmountException amount
                && com.servpp.amount.AmountException.ARITHMETIC.equals(amount.code()));
        SppDomain fraction = compile(business, "amount.a = amount.b / amount.c;", "");
        assertTrue(fraction.validateAppDeclarations().isEmpty());
        assertEquals(0, execute(service(fraction).getJavaStatements().get(0).getJavaStatement(),
                "int", "int", -1, 2));
        assertTrue(fraction.numericRoundingWarnings().get(0).contains("amount.a may need rounding"));
    }

    @Test
    public void unconstrainedDecimalKeepsExactOrHighPrecisionQuotient() throws Exception {
        SppDomain domain = compile(BUSINESS, "amount.a = amount.b / amount.c;", "numeric decimal as BigDecimal;");
        assertTrue(domain.validateAppDeclarations().isEmpty());
        String statement = service(domain).getJavaStatements().get(0).getJavaStatement();
        assertEquals(new BigDecimal("0.5"), execute(statement, "java.math.BigDecimal", "java.math.BigDecimal", BigDecimal.ONE, 2));
        assertEquals(BigDecimal.ONE.divide(new BigDecimal("3"), MathContext.DECIMAL128),
                execute(statement, "java.math.BigDecimal", "java.math.BigDecimal", BigDecimal.ONE, 3));
    }

    @Test
    public void fieldBindingsOverrideTypeDefaultsRegardlessOfDeclarationOrder() throws Exception {
        SppDomain domain = compile(BUSINESS, "amount.a = amount.b * amount.c;",
                "numeric { override Amount.a with long; replace double with java.math.BigDecimal; }");
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().isEmpty());
        assertEquals(12L, execute(service(domain).getJavaStatements().get(0).getJavaStatement(),
                "long", "java.math.BigDecimal", new BigDecimal("6"), 2));
    }

    @Test
    public void defaultDecimalCalculationIsExactWithoutAnyPhysicalBinding() throws Exception {
        // The binary double type is gone: a plain decimal is exact (BigDecimal) with no phy binding at all.
        SppDomain domain = compile(BUSINESS, "amount.a = amount.b + 0.2;", "");
        assertTrue(domain.validateAppDeclarations().isEmpty());
        assertEquals(new BigDecimal("0.30"), execute(service(domain).getJavaStatements().get(0).getJavaStatement(),
                "java.math.BigDecimal", "java.math.BigDecimal", new BigDecimal("0.1"), 1));
    }

    @Test
    public void inheritedRoleFieldsCanHaveIndependentPhysicalBindings() throws Exception {
        String business = """
                domain commerce;
                Entity Product { decimal price; }
                Role Goods short amount { }
                take Product as Goods { takeall; mapsame; }
                atomic calculate calculateAmount(Goods);
                """;
        SppDomain domain = compile(business, "amount.price = amount.price + 5;", "numeric Goods.price as long;");
        // Production generation resolves inherited fields before APP parsing.
        domain.dealEntityToRoleMaps();
        assertTrue(domain.validatePhysicalRuntimeDeclarations().toString(), domain.validatePhysicalRuntimeDeclarations().isEmpty());
        SppClass product = (SppClass) domain.getMapsOfClass().get("Product");
        SppClass goods = (SppClass) domain.getMapsOfClass().get("Goods");
        assertEquals("java.math.BigDecimal", product.getField("price").getJavaType());
        assertEquals("long", goods.getField("price").getJavaType());
        var mapper = (com.servpp.lang.models.SppRoleMapper) domain.getMapsOfClass().values().stream()
                .filter(unit -> unit instanceof com.servpp.lang.models.SppRoleMapper).findFirst().orElseThrow();
        Path output = Files.createTempDirectory("spp-numeric-role-mapper");
        new MustacheClassWriter(output.toFile(), mapper, "example", "commerce").generate();
        Path generated;
        try (var paths = Files.walk(output)) {
            generated = paths.filter(path -> path.toString().endsWith(mapper.getName() + ".java")).findFirst().orElseThrow();
        }
        String java = Files.readString(generated);
        assertTrue(java, java.contains("ExactNumbers.decimal"));
        assertTrue(java, java.contains("ExactNumbers.integral("));
    }

    @Test
    public void bindingsRejectMissingNonNumericDuplicateAndUnsupportedTargets() throws Exception {
        for (String binding : List.of("numeric Amount.missing as BigDecimal;", "numeric Amount as BigDecimal;",
                "numeric Amount.b as Unknown;", "numeric Amount.b as BigDecimal; numeric Amount.b as long;")) {
            SppDomain domain = compile(BUSINESS, "amount.a = amount.b;", binding);
            assertFalse(binding, domain.validatePhysicalRuntimeDeclarations().isEmpty());
        }
        SppDomain nonNumeric = compile(BUSINESS.replace("decimal b", "String b"), "amount.a = 5;", "numeric Amount.b as BigDecimal;");
        assertFalse(nonNumeric.validatePhysicalRuntimeDeclarations().isEmpty());
    }

    @Test
    public void openApiAndPhysicalCatalogAgreeWithGeneratedServiceRepresentation() throws Exception {
        Path source = Files.createTempDirectory("spp-numeric-generator");
        Files.writeString(source.resolve("commerce.spp"), BUSINESS + " Scenario exercise(Amount) { calculateAmount(amount); }");
        Files.writeString(source.resolve("commerce.app"), app("amount.a = amount.b * amount.c + 5;").replace("local {", "local { exercise;"));
        Files.writeString(source.resolve("commerce.phy"), "domain commerce; phy { numeric decimal as decimal; }");
        Path root = Files.createTempDirectory("spp-numeric-artifacts");
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "example");
        String yaml = Files.readString(root.resolve("yaml/commerce.spp.yaml"));
        assertTrue(yaml, yaml.contains("type: number"));
        assertFalse(yaml, yaml.contains("format: double"));
        var api = io.swagger.v3.core.util.Yaml.mapper().readValue(yaml, io.swagger.v3.oas.models.OpenAPI.class);
        var codegen = new org.openapitools.codegen.languages.SpringCodegen();
        var model = codegen.fromModel("Amount", api.getComponents().getSchemas().get("Amount"));
        assertEquals("BigDecimal", model.vars.stream().filter(property -> property.name.equals("a")).findFirst().orElseThrow().dataType);
        assertEquals("BigDecimal", model.vars.stream().filter(property -> property.name.equals("b")).findFirst().orElseThrow().dataType);
        String catalog = Files.readString(root.resolve("resources/META-INF/spp/physical.properties"));
        assertTrue(catalog, catalog.contains("numeric.decimal=java.math.BigDecimal"));
        assertEquals("java.math.BigDecimal", com.servpp.service.runtime.PhysicalRuntimeCatalog.fromProperties(
                new java.io.ByteArrayInputStream(catalog.getBytes(java.nio.charset.StandardCharsets.UTF_8))).numericBindings().get("decimal"));
        Path implementation;
        try (var paths = Files.walk(root)) {
            implementation = paths.filter(path -> path.getFileName().toString().equals("SimpleCalculateAmount.java"))
                    .findFirst().orElseThrow();
        }
        assertTrue(Files.readString(implementation).contains(".multiply("));
        // Compile and execute the actual generated service with model types checked above.
        Path modelRoot = root.resolve("java/example/commerce/model");
        Files.createDirectories(modelRoot);
        Files.writeString(modelRoot.resolve("Amount.java"), """
                package example.commerce.model;
                public class Amount {
                    private java.math.BigDecimal a, b; private Integer c;
                    public java.math.BigDecimal getA() { return a; }
                    public void setA(java.math.BigDecimal value) { a = value; }
                    public java.math.BigDecimal getB() { return b; }
                    public void setB(java.math.BigDecimal value) { b = value; }
                    public Integer getC() { return c; }
                    public void setC(Integer value) { c = value; }
                }
                """);
        Files.writeString(modelRoot.resolve("CalculateAmountRequest.java"), """
                package example.commerce.model;
                public class CalculateAmountRequest { public Amount getAmount() { return null; } }
                """);
        Files.writeString(modelRoot.resolve("CalculateAmountResponse.java"), """
                package example.commerce.model;
                public class CalculateAmountResponse { }
                """);
        Files.writeString(modelRoot.resolve("ExerciseRequest.java"), "package example.commerce.model; public record ExerciseRequest(Amount amount) { public Amount getAmount() { return amount; } }");
        Files.writeString(modelRoot.resolve("ExerciseResponse.java"), "package example.commerce.model; public class ExerciseResponse { }");
        List<String> compilerArguments = new java.util.ArrayList<>(List.of("-classpath", System.getProperty("java.class.path"),
                "-d", root.resolve("classes").toString()));
        try (var paths = Files.walk(root.resolve("java"))) {
            paths.filter(path -> path.toString().endsWith(".java")).forEach(path -> compilerArguments.add(path.toString()));
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, compilerArguments.toArray(String[]::new)));
        try (URLClassLoader loader = new URLClassLoader(new java.net.URL[]{root.resolve("classes").toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> amountClass = loader.loadClass("example.commerce.model.Amount");
            Object amount = amountClass.getConstructor().newInstance();
            amountClass.getMethod("setB", BigDecimal.class).invoke(amount, new BigDecimal("0.1"));
            amountClass.getMethod("setC", Integer.class).invoke(amount, 3);
            Class<?> implementationClass = loader.loadClass("example.commerce.service.SimpleCalculateAmount");
            var container = com.servpp.service.server.DefaultServiceContainer.getInstance();
            var previous = container.registerService("calculateAmount", (com.servpp.service.Service) implementationClass.getConstructor().newInstance());
            try {
                var scenario = com.servpp.service.server.DefaultServiceContainer.construct(loader.loadClass("example.commerce.service.SimpleExercise"), com.servpp.service.server.DefaultServiceContainer.getInstance());
                var request = loader.loadClass("example.commerce.model.ExerciseRequest").getConstructor(amountClass).newInstance(amount);
                com.servpp.service.runtime.RemoteServiceIngress.execute(scenario, request, "fixture", "exercise");
            } finally { ServiceRegistryFixture.restore("calculateAmount", previous); }
            assertEquals(new BigDecimal("5.3"), amountClass.getMethod("getA").invoke(amount));
        }
    }

    private SppService service(SppDomain domain) {
        return (SppService) domain.getMapsOfClass().values().stream()
                .filter(unit -> unit instanceof SppService).findFirst().orElseThrow();
    }

    private SppDomain compile(String business, String statements, String bindings) throws Exception {
        Path source = Files.createTempDirectory("spp-numeric-language");
        Path spp = source.resolve("commerce.spp"), app = source.resolve("commerce.app"), phy = source.resolve("commerce.phy");
        Files.writeString(spp, business);
        Files.writeString(app, app(statements));
        Files.writeString(phy, "domain commerce; phy { " + bindings + " }");
        SppProject project = new SppProject();
        new SppCompiler(spp.toFile(), project).compile();
        project.getSppDomainMap().values().iterator().next().dealEntityToRoleMaps();
        new AppCompiler(app.toFile(), project).compile();
        new AppCompiler(phy.toFile(), project).compile();
        return project.getSppDomainMap().values().iterator().next();
    }

    private String app(String statements) {
        return "domain commerce; scope { local { calculateAmount; } } services { calculateAmount { " + statements + " } }";
    }

    private Object execute(String statement, String aType, String bType, Object b, int c) throws Exception {
        Path output = Files.createTempDirectory("spp-numeric-javac");
        Path java = output.resolve("Fixture.java");
        Files.writeString(java, """
                public class Fixture {
                    public static class Amount {
                        private %s a; private %s b; private int c;
                        public %s getA() { return a; } public void setA(%s value) { a = value; }
                        public %s getB() { return b; } public int getC() { return c; }
                    }
                    private static void apply(Amount amount) {
                        %s
                    }
                    public static Object execute(Object b, int c) {
                        Amount amount = new Amount(); %s amount.b = (%s) b; amount.c = c;
                        apply(amount);
                        return amount.a;
                    }
                }
                """.formatted(aType, bType, aType, aType, bType, statement, "java.math.BigDecimal".equals(aType) ? "amount.a = java.math.BigDecimal.ZERO;" : "", bType));
        assertEquals("Generated Java must compile", 0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-classpath", System.getProperty("java.class.path"), "-d", output.toString(), java.toString()));
        try (URLClassLoader loader = new URLClassLoader(new java.net.URL[]{output.toUri().toURL()}, getClass().getClassLoader())) {
            return loader.loadClass("Fixture").getMethod("execute", Object.class, int.class).invoke(null, b, c);
        }
    }
}
