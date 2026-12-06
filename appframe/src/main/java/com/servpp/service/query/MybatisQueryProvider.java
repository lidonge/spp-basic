package com.servpp.service.query;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.managed.ManagedTransactionFactory;
import org.apache.ibatis.type.JdbcType;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Query provider backed by MyBatis 3 mapper XML. The reference is {@code resource#statementId}; the resource
 * is read from the class path, then from the file system. Parameters are the service inputs by name
 * ({@code #{cursor.sequence}}); the aliases {@code result} and the row class's simple name are available
 * as {@code resultType}. SQL runs on the open business transaction's connection; this provider never commits.
 */
public final class MybatisQueryProvider implements QueryProvider {
    public static final String NAME = "mybatis";

    @Override public String name() { return NAME; }

    @Override
    public QueryExecutor bind(QueryBinding binding) {
        String reference = binding.reference();
        int hash = reference == null ? -1 : reference.lastIndexOf('#');
        if (hash <= 0 || hash == reference.length() - 1)
            throw new IllegalArgumentException("QUERY_REFERENCE: expected \"mapper.xml#statement\" but was " + reference);
        String resource = reference.substring(0, hash);
        String statement = reference.substring(hash + 1);
        Map<Class<?>, SqlSessionFactory> factories = new ConcurrentHashMap<>();
        return call -> {
            SqlSessionFactory factory = factories.computeIfAbsent(call.rowType(), type -> factory(resource, statement, type));
            return call.withConnection(connection -> {
                try (var session = factory.openSession(connection)) {
                    return session.selectList(statement, call.parameters());
                }
            });
        };
    }

    private static SqlSessionFactory factory(String resource, String statement, Class<?> rowType) {
        var properties = new Properties();
        properties.setProperty("closeConnection", "false");
        var transactions = new ManagedTransactionFactory();
        transactions.setProperties(properties);
        var configuration = new Configuration(new Environment("spp", transactions, new NoDataSource()));
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.setJdbcTypeForNull(JdbcType.NULL);
        configuration.getTypeAliasRegistry().registerAlias("result", rowType);
        configuration.getTypeAliasRegistry().registerAlias(rowType.getSimpleName(), rowType);
        try (InputStream in = open(resource, rowType)) {
            new XMLMapperBuilder(in, configuration, resource, configuration.getSqlFragments()).parse();
        } catch (IOException e) {
            throw new IllegalStateException("QUERY_MAPPER_UNREADABLE: " + resource, e);
        }
        if (!configuration.hasStatement(statement))
            throw new IllegalArgumentException("QUERY_STATEMENT_UNKNOWN: " + statement + " in " + resource);
        return new SqlSessionFactoryBuilder().build(configuration);
    }

    private static InputStream open(String resource, Class<?> rowType) throws IOException {
        for (ClassLoader loader : new ClassLoader[]{Thread.currentThread().getContextClassLoader(), rowType.getClassLoader(),
                MybatisQueryProvider.class.getClassLoader()}) {
            if (loader == null) continue;
            InputStream in = loader.getResourceAsStream(resource);
            if (in != null) return in;
        }
        Path file = Path.of(resource);
        if (Files.isRegularFile(file)) return Files.newInputStream(file);
        throw new IOException("Mapper resource not found: " + resource);
    }

    /** The transaction connection is supplied per call; no pooled source exists inside this provider. */
    private static final class NoDataSource implements javax.sql.DataSource {
        private static java.sql.SQLException unsupported() { return new java.sql.SQLException("Connection is supplied by the query call"); }
        @Override public java.sql.Connection getConnection() throws java.sql.SQLException { throw unsupported(); }
        @Override public java.sql.Connection getConnection(String u, String p) throws java.sql.SQLException { throw unsupported(); }
        @Override public java.io.PrintWriter getLogWriter() { return null; }
        @Override public void setLogWriter(java.io.PrintWriter out) { }
        @Override public void setLoginTimeout(int seconds) { }
        @Override public int getLoginTimeout() { return 0; }
        @Override public java.util.logging.Logger getParentLogger() { return java.util.logging.Logger.getGlobal(); }
        @Override public <T> T unwrap(Class<T> iface) throws java.sql.SQLException { throw unsupported(); }
        @Override public boolean isWrapperFor(Class<?> iface) { return false; }
    }
}
