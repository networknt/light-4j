package com.networknt.security;

import com.networknt.client.ClientConfig;
import com.networknt.config.Config;
import com.sun.net.httpserver.HttpServer;
import org.jose4j.jwk.JsonWebKey;
import org.jose4j.jwk.RsaJwkGenerator;
import com.networknt.handler.Handler;
import com.networknt.status.Status;
import io.undertow.io.Sender;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.Headers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.mockito.stubbing.Answer;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@Isolated
class UnifiedSecurityReloadTest {
    private final Config cache = Config.getInstance();
    private final Map<String, Object> original = SecurityConfig.load().getMappedConfig();
    private final Map<String, HttpHandler> handlers = Handler.getHandlers();
    private final Map<String, HttpHandler> saved = new HashMap<>(handlers);
    private final SecurityConfig oldJwtConfig = AbstractJwtVerifyHandler.config;
    private final SecurityConfig oldSwtConfig = AbstractSwtVerifyHandler.config;
    private final JwtVerifier oldJwt = AbstractJwtVerifyHandler.jwtVerifier;
    private final SwtVerifier oldSwt = AbstractSwtVerifyHandler.swtVerifier;
    private final SecurityConfig oldJwtSettings = JwtVerifier.config;
    private final SecurityConfig oldSwtSettings = SwtVerifier.config;
    private UnifiedSecurityHandler unified;
    private String observed;

    @BeforeEach
    void configure() {
        cache.clearConfigCache(UnifiedSecurityConfig.CONFIG_NAME);
        cache.putInConfigCache(UnifiedSecurityConfig.CONFIG_NAME, Map.of("enabled", true,
                "pathPrefixAuths", List.of(Map.of("prefix", "/jwt", "jwt", true),
                        Map.of("prefix", "/sjwt", "sjwt", true), Map.of("prefix", "/swt", "swt", true))));
        SecurityConfig initial = reload(false, false);
        AbstractJwtVerifyHandler.config = initial;
        AbstractJwtVerifyHandler.jwtVerifier = new JwtVerifier(initial);
        AbstractSwtVerifyHandler.config = initial;
        AbstractSwtVerifyHandler.swtVerifier = new SwtVerifier(initial);
        unified = new UnifiedSecurityHandler();
    }

    private SecurityConfig reload(boolean enabled, boolean changed) {
        Map<String, Object> settings = new HashMap<>(original);
        settings.put("enableVerifyJwt", enabled);
        settings.put("enableVerifySwt", enabled);
        settings.put("bootstrapFromKeyService", false);
        settings.put("enableJwtCache", changed);
        settings.put("swtClientIdHeader", changed ? "X-New-Client" : "X-Client");
        cache.clearConfigCache(SecurityConfig.CONFIG_NAME);
        cache.putInConfigCache(SecurityConfig.CONFIG_NAME, settings);
        return SecurityConfig.load();
    }

    @AfterEach
    void restore() {
        handlers.clear();
        handlers.putAll(saved);
        AbstractJwtVerifyHandler.config = oldJwtConfig;
        AbstractJwtVerifyHandler.jwtVerifier = oldJwt;
        AbstractSwtVerifyHandler.config = oldSwtConfig;
        AbstractSwtVerifyHandler.swtVerifier = oldSwt;
        JwtVerifier.config = oldJwtSettings;
        SwtVerifier.config = oldSwtSettings;
        cache.clearConfigCache(SecurityConfig.CONFIG_NAME);
        cache.putInConfigCache(SecurityConfig.CONFIG_NAME, original);
        cache.clearConfigCache(UnifiedSecurityConfig.CONFIG_NAME);
    }

    private Status verify(String alias) throws Exception {
        var exchange = new HttpServerExchange(null);
        exchange.setRequestPath("/" + alias);
        exchange.getRequestHeaders().put(Headers.AUTHORIZATION,
                alias.equals("swt") ? "Bearer opaque-fixture" : "Bearer eyJ.fixture.token");
        observed = null;
        return unified.verifyUnifiedSecurity(exchange);
    }

