package com.networknt.review;

import com.networknt.client.ClientConfig;
import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import com.networknt.server.ServerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Compare the standard loader with the offline reviewer without sharing runtime caches. */
class LoaderParityTest {
    @TempDir Path dir;

    private void write(String name, String data) throws IOException {
        Files.writeString(dir.resolve(name), data);
    }

    private ReviewReport compare(String scenario, String module) throws Exception {
        run(LoaderParityTest.class, scenario);
        return ConfigReviewer.review(new ReviewRequest(List.of(dir), List.of(), Set.of(module),
                0, null, null, null));
    }

    private static List<String> ids(ReviewReport report) {
        return report.findings().stream().map(ReviewReport.Finding::id).sorted().toList();
    }

    private static void failed(ReviewReport report, String id) {
        assertTrue(ids(report).contains(id), report::text);
        assertEquals("partial", report.coverage());
        assertEquals(1, report.exitCode(false, false));
        assertFalse(report.text().contains("CANARY"));
    }

    @Test
    void unknownClientPropertyFailsBinding() throws Exception {
        write("client.yml", "request: {timeuot: 300}");
        failed(compare("unknownClient", "client.request"), "CFG001");
    }

    @Test
    void collisionCannotHideRequiredPlaceholder() throws Exception {
        write("server.yml", "enableHttp: true\nworkerThreads: ${missing:?CANARY}\n'${worker:workerThreads}': 10");
        failed(compare("badServer", "server"), "CFG002");
    }

    @Test
    void requiredInUnknownFieldIsStillResolved() throws Exception {
        write("server.yml", "enableHttp: true\nunknown:\n  - '${missing:?CANARY}'");
        failed(compare("badServer", "server"), "CFG002");
    }

    @Test
    void packagedStartupShadowsExternalYaml() throws Exception {
        write("startup.yaml", "[CANARY");
        var report = compare("stockStartup", "server");
        assertEquals(List.of("CFG101"), ids(report));
        assertEquals("bundled/config/startup.yml", report.sources().get("startup"));
        assertEquals(0, report.exitCode(false, true));
    }

    @Test
    void startupInjectedKeyDeclaresLoader() throws Exception {
        write("startup.yml", "'${name}': demo");
        write("values.yml", "name: configLoaderClass");
        var report = compare("customStartup", "server");
        assertEquals(List.of("COV001"), ids(report));
        assertEquals(1, report.exitCode(false, true));
    }

    @Test
    void startupEmptyLoaderUsesDefault() throws Exception {
        write("startup.yml", "configLoaderClass: ${loader:}");
        var report = compare("emptyStartup", "server");
        assertEquals("complete", report.coverage());
        assertTrue(report.findings().isEmpty());
    }

    @Test
    void startupRequiresExpansion() throws Exception {
        write("startup.yml", "other: ${missing:?CANARY}");
        failed(compare("badStartup", "server"), "CFG002");
    }

    @Test
    void emptyClientLeavesOtherResultsIntact() throws Exception {
        write("client.yaml", "# empty");
        write("server.yml", "enableHttp: true\nworkerThreads: 0");
        var report = ConfigReviewer.review(new ReviewRequest(List.of(dir), List.of(), Set.of("client.request", "server"),
                0, null, null, null));
        assertEquals(List.of("COV001", "SRV101"), ids(report));
        assertEquals(0, report.exitCode(false, false));
        assertEquals(1, report.exitCode(false, true));
        run(ReviewCli.class, "--modules", "client.request,server", "--config-dir", dir.toString());
    }

    @Test
    void injectedMappingIsNotExpandedAgain() throws Exception {
        write("client.yml", "request: ${defaults}");
        write("values.yml", "defaults:\n  timeout: ${foo:$}");
        failed(compare("badClient", "client.request"), "CFG001");
    }

