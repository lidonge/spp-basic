import java.util.*;

/**
 * Minimal in-process wall-clock stack sampler for the thread that starts it. No agent, no JFR.
 * Usage: var p = SamplingProfiler.start(1); ...workload...; p.stop().print(System.out, 40, "com.servpp");
 * Reports inclusive and self sample counts per frame; the stack is cut at {@code rootFilter} frames if given.
 */
public final class SamplingProfiler {
    private final Thread target; private final long periodMicros;
    private final Map<String,int[]> inclusive = new HashMap<>(), self = new HashMap<>(), firstApp = new HashMap<>(), pair = new HashMap<>();
    private volatile boolean running = true; private int samples; private Thread sampler;
    private SamplingProfiler(Thread t, long micros) { target = t; periodMicros = micros; }
    public static SamplingProfiler start(long periodMillis) {
        var p = new SamplingProfiler(Thread.currentThread(), periodMillis * 1000);
        p.sampler = new Thread(p::loop, "sampler"); p.sampler.setDaemon(true); p.sampler.start(); return p;
    }
    private void loop() {
        while (running) {
            var st = target.getStackTrace();
            if (st.length > 0 && target.getState() == Thread.State.RUNNABLE) {
                samples++;
                var seen = new HashSet<String>();
                String top = key(st[0]); self.computeIfAbsent(top, k -> new int[1])[0]++;
                boolean app = false;
                for (var f : st) {
                    String k = key(f);
                    if (seen.add(k)) inclusive.computeIfAbsent(k, x -> new int[1])[0]++;
                    if (!app && f.getClassName().startsWith("com.servpp")) { app = true; firstApp.computeIfAbsent(k, x -> new int[1])[0]++; pair.computeIfAbsent(top + "  <=  " + k, x -> new int[1])[0]++; }
                }
            }
            try { Thread.sleep(periodMicros / 1000, (int) (periodMicros % 1000) * 1000); } catch (InterruptedException e) { return; }
        }
    }
    private static String key(StackTraceElement f) { return f.getClassName() + "." + f.getMethodName(); }
    public SamplingProfiler stop() { running = false; try { sampler.join(); } catch (InterruptedException e) { } return this; }
    public void print(java.io.PrintStream out, int n, String inclusivePrefix) {
        out.println("PROFILE samples=" + samples);
        section(out, "self", self, n, null); section(out, "first-servpp-frame", firstApp, n, null);
        section(out, "self <= first-servpp-frame", pair, n, null);
        section(out, "inclusive", inclusive, n, inclusivePrefix);
    }
    private void section(java.io.PrintStream out, String title, Map<String,int[]> m, int n, String prefix) {
        out.println("PROFILE --- " + title);
        m.entrySet().stream().filter(e -> prefix == null || e.getKey().startsWith(prefix))
                .sorted((a, b) -> b.getValue()[0] - a.getValue()[0]).limit(n)
                .forEach(e -> out.printf("PROFILE %6d %5.1f%% %s%n", e.getValue()[0], 100.0 * e.getValue()[0] / Math.max(1, samples), e.getKey()));
    }
}
