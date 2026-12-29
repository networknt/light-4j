package com.networknt.security;

import com.networknt.client.oauth.TokenInfo;
import com.networknt.handler.Handler;
import com.networknt.handler.MiddlewareHandler;
import com.networknt.handler.RequestPathValidator;
import com.networknt.httpstring.AttachmentConstants;
import com.networknt.httpstring.HttpStringConstants;
import com.networknt.monad.Result;
import com.networknt.status.Status;
import com.networknt.utility.Constants;
import io.undertow.Handlers;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.AttachmentKey;
import io.undertow.util.HeaderMap;
import io.undertow.util.Headers;
import io.undertow.util.HttpString;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.util.*;

public abstract class AbstractSwtVerifyHandler extends UndertowVerifyHandler implements MiddlewareHandler {
    static final Logger logger = LoggerFactory.getLogger(AbstractSwtVerifyHandler.class);
    static final String STATUS_INVALID_AUTH_TOKEN = "ERR10000";
    static final String STATUS_AUTH_TOKEN_EXPIRED = "ERR10001";
    static final String STATUS_MISSING_AUTH_TOKEN = "ERR10002";
    static final String STATUS_INVALID_SCOPE_TOKEN = "ERR10003";
    static final String STATUS_SCOPE_TOKEN_EXPIRED = "ERR10004";
    static final String STATUS_AUTH_TOKEN_SCOPE_MISMATCH = "ERR10005";
    static final String STATUS_SCOPE_TOKEN_SCOPE_MISMATCH = "ERR10006";
    static final String STATUS_INVALID_REQUEST_PATH = "ERR10007";
    static final String STATUS_METHOD_NOT_ALLOWED = "ERR10008";
    static final String STATUS_CLIENT_EXCEPTION = "ERR10082";


    // Keep the matched policy on the exchange for both tokens without changing handler extension points.
    static final AttachmentKey<String> HEADER_SERVICE_ID = AttachmentKey.create(String.class);
    public static volatile SwtVerifier swtVerifier;

    public static volatile SecurityConfig config;
    public volatile HttpHandler next;

    static SwtVerifier currentVerifier() {
        SecurityConfig current = SecurityConfig.load();
        if (config != current || swtVerifier == null) {
            synchronized (AbstractSwtVerifyHandler.class) {
                // Re-read after waiting so an older request cannot restore stale settings.
                current = SecurityConfig.load();
                if (config != current || swtVerifier == null) {
                    swtVerifier = new SwtVerifier(current);
                    // Publish the config only after its verifier was constructed successfully.
                    config = current;
                }
            }
        }
        return swtVerifier;
    }

    @Override
    public HttpHandler getNext() {
        return next;
    }

    @Override
    public MiddlewareHandler setNext(final HttpHandler next) {
        Handlers.handlerNotNull(next);
        this.next = next;
        return this;
    }

    @Override
    public boolean isEnabled() {
        currentVerifier();
        return config.isEnableVerifySwt();
    }

    private static Result<TokenInfo> verifyToken(HttpServerExchange exchange, SwtVerifier verifier,
                                                 SecurityConfig settings, String token, String path, List<String> ids) {
        HeaderMap headers = exchange.getRequestHeaders();
        String clientId = headers.getFirst(settings.getSwtClientIdHeader());
        String secret = headers.getFirst(settings.getSwtClientSecretHeader());
        String recipient = exchange.getAttachment(HEADER_SERVICE_ID);
        return recipient == null ? verifier.verifySwt(token, path, ids, clientId, secret)
                : verifier.verifySwt(token, path, ids, clientId, secret, recipient);
    }

    static void removeSwtCredentials(HeaderMap headers, SecurityConfig settings) {
        headers.remove(settings.getSwtClientIdHeader());
        headers.remove(settings.getSwtClientSecretHeader());
    }

    @Override
    public void handleRequest(HttpServerExchange exchange) throws Exception {
        if (RequestPathValidator.hasDotSegment(exchange)) {
            setExchangeStatus(exchange, RequestPathValidator.AMBIGUOUS_REQUEST_PATH);
            exchange.endExchange();
            return;
        }
        currentVerifier();
        if (logger.isDebugEnabled())
            logger.debug("SwtVerifyHandler.handleRequest starts.");

        String reqPath = exchange.getRequestPath();

        SecurityConfig settings = config;
        if (settings.getSkipPathPrefixes() != null && settings.getSkipPathPrefixes().stream()
                .anyMatch(prefix -> UnifiedSecurityConfig.matchesPathPrefix(reqPath, prefix))) {
            if(logger.isTraceEnabled())
                logger.trace("Skip request path base on skipPathPrefixes for " + reqPath);
            removeSwtCredentials(exchange.getRequestHeaders(), settings);
            Handler.next(exchange, next);
            if (logger.isDebugEnabled())
                logger.debug("SwtVerifyHandler.handleRequest ends.");
            return;
        }
        // only UnifiedSecurityHandler will have the jwkServiceIds as the third parameter.
        Status status = handleSwt(exchange, reqPath, null);
        // The status is set before the rejection is sent, even if the response never starts.
        if (exchange.isResponseStarted() || exchange.isComplete() || exchange.getStatusCode() >= 400) return;
        if(status != null) {
            setExchangeStatus(exchange, status);
            exchange.endExchange();
        } else {
            if(logger.isDebugEnabled()) logger.debug("SwtVerifyHandler.handleRequest ends.");
            Handler.next(exchange, next);
        }
    }


