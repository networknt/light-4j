/*
 * Copyright (c) 2016 Network New Technologies Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.networknt.utility;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

public class NioUtilsDeleteOldFilesTest {

    @Test
    public void testRegularFile(@TempDir Path tempDir) throws IOException {
        Path file = Files.writeString(tempDir.resolve("file.txt"), "content");
        Assertions.assertDoesNotThrow(() -> NioUtils.deleteOldFiles(file.toString(), 1));
        Assertions.assertEquals("content", Files.readString(file));
    }

    @Test
    public void testUnreadableDirectory(@TempDir Path tempDir) throws IOException {
        Assumptions.assumeTrue(Files.getFileStore(tempDir).supportsFileAttributeView("posix"));
        Path directory = Files.createDirectory(tempDir.resolve("unreadable"));
        Path file = Files.writeString(directory.resolve("file.txt"), "content");
        Files.setLastModifiedTime(file, FileTime.fromMillis(0));
        Set<PosixFilePermission> original = Files.getPosixFilePermissions(directory);
        try {
            Files.setPosixFilePermissions(directory, Set.of(
                    PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));
            Assumptions.assumeTrue(directory.toFile().isDirectory() && directory.toFile().listFiles() == null);
            Assertions.assertDoesNotThrow(() -> NioUtils.deleteOldFiles(directory.toString(), 1));
        } finally {
            Files.setPosixFilePermissions(directory, original);
        }
        Assertions.assertEquals("content", Files.readString(file));
    }

    @Test
    public void testValidAndMissingDirectories(@TempDir Path tempDir) throws IOException {
        Path oldFile = Files.writeString(tempDir.resolve("old.txt"), "old");
        Path recentFile = Files.writeString(tempDir.resolve("recent.txt"), "recent");
        Files.setLastModifiedTime(oldFile, FileTime.fromMillis(0));
        NioUtils.deleteOldFiles(tempDir.toString(), 60);
        Assertions.assertFalse(Files.exists(oldFile));
        Assertions.assertEquals("recent", Files.readString(recentFile));
        Path missing = tempDir.resolve("missing");
        Assertions.assertDoesNotThrow(() -> NioUtils.deleteOldFiles(missing.toString(), 60));
        Assertions.assertFalse(Files.exists(missing));
    }
}
