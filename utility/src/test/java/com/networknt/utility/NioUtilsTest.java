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
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.zip.ZipFile;

/**
 * Created by steve on 12/07/17.
 */
public class NioUtilsTest {

    @Test
    public void testTempDir() {
        String tempDir = NioUtils.getTempDir();
        System.out.println("tempDir = " + tempDir);
    }

    @Test
    public void testList() throws IOException {
        URL url = Thread.currentThread().getContextClassLoader().getResource("rest.zip");
        NioUtils.list(url.getPath().toString().replace("/C:/","C:\\"));
    }

    @Test
    public void testUnzip() throws IOException {
        URL url = Thread.currentThread().getContextClassLoader().getResource("rest.zip");
        NioUtils.unzip(url.getPath().toString().replace("/C:/","C:\\"), NioUtils.getTempDir());
    }

    @Test
    public void testToByteBuffer1() {
        String s = "こんにちは";
        ByteBuffer bb = NioUtils.toByteBuffer(s);
        String n = new String(bb.array(), StandardCharsets.UTF_8);
        Assertions.assertEquals(s, n);
    }

    @Test
    public void testToByteBuffer2() {
        String s = "obufscate thdé alphebat and yolo!!";
        ByteBuffer bb = NioUtils.toByteBuffer(s);
        String n = new String(bb.array(), StandardCharsets.UTF_8);
        Assertions.assertEquals(s, n);
    }

    @Test
    public void testCreateArchiveInWorkingDirectory() throws IOException {
        Path archive = Files.createTempFile(Path.of("."), "nio-utils-", ".zip").getFileName();
        try {
            Files.delete(archive);
            NioUtils.create(archive.toString());
            try (ZipFile zip = new ZipFile(archive.toFile())) {
                Assertions.assertEquals(0, zip.size());
            }
            NioUtils.list(archive.toString());
        } finally {
            Files.deleteIfExists(archive);
        }
    }

    @Test
    public void testArchivePathWithSpecialCharacters(@TempDir Path tempDir) throws IOException {
        Path archive = tempDir.resolve("archive space # %.zip");
        NioUtils.create(archive.toString());
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            Assertions.assertEquals(0, zip.size());
        }
        NioUtils.list(archive.toString());
        Path destination = tempDir.resolve("extracted");
        NioUtils.unzip(archive.toString(), destination.toString());
        Assertions.assertTrue(Files.isDirectory(destination));
    }

    @Test
    public void testArchiveRoundTripUnderBangDirectory(@TempDir Path tempDir) throws IOException {
        Path archive = tempDir.resolve("archive!").resolve("data.zip");
        Path source = Files.createTempFile(Path.of("."), "nio-roundtrip-", ".txt").getFileName();
        try {
            Files.writeString(source, "first");
            NioUtils.create(archive.toString(), source.toString());
            Assertions.assertTrue(Files.isRegularFile(archive));
            Assertions.assertFalse(Files.exists(tempDir.resolve("archive")));
            Files.writeString(source, "updated");
            NioUtils.create(archive.toString(), source.toString());
            Path destination = tempDir.resolve("out");
            NioUtils.unzip(archive.toString(), destination.toString());
            Assertions.assertEquals("updated", Files.readString(destination.resolve(source)));
        } finally {
            Files.deleteIfExists(source);
        }
    }

    @Test
    public void testListMissingArchiveDoesNotCreateParent(@TempDir Path tempDir) {
        Path parent = tempDir.resolve("missing").resolve("nested");
        Path archive = parent.resolve("data.zip");
        Assertions.assertThrows(NoSuchFileException.class, () -> NioUtils.list(archive.toString()));
        Assertions.assertFalse(Files.exists(tempDir.resolve("missing")));
    }

    @Test
    public void testUnzipMissingArchiveDoesNotCreateDirectories(@TempDir Path tempDir) {
        Path parent = tempDir.resolve("missing").resolve("nested");
        Path archive = parent.resolve("data.zip");
        Path destination = tempDir.resolve("output").resolve("nested");
        Assertions.assertThrows(NoSuchFileException.class,
                () -> NioUtils.unzip(archive.toString(), destination.toString()));
        Assertions.assertAll(
                () -> Assertions.assertFalse(Files.exists(tempDir.resolve("missing"))),
                () -> Assertions.assertFalse(Files.exists(tempDir.resolve("output"))));
    }

}