    @ParameterizedTest
    @ValueSource(strings = {"jwt", "sjwt", "swt"})
    void reloadsBeforeCheckingEnabledAndInvokingVerifier(String alias) throws Exception {
        boolean swt = alias.equals("swt");
        if (swt) {
            handlers.put(alias, new AbstractSwtVerifyHandler() {
                @Override
                public List<String> getSpecScopes(HttpServerExchange exchange, Map<String, Object> audit) {
                    return List.of();
                }
                @Override
                public Status handleSwt(HttpServerExchange exchange, String path, List<String> ids) {
                    observed = config.getSwtClientIdHeader();
                    return null;
                }
            });
        } else {
            handlers.put(alias, new AbstractJwtVerifyHandler() {
                @Override
                public boolean isSkipAuth(HttpServerExchange exchange) { return false; }
                // REST and hybrid handlers read the inherited field directly.
                @Override
                public boolean isEnabled() { return config.isEnableVerifyJwt(); }
                @Override
                public Status handleJwt(HttpServerExchange exchange, String prefix, String path, List<String> ids) {
                    observed = jwtVerifier.enableJwtCache.toString();
                    return null;
                }
            });
        }

        assertEquals("ERR10065", verify(alias).getCode());
        reload(true, false);
        assertNull(verify(alias));
        assertEquals(swt ? "X-Client" : "false", observed);
        Object first = swt ? AbstractSwtVerifyHandler.swtVerifier : AbstractJwtVerifyHandler.jwtVerifier;
        assertNull(verify(alias));
        assertSame(first, swt ? AbstractSwtVerifyHandler.swtVerifier : AbstractJwtVerifyHandler.jwtVerifier);

        reload(true, true);
        assertNull(verify(alias));
        assertEquals(swt ? "X-New-Client" : "true", observed);
        assertNotSame(first, swt ? AbstractSwtVerifyHandler.swtVerifier : AbstractJwtVerifyHandler.jwtVerifier);

        reload(false, true);
        assertEquals("ERR10065", verify(alias).getCode());
        assertNull(observed);
    }

