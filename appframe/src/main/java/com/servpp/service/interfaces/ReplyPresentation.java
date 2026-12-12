package com.servpp.service.interfaces;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry of the generated reply renderers, keyed by deployment service name. The generated application class (or a
 * test host) registers the typed presenters emitted by the compiler; this class holds no catalog and reads no resource.
 */
public final class ReplyPresentation {
    private record Entry(ReplyPresenter presenter, List<InterfaceCatalog.Output> outputs) { }
    private static final Map<String, Entry> ENTRIES = new ConcurrentHashMap<>();

    private ReplyPresentation() { }

    public static void register(String service, ReplyPresenter presenter, List<InterfaceCatalog.Output> outputs) {
        ENTRIES.put(service, new Entry(presenter, List.copyOf(outputs)));
    }

    /** Renders the facts with the registered presenter of the service; the facts themselves when it has none. */
    public static ObjectNode apply(Class<?> requestType, String service, String requestedLocale, ObjectNode facts) {
        Entry entry = ENTRIES.get(service);
        return entry == null || entry.presenter() == null ? facts : entry.presenter().apply(facts, requestedLocale);
    }

    /** The declared response projection of a service, empty when it has none. */
    public static List<InterfaceCatalog.Output> outputs(Class<?> requestType, String service) {
        Entry entry = ENTRIES.get(service);
        return entry == null ? List.of() : entry.outputs();
    }

    public static ObjectNode shape(ObjectNode facts, List<InterfaceCatalog.Output> outputs) {
        return ReplyRendering.shape(facts, outputs);
    }
}
