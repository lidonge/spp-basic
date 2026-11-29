p="/home/lidong/sppj/perf-bian/bian/application/bridge/src/test/java/bian/DepositLoopBench.java"
s=open(p).read()
if "cpu_ms" not in s:
    s=s.replace("long t0 = System.nanoTime();","long c0 = java.lang.management.ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();\n        long t0 = System.nanoTime();",1)
    s=s.replace("double sec = (System.nanoTime() - t0) / 1e9;","double sec = (System.nanoTime() - t0) / 1e9;\n        double cpuMs = (java.lang.management.ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime() - c0) / 1e6 / n;",1)
    s=s.replace('System.out.printf("BENCH mode=%s deposits=%d per_sec=%.1f p50_ms=%.2f p99_ms=%.2f%n",','System.out.printf("BENCH mode=%s deposits=%d per_sec=%.1f p50_ms=%.2f p99_ms=%.2f cpu_ms_per_deposit=%.2f%n",',1)
    s=s.replace("lat[(int) (n * 0.99)] / 1e6);","lat[(int) (n * 0.99)] / 1e6, cpuMs);",1)
    open(p,"w").write(s)
p="/home/lidong/sppj/basic-perf-opex/appframe/src/test/java/com/servpp/service/quantum/order/golden/OpexGoldenDriver.java"
s=open(p).read()
if "cpu_ms" not in s:
    s=s.replace("long t0 = System.nanoTime();\n        for (int i = 0; i < n; i++) { long s","long c0 = java.lang.management.ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();\n        long t0 = System.nanoTime();\n        for (int i = 0; i < n; i++) { long s",1)
    s=s.replace("double sec = (System.nanoTime() - t0) / 1e9;\n        if (prof","double sec = (System.nanoTime() - t0) / 1e9;\n        double cpuMs = (java.lang.management.ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime() - c0) / 1e6 / n;\n        if (prof",1)
    s=s.replace('p99_ms=%.2f%n", n, n / sec, lat[n / 2] / 1e6, lat[(int) (n * 0.99)] / 1e6);','p99_ms=%.2f cpu_ms_per_call=%.2f%n", n, n / sec, lat[n / 2] / 1e6, lat[(int) (n * 0.99)] / 1e6, cpuMs);',1)
    open(p,"w").write(s)
