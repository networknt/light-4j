package com.networknt.security;

import com.networknt.cache.CacheManager;
import com.networknt.client.ClientConfig;
import com.networknt.client.oauth.OauthHelper;
import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import com.sun.net.httpserver.HttpServer;
import org.jose4j.jwk.JsonWebKey;
import org.jose4j.jwk.RsaJsonWebKey;
import org.jose4j.jwk.RsaJwkGenerator;
import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwt.JwtClaims;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Isolated
class JwkRefreshTest {
    private final Config cache = Config.getInstance();
    private final Map<String, Object> originalClient = ClientConfig.get().getMappedConfig();
    private final Map<String, Object> originalSecurity = SecurityConfig.load().getMappedConfig();
    private final SecurityConfig oldConfig = JwtVerifier.config;
    private final Map<String, java.security.cert.X509Certificate> oldCertificates = JwtVerifier.certMap;
    private final List<String> oldFingerprints = JwtVerifier.fingerPrints;
    private final String oldAudience = JwtVerifier.audience;
    private final Map<String, String> oldAudiences = JwtVerifier.audienceMap;
    private final AtomicLong clock = new AtomicLong();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger otherCalls = new AtomicInteger();
    private volatile String response = "{\"keys\":[]}";
    private RsaJsonWebKey signingKey;
    private HttpServer server;

    @BeforeEach
    void start() throws Exception {
        signingKey = RsaJwkGenerator.generateJwk(2048);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                var counter = exchange.getRequestURI().getPath().equals("/other") ? otherCalls : calls;
                counter.incrementAndGet();
                byte[] body = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        JwtVerifier.audience = null;
        JwtVerifier.audienceMap = null;
        var security = new HashMap<>(originalSecurity);
        security.put("bootstrapFromKeyService", false);
        security.put("enableJwtCache", false);
        security.put("jwt", Map.of("keyResolver", "JsonWebKeySet"));
        replace(SecurityConfig.CONFIG_NAME, security);
    }

    private void replace(String name, Map<String, Object> settings) {
        cache.clearConfigCache(name);
        cache.putInConfigCache(name, settings);
    }

    private void configureClient(boolean multiple) {
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        var first = Map.of("server_url", url, "uri", "/keys", "enableHttp2", false);
        var other = Map.of("server_url", url, "uri", "/other", "enableHttp2", false);
        var keys = multiple ? Map.of("server_url", url, "uri", "/default", "enableHttp2", false,
                "serviceIdAuthServers", Map.of("first", first, "other", other)) : first;
        var client = new HashMap<>(originalClient);
        client.put("tls", Map.of("loadDefaultTrustStore", true, "loadKeyStore", false, "loadTrustStore", true));
        client.put("pathPrefixServices", Map.of("/first", "first", "/other", "other", "/bad", "typo",
                "/api/a", "first", "/api/b", "other"));
        client.put("oauth", Map.of("multipleAuthServers", multiple, "token", Map.of("key", keys)));
        replace(ClientConfig.CONFIG_NAME, client);
    }

    private JwtVerifier verifier(boolean multiple) {
        configureClient(multiple);
        var verifier = new JwtVerifier(SecurityConfig.load(), clock::get);
        verifier.cacheManager = null;
        return verifier;
    }

    @AfterEach
    void restore() {
        if (server != null) server.stop(0);
        replace(ClientConfig.CONFIG_NAME, originalClient);
        replace(SecurityConfig.CONFIG_NAME, originalSecurity);
        JwtVerifier.config = oldConfig;
        JwtVerifier.certMap = oldCertificates;
        JwtVerifier.fingerPrints = oldFingerprints;
        JwtVerifier.audience = oldAudience;
        JwtVerifier.audienceMap = oldAudiences;
    }

    private String token(String kid) throws Exception {
        var claims = new JwtClaims();
        claims.setSubject("fixture");
        claims.setExpirationTimeMinutesInTheFuture(5);
        var signature = new JsonWebSignature();
        signature.setAlgorithmHeaderValue(AlgorithmIdentifiers.RSA_USING_SHA256);
        signature.setKeyIdHeaderValue(kid);
        signature.setKey(signingKey.getPrivateKey());
        signature.setPayload(claims.toJson());
        return signature.getCompactSerialization();
    }

