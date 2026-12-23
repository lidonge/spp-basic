package com.servpp.service.ngr;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import com.servpp.calc.RingList;
import com.servpp.service.runtime.WireMappedEnum;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

/**
 * Identity of restored members (native-fail-restore C11) and the value types a participant snapshot meets (C12): a
 * restore puts the ORIGINAL objects back, in place, whatever happened to the collections that held them.
 */
public class ArgumentRestoreTest {
    public static class Line extends TestModel { public String code; public Integer quantity; }
    public static class Order extends TestModel {
        public String state; public Line line; public List<Line> lines = new ArrayList<>();
        public List<Line> ring = new RingList<>(); public Line[] slots; public Map<String, Line> byCode = new LinkedHashMap<>();
        public Set<Line> tagged = new LinkedHashSet<>();
    }

    private static Line line(String code, int quantity) {
        Line line = new Line(); line.code = code; line.quantity = quantity; return line;
    }

    @Test public void aListWhoseLengthChangedGetsItsOriginalMembersBack() {
        Order order = new Order();
        Line a = line("a", 1), b = line("b", 2);
        order.lines.add(a); order.lines.add(b);
        Runnable restore = ArgumentRestore.capture(order);
        order.lines.remove(a); order.lines.add(line("c", 3)); order.lines.add(line("d", 4));
        a.quantity = 9; b.quantity = 8;
        restore.run();
        assertEquals(2, order.lines.size());
        assertSame(a, order.lines.get(0));
        assertSame(b, order.lines.get(1));
        assertEquals(Integer.valueOf(1), a.quantity);
        assertEquals(Integer.valueOf(2), b.quantity);
    }

    public static class Queued extends TestModel { public List<Line> queue = new spp.lib.LinkedOrderedQueue<>(); }

    /** A LinkedOrderedQueue whose members changed in the failed transaction gets them back (clear() must not throw). */
    @Test public void aLinkedOrderedQueueWhoseMembersChangedGetsItsOriginalMembersBack() {
        Queued holder = new Queued();
        Line a = line("a", 1), b = line("b", 2);
        holder.queue.add(a); holder.queue.add(b);
        Runnable restore = ArgumentRestore.capture(holder);
        holder.queue.remove(a); holder.queue.add(line("c", 3));
        restore.run();
        assertEquals(2, holder.queue.size());
        assertSame(a, holder.queue.get(0));
        assertSame(b, holder.queue.get(1));
    }

    public static class Priced extends TestModel { public BigDecimal price; }
    public static class Book extends TestModel { public List<Priced> levels = new spp.lib.SteppedOrderedMap<>(); }

    private static Priced priced(String price) { Priced p = new Priced(); p.price = new BigDecimal(price); return p; }

    /** A SteppedOrderedMap whose members changed gets them back in key order (addAll used to throw "needs an order key"). */
    @Test public void aSteppedOrderedMapWhoseMembersChangedGetsItsOriginalMembersBack() {
        Book book = new Book();
        spp.lib.SteppedOrderedMap<Priced> map = (spp.lib.SteppedOrderedMap<Priced>) book.levels;
        Priced a = priced("1"), b = priced("2"), c = priced("0.5");
        java.util.function.Function<Priced, Object> key = p -> p.price;
        map.insertOrdered(a, key, true); map.insertOrdered(b, key, true);
        Runnable restore = ArgumentRestore.capture(book);
        map.removeIdentity(a); map.insertOrdered(c, key, true);
        restore.run();
        assertEquals(2, map.size());
        assertSame(a, map.get(0));
        assertSame(b, map.get(1));
        assertSame(a, map.findByKey(new BigDecimal("1"), key));
    }

    @Test public void aReorderedListOfTheSameLengthGetsItsMembersBackInTheirPlaces() {
        Order order = new Order();
        Line a = line("a", 1), b = line("b", 2);
        order.lines.add(a); order.lines.add(b);
        Runnable restore = ArgumentRestore.capture(order);
        order.lines.set(0, b); order.lines.set(1, a); a.quantity = 7;
        restore.run();
        assertSame(a, order.lines.get(0));
        assertSame(b, order.lines.get(1));
        // the facts stay with their own object (not copied from the member that used to sit at that index)
        assertEquals(Integer.valueOf(1), a.quantity);
        assertEquals(Integer.valueOf(2), b.quantity);
    }

