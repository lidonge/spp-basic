package com.servpp.service.query;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.runtime.WireMappedEnum;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Maps a generated S++ enum to its stored code, the way the default repository persists it: a
 * {@link WireMappedEnum} is written as {@code getValue()} and read back through its Jackson decoder; a plain
 * Java enum uses its constant name.
 */
final class WireEnumTypeHandler<E> extends BaseTypeHandler<E> {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Class<E> type;

    WireEnumTypeHandler(Class<E> type) { this.type = type; }

    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, E value, JdbcType jdbcType) throws SQLException {
        statement.setString(index, value instanceof WireMappedEnum mapped ? mapped.getValue() : ((Enum<?>) value).name());
    }

    @Override public E getNullableResult(ResultSet rs, String column) throws SQLException { return decode(rs.getString(column)); }
    @Override public E getNullableResult(ResultSet rs, int index) throws SQLException { return decode(rs.getString(index)); }
    @Override public E getNullableResult(CallableStatement cs, int index) throws SQLException { return decode(cs.getString(index)); }

    private E decode(String code) {
        if (code == null) return null;
        if (WireMappedEnum.class.isAssignableFrom(type)) return MAPPER.convertValue(code, type);
        @SuppressWarnings({"unchecked", "rawtypes"})
        E value = (E) Enum.valueOf((Class<? extends Enum>) type, code);
        return value;
    }

    static boolean handles(Class<?> type) { return type.isEnum() || WireMappedEnum.class.isAssignableFrom(type); }
}