    private void publish(String kid) {
        signingKey.setKeyId(kid);
        response = "{\"keys\":[" + signingKey.toJson(JsonWebKey.OutputControlLevel.PUBLIC_ONLY) + "]}";
    }

    private static void reject(JwtVerifier verifier, String token) {
        assertThrows(VerificationException.class, () -> verifier.verifyJwt(token, false, true));
    }

    @Test
    void differentMissesShareOneResponseAndRotationIsDetected() throws Exception {
        var verifier = verifier(false);
        publish("current");
        reject(verifier, token("missing"));
        assertEquals("fixture", verifier.verifyJwt(token("current"), false, true).getSubject());
        signingKey = RsaJwkGenerator.generateJwk(2048);
        publish("rotated");
        String rotated = token("rotated");
        reject(verifier, rotated);
        assertEquals(1, calls.get());
        clock.addAndGet(TimeUnit.SECONDS.toNanos(5));
        assertEquals("fixture", verifier.verifyJwt(rotated, false, true).getSubject());
        assertEquals(2, calls.get());
    }

    @Test
    void failedRefreshKeepsKnownKeysOnlyUntilTheirOriginalDeadline() throws Exception {
        var verifier = verifier(false);
        publish("current");
        String current = token("current");
        assertEquals("fixture", verifier.verifyJwt(current, false, true).getSubject());
        clock.set(TimeUnit.SECONDS.toNanos(5));
        response = "unavailable";
        verifier.cacheManager = mock(CacheManager.class);
        reject(verifier, token("unknown"));
        assertEquals("fixture", verifier.verifyJwt(current, false, true).getSubject());
        assertEquals(2, calls.get());
        verify(verifier.cacheManager, never()).put(anyString(), anyString(), any());
        clock.set(TimeUnit.SECONDS.toNanos(10));
        reject(verifier, current);
        assertEquals(3, calls.get());
        publish("current");
        clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
        assertEquals("fixture", verifier.verifyJwt(current, false, true).getSubject());
        assertEquals(4, calls.get());
    }

    @Test
    void successfulEmptySetRemovesOldKeys() throws Exception {
        var verifier = verifier(false);
        publish("current");
        String current = token("current");
        assertEquals("fixture", verifier.verifyJwt(current, false, true).getSubject());
        clock.set(TimeUnit.SECONDS.toNanos(5));
        response = "{\"keys\":[]}";
        reject(verifier, current);
        assertEquals(2, calls.get());
    }

    @Test
    void coldFailureRetriesAfterOneSecond() throws Exception {
        var verifier = verifier(false);
        response = "unavailable";
        String current = token("current");
        reject(verifier, current);
        publish("current");
        clock.set(TimeUnit.MILLISECONDS.toNanos(999));
        reject(verifier, current);
        assertEquals(1, calls.get());
        clock.set(TimeUnit.SECONDS.toNanos(1));
        assertEquals("fixture", verifier.verifyJwt(current, false, true).getSubject());
        assertEquals(2, calls.get());
    }

    @Test
    void malformedResponseIsThrottledUntilConfigChanges() throws Exception {
        var verifier = verifier(false);
        response = "unavailable";
        reject(verifier, token("first"));
        reject(verifier, token("second"));
        assertEquals(1, calls.get());
        configureClient(false);
        publish("current");
        assertEquals("fixture", verifier.verifyJwt(token("current"), false, true).getSubject());
        assertEquals(2, calls.get());
    }

    @Test
    void runtimeFailureIsThrottled() throws Exception {
        var verifier = verifier(false);
        String current = token("current");
        try (var oauth = mockStatic(OauthHelper.class)) {
            oauth.when(() -> OauthHelper.getKey(any())).thenThrow(new IllegalStateException("unavailable"));
            reject(verifier, current);
            reject(verifier, current);
            oauth.verify(() -> OauthHelper.getKey(any()), times(1));
        }
    }

