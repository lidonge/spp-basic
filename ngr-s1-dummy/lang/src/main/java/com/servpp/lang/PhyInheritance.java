package com.servpp.lang;

import com.servpp.lang.antlr.AppParser;
import com.servpp.lang.models.SppProject;
import java.util.*;
import java.util.function.Consumer;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;

/**
 * PHY environment inheritance. A {@code shared environment} holds PHY items once; an {@code environment ... inherits a, b}
 * receives them. One rule serves every kind of item (backends, adapters, quantum stores, repositories, remote endpoints,
 * technical services, global config, domain routes, constants, ...):
 * <ul>
 * <li>an item is identified by its kind and name ({@code backend database}, {@code config table}); the items of the
 *     block kinds (backend, repository, remote, quantumStore) are identified inside the block too
 *     ({@code backend database / config datasourceUrl}, {@code quantumStore ledger / quantum "x"});</li>
 * <li>the effective items are the parents' items in parent order; the same key declared by the environment itself replaces
 *     the inherited item in place; a block the environment names again is merged by those inner keys; other own items follow
 *     in source order;</li>
 * <li>the same key declared by two parents is an error naming both, unless the environment declares that key itself.</li>
 * </ul>
 */
public final class PhyInheritance {
    private PhyInheritance() { }

    public record Shared(String name, String file, int line, AppParser.PhySharedEnvironmentContext context) {
        String where() { return "shared environment " + name + " (" + file + ":" + line + ")"; }
    }

    /** One effective PHY item: a leaf, or a block whose inner items are the {@code subs} (keyed, in application order). */
    public static final class Unit {
        private final String key;
        private AppParser.PhyItemContext item;
        private final String origin;
        private final LinkedHashMap<String, Sub> subs;
        private boolean repeat; // a second declaration of the same key in one environment: applied as written
        private Unit(String key, AppParser.PhyItemContext item, String origin, LinkedHashMap<String, Sub> subs) {
            this.key = key; this.item = item; this.origin = origin; this.subs = subs;
        }
        public AppParser.PhyItemContext item() { return item; }
        /** Inner items of a block, or null for a leaf. */
        public Collection<ParserRuleContext> subs() {
            if (subs == null) return null;
            var contexts = new ArrayList<ParserRuleContext>();
            for (var sub : subs.values()) contexts.add(sub.context());
            return contexts;
        }
        /** The children of a block that are not inner items (the name), applied before the inner items. */
        public List<ParserRuleContext> header() {
            var header = new ArrayList<ParserRuleContext>();
            var block = (ParserRuleContext) item.getChild(0);
            for (int i = 0; i < block.getChildCount(); i++)
                if (block.getChild(i) instanceof ParserRuleContext child && !isInner(child)) header.add(child);
            return header;
        }
        public ParserRuleContext block() { return (ParserRuleContext) item.getChild(0); }
    }

    private record Sub(String origin, ParserRuleContext context) { }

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
    public static List<Unit> effectiveItems(SppProject project, AppParser.PhyEnvironmentContext environment,
                                            Consumer<String> error) {
        return resolve(project, "environment " + environment.Identifier().getText(), environment.phyInherits(),
                environment.phyItem(), error, new ArrayList<>());
    }

