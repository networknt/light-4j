package com.networknt.token.exchange;

import com.networknt.config.Config;
import com.networknt.token.exchange.handler.TokenExchangeHandler;
import io.undertow.Undertow;
import io.undertow.util.HttpString;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TokenExchangeHandlerReloadTest {
    private static final String NAME = TokenExchangeConfig.CONFIG_NAME;
    private static final HttpString RESULT = new HttpString("X-Exchange-Result");
    private final Config cache = Config.getInstance();
    private Map<String, Object> original;
    private Undertow server;
    private URI base;

    @BeforeEach
    void start() {
        original = cache.getJsonMapConfig(NAME);
        reload(Map.of("/first", "BASIC"), Map.of("first", "one"), Map.of("one", schema("initial")));
        var handler = new TokenExchangeHandler();
        handler.setNext(exchange -> {
            String result = exchange.getRequestHeaders().getFirst(RESULT);
            exchange.getResponseSender().send(result == null ? "unchanged" : result);
        });
        server = Undertow.builder().addHttpListener(0, "127.0.0.1").setHandler(handler).build();
        server.start();
        int port = ((InetSocketAddress) server.getListenerInfo().getFirst().getAddress()).getPort();
        base = URI.create("http://127.0.0.1:" + port);
    }

    @AfterEach
    void stop() {
        try {
            if (server != null) {
                server.stop();
            }
        } finally {
            cache.putInConfigCache(NAME, original);
            TokenExchangeConfig.load();
        }
    }

    @Test
    void usesNewPathClientAndSchemaWithoutRestart() throws Exception {
        assertEquals("initial", exchange("first"));
        reload(Map.of("/first", "BASIC", "/second", "BASIC"), Map.of("first", "one", "second", "two"),
                Map.of("one", schema("initial"), "two", schema("added")));
        assertEquals("added", exchange("second"));
    }

    @Test
    void usesUpdatedSchemaUnderTheSameKey() throws Exception {
        assertEquals("initial", exchange("first"));
        reload(Map.of("/first", "BASIC"), Map.of("first", "one"), Map.of("one", schema("updated")));
        assertEquals("updated", exchange("first"));
    }

    private void reload(Map<String, String> paths, Map<String, String> clients, Map<String, Object> schemas) {
        cache.putInConfigCache(NAME, Map.of("enabled", true, "pathAuthMappings", paths,
                "clientMappings", clients, "tokenSchemas", schemas));
    }

    private static Map<String, Object> schema(String result) {
        // Exercise the cached-token path without calling an external token provider.
        return Map.of("sharedVariables", Map.of("expiration", Long.MAX_VALUE),
                "update", Map.of("headers", Map.of(RESULT.toString(), result)));
    }

    private String exchange(String clientId) throws Exception {
        String credentials = Base64.getEncoder().encodeToString((clientId + ":test").getBytes(StandardCharsets.UTF_8));
        var request = HttpRequest.newBuilder(base.resolve("/" + clientId))
                .header("Authorization", "Basic " + credentials).timeout(Duration.ofSeconds(10)).build();
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            return response.body();
        }
    }
}
