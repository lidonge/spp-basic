package com.servpp.sdk.basic;

import com.servpp.lang.models.SppField;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.app.BlankPolicy;
import com.servpp.sdk.CompilationException;

import static com.servpp.sdk.basic.TsNestEmitter.unsupported;

final class TsBlank {
    private TsBlank() { }

    static String flags(BlankPolicy policy) {
        return policy.readsNull() + ", " + policy.readsEmpty() + ", " + policy.readsSpaces();
    }

    static String write(BlankPolicy policy, SppLocalVar target) throws CompilationException {
        return switch (policy.write()) {
            case "null" -> "null";
            case "spaces" -> {
                if (!(target instanceof SppField field) || field.getDefaultStringLength() == null)
                    throw unsupported("writing BLANK as spaces without a declared String width");
                yield "' '.repeat(" + field.getDefaultStringLength() + ")";
            }
            default -> "''";
        };
    }
}
