import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Service
public class InvocationTrace {
    public record Hook(String phase, String logger) { }

    public Observation begin(String service, String kind, List<Hook> hooks) {
        WebCallContext web = null;
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes request
                && request.getResponse() != null)
            web = WebCallContext.from(request.getRequest(), request.getResponse());
        var observation = new Observation(service, kind, hooks, web, System.nanoTime());
        observation.log("before", "", null);
        return observation;
    }

    public record Observation(String service, String kind, List<Hook> hooks, WebCallContext web, long start) {
        public <T> T supply(Supplier<T> invocation) {
            try {
                T result = invocation.get();
                completed();
                return result;
            } catch (RuntimeException | Error failure) {
                failed(failure);
                throw failure;
            }
        }

        public void run(Runnable invocation) {
            supply(() -> {
                invocation.run();
                return null;
            });
        }

        public void completed() {
            log("after", "OK", null);
        }

        public void failed(Throwable cause) {
            if (cause instanceof BusinessException business && business.isBusinessRejection())
                log("after", business.getMessage(), null);
            else log("failure", "", cause);
        }

        private void log(String phase, String result, Throwable failure) {
            for (Hook hook : hooks) {
                if (!hook.phase().equals(phase)) continue;
                var logger = Logger.getLogger(hook.logger());
                String message = "phase=" + phase + " service=" + service + " kind=" + kind
                        + " mode=" + (web == null ? "LOCAL" : "REMOTE")
                        + " origin=" + (web == null ? "SERVICE" : web.origin())
                        + " caller=" + (web == null ? "" : web.callerId())
                        + " serial=" + (web == null ? "" : web.requestSerialNumber())
                        + " elapsedMicros=" + TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - start)
                        + " result=" + result;
                if (failure == null) logger.info(message);
                else logger.log(Level.WARNING, message, failure);
            }
        }
    }
}
