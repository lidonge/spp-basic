package com.servpp.service.runtime;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import org.junit.Test;
import static org.junit.Assert.*;

public class FastAccessTest {
    public static class Bean {
        private String name; private int count; private long total;
        public String getName() { return name; } public void setName(String value) { name = value; }
        public int getCount() { return count; } public void setCount(int value) { count = value; }
        public long getTotal() { return total; } public void setTotal(long value) { total = value; }
        public String getBroken() { throw new IllegalStateException("boom"); }
    }

    private static Method method(String name, Class<?>... types) throws Exception { return Bean.class.getMethod(name, types); }

    @Test public void readsAndWritesLikeTheMethods() throws Exception {
        Bean bean = new Bean();
        FastAccess.setter(method("setName", String.class)).set(bean, "x");
        FastAccess.setter(method("setCount", int.class)).set(bean, 5);
        assertEquals("x", FastAccess.getter(method("getName")).get(bean));
        assertEquals(5, FastAccess.getter(method("getCount")).get(bean));
    }

    @Test public void aWideningArgumentIsStillAccepted() throws Exception {
        Bean bean = new Bean();
        FastAccess.setter(method("setTotal", long.class)).set(bean, 3);
        assertEquals(3L, bean.getTotal());
    }

    @Test public void nullForAPrimitiveAndAWrongClassFailAsMethodInvokeDoes() throws Exception {
        Bean bean = new Bean();
        var count = FastAccess.setter(method("setCount", int.class));
        assertThrows(IllegalArgumentException.class, () -> count.set(bean, null));
        assertThrows(IllegalArgumentException.class, () -> count.set(bean, "text"));
        assertThrows(IllegalArgumentException.class, () -> FastAccess.getter(method("getName")).get("not a bean"));
    }

    @Test public void aFailureOfTheMethodIsAnInvocationTargetException() throws Exception {
        var broken = FastAccess.getter(method("getBroken"));
        InvocationTargetException failure = assertThrows(InvocationTargetException.class, () -> broken.get(new Bean()));
        assertTrue(failure.getCause() instanceof IllegalStateException);
    }
}
