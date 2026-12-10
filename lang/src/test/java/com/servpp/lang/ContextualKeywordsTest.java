package com.servpp.lang;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Keywords are contextual names, and a technical-looking field name is a warning, not an error. */
public class ContextualKeywordsTest {
    private static final String APP = """
            domain words;
            application wordsApp { environment testing { deploy words; } }
            scope { local { relabel; } }
            """;

    private SppDomain compile(String spp) throws Exception {
        File dir = Files.createTempDirectory("spp-contextual-keywords").toFile();
        File sppFile = new File(dir, "words.spp"), appFile = new File(dir, "words.app");
        Files.writeString(sppFile.toPath(), spp, StandardCharsets.UTF_8);
        Files.writeString(appFile.toPath(), APP, StandardCharsets.UTF_8);
        SppProject project = new SppProject();
        new SppCompiler(sppFile, project).compile();
        project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
        new AppCompiler(appFile, project).compile();
        return project.getSppDomainMap().values().iterator().next();
    }

    private static List<String> errors(SppDomain domain) {
        domain.checkSemanticFinally(null);
        return domain.validateAppDeclarations();
    }

    @Test public void everyKeywordIsAFieldALocalAMemberAndAnEnumValue() throws Exception {
        var words = List.of("domain", "const", "Enum", "Entity", "Reference", "from", "business", "String", "quantum", "Role",
                "Contract", "short", "take", "as", "takeall", "mapsame", "Scenario", "serial", "parallel", "atomic", "require",
                "check", "if", "else", "while", "for", "switch", "break", "continue", "case", "default", "new", "query",
                "calculate", "update", "insert", "delete", "transaction", "REQUIRED", "REQUIRES_NEW", "NESTED", "identify",
                "bounds", "boolean", "char", "DateTime", "int", "long", "float", "double", "decimal", "BigDecimal",
                "BigInteger", "other");
        var fields = new StringBuilder();
        var body = new StringBuilder();
        for (String word : words) {
            fields.append("    String ").append(word).append(";\n");
            body.append("    String ").append(word).append(" = holder.").append(word).append(";\n")
                    .append("    holder.").append(word).append(" = ").append(word).append(";\n");
        }
        String spp = "domain words;\nEnum Mode { check, update, transaction, other, default, A:\"a\":other }\n"
                + "Contract Holder {\n" + fields + "    Mode mode;\n}\n"
                + "atomic calculate relabel(Holder) {\n" + body + "}\n";
        assertTrue(errors(compile(spp)).isEmpty());
    }

    @Test public void aTechnicalLookingFieldNameWithoutBusinessMeaningWarnsInsteadOfFailing() throws Exception {
        String spp = """
                domain words;
                Contract Holder { String transactionId; String requestId; int version; String id; String rowKey; String code; }
                atomic calculate relabel(Holder) { holder.code = holder.transactionId; }
                """;
        var domain = compile(spp);
        assertTrue(errors(domain).toString(), errors(domain).isEmpty());
        var warnings = domain.unusedParticipantWarnings().stream().filter(w -> w.contains("SPP_TECHNICAL_FIELD_NAME")).toList();
        assertEquals(warnings.toString(), 5, warnings.size());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("Holder.transactionId requires an explicit business meaning")));
    }

    @Test public void aBlankBusinessMeaningIsStillAnError() throws Exception {
        String spp = """
                domain words;
                Contract Holder { business("") String transactionId; }
                atomic calculate relabel(Holder) { holder.transactionId = "x"; }
                """;
        assertTrue(errors(compile(spp)).stream().anyMatch(e -> e.contains("requires an explicit business meaning")));
    }

    @Test public void aFieldNamedClassIsRejectedBecauseOfObjectGetClass() throws Exception {
        String spp = """
                domain words;
                Contract Holder { String class; }
                atomic calculate relabel(Holder) { holder.class = "x"; }
                """;
        assertTrue(errors(compile(spp)).stream().anyMatch(e -> e.contains("cannot be named class")));
    }
}
