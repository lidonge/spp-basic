package com.servpp.service.query;

import com.servpp.service.DelegatingService;
import com.servpp.service.Service;
import com.servpp.service.repository.ObjectPropertyAccess;
import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.runtime.ParticipantFacts;
import com.servpp.service.runtime.ParticipantIdentity;
import com.servpp.service.runtime.ScopeMetadataProvider;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Fills the result participant of a bound query service from its {@link QueryProvider} before the
 * (empty) generated body runs, exactly where repository hydration would fill it.
 */
public final class QueryBindingServiceProxy {
    private QueryBindingServiceProxy() { }

    private static java.util.Set<Class<?>> collectInterfaces(Class<?> type) {
        java.util.Set<Class<?>> interfaces = new java.util.LinkedHashSet<>();
        for (Class<?> current = type; current != null; current = current.getSuperclass()) addInterfaces(current, interfaces);
        return interfaces;
    }

    private static void addInterfaces(Class<?> type, java.util.Set<Class<?>> interfaces) {
        for (Class<?> item : type.getInterfaces()) {
            interfaces.add(item);
            addInterfaces(item, interfaces);
        }
    }

    public static Service decorate(Service delegate, Supplier<ObjectRepository> repository, List<QueryBinding> bindings) {
        var interfaces = collectInterfaces(delegate.getClass());
        interfaces.add(Service.class);
        interfaces.add(DelegatingService.class);
        List<String> names = delegate instanceof ScopeMetadataProvider metadata ? metadata.getServiceParameterNames() : List.of();
        var bound = new ArrayList<Bound>();
        for (var binding : bindings)
            bound.add(new Bound(binding, QueryProviders.require(binding.provider()).bind(binding)));
        var handler = new Handler(delegate, repository, bound, names);
        return (Service) Proxy.newProxyInstance(delegate.getClass().getClassLoader(), interfaces.toArray(Class[]::new), handler);
    }

    private record Bound(QueryBinding binding, QueryExecutor executor) { }

    private record Handler(Service delegate, Supplier<ObjectRepository> repository, List<Bound> bound, List<String> names)
            implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "toString" -> delegate.toString();
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new IllegalStateException("Unsupported Object method " + method.getName());
                };
            }
            if ("getDelegateService".equals(method.getName()) && method.getParameterCount() == 0) return delegate;
            if ("execute".equals(method.getName()) && method.getParameterCount() == 1 && !names.isEmpty()) {
                Object request = lastArgument(args);
                if (request != null) {
                    Object[] business = new Object[names.size()];
                    for (int i = 0; i < business.length; i++) business[i] = ObjectPropertyAccess.read(request, names.get(i));
                    for (var item : bound) apply(item, business);
                }
            } else {
                for (var item : bound) if (item.binding().methodName().equals(method.getName())) apply(item, args);
            }
            try {
                return method.invoke(delegate, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }

        private static Object lastArgument(Object[] args) {
            if (args == null || args.length == 0) return null;
            Object value = args[args.length - 1];
            return value instanceof Object[] nested && nested.length > 0 ? nested[nested.length - 1] : value;
        }

        private void apply(Bound item, Object[] args) {
            var binding = item.binding();
            Object root = args == null || args.length <= binding.argumentIndex() ? null : args[binding.argumentIndex()];
            if (root == null) throw new IllegalStateException("PARTICIPANT_INSTANCE_REQUIRED");
            String member = binding.member();
            Object owner = root, target = root;
            Method writer = null;
            if (!member.isEmpty()) {
                int dot = member.lastIndexOf('.');
                if (dot >= 0) owner = ObjectPropertyAccess.read(root, member.substring(0, dot));
                if (owner == null) throw new IllegalStateException("QUERY_PARTICIPANT_OWNER_REQUIRED");
                String property = member.substring(dot + 1);
                writer = writer(owner.getClass(), property);
                target = ObjectPropertyAccess.read(owner, property);
            }
            Map<String, Object> parameters = new LinkedHashMap<>();
            for (int i = 0; i < names.size() && i < args.length; i++) parameters.put(names.get(i), args[i]);
            boolean collection = writer == null ? target instanceof List<?> : List.class.isAssignableFrom(writer.getParameterTypes()[0]);
            Class<?> rowType = collection ? elementType(binding, writer) : (target != null ? target.getClass() : writer.getParameterTypes()[0]);
            List<?> rows = item.executor().execute(new QueryCall(parameters, rowType, !collection, repository.get()));
            if (collection) {
                @SuppressWarnings("unchecked") List<Object> list = target instanceof List<?> l ? (List<Object>) l : null;
                if (list == null) {
                    list = new ArrayList<>();
                    write(owner, writer, list);
                }
                ParticipantFacts.hydrateCollection(list, rows);
                ParticipantIdentity.confirmFacts(list);
                ParticipantIdentity.confirm(owner, true);
                return;
            }
            if (rows.size() > 1) throw new IllegalStateException("QUERY_SCALAR_AMBIGUOUS: " + binding.methodName());
            Object row = rows.isEmpty() ? null : rows.getFirst();
            if (row != null && target == null) { write(owner, writer, row); target = row; }
            else if (row != null) { ParticipantFacts.hydrate(target, row); ParticipantIdentity.confirmFacts(target); }
            if (target != null) ParticipantIdentity.confirm(target, row != null);
        }

        private Class<?> elementType(QueryBinding binding, Method writer) {
            if (writer != null && writer.getGenericParameterTypes()[0] instanceof ParameterizedType p
                    && p.getActualTypeArguments()[0] instanceof Class<?> element) return element;
            List<Method> methods = new ArrayList<>();
            for (Class<?> type : collectInterfaces(delegate.getClass()))
                methods.addAll(java.util.Arrays.asList(type.getMethods()));
            methods.addAll(java.util.Arrays.asList(delegate.getClass().getMethods()));
            for (Method method : methods) {
                if (!method.getName().equals(binding.methodName()) || method.getParameterCount() <= binding.argumentIndex()) continue;
                if (method.getGenericParameterTypes()[binding.argumentIndex()] instanceof ParameterizedType p
                        && p.getActualTypeArguments()[0] instanceof Class<?> element) return element;
            }
            throw new IllegalStateException("QUERY_COLLECTION_ELEMENT_TYPE_REQUIRED: " + binding.methodName());
        }

        private static Method writer(Class<?> type, String property) {
            String name = "set" + Character.toUpperCase(property.charAt(0)) + property.substring(1);
            for (Method method : type.getMethods())
                if (method.getName().equals(name) && method.getParameterCount() == 1) return method;
            throw new IllegalStateException("QUERY_PARTICIPANT_TARGET_UNWRITABLE: " + property);
        }

        private static void write(Object owner, Method writer, Object value) {
            try { writer.invoke(owner, value); }
            catch (ReflectiveOperationException e) { throw new IllegalStateException("Cannot write query result with " + writer.getName(), e); }
        }
    }
}
