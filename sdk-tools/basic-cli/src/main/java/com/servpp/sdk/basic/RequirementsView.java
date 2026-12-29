package com.servpp.sdk.basic;

import com.servpp.lang.antlr.SppParser.*;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppField;
import com.servpp.lang.models.SppService;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.Trees;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static com.servpp.sdk.basic.SourceAnalysis.*;

final class RequirementsView {
    private final boolean chinese;
    private final StringBuilder markdown = new StringBuilder();

    RequirementsView(boolean chinese) {
        this.chinese = chinese;
    }

    String render(SourceAnalysis analysis) {
        heading(1, label("Requirements", "需求视图"));
        for (var domain : analysis.domains()) render(domain);
        return markdown.toString().stripTrailing() + "\n";
    }

    private void render(Domain domain) {
        heading(2, label("Domain", "业务域") + " " + code(domain.model().getName()));
        heading(3, label("Scenarios", "场景"));
        table(label("Scenario", "场景"), label("Completion result", "完成结果"));
        for (var declaration : domain.scenarios()) {
            var scenario = declaration.tree().scenario();
            var documentation = declaration.documentation(scenario);
            String result = tag(documentation, "result");
            if (result.isEmpty()) result = documentation.stream().takeWhile(line -> !line.startsWith("@")
                    && !line.matches("(?i)^(source|出处)\\s*[:：].*"))
                    .collect(Collectors.joining("\n")).strip();
            row(code(name(scenario.serviceDefinition())), prose(orMissing(result)));
        }

        Map<String, List<QuantumTransferContext>> transfers = new LinkedHashMap<>();
        Map<String, TreeSet<String>> counterparts = new TreeMap<>();
        for (var declaration : domain.atomics()) {
            var atomic = declaration.tree().atomicservice();
            if (atomic.quantumService() == null) continue;
            String name = name(atomic.serviceDefinition());
            var legs = SourceAnalysis.transfers(atomic);
            transfers.put(name, legs);
            var service = domain.service(name);
            for (var leg : legs) {
                String from = field(service, leg.qualifiedName(0).getText());
                String to = field(service, leg.qualifiedName(1).getText());
                if (from != null && to != null) {
                    counterparts.computeIfAbsent(from, ignored -> new TreeSet<>()).add("→ " + to);
                    counterparts.computeIfAbsent(to, ignored -> new TreeSet<>()).add("← " + from);
                }
            }
        }

        Map<String, TreeSet<String>> bounds = new TreeMap<>();
        for (var declaration : domain.scenarios()) {
            var scenario = declaration.tree().scenario();
            var service = domain.service(name(scenario.serviceDefinition()));
            for (var node : Trees.getDescendants(scenario.scenarioDeclaration())) {
                if (!(node instanceof QuantumBoundContext bound)) continue;
                String field = field(service, bound.qualifiedName().getText());
                if (field != null) bounds.computeIfAbsent(field, ignored -> new TreeSet<>()).add(interval(bound));
            }
        }
        renderLedger(domain, counterparts, bounds);

        for (var declaration : domain.scenarios()) renderScenario(domain, declaration.tree().scenario(), transfers);
        heading(3, label("Open items", "待办事项"));
        var open = domain.atomics().stream().map(d -> d.tree().atomicservice()).filter(atomic -> !implemented(atomic)).toList();
        if (open.isEmpty()) markdown.append(label("None.", "无。")).append('\n');
        for (var atomic : open) {
            markdown.append("- ").append(code(name(atomic.serviceDefinition()))).append(" (")
                    .append(effect(atomic.quantumService() == null ? atomic.servicetype().getText() : "quantum")).append(")\n");
        }

        heading(3, label("Source citations", "来源引文"));
        var citations = domain.citations();
        if (citations.isEmpty()) markdown.append(label("None.", "无。")).append('\n');
        for (var citation : citations)
            markdown.append("- ").append(code(citation.file() + ":" + citation.line()))
                    .append(" · ").append(prose(citation.text())).append('\n');
        markdown.append('\n');
    }

    private void renderLedger(Domain domain, Map<String, TreeSet<String>> counterparts,
                              Map<String, TreeSet<String>> bounds) {
        heading(3, label("Quantum ledger", "量子位台账"));
        table(label("Field", "字段"), label("Type", "类型"), label("Bounds", "边界"),
                label("Counter-position / destination", "对方仓位 / 去向"), label("Real / virtual", "真实 / 虚拟"));
        for (var declaration : domain.declarations()) {
            var unit = declaration.tree();
            if (unit.entity() != null)
                ledgerFields(declaration, unit.entity().Identifier().getText(), unit.entity().entityBody(),
                        counterparts, bounds);
            if (unit.role() != null && unit.role().roleBody() != null)
                ledgerFields(declaration, unit.role().Identifier().getText(), unit.role().roleBody().entityBody(),
                        counterparts, bounds);
            if (unit.actas() != null && unit.actas().mapBody() != null) {
                String owner = unit.actas().Identifier().getLast().getText();
                for (var member : unit.actas().mapBody().mapDeclaration()) {
                    if (member.fieldDeclaration() != null)
                        ledgerField(declaration, owner, member.fieldDeclaration(), counterparts, bounds);
                }
            }
        }
    }

