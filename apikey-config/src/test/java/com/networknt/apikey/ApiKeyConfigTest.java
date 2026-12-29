package com.networknt.apikey;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.util.SetSystemProperty;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;

@SetSystemProperty(key = "light_4j_config_password", value = "light")
public class ApiKeyConfigTest {
    static final Logger logger = LoggerFactory.getLogger(ApiKeyConfigTest.class);
    ApiKeyConfig config;
    @BeforeEach
    void setup() {
        config = ApiKeyConfig.load();
    }

    @Test
    public void testDecryption() {
        logger.debug("apiKey for /test2 = " + config.getPathPrefixAuths().get(2).getApiKey());
        Assertions.assertEquals("password", config.getPathPrefixAuths().get(2).getApiKey());
    }

    @Test
    public void testPathPrefixAuths() {
        List<ApiKey> auths = config.getPathPrefixAuths();
        Assertions.assertEquals(3, auths.size());
        ApiKey apiKey1 = auths.get(0);
        ApiKey apiKey2 = auths.get(1);
        ApiKey apiKey3 = auths.get(2);
        Assertions.assertEquals("/test1", apiKey1.getPathPrefix());
        Assertions.assertEquals("x-gateway-apikey", apiKey1.getHeaderName());
        Assertions.assertEquals("x-apikey", apiKey3.getHeaderName());
        Assertions.assertEquals("abcdefg", apiKey1.getApiKey());
    }