    @Test
    void nullInjectionOptionsUseDefaults() throws Exception {
        write("config.yml", "exclusionConfigFileList: null\nconvertEnvVars: null\nallowDefaultValueEmpty: true");
        assertTrue(compare("stockServer", "server").findings().isEmpty());
        write("server.yml", "enableHttps: true");
        write("config.yml", "allowDefaultValueEmpty: null");
        assertTrue(compare("stockServer", "server").findings().isEmpty());
    }

    @Test
    void applicationMappingsMayHaveNumericKeys() throws Exception {
        write("values.yml", "unrelated: {200: ok, 404: missing}");
        assertTrue(compare("stockServer", "server").findings().isEmpty());
    }

    @Test
    void onlyReachableReferencesConsumeOverrides() throws Exception {
        write("values.yml", "server.workerThreads: 20\nother: ${server.workerThreads}\nref: ${other}");
        write("server.yml", "enableHttp: true\nworkerThreads: 10");
        assertEquals(List.of("CFG102"), ids(compare("hardcoded", "server")));
        write("server.yml", "enableHttp: true\nworkerThreads: ${ref}");
        assertTrue(compare("indirect", "server").findings().isEmpty());
    }

    @Test
    void referencesFromOtherSelectedSectionsCount() throws Exception {
        write("values.yml", "client.timeout: 1200");
        write("server.yml", "enableHttp: true\nreadTimeout: ${client.timeout}");
        write("client.yml", "request: {timeout: 500}");
        var request = new ReviewRequest(List.of(dir), List.of(), Set.of("server", "client.request"),
                0, null, null, null);
        assertTrue(ConfigReviewer.review(request).findings().isEmpty());
    }

    @Test
    void duplicateKeysUseLastValueWithoutLeakingOnEitherStream() throws Exception {
        write("values.yml", "CANARY: 10\nCANARY: 0");
        write("server.yml", "enableHttp: true\nworkerThreads: ${CANARY}");
        for (String format : List.of("json", "text")) {
            run(ReviewCli.class, "--modules", "server", "--config-dir", dir.toString(), "--format", format);
            String output = Files.readString(dir.resolve("out"));
            assertTrue(output.contains("SRV101"));
            assertFalse(output.contains("CANARY"));
            assertTrue(Files.readString(dir.resolve("err")).isBlank());
        }
    }

    @Test
    void missingConfigOnlyFailsWhenInjectionNeedsIt() throws Exception {
        write("config.yml", "# no mapping");
        write("server.yml", "enableHttp: true");
        assertTrue(compare("http", "server").findings().isEmpty());
        write("server.yml", "enableHttp: ${flag:true}");
        var missing = compare("missingConfig", "server");
        failed(missing, "CFG001");
        assertEquals(1, missing.exitCode(false, true));
        write("config.yml", "{}");
        assertTrue(compare("http", "server").findings().isEmpty());
    }

    @Test
    void numericRootValuesDoNotHideStringOverrides() throws Exception {
        write("values.yml", "200: ok\nserver.workerThreads: 77");
        var report = compare("numericRoot", "server");
        assertTrue(report.findings().isEmpty(), report::text);
        assertEquals("external[0]/values.yml", report.sources().get("server.workerThreads"));
    }

    @Test
    void referencesCaptureTheValueAtLookupTime() throws Exception {
        write("server.yml", "enableHttp: true\nworkerThreads: 10\nserviceId: ${a}");
        write("values.yml", "a: ${b}\nb: ${server.workerThreads}\nserver.workerThreads: 20");
        assertEquals(List.of("CFG102"), ids(compare("forwardReference", "server")));
        write("values.yml", "b: ${server.workerThreads}\na: ${b}\nserver.workerThreads: '20'");
        assertTrue(compare("backwardReference", "server").findings().isEmpty());
    }

