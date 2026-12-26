package com.servpp.lang.models;

import com.servpp.lang.general.IConstance;
import com.servpp.lang.models.app.INamedObject;
import com.servpp.lang.models.app.SppFieldReference;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * @author lidong@date 2023-11-01@version 1.0
 */
public class SppClass extends SppCompilationUnit implements INamedObject {
    private com.servpp.lang.models.app.expr.IExpression retireCondition;
    public com.servpp.lang.models.app.expr.IExpression getRetireCondition() { return retireCondition; }
    public void setRetireCondition(com.servpp.lang.models.app.expr.IExpression condition) { retireCondition = condition; }

    private String documentation;
    public String getDocumentation() { return documentation; }
    public void setDocumentation(String value) { documentation = value; }

    private boolean systemBuiltin;
    public boolean isSystemBuiltin() { return systemBuiltin; }
    public void setSystemBuiltin(boolean value) { systemBuiltin = value; }
    private boolean storageOwnershipResolved;
    public boolean isStorageOwnershipResolved() { return storageOwnershipResolved; }
    public void setStorageOwnershipResolved(boolean resolved) { storageOwnershipResolved = resolved; }
    private String referenceSource;
    private com.servpp.lang.general.IConstance.CompilationUnitType referenceSourceKind;
    public com.servpp.lang.general.IConstance.CompilationUnitType getReferenceSourceKind() { return referenceSourceKind; }
    public void setReferenceSourceKind(com.servpp.lang.general.IConstance.CompilationUnitType kind) { referenceSourceKind = kind; }
    public String getReferenceSource() { return referenceSource; }
    public void setReferenceSource(String source) { referenceSource = source; }
    private java.util.List<String> identityPaths = java.util.List.of();
    public java.util.List<String> getIdentityPaths() { return identityPaths; }
    public void setIdentityPaths(java.util.List<String> paths) { identityPaths = java.util.List.copyOf(paths); }


    Map<String, SppField> sppFieldMap = new HashMap<>();
    List<SppField> sppFieldList = new ArrayList<>();

    private SppField instance;

    public SppClass(String name) {
        super(name);
    }

    public String getQualifiedInstName() {
        return instance.getQualifiedInstName();
    }

    public SppClass instance(SppField inst, SppDomain sppDomain){
        return instance(inst, sppDomain, new HashMap<>());
    }

    private SppClass instance(SppField inst, SppDomain sppDomain, Map<String, SppClass> visiting){
        SppClass existing = visiting.get(getName());
        if (existing != null) {
            return existing;
        }
        SppClass ret = new SppClass(getName());
        visiting.put(getName(), ret);
        ret.copyFrom(this);
        ret.instance = inst;
        ret.sppFieldMap = new HashMap<>();
        ret.sppFieldList = new ArrayList<>();
        for(SppField field:sppFieldList){
            try {
                SppField newField = (SppField) field.clone();
                ret.addField(newField);

                SppFieldReference sppFieldReference = sppDomain.getSppFieldReference(field);
                if(sppFieldReference != null){
                    sppFieldReference.setSppField(newField);
                }
                if(newField.getType() instanceof SppClass){
                    SppClass cls = (SppClass) newField.getType();
                    newField.setType(cls.instance(newField, sppDomain, visiting));
                }
            } catch (CloneNotSupportedException e) {
                throw new RuntimeException(e);
            }
        }
        visiting.remove(getName());
        return ret;
    }
    public SppClass(String name, IConstance.CompilationUnitType type) {
        super(name);
        this.type = type;
    }

    public List<SppField> getSppFieldList() {
        return sppFieldList;
    }


    public Map<String, SppField> getSppFieldMap() {
        return sppFieldMap;
    }

    public String addField(SppField field){
//        if("QueryAccount".equals(getName()))
//            System.out.println(getName() +" add field "+ field.getName());
        String fieldName = field.getName();
        SppField theField = sppFieldMap.get(fieldName);
        if(  theField != null ) {
            if(type == IConstance.CompilationUnitType.scenario && theField.getType() == field.getType()){
                return null;
            }else
                return "Duplicate Field " + fieldName + " in class " + getName();
        }
        field.setIndex(sppFieldMap.size());
        sppFieldMap.put(fieldName,field);
        sppFieldList.add(field);
        field.setParent(this);
        return null;
    }

    private final java.util.Map<String, String> ownerCollections = new java.util.LinkedHashMap<>();
    /** Collection facts of the player that stay with the owner domain (name to "domain.Type"), not inherited by a played role. */
    public String ownerCollection(String name) { return ownerCollections.get(name); }
    public void addOwnerCollection(String name, String owner) { ownerCollections.put(name, owner); }

    private boolean roleFieldsFromTake;
    /** True while a fieldless role's facts are provisionally those of its first take, before APP names a player. */
    public boolean isRoleFieldsFromTake() { return roleFieldsFromTake; }
    public void setRoleFieldsFromTake(boolean value) { roleFieldsFromTake = value; }

