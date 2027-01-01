package com.networknt.router;

import com.networknt.config.Config;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RouterHandlerReloadTest {
    @Test
    void reloadsChangedAndRemovedLimits() {
        Config config = Config.getInstance();
        String name = RouterConfig.CONFIG_NAME;
        var values = new HashMap<>(config.getJsonMapConfig(name));
        String key = "pathPrefixMaxConnectionRetries";
        try {
            values.put("httpsEnabled", false);
            values.put(key, Map.of("/pay", 3));
            config.putInConfigCache(name, new HashMap<>(values));
            var handler = new RouterHandler();
            var first = handler.currentProxy();
            assertEquals(3, first.config().getPathPrefixMaxConnectionRetries().get("/pay"));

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
