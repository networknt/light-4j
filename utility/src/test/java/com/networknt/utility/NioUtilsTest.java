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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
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
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;

/**
 * Created by steve on 12/07/17.
 */
public class NioUtilsTest {

    @Test
    public void testTempDir(@TempDir Path tempDir) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + tempDir,
                "-cp", System.getProperty("java.class.path"),
                TempDirProbe.class.getName())
                .redirectErrorStream(true)
                .start();
        try {
            Assertions.assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Temp directory probe timed out");
            Assertions.assertEquals(0, process.exitValue(),
                    new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            try (var files = Files.list(tempDir)) {
                Assertions.assertEquals(0, files.count(), "Temporary probe files remain");
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    public static class TempDirProbe {
        public static void main(String[] args) throws IOException {
            Path expected = Path.of(System.getProperty("java.io.tmpdir"));
            for (int i = 0; i < 3; i++) {
                Path actual = Path.of(NioUtils.getTempDir());
                try (var files = Files.list(expected)) { Assertions.assertEquals(0, files.count(), "Residue before exit"); }
                if (!expected.equals(actual)) {
                    throw new AssertionError("Unexpected temporary directory: " + actual);
                }
            }
        }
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

    @Test
    public void testArchiveLogMessages(@TempDir Path tempDir) throws IOException {
        Logger logger = (Logger) NioUtils.logger;
        Level originalLevel = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
        Path sourceDir = Files.createTempDirectory(Path.of("."), "nio-log-").getFileName();
        Path source = sourceDir.resolve("sample.txt");
        try {
            Files.writeString(source, "hello");
            Path archive = tempDir.resolve("data.zip");
            Path secondArchive = tempDir.resolve("directory.zip");
            Path destination = tempDir.resolve("out");
            NioUtils.create(archive.toString(), source.toString());
            NioUtils.create(secondArchive.toString(), sourceDir.toString());
            NioUtils.list(archive.toString());
            NioUtils.unzip(archive.toString(), destination.toString());

            String entryDir = "/" + sourceDir;
            String entry = entryDir + "/sample.txt";
            List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            Assertions.assertAll(
                    () -> Assertions.assertEquals(2L, messages.stream().filter(m -> m.equals("Creating directory " + entryDir)).count()),
                    () -> Assertions.assertFalse(messages.contains("Creating directory " + entryDir + "\n")),
                    () -> Assertions.assertTrue(messages.contains("Listing Archive:  " + archive)),
                    () -> Assertions.assertTrue(messages.stream().anyMatch(m -> m.startsWith("5  ") && m.endsWith("  " + entry))),
                    () -> Assertions.assertTrue(messages.contains("Creating directory " + destination.resolve(sourceDir))),
                    () -> Assertions.assertTrue(messages.contains("Extracting file " + entry + " to " + destination.resolve(source))),
                    () -> Assertions.assertEquals("hello", Files.readString(destination.resolve(source))));
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(originalLevel);
            appender.stop();
            Files.deleteIfExists(source);
            Files.deleteIfExists(sourceDir);
        }
    }

    @Test
    public void testDeleteOldFilesErrorLog(@TempDir Path tempDir) throws IOException {
        Path nonEmpty = Files.createDirectory(tempDir.resolve("non-empty"));
        Files.writeString(nonEmpty.resolve("sample.txt"), "hello");
        Files.setLastModifiedTime(nonEmpty, FileTime.fromMillis(0));
        Logger logger = (Logger) NioUtils.logger;
        Level originalLevel = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.ERROR);
        try {
            NioUtils.deleteOldFiles(tempDir.toString(), 1);
            Assertions.assertTrue(Files.exists(nonEmpty));
            Assertions.assertTrue(appender.list.stream().anyMatch(event ->
                    event.getLevel() == Level.ERROR &&
                            event.getFormattedMessage().equals("Unable to delete file " + nonEmpty)));
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(originalLevel);
            appender.stop();
        }
    }

}
