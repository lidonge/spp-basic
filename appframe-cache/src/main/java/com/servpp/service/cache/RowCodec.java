package com.servpp.service.cache;

import com.servpp.service.repository.TableOps;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A stored row as bytes for a shared server. The values of a row are plain JDBC values (numbers, text, dates, byte
 * arrays), so the JDK's own serialization of {@code java.*} classes carries them; reading refuses every other class.
 */
final class RowCodec {
    private static final ObjectInputFilter FILTER = ObjectInputFilter.Config.createFilter("java.**;!*");

    private RowCodec() { }

    static byte[] encode(TableOps.Row row) {
        return serialize(parts(row));
    }

    static byte[] encodeSnapshot(Collection<TableOps.Row> rows) {
        return serialize(rows.stream().map(RowCodec::parts).toArray(Object[][]::new));
    }

    private static Object[] parts(TableOps.Row row) {
        return new Object[]{row.id(), row.revision(), new LinkedHashMap<>(row.columns())};
    }

    private static byte[] serialize(Object value) {
        var bytes = new ByteArrayOutputStream(256);
        try (var out = new ObjectOutputStream(bytes)) {
            out.writeObject(value);
        } catch (IOException failure) { throw new IllegalStateException("Cannot encode a cached row", failure); }
        return bytes.toByteArray();
    }

    static TableOps.Row decode(byte[] data) {
        return row((Object[]) deserialize(data));
    }

    static Map<String, TableOps.Row> decodeSnapshot(byte[] data) {
        var rows = new LinkedHashMap<String, TableOps.Row>();
        for (var parts : (Object[][]) deserialize(data)) {
            var row = row(parts);
            rows.put(row.id(), row);
        }
        return Map.copyOf(rows);
    }

    @SuppressWarnings("unchecked")
    private static TableOps.Row row(Object[] parts) {
        return new TableOps.Row((String) parts[0], (String) parts[1], (Map<String, Object>) parts[2]);
    }

    private static Object deserialize(byte[] data) {
        try (var in = new ObjectInputStream(new ByteArrayInputStream(data))) {
            in.setObjectInputFilter(FILTER);
            return in.readObject();
        } catch (IOException | ClassNotFoundException failure) {
            throw new IllegalStateException("Cannot decode a cached row", failure);
        }
    }
}
