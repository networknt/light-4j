package com.networknt.token.exchange;

import com.networknt.config.Config;
import com.networknt.token.exchange.extract.AuthType;
import com.networknt.token.exchange.handler.TokenExchangeHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.Headers;
import io.undertow.util.HttpString;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@Isolated
class TokenExchangeConfigTest {
    private static final String CONFIG_NAME = "token-exchange-auth-test";
    private final Locale original = Locale.getDefault();

    @AfterEach
    void restoreDefaults() {
        Locale.setDefault(original);
        Config.getInstance().clearConfigCache(CONFIG_NAME);
    }

    private TokenExchangeConfig load(Map<String, Object> values) {
        Config.getInstance().putInConfigCache(CONFIG_NAME, values);
        return TokenExchangeConfig.load(CONFIG_NAME);
    }

    @Test
    void parsesDefaultUnderTurkishLocale() {
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        assertEquals(AuthType.BASIC, load(Map.of("defaultAuthType", "basic")).getDefaultAuthType());
    }

    @Test
    void parsesPathMappingUnderTurkishLocale() {
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        var config = load(Map.of("pathAuthMappings", Map.of("/payments", "basic")));
        assertEquals(AuthType.BASIC, config.resolveAuthTypeFromPath("/payments/x"));
    }

    @Test
    void handlerPreservesHeaderLookupUnderTurkishLocale() throws Exception {
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        var config = load(Map.of("defaultAuthType", "BASIC", "clientMappings", Map.of("client", "schema")));
        var exchange = new HttpServerExchange(null);
        exchange.setRequestPath("/payments");
        exchange.getRequestHeaders().put(Headers.AUTHORIZATION, "Basic Y2xpZW50OnNlY3JldA==");
        exchange.getRequestHeaders().put(new HttpString("X-Client-Id"), "client");

        var constructor = Class.forName(TokenExchangeHandler.class.getName() + "$ClientIdBasedRequestParser")
                .getDeclaredConstructor(HttpServerExchange.class, TokenExchangeConfig.class);
        constructor.setAccessible(true);
        var parser = (RequestContext.Parser) constructor.newInstance(exchange, config);
        assertEquals("client", parser.parseContext().getHeader("X-Client-Id"));
    }

    @Test
    void normalizesConfiguredPrefixesAndRequestPathsTogether() {
        for (String prefix : new String[]{"/files%2Fprivate", "/files%5cprivate", "/files\\private",
                "/files//private", "/files;v=1/private", "/files%3Bv=1%2Fprivate"}) {
            var config = load(Map.of("pathAuthMappings", Map.of(prefix, "basic")));
            assertEquals(Map.of("/files/private", AuthType.BASIC), config.getPathAuthMappings(), prefix);
            assertEquals(AuthType.BASIC, config.resolveAuthTypeFromPath("/files/private/x"));
            assertEquals(AuthType.BASIC, config.resolveAuthTypeFromPath("/files%3bv=1%2Fprivate;v=2/x"));
            assertNull(config.resolveAuthTypeFromPath("/files/private-other"));
        }
    }

    @Test
    void disabledConfigurationDefersPrefixValidationUntilActivation() {
        var paths = Map.of("/files", "basic", "//files", "jwt_bearer", ";v=1", "basic");
        assertFalse(load(Map.of("enabled", false, "pathAuthMappings", paths)).isEnabled());
        Map<String, Object> active = Map.of("enabled", true, "pathAuthMappings", paths);
        assertThrows(IllegalArgumentException.class, () -> load(active));
    }

    @Test
    void rejectsPrefixesThatNormalizeToEmpty() {
        Map<String, Object> values = Map.of("enabled", true, "pathAuthMappings", Map.of(";v=1", "basic"));
        assertThrows(IllegalArgumentException.class, () -> load(values));
    }

    @Test
    void rejectsDuplicateNormalizedPrefixes() {
        Map<String, Object> values = Map.of("enabled", true, "pathAuthMappings", Map.of("/files/private", "basic", "/files%2fprivate", "jwt_bearer"));
        var error = assertThrows(IllegalArgumentException.class, () -> load(values));
        assertTrue(error.getMessage().contains("/files/private"));
    }

