package com.servpp.lang.general;

import com.servpp.lang.models.ScenarioLoopRules;
import com.servpp.lang.models.SppEnum;
import com.servpp.lang.models.SppEnumItem;
import com.servpp.lang.antlr.SppParser;

/**
 * @author lidong@date 2023-11-28@version 1.0
 */
public interface IEnumHandler extends ICompilationUnitHandler{
    @Override
    default void enterEnumeration(SppParser.EnumerationContext ctx){
        String name = ctx.getChild(1).getText();
        if(getSppDomain().getSppClass(name)!= null){
            logSppError(ctx, "Duplicate enum " + name);
        }
        var enumeration = new SppEnum(name);
        if (ctx.enumValueFields() != null) {
            for (var field : ctx.enumValueFields().enumValueField()) {
                String type = field.primitiveType().getText();
                String fieldName = field.Identifier() != null ? field.Identifier().getText() : field.nameKeyword().getText();
                if (!java.util.Set.of("int", "long", "decimal", "boolean", "String").contains(type))
                    getSppDomain().addAppParseError("Enum " + name + " value " + fieldName + " must be int, long, decimal, boolean or String (line "
                            + ctx.getStart().getLine() + ").");
                if (enumeration.valueField(fieldName) != null)
                    getSppDomain().addAppParseError("Enum " + name + " declares value " + fieldName + " twice (line " + ctx.getStart().getLine() + ").");
                enumeration.getValueFields().add(new SppEnum.ValueField(type, fieldName));
            }
        }
        getSppDomain().addClass(enumeration);
    }

    @Override
    default void exitEnumeration(SppParser.EnumerationContext ctx){

    }

    @Override
    default void enterEnumBody(SppParser.EnumBodyContext ctx){
    }

    @Override
    default void exitEnumBody(SppParser.EnumBodyContext ctx){

    }

    @Override
    default void enterEnumBodyIdentifier(SppParser.EnumBodyIdentifierContext ctx){
        SppEnum sppEnum = (SppEnum) getSppDomain().getCurrentClass();
        SppEnumItem item = new SppEnumItem();
        item.setName(ctx.Identifier().getText());
        var aliases = ctx.StringLiteral().stream().map(token -> {
            String literal = token.getText();
            return literal.substring(1, literal.length() - 1);
        }).toList();
        item.setAliases(aliases);
        // Failure handlers recognize this request refusal by its wire code.
        String reserved = ScenarioLoopRules.BOUND_EXCEEDED;
        if (reserved.equals(item.getName()) || item.acceptsWireValue(reserved))
            getSppDomain().addAppParseError("Enum " + sppEnum.getName() + "." + item.getName()
                    + " uses reserved error code " + reserved + " (line " + ctx.getStart().getLine() + ").");
        var seen = new java.util.HashSet<String>();
        for (String value : item.getWireValues()) {
            if (!seen.add(value) || sppEnum.getWireItem(value) != null) {
                getSppDomain().addAppParseError("Enum " + sppEnum.getName() + " repeats wire value "
                        + value + " (line " + ctx.getStart().getLine() + ").");
            }
        }
        if (ctx.enumFallback() != null) {
            var fallback = ctx.enumFallback().NullLiteral() != null
                    ? SppEnumItem.Fallback.NULL : SppEnumItem.Fallback.OTHER;
            if (sppEnum.getFallbackItem(fallback) != null) {
                getSppDomain().addAppParseError("Enum " + sppEnum.getName() + " can declare only one "
                        + ctx.enumFallback().getText() + " member (line " + ctx.getStart().getLine() + ").");
            } else {
                item.setFallback(fallback);
            }
        }
        var fields = sppEnum.getValueFields();
        var supplied = ctx.enumValues() == null ? java.util.List.<SppParser.EnumValueContext>of() : ctx.enumValues().enumValue();
        if (supplied.size() != fields.size()) {
            getSppDomain().addAppParseError("Enum " + sppEnum.getName() + " member " + item.getName() + " gives " + supplied.size()
                    + " value(s), the enum declares " + fields.size() + " (line " + ctx.getStart().getLine() + ").");
        } else {
            var texts = new java.util.ArrayList<String>();
            for (int i = 0; i < fields.size(); i++) {
                var value = supplied.get(i);
                var literal = value.literal();
                String type = fields.get(i).type();
                boolean fits = switch (type) {
                    case "int", "long" -> literal.IntegerLiteral() != null;
                    case "decimal" -> literal.IntegerLiteral() != null || literal.FloatingPointLiteral() != null;
                    case "boolean" -> literal.BooleanLiteral() != null && value.constantSign == null;
                    case "String" -> literal.StringLiteral() != null && value.constantSign == null;
                    default -> false;
                };
                if (!fits) getSppDomain().addAppParseError("Enum " + sppEnum.getName() + " member " + item.getName() + ": " + value.getText()
                        + " is not a " + type + " (line " + ctx.getStart().getLine() + ").");
                texts.add((value.constantSign != null && value.constantSign.getText().equals("-") ? "-" : "") + literal.getText());
            }
            item.setValues(texts);
        }
        sppEnum.getItems().add(item);
    }

    @Override
    default void exitEnumBodyIdentifier(SppParser.EnumBodyIdentifierContext ctx){

    }

    @Override default void enterEnumValueFields(SppParser.EnumValueFieldsContext ctx) { }
    @Override default void exitEnumValueFields(SppParser.EnumValueFieldsContext ctx) { }
    @Override default void enterEnumValueField(SppParser.EnumValueFieldContext ctx) { }
    @Override default void exitEnumValueField(SppParser.EnumValueFieldContext ctx) { }
    @Override default void enterEnumValues(SppParser.EnumValuesContext ctx) { }
    @Override default void exitEnumValues(SppParser.EnumValuesContext ctx) { }
    @Override default void enterEnumValue(SppParser.EnumValueContext ctx) { }
    @Override default void exitEnumValue(SppParser.EnumValueContext ctx) { }

    @Override
    default void enterEnumFallback(SppParser.EnumFallbackContext ctx) {
    }

    @Override
    default void exitEnumFallback(SppParser.EnumFallbackContext ctx) {
    }
}
