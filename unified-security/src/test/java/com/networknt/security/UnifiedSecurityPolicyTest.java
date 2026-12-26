package com.networknt.security;

import com.networknt.apikey.ApiKeyHandler;
import com.networknt.basicauth.BasicAuthHandler;
import com.networknt.client.oauth.TokenInfo;
import com.networknt.config.Config;
import com.networknt.monad.Result;
import com.networknt.monad.Success;
import com.networknt.handler.Handler;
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
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
                assertEquals(SWT, exchange.getRequestHeaders().getFirst(Headers.AUTHORIZATION));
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
    @ValueSource(strings = {"jwt", "swt"})
    void seesAReloadedSecurityConfig(String path) throws Exception {
        if (path.equals("jwt")) {
            handlers.put(path, new AbstractJwtVerifyHandler() {
                // The concrete handlers load the config when they are constructed.
                {
                    config = SecurityConfig.load();
                    jwtVerifier = new JwtVerifier(config);
                }
                public boolean isSkipAuth(HttpServerExchange exchange) { return false; }
                @Override
                public Status handleJwt(HttpServerExchange exchange, String prefix, String uri, List<String> ids) {
                    return null;
                }
            });
        } else {
            handlers.put(path, new AbstractSwtVerifyHandler() {
                // The concrete handlers load the config when they are constructed.
                {
                    config = SecurityConfig.load();
                    swtVerifier = new SwtVerifier(config);
                }
                public List<String> getSpecScopes(HttpServerExchange exchange, Map<String, Object> audit) { return List.of(); }
                @Override
                public Status handleSwt(HttpServerExchange exchange, String uri, List<String> ids) { return null; }
            });
        }
        String key = path.equals("jwt") ? "enableVerifyJwt" : "enableVerifySwt";
        Config config = Config.getInstance();
        try {
            Object previous = null;
            for (boolean enabled : new boolean[] {false, true, false}) {
                config.clearConfigCache(SecurityConfig.CONFIG_NAME);
                config.putInConfigCache(SecurityConfig.CONFIG_NAME, new HashMap<>(Map.of(key, enabled, "jwt", Map.of("clockSkewInSeconds", 60))));
                Status status = unified.verifyUnifiedSecurity(request(path, credentials(path)));
                assertEquals(enabled ? null : "ERR10065", status == null ? null : status.getCode());
                // The verifier is rebuilt from the reloaded config, so changed verification settings apply too.
                Object rebuilt = path.equals("jwt")
                        ? AbstractJwtVerifyHandler.jwtVerifier : AbstractSwtVerifyHandler.swtVerifier;
                assertNotSame(previous, rebuilt);
                previous = rebuilt;
            }
        } finally {
            config.clearConfigCache(SecurityConfig.CONFIG_NAME);
        }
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
        assertEquals("ERR10065", result.getCode());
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
    @ValueSource(strings = {"basic", "apikey"})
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
    void rejectsJwtOnSwtOnlyPath() throws Exception {
        assertEquals("ERR12003", unified.verifyUnifiedSecurity(request("swt", JWT)).getCode());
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
        var oldJwt = AbstractJwtVerifyHandler.jwtVerifier;
        var oldSwt = AbstractSwtVerifyHandler.swtVerifier;
        var oldJwtConfig = AbstractJwtVerifyHandler.config;
        var oldSwtConfig = AbstractSwtVerifyHandler.config;
        Config cache = Config.getInstance();
        Map<String, Object> original = SecurityConfig.load().getMappedConfig();
        Map<String, Object> settings = new HashMap<>(original);
        settings.put("enableVerifyScope", false);
        settings.put("enableVerifyJwt", true);
        settings.put("enableVerifySwt", true);
        settings.put("swtClientIdHeader", "X-Client-Id");
        settings.put("swtClientSecretHeader", "X-Client-Secret");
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
                    TokenInfo info = new TokenInfo();
                    info.setIss("verified");
                    info.setClientId("swt-client");
                    return Success.of(info);
                }
            };
            handlers.put("jwt", new AbstractJwtVerifyHandler() {
                public boolean isSkipAuth(HttpServerExchange exchange) { return false; }
            });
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
            AtomicInteger calls = new AtomicInteger();
            unified.setNext(next -> calls.incrementAndGet());
            unified.handleRequest(exchange);
            assertEquals(1, calls.get());
            assertNull(headers.getFirst("X-Unmapped"));
            assertEquals("keep", headers.getFirst("X-Other"));
            if (List.of("jwt", "sjwt", "swt").contains(path)) {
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
        assertEquals("ERR11200", unified.verifyUnifiedSecurity(request("jwt", JWT)).getCode());
    }

    @Test
    void emptyPolicyIsNotAnonymous() throws Exception {
        assertEquals("ERR10078", unified.verifyUnifiedSecurity(request("empty", null)).getCode());
    }
}
