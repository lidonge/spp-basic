package com.servpp.service.runtime;

/** Projects authoritative transport context into APP-declared technical header fields. */
public final class TechnicalCallHeaders {
    private TechnicalCallHeaders() {}
    public static void apply(Object request, InvocationContext.Header invocation) {
        if (request == null) throw new IllegalArgumentException("REQUEST_REQUIRED");
        if (!com.servpp.service.ngr.ModelFacts.hasProperty(request, "appHeader")) return;
        Object header = com.servpp.service.ngr.ModelFacts.readDeclared(request, "appHeader");
        if (header == null) header = com.servpp.service.ngr.ModelFacts.newNested(request, "appHeader");
        set(header, "callerId", invocation.callerId());
        set(header, "requestSerialNumber", invocation.requestSerialNumber());
        set(header, "callMode", invocation.mode().name());
        set(header, "callOrigin", invocation.origin().name());
        com.servpp.service.ngr.ModelFacts.writeDeclared(request, "appHeader", header);
    }
    public static void set(Object header, String name, String value) {
        if (header instanceof com.servpp.service.ngr.SppModel model)
            for (String property : model.sppProperties())
                if (property.equalsIgnoreCase(name) && model.sppType(property) == String.class) { model.sppSet(property, value); return; }
    }
}
