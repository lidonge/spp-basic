package com.servpp.service.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class FastBeanCopyTest {
    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();

    public enum Kind { A, B }

    public static class Leaf {
        private String name; private BigDecimal amount; private Integer count; private long total; private boolean flag; private Kind kind;
        public String getName() { return name; } public void setName(String value) { name = value; }
        public BigDecimal getAmount() { return amount; } public void setAmount(BigDecimal value) { amount = value; }
        public Integer getCount() { return count; } public void setCount(Integer value) { count = value; }
        public long getTotal() { return total; } public void setTotal(long value) { total = value; }
        public boolean isFlag() { return flag; } public void setFlag(boolean value) { flag = value; }
        public Kind getKind() { return kind; } public void setKind(Kind value) { kind = value; }
    }

    public static class Tree {
        private Leaf leaf; private List<Leaf> leaves; private Map<String, Leaf> byName; private List<Tree> children;
        public Leaf getLeaf() { return leaf; } public void setLeaf(Leaf value) { leaf = value; }
        public List<Leaf> getLeaves() { return leaves; } public void setLeaves(List<Leaf> value) { leaves = value; }
        public Map<String, Leaf> getByName() { return byName; } public void setByName(Map<String, Leaf> value) { byName = value; }
        public List<Tree> getChildren() { return children; } public void setChildren(List<Tree> value) { children = value; }
    }

    /** A getter without a setter: Jackson would reject it, so it is not a plain bean. */
    public static class ReadOnly { public String getId() { return "x"; } }
    public static class PublicField { public String id; }
    public static class Sub extends Leaf { }
    public static class Holder { private Leaf leaf; public Leaf getLeaf() { return leaf; } public void setLeaf(Leaf value) { leaf = value; } }

    private static Leaf leaf(String name) {
        Leaf leaf = new Leaf(); leaf.setName(name); leaf.setAmount(new BigDecimal("1.50")); leaf.setCount(7); leaf.setTotal(9L);
        leaf.setFlag(true); leaf.setKind(Kind.B); return leaf;
    }

    @Test public void copiesLikeTheJacksonRoundTrip() throws Exception {
        Tree tree = new Tree(); tree.setLeaf(leaf("a")); tree.setLeaves(new ArrayList<>(List.of(leaf("b"), leaf("c"))));
        Map<String, Leaf> byName = new LinkedHashMap<>(); byName.put("d", leaf("d")); byName.put("none", null); tree.setByName(byName);
        Tree child = new Tree(); child.setLeaf(leaf("e")); tree.setChildren(List.of(child));
        Tree fast = (Tree) FastBeanCopy.copy(tree);
        Tree reference = MAPPER.convertValue(tree, Tree.class);
        assertNotNull(fast);
        assertEquals(MAPPER.valueToTree(reference), MAPPER.valueToTree(fast));
        assertNotSame(tree.getLeaf(), fast.getLeaf());
        assertNotSame(tree.getLeaves().get(0), fast.getLeaves().get(0));
        assertNotSame(tree.getChildren().get(0), fast.getChildren().get(0));
        assertEquals(new BigDecimal("1.50"), fast.getLeaf().getAmount());
        assertEquals(Kind.B, fast.getLeaf().getKind());
        assertNull(fast.getByName().get("none"));
        assertNull(fast.getLeaves() == null ? null : (fast.getLeaves().size() == 2 ? null : "size"));
    }

    @Test public void nullPropertiesStayNull() {
        Tree fast = (Tree) FastBeanCopy.copy(new Tree());
        assertNotNull(fast);
        assertNull(fast.getLeaf()); assertNull(fast.getLeaves()); assertNull(fast.getByName()); assertNull(fast.getChildren());
    }

    @Test public void classesJacksonMustHandleAreLeftToIt() {
        assertNull(FastBeanCopy.copy(new ReadOnly()));
        assertNull(FastBeanCopy.copy(new PublicField()));
        assertNull(FastBeanCopy.copy("text"));
        assertNull(FastBeanCopy.copy(new ArrayList<>()));
    }

    @Test public void aSubclassInADeclaredSlotIsLeftToJackson() {
        Holder holder = new Holder(); holder.setLeaf(new Sub());
        assertNull(FastBeanCopy.copy(holder));
    }

    @Test public void participantCopiesUseItWithTheSameResult() {
        Tree tree = new Tree(); tree.setLeaf(leaf("a"));
        Tree copied = ParticipantCopies.copy(tree);
        assertNotSame(tree, copied);
        assertEquals("a", copied.getLeaf().getName());
        assertEquals(MAPPER.valueToTree(tree), MAPPER.valueToTree(copied));
    }
}
