package com.servpp.sdk.testgen;

import com.servpp.lang.antlr.SppBaseListener;
import org.antlr.v4.runtime.tree.ParseTreeWalker;
import com.servpp.lang.antlr.SppParser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Enumerates mutants of the business rules from the parse trees of one domain: each mutant is one textual edit at
 * an exact source position, applied to a scratch copy (the business source is never touched).
 * Operators: ROR (relational boundary/negation), LCR (&& / ||), CRP (rule constant +-1 unit), RCR (rejection code
 * swapped for another member), RQD (require deleted), QTD (transfer direction reversed), QTA (transfer amount + 1),
 * AOR (arithmetic + - * / and compound assignment), CNG (if condition negated).
 */
final class Mutants {
    record Mutant(String id, String operator, String service, Path file, int line, int start, int stop, String original,
                  String replacement) {
        String apply(String text) {
            if (!text.substring(start, stop + 1).equals(original))
                throw new IllegalStateException(id + ": source changed at " + file + ":" + line);
            return text.substring(0, start) + replacement + text.substring(stop + 1);
        }
        String describe() { return id + " " + operator + " " + service + " " + file.getFileName() + ":" + line + " `" + original
                + "` -> `" + replacement + "`"; }
    }

    private final Model model;
    final List<Mutant> mutants = new ArrayList<>();

    Mutants(Model model) { this.model = model; }

    Mutants enumerate() {
        for (Model.SourceFile file : model.files) {
            for (var unit : file.tree().compilationUnits().compilationUnit()) {
                if (unit.constantDeclaration() != null) constant(file, unit.constantDeclaration());
                var atomic = unit.atomicservice();
                if (atomic == null || atomic.calculationBody() == null) continue;
                String service = atomic.serviceDefinition().Identifier().getText();
                if (!model.services.containsKey(service)) continue;
                ParseTreeWalker.DEFAULT.walk(new Visitor(file, service), atomic.calculationBody());
            }
        }
        return this;
    }

    private void constant(Model.SourceFile file, SppParser.ConstantDeclarationContext c) {
        var literal = c.literal();
        if (literal.IntegerLiteral() == null && literal.FloatingPointLiteral() == null) return;
        String name = c.Identifier().getText();
        BigDecimal value = new BigDecimal(literal.getText().replace("_", ""));
        BigDecimal unit = BigDecimal.ONE.movePointLeft(Math.max(value.scale(), 0));
        add("CRP", "const " + name, file, literal.getStart(), literal.getStop(), value.add(unit).toPlainString());
        if (c.constantSign == null && value.compareTo(unit) >= 0 || c.constantSign != null)
            add("CRP", "const " + name, file, literal.getStart(), literal.getStop(), value.subtract(unit).abs().toPlainString());
    }

    private void add(String operator, String service, Model.SourceFile file, Token start, Token stop, String replacement) {
        String original = file.text().substring(start.getStartIndex(), stop.getStopIndex() + 1);
        if (original.equals(replacement)) return;
        String id = String.format("M%03d", mutants.size() + 1);
        mutants.add(new Mutant(id, operator, service, file.path(), start.getLine(), start.getStartIndex(), stop.getStopIndex(),
                original, replacement));
    }

    private final class Visitor extends SppBaseListener {
        private final Model.SourceFile file;
        private final String service;
        Visitor(Model.SourceFile file, String service) { this.file = file; this.service = service; }

        private Token op(ParserRuleContext ctx) { return ((TerminalNode) ctx.getChild(1)).getSymbol(); }

        @Override public void enterLogicGreatLessExpr(SppParser.LogicGreatLessExprContext ctx) {
            Token op = op(ctx);
            String to = switch (op.getText()) { case ">" -> ">="; case ">=" -> ">"; case "<" -> "<="; default -> "<"; };
            add("ROR", service, file, op, op, to);
        }

        @Override public void enterLogicEqualsExpr(SppParser.LogicEqualsExprContext ctx) {
            Token op = op(ctx);
            if (!op.getText().equals("~=")) add("ROR", service, file, op, op, op.getText().equals("==") ? "!=" : "==");
        }

