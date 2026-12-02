package com.servpp.lang.models;

import com.servpp.lang.antlr.SppParser;
import com.servpp.lang.general.IConstance.CompilationUnitType;
import com.servpp.lang.general.IConstance.ServiceType;
import com.servpp.lang.general.expr.BusinessCalculationCompiler;
import com.servpp.lang.models.app.expr.IJavaStatement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Resolves a provider-filled role into ordinary calculation inputs and fact assignments. */
public final class RoleProviderUpdate {
    private final SppParser.RoleProvidersContext declaration;
    private List<String> errors;
    private List<SppLocalVar> parameters = List.of();
    private final Set<String> supplied = new LinkedHashSet<>();

    public RoleProviderUpdate(SppParser.RoleProvidersContext declaration) {
        this.declaration = declaration;
    }

    public List<SppLocalVar> parameters() { return parameters; }

    List<String> prepare(SppDomain domain, SppService service) {
        if (errors != null) return errors;
        errors = new ArrayList<>();
        var formals = service.getServiceBody().getSppLocalVarList();
        if (service.isDeclaredQuantumService() || (service.getServiceType() != ServiceType.calculate
                && (service.getServiceType() != ServiceType.update || !"update".equals(service.getPersistenceOperation())))
                || formals.size() != 1 || formals.getFirst().getArrayDimension() != 0
                || !(formals.getFirst().getType() instanceof SppClass role) || role.getType() != CompilationUnitType.role) {
            error(service, "by requires a calculate or update with one scalar role entrance");
            return errors;
        }
        var performer = formals.getFirst();
        var facts = new LinkedHashSet<String>();
        for (var field : role.getSppFieldList()) {
            if (!field.isQuantum() && !field.isSyntheticRolePerformer()) facts.add(field.getName());
        }
        var providers = new LinkedHashSet<SppClass>();
        var inputs = new ArrayList<SppLocalVar>();
        var assignments = new ArrayList<IJavaStatement>();
        String location = BusinessCalculationCompiler.sourceLocation(declaration.getStart());
        for (var clause : declaration.roleProvider()) {
            String typeName = clause.Identifier(0).getText();
            if (clause.Identifier().size() > 1) {
                for (var field : clause.Identifier().subList(1, clause.Identifier().size())) {
                    if (!facts.contains(field.getText())) error(service, "unknown own role fact " + field.getText());
                    else supply(service, field.getText());
                }
                continue;
            }
            if (!(domain.getSppClass(typeName) instanceof SppClass provider) || provider == role || !providers.add(provider)) {
                error(service, "unknown or repeated provider " + typeName);
                continue;
            }
            var mapper = domain.getMapsOfClass().values().stream().filter(SppRoleMapper.class::isInstance)
                    .map(SppRoleMapper.class::cast).filter(take -> !take.isAppPlay() && take.getRole() == role
                            && take.valueSource() == provider).findFirst().orElse(null);
            if (mapper == null) {
                error(service, "provider " + typeName + " requires a take to " + role.getName());
                continue;
            }
            String inputName = "sppProvider" + inputs.size();
            if (inputName.equals(performer.getName())) inputName += "Value";
            var input = new SppLocalVar(provider, inputName);
            inputs.add(input);
            mapper.valueFields().forEach((target, source) -> {
                supply(service, target.getName());
                assignments.add(BusinessCalculationCompiler.mappedAssignment(performer.getName() + "." + target.getName(),
                        BusinessCalculationCompiler.factReference(input.getName() + "." + source.getName()), location));
            });
            mapper.providerExpressions().forEach((target, expression) -> {
                if (!facts.contains(target)) {
                    error(service, "unknown provider role fact " + target);
                    return;
                }
                supply(service, target);
                try {
                    assignments.add(BusinessCalculationCompiler.mappedAssignment(performer.getName() + "." + target,
                            mapper.compileExpression(expression, domain, input.getName()), location));
                } catch (IllegalArgumentException failure) {
                    error(service, failure.getMessage());
                }
            });
        }
        facts.stream().filter(fact -> !supplied.contains(fact)).forEach(fact -> error(service, "unsupplied role fact " + fact));
        if (errors.isEmpty()) {
            parameters = List.copyOf(inputs);
            parameters.forEach(service::addLocalVar);
            service.setBusinessImplementation(assignments);
        }
        return errors;
    }

    public List<SppLocalVar> bindInputs(SppService owner, SppService target, List<String> diagnostics) {
        var bindings = new ArrayList<SppLocalVar>();
        for (var formal : parameters) {
            var matches = owner.getServiceBody().getSppLocalVarList().stream()
                    .filter(actual -> SharedPlayerBinding.exact(actual, formal)).toList();
            if (matches.size() == 1) bindings.add(matches.getFirst());
            else diagnostics.add("Missing or ambiguous provider " + formal.getType().getName() + " in "
                    + owner.getFuncName() + " calling " + target.getFuncName() + ".");
        }
        return bindings;
    }

    public boolean canWriteBack(SharedPlayerBinding binding) {
        return binding.fields().keySet().containsAll(supplied);
    }

    private void supply(SppService service, String name) {
        if (!supplied.add(name)) error(service, "role fact " + name + " supplied more than once");
    }

    private void error(SppService service, String message) {
        errors.add(BusinessCalculationCompiler.sourceLocation(declaration.getStart()) + " " + service.getFuncName() + ": " + message + ".");
    }
}
