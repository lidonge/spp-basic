package com.servpp.service.runtime;

import com.servpp.service.Service;
import com.servpp.service.server.DefaultServiceContainer;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ParticipantRoleSnapshotTest {
    public static class Product extends com.servpp.service.ngr.TestModel {
        private String code, name;
        public String getCode() { return code; }
        public void setCode(String value) { code = value; }
        public String getName() { return name; }
        public void setName(String value) { name = value; }
    }
    public static class Line extends com.servpp.service.ngr.TestModel {
        private String code, title, currentName;
        public String getCode() { return code; }
        public void setCode(String value) { code = value; }
        public String getTitle() { return title; }
        public void setTitle(String value) { title = value; }
        public String getCurrentName() { return currentName; }
        public void setCurrentName(String value) { currentName = value; }
    }
    public static class Mapper extends com.servpp.service.ngr.TestMapping<Line> {
        public Mapper() { super(Line.class, List.of(Product.class), List.of()); }
        public void roleToEntity(Line line, Map<String,Object> entities) {
            ((Product)entities.get("Product")).setCode(line.getCode());
        }
        public void entityToRole(Map<String,Object> entities, Line line) {
            Product product = (Product)entities.get("Product");
            line.setTitle(product.getName()); line.setCurrentName(product.getName());
        }
    }
    public interface Query extends Service { void findProduct(Product product); }
    public static class Provider implements Query, com.servpp.service.ngr.GeneratedCall { @SuppressWarnings("unchecked") @Override public void $call(Object[] a) { findProduct((Product) a[0]); } @Override public java.lang.reflect.Type[] $parameterTypes() { return new java.lang.reflect.Type[]{ Product.class }; }
        public String getName() { return "catalog.findProduct"; }
        public Object execute(Object... arguments) { findProduct((Product)arguments[0]); return null; }
        public void findProduct(Product product) {
            product.setName("Current name"); ParticipantIdentity.confirm(product, true);
        }
    }
    private void verify(String snapshot) {
        var container = DefaultServiceContainer.getInstance(); container.clear();
        container.registerService("catalog.findProduct", new Provider());
        try {
            Line line = new Line(); line.setCode("P1"); line.setTitle(snapshot);
            ParticipantIdentity.confirm(line, true);
            var step = new ParticipantRoleQueries.Step("catalog.findProduct", Product.class, new String[]{"code", "name"}, new Mapper(), List.of("title"));
            LocalDomainServices.executeScope(() -> ParticipantRoleQueries.complete(line, step));
            assertTrue(ParticipantIdentity.isIdentified(line));
            assertEquals(snapshot, line.getTitle());
            assertEquals("Current name", line.getCurrentName());
        } finally { container.clear(); }
    }
    @Test public void historicalValueSurvivesPerformerRefresh() { verify("Agreed name"); }
    @Test public void nullSnapshotIsNotSilentlyReconstructedFromToday() { verify(null); }
}
