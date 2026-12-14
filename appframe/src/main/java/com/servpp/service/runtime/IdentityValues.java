package com.servpp.service.runtime;

import com.servpp.service.ngr.SppModel;
import com.servpp.service.repository.CurrentObjectContext;
import com.servpp.service.repository.RepositoryHydratingServiceProxy.RoleIdentity;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** Value operations used by generated key extractors. The generated caller supplies each field and column. */
public final class IdentityValues {
    private IdentityValues() { }

    public static Object argument(Object[] arguments, String type) {
        for (var argument : arguments)
            if (argument != null && type.equals(argument.getClass().getSimpleName())) return argument;
        return null;
    }

    public static Object[] performers(Object role, String type, Object[] arguments) {
        if (role == null) return Arrays.stream(arguments).filter(Objects::nonNull).toArray();
        return RoleIdentityContext.performers(role, type)
                .or(() -> CurrentObjectContext.findAll(type).stream()
                        .filter(other -> other != role && Objects.equals(other, role))
                        .flatMap(other -> RoleIdentityContext.performers(other, type).stream()).findFirst())
                .map(List::toArray).orElse(null);
    }

    public static Object field(Object value, String property) {
        if (!(value instanceof SppModel model)) return null;
        try { return model.sppGet(property); }
        catch (IllegalArgumentException undefined) { return null; }
    }

    public static RoleIdentity key(String type, String source, List<String> paths, List<String> columns, Object... values) {
        for (Object value : values)
            if (value == null || ("APP_DDL_OBJECT_KEY".equals(source) && value.toString().isBlank())) return null;
        return new RoleIdentity(type, paths, Arrays.asList(values), columns, source, true);
    }
}