    private void ledgerFields(Declaration declaration, String owner, EntityBodyContext body,
                              Map<String, TreeSet<String>> counterparts, Map<String, TreeSet<String>> bounds) {
        for (var member : body.entityBodyDeclaration())
            ledgerField(declaration, owner, member.fieldDeclaration(), counterparts, bounds);
    }

    private void ledgerField(Declaration declaration, String owner, FieldDeclarationContext field,
                             Map<String, TreeSet<String>> counterparts, Map<String, TreeSet<String>> bounds) {
        if (field.type() == null || field.type().quantumNumber() == null) return;
        var number = field.type().quantumNumber();
        String path = owner + "." + field.variableDeclaratorId().getText();
        var documentation = declaration.documentation(field);
        String position = switch (tag(documentation, "position")) {
            case "real" -> label("Real", "真实");
            case "virtual" -> label("Virtual", "虚拟");
            default -> "";
        };
        String declaredBounds = tag(documentation, "bounds");
        String declaredCounterpart = tag(documentation, "counterparty");
        row(code(path), code(number.numberType().getText()
                        + (number.numericPrecision() == null ? "" : number.numericPrecision().getText())),
                ledgerValue(declaredBounds, bounds.get(path)),
                ledgerValue(declaredCounterpart, counterparts.get(path)), orMissing(position));
    }

    private String ledgerValue(String documented, TreeSet<String> inferred) {
        var values = new ArrayList<String>();
        if (!documented.isEmpty()) values.add(prose(documented));
        if (inferred != null) inferred.stream().filter(value -> !value.equals(documented))
                .map(RequirementsView::code).forEach(values::add);
        return orMissing(String.join(", ", values));
    }

    private void renderScenario(Domain domain, ScenarioContext scenario, Map<String, List<QuantumTransferContext>> transfers) {
        String name = name(scenario.serviceDefinition());
        heading(3, code(name));
        heading(4, label("Participants and roles", "参与者与角色"));
        table(label("Participant", "参与者"), label("Type", "类型"), label("Kind", "类别"),
                label("Declared players / source", "声明扮演者 / 来源"));
        var service = domain.service(name);
        var parameters = service.getServiceBody().getSppLocalVarList();
        for (var parameter : parameters) {
            var type = (SppClass) parameter.getType();
            var players = new TreeSet<String>();
            if (type.getReferenceSource() != null) players.add(type.getReferenceSource());
            for (var declaration : domain.declarations()) {
                var take = declaration.tree().actas();
                if (take != null && take.Identifier().getLast().getText().equals(type.getName()))
                    take.Identifier().subList(0, take.Identifier().size() - 1).forEach(player -> players.add(player.getText()));
            }
            row(code(parameter.getParticipantWireName()), code(type.getName() + "[]".repeat(parameter.getArrayDimension())),
                    participantKind(type), orMissing(players.stream().map(RequirementsView::code).collect(Collectors.joining(", "))));
        }

        heading(4, label("Flow", "流程"));
        if (hasFlow(scenario)) {
            renderFlow(domain, children(scenario.scenarioDeclaration().executegroup()), 0, false, false);
        } else {
            markdown.append(label("No flow declared.", "尚未定义流程。")).append('\n');
        }

        heading(4, label("Transfers", "转账明细"));
        table(label("Service", "服务"), label("From", "转出"), label("To", "转入"),
                label("Amount", "金额"), label("Call bounds", "调用边界"));
        for (var node : Trees.getDescendants(scenario.scenarioDeclaration())) {
            if (!(node instanceof AtomiccallContext call) || call.Identifier() == null) continue;
            String operation = call.Identifier().getText();
            var target = domain.service(operation);
            if (target == null) continue;
            var legs = transfers.getOrDefault(target.getFuncName(), List.of());
            String callBounds = call.quantumBounds() == null ? ""
                    : call.quantumBounds().quantumBound().stream().map(b -> code(text(b.qualifiedName()) + ": " + interval(b)))
                    .collect(Collectors.joining(", "));
            for (var leg : legs)
                row(code(operation), code(text(leg.qualifiedName(0))), code(text(leg.qualifiedName(1))),
                        code(text(leg.expression())), orMissing(callBounds));
        }
    }

