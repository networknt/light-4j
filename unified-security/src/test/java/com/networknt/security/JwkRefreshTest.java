package com.networknt.security;

import com.networknt.cache.CacheManager;
import com.networknt.client.ClientConfig;
import com.networknt.client.oauth.OauthHelper;
import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import com.sun.net.httpserver.HttpServer;
import org.jose4j.jwk.JsonWebKey;
import org.jose4j.jwk.JsonWebKeySet;
import org.jose4j.jwk.RsaJsonWebKey;
import org.jose4j.jwk.RsaJwkGenerator;
import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.consumer.ErrorCodes;
import org.jose4j.jwt.consumer.InvalidJwtSignatureException;
import org.jose4j.jwt.consumer.InvalidJwtException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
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
    private final AtomicLong clock = new AtomicLong();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger otherCalls = new AtomicInteger();
    private volatile String response = "{\"keys\":[]}";
    private volatile String otherResponse;
    private RsaJsonWebKey signingKey;
    private HttpServer server;

    @BeforeEach
    void start() throws Exception {
        signingKey = RsaJwkGenerator.generateJwk(2048);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                boolean other = exchange.getRequestURI().getPath().equals("/other");
                var counter = other ? otherCalls : calls;
                counter.incrementAndGet();
                byte[] body = (other && otherResponse != null ? otherResponse : response).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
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
        configureClient(multiple, null);
    }

    private void configureClient(boolean multiple, String audience) {
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        var first = new HashMap<String, Object>(Map.of("server_url", url, "uri", "/keys", "enableHttp2", false));
        if (audience != null) first.put("audience", audience);
        var other = Map.of("server_url", url, "uri", "/other", "enableHttp2", false);
        var keys = multiple ? Map.of("server_url", url, "uri", "/default", "enableHttp2", false,
                "serviceIdAuthServers", Map.of("first", first, "other", other)) : first;
        var client = new HashMap<>(originalClient);
        client.put("tls", Map.of("loadDefaultTrustStore", true, "loadKeyStore", false, "loadTrustStore", true));
        client.put("pathPrefixServices", new java.util.LinkedHashMap<>(Map.of("/first", "first", "/other", "other", "/bad", "typo",
                "/api/a", "first", "/api/b", "other")));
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
    }

    private String token(String kid) throws Exception {
        return token(kid, signingKey);
    }

    private String token(String kid, RsaJsonWebKey key) throws Exception {
        var claims = new JwtClaims();
        claims.setSubject("fixture");
        claims.setExpirationTimeMinutesInTheFuture(5);
        var signature = new JsonWebSignature();
        signature.setAlgorithmHeaderValue(AlgorithmIdentifiers.RSA_USING_SHA256);
        signature.setKeyIdHeaderValue(kid);
        signature.setKey(key.getPrivateKey());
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
    void blankPrefixDoesNotActAsRoot() {
        configureClient(true);
        var client = ClientConfig.get();
        var paths = client.getPathPrefixServices();
        paths.clear();
        paths.put("", "first");
        paths.put("/orders", "other");
        assertThrows(ConfigException.class, () -> TokenVerifier.serviceForPath(client, "/unmapped"));
        assertEquals("other", TokenVerifier.serviceForPath(client, "/orders"));
    }

    @Test
    void blankServiceDoesNotFallBackToParent() {
        configureClient(true);
        var client = ClientConfig.get();
        var paths = client.getPathPrefixServices();
        paths.clear();
        paths.put("/orders", "first");
        paths.put("/orders/admin", " ");
        assertThrows(ConfigException.class, () -> TokenVerifier.serviceForPath(client, "/orders/admin/1"));
        paths.put("/orders/admin/users", "other");
        assertEquals("other", TokenVerifier.serviceForPath(client, "/orders/admin/users"));
    }

    @Test
    void fallsBackToTheNearestMatchingSegment() {
        configureClient(true);
        var client = ClientConfig.get();
        var paths = client.getPathPrefixServices();
        paths.clear();
        paths.put("/orders/admin", "admin");
        paths.put("/orders/", "children");
        paths.put("/orders", "orders");
        paths.put("/", "root");

        assertEquals("root", TokenVerifier.serviceForPath(client, "/"));
        assertEquals("root", TokenVerifier.serviceForPath(client, "/orders-admin"));
        assertEquals("orders", TokenVerifier.serviceForPath(client, "/orders"));
        assertEquals("children", TokenVerifier.serviceForPath(client, "/orders/"));
        assertEquals("children", TokenVerifier.serviceForPath(client, "/orders/administrator"));
        assertEquals("admin", TokenVerifier.serviceForPath(client, "/orders/admin"));
        assertEquals("admin", TokenVerifier.serviceForPath(client, "/orders/admin/1"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void matchesLongestWholePathPrefix(boolean specificFirst) throws Exception {
        var verifier = verifier(true);
        publish("current");
        String current = token("current");
        var parentKey = RsaJwkGenerator.generateJwk(2048);
        parentKey.setKeyId("current");
        otherResponse = new JsonWebKeySet(parentKey).toJson(JsonWebKey.OutputControlLevel.PUBLIC_ONLY);
        String parent = token("current", parentKey);
        var paths = ClientConfig.get().getPathPrefixServices();
        paths.clear();
        if (specificFirst) paths.put("/orders/admin", "first");
        paths.put("/orders", "other");
        if (!specificFirst) paths.put("/orders/admin", "first");
        assertEquals("fixture", verifier.verifyJwt(current, false, true, null, "/orders/admin/1", null).getSubject());
        assertEquals("fixture", verifier.verifyJwt(parent, false, true, null, "/orders/1", null).getSubject());
        assertThrows(InvalidJwtSignatureException.class,
                () -> verifier.verifyJwt(parent, false, true, null, "/orders/admin/1", null));
        assertThrows(InvalidJwtSignatureException.class,
                () -> verifier.verifyJwt(current, false, true, null, "/orders/1", null));
        var error = assertThrows(ConfigException.class,
                () -> verifier.verifyJwt(current, false, true, null, "/orders-admin", null));
        assertTrue(error.getMessage().contains("serviceId cannot be identified"));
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
        assertEquals(1, entries.size());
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
        assertEquals(1, entries.size());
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
        assertEquals(1, entries.size());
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
        assertEquals(1, entries.size());
    }

    @Test
    void cachedClaimsAreReusedOnlyForTheSameServiceList() throws Exception {
        var verifier = verifier(true);
        verifier.enableJwtCache = true;
        attachCache(verifier, JwtVerifier.JWT);
        publish("current");
        String current = token("current");
        var first = List.of("first");
        var other = List.of("other");
        assertEquals("fixture", verifier.verifyJwt(current, false, true, "/api", "/api/a", first).getSubject());
        response = "{\"keys\":[]}";
        clock.set(TimeUnit.SECONDS.toNanos(11));
        assertThrows(VerificationException.class,
                () -> verifier.verifyJwt(current, false, true, "/api", "/api/a", other));
        assertEquals(1, otherCalls.get());
        assertEquals("fixture", verifier.verifyJwt(current, false, true, "/api", "/api/a", first).getSubject());
        assertEquals(1, calls.get());
    }

    private SecurityConfig bootstrapSettings() {
        var settings = spy(SecurityConfig.load());
        when(settings.isBootstrapFromKeyService()).thenReturn(true);
        return settings;
    }

    private JwtVerifier certificateVerifier() throws Exception {
        var certificate = mock(X509Certificate.class);
        when(certificate.getPublicKey()).thenReturn(signingKey.getPublicKey());
        when(certificate.getEncoded()).thenReturn(new byte[]{1});
        var settings = spy(SecurityConfig.load());
        when(settings.getCertificate()).thenReturn(Map.of("current", "test.crt"));
        when(settings.getKeyResolver()).thenReturn(JwtVerifier.JWT_KEY_RESOLVER_X509CERT);
        return new JwtVerifier(settings) {
            @Override
            public X509Certificate readCertificate(String filename) {
                return certificate;
            }
        };
    }

    // Stop the request after parsing, then resume it while the replacement is loading its first key set.
    private JwtClaims duringReload(JwtVerifier active, Callable<JwtClaims> request) throws Exception {
        var parsed = new CountDownLatch(1);
        var loading = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        doAnswer(call -> {
            var context = call.callRealMethod();
            parsed.countDown();
            assertTrue(loading.await(10, TimeUnit.SECONDS));
            return context;
        }).when(active).parseJwt(anyString());

        var settings = bootstrapSettings();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var reload = pool.submit(() -> {
                assertTrue(parsed.await(10, TimeUnit.SECONDS));
                try (var oauth = mockStatic(OauthHelper.class)) {
                    oauth.when(() -> OauthHelper.getKey(any())).thenAnswer(call -> {
                        loading.countDown();
                        assertTrue(resume.await(10, TimeUnit.SECONDS));
                        return response;
                    });
                    return new JwtVerifier(settings);
                }
            });
            try {
                return request.call();
            } finally {
                resume.countDown();
                reload.get(10, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void inFlightRequestKeepsPathAudienceDuringReload() throws Exception {
        configureClient(true);
        publish("current");
        var servers = ClientConfig.get().getOAuth().getToken().getKey().getServiceIdAuthServers();
        // The second service has not been visited when the first key request blocks.
        String service = servers.keySet().stream().skip(1).findFirst().orElseThrow();
        servers.get(service).setAudience("required");
        var active = spy(new JwtVerifier(bootstrapSettings()));
        String current = token("current");
        String path = "/" + service;
        var error = assertThrows(InvalidJwtException.class,
                () -> duringReload(active, () -> active.verifyJwt(current, false, true, path, path, null)));
        assertTrue(error.hasErrorCode(ErrorCodes.AUDIENCE_INVALID));
    }

    @Test
    void inFlightRequestKeepsCertificateDuringReload() throws Exception {
        configureClient(false);
        publish("replacement");
        var active = spy(certificateVerifier());
        String current = token("current");
        var claims = duringReload(active, () -> active.verifyJwt(current, false, true));
        assertEquals("fixture", claims.getSubject());
        assertEquals(1, active.getFingerPrints().size());
    }

    @Test
    void replacedVerifierIgnoresClaimsForARemovedCertificate() throws Exception {
        configureClient(false);
        var old = certificateVerifier();
        old.enableJwtCache = true;
        attachCache(old, JwtVerifier.JWT);
        String current = token("current");
        assertEquals("fixture", old.verifyJwt(current, false, true).getSubject());

        // The new settings no longer contain the certificate.
        var replacement = verifier(false);
        replacement.enableJwtCache = true;
        replacement.cacheManager = old.cacheManager;
        reject(replacement, current);
    }

    @Test
    void replacedVerifierChecksAChangedAudience() throws Exception {
        configureClient(false, "required");
        var old = new JwtVerifier(SecurityConfig.load());
        old.enableJwtCache = true;
        attachCache(old, JwtVerifier.JWT);
        publish("current");
        String current = token("current");
        assertEquals("fixture", old.verifyJwt(current, false, true).getSubject());

        // Enable bootstrap without changing the client or clearing the shared cache.
        var replacement = new JwtVerifier(bootstrapSettings());
        replacement.enableJwtCache = true;
        replacement.cacheManager = old.cacheManager;
        assertThrows(InvalidJwtException.class, () -> replacement.verifyJwt(current, false, true));

        old.enableJwtCache = false;
        assertEquals("fixture", old.verifyJwt(current, false, true).getSubject());
    }

    @ParameterizedTest
    @ValueSource(strings = {JwtVerifier.JWT, JwtVerifier.JWK})
    void clientReloadIgnoresEarlierCacheEntries(String name) throws Exception {
        var verifier = verifier(false);
        verifier.enableJwtCache = true;
        attachCache(verifier, name);
        publish("current");
        String current = token("current");
        assertEquals("fixture", verifier.verifyJwt(current, false, true).getSubject());
        response = "{\"keys\":[]}";
        assertEquals("fixture", verifier.verifyJwt(current, false, true).getSubject());
        assertEquals(1, calls.get());
        configureClient(false);
        reject(verifier, current);
        assertEquals(2, calls.get());
    }

    @Test
    void replacedVerifierIgnoresKeysCachedBeforeTheReload() throws Exception {
        var old = verifier(false);
        attachCache(old, JwtVerifier.JWK);
        publish("current");
        String current = token("current");
        assertEquals("fixture", old.verifyJwt(current, false, true).getSubject());
        response = "{\"keys\":[]}";
        var replacement = verifier(false);
        replacement.cacheManager = old.cacheManager;
        reject(replacement, current);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void bootstrappedKeysAreFoundWithoutAnotherLookup(boolean multiple) throws Exception {
        var security = new HashMap<>(SecurityConfig.load().getMappedConfig());
        security.put("bootstrapFromKeyService", true);
        replace(SecurityConfig.CONFIG_NAME, security);
        publish("current");
        var entries = new HashMap<String, Object>();
        var manager = mock(CacheManager.class);
        when(manager.get(eq(JwtVerifier.JWK), anyString())).thenAnswer(call -> entries.get(call.getArgument(1)));
        doAnswer(call -> entries.put(call.getArgument(1), call.getArgument(2)))
                .when(manager).put(eq(JwtVerifier.JWK), anyString(), any());
        try (var managers = mockStatic(CacheManager.class)) {
            managers.when(CacheManager::getInstance).thenReturn(manager);
            configureClient(multiple);
            var verifier = new JwtVerifier(SecurityConfig.load(), clock::get);
            int loaded = calls.get() + otherCalls.get();
            var services = multiple ? List.of("first") : null;
            assertEquals("fixture", verifier.verifyJwt(token("current"), false, true, null, null, services).getSubject());
            assertEquals(loaded, calls.get() + otherCalls.get());
        }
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