    @Test
    void nullFileOverrideWithNoEnvironmentKeepsFileOrigin() throws Exception {
        write("values.yml", "client.timeout: null");
        write("client.yml", "request:\n  timeout: ${client.timeout:500}");
        runChild(LoaderParityTest.class, 1, 0, "nullTimeout");
        var report = ConfigReviewer.review(new ReviewRequest(List.of(dir), List.of(), Set.of("client.request"),
                1, null, null, null));
        assertEquals("external[0]/values.yml", report.sources().get("client.request.timeout"));
        assertEquals(0, report.exitCode(true, true), report::text);

        write("env.json", "{\"CLIENT_TIMEOUT\":\"700\"}");
        var overridden = ConfigReviewer.review(new ReviewRequest(List.of(dir), List.of(), Set.of("client.request"),
                1, dir.resolve("env.json"), null, null));
        assertEquals("environment", overridden.sources().get("client.request.timeout"));
        assertEquals(List.of("CFG102"), ids(overridden));
    }

    @Test
    void invalidReplacementDoesNotDiscardIndependentFindings() throws Exception {
        write("server.yml", "enableHttp: true\nserviceId: ${CANARY:$a$3}");
        write("client.yaml", "# empty");
        run(LoaderParityTest.class, "badReplacement");
        runChild(ReviewCli.class, 0, 1, "--modules", "client.request,server", "--config-dir", dir.toString(),
                "--format", "json");
        String output = Files.readString(dir.resolve("out"));
        assertTrue(output.contains("CFG001"));
        assertTrue(output.contains("COV001"));
        assertFalse(output.contains("CANARY"));
        assertTrue(Files.readString(dir.resolve("err")).isBlank());
    }

    @Test
    void loaderDeclarationMustBeAString() throws Exception {
        write("config.yml", "configLoaderClass: false\nallowDefaultValueEmpty: true");
        failed(compare("badType", "server"), "CFG001");
        write("config.yml", "allowDefaultValueEmpty: true");
        write("startup.yml", "configLoaderClass: ${loader:false}");
        failed(compare("booleanStartup", "server"), "CFG001");
    }

    @Test
    void aliasedRequestRetainsTimeoutOverride() throws Exception {
        write("values.yml", "client.timeout: 170");
        write("client.yml", "defaults: &defaults\n  timeout: ${client.timeout:500}\nrequest: *defaults");
        var report = compare("aliasedTimeout", "client.request");
        assertEquals(0, report.exitCode(true, true), report::text);
        assertEquals("external[0]/values.yml", report.sources().get("client.request.timeout"));
    }

    @Test
    void aliasCanExpandAnotherPlaceholderWithoutLosingTheFirstRead() throws Exception {
        write("values.yml", "client.timeout: ${ref}\nref: ${client.maxRequestRetry}\nclient.maxRequestRetry: 170");
        write("client.yml", "defaults: &defaults\n  timeout: ${client.timeout}\nrequest: *defaults");
        var report = compare("aliasedTimeout", "client.request");
        assertEquals(0, report.exitCode(true, true), report::text);
    }

    @Test
    void referenceToReplacedEntryDoesNotConsumeWinner() throws Exception {
        write("server.yml", "enableHttp: true\nworkerThreads: ${ref}");
        String values = "name: server.workerThreads\nserver.workerThreads: 20\nref: ${server.workerThreads}\n'${name}': ";
        for (int workers : List.of(30, 45)) {
            write("values.yml", values + workers);
            var report = compare("indirect", "server");
            assertEquals(List.of("CFG102"), ids(report), report::text);
            assertEquals("server.workerThreads", report.findings().getFirst().path());
            assertEquals(1, report.exitCode(true, false));
        }
        write("server.yml", "enableHttp: true\nworkerThreads: ${server.workerThreads}");
        assertTrue(compare("winningWorkers", "server").findings().isEmpty());
    }

    @Test
    void valuesExpansionErrorIdentifiesSelectedValuesFile() throws Exception {
        write("values.yml", "broken: ${CANARY:$a$3}");
        var report = compare("badReplacement", "server");
        failed(report, "CFG001");
        var error = report.findings().getFirst();
        assertEquals("external[0]/values.yml", error.source());
        assertEquals("values", error.module());
    }

