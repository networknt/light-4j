package com.networknt.config;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;

/**
 * An owned temporary password copy. Use with try-with-resources and do not retain
 * value() beyond the scope. Closing does not erase the source String, a borrowed
 * configuration array, or copies retained by a security provider.
 */
public final class PasswordChars implements AutoCloseable {
    private final char[] value;
    private boolean closed;

    private PasswordChars(char[] value) {
        this.value = value;
    }

    /** Copies a required password while keeping nullable-password handling explicit. */
    public static PasswordChars required(String value) {
        return copyOf(Objects.requireNonNull(value, "Password is required"));
    }

    public static PasswordChars copyOf(String value) {
        return new PasswordChars(value == null ? null : value.toCharArray());
    }

    public static PasswordChars copyOf(char[] value) {
        return new PasswordChars(value == null ? null : value.clone());
    }

    /**
     * Reads an exact UTF-8 password from a file named by the given setting.
     * The returned buffer and decoder scratch space are owned by this class.
     */
    public static PasswordChars fromUtf8File(String file, String setting) throws IOException {
        final int maxBytes = 4096;
        if (file.isBlank()) throw new IOException("Empty TLS password file path for " + setting);
        Path path;
        try {
            path = Path.of(file).toRealPath();
        } catch (IOException | IllegalArgumentException | SecurityException e) {
            throw new IOException("Unable to resolve TLS password file for " + setting
                    + " (" + e.getClass().getSimpleName() + ")");
        }
        if (!Files.isRegularFile(path)) {
            throw new IOException("TLS password file must be a regular file for " + setting);
        }
        ByteBuffer bytes = ByteBuffer.allocateDirect(maxBytes + 1);
        char[] chars = new char[maxBytes];
        try {
            // A direct destination keeps password bytes out of the cached JDK read buffer.
            try (FileChannel channel = FileChannel.open(path)) {
                while (bytes.hasRemaining() && channel.read(bytes) != -1) {
                    // Read one extra byte to distinguish a full file from an oversized one.
                }
            } catch (IOException | IllegalArgumentException | SecurityException e) {
                throw new IOException("Unable to read TLS password file for " + setting
                        + " (" + e.getClass().getSimpleName() + ")");
            }
            if (bytes.position() > maxBytes) {
                throw new IOException("TLS password file exceeds " + maxBytes + " bytes for " + setting);
            }
            CharBuffer decoded = CharBuffer.wrap(chars);
            if (!StandardCharsets.UTF_8.newDecoder().decode(bytes.flip(), decoded, true).isUnderflow()) {
                throw new IOException("Invalid UTF-8 in TLS password file for " + setting);
            }
            return new PasswordChars(Arrays.copyOf(chars, decoded.position()));
        } finally {
            bytes.clear();
            while (bytes.hasRemaining()) bytes.put((byte) 0);
            Arrays.fill(chars, '\0');
        }
    }

    public char[] value() {
        if (closed) throw new IllegalStateException("Password copy is closed");
        return value;
    }

    @Override
    public void close() {
        if (value != null) Arrays.fill(value, '\0');
        closed = true;
    }
}
