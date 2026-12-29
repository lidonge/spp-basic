package com.servpp.service.repository;

import static com.servpp.service.runtime.AppDdlCatalog.RoleStorage.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.runtime.AppDdlCatalog;
import com.servpp.service.runtime.RoleIdentityContext;
import java.sql.*;
import java.util.*;

/** APP-owned role identity links; performer business facts are never written here. */
public final class JdbcRoleRelationshipStore {
    private final AppDdlCatalog catalog;
    private final ObjectMapper mapper;
    private final java.util.function.Function<AppDdlCatalog.Performer, Object> performers;

    /** {@code performers} creates an empty performer of a business type (the generated table's {@code create()}). */
    public JdbcRoleRelationshipStore(AppDdlCatalog catalog, ObjectMapper mapper,
                                     java.util.function.Function<AppDdlCatalog.Performer, Object> performers) {
        this.performers = performers;
        this.catalog = catalog; this.mapper = mapper;
    }

    public static String column(String performer) { return "spp_performer_" + performer; }

    /** The performer-link table of role {@code type}, or null when the role keeps no links. */
    public String performerTable(String type) {
        var role = catalog.roleStorage().get(type);
        return role == null || role.performerTable().isBlank() ? null : role.performerTable();
    }

    /** Writes the role links of {@code value} on the caller's transaction connection. */
    public void save(Connection connection, String type, String identity, Object value) {
        var role = catalog.roleStorage().get(type);
        if (role == null) return;
        if (connection == null) throw new IllegalStateException("ROLE_STORAGE_NOT_ENLISTED");
        var actors = RoleIdentityContext.performers(value,type).orElse(List.of());
        Map<AppDdlCatalog.Performer,Map<String,Object>> links = new LinkedHashMap<>();
        for (var performer : role.performers()) {
            Object actor = performer.member().isBlank() ? null : ObjectPropertyAccess.read(value,performer.member());
            if (actor == null && performer.member().isBlank()) actor = actors.stream().filter(item -> item.getClass().getSimpleName().equals(performer.type())).findFirst().orElse(null);
            if (actor == null) continue;
            Map<String,Object> keys = new LinkedHashMap<>();
            RepositoryParticipantSnapshots.objectIdentity(actor,performer.type()).ifPresent(id -> keys.put("$identity",id));
            for (String path : performer.keys()) {
                if (path.startsWith("@")) continue;
                Object key = ObjectPropertyAccess.read(actor,path);
                if (key != null) putPath(keys,path,key);
            }
            if (keys.isEmpty()) continue;
            links.put(performer,keys);
        }
        var present = links.keySet().stream().map(AppDdlCatalog.Performer::slot).collect(java.util.stream.Collectors.toSet());
        if (!role.variants().isEmpty() && role.variants().stream().noneMatch(branch -> new HashSet<>(branch).equals(present)))
            throw new IllegalStateException("ROLE_PERFORMER_VARIANT_INVALID: " + type + " " + present);
        SharedReadCaches.written(connection, role.table());   // inline performer links are columns of the role row
        // A complete replacement prevents inactive alternatives from surviving a change of performer.
        if (!role.variants().isEmpty()) {
            if (!role.performerTable().isBlank()) delete(connection,type,identity);
            else try (PreparedStatement clear = connection.prepareStatement("update " + SqlIdentifiers.render(role.table()) + " set "
                    + role.performers().stream().map(actor -> SqlIdentifiers.render(column(actor.slot())) + "=null").collect(java.util.stream.Collectors.joining(","))
                    + " where " + SqlIdentifiers.render(role.primaryKey()) + "=?")) {
                clear.setString(1,identity); clear.executeUpdate();
            } catch (SQLException failure) { throw new IllegalStateException("ROLE_RELATIONSHIP_WRITE_FAILED",failure); }
        }
        for (var link : links.entrySet()) {
            var performer = link.getKey(); var keys = link.getValue();
            try {
                String json = mapper.writeValueAsString(keys);
                if (role.performerTable().isBlank()) {
                    try (PreparedStatement statement = connection.prepareStatement("update " + SqlIdentifiers.render(role.table()) + " set "
                            + SqlIdentifiers.render(column(performer.slot())) + "=? where " + SqlIdentifiers.render(role.primaryKey()) + "=?")) {
                        statement.setString(1,json); statement.setString(2,identity);
                        if (statement.executeUpdate() != 1) throw new IllegalStateException("ROLE_STORAGE_ROW_NOT_FOUND");
                    }
                } else {
                    try (PreparedStatement delete = connection.prepareStatement("delete from " + SqlIdentifiers.render(role.performerTable())
                            + " where " + ROLE_TYPE + "=? and " + ROLE_ID + "=? and " + PERFORMER_TYPE + "=?")) {
                        delete.setString(1,type); delete.setString(2,identity); delete.setString(3,performer.slot()); delete.executeUpdate();
                    }
                    try (PreparedStatement insert = connection.prepareStatement("insert into " + SqlIdentifiers.render(role.performerTable())
                            + "(" + ROLE_TYPE + "," + ROLE_ID + "," + PERFORMER_TYPE + "," + PERFORMER_KEY + ") values (?,?,?,?)")) {
                        insert.setString(1,type); insert.setString(2,identity); insert.setString(3,performer.slot()); insert.setString(4,json); insert.executeUpdate();
                    }
                }
            } catch (Exception failure) { throw new IllegalStateException("ROLE_RELATIONSHIP_WRITE_FAILED",failure); }
        }
    }

