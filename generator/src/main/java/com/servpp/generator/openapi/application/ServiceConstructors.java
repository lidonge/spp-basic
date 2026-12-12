package com.servpp.generator.openapi.application;

import com.servpp.lang.models.SppClass;
import java.util.stream.Collectors;

/**
 * The constructor-injected form of a generated scenario service (NGR slice S7): the dependencies the service calls
 * are parameters, wired by the generated {@code <App>Application}. Added next to the container-driven no-argument
 * constructor, which goes away with the service container.
 */
public final class ServiceConstructors {
    private ServiceConstructors() { }

    public static String addInjected(String rendered, SppClass service) {
        var fields = service.getSppFieldList().stream()
                .filter(field -> field.getType() != null && field.getType().getName() != null).toList();
        if (fields.isEmpty()) return rendered;
        String head = "    public Simple" + service.getName() + "() {";
        int start = rendered.indexOf(head);
        if (start < 0) throw new IllegalStateException("Generated service " + service.getName() + " has no container constructor");
        int end = rendered.indexOf("\n    }\n", start);
        if (end < 0) throw new IllegalStateException("Generated service " + service.getName() + " has an unterminated constructor");
        end += "\n    }\n".length();
        String parameters = fields.stream().map(field -> "final " + field.getType().getName() + " " + field.getName())
                .collect(Collectors.joining(", "));
        var body = new StringBuilder("    /** Constructor injection used by the generated application class; the no-argument constructor serves the service container. */\n");
        body.append("    public Simple").append(service.getName()).append('(').append(parameters).append(") {\n");
        for (var field : fields) body.append("        this.").append(field.getName()).append(" = ").append(field.getName()).append(";\n");
        body.append("    }\n");
        return rendered.substring(0, end) + body + rendered.substring(end);
    }
}
