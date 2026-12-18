package com.servpp.lang.general;

import com.servpp.lang.models.SppProject;
import com.servpp.lang.antlr.SppParser;

/**
 * @author lidong@date 2023-10-31@version 1.0
 */
public class SppGeneralHandler extends CompilationUnitHandler {
    private SppProject sppProject;

    public SppGeneralHandler(
//            File genRoot,String basePackage,
            SppProject sppProject) {
        this.sppProject = sppProject;
    }


    private org.antlr.v4.runtime.CommonTokenStream sourceTokens;

    public void setSourceTokens(org.antlr.v4.runtime.CommonTokenStream tokens) { sourceTokens = tokens; }

    /** Only the adjacent documentation block belongs to a declaration. Ignore ordinary comments and tags. */
    @Override public String documentation(org.antlr.v4.runtime.Token token) {
        String description = documentationLines(sourceTokens, token).stream()
                .takeWhile(line -> !line.startsWith("@"))
                .collect(java.util.stream.Collectors.joining("\n")).strip();
        return description.isEmpty() ? null : description;
    }

    /** Retains documentation tags for analysis tools, with the same attachment rule as API descriptions. */
    public static java.util.List<String> documentationLines(org.antlr.v4.runtime.CommonTokenStream sourceTokens,
                                                            org.antlr.v4.runtime.Token token) {
        if (sourceTokens == null || token.getTokenIndex() <= 0 || token.getTokenSource() != sourceTokens.getTokenSource())
            return java.util.List.of();
        for (int index = token.getTokenIndex() - 1; index >= 0; index--) {
            var previous = sourceTokens.get(index);
            if (previous.getChannel() == org.antlr.v4.runtime.Token.DEFAULT_CHANNEL) break;
            String text = previous.getText();
            if (text.isBlank()) continue;
            if (!text.startsWith("/**") || text.length() < 5) break;
            return text.substring(3, text.length() - 2).lines()
                    .map(line -> line.strip().replaceFirst("^\\*\\s*", ""))
                    .toList();
        }
        return java.util.List.of();
    }

    private boolean enumsDeclared;

    /** The enums of this source were already declared by {@code SppCompiler.declareParticipantTypes}. */
    public void setEnumsDeclared(boolean enumsDeclared) { this.enumsDeclared = enumsDeclared; }

    @Override
    public void enterEnumeration(SppParser.EnumerationContext ctx) {
        if (!enumsDeclared) super.enterEnumeration(ctx);
    }

    @Override
    public void enterEnumBodyIdentifier(SppParser.EnumBodyIdentifierContext ctx) {
        if (!enumsDeclared) super.enterEnumBodyIdentifier(ctx);
    }

    @Override
    public void enterDomainname(SppParser.DomainnameContext ctx) {
        String domainName = ctx.getText();

        setSppDomain(sppProject.addDomain(domainName));
        push(domainName);
    }


}
