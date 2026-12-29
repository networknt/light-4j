/*
 * Copyright (c) 2026 Network New Technologies Inc.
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

package com.networknt.token.exchange.handler;

import com.networknt.status.Status;
import com.networknt.token.exchange.RequestContext;
import com.networknt.token.exchange.TokenExchangeConfig;
import com.networknt.token.exchange.TokenExchangeService;
import com.networknt.token.exchange.extract.AuthType;
import com.networknt.token.exchange.extract.ClientIdentity;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.Headers;
import com.networknt.handler.Handler;
import com.networknt.handler.MiddlewareHandler;
import com.networknt.handler.RequestPathValidator;
import io.undertow.Handlers;
import io.undertow.server.HttpHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Token Exchange Handler that exchanges an incoming JWT token for a new token
 * from an OAuth 2.0 provider using the Token Exchange grant type (RFC 8693).
 * <p>
 * This handler uses the {@link TokenExchangeService} to perform token
 * transformation based on the configured token schemas and client mappings.
 * <p>
 * Configuration is loaded from token-exchange.yml which supports:
 * <ul>
 *   <li>Multiple token schemas for different clients/scenarios</li>
 *   <li>Client ID to schema mappings for automatic schema selection</li>
 *   <li>Path-based authentication type resolution</li>
 *   <li>Token caching with configurable expiration</li>
 * </ul>
 *
 * @author Steve Hu
 */
public class TokenExchangeHandler implements MiddlewareHandler {
    private static final Logger logger = LoggerFactory.getLogger(TokenExchangeHandler.class);
    private static final String STATUS_TOKEN_EXCHANGE_FAILED = "ERR11648";

    private volatile HttpHandler next;
    private volatile Snapshot snapshot;

    private record Snapshot(TokenExchangeConfig config, TokenExchangeService service) {
        Snapshot(TokenExchangeConfig config) {
            this(config, new TokenExchangeService(config));
        }
    }

    public TokenExchangeHandler() {
        snapshot = new Snapshot(TokenExchangeConfig.load());
        logger.info("TokenExchangeHandler is loaded.");
    }

    private Snapshot currentSnapshot() {
        Snapshot current = snapshot;
        if (current.config() == TokenExchangeConfig.load()) {
            return current;
        }
        synchronized (this) {
            // Recheck after acquiring the lock so an older request cannot restore a stale service.
            TokenExchangeConfig config = TokenExchangeConfig.load();
            if (snapshot.config() != config) {
                snapshot = new Snapshot(config);
            }
            return snapshot;
        }
    }

    @Override
    public void handleRequest(HttpServerExchange exchange) throws Exception {
        if (exchange.isInIoThread()) {
            exchange.dispatch(this);
            return;
        }
        Snapshot current = currentSnapshot();
        TokenExchangeConfig config = current.config();

        if (config.isEnabled()) {
            if (RequestPathValidator.hasDotSegment(exchange)) {
                setExchangeStatus(exchange, RequestPathValidator.AMBIGUOUS_REQUEST_PATH);
                exchange.endExchange();
                return;
            }
            String authHeader = exchange.getRequestHeaders().getFirst(Headers.AUTHORIZATION);
            if (authHeader != null && !authHeader.isEmpty()) {
                try {
                    // Build client-ID based request context parser
                    RequestContext.Parser requestParser = new ClientIdBasedRequestParser(exchange, config);

                    // Use the TokenExchangeService to transform the token
                    current.service().transform(requestParser);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    logger.error("Token exchange was interrupted", e);
                    setExchangeStatus(exchange, exchangeFailure("due to interruption"));
                    return;
                } catch (Exception e) {
                    logger.error("Token exchange failed", e);
                    setExchangeStatus(exchange, exchangeFailure(failureReason(e)));
                    return;
                }
            }
        }

        Handler.next(exchange, next);
    }

