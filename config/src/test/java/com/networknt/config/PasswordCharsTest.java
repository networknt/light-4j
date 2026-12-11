package com.networknt.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class PasswordCharsTest {
    @Test
    void clearsOwnedCopyAfterSuccessfulKeyStoreLoadWithoutChangingConfiguration() {
        char[] configured = "password".toCharArray();
        char[] temporary;
        PasswordChars copy = PasswordChars.copyOf(configured);
        try (copy) {
            temporary = copy.value();
            assertNotSame(configured, temporary);
            assertNotNull(TlsUtil.loadKeyStore("client.keystore", temporary));
        }
        assertArrayEquals(new char[temporary.length], temporary);
        assertArrayEquals("password".toCharArray(), configured);
        assertThrows(IllegalStateException.class, copy::value);
    }

    @Test
    void clearsOwnedCopyWhenKeyStoreLoadFails() {
        char[] temporary;
        PasswordChars copy = PasswordChars.copyOf("wrong-password");
        temporary = copy.value();
        assertThrows(RuntimeException.class, () -> {
            try (copy) {
                TlsUtil.loadKeyStore("client.keystore", temporary);
            }
        });
        assertArrayEquals(new char[temporary.length], temporary);
        copy.close();
    }

    @Test
    void preservesNullPasswordSemantics() {
        try (PasswordChars copy = PasswordChars.copyOf((String) null)) {
            assertNull(copy.value());
        }
    }
    @Test
    void requiredPasswordsRejectNullButOptionalCopiesAllowIt() {
        assertThrows(NullPointerException.class, () -> PasswordChars.required(null));
        try (PasswordChars password = PasswordChars.required("value")) {
            assertArrayEquals("value".toCharArray(), password.value());
        }
    }

    @Test
    void filePasswordIsExactBoundedAndWiped(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("credential");
        Files.writeString(file, " leading-λ\n");
        char[] owned;
        try (PasswordChars password = PasswordChars.fromUtf8File(file.toString(), "test.setting")) {
            owned = password.value();
            assertArrayEquals(" leading-λ\n".toCharArray(), owned);
        }
        assertArrayEquals(new char[owned.length], owned);

        Files.write(file, new byte[]{(byte) 0xc3});
        assertThrows(IOException.class, () -> PasswordChars.fromUtf8File(file.toString(), "test.setting"));
        Files.writeString(file, "a".repeat(4096));
        try (PasswordChars password = PasswordChars.fromUtf8File(file.toString(), "test.setting")) {
            assertEquals(4096, password.value().length);
        }
        Files.writeString(file, "a".repeat(4097));
        assertThrows(IOException.class, () -> PasswordChars.fromUtf8File(file.toString(), "test.setting"));
    }
    @Test
    void rejectsNonRegularFileAndAcceptsSymlinkToRegularFile(@TempDir Path directory) throws IOException {
        IOException failure = assertThrows(IOException.class,
                () -> PasswordChars.fromUtf8File(directory.toString(), "test.setting"));
        assertTrue(failure.getMessage().contains("regular file"));
        assertFalse(failure.getMessage().contains(directory.toString()));

        Path secret = Files.writeString(directory.resolve("secret"), "test-password");
        Path link = directory.resolve("mounted-secret");
        try {
            Files.createSymbolicLink(link, secret.getFileName());
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException e) {
            org.junit.jupiter.api.Assumptions.abort("Symbolic links unavailable: " + e.getClass().getSimpleName());
        }
        try (PasswordChars password = PasswordChars.fromUtf8File(link.toString(), "test.setting")) {
            assertArrayEquals("test-password".toCharArray(), password.value());
        }
    }
}