    @Test
    void matchesWholePathSegments() {
        var paths = new LinkedHashMap<String, String>();
        paths.put("/pay", "basic");
        paths.put("/payments", "jwt_bearer");
        var config = load(Map.of("pathAuthMappings", paths));

        assertEquals(AuthType.BASIC, config.resolveAuthTypeFromPath("/pay"));
        assertEquals(AuthType.BASIC, config.resolveAuthTypeFromPath("/pay/x"));
        assertEquals(AuthType.JWT_BEARER, config.resolveAuthTypeFromPath("/payments"));
        assertEquals(AuthType.JWT_BEARER, config.resolveAuthTypeFromPath("/payments/x"));
        assertNull(config.resolveAuthTypeFromPath("/pay-later"));
    }

    @Test
    void preservesTrailingSlashAndRootMappings() {
        var paths = new LinkedHashMap<String, String>();
        paths.put("/pay/", "basic");
        paths.put("/", "jwt_bearer");
        var config = load(Map.of("pathAuthMappings", paths));

        assertEquals(AuthType.BASIC, config.resolveAuthTypeFromPath("/pay/"));
        assertEquals(AuthType.BASIC, config.resolveAuthTypeFromPath("/pay/x"));
        assertEquals(AuthType.JWT_BEARER, config.resolveAuthTypeFromPath("/pay"));
        assertEquals(AuthType.JWT_BEARER, config.resolveAuthTypeFromPath("/"));
        assertEquals(AuthType.JWT_BEARER, config.resolveAuthTypeFromPath("/other"));
    }

    @Test
    void usesDefaultWhenNoSegmentMatches() {
        var config = load(Map.of("pathAuthMappings", Map.of("/pay", "basic"),
                "defaultAuthType", "jwt_bearer"));
        assertEquals(AuthType.JWT_BEARER, config.resolveAuthTypeFromPath("/payments"));
        assertEquals(AuthType.JWT_BEARER, config.resolveAuthTypeFromPath("/other"));
        assertEquals(AuthType.JWT_BEARER, config.resolveAuthTypeFromPath(null));
    }

    @Test
    void firstConfiguredPrefixWins() {
        var paths = new LinkedHashMap<String, String>();
        paths.put("/payments/internal", "jwt_bearer");
        paths.put("/payments", "basic");
        var config = load(Map.of("pathAuthMappings", paths));
        assertEquals(AuthType.JWT_BEARER, config.resolveAuthTypeFromPath("/payments/internal/x"));

        paths.clear();
        paths.put("/payments", "basic");
        paths.put("/payments/internal", "jwt_bearer");
        config = load(Map.of("pathAuthMappings", paths));
        assertEquals(AuthType.BASIC, config.resolveAuthTypeFromPath("/payments/internal/x"));
    }

    @Test
    void acceptsEmptyDefault() {
        assertNull(load(Map.of("defaultAuthType", "")).getDefaultAuthType());
    }

    @Test
    void skipsBlankPrefixesWhenLoadingMappings() {
        var config = load(Map.of("pathAuthMappings", Map.of("", "basic", "  ", "basic", "/", "jwt_bearer")));
        assertEquals(Map.of("/", AuthType.JWT_BEARER), config.getPathAuthMappings());
    }

    @Test
    void skipsBlankPathMapping() {
        var config = load(Map.of("pathAuthMappings", Map.of("/payments", "  ")));
        assertTrue(config.getPathAuthMappings().isEmpty());
    }

    @Test
    void trimsAuthType() {
        assertEquals(AuthType.BASIC, load(Map.of("defaultAuthType", " basic ")).getDefaultAuthType());
    }

    @Test
    void rejectsUnknownAuthType() {
        Map<String, Object> values = Map.of("defaultAuthType", "unknown");
        assertThrows(IllegalArgumentException.class, () -> load(values));
    }
}
