package com.networknt.proxy;

import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ProxyConfigRetryTest {
    @Test
    void reloadsRetryLimitsFromMapAndJsonAndClearsRemovedLimits() {
        Config config = Config.getInstance();
        String name = ProxyConfig.CONFIG_NAME;
        Map<String, Object> values = new HashMap<>(config.getJsonMapConfig(name));
        String key = "pathPrefixMaxConnectionRetries";
        try {
            values.put(key, Map.of("/pay", 0, "/read", "2"));
            config.putInConfigCache(name, values);
            ProxyConfig first = ProxyConfig.load();
            assertEquals(Map.of("/pay", 0, "/read", 2), first.getPathPrefixMaxConnectionRetries());

            values = new HashMap<>(values);
            values.put(key, "{\"/pay\":1}");
            config.putInConfigCache(name, values);
            assertEquals(Map.of("/pay", 1), ProxyConfig.load().getPathPrefixMaxConnectionRetries());
            assertEquals(0, first.getPathPrefixMaxConnectionRetries().get("/pay"));

            values = new HashMap<>(values);
            values.remove(key);
            config.putInConfigCache(name, values);
            assertTrue(ProxyConfig.load().getPathPrefixMaxConnectionRetries().isEmpty());

            values = new HashMap<>(values);
            values.put(key, Map.of("/pay", -1));
            config.putInConfigCache(name, values);
            assertThrows(ConfigException.class, () -> ProxyConfig.load());
        } finally {
            config.clearConfigCache(name);
        }
    }
}
