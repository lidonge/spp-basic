import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

/** Reversible JDBC representation for ordinary text that can contain COBOL LOW-VALUES. */
public final class SppJdbcText extends BaseTypeHandler<String> {
    private static final char ZERO = '\uE000';
    private static final String ESCAPE = "\uE001";

    public static String encode(String value) {
        if (value == null) return null;
        return value.replace(ESCAPE, ESCAPE + "1").replace(String.valueOf(ZERO), ESCAPE + "0")
                .replace('\0', ZERO);
    }

    public static String decode(String value) {
        if (value == null) return null;
        return value.replace(ZERO, '\0').replace(ESCAPE + "0", String.valueOf(ZERO)).replace(ESCAPE + "1", ESCAPE);
    }

    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, String value, JdbcType type)
            throws SQLException {
        statement.setString(index, encode(value));
    }

    @Override
    public String getNullableResult(ResultSet rows, String column) throws SQLException {
        return decode(rows.getString(column));
    }

    @Override
    public String getNullableResult(ResultSet rows, int column) throws SQLException {
        return decode(rows.getString(column));
    }

    @Override
    public String getNullableResult(CallableStatement statement, int column) throws SQLException {
        return decode(statement.getString(column));
    }
}
