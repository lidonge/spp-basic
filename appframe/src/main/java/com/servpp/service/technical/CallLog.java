package com.servpp.service.technical;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.zip.CRC32C;

import static java.nio.file.StandardOpenOption.*;

/** One writer per service. A call is identified by its offset, a completion by that offset as payload. */
final class CallLog implements AutoCloseable {
    private static final int MAGIC = 0x53505001;
    private static final int HEADER = 16;
    private static final int DONE = -Long.BYTES;
    private static final int MAX = 16 * 1024 * 1024;
    private final FileChannel file;
    private final FileLock lock;
    private final boolean sync;
    private boolean failed;

    CallLog(Path path, boolean sync) throws IOException {
        this.sync = sync;
        Path dir = path.toAbsolutePath().getParent();
        createDirectories(dir);
        file = FileChannel.open(path, CREATE, READ, WRITE);
        try {
            lock = file.tryLock();
            if (lock == null) throw new IOException("Call log already in use: " + path);
            if (sync) forceDirectory(dir);
        } catch (Throwable failure) {
            file.close();
            throw failure;
        }
    }

    private void createDirectories(Path dir) throws IOException {
        if (Files.isDirectory(dir)) return;
        createDirectories(dir.getParent());
        Files.createDirectories(dir);
        if (sync) forceDirectory(dir.getParent());
    }

    private static void forceDirectory(Path dir) throws IOException {
        try (var channel = FileChannel.open(dir, READ)) { channel.force(true); }
    }

    Set<Long> recover() throws IOException {
        var pending = new LinkedHashSet<Long>();
        long offset = 0;
        while (offset < file.size()) {
            var header = ByteBuffer.allocate(HEADER);
            if (!read(offset, header)) break;
            int size = size(header);
            if (file.size() - offset - HEADER < Math.abs(size)) break;
            byte[] data = payload(offset, size, header.getInt());
            if (size == DONE) {
                if (!pending.remove(ByteBuffer.wrap(data).getLong()))
                    throw new IOException("Unknown call completion at " + offset);
            } else pending.add(offset);
            offset += HEADER + data.length;
        }
        // Only an incomplete final frame can be discarded. Corruption fails startup.
        file.truncate(pending.isEmpty() ? 0 : offset);
        if (sync) file.force(true);
        return pending;
    }

    private static int size(ByteBuffer header) throws IOException {
        int magic = header.getInt(), size = header.getInt();
        if (magic != MAGIC || header.getInt() != ~size || size != DONE && (size <= 0 || size > MAX))
            throw new IOException("Invalid call log frame");
        return size;
    }

    private boolean read(long offset, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining())
            if (file.read(buffer, offset + buffer.position()) < 0) return false;
        buffer.flip();
        return true;
    }

    private byte[] payload(long offset, int size, int expected) throws IOException {
        var buffer = ByteBuffer.allocate(Math.abs(size));
        if (!read(offset + HEADER, buffer) || checksum(buffer.array()) != expected)
            throw new IOException("Damaged call log at " + offset);
        return buffer.array();
    }

    private static int checksum(byte[] bytes) {
        var crc = new CRC32C();
        crc.update(bytes);
        return (int) crc.getValue();
    }

    byte[] call(long offset) throws IOException {
        var header = ByteBuffer.allocate(HEADER);
        if (!read(offset, header)) throw new IOException("Missing call at " + offset);
        int size = size(header);
        if (size == DONE) throw new IOException("Expected call at " + offset);
        return payload(offset, size, header.getInt());
    }

    long append(byte[] data) throws IOException {
        if (data.length == 0 || data.length > MAX) throw new IOException("Invalid call size " + data.length);
        return append(data.length, data, sync);
    }

    void done(long offset, boolean idle) throws IOException {
        done(java.util.List.of(offset), idle);
    }

    void done(java.util.List<Long> offsets, boolean idle) throws IOException {
        // Losing a completion can only repeat an idempotent insert. Force once per batch.
        for (long offset : offsets)
            append(DONE, ByteBuffer.allocate(Long.BYTES).putLong(offset).array(), false);
        if (idle) file.truncate(0);
        if (sync) file.force(true);
    }

    // Serialized by the owner. Never append past a possibly torn frame.
    private long append(int size, byte[] data, boolean force) throws IOException {
        if (failed) throw new IOException("Call log requires recovery");
        var frame = ByteBuffer.allocate(HEADER + data.length);
        frame.putInt(MAGIC).putInt(size).putInt(~size).putInt(checksum(data)).put(data).flip();
        long offset = file.size();
        try {
            file.position(offset);
            while (frame.hasRemaining()) file.write(frame);
            if (force) file.force(true);
            return offset;
        } catch (IOException failure) {
            failed = true;
            throw failure;
        }
    }

    @Override public void close() throws IOException {
        try (file) { lock.release(); }
    }
}
