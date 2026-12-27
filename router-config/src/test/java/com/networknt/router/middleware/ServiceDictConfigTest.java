package com.networknt.router.middleware;

import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

public class ServiceDictConfigTest {
    @Test
    public void testLoadConfig() {
        ServiceDictConfig config = ServiceDictConfig.load(ServiceDictConfig.CONFIG_NAME);
        Assertions.assertTrue(config.isEnabled());
        Assertions.assertNull(config.getMapping());
    }

    @Test
    void normalizesJsonMapping() {
        String name = "serviceDictJson";
        Config cache = Config.getInstance();
        try {
            cache.putInConfigCache(name, Map.of("mapping", "{\"orders@get\":\"orders-service\"}"));
            Assertions.assertEquals(Map.of("get /orders", "orders-service"), ServiceDictConfig.load(name).getMapping());
        } finally {
            cache.clearConfigCache(name);
        }
    }

    @Test
    void rejectsListMapping() {
        String name = "serviceDictList";
        Config cache = Config.getInstance();
        try {
            cache.putInConfigCache(name, Map.of("mapping", List.of("orders")));
            ConfigException error = Assertions.assertThrows(ConfigException.class, () -> ServiceDictConfig.load(name));
            Assertions.assertEquals("serviceDict mapping must be a string or map", error.getMessage());
        } finally {
            cache.clearConfigCache(name);
        }
    }

    @Test
    void rejectsMalformedJsonMapping() {
        String name = "serviceDictInvalidJson";
        Config cache = Config.getInstance();
        try {
            cache.putInConfigCache(name, Map.of("mapping", "{"));
            ConfigException error = Assertions.assertThrows(ConfigException.class, () -> ServiceDictConfig.load(name));
            Assertions.assertTrue(error.getMessage().startsWith("Invalid JSON in serviceDict mapping: "));
            Assertions.assertFalse(error.getMessage().substring(error.getMessage().indexOf(':') + 1).isBlank());
            cache.putInConfigCache(name, Map.of("mapping", "{}"));
            Assertions.assertTrue(ServiceDictConfig.load(name).getMapping().isEmpty());
            cache.putInConfigCache(name, Map.of("mapping", "orders@get=orders-service"));
            Assertions.assertEquals(Map.of("get /orders", "orders-service"), ServiceDictConfig.load(name).getMapping());
        } finally {
            cache.clearConfigCache(name);
        }
    }
}
