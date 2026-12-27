/*
 * Copyright (c) 2019 Network New Technologies Inc.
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
package com.networknt.access;

import com.networknt.config.Config;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * The test case for {@link AccessControlConfig}.
 */
public class AccessControlConfigTest {

    @Test
    public void shouldLoadConfig() {
        AccessControlConfig config = (AccessControlConfig) Config.getInstance().getJsonObjectConfig(AccessControlConfig.CONFIG_NAME, AccessControlConfig.class);
        Assertions.assertNotNull(config);
    }

    @Test
    void packagedSettingsPreserveEveryBinding() throws Exception {
        // Resolve the production resource directly, even if test resources shadow it.
        var root = java.nio.file.Path.of(AccessControlConfig.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var expected = java.util.Map.of(
                "enabled", "${access-control.enabled:true}",
                "accessRuleLogic", "${access-control.accessRuleLogic:all}",
                "defaultDeny", "${access-control.defaultDeny:true}",
                "skipPathPrefixes", "${access-control.skipPathPrefixes:}");
        for (String file : java.util.List.of("access-control.yaml")) {
            try (var input = java.nio.file.Files.newInputStream(root.resolve("config").resolve(file))) {
                java.util.Map<String, Object> yaml = com.networknt.config.yml.YamlUtils.loadMap(com.networknt.config.Config.getInstance().getYaml(), input);
                Assertions.assertEquals(expected, yaml, file);
            }
        }
    }

    @Test
    void omittedFlagsDefaultToTrueAndExplicitFalseIsRespected() {
        Config.getInstance().putInConfigCache("access-defaults", java.util.Map.of());
        var defaults = AccessControlConfig.load("access-defaults");
        Assertions.assertTrue(defaults.isEnabled());
        Assertions.assertTrue(defaults.isDefaultDeny());
        Assertions.assertEquals("all", defaults.getAccessRuleLogic());
        Config.getInstance().putInConfigCache("access-explicit", java.util.Map.of("enabled", false, "defaultDeny", false));
        var explicit = AccessControlConfig.load("access-explicit");
        Assertions.assertFalse(explicit.isEnabled());
        Assertions.assertFalse(explicit.isDefaultDeny());
    }
}
