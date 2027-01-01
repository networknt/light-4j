package com.networknt.router;

import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RouterConfigRetryTest {
    @Test
    void reloadsRetryLimitsFromMapAndJsonAndClearsRemovedLimits() {
        Config config = Config.getInstance();
        String name = RouterConfig.CONFIG_NAME;
        Map<String, Object> values = new HashMap<>(config.getJsonMapConfig(name));
        String key = "pathPrefixMaxConnectionRetries";
        try {
            values.put(key, Map.of("/pay", 0, "/read", "2"));
            config.putInConfigCache(name, values);
            RouterConfig first = RouterConfig.load();
            assertEquals(Map.of("/pay", 0, "/read", 2), first.getPathPrefixMaxConnectionRetries());

            values = new HashMap<>(values);
            values.put(key, "{\"/pay\":1}");
            config.putInConfigCache(name, values);
            assertEquals(Map.of("/pay", 1), RouterConfig.load().getPathPrefixMaxConnectionRetries());
            assertEquals(0, first.getPathPrefixMaxConnectionRetries().get("/pay"));

            values = new HashMap<>(values);
            values.remove(key);
            config.putInConfigCache(name, values);
            assertTrue(RouterConfig.load().getPathPrefixMaxConnectionRetries().isEmpty());

            values = new HashMap<>(values);
            values.put(key, Map.of("/pay", -1));
            config.putInConfigCache(name, values);
            assertThrows(ConfigException.class, () -> RouterConfig.load());
        } finally {
            config.clearConfigCache(name);
        }
    }
}
