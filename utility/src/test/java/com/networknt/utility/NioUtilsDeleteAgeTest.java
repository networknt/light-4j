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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

class NioUtilsDeleteAgeTest {

    @Test
    void testLargeRetentionDoesNotDeleteRecentFiles(@TempDir Path tempDir) throws IOException {
        Path file = Files.writeString(tempDir.resolve("recent.txt"), "content");
        NioUtils.deleteOldFiles(tempDir.toString(), Integer.MAX_VALUE);
        Assertions.assertEquals("content", Files.readString(file));
    }

    @Test
    void testNegativeRetentionDoesNotDeleteFiles(@TempDir Path tempDir) throws IOException {
        Path file = Files.writeString(tempDir.resolve("old.txt"), "content");
        Files.setLastModifiedTime(file, FileTime.fromMillis(0));
        NioUtils.deleteOldFiles(tempDir.toString(), -1);
        Assertions.assertEquals("content", Files.readString(file));
    }

    @Test
    void testPositiveAndZeroRetention(@TempDir Path tempDir) throws IOException {
        Path old = Files.writeString(tempDir.resolve("old.txt"), "old");
        Path recent = Files.writeString(tempDir.resolve("recent.txt"), "recent");
        Files.setLastModifiedTime(old, FileTime.fromMillis(0));
        NioUtils.deleteOldFiles(tempDir.toString(), 60);
        Assertions.assertFalse(Files.exists(old));
        Assertions.assertEquals("recent", Files.readString(recent));
        Files.setLastModifiedTime(recent, FileTime.fromMillis(0));
        NioUtils.deleteOldFiles(tempDir.toString(), 0);
        Assertions.assertFalse(Files.exists(recent));
    }
}
