package com.networknt.router.middleware;

import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

public class PathServiceConfigTest {
    @Test
    public void testLoadConfig() {
        PathServiceConfig config = PathServiceConfig.load(PathServiceConfig.CONFIG_NAME);
        Assertions.assertTrue(config.isEnabled());
        Assertions.assertNull(config.getMapping());
    }

    @Test
    void rejectsMalformedJsonMapping() {
        String name = "pathServiceInvalidMapping";
        Config cache = Config.getInstance();
        try {
            cache.putInConfigCache(name, Map.of("mapping", "{"));
            ConfigException error = Assertions.assertThrows(ConfigException.class, () -> PathServiceConfig.load(name));
            String prefix = "Invalid JSON in pathService mapping: ";
            Assertions.assertTrue(error.getMessage().startsWith(prefix));
            Assertions.assertFalse(error.getMessage().substring(prefix.length()).isBlank());
        } finally {
            cache.clearConfigCache(name);
        }
    }

    @Test
    void rejectsListMapping() {
        String name = "pathServiceList";
        Config cache = Config.getInstance();
        try {
            cache.putInConfigCache(name, Map.of("mapping", List.of("orders")));
            ConfigException error = Assertions.assertThrows(ConfigException.class, () -> PathServiceConfig.load(name));
            Assertions.assertEquals("pathService mapping must be a string or map", error.getMessage());
        } finally {
            cache.clearConfigCache(name);
        }
    }
}
