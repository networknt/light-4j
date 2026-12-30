package com.networknt.review;

import com.networknt.client.ClientConfig;
import com.networknt.server.ServerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Run the real loader in its own JVM so its static caches and environment cannot influence the review. */
class RuntimeParityTest {
    @Test
    void compareWithRuntime(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("server.yaml"), "enableHttps: false");
        Files.writeString(dir.resolve("values.yml"), """
                server.httpsPort: 19443
                server.workerThreads: 0
                client.timeout: 170
                client.request.timeout: 270
                client.maxRequestRetry: 2
                """);
        compare(dir, "stock");
        Files.writeString(dir.resolve("server.yml"), """
                enableHttp: yes
                httpPort: '18080'
                workerThreads: 50
                workerThreads: 0
                """);
        compare(dir, "replacement");
    }

    private static void compare(Path dir, String scenario) throws Exception {
        var report = ConfigReviewer.review(new ReviewRequest(List.of(dir), List.of(),
                Set.of("server", "client.request"), 0, null, null, null));
        assertTrue(report.findings().stream().anyMatch(f -> f.id().equals("SRV101")));
        boolean disabled = report.findings().stream().anyMatch(f -> f.id().equals("SRV001"));
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", classpath, "-Dlight-4j-config-dir=" + dir, "-Dinjection_order=0",
                RuntimeParityTest.class.getName(), scenario, Boolean.toString(disabled));
        builder.environment().clear();
        var process = builder.inheritIO().start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        } finally {
            process.destroyForcibly();
        }
    }

    public static void main(String[] args) {
        ServerConfig server = ServerConfig.load();
        assertEquals(Boolean.parseBoolean(args[1]), !server.isEnableHttp() && !server.isEnableHttps());
        assertEquals(200, server.getWorkerThreads());
        if ("stock".equals(args[0])) {
            assertEquals(19443, server.getHttpsPort());
            assertTrue(server.isEnableHttps());
        } else {
            assertEquals(18080, server.getHttpPort());
            assertFalse(server.isEnableHttps());
        }
        assertEquals(170, ClientConfig.get().getRequest().getTimeout());
        assertEquals(2, ClientConfig.get().getRequest().getMaxRequestRetry());
    }
}
