package com.servpp.lang.models;

import com.servpp.lang.models.app.NumericBinding;
import com.servpp.lang.models.app.expr.NumericJavaRenderer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * @author lidong@date 2023-11-01@version 1.0
 */
public class SppServiceCall extends ServiceBaseBody implements IServiceBodyStatement{
    public String sourceLocation;
    SppService callee;
    public record ReadKey(String path, String constant, String literalType) {
        public boolean literal() { return literalType != null; }
    }
    public record ReadKeyParent(String path, String type, SppClass model) { }
    public record BoundReadKey(String target, SppField field, SppLocalVar source, String value, String sourcePath,
                               List<ReadKeyParent> parents, boolean blank) {
        public String javaValue() {
            String expression = source instanceof SppConstant constant ? constant.getJavaValue() : value;
            String type = field.getType().getName();
            if ("char".equals(type) && !(source instanceof SppField)) return "String.valueOf(" + expression + ")";
            if (!NumericBinding.isNumeric(type)) return expression;
            if (!(source instanceof SppField)) {
                if (source != null || List.of("decimal", "BigDecimal", "BigInteger").contains(type)) {
                    expression = "new java.math.BigDecimal(\"" + numericLiteral() + "\")";
                }
                return NumericJavaRenderer.convertNumber(expression, new SppLocalVar(field.getType(), target), field);
            }
            if (field.getJavaType().equals(source.getJavaType())
                    && Objects.equals(field.getNumericAdapter(), source.getNumericAdapter())) return expression;
            return NumericJavaRenderer.convertNumber(expression, source, field);
        }

        public String numericLiteral() {
            return ReadKeyBindings.numericLiteral(source instanceof SppConstant constant ? constant.getLiteral() : value).toString();
        }
    }

    private boolean uniqueRead;
    private boolean primaryKeyCovered;
    private final java.util.Set<String> uniquePredicatePaths = new java.util.LinkedHashSet<>();
    public java.util.Set<String> getUniquePredicatePaths() { return uniquePredicatePaths; }
    private String uniqueCodeName;
    private String uniqueCodeJava = "\"PERSISTENCE_NOT_UNIQUE\"";
    public boolean isUniqueRead() { return uniqueRead; }
    public void setUniqueRead(boolean value) { uniqueRead = value; }
    public boolean isPrimaryKeyCovered() { return primaryKeyCovered; }
    public void setPrimaryKeyCovered(boolean value) { primaryKeyCovered = value; }
    public String getUniqueCodeName() { return uniqueCodeName; }
    public void setUniqueCodeName(String value) { uniqueCodeName = value; }
    public String getUniqueCodeJava() { return uniqueCodeJava; }
    public void setUniqueCodeJava(String value) { uniqueCodeJava = value; }

    private final List<ReadKey> readKeys = new ArrayList<>();
    private final List<BoundReadKey> boundReadKeys = new ArrayList<>();
    public List<ReadKey> getReadKeys() { return readKeys; }
    public List<BoundReadKey> getBoundReadKeys() { return boundReadKeys; }

    private final List<QuantumCallBound> quantumBounds = new ArrayList<>();
    public List<QuantumCallBound> getQuantumBounds() { return quantumBounds; }
    private boolean implicitArguments;
    boolean providerInputsBound;
    private int invocationOrdinal = -1;
    public int getInvocationOrdinal() { return invocationOrdinal; }
    public void setInvocationOrdinal(int value) { invocationOrdinal=value; }
    private boolean breaksTransaction;
    public boolean isBreaksTransaction() { return breaksTransaction; }
    public void setBreaksTransaction(boolean value) { breaksTransaction=value; }
    private String identityTarget;
    public boolean isImplicitArguments() { return implicitArguments; }
    public void setImplicitArguments(boolean value) { implicitArguments = value; }
    public String getIdentityTarget() { return identityTarget; }
    public void setIdentityTarget(String value) { identityTarget = value; }
    public java.util.List<IServiceBodyStatement> getGuardStatements() { return super.getSppServiceCallList(); }
    private String resultTarget;
    public String getResultTarget() { return resultTarget; }
    public void setResultTarget(String resultTarget) { this.resultTarget=resultTarget; }

    /**
     * For generate call parameter in mustache
     */
    Map<String, SppParameter> sppParameterHashMap = new HashMap<>();
    List<SppParameter> sppParameterList = new ArrayList<>();

    public List<SppParameter> getSppParameterList() {
        return sppParameterList;
    }

    public Object getExecuteCall() {
        return List.of();
    }

    public boolean getHasExecuteCall() {
        return false;
    }

    public List<IServiceBodyStatement> getExecuteCallList() {
        return List.of();
    }

    public List<ExecuteBlock> getExecuteGroup() {
        return List.of();
    }

    public Object getTransactionCall() {
        return List.of();
    }

    public boolean getHasTransactionCall() {
        return false;
    }

    public List<IServiceBodyStatement> getTransactionCallList() {
        return List.of();
    }

    public List<TransactionBlock> getTransactionGroup() {
        return List.of();
    }

    public String getParentUpperType() {
        if (getParent() instanceof LoopBlock loop) return loop.getParentUpperType();
        if (getParent() instanceof ExecuteBlock executeBlock) {
            return executeBlock.getUpperType();
        }
        return "";
    }

    public String addParameter(SppParameter parameter){
        String name = parameter.getName();
        if( sppParameterHashMap.get(name) != null)
            return "Duplicate parameter " + name;
        sppParameterHashMap.put(name,parameter);
        sppParameterList.add(parameter);
        return null;
    }

    public SppParameter getParameter(String name){
        return sppParameterHashMap.get(name);
    }
    private final java.util.Map<Integer, SharedPlayerBinding> sharedPlayerBindings = new java.util.LinkedHashMap<>();
    public java.util.Map<Integer, SharedPlayerBinding> getSharedPlayerBindings() { return sharedPlayerBindings; }

    public SppService getCallee() {
        return callee;
    }

    public void setCallee(SppService callee) {
        this.callee = callee;
    }

    @Override
    public String toString() {
        return "SppServiceCall{" +
                "callee="+(callee == null ? "identify" : callee.getFuncName())+
                ", sppParameterList=" + sppParameterList +
                '}';
    }

    @Override
    public ServiceBaseBody getParent() {
        return super.getParent();
    }

    @Override
    public void setParent(ServiceBaseBody parent) {
        super.setParent(parent);
    }
}
