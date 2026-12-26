package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.lang.general.IConstance.CompilationUnitType;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppField;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppScenario;
import com.servpp.lang.models.app.InterfaceDeclarations;
import com.servpp.sdk.CompilationException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * A table whose primary key is a reference (BASKETS primarykey(Basket.member), CARTS primarykey(Cart.buyer)) routes
 * reads at /baskets/{memberMemberNo}: the path variable is bound to basket.member.memberNo on Spring and NestJS, the
 * reference leaves the body unless the scenario reads more of it, and an APP path is used exactly as written.
 */
public class GraphPathRoutesTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path ROUTE_KEYS = Path.of("src/test/resources/route-keys").toAbsolutePath();

    private Path copy(Path from) throws Exception {
        Path to = temporary.newFolder().toPath().resolve("src");
        try (var walk = Files.walk(from)) {
            for (Path file : walk.toList()) {
                Path target = to.resolve(from.relativize(file).toString());
                if (Files.isDirectory(file)) Files.createDirectories(target);
                else Files.copy(file, target);
            }
        }
        return to;
    }

    /** route-keys with one more APP interface block. */
    private Path routeKeys(String interfaceBlock) throws Exception {
        Path source = copy(ROUTE_KEYS);
        Path app = source.resolve("keys.app");
        Files.writeString(app, Files.readString(app) + "\n" + interfaceBlock + "\n");
        return source;
    }

    private GraphPathPayloadTest.Run build(Path source, String target) throws Exception {
        Path out = temporary.newFolder().toPath().resolve(target);
        return GraphPathPayloadTest.cli(out, "build", "--target", target, "--source", source.toString(), "--out", out.toString());
    }

    private static String read(Path file) throws Exception { return Files.readString(file); }

    private static JsonNode openApi(Path ts) throws Exception { return JSON.readTree(ts.resolve("openapi.json").toFile()); }

    private static List<String> paths(JsonNode api) {
        var paths = new ArrayList<String>();
        api.path("paths").fieldNames().forEachRemaining(paths::add);
        return paths;
    }

    @Test public void petstoreReadsTheCartOfAMemberAtGetCartsWithThePathBound() throws Exception {
        Path source = Path.of("../../examples/demos/petstore/src/main/spp").toAbsolutePath().normalize();
        var spring = build(source, "spring-mybatis");
        assertEquals(spring.output(), 0, spring.exit());
        String controller = read(spring.out().resolve("src/main/java/com/servpp/generated/petshop/ReadShopCartController.java"));
        assertTrue(controller, controller.contains("@GetMapping(\"/carts/{buyerMembershipNumber}\")"));
        assertFalse(controller, controller.contains("@PostMapping(\"/carts/"));
        assertFalse(controller, controller.contains("ReadShopCartRequestCart"));
        assertTrue(controller, controller.contains("@PathVariable(\"buyerMembershipNumber\")"));
        assertTrue(controller, controller.contains("if (cartModel.getBuyer() == null) cartModel.setBuyer(new Buyer());"));
        assertTrue(controller, controller.contains("cartModel.getBuyer().setMembershipNumber(buyerMembershipNumber);"));

        var ts = build(source, "ts-nest");
        assertEquals(ts.output(), 0, ts.exit());
        String nest = read(ts.out().resolve("src/domains/petshop/controller.ts"));
        assertTrue(nest, nest.contains("@Get(\"/carts/:buyerMembershipNumber\")"));
        assertTrue(nest, nest.contains("buyer: { membershipNumber: path.buyerMembershipNumber }"));
        var api = openApi(ts.out());
        var cart = api.path("paths").path("/carts/{buyerMembershipNumber}");
        assertEquals(cart.toString(), List.of("get"), fieldNames(cart));
        var get = cart.path("get");
        assertTrue(get.toString(), get.path("requestBody").isMissingNode());
        assertEquals("buyerMembershipNumber", get.path("parameters").get(0).path("name").asText());
        assertEquals("path", get.path("parameters").get(0).path("in").asText());
    }

    private static List<String> fieldNames(JsonNode node) {
        var names = new ArrayList<String>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    @Test public void everyPlaceholderIsBoundAndKeysKeepTheirOrder() throws Exception {
        var ts = build(ROUTE_KEYS, "ts-nest");
        assertEquals(ts.output(), 0, ts.exit());
        var api = openApi(ts.out());
        var routes = paths(api);
        // Two keys with the same path variable name: the second is prefixed, never a duplicate placeholder.
        assertTrue(routes.toString(), routes.contains("/bins/{memberMemberNo}/{binMemberMemberNo}"));
        // A direct key before a key reached through a reference: path order is key order.
        assertTrue(routes.toString(), routes.contains("/shelfs/{aisle}/{memberMemberNo}"));
        assertTrue(routes.toString(), routes.contains("/lockers/{storeStoreNo}"));
        assertTrue(routes.toString(), routes.contains("/baskets/{memberMemberNo}"));
        for (String route : routes) {
            var placeholders = new ArrayList<String>();
            var matcher = java.util.regex.Pattern.compile("\\{([^}]+)}").matcher(route);
            while (matcher.find()) placeholders.add(matcher.group(1));
            for (var operation : api.path("paths").path(route)) {
                var declared = new ArrayList<String>();
                for (var parameter : operation.path("parameters"))
                    if (parameter.path("in").asText().equals("path")) declared.add(parameter.path("name").asText());
                assertEquals(route, placeholders, declared);
            }
        }
        // The numeric leaf keeps its type in the parameter.
        var locker = api.path("paths").path("/lockers/{storeStoreNo}").path("get").path("parameters").get(0);
        assertEquals(locker.toString(), "integer", locker.path("schema").path("type").asText());
        String nest = read(ts.out().resolve("src/controller.ts"));
        assertTrue(nest, nest.contains("store: { storeNo: path.storeStoreNo }"));

        var spring = build(ROUTE_KEYS, "spring-mybatis");
        assertEquals(spring.output(), 0, spring.exit());
        String bin = read(spring.out().resolve("src/main/java/com/servpp/generated/keys/ReadBinController.java"));
        assertTrue(bin, bin.contains("@GetMapping(\"/bins/{memberMemberNo}/{binMemberMemberNo}\")"));
        assertTrue(bin, bin.contains("binModel.setMemberMemberNo(binMemberMemberNo);"));
        assertTrue(bin, bin.contains("binModel.getMember().setMemberNo(sppMemberMemberNo);"));
        String locked = read(spring.out().resolve("src/main/java/com/servpp/generated/keys/ReadLockerController.java"));
        assertTrue(locked, locked.contains("@PathVariable(\"storeStoreNo\") Long storeStoreNo"));
        assertTrue(locked, locked.contains("lockerModel.getStore().setStoreNo(storeStoreNo);"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verifyProject(spring.out());
    }

    @Test public void aReferenceReadByTheScenarioStaysInTheBodyWithoutItsKey() throws Exception {
        // showBasket reads basket.member.name: the member stays a request input, its number comes from the path.
        var spring = build(ROUTE_KEYS, "spring-mybatis");
        assertEquals(spring.output(), 0, spring.exit());
        String preview = read(spring.out().resolve("src/main/java/com/servpp/generated/keys/ShowBasketController.java"));
        String member = preview.substring(preview.indexOf("record ShowBasketRequestBasketMember("),
                preview.indexOf("record ShowBasketRequestBasket("));
        assertTrue(member, member.contains("String name"));
        assertFalse(member, member.contains("memberNo"));
        // The body is converted first, then the path value is written: the path wins.
        int handler = preview.indexOf("@PostMapping(\"/baskets/{memberMemberNo}/show-basket\")");
        int converted = preview.indexOf("json.convertValue(body.basket(), Basket.class)", handler);
        int guard = preview.indexOf("if (basketModel.getMember() == null) basketModel.setMember(new Member());", converted);
        int pathWrite = preview.indexOf("basketModel.getMember().setMemberNo(memberMemberNo);", guard);
        assertTrue(preview, handler >= 0 && converted > handler && guard > converted && pathWrite > guard);

        var ts = build(ROUTE_KEYS, "ts-nest");
        assertEquals(ts.output(), 0, ts.exit());
        String nest = read(ts.out().resolve("src/controller.ts"));
        assertTrue(nest, nest.contains("member: { ...inputObject(inputAt(fields, [\"basket\",\"member\"])), memberNo: path.memberMemberNo },"));
        var api = openApi(ts.out());
        String ref = api.path("paths").path("/baskets/{memberMemberNo}/show-basket").path("post")
                .path("requestBody").path("content").path("application/json").path("schema").path("$ref").asText();
        var schema = api.path("components").path("schemas").path(ref.substring(ref.lastIndexOf('/') + 1))
                .path("properties").path("basket").path("properties").path("member");
        assertTrue(schema.toString(), schema.path("properties").has("name"));
        assertFalse(schema.toString(), schema.path("properties").has("memberNo"));
    }

    @Test public void anAppPathIsUsedAsWritten() throws Exception {
        var bound = routeKeys("""
                @parameter(path="baskets/{memberMemberNo}/look", method="GET")
                {
                    readBasket;
                }""");
        var spring = build(bound, "spring-mybatis");
        assertEquals(spring.output(), 0, spring.exit());
        String controller = read(spring.out().resolve("src/main/java/com/servpp/generated/keys/ReadBasketController.java"));
        assertTrue(controller, controller.contains("@GetMapping(\"/keys/baskets/{memberMemberNo}/look\")"));
        assertTrue(controller, controller.contains("basketModel.getMember().setMemberNo(memberMemberNo);"));
        var ts = build(bound, "ts-nest");
        assertEquals(ts.output(), 0, ts.exit());
        assertTrue(paths(openApi(ts.out())).contains("/keys/baskets/{memberMemberNo}/look"));

        // Without a placeholder the APP path stays a plain path; the member comes from the body as before.
        var unkeyed = routeKeys("""
                @parameter(path="baskets/lookup", method="POST")
                {
                    readBasket;
                }""");
        var plain = build(unkeyed, "spring-mybatis");
        assertEquals(plain.output(), 0, plain.exit());
        String lookup = read(plain.out().resolve("src/main/java/com/servpp/generated/keys/ReadBasketController.java"));
        assertTrue(lookup, lookup.contains("@PostMapping(\"/keys/baskets/lookup\")"));
        assertFalse(lookup, lookup.contains("@PathVariable"));
    }

    @Test public void aDottedOrAmbiguousPlaceholderIsACompileError() throws Exception {
        var dotted = routeKeys("""
                @parameter(path="baskets/{member.memberNo}", method="GET")
                {
                    readBasket;
                }""");
        for (String target : List.of("spring-mybatis", "ts-nest")) {
            var run = build(dotted, target);
            assertNotEquals(run.output(), 0, run.exit());
            assertTrue(run.output(), run.output().contains("APP REST path placeholder {member.memberNo} on readBasket; write {memberMemberNo}"));
        }
        var ambiguous = routeKeys("""
                @parameter(path="bins/{memberMemberNo}", method="GET")
                {
                    readBin;
                }""");
        for (String target : List.of("spring-mybatis", "ts-nest")) {
            var run = build(ambiguous, target);
            assertNotEquals(run.output(), 0, run.exit());
            assertTrue(run.output(), run.output().contains("APP REST path placeholder {memberMemberNo} on readBin is ambiguous"));
        }
    }

    private static String bindingFailure(SppClass basket, String key, String placeholder) {
        var scenario = new SppScenario("ReadBasket");
        scenario.setFuncName("readBasket");
        scenario.setReadonly(true);
        scenario.getServiceBody().addLocalVar(new SppLocalVar(basket, "basket"));
        var routes = new ResourceRoutes(new SppDomain("keys"), name -> List.of(key),
                new ResourceRoutes.Paths(), (call, participant, field) -> ResourceRoutes.FieldUse.UNUSED);
        var operation = new InterfaceDeclarations.Operation("GET", "baskets/{" + placeholder + "}", List.of(), List.of());
        return assertThrows(CompilationException.class, () -> routes.derive(scenario, operation)).getMessage();
    }

    @Test public void aSkippedPerformerCannotSupplyAnExplicitPathVariable() {
        var member = new SppClass("Member", CompilationUnitType.entity);
        member.addField(new SppField(new SppClass("String"), "memberNo"));
        var performer = new SppField(member, "member");
        performer.setSyntheticRolePerformer(true);
        var basket = new SppClass("Basket", CompilationUnitType.role);
        basket.addField(performer);
        String message = bindingFailure(basket, "member.memberNo", "memberMemberNo");
        assertTrue(message, message.contains("APP REST path placeholder {memberMemberNo} on readBasket"));
        assertTrue(message, message.contains("no path binding for key member.memberNo"));
    }

    @Test public void aRenamedPathFactReportsTheOriginalPlaceholderAndKey() {
        var basket = new SppClass("Basket", CompilationUnitType.role);
        basket.addField(new SppField(new SppClass("String"), "id"));
        // Exercise the internal invariant directly. Normal APP validation rejects duplicate names earlier.
        basket.getSppFieldList().add(new SppField(new SppClass("long"), "id"));
        String message = bindingFailure(basket, "id", "id");
        assertTrue(message, message.contains("APP REST path placeholder {id} on readBasket"));
        assertTrue(message, message.contains("internal binding error for key id"));
        assertTrue(message, message.contains("expected {id}, generated {basketId}"));
    }

    @Test public void aCreatedRootKeepsItsCollectionPost() throws Exception {
        var ts = build(ROUTE_KEYS, "ts-nest");
        assertEquals(ts.output(), 0, ts.exit());
        var baskets = openApi(ts.out()).path("paths").path("/baskets");
        assertEquals(baskets.toString(), List.of("post"), fieldNames(baskets));
        var api = openApi(ts.out());
        String ref = baskets.path("post").path("requestBody").path("content").path("application/json")
                .path("schema").path("$ref").asText();
        var member = api.path("components").path("schemas").path(ref.substring(ref.lastIndexOf('/') + 1))
                .path("properties").path("basket").path("properties").path("member");
        // openBasket inserts: the member number is a body fact, not a path variable.
        assertTrue(member.toString(), member.path("properties").has("memberNo"));
        assertTrue(baskets.path("post").path("parameters").isEmpty());
    }
}
