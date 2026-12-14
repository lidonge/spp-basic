package com.servpp.service.cache;

import com.servpp.service.repository.TableOps;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.LinkedHashMap;

/**
 * A stored row as bytes for a shared server. The values of a row are plain JDBC values (numbers, text, dates, byte
 * arrays), so the JDK's own serialization of {@code java.*} classes carries them; reading refuses every other class.
 */
final class RowCodec {
    private static final ObjectInputFilter FILTER = ObjectInputFilter.Config.createFilter("java.**;!*");

    private RowCodec() { }

    static byte[] encode(TableOps.Row row) {
        var bytes = new ByteArrayOutputStream(256);
        try (var out = new ObjectOutputStream(bytes)) {
            out.writeObject(new Object[]{row.id(), row.revision(), new LinkedHashMap<>(row.columns())});
        } catch (IOException failure) { throw new IllegalStateException("Cannot encode a cached row", failure); }
        return bytes.toByteArray();
    }

    @SuppressWarnings("unchecked")
    static TableOps.Row decode(byte[] data) {
        try (var in = new ObjectInputStream(new ByteArrayInputStream(data))) {
            in.setObjectInputFilter(FILTER);
            var parts = (Object[]) in.readObject();
            return new TableOps.Row((String) parts[0], (String) parts[1], (java.util.Map<String, Object>) parts[2]);
        } catch (IOException | ClassNotFoundException | ClassCastException failure) {
            throw new IllegalStateException("Cannot decode a cached row", failure);
        }
    }
}
