package com.networknt.pathdeny;

import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import io.undertow.Undertow;
import io.undertow.UndertowOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PathDenyHandlerTest {
    private static final Path CONFIG_FILE = Path.of("target/test-classes/config/path-deny-test.yml");
    private Undertow server;
    private int port;
    private byte[] original;

    @BeforeEach
    void start() throws Exception {
        original = Files.readAllBytes(CONFIG_FILE);
        reload("""
                enabled: true
                rules:
                  - path: /document/v1/abc/def
                  - path: /document/v1/exact
                    methods: [get]
                    status: 404
                    notFoundBasePath: /document/v1///
                  - path: /document/v1/private
                    match: prefix
                  - path: /document/v1/upload
                    match: prefix
                    methods: [POST]
                  - path: /document/v1/{id}/receipt
                    match: template
                    methods: [DELETE]
                    status: 404
                  - path: /document/v1/{id}/internal
                    match: template
                """);

        PathDenyHandler handler = new PathDenyHandler("path-deny-test");
        handler.setNext(exchange -> exchange.getResponseSender().send(exchange.getRequestURI()));
        server = Undertow.builder()
                .addHttpListener(0, "127.0.0.1")
                .setServerOption(UndertowOptions.DECODE_SLASH, false)
                .setHandler(handler)
                .build();
        server.start();
        port = ((InetSocketAddress) server.getListenerInfo().getFirst().getAddress()).getPort();
    }

    @AfterEach
    void stop() throws Exception {
        try {
            if (server != null) server.stop();
        } finally {
            if (original != null) Files.write(CONFIG_FILE, original);
            Config.getInstance().clear();
        }
    }

    @Test
    void packagedConfigurationIsDisabledByDefault() {
        assertFalse(new PathDenyHandler().isEnabled());
    }

    @Test
    void matchesExactPrefixAndTemplateWithOptionalMethodFilters() throws Exception {
        assertStatus("PATCH", "/document/v1/abc/def", 403);
        assertStatus("GET", "/document/v1/exact", 404);
        assertStatus("HEAD", "/document/v1/exact", 404);
        assertStatus("POST", "/document/v1/exact", 200);

        assertStatus("GET", "/document/v1/private", 403);
        assertStatus("HEAD", "/document/v1/private/nested", 403);
        assertStatus("GET", "/document/v1/private-other", 200);
        assertStatus("POST", "/document/v1/upload/nested", 403);
        assertStatus("GET", "/document/v1/upload/nested", 200);

        assertStatus("DELETE", "/document/v1/123/receipt", 404);
        assertStatus("GET", "/document/v1/123/receipt", 200);
        assertStatus("GET", "/document/v1/456/internal", 403);
        assertStatus("GET", "/document/v1/456/other", 200);
    }

    @Test
    void notFoundDescriptionUsesRawSpecRelativePathWhenConfigured() throws Exception {
        String denied = responseBody(assertStatus("GET", "/document/v1/%65xact", 404));
        assertTrue(denied.contains("ERR10007"), denied);
        assertTrue(denied.contains("Request path /%65xact cannot be found in the spec."), denied);

        String unmounted = responseBody(assertStatus("DELETE", "/document/v1/1%32/receipt", 404));
        assertTrue(unmounted.contains("Request path /document/v1/12/receipt cannot be found in the spec."), unmounted);
    }

    @Test
    void rootSpecNotFoundDescriptionRemovesOneExtraLeadingSlash() throws Exception {
        reload("""
                enabled: true
                rules:
                  - path: /document/v1/exact
                    status: 404
                    notFoundBasePath: /
                """);
        String denied = responseBody(assertStatus("GET", "//document/v1/exact", 404));
        assertTrue(denied.contains("Request path /document/v1/exact cannot be found in the spec."), denied);
    }

    @Test
    void comparesNormalizedPathsAndForwardsAnAllowedUriUnchanged() throws Exception {
        for (String path : new String[]{
                "/document/v1/abc/def/",
                "/document/v1//abc/def",
                "/document/v1/abc/./def",
                "/document/v1/x/../abc/def",
                "/document/v1/abc%2Fdef",
                "/Document/v1/ABC/DEF",
                "/document/v1/abc/def?query=other"
        }) {
            String response = assertStatus("GET", path, 403);
            assertTrue(response.contains("ERR10098"), response);
        }

        String neighbour = "/document/v1//abc/nearby%2Fitem";
        assertTrue(assertStatus("GET", neighbour, 200).endsWith(neighbour));
    }

    @Test
    void reloadAddsAndRemovesRulesAndHonoursDisabledConfig() throws Exception {
        assertStatus("GET", "/document/v1/abc/def", 403);
        assertStatus("GET", "/document/v1/reloaded", 200);

        reload("""
                enabled: true
                rules: '[{"path":"/document/v1/reloaded"}]'
                """);
        assertStatus("GET", "/document/v1/abc/def", 200);
        assertStatus("GET", "/document/v1/reloaded", 403);

        reload("""
                enabled: false
                rules:
                  - path: /document/v1/reloaded
                """);
        assertStatus("GET", "/document/v1/reloaded", 200);
    }

    @Test
    void invalidRulesFailAtStartupAndKeepTheLastValidRulesDuringReload() throws Exception {
        reload("""
                enabled: true
                rules:
                  - path: /document/v1/unrelated
                  - path: /document/v1/abc/def
                    status: 401
                """);
        assertThrows(ConfigException.class, () -> new PathDenyHandler("path-deny-test"));
        assertStatus("GET", "/document/v1/abc/def", 403);
        assertStatus("GET", "/document/v1/unrelated", 200);

        reload("enabled: true");
        assertStatus("GET", "/document/v1/abc/def", 200);
    }

    private static String responseBody(String response) {
        return response.substring(response.indexOf("\r\n\r\n") + 4);
    }

    private void reload(String config) throws Exception {
        Files.writeString(CONFIG_FILE, config);
        Config.getInstance().clear();
    }

    private String assertStatus(String method, String requestTarget, int status) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            String request = method + " " + requestTarget + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(response.startsWith("HTTP/1.1 " + status + " "), method + " " + requestTarget + ": " + response);
            return response;
        }
    }
}
