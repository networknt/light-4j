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

package com.networknt.basicauth;

import com.networknt.config.Config;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.util.SetSystemProperty;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

@SetSystemProperty(key = "light_4j_config_password", value = "light")
public class BasicAuthConfigTest {
    static final Logger logger = LoggerFactory.getLogger(BasicAuthConfigTest.class);
    BasicAuthConfig config;
    @BeforeEach
    void setup() {
        config = BasicAuthConfig.load();
    }

    @Test
    public void testDecryption() {
        logger.debug("password for user2 = " + config.getUsers().get("user2").getPassword());
        Assertions.assertEquals("password", config.getUsers().get("user2").getPassword());
    }

    @Test
    public void testPaths() {
        Map<String, UserAuth> users = config.getUsers();
        UserAuth user = users.get("user1");
        Assertions.assertEquals("user1", user.getUsername());
        Assertions.assertEquals("user1pass", user.getPassword());
        Assertions.assertEquals(1, user.getPaths().size());
        Assertions.assertEquals("/v1/address", user.getPaths().get(0));
    }

    @Test
    void packagedSettingsPreserveEveryBinding() throws Exception {
        // Resolve the production resource directly, even if test resources shadow it.
        var root = java.nio.file.Path.of(BasicAuthConfig.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var expected = java.util.Map.of(
                "enabled", "${basic.enabled:false}",
                "enableAD", "${basic.enableAD:true}",
                "allowAnonymous", "${basic.allowAnonymous:false}",
                "allowBearerToken", "${basic.allowBearerToken:false}",
                "users", "${basic.users:}");
        for (String file : java.util.List.of("basic-auth.yaml", "basic-auth.yml")) {
            try (var input = java.nio.file.Files.newInputStream(root.resolve("config").resolve(file))) {
                java.util.Map<String, Object> yaml = com.networknt.config.yml.YamlUtils.loadMap(com.networknt.config.Config.getInstance().getYaml(), input);
                Assertions.assertEquals(expected, yaml, file);
            }
        }
    }
}
