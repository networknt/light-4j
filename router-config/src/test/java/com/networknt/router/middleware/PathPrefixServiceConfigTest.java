package com.networknt.router.middleware;

import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

public class PathPrefixServiceConfigTest {
    @Test
    public void testLoadConfig() {
        PathPrefixServiceConfig config = PathPrefixServiceConfig.load(PathPrefixServiceConfig.CONFIG_NAME);
        Assertions.assertTrue(config.isEnabled());
        Assertions.assertEquals(3, config.getMapping().size());
    }
    @Test
    public void testJsonMapping() {
        PathPrefixServiceConfig config = PathPrefixServiceConfig.load(PathPrefixServiceConfig.CONFIG_NAME);
        Assertions.assertTrue(config.isEnabled());
        Assertions.assertEquals(3, config.getMapping().size());
        Assertions.assertEquals("party.address-2.0.0", config.getMapping().get("/v2/address"));
    }

    @Test
    void rejectsMalformedJsonMapping() {
        String name = "pathPrefixServiceInvalidMapping";
        Config cache = Config.getInstance();
        try {
            cache.putInConfigCache(name, Map.of("mapping", "{"));
            ConfigException error = Assertions.assertThrows(ConfigException.class, () -> PathPrefixServiceConfig.load(name));
            String prefix = "Invalid JSON in pathPrefixService mapping: ";
            Assertions.assertTrue(error.getMessage().startsWith(prefix));
            Assertions.assertFalse(error.getMessage().substring(prefix.length()).isBlank());
        } finally {
            cache.clearConfigCache(name);
        }
    }

    @Test
    void rejectsListMapping() {
        String name = "pathPrefixServiceList";
        Config cache = Config.getInstance();
        try {
            cache.putInConfigCache(name, Map.of("mapping", List.of("orders")));
            ConfigException error = Assertions.assertThrows(ConfigException.class, () -> PathPrefixServiceConfig.load(name));
            Assertions.assertEquals("pathPrefixService mapping must be a string or map", error.getMessage());
        } finally {
            cache.clearConfigCache(name);
        }
    }
}