    private boolean renderFlow(Domain domain, List<ParseTree> statements, int depth,
                               boolean inTransaction, boolean afterTransaction) {
        for (var child : statements) {
            if (child instanceof AtomiccallContext call) {
                if (call.Identifier() == null) {
                    step(depth, effect("check"), code("identify(" + text(call.qualifiedName()) + ")"));
                } else {
                    var target = domain.service(call.Identifier().getText());
                    String kind = target == null ? "" : target.isDeclaredQuantumService() ? "quantum" : target.getServiceType().name();
                    if (kind.equals("update") && !inTransaction && afterTransaction) kind = "record";
                    int end = call.scenarioBranch() == null ? call.getStop().getStartIndex()
                            : call.scenarioBranch().getStart().getStartIndex();
                    step(depth, effect(kind), code(text(call, end)));
                }
                if (call.scenarioBranch() != null)
                    renderFlow(domain, children(call.scenarioBranch()), depth + 1, inTransaction, afterTransaction);
            } else if (child instanceof TransactionStatementsContext transaction) {
                String propagation = transaction.transactionPropagation() == null ? ""
                        : code(transaction.transactionPropagation().getText());
                step(depth, effect("transaction"), propagation);
                renderFlow(domain, children(transaction), depth + 1, true, afterTransaction);
                afterTransaction = true;
            } else if (child instanceof TransactionFailureContext failure) {
                String target = failure.qualifiedName() == null ? "" : code(text(failure.qualifiedName()));
                step(depth - 1, label("On transaction failure", "事务失败时"), target);
                renderFlow(domain, children(failure), depth, false, afterTransaction);
            } else if (child instanceof ScenarioIfContext branch) {
                step(depth, label("If", "如果"), code(text(branch.expression())));
                renderFlow(domain, children(branch.scenarioBranch(0)), depth + 1, inTransaction, afterTransaction);
                if (branch.scenarioIf() != null || branch.scenarioBranch().size() > 1) {
                    step(depth, label("Else", "否则"), "");
                    if (branch.scenarioIf() != null)
                        renderFlow(domain, List.of(branch.scenarioIf()), depth + 1, inTransaction, afterTransaction);
                    else renderFlow(domain, children(branch.scenarioBranch(1)), depth + 1, inTransaction, afterTransaction);
                }
            } else if (child instanceof ScenarioLoopContext loop) {
                // "For each line in batch.lines (at most 20)"; the body is listed once, under the loop.
                step(depth, label("For each", "逐项"), code(loop.loopVariable().getText() + " : "
                        + text(loop.expression()) + (loop.loopBound() == null ? "" : ", max " + loop.loopBound().getText())));
                renderFlow(domain, children(loop), depth + 1, inTransaction, afterTransaction);
            } else if (child instanceof SerialgroupContext || child instanceof ParallelgroupContext) {
                boolean serial = child instanceof SerialgroupContext;
                step(depth, serial ? label("Serial", "串行") : label("Parallel", "并行"), "");
                boolean nestedTransaction = renderFlow(domain, children((ParserRuleContext) child),
                        depth + 1, inTransaction, afterTransaction);
                if (serial) afterTransaction = nestedTransaction;
            }
        }
        return afterTransaction;
    }

    private String participantKind(SppClass type) {
        return switch (type.getType()) {
            case entity -> label("Entity", "实体");
            case reference -> label("Reference", "引用");
            case role -> label("Role", "角色");
            case contract -> label("Contract", "契约");
            default -> type.getType().name();
        };
    }

    private String effect(String kind) {
        return switch (kind) {
            case "query" -> label("Query", "查询");
            case "check" -> label("Check", "校验");
            case "calculate" -> label("Calculate", "计算");
            case "transaction" -> label("Transaction", "事务");
            case "quantum" -> label("Quantum update", "量子更新");
            case "update", "insert", "delete" -> label("Update", "更新");
            case "record" -> label("Record", "留痕");
            default -> label("Call", "调用");
        };
    }

    private static String interval(QuantumBoundContext bound) {
        return "[" + text(bound.expression(0)) + ", " + text(bound.expression(1)) + "]";
    }

    private static String field(SppService service, String path) {
        if (service != null && service.getServiceBody().getQualifieField(path) instanceof SppField field
                && field.isQuantum() && field.getParent() != null)
            return field.getParent().getName() + "." + field.getName();
        return null;
    }

    private static String name(ServiceDefinitionContext definition) { return definition.Identifier().getText(); }

    private void heading(int level, String title) {
        if (markdown.length() >= 2 && markdown.charAt(markdown.length() - 2) != '\n') markdown.append('\n');
        markdown.append("#".repeat(level)).append(' ').append(title).append("\n\n");
    }

    private void table(String... columns) {
        row(columns);
        row(Arrays.stream(columns).map(column -> "---").toArray(String[]::new));
    }

    private void row(String... cells) {
        markdown.append("| ").append(String.join(" | ", cells)).append(" |\n");
    }

    private void step(int depth, String kind, String detail) {
        markdown.append("    ".repeat(depth)).append("- ").append(kind);
        if (!detail.isEmpty()) markdown.append(" · ").append(detail);
        markdown.append('\n');
    }

    private String label(String english, String zh) { return chinese ? zh : english; }
    private String orMissing(String value) { return value.isEmpty() ? "—" : value; }

    private static String prose(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\\", "\\\\").replace("|", "\\|").replace("\r", "").replace("\n", "<br>");
    }

    private static String code(String value) {
        value = value.replace("|", "\\|").replaceAll("\\R\\s*", " ");
        int width = 1;
        var backticks = java.util.regex.Pattern.compile("`+").matcher(value);
        while (backticks.find()) width = Math.max(width, backticks.group().length() + 1);
        String fence = "`".repeat(width);
        return width == 1 ? fence + value + fence : fence + " " + value + " " + fence;
    }
}