    @Test public void anOrderedMemberRemovedRekeyedAndAddedBackIsRestoredInItsPlace() {
        Order order = new Order();
        Line one = line("1", 11), three = line("3", 33);
        RingList<Line> ring = (RingList<Line>) order.ring;
        ring.insertOrdered(one, l -> l.code, true); ring.insertOrdered(three, l -> l.code, true);
        Runnable restore = ArgumentRestore.capture(order);
        ring.removeIdentity(one); one.code = "7"; ring.insertOrdered(one, l -> l.code, true);
        assertSame(three, ring.get(0));
        restore.run();
        assertSame(ring, order.ring);
        assertEquals(2, ring.size());
        assertSame(one, ring.get(0));
        assertSame(three, ring.get(1));
        assertEquals("1", one.code);
        assertSame(one, ring.findByKey("1", l -> l.code));
        assertSame(one, ring.containsIdentity(one) ? one : null);
    }

    @Test public void aReplacedNestedObjectAndReplacedArrayMapAndSetMembersComeBackAsThemselves() {
        Order order = new Order();
        Line nested = line("n", 1), slot = line("s", 2), mapped = line("m", 3), tag = line("t", 4);
        order.line = nested; order.slots = new Line[]{slot}; order.byCode.put("m", mapped); order.tagged.add(tag);
        Runnable restore = ArgumentRestore.capture(order);
        order.line = line("x", 9); nested.quantity = 5;
        order.slots[0] = line("y", 9); slot.quantity = 6;
        order.byCode.put("m", line("z", 9)); order.byCode.put("extra", line("e", 9)); mapped.quantity = 7;
        order.tagged.clear(); order.tagged.add(line("w", 9)); tag.quantity = 8;
        restore.run();
        assertSame(nested, order.line);
        assertEquals(Integer.valueOf(1), nested.quantity);
        assertSame(slot, order.slots[0]);
        assertEquals(Integer.valueOf(2), slot.quantity);
        assertEquals(List.of("m"), new ArrayList<>(order.byCode.keySet()));
        assertSame(mapped, order.byCode.get("m"));
        assertEquals(Integer.valueOf(3), mapped.quantity);
        assertEquals(1, order.tagged.size());
        assertSame(tag, order.tagged.iterator().next());
        assertEquals(Integer.valueOf(4), tag.quantity);
    }

    @Test public void aRestoreCanRunTwiceAndNeverHandsOutItsSnapshot() {
        Order order = new Order();
        Line a = line("a", 1);
        order.lines.add(a);
        Runnable restore = ArgumentRestore.capture(order);
        order.lines.clear();
        restore.run();
        assertSame(a, order.lines.get(0));
        a.quantity = 5; order.lines.add(line("b", 2));
        restore.run();
        assertEquals(1, order.lines.size());
        assertSame(a, order.lines.get(0));
        assertEquals(Integer.valueOf(1), a.quantity);
    }

    enum Phase { OPEN, CLOSED }
    enum Coded implements WireMappedEnum { RED; public String getValue() { return "R"; } }

    /** Every value a generated model field can hold (S++ type table and the physical Java types APP can choose). */
    public static class Facts extends TestModel {
        public Integer i; public Long l; public BigDecimal d; public BigInteger big; public Double dbl; public Short s;
        public String text; public Boolean flag; public Character ch;
        public LocalDate date; public LocalDateTime dateTime; public OffsetDateTime offset; public Instant instant;
        public LocalTime time; public java.util.Date utilDate; public java.sql.Date sqlDate; public java.sql.Timestamp stamp;
        public java.util.UUID uuid; public Object token;
        public Phase phase; public Coded coded;
        public int[] ints; public long[] longs; public byte[] bytes; public boolean[] flags; public String[] texts;
        public BigDecimal[] amounts; public Phase[] phases;
        public List<String> names; public List<BigDecimal> values; public List<Phase> phaseList; public Map<String, Long> counts;
        public Facts nested; public List<Facts> children; public BigDecimal nullable;
    }

