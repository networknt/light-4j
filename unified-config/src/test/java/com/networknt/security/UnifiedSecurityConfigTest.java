package com.networknt.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

public class UnifiedSecurityConfigTest {
    @Test
    void apiKeyOnlyRulesRequireCanonicalPrefixes() {
        for (String prefix : List.of("/orders//items", "/orders%2Fitems", "/orders;v=1/items", "/orders\\items")) {
            List<Map<String, Object>> rules = List.of(Map.of("prefix", prefix, "apikey", true),
                    Map.of("prefix", "/orders", "jwt", true));
            var error = Assertions.assertThrows(ConfigException.class,
                    () -> UnifiedSecurityConfig.populatePathPrefixAuths(rules));
            Assertions.assertTrue(error.getMessage().contains("pathPrefixAuths[0].prefix"));
        }
    }

    @Test
    void blankHmacPrefixStopsStartupBeforeFallbackInBothFormats() {
        String name = "unified-blank-hmac-prefix";
        for (Object rules : List.of(List.of(Map.of("prefix", "  ", "hmacProfile", "github"),
                Map.of("prefix", "/", "jwt", true)), """
                [{"prefix":"","hmacProfile":"github"},{"prefix":"/","jwt":true}]
                """)) {
            Config.getInstance().putInConfigCache(name, Map.of("enabled", true, "pathPrefixAuths", rules));
            try {
                ConfigException error = Assertions.assertThrows(ConfigException.class,
                        () -> UnifiedSecurityConfig.load(name));
                Assertions.assertEquals("pathPrefixAuths[0].prefix must not be blank for an HMAC rule.", error.getMessage());
            } finally {
                Config.getInstance().clearConfigCache(name);
            }
        }
    }

    @Test
    void warnsAndIgnoresBlankPrefixesInBothFormats() {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(UnifiedSecurityConfig.class);
        var warnings = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        warnings.start();
        logger.addAppender(warnings);
        String name = "unified-blank-prefix";
        try {
            for (Object rules : List.of(List.of(Map.of("prefix", "  "), Map.of("prefix", "/", "jwt", true)),
                    """
                    [{"prefix":""},{"prefix":"/","jwt":true}]
                    """)) {
                warnings.list.clear();
                Config.getInstance().clearConfigCache(name);
                Config.getInstance().putInConfigCache(name, Map.of("enabled", true, "pathPrefixAuths", rules));
                var policies = UnifiedSecurityConfig.load(name).getPathPrefixAuths();
                Assertions.assertEquals(1, policies.size());
                Assertions.assertTrue(policies.get(0).isJwt());
                Assertions.assertTrue(warnings.list.stream().anyMatch(event ->
                        event.getLevel() == ch.qos.logback.classic.Level.WARN
                                && event.getFormattedMessage().contains("pathPrefixAuths[0].prefix")));
            }
        } finally {
            Config.getInstance().clearConfigCache(name);
            logger.detachAppender(warnings);
            warnings.stop();
        }
    }

    @Test
    void missingPrefixReportsOriginalIndexAfterBlankEntry() {
        ConfigException error = Assertions.assertThrows(ConfigException.class, () ->
                UnifiedSecurityConfig.populatePathPrefixAuths(List.of(Map.of("prefix", " "), Map.of("jwt", true))));
        Assertions.assertTrue(error.getMessage().contains("pathPrefixAuths[1].prefix"), error.getMessage());
    }

    @Test
    void rejectsMissingPrefixInYamlList() {
        assertMissingPrefix("unified-missing-prefix");
    }

    @Test
    void rejectsMissingPrefixInJsonString() {
        Config.getInstance().putInConfigCache("unified-missing-prefix-json", Map.of("enabled", true, "pathPrefixAuths", """
                [{"pathPrefix":"/admin","jwt":true},{"prefix":"/","basic":true}]
                """));
        assertMissingPrefix("unified-missing-prefix-json");
    }

    private void assertMissingPrefix(String name) {
        try {
            ConfigException error = Assertions.assertThrows(ConfigException.class,
                    () -> UnifiedSecurityConfig.load(name));
            Assertions.assertTrue(error.getMessage().contains("pathPrefixAuths[0].prefix"), error.getMessage());
            Assertions.assertTrue(error.getMessage().contains("'prefix' instead of 'pathPrefix'"), error.getMessage());
        } finally {
            Config.getInstance().clearConfigCache(name);
        }
    }

    @Test
    void simpleJwtServiceListIsIndependentOfJwtServiceList() {
        var policies = UnifiedSecurityConfig.populatePathPrefixAuths(List.of(
                Map.of("prefix", "/simple", "sjwkServiceIds", List.of("simple")),
                Map.of("prefix", "/both", "jwkServiceIds", "", "sjwkServiceIds", "  ")));
        Assertions.assertEquals(List.of("simple"), policies.get(0).getSjwkServiceIds());
        Assertions.assertTrue(policies.get(1).getJwkServiceIds().isEmpty());
        Assertions.assertTrue(policies.get(1).getSjwkServiceIds().isEmpty());
    }