    private static List<Unit> resolve(SppProject project, String label, AppParser.PhyInheritsContext inherits,
                                      List<AppParser.PhyItemContext> own, Consumer<String> error, List<String> path) {
        // own declarations: first of a key is merged/replaced into the inherited one, later ones are kept as written
        var ownUnits = new LinkedHashMap<String, Unit>();
        var ownRepeats = new ArrayList<Unit>();
        for (var item : own) {
            String key = key(item);
            if (item.phyEnvironment() != null || item.phySharedEnvironment() != null)
                error.accept("PHY environments do not nest: " + key + " in " + label);
            var unit = unit(key, item, label);
            if (ownUnits.putIfAbsent(key, unit) != null) { unit.repeat = true; ownRepeats.add(unit); }
        }
        var merged = new LinkedHashMap<String, Unit>();
        var repeated = new ArrayList<Unit>();
        var conflicts = new LinkedHashMap<String, String>();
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
                for (var incoming : resolve(project, parent.where(), parent.context().phyInherits(),
                        parent.context().phyItem(), error, chain)) {
                    if (incoming.repeat) { repeated.add(incoming); continue; }
                    var existing = merged.get(incoming.key);
                    if (existing == null) { merged.put(incoming.key, copy(incoming)); continue; }
                    if (existing.item == incoming.item && existing.subs == null) continue; // reached by two paths
                    if (existing.subs == null || incoming.subs == null) {
                        if (existing.item != incoming.item && !ownUnits.containsKey(incoming.key))
                            conflicts.put(incoming.key, existing.origin + " and " + incoming.origin);
                        continue;
                    }
                    if (!hasAdapter(existing.item) && hasAdapter(incoming.item)) existing.item = incoming.item; // the header carries the adapter
                    for (var sub : incoming.subs.entrySet()) {
                        var present = existing.subs.get(sub.getKey());
                        if (present == null) existing.subs.put(sub.getKey(), sub.getValue());
                        else if (present.context() != sub.getValue().context() && !declaresSub(ownUnits.get(incoming.key), sub.getKey()))
                            conflicts.put(incoming.key + " / " + sub.getKey(), present.origin() + " and " + sub.getValue().origin());
                    }
                }
            }
        }
        conflicts.forEach((key, both) -> error.accept("Conflicting inherited PHY item " + key + " in " + label + ": defined by "
                + both + "; declare " + key + " in " + label + " to choose"));
        // own items replace (leaf) or merge into (block) the inherited item of the same key, in place
        var result = new LinkedHashMap<String, Unit>(merged);
        var extra = new ArrayList<Unit>();
        for (var entry : ownUnits.entrySet()) {
            var inheritedUnit = merged.get(entry.getKey());
            var unit = entry.getValue();
            if (inheritedUnit == null) { extra.add(unit); continue; }
            if (inheritedUnit.subs == null || unit.subs == null) { result.put(entry.getKey(), unit); continue; }
            var combined = new LinkedHashMap<>(inheritedUnit.subs);
            combined.putAll(unit.subs); // an existing key keeps its position, a new key follows
            result.put(entry.getKey(), new Unit(inheritedUnit.key, hasAdapter(inheritedUnit.item) ? inheritedUnit.item : unit.item,
                    inheritedUnit.origin, combined));
        }
        var all = new ArrayList<>(result.values());
        all.addAll(extra);
        all.addAll(repeated);
        all.addAll(ownRepeats);
        return all;
    }

    /** Backends carry their adapter in an inner item; the other blocks name it directly. */
    private static boolean hasAdapter(AppParser.PhyItemContext item) {
        if (item.phyRemoteAdapter() != null) return item.phyRemoteAdapter().phyRemoteAdapterName() != null;
        if (item.phyRepositoryAdapter() != null) return item.phyRepositoryAdapter().phyRepositoryAdapterName() != null;
        if (item.phyQuantumStoreAdapter() != null) return item.phyQuantumStoreAdapter().phyQuantumStoreAdapterName() != null;
        return true;
    }

    private static boolean declaresSub(Unit own, String subKey) {
        return own != null && own.subs != null && own.subs.containsKey(subKey);
    }

    private static Unit copy(Unit unit) {
        return new Unit(unit.key, unit.item, unit.origin, unit.subs == null ? null : new LinkedHashMap<>(unit.subs));
    }

    private static Unit unit(String key, AppParser.PhyItemContext item, String origin) {
        var block = blockOf(item);
        if (block == null) return new Unit(key, item, origin, null);
        var subs = new LinkedHashMap<String, Sub>();
        for (int i = 0; i < block.getChildCount(); i++) {
            if (!(block.getChild(i) instanceof ParserRuleContext child) || !isInner(child)) continue;
            // a repeated inner key inside one declaration is kept as written, last one first-wins for merging purposes
            String subKey = subKey(child);
            while (subs.containsKey(subKey)) subKey += "'";
            subs.put(subKey, new Sub(origin, child));
        }
        return new Unit(key, item, origin, subs);
    }

    private static ParserRuleContext blockOf(AppParser.PhyItemContext item) {
        if (item.phyBackend() != null) return item.phyBackend();
        if (item.phyRemoteAdapter() != null) return item.phyRemoteAdapter();
        if (item.phyRepositoryAdapter() != null) return item.phyRepositoryAdapter();
        if (item.phyQuantumStoreAdapter() != null) return item.phyQuantumStoreAdapter();
        return null; // technical services are read whole by their handler: a leaf
    }

    private static boolean isInner(ParseTree child) {
        return child instanceof AppParser.PhyBackendItemContext || child instanceof AppParser.PhyRemoteAdapterNameContext
                || child instanceof AppParser.PhyRemoteConfigContext || child instanceof AppParser.PhyRepositoryAdapterNameContext
                || child instanceof AppParser.PhyRepositoryConfigContext || child instanceof AppParser.PhyQuantumStoreAdapterNameContext
                || child instanceof AppParser.PhyQuantumStoreItemContext;
    }

    /** Key of an inner item of a block: the same key in a child replaces, in two parents conflicts. */
    private static String subKey(ParserRuleContext inner) {
        if (inner instanceof AppParser.PhyBackendItemContext backend) {
            if (backend.phyBackendAdapter() != null) return "adapter";
            if (backend.phyBackendQuantumStore() != null) return "quantumStore";
            if (backend.phyConfig() != null) return "config " + backend.phyConfig().phyConfigName().getText();
            var binding = backend.phyBinding();
            String kind = binding.phyBindingKind().getText();
            boolean several = kind.equals("quantum") || kind.equals("repository");
            return "bind " + kind + (several && binding.Identifier() != null ? " " + binding.Identifier().getText() : "");
        }
        if (inner instanceof AppParser.PhyRemoteAdapterNameContext || inner instanceof AppParser.PhyRepositoryAdapterNameContext
                || inner instanceof AppParser.PhyQuantumStoreAdapterNameContext) return "adapter";
        if (inner instanceof AppParser.PhyRemoteConfigContext config) return "config " + config.phyConfigName().getText();
        if (inner instanceof AppParser.PhyRepositoryConfigContext config) return "config " + config.phyConfigName().getText();
        if (inner instanceof AppParser.PhyQuantumStoreItemContext store) {
            if (store.phyQuantumStoreConfig() != null) return "config " + store.phyQuantumStoreConfig().phyConfigName().getText();
            return "quantum " + store.phyQuantumDefinition().StringLiteral().getText();
        }
        return inner.getText();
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
