package com.servpp.lang;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.*;

/** The compile-time diagnostics of the {@code quantum order} service (design OPEX2SPP V0.8, section 14.7). */
public class QuantumOrderDiagnosticsTest {
    private static final String SPP = """
            domain trade;
            Enum TimeInForce { GTC: "GTC", IOC: "IOC", OTHER: other }
            Enum Plain { A: "A", B: "B", OTHER: other }
            Enum OrderStatus { NEW: "NEW", PARTIALLY_FILLED: "PARTIALLY_FILLED", FILLED: "FILLED", CANCELED: "CANCELED", REJECTED: "REJECTED", OTHER: other }
            Entity Market short market { String(16) symbol; String(8) paymentAsset; String(8) commodityAsset; BigDecimal(20,10) priceTick; BigDecimal(20,10) quantityTick; }
            Entity Position short position { String(24) account; String(24) trader; String(8) asset; quantum BigDecimal(30,10) balance; BigDecimal(30,10) frozen; }
            Entity TraderContract short contract { String(24) trader; BigDecimal(30,10) creditLine; BigDecimal(8,6) makerRate; BigDecimal(8,6) takerRate; }
            Role PayPosition short pay;
            Role ReceivePosition short receive;
            take Position as PayPosition;
            take Position as ReceivePosition;
            Contract OrderRequest short request {
                String(24) trader; String(16) symbol; TimeInForce tif; Plain plain;
                BigDecimal(30,10) quantity; BigDecimal(30,10) price; BigDecimal(30,10) budget;
                business("Order number") String(24) orderNumber;
            }
            Role OrderFill short fill { BigDecimal(30,10) price; BigDecimal(30,10) quantity; BigDecimal(30,10) amount; BigDecimal(30,10) fee; String(8) feeAsset; }
            Role OrderTicket short ticket {
                business("Order number") String(24) orderId; OrderStatus status; BigDecimal(30,10) remaining; OrderFill[] fills;
            }
            Role BadTicket short badTicket { business("Order number") String(24) orderId; }
            %s
            """;
    private static final String PLACE = "PayPosition.balance => ReceivePosition.balance on Market limit {"
            + " quantity: OrderRequest.quantity; price: OrderRequest.price; tif: OrderRequest.tif;"
            + " makerRate: TraderContract.makerRate; takerRate: TraderContract.takerRate; result: OrderTicket; }";
    private static final String SIGNATURE = "(OrderRequest, Market, TraderContract, PayPosition, ReceivePosition, OrderTicket)";
    private static final String SCENARIO = """
            Scenario serial placeOrder(OrderRequest, Market, TraderContract, PayPosition, ReceivePosition, OrderTicket) {
                transaction { place(request, market, contract, pay, receive, ticket) bounds { pay.balance: [-contract.creditLine, null]; }; }
            }
            """;
    private static final String APP = """
            domain trade;
            quantumStore ledger { attribute Position.balance; }
            markets venue for Market {
                key symbol; payment paymentAsset; commodity commodityAsset; priceTick priceTick; quantityTick quantityTick;
                position Position(account) balance owner trader asset asset;
            }
            scope { local { order resource(units) place; } }
            """;

    private static List<String> errors(String services, String scenario) throws Exception { return errors(services, scenario, APP); }

    private static List<String> errors(String services, String scenario, String app) throws Exception {
        File dir = Files.createTempDirectory("spp-order-test").toFile();
        File spp = new File(dir, "trade.spp"), appFile = new File(dir, "trade.app");
        Files.writeString(spp.toPath(), SPP.formatted(services + "\n" + scenario), StandardCharsets.UTF_8);
        Files.writeString(appFile.toPath(), app, StandardCharsets.UTF_8);
        SppProject project = new SppProject();
        new SppCompiler(spp, project).compile();
        project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
        new AppCompiler(appFile, project).compile();
        return project.getSppDomainMap().values().iterator().next().validateAppDeclarations();
    }

    private static String place(String statement) { return "quantum order place" + SIGNATURE + " { " + statement + " }"; }