    @Test
    void emptyAnonymousEntriesDoNotOpenProtectedPaths() {
        String name = "unified-security-empty-prefix";
        for (String setting : List.of("", ",/health")) {
            try {
                Config.getInstance().putInConfigCache(name, Map.of(
                        UnifiedSecurityConfig.ENABLED, true,
                        UnifiedSecurityConfig.ANONYMOUS_PREFIXES, setting));
                UnifiedSecurityConfig config = UnifiedSecurityConfig.load(name);
                Assertions.assertFalse(config.isAnonymousPath("/admin"));
                Assertions.assertEquals(!setting.isEmpty(), config.isAnonymousPath("/health"));
            } finally {
                Config.getInstance().clearConfigCache(name);
            }
        }
    }

    @Test
    public void testLoadConfig() {
        UnifiedSecurityConfig config = UnifiedSecurityConfig.load();
        Assertions.assertTrue(config.isEnabled());
        // check anonymousPrefixes have /v1/pets
        List<String> anonymousPrefixes = config.getAnonymousPrefixes();
        Assertions.assertTrue(anonymousPrefixes.contains("/v1/dogs"));
        Assertions.assertTrue(anonymousPrefixes.contains("/v1/cats"));
        Assertions.assertEquals(3, config.getAnonymousPrefixes().size());
        // check the pathPrefixAuths
        Assertions.assertEquals(4, config.getPathPrefixAuths().size());
        UnifiedPathPrefixAuth auth1 = config.getPathPrefixAuths().get(0);
        Assertions.assertTrue(auth1.isBasic());
        Assertions.assertTrue(auth1.isJwt());
        Assertions.assertTrue(auth1.isApikey());
        Assertions.assertEquals(2, auth1.getJwkServiceIds().size());
        Assertions.assertEquals("com.networknt.market-1.0.0", auth1.getJwkServiceIds().get(1));
        UnifiedPathPrefixAuth auth2 = config.getPathPrefixAuths().get(1);
        Assertions.assertTrue(auth2.isBasic());
        Assertions.assertTrue(auth2.isJwt());
        Assertions.assertFalse(auth2.isApikey());
        Assertions.assertEquals(2, auth2.getJwkServiceIds().size());
        Assertions.assertEquals("com.networknt.market-1.0.0", auth2.getJwkServiceIds().get(1));
    }

    @Test
    public void testLoadStringConfig() {
        UnifiedSecurityConfig config = UnifiedSecurityConfig.load("unified-security-json");
        Assertions.assertTrue(config.isEnabled());
        // check anonymousPrefixes have /v1/pets
        List<String> anonymousPrefixes = config.getAnonymousPrefixes();
        Assertions.assertTrue(anonymousPrefixes.contains("/v1/pets"));
        Assertions.assertTrue(anonymousPrefixes.contains("/v1/cats"));
        Assertions.assertEquals(2, config.getAnonymousPrefixes().size());
        // check the pathPrefixAuths
        Assertions.assertEquals(2, config.getPathPrefixAuths().size());
        UnifiedPathPrefixAuth auth1 = config.getPathPrefixAuths().get(0);
        Assertions.assertTrue(auth1.isBasic());
        Assertions.assertTrue(auth1.isJwt());
        Assertions.assertTrue(auth1.isApikey());
        Assertions.assertEquals(2, auth1.getJwkServiceIds().size());
        Assertions.assertEquals("com.networknt.market-1.0.0", auth1.getJwkServiceIds().get(1));
        UnifiedPathPrefixAuth auth2 = config.getPathPrefixAuths().get(1);
        Assertions.assertTrue(auth2.isBasic());
        Assertions.assertTrue(auth2.isJwt());
        Assertions.assertFalse(auth2.isApikey());
        Assertions.assertEquals(2, auth2.getJwkServiceIds().size());
        Assertions.assertEquals("com.networknt.market-1.0.0", auth2.getJwkServiceIds().get(1));
    }

    @Test
    public void testLoadNoListConfig() {
        UnifiedSecurityConfig config = UnifiedSecurityConfig.load("unified-security-nolist");
        Assertions.assertTrue(config.isEnabled());
        // check anonymousPrefixes have /v1/pets
        List<String> anonymousPrefixes = config.getAnonymousPrefixes();
        Assertions.assertNull(anonymousPrefixes);
        // check the pathPrefixAuths
        Assertions.assertNull(config.getPathPrefixAuths());
    }

