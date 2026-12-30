package com.networknt.review;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ConfigReviewerTest {
    @TempDir Path dir;

    private Path write(String name, String content) throws IOException {
        return Files.writeString(dir.resolve(name), content);
    }

    private ReviewReport review(String... modules) throws IOException {
        return ConfigReviewer.review(new ReviewRequest(List.of(dir), List.of(), Set.of(modules),
                2, null, null, null));
    }

    private String cli(int code, String... args) {
        var bytes = new ByteArrayOutputStream();
        int actual = ReviewCli.run(args, new PrintStream(bytes));
        String output = bytes.toString(StandardCharsets.UTF_8);
        assertEquals(code, actual, output);
        assertFalse(output.contains("CANARY"));
        return output;
    }

    private static List<String> ids(ReviewReport report) {
        return report.findings().stream().map(ReviewReport.Finding::id).sorted().toList();
    }

    @Test
    void defaultsAndExplicitScope() throws IOException {
        var report = review("client.request", "server");
        assertEquals("complete", report.coverage());
        assertTrue(report.findings().isEmpty());
        assertEquals("bundled/config/server.yml", report.sources().get("server"));
        assertEquals("bundled/config/client.yaml", report.sources().get("client"));
        assertEquals("empty", report.environment());
        write("server.yml", "[CANARY");
        assertTrue(review("client.request").findings().isEmpty());
    }

    @Test
    void extensionBeforeLocationAndFullFileReplacement() throws IOException {
        write("server.yaml", "[CANARY");
        write("values.yml", "server.httpsPort: 19443");
        var stock = review("server");
        assertEquals(List.of("CFG101"), ids(stock));
        assertEquals("external[0]/values.yml", stock.sources().get("server.httpsPort"));
        write("server.yml", "enableHttp: true\nhttpPort: '18080'\nworkerThreads: 0");
        var selected = review("server");
        assertEquals(List.of("CFG101", "CFG102", "SRV101"), ids(selected));
        assertEquals(0, selected.exitCode(false, true));
        assertEquals(1, selected.exitCode(true, false));
        assertTrue(selected.text().contains("external[0]/server.yml"));
    }

    @Test
    void lastExternalDirectoryThenClasspathRootThenConfig() throws IOException {
        Path second = Files.createDirectory(dir.resolve("second"));
        Path res = Files.createDirectory(dir.resolve("res"));
        Files.createDirectory(res.resolve("config"));
        write("res/config/server.yml", "enableHttps: false");
        write("res/server.yml", "enableHttps: true");
        var request = new ReviewRequest(List.of(dir, second), List.of(res), Set.of("server"), 0, null, null, null);
        assertEquals("resources[0]/server.yml", ConfigReviewer.review(request).sources().get("server"));
        write("server.yml", "enableHttps: false");
        write("second/server.yml", "enableHttps: true");
        var report = ConfigReviewer.review(request);
        assertEquals("external[1]/server.yml", report.sources().get("server"));
        assertEquals(0, report.exitCode(false, true));
    }

    @Test
    void independentServerChecksAndNoParserEcho() throws IOException {
        write("server.yml", """
                httpPort: CANARY
                enableHttps: false
                enableHttp2: true
                readTimeout: 10
                dynamicPort: true
                minPort: 8001
                maxPort: 8000
                CANARY: CANARY
                """);
        var report = review("server");
        assertEquals(List.of("CFG001", "CFG102", "SRV001", "SRV001", "SRV102"), ids(report));
        assertFalse(report.text().contains("CANARY"));
        assertEquals(1, report.exitCode(false, false));
        write("server.yml", "bad: [CANARY");
        String json = cli(1, "--format", "json", "--config-dir", dir.toString(), "--modules", "server");
        assertTrue(Documents.JSON.readTree(json).get("findings").isArray());
    }

    @Test
    void injectionOrdersAndEnvironmentNames() throws IOException {
        write("values.yml", "server.enableHttps: false");
        Path env = write("env.json", "{\"SERVER_ENABLEHTTPS\":\"true\"}");
        for (int order = 0; order <= 2; order++) {
            var report = ConfigReviewer.review(new ReviewRequest(List.of(dir), List.of(), Set.of("server"),
                    order, env, null, null));
            assertEquals(order == 2 ? 0 : 1, report.exitCode(false, false));
            if (order == 2) assertEquals(List.of("CFG102"), ids(report));
        }
        write("config.yml", "convertEnvVars: false\nallowDefaultValueEmpty: true");
        write("env.json", "{\"server.enableHttps\":\"true\"}");
        assertTrue(cli(0, "--config-dir", dir.toString(), "--env-file", env.toString(),
                "--modules", "server").contains("server.enableHttps <- environment"));
    }

    @Test
    void injectedKeysNullRequiredAndExcludedInput() throws IOException {
        write("server.yml", "'${name}': ${flag:true}\nhttpPort: ${port:?CANARY}");
        write("values.yml", "name: enableHttp\nflag: null");
        var report = review("server");
        assertTrue(ids(report).containsAll(List.of("CFG002", "SRV001")));
        assertFalse(report.text().contains("CANARY"));
        write("values.yml", "name: enableHttp\nflag: true\nport: 1234");
        assertTrue(review("server").findings().isEmpty());
        write("config.yml", "exclusionConfigFileList: [server]");
        assertTrue(ids(review("server")).contains("CFG001"));
    }

    @Test
    void encryptedValuesNeverFallBackOrTriggerDependentChecks() throws IOException {
        write("values.yml", "server.enableHttps: CRYPT:CANARY\nserver.workerThreads: 0");
        var report = review("server");
        assertEquals(List.of("COV001", "SRV101"), ids(report));
        assertEquals("partial", report.coverage());
        assertEquals(0, report.exitCode(false, false));
        assertEquals(1, report.exitCode(false, true));
        assertFalse(report.text().contains("CANARY"));
    }

    @Test
    void noProviderActivationOrRemoteLoading() throws IOException {
        write("startup.yml", "configLoaderClass: CANARY");
        write("config.yml", "configLoaderClass: CANARY\ndecryptorClass: CANARY\nallowDefaultValueEmpty: true");
        var report = review("server");
        assertEquals(List.of("COV001"), ids(report));
        assertFalse(report.text().contains("CANARY"));
        try (var files = Files.list(dir)) {
            assertEquals(2, files.count());
        }
    }

    @Test
    void clientPolicyUsesAttemptCountAndStrictThreshold() throws IOException {
        Path policy = write("policy.yml", """
                version: 1
                client: networknt-jdk
                rules:
                  CLI101:
                    minRequestTimeoutMs: 500
                """);
        var request = new ReviewRequest(List.of(dir), List.of(), Set.of("client.request"), 2, null, policy, null);
        write("values.yml", "client.timeout: 100\nclient.request.timeout: 999\nclient.maxRequestRetry: 2");
        assertEquals(List.of("CFG102"), ids(review("client.request")));
        assertEquals(List.of("CFG102", "CLI101"), ids(ConfigReviewer.review(request)));
        write("values.yml", "client.timeout: 500\nclient.maxRequestRetry: 2");
        assertTrue(ConfigReviewer.review(request).findings().isEmpty());
        write("values.yml", "client.timeout: 100\nclient.maxRequestRetry: 1");
        assertTrue(ConfigReviewer.review(request).findings().isEmpty());
        write("values.yml", "client.timeout: 100\nclient.maxRequestRetry: CRYPT:CANARY");
        assertEquals(List.of("COV001"), ids(ConfigReviewer.review(request)));
        write("client.yml", "request: {timeout: CANARY}");
        assertTrue(ids(ConfigReviewer.review(request)).contains("CFG001"));
    }

    @Test
    void customTemplateAndCaseSensitiveOverrides() throws IOException {
        write("values.yml", "server.httpsport: 9999");
        assertEquals(List.of("CFG102"), ids(review("server")));
        write("server.yml", "enableHttps: true\nhttpsPort: ${custom.port:4444}");
        write("values.yml", "custom.port: 8443\nserver.httpsPort: 1234");
        var custom = review("server");
        assertTrue(custom.text().contains("does not reference server.httpsPort"));
        assertEquals("external[0]/values.yml", custom.sources().get("server.httpsPort"));
    }

    @Test
    void rejectInvalidAndOversizeInputsWithoutDisclosure() throws IOException {
        write("server.yml", "!!java.lang.String CANARY");
        assertEquals(List.of("CFG001"), ids(review("server")));
        write("server.yml", "x".repeat(Documents.LIMIT + 1));
        assertEquals(List.of("CFG001"), ids(review("server")));
        Path env = write("env", "{CANARY");
        var request = new ReviewRequest(List.of(dir), List.of(), Set.of("server"), 2, env, null, null);
        var error = assertThrows(IOException.class, () -> ConfigReviewer.review(request));
        assertNull(error.getCause());
        assertFalse(error.getMessage().contains("CANARY"));
    }

    @Test
    void emptyPolicyIsAnInputError() throws IOException {
        Path policy = write("policy.yml", "# no policy");
        assertThrows(IllegalArgumentException.class, () -> Documents.threshold(policy));
        cli(2, "--format", "json", "--modules", "client.request", "--policy", policy.toString());
    }

    @Test
    void invalidInvocationAndDeterministicJson() throws IOException {
        String[] args = {"--format", "json", "--modules", "server"};
        assertEquals(cli(0, args), cli(0, args));
        assertTrue(cli(2, "--format", "json").startsWith("{"));
        cli(2, "--modules", "CANARY");
        cli(2, "--modules", "server", "--target-version", "CANARY");
        cli(2, "--modules", "server", "--policy", write("policy", "CANARY").toString());
        cli(2, "--modules", "server", "--env-file", write("env", "{\"CANARY\":1}").toString());
        cli(2, "--modules", "server", "--injection-order", "5");
        cli(2, "--modules", "server", "--config-dir", dir.resolve("CANARY").toString());
    }
}
