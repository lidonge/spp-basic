package com.servpp.generator.openapi;

import com.servpp.service.runtime.RoleIdentityContext;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.*;

/**
 * Test oracle: the deleted runtime GeneratedRoleIdentityContextBinder (1c28ec77), reduced to its algorithm. It walks
 * the request reflectively and binds by the generated role-participant catalog. The generated
 * {@code $sppAttachRoles} must leave exactly the same RoleIdentityContext behind.
 */
final class LegacyRoleBinder {
    record Plan(String roleType, List<String> performerTypes) { }

    private final List<Plan> plans;

    LegacyRoleBinder(Properties catalog) { plans = multiTakePlans(parse(catalog)); }

    List<Plan> plans() { return plans; }

    /** parseRoleBindingPlans with its fail-fast shape checks. */
    static List<Plan> parse(Properties properties) {
        int count = nonNegative(properties.getProperty("roleParticipant.count", "0"), "roleParticipant.count");
        List<Plan> result = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            String prefix = "roleParticipant." + index + ".";
            String roleType = properties.getProperty(prefix + "roleType");
            String performers = properties.getProperty(prefix + "performerTypes", "");
            if (roleType == null || roleType.isBlank() || performers.isBlank()) continue;
            List<String> types = new ArrayList<>();
            for (String item : performers.split(",", -1)) {
                String type = item.trim();
                if (type.isEmpty()) throw new IllegalStateException("role " + roleType.trim() + " performer type contains blank value");
                if (types.contains(type)) throw new IllegalStateException("role " + roleType.trim() + " performer type declares duplicate value " + type);
                types.add(type);
            }
            int performerCount = nonNegative(properties.getProperty(prefix + "performerCount", String.valueOf(types.size())), prefix + "performerCount");
            String joint = properties.getProperty(prefix + "jointPerformer", String.valueOf(performerCount > 1)).trim();
            if (performerCount != types.size()) throw new IllegalStateException(prefix + "performerCount must match performerTypes size");
            if (!joint.equals(String.valueOf(performerCount > 1))) throw new IllegalStateException(prefix + "jointPerformer mismatch");
            result.add(new Plan(roleType.trim(), List.copyOf(types)));
        }
        return List.copyOf(result);
    }

    private static int nonNegative(String value, String label) {
        int parsed = Integer.parseInt(value.trim());
        if (parsed < 0) throw new IllegalStateException(label + " must be non-negative, but was " + value);
        return parsed;
    }

    static List<Plan> multiTakePlans(List<Plan> all) {
        return all.stream().filter(plan -> all.stream().filter(other -> other.roleType().equals(plan.roleType())).count() > 1).toList();
    }

    void attach(Object request) {
        if (request == null || plans.isEmpty()) return;
        attach(request, request, "", Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private void attach(Object root, Object current, String path, Set<Object> visited) {
        if (current == null || !traversable(current.getClass()) || !visited.add(current)) return;
        for (Method method : current.getClass().getMethods()) {
            if (method.getParameterCount() != 0 || !method.getName().startsWith("get") || method.getName().equals("getClass")
                    || scalar(method.getReturnType())) continue;
            Object value = invoke(method, current);
            if (value == null) continue;
            String property = property(method.getName());
            String rolePath = path.isBlank() ? property : path + capitalize(property);
            if (value instanceof Iterable<?> items) {
                int index = 0;
                for (Object item : items) attachRole(root, rolePath, item, index++, visited);
            } else if (value.getClass().isArray()) {
                for (int index = 0; index < Array.getLength(value); index++) attachRole(root, rolePath, Array.get(value, index), index, visited);
            } else attachRole(root, rolePath, value, null, visited);
        }
    }

    private void attachRole(Object root, String rolePath, Object role, Integer index, Set<Object> visited) {
        if (role == null) return;
        String roleType = role.getClass().getSimpleName();
        List<Plan> rolePlans = plans.stream().filter(plan -> plan.roleType().equals(roleType)).toList();
        if (rolePlans.isEmpty()) { attach(root, role, rolePath, visited); return; }
        List<Plan> bindable = rolePlans.stream().filter(plan -> applies(root, rolePath, roleType, plan))
                .filter(plan -> plan.performerTypes().stream().allMatch(actor -> getter(root.getClass(), rolePath + actor) != null)).toList();
        if (!bindable.isEmpty()) {
            if (bindable.stream().anyMatch(plan -> plan.performerTypes().stream()
                    .allMatch(actor -> invoke(getter(root.getClass(), rolePath + actor), root) != null))) RoleIdentityContext.clear(role);
            if (rolePlans.size() > 1) {
                Set<String> present = new LinkedHashSet<>();
                for (var plan : rolePlans) for (String actor : plan.performerTypes()) {
                    Method getter = getter(root.getClass(), rolePath + actor);
                    Object value = getter == null ? null : invoke(getter, root);
                    if (index != null) value = indexed(value, index);
                    if (value != null) present.add(actor);
                }
                if (!present.isEmpty()) {
                    var matching = bindable.stream().filter(plan -> new LinkedHashSet<>(plan.performerTypes()).equals(present)).toList();
                    if (matching.size() > 1) throw new IllegalStateException("ROLE_PERFORMER_VARIANT_INVALID: " + roleType);
                    Plan selected = matching.isEmpty() ? joint(roleType, bindable, present) : matching.get(0);
                    if (selected == null) throw new IllegalStateException("ROLE_PERFORMER_VARIANT_INVALID: " + roleType);
                    attach(root, rolePath, role, index, selected);
                }
            } else bindable.stream().filter(plan -> attach(root, rolePath, role, index, plan)).findFirst();
        }
        attach(root, role, rolePath, visited);
    }

    private static Plan joint(String roleType, List<Plan> plans, Set<String> present) {
        Set<String> covered = new LinkedHashSet<>();
        for (Plan plan : plans) if (present.containsAll(plan.performerTypes())) covered.addAll(plan.performerTypes());
        return covered.equals(present) ? new Plan(roleType, new ArrayList<>(present)) : null;
    }

    private static boolean applies(Object root, String rolePath, String roleType, Plan plan) {
        if (rolePath.equals(property("get" + roleType)) || !rolePath.endsWith(roleType)) return true;
        return plan.performerTypes().stream().allMatch(actor -> getter(root.getClass(), rolePath + actor) != null);
    }

    private static boolean attach(Object request, String rolePath, Object role, Integer index, Plan plan) {
        List<Object> performers = new ArrayList<>();
        for (String actor : plan.performerTypes()) {
            Method getter = getter(request.getClass(), rolePath + actor);
            if (getter == null) return false;
            Object performer = invoke(getter, request);
            if (index != null) performer = indexed(performer, index);
            if (performer == null) return false;
            performers.add(performer);
        }
        RoleIdentityContext.attachPerformers(role, plan.roleType(), performers.toArray());
        return true;
    }

    private static Object indexed(Object value, int index) {
        if (value == null) return null;
        if (value instanceof List<?> list) return index < list.size() ? list.get(index) : null;
        if (value instanceof Iterable<?> items) { int at = 0; for (Object item : items) if (at++ == index) return item; return null; }
        if (value.getClass().isArray()) return index < Array.getLength(value) ? Array.get(value, index) : null;
        return index == 0 ? value : null;
    }

    private static boolean scalar(Class<?> type) {
        return type.isPrimitive() || CharSequence.class.isAssignableFrom(type) || Number.class.isAssignableFrom(type)
                || type == Boolean.class || type == Character.class || java.time.temporal.Temporal.class.isAssignableFrom(type);
    }

    private static boolean traversable(Class<?> type) {
        if (type.isPrimitive() || type.isEnum() || type.isArray() || CharSequence.class.isAssignableFrom(type)
                || Number.class.isAssignableFrom(type) || type == Boolean.class || type == Character.class
                || Iterable.class.isAssignableFrom(type) || Map.class.isAssignableFrom(type)) return false;
        for (Class<?> face : type.getInterfaces()) if (face.getSimpleName().equals("WireMappedEnum")) return false;
        Package pkg = type.getPackage();
        return !(pkg == null ? "" : pkg.getName()).startsWith("java.");
    }

    private static Method getter(Class<?> type, String property) {
        try { return type.getMethod("get" + capitalize(property)); } catch (NoSuchMethodException e) { return null; }
    }

    private static Object invoke(Method method, Object target) {
        try { return method.invoke(target); } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    private static String property(String getter) { String s = getter.substring(3); return Character.toLowerCase(s.charAt(0)) + s.substring(1); }

    private static String capitalize(String value) { return value.isEmpty() ? "" : Character.toUpperCase(value.charAt(0)) + value.substring(1); }
}