    @Test
    public void testPathPrefixAuth() {
        String s = "[{\"prefix\":\"/adm/modules\",\"basic\":true},{\"prefix\":\"/adm/server\",\"basic\":true},{\"prefix\":\"/adm/logger\",\"basic\":true},{\"prefix\":\"/adm/health\",\"basic\":true},{\"prefix\":\"/gateway/NavigationTP\",\"hmacProfile\":\"github\",\"jwt\":true,\"jwkServiceIds\":\"Navigation, NavigationJWT\"}]";
        if(s.startsWith("[")) {
            // json format
            try {
                List<Map<String, Object>> values = Config.getInstance().getMapper().readValue(s, new TypeReference<>() {});
                Assertions.assertEquals(5, values.size());
                List<UnifiedPathPrefixAuth> pathPrefixAuths = UnifiedSecurityConfig.populatePathPrefixAuths(values);
                Assertions.assertEquals(5, pathPrefixAuths.size());
                Assertions.assertEquals("github", pathPrefixAuths.get(4).getHmacProfile());
            } catch (Exception e) {
                e.printStackTrace();
                throw new ConfigException("could not parse the pathPrefixAuths json with a list of string and object.");
            }
        } else {
            throw new ConfigException("pathPrefixAuths must be a list of string object map.");
        }
    }

    @Test
    public void rejectsUnsafeHmacStructureWithoutLoadingHmacComponents() {
        String anonymousName = "unified-security-hmac-anonymous-standalone";
        String shadowedName = "unified-security-hmac-shadowed-standalone";
        String broaderHmacName = "unified-security-hmac-broader-than-earlier";
        String nonStringProfileName = "unified-security-hmac-non-string-profile";
        try {
            Config.getInstance().putInConfigCache(anonymousName, Map.of(
                    UnifiedSecurityConfig.ENABLED, true,
                    UnifiedSecurityConfig.ANONYMOUS_PREFIXES, List.of("/webhook"),
                    UnifiedSecurityConfig.PATH_PREFIX_AUTHS, List.of(Map.of(
                            UnifiedSecurityConfig.PREFIX, "/webhook/github",
                            UnifiedSecurityConfig.HMAC_PROFILE, "github"))));
            Assertions.assertThrows(ConfigException.class, () -> UnifiedSecurityConfig.load(anonymousName));

            Config.getInstance().putInConfigCache(shadowedName, Map.of(
                    UnifiedSecurityConfig.ENABLED, true,
                    UnifiedSecurityConfig.ANONYMOUS_PREFIXES, List.of(),
                    UnifiedSecurityConfig.PATH_PREFIX_AUTHS, List.of(
                            Map.of(UnifiedSecurityConfig.PREFIX, "/webhook",
                                    UnifiedSecurityConfig.JWT, true),
                            Map.of(UnifiedSecurityConfig.PREFIX, "/webhook/github",
                                    UnifiedSecurityConfig.HMAC_PROFILE, "github"))));
            Assertions.assertThrows(ConfigException.class, () -> UnifiedSecurityConfig.load(shadowedName));

            Config.getInstance().putInConfigCache(broaderHmacName, Map.of(
                    UnifiedSecurityConfig.ENABLED, true,
                    UnifiedSecurityConfig.ANONYMOUS_PREFIXES, List.of(),
                    UnifiedSecurityConfig.PATH_PREFIX_AUTHS, List.of(
                            Map.of(UnifiedSecurityConfig.PREFIX, "/webhook/github/v2",
                                    UnifiedSecurityConfig.APIKEY, true),
                            Map.of(UnifiedSecurityConfig.PREFIX, "/webhook/github",
                                    UnifiedSecurityConfig.HMAC_PROFILE, "github"))));
            Assertions.assertThrows(ConfigException.class, () -> UnifiedSecurityConfig.load(broaderHmacName));

            Config.getInstance().putInConfigCache(nonStringProfileName, Map.of(
                    UnifiedSecurityConfig.ENABLED, true,
                    UnifiedSecurityConfig.ANONYMOUS_PREFIXES, List.of(),
                    UnifiedSecurityConfig.PATH_PREFIX_AUTHS, List.of(Map.of(
                            UnifiedSecurityConfig.PREFIX, "/webhook",
                            UnifiedSecurityConfig.HMAC_PROFILE, 123))));
            ConfigException exception = Assertions.assertThrows(ConfigException.class,
                    () -> UnifiedSecurityConfig.load(nonStringProfileName));
            Assertions.assertEquals("pathPrefixAuths[0].hmacProfile must be a string value.", exception.getMessage());
        } finally {
            Config.getInstance().clearConfigCache(anonymousName);
            Config.getInstance().clearConfigCache(shadowedName);
            Config.getInstance().clearConfigCache(broaderHmacName);
            Config.getInstance().clearConfigCache(nonStringProfileName);
        }
    }
}
