package com.servpp.lang.lint;

import com.servpp.lang.antlr.SppParser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.Trees;

import java.util.List;

import static com.servpp.lang.antlr.SppParser.*;

/**
 * Query-in-loop rule (owner: "循环调用数据库查询本身就是一个非常低效的做法，应该把查询的优化交给技术层"): a query or find
 * called inside a loop body costs one database round trip per iteration. The business reads the set once with an
 * array query and loops over the result; how that read is served is an APP/PHY decision. A warning only: the
 * typed validator separately rejects queries from atomic bodies, and scenarios cannot loop.
 */
public final class LoopQueryLint {
    public static final String CODE = "SPP_QUERY_IN_LOOP";

    private LoopQueryLint() { }

    public static void check(List<RedundancyLint.Source> sources, RedundancyLint.Reporter reporter) {
        var effects = DataAccessLint.indexed(sources);
        for (var source : sources) {
            if (!(source.tree() instanceof SppParser.ProgramContext spp)) continue;
            for (var unit : spp.compilationUnits().compilationUnit()) {
                ParserRuleContext owner = unit.atomicservice() != null ? unit.atomicservice() : unit.scenario();
                if (owner == null) continue;
                for (var node : Trees.findAllRuleNodes(owner, SppParser.RULE_atomiccall)) {
                    var call = (AtomiccallContext) node;
                    var loop = enclosingLoop(call, owner);
                    if (loop == null || !effects.isQuery(call)) continue;
                    String name = call.Identifier().getText();
                    reporter.warn(source, call.Identifier().getSymbol(), CODE, "Query " + name + " is called inside a "
                            + loop + " loop, one database read per iteration. Read the set once with an array query"
                            + " (find...by over a set) before the loop and loop over the result; leave the query"
                            + " optimisation to APP/PHY.");
                }
            }
        }
    }

    /** The keyword of the innermost loop around the call inside its service, or null. */
    private static String enclosingLoop(ParserRuleContext call, ParserRuleContext owner) {
        for (var node = call.getParent(); node != null && node != owner; node = node.getParent()) {
            if (node instanceof CalculationStatementContext statement && statement.getChildCount() > 1
                    && statement.getChild(1).getText().equals("(")) {
                String keyword = statement.getStart().getText();
                if (keyword.equals("for") || keyword.equals("while")) return keyword;
            }
        }
        return null;
    }
}