    private static void expect(String code, List<String> errors) {
        assertTrue(code + " expected in " + errors, errors.stream().anyMatch(error -> error.contains("[" + code + "]")));
        assertTrue(code + " has an explain page", com.servpp.lang.lint.DiagnosticPages.explain(code).isPresent());
    }

    private static void clean(List<String> errors) {
        assertTrue(errors.toString(), errors.stream().noneMatch(error -> error.contains("SPP_ORDER_") || error.contains("APP_MARKET_BINDING_MISSING")));
    }

    @Test public void aWellFormedLimitOrderCompilesWithTypeNamesAndWithShortNames() throws Exception {
        clean(errors(place(PLACE), SCENARIO));
        clean(errors(place("pay.balance => receive.balance on market limit { quantity: request.quantity; price: request.price; tif: request.tif;"
                + " makerRate: contract.makerRate; takerRate: contract.takerRate; result: ticket; }"), SCENARIO));
    }

    @Test public void literalTifAndAMarketOrderWithBothSizeClausesCompile() throws Exception {
        clean(errors(place(PLACE.replace("tif: OrderRequest.tif;", "tif: ioc;")), SCENARIO));
        clean(errors(place("PayPosition.balance => ReceivePosition.balance on Market market {"
                + " budget: OrderRequest.budget; quantity: OrderRequest.quantity; takerRate: TraderContract.takerRate; result: OrderTicket; }"), SCENARIO));
    }

    @Test public void aCancelHasNoEndpointsAndNeedsNoBounds() throws Exception {
        String cancel = "quantum order cancelResting(OrderRequest, Market, OrderTicket) { cancel on Market {"
                + " order: OrderRequest.orderNumber; owner: OrderRequest.trader; result: OrderTicket; } }";
        String scenario = "Scenario serial cancelOrder(OrderRequest, Market, OrderTicket) { transaction { cancelResting(request, market, ticket); } }";
        clean(errors(cancel, scenario, APP.replace("place;", "cancelResting;")));
    }

    @Test public void theOrderStatementBelongsOnlyToAQuantumOrderBodyOfOneStatement() throws Exception {
        expect("SPP_ORDER_STATEMENT_PLACE", errors("quantum update misplaced" + SIGNATURE + " { " + PLACE + " }", ""));
        expect("SPP_ORDER_STATEMENT_PLACE", errors(place(PLACE + " " + PLACE), SCENARIO));
        expect("SPP_ORDER_STATEMENT_PLACE", errors(place(""), SCENARIO));
    }

    @Test public void endpointsAreScalarQuantumFactsOfTwoDifferentRoles() throws Exception {
        expect("SPP_ORDER_ENDPOINT", errors(place(PLACE.replace("ReceivePosition.balance", "PayPosition.balance")), SCENARIO));
        expect("SPP_ORDER_ENDPOINT", errors(place(PLACE.replace("ReceivePosition.balance", "ReceivePosition.frozen")), SCENARIO));
        expect("SPP_ORDER_ENDPOINT", errors("quantum order place(OrderRequest, Market, TraderContract, Position, Position, OrderTicket) { "
                + PLACE.replace("PayPosition.balance", "pos.balance").replace("ReceivePosition.balance", "pos.balance") + " }", ""));
    }

    @Test public void clausesAreCompleteKnownAndExclusive() throws Exception {
        expect("SPP_ORDER_CLAUSE_MISSING", errors(place(PLACE.replace(" price: OrderRequest.price;", "")), SCENARIO));
        expect("SPP_ORDER_CLAUSE_UNKNOWN", errors(place(PLACE.replace("result:", "budget: OrderRequest.budget; result:")), SCENARIO));
        String market = "PayPosition.balance => ReceivePosition.balance on Market market { %s takerRate: TraderContract.takerRate; result: OrderTicket; }";
        expect("SPP_ORDER_CLAUSE_UNKNOWN", errors(place(market.formatted("quantity: OrderRequest.quantity; tif: OrderRequest.tif;")), SCENARIO));
        expect("SPP_ORDER_CLAUSE_EXCLUSIVE", errors(place(market.formatted("")), SCENARIO));
    }

