package com.networknt.security;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.networknt.apikey.ApiKeyHandler;
import com.networknt.basicauth.BasicAuthHandler;
import com.networknt.client.oauth.TokenInfo;
import com.networknt.config.Config;
import com.networknt.monad.Result;
import com.networknt.monad.Success;
import com.networknt.handler.Handler;
import com.networknt.handler.MiddlewareHandler;
import com.networknt.status.Status;
import io.undertow.Undertow;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.Headers;
import io.undertow.util.HttpString;
import org.jose4j.jwt.JwtClaims;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Isolated
class UnifiedSecurityPolicyTest {
    private static final String BASIC = "Basic dGVzdDpmaXh0dXJl";
    private static final String JWT = "Bearer eyJ.fixture.token";
    private static final String SWT = "Bearer opaque-fixture";
    private final Map<String, HttpHandler> handlers = Handler.getHandlers();
    private final Map<String, HttpHandler> saved = new HashMap<>(handlers);
    private final UnifiedSecurityHandler unified = new UnifiedSecurityHandler();
    private String verifiedBy;

    @BeforeEach
    void configure() {
        Config config = Config.getInstance();
        config.clearConfigCache(UnifiedSecurityConfig.CONFIG_NAME);
        config.putInConfigCache(UnifiedSecurityConfig.CONFIG_NAME, Map.of(
                "enabled", true, "anonymousPrefixes", List.of("/jwt/public", "/health", "/public/"),
                "pathPrefixAuths", List.of(
                        Map.of("prefix", "/jwt", "jwt", true),
                        Map.of("prefix", "/sjwt", "sjwt", true),
                        Map.of("prefix", "/swt", "swt", true),
                        Map.of("prefix", "/basic", "basic", true),
                        Map.of("prefix", "/apikey", "apikey", true),
                        Map.of("prefix", "/healthcare", "jwt", true),
                        Map.of("prefix", "/dual", "jwt", true, "sjwt", true),
                        Map.of("prefix", "/both", "jwt", true, "swt", true),
                        Map.of("prefix", "/mixed", "basic", true, "apikey", true),
                        Map.of("prefix", "/empty"))));
        register(true);
    }

    private void register(boolean enabled) {
        Config config = Config.getInstance();
        config.clearConfigCache("policy-basic");
        config.clearConfigCache("policy-apikey");
        config.putInConfigCache("policy-basic", Map.of("enabled", enabled, "users", List.of(
                Map.of("username", "test", "password", "fixture", "paths", List.of("/")))));
        config.putInConfigCache("policy-apikey", Map.of("enabled", enabled, "hashEnabled", false,
                "pathPrefixAuths", List.of(Map.of("pathPrefix", "/apikey", "headerName", "X-Key", "apiKey", "fixture"))));
        handlers.put("basic", new BasicAuthHandler("policy-basic"));
        handlers.put("apikey", new ApiKeyHandler("policy-apikey"));
        for (String alias : List.of("jwt", "sjwt")) {
            handlers.put(alias, new AbstractJwtVerifyHandler() {
                public boolean isEnabled() { return enabled; }
                public boolean isSkipAuth(HttpServerExchange exchange) { return false; }
                public Status handleJwt(HttpServerExchange exchange, String prefix, String path, List<String> ids) {
                    assertEquals(JWT, exchange.getRequestHeaders().getFirst(Headers.AUTHORIZATION));
                    verifiedBy = alias;
                    return null;
                }
            });
        }
        handlers.put("swt", new AbstractSwtVerifyHandler() {
            public boolean isEnabled() { return enabled; }
            public List<String> getSpecScopes(HttpServerExchange exchange, Map<String, Object> audit) { return List.of(); }
            public Status handleSwt(HttpServerExchange exchange, String path, List<String> ids) {
                assertTrue(List.of(SWT, JWT).contains(exchange.getRequestHeaders().getFirst(Headers.AUTHORIZATION)));
                verifiedBy = "swt";
                return null;
            }
        });
    }

    @AfterEach
    void restore() {
        handlers.clear();
        handlers.putAll(saved);
        for (String name : List.of(UnifiedSecurityConfig.CONFIG_NAME, "policy-basic", "policy-apikey")) {
            Config.getInstance().clearConfigCache(name);
        }
    }

