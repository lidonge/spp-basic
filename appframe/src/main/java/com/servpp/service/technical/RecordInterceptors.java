package com.servpp.service.technical;

import com.servpp.service.repository.ObjectPropertyAccess;
import com.servpp.service.runtime.PhysicalRuntimeCatalog;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Record-level interception: value producers run before an insert and fill an empty field. */
public final class RecordInterceptors {
    /** Generated from APP {@code intercept} and from the {@code auto ... serial/context} sugar alike. */
    public record Binding(String service, String implementation, Map<String, String> configuration) {
        public Binding { configuration = Map.copyOf(configuration); }
    }
    private static final Map<Binding, TechnicalService> INSTANCES = new ConcurrentHashMap<>();
    private RecordInterceptors() { }

    /**
     * Fills {@code fieldPath} of {@code target} (or of each element when it is a collection) when it is empty. The
     * generated code passes the bound implementation as a constructor reference ({@code factory}, NGR: no class
     * loading by name); one configured instance is shared per binding. {@code repository} identifies the resource
     * whose business transaction a value producer may join (see {@link FieldValueContext#connection()}).
     */
    public static void insert(Object target, String entityName, String fieldPath, Binding binding,
                              java.util.function.Supplier<? extends TechnicalService> factory,
                              java.util.function.Supplier<com.servpp.service.repository.ObjectRepository> repository) {
        if (target instanceof Iterable<?> values) { for (Object item : values) insert(item, entityName, fieldPath, binding, factory, repository); return; }
        if (target == null) throw new IllegalStateException("RECORD_INTERCEPTION_TARGET_REQUIRED");
        String[] parts = fieldPath.split("\\.");
        Object owner = target;
        for (int i = 0; i < parts.length - 1; i++) owner = ObjectPropertyAccess.read(owner, parts[i]);
        if (owner == null) throw new IllegalStateException("RECORD_INTERCEPTION_OWNER_REQUIRED: " + fieldPath);
        String property = parts[parts.length - 1];
        Object current = ObjectPropertyAccess.read(owner, property);
        if (!empty(current)) return;
        if (!com.servpp.service.ngr.ModelFacts.hasProperty(owner, property))
            throw new IllegalStateException("RECORD_INTERCEPTION_SETTER_MISSING: " + property);
        Class<?> type = ((com.servpp.service.ngr.SppModel) owner).sppType(property);
        var resolved = resolve(binding.configuration());
        var service = instance(binding, FieldValueInterceptor.class, factory);
        Object produced = ((FieldValueInterceptor) service).produce(
                new FieldValueContext(entityName, property, type, owner, resolved, repository));
        com.servpp.service.ngr.ModelFacts.writeDeclared(owner, property, convert(produced, type, binding.service(), property));
    }

    /**
     * One shared instance per binding, configured once; the contract type is verified. The class is the one APP/PHY
     * configuration names (a serial engine bound by {@code engine.class}): loaded once, when the binding is first used,
     * and only called through {@code contract}.
     */
    public static TechnicalService instance(Binding binding, Class<? extends TechnicalService> contract) {
        return instance(binding, contract, () -> load(binding));
    }

    /** As above, with the implementation constructed by generated code. */
    public static TechnicalService instance(Binding binding, Class<? extends TechnicalService> contract,
                                            java.util.function.Supplier<? extends TechnicalService> factory) {
        TechnicalService service = INSTANCES.get(binding);
        if (service == null) {
            // Not computeIfAbsent: a service may configure nested services (an engine) while it is being created.
            synchronized (INSTANCES) {
                service = INSTANCES.get(binding);
                if (service == null) {
                    service = factory.get();
                    service.configure(resolve(binding.configuration()));
                    INSTANCES.put(binding, service);
                }
            }
        }
        if (!contract.isInstance(service))
            throw new IllegalArgumentException("TECHNICAL_SERVICE_CONTRACT_REQUIRED: " + binding.service() + " must implement " + contract.getSimpleName());
        return service;
    }
    /** Drops cached instances; for tests that reconfigure a binding. */
    public static void reset() { INSTANCES.clear(); }

    private static TechnicalService load(Binding binding) {
        try {
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            Class<?> type = Class.forName(binding.implementation(), true, loader == null ? RecordInterceptors.class.getClassLoader() : loader);
            if (!TechnicalService.class.isAssignableFrom(type)) throw new IllegalArgumentException("TECHNICAL_SERVICE_INTERFACE_REQUIRED: " + binding.service());
            return (TechnicalService) type.getConstructor().newInstance();
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("TECHNICAL_SERVICE_INITIALIZATION_FAILED: " + binding.service(), failure);
        }
    }
    /** A field is empty when it is null, blank text, or a zero number (the unset state of a primitive). */
    private static boolean empty(Object value) {
        if (value == null) return true;
        if (value instanceof Number number) return number.doubleValue() == 0;
        return value.toString().isBlank();
    }
    private static Map<String, String> resolve(Map<String, String> configuration) {
        var resolved = new LinkedHashMap<String, String>();
        configuration.forEach((name, value) -> resolved.put(name, PhysicalRuntimeCatalog.resolveConfigValue(value)));
        return Map.copyOf(resolved);
    }
    static Object convert(Object value, Class<?> type, String service, String field) {
        if (value == null) throw new IllegalStateException("FIELD_VALUE_REQUIRED: " + service + " -> " + field);
        if (type.isInstance(value)) return value;
        String text = value.toString();
        try {
            if (type == String.class) return text;
            if (type == long.class || type == Long.class) return value instanceof Number n ? n.longValue() : Long.parseLong(text);
            if (type == int.class || type == Integer.class) {
                long number = value instanceof Number n ? n.longValue() : Long.parseLong(text);
                return Math.toIntExact(number);
            }
            if (type == BigInteger.class) return new BigInteger(text);
            if (type == BigDecimal.class) return new BigDecimal(text);
        } catch (NumberFormatException | ArithmeticException failure) {
            throw new IllegalStateException("FIELD_VALUE_TYPE_MISMATCH: " + service + " -> " + field, failure);
        }
        throw new IllegalStateException("FIELD_VALUE_TYPE_MISMATCH: " + service + " -> " + field);
    }
}