    @Test public void clauseValuesHaveTheirTypes() throws Exception {
        expect("SPP_ORDER_CLAUSE_TYPE", errors(place(PLACE.replace("price: OrderRequest.price;", "price: OrderRequest.symbol;")), SCENARIO));
        expect("SPP_ORDER_CLAUSE_TYPE", errors(place(PLACE.replace("tif: OrderRequest.tif;", "tif: OrderRequest.plain;")), SCENARIO));
        expect("SPP_ORDER_TIF_LITERAL", errors(place(PLACE.replace("tif: OrderRequest.tif;", "tif: fok;")), SCENARIO));
    }

    @Test public void theResultParticipantHasTheFixedSlots() throws Exception {
        String badSignature = SIGNATURE.replace("OrderTicket", "BadTicket");
        expect("SPP_ORDER_RESULT_SLOT", errors("quantum order place" + badSignature + " { " + PLACE.replace("OrderTicket", "BadTicket") + " }",
                SCENARIO.replace("OrderTicket", "BadTicket")));
    }

    @Test public void theCallSiteBoundsThePayPositionAndOneOrderRunsPerTransaction() throws Exception {
        expect("SPP_ORDER_SCENARIO_BOUNDS", errors(place(PLACE), SCENARIO.replace(" bounds { pay.balance: [-contract.creditLine, null]; }", "")));
        // The receive position is only credited: it needs no bound; the pay bound may be unlimited.
        clean(errors(place(PLACE), SCENARIO.replace("[-contract.creditLine, null]", "[null, null]")));
        String twice = "place(request, market, contract, pay, receive, ticket) bounds { pay.balance: [null, null]; };";
        expect("SPP_ORDER_SINGLE_PER_TRANSACTION", errors(place(PLACE), SCENARIO.replace("transaction { ", "transaction { " + twice + " ")));
    }

    @Test public void theMarketAndTheServiceAreBoundInTheApp() throws Exception {
        expect("APP_MARKET_BINDING_MISSING", errors(place(PLACE), SCENARIO, APP.replaceAll("(?s)markets venue.*?\\n\\}\\n", "")));
        expect("APP_MARKET_BINDING_MISSING", errors(place(PLACE), SCENARIO, APP.replace("order resource(units) place;", "")));
        expect("APP_MARKET_BINDING_MISSING", errors(place(PLACE), SCENARIO, APP.replace("quantityTick quantityTick;", "")));
        expect("APP_MARKET_BINDING_MISSING", errors(place(PLACE), SCENARIO, APP.replace("owner trader asset asset", "owner trader asset missing")));
    }

    @Test public void theOrderServiceIsAnUpdateWithAnOrderStatementAndALoweredBinding() throws Exception {
        File dir = Files.createTempDirectory("spp-order-test").toFile();
        File spp = new File(dir, "trade.spp"), appFile = new File(dir, "trade.app");
        Files.writeString(spp.toPath(), SPP.formatted(place(PLACE) + "\n" + SCENARIO), StandardCharsets.UTF_8);
        Files.writeString(appFile.toPath(), APP, StandardCharsets.UTF_8);
        SppProject project = new SppProject();
        new SppCompiler(spp, project).compile();
        project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
        new AppCompiler(appFile, project).compile();
        var domain = project.getSppDomainMap().values().iterator().next();
        assertTrue(domain.validateAppDeclarations().toString(), domain.validateAppDeclarations().stream().noneMatch(e -> e.contains("ORDER")));
        var service = (SppService) domain.getSppClass("Place");
        assertTrue(service.isOrderService());
        assertTrue(service.isQuantumService());
        assertEquals("venue", service.getMarketBinding().name);
        assertEquals("QUANTUM", service.getTransactionModeName());
        assertTrue(service.getPhysicalJavaStatements().get(0).getJavaStatement().contains("QuantumOrderExecution.limit("));
        assertEquals(java.util.Set.of("balance"), service.debitedQuantumPositions().get(3));
    }
}
