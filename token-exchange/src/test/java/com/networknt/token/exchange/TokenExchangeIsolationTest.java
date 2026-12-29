package com.networknt.token.exchange;

import com.networknt.client.ClientConfig;
import com.networknt.config.Config;
import com.networknt.token.exchange.exception.TokenRequestException;
import com.networknt.token.exchange.schema.RequestSchema;
import com.networknt.token.exchange.schema.SourceSchema.SourceDestinationDefinition;
import com.networknt.token.exchange.schema.TokenSchema;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class TokenExchangeIsolationTest {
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
                    if (exchange.getRequestHeaders().getFirst("X-Assertion") == null) {
                        exchange.sendResponseHeaders(400, -1);
                        return;
                    }
                    arrivals.countDown();
                    try {
                        if (!arrivals.await(5, TimeUnit.SECONDS)) {
                            exchange.sendResponseHeaders(503, -1);
                            return;
                        }
                    } catch (InterruptedException _) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    subject = caller;
                }
                if (!subject.equals("missing")) {
                    exchange.getResponseHeaders().set("X-Issued", "issued-" + subject);
                }
                exchange.sendResponseHeaders(200, -1);
            }
        });
        provider.setExecutor(command -> Thread.startVirtualThread(command));
        provider.start();
    }

    @AfterEach
    void stopProvider() {
        provider.stop(0);
        if (schema != null && schema.getTokenRequest().getHttpClient() != null) {
            schema.getTokenRequest().getHttpClient().close();
        }
    }

    private void configure(String subject, Map<String, String> headers) throws Exception {
        configure(subject, headers, Map.of());
    }

    private void configure(String subject, Map<String, String> headers, Map<String, Object> options) throws Exception {
        String url = "http://127.0.0.1:" + provider.getAddress().getPort() + "/token";
        var request = new HashMap<String, Object>(options);
        request.put("url", url);
        request.put("type", "application/x-www-form-urlencoded");
        request.put("headers", headers);
        request.put("body", Map.of("subject", subject));
        // Use the JVM SSL context for the loopback client without loading installation-specific trust stores.
        request.put("cacheSSLContext", true);
        request.put("sslContextSchema", Map.of());
        var definition = Map.of(
                "sharedVariables", Map.of("tokenTtl", 3600, "client", "shared"),
                "request", request,
                "source", Map.of("headers", List.of(Map.of("source", "X-Issued", "destination", "!ref(accessToken)"))),
                "update", Map.of("headers", Map.of("Result", "!ref(accessToken)!ref(request.path)")));
        schema = Config.getInstance().getMapper().convertValue(definition, TokenSchema.class);
        schema.getTokenRequest().setSslContext(SSLContext.getDefault());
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
        var keyStore = Map.of("name", "client.keystore", "alias", "client", "password", "password", "keyPass", "password");
        var jwt = Map.of("algorithm", "SHA256withRSA", "keyStore", keyStore);
        configure("!ref(client)", Map.of("X-Caller", "!ref(client)-!ref(request.header.User)",
                "X-Assertion", "!ref(constructedJwt)"), Map.of("jwtSchema", jwt));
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
        configure("!ref(client)", Map.of(), Map.of("cacheHttpClient", true));
        var initial = schema.getSharedVariables();
        assertEquals("issued-shared/first", exchange("first"));
        assertNull(initial.get("accessToken"));
        assertEquals("issued-shared", schema.getSharedVariables().get("accessToken"));
        assertFalse(schema.getTokenRequest().getHttpClient().isTerminated());
        assertEquals("issued-shared/second", exchange("second"));
        assertEquals(1, calls.get());
    }

    @Test
    void missingProviderHeaderStopsTheExchange() throws Exception {
        configure("!ref(request.bearerToken)", Map.of());
        assertThrows(IllegalStateException.class, () -> exchange("missing"));
    }

    @Test
    void uncachedClientsCloseOnSuccessAndTimeout() throws Exception {
        configure("!ref(request.bearerToken)", Map.of());
        var request = schema.getTokenRequest();
        assertFalse(request.isCacheHttpClient());
        class TrackingFactory extends TokenHttpClientFactory {
            HttpClient created;

            TrackingFactory() {
                super(new TokenKeyStoreManager(), null, 0);
            }

            @Override
            public HttpClient getOrCreateClient(RequestSchema settings) {
                created = super.getOrCreateClient(settings);
                return created;
            }
        }
        var factory = new TrackingFactory();
        var outbound = factory.buildRequest(request, Map.of(), Map.of("subject", "first"));
        assertEquals(Duration.ofMillis(ClientConfig.get().getRequest().getTimeout()), outbound.timeout().orElseThrow());
        assertEquals(200, factory.exchange(request, outbound).statusCode());
        assertTrue(factory.created.isTerminated());

        var release = new CountDownLatch(1);
        provider.createContext("/stalled", exchange -> {
            try (exchange) {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            var stalled = HttpRequest.newBuilder(outbound.uri().resolve("/stalled"))
                    .timeout(Duration.ofMillis(250)).build();
            assertThrows(TokenRequestException.class, () -> factory.exchange(request, stalled));
            assertTrue(factory.created.isTerminated());
        } finally {
            release.countDown();
        }
    }

    @Test
    void timeoutIncludesResponseBodyAndClosesUncachedClient() throws Exception {
        configure("!ref(request.bearerToken)", Map.of());
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        provider.createContext("/partial", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 2);
                exchange.getResponseBody().write('{');
                exchange.getResponseBody().flush();
                started.countDown();
                release.await(8, TimeUnit.SECONDS);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            }
        });
        var factory = new TokenHttpClientFactory(new TokenKeyStoreManager(), null, 0);
        var settings = schema.getTokenRequest();
        var request = HttpRequest.newBuilder(URI.create(settings.getUrl()).resolve("/partial"))
                .timeout(Duration.ofSeconds(1)).build();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = executor.submit(() -> assertThrows(TokenRequestException.class,
                    () -> factory.exchange(settings, request)));
            try {
                assertTrue(started.await(3, TimeUnit.SECONDS));
                result.get(4, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void optionalRefreshTokenIsRetainedUntilRotation() throws Exception {
        configure("!ref(refreshToken)", Map.of());
        schema.getSharedVariables().set("refreshToken", "original");
        var mapping = Config.getInstance().getMapper().convertValue(Map.of(
                "source", "refresh_token", "destination", "!ref(refreshToken)", "optional", true),
                SourceDestinationDefinition.class);
        schema.getTokenSource().setBody(List.of(mapping));
        provider.removeContext("/token");
        provider.createContext("/token", exchange -> {
            try (exchange) {
                var form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("X-Issued", form);
                String json = switch (calls.incrementAndGet()) {
                    case 2 -> "{\"refresh_token\":\"rotated\"}";
                    case 4 -> "{\"refresh_token\":\"\"}";
                    case 5 -> "{\"refresh_token\":null}";
                    default -> "{}";
                };
                byte[] body = json.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        assertEquals("subject=original/first", exchange("first"));
        schema.getSharedVariables().setExpiration(0);
        assertEquals("subject=original/second", exchange("second"));
        schema.getSharedVariables().setExpiration(0);
        assertEquals("subject=rotated/third", exchange("third"));
        schema.getSharedVariables().setExpiration(0);
        assertThrows(IllegalStateException.class, () -> exchange("fourth"));
        assertThrows(IllegalStateException.class, () -> exchange("fifth"));
        assertEquals("rotated", schema.getSharedVariables().get("refreshToken"));
    }
}
