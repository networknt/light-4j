package com.networknt.router.middleware;

import com.networknt.config.Config;
import com.networknt.httpstring.HttpStringConstants;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.Methods;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Isolated
class ServiceDictHandlerTest {
    @Test
    void optionsMatchesServiceMappingInTurkishLocale() throws Exception {
        Config cache = Config.getInstance();
        String name = ServiceDictConfig.CONFIG_NAME;
        var previous = cache.getJsonMapConfig(name);
        Locale original = Locale.getDefault();
        Locale display = Locale.getDefault(Locale.Category.DISPLAY);
        Locale format = Locale.getDefault(Locale.Category.FORMAT);
        try {
            cache.clearConfigCache(name);
            cache.putInConfigCache(name, Map.of("mapping", Map.of("/orders@options", "orders")));
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            var exchange = new HttpServerExchange(null);
            exchange.setRequestURI("/orders");
            exchange.setRequestMethod(Methods.OPTIONS);
            new ServiceDictHandler().serviceDict(exchange);
            assertEquals("orders", exchange.getRequestHeaders().getFirst(HttpStringConstants.SERVICE_ID));
        } finally {
            Locale.setDefault(original);
            Locale.setDefault(Locale.Category.DISPLAY, display);
            Locale.setDefault(Locale.Category.FORMAT, format);
            cache.clearConfigCache(name);
            if (previous != null) cache.putInConfigCache(name, previous);
        }
    }
}
