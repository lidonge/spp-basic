package com.servpp.generator.openapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.generator.GeneratorUtil;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.RoleIdentityContext;
import com.servpp.service.test.GeneratedApp;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * S4 binding test: the generated role attach ({@code $sppAttachRoles}) and bind walk ({@code $sppBind*}) of real
 * role sidecars, checked against the deleted runtime catalog binder ({@link LegacyRoleBinder}) on the same requests,
 * and against expected values taken from the old GeneratedRoleIdentityContextBinderTest.
 */
public class RoleAttachBindingTest {
    private static final String JDBC = "jdbc:h2:mem:role_attach_binding;DB_CLOSE_DELAY=-1";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    /** Goods: two takes (alternatives, implicit joint). Offer: two takes plus an explicit joint take. Inventory: joint
     *  takes over an entity and a role. Rule: a single take (never bound). Line: nested and nested-array roles. */
    static final String SOURCE = """
            domain shop;
            Entity Product { String productCode; }
            Entity Bundle { String bundleCode; }
            Entity Store { String storeCode; }
            Entity Warehouse { String warehouseCode; }
            Role Goods short goods { String sku; }
            take Product as Goods;
            take Bundle as Goods;
            Role Offer short offer { String code; }
            take Product as Offer;
            take Bundle as Offer;
            take Product, Bundle as Offer;
            Role Inventory short inventory { int level; }
            take Store, Goods as Inventory;
            take Warehouse, Goods as Inventory;
            Role Rule short rule { String text; }
            take Product as Rule;
            Role Line short line, lines { String note; Goods goods; Goods[] extras; }
            atomic calculate price(Line, Goods, Inventory, Offer, Rule) { goods.sku = line.note; }
            atomic calculate priceAll(Line[]) { for (Line member : lines) { member.note = "all"; } }
            """;

    static final String APP = """
            domain shop;
            application shopApp { deploy shop; }
            tables entities {
                table PRODUCT(Product) { primarykey(Product.productCode); }
                table BUNDLE(Bundle) { primarykey(Bundle.bundleCode); }
                table STORE(Store) { primarykey(Store.storeCode); }
                table WAREHOUSE(Warehouse) { primarykey(Warehouse.warehouseCode); }
            }
            """;

    private Path generate(Path root) throws Exception {
        var source = Files.createDirectory(root.resolve("source"));
        Files.writeString(source.resolve("shop.spp"), SOURCE);
        Files.writeString(source.resolve("shop.app"), APP);
        return source;
    }

