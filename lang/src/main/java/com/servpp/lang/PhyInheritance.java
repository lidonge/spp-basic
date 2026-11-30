package com.servpp.lang;

import com.servpp.lang.antlr.AppParser;
import com.servpp.lang.models.SppProject;
import java.util.*;
import java.util.function.Consumer;

/**
 * PHY environment inheritance. A {@code shared environment} holds PHY items once; an {@code environment ... inherits a, b}
 * receives them. One rule serves every kind of item (backends, adapters, quantum stores, repositories, remote endpoints,
 * technical services, global config, domain routes, constants, ...):
 * <ul>
 * <li>an item is identified by its kind and name ({@code backend database}, {@code config table});</li>
 * <li>the effective items are the parents' items in parent order; an own item with the same key replaces the inherited one
 *     in place; other own items follow in source order;</li>
 * <li>two parents defining the same key is an error naming both, unless the environment declares that key itself.</li>
 * </ul>
 */
public final class PhyInheritance {
    private PhyInheritance() { }

    public record Shared(String name, String file, int line, AppParser.PhySharedEnvironmentContext context) {
        String where() { return "shared environment " + name + " (" + file + ":" + line + ")"; }
    }

    private record Item(String origin, AppParser.PhyItemContext context) { }

    /** Registers the shared environments of a parsed PHY file; the first declaration of a name wins. */
    public static void register(SppProject project, String file, AppParser.ProgramContext tree) {
        for (var block : tree.ruleBlock()) {
            if (block.annotatableRule() == null || block.annotatableRule().phy() == null) continue;
            for (var item : block.annotatableRule().phy().phyItem()) {
                var shared = item.phySharedEnvironment();
                if (shared == null) continue;
                String name = shared.Identifier(1).getText();
                project.getSharedPhyEnvironments().putIfAbsent(name,
                        new Shared(name, file, shared.getStart().getLine(), shared));
            }
        }
    }

    /** Reports a shared environment that is not the registered declaration of its name. */
    public static void checkDeclaration(SppProject project, String file, AppParser.PhySharedEnvironmentContext shared,
                                        Consumer<String> error) {
        String name = shared.Identifier(1).getText();
        var registered = project.getSharedPhyEnvironments().get(name);
        if (registered != null && !(registered.file().equals(file) && registered.line() == shared.getStart().getLine()))
            error.accept("Duplicate shared environment " + name + ": declared at " + registered.file() + ":" + registered.line()
                    + " and " + file + ":" + shared.getStart().getLine());
    }

    /** The PHY items an inheriting environment is made of, in the order they are applied. */
    public static List<AppParser.PhyItemContext> effectiveItems(SppProject project, AppParser.PhyEnvironmentContext environment,
                                                                Consumer<String> error) {
        String label = "environment " + environment.Identifier().getText();
        var items = resolve(project, label, environment.phyInherits(), environment.phyItem(), error, new ArrayList<>());
        return items.stream().map(Item::context).toList();
    }

    private static List<Item> resolve(SppProject project, String label, AppParser.PhyInheritsContext inherits,
                                      List<AppParser.PhyItemContext> own, Consumer<String> error, List<String> path) {
        var merged = new LinkedHashMap<String, Item>();
        var conflicts = new LinkedHashMap<String, String>();
        Set<String> ownKeys = new HashSet<>();
        for (var item : own) ownKeys.add(key(item));
        if (inherits != null) {
            for (var parentToken : inherits.parents) {
                String parentName = parentToken.getText();
                var parent = project.getSharedPhyEnvironments().get(parentName);
                if (parent == null) { error.accept(label + " inherits unknown shared environment " + parentName); continue; }
                if (path.contains(parentName)) {
                    error.accept("Shared environment inheritance cycle: " + String.join(" -> ", path) + " -> " + parentName);
                    continue;
                }
                var chain = new ArrayList<>(path); chain.add(parentName);
                for (var item : resolve(project, parent.where(), parent.context().phyInherits(),
                        parent.context().phyItem(), error, chain)) {
                    String key = key(item.context());
                    var existing = merged.get(key);
                    if (existing == null) { merged.put(key, item); continue; }
                    if (existing.context() == item.context()) continue; // the same item reached by two paths
                    if (!ownKeys.contains(key)) conflicts.put(key, existing.origin() + " and " + item.origin());
                }
            }
        }
        conflicts.forEach((key, both) -> error.accept("Conflicting inherited PHY item " + key + " in " + label + ": defined by "
                + both + "; declare " + key + " in " + label + " to choose"));
        var result = new LinkedHashMap<String, Item>(merged);
        var replaced = new HashSet<String>();
        var extra = new ArrayList<Item>();
        for (var item : own) {
            String key = key(item);
            if (item.phyEnvironment() != null || item.phySharedEnvironment() != null)
                error.accept("PHY environments do not nest: " + key + " in " + label);
            var entry = new Item(label, item);
            if (merged.containsKey(key) && replaced.add(key)) result.put(key, entry); else extra.add(entry);
        }
        var all = new ArrayList<>(result.values());
        all.addAll(extra);
        return all;
    }

    /** Kind and name of a PHY item: the identity under which a child overrides a parent. */
    static String key(AppParser.PhyItemContext item) {
        if (item.phyBackend() != null) return "backend " + unquote(item.phyBackend().phyBackendName().getText());
        if (item.phyTechnicalService() != null) return "technical service " + item.phyTechnicalService().Identifier(2).getText();
        if (item.phyRemoteAdapter() != null) return "remote " + item.phyRemoteAdapter().Identifier().getText();
        if (item.phyRepositoryAdapter() != null) return "repository " + item.phyRepositoryAdapter().Identifier().getText();
        if (item.phyQuantumStoreAdapter() != null) return "quantumStore " + item.phyQuantumStoreAdapter().Identifier().getText();
        if (item.phyGlobalConfig() != null) return "config " + item.phyGlobalConfig().phyConfigName().getText();
        if (item.blankPolicy() != null) return "blank " + (item.blankPolicy().qualifiedName() == null ? "" : item.blankPolicy().qualifiedName().getText());
        if (item.phyNumericBinding() != null) return "numeric " + item.phyNumericBinding().numericTypeName(0).getText();
        if (item.phyTranslations() != null) return "constants " + item.phyTranslations().StringLiteral().getText();
        if (item.phyNumericRules() != null) return "numeric rules";
        if (item.phyI18nResources() != null) return "i18n resources";
        if (item.phyEnvironment() != null) return "environment " + item.phyEnvironment().Identifier().getText();
        if (item.phySharedEnvironment() != null) return "shared environment " + item.phySharedEnvironment().Identifier(1).getText();
        if (item.phyDomainRoute() != null) return "domainRoute " + item.phyDomainRoute().Identifier().getText();
        return item.getText();
    }

    private static String unquote(String text) {
        return text.length() > 1 && text.startsWith("\"") && text.endsWith("\"") ? text.substring(1, text.length() - 1) : text;
    }
}