    @Test
    void injectionSettingErrorStillIdentifiesConfig() throws Exception {
        write("config.yml", "convertEnvVars: 'CANARY'\nallowDefaultValueEmpty: true");
        var report = compare("badType", "server");
        failed(report, "CFG001");
        var error = report.findings().getFirst();
        assertEquals("external[0]/config.yml", error.source());
        assertEquals("config", error.module());
    }

    @Test
    void opaqueRequestPropertiesLimitCoverageEvenOutsideSchema() throws Exception {
        for (String name : List.of("enableHttp2", "isEnableHttp2")) {
            write("client.yml", "request:\n  " + name + ": 'CRYPT:CANARY'");
            var report = compare("badClient", "client.request");
            assertEquals(List.of("COV001"), ids(report), report::text);
            assertEquals("partial", report.coverage());
            assertEquals(0, report.exitCode(false, false));
            assertEquals(1, report.exitCode(false, true));
            assertFalse(report.text().contains("CANARY"));
        }
    }

    @Test
    void dateSerializationMatchesRuntimeEvenWhenYamlParsesText() throws Exception {
        run(LoaderParityTest.class, "dateMapper", Documents.JSON.writeValueAsString(new java.util.Date(250)));
    }

    @Test
    void timestampCannotBecomeRequestTimeout() throws Exception {
        write("client.yml", "request:\n  timeout: 1970-01-01T00:00:00.250Z\n  maxRequestRetry: 3");
        write("policy.yml", "version: 1\nclient: networknt-jdk\nrules:\n  CLI101:\n    minRequestTimeoutMs: 500");
        run(LoaderParityTest.class, "badClient");
        var report = ConfigReviewer.review(new ReviewRequest(List.of(dir), List.of(), Set.of("client.request"),
                0, null, dir.resolve("policy.yml"), null));
        assertEquals(List.of("CFG001"), ids(report), report::text);
        assertEquals(1, report.exitCode(false, false));
    }

    @Test
    void clientBindingUsesWinningOverrideSource() throws Exception {
        write("values.yml", "client.timeout: CANARY");
        var file = compare("badClient", "client.request");
        assertBindingSource(file, "external[0]/values.yml");
        write("env.json", "{\"CLIENT_TIMEOUT\":\"CANARY-env\"}");
        var env = ConfigReviewer.review(new ReviewRequest(List.of(dir), List.of(), Set.of("client.request"),
                2, dir.resolve("env.json"), null, null));
        assertBindingSource(env, "environment");
    }

    private static void assertBindingSource(ReviewReport report, String source) {
        failed(report, "CFG001");
        var error = report.findings().stream().filter(f -> f.id().equals("CFG001")).findFirst().orElseThrow();
        assertEquals(source, error.source());
        assertEquals("client.request.timeout", error.path());
    }

    @Test
    void unfamiliarClientKeysStayRedacted() throws Exception {
        write("client.yml", "request: {CANARY: invalid}");
        var report = compare("unknownClient", "client.request");
        failed(report, "CFG001");
        assertEquals("client.request", report.findings().getFirst().path());
    }

    @Test
    void applicationRootResourceCannotOverrideEmbeddedVersion() throws Exception {
        var request = new ReviewRequest(List.of(), List.of(), Set.of("server"), 0, null, null, null);
        String version = ConfigReviewer.review(request).frameworkVersion();
        write("review-version.txt", "CANARY");
        run(LoaderParityTest.class, "embeddedVersion", version);
    }

    private static void checkEmbeddedVersion(String expected) throws IOException {
        var request = new ReviewRequest(List.of(), List.of(), Set.of("server"), 0, null, null, expected);
        assertEquals(expected, ConfigReviewer.review(request).frameworkVersion());
        var spoofed = new ReviewRequest(List.of(), List.of(), Set.of("server"), 0, null, null, "CANARY");
        assertThrows(IllegalArgumentException.class, () -> ConfigReviewer.review(spoofed));
    }

