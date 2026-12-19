import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

public abstract class JsonColumnHandler<T> extends BaseTypeHandler<T> {
    private static final ObjectMapper JSON = storageMapper();

    private static ObjectMapper storageMapper() {
        var json = new ObjectMapper().findAndRegisterModules();
        // SPP_STORAGE_MIXINS
        return json;
    }

    private abstract static class StorageIdentity {
        @com.fasterxml.jackson.annotation.JsonIgnore(false)
        @com.fasterxml.jackson.annotation.JsonProperty("$sppStorageIdentity")
        abstract String getSppStorageIdentity();

        @com.fasterxml.jackson.annotation.JsonProperty("$sppStorageIdentity")
        abstract void setSppStorageIdentity(String value);
    }
    private final JavaType type;

    protected JsonColumnHandler(Class<?> model, boolean collection) {
        var types = JSON.getTypeFactory();
        this.type = collection ? types.constructCollectionType(java.util.List.class, model) : types.constructType(model);
    }

    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, T value, JdbcType jdbcType) throws SQLException {
        try {
            statement.setString(index, JSON.writeValueAsString(value));
        } catch (JsonProcessingException invalid) {
            throw new SQLException("Cannot serialize a stored participant", invalid);
        }
    }

    @Override
    public T getNullableResult(ResultSet result, String column) throws SQLException {
        return decode(result.getString(column));
    }

    @Override
    public T getNullableResult(ResultSet result, int column) throws SQLException {
        return decode(result.getString(column));
    }

    @Override
    public T getNullableResult(CallableStatement result, int column) throws SQLException {
        return decode(result.getString(column));
    }

    private T decode(String value) throws SQLException {
        try {
            return value == null ? null : JSON.readValue(value, type);
        } catch (JsonProcessingException invalid) {
            throw new SQLException("Cannot deserialize a stored participant", invalid);
        }
    }

    /** Decodes the same stored value when it was returned by a JDBC insert. */
    public final T decodeInserted(String value) {
        try {
            return decode(value);
        } catch (SQLException invalid) {
            throw new org.apache.ibatis.type.TypeException(invalid.getMessage(), invalid);
        }
    }
}
