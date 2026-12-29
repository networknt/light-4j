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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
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
        Config.getInstance().putInConfigCache(CONFIG, Map.of("defaultAllow", defaultAllow, "paths", paths));
        return WhitelistConfig.load(CONFIG);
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
