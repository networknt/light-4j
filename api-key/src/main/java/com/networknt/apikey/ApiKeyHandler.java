package com.networknt.apikey;

import com.networknt.handler.Handler;
import com.networknt.handler.MiddlewareHandler;
import com.networknt.handler.RequestPathValidator;
import com.networknt.utility.HashUtil;
import com.networknt.utility.PathPolicy;
import io.undertow.Handlers;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.AttachmentKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * For some legacy applications to migrate from the monolithic gateway to light-gateway without changing
 * any code, we need to support the API Key authentication on the light-gateway(LG) or light-client-proxy(LCP)
 * to authenticate the consumer and then change the authentication from API Key to OAuth 2.0 for downstream
 * API access.
 *
 * Only certain paths will have API Key set up and the header name for each application might be different. To
 * support all use cases, we add a list of maps to the configuration apikey.yml to pathPrefixAuths property.
 *
 * Each config item will have pathPrefix, headerName and apiKey. The handler will try to match the path prefix
 * first and then get the input API Key from the header. After compare with the configured API Key, the handler
 * will return either ERR10057 API_KEY_MISMATCH or pass the control to the next handler in the chain.
 *
 * @author Steve Hu
 */
public class ApiKeyHandler implements MiddlewareHandler {
    static final Logger logger = LoggerFactory.getLogger(ApiKeyHandler.class);
    static final String API_KEY_MISMATCH = "ERR10075";

    private static final AttachmentKey<Boolean> REQUIRED = AttachmentKey.create(Boolean.class);
    private volatile HttpHandler next;
    private volatile String configName = ApiKeyConfig.CONFIG_NAME;

    public ApiKeyHandler() {
        // Force to load the config and register it during the server startup, and force to load the test resource.
        ApiKeyConfig.load(configName);
        if(logger.isTraceEnabled()) logger.trace("ApiKeyHandler is loaded.");
    }

    /**
     * This is a constructor for test cases only. Please don't use it.
     * @param configName String
     */
    @Deprecated
    public ApiKeyHandler(String configName) {
        this.configName = configName;
        // Force to load the config and register it during the server startup, and force to load the test resource.
        ApiKeyConfig.load(configName);
        if(logger.isInfoEnabled()) logger.info("ApiKeyHandler is loaded.");
    }

    @Override
    public HttpHandler getNext() {
        return next;
    }

    @Override
    public MiddlewareHandler setNext(HttpHandler next) {
        Handlers.handlerNotNull(next);
        this.next = next;
        return this;
    }

    @Override
    public boolean isEnabled() {
        return ApiKeyConfig.load(configName).isEnabled();
    }

    @Override
    public void handleRequest(HttpServerExchange exchange) throws Exception {
        if (RequestPathValidator.hasDotSegment(exchange)) {
            setExchangeStatus(exchange, RequestPathValidator.AMBIGUOUS_REQUEST_PATH);
            exchange.endExchange();
            return;
        }
        if(logger.isDebugEnabled()) logger.debug("ApiKeyHandler.handleRequest starts.");
        String requestPath = exchange.getRequestPath();
        if(handleApiKey(exchange, requestPath)) {
            if(logger.isDebugEnabled()) logger.debug("ApiKeyHandler.handleRequest ends.");
            // only goes to the next handler the APIKEY verification is passed successfully.
            Handler.next(exchange, next);
        }
    }

    /** Require a configured match for this call while preserving custom handleApiKey overrides. */
    public boolean handleRequiredApiKey(HttpServerExchange exchange, String requestPath) {
        Boolean previous = exchange.putAttachment(REQUIRED, Boolean.TRUE);
        try {
            return handleApiKey(exchange, requestPath);
        } finally {
            if (previous == null) exchange.removeAttachment(REQUIRED);
            else exchange.putAttachment(REQUIRED, previous);
        }
    }

    public boolean handleApiKey(HttpServerExchange exchange, String requestPath) {
        ApiKeyConfig config = ApiKeyConfig.load(configName);
        var rules = config.getPathPrefixAuths();
        if (rules == null) return allowUnconfiguredPath(exchange, requestPath);

        String policyPath = PathPolicy.normalizePath(requestPath);
        boolean protectedPath = false;
        for (ApiKey rule : rules) {
            String prefix = rule.normalizedPathPrefix();
            // Preserve legacy sibling coverage for denial only.
            if (policyPath.startsWith(prefix)) protectedPath = true;
            if (PathPolicy.matchesPathPrefix(policyPath, prefix)
                    && matchesKey(exchange, rule, config.isHashEnabled())) {
                return true;
            }
        }
        if (!protectedPath) return allowUnconfiguredPath(exchange, requestPath);
        logger.error("Could not find matched APIKEY for request path {}", requestPath);
        setExchangeStatus(exchange, API_KEY_MISMATCH, requestPath);
        exchange.endExchange();
        return false;
    }

    private static boolean matchesKey(HttpServerExchange exchange, ApiKey rule, boolean hashed) {
        String supplied = exchange.getRequestHeaders().getFirst(rule.getHeaderName());
        String expected = rule.getApiKey();
        if (supplied == null || expected == null) return false;
        if (!hashed) {
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8));
        }
        try {
            return HashUtil.validatePassword(supplied.toCharArray(), expected);
        } catch (Exception e) {
            logger.error("API key verification failed ({})", e.getClass().getSimpleName());
            return false;
        }
    }

    private boolean allowUnconfiguredPath(HttpServerExchange exchange, String requestPath) {
        if (!Boolean.TRUE.equals(exchange.getAttachment(REQUIRED))) return true;
        logger.error("Unified security requires an API key but no apikey.yml entry covers path {}", requestPath);
        return false;
    }
}
