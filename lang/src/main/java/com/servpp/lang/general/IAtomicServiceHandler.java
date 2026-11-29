package com.servpp.lang.general;


import com.servpp.lang.models.SppService;
import com.servpp.lang.antlr.SppParser;

/**
 * @author lidong@date 2023-11-01@version 1.0
 */
public interface IAtomicServiceHandler extends IServiceDefinitionHandler {
    @Override
    default void enterAtomicservice(SppParser.AtomicserviceContext ctx) {
        SppService currentClass = new SppService("");
        currentClass.setType(CompilationUnitType.atomicservice);
        boolean quantumService = ctx.quantumService() != null;
        currentClass.setQuantumService(quantumService);
        currentClass.setDeclaredQuantumService(quantumService);
        if (ctx.orderMarker() != null) {
            currentClass.setServiceType(ServiceType.update);
            currentClass.setOrderService(true);
        }
        getSppDomain().setCurrentClass(currentClass);

//        push(CompilationUnitType.atomicservice);
    }

    @Override
    default void exitAtomicservice(SppParser.AtomicserviceContext ctx) {
        if (ctx.orderBody() != null) {
            SppService service = (SppService) getSppDomain().getCurrentClass();
            var statements = ctx.orderBody().orderStatement();
            if (statements.size() != 1) {
                getSppDomain().addAppParseError(com.servpp.lang.general.expr.BusinessCalculationCompiler.sourceLocation(ctx.getStart())
                        + " [SPP_ORDER_STATEMENT_PLACE] Quantum order " + service.getName()
                        + " must contain exactly one order statement, found " + statements.size()
                        + ". Run spp-basic explain SPP_ORDER_STATEMENT_PLACE.");
            } else {
                try {
                    service.setBusinessImplementation(java.util.List.of(
                            com.servpp.lang.general.expr.BusinessCalculationCompiler.order(statements.get(0), getSppDomain())));
                } catch (IllegalArgumentException e) {
                    getSppDomain().addAppParseError("Business service " + service.getName() + " at line "
                            + ctx.getStart().getLine() + ": " + e.getMessage());
                }
            }
        }
        if (ctx.calculationBody() != null) {
            SppService service = (SppService) getSppDomain().getCurrentClass();
            try {
                service.setBusinessImplementation(com.servpp.lang.general.expr.BusinessCalculationCompiler.body(ctx.calculationBody(), getSppDomain()));
            } catch (IllegalArgumentException e) {
                getSppDomain().addAppParseError("Business service " + service.getName() + " at line "
                        + ctx.getStart().getLine() + ": " + e.getMessage());
            }
        }
        getSppDomain().setCurrentClass(null);
    }

    @Override default void enterOrderMarker(SppParser.OrderMarkerContext ctx) { }
    @Override default void exitOrderMarker(SppParser.OrderMarkerContext ctx) { }
    @Override default void enterOrderBody(SppParser.OrderBodyContext ctx) { }
    @Override default void exitOrderBody(SppParser.OrderBodyContext ctx) { }
    @Override default void enterOrderStatement(SppParser.OrderStatementContext ctx) { }
    @Override default void exitOrderStatement(SppParser.OrderStatementContext ctx) { }
    @Override default void enterOrderPlace(SppParser.OrderPlaceContext ctx) { }
    @Override default void exitOrderPlace(SppParser.OrderPlaceContext ctx) { }
    @Override default void enterOrderCancel(SppParser.OrderCancelContext ctx) { }
    @Override default void exitOrderCancel(SppParser.OrderCancelContext ctx) { }
    @Override default void enterOrderOn(SppParser.OrderOnContext ctx) { }
    @Override default void exitOrderOn(SppParser.OrderOnContext ctx) { }
    @Override default void enterOrderClause(SppParser.OrderClauseContext ctx) { }
    @Override default void exitOrderClause(SppParser.OrderClauseContext ctx) { }

    @Override
    default void enterServicetype(SppParser.ServicetypeContext ctx){
        String stype = ctx.getChild(0).getText();
        SppService service = (SppService) getSppDomain().getCurrentClass();
        if ("insert".equals(stype) || "delete".equals(stype)) {
            service.setServiceType(ServiceType.update);
            service.setPersistenceOperation(stype);
        } else {
            service.setServiceType(ServiceType.valueOf(stype));
            if ("update".equals(stype)) service.setPersistenceOperation("update");
        }
    }
    @Override
    default void exitServicetype(SppParser.ServicetypeContext ctx){
//        push(ServiceType.valueOf(stype));
    }

}
