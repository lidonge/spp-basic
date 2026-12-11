package com.servpp.lang;

import com.servpp.lang.models.*;
import java.nio.file.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Array filters a[cond], .first/.last/.exists/.empty/.length, projection a.field and .sum/.min/.max, and the filter defects fixed with them. */
public class ArrayChainTest {
    private static final String TYPES = """
            domain chains;
            Enum Status { OPEN, PAID }
            Role Line short line { Status status; int qty; decimal(12,2) amount; String code; boolean flag; }
            Role Order { int qty; int position; decimal(12,2) total; boolean ok; String kind; Line chosen; }
            """;

    private record Result(java.util.List<String> errors, java.util.List<String> warnings) { }

    private static Result compile(String body) throws Exception {
        Path file = Files.createTempFile("spp-chain", ".spp");
        Files.writeString(file, TYPES + "atomic calculate c(Order, Line[]) { " + body + " }\n");
        var errors = new java.util.ArrayList<String>();
        var warnings = new java.util.ArrayList<String>();
        try {
            SppProject project = new SppProject();
            new SppCompiler(file.toFile(), project).compile();
            SppDomain domain = project.getSppDomainMap().get("chains");
            domain.dealEntityToRoleMaps();
            errors.addAll(DomainDeploymentValidator.validate(project));
            errors.addAll(domain.validateAppDeclarations());
            warnings.addAll(domain.unusedParticipantWarnings());
        } catch (RuntimeException e) { errors.add(String.valueOf(e.getMessage())); }
        errors.removeIf(e -> e.contains("APP quantum store"));
        return new Result(errors, warnings);
    }

    private static void accepts(String body) throws Exception { assertEquals(body, java.util.List.of(), compile(body).errors()); }

    private static void rejects(String body, String message) throws Exception {
        var errors = compile(body).errors();
        assertTrue(body + " -> " + errors, errors.stream().anyMatch(e -> e.contains(message)));
    }

    @Test public void chainsCompile() throws Exception {
        accepts("order.total = lines[status == Status.OPEN].amount.sum;");
        accepts("order.total = lines.amount.sum; order.qty = lines.qty.max; order.ok = lines.exists && !lines.empty;");
        accepts("order.ok = lines[qty > 1 && flag].exists;");
        accepts("order.qty = lines[status == Status.PAID].length;");
        accepts("Line l = lines[status == Status.OPEN].last; if (l != null) { order.qty = l.qty; }");
    }

    @Test public void memberAccessAfterATerminatorCompiles() throws Exception {
        accepts("order.qty = lines[status == Status.OPEN].first.qty;");
        accepts("order.kind = lines[flag == true].last.code;");
    }

    @Test public void arrayMembersWinOverElementFields() throws Exception {
        // length is both an array member and (here) not a field; first/last stay element selectors
        accepts("order.qty = lines.length;");
    }

    @Test public void rejectsNonBooleanPredicateAndIndex() throws Exception {
        rejects("order.qty = lines[code].length;", "needs a boolean predicate");
        rejects("order.qty = lines[qty].qty;", "cannot depend on the element");
    }

    @Test public void anIntegerInTheBracketsIsAPositionAndABooleanIsAFilter() throws Exception {
        accepts("order.qty = lines[1].qty;");
        accepts("order.qty = lines[order.position].qty + lines[order.position + 1].qty;");
        accepts("Line l = lines[order.position]; order.total = l.amount;");
        accepts("order.kind = lines[0].code;");
        accepts("order.qty = lines[qty > 1].length;");
        rejects("order.qty = lines[1].nothing;", "Unknown field nothing");
    }

    @Test public void rejectsAggregateOfNonNumbers() throws Exception {
        rejects("order.total = lines.code.sum;", "sum");
    }

    @Test public void defectA_ambiguousNameIsACompileError() throws Exception {
        rejects("int qty = 1; order.ok = lines[qty == 1].exists;", "both a field of the element and a local variable");
    }

    @Test public void defectB_equalityIsDoubleEqualsAndBindsTighterThanAnd() throws Exception {
        accepts("order.ok = lines[flag == true && qty != 0].exists;");
        // single = inside a filter is the retired spelling (it silently bound as assignment): SPP_LEGACY_SYNTAX names ==
        var legacy = assertThrows(java.io.IOException.class, () -> compile("order.ok = lines[flag = true && qty != 0].exists;"));
        assertTrue(legacy.getMessage(), legacy.getMessage().contains("compare with =="));
    }

    @Test public void defectD_nestedConditionalIsRightAssociative() throws Exception {
        accepts("order.qty = order.ok ? 1 : order.position > 2 ? 2 : 3;");
    }

    @Test public void defectE_pickWorksInACalculate() throws Exception {
        accepts("Line chosen = lines[code == order.kind].first; order.qty = 1;");
    }

    @Test public void defectF_collectionUsedOnlyInAFilterIsNotUnused() throws Exception {
        var result = compile("order.ok = lines[qty > 1].exists;");
        assertTrue(result.warnings().toString(), result.warnings().stream().noneMatch(w -> w.contains("SPP_UNUSED_PARTICIPANT")));
    }

    @Test public void nullTestInsideAFilterCompiles() throws Exception {
        accepts("order.ok = lines[amount != null].exists;");
        accepts("order.total = lines[amount != null && qty > 1].amount.sum;");
        accepts("order.ok = lines[code == null].exists;");
        accepts("order.ok = lines[null != amount].exists;");
    }
}