    /** Generator level: the emitted attach and bind code expands the declared takes statically. */
    @Test public void emittedAttachAndBindExpandTheDeclaredTakes() throws Exception {
        var root = temporary.newFolder().toPath();
        var source = generate(root);
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated");
        String price = Files.readString(root.resolve("java/generated/shop/service/SimplePrice.java"));
        String all = Files.readString(root.resolve("java/generated/shop/service/SimplePriceAll.java"));

        assertTrue(price, price.contains("public void sppAttachRoles(Object request) { if (request instanceof PriceRequest arg) $sppAttachRoles(arg); }"));
        assertTrue(price, price.contains("implements") && price.contains("com.servpp.service.ngr.RoleAttaching"));
        // Goods: one case per take, the union of both takes is joint (old simultaneous-take rule).
        assertTrue(price, price.contains("Object $sppM13p0 = arg.getGoodsProduct();") || price.contains("arg.getGoodsProduct();"));
        assertTrue(price, price.matches("(?s).*switch \\(\\(\\$sppM\\d+p0 != null \\? 1 : 0\\) \\| \\(\\$sppM\\d+p1 != null \\? 2 : 0\\)\\).*"));
        assertTrue(price, price.matches("(?s).*case 3: com\\.servpp\\.service\\.runtime\\.RoleIdentityContext\\.attachPerformers\\(\\$sppV\\d+, \"Goods\", \\$sppM\\d+p0, \\$sppM\\d+p1\\); break;.*"));
        // Inventory: Store/Warehouse with Goods; Store and Warehouse without Goods is no whole take: invalid.
        assertTrue(price, price.contains("throw new IllegalStateException(\"ROLE_PERFORMER_VARIANT_INVALID: Inventory\");"));
        assertFalse(price, price.contains("ROLE_PERFORMER_VARIANT_INVALID: Goods\")"));
        // The single take Rule is never bound by attach, even though its sidecar is declared.
        assertTrue(Files.readString(root.resolve("yaml/shop.spp.yaml")).contains("ruleProduct:"));
        assertFalse(price, price.contains("\"Rule\""));
        // Nested role and nested arrays are reached by declared type; sidecar arrays are read by index.
        assertTrue(price, price.contains("arg.getLineGoodsProduct()"));
        assertTrue(price, price.contains("com.servpp.service.ngr.ModelFacts.at(arg.getLineExtrasProduct(), "));
        // A top-level array participant gets scalar sidecars (as the request schema declares them); a scalar role inside
        // a list item reads them without the item index, as the old walk did; nested arrays read at the innermost index.
        assertTrue(all, all.matches("(?s).*Object \\$sppM\\d+p0 = arg\\.getLinesGoodsProduct\\(\\);.*"));
        assertTrue(all, all.contains("com.servpp.service.ngr.ModelFacts.at(arg.getLinesExtrasProduct(), "));
        // Bind: one typed walk per reaching type, static mapper constants, no catalog and no reflection.
        assertTrue(price, price.contains("private static void $sppBindLine(generated.shop.model.Line v, java.util.Set<Object> seen)"));
        assertTrue(price, price.contains("$sppTakeMapperProductToGoods.bind(v);"));
        assertTrue(price, price.contains("$sppTakeMapperBundleToGoods.bind(v);"));
        for (String code : List.of(price, all)) {
            assertFalse(code, code.contains("role-participants"));
            assertFalse(code, code.contains("GeneratedRoleIdentityContextBinder"));
            assertFalse(code, code.contains("java.lang.reflect"));
            assertFalse(code, code.contains("getMethod("));
        }
        // The plans the old runtime binder read are exactly the multi-take roles the generated code expands.
        var catalog = new Properties();
        try (InputStream input = Files.newInputStream(root.resolve("resources/META-INF/spp/domains/shop/role-participants.properties"))) {
            catalog.load(input);
        }
        var plans = new LegacyRoleBinder(catalog).plans();
        assertEquals(List.of("Goods", "Inventory", "Offer"), plans.stream().map(LegacyRoleBinder.Plan::roleType).distinct().sorted().toList());
        assertTrue(LegacyRoleBinder.parse(catalog).stream().anyMatch(plan -> plan.roleType().equals("Rule")));
        for (var plan : plans) for (String actor : plan.performerTypes())
            assertTrue(plan + " sidecar", price.contains("arg.get" + plan.roleType() + actor + "()"));
    }

    /** Runtime: generated attach versus the old catalog binder on real generated requests and models. */
    @Test public void generatedAttachMatchesTheOldCatalogBinder() throws Exception {
        var root = temporary.newFolder().toPath();
        var source = generate(root);
        GeneratedDatabaseFixture.run(root, source, "shop", Fixture.class,
                root.resolve("resources/META-INF/spp/domains/shop/role-participants.properties").toString());
    }

    public static class Fixture {
        static LegacyRoleBinder legacy;
        static Object price, priceAll;
        static int compared;

        public static void main(String[] args) throws Exception {
            var catalog = new Properties();
            try (InputStream input = Files.newInputStream(Path.of(args[0]))) { catalog.load(input); }
            legacy = new LegacyRoleBinder(catalog);
            price = service("Price");
            priceAll = service("PriceAll");

            alternatives();
            explicitJointClause();
            simultaneousTakes();
            singleTakeNeverBinds();
            sameObjectAsRoleAndPerformerSidecar();
            nested();
            nullSidecarKeepsExistingPerformers();
            noSidecarDeclarationKeepsExistingPerformers();
            nestedArraysBindByIndex();
            missingIndexClearsStaleCollectionPerformers();
            invalidVariantFailsInBoth();
            activeAndInactivePerformers();
            bindThroughTheGeneratedService();
            System.out.println("compared " + compared);
            assertTrue(compared >= 14);
        }

        /** old attachSelectsMatchingAlternativeRolePerformerPlan */
        static void alternatives() throws Exception {
            var goods = model("Goods"); var product = model("Product"); var bundle = model("Bundle");
            var request = request("Price", "goods", goods, "goodsProduct", product);
            same(List.of(List.of(product)), compare(price, request, List.of(goods, "Goods")));
            request = request("Price", "goods", goods, "goodsBundle", bundle);
            same(List.of(List.of(bundle)), compare(price, request, List.of(goods, "Goods")));
        }

