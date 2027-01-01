package com.networknt.proxy;

import com.networknt.config.Config;
import org.junit.jupiter.api.Test;

import java.net.URISyntaxException;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LightProxyHandlerTest {
    @Test
    void customProxyReusesItsSnapshotUntilItsOwnMapIsReplaced() {
        Config config = Config.getInstance();
        var defaults = ProxyConfig.load();
        var values = new HashMap<>(defaults.getMappedConfig());
        String name = "custom-proxy";
        String otherName = "other-proxy";
        String key = "pathPrefixMaxConnectionRetries";
        try {
            values.put(key, Map.of("/pay", 3));
            config.putInConfigCache(name, new HashMap<>(values));
            config.putInConfigCache(otherName, new HashMap<>(values));
            var handler = new LightProxyHandler(name);
            var other = new LightProxyHandler(otherName);
            var first = handler.currentProxy();
            var unchanged = other.currentProxy();
            assertSame(first, handler.currentProxy());

            config.putInConfigCache(name, new HashMap<>(values));
            var refreshed = handler.currentProxy();
            assertNotSame(first.handler(), refreshed.handler());
            assertSame(refreshed, handler.currentProxy());

            values.put(key, Map.of("/pay", 0));
            config.putInConfigCache(name, values);
            var changed = handler.currentProxy();
            assertNotSame(refreshed.handler(), changed.handler());
            assertEquals(0, changed.config().getPathPrefixMaxConnectionRetries().get("/pay"));
            assertSame(changed, handler.currentProxy());
            assertSame(unchanged, other.currentProxy());
            assertSame(defaults, ProxyConfig.load());
        } finally {
            config.clearConfigCache(name);
            config.clearConfigCache(otherName);
        }
    }

    @Test
    void reloadsChangedAndRemovedLimitsAndRetriesFailedRebuilds() {
        Config config = Config.getInstance();
        String name = ProxyConfig.CONFIG_NAME;
        var values = new HashMap<>(config.getJsonMapConfig(name));
        String key = "pathPrefixMaxConnectionRetries";
        try {
            values.put(key, Map.of("/pay", 3));
            config.putInConfigCache(name, new HashMap<>(values));
            var handler = new LightProxyHandler();
            var first = handler.currentProxy();
            assertEquals(3, first.config().getPathPrefixMaxConnectionRetries().get("/pay"));

            var broken = new HashMap<>(values);
            broken.put("hosts", "http://invalid host");
            config.putInConfigCache(name, broken);
            for (int attempt = 0; attempt < 2; attempt++) {
                var failure = assertThrows(RuntimeException.class, handler::currentProxy);
                assertInstanceOf(URISyntaxException.class, failure.getCause());
            }

            values.put(key, Map.of("/pay", 0));
            config.putInConfigCache(name, new HashMap<>(values));
            var changed = handler.currentProxy();
            assertNotSame(first.handler(), changed.handler());
            assertEquals(0, changed.config().getPathPrefixMaxConnectionRetries().get("/pay"));
            assertSame(changed, handler.currentProxy());

            values.remove(key);
            config.putInConfigCache(name, values);
            var removed = handler.currentProxy();
            assertNotSame(changed.handler(), removed.handler());
            assertTrue(removed.config().getPathPrefixMaxConnectionRetries().isEmpty());
        } finally {
            config.clearConfigCache(name);
        }
    }
}