    private static void failsLoading(Class<? extends Throwable> type) {
        Throwable error = assertThrows(Throwable.class, ServerConfig::load);
        while (error.getCause() != null) error = error.getCause();
        assertInstanceOf(type, error);
    }

    private void run(Class<?> entry, String... args) throws Exception {
        runChild(entry, 0, 0, args);
    }

    private void runChild(Class<?> entry, int order, int expectedExit, String... args) throws Exception {
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        if (entry == LoaderParityTest.class) cp += File.pathSeparator + Path.of("../server/src/main/resources").toAbsolutePath();
        if (args[0].equals("embeddedVersion")) cp = dir + File.pathSeparator + cp;
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", cp, "-Dlight-4j-config-dir=" + dir, "-Dinjection_order=" + order, entry.getName()));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command);
        builder.environment().clear();
        var process = builder.redirectOutput(dir.resolve("out").toFile()).redirectError(dir.resolve("err").toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS));
            assertEquals(expectedExit, process.exitValue(), () -> "Child failed for " + args[0]);
        } finally {
            process.destroyForcibly();
        }
    }

    public static void main(String[] args) throws IOException {
        switch (args[0]) {
            case "dateMapper" -> assertEquals(Config.getInstance().getMapper().writeValueAsString(new java.util.Date(250)), args[1]);
            case "embeddedVersion" -> checkEmbeddedVersion(args[1]);
            case "aliasedTimeout" -> assertEquals(170, ClientConfig.get().getRequest().getTimeout());
            case "winningWorkers" -> assertEquals(45, ServerConfig.load().getWorkerThreads());
            case "missingConfig" -> failsLoading(NullPointerException.class);
            case "http" -> assertTrue(ServerConfig.load().isEnableHttp());
            case "numericRoot" -> assertEquals(77, ServerConfig.load().getWorkerThreads());
            case "forwardReference" -> {
                var server = ServerConfig.load();
                assertEquals(10, server.getWorkerThreads());
                assertEquals("${server.workerThreads}", server.getServiceId());
            }
            case "backwardReference" -> assertEquals("20", ServerConfig.load().getServiceId());
            case "nullTimeout" -> assertNull(ClientConfig.get().getRequest().getTimeout());
            case "badReplacement" -> failsLoading(IndexOutOfBoundsException.class);
            case "badType" -> failsLoading(ClassCastException.class);
            case "booleanStartup" -> assertEquals(false, Config.getInstance().getJsonMapConfig("startup").get("configLoaderClass"));
            case "unknownClient" -> failsBinding("UnrecognizedPropertyException");
            case "badClient" -> failsBinding("InvalidFormatException");
            case "badServer" -> failsExpansion("server");
            case "badStartup" -> failsExpansion("startup");
            case "stockStartup" -> assertEquals("dummyEntry", Config.getInstance().getJsonMapConfig("startup").get("dummy"));
            case "customStartup" -> assertEquals("demo", Config.getInstance().getJsonMapConfig("startup").get("configLoaderClass"));
            case "emptyStartup" -> assertNull(Config.getInstance().getJsonMapConfig("startup").get("configLoaderClass"));
            case "stockServer" -> assertTrue(ServerConfig.load().isEnableHttps());
            case "hardcoded" -> assertEquals(10, ServerConfig.load().getWorkerThreads());
            case "indirect" -> assertEquals(20, ServerConfig.load().getWorkerThreads());
            default -> fail();
        }
    }

    private static void failsBinding(String expectedType) {
        Throwable error = assertThrows(RuntimeException.class, ClientConfig::get);
        while (!expectedType.equals(error.getClass().getSimpleName()) && error.getCause() != null) {
            error = error.getCause();
        }
        assertEquals(expectedType, error.getClass().getSimpleName());
    }

    private static void failsExpansion(String module) {
        var config = Config.getInstance();
        Throwable error = assertThrows(RuntimeException.class, () -> config.getJsonMapConfig(module));
        while (error.getCause() != null) error = error.getCause();
        assertInstanceOf(ConfigException.class, error);
    }
}
