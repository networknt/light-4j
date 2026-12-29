package com.networknt.server;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.networknt.client.ssl.CompositeX509TrustManager;
import com.networknt.config.JsonMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public class DefaultConfigLoaderTest {

    public static DefaultConfigLoader configLoader;

    @BeforeAll
    public static void beforeClass() {
        configLoader = new DefaultConfigLoader();
    }

    @ParameterizedTest
    @ValueSource(strings = {"LIGHT-CONFIG-SERVER-URI", "LIGHT_CONFIG_SERVER_URI"})
    void bootstrapEnvironmentLookupIsIndependentOfLocale(String envKey) throws Exception {
        String key = DefaultConfigLoader.CONFIG_SERVER_URI;
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        var builder = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-Duser.language=tr", "-Duser.country=TR",
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                BootstrapLookupProbe.class.getName()).inheritIO();
        builder.environment().remove(key);
        builder.environment().remove("LIGHT-CONFIG-SERVER-URI");
        builder.environment().remove("LIGHT_CONFIG_SERVER_URI");
        builder.environment().put(envKey, "https://example.invalid");
        Process child = builder.start();
        try {
            Assertions.assertTrue(child.waitFor(30, TimeUnit.SECONDS), "Bootstrap lookup probe timed out");
            Assertions.assertEquals(0, child.exitValue(), "Bootstrap lookup failed: " + envKey);
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    public static class BootstrapLookupProbe {
        public static void main() {
            String key = DefaultConfigLoader.CONFIG_SERVER_URI;
            Assertions.assertEquals("https://example.invalid", DefaultConfigLoader.getPropertyOrEnv(key));
            System.setProperty(key, "property-value");
            Assertions.assertEquals("property-value", DefaultConfigLoader.getPropertyOrEnv(key));
        }
    }

    @Test
    void preservesConfigServerPathOrder() throws Exception {
        var configs = JsonMapper.string2Map("""
                {"pathAuthMappings":"\\n  /payments/internal: jwt_bearer\\n  /payments: basic"}
                """);
        Method method = DefaultConfigLoader.class.getDeclaredMethod("processNestedMap", Map.class);
        method.setAccessible(true);
        method.invoke(configLoader, configs);

        var paths = (Map<?, ?>) configs.get("pathAuthMappings");
        Assertions.assertEquals(List.of("/payments/internal", "/payments"), List.copyOf(paths.keySet()));
    }

    @Test
    void preservesColonsInNestedMappingsAndListItems() throws Exception {
        Map<String, Object> configs = new HashMap<>();
        configs.put("routes", """

                  /payments/internal: ${internal.auth:jwt_bearer}
                  /payments: basic
                  https://host:8443/token: db:5432
                  db:5432: true
                  ${key:default}: 8080
                  compact:value
                """);
        configs.put("targets", """

                  - https://host/token
                  - db:5432
                  - ${url:https://host/token}
                  - ${key: default}: https://host/token
                    db:5432: ${port:5432}
                """);
        Method method = DefaultConfigLoader.class.getDeclaredMethod("processNestedMap", Map.class);
        method.setAccessible(true);
        method.invoke(configLoader, configs);

        var routes = (Map<?, ?>) configs.get("routes");
        Assertions.assertEquals(List.of("/payments/internal", "/payments", "https://host:8443/token",
                "db:5432", "${key:default}", "compact"), List.copyOf(routes.keySet()));
        Assertions.assertEquals(List.of("${internal.auth:jwt_bearer}", "basic", "db:5432", "true", "8080", "value"),
                List.copyOf(routes.values()));
        Assertions.assertEquals(List.of("https://host/token", "db:5432", "${url:https://host/token}",
                Map.of("${key: default}", "https://host/token", "db:5432", "${port:5432}")), configs.get("targets"));
    }

    private Object parseNested(String input) throws Exception {
        Method method = DefaultConfigLoader.class.getDeclaredMethod("processNestedString", String.class);
        method.setAccessible(true);
        return method.invoke(configLoader, input);
    }

    @Test
    void keepsCompactListMappingsWithContinuationFieldsTogether() throws Exception {
        Assertions.assertEquals(List.of(Map.of("prefix", "/orders", "jwt", "true"), "db:5432"),
                parseNested("\n  - prefix:/orders\n    jwt: true\n  - db:5432"));
    }

    @Test
    void acceptsBareListMarkersAtDifferentIndentations() throws Exception {
        Assertions.assertEquals(List.of(Map.of("id", "1")), parseNested("\n    -\n      id: 1"));
        Assertions.assertEquals(List.of("a", Map.of("id", "2")), parseNested("\n- a\n-\n  id: 2"));
    }

    @Test
    void retainsEmptyValuesAndSkipsMalformedEntries() throws Exception {
        var entries = (Map<?, ?>) parseNested("\n  proxyHost:\n  malformed\n    ignored: true\n  port: 8080\n  end:");
        Assertions.assertEquals(Map.of("proxyHost", "", "port", "8080", "end", ""), entries);
        Assertions.assertEquals(List.of("proxyHost", "port", "end"), List.copyOf(entries.keySet()));
    }

    @Test
    void readsSameIndentListsWithoutConsumingSiblingKeys() throws Exception {
        var entries = (Map<?, ?>) parseNested("""
                paths:
                - /a
                - /b
                routes:
                - url: https://host:8443
                  enabled: true
                -
                  url: db:5432
                -suffix: value
                end: done
                """);
        Assertions.assertEquals(List.of("paths", "routes", "-suffix", "end"), List.copyOf(entries.keySet()));
        Assertions.assertEquals(List.of("/a", "/b"), entries.get("paths"));
        Assertions.assertEquals(List.of(Map.of("url", "https://host:8443", "enabled", "true"),
                Map.of("url", "db:5432")), entries.get("routes"));
        Assertions.assertEquals("value", entries.get("-suffix"));
        Assertions.assertEquals("done", entries.get("end"));
    }

    @Test
    void warnsWithoutLoggingIgnoredScalarContents() throws Exception {
        Logger logger = (Logger) DefaultConfigLoader.logger;
        Level previous = logger.getLevel();
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        logger.addAppender(events);
        try {
            logger.setLevel(Level.WARN);
            Assertions.assertEquals(Map.of("privateKey", "|", "next", "privateValue"),
                    parseNested("\n  privateKey: |\n    privateText\n  next: privateValue\n    privateText"));
            Assertions.assertEquals(2, events.list.size());
            for (ILoggingEvent event : events.list) {
                Assertions.assertEquals(Level.WARN, event.getLevel());
                Assertions.assertFalse(event.getFormattedMessage().contains("private"));
            }
        } finally {
            logger.setLevel(previous);
            logger.detachAppender(events);
            events.stop();
        }
    }

    @Test
    public void testProcessNestedMap() throws Exception {
        Map<String, Object> map = new HashMap<>();
        map.put("test1",
                "\n" +
                "  languages:\n" +
                "    - Ruby\n" +
                "    - Perl\n" +
                "    - Python \n" +
                "  websites:\n" +
                "    YAML: yaml.org\n" +
                "    Ruby: ruby-lang.org\n" +
                "    Python: python.org\n" +
                "    Perl: use.perl.org");
        map.put("test2",
                "\n" +
                "  - aaaa\n" +
                "  - bbbb\n" +
                "  -\n" +
                "    id: 1\n" +
                "    name: company1\n" +
                "    price: 200W\n" +
                "  -\n" +
                "    id: 2\n" +
                "    name: company2\n" +
                "    price: 500W\n" +
                "  -\n" +
                "    -aaaa\n" +
                "    -bbbb\n" +
                "  - abc: abc\n" +
                "    ccc: ccc\n" +
                "    ddd: ddd");
        Method processNestedMapMethod = DefaultConfigLoader.class.getDeclaredMethod("processNestedMap", Map.class);
        processNestedMapMethod.setAccessible(true);
        processNestedMapMethod.invoke(configLoader, map);

        Map<String, Object> result = (Map)map.get("test1");
        List<String> result1 = (List)result.get("languages");
        Assertions.assertEquals("Ruby", result1.get(0));
        Map<String, String> result2 = (Map)result.get("websites");
        Assertions.assertEquals( "yaml.org", result2.get("YAML"));
        System.out.println(map);

    }

    @Test
    public void testNormalizeDownloadedFileName() {
        Assertions.assertEquals("client.keystore",
                DefaultConfigLoader.normalizeDownloadedFileName(
                        "certs.client.keystore",
                        DefaultConfigLoader.CONFIG_SERVER_CERTS_CONTEXT_ROOT));
        Assertions.assertEquals("logback.xml",
                DefaultConfigLoader.normalizeDownloadedFileName(
                        "files.logback.xml",
                        DefaultConfigLoader.CONFIG_SERVER_FILES_CONTEXT_ROOT));
        Assertions.assertEquals("certs.client.keystore",
                DefaultConfigLoader.normalizeDownloadedFileName(
                        "certs.client.keystore",
                        DefaultConfigLoader.CONFIG_SERVER_FILES_CONTEXT_ROOT));
        Assertions.assertEquals("server.truststore",
                DefaultConfigLoader.normalizeDownloadedFileName(
                        "server.truststore",
                        DefaultConfigLoader.CONFIG_SERVER_CERTS_CONTEXT_ROOT));
    }

    @Test
    public void testConfigServerQueryUsesOnlyLogicalRuntimeIdentity() throws Exception {
        Map<String, Object> previousStartupConfig = DefaultConfigLoader.startupConfig;
        String previousLightEnv = DefaultConfigLoader.lightEnv;
        try {
            Map<String, Object> startupConfig = new HashMap<>();
            startupConfig.put(DefaultConfigLoader.HOST, "dev.lightapi.net");
            startupConfig.put(DefaultConfigLoader.SERVICE_ID, "com.networknt.example-1.0.0");
            DefaultConfigLoader.startupConfig = startupConfig;
            DefaultConfigLoader.lightEnv = "dev";

            Method queryMethod = DefaultConfigLoader.class.getDeclaredMethod(
                    "getConfigServerQueryParameters");
            queryMethod.setAccessible(true);

            Assertions.assertEquals(
                    "?host=dev.lightapi.net&serviceId=com.networknt.example-1.0.0&envTag=dev",
                    queryMethod.invoke(null));
        } finally {
            DefaultConfigLoader.startupConfig = previousStartupConfig;
            DefaultConfigLoader.lightEnv = previousLightEnv;
        }
    }

    @Test
    public void testConfigServerQueryRequiresServiceId() throws Exception {
        Map<String, Object> previousStartupConfig = DefaultConfigLoader.startupConfig;
        String previousLightEnv = DefaultConfigLoader.lightEnv;
        try {
            DefaultConfigLoader.startupConfig = new HashMap<>();
            DefaultConfigLoader.lightEnv = "dev";
            Method queryMethod = DefaultConfigLoader.class.getDeclaredMethod(
                    "getConfigServerQueryParameters");
            queryMethod.setAccessible(true);

            InvocationTargetException error = Assertions.assertThrows(
                    InvocationTargetException.class,
                    () -> queryMethod.invoke(null));
            Assertions.assertInstanceOf(IllegalStateException.class, error.getCause());
            Assertions.assertEquals(
                    "startup.serviceId is required for Config Server",
                    error.getCause().getMessage());
        } finally {
            DefaultConfigLoader.startupConfig = previousStartupConfig;
            DefaultConfigLoader.lightEnv = previousLightEnv;
        }
    }

    @Test
    public void testConfigServerQueryRequiresEnvironment() throws Exception {
        Map<String, Object> previousStartupConfig = DefaultConfigLoader.startupConfig;
        String previousLightEnv = DefaultConfigLoader.lightEnv;
        try {
            Map<String, Object> startupConfig = new HashMap<>();
            startupConfig.put(DefaultConfigLoader.SERVICE_ID, "com.networknt.example-1.0.0");
            DefaultConfigLoader.startupConfig = startupConfig;
            DefaultConfigLoader.lightEnv = "";
            Method queryMethod = DefaultConfigLoader.class.getDeclaredMethod(
                    "getConfigServerQueryParameters");
            queryMethod.setAccessible(true);

            InvocationTargetException error = Assertions.assertThrows(
                    InvocationTargetException.class,
                    () -> queryMethod.invoke(null));
            Assertions.assertInstanceOf(IllegalStateException.class, error.getCause());
            Assertions.assertEquals(
                    "startup.envTag is required for Config Server",
                    error.getCause().getMessage());
        } finally {
            DefaultConfigLoader.startupConfig = previousStartupConfig;
            DefaultConfigLoader.lightEnv = previousLightEnv;
        }
    }

    @Test
    public void testComposeBootstrapTrustManagersUsesCompositeWhenDefaultTrustIsAvailable() {
        TrustManager[] result = DefaultConfigLoader.composeBootstrapTrustManagers(
                new TrustManager[] { new TestTrustManager() },
                new TrustManager[] { new TestTrustManager() });

        Assertions.assertEquals(1, result.length);
        Assertions.assertTrue(result[0] instanceof CompositeX509TrustManager);
    }

    @Test
    public void testComposeBootstrapTrustManagersFallsBackWhenDefaultTrustIsMissing() {
        TrustManager[] bootstrapTrustManagers = new TrustManager[] { new TestTrustManager() };

        TrustManager[] result = DefaultConfigLoader.composeBootstrapTrustManagers(
                bootstrapTrustManagers,
                null);

        Assertions.assertSame(bootstrapTrustManagers, result);
    }

    @Test
    public void testLoadDefaultTrustManagersFallsBackWhenDefaultTrustStoreIsInvalid() {
        String trustStoreProperty = "javax.net.ssl.trustStore";
        String previousTrustStore = System.getProperty(trustStoreProperty);
        System.setProperty(trustStoreProperty, "target/missing-default-truststore.jks");
        try {
            Assertions.assertNull(DefaultConfigLoader.loadDefaultTrustManagers());
        } finally {
            if (previousTrustStore == null) {
                System.clearProperty(trustStoreProperty);
            } else {
                System.setProperty(trustStoreProperty, previousTrustStore);
            }
        }
    }

    private static class TestTrustManager implements X509TrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
