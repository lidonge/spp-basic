package com.servpp.sdk.basic;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.SppScenario;
import com.servpp.sdk.CompilationException;

import java.util.List;
import java.util.Set;

import static com.servpp.sdk.basic.TsNestEmitter.*;

final class TsTrace {
    private TsTrace() { }

    static boolean enabled(SppDomain domain) {
        return domain.getMapsOfClass().values().stream().anyMatch(
                unit -> unit instanceof SppService service && service.isReal() && enabled(service));
    }

    static boolean enabled(SppService service) {
        return !service.getTechnicalBindings().isEmpty() && !durable(service);
    }

    static boolean durable(SppService service) {
        return com.servpp.lang.models.app.TechnicalServices.canProceed(service)
                && "com.servpp.service.technical.DurableAsyncService".equals(
                        service.getTechnicalBindings().getFirst().implementation().className());
    }

    static String name(SppService service) {
        return quote(service.getDeclaringDomain().getName() + "." + service.getFuncName());
    }

    static void validate(SppService service) throws CompilationException {
        if (durable(service)) {
            var config = service.getTechnicalBindings().getFirst().implementation().configuration();
            if (!Set.of("fsync").containsAll(config.keySet()))
                throw unsupported("durable insert configuration on " + service.getFuncName());
            return;
        }
        for (var binding : service.getTechnicalBindings()) {
            if (!"com.servpp.service.technical.InvocationTraceService".equals(binding.implementation().className())
                    || !Set.of("before", "after", "failure").contains(binding.phase())
                    || binding.implementation().configuration().keySet().stream().anyMatch(key -> !key.equals("logger")))
                throw unsupported("technical service " + binding.name() + " (" + binding.phase() + ") on "
                        + service.getFuncName() + (service instanceof SppScenario
                        ? " (custom scenario interception is pending)" : ""));
        }
    }

    static String arguments(SppService service) {
        var hooks = service.getTechnicalBindings().stream().map(binding -> List.of(binding.phase(),
                binding.implementation().configuration().getOrDefault("logger", "spp.invocations"))).toList();
        return name(service) + ", " + json(hooks);
    }
}
