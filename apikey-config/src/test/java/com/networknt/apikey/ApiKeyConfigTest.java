package com.networknt.apikey;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.util.SetSystemProperty;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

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
