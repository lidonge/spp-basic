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
            registerEnumHandlers(factory.getConfiguration(), call);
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
        configuration.setReturnInstanceForEmptyRow(true);
        configuration.getTypeAliasRegistry().registerAlias("result", rowType);
        configuration.getTypeAliasRegistry().registerAlias(rowType.getSimpleName(), rowType);
        registerEnumHandlers(configuration, rowType);
        try (InputStream in = open(resource, rowType)) {
            new XMLMapperBuilder(onlyStatement(in, statement), configuration, resource, configuration.getSqlFragments()).parse();
        } catch (IOException e) {
            throw new IllegalStateException("QUERY_MAPPER_UNREADABLE: " + resource, e);
        }
        if (!configuration.hasStatement(statement))
            throw new IllegalArgumentException("QUERY_STATEMENT_UNKNOWN: " + statement + " in " + resource);
        return new SqlSessionFactoryBuilder().build(configuration);
    }

    /**
     * Keeps sql fragments, result maps and the requested statement; other statements are dropped, so their
     * result types (other row classes, unknown aliases) neither resolve against nor break this binding's alias.
     */
    private static InputStream onlyStatement(InputStream in, String statement) throws IOException {
        try {
            var factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> new org.xml.sax.InputSource(new java.io.StringReader("")));
            var document = builder.parse(in);
            var children = document.getDocumentElement().getChildNodes();
            for (int i = children.getLength() - 1; i >= 0; i--) {
                var node = children.item(i);
                if (node instanceof org.w3c.dom.Element element
                        && java.util.Set.of("select", "insert", "update", "delete").contains(element.getTagName())
                        && !statement.equals(element.getAttribute("id")))
                    document.getDocumentElement().removeChild(node);
            }
            var out = new java.io.ByteArrayOutputStream();
            var transformer = javax.xml.transform.TransformerFactory.newInstance().newTransformer();
            transformer.setOutputProperty(javax.xml.transform.OutputKeys.DOCTYPE_PUBLIC, "-//mybatis.org//DTD Mapper 3.0//EN");
            transformer.setOutputProperty(javax.xml.transform.OutputKeys.DOCTYPE_SYSTEM, "http://mybatis.org/dtd/mybatis-3-mapper.dtd");
            transformer.transform(new javax.xml.transform.dom.DOMSource(document), new javax.xml.transform.stream.StreamResult(out));
            return new java.io.ByteArrayInputStream(out.toByteArray());
        } catch (Exception e) {
            throw new IOException("Mapper XML cannot be read: " + e.getMessage(), e);
        }
    }

    /** Enum-typed row properties and parameter properties are stored by code, not by constant name. */
    private static void registerEnumHandlers(Configuration configuration, QueryCall call) {
        registerEnumHandlers(configuration, call.rowType());
        for (Object value : call.parameters().values()) if (value != null) registerEnumHandlers(configuration, value.getClass());
    }

    private static void registerEnumHandlers(Configuration configuration, Class<?> type) {
        var registry = configuration.getTypeHandlerRegistry();
        if (WireEnumTypeHandler.handles(type)) { registerEnum(registry, type); return; }
        if (type.getName().startsWith("java.")) return;
        for (var method : type.getMethods())
            if (method.getParameterCount() == 1 && method.getName().startsWith("set") && WireEnumTypeHandler.handles(method.getParameterTypes()[0]))
                registerEnum(registry, method.getParameterTypes()[0]);
            else if (method.getParameterCount() == 0 && method.getName().startsWith("get") && WireEnumTypeHandler.handles(method.getReturnType()))
                registerEnum(registry, method.getReturnType());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void registerEnum(org.apache.ibatis.type.TypeHandlerRegistry registry, Class<?> type) {
        if (!(registry.getTypeHandler((Class) type) instanceof WireEnumTypeHandler)) registry.register((Class) type, new WireEnumTypeHandler(type));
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
