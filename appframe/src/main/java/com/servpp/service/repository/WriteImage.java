package com.servpp.service.repository;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;

/**
 * The stored state of one object as a SAGA stage found it before writing it (NGR, A-453): the rows of its table, its
 * stored snapshot and its role links ({@link RowImage}s), plus the same rows as the stage left them, read just before
 * the stage committed. Compensating the committed stage puts the "before" rows back on a transaction of their own, but
 * only while the rows are still exactly as the stage left them; otherwise someone has written them since and the
 * compensation fails (the outcome is then UNKNOWN, never a silent overwrite). No undo log: the images live in the
 * request only.
 */
public final class WriteImage {
    private final DataSource dataSource;
    private final String label;
    private final List<RowImage> before;
    private List<RowImage> after;

    public WriteImage(DataSource dataSource, String label, List<RowImage> before) {
        this.dataSource = dataSource;
        this.label = label;
        this.before = List.copyOf(before);
    }

    public DataSource dataSource() { return dataSource; }

    /** The object, {@code Type:id}. */
    public String label() { return label; }

    public List<RowImage> before() { return before; }

    /** Reads the rows as the stage leaves them, on the stage's connection just before it commits. */
    public void captureAfter(Connection connection) {
        List<RowImage> rows = new ArrayList<>(before.size());
        for (RowImage image : before) rows.add(image.reread(connection));
        after = rows;
    }

    /**
     * Puts the "before" rows back on {@code connection}: every part is first checked (locked) against the rows the stage
     * committed ({@code <mode>_COMPENSATION_CONFLICT} if they changed; mode SAGA or AT); deletions run child parts first,
     * restores parent parts first.
     */
    public void restore(Connection connection, String mode) throws SQLException {
        if (after == null) throw new IllegalStateException(mode + "_COMPENSATION_AFTER_IMAGE_MISSING: " + label);
        List<RowImage> current = new ArrayList<>(before.size());
        for (int i = 0; i < before.size(); i++) {
            RowImage now = before.get(i).reread(connection);
            if (!now.sameRows(after.get(i)))
                throw new IllegalStateException(mode + "_COMPENSATION_CONFLICT: " + label + " (" + before.get(i).table()
                        + ") changed after its stage committed");
            current.add(now);
        }
        for (int i = before.size() - 1; i >= 0; i--)
            if (before.get(i).rows().isEmpty() && !current.get(i).rows().isEmpty()) before.get(i).deleteAll(connection);
        for (int i = 0; i < before.size(); i++)
            if (!before.get(i).rows().isEmpty() && !before.get(i).sameRows(current.get(i))) before.get(i).putBack(connection, current.get(i));
    }
}
