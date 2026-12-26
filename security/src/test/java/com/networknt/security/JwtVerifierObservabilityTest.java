package com.networknt.security;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.networknt.client.ClientConfig;
import com.networknt.config.Config;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Isolated
class JwtVerifierObservabilityTest extends JwtVerifierJwkBase {
    private final Config cache = Config.getInstance();
    // Load client.yml by name. ClientConfig.get() keeps using the last file name an earlier test asked for.
    private final Map<String, Object> originalClient = ClientConfig.get(ClientConfig.CONFIG_NAME).getMappedConfig();
    private final Map<String, Object> originalSecurity = SecurityConfig.load().getMappedConfig();
    private final SecurityConfig oldConfig = JwtVerifier.config;
    private final Map<String, X509Certificate> oldCertificates = JwtVerifier.certMap;
    private final List<String> oldFingerprints = JwtVerifier.fingerPrints;
    private final Logger verifierLogger = (Logger) LoggerFactory.getLogger(JwtVerifier.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final AtomicInteger calls = new AtomicInteger();
    private HttpServer server;

    @BeforeEach
    void captureLogs() {
        logs.start();
        verifierLogger.addAppender(logs);
    }

    @AfterEach
    void restore() {
        verifierLogger.detachAppender(logs);
        if (server != null) server.stop(0);
        replace(ClientConfig.CONFIG_NAME, originalClient);
        replace(SecurityConfig.CONFIG_NAME, originalSecurity);
        JwtVerifier.config = oldConfig;
        JwtVerifier.certMap = oldCertificates;
        JwtVerifier.fingerPrints = oldFingerprints;
    }

    @Test
    void testHttpErrorLogging() throws Exception {
        assertKeyFailureIsLogged(500, "Internal Server Error Body");
    }

    @Test
    void testMalformedJwkLogging() throws Exception {
        assertKeyFailureIsLogged(200, "not-a-json");
    }

    private void assertKeyFailureIsLogged(int status, String response) throws Exception {
        startKeyServer(status, response);
        var verifier = new JwtVerifier(configure());
        verifier.cacheManager = null;
        String jwt = getJwt(5, "some-kid");

        assertThrows(VerificationException.class, () -> verifier.verifyJwt(jwt, true, true));

        assertEquals(1, calls.get());
        List<String> errors = logs.list.stream().filter(event -> event.getLevel() == Level.ERROR)
                .map(ILoggingEvent::getFormattedMessage).toList();
        assertEquals(1, errors.size(), errors::toString);
        String error = errors.get(0);
        assertTrue(error.startsWith("Failed to refresh JWK set for service default"), error);
        assertTrue(error.contains(JwtVerifier.GET_KEY_ERROR), error);
        assertFalse(error.contains(response), error);
    }

    private void startKeyServer(int status, String response) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/keys", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                byte[] body = response.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
    }

    // Use the config cache. Files written to target/test-classes would be loaded by the next test run.
    private SecurityConfig configure() {
        var client = new HashMap<>(originalClient);
        client.put("oauth", Map.of("multipleAuthServers", false, "token", Map.of("key", Map.of(
                "server_url", "http://127.0.0.1:" + server.getAddress().getPort(),
                "uri", "/keys", "enableHttp2", false))));
        replace(ClientConfig.CONFIG_NAME, client);

        var security = new HashMap<>(originalSecurity);
        security.put("bootstrapFromKeyService", false);
        security.put("jwt", Map.of("keyResolver", JwtVerifier.JWT_KEY_RESOLVER_JWKS));
        replace(SecurityConfig.CONFIG_NAME, security);
        return SecurityConfig.load();
    }

    private void replace(String name, Map<String, Object> settings) {
        cache.clearConfigCache(name);
        cache.putInConfigCache(name, settings);
    }
}
