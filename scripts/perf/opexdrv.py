p="/home/lidong/sppj/basic-perf-opex/appframe/src/test/java/com/servpp/service/quantum/order/golden/OpexGoldenDriver.java"
s=open(p).read()
if "static void bench" not in s:
    s=s.replace("""    // ---- scenarios ----""","""    /** Performance harness: seeds, then times placeLimitOrder (an IOC buy into an empty book) in a warmed loop. */
    public static void bench(LocalGeneratedServiceRuntime runtime, ObjectMapper mapper, Engine engine, int warm, int n, boolean profile) throws Exception {
        var driver = new OpexGoldenDriver(runtime, mapper, engine, "generated.opex.model");
        driver.seed();
        for (int i = 0; i < warm; i++) driver.limit("judy", "judy-usd", "judy-gbp", "IOC", "50", "1.10");
        long[] lat = new long[n];
        var prof = profile ? SamplingProfiler.start(2) : null;
        long t0 = System.nanoTime();
        for (int i = 0; i < n; i++) { long s = System.nanoTime(); driver.limit("judy", "judy-usd", "judy-gbp", "IOC", "50", "1.10"); lat[i] = System.nanoTime() - s; }
        double sec = (System.nanoTime() - t0) / 1e9;
        if (prof != null) prof.stop().print(System.out, 45, "com.servpp");
        java.util.Arrays.sort(lat);
        System.out.printf("BENCH opex placeLimitOrder calls=%d per_sec=%.1f p50_ms=%.2f p99_ms=%.2f%n", n, n / sec, lat[n / 2] / 1e6, lat[(int) (n * 0.99)] / 1e6);
    }

    // ---- scenarios ----""",1)
    open(p,"w").write(s)
