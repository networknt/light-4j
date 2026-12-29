package com.networknt.token.exchange;


import com.networknt.token.exchange.schema.SharedVariableSchema;
import com.networknt.token.exchange.schema.TokenSchema;
import com.networknt.token.exchange.schema.UpdateSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;

/**
 * Core service for token transformation operations.
 * This service can be used independently of the rule engine plugin.
 *
 * <p>Use cases:</p>
 * <ul>
 *   <li>Direct schema resolution by name (for rule engine plugin)</li>
 *   <li>Schema resolution based on client ID from Authorization header (for handlers)</li>
 *   <li>Path-based authentication type resolution using pathAuthMappings configuration</li>
 * </ul>
 */
public class TokenExchangeService {

    private static final Logger LOG = LoggerFactory.getLogger(TokenExchangeService.class);

    public static final String REQUEST_HEADERS = "requestHeaders";
    public static final String UPDATE = "update";

    private final TokenExchangeConfig config;
    private final JwtBuilder jwtBuilder;
    private final TokenHttpClientFactory httpClientFactory;

    /**
     * Creates a new TokenTransformationService with the default configuration.
     */
    public TokenExchangeService() {
        this(TokenExchangeConfig.load());
    }

    /**
     * Creates a new TokenTransformationService with the provided configuration.
     *
     * @param config the token transformer configuration
     */
    public TokenExchangeService(final TokenExchangeConfig config) {
        this.config = config;
        final var keyStoreManager = new TokenKeyStoreManager();
        this.jwtBuilder = new JwtBuilder(keyStoreManager);
        this.httpClientFactory = new TokenHttpClientFactory(
                keyStoreManager,
                config.getProxyHost(),
                config.getProxyPort()
        );
    }

    public void transform(final RequestContext.Parser incomingContext) throws InterruptedException {
        var parsedContext = incomingContext.parseContext();
        if (parsedContext == null) {
            LOG.debug("Parser returned null context - skipping token transformation");
            return;
        }

        final var tokenSchema = this.config.getTokenSchemas().get(parsedContext.schemaKey());
        if (tokenSchema == null) {
            throw new IllegalArgumentException("Token schema '" + parsedContext.schemaKey() + "' does not exist");
        }
        final var request = tokenSchema.getTokenRequest();
        final SharedVariableSchema sharedVariables;
        if (VariableResolver.usesRequestContext(request.getHeaders())
                || VariableResolver.usesRequestContext(request.getBody())) {
            // Only the configured defaults are shared. Provider results belong to this caller.
            sharedVariables = copyVariables(tokenSchema.getSharedVariables());
            refreshToken(tokenSchema, sharedVariables, parsedContext);
        } else {
            sharedVariables = cachedVariables(tokenSchema, parsedContext);
        }

        var update = tokenSchema.getTokenUpdate();
        var resultMap = this.createResultMap(update, sharedVariables, parsedContext);
        incomingContext.updateRequest(resultMap);
        LOG.debug("Token exchange successful.");
    }

    private static SharedVariableSchema copyVariables(SharedVariableSchema variables) {
        var copy = new SharedVariableSchema();
        copy.getVariables().putAll(variables.getVariables());
        return copy;
    }

    private SharedVariableSchema cachedVariables(TokenSchema schema, RequestContext context)
            throws InterruptedException {
        var current = schema.getSharedVariables();
        if (!isTokenExpired(current)) {
            return current;
        }
        var lock = schema.getTokenRefreshLock();
        lock.lockInterruptibly();
        try {
            current = schema.getSharedVariables();
            if (!isTokenExpired(current)) {
                return current;
            }
            var refreshed = copyVariables(current);
            refreshToken(schema, refreshed, context);
            if (schema.getTokenUpdate().isUpdateExpirationFromTtl()) {
                refreshed.updateExpiration();
            }
            schema.publishSharedVariables(refreshed);
            return refreshed;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Updates the result map with resolved token data.
     */
    private Map<String, Object> createResultMap(
            final UpdateSchema update,
            final SharedVariableSchema sharedVariables,
            final RequestContext requestContext
    ) {
        var resultMap = new HashMap<String, Object>();
        // Update body if configured
        if (update.getBody() != null && !update.getBody().isEmpty()) {
            resultMap.put("requestBody", new HashMap<>(update.getResolvedBody(sharedVariables, requestContext)));
        }

        // Update headers if configured
        if (update.getHeaders() != null && !update.getHeaders().isEmpty()) {
            @SuppressWarnings("unchecked")
            var requestHeaders = (Map<String, Object>) resultMap.get(REQUEST_HEADERS);
            if (requestHeaders == null) {
                requestHeaders = new HashMap<>();
                resultMap.put(REQUEST_HEADERS, requestHeaders);
            }

            @SuppressWarnings("unchecked")
            var updateMap = (Map<String, String>) requestHeaders.get(UPDATE);
            if (updateMap == null) {
                updateMap = new HashMap<>();
                requestHeaders.put(UPDATE, updateMap);
            }
            updateMap.putAll(update.getResolvedHeaders(sharedVariables, requestContext));
        }
        return resultMap;
    }

    public static final class ProviderStatusException extends IllegalStateException {
        private final int statusCode;

        private ProviderStatusException(int statusCode) {
            super("Token provider returned HTTP " + statusCode);
            this.statusCode = statusCode;
        }

        public int statusCode() {
            return statusCode;
        }
    }

    private void refreshToken(
            final TokenSchema schema,
            final SharedVariableSchema sharedVariables,
            final RequestContext requestContext
    ) throws InterruptedException {
        final var requestSchema = schema.getTokenRequest();

        // Build JWT if required
        if (requestSchema.getJwtSchema() != null) {
            final var jwt = this.jwtBuilder.build(requestSchema.getJwtSchema());
            sharedVariables.set(SharedVariableSchema.CONSTRUCTED_JWT, jwt);
            LOG.trace("Constructed JWT for token request");
        }

        // Prepare and send request
        final var resolvedHeaders = requestSchema.getResolvedHeaders(sharedVariables, requestContext);
        final var resolvedBody = requestSchema.getResolvedBody(sharedVariables, requestContext);

        final var request = this.httpClientFactory.buildRequest(requestSchema, resolvedHeaders, resolvedBody);
        final var response = this.httpClientFactory.exchange(requestSchema, request);

        if (response.statusCode() < 200 || response.statusCode() > 299) {
            throw new ProviderStatusException(response.statusCode());
        }

        // Write response data to shared variables
        schema.getTokenSource().writeResponseToSharedVariables(sharedVariables, response);
    }

    /**
     * Checks if the cached token is expired (including grace period).
     */
    private boolean isTokenExpired(final SharedVariableSchema sharedVariables) {
        final var waitLength = sharedVariables.getTokenTtlUnit().unitToMillis(sharedVariables.getWaitLength());
        return System.currentTimeMillis() >= (sharedVariables.getExpiration() - waitLength);
    }
}
