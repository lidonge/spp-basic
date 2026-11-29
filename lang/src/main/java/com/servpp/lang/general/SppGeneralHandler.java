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
