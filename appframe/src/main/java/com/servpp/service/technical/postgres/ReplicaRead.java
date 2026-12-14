package com.servpp.service.technical.postgres;

import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.technical.ReadSource;
import com.servpp.service.technical.TechnicalInvocation;
import com.servpp.service.technical.TechnicalService;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.Set;

/** pgJDBC chooses a standby at physical connect time. One Hikari pool per deployment class loader. */
public final class ReplicaRead implements TechnicalService {
    private static final ReadSource REPLICAS = replicas();

    private static ReadSource replicas() {
        String file = System.getProperty("pgreplica.hikariConfig");
        if (file == null && ReplicaRead.class.getResource("/pgreplica.properties") == null) return ReadSource.primary();
        var config = new HikariConfig(file == null ? "/pgreplica.properties" : file);
        String url = config.getJdbcUrl();
        if (url == null || !url.startsWith("jdbc:postgresql:") || !url.matches(".*[?&]targetServerType=secondary(&.*)?"))
            throw new IllegalArgumentException("PostgreSQL replica URL requires targetServerType=secondary");
        config.setReadOnly(true);
        config.setInitializationFailTimeout(-1);
        return ReadSource.orPrimary(new HikariDataSource(config));
    }

    @Override public Set<Capability> capabilities() { return Set.of(Capability.SELECT_READ_SOURCE); }

    @Override public void handle(TechnicalInvocation event) {
        boolean transactional = DeclaredTransactionContext.currentMode() != null || !JdbcTransactionScope.currentConnections().isEmpty();
        event.call().useReadSource(transactional ? ReadSource.primary() : REPLICAS);
    }
}
