package com.networknt.router.middleware;

import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import com.networknt.handler.config.HandlerUtils;
import org.junit.jupiter.api.util.DefaultLocale;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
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

    @Test
    void firstMatchingPrefixWinsInEitherOrder() {
        String name = "serviceDictOverlap";
        Config cache = Config.getInstance();
        try {
            Map<String, String> routes = new LinkedHashMap<>();
            routes.put("/v1/address@get", "address");
            routes.put("/v1@get", "general");
            cache.putInConfigCache(name, Map.of("mapping", routes));
            String request = "get /v1/address/1";
            Assertions.assertEquals("address", HandlerUtils.findServiceEntry(request, ServiceDictConfig.load(name).getMapping())[1]);

            cache.putInConfigCache(name, Map.of("mapping", "/v1@get=general&/v1/address@get=address"));
            Assertions.assertEquals("general", HandlerUtils.findServiceEntry(request, ServiceDictConfig.load(name).getMapping())[1]);
        } finally {
            cache.clearConfigCache(name);
        }
    }

    @Test
    @DefaultLocale("tr-TR")
    void normalizesOnlyMethodCaseAndUsesLastValueForDuplicates() {
        String name = "serviceDictMethodCase";
        Config cache = Config.getInstance();
        try {
            cache.putInConfigCache(name, Map.of("mapping", "/Orders@OPTIONS=options&/Orders@get=first&/Orders@GeT=last&/Orders@GET=final"));
            Assertions.assertEquals(Map.of("options /Orders", "options", "get /Orders", "final"),
                    ServiceDictConfig.load(name).getMapping());
        } finally {
            cache.clearConfigCache(name);
        }
    }

    @Test
    void lastInterleavedMethodVariantWinsWithoutMovingThePrefix() {
        String name = "serviceDictInterleaved";
        Config cache = Config.getInstance();
        try {
            String routes = "/Orders@get=first&/Orders@GET=second&/Orders@get=last";
            cache.putInConfigCache(name, Map.of("mapping", routes));
            Map<String, String> mapping = ServiceDictConfig.load(name).getMapping();
            Assertions.assertEquals("last", HandlerUtils.findServiceEntry("get /Orders", mapping)[1]);

            cache.putInConfigCache(name, Map.of("mapping", "/Orders@get=first&/Orders/new@get=new&/Orders@GET=last"));
            mapping = ServiceDictConfig.load(name).getMapping();
            Assertions.assertEquals("last", HandlerUtils.findServiceEntry("get /Orders/new", mapping)[1]);
        } finally {
            cache.clearConfigCache(name);
        }
    }

    @Test
    void jsonUsesLastInterleavedMethodVariantWithoutMovingThePrefix() {
        String name = "serviceDictJsonInterleaved";
        Config cache = Config.getInstance();
        try {
            String routes = """
                    {"/Orders@get":"first","/Orders@GET":"second","/Orders@get":"last"}
                    """;
            cache.putInConfigCache(name, Map.of("mapping", routes));
            Map<String, String> mapping = ServiceDictConfig.load(name).getMapping();
            Assertions.assertEquals("last", HandlerUtils.findServiceEntry("get /Orders", mapping)[1]);

            String overlapping = """
                    {"/Orders@get":"first","/Orders/new@get":"new","/Orders@GET":"second","/Orders@get":"last"}
                    """;
            cache.putInConfigCache(name, Map.of("mapping", overlapping));
            mapping = ServiceDictConfig.load(name).getMapping();
            Assertions.assertEquals("last", HandlerUtils.findServiceEntry("get /Orders/new", mapping)[1]);
        } finally {
            cache.clearConfigCache(name);
        }
    }

    @Test
    void jsonDoesNotCoerceNumericServiceIdsToStrings() {
        String name = "serviceDictNumericId";
        Config cache = Config.getInstance();
        try {
            cache.putInConfigCache(name, Map.of("mapping", "{\"/Orders@get\":123}"));
            Assertions.assertThrows(ConfigException.class, () -> ServiceDictConfig.load(name));
        } finally {
            cache.clearConfigCache(name);
        }
    }
}
