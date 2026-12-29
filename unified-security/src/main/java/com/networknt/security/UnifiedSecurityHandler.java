package com.networknt.security;

import com.networknt.apikey.ApiKeyHandler;
import com.networknt.basicauth.BasicAuthHandler;
import com.networknt.handler.Handler;
import com.networknt.handler.LightHttpHandler;
import com.networknt.handler.MiddlewareHandler;
import com.networknt.handler.RequestPathValidator;
import com.networknt.hmac.HmacAttachments;
import com.networknt.hmac.HmacAuthenticationEvidence;
import com.networknt.status.Status;
import com.networknt.utility.PathPolicy;
import com.networknt.utility.StringUtils;
import io.undertow.Handlers;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.Headers;
import org.jose4j.jwt.consumer.InvalidJwtException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This is a security handler that combines Anonymous, ApiKey, Basic and OAuth together to avoid all of them
 * to be wired in the request/response chain and skip some of them based on the request path. It allows one
 * path to choose several security handlers at the same time. In most cases, this handler will only be used
 * in a shard light-gateway instance.
 *
 * @author Steve Hu
 */
public class UnifiedSecurityHandler implements MiddlewareHandler {
    static final Logger logger = LoggerFactory.getLogger(UnifiedSecurityHandler.class);
    static final String BEARER_PREFIX = "BEARER";
    static final String BASIC_PREFIX = "BASIC";
    static final String BASIC = "basic";
    static final String API_KEY_MISMATCH = "ERR10075";
    static final String API_KEY = "apikey";
    static final String JWT = "jwt";
    static final String SWT = "swt";
    static final String SJWT = "sjwt";
    static final String MISSING_AUTH_TOKEN = "ERR10002";
    static final String INVALID_AUTHORIZATION_HEADER = "ERR12003";
    static final String HANDLER_UNAVAILABLE = "ERR10101";
    static final String MISSING_PATH_PREFIX_AUTH = "ERR10078";
    static final String HMAC_UNAVAILABLE = "ERR10095";
    // make this static variable public so that it can be accessed from the server-info module
    private volatile HttpHandler next;

    public UnifiedSecurityHandler() {
        logger.info("UnifiedSecurityHandler starts");
        if (AbstractJwtVerifyHandler.currentVerifier() == null) {
            throw new IllegalStateException("JWT verifier unavailable during unified security initialization");
        }
    }

    @Override
    public void handleRequest(HttpServerExchange exchange) throws Exception {
        if (logger.isDebugEnabled())
            logger.debug("UnifiedSecurityHandler.handleRequest starts.");
        Status status = verifyUnifiedSecurity(exchange);
        // The status is set before the rejection is sent, even if the response never starts.
        if (exchange.isResponseStarted() || exchange.isComplete() || exchange.getStatusCode() >= 400) return;
        if (status != null) {
            if (logger.isDebugEnabled())
                logger.debug("UnifiedSecurityHandler.handleRequest ends with an error.");
            setExchangeStatus(exchange, status);
            exchange.endExchange();
            return;
        }
        if(logger.isDebugEnabled()) logger.debug("UnifiedSecurityHandler.handleRequest ends.");
        Handler.next(exchange, next);
    }

    /**
     * Return a status object if there are any error. Otherwise, return null if all checks are passed.
     *
     * @param exchange HttpServerExchange
     * @return Status object if there are any error. Null if there is no error.
     * @throws Exception Exception
     */
    public Status verifyUnifiedSecurity(HttpServerExchange exchange) throws Exception {
        UnifiedSecurityConfig config = UnifiedSecurityConfig.load();
        String path = exchange.getRequestPath();
        // These headers belong to verified claims, even when the selected policy needs no token.
        SecurityConfig security = SecurityConfig.load();
        var claims = security.getPassThroughClaims();
        if (claims != null) {
            for (String header : claims.values()) {
                exchange.getRequestHeaders().remove(header);
            }
        }
        if (RequestPathValidator.hasDotSegment(exchange)) {
            logger.error("Rejected a request path with a dot segment");
            return LightHttpHandler.resolveStatus(RequestPathValidator.AMBIGUOUS_REQUEST_PATH);
        }
        if (config.isAnonymousPath(path)) {
            AbstractSwtVerifyHandler.removeSwtCredentials(exchange.getRequestHeaders(), security);
            return null;
        }
        String scheme = logScheme(exchange.getRequestHeaders().getFirst(Headers.AUTHORIZATION));
        PolicySelection selection = selectPolicy(config, path);
        if (selection.ambiguous()) {
            if (logger.isWarnEnabled()) {
                logger.warn("Rejected request due to conflicting authentication rules (raw match prefix={}, normalized match prefix={}) scheme={}",
                        logPrefix(selection.raw()), logPrefix(selection.normalized()), scheme);
            }
            return LightHttpHandler.resolveStatus(RequestPathValidator.AMBIGUOUS_REQUEST_PATH);
        }
        UnifiedPathPrefixAuth policy = selection.policy();
        Status status = policy == null ? new Status(MISSING_PATH_PREFIX_AUTH, path) : authenticate(exchange, path, policy, security);
        // Scope lookup can forward the exchange before authentication returns.
        if (status != null) {
            logger.warn("Unified security rejected request prefix={} scheme={} status={}",
                    policy == null ? "unmatched" : logPrefix(policy), scheme, status.getStatusCode());
        }
        return status;
    }

