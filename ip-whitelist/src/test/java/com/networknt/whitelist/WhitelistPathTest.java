/*
 * Copyright (c) 2016 Network New Technologies Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.networknt.whitelist;

import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import com.networknt.config.JsonMapper;
import io.undertow.Undertow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WhitelistPathTest {
    private static final String CONFIG = "whitelist-path-test";
    private final WhitelistHandler handler = new WhitelistHandler("whitelist-map");
    private final InetAddress peer = InetAddress.ofLiteral("192.0.2.1");

    @AfterEach
    void clearConfig() {
        Config.getInstance().clearConfigCache(CONFIG);
    }

    private WhitelistConfig load(boolean defaultAllow, Object paths) {
        Config.getInstance().putInConfigCache(CONFIG, Map.of("enabled", true, "defaultAllow", defaultAllow, "paths", paths));
        return WhitelistConfig.load(CONFIG);
    }

    @ParameterizedTest
    @CsvSource({
            "0.0.0.0/0,          192.0.2.1,       2001:db8::1",
            "0.0.0.0/0,          255.255.255.255, ::1",
            "192.0.2.1/0,        192.0.2.1,       ::1",
            "192.0.2.1/0,        203.0.113.9,     ::1",
            "128.0.0.0/1,        128.0.0.0,       127.255.255.255",
            "192.0.2.7/24,       192.0.2.255,     192.0.3.0",
            "192.0.2.128/25,     192.0.2.128,     192.0.2.127",
            "192.0.2.199/25,     192.0.2.128,     192.0.2.127",
            "192.0.2.0/31,       192.0.2.1,       192.0.2.2",
            "192.0.2.1/32,       192.0.2.1,       192.0.2.0",
            "0:0:0:0:0:0:0:0/0,  2001:db8::1,     192.0.2.1",
            "2001:db8:0:0:0:0:0:1/0,  ::1,          192.0.2.1",
            "2001:db8:0:0:8000:0:0:0/65, 2001:db8:0:0:8000::, 2001:db8:0:0:7fff:ffff:ffff:ffff",
            "2001:db8:0:0:abcd:1:2:3/65, 2001:db8:0:0:8000::, 2001:db8:0:0:7fff:ffff:ffff:ffff",
            "2001:db8:0:0:0:0:0:1/128, 2001:db8::1, 2001:db8::2"
    })
    void cidrMatchesOnlyAddressesInTheNetwork(String rule, String inside, String outside) {
        for (boolean allow : List.of(true, false)) {
            var config = load(allow, Map.of("/admin", List.of(rule)));
            assertEquals(allow, handler.isAllowed(InetAddress.ofLiteral(inside), "/admin", config));
            assertEquals(!allow, handler.isAllowed(InetAddress.ofLiteral(outside), "/admin", config));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"192.0.2.255", "192.0.*.255", "192.0.2.255/32"})
    void acceptsMaximumIpv4Octet(String rule) {
        var config = load(true, Map.of("/admin", List.of(rule)));
        assertTrue(handler.isAllowed(InetAddress.ofLiteral("192.0.2.255"), "/admin", config));
        assertFalse(handler.isAllowed(InetAddress.ofLiteral("192.0.2.254"), "/admin", config));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "0.0.0.0/33", "0.0.0.0/-1", "0:0:0:0:0:0:0:0/129", "0:0:0:0:0:0:0:0/-1",
            "256.0.0.1", "192.0.2.999", "10.256.*.*", "*.0.999.1",
            "10.0.0.300/24", "10.0.256.1/16", "999.0.0.0/0"
    })
    void invalidIpRuleNamesPathAndRule(String rule) {
        var paths = Map.of("/admin", List.of(rule));
        var error = assertThrows(ConfigException.class, () -> load(true, paths));
        assertTrue(error.getMessage().contains("/admin"));
        assertTrue(error.getMessage().contains(rule));
    }

    static List<Arguments> invalidAddressLists() {
        var cases = new ArrayList<Arguments>();
        for (boolean defaultAllow : List.of(true, false)) {
            for (boolean withRoot : List.of(true, false)) {
                for (boolean nullList : List.of(true, false)) {
                    var paths = new LinkedHashMap<String, Object>();
                    paths.put("/admin", nullList ? null : List.of());
                    if (withRoot) {
                        paths.put("/", List.of("192.0.2.1"));
                    }
                    cases.add(Arguments.of(defaultAllow, paths));
                    String json = "{\"/admin\":" + (nullList ? "null" : "[]")
                            + (withRoot ? ",\"/\":[\"192.0.2.1\"]" : "") + "}";
                    cases.add(Arguments.of(defaultAllow, json));
                }
            }
        }
        return cases;
    }

    @ParameterizedTest
    @MethodSource("invalidAddressLists")
    void rejectsMissingAddressesForConfiguredPath(boolean defaultAllow, Object paths) {
        var error = assertThrows(ConfigException.class, () -> load(defaultAllow, paths));
        assertTrue(error.getMessage().contains("/admin"));
        assertTrue(error.getMessage().contains("non-empty list"));
    }

    @Test
    void disabledHandlerIgnoresInvalidPaths() {
        var paths = new LinkedHashMap<String, Object>();
        paths.put("/admin", List.of());
        paths.put("/users", null);
        paths.put("/invalid", java.util.Collections.singletonList(null));
        Config.getInstance().putInConfigCache(CONFIG, Map.of("enabled", false, "paths", paths));
        assertFalse(new WhitelistHandler(CONFIG).isEnabled());
    }

    static List<List<String>> invalidReloadRules() {
        return List.of(List.of(), List.of("192.0.2.256"), List.of("10.999.*.*"), List.of("10.0.0.300/24"),
                List.of("FE45:0:0:0:0:0:0:00G1"),
                List.of("FE45:0:0:0:0:0:00G1:*"), List.of("FE45:0:0:0:0:0:0:00G1/64"));
    }

    @ParameterizedTest
    @MethodSource("invalidReloadRules")
    void invalidReloadKeepsTheEntirePreviousPolicyUntilCorrected(List<String> rules) {
        Config cache = Config.getInstance();
        String name = WhitelistConfig.CONFIG_NAME;
        var original = cache.getJsonMapConfig(name);
        try {
            cache.putInConfigCache(name, Map.of("enabled", true, "defaultAllow", false,
                    "paths", Map.of("/admin", List.of("192.0.2.1"))));
            var previous = WhitelistConfig.load();
            cache.putInConfigCache(name, Map.of("enabled", true, "defaultAllow", true,
                    "paths", Map.of("/admin", rules)));
            assertSame(previous, WhitelistConfig.load());
            assertFalse(handler.isAllowed(peer, "/admin", WhitelistConfig.load()));
            assertFalse(handler.isAllowed(peer, "/other", WhitelistConfig.load()));

            cache.putInConfigCache(name, Map.of("enabled", true, "defaultAllow", true,
                    "paths", Map.of("/admin", List.of("192.0.2.1"))));
            assertTrue(handler.isAllowed(peer, "/admin", WhitelistConfig.load()));
        } finally {
            cache.putInConfigCache(name, original);
            WhitelistConfig.load();
        }
    }

    @Test
    void disabledHandlerForwardsRequestsUntilReEnabled() throws Exception {
        Config cache = Config.getInstance();
        String name = WhitelistConfig.CONFIG_NAME;
        var original = cache.getJsonMapConfig(name);
        var enabled = Map.of("enabled", true, "defaultAllow", false, "paths", Map.of());
        try (var client = HttpClient.newHttpClient()) {
            cache.putInConfigCache(name, enabled);
            var whitelist = new WhitelistHandler();
            whitelist.setNext(exchange -> exchange.getResponseSender().send("forwarded"));
            var server = Undertow.builder().addHttpListener(0, "127.0.0.1").setHandler(whitelist).build();
            server.start();
            try {
                int port = ((InetSocketAddress) server.getListenerInfo().getFirst().getAddress()).getPort();
                var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/admin"))
                        .timeout(Duration.ofSeconds(10)).build();
                var body = HttpResponse.BodyHandlers.ofString();
                assertEquals(403, client.send(request, body).statusCode());

                cache.putInConfigCache(name, Map.of("enabled", false, "defaultAllow", false, "paths", Map.of()));
                var response = client.send(request, body);
                assertEquals(200, response.statusCode());
                assertEquals("forwarded", response.body());

                cache.putInConfigCache(name, Map.of("enabled", true, "defaultAllow", false,
                        "paths", Map.of("/admin", List.of())));
                assertEquals(500, client.send(request, body).statusCode());

                cache.putInConfigCache(name, enabled);
                assertEquals(403, client.send(request, body).statusCode());
            } finally {
                server.stop();
            }
        } finally {
            cache.putInConfigCache(name, original);
            WhitelistConfig.load();
        }
    }

    @Test
    void disablingOnReloadIgnoresMalformedPaths() {
        Config cache = Config.getInstance();
        String name = WhitelistConfig.CONFIG_NAME;
        var original = cache.getJsonMapConfig(name);
        try {
            cache.putInConfigCache(name, Map.of("enabled", true, "paths", Map.of()));
            assertTrue(WhitelistConfig.load().isEnabled());
            cache.putInConfigCache(name, Map.of("enabled", false, "paths", Map.of("/admin", List.of("bad"))));
            assertFalse(WhitelistConfig.load().isEnabled());
        } finally {
            cache.putInConfigCache(name, original);
            WhitelistConfig.load();
        }
    }

    @Test
    void invalidActivationCannotFallBackToDisabledPolicy() {
        Config cache = Config.getInstance();
        String name = WhitelistConfig.CONFIG_NAME;
        var original = cache.getJsonMapConfig(name);
        try {
            var paths = Map.of("/admin", List.of());
            cache.putInConfigCache(name, Map.of("enabled", false, "paths", paths));
            assertFalse(WhitelistConfig.load().isEnabled());
            cache.putInConfigCache(name, Map.of("enabled", true, "paths", paths));
            assertThrows(ConfigException.class, () -> WhitelistConfig.load());
        } finally {
            cache.putInConfigCache(name, original);
            WhitelistConfig.load();
        }
    }

    @Test
    void malformedListsNameThePath() {
        for (Object value : List.of("192.0.2.1", List.of(123), List.of(" "), List.of("bad"),
                java.util.Collections.singletonList(null))) {
            var paths = Map.of("/admin", value);
            var error = assertThrows(ConfigException.class, () -> load(true, paths));
            assertTrue(error.getMessage().contains("/admin"));
        }
    }

    @Test
    void emptyPathsMapStillUsesDefaultAllow() {
        for (boolean allow : List.of(true, false)) {
            assertEquals(allow, handler.isAllowed(peer, "/admin", load(allow, Map.of())));
            assertEquals(allow, handler.isAllowed(peer, "/admin", load(allow, "{}")));
        }
    }

    @Test
    void matchesOnlyTheConfiguredSegmentAndItsDescendants() {
        var config = load(true, Map.of("/pay", List.of("192.0.2.2")));
        assertFalse(handler.isAllowed(peer, "/pay", config));
        assertFalse(handler.isAllowed(peer, "/pay/x", config));
        assertTrue(handler.isAllowed(peer, "/payments", config));
        assertTrue(handler.isAllowed(peer, "/pay-later", config));
    }

    @Test
    void alternateSeparatorsUseTheSameAcl() {
        var config = load(true, Map.of("/admin", List.of("192.0.2.2")));
        for (String path : List.of("/admin/users", "/admin%2Fusers", "/admin%2fusers",
                "/admin%5Cusers", "/admin%5cusers", "/admin\\users")) {
            assertFalse(handler.isAllowed(peer, path, config), path);
        }
        assertTrue(handler.isAllowed(peer, "/administrator", config));
    }

    @Test
    void repeatedSeparatorsPreserveNestedAclSelection() {
        var config = load(true, Map.of("/admin/users", List.of("192.0.2.2")));
        for (String path : List.of("//admin/users", "/admin//users", "/admin%2F/users", "/admin/%5Cusers")) {
            assertFalse(handler.isAllowed(peer, path, config), path);
        }
    }

    @Test
    void configuredPrefixesAndRequestsUseTheSameSeparators() {
        for (String prefix : List.of("/files%2Fprivate", "/files%5cprivate", "/files\\private", "/files//private")) {
            var config = load(true, Map.of(prefix, List.of("192.0.2.2")));
            assertFalse(handler.isAllowed(peer, prefix, config), prefix);
            assertFalse(handler.isAllowed(peer, "/files/private/x", config), prefix);
            assertTrue(handler.isAllowed(peer, "/files/privately", config), prefix);
        }
    }

    @Test
    void rejectsConflictingRulesAfterNormalization() {
        var paths = Map.of("/files/private", List.of("192.0.2.1"), "/files%2Fprivate", List.of("192.0.2.2"));
        assertThrows(ConfigException.class, () -> load(true, paths));
    }

    @Test
    void removesParametersFromEachSegmentBeforeMatching() {
        var config = load(true, Map.of("/admin/users", List.of("192.0.2.2")));
        for (String path : List.of("/admin;x=1/users;y=2", "/admin%3Bx=1/users%3by=2",
                "/admin%3bx=1%2Fusers/42", "/admin/;x=1/users")) {
            assertFalse(handler.isAllowed(peer, path, config), path);
        }
        assertTrue(handler.isAllowed(peer, "/admin;x=1/users2", config));
    }

    @Test
    void siblingPathsUseTheirOwnRules() {
        var paths = new LinkedHashMap<String, Object>();
        paths.put("/pay", List.of("192.0.2.0/24"));
        paths.put("/payments", List.of("192.0.2.2"));
        var config = load(true, paths);
        assertTrue(handler.isAllowed(peer, "/pay/x", config));
        assertFalse(handler.isAllowed(peer, "/payments/x", config));
    }

    @Test
    void firstConfiguredMatchWinsInEitherOrder() {
        var paths = new LinkedHashMap<String, Object>();
        paths.put("/pay", List.of("192.0.2.1"));
        paths.put("/pay/internal", List.of("192.0.2.2"));
        assertTrue(handler.isAllowed(peer, "/pay/internal/x", load(true, paths)));
        assertFalse(handler.isAllowed(peer, "/pay/internal/x", load(true, paths.reversed())));
    }

    @Test
    void jsonMappingsPreserveRootAndTrailingSlashOrder() {
        var config = load(true, """
                {"/pay/":["192.0.2.1"], "/":["192.0.2.2"]}
                """);
        assertTrue(handler.isAllowed(peer, "/pay/", config));
        assertTrue(handler.isAllowed(peer, "/pay/x", config));
        assertFalse(handler.isAllowed(peer, "/pay", config));
        assertFalse(handler.isAllowed(peer, "/", config));
        assertFalse(handler.isAllowed(peer, "/other", config));
    }

    private static List<Object> pathFormats(Map<String, Object> paths) {
        return List.of(paths, JsonMapper.toJson(paths));
    }

    @Test
    void rejectsRepeatedJsonKeysBeforeTheyCanOverwriteRules() {
        String paths = """
                {"/admin":["192.0.2.2"],"/admin":["192.0.2.1"]}
                """;
        var error = assertThrows(ConfigException.class, () -> load(true, paths));
        assertTrue(error.getMessage().contains("/admin"));
    }

    @Test
    void stripsSurroundingUnicodeSpacesButKeepsInternalSpaces() {
        var paths = new LinkedHashMap<String, Object>();
        paths.put("\u00a0", List.of("192.0.2.1"));
        paths.put("\u202f/admin\u00a0", List.of("192.0.2.2"));
        paths.put("/a\u00a0b\u2007", List.of("192.0.2.2"));
        for (Object input : pathFormats(paths)) {
            var config = load(true, input);
            assertEquals(List.of("/admin", "/a\u00a0b"), List.copyOf(config.getPrefixAcl().keySet()));
            assertFalse(handler.isAllowed(peer, "/admin", config));
        }
    }

    @Test
    void trimsConfiguredPrefixesAndPreservesOrder() {
        var paths = new LinkedHashMap<String, Object>();
        paths.put(" \t ", List.of("192.0.2.2"));
        paths.put(" /admin/ \t", List.of("192.0.2.1"));
        paths.put(" /admin ", List.of("192.0.2.2"));
        paths.put(" / ", List.of("192.0.2.1"));
        for (Object input : pathFormats(paths)) {
            var config = load(true, input);
            assertEquals(List.of("/admin/", "/admin", "/"), List.copyOf(config.getPrefixAcl().keySet()));
            assertTrue(handler.isAllowed(peer, "/admin/users", config));
            assertFalse(handler.isAllowed(peer, "/admin", config));
            assertTrue(handler.isAllowed(peer, "/other", config));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"admin", " admin ", "%2Fadmin", "\\admin"})
    void rejectsMissingLeadingSlash(String key) {
        for (Object input : pathFormats(Map.of(key, List.of("192.0.2.1")))) {
            var error = assertThrows(ConfigException.class, () -> load(true, input));
            assertTrue(error.getMessage().contains("admin"));
            assertTrue(error.getMessage().contains("/"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {" /admin ", " //admin ", "/admin\u00a0"})
    void rejectsDuplicatePrefixesAfterTrimming(String key) {
        var paths = Map.<String, Object>of("/admin", List.of("192.0.2.1"), key, List.of("192.0.2.2"));
        for (Object input : pathFormats(paths)) {
            var error = assertThrows(ConfigException.class, () -> load(true, input));
            assertTrue(error.getMessage().contains("/admin"));
        }
    }

    @Test
    void blankPrefixesAreIgnoredAndUnmatchedPathsUseDefaultAllow() {
        for (boolean allow : new boolean[] {true, false}) {
            var config = load(allow, Map.of("", List.of("192.0.2.2"), "  ", List.of("192.0.2.2"),
                    "/pay", List.of("192.0.2.2")));
            assertEquals(List.of("/pay"), List.copyOf(config.getPrefixAcl().keySet()));
            assertEquals(allow, handler.isAllowed(peer, "/payments/x", config));
            assertEquals(allow, handler.isAllowed(peer, "/other", config));
        }
    }
}