        /** old sidecarsSelectJointClauseInsteadOfFirstCompatibleAlternative */
        static void explicitJointClause() throws Exception {
            var offer = model("Offer"); var product = model("Product"); var bundle = model("Bundle");
            same(List.of(List.of(product, bundle)), compare(price,
                    request("Price", "offer", offer, "offerProduct", product, "offerBundle", bundle), List.of(offer, "Offer")));
            same(List.of(List.of(bundle)), compare(price,
                    request("Price", "offer", offer, "offerBundle", bundle), List.of(offer, "Offer")));
        }

        /** old simultaneousTakeSidecarsAreJointWithoutAnExplicitJointClause */
        static void simultaneousTakes() throws Exception {
            var goods = model("Goods"); var product = model("Product"); var bundle = model("Bundle");
            same(List.of(List.of(product, bundle)), compare(price,
                    request("Price", "goods", goods, "goodsProduct", product, "goodsBundle", bundle), List.of(goods, "Goods")));
            var only = model("Goods");
            same(List.of(List.of(product)), compare(price,
                    request("Price", "goods", only, "goodsProduct", product), List.of(only, "Goods")));
        }

        /** old deploymentBindsOnlyRolesWithSeveralTakes */
        static void singleTakeNeverBinds() throws Exception {
            var rule = model("Rule"); var product = model("Product");
            same(List.of(List.of()), compare(price, request("Price", "rule", rule, "ruleProduct", product), List.of(rule, "Rule")));
        }

        /** old attachDoesNotClearRoleIdentityWhenSameObjectAlsoAppearsAsPerformerSidecar */
        static void sameObjectAsRoleAndPerformerSidecar() throws Exception {
            var goods = model("Goods"); var product = model("Product"); var inventory = model("Inventory"); var store = model("Store");
            same(List.of(List.of(product), List.of(store, goods)), compare(price,
                    request("Price", "goods", goods, "goodsProduct", product, "inventory", inventory,
                            "inventoryStore", store, "inventoryGoods", goods),
                    List.of(goods, "Goods", inventory, "Inventory")));
        }

        /** old attachBindsNestedRolePerformerSidecars */
        static void nested() throws Exception {
            var goods = model("Goods"); var line = model("Line", "goods", goods); var bundle = model("Bundle");
            same(List.of(List.of(bundle)), compare(price,
                    request("Price", "line", line, "lineGoodsBundle", bundle), List.of(goods, "Goods")));
        }

        /** old attachKeepsExistingRolePerformersWhenRequestSidecarValueIsNull */
        static void nullSidecarKeepsExistingPerformers() throws Exception {
            var goods = model("Goods"); var first = model("Product");
            same(List.of(List.of(first)), compare(price,
                    request("Price", "line", model("Line", "goods", goods)), List.of(goods, "Goods"), preset(goods, List.of(first))));
        }

        /** old attachKeepsExistingRolePerformersWhenRootHasNoSidecarDeclaration: the root is a model, not a request. */
        static void noSidecarDeclarationKeepsExistingPerformers() throws Exception {
            var goods = model("Goods"); var customer = model("Product");
            same(List.of(List.of(customer)), compare(price, model("Line", "goods", goods), List.of(goods, "Goods"),
                    preset(goods, List.of(customer))));
        }

        /** old attachBindsNestedArrayRolePerformerSidecarsByIndex */
        static void nestedArraysBindByIndex() throws Exception {
            var e0 = model("Goods"); var e1 = model("Goods"); var p0 = model("Product"); var p1 = model("Product"); var b1 = model("Bundle");
            var line = model("Line", "extras", List.of(e0, e1));
            same(List.of(List.of(p0), List.of(p1)), compare(price,
                    request("Price", "line", line, "lineExtrasProduct", List.of(p0, p1)), List.of(e0, "Goods", e1, "Goods")));
            var bundles = new ArrayList<>(); bundles.add(null); bundles.add(b1);
            same(List.of(List.of(p0), List.of(b1)), compare(price,
                    request("Price", "line", line, "lineExtrasProduct", List.of(p0), "lineExtrasBundle", bundles),
                    List.of(e0, "Goods", e1, "Goods")));
            // Arrays of arrays: lines[i].extras[j] reads the sidecar arrays at the innermost index j.
            var f0 = model("Goods"); var f1 = model("Goods");
            var lines = List.of(model("Line", "extras", List.of(e0)), model("Line", "extras", List.of(f0, f1)));
            same(List.of(List.of(p0), List.of(p0), List.of(p1)), compare(priceAll,
                    request("PriceAll", "lines", lines, "linesExtrasProduct", List.of(p0, p1)),
                    List.of(e0, "Goods", f0, "Goods", f1, "Goods")));
            // A top-level array participant has scalar sidecars, and a scalar role inside a list item is read without
            // the item index (old walk): every item's goods takes the one sidecar value.
            var g0 = model("Goods"); var g1 = model("Goods");
            same(List.of(List.of(p0), List.of(p0)), compare(priceAll,
                    request("PriceAll", "lines", List.of(model("Line", "goods", g0), model("Line", "goods", g1)), "linesGoodsProduct", p0),
                    List.of(g0, "Goods", g1, "Goods")));
        }

