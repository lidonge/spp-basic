package com.servpp.generator.openapi;

import com.servpp.service.AtomicService;
import com.servpp.service.runtime.GeneratedServiceEntry;
import com.servpp.service.scenario.IExecutor;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.transaction.DefaultTransactionManager;
import com.servpp.service.transaction.SourceTransactionBoundary;
import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.TransactionPropagation;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ServiceScheduleRuntimeTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void invokesEachAfterScheduleOnceAndReportsUnsupportedContinuous() throws Exception {
        var root = temporary.newFolder().toPath();
        var source = Files.createDirectory(root.resolve("source"));
        Files.writeString(source.resolve("schedules.spp"), """
                domain schedules;
                Role Value short value { int units; }
                atomic calculate addOne(Value) { value.units += 1; }
                atomic calculate addTen(Value) { value.units += 10; }
                atomic calculate doubleUnits(Value) { value.units *= 2; }
                atomic calculate background(Value) { value.units += 1; }
                """);
        Files.writeString(source.resolve("schedules.app"), """
                domain schedules;
                application schedulesApp { deploy schedules; }
                schedule doubleUnits after addOne, addTen, addOne;
                schedule background continuous;
                """);
        GeneratedDatabaseFixture.run(root, source, "schedules", Fixture.class, "after");
    }

    public static final class Fixture {
        public static void main(String[] args) throws Exception {
            var type = Class.forName("generated.schedules.model.Value");
            var model = type.getDeclaredConstructor().newInstance();
            type.getMethod("setUnits", Integer.class).invoke(model, 0);
            var target = service("DoubleUnits");
            DefaultServiceContainer.getInstance().registerService("doubleUnits", target);
            execute("AddOne", "addOne", type, model);
            assertEquals(2, ((Number) type.getMethod("getUnits").invoke(model)).intValue());
            execute("AddTen", "addTen", type, model);
            assertEquals(24, ((Number) type.getMethod("getUnits").invoke(model)).intValue());
            var continuous = assertThrows(InvocationTargetException.class, () -> service("Background"));
            assertEquals("SCHEDULE_CONTINUOUS_UNSUPPORTED: background", continuous.getCause().getMessage());
        }

        private static AtomicService service(String name) throws ReflectiveOperationException {
            return (AtomicService) Class.forName("generated.schedules.service.Simple" + name).getDeclaredConstructor().newInstance();
        }

        private static void execute(String serviceName, String methodName, Class<?> type, Object model)
                throws ReflectiveOperationException {
            var trigger = service(serviceName);
            var method = trigger.getClass().getMethod(methodName, type);
            GeneratedServiceEntry.inTestScenario(() -> {
                SourceTransactionBoundary.execute(TransactionPropagation.REQUIRED, TransactionMode.LOCAL,
                        () -> DefaultTransactionManager.getInstance().execute(List.of(new IExecutor() {
                            @Override public AtomicService getService() { return trigger; }
                            @Override public Object[] getArguments() { return new Object[]{model}; }
                            @Override public void execute() {
                                try { method.invoke(trigger, model); }
                                catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
                            }
                        })));
                return null;
            });
        }
    }
}