        @Override public void enterLogicAndExpr(SppParser.LogicAndExprContext ctx) {
            add("LCR", service, file, op(ctx), op(ctx), "||");
        }

        @Override public void enterLogicOrExpr(SppParser.LogicOrExprContext ctx) {
            add("LCR", service, file, op(ctx), op(ctx), "&&");
        }

        @Override public void enterPlusMinusExpr(SppParser.PlusMinusExprContext ctx) {
            add("AOR", service, file, op(ctx), op(ctx), op(ctx).getText().equals("+") ? "-" : "+");
        }

        @Override public void enterDevMultModeExpr(SppParser.DevMultModeExprContext ctx) {
            String text = op(ctx).getText();
            if (!text.equals("%")) add("AOR", service, file, op(ctx), op(ctx), text.equals("*") ? "/" : "*");
        }

        @Override public void enterCalculationAssignment(SppParser.CalculationAssignmentContext ctx) {
            if (ctx.getChildCount() == 3 && ctx.expression() != null) {
                Token op = ((TerminalNode) ctx.getChild(1)).getSymbol();
                String to = switch (op.getText()) { case "+=" -> "-="; case "-=" -> "+="; case "*=" -> "/="; case "/=" -> "*="; default -> null; };
                if (to != null) add("AOR", service, file, op, op, to);
            }
        }

        @Override public void enterPrimaryExprLiteral(SppParser.PrimaryExprLiteralContext ctx) {
            var literal = ctx.literal();
            if (literal.IntegerLiteral() != null || literal.FloatingPointLiteral() != null) {
                BigDecimal value = new BigDecimal(literal.getText().replace("_", ""));
                BigDecimal unit = BigDecimal.ONE.movePointLeft(Math.max(value.scale(), 0));
                add("CRP", service, file, literal.getStart(), literal.getStop(), value.add(unit).toPlainString());
            }
        }

        @Override public void enterCalculationStatement(SppParser.CalculationStatementContext ctx) {
            String head = ctx.getStart().getText();
            if (head.equals("require") && ctx.rejectionCode() != null) {
                add("RQD", service, file, ctx.getStart(), ctx.getStop(), ";");
                String code = ctx.rejectionCode().getText();
                int dot = code.lastIndexOf('.');
                if (dot > 0 && model.isEnumName(code.substring(0, dot))) {
                    var enumeration = (com.servpp.lang.models.SppEnum) model.domain.getSppClass(code.substring(0, dot));
                    for (var item : enumeration.getItems())
                        if (item.getFallback() == null && !item.getName().equals(code.substring(dot + 1))) {
                            add("RCR", service, file, ctx.rejectionCode().getStart(), ctx.rejectionCode().getStop(),
                                    code.substring(0, dot + 1) + item.getName());
                            break;
                        }
                }
            } else if (head.equals("if") && ctx.expression() != null) {
                var condition = ctx.expression();
                add("CNG", service, file, condition.getStart(), condition.getStop(), "!(" + text(condition) + ")");
            }
            if (ctx.quantumTransfer() != null) {
                var t = ctx.quantumTransfer();
                String from = text(t.qualifiedName(0)), to = text(t.qualifiedName(1));
                add("QTD", service, file, t.qualifiedName(0).getStart(), t.qualifiedName(1).getStop(), to + " -> " + from);
                add("QTA", service, file, t.expression().getStart(), t.expression().getStop(), "(" + text(t.expression()) + ") + 1");
            }
        }

        private String text(ParserRuleContext ctx) {
            return file.text().substring(ctx.getStart().getStartIndex(), ctx.getStop().getStopIndex() + 1);
        }
    }

    static Map<String, Long> byOperator(List<Mutant> list) {
        var result = new java.util.TreeMap<String, Long>();
        for (Mutant m : list) result.merge(m.operator(), 1L, Long::sum);
        return result;
    }
}
