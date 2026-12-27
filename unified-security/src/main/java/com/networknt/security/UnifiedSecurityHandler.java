package com.networknt.security;

import com.networknt.apikey.ApiKeyHandler;
import com.networknt.basicauth.BasicAuthHandler;
import com.networknt.handler.Handler;
import com.networknt.handler.MiddlewareHandler;
import com.networknt.hmac.HmacAttachments;
import com.networknt.hmac.HmacAuthenticationEvidence;
import com.networknt.status.Status;
import com.networknt.utility.StringUtils;
import io.undertow.Handlers;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.Headers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.regex.Pattern;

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
    static final String HANDLER_DISABLED = "ERR10065";
    static final String API_KEY_MISMATCH = "ERR10075";
    static final String API_KEY = "apikey";
    static final String JWT = "jwt";
    static final String SWT = "swt";
    static final String SJWT = "sjwt";
    static final String MISSING_AUTH_TOKEN = "ERR10002";
    static final String INVALID_AUTHORIZATION_HEADER = "ERR12003";
    static final String HANDLER_NOT_FOUND = "ERR11200";
    static final String MISSING_PATH_PREFIX_AUTH = "ERR10078";
    static final String HMAC_UNAVAILABLE = "ERR10095";
    static final String AMBIGUOUS_REQUEST_PATH = "ERR10099";
    // Separators that a backend may honor, including encoded slashes that Undertow leaves in the request path.
    private static final Pattern PATH_SEPARATOR = Pattern.compile("[/\\\\]|%2f|%5c", Pattern.CASE_INSENSITIVE);
    private static final Pattern PATH_PARAMETER = Pattern.compile(";|%3b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ENCODED_DOT = Pattern.compile("%2e", Pattern.CASE_INSENSITIVE);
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
        var claims = SecurityConfig.load().getPassThroughClaims();
        if (claims != null) {
            for (String header : claims.values()) {
                exchange.getRequestHeaders().remove(header);
            }
        }
        if (hasAmbiguousPath(exchange)) {
            logger.error("Rejected a request path with a dot segment");
            return new Status(AMBIGUOUS_REQUEST_PATH);
        }
        if (config.isAnonymousPath(path)) {
            return null;
        }
        if (config.getPathPrefixAuths() != null) {
            for (UnifiedPathPrefixAuth policy : config.getPathPrefixAuths()) {
                if (UnifiedSecurityConfig.matchesPathPrefix(path, policy.getPrefix())) {
                    return authenticate(exchange, path, policy);
                }
            }
        }
        return new Status(MISSING_PATH_PREFIX_AUTH, path);
    }

    static boolean hasAmbiguousPath(HttpServerExchange exchange) {
        // A proxy may forward the original URI while authentication uses the decoded path.
        return hasDotSegment(exchange.getRequestPath()) || hasDotSegment(exchange.getRequestURI());
    }

    /** Detect "." and ".." segments, including encoded forms and segments with path parameters such as "..;a=b". */
    static boolean hasDotSegment(String path) {
        if (path == null || (path.indexOf('.') < 0 && path.indexOf('%') < 0)) return false;
        for (String segment : PATH_SEPARATOR.split(path)) {
            String name = ENCODED_DOT.matcher(PATH_PARAMETER.split(segment, 2)[0]).replaceAll(".");
            if (name.equals(".") || name.equals("..")) return true;
        }
        return false;
    }

    private Status authenticate(HttpServerExchange exchange, String path, UnifiedPathPrefixAuth policy) throws Exception {
        if (policy.getHmacProfile() != null) {
            HmacAuthenticationEvidence evidence = exchange.getAttachment(HmacAttachments.AUTHENTICATION_EVIDENCE);
            if (evidence == null || !evidence.matches(policy.getPrefix(), policy.getHmacProfile(), path)) {
                logger.error("Required HMAC evidence is missing or mismatched for profile={} prefix={}",
                        policy.getHmacProfile(), policy.getPrefix());
                return new Status(HMAC_UNAVAILABLE);
            }
        }

        // Preserve Authorization precedence over API keys on mixed prefixes.
        if (!policy.isBasic() && !policy.isJwt() && !policy.isSjwt() && !policy.isSwt()) {
            if (policy.isApikey()) {
                return invoke(API_KEY, ApiKeyHandler.class, handler ->
                        handler.handleRequiredApiKey(exchange, path) ? null : new Status(API_KEY_MISMATCH, path));
            }
            return policy.getHmacProfile() != null ? null : new Status(MISSING_PATH_PREFIX_AUTH, path);
        }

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
            return invoke(BASIC, BasicAuthHandler.class, handler ->
                    handler.handleBasicAuth(exchange, path, authorization) ? null
                            : new Status(INVALID_AUTHORIZATION_HEADER, BASIC_PREFIX));
        }
        if (BEARER_PREFIX.equalsIgnoreCase(scheme)) {
            if (StringUtils.isJwtToken(token)) {
                if (policy.isJwt() || policy.isSjwt()) {
                    // Concrete handlers can override isEnabled() and read the inherited config directly.
                    JwtVerifier jwtVerifier = AbstractJwtVerifyHandler.currentVerifier();
                    if (jwtVerifier == null) return new Status(AbstractJwtVerifyHandler.VERIFIER_UNAVAILABLE);
                    boolean simple = policy.isSjwt() && (!policy.isJwt()
                            || !jwtVerifier.isScopeInJwt(token, policy.getPrefix()));
                    return invoke(simple ? SJWT : JWT, AbstractJwtVerifyHandler.class, handler ->
                            handler.handleJwt(exchange, policy.getPrefix(), path,
                                    simple ? policy.getSjwkServiceIds() : policy.getJwkServiceIds()));
                }
            } else if (policy.isSwt()) {
                AbstractSwtVerifyHandler.currentVerifier();
                return invoke(SWT, AbstractSwtVerifyHandler.class, handler ->
                        handler.handleSwt(exchange, path, policy.getSwtServiceIds()));
            }
        }
        // Never include the credential or an untrusted scheme in the error response.
        return new Status(INVALID_AUTHORIZATION_HEADER, "unsupported");
    }

    @FunctionalInterface
    private interface Verification<T> {
        Status verify(T handler) throws Exception;
    }

    private <T extends MiddlewareHandler> Status invoke(String alias, Class<T> type, Verification<T> verification)
            throws Exception {
        HttpHandler handler = Handler.getHandlers().get(alias);
        if (!type.isInstance(handler)) {
            logger.error("Unified security requires {} registered as {}", type.getName(), alias);
            return new Status(HANDLER_NOT_FOUND, type.getName() + "@" + alias);
        }
        T verifier = type.cast(handler);
        if (!verifier.isEnabled()) {
            logger.error("Required authentication handler {} is disabled", alias);
            return new Status(HANDLER_DISABLED, alias);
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
