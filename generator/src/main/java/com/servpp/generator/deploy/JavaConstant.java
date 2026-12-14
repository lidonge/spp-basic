package com.servpp.generator.deploy;

import com.servpp.lang.emit.native_.AppWiringEmit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Writes compiler-owned records as typed Java constructor calls. Only the compiler inspects record components. */
final class JavaConstant {
    private JavaConstant() { }

    static String emit(Object value) {
        if (value == null) return "null";
        if (value instanceof String text) return AppWiringEmit.physicalValue(text);
        if (value instanceof Integer || value instanceof Boolean) return value.toString();
        if (value instanceof List<?> list) return list.stream().map(JavaConstant::emit)
                .collect(Collectors.joining(", ", "java.util.List.of(", ")"));
        if (value instanceof Map<?, ?> map) return map.keySet().stream().sorted()
                .map(key -> "java.util.Map.entry(" + emit(key) + ", " + emit(map.get(key)) + ")")
                .collect(Collectors.joining(", ", "java.util.Map.ofEntries(", ")"));
        if (value instanceof Enum<?> constant) return constant.getDeclaringClass().getCanonicalName() + "." + constant.name();
        if (value instanceof Record record) {
            var type = record.getClass();
            return Arrays.stream(type.getRecordComponents()).map(component -> {
                try { return emit(component.getAccessor().invoke(record)); }
                catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
            }).collect(Collectors.joining(", ", "new " + type.getCanonicalName() + "(", ")"));
        }
        throw new IllegalArgumentException("Unsupported generated constant " + value.getClass());
    }
}
