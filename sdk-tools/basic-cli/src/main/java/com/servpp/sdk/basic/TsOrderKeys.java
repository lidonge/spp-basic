package com.servpp.sdk.basic;

import com.servpp.lang.models.SppScenario;
import com.servpp.lang.models.app.OrderKeyPolicy;
import com.servpp.sdk.CompilationException;

import java.util.LinkedHashMap;
import java.util.Set;

import static com.servpp.sdk.basic.TsNestEmitter.json;
import static com.servpp.sdk.basic.TsNestEmitter.unsupported;
import static com.servpp.sdk.basic.SpringDomainEmitter.variable;

/** Emits a service-entry claim independently of HTTP submission replay. */
final class TsOrderKeys {
    private TsOrderKeys() { }

    static OrderKeyPolicy policy(SppScenario scenario) throws CompilationException {
        var policy = OrderKeyPolicy.of(scenario);
        if (policy == null) return null;
        for (String key : policy.keys()) {
            var field = scenario.getServiceBody().getQualifieField(key);
            if (field == null || field.getArrayDimension() != 0
                    || !Set.of("String", "boolean", "int", "long").contains(field.getType().getName()))
                throw unsupported("non-scalar APP idempotency key " + key + " on " + scenario.getFuncName());
        }
        validateOutput(scenario, policy.previous(), "String");
        validateOutput(scenario, policy.applied(), "boolean");
        return policy;
    }

    private static void validateOutput(SppScenario scenario, String path, String type) throws CompilationException {
        if (path == null) return;
        var field = scenario.getServiceBody().getQualifieField(path);
        if (field == null || field.getArrayDimension() != 0 || !type.equals(field.getType().getName()))
            throw unsupported("APP idempotency field " + path + " on " + scenario.getFuncName() + " requires " + type);
    }

    static boolean bound(SppScenario scenario) {
        return scenario.getScopeItem() != null && scenario.getScopeItem().isOrderKey();
    }

    static String descriptor(SppScenario scenario, OrderKeyPolicy policy) throws CompilationException {
        var options = new LinkedHashMap<String, Object>();
        options.put("group", policy.group());
        options.put("action", policy.action());
        options.put("duplicate", policy.duplicate());
        options.put("retentionMs", TsRequests.duration(policy.window(), scenario));
        return json(options);
    }

    static String read(String path) throws CompilationException {
        var parts = path.split("\\.", 2);
        return variable(parts[0]) + "?." + parts[1].replace(".", "?.");
    }

    static String schema() {
        return """

                CREATE TABLE IF NOT EXISTS SPP_ORDER_KEYS (
                  key_id VARCHAR(64) NOT NULL,
                  op_name VARCHAR(128) NOT NULL,
                  valid_until BIGINT NOT NULL,
                  ordinal_no BIGINT NOT NULL,
                  PRIMARY KEY (key_id, op_name)
                );
                """;
    }
}