    @ParameterizedTest
    @CsvSource({"empty,false", "empty,true", "malformed,false", "unavailable,false", "multiple,false"})
    void keyReloadHandlesBootstrapFailures(String scenario, boolean changeConfig) throws Exception {
        var originalClient = ClientConfig.get().getMappedConfig();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var key = RsaJwkGenerator.generateJwk(2048);
        key.setKeyId("reload-test");
        String validKeys = "{\"keys\":[" + key.toJson(JsonWebKey.OutputControlLevel.PUBLIC_ONLY) + "]}";
        boolean multipleServers = scenario.equals("multiple");
        String invalidKeys = scenario.equals("empty") ? "{\"keys\":[]}" : "Service unavailable";
        var healthy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var healthyCalls = new AtomicInteger();
        healthy.createContext("/keys", request -> {
            try (request) {
                healthyCalls.incrementAndGet();
                byte[] body = validKeys.getBytes(StandardCharsets.UTF_8);
                request.sendResponseHeaders(200, body.length);
                request.getResponseBody().write(body);
            }
        });
        healthy.start();
        var calls = new AtomicInteger();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        server.createContext("/keys", request -> {
            try (request) {
                int count = calls.incrementAndGet();
                started.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) return;
                byte[] body = (count == 1 ? invalidKeys : validKeys).getBytes(StandardCharsets.UTF_8);
                request.getResponseHeaders().set("Content-Type", "application/json");
                request.sendResponseHeaders(scenario.equals("unavailable") || multipleServers ? 503 : 200, body.length);
                request.getResponseBody().write(body);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var client = new HashMap<>(originalClient);
            client.put("tls", Map.of("loadDefaultTrustStore", true, "loadKeyStore", false, "loadTrustStore", true));
            var endpoint = Map.of("server_url", "http://127.0.0.1:" + server.getAddress().getPort(),
                    "uri", "/keys", "enableHttp2", false);
            var other = Map.of("server_url", "http://127.0.0.1:" + healthy.getAddress().getPort(),
                    "uri", "/keys", "enableHttp2", false);
            var keys = multipleServers ? Map.of("serviceIdAuthServers", Map.of("down", endpoint, "up", other)) : endpoint;
            client.put("oauth", Map.of("multipleAuthServers", multipleServers, "token", Map.of("key", keys)));
            cache.clearConfigCache(ClientConfig.CONFIG_NAME);
            cache.putInConfigCache(ClientConfig.CONFIG_NAME, client);
            handlers.put("jwt", new AbstractJwtVerifyHandler() {
                @Override
                public boolean isSkipAuth(HttpServerExchange exchange) { return false; }
                @Override
                public Status handleJwt(HttpServerExchange exchange, String prefix, String path, List<String> ids) {
                    return null;
                }
            });
            var settings = new HashMap<>(original);
            settings.put("enableVerifyJwt", true);
            settings.put("skipPathPrefixes", List.of("/health"));
            settings.put("bootstrapFromKeyService", true);
            settings.put("jwt", Map.of("keyResolver", "JsonWebKeySet"));
            cache.clearConfigCache(SecurityConfig.CONFIG_NAME);
            cache.putInConfigCache(SecurityConfig.CONFIG_NAME, settings);
            var previous = AbstractJwtVerifyHandler.jwtVerifier;
            var first = pool.submit(() -> verify("jwt"));
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertHealthSkipped();
                assertEquals(503, pool.submit(() -> verify("jwt")).get(2, TimeUnit.SECONDS).getStatusCode());
            } finally {
                release.countDown();
            }
            Status result = first.get(5, TimeUnit.SECONDS);
            if (!scenario.equals("empty")) {
                assertNull(result);
                assertNull(verify("jwt"));
                assertNotSame(previous, AbstractJwtVerifyHandler.jwtVerifier);
                assertEquals(multipleServers ? 1 : 0, healthyCalls.get());
                assertEquals(1, calls.get());
                return;
            }
            assertEquals(503, result.getStatusCode());
            assertHealthSkipped();
            assertThrows(IllegalStateException.class, UnifiedSecurityHandler::new);
            assertEquals(503, verify("jwt").getStatusCode());
            assertEquals(1, calls.get());
            assertSame(previous, AbstractJwtVerifyHandler.jwtVerifier);

            if (changeConfig) {
                cache.clearConfigCache(SecurityConfig.CONFIG_NAME);
                cache.putInConfigCache(SecurityConfig.CONFIG_NAME, new HashMap<>(settings));
            } else {
                assertNotNull(AbstractJwtVerifyHandler.currentVerifier(
                        () -> System.nanoTime() + TimeUnit.SECONDS.toNanos(31)));
            }
            assertNull(verify("jwt"));
            assertNotSame(previous, AbstractJwtVerifyHandler.jwtVerifier);
            assertNull(verify("jwt"));
            assertEquals(2, calls.get());
        } finally {
            healthy.stop(0);
            server.stop(0);
            cache.clearConfigCache(ClientConfig.CONFIG_NAME);
            cache.putInConfigCache(ClientConfig.CONFIG_NAME, originalClient);
        }
    }

    private static void assertHealthSkipped() throws Exception {
        var standalone = new AbstractJwtVerifyHandler() {
            @Override
            public boolean isSkipAuth(HttpServerExchange exchange) {
                return config.getSkipPathPrefixes().contains(exchange.getRequestPath());
            }
        };
        var calls = new AtomicInteger();
        standalone.next = exchange -> calls.incrementAndGet();
        standalone.handleRequest(new HttpServerExchange(null).setRequestPath("/health"));
        assertEquals(1, calls.get());
    }

