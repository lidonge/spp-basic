package com.servpp.service.ngr;

import static org.junit.Assert.assertEquals;

import com.fasterxml.jackson.databind.annotation.JsonAppend;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/** The reply cut on a marked class: the element rule at every depth, and writers that are not plain properties. */
public class CycleCutTest {
    private static final ObjectMapper JSON = CycleCut.on(new ObjectMapper());

    public static class Tree implements SppModel.ReachesCycle {
        private final String code;
        public Tree(String code) { this.code = code; }
        public String getCode() { return code; }
        private final List<List<Tree>> grid = new ArrayList<>();
        public List<List<Tree>> getGrid() { return grid; }
        private final Map<String, List<Tree>> byName = new LinkedHashMap<>();
        public Map<String, List<Tree>> getByName() { return byName; }
        private Tree[][] rows = new Tree[0][];
        public Tree[][] getRows() { return rows; }
        public void setRows(Tree[][] rows) { this.rows = rows; }
        private final List<Object> mixed = new ArrayList<>();
        public List<Object> getMixed() { return mixed; }
    }

    /** A marked class with an {@code @JsonAppend} attribute property: a virtual writer, which the cut leaves alone. */
    @JsonAppend(attrs = @JsonAppend.Attr("tag"))
    public static class Tagged implements SppModel.ReachesCycle {
        public String code = "t";
        public Tagged peer;
    }

    @Test public void anElementOnThePathIsLeftOutAtEveryDepth() throws Exception {
        var root = new Tree("r");
        var x = new Tree("x");
        root.getGrid().add(new ArrayList<>(List.of(root, x)));
        root.getGrid().add(new ArrayList<>(List.of(root)));
        root.getByName().put("k", new ArrayList<>(List.of(root, x)));
        root.getByName().put("m", new ArrayList<>(List.of(root)));
        root.setRows(new Tree[][] {{root, x}});
        root.getMixed().add(new ArrayList<>(List.of(root)));
        x.getGrid().add(new ArrayList<>(List.of(root, x)));
        String plain = "{\"code\":\"x\",\"grid\":[[]],\"byName\":{},\"rows\":[],\"mixed\":[]}";
        String written = JSON.writeValueAsString(root);
        assertEquals(JSON.readTree("{\"code\":\"r\",\"grid\":[[" + plain + "],[]],\"byName\":{\"k\":[" + plain + "],\"m\":[]},"
                + "\"rows\":[[" + plain + "]],\"mixed\":[[]]}"), JSON.readTree(written));
    }

    @Test public void aVirtualPropertyOfAMarkedClassIsWrittenAsBuilt() throws Exception {
        var node = new Tagged();
        node.peer = node;
        assertEquals(JSON.readTree("{\"code\":\"t\",\"tag\":\"v\"}"),
                JSON.readTree(JSON.writer().withAttribute("tag", "v").writeValueAsString(node)));
    }
}
