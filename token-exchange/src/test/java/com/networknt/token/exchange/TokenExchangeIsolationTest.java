package com.networknt.token.exchange;

import com.networknt.config.Config;
import com.networknt.token.exchange.schema.TokenSchema;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class TokenExchangeIsolationTest {
    private final HttpClient client = HttpClient.newHttpClient();
    private final AtomicInteger calls = new AtomicInteger();
    private final CountDownLatch arrivals = new CountDownLatch(2);
    private HttpServer provider;
    private TokenSchema schema;
    private TokenExchangeService service;

    @BeforeEach
    void startProvider() throws Exception {
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/token", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                String subject = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)
                        .substring("subject=".length());
                String caller = exchange.getRequestHeaders().getFirst("X-Caller");
                if (caller != null) {
                    arrivals.countDown();
                    try {
                        if (!arrivals.await(5, TimeUnit.SECONDS)) {
                            exchange.sendResponseHeaders(503, -1);
                            return;
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    subject = caller;
                }
                exchange.getResponseHeaders().set("X-Issued", "issued-" + subject);
                exchange.sendResponseHeaders(200, -1);
            }
        });
        provider.setExecutor(command -> Thread.startVirtualThread(command));
        provider.start();
    }

    @AfterEach
    void stopProvider() {
        provider.stop(0);
        client.close();
    }

    private void configure(String subject, Map<String, String> headers) {
        String url = "http://127.0.0.1:" + provider.getAddress().getPort() + "/token";
        var definition = Map.of(
                "sharedVariables", Map.of("tokenTtl", 3600, "client", "shared"),
                "request", Map.of("url", url, "cacheHttpClient", true, "type", "application/x-www-form-urlencoded",
                        "headers", headers, "body", Map.of("subject", subject)),
                "source", Map.of("headers", List.of(Map.of("source", "x-issued", "destination", "!ref(accessToken)"))),
                "update", Map.of("headers", Map.of("Result", "!ref(accessToken)!ref(request.path)")));
        schema = Config.getInstance().getMapper().convertValue(definition, TokenSchema.class);
        schema.getTokenRequest().setHttpClient(client);
        service = new TokenExchangeService(new TokenExchangeConfig() {
            @Override
            public Map<String, TokenSchema> getTokenSchemas() {
                return Map.of("one", schema);
            }
        });
    }

    private String exchange(String caller) throws InterruptedException {
        class Caller implements RequestContext.Parser {
            private String result;

            @Override
            public RequestContext parseContext() {
                return new RequestContext("one", Map.of("Authorization", "Bearer " + caller, "User", caller),
                        Map.of(), "/" + caller);
            }

            @Override
            public void updateRequest(Map<String, Object> updates) {
                var headers = (Map<?, ?>) updates.get(TokenExchangeService.REQUEST_HEADERS);
                result = (String) ((Map<?, ?>) headers.get(TokenExchangeService.UPDATE)).get("Result");
            }
        }
        var parser = new Caller();
        service.transform(parser);
        return parser.result;
    }

    @Test
    void bearerBodyUsesFreshVariablesForEachCaller() throws Exception {
        configure("!ref(request.bearerToken)", Map.of());
        assertEquals("issued-first/first", exchange("first"));
        assertEquals("issued-second/second", exchange("second"));
        assertEquals(2, calls.get());
        assertNull(schema.getSharedVariables().get("accessToken"));
        assertEquals(0, schema.getSharedVariables().getExpiration());
    }

    @Test
    void providerHeadersAreIsolatedDuringConcurrentExchanges() throws Exception {
        configure("!ref(client)", Map.of("X-Caller", "!ref(client)-!ref(request.header.User)"));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> exchange("first"));
            var second = executor.submit(() -> exchange("second"));
            assertEquals("issued-shared-first/first", first.get(10, TimeUnit.SECONDS));
            assertEquals("issued-shared-second/second", second.get(10, TimeUnit.SECONDS));
        }
        assertEquals(2, calls.get());
        assertNull(schema.getSharedVariables().get("accessToken"));
    }

    @Test
    void updateOnlyReferencesPreserveSharedTokenReuse() throws Exception {
        configure("!ref(client)", Map.of());
        assertEquals("issued-shared/first", exchange("first"));
        assertEquals("issued-shared/second", exchange("second"));
        assertEquals(1, calls.get());
    }
}