    @ParameterizedTest
    @CsvSource({
            "/health/./ready, /health/ready",
            "/health/../ready, /health/ready",
            "/health/ready, /health/%2e%2E/ready",
            "/health/ready, /health/..;v=1/ready",
            "/health/ready, /health/.%2e%3bv=1/ready",
            "/orders/x/../admin/1, /orders/x/../admin/1"
    })
    void standaloneHandlersRejectDotSegmentsBeforeSkipping(String path, String uri) throws Exception {
        var settings = new HashMap<>(original);
        settings.put("skipPathPrefixes", List.of("/health"));
        settings.put("bootstrapFromKeyService", false);
        cache.putInConfigCache(SecurityConfig.CONFIG_NAME, settings);

        var jwt = Mockito.mock(AbstractJwtVerifyHandler.class, Mockito.CALLS_REAL_METHODS);
        var swt = Mockito.mock(AbstractSwtVerifyHandler.class, Mockito.CALLS_REAL_METHODS);
        Mockito.doReturn(path.startsWith("/health")).when(jwt).isSkipAuth(Mockito.any());
        HttpHandler next = exchange -> fail("Unexpected downstream call");
        jwt.setNext(next);
        swt.setNext(next);

        assertAll(() -> assertPathRejected(jwt, path, uri), () -> assertPathRejected(swt, path, uri));
        Mockito.verify(jwt, Mockito.never()).isSkipAuth(Mockito.any());
        Mockito.verify(jwt, Mockito.never()).handleJwt(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(swt, Mockito.never()).handleSwt(Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void missingDotSegmentStatusUsesUndefinedErrorFallback() {
        var jwt = Mockito.mock(AbstractJwtVerifyHandler.class, Mockito.CALLS_REAL_METHODS);
        var swt = Mockito.mock(AbstractSwtVerifyHandler.class, Mockito.CALLS_REAL_METHODS);
        String path = "/orders/./item";
        var catalog = Status.getConfig();
        Object entry = catalog.remove("ERR10099");
        try {
            assertNotNull(entry);
            assertAll(() -> assertPathRejected(jwt, path, path, "ERR10042"),
                    () -> assertPathRejected(swt, path, path, "ERR10042"),
                    () -> assertPathRejected(unified, path, path, "ERR10042"));
        } finally {
            if (entry != null) catalog.put("ERR10099", entry);
        }
    }

    private static void assertPathRejected(HttpHandler handler, String path, String uri) throws Exception {
        assertPathRejected(handler, path, uri, "ERR10099");
    }

    private static void assertPathRejected(HttpHandler handler, String path, String uri, String code) throws Exception {
        var exchange = Mockito.spy(new HttpServerExchange(null).setRequestPath(path).setRequestURI(uri));
        var sender = Mockito.mock(Sender.class);
        Mockito.doReturn(sender).when(exchange).getResponseSender();
        Mockito.doReturn(exchange).when(exchange).endExchange();

        handler.handleRequest(exchange);

        assertEquals(400, exchange.getStatusCode());
        Mockito.verify(sender).send(Mockito.contains(code));
        Mockito.verify(exchange).endExchange();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/.well-known", "/file.txt", "/v1.2/a..b"})
    void standaloneHandlersAllowDotsInNames(String path) throws Exception {
        var jwt = Mockito.mock(AbstractJwtVerifyHandler.class, Mockito.CALLS_REAL_METHODS);
        var swt = Mockito.mock(AbstractSwtVerifyHandler.class, Mockito.CALLS_REAL_METHODS);
        var calls = new AtomicInteger();
        jwt.setNext(exchange -> calls.incrementAndGet());
        swt.setNext(exchange -> calls.incrementAndGet());
        var jwtRequest = new HttpServerExchange(null).setRequestPath(path).setRequestURI(path);
        var swtRequest = new HttpServerExchange(null).setRequestPath(path).setRequestURI(path);
        Mockito.doReturn(null).when(jwt).handleJwt(jwtRequest, null, path, null);
        Mockito.doReturn(null).when(swt).handleSwt(swtRequest, path, null);

        jwt.handleRequest(jwtRequest);
        swt.handleRequest(swtRequest);

        assertEquals(2, calls.get());
    }

    @ParameterizedTest
    @CsvSource({"false,false,1", "true,false,0", "false,true,0", "true,true,0"})
    void standaloneHandlersAdvanceOnlyWhileResponseIsOpen(boolean started, boolean complete, int expectedCalls)
            throws Exception {
        var jwt = Mockito.mock(AbstractJwtVerifyHandler.class, Mockito.CALLS_REAL_METHODS);
        var swt = Mockito.mock(AbstractSwtVerifyHandler.class, Mockito.CALLS_REAL_METHODS);
        var jwtRequest = Mockito.spy(new HttpServerExchange(null).setRequestPath("/jwt"));
        var swtRequest = Mockito.spy(new HttpServerExchange(null).setRequestPath("/swt"));
        var jwtCalls = new AtomicInteger();
        var swtCalls = new AtomicInteger();
        jwt.setNext(exchange -> jwtCalls.incrementAndGet());
        swt.setNext(exchange -> swtCalls.incrementAndGet());

        // A scope lookup can send its own response and still return no error status.
        Answer<Status> verification = invocation -> {
            HttpServerExchange exchange = invocation.getArgument(0);
            Mockito.doReturn(started).when(exchange).isResponseStarted();
            Mockito.doReturn(complete).when(exchange).isComplete();
            return null;
        };
        Mockito.doAnswer(verification).when(jwt).handleJwt(jwtRequest, null, "/jwt", null);
        Mockito.doAnswer(verification).when(swt).handleSwt(swtRequest, "/swt", null);

        jwt.handleRequest(jwtRequest);
        swt.handleRequest(swtRequest);

        Mockito.verify(jwt).handleJwt(jwtRequest, null, "/jwt", null);
        Mockito.verify(swt).handleSwt(swtRequest, "/swt", null);
        assertAll(() -> assertEquals(expectedCalls, jwtCalls.get(), "JWT"),
                () -> assertEquals(expectedCalls, swtCalls.get(), "SWT"));
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 403, 500})
    void standaloneAndUnifiedStopWhenRejectionCannotBeSent(int code) throws Exception {
        var jwt = Mockito.mock(AbstractJwtVerifyHandler.class, Mockito.CALLS_REAL_METHODS);
        var swt = Mockito.mock(AbstractSwtVerifyHandler.class, Mockito.CALLS_REAL_METHODS);
        var security = Mockito.spy(unified);
        var calls = new AtomicInteger();
        HttpHandler downstream = exchange -> calls.incrementAndGet();
        jwt.setNext(downstream);
        swt.setNext(downstream);
        security.setNext(downstream);

        // Exercise the real status writer with a sender that never commits the response.
        Answer<Status> reject = invocation -> {
            HttpServerExchange exchange = invocation.getArgument(0);
            var sender = Mockito.mock(Sender.class);
            Mockito.doReturn(sender).when(exchange).getResponseSender();
            var status = new Status("ERR10002");
            status.setStatusCode(code);
            unified.setExchangeStatus(exchange, status);
            Mockito.verify(sender).send(Mockito.anyString());
            assertEquals(code, exchange.getStatusCode());
            assertFalse(exchange.isResponseStarted());
            assertFalse(exchange.isComplete());
            return null;
        };
        var jwtRequest = Mockito.spy(new HttpServerExchange(null).setRequestPath("/jwt"));
        var swtRequest = Mockito.spy(new HttpServerExchange(null).setRequestPath("/swt"));
        var unifiedRequest = Mockito.spy(new HttpServerExchange(null).setRequestPath("/jwt"));
        Mockito.doAnswer(reject).when(jwt).handleJwt(jwtRequest, null, "/jwt", null);
        Mockito.doAnswer(reject).when(swt).handleSwt(swtRequest, "/swt", null);
        Mockito.doAnswer(reject).when(security).verifyUnifiedSecurity(unifiedRequest);

        jwt.handleRequest(jwtRequest);
        swt.handleRequest(swtRequest);
        security.handleRequest(unifiedRequest);
        assertEquals(0, calls.get());
    }

    @Test
    void directEntryPointsAlsoRefreshWithoutStandaloneHandleRequest() throws Exception {
        var jwt = new AbstractJwtVerifyHandler() {
            @Override
            public boolean isSkipAuth(HttpServerExchange exchange) { return false; }
        };
        var swt = new AbstractSwtVerifyHandler() {
            @Override
            public List<String> getSpecScopes(HttpServerExchange exchange, Map<String, Object> audit) {
                return List.of();
            }
        };
        reload(true, false);
        assertTrue(jwt.isEnabled());
        assertTrue(swt.isEnabled());

        SecurityConfig changed = reload(true, true);
        // Stop at the missing-token check without contacting a key or introspection service.
        var exchange = new HttpServerExchange(null);
        assertEquals("ERR10002", jwt.handleJwt(exchange, "/jwt", "/jwt", null).getCode());
        assertEquals("ERR10002", swt.handleSwt(exchange, "/swt", null).getCode());
        assertSame(changed, AbstractJwtVerifyHandler.config);
        assertSame(changed, AbstractSwtVerifyHandler.config);
        assertTrue(jwt.getJwtVerifier().enableJwtCache);
        assertSame(changed, SwtVerifier.config);
    }
}
