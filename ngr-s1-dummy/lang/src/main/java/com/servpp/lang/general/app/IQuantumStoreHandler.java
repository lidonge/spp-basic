package com.servpp.lang.general.app;

import com.servpp.lang.antlr.AppParser;
import com.servpp.lang.models.app.AppQuantumStore;

public interface IQuantumStoreHandler extends IApplicationHandler {
    @Override
    default void enterQuantumStore(AppParser.QuantumStoreContext ctx) {
        AppQuantumStore store = new AppQuantumStore(ctx.Identifier().getText());
        getCurrentRuleBlock().addQuantumStore(store);
        getCurrentRuleBlock().setCurrentAnnotatable(store);
    }

    @Override
    default void exitQuantumStore(AppParser.QuantumStoreContext ctx) {
    }

    @Override
    default void enterQuantumStoreItem(AppParser.QuantumStoreItemContext ctx) {
        AppQuantumStore store = getLastElement(getCurrentRuleBlock().getAppQuantumStores());
        store.addAttributeId(ctx.qualifiedName().getText());
        if (ctx.quantumAccountKey() != null) {
            String attribute = ctx.qualifiedName().getText();
            String key = ctx.quantumAccountKey().qualifiedName().getText();
            int dot = attribute.indexOf('.');
            String owner = dot < 0 ? "" : attribute.substring(0, dot + 1);
            if (!key.startsWith(owner) || key.substring(owner.length()).contains(".") || key.length() == owner.length()) {
                logSppError(ctx, "APP quantumStore account key must be a field of the attribute's own type: "
                        + attribute + " account " + key);
            } else if (store.getAccountKeys().putIfAbsent(attribute, key) != null) {
                logSppError(ctx, "Duplicate APP quantumStore account key for " + attribute);
            }
        }
    }

    @Override
    default void exitQuantumStoreItem(AppParser.QuantumStoreItemContext ctx) {
    }

    @Override
    default void enterQuantumAccountKey(AppParser.QuantumAccountKeyContext ctx) {
    }

    @Override
    default void exitQuantumAccountKey(AppParser.QuantumAccountKeyContext ctx) {
    }
}