    public Status handleSwt(HttpServerExchange exchange, String reqPath, List<String> jwkServiceIds) throws Exception {
        SwtVerifier verifier = currentVerifier();
        Map<String, Object> auditInfo = null;
        HeaderMap headerMap = exchange.getRequestHeaders();
        String authorization = headerMap.getFirst(Headers.AUTHORIZATION);

        // if an empty authorization header or a value length less than 6 ("Basic "), return an error
        if(authorization == null ) {
            Status status = new Status(STATUS_MISSING_AUTH_TOKEN);
            if (logger.isTraceEnabled()) logger.trace("SwtVerifyHandler.handleRequest ends with an error {}", status);
            return status;
        } else if(authorization.trim().length() < 6) {
            Status status = new Status(STATUS_INVALID_AUTH_TOKEN);
            if (logger.isTraceEnabled()) logger.trace("SwtVerifyHandler.handleRequest ends with an error {}", status);
            return status;
        } else {
            authorization = this.getScopeToken(authorization, headerMap);
            String swt = SwtVerifier.getTokenFromAuthorization(authorization);
            if (swt != null) {
                SecurityConfig settings = config;
                Result<TokenInfo> tokenInfoResult = verifyToken(exchange, verifier, settings, swt, reqPath, jwkServiceIds);
                if(tokenInfoResult.isFailure()) {
                    // return error status to the user.
                    if (logger.isTraceEnabled()) logger.trace("SwtVerifyHandler.handleRequest ends with an error {}", tokenInfoResult.getError());
                    return tokenInfoResult.getError();
                }
                TokenInfo tokenInfo = tokenInfoResult.getResult();
                /* if no auditInfo has been set previously, we populate here */
                auditInfo = exchange.getAttachment(AttachmentConstants.AUDIT_INFO);
                if (auditInfo == null) {
                    auditInfo = new HashMap<>();
                    exchange.putAttachment(AttachmentConstants.AUDIT_INFO, auditInfo);
                }
                String clientId = tokenInfo.getClientId();
                auditInfo.put(Constants.CLIENT_ID_STRING, clientId);
                String issuer = tokenInfo.getIss();
                auditInfo.put(Constants.ISSUER_CLAIMS, issuer);
                if (!config.isEnableH2c() && checkForH2CRequest(headerMap)) {
                    Status status = new Status(STATUS_METHOD_NOT_ALLOWED, exchange.getRequestMethod(), exchange.getRequestPath());
                    if (logger.isTraceEnabled()) logger.trace("SwtVerifyHandler.handleRequest ends with an error {}", status);
                    return status;
                }

                String callerId = headerMap.getFirst(HttpStringConstants.CALLER_ID);

                if (callerId != null)
                    auditInfo.put(Constants.CALLER_ID_STRING, callerId);

                if (config != null && config.isEnableVerifyScope()) {
                    if (logger.isTraceEnabled())
                        logger.trace("verify scope from the primary token when enableVerifyScope is true");

                    /* validate scope from operation */
                    String scopeHeader = headerMap.getFirst(HttpStringConstants.SCOPE_TOKEN);
                    String scopeSwt = SwtVerifier.getTokenFromAuthorization(scopeHeader);
                    List<String> secondaryScopes = new ArrayList<>();
                    Status status = this.hasValidSecondaryScopes(exchange, scopeSwt, secondaryScopes, reqPath, jwkServiceIds, auditInfo);
                    if(status != null) return status;
                    removeSwtCredentials(headerMap, settings);
                    status = this.hasValidScope(exchange, scopeHeader, secondaryScopes, tokenInfo, getSpecScopes(exchange, auditInfo));
                    if(status != null) return status;
                }
                removeSwtCredentials(headerMap, settings);
                Map<String, String> mappings = config.getPassThroughClaims();
                if (mappings != null) {
                    // Clear client values before writing any claims that share a destination header.
                    mappings.values().forEach(headerMap::remove);
                    for (Map.Entry<String, String> entry : mappings.entrySet()) {
                        String key = entry.getKey();
                        String header = entry.getValue();
                        Object value;
                        try {
                            Field field = tokenInfo.getClass().getDeclaredField(key);
                            field.setAccessible(true);
                            value = field.get(tokenInfo);
                        } catch (NoSuchFieldException _) {
                            logger.debug("SWT has no field {} mapped to header {}", key, header);
                            continue;
                        }
                        if (value != null) {
                            headerMap.put(new HttpString(header), value.toString());
                        }
                    }
                }
                if (logger.isTraceEnabled())
                    logger.trace("complete SWT verification for request path = " + exchange.getRequestURI());

                if (logger.isDebugEnabled())
                    logger.debug("SwtVerifyHandler.handleRequest ends.");

                return null;
            } else {
                if (logger.isDebugEnabled())
                    logger.debug("SwtVerifyHandler.handleRequest ends with an error.");
                return new Status(STATUS_MISSING_AUTH_TOKEN);
            }
        }
    }