    private static String logScheme(String authorization) {
        if (authorization == null) return "missing";
        if (authorization.regionMatches(true, 0, "Basic ", 0, 6)) return "Basic";
        if (authorization.regionMatches(true, 0, "Bearer ", 0, 7)) return "Bearer";
        return "other";
    }

    private static String logPrefix(UnifiedPathPrefixAuth rule) {
        return rule.getPrefix().replace('\r', ' ').replace('\n', ' ');
    }

    private record PolicySelection(UnifiedPathPrefixAuth raw, UnifiedPathPrefixAuth normalized) {
        boolean ambiguous() {
            // Compare rule identity. Two entries using the same scheme can require different scopes.
            return raw != null && normalized != null && raw != normalized;
        }

        UnifiedPathPrefixAuth policy() {
            return raw != null ? raw : normalized;
        }
    }

    private static PolicySelection selectPolicy(UnifiedSecurityConfig config, String path) {
        if (config.getPathPrefixAuths() == null) return new PolicySelection(null, null);
        String normalizedPath = PathPolicy.normalizePath(path);
        UnifiedPathPrefixAuth raw = null;
        UnifiedPathPrefixAuth normalized = null;
        for (UnifiedPathPrefixAuth rule : config.getPathPrefixAuths()) {
            if (raw == null && PathPolicy.matchesPathPrefix(path, rule.getPrefix())) {
                raw = rule;
            }
            if (normalized == null && PathPolicy.matchesPathPrefix(normalizedPath, PathPolicy.normalizePath(rule.getPrefix()))) {
                normalized = rule;
            }
            if (raw != null && normalized != null) break;
        }
        return new PolicySelection(raw, normalized);
    }

    private Status authenticate(HttpServerExchange exchange, String path, UnifiedPathPrefixAuth policy,
                                SecurityConfig security) throws Exception {
        if (policy.getHmacProfile() != null) {
            HmacAuthenticationEvidence evidence = exchange.getAttachment(HmacAttachments.AUTHENTICATION_EVIDENCE);
            if (evidence == null || !evidence.matches(policy.getPrefix(), policy.getHmacProfile(), path)) {
                logger.error("Required HMAC evidence is missing or mismatched for profile={} prefix={}",
                        policy.getHmacProfile(), policy.getPrefix());
                return new Status(HMAC_UNAVAILABLE);
            }
        }

        // Preserve Authorization precedence over API keys on mixed prefixes.
        if (UnifiedSecurityConfig.requiresAuthorization(policy)) {
            return authenticateWithAuthorization(exchange, path, policy, security);
        }

        // The API key can share a header with either SWT credential.
        Status status = null;
        if (policy.isApikey()) {
            status = invoke(API_KEY, ApiKeyHandler.class, handler ->
                    handler.handleRequiredApiKey(exchange, path) ? null : new Status(API_KEY_MISMATCH, path));
        } else if (policy.getHmacProfile() == null) {
            status = new Status(MISSING_PATH_PREFIX_AUTH, path);
        }
        AbstractSwtVerifyHandler.removeSwtCredentials(exchange.getRequestHeaders(), security);
        return status;
    }

