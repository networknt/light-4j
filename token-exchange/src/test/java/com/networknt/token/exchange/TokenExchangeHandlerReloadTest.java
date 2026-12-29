package com.networknt.token.exchange;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.networknt.config.Config;
import com.networknt.status.Status;
import com.networknt.token.exchange.handler.TokenExchangeHandler;
import com.sun.net.httpserver.HttpServer;
import io.undertow.Undertow;
import io.undertow.util.HttpString;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TokenExchangeHandlerReloadTest {
    private static final String NAME = TokenExchangeConfig.CONFIG_NAME;
    private static final HttpString RESULT = new HttpString("X-Exchange-Result");
    private final Config cache = Config.getInstance();
    private Map<String, Object> original;
    private Undertow server;
    private URI base;
    private final AtomicInteger forwarded = new AtomicInteger();

    @BeforeEach
    void start() {
        original = cache.getJsonMapConfig(NAME);
        reload(Map.of("/first", "BASIC"), Map.of("first", "one"), Map.of("one", schema("initial")));
        var handler = new TokenExchangeHandler();
        handler.setNext(exchange -> {
            exchange.getResponseHeaders().put(new HttpString("X-IO-Thread"), Boolean.toString(exchange.isInIoThread()));
            forwarded.incrementAndGet();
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

    @Test
    void providerFailureAfterReloadStopsTheChain() throws Exception {
        assertProviderFailure("TOKEN_EXCHANGE_FAILED", "Token exchange failed with provider HTTP 503.", "ERROR");
    }

    @Test
    void providerFailureWithLegacyStatusCatalog() throws Exception {
        var catalog = Status.getConfig();
        var saved = catalog.remove("ERR11648");
        try {
            assertProviderFailure("TOKEN_EXCHANGE_FAILED", "Token exchange failed with provider HTTP 503.", "ERROR");
        } finally {
            if (saved != null) {
                catalog.put("ERR11648", saved);
            }
        }
    }

    @Test
    void providerFailurePreservesCatalogTextWithoutStatusCode() throws Exception {
        var catalog = Status.getConfig();
        var saved = catalog.put("ERR11648", Map.of("message", "CUSTOM_FAILURE",
                "description", "Custom %s", "severity", "WARN"));
        try {
            assertProviderFailure("CUSTOM_FAILURE", "Custom with provider HTTP 503", "WARN");
        } finally {
            if (saved == null) {
                catalog.remove("ERR11648");
            } else {
                catalog.put("ERR11648", saved);
            }
        }
    }

    private void assertProviderFailure(String message, String description, String severity) throws Exception {
        assertEquals("initial", exchange("first"));
        var calls = new AtomicInteger();
        var provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/token", exchange -> {
            calls.incrementAndGet();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        provider.start();
        try (var client = HttpClient.newHttpClient()) {
            String url = "http://127.0.0.1:" + provider.getAddress().getPort() + "/token";
            var schema = Map.of("request", Map.of("url", url, "cacheHttpClient", true, "type", "application/json", "body", Map.of("key", "test")),
                    "update", Map.of("headers", Map.of("Authorization", "Bearer !ref(accessToken)")));
            reload(Map.of("/first", "BASIC"), Map.of("first", "one"), Map.of("one", schema));
            TokenExchangeConfig.load().getTokenSchemas().get("one").getTokenRequest().setHttpClient(client);

            var response = send("first");
            assertEquals(1, calls.get());
            assertEquals(401, response.statusCode());
            assertTrue(response.body().contains("ERR11648"), response.body());
            assertTrue(response.body().contains(message), response.body());
            assertTrue(response.body().contains(description), response.body());
            assertTrue(response.body().contains(severity), response.body());
            assertEquals(1, forwarded.get(), "Only the request before reload should reach the next handler");
        } finally {
            provider.stop(0);
        }
    }

    @Test
    void reloadCanDisableExchangeWithConflictingPrefixes() throws Exception {
        assertEquals("initial", exchange("first"));
        var paths = Map.of("/first", "BASIC", "//first", "JWT_BEARER");
        cache.putInConfigCache(NAME, Map.of("enabled", false, "pathAuthMappings", paths));
        assertEquals("unchanged", exchange("first"));
        cache.putInConfigCache(NAME, Map.of("enabled", true, "pathAuthMappings", paths));
        assertThrows(IllegalArgumentException.class, () -> TokenExchangeConfig.load());
    }

    @Test
    void rejectedReloadLogsOnlySafePrefixDetails() {
        TokenExchangeConfig.load();
        var logger = (Logger) LoggerFactory.getLogger(TokenExchangeConfig.class);
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try {
            var paths = Map.of("/first", "BASIC", "//first", "JWT_BEARER");
            cache.putInConfigCache(NAME, Map.of("enabled", true, "pathAuthMappings", paths));
            TokenExchangeConfig.load();
            TokenExchangeConfig.load();
            cache.putInConfigCache(NAME, Map.of("enabled", true, "defaultAuthType", "PRIVATE_VALUE"));
            TokenExchangeConfig.load();

            var messages = events.list.stream().map(ILoggingEvent::getFormattedMessage)
                    .filter(message -> message.contains("Rejected token exchange reload")).toList();
            assertEquals(2, messages.size());
            assertTrue(messages.getFirst().contains("Duplicate pathAuthMappings prefix after normalization: /first"));
            assertTrue(messages.getLast().contains("IllegalArgumentException"));
            assertTrue(events.list.stream().noneMatch(event -> event.getFormattedMessage().contains("PRIVATE_VALUE")));
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }

    @Test
    void duplicateNormalizedPrefixesKeepActiveConfigurationOnReload() throws Exception {
        assertEquals("initial", exchange("first"));
        reload(Map.of("/first", "BASIC", "//first", "JWT_BEARER"), Map.of("first", "one"), Map.of("one", schema("bad")));
        assertEquals("initial", exchange("first"));
    }

    @Test
    void pathParametersAreRemovedOnlyForPolicyLookup() throws Exception {
        reload(Map.of("/files/private", "BASIC"), Map.of("first", "one"), Map.of("one", schema("!ref(request.path)")));
        String path = "/files%3Bv=1%2Fprivate/x";
        // Undertow decodes the semicolon in getRequestPath() but leaves the encoded slash.
        assertEquals("/files;v=1%2Fprivate/x", sendPath(path, basic("first")).body());
    }

    @Test
    void invalidReloadKeepsActiveConfigurationUntilCorrected() throws Exception {
        assertEquals("initial", exchange("first"));
        cache.putInConfigCache(NAME, Map.of("enabled", true, "defaultAuthType", "BASICS"));
        assertEquals("initial", exchange("first"));
        assertEquals("initial", exchange("first"));
        reload(Map.of("/first", "BASIC"), Map.of("first", "one"), Map.of("one", schema("corrected")));
        assertEquals("corrected", exchange("first"));
    }

    @Test
    void malformedTokenSchemaKeepsActiveConfigurationUntilCorrected() throws Exception {
        assertEquals("initial", exchange("first"));
        var invalid = Map.of("request", Map.of("enableHttp2", "notabool"));
        reload(Map.of("/first", "BASIC"), Map.of("first", "one"), Map.of("one", invalid));
        assertEquals("initial", exchange("first"));
        reload(Map.of("/first", "BASIC"), Map.of("first", "one"), Map.of("one", schema("corrected")));
        assertEquals("corrected", exchange("first"));
    }

    @Test
    void invalidActivationCannotFallBackToDisabledConfiguration() {
        cache.putInConfigCache(NAME, Map.of("enabled", false));
        TokenExchangeConfig.load();
        cache.putInConfigCache(NAME, Map.of("enabled", true, "defaultAuthType", "BASICS"));
        assertThrows(IllegalArgumentException.class, () -> TokenExchangeConfig.load());
    }

    @Test
    void rejectsDotSegmentsBeforeResolvingTheAuthType() throws Exception {
        reload(Map.of("/pay", "BASIC", "/payments", "JWT_BEARER"), Map.of("first", "one"), Map.of("one", schema("initial")));
        for (String path : new String[] { "/pay/../payments/x", "/pay/./x", "/pay/%2e%2e/payments/x", "/pay/..%2fpayments/x", "/pay/..;a=b/payments/x" }) {
            for (String authorization : new String[] { "Bearer original", null }) {
                var response = sendPath(path, authorization);
                assertEquals(400, response.statusCode(), path);
                assertTrue(response.body().contains("ERR10099"), path);
            }
        }
        assertEquals(0, forwarded.get(), "A rejected request must not reach the next handler");
    }

    @Test
    void encodedSeparatorsUseTheSameAuthMapping() throws Exception {
        reload(Map.of("/payments/api", "BASIC"), Map.of("first", "one"), Map.of("one", schema("!ref(request.path)")));
        for (String path : List.of("/payments%2Fapi/x", "/payments%5Capi/x", "/payments%2f/api/x", "/payments%5capi/x")) {
            var response = sendPath(path, basic("first"));
            assertEquals(200, response.statusCode());
            assertEquals(path, response.body());
        }
    }

    @Test
    void repeatedSlashesUseTheSameAuthMapping() throws Exception {
        reload(Map.of("/payments/api", "BASIC"), Map.of("first", "one"), Map.of("one", schema("!ref(request.path)")));
        for (String path : List.of("//payments/api/x", "/payments///api/x")) {
            var response = sendPath(path, basic("first"));
            assertEquals(200, response.statusCode());
            assertEquals(path, response.body());
        }
    }

    @Test
    void onlyCompletedExchangesLogSuccess() throws Exception {
        var logger = (Logger) LoggerFactory.getLogger("com.networknt.token.exchange");
        var previous = logger.getLevel();
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        logger.setLevel(Level.DEBUG);
        try {
            assertEquals("unchanged", exchange("unknown"));
            assertEquals("unchanged", sendPath("/first", "Bearer original").body());
            assertEquals("unchanged", sendPath("/first", basic("unmapped")).body());
            assertTrue(events.list.stream()
                    .noneMatch(event -> "Token exchange successful.".equals(event.getFormattedMessage())));
            assertEquals("initial", exchange("first"));
            assertEquals(1, events.list.stream()
                    .filter(event -> "Token exchange successful.".equals(event.getFormattedMessage())).count());
        } finally {
            logger.setLevel(previous);
            logger.detachAppender(events);
            events.stop();
        }
    }

    @Test
    void acceptsDotsInsideSegmentNames() throws Exception {
        reload(Map.of("/", "BASIC"), Map.of("first", "one"), Map.of("one", schema("initial")));
        for (String path : new String[] { "/.well-known", "/file.txt", "/pay/..x" }) {
            var response = sendPath(path, basic("first"));
            assertEquals(200, response.statusCode(), path);
            assertEquals("initial", response.body(), path);
        }
    }

    @Test
    void disabledHandlerForwardsDotSegments() throws Exception {
        cache.putInConfigCache(NAME, Map.of("enabled", false));
        assertEquals(200, sendPath("/pay/../payments/x", "Bearer original").statusCode());
        assertEquals(1, forwarded.get());
    }

    @Test
    void handlerResolvesFirstQueryValueOffTheIoThread() throws Exception {
        reload(Map.of("/first", "BASIC"), Map.of("first", "one"), Map.of("one", schema("!ref(request.query.region)")));
        var response = send("first", "?region=east&region=west");
        assertEquals("east", response.body());
        assertEquals("false", response.headers().firstValue("X-IO-Thread").orElseThrow());
    }

    @Test
    void callerDependentSchemaCannotRotateSharedVariables() {
        var request = Map.of("headers", Map.of("Caller", "!ref(request.header.User)"),
                "body", Map.of("refresh_token", "!ref(sharedVariables.refreshToken)"));
        var source = Map.of("body", List.of(Map.of("source", "refresh_token", "destination", "!ref(refreshToken)")));
        reload(Map.of("/first", "BASIC"), Map.of("first", "one"),
                Map.of("one", Map.of("request", request, "source", source)));
        var error = assertThrows(IllegalArgumentException.class, TokenExchangeConfig::new);
        assertEquals("Caller-dependent token schema one cannot reuse a provider response variable in its next request",
                error.getMessage());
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
        var response = send(clientId);
        assertEquals(200, response.statusCode());
        return response.body();
    }

    private HttpResponse<String> send(String clientId) throws Exception {
        return send(clientId, "");
    }

    private HttpResponse<String> send(String clientId, String query) throws Exception {
        return sendPath("/" + clientId + query, basic(clientId));
    }

    private static String basic(String clientId) {
        return "Basic " + Base64.getEncoder().encodeToString((clientId + ":test").getBytes(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> sendPath(String path, String authorization) throws Exception {
        // URI.resolve would normalize dot segments before the request is sent.
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