    /**
     * Makes sure the provided scope in the JWT or SWT is valid for the main scope or secondary scopes.
     *
     * @param exchange - the current exchange
     * @param scopeHeader - the scope header
     * @param secondaryScopes - list of secondary scopes (can be empty)
     * @param tokenInfo - TokenInfo returned from the introspection
     * @param specScopes - a list of scopes
     * @return - return null if scope is valid for endpoint, otherwise a status object to indicate the error.
     */
    protected Status hasValidScope(HttpServerExchange exchange, String scopeHeader, List<String> secondaryScopes, TokenInfo tokenInfo, List<String> specScopes) {
        // validate the scope against the scopes configured in the OpenAPI spec
        if (config.isEnableVerifyScope()) {

            // validate scope
            if (scopeHeader != null) {
                if (logger.isTraceEnabled()) logger.trace("validate the scope with scope token");
                if (secondaryScopes == null || !matchedScopes(secondaryScopes, specScopes)) {
                    return new Status(STATUS_SCOPE_TOKEN_SCOPE_MISMATCH, secondaryScopes, specScopes);
                }
            } else {
                // no scope token, verify scope from auth token.
                if (logger.isTraceEnabled()) logger.trace("validate the scope with primary token");
                List<String> primaryScopes = null;
                String scope = tokenInfo.getScope();
                if(scope != null) {
                    primaryScopes = Arrays.asList(scope.split(" "));
                }

                if (!matchedScopes(primaryScopes, specScopes)) {
                    return new Status(STATUS_AUTH_TOKEN_SCOPE_MISMATCH, primaryScopes, specScopes);
                }
            }
        }
        return null;
    }

    protected boolean matchedScopes(List<String> tokenScopes, Collection<String> specScopes) {
        boolean matched = false;
        if (specScopes != null && specScopes.size() > 0) {
            if (tokenScopes != null && tokenScopes.size() > 0) {
                for (String scope : specScopes) {
                    if (tokenScopes.contains(scope)) {
                        matched = true;
                        break;
                    }
                }
            }
        } else {
            matched = true;
        }
        return matched;
    }

    /**
     * Check is the request has secondary scopes, and they are valid.
     *
     * @param exchange - current exchange
     * @param scopeSwt - the swt token that associate with a scope
     * @param secondaryScopes - Initially an empty list that is then filled with the secondary scopes if there are any.
     * @param reqPath - the request path as string
     * @param jwkServiceIds - a list of serviceIds for jwk loading
     * @param auditInfo - a map of audit info properties
     * @return - null if there is no error or status if there is an error.
     */
    protected Status hasValidSecondaryScopes(HttpServerExchange exchange, String scopeSwt, List<String> secondaryScopes, String reqPath, List<String> jwkServiceIds, Map<String, Object> auditInfo) {
        if (scopeSwt != null) {
            try {
                Result<TokenInfo> scopeTokenInfo = verifyToken(exchange, swtVerifier, config, scopeSwt, reqPath, jwkServiceIds);
                if(scopeTokenInfo.isFailure()) {
                    return scopeTokenInfo.getError();
                }
                TokenInfo tokenInfo = scopeTokenInfo.getResult();
                String scope = tokenInfo.getScope();
                if(scope != null) {
                    secondaryScopes.addAll(Arrays.asList(scope.split(" ")));
                    auditInfo.put(Constants.SCOPE_CLIENT_ID_STRING, tokenInfo.getClientId());
                }
            } catch (Exception e) {
                logger.error("Scope token verification failed: {}", e.getClass().getSimpleName());
                return new Status(STATUS_CLIENT_EXCEPTION, "Scope token verification failed");
            }
        }
        return null;
    }

    /**
     * Gets the operation from the spec. If not defined or defined incorrectly, return null.
     *
     * @param exchange - the current exchange
     * @param auditInfo A map of audit info properties
     * @return scopes a lst of scopes
     * @throws Exception - exception
     */
    public abstract List<String> getSpecScopes(HttpServerExchange exchange, Map<String, Object> auditInfo) throws Exception;
    /**
     * Get authToken (JWT or SWT) from X-Scope-Token header.
     * This covers situations where there is a secondary auth token.
     *
     * @param authorization - The auth token from authorization header
     * @param headerMap - complete header map
     * @return - return either x-scope-token or the initial auth token
     */
    protected String getScopeToken(String authorization, HeaderMap headerMap) {
        String returnToken = authorization;
        // in the gateway case, the authorization header might be a basic header for the native API or other authentication headers.
        // this will allow the Basic authentication be wrapped up with a JWT or SWT token between proxy client and proxy server for native.
        if (returnToken != null && !returnToken.substring(0, 6).equalsIgnoreCase("Bearer")) {

            // get the swt token from the X-Scope-Token header in this case and allow the verification done with the secondary token.
            returnToken = headerMap.getFirst(HttpStringConstants.SCOPE_TOKEN);
        }
        return returnToken;
    }

}
