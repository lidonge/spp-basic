package com.servpp.service.runtime;

import org.junit.Test;
import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;
import static org.junit.Assert.*;

public class BeanPropertiesTest {
    /** Shape of a generated model: accessors capitalise the first letter of the field. */
    public static class Holder {
        private java.math.BigDecimal xAmount;
        private int aB;
        private int URL;
        private String name;
        public java.math.BigDecimal getXAmount() { return xAmount; }
        public void setXAmount(java.math.BigDecimal value) { xAmount = value; }
        public int getAB() { return aB; }
        public void setAB(int value) { aB = value; }
        public int getURL() { return URL; }
        public void setURL(int value) { URL = value; }
        public String getName() { return name; }
        public void setName(String value) { name = value; }
    }

    @Test public void aSingleLowerCaseLetterPrefixKeepsTheFieldName() throws Exception {
        Set<String> names = new TreeSet<>();
        for (var property : BeanProperties.of(Holder.class)) names.add(property.getName());
        assertEquals(Set.of("URL", "aB", "name", "xAmount"), names);
        var amount = Arrays.stream(BeanProperties.of(Holder.class)).filter(p -> p.getName().equals("xAmount")).findFirst().orElseThrow();
        var holder = new Holder();
        amount.getWriteMethod().invoke(holder, new java.math.BigDecimal("1.5"));
        assertEquals(new java.math.BigDecimal("1.5"), amount.getReadMethod().invoke(holder));
    }
}