        /** old attachClearsStaleCollectionRolePerformersWhenSidecarIndexIsMissing */
        static void missingIndexClearsStaleCollectionPerformers() throws Exception {
            var e0 = model("Goods"); var e1 = model("Goods"); var p0 = model("Product"); var p1 = model("Product");
            var line = model("Line", "extras", List.of(e0, e1));
            same(List.of(List.of(p0), List.of()), compare(price,
                    request("Price", "line", line, "lineExtrasProduct", List.of(p0)), List.of(e0, "Goods", e1, "Goods"),
                    preset(e0, List.of(p1), e1, List.of(p1))));
        }

        /** No whole take covers Store with Warehouse: both binders reject the variant. */
        static void invalidVariantFailsInBoth() throws Exception {
            var inventory = model("Inventory");
            var request = request("Price", "inventory", inventory, "inventoryStore", model("Store"), "inventoryWarehouse", model("Warehouse"));
            var old = assertThrows(IllegalStateException.class, () -> legacy.attach(request));
            var now = assertThrows(IllegalStateException.class, () -> attachGenerated(price, request));
            assertEquals(old.getMessage(), now.getMessage());
            assertEquals("ROLE_PERFORMER_VARIANT_INVALID: Inventory", now.getMessage());
            compared++;
        }

        /** Generated take mappers after attach: the bound take is active, the alternative inactive (TestMapping/old
         *  MaterializedRolePerformers.Definition.active outcomes). */
        static void activeAndInactivePerformers() throws Exception {
            var productTake = mapper("MapperProductToGoods"); var bundleTake = mapper("MapperBundleToGoods");
            var goods = model("Goods");
            compare(price, request("Price", "goods", goods, "goodsBundle", model("Bundle")), List.of(goods, "Goods"));
            assertFalse(productTake.active(goods, false));
            assertTrue(bundleTake.active(goods, false));
            compare(price, request("Price", "goods", goods, "goodsProduct", model("Product")), List.of(goods, "Goods"));
            assertTrue(productTake.active(goods, false));
            assertFalse(bundleTake.active(goods, false));
            compare(price, request("Price", "goods", goods, "goodsProduct", model("Product"), "goodsBundle", model("Bundle")), List.of(goods, "Goods"));
            assertTrue(productTake.active(goods, false));
            assertTrue(bundleTake.active(goods, false));
            var none = model("Goods");
            assertFalse(productTake.active(none, false));
            assertFalse(bundleTake.active(none, false));
            assertEquals("ROLE_PERFORMER_VARIANT_INVALID: Goods",
                    assertThrows(IllegalStateException.class, () -> productTake.active(none, true)).getMessage());
            var offerProduct = mapper("MapperProductToOffer"); var offerJoint = mapper("MapperProductBundleToOffer");
            var offer = model("Offer");
            compare(price, request("Price", "offer", offer, "offerProduct", model("Product"), "offerBundle", model("Bundle")), List.of(offer, "Offer"));
            assertTrue(offerJoint.active(offer, false));
            assertFalse(offerProduct.active(offer, false));
        }

        /** The service entry attaches, executes and binds: the inactive take is not materialized; the active one keeps
         *  the request's performer. */
        static void bindThroughTheGeneratedService() throws Exception {
            var mapper = new ObjectMapper().findAndRegisterModules();
            var runtime = GeneratedApp.boot(new DriverManagerJdbcDataSource("org.h2.Driver", JDBC, null, null), mapper);
            runtime.install("shopApp");
            var goods = model("Goods"); var bundle = model("Bundle"); var line = model("Line", "note", "N1");
            var request = request("Price", "line", line, "goods", goods, "goodsBundle", bundle);
            runtime.invokeAtomic("shop.price", request);
            assertEquals("N1", get(goods, "sku"));
            var performers = RoleIdentityContext.performers(goods, "Goods").orElseThrow();
            assertEquals(1, performers.size());
            assertSame(bundle, performers.get(0));
        }