    public void clearFields() {
        sppFieldMap.clear();
        sppFieldList.clear();
    }

    /** The field named {@code fieldName} on this class. A dotted name is not a field name and finds nothing. */
    public SppField getField(String fieldName) {
        SppField field = sppFieldMap.get(fieldName);
        if (field == null) for (SppField candidate : sppFieldList)
            if (candidate.isDefaultParticipantName() && com.servpp.lang.general.NameUtil.participantName(candidate.getType().getName(),candidate.getArrayDimension()).equals(fieldName)) return candidate;
        return field;
    }

    /**
     * The fields along an SPP graph path such as {@code slot.pieces} or {@code buyer.membershipNumber}: every step but
     * the last is a single-valued class field. {@code null} when a step is missing. A plain name gives one field.
     * Only callers that resolve SPP graph paths use this; APP declarations name fields with {@link #getField(String)}.
     */
    public java.util.List<SppField> fieldChain(String path) {
        var chain = new java.util.ArrayList<SppField>();
        SppClass owner = this;
        String[] steps = path.split("\\.", -1);
        for (int index = 0; index < steps.length; index++) {
            SppField field = owner == null ? null : owner.getField(steps[index]);
            if (field == null) return null;
            chain.add(field);
            if (index + 1 < steps.length) {
                if (field.getArrayDimension() != 0 || !(field.getType() instanceof SppClass next)) return null;
                owner = next;
            }
        }
        return java.util.List.copyOf(chain);
    }

    /** The last field of an SPP graph path (see {@link #fieldChain(String)}), or {@code null}. */
    public SppField getFieldPath(String path) {
        var chain = fieldChain(path);
        return chain == null ? null : chain.getLast();
    }

    public SppField getField(int index) {
        return sppFieldList.get(index);
    }

    @Override
    public String toString() {
        return "SppClass{" +
                "name='" + getName() + '\'' +
                ", type=" + type +
                ", sppFieldList=" + sppFieldList +
                '}';
    }

    @Override
    public boolean equals(Object obj) {
        boolean ret = super.equals(obj);

        if (obj instanceof SppClass){
            SppClass cls = (SppClass) obj;

            ret |= getName().equals(cls.getName());
        }
        return ret;
    }

    public void copyFrom(SppCompilationUnit sppCompilationUnit) {
        super.copyFrom(sppCompilationUnit);
        SppClass cls = (SppClass) sppCompilationUnit;
        documentation = cls.getDocumentation();
        retireCondition = cls.retireCondition;
        systemBuiltin = cls.systemBuiltin;
        storageOwnershipResolved = cls.storageOwnershipResolved;
        sppFieldMap = cls.sppFieldMap;
        sppFieldList = cls.sppFieldList;
    }

//    public String addMethod(SppMethod sppMethod){
//        String sppMethodName = sppMethod.getName();
//        if( methodMap.get(sppMethodName) != null)
//            return "Duplicate method " + sppMethodName + " in class " + name;
//        methodMap.put(sppMethodName,sppMethod);
//        return null;
//    }
//
//    public SppMethod getMethod(String methodName){
//        return methodMap.get(methodName);
//    }

    /**
     * True when this participant model lies on a cycle of its declared participant facts (singular or collection):
     * {@code Node { Node peer; }}, or {@code Agreement { Line[] lines; }} with {@code Line { Agreement deposit; }}. Only
     * such models can hold a reference cycle at run time; their generated copy keeps one identity map per copy.
     */
    public boolean onReferenceCycle() {
        return reaches(this, new java.util.HashSet<>());
    }

    /**
     * True when a cycle of declared participant facts can be reached from this model: it lies on one, or a fact of it
     * (singular or collection), transitively, does. Only values of such a model can hold a reference cycle at run time:
     * every reference between models is a declared participant fact (S++ has no untyped field, and a Role reaches the
     * participant that plays it through the storage identity, not through a fact), so a reference cycle at run time is a
     * cycle of declared fact types.
     */
    public boolean reachesReferenceCycle() {
        return reachesCycle(this, new java.util.HashSet<>());
    }

    private static boolean reachesCycle(SppClass from, java.util.Set<SppClass> seen) {
        if (!seen.add(from)) return false;
        if (from.onReferenceCycle()) return true;
        for (SppField field : from.getSppFieldList())
            if (field.getType() instanceof SppClass next && next.getType() != null && reachesCycle(next, seen)) return true;
        return false;
    }

    /** True when the model declares a participant fact (singular or collection): one copy of it can share an object. */
    public boolean holdsParticipants() {
        for (SppField field : getSppFieldList())
            if (field.getType() instanceof SppClass next && next.getType() != null) return true;
        return false;
    }

    private boolean reaches(SppClass from, java.util.Set<SppClass> seen) {
        for (SppField field : from.getSppFieldList()) {
            if (!(field.getType() instanceof SppClass next) || next.getType() == null) continue;
            if (next == this) return true;
            if (seen.add(next) && reaches(next, seen)) return true;
        }
        return false;
    }
}
