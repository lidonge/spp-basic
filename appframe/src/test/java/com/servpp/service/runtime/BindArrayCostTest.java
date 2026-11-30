package com.servpp.service.runtime;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Binding the role performers at the end of an atomic service must not cost per element of a collection of plain facts
 * (a calculate called per table row would turn quadratic), and must still reach every role wherever it is held.
 */
public class BindArrayCostTest {
    static final AtomicLong ROW_READS = new AtomicLong();
    public static class A { String key; }
    /** A plain fact row; counts every property read so that the cost of walking it is visible. */
    public static class Row {
        private int a, b; private String c = "x";
        public int getA() { ROW_READS.incrementAndGet(); return a; } public void setA(int v) { a = v; }
        public int getB() { ROW_READS.incrementAndGet(); return b; } public void setB(int v) { b = v; }
        public String getC() { ROW_READS.incrementAndGet(); return c; } public void setC(String v) { c = v; }
    }
    public static class Facts {
        private String key; public String getKey() { return key; } public void setKey(String v) { key = v; }
    }
    public static class FactsMapper {
        int calls;
        public void roleToEntity(Facts role, Map<String,Object> actors) { calls++; ((A)actors.get("A")).key = role.getKey(); }
    }
    public static class Inner {
        private Facts[] deep = new Facts[0]; public Facts[] getDeep() { return deep; } public void setDeep(Facts[] v) { deep = v; }
    }
    public static class Holder {
        private Row[] rowArray = new Row[0]; private List<Row> rowList = new ArrayList<>(); private Facts facts;
        private List<Facts> factsList = new ArrayList<>(); private Object anything; private Inner inner = new Inner();
        public Row[] getRowArray() { return rowArray; } public void setRowArray(Row[] v) { rowArray = v; }
        public List<Row> getRowList() { return rowList; } public void setRowList(List<Row> v) { rowList = v; }
        public Facts getFacts() { return facts; } public void setFacts(Facts v) { facts = v; }
        public List<Facts> getFactsList() { return factsList; } public void setFactsList(List<Facts> v) { factsList = v; }
        public Object getAnything() { return anything; } public void setAnything(Object v) { anything = v; }
        public Inner getInner() { return inner; } public void setInner(Inner v) { inner = v; }
    }

    private final FactsMapper mapper = new FactsMapper();
    private List<MaterializedRolePerformers.Definition> definitions() {
        return List.of(new MaterializedRolePerformers.Definition(Facts.class, List.of(A.class), mapper));
    }
    private static Facts facts(String key) { Facts f = new Facts(); f.setKey(key); return f; }
    private static Holder tableOf(int n) {
        Holder holder = new Holder();
        Row[] rows = new Row[n]; List<Row> list = new ArrayList<>(n);
        for (int i = 0; i < n; i++) { rows[i] = new Row(); list.add(rows[i]); }
        holder.setRowArray(rows); holder.setRowList(list);
        return holder;
    }

    @Test public void plainFactRowsAreNeverReadWhateverTheirCount() {
        for (int n : new int[] {0, 10, 5000}) {
            Holder holder = tableOf(n); holder.setFacts(facts("k" + n));
            ROW_READS.set(0);
            MaterializedRolePerformers.bind(definitions(), new Object[] {holder, holder.getRowList()});
            assertEquals("rows read for n=" + n, 0, ROW_READS.get());
        }
        assertEquals(3, mapper.calls);
    }

    @Test public void bindCostDoesNotGrowWithTheArray() {
        Holder small = tableOf(100), big = tableOf(200_000);
        for (int i = 0; i < 200; i++) MaterializedRolePerformers.bind(definitions(), new Object[] {small}); // warm up
        long t0 = System.nanoTime();
        for (int i = 0; i < 200; i++) MaterializedRolePerformers.bind(definitions(), new Object[] {small});
        long smallNs = System.nanoTime() - t0;
        t0 = System.nanoTime();
        for (int i = 0; i < 200; i++) MaterializedRolePerformers.bind(definitions(), new Object[] {big});
        long bigNs = System.nanoTime() - t0;
        System.out.println("bind per call: 100 rows " + smallNs / 200 + " ns, 200000 rows " + bigNs / 200 + " ns");
        // linear growth would be 2000 times; a generous margin keeps the test stable on a busy machine
        assertTrue("small=" + smallNs + "ns big=" + bigNs + "ns", bigNs < 50 * smallNs + 50_000_000L);
    }

    @Test public void rolesAreStillReachedWhereverTheyAreHeld() {
        Holder holder = tableOf(50);
        Facts direct = facts("direct"), listed = facts("listed"), typedAsObject = facts("object"), deep = facts("deep");
        holder.setFacts(direct); holder.setFactsList(new ArrayList<>(List.of(listed))); holder.setAnything(typedAsObject);
        holder.getInner().setDeep(new Facts[] {deep});
        Map<Facts, A> performers = new IdentityHashMap<>();
        for (Facts f : List.of(direct, listed, typedAsObject, deep)) {
            A a = new A(); performers.put(f, a); RoleIdentityContext.attachPerformers(f, "Facts", a);
        }
        MaterializedRolePerformers.bind(definitions(), new Object[] {holder});
        assertEquals(4, mapper.calls);
        performers.forEach((f, a) -> assertEquals(f.getKey(), a.key));
    }

    @Test public void aRoleHeldByARawOrBareCollectionOrRootArrayIsReached() {
        Facts inRawList = facts("raw"), inArray = facts("array"), inRootList = facts("root");
        A a1 = new A(), a2 = new A(), a3 = new A();
        RoleIdentityContext.attachPerformers(inRawList, "Facts", a1); RoleIdentityContext.attachPerformers(inArray, "Facts", a2);
        RoleIdentityContext.attachPerformers(inRootList, "Facts", a3);
        Holder holder = new Holder();
        List<Object> raw = new ArrayList<>(); raw.add(inRawList);
        holder.setAnything(raw);
        MaterializedRolePerformers.bind(definitions(), new Object[] {holder, new Facts[] {inArray}, List.of(inRootList)});
        assertEquals("raw", a1.key); assertEquals("array", a2.key); assertEquals("root", a3.key);
    }

    @Test public void modifiedArrayElementsAreSeenByTheNextCall() {
        Holder holder = tableOf(20);
        Facts first = facts("first"); A performer = new A(); RoleIdentityContext.attachPerformers(first, "Facts", performer);
        holder.setFacts(first);
        MaterializedRolePerformers.bind(definitions(), new Object[] {holder});
        assertEquals("first", performer.key);
        // the calculate rewrites the table and the role's fact; the following bind maps the new state
        holder.getRowArray()[3].setA(7); holder.setRowList(new ArrayList<>(holder.getRowList().subList(0, 5))); first.setKey("second");
        MaterializedRolePerformers.bind(definitions(), new Object[] {holder});
        assertEquals("second", performer.key); assertEquals(2, mapper.calls);
        assertEquals(7, holder.getRowArray()[3].getA());
    }
}
