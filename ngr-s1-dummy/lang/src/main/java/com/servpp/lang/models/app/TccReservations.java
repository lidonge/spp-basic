package com.servpp.lang.models.app;

import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppField;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * APP {@code @reserved(field = "Entity.field", held = "COLUMN", incoming = "COLUMN")} on a table: the columns that hold
 * the amounts a two-phase (TCC) quantum store reserves for one quantum field. A deployment model declaration only (no
 * SPP syntax, open APP language); the TCC settlement implementation (spp-distributed) generates the field's
 * Try/Confirm/Cancel code from it.
 */
public final class TccReservations {
    public static final String ANNOTATION = "reserved";

    public record Reservation(AppTable table, SppClass entity, String field, String heldColumn, String incomingColumn) {
        public String attributeId() { return entity.getName() + "." + field; }
    }

    private TccReservations() { }

    public static List<Reservation> of(SppDomain domain) {
        List<Reservation> result = new ArrayList<>();
        for (var group : domain.getRuleBlock().getAppTables())
            for (AppTable table : group.getAppTableList()) {
                if (table.getAnnotations() == null || table.getEntity() == null) continue;
                for (AnnotationDefine annotation : table.getAnnotations()) {
                    if (annotation == null || !ANNOTATION.equals(annotation.getName())) continue;
                    String field = annotation.getParameters().getOrDefault("field", "").trim();
                    String name = field.contains(".") ? field.substring(field.indexOf('.') + 1) : field;
                    result.add(new Reservation(table, table.getEntity(), name,
                            trim(annotation.getParameters().get("held")), trim(annotation.getParameters().get("incoming"))));
                }
            }
        return result;
    }

    /** Declaration errors: the field must be a quantum field of the table's entity and every named column declared. */
    public static List<String> validate(SppDomain domain) {
        List<String> errors = new ArrayList<>();
        for (var group : domain.getRuleBlock().getAppTables())
            for (AppTable table : group.getAppTableList()) {
                if (table.getAnnotations() == null) continue;
                for (AnnotationDefine annotation : table.getAnnotations()) {
                    if (annotation == null || !ANNOTATION.equals(annotation.getName())) continue;
                    String prefix = domain.getName() + " table " + table.getName() + " @reserved: ";
                    String field = trim(annotation.getParameters().get("field"));
                    String held = trim(annotation.getParameters().get("held"));
                    if (field == null || held == null) { errors.add(prefix + "requires field and held"); continue; }
                    if (table.getEntity() == null) { errors.add(prefix + "the table maps no entity"); continue; }
                    String owner = field.contains(".") ? field.substring(0, field.indexOf('.')) : table.getEntity().getName();
                    String name = field.contains(".") ? field.substring(field.indexOf('.') + 1) : field;
                    SppField target = table.getEntity().getField(name);
                    if (!owner.equals(table.getEntity().getName()) || target == null || !target.isQuantum())
                        errors.add(prefix + field + " is not a quantum field of " + table.getEntity().getName());
                    for (String column : new String[] {held, trim(annotation.getParameters().get("incoming"))})
                        if (column != null && table.getAppColumns().stream().noneMatch(c -> column.equalsIgnoreCase(c.getName())))
                            errors.add(prefix + "column " + column + " is not declared in table " + table.getName());
                }
            }
        return errors;
    }

    /** The reservation of a quantum attribute {@code Entity.field} in the domain, or null. */
    public static Reservation find(SppDomain domain, String attributeId) {
        for (Reservation reservation : of(domain))
            if (Objects.equals(reservation.attributeId(), attributeId)) return reservation;
        return null;
    }

    private static String trim(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
