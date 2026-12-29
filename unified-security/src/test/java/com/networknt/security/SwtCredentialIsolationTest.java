package com.networknt.security;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.networknt.client.oauth.OauthHelper;
import com.networknt.client.oauth.TokenInfo;
import com.networknt.exception.ClientException;
import com.networknt.handler.Handler;
import com.networknt.httpstring.HttpStringConstants;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.Headers;
import io.undertow.util.HttpString;
import com.networknt.monad.Success;
import com.networknt.client.AuthServerConfig;
import com.networknt.client.ClientConfig;
import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

@Isolated
class SwtCredentialIsolationTest {
    private final Config cache = Config.getInstance();
    private final Map<String, Object> original = ClientConfig.get().getMappedConfig();
    private final SecurityConfig previous = SwtVerifier.config;
    private final SwtVerifier verifier = new SwtVerifier(SecurityConfig.load());
    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<String, String> received = new ConcurrentHashMap<>();
    private final CountDownLatch concurrent = new CountDownLatch(2);
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final List<String> credentials = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private AuthServerConfig shared;

    @BeforeEach
    void configure() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(pool);
        server.createContext("/introspect", this::introspect);
        server.createContext("/admin", this::introspect);
        server.createContext("/inactive", this::introspect);
        server.start();
    }

    private void configureClient(boolean multiple) {
        configureClient(multiple, server.getAddress().getPort());
    }

    private void configureClient(boolean multiple, int inactivePort) {
        var endpoint = Map.of("server_url", "http://127.0.0.1:" + server.getAddress().getPort(),
                "uri", "/introspect", "client_id", "configured", "client_secret", "default-secret");
        var settings = new HashMap<>(original);
        settings.put("pathPrefixServices", new java.util.LinkedHashMap<>(Map.of("/orders", "orders-auth", "/missing", "missing-auth")));
        settings.put("tls", Map.of("loadDefaultTrustStore", true, "loadKeyStore", false, "loadTrustStore", true));
        var keys = new HashMap<String, Object>(endpoint);
        if (multiple) {
            var inactive = new HashMap<>(endpoint);
            inactive.put("server_url", "http://127.0.0.1:" + inactivePort);
            inactive.put("uri", "/inactive");
            inactive.put("client_id", "inactive");
            inactive.put("client_secret", "inactive-secret");
            var admin = new HashMap<>(endpoint);
            admin.put("uri", "/admin");
            admin.put("client_id", "admin");
            admin.put("client_secret", "admin-secret");
            keys.put("client_id", "unmapped");
            keys.put("serviceIdAuthServers", Map.of("orders-auth", endpoint, "inactive-auth", inactive, "admin-auth", admin));
        }
        settings.put("oauth", Map.of("multipleAuthServers", multiple, "token", Map.of("key", keys)));
        cache.clearConfigCache(ClientConfig.CONFIG_NAME);
        cache.putInConfigCache(ClientConfig.CONFIG_NAME, settings);
        if (multiple) shared = verifier.getJwkConfig(ClientConfig.get(), "orders-auth");
    }

    @AfterEach
    void restore() {
        if (server != null) server.stop(0);
        pool.close();
        SwtVerifier.config = previous;
        cache.clearConfigCache(ClientConfig.CONFIG_NAME);
        cache.putInConfigCache(ClientConfig.CONFIG_NAME, original);
    }

    private void introspect(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            calls.add(path);
            String form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            received.put(form, authorization);
            credentials.add(new String(Base64.getDecoder().decode(authorization.substring("Basic ".length())), StandardCharsets.UTF_8));
            if (form.startsWith("token=parallel")) {
                concurrent.countDown();
                if (!concurrent.await(5, TimeUnit.SECONDS)) return;
            }
            boolean active = path.equals(form.equals("token=admin") ? "/admin" : "/introspect");
            byte[] response = ("{\"active\":" + active + "}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }

    private void verify(String token, List<String> services, String id, String secret) {
        assertTrue(verifier.verifySwt(token, "/orders/1", services, id, secret).isSuccess());
    }

    @ParameterizedTest
    @CsvSource({
            "ERR10079,connection,ClientException > IllegalStateException",
            "ERR10079,malformed,RuntimeException",
            "ERR10080,invalid_client,invalid_client",
            "ERR10080,unknown,unrecognized error",
            "ERR10081,inactive,none"
    })
    void introspectionFailuresKeepTokensOutOfLogsAndResponses(String code, String scenario, String diagnostic) {
        configureClient(true);
        String token = "private-swt-fixture";
        var logger = (Logger) org.slf4j.LoggerFactory.getLogger(SwtVerifier.class);
        var originalLevel = logger.getLevel();
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        logger.setLevel(Level.TRACE);
        try (var oauth = mockStatic(OauthHelper.class)) {
            var request = oauth.when(() -> OauthHelper.getIntrospection(eq(token), any()));
            switch (scenario) {
                case "connection" -> request.thenThrow(new ClientException(new IllegalStateException(token)));
                case "malformed" -> request.thenReturn(Success.of("{\"sub\":\"" + token + "\","));
                case "inactive" -> request.thenReturn(Success.of("{\"active\":false,\"sub\":\"" + token + "\"}"));
                default -> {
                    String error = "unknown".equals(scenario) ? token : scenario;
                    request.thenReturn(Success.of("{\"error\":\"" + error + "\",\"error_description\":\"" + token + "\"}"));
                }
            }
            var result = verifier.verifySwt(token, "/orders/1", null, null, null);
            assertTrue(result.isFailure());
            var status = result.getError();
            assertEquals(code, status.getCode());
            assertFalse(status.getDescription().contains(token));
            assertFalse(status.getDescription().contains("%s"));
            assertFalse(status.toString().contains(token));
            assertFalse(events.list.isEmpty());
            if (!"none".equals(diagnostic)) {
                assertTrue(events.list.stream().anyMatch(event -> event.getLevel() == Level.ERROR
                        && event.getFormattedMessage().contains(diagnostic)
                        && event.getFormattedMessage().contains("127.0.0.1")));
            }
            for (var event : events.list) {
                assertFalse(event.getFormattedMessage().contains(token));
                assertNull(event.getThrowableProxy());
            }
        } finally {
            logger.detachAppender(events);
            logger.setLevel(originalLevel);
            events.stop();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void matchesLongestWholePathPrefix(boolean specificFirst) throws Exception {
        configureClient(true);
        var paths = ClientConfig.get().getPathPrefixServices();
        paths.clear();
        if (specificFirst) paths.put("/orders/admin", "admin-auth");
        paths.put("/orders", "orders-auth");
        if (!specificFirst) paths.put("/orders/admin", "admin-auth");
        assertTrue(verifier.verifySwt("admin", "/orders/admin/1", null, null, null).isSuccess());
        assertCredentials("admin", "admin:admin-secret");
        assertTrue(verifier.verifySwt("valid", "/orders/1", null, null, null).isSuccess());
        assertCredentials("valid", "configured:default-secret");
        assertTrue(verifier.verifySwt("valid", "/orders/admin/1", null, null, null).isFailure());
        assertTrue(verifier.verifySwt("admin", "/orders/1", null, null, null).isFailure());
        assertEquals(List.of("/admin", "/introspect", "/admin", "/introspect"), calls);
        var error = assertThrows(ConfigException.class,
                () -> verifier.verifySwt("other", "/orders-admin", null, null, null));
        assertTrue(error.getMessage().contains("serviceId cannot be identified"));
    }

    @Test
    void handlerKeepsCredentialsAndScopeExceptionsPrivateAtTraceLevel() throws Exception {
        var oldVerifier = AbstractSwtVerifyHandler.swtVerifier;
        var oldConfig = AbstractSwtVerifyHandler.config;
        var originalSettings = SecurityConfig.load().getMappedConfig();
        var settings = new HashMap<>(originalSettings);
        settings.put("enableVerifyScope", true);
        settings.put("swtClientIdHeader", "X-Client-Id");
        settings.put("swtClientSecretHeader", "X-Client-Secret");
        var logger = (Logger) AbstractSwtVerifyHandler.logger;
        var originalLevel = logger.getLevel();
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        logger.setLevel(Level.TRACE);
        try {
            cache.clearConfigCache(SecurityConfig.CONFIG_NAME);
            cache.putInConfigCache(SecurityConfig.CONFIG_NAME, settings);
            var security = SecurityConfig.load();
            AbstractSwtVerifyHandler.config = security;
            var stub = mock(SwtVerifier.class);
            AbstractSwtVerifyHandler.swtVerifier = stub;
            String secret = "secret-one-secret-two";
            String primary = "primary-token";
            String scope = "scope-token";
            var info = new TokenInfo();
            when(stub.verifySwt(primary, "/orders", null, "client", secret)).thenReturn(Success.of(info));
            when(stub.verifySwt(scope, "/orders", null, "client", secret))
                    .thenThrow(new IllegalStateException(scope));
            var exchange = new HttpServerExchange(null);
            var headers = exchange.getRequestHeaders();
            headers.put(Headers.AUTHORIZATION, "Bearer " + primary);
            headers.put(HttpStringConstants.SCOPE_TOKEN, "Bearer " + scope);
            headers.put(new HttpString("X-Client-Id"), "client");
            headers.put(new HttpString("X-Client-Secret"), secret);
            var handler = new AbstractSwtVerifyHandler() {
                @Override
                public List<String> getSpecScopes(HttpServerExchange request, Map<String, Object> audit) {
                    return List.of();
                }
            };
            var status = handler.handleSwt(exchange, "/orders", null);
            assertEquals("ERR10082", status.getCode());
            assertFalse(status.toString().contains(scope));
            assertFalse(events.list.isEmpty());
            for (var event : events.list) {
                String message = event.getFormattedMessage();
                assertFalse(message.contains("secret-two"));
                assertFalse(message.contains("primary-to"));
                assertFalse(message.contains("scope-toke"));
                assertNull(event.getThrowableProxy());
            }
        } finally {
            logger.detachAppender(events);
            logger.setLevel(originalLevel);
            events.stop();
            AbstractSwtVerifyHandler.swtVerifier = oldVerifier;
            AbstractSwtVerifyHandler.config = oldConfig;
            cache.clearConfigCache(SecurityConfig.CONFIG_NAME);
            cache.putInConfigCache(SecurityConfig.CONFIG_NAME, originalSettings);
        }
    }

    @ParameterizedTest
    @CsvSource({"true, false", "true, true", "false, false"})
    void removesCredentialsAfterVerification(boolean verifyScope, boolean withScope) throws Exception {
        var oldVerifier = AbstractSwtVerifyHandler.swtVerifier;
        var oldConfig = AbstractSwtVerifyHandler.config;
        var originalSettings = SecurityConfig.load().getMappedConfig();
        var settings = new HashMap<>(originalSettings);
        settings.put("enableVerifyScope", verifyScope);
        settings.put("swtClientIdHeader", "X-Client-Id");
        settings.put("swtClientSecretHeader", "X-Client-Secret");
        try {
            cache.clearConfigCache(SecurityConfig.CONFIG_NAME);
            cache.putInConfigCache(SecurityConfig.CONFIG_NAME, settings);
            var security = SecurityConfig.load();
            AbstractSwtVerifyHandler.config = security;
            var stub = mock(SwtVerifier.class);
            AbstractSwtVerifyHandler.swtVerifier = stub;
            String secret = "secret-one-secret-two";
            String primary = "primary-token";
            String scope = "scope-token";
            var info = new TokenInfo();
            when(stub.verifySwt(primary, "/orders", null, "client", secret)).thenReturn(Success.of(info));
            if (withScope) when(stub.verifySwt(scope, "/orders", null, "client", secret)).thenReturn(Success.of(info));
            var exchange = new HttpServerExchange(null);
            var headers = exchange.getRequestHeaders();
            headers.put(Headers.AUTHORIZATION, "Bearer " + primary);
            if (withScope) headers.put(HttpStringConstants.SCOPE_TOKEN, "Bearer " + scope);
            headers.put(new HttpString("X-Client-Id"), "client");
            headers.put(new HttpString("X-Client-Secret"), secret);
            var handler = new AbstractSwtVerifyHandler() {
                @Override
                public List<String> getSpecScopes(HttpServerExchange request, Map<String, Object> audit) {
                    assertTrue(verifyScope);
                    assertNull(request.getRequestHeaders().getFirst("X-Client-Id"));
                    assertNull(request.getRequestHeaders().getFirst("X-Client-Secret"));
                    return List.of();
                }
            };
            exchange.setRequestPath("/orders");
            var forwarded = new java.util.concurrent.atomic.AtomicBoolean();
            handler.setNext(request -> {
                var downstream = request.getRequestHeaders();
                assertNull(downstream.getFirst("X-Client-Id"));
                assertNull(downstream.getFirst("X-Client-Secret"));
                assertEquals("Bearer " + primary, downstream.getFirst(Headers.AUTHORIZATION));
                forwarded.set(true);
            });
            handler.handleRequest(exchange);
            assertTrue(forwarded.get());
            org.mockito.Mockito.verify(stub).verifySwt(primary, "/orders", null, "client", secret);
            if (withScope) org.mockito.Mockito.verify(stub).verifySwt(scope, "/orders", null, "client", secret);
        } finally {
            AbstractSwtVerifyHandler.swtVerifier = oldVerifier;
            AbstractSwtVerifyHandler.config = oldConfig;
            cache.clearConfigCache(SecurityConfig.CONFIG_NAME);
            cache.putInConfigCache(SecurityConfig.CONFIG_NAME, originalSettings);
        }
    }

    private void assertCredentials(String token, String credentials) {
        String encoded = Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
        assertEquals("Basic " + encoded, received.get("token=" + token));
    }

    private void assertConfiguredCredentials() {
        assertSame(shared, verifier.getJwkConfig(ClientConfig.get(), "orders-auth"));
        assertArrayEquals("configured".toCharArray(), shared.getClientId());
        assertArrayEquals("default-secret".toCharArray(), shared.getClientSecret());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void unknownServiceNeverSendsTokenToDefaultServer(boolean byServiceId) {
        configureClient(true);
        List<String> services = byServiceId ? List.of("missing-auth") : null;
        String path = byServiceId ? "/orders/1" : "/missing/1";
        ConfigException failure = assertThrows(ConfigException.class,
                () -> verifier.verifySwt("unknown", path, services, null, null));
        assertTrue(failure.getMessage().contains("missing-auth"));
        assertTrue(received.isEmpty());
    }

    @ParameterizedTest
    @CsvSource({
            "orders-auth, inactive:inactive-secret, caller:caller-secret",
            "inactive-auth, caller:caller-secret, configured:default-secret",
            ", inactive:inactive-secret, configured:default-secret"
    })
    void onlySelectedServiceReceivesHeaderCredentials(String recipient, String first, String second) throws Exception {
        var inactive = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        inactive.createContext("/inactive", this::introspect);
        inactive.start();
        var handlers = Handler.getHandlers();
        var previousHandler = handlers.get("swt");
        var previousVerifier = AbstractSwtVerifyHandler.swtVerifier;
        var previousConfig = AbstractSwtVerifyHandler.config;
        try {
            server.removeContext("/inactive");
            configureClient(true, inactive.getAddress().getPort());
            var policy = new HashMap<String, Object>();
            policy.put("prefix", "/orders");
            policy.put("swt", true);
            policy.put("swtServiceIds", "inactive-auth, orders-auth");
            if (recipient != null) policy.put("swtHeaderServiceId", recipient);
            cache.clearConfigCache(UnifiedSecurityConfig.CONFIG_NAME);
            cache.putInConfigCache(UnifiedSecurityConfig.CONFIG_NAME, Map.of("pathPrefixAuths", List.of(policy)));
            handlers.put("swt", new AbstractSwtVerifyHandler() {
                @Override
                public List<String> getSpecScopes(HttpServerExchange request, Map<String, Object> audit) {
                    return List.of();
                }
            });
            var exchange = new HttpServerExchange(null);
            exchange.setRequestPath("/orders");
            var headers = exchange.getRequestHeaders();
            headers.put(Headers.AUTHORIZATION, "Bearer primary");
            headers.put(HttpStringConstants.SCOPE_TOKEN, "Bearer secondary");
            headers.put(new HttpString(SecurityConfig.load().getSwtClientIdHeader()), "caller");
            headers.put(new HttpString(SecurityConfig.load().getSwtClientSecretHeader()), "caller-secret");

            assertNull(new UnifiedSecurityHandler().verifyUnifiedSecurity(exchange));
            assertEquals(List.of("/inactive", "/introspect", "/inactive", "/introspect"), calls);
            assertEquals(List.of(first, second, first, second), credentials);
            assertNull(exchange.getAttachment(AbstractSwtVerifyHandler.HEADER_SERVICE_ID));
            assertConfiguredCredentials();
        } finally {
            inactive.stop(0);
            if (previousHandler == null) handlers.remove("swt");
            else handlers.put("swt", previousHandler);
            AbstractSwtVerifyHandler.swtVerifier = previousVerifier;
            AbstractSwtVerifyHandler.config = previousConfig;
            cache.clearConfigCache(UnifiedSecurityConfig.CONFIG_NAME);
        }
    }

    @Test
    void headerRecipientMustResolveBeforeIntrospection() {
        var ids = List.of("inactive-auth", "orders-auth");
        configureClient(false);
        assertThrows(ConfigException.class, () ->
                verifier.verifySwt("primary", "/orders", ids, "caller", "secret", "orders-auth"));
        configureClient(true);
        assertThrows(ConfigException.class, () ->
                verifier.verifySwt("primary", "/orders", ids, "caller", "secret", "admin-auth"));
        assertTrue(calls.isEmpty());
    }

    @Test
    void partialHeaderPairKeepsConfiguredCredentialsDuringFallback() {
        configureClient(true);
        var ids = List.of("inactive-auth", "orders-auth");
        assertTrue(verifier.verifySwt("primary", "/orders", ids, "caller", null, "orders-auth").isSuccess());
        assertEquals(List.of("inactive:inactive-secret", "configured:default-secret"), credentials);
    }

    @Test
    void rejectsInvalidHeaderServiceId() {
        for (Object recipient : List.of(" ", "other", 42, List.of("orders-auth"))) {
            var policy = Map.<String, Object>of("prefix", "/orders", "swt", true,
                    "swtServiceIds", "inactive-auth, orders-auth", "swtHeaderServiceId", recipient);
            var policies = List.of(policy);
            var error = assertThrows(ConfigException.class,
                    () -> UnifiedSecurityConfig.populatePathPrefixAuths(policies));
            assertTrue(error.getMessage().contains("swtHeaderServiceId"));
        }
    }

    private static List<String> parseIds(Object ids) {
        return UnifiedSecurityConfig.populatePathPrefixAuths(List.of(
                Map.of("prefix", "/orders", "swt", true, "swtServiceIds", ids))).getFirst().getSwtServiceIds();
    }

    @Test
    void parsesJsonServiceIdsAfterWhitespace() {
        assertEquals(List.of("orders-auth"), parseIds(" \n [\"orders-auth\"]"));
    }

    @Test
    void rejectsInvalidServiceIdSettings() {
        for (Object setting : List.of(42, List.of("orders-auth", 42))) {
            var error = assertThrows(ConfigException.class, () -> parseIds(setting));
            assertEquals("swtServiceIds must be a list of strings.", error.getMessage());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", " , , ", "[\" \",\"\"]"})
    void blankIdsUsePathMapping(String ids) {
        configureClient(true);
        verify("blank", parseIds(ids), null, null);
        assertCredentials("blank", "configured:default-secret");
    }

    @Test
    void skipsBlankEntriesAndTriesServicesInOrder() {
        configureClient(true);
        var ids = parseIds(" , inactive-auth, ,orders-auth, ");
        assertEquals(List.of("inactive-auth", "orders-auth"), ids);
        assertEquals(ids, parseIds(List.of("inactive-auth", " ", "orders-auth", "")));
        verify("fallback", ids, null, null);
        assertEquals(List.of("/inactive", "/introspect"), calls);
    }

    @ParameterizedTest
    @ValueSource(strings = {"orders-auth", "inactive-auth"})
    void unknownSecondIdPreventsAllIntrospection(String first) {
        configureClient(true);
        var services = List.of(first, "missing-auth");
        ConfigException failure = assertThrows(ConfigException.class, () ->
                verifier.verifySwt("unknown", "/orders/1", services, null, null));
        assertTrue(failure.getMessage().contains("missing-auth"));
        assertTrue(calls.isEmpty());
    }

    @Test
    void emptyServiceListUsesPathMapping() {
        configureClient(true);
        verify("empty", List.of(), null, null);
        assertCredentials("empty", "configured:default-secret");
        assertThrows(ConfigException.class,
                () -> verifier.verifySwt("unknown", "/missing/1", List.of(), null, null));
    }

    @Test
    void singleServerStillUsesConfiguredAndOverriddenCredentials() {
        configureClient(false);
        verify("override", null, "first", "first-secret");
        verify("default", null, null, null);
        assertCredentials("override", "first:first-secret");
        assertCredentials("default", "configured:default-secret");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void overrideDoesNotAffectLaterRequests(boolean byServiceId) {
        configureClient(true);
        List<String> services = byServiceId ? List.of("orders-auth") : null;
        verify("override", services, "first", "first-secret");
        verify("default", services, null, null);
        verify("partial", services, "second", null);
        assertCredentials("override", "first:first-secret");
        assertCredentials("default", "configured:default-secret");
        assertCredentials("partial", "configured:default-secret");
        assertConfiguredCredentials();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void concurrentRequestsKeepTheirOwnCredentials(boolean byServiceId) throws Exception {
        configureClient(true);
        List<String> services = byServiceId ? List.of("orders-auth") : null;
        var first = pool.submit(() -> verify("parallel1", services, "first", "first-secret"));
        var second = pool.submit(() -> verify("parallel2", services, "second", "second-secret"));
        first.get(10, TimeUnit.SECONDS);
        second.get(10, TimeUnit.SECONDS);
        assertCredentials("parallel1", "first:first-secret");
        assertCredentials("parallel2", "second:second-secret");
        assertConfiguredCredentials();
    }
}
