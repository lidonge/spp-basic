package bian;

import com.servpp.bian.generated.SavingsAccount.model.FacilityStatus;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import java.math.BigDecimal;
import static org.junit.Assert.assertTrue;

/** Rough deposit throughput (initiate + execute per deposit). Runs only with -Dbian.bench=true. */
public class DepositLoopBench extends BankFixture {
    BankOperations bank;
    @Before public void open() {
        Assume.assumeTrue(Boolean.getBoolean("bian.bench"));
        bank = new BankOperations(runtime);
        assertTrue(bank.initiateLog(ACCOUNT_POSITION, "EUR").passed());
        assertTrue(bank.initiateLog(CASH_POSITION, "EUR").passed());
        assertTrue(bank.initiateFacility("SA-1", "P-1", "Plain savings", "EUR", ACCOUNT_POSITION, new BigDecimal("0.02")).passed());
        assertTrue(bank.controlFacility("SA-1", FacilityStatus.ACTIVE).passed());
    }
    @Test public void depositLoop() {
        int warm = Integer.getInteger("bian.warm", 50), n = Integer.getInteger("bian.bench.n", 500);
        for (int i = 0; i < warm; i++) one("W" + i);
        long[] lat = new long[n];
        var prof = Boolean.getBoolean("bian.profile") ? SamplingProfiler.start(2) : null;
        long c0 = java.lang.management.ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();
        long t0 = System.nanoTime();
        for (int i = 0; i < n; i++) { long s = System.nanoTime(); one("D" + i); lat[i] = System.nanoTime() - s; }
        double sec = (System.nanoTime() - t0) / 1e9;
        double cpuMs = (java.lang.management.ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime() - c0) / 1e6 / n;
        if (prof != null) prof.stop().print(System.out, 45, "com.servpp");
        StringBuilder blocks = new StringBuilder();
        for (int b = 0; b + 100 <= n; b += 100) {
            long[] part = java.util.Arrays.copyOfRange(lat, b, b + 100);
            java.util.Arrays.sort(part);
            blocks.append(String.format(" %.0f", part[50] / 1e6));
        }
        System.out.println("BENCH p50_ms_per_100_block:" + blocks);
        java.util.Arrays.sort(lat);
        System.out.printf("BENCH mode=%s deposits=%d per_sec=%.1f p50_ms=%.2f p99_ms=%.2f cpu_ms_per_deposit=%.2f%n",
                System.getProperty("bian.mode"), n, n / sec, lat[n / 2] / 1e6, lat[(int) (n * 0.99)] / 1e6, cpuMs);
    }
    private void one(String id) {
        assertTrue(bank.initiateDeposit("SA-1", id, new BigDecimal("1.00"), "EUR", CASH_POSITION).passed());
        assertTrue(bank.executeDeposit("SA-1", id).passed());
    }
}