    private HttpServerExchange request(String path, String authorization) {
        var exchange = new HttpServerExchange(null);
        exchange.setRequestPath("/" + path);
        if (authorization != null) exchange.getRequestHeaders().put(Headers.AUTHORIZATION, authorization);
        if (path.equals("apikey")) exchange.getRequestHeaders().put(new HttpString("X-Key"), "fixture");
        return exchange;
    }

    private String credentials(String path) {
        return switch (path) {
            case "basic" -> BASIC;
            case "jwt", "sjwt" -> JWT;
            case "swt" -> SWT;
            default -> null;
        };
    }

    @ParameterizedTest
    @ValueSource(strings = {"enabled", "disabled", "missing"})
    void rejectsBasicBeforeHandlerLookup(String registration) throws Exception {
        if (registration.equals("disabled")) register(false);
        if (registration.equals("missing")) handlers.remove("basic");
        Status result = unified.verifyUnifiedSecurity(request("jwt", BASIC));
        assertNotNull(result);
        assertEquals("ERR12003", result.getCode());
        assertFalse(result.toString().contains(BASIC));
    }

    @ParameterizedTest
    @ValueSource(strings = {JWT, SWT})
    void rejectsBearerOnBasicOnlyPath(String header) throws Exception {
        Status result = unified.verifyUnifiedSecurity(request("basic", header));
        assertNotNull(result);
        assertEquals("ERR12003", result.getCode());
        assertFalse(result.toString().contains(header));
        assertNull(verifiedBy);
    }

    @ParameterizedTest
    @ValueSource(strings = {"basic", "jwt", "sjwt", "swt", "apikey"})
    void rejectsDisabledHandler(String alias) throws Exception {
        register(false);
        Status result = unified.verifyUnifiedSecurity(request(alias, credentials(alias)));
        assertNotNull(result);
        assertEquals(500, result.getStatusCode());
        assertEquals("ERR10101", result.getCode());
        assertNull(verifiedBy);
    }

