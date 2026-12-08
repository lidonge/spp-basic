package com.servpp.amount;

import org.junit.Test;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class DecimalMathTest {
    @Test public void goldenDecimalResultsMatchByteForByteAcrossJvmProcesses() throws Exception {
        var first = vectors("en", "US");
        var second = vectors("tr", "TR");
        assertArrayEquals(first, second);
        assertEquals("""
                1.795856326022129150390625
                1.059463094359295264561825294946342
                2.718281828459045235360287471352662
                0.6931471805599453094172321214581766
                0.001
                0.003265700375489835116403225559891
                1.414213562373095048801688724209698
                2.157669279974593099554948915980273
                """, new String(first, StandardCharsets.UTF_8));
    }

    private byte[] vectors(String language, String country) throws Exception {
        var java = Path.of(System.getProperty("java.home"), "bin", "java");
        var process = new ProcessBuilder(java.toString(), "-Duser.language=" + language, "-Duser.country=" + country,
                "-cp", System.getProperty("java.class.path"), Vectors.class.getName()).redirectErrorStream(true).start();
        try {
            assertTrue("math JVM timed out", process.waitFor(20, TimeUnit.SECONDS));
            byte[] output = process.getInputStream().readAllBytes();
            assertEquals(new String(output, StandardCharsets.UTF_8), 0, process.exitValue());
            return output;
        } finally {
            process.destroyForcibly();
        }
    }

    public static class Vectors {
        public static void main(String[] args) {
            // Evaluate the same vectors with the runtime helper and with the wire evaluator in both processes.
            var values = List.of(
                    DecimalMath.pow(new BigDecimal("1.05"), new BigDecimal("12")),
                    DecimalMath.root(new BigDecimal("2"), new BigDecimal("12")),
                    DecimalMath.pow(DecimalMath.E, BigDecimal.ONE),
                    DecimalMath.ln(new BigDecimal("2")),
                    DecimalMath.pow(BigDecimal.TEN, new BigDecimal("-3")),
                    DecimalMath.root(new BigDecimal("1.0399"), new BigDecimal("12")).subtract(BigDecimal.ONE),
                    DecimalMath.pow(new BigDecimal("2"), new BigDecimal("0.5")),
                    DecimalMath.pow(new BigDecimal("3"), new BigDecimal("0.7")));
            var expressions = List.of("1.05 ^ 12", "math_root(2, 12)", "math_e() ^ 1", "math_ln(2)",
                    "10 ^ -3", "math_root(1 + 0.0399, 12) - 1", "2 ^ 0.5", "3 ^ 0.7");
            for (int i = 0; i < values.size(); i++) {
                var result = values.get(i).toPlainString();
                var wire = AmountExpr.parse(expressions.get(i)).evaluate(null).toPlainString();
                if (!wire.equals(result)) throw new AssertionError(wire + " differs from " + result);
                System.out.print(result + "\n");
            }
        }
    }

    @Test public void exactIntegerPowerAndDomainErrors() {
        assertEquals(new BigDecimal("123456789012345678901234567890123456789").pow(2),
                DecimalMath.pow(new BigDecimal("123456789012345678901234567890123456789"), BigDecimal.TWO));
        assertEquals(new BigDecimal("-0.125"), DecimalMath.pow(BigDecimal.TWO.negate(), new BigDecimal("-3")));
        assertEquals(BigDecimal.ONE, DecimalMath.pow(BigDecimal.ZERO, BigDecimal.ZERO));
        for (String expression : List.of("0 ^ -1", "(-2) ^ 0.5", "math_root(-8, 3)", "math_ln(0)", "math_clamp(1, 2, 0)")) {
            assertEquals(AmountException.ARITHMETIC,
                    assertThrows(AmountException.class, () -> AmountExpr.parse(expression).evaluate(null)).code());
        }
        assertEquals(new BigDecimal("512"), AmountExpr.parse("2 ^ 3 ^ 2").evaluate(null));
        assertEquals(new BigDecimal("-8"), AmountExpr.parse("-2 ^ 2 * 2").evaluate(null));
    }

    @Test public void fractionalPowerRoundsOnTheCorrectSideOfAHalfwayPoint() {
        var midpoint = new BigDecimal("50386280247.639547537497738142130085");
        var base = midpoint.pow(5);
        var exponent = new BigDecimal("0.2");
        var below = new BigDecimal("50386280247.63954753749773814213008");
        var above = new BigDecimal("50386280247.63954753749773814213009");
        var epsilon = new BigDecimal("1E-180");
        assertEquals(below, DecimalMath.pow(base.subtract(epsilon), exponent));
        assertEquals(below, DecimalMath.pow(base, exponent));
        assertEquals(above, DecimalMath.pow(base.add(epsilon), exponent));
    }

    @Test public void rootRoundsExactTiesToEven() {
        for (String midpoint : List.of("1.0000000000000000000000000000000005", "1.0000000000000000000000000000000015")) {
            var value = new BigDecimal(midpoint);
            assertEquals(value.round(java.math.MathContext.DECIMAL128),
                    DecimalMath.root(value.multiply(value), BigDecimal.TWO));
        }
    }
}