    @Test
    void unknownServiceDoesNotUseDefaultKeys() throws Exception {
        var verifier = verifier(true);
        String current = token("current");
        publish("current");
        for (var ids : List.of(List.of("typo"), List.of("first", "typo"))) {
            var error = assertThrows(ConfigException.class,
                    () -> verifier.verifyJwt(current, false, true, null, "/first", ids));
            assertTrue(error.getMessage().contains("typo"));
        }
        assertEquals(0, calls.get());
        assertEquals(0, otherCalls.get());
    }

    @Test
    void cachedClaimsCannotHideAnUnknownService() throws Exception {
        var verifier = verifier(true);
        verifier.enableJwtCache = true;
        var entries = attachCache(verifier, JwtVerifier.JWT);
        publish("current");
        String current = token("current");
        verifier.verifyJwt(current, false, true, "/first", "/first", List.of("first"));
        assertFalse(entries.isEmpty());
        var invalid = List.of("first", "typo");
        var error = assertThrows(ConfigException.class,
                () -> verifier.verifyJwt(current, false, true, "/first", "/first", invalid));
        assertTrue(error.getMessage().contains("typo"));
        assertEquals(1, calls.get());
    }

    @Test
    void unknownPathServiceNamesTheMissingIdWithoutContactingDefault() throws Exception {
        var verifier = verifier(true);
        String current = token("current");
        var error = assertThrows(ConfigException.class,
                () -> verifier.verifyJwt(current, false, true, null, "/bad/orders", null));
        assertTrue(error.getMessage().contains("typo"));
        assertEquals(0, calls.get());
        assertEquals(0, otherCalls.get());
    }

    @Test
    void emptyServiceListUsesRequestPathAndItsCache() throws Exception {
        var verifier = verifier(true);
        var entries = attachCache(verifier, JwtVerifier.JWK);
        publish("current");
        String current = token("current");
        for (int i = 0; i < 2; i++) {
            assertEquals("fixture", verifier.verifyJwt(current, false, true, null, "/other/orders", List.of()).getSubject());
            clock.addAndGet(TimeUnit.SECONDS.toNanos(11));
        }
        assertTrue(entries.containsKey("other:current"));
        assertEquals(1, otherCalls.get());
        assertEquals(0, calls.get());
    }

    private Map<String, Object> attachCache(JwtVerifier verifier, String name) {
        var entries = new HashMap<String, Object>();
        var manager = mock(CacheManager.class);
        when(manager.get(eq(name), anyString())).thenAnswer(call -> entries.get(call.getArgument(1)));
        doAnswer(call -> entries.put(call.getArgument(1), call.getArgument(2)))
                .when(manager).put(eq(name), anyString(), any());
        verifier.cacheManager = manager;
        return entries;
    }

    @Test
    void serviceListUsesBareKeyIdInSingleServerMode() throws Exception {
        var verifier = verifier(false);
        var entries = attachCache(verifier, JwtVerifier.JWK);
        publish("current");
        String current = token("current");
        var services = List.of("first", "other");
        assertEquals("fixture", verifier.verifyJwt(current, false, true, null, null, services).getSubject());
        assertTrue(entries.containsKey("current"));
        clock.set(TimeUnit.SECONDS.toNanos(11));
        response = "unavailable";
        assertEquals("fixture", verifier.verifyJwt(current, false, true, null, null, services).getSubject());
        assertEquals(1, calls.get());
    }

    @Test
    void retriesAfterOneSecondEvenWithFallbackKeys() throws Exception {
        var verifier = verifier(false);
        publish("current");
        String current = token("current");
        assertEquals("fixture", verifier.verifyJwt(current, false, true).getSubject());
        clock.set(TimeUnit.SECONDS.toNanos(5));
        response = "unavailable";
        assertEquals("fixture", verifier.verifyJwt(current, false, true).getSubject());
        publish("rotated");
        String rotated = token("rotated");
        clock.set(TimeUnit.MILLISECONDS.toNanos(5999));
        reject(verifier, rotated);
        assertEquals(2, calls.get());
        clock.set(TimeUnit.SECONDS.toNanos(6));
        assertEquals("fixture", verifier.verifyJwt(rotated, false, true).getSubject());
        assertEquals(3, calls.get());
    }

