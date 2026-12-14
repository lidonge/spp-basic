package com.servpp.service.technical;

import com.servpp.service.runtime.GeneratedServiceKind;
import com.servpp.service.transaction.ScenarioCommitEvidence;
import java.util.function.Supplier;

/** Test driver for lifecycle primitives. Generated service tests cover actual invocation paths. */
record TestHooks(TechnicalService[] before, TechnicalService[] after, TechnicalService[] failure) {
    Object invoke(String name, GeneratedServiceKind kind, Object[] args, Supplier<Object> action) {
        try (var evidence = ScenarioCommitEvidence.begin();
             var frame = new TechnicalFrame(name, kind, args, evidence, false)) {
            return UpdateFieldPlans.invoke(() -> {
                try {
                    for (var observer : before) observer.handle(frame.before(false));
                    frame.enterBody();
                    Object value = frame.replayed() ? frame.replay() : action.get();
                    var event = frame.after(value);
                    for (var observer : after) {
                        try { observer.handle(event); }
                        catch (RuntimeException | Error e) { frame.afterFailed(observer.critical(), e); }
                    }
                    return value;
                } catch (RuntimeException | Error original) {
                    var event = frame.failure(original);
                    for (var observer : failure) {
                        try { observer.handle(event); }
                        catch (RuntimeException | Error e) { if (e != original) original.addSuppressed(e); }
                    }
                    throw original;
                }
            });
        }
    }
}