    private static String failureReason(Exception failure) {
        // Other exception messages may contain sensitive provider or request data.
        return failure instanceof TokenExchangeService.ProviderStatusException provider
                ? "with provider HTTP " + provider.statusCode() : "during token processing";
    }

    private static Status exchangeFailure(String reason) {
        Status status = new Status(STATUS_TOKEN_EXCHANGE_FAILED, reason);
        // ERR11648 defaults to 400. This handler's contract is 401.
        if (status.getStatusCode() == 0) {
            return new Status(401, STATUS_TOKEN_EXCHANGE_FAILED, "TOKEN_EXCHANGE_FAILED",
                    "Token exchange failed " + reason + ".");
        }
        status.setStatusCode(401);
        return status;
    }

    /**
     * Client-ID based request parser.
     * Resolves schema by extracting client identity from Authorization header.
     */
    private static class ClientIdBasedRequestParser implements RequestContext.Parser {
        private static final Pattern ALTERNATE_SEPARATOR = Pattern.compile("\\\\|%2[fF]|%5[cC]");
        private static final Pattern REPEATED_SLASHES = Pattern.compile("/{2,}");

        private final HttpServerExchange exchange;
        private final TokenExchangeConfig config;

        private ClientIdBasedRequestParser(final HttpServerExchange exchange, final TokenExchangeConfig config) {
            this.exchange = exchange;
            this.config = config;
        }

        private static String normalizePolicyPath(String path) {
            if (path.indexOf('%') >= 0 || path.indexOf('\\') >= 0) {
                path = ALTERNATE_SEPARATOR.matcher(path).replaceAll("/");
            }
            return path.contains("//") ? REPEATED_SLASHES.matcher(path).replaceAll("/") : path;
        }

        @Override
        public RequestContext parseContext() {
            // Build context from exchange headers and path
            Map<String, String> headers = new HashMap<>();
            exchange.getRequestHeaders().forEach(header ->
                headers.put(header.getHeaderName().toString().toLowerCase(Locale.ROOT),
                           exchange.getRequestHeaders().getFirst(header.getHeaderName()))
            );

            String path = exchange.getRequestPath();

            // Normalize only for policy lookup. Keep the original path for templates and downstream handlers.
            AuthType authType = config.resolveAuthTypeFromPath(normalizePolicyPath(path));
            if (authType == null) {
                logger.warn("No auth type resolved for path: {}", path);
                return null;
            }

            // Extract client identity
            String authHeader = exchange.getRequestHeaders().getFirst(Headers.AUTHORIZATION);
            ClientIdentity identity = authType.extractor().extract(authHeader);
            if (identity == null) {
                logger.warn("Failed to extract client identity from Authorization header");
                return null;
            }

            // Resolve schema key from client ID
            String schemaKey = config.resolveSchemaFromClientId(identity.id());
            if (schemaKey == null) {
                logger.warn("No schema mapping found for client ID: {}", identity.id());
                return null;
            }

            Map<String, String> query = new HashMap<>();
            exchange.getQueryParameters().forEach((name, values) -> query.put(name, values.peekFirst()));
            return new RequestContext(schemaKey, headers, query, path);
        }

        @Override
        public void updateRequest(Map<String, Object> resultMap) {
            // Apply transformed headers to the exchange
            Object requestHeaders = resultMap.get(TokenExchangeService.REQUEST_HEADERS);
            if (requestHeaders instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> headersMap = (Map<String, Object>) requestHeaders;
                Object update = headersMap.get(TokenExchangeService.UPDATE);
                if (update instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, String> updateMap = (Map<String, String>) update;
                    for (Map.Entry<String, String> entry : updateMap.entrySet()) {
                        exchange.getRequestHeaders().put(
                                io.undertow.util.HttpString.tryFromString(entry.getKey()),
                                entry.getValue());
                        logger.trace("Updated header '{}' with new value", entry.getKey());
                    }
                }
            }
        }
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
        return TokenExchangeConfig.load().isEnabled();
    }
}