    @Test
    void packagedSettingsPreserveEveryBinding() throws Exception {
        // Resolve the production resource directly, even if test resources shadow it.
        var root = java.nio.file.Path.of(ApiKeyConfig.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var expected = java.util.Map.of(
                "enabled", "${apikey.enabled:true}",
                "hashEnabled", "${apikey.hashEnabled:false}",
                "pathPrefixAuths", "${apikey.pathPrefixAuths:}");
        for (String file : java.util.List.of("apikey.yaml", "apikey.yml")) {
            try (var input = java.nio.file.Files.newInputStream(root.resolve("config").resolve(file))) {
                java.util.Map<String, Object> yaml = com.networknt.config.yml.YamlUtils.loadMap(com.networknt.config.Config.getInstance().getYaml(), input);
                Assertions.assertEquals(expected, yaml, file);
            }
        }
    }

    @Test
    void preservesOrderedKeysWithIdenticalPrefixes() {
        List<Map<String, Object>> entries = List.of(
                Map.of("pathPrefix", "/orders//items/", "headerName", "X-First", "apiKey", "one"),
                Map.of("pathPrefix", "/orders//items/", "headerName", "X-Second", "apiKey", "two"));
        var rules = ApiKeyConfig.populatePathPrefixAuths(entries);
        Assertions.assertEquals(List.of("/orders//items/", "/orders//items/"),
                rules.stream().map(ApiKey::getPathPrefix).toList());
        Assertions.assertEquals(List.of("X-First", "X-Second"), rules.stream().map(ApiKey::getHeaderName).toList());
    }

    @Test
    void programmaticRulesAreValidatedBeforeReplacement() {
        var local = ApiKeyConfig.load("programmatic-api-key");
        var first = new ApiKey();
        first.setPathPrefix("/orders//items");
        first.setHeaderName("X-Key");
        first.setApiKey("fixture");
        var second = new ApiKey();
        second.setPathPrefix("/orders/items");
        second.setHeaderName("X-Key");
        second.setApiKey("second");
        local.setEnabled(true);
        var conflicting = List.of(first, second);
        Assertions.assertThrows(com.networknt.config.ConfigException.class, () -> local.setPathPrefixAuths(conflicting));
        Assertions.assertEquals("/orders//items", first.getPathPrefix());
        local.setPathPrefixAuths(List.of(first));
        var stored = local.getPathPrefixAuths().getFirst();
        Assertions.assertNotSame(first, stored);
        Assertions.assertEquals("/orders//items", stored.getPathPrefix());
        second.setPathPrefix("/orders//items");
        local.setPathPrefixAuths(List.of(stored, second));
        Assertions.assertEquals(2, local.getPathPrefixAuths().size());
    }

    @Test
    void disabledSettingsDeferSpellingCollisionsUntilActivation() {
        var configs = com.networknt.config.Config.getInstance();
        var rules = List.of(Map.of("pathPrefix", "/orders/items", "headerName", "X-Key", "apiKey", "one"),
                Map.of("pathPrefix", "/orders//items", "headerName", "X-Key", "apiKey", "two"));
        configs.putInConfigCache("disabled-api-key", Map.of("enabled", false, "pathPrefixAuths", rules));
        try {
            var disabled = ApiKeyConfig.load("disabled-api-key");
            Assertions.assertThrows(com.networknt.config.ConfigException.class, () -> disabled.setEnabled(true));
            Assertions.assertFalse(disabled.isEnabled());
        } finally {
            configs.clearConfigCache("disabled-api-key");
        }
    }

    @Test
    void requiresKeyMaterial() {
        List<Map<String, Object>> entries = List.of(Map.of("pathPrefix", "/orders", "headerName", "X-Key"));
        Assertions.assertThrows(com.networknt.config.ConfigException.class,
                () -> ApiKeyConfig.populatePathPrefixAuths(entries));
    }

    @Test
    void rejectsBadReloadOnceAndRecovers() {
        var configs = com.networknt.config.Config.getInstance();
        var saved = configs.getJsonMapConfig("apikey");
        var log = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(ApiKeyConfig.class);
        var events = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        events.start();
        log.addAppender(events);
        try {
            var valid = Map.of("pathPrefix", "/orders", "headerName", "X-Key", "apiKey", "fixture");
            configs.putInConfigCache("apikey", Map.of("enabled", true, "pathPrefixAuths", List.of(valid)));
            var current = ApiKeyConfig.load();
            configs.putInConfigCache("apikey", Map.of("enabled", true, "pathPrefixAuths", "invalid"));
            Assertions.assertSame(current, ApiKeyConfig.load());
            Assertions.assertSame(current, ApiKeyConfig.load());
            Assertions.assertEquals(1, events.list.stream()
                    .filter(event -> event.getFormattedMessage().contains("Rejected API key reload")).count());
            configs.putInConfigCache("apikey", Map.of("enabled", false));
            Assertions.assertFalse(ApiKeyConfig.load().isEnabled());
            configs.putInConfigCache("apikey", Map.of("enabled", true, "pathPrefixAuths", "invalid"));
            Assertions.assertThrows(com.networknt.config.ConfigException.class, () -> ApiKeyConfig.load());
        } finally {
            log.detachAppender(events);
            events.stop();
            configs.putInConfigCache("apikey", saved);
            ApiKeyConfig.load();
        }
    }

    @Test
    void rejectsAmbiguousPrefixesInListsAndJson() throws Exception {
        var configs = com.networknt.config.Config.getInstance();
        var entries = List.of(Map.of("pathPrefix", "/orders/items", "headerName", "X-Key", "apiKey", "one"),
                Map.of("pathPrefix", "/orders%2Fitems", "headerName", "X-Key", "apiKey", "two"));
        for (Object input : List.of(entries, configs.getMapper().writeValueAsString(entries))) {
            configs.putInConfigCache("ambiguous-api-key", Map.of("enabled", true, "pathPrefixAuths", input));
            try {
                var error = Assertions.assertThrows(com.networknt.config.ConfigException.class,
                        () -> ApiKeyConfig.load("ambiguous-api-key"));
                Assertions.assertTrue(error.getMessage().contains("pathPrefixAuths[1].pathPrefix"));
                Assertions.assertTrue(error.getMessage().contains("pathPrefixAuths[0].pathPrefix"));
            } finally {
                configs.clearConfigCache("ambiguous-api-key");
            }
        }
    }

    @Test
    void rejectsInvalidPrefixesInListsAndJson() throws Exception {
        var configs = com.networknt.config.Config.getInstance();
        var valid = java.util.Map.of("pathPrefix", "/", "headerName", "X-Key", "apiKey", "fixture");
        for (var invalid : List.of(java.util.Map.of(), java.util.Map.of("prefix", "/private"),
                java.util.Map.of("pathPrefix", ""), java.util.Map.of("pathPrefix", "  "),
                java.util.Map.of("pathPrefix", 42), java.util.Map.of("pathPrefix", "orders"))) {
            var entries = List.of(valid, invalid);
            for (Object input : List.of(entries, configs.getMapper().writeValueAsString(entries))) {
                configs.putInConfigCache("invalid-api-key", java.util.Map.of("pathPrefixAuths", input));
                var error = Assertions.assertThrows(com.networknt.config.ConfigException.class,
                        () -> ApiKeyConfig.load("invalid-api-key"));
                Assertions.assertTrue(error.getMessage().contains("pathPrefixAuths[1].pathPrefix"), error.getMessage());
            }
        }
    }
}
