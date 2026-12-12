package com.servpp.service.runtime;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class RolePerformerAlternativesTest {
    public static class A extends com.servpp.service.ngr.TestModel { String key; }
    public static class B extends com.servpp.service.ngr.TestModel { }
    public static class C extends com.servpp.service.ngr.TestModel { }
    public static class D extends com.servpp.service.ngr.TestModel { }
    public static class R1 extends com.servpp.service.ngr.TestModel { }
    public static class R2 extends com.servpp.service.ngr.TestModel { }
    public static class R extends com.servpp.service.ngr.TestModel {
        private R1 r1 = new R1(); private R2 r2 = new R2();
        public R1 getR1() { return r1; } public void setR1(R1 value) { r1 = value; }
        public R2 getR2() { return r2; } public void setR2(R2 value) { r2 = value; }
    }
    public static class Mapper extends com.servpp.service.ngr.TestMapping<R> {
        public Mapper() { super(R.class); }
        int calls;
        public void roleToEntity(R role, Map<String,Object> actors) { calls++; }
    }
    private List<MaterializedRolePerformers.Definition> definitions() {
        List<List<Class<?>>> branches = List.of(List.of(R1.class,R2.class,A.class),
                List.of(R1.class,R2.class,B.class),List.of(R1.class,R2.class,C.class,D.class),
                List.of(R1.class,R2.class,A.class,B.class));
        return branches.stream().map(branch -> new MaterializedRolePerformers.Definition(R.class,branch,new Mapper(),List.of(),branches)).toList();
    }
    @Test public void eachAlternativeRetainsCommonMembersWithoutCreatingOtherAlternatives() {
        for (int selected = 0; selected < 4; selected++) {
            var definitions = definitions(); R role = new R();
            Object[] selectedActors = switch (selected) {
                case 0 -> new Object[]{new A()}; case 1 -> new Object[]{new B()};
                case 2 -> new Object[]{new C(),new D()}; default -> new Object[]{new A(),new B()};
            };
            RoleIdentityContext.attachPerformers(role,"R",selectedActors);
            MaterializedRolePerformers.bind(definitions,new Object[]{role});
            var actors = RoleIdentityContext.performers(role,"R").orElseThrow();
            assertEquals(new HashSet<>(definitions.get(selected).entities()),actors.stream().map(Object::getClass).collect(java.util.stream.Collectors.toSet()));
            assertSame(role.getR1(),actors.stream().filter(R1.class::isInstance).findFirst().orElseThrow());
            for (int index = 0; index < definitions.size(); index++) {
                assertEquals(index == selected,MaterializedRolePerformers.isActive(definitions.get(index),role));
                assertEquals(index == selected ? 1 : 0,((Mapper)definitions.get(index).mapper()).calls);
            }
        }
    }
    @Test public void partialJointOrUnlistedCombinationCannotSelectAnAlternative() {
        R partial = new R(); RoleIdentityContext.attachPerformers(partial,"R",new C());
        assertThrows(IllegalStateException.class,() -> MaterializedRolePerformers.bind(definitions(),new Object[]{partial}));
        R mixed = new R(); RoleIdentityContext.attachPerformers(mixed,"R",new A(),new D());
        assertThrows(IllegalStateException.class,() -> MaterializedRolePerformers.bind(definitions(),new Object[]{mixed}));
    }
    @Test public void keyOnlyQueryDefersSelectionUntilStoredLinksAreLoaded() {
        R role = new R(); var definitions = definitions();
        MaterializedRolePerformers.bind(definitions,new Object[]{role});
        assertTrue(RoleIdentityContext.performers(role,"R").isEmpty());
        RoleIdentityContext.attachPerformers(role,"R",new B());
        assertFalse(MaterializedRolePerformers.isActive(definitions.get(0),role));
        assertTrue(MaterializedRolePerformers.isActive(definitions.get(1),role));
        ParticipantIdentity.confirm(role,true);
        ParticipantRoleQueries.complete(role,new ParticipantRoleQueries.Step("absent.findA",A.class,new String[0],definitions.get(0)));
        assertTrue(ParticipantIdentity.isIdentified(role));
        R unresolved = new R(); ParticipantIdentity.confirm(unresolved,true);
        var error = assertThrows(IllegalStateException.class,() -> ParticipantRoleQueries.complete(unresolved,
                new ParticipantRoleQueries.Step("absent.findA",A.class,new String[0],definitions.get(0))));
        assertTrue(error.getMessage().contains("ROLE_PERFORMER_VARIANT_INVALID"));
    }
    @Test public void hydratingStoredRoleFactsKeepsThePerformerTheRequestSupplied() {
        // take A as R; take B as R: the request supplies A only, then the stored role row (no stored links) is hydrated.
        R role = new R(); var request = new A();
        RoleIdentityContext.attachPerformers(role,"R",request);
        ParticipantFacts.hydrate(role,new R());
        assertEquals(List.of(request),RoleIdentityContext.performers(role,"R").orElseThrow());
        var definition = new MaterializedRolePerformers.Definition(R.class,List.of(B.class),new Mapper(),List.of(),
                List.of(List.of(A.class),List.of(B.class)));
        ParticipantIdentity.confirm(role,true);
        ParticipantRoleQueries.complete(role,new ParticipantRoleQueries.Step("absent.findB",B.class,new String[0],definition));
    }
    @Test public void takesSuppliedTogetherAreJointAndEachMaterializesItsOwnEntity() {
        // take A as R; take B as R (HistoryCashOffice pattern): both performers supplied activate both takes.
        var alternatives = List.<List<Class<?>>>of(List.of(A.class),List.of(B.class));
        var forA = new MaterializedRolePerformers.Definition(R.class,List.of(A.class),new Mapper(),List.of(),alternatives);
        var forB = new MaterializedRolePerformers.Definition(R.class,List.of(B.class),new Mapper(),List.of(),alternatives);
        R both = new R(); RoleIdentityContext.attachPerformers(both,"R",new A(),new B());
        assertTrue(MaterializedRolePerformers.isActive(forA,both)); assertTrue(MaterializedRolePerformers.isActive(forB,both));
        R one = new R(); RoleIdentityContext.attachPerformers(one,"R",new A());
        assertTrue(MaterializedRolePerformers.isActive(forA,one)); assertFalse(MaterializedRolePerformers.isActive(forB,one));
    }
    public static class Facts extends com.servpp.service.ngr.TestModel {
        private String key; public String getKey() { return key; } public void setKey(String value) { key = value; }
    }
    public static class FactsMapper extends com.servpp.service.ngr.TestMapping<Facts> {
        public FactsMapper() { super(Facts.class); }
        int calls;
        public void roleToEntity(Facts role, Map<String,Object> actors) { calls++; ((A)actors.get("A")).key = role.getKey(); }
    }
    @Test public void blankUnidentifiedRoleDoesNotBlankThePerformersItSharesWithOtherRoles() {
        // A role never found or filled (a skipped find) is bound to the request performer; materializing it would null that performer.
        var mapper = new FactsMapper();
        var definition = new MaterializedRolePerformers.Definition(Facts.class,List.of(A.class),mapper,List.of(),
                List.of(List.of(A.class),List.of(B.class)));
        A shared = new A(); shared.key = "001";
        Facts blank = new Facts(); RoleIdentityContext.attachPerformers(blank,"Facts",shared);
        MaterializedRolePerformers.bind(List.of(definition),new Object[]{blank});
        assertEquals("001",shared.key); assertEquals(0,mapper.calls);
        Facts filled = new Facts(); filled.setKey("002"); RoleIdentityContext.attachPerformers(filled,"Facts",shared);
        MaterializedRolePerformers.bind(List.of(definition),new Object[]{filled});
        assertEquals("002",shared.key); assertEquals(1,mapper.calls);
    }
}