        // ---- comparison harness ----

        static List<List<Object>> compare(Object service, Object request, List<Object> roles) throws Exception {
            return compare(service, request, roles, preset());
        }

        /** Runs both binders on the same objects from the same starting context; returns the generated result. */
        static List<List<Object>> compare(Object service, Object request, List<Object> roles, Map<Object, List<Object>> preset)
                throws Exception {
            reset(roles, preset);
            legacy.attach(request);
            var old = snapshot(roles);
            reset(roles, preset);
            attachGenerated(service, request);
            var now = snapshot(roles);
            assertEquals("performer counts", sizes(old), sizes(now));
            for (int i = 0; i < old.size(); i++) for (int j = 0; j < old.get(i).size(); j++)
                assertSame("role " + i + " performer " + j, old.get(i).get(j), now.get(i).get(j));
            compared++;
            return now;
        }

        static void attachGenerated(Object service, Object request) {
            ((com.servpp.service.ngr.RoleAttaching) service).sppAttachRoles(request);
        }

        static void reset(List<Object> roles, Map<Object, List<Object>> preset) {
            for (int i = 0; i < roles.size(); i += 2) {
                RoleIdentityContext.clear(roles.get(i));
                var start = preset.get(roles.get(i));
                if (start != null) RoleIdentityContext.attachPerformers(roles.get(i), (String) roles.get(i + 1), start.toArray());
            }
        }

        static List<List<Object>> snapshot(List<Object> roles) {
            var result = new ArrayList<List<Object>>();
            for (int i = 0; i < roles.size(); i += 2)
                result.add(RoleIdentityContext.performers(roles.get(i), (String) roles.get(i + 1)).orElse(List.of()));
            return result;
        }

        /** Expected performers by identity: generated models compare by value. */
        static void same(List<List<Object>> expected, List<List<Object>> actual) {
            assertEquals(sizes(expected), sizes(actual));
            for (int i = 0; i < expected.size(); i++) for (int j = 0; j < expected.get(i).size(); j++)
                assertSame("expected role " + i + " performer " + j, expected.get(i).get(j), actual.get(i).get(j));
        }

        @SuppressWarnings("unchecked")
        static Map<Object, List<Object>> preset(Object... rolesAndPerformers) {
            Map<Object, List<Object>> result = new java.util.IdentityHashMap<>();
            for (int i = 0; i < rolesAndPerformers.length; i += 2) result.put(rolesAndPerformers[i], (List<Object>) rolesAndPerformers[i + 1]);
            return result;
        }

        static List<Integer> sizes(List<List<Object>> lists) { return lists.stream().map(List::size).toList(); }

        // ---- generated classes (compiled after this test class, so reached by name) ----

        static Object service(String name) throws Exception {
            return Class.forName("generated.shop.service.Simple" + name).getDeclaredConstructor().newInstance();
        }

        @SuppressWarnings("unchecked")
        static com.servpp.service.ngr.RoleMapping<Object> mapper(String name) throws Exception {
            return (com.servpp.service.ngr.RoleMapping<Object>) Class.forName("generated.shop.model." + name)
                    .getDeclaredConstructor().newInstance();
        }

        static Object model(String type, Object... properties) throws Exception {
            return fill(Class.forName("generated.shop.model." + type).getDeclaredConstructor().newInstance(), properties);
        }

        static Object request(String service, Object... properties) throws Exception {
            return model(service + "Request", properties);
        }

        static Object fill(Object target, Object... properties) throws Exception {
            for (int i = 0; i < properties.length; i += 2) {
                String name = (String) properties[i];
                String setter = "set" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
                var method = Arrays.stream(target.getClass().getMethods())
                        .filter(m -> m.getName().equals(setter) && m.getParameterCount() == 1).findFirst().orElseThrow(
                                () -> new IllegalStateException(target.getClass().getSimpleName() + " has no " + setter));
                method.invoke(target, properties[i + 1]);
            }
            return target;
        }

        static Object get(Object target, String name) throws Exception {
            return target.getClass().getMethod("get" + Character.toUpperCase(name.charAt(0)) + name.substring(1)).invoke(target);
        }
    }
}
