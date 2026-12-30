package com.networknt.review;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise only the shaded artifact in the child process, without the test classpath. */
class PackagedCliIT {
    private static final Path JAR = Path.of(System.getProperty("review.jar"));
    private static final String VERSION = System.getProperty("review.version");

    @TempDir Path dir;

    @Test
    void stockInputsAndVersionArePackaged() throws Exception {
        try (var jar = new JarFile(JAR.toFile())) {
            assertNull(jar.getEntry("review-version.txt"));
            for (String input : List.of("review-version.txt", "config.yml", "startup.yml", "server.yml",
                    "client.yaml", "server-schema.json", "client-schema.json")) {
                assertNotNull(jar.getEntry("META-INF/light-4j-review/" + input), input);
            }
        }
        String json = run(0, "--format", "json", "--target-version", VERSION, "--fail-on", "warning",
                "--require-complete");
        var report = Documents.JSON.readValue(json, Map.class);
        assertEquals(VERSION, report.get("frameworkVersion"));
        assertEquals("complete", report.get("coverage"));
        assertEquals(List.of(), report.get("findings"));
    }

    @Test
    void coverageGateAndRedactionSurviveShading() throws Exception {
        Files.writeString(dir.resolve("values.yml"), "CANARY: 10\nCANARY: 0");
        Files.writeString(dir.resolve("server.yml"), "enableHttp: true\nworkerThreads: ${CANARY}");
        Files.writeString(dir.resolve("client.yml"), "request: {isEnableHttp2: 'CRYPT:CANARY'}");
        String json = run(1, "--format", "json", "--require-complete");
        assertEquals("partial", Documents.JSON.readValue(json, Map.class).get("coverage"));
        assertTrue(json.contains("COV001"));
        assertTrue(json.contains("SRV101"));
        assertTrue(run(0, "--format", "text").contains("COV001"));
    }

    @Test
    void declaredProvidersAreNeverConstructed() throws Exception {
        String config = "configLoaderClass: CANARY\ndecryptorClass: CANARY\nallowDefaultValueEmpty: true";
        Path input = Files.writeString(dir.resolve("config.yml"), config);
        assertTrue(run(0, "--format", "text").contains("COV001"));
        assertEquals(config, Files.readString(input));
        assertTrue(run(2, "--target-version", "CANARY").contains("Review failed"));
    }

    private String run(int exit, String... args) throws Exception {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", JAR.toString(), "--modules", "server,client.request", "--config-dir", dir.toString()));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(dir.toFile());
        builder.environment().clear();
        // A deployment override must only be read from an explicit environment file.
        builder.environment().put("CLIENT_TIMEOUT", "CANARY");
        Path out = dir.resolve("out");
        Path err = dir.resolve("err");
        var process = builder.redirectOutput(out.toFile()).redirectError(err.toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS));
            assertEquals(exit, process.exitValue());
            assertTrue(Files.readString(err).isBlank());
            String result = Files.readString(out);
            assertFalse(result.contains("CANARY"));
            return result;
        } finally {
            process.destroyForcibly();
        }
    }
}