    @ParameterizedTest
    @ValueSource(strings = {"basic", "jwt", "sjwt", "swt", "apikey", "jwt/public"})
    void allowsConfiguredAuthenticationAndAnonymousPaths(String path) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        unified.setNext(exchange -> calls.incrementAndGet());
        unified.handleRequest(request(path, credentials(path)));
        assertEquals(1, calls.get());
        if (List.of("jwt", "sjwt", "swt").contains(path)) assertEquals(path, verifiedBy);
    }

    @ParameterizedTest
    @ValueSource(strings = {"basic", "apikey", "/apikey/item", "apikey%2Fitem"})
    void rejectedCredentialsNeverReachNextHandler(String path) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        unified.setNext(exchange -> calls.incrementAndGet());
        CompletableFuture<Void> finished = new CompletableFuture<>();
        Undertow server = Undertow.builder()
                .addHttpListener(0, "127.0.0.1")
                .setHandler(exchange -> {
                    try {
                        unified.handleRequest(exchange);
                        finished.complete(null);
                    } catch (Exception e) {
                        finished.completeExceptionally(e);
                        throw e;
                    }
                }).build();
        server.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            int port = ((InetSocketAddress) server.getListenerInfo().getFirst().getAddress()).getPort();
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/" + path))
                    .timeout(Duration.ofSeconds(10));
            if (path.equals("basic")) {
                request.header("Authorization", "Basic dGVzdDp3cm9uZw=="); // test:wrong
            } else {
                request.header("X-Key", "wrong");
            }
            var response = client.send(request.build(), HttpResponse.BodyHandlers.discarding());
            // The client can receive the 401 before handleRequest returns.
            finished.get(10, TimeUnit.SECONDS);
            assertEquals(401, response.statusCode());
            assertEquals(0, calls.get());
        } finally {
            server.stop();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/health/../healthcare", "/health/%2e%2e/healthcare", "/health/.%2E/healthcare",
            "/health/%252e%252e/healthcare", "/health/..%2fhealthcare", "/health/..%252Fhealthcare",
            "/health/..%5chealthcare", "/health/..;a=b/healthcare", "/health/..%3ba=b/healthcare",
            "/health/x/../../healthcare", "/health/./../healthcare", "/health;a=b/../healthcare",
            "/health/..", "/health/.", "/apikey/../basic"})
    void dotSegmentsNeverReachNextHandler(String target) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        unified.setNext(exchange -> calls.incrementAndGet());
        String response = sendRaw(target);
        assertTrue(response.startsWith("HTTP/1.1 400 "), response);
        assertTrue(response.contains("ERR10099"), response);
        assertEquals(0, calls.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/health", "/health/", "/health/.well-known", "/health/...", "/health/v1.2/a..b",
            "/health/file.txt", "/health/a%20b", "/health/%2Ehidden", "/health/x?next=/../admin", "/health/x;v=1.2"})
    void ordinaryDotsInPathsAreAllowed(String target) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        unified.setNext(exchange -> calls.incrementAndGet());
        assertTrue(sendRaw(target).startsWith("HTTP/1.1 200 "), target);
        assertEquals(1, calls.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"basic", "apikey"})
    void standaloneHandlersCheckPathsBeforeAuthentication(String alias) throws Exception {
        var cache = Config.getInstance();
        cache.putInConfigCache("policy-basic", Map.of("enabled", true, "allowAnonymous", true,
                "users", List.of(Map.of("username", "anonymous", "paths", List.of("/health")))));
        var handler = (MiddlewareHandler) handlers.get(alias);
        var calls = new AtomicInteger();
        handler.setNext(exchange -> calls.incrementAndGet());

        for (String target : List.of("/health/./ready", "/health/../ready", "/health/%2e%2E/ready",
                "/health/..;v=1/ready", "/health/.%2e%3bv=1/ready", "/apikey/../ready")) {
            String response = sendRaw(handler, target);
            assertTrue(response.startsWith("HTTP/1.1 400 "), target + ": " + response);
            assertTrue(response.contains("ERR10099"), response);
            assertEquals(0, calls.get(), target);
        }
        for (String target : List.of("/health/.well-known", "/health/file.txt")) {
            assertTrue(sendRaw(handler, target).startsWith("HTTP/1.1 200 "), target);
        }
        assertEquals(2, calls.get());
    }

    /** Use a raw socket because HTTP clients can resolve dot segments before sending the request. */
    private String sendRaw(String target) throws Exception {
        return sendRaw(unified, target);
    }

    private String sendRaw(HttpHandler handler, String target) throws Exception {
        Undertow server = Undertow.builder().addHttpListener(0, "127.0.0.1").setHandler(handler).build();
        server.start();
        try (Socket socket = new Socket()) {
            socket.connect(server.getListenerInfo().getFirst().getAddress(), 10_000);
            socket.setSoTimeout(10_000);
            String request = "GET " + target + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            server.stop();
        }
    }

    @Test
    void explicitBasicRejectionCannotBecomeSuccess() throws Exception {
        handlers.put("basic", new BasicAuthHandler("policy-basic") {
            @Override
            public boolean handleBasicAuth(HttpServerExchange exchange, String path, String auth) {
                return false;
            }
        });
        assertEquals(401, unified.verifyUnifiedSecurity(request("basic", BASIC)).getStatusCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {"//apikey/item", "/apikey%2Fitem", "/apikey%5Citem", "/apikey%3Bv=1/item"})
    void equivalentApiKeyPathsPreserveTheDownstreamPath(String path) throws Exception {
        var exchange = request("apikey", null);
        exchange.setRequestPath(path);
        var standalone = (ApiKeyHandler) handlers.get("apikey");
        assertTrue(standalone.handleRequiredApiKey(exchange, path));
        assertNull(unified.verifyUnifiedSecurity(exchange));
        assertEquals(path, exchange.getRequestPath());
    }

    @Test
    void normalizedApiKeyPolicyHonorsRuleOrder() throws Exception {
        var config = UnifiedSecurityConfig.load();
        var key = Map.<String, Object>of("prefix", "/apikey/item", "apikey", true);
        var jwt = Map.<String, Object>of("prefix", "/apikey", "jwt", true);
        var exchange = request("apikey", null);
        exchange.setRequestPath("/apikey/item");
        config.setPathPrefixAuths(UnifiedSecurityConfig.populatePathPrefixAuths(List.of(key, jwt)));
        assertNull(unified.verifyUnifiedSecurity(exchange));
        config.setPathPrefixAuths(UnifiedSecurityConfig.populatePathPrefixAuths(List.of(jwt, key)));
        assertNotNull(unified.verifyUnifiedSecurity(exchange));
        exchange.setRequestPath("//apikey/item");
        assertNotNull(unified.verifyUnifiedSecurity(exchange));
    }

    @ParameterizedTest
    @ValueSource(strings = {"sjwt", "basic", "apikey", "jwt"})
    void differentRawAndNormalizedRulesAreAmbiguous(String scheme) throws Exception {
        var specific = Map.<String, Object>of("prefix", "/apikey/item", scheme, true);
        var parent = Map.<String, Object>of("prefix", "/apikey", "jwt", true);
        var config = UnifiedSecurityConfig.load();
        config.setPathPrefixAuths(UnifiedSecurityConfig.populatePathPrefixAuths(List.of(specific, parent)));
        var exchange = request("apikey", JWT);
        exchange.setRequestPath("/apikey/item%2Fx");
        assertAmbiguous(exchange);

        // When both views select the same first rule, its normal authentication still applies.
        config.setPathPrefixAuths(UnifiedSecurityConfig.populatePathPrefixAuths(List.of(parent, specific)));
        assertNull(unified.verifyUnifiedSecurity(exchange));
        assertEquals("jwt", verifiedBy);
    }

    @Test
    void normalizedPrefixAndRawFallbackAreAmbiguous() throws Exception {
        var jwt = Map.<String, Object>of("prefix", "/apikey//item", "jwt", true);
        var key = Map.<String, Object>of("prefix", "/apikey", "apikey", true);
        var fallback = Map.<String, Object>of("prefix", "/", "jwt", true);
        UnifiedSecurityConfig.load().setPathPrefixAuths(UnifiedSecurityConfig.populatePathPrefixAuths(List.of(jwt, key, fallback)));
        var exchange = request("apikey", JWT);
        exchange.setRequestPath("//apikey/item");
        assertAmbiguous(exchange);
    }

    @Test
    void conflictingNonKeyPoliciesStopTheHandlerChain() throws Exception {
        var jwt = Map.<String, Object>of("prefix", "/reports/internal", "jwt", true);
        var fallback = Map.<String, Object>of("prefix", "/", "sjwt", true);
        UnifiedSecurityConfig.load().setPathPrefixAuths(UnifiedSecurityConfig.populatePathPrefixAuths(List.of(jwt, fallback)));
        assertAmbiguous(request("reports//internal", JWT));
        var calls = new AtomicInteger();
        unified.setNext(exchange -> calls.incrementAndGet());
        String response = sendRaw("/reports//internal");
        assertTrue(response.startsWith("HTTP/1.1 400 "), response);
        assertTrue(response.contains("ERR10099"), response);
        assertEquals(0, calls.get());
    }

    private void assertAmbiguous(HttpServerExchange exchange) throws Exception {
        var result = unified.verifyUnifiedSecurity(exchange);
        assertNotNull(result);
        assertEquals(400, result.getStatusCode());
        assertEquals("ERR10099", result.getCode());
        assertNull(verifiedBy);
    }

    @ParameterizedTest
    @CsvSource({"X-Key, X-Secret", "X-Client, X-Key"})
    void authenticatesSharedApiKeyBeforeRemovingSwtHeaders(String idHeader, String secretHeader) throws Exception {
        Config cache = Config.getInstance();
        var original = SecurityConfig.load().getMappedConfig();
        var settings = new HashMap<>(original);
        settings.put("swtClientIdHeader", idHeader);
        settings.put("swtClientSecretHeader", secretHeader);
        try {
            cache.clearConfigCache(SecurityConfig.CONFIG_NAME);
            cache.putInConfigCache(SecurityConfig.CONFIG_NAME, settings);
            unified.setNext(exchange -> {
                var headers = exchange.getRequestHeaders();
                assertNull(headers.getFirst(idHeader));
                assertNull(headers.getFirst(secretHeader));
                exchange.setStatusCode(204);
            });
            String response = sendRaw(exchange -> {
                var headers = exchange.getRequestHeaders();
                headers.put(new HttpString(idHeader), "client");
                headers.put(new HttpString(secretHeader), "secret");
                headers.put(new HttpString("X-Key"), "fixture");
                unified.handleRequest(exchange);
            }, "/apikey");
            assertTrue(response.startsWith("HTTP/1.1 204"), response);
        } finally {
            cache.clearConfigCache(SecurityConfig.CONFIG_NAME);
            cache.putInConfigCache(SecurityConfig.CONFIG_NAME, original);
        }
    }

    @Test
    void explicitApiKeyRejectionCannotBecomeSuccess() throws Exception {
        handlers.put("apikey", new ApiKeyHandler("policy-apikey") {
            @Override
            public boolean handleApiKey(HttpServerExchange exchange, String path) {
                return false;
            }
        });
        assertEquals("ERR10075", unified.verifyUnifiedSecurity(request("apikey", null)).getCode());
    }

    @Test
    void introspectsJwtOnSwtOnlyPath() throws Exception {
        assertNull(unified.verifyUnifiedSecurity(request("swt", JWT)));
        assertEquals("swt", verifiedBy);
    }

    @ParameterizedTest
    @ValueSource(strings = {"jwt", "swt"})
    void usesFormatWhenBothBearerMethodsAreAllowed(String alias) throws Exception {
        assertNull(unified.verifyUnifiedSecurity(request("both", credentials(alias))));
        assertEquals(alias, verifiedBy);
    }

    @Test
    void mixedPolicyStillRequiresAuthorization() throws Exception {
        var exchange = request("mixed", null);
        exchange.getRequestHeaders().put(new HttpString("X-Key"), "fixture");
        assertEquals("ERR10002", unified.verifyUnifiedSecurity(exchange).getCode());
        assertNull(unified.verifyUnifiedSecurity(request("mixed", BASIC)));
    }

    @ParameterizedTest
    @CsvSource({"Basic,Basic", "bEaReR,Bearer", "private-scheme,other"})
    void rejectionLogsOnlyPrefixAndKnownScheme(String scheme, String expected) throws Exception {
        var logger = (Logger) UnifiedSecurityHandler.logger;
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try {
            assertNotNull(unified.verifyUnifiedSecurity(request("empty/private-path", scheme + " private-token")));
            var messages = events.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertTrue(messages.stream().anyMatch(m -> m.contains("prefix=/empty scheme=" + expected)));
            assertFalse(messages.stream().anyMatch(m -> m.contains("private-")));
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"jwt", "sjwt"})
    void shortBearerWithTrace(String alias) throws Exception {
        handlers.put(alias, new AbstractJwtVerifyHandler() {
            @Override
            public boolean isEnabled() { return true; }
            @Override
            public boolean isSkipAuth(HttpServerExchange exchange) { return false; }
        });
        var logger = (Logger) AbstractJwtVerifyHandler.logger;
        var previous = logger.getLevel();
        try {
            logger.setLevel(Level.TRACE);
            Status result = unified.verifyUnifiedSecurity(request(alias, "Bearer invalid"));
            assertEquals(401, result.getStatusCode());
            assertEquals("ERR10000", result.getCode());
        } finally {
            logger.setLevel(previous);
        }
    }

    @Test
    void malformedJwtCannotSelectEitherVerifier() throws Exception {
        Status status = unified.verifyUnifiedSecurity(request("dual", JWT));
        assertEquals(401, status.getStatusCode());
        assertEquals("ERR10000", status.getCode());
        assertNull(verifiedBy);
    }

    @Test
    void missingCredentialsPreserveBasicChallenge() throws Exception {
        var exchange = request("basic", null);
        assertEquals("ERR10002", unified.verifyUnifiedSecurity(exchange).getCode());
        assertEquals("Basic realm=\"Default Realm\"", exchange.getResponseHeaders().getFirst(Headers.WWW_AUTHENTICATE));
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "empty", "unrelated"})
    void apiKeyPolicyRequiresMatchingEntryOnlyInUnifiedSecurity(String entries) throws Exception {
        Map<String, Object> settings = new HashMap<>();
        settings.put("enabled", true);
        if (entries.equals("empty")) settings.put("pathPrefixAuths", List.of());
        if (entries.equals("unrelated")) settings.put("pathPrefixAuths", List.of(
                Map.of("pathPrefix", "/other", "headerName", "X-Key", "apiKey", "fixture")));
        Config.getInstance().clearConfigCache("policy-apikey");
        Config.getInstance().putInConfigCache("policy-apikey", settings);
        var handler = new ApiKeyHandler("policy-apikey");
        handlers.put("apikey", handler);
        var exchange = request("apikey", null);
        Status rejection = unified.verifyUnifiedSecurity(exchange);
        assertNotNull(rejection);
        assertEquals("ERR10075", rejection.getCode());
        assertTrue(handler.handleApiKey(exchange, "/apikey"));
    }

    @ParameterizedTest
    @CsvSource({"/public,public,true", "/public,public/x,true", "/public,public-admin,false",
            "/assets/,assets,false", "/assets/,assets/x,true", "/,other,true", "'',other,false"})
    void swtSkipsOnlyWholeSegments(String prefix, String path, boolean skip) throws Exception {
        Config cache = Config.getInstance();
        var original = SecurityConfig.load().getMappedConfig();
        var settings = new HashMap<>(original);
        settings.put("skipPathPrefixes", List.of(prefix));
        var oldConfig = AbstractSwtVerifyHandler.config;
        var oldVerifier = AbstractSwtVerifyHandler.swtVerifier;
        try {
            cache.clearConfigCache(SecurityConfig.CONFIG_NAME);
            cache.putInConfigCache(SecurityConfig.CONFIG_NAME, settings);
            var handler = (AbstractSwtVerifyHandler) handlers.get("swt");
            var calls = new AtomicInteger();
            handler.setNext(exchange -> {
                assertNull(exchange.getRequestHeaders().getFirst("swt-client"));
                assertNull(exchange.getRequestHeaders().getFirst("swt-secret"));
                calls.incrementAndGet();
            });
            var exchange = request(path, SWT);
            if (skip) {
                exchange.getRequestHeaders().put(new HttpString("swt-client"), "client");
                exchange.getRequestHeaders().put(new HttpString("swt-secret"), "secret");
            }
            handler.handleRequest(exchange);
            assertEquals(1, calls.get());
            assertEquals(skip ? null : "swt", verifiedBy);
        } finally {
            cache.clearConfigCache(SecurityConfig.CONFIG_NAME);
            cache.putInConfigCache(SecurityConfig.CONFIG_NAME, original);
            AbstractSwtVerifyHandler.config = oldConfig;
            AbstractSwtVerifyHandler.swtVerifier = oldVerifier;
        }
    }

    @ParameterizedTest
    @CsvSource({"orders,jwt", "orders/x,jwt", "orders/special,jwt", "orders-admin,sjwt",
            "assets,sjwt", "assets/x,jwt", "other,sjwt"})
    void unifiedUsesFirstMatchingSegmentPrefix(String path, String expected) throws Exception {
        UnifiedSecurityConfig.load().setPathPrefixAuths(UnifiedSecurityConfig.populatePathPrefixAuths(List.of(
                Map.of("prefix", "/orders", "jwt", true),
                Map.of("prefix", "/orders/special", "sjwt", true),
                Map.of("prefix", "/orders-admin", "sjwt", true),
                Map.of("prefix", "/assets/", "jwt", true),
                Map.of("prefix", "", "jwt", true),
                Map.of("prefix", "/", "sjwt", true))));
        assertNull(unified.verifyUnifiedSecurity(request(path, JWT)));
        assertEquals(expected, verifiedBy);
    }

    @Test
    void anonymousPrefixesRespectSegmentBoundaries() throws Exception {
        for (String path : List.of("health", "health/live", "public/", "public/page")) {
            assertNull(unified.verifyUnifiedSecurity(request(path, null)), path);
        }
        assertEquals("ERR10002", unified.verifyUnifiedSecurity(request("healthcare", null)).getCode());
        assertEquals("ERR10078", unified.verifyUnifiedSecurity(request("public", null)).getCode());
        UnifiedSecurityConfig.load().setAnonymousPrefixes(List.of("/"));
        assertNull(unified.verifyUnifiedSecurity(request("healthcare", null)));
    }

    @ParameterizedTest
    @CsvSource({"jwt/public,false", "basic,false", "apikey,false", "jwt,false", "jwt,true",
            "sjwt,false", "sjwt,true", "swt,false", "swt,true"})
    void onlyVerifiedClaimsReachTheNextHandler(String path, boolean camelCaseFirst) throws Exception {
        checkForwardedHeaders(path, camelCaseFirst, false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"jwt", "swt"})
    void verifiedClaimsCanReuseSwtHeaderNames(String path) throws Exception {
        checkForwardedHeaders(path, false, true);
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 500})
    void downstreamErrorIsNotAnAuthenticationRejection(int downstreamStatus) throws Exception {
        var logger = (Logger) UnifiedSecurityHandler.logger;
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try {
            checkForwardedHeaders("jwt", false, false, downstreamStatus);
            assertFalse(events.list.stream().anyMatch(event ->
                    event.getFormattedMessage().contains("Unified security rejected request")));
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }

    private void checkForwardedHeaders(String path, boolean camelCaseFirst, boolean sharedNames) throws Exception {
        checkForwardedHeaders(path, camelCaseFirst, sharedNames, 200);
    }

    private void checkForwardedHeaders(String path, boolean camelCaseFirst, boolean sharedNames, int downstreamStatus) throws Exception {
        boolean forwardDuringScopeLookup = path.equals("jwt") && !sharedNames;
        var oldJwt = AbstractJwtVerifyHandler.jwtVerifier;
        var oldSwt = AbstractSwtVerifyHandler.swtVerifier;
        var oldJwtConfig = AbstractJwtVerifyHandler.config;
        var oldSwtConfig = AbstractSwtVerifyHandler.config;
        Config cache = Config.getInstance();
        Map<String, Object> original = SecurityConfig.load().getMappedConfig();
        Map<String, Object> settings = new HashMap<>(original);
        settings.put("enableVerifyScope", forwardDuringScopeLookup);
        settings.put("enableVerifyJwt", true);
        settings.put("enableVerifySwt", true);
        settings.put("swtClientIdHeader", sharedNames ? "X-Identity" : "X-Client-Id");
        settings.put("swtClientSecretHeader", sharedNames ? "X-Issuer" : "X-Client-Secret");
        Map<String, String> mappings = new LinkedHashMap<>();
        mappings.put("iss", "X-Issuer");
        mappings.put(camelCaseFirst ? "clientId" : "client_id", "X-Identity");
        mappings.put(camelCaseFirst ? "client_id" : "clientId", "X-Identity");
        mappings.put("unknownClaim", "X-Unmapped");
        settings.put("passThroughClaims", mappings);
        try {
            cache.clearConfigCache(SecurityConfig.CONFIG_NAME);
            cache.putInConfigCache(SecurityConfig.CONFIG_NAME, settings);
            SecurityConfig security = SecurityConfig.load();
            AbstractJwtVerifyHandler.config = security;
            AbstractSwtVerifyHandler.config = security;
            AbstractJwtVerifyHandler.jwtVerifier = new JwtVerifier(security) {
                @Override
                public JwtClaims verifyJwt(String token, boolean ignoreExpiry, boolean isToken, String prefix,
                                           String requestPath, List<String> ids) {
                    JwtClaims claims = new JwtClaims();
                    claims.setIssuer("verified");
                    claims.setClaim("client_id", "jwt-client");
                    return claims;
                }
            };
            AbstractSwtVerifyHandler.swtVerifier = new SwtVerifier(security) {
                @Override
                public Result<TokenInfo> verifySwt(String token, String requestPath, List<String> ids,
                                                   String clientId, String clientSecret) {
                    assertEquals(sharedNames ? null : "client", clientId);
                    assertEquals(sharedNames ? null : "secret", clientSecret);
                    TokenInfo info = new TokenInfo();
                    info.setIss("verified");
                    info.setClientId("swt-client");
                    return Success.of(info);
                }
            };
            var scopeCalls = new AtomicInteger();
            var jwt = new AbstractJwtVerifyHandler() {
                public boolean isSkipAuth(HttpServerExchange exchange) { return false; }

                @Override
                public List<String> getSpecScopes(HttpServerExchange exchange, Map<String, Object> audit) throws Exception {
                    // Some handlers forward immediately when there is no matching operation.
                    Handler.next(exchange, getNext());
                    return null;
                }
            };
            jwt.setNext(next -> {
                assertNull(next.getRequestHeaders().getFirst("X-Client-Secret"));
                assertNull(next.getRequestHeaders().getFirst("X-Client-Id"));
                next.setStatusCode(downstreamStatus);
                scopeCalls.incrementAndGet();
            });
            handlers.put("jwt", jwt);
            handlers.put("sjwt", handlers.get("jwt"));
            handlers.put("swt", new AbstractSwtVerifyHandler() {
                public List<String> getSpecScopes(HttpServerExchange exchange, Map<String, Object> audit) {
                    return List.of();
                }
            });
            var exchange = request(path, credentials(path));
            var headers = exchange.getRequestHeaders();
            headers.add(new HttpString("x-issuer"), "forged");
            headers.add(new HttpString("X-ISSUER"), "duplicate");
            headers.put(new HttpString("x-identity"), "forged");
            headers.put(new HttpString("X-Unmapped"), "forged");
            headers.put(new HttpString("X-Other"), "keep");
            if (!sharedNames) {
                headers.put(new HttpString("X-Client-Id"), "client");
                headers.put(new HttpString("X-Client-Secret"), "secret");
            }
            AtomicInteger calls = new AtomicInteger();
            unified.setNext(next -> {
                assertNull(next.getRequestHeaders().getFirst("X-Client-Id"));
                assertNull(next.getRequestHeaders().getFirst("X-Client-Secret"));
                calls.incrementAndGet();
            });
            unified.handleRequest(exchange);
            assertEquals(forwardDuringScopeLookup ? 1 : 0, scopeCalls.get());
            assertEquals(downstreamStatus, exchange.getStatusCode());
            assertEquals(downstreamStatus >= 400 ? 0 : 1, calls.get());
            assertNull(headers.getFirst("X-Unmapped"));
            assertEquals("keep", headers.getFirst("X-Other"));
            if (List.of("jwt", "sjwt", "swt").contains(path)) {
                assertNotNull(headers.get("X-Issuer"));
                assertEquals(List.of("verified"), List.copyOf(headers.get("X-Issuer")));
                assertEquals(path.equals("swt") ? "swt-client" : "jwt-client", headers.getFirst("X-Identity"));
            } else {
                assertNull(headers.getFirst("X-Issuer"));
                assertNull(headers.getFirst("X-Identity"));
            }
        } finally {
            AbstractJwtVerifyHandler.jwtVerifier = oldJwt;
            AbstractSwtVerifyHandler.swtVerifier = oldSwt;
            AbstractJwtVerifyHandler.config = oldJwtConfig;
            AbstractSwtVerifyHandler.config = oldSwtConfig;
            cache.clearConfigCache(SecurityConfig.CONFIG_NAME);
            cache.putInConfigCache(SecurityConfig.CONFIG_NAME, original);
        }
    }

    @Test
    void missingRequiredHandlerIsAnError() throws Exception {
        handlers.remove("jwt");
        Status status = unified.verifyUnifiedSecurity(request("jwt", JWT));
        assertEquals(500, status.getStatusCode());
        assertEquals("ERR10101", status.getCode());
    }

    @Test
    void emptyPolicyIsNotAnonymous() throws Exception {
        assertEquals("ERR10078", unified.verifyUnifiedSecurity(request("empty", null)).getCode());
    }
}