    /** Attaches the stored performers of a role, read on the caller's connection. */
    public void load(Connection connection, String type, String identity, Object target) {
        var role = catalog.roleStorage().get(type);
        if (role == null) return;
        try {
            {
                List<Object> actors = new ArrayList<>();
                for (var performer : role.performers()) {
                    String sql = role.performerTable().isBlank()
                            ? "select " + SqlIdentifiers.render(column(performer.slot())) + " from " + SqlIdentifiers.render(role.table()) + " where " + SqlIdentifiers.render(role.primaryKey()) + "=?"
                            : "select " + PERFORMER_KEY + " from " + SqlIdentifiers.render(role.performerTable()) + " where " + ROLE_TYPE + "=? and " + ROLE_ID + "=? and " + PERFORMER_TYPE + "=?";
                    try (PreparedStatement statement = connection.prepareStatement(sql)) {
                        if (role.performerTable().isBlank()) statement.setString(1,identity);
                        else { statement.setString(1,type); statement.setString(2,identity); statement.setString(3,performer.slot()); }
                        try (ResultSet rows = statement.executeQuery()) {
                            if (rows.next() && rows.getString(1) != null) actors.add(attach(target,role,performer,rows.getString(1)));
                        }
                    }
                }
                RoleIdentityContext.attachPerformers(target,role.type(),actors.toArray());
            }
        } catch (SQLException failure) { throw new IllegalStateException("ROLE_RELATIONSHIP_READ_FAILED",failure); }
    }

    void loadMapped(String type, Map<String,Object> columns, Object target) {
        var role = catalog.roleStorage().get(type);
        if (role == null) return;
        List<Object> actors = new ArrayList<>();
        for (var performer : role.performers()) {
            String key = (String)columns.get(column(performer.slot()));
            if (key != null) actors.add(attach(target, role, performer, key));
        }
        RoleIdentityContext.attachPerformers(target, type, actors.toArray());
    }

    private Object attach(Object target, AppDdlCatalog.RoleStorage role, AppDdlCatalog.Performer performer, String json) {
        try {
            Map<String,Object> facts = mapper.readerFor(new TypeReference<Map<String,Object>>() { })
                    .with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readValue(json);
            String identity = (String)facts.remove("$identity");
            Object actor = performer.member().isBlank() ? null : ObjectPropertyAccess.read(target,performer.member());
            if (actor == null) actor = performer.member().isBlank() ? performers.apply(performer)
                    : com.servpp.service.ngr.ModelFacts.newNested(target, performer.member());
            if (actor == null) throw new IllegalStateException("ROLE_PERFORMER_TYPE_UNKNOWN: " + performer.type());
            mapper.readerForUpdating(actor).readValue(mapper.writeValueAsString(facts));
            if (identity != null) RepositoryParticipantSnapshots.attachIdentity(actor,performer.type(),identity);
            if (!performer.member().isBlank()) {
                com.servpp.service.ngr.ModelFacts.writeDeclared(target, performer.member(), actor);
            }
            return actor;
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("ROLE_RELATIONSHIP_HYDRATION_FAILED",failure);
        }
    }

    public void delete(Connection connection, String type, String identity) {
        var role = catalog.roleStorage().get(type);
        if (role == null || role.performerTable().isBlank()) return;
        if (connection == null) throw new IllegalStateException("ROLE_STORAGE_NOT_ENLISTED");
        try (PreparedStatement statement = connection.prepareStatement("delete from " + SqlIdentifiers.render(role.performerTable()) + " where " + ROLE_TYPE + "=? and " + ROLE_ID + "=?")) {
            statement.setString(1,type); statement.setString(2,identity); statement.executeUpdate();
        } catch (SQLException failure) { throw new IllegalStateException("ROLE_RELATIONSHIP_DELETE_FAILED",failure); }
    }

    private static void putPath(Map<String,Object> target, String path, Object value) {
        String[] names = path.split("\\."); Map<String,Object> current = target;
        for (int i=0;i<names.length-1;i++) current = (Map<String,Object>)current.computeIfAbsent(names[i],ignored -> new LinkedHashMap<>());
        current.put(names[names.length-1],value);
    }
}
