package com.servpp.amount;

import org.junit.Test;

import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/** The Java compiled from a prefab body gives the evaluator's value, scale and rejection for every input. */
public class AmountJavaTest {
    private static final String[] BODIES = {
            "max(roundHalfUp((@a * @b), 2), @c)",
            "min(roundHalfUp(((@a * 3) / 10), 2), (@c + 1))",
            "(@a / @b)",
            "(@a % @b)",
            "(@a ^ @b)",
            "roundDown((@a / @b), @c)",
            "roundUp(@a, @c)",
            "roundHalfEven((@a - @b), 1)",
            "(((@a > @b) && (!(@c == 0))) ? abs((-@a)) : floor((@b + @c)))",
            "(((@a <= @b) || (@c != 1)) ? ceil(@a) : (@b - @a))",
            "math_abs(math_ln(math_root(@a, 12)))",
            "math_clamp(@a, @b, @c)",
            "((@a * @a) * (@a * @a))",
            "(@a + 0.10)",
    };

    private static final String[][] INPUTS = {
            {"100", "0.015", "2"}, {"7", "3", "2"}, {"1", "0", "0"}, {"-5.55", "2", "1"}, {"0", "0", "0"},
            {"123456789.123456789", "0.333333333", "7"}, {"2", "400", "3"}, {"10", "3", "2.5"}, {"1E+60", "1E+60", "1"},
            {"-0.5", "-0.25", "101"}, {"3", "-2", "-1"},
    };

    @Test public void compiledBodiesMatchTheEvaluator() throws Exception {
        List<PrefabArtifact> artifacts = new ArrayList<>();
        StringBuilder source = new StringBuilder("public final class GeneratedPrefabs {\n");
        for (int i = 0; i < BODIES.length; i++) {
            var artifact = PrefabArtifact.of("f" + i, 1, List.of("a", "b", "c"), BODIES[i]);
            artifacts.add(artifact);
            source.append("  public static java.math.BigDecimal f").append(i)
                    .append("(java.math.BigDecimal p$a, java.math.BigDecimal p$b, java.math.BigDecimal p$c) { return ")
                    .append(artifact.toJava(p -> "p$" + p)).append("; }\n");
        }
        source.append("}\n");
        Class<?> generated = compile("GeneratedPrefabs", source.toString());
        int compared = 0;
        for (int i = 0; i < BODIES.length; i++) {
            final int index = i;
            Method method = generated.getMethod("f" + i, BigDecimal.class, BigDecimal.class, BigDecimal.class);
            for (String[] input : INPUTS) {
                List<BigDecimal> arguments = List.of(new BigDecimal(input[0]), new BigDecimal(input[1]), new BigDecimal(input[2]));
                assertEquals(BODIES[i] + " " + arguments, outcome(() -> artifacts.get(index).apply(arguments)),
                        outcome(() -> invoke(method, arguments)));
                compared++;
            }
            List<BigDecimal> missing = new ArrayList<>(List.of(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE));
            missing.set(0, null);
            Map<String, BigDecimal> bound = new HashMap<>();
            assertEquals(BODIES[i] + " missing @a", outcomeMissing(artifacts.get(i), bound), outcome(() -> invoke(method, missing)));
        }
        assertEquals(BODIES.length * INPUTS.length, compared);
    }

    /** The evaluator with @a unbound: the same rejection a null argument gives the compiled method. */
    private static String outcomeMissing(PrefabArtifact artifact, Map<String, BigDecimal> ignored) {
        var expression = AmountExpr.parse(artifact.body());
        return outcome(() -> expression.evaluate(new AmountExpr.Env() {
            @Override public BigDecimal operand(String name) { return null; }
            @Override public BigDecimal param(String name) { return name.equals("a") ? null : BigDecimal.ONE; }
        }));
    }

    private static BigDecimal invoke(Method method, List<BigDecimal> arguments) {
        try {
            return (BigDecimal) method.invoke(null, arguments.toArray());
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException(failure.getCause());
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** Value with its exact scale, or the rejection: type, code, detail and budget flag. */
    private static String outcome(java.util.function.Supplier<BigDecimal> evaluation) {
        try {
            BigDecimal value = evaluation.get();
            return "value " + value.toString() + " scale " + value.scale();
        } catch (AmountException failure) {
            return "amount " + failure.code() + " " + failure.detail() + " budget=" + failure.numericBudget();
        } catch (RuntimeException failure) {
            return failure.getClass().getName() + " " + failure.getMessage();
        }
    }

    private static Class<?> compile(String name, String source) throws Exception {
        var compiler = ToolProvider.getSystemJavaCompiler();
        Map<String, ByteArrayOutputStream> classes = new HashMap<>();
        var manager = new javax.tools.ForwardingJavaFileManager<>(compiler.getStandardFileManager(null, null, null)) {
            @Override public JavaFileObject getJavaFileForOutput(Location location, String className, JavaFileObject.Kind kind,
                                                                 javax.tools.FileObject sibling) {
                return new SimpleJavaFileObject(URI.create("mem:///" + className + kind.extension), kind) {
                    @Override public OutputStream openOutputStream() {
                        return classes.computeIfAbsent(className, k -> new ByteArrayOutputStream());
                    }
                };
            }
        };
        var file = new SimpleJavaFileObject(URI.create("string:///" + name + ".java"), JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) { return source; }
        };
        var diagnostics = new javax.tools.DiagnosticCollector<JavaFileObject>();
        boolean ok = compiler.getTask(null, manager, diagnostics,
                List.of("-classpath", System.getProperty("java.class.path")), null, List.of(file)).call();
        assertTrue(diagnostics.getDiagnostics().toString() + "\n" + source, ok);
        ClassLoader loader = new ClassLoader(AmountJavaTest.class.getClassLoader()) {
            @Override protected Class<?> findClass(String className) throws ClassNotFoundException {
                var bytes = classes.get(className);
                if (bytes == null) throw new ClassNotFoundException(className);
                byte[] data = bytes.toByteArray();
                return defineClass(className, data, 0, data.length);
            }
        };
        return loader.loadClass(name);
    }
}
