package perfbench;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.GeneratedApplicationDeployment;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Closed-loop benchmark for a captured sequence of readonly (calculation-only) scenarios.
 * -Dwl=<template> -Dmode=gen|floor -Dmodel=<model package> -Ddomain=<domain> -Ddeployment=<app> -Dh2url=...
 */
public final class GenericBench {
    static final ObjectMapper M = new ObjectMapper();
    static JsonNode tpl;
    static LocalGeneratedServiceRuntime runtime;
    static String mode, model, domain, wl;
    static final AtomicLong ERRORS = new AtomicLong();
    static volatile int sink;

    public static void main(String[] args) throws Exception {
        wl = System.getProperty("wl");
        mode = System.getProperty("mode", "gen");
        model = System.getProperty("model");
        domain = System.getProperty("domain");
        int secs = Integer.getInteger("secs", 10), warm = Integer.getInteger("warm", 5);
        int[] threads = Arrays.stream(System.getProperty("threads", "1,4,16,64").split(",")).mapToInt(Integer::parseInt).toArray();
        tpl = M.readTree(Files.readString(Path.of(System.getProperty("templates"), wl + ".json")));
        if (mode.equals("gen")) {
            var ds = new DriverManagerJdbcDataSource("org.h2.Driver", System.getProperty("h2url"), null, null);
            runtime = LocalGeneratedServiceRuntime.jsonSnapshots(ds, M, ignored -> null);
            GeneratedApplicationDeployment.install(runtime, System.getProperty("deployment"));
            Object[] reqs = build();
            for (int k = 0; k < reqs.length; k++) {
                runtime.executeGeneratedService(domain + "." + tpl.get(k).get("scenario").asText(), reqs[k]);
                JsonNode got = M.readTree(M.writeValueAsString(M.valueToTree(reqs[k])));
                JsonNode expect = M.readTree(M.writeValueAsString(tpl.get(k).get("expect")));
                if (!got.equals(expect)) throw new IllegalStateException("parity step " + k + "\n" + expect + "\n" + got);
            }
            System.out.println("VERIFY " + wl + " outputs match captured difftest responses");
        }
        int gw = Integer.getInteger("globalwarm", 10);
        if (gw > 0) run(4, gw, false);
        if (System.getProperty("profstart") != null) {
            new ProcessBuilder(System.getProperty("profstart").replace("PID", String.valueOf(ProcessHandle.current().pid())).split(" ")).inheritIO().start();
            Thread.sleep(500);
        }
        for (int n : threads) { run(n, warm, false); run(n, secs, true); }
        if (ERRORS.get() > 0) System.exit(3);
    }

    static Object[] build() throws Exception {
        Object[] out = new Object[tpl.size()];
        for (int k = 0; k < tpl.size(); k++) {
            String scen = tpl.get(k).get("scenario").asText();
            out[k] = M.treeToValue(tpl.get(k).get("request"), Class.forName(model + "." + Character.toUpperCase(scen.charAt(0)) + scen.substring(1) + "Request"));
        }
        return out;
    }

    /** Floor: the same decisions as plain Java branches over the captured facts. */
    static int floor(int seq) {
        int r = 0;
        long area = 24110 + (seq & 1);
        String kind = (seq & 2) == 0 ? "Motor" : "House";
        if (area < 18) r = 98; else if (!kind.equals("Motor") && !kind.equals("House") && !kind.equals("Endowment") && !kind.equals("Commercial")) r = 99;
        String sql = "Success", file = "Success";
        boolean apply = sql.equals("Success") && file.equals("Success") && area > 0;
        return r + (apply ? 1 : 0);
    }

    static void run(int n, int secs, boolean report) throws Exception {
        long[][] lat = new long[n][]; int[] cnt = new int[n]; long[] busy = new long[n];
        var barrier = new CyclicBarrier(n + 1); long[] deadline = new long[1];
        List<Thread> ts = new ArrayList<>();
        for (int t = 0; t < n; t++) {
            final int tid = t;
            Thread th = new Thread(() -> {
                long[] l = new long[1 << 20]; int c = 0; long b = 0;
                try {
                    barrier.await();
                    Object[][] reqs = new Object[64][];
                    while (System.nanoTime() < deadline[0]) {
                        if (mode.equals("gen")) for (int i = 0; i < 64; i++) reqs[i] = build();
                        for (int i = 0; i < 64; i++) {
                            long s = System.nanoTime();
                            if (mode.equals("gen")) {
                                for (int k = 0; k < reqs[i].length; k++)
                                    runtime.executeGeneratedService(domain + "." + tpl.get(k).get("scenario").asText(), reqs[i][k]);
                            } else sink += floor(c);
                            long d = System.nanoTime() - s;
                                                        l[c++ & ((1 << 20) - 1)] = d; b += d;
                        }
                    }
                } catch (Throwable e) { ERRORS.incrementAndGet(); e.printStackTrace(); }
                lat[tid] = l; cnt[tid] = c; busy[tid] = b;
            });
            th.start(); ts.add(th);
        }
        deadline[0] = System.nanoTime() + secs * 1_000_000_000L;
        barrier.await();
        for (Thread th : ts) th.join();
        if (!report) return;
        int total = 0; double rate = 0;
        int kept = 0;
        for (int t = 0; t < n; t++) { total += cnt[t]; kept += Math.min(cnt[t], 1 << 20); if (busy[t] > 0) rate += cnt[t] * 1e9 / busy[t]; }
        long[] all = new long[kept]; int p = 0;
        for (int t = 0; t < n; t++) { int k = Math.min(cnt[t], 1 << 20); System.arraycopy(lat[t], 0, all, p, k); p += k; }
        Arrays.sort(all);
        System.out.printf("RESULT wl=%s mode=%s db=h2 callers=%d ops=%d ops_per_s=%.0f p50_us=%.1f p99_us=%.1f p999_us=%.1f errors=%d%n",
                wl, mode, n, total, rate, q(all, .5), q(all, .99), q(all, .999), ERRORS.get());
    }

    static double q(long[] a, double f) { return a.length == 0 ? 0 : a[Math.min(a.length - 1, (int) (a.length * f))] / 1000.0; }
}