    @Test public void everyFieldTypeOfAGeneratedModelSnapshotsAndRestores() {
        Facts facts = new Facts();
        facts.i = 1; facts.l = 2L; facts.d = new BigDecimal("3.50"); facts.big = BigInteger.TEN; facts.dbl = 1.5; facts.s = 4;
        facts.text = "t"; facts.flag = true; facts.ch = 'c';
        facts.date = LocalDate.of(2026, 12, 22); facts.dateTime = facts.date.atStartOfDay();
        facts.offset = OffsetDateTime.of(facts.dateTime, ZoneOffset.UTC); facts.instant = Instant.EPOCH; facts.time = LocalTime.NOON;
        facts.utilDate = new java.util.Date(0); facts.sqlDate = java.sql.Date.valueOf(facts.date);
        facts.stamp = java.sql.Timestamp.valueOf(facts.dateTime); facts.uuid = java.util.UUID.randomUUID(); facts.token = new Object();
        facts.phase = Phase.OPEN; facts.coded = Coded.RED;
        facts.ints = new int[]{1, 2}; facts.longs = new long[]{3}; facts.bytes = new byte[]{4}; facts.flags = new boolean[]{true};
        facts.texts = new String[]{"a"}; facts.amounts = new BigDecimal[]{BigDecimal.ONE}; facts.phases = new Phase[]{Phase.OPEN};
        facts.names = new ArrayList<>(List.of("x")); facts.values = new ArrayList<>(List.of(BigDecimal.ONE));
        facts.phaseList = new ArrayList<>(List.of(Phase.OPEN)); facts.counts = new LinkedHashMap<>(Map.of("k", 1L));
        facts.nested = new Facts(); facts.nested.i = 7; facts.children = new ArrayList<>(List.of(new Facts()));
        Facts nested = facts.nested, child = facts.children.get(0);
        int[] ints = facts.ints;
        Object token = facts.token;
        java.util.Date utilDate = facts.utilDate;

        Runnable restore = ArgumentRestore.capture(facts);
        facts.i = 9; facts.l = 9L; facts.d = BigDecimal.ZERO; facts.text = "u"; facts.flag = false; facts.date = null;
        facts.phase = Phase.CLOSED; facts.coded = null; facts.token = new Object(); facts.utilDate = null;
        facts.ints[0] = 9; facts.texts[0] = "b"; facts.amounts[0] = BigDecimal.TEN; facts.names.add("y"); facts.values.clear();
        facts.counts.put("k", 9L); facts.nested.i = 9; facts.nested = null; facts.children.add(new Facts()); child.i = 9;
        facts.nullable = BigDecimal.ONE;
        restore.run();

        assertEquals(Integer.valueOf(1), facts.i); assertEquals(Long.valueOf(2), facts.l);
        assertEquals(new BigDecimal("3.50"), facts.d); assertEquals("t", facts.text); assertEquals(Boolean.TRUE, facts.flag);
        assertEquals(LocalDate.of(2026, 12, 22), facts.date); assertEquals(Phase.OPEN, facts.phase); assertSame(Coded.RED, facts.coded);
        assertSame(token, facts.token); assertSame(utilDate, facts.utilDate);
        assertSame(ints, facts.ints); assertArrayEquals(new int[]{1, 2}, facts.ints);
        assertArrayEquals(new String[]{"a"}, facts.texts); assertArrayEquals(new BigDecimal[]{BigDecimal.ONE}, facts.amounts);
        assertEquals(List.of("x"), facts.names); assertEquals(List.of(BigDecimal.ONE), facts.values);
        assertEquals(Map.of("k", 1L), facts.counts);
        assertSame(nested, facts.nested); assertEquals(Integer.valueOf(7), nested.i);
        assertEquals(1, facts.children.size()); assertSame(child, facts.children.get(0)); assertNull(child.i);
        assertNull(facts.nullable);
    }
}