    @Test
    void missingServiceListDoesNotShareClaimsAcrossPaths() throws Exception {
        checkPathSelectedClaims(null);
    }

    @Test
    void emptyServiceListDoesNotShareClaimsAcrossPaths() throws Exception {
        checkPathSelectedClaims(List.of());
    }

    private void checkPathSelectedClaims(List<String> services) throws Exception {
        var verifier = verifier(true);
        verifier.enableJwtCache = true;
        var entries = attachCache(verifier, JwtVerifier.JWT);
        publish("current");
        String current = token("current");
        var claims = verifier.verifyJwt(current, false, true, "/api", "/api/a", services);
        assertEquals("fixture", claims.getSubject());
        response = "{\"keys\":[]}";
        assertThrows(VerificationException.class,
                () -> verifier.verifyJwt(current, false, true, "/api", "/api/b", services));
        assertEquals(1, otherCalls.get());
        assertTrue(entries.isEmpty());

        // An entry written before an upgrade must also be ignored.
        entries.put("/api:" + current, claims.toJson());
        assertThrows(VerificationException.class,
                () -> verifier.verifyJwt(current, false, true, "/api", "/api/b", services));
    }

    @Test
    void unprefixedClaimsAreNotSharedAcrossServers() throws Exception {
        var verifier = verifier(true);
        verifier.enableJwtCache = true;
        var entries = attachCache(verifier, JwtVerifier.JWT);
        publish("current");
        String current = token("current");
        assertEquals("fixture", verifier.verifyJwt(current, false, true, null, "/first", null).getSubject());
        response = "{\"keys\":[]}";
        assertThrows(VerificationException.class, () -> verifier.verifyJwt(current, false, true, null, "/other", null));
        assertEquals(1, otherCalls.get());
        assertTrue(entries.isEmpty());
    }

    @Test
    void singleServerStillCachesUnprefixedClaims() throws Exception {
        var verifier = verifier(false);
        verifier.enableJwtCache = true;
        var entries = attachCache(verifier, JwtVerifier.JWT);
        publish("current");
        String current = token("current");
        assertEquals("fixture", verifier.verifyJwt(current, false, true).getSubject());
        assertTrue(entries.containsKey(current));
        response = "unavailable";
        clock.set(TimeUnit.SECONDS.toNanos(11));
        assertEquals("fixture", verifier.verifyJwt(current, false, true).getSubject());
        assertEquals(1, calls.get());
    }

    @Test
    void onlyTheSupplyingServiceCachesTheKey() throws Exception {
        var verifier = verifier(true);
        var entries = attachCache(verifier, JwtVerifier.JWK);
        publish("current");
        String current = token("current");
        assertEquals("fixture", verifier.verifyJwt(current, false, true, null, null, List.of("first", "other")).getSubject());
        response = "{\"keys\":[]}";
        var other = List.of("other");
        assertThrows(VerificationException.class, () -> verifier.verifyJwt(current, false, true, null, null, other));
        assertEquals(1, otherCalls.get());
        assertEquals(List.of("first:current"), List.copyOf(entries.keySet()));
    }

    @Test
    void pathAndServiceListShareOnlyTheSelectedServer() throws Exception {
        var verifier = verifier(true);
        String missing = token("missing");
        assertThrows(VerificationException.class, () -> verifier.verifyJwt(missing, false, true, null, "/first", null));
        var services = List.of("first", "other");
        assertThrows(VerificationException.class, () -> verifier.verifyJwt(missing, false, true, null, null, services));
        assertEquals(1, calls.get());
        assertEquals(1, otherCalls.get());
    }

    @Test
    void concurrentMissesShareOneLookup() throws Exception {
        var verifier = verifier(false);
        String first = token("first");
        String second = token("second");
        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests = List.of(first, second).stream().map(jwt -> pool.submit(() -> {
                start.await();
                reject(verifier, jwt);
                return true;
            })).toList();
            start.countDown();
            for (var request : requests) assertTrue(request.get(5, TimeUnit.SECONDS));
        }
        assertEquals(1, calls.get());
    }
}
