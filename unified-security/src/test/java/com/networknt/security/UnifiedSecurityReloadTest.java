package com.networknt.security;

import com.networknt.config.Config;
import com.networknt.handler.Handler;
import com.networknt.status.Status;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.Headers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@Isolated
class UnifiedSecurityReloadTest {
    private final Config cache = Config.getInstance();
    private final Map<String, Object> original = SecurityConfig.load().getMappedConfig();
    private final Map<String, HttpHandler> handlers = Handler.getHandlers();
    private final Map<String, HttpHandler> saved = new HashMap<>(handlers);
    private final SecurityConfig oldJwtConfig = AbstractJwtVerifyHandler.config;
    private final SecurityConfig oldSwtConfig = AbstractSwtVerifyHandler.config;
    private final JwtVerifier oldJwt = AbstractJwtVerifyHandler.jwtVerifier;
    private final SwtVerifier oldSwt = AbstractSwtVerifyHandler.swtVerifier;
    private final SecurityConfig oldJwtSettings = JwtVerifier.config;
    private final SecurityConfig oldSwtSettings = SwtVerifier.config;
    private UnifiedSecurityHandler unified;
    private String observed;

    @BeforeEach
    void configure() {
        cache.clearConfigCache(UnifiedSecurityConfig.CONFIG_NAME);
        cache.putInConfigCache(UnifiedSecurityConfig.CONFIG_NAME, Map.of("enabled", true,
                "pathPrefixAuths", List.of(Map.of("prefix", "/jwt", "jwt", true),
                        Map.of("prefix", "/sjwt", "sjwt", true), Map.of("prefix", "/swt", "swt", true))));
        SecurityConfig initial = reload(false, false);
        AbstractJwtVerifyHandler.config = initial;
        AbstractJwtVerifyHandler.jwtVerifier = new JwtVerifier(initial);
        AbstractSwtVerifyHandler.config = initial;
        AbstractSwtVerifyHandler.swtVerifier = new SwtVerifier(initial);
        unified = new UnifiedSecurityHandler();
    }

    private SecurityConfig reload(boolean enabled, boolean changed) {
        Map<String, Object> settings = new HashMap<>(original);
        settings.put("enableVerifyJwt", enabled);
        settings.put("enableVerifySwt", enabled);
        settings.put("bootstrapFromKeyService", false);
        settings.put("enableJwtCache", changed);
        settings.put("swtClientIdHeader", changed ? "X-New-Client" : "X-Client");
        cache.clearConfigCache(SecurityConfig.CONFIG_NAME);
        cache.putInConfigCache(SecurityConfig.CONFIG_NAME, settings);
        return SecurityConfig.load();
    }

    @AfterEach
    void restore() {
        handlers.clear();
        handlers.putAll(saved);
        AbstractJwtVerifyHandler.config = oldJwtConfig;
        AbstractJwtVerifyHandler.jwtVerifier = oldJwt;
        AbstractSwtVerifyHandler.config = oldSwtConfig;
        AbstractSwtVerifyHandler.swtVerifier = oldSwt;
        JwtVerifier.config = oldJwtSettings;
        SwtVerifier.config = oldSwtSettings;
        cache.clearConfigCache(SecurityConfig.CONFIG_NAME);
        cache.putInConfigCache(SecurityConfig.CONFIG_NAME, original);
        cache.clearConfigCache(UnifiedSecurityConfig.CONFIG_NAME);
    }

    private Status verify(String alias) throws Exception {
        var exchange = new HttpServerExchange(null);
        exchange.setRequestPath("/" + alias);
        exchange.getRequestHeaders().put(Headers.AUTHORIZATION,
                alias.equals("swt") ? "Bearer opaque-fixture" : "Bearer eyJ.fixture.token");
        observed = null;
        return unified.verifyUnifiedSecurity(exchange);
    }

    @ParameterizedTest
    @ValueSource(strings = {"jwt", "sjwt", "swt"})
    void reloadsBeforeCheckingEnabledAndInvokingVerifier(String alias) throws Exception {
        boolean swt = alias.equals("swt");
        if (swt) {
            handlers.put(alias, new AbstractSwtVerifyHandler() {
                @Override
                public List<String> getSpecScopes(HttpServerExchange exchange, Map<String, Object> audit) {
                    return List.of();
                }
                @Override
                public Status handleSwt(HttpServerExchange exchange, String path, List<String> ids) {
                    observed = config.getSwtClientIdHeader();
                    return null;
                }
            });
        } else {
            handlers.put(alias, new AbstractJwtVerifyHandler() {
                @Override
                public boolean isSkipAuth(HttpServerExchange exchange) { return false; }
                // REST and hybrid handlers read the inherited field directly.
                @Override
                public boolean isEnabled() { return config.isEnableVerifyJwt(); }
                @Override
                public Status handleJwt(HttpServerExchange exchange, String prefix, String path, List<String> ids) {
                    observed = jwtVerifier.enableJwtCache.toString();
                    return null;
                }
            });
        }

        assertEquals("ERR10065", verify(alias).getCode());
        reload(true, false);
        assertNull(verify(alias));
        assertEquals(swt ? "X-Client" : "false", observed);
        Object first = swt ? AbstractSwtVerifyHandler.swtVerifier : AbstractJwtVerifyHandler.jwtVerifier;
        assertNull(verify(alias));
        assertSame(first, swt ? AbstractSwtVerifyHandler.swtVerifier : AbstractJwtVerifyHandler.jwtVerifier);

        reload(true, true);
        assertNull(verify(alias));
        assertEquals(swt ? "X-New-Client" : "true", observed);
        assertNotSame(first, swt ? AbstractSwtVerifyHandler.swtVerifier : AbstractJwtVerifyHandler.jwtVerifier);

        reload(false, true);
        assertEquals("ERR10065", verify(alias).getCode());
        assertNull(observed);
    }

    @Test
    void directEntryPointsAlsoRefreshWithoutStandaloneHandleRequest() throws Exception {
        var jwt = new AbstractJwtVerifyHandler() {
            @Override
            public boolean isSkipAuth(HttpServerExchange exchange) { return false; }
        };
        var swt = new AbstractSwtVerifyHandler() {
            @Override
            public List<String> getSpecScopes(HttpServerExchange exchange, Map<String, Object> audit) {
                return List.of();
            }
        };
        reload(true, false);
        assertTrue(jwt.isEnabled());
        assertTrue(swt.isEnabled());

        SecurityConfig changed = reload(true, true);
        // Stop at the missing-token check without contacting a key or introspection service.
        var exchange = new HttpServerExchange(null);
        assertEquals("ERR10002", jwt.handleJwt(exchange, "/jwt", "/jwt", null).getCode());
        assertEquals("ERR10002", swt.handleSwt(exchange, "/swt", null).getCode());
        assertSame(changed, AbstractJwtVerifyHandler.config);
        assertSame(changed, AbstractSwtVerifyHandler.config);
        assertTrue(jwt.getJwtVerifier().enableJwtCache);
        assertSame(changed, SwtVerifier.config);
    }
}