    private Status authenticateWithAuthorization(HttpServerExchange exchange, String path, UnifiedPathPrefixAuth policy,
                                                 SecurityConfig security) throws Exception {
        String authorization = exchange.getRequestHeaders().getFirst(Headers.AUTHORIZATION);
        if (authorization == null) {
            if (policy.isBasic()) {
                exchange.getResponseHeaders().put(Headers.WWW_AUTHENTICATE, "Basic realm=\"Default Realm\"");
            }
            return new Status(MISSING_AUTH_TOKEN);
        }

        int separator = authorization.indexOf(' ');
        if (separator <= 0) {
            return new Status(INVALID_AUTHORIZATION_HEADER, "unknown");
        }
        String token = authorization.substring(separator + 1);
        if (token.isBlank()) {
            return new Status(INVALID_AUTHORIZATION_HEADER, "unknown");
        }
        String scheme = authorization.substring(0, separator);
        if (BASIC_PREFIX.equalsIgnoreCase(scheme) && policy.isBasic()) {
            AbstractSwtVerifyHandler.removeSwtCredentials(exchange.getRequestHeaders(), security);
            return invoke(BASIC, BasicAuthHandler.class, handler ->
                    handler.handleBasicAuth(exchange, path, authorization) ? null
                            : new Status(INVALID_AUTHORIZATION_HEADER, BASIC_PREFIX));
        }
        if (BEARER_PREFIX.equalsIgnoreCase(scheme)) {
            return authenticateBearer(exchange, path, policy, security, token);
        }
        return unsupportedAuthorization();
    }

    private static boolean shouldUseJwt(UnifiedPathPrefixAuth policy, String token) {
        if (!policy.isJwt() && !policy.isSjwt()) return false;
        return !policy.isSwt() || StringUtils.isJwtToken(token);
    }

    private Status authenticateBearer(HttpServerExchange exchange, String path, UnifiedPathPrefixAuth policy,
                                      SecurityConfig security, String token) throws Exception {
        if (shouldUseJwt(policy, token)) {
            // Scope lookup can forward before handleJwt returns. Preserve claims written afterwards.
            AbstractSwtVerifyHandler.removeSwtCredentials(exchange.getRequestHeaders(), security);
            // Concrete handlers can override isEnabled() and read the inherited config directly.
            JwtVerifier jwtVerifier = AbstractJwtVerifyHandler.currentVerifier();
            if (jwtVerifier == null) return new Status(AbstractJwtVerifyHandler.VERIFIER_UNAVAILABLE);
            boolean simple;
            try {
                simple = policy.isSjwt() && (!policy.isJwt()
                        || !jwtVerifier.isScopeInJwt(token, policy.getPrefix()));
            } catch (InvalidJwtException _) {
                return new Status(AbstractJwtVerifyHandler.STATUS_INVALID_AUTH_TOKEN);
            }
            return invoke(simple ? SJWT : JWT, AbstractJwtVerifyHandler.class, handler ->
                    handler.handleJwt(exchange, policy.getPrefix(), path,
                            simple ? policy.getSjwkServiceIds() : policy.getJwkServiceIds()));
        }
        if (policy.isSwt()) {
            AbstractSwtVerifyHandler.currentVerifier();
            return invoke(SWT, AbstractSwtVerifyHandler.class, handler ->
                    verifySwtPolicy(handler, exchange, path, policy));
        }
        return unsupportedAuthorization();
    }

    private static Status verifySwtPolicy(AbstractSwtVerifyHandler handler, HttpServerExchange exchange,
                                          String path, UnifiedPathPrefixAuth policy) throws Exception {
        var key = AbstractSwtVerifyHandler.HEADER_SERVICE_ID;
        String recipient = policy.getSwtHeaderServiceId();
        String previous = recipient == null ? exchange.removeAttachment(key) : exchange.putAttachment(key, recipient);
        try {
            return handler.handleSwt(exchange, path, policy.getSwtServiceIds());
        } finally {
            if (previous == null) exchange.removeAttachment(key);
            else exchange.putAttachment(key, previous);
        }
    }

    private static Status unsupportedAuthorization() {
        // Never include the credential or an untrusted scheme in the error response.
        return new Status(INVALID_AUTHORIZATION_HEADER, "unsupported");
    }

    @FunctionalInterface
    private interface Verification<T> {
        Status verify(T handler) throws Exception;
    }

    private static Status handlerUnavailable() {
        // Older status catalogs map unknown codes to HTTP 400.
        return new Status(500, HANDLER_UNAVAILABLE, "AUTHENTICATION_HANDLER_UNAVAILABLE",
                "A required authentication handler is unavailable.");
    }

    private <T extends MiddlewareHandler> Status invoke(String alias, Class<T> type, Verification<T> verification)
            throws Exception {
        HttpHandler handler = Handler.getHandlers().get(alias);
        if (!type.isInstance(handler)) {
            logger.error("Unified security requires {} registered as {}", type.getName(), alias);
            return handlerUnavailable();
        }
        T verifier = type.cast(handler);
        if (!verifier.isEnabled()) {
            logger.error("Required authentication handler {} is disabled", alias);
            return handlerUnavailable();
        }
        return verification.verify(verifier);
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
        return UnifiedSecurityConfig.load().isEnabled();
    }

}
