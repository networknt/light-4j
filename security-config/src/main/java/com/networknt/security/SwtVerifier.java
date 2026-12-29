package com.networknt.security;

import com.networknt.client.AuthServerConfig;
import com.networknt.client.ClientConfig;
import com.networknt.client.oauth.TokenInfo;
import com.networknt.client.oauth.TokenIntrospectionRequest;
import com.networknt.client.oauth.OauthHelper;
import com.networknt.config.ConfigException;
import com.networknt.config.JsonMapper;
import com.networknt.monad.Failure;
import com.networknt.monad.Result;
import com.networknt.monad.Success;
import com.networknt.status.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

/**
 * This is common part the simple web token verification class. It will be called by the UnifiedSecurityHandler
 * or SwtVerifyHandler in light-rest-4j.
 * @author Steve Hu
 */
public class SwtVerifier extends TokenVerifier {
    static final Logger logger = LoggerFactory.getLogger(SwtVerifier.class);
    public static final String OAUTH_INTROSPECTION_ERROR = "ERR10079";
    public static final String TOKEN_INFO_ERROR = "ERR10080";
    public static final String INTROSPECTED_TOKEN_EXPIRED = "ERR10081";
    static SecurityConfig config;

    public SwtVerifier(SecurityConfig config) {
        SwtVerifier.config = config;
        if(logger.isInfoEnabled()) logger.info("SwtVerifier is constructed.");
    }

    /**
     * Header credentials apply only to a single destination. With several services and
     * no explicit recipient, each server uses its configured credentials.
     *
     * @param swt          SWT Simple Web Token
     * @param requestPath  request path
     * @param swtServiceIds A list of serviceIds from the UnifiedSecurityHandler
     * @param clientId     client id optional from the exchange headers
     * @param clientSecret client secret optional from the exchange headers
     * @return {@link Result} of {@link TokenInfo}.
     */
    public Result<TokenInfo> verifySwt(String swt, String requestPath, List<String> swtServiceIds, String clientId, String clientSecret) {
        return verifySwt(swt, requestPath, swtServiceIds, clientId, clientSecret, null);
    }

    /**
     * Only the service named by the matched policy may receive header credentials during fallback.
     */
    public Result<TokenInfo> verifySwt(String swt, String requestPath, List<String> swtServiceIds,
                                       String clientId, String clientSecret, String headerServiceId) {
        ClientConfig client = ClientConfig.get();
        boolean multiple = client.getOAuth().isMultipleAuthServers();
        if (headerServiceId != null && (!multiple || swtServiceIds == null || !swtServiceIds.contains(headerServiceId))) {
            throw new ConfigException("swtHeaderServiceId requires multipleAuthServers and a matching swtServiceIds entry");
        }
        if (!multiple) {
            return inspectToken(swt, new AuthServerConfig(), clientId, clientSecret);
        }
        if (swtServiceIds == null || swtServiceIds.isEmpty()) {
            if (requestPath == null) {
                return inspectToken(swt, new AuthServerConfig(), clientId, clientSecret);
            }
            swtServiceIds = List.of(serviceForPath(client, requestPath));
        }

        var services = resolveServices(client, swtServiceIds, headerServiceId).iterator();
        Result<TokenInfo> result;
        do {
            var target = services.next();
            result = target.useHeaders()
                    ? inspectToken(swt, target.server(), clientId, clientSecret)
                    : inspectToken(swt, target.server(), null, null);
        } while (result.isFailure() && services.hasNext());
        return result;
    }

    private record IntrospectionTarget(AuthServerConfig server, boolean useHeaders) {}

    // Resolve the entire list before sending the token to any server.
    private List<IntrospectionTarget> resolveServices(ClientConfig client, List<String> swtServiceIds, String headerServiceId) {
        List<IntrospectionTarget> servers = new ArrayList<>(swtServiceIds.size());
        for (String serviceId : swtServiceIds) {
            AuthServerConfig server = getJwkConfig(client, serviceId);
            if (server == null) {
                throw new ConfigException("Unknown SWT service ID '" + serviceId + "' in client.yml serviceIdAuthServers");
            }
            boolean useHeaders = headerServiceId == null ? swtServiceIds.size() == 1 : headerServiceId.equals(serviceId);
            servers.add(new IntrospectionTarget(server, useHeaders));
        }
        return servers;
    }

    private static String safeOAuthError(String error) {
        return switch (error) {
            case "invalid_client", "invalid_request", "invalid_token", "unauthorized_client",
                 "invalid_grant", "unsupported_grant_type", "invalid_scope", "insufficient_scope",
                 "server_error", "temporarily_unavailable", "unsupported_token_type" -> error;
            default -> "unrecognized error";
        };
    }

    private static String exceptionTypes(Throwable error) {
        StringJoiner types = new StringJoiner(" > ");
        // Bound traversal even if an exception has a cyclic cause chain.
        for (int depth = 0; error != null && depth < 8; depth++) {
            types.add(error.getClass().getSimpleName());
            error = error.getCause();
        }
        return types.toString();
    }

    private Result<TokenInfo> inspectToken(String swt, AuthServerConfig authServerConfig,
                                           String clientId, String clientSecret) {
        TokenIntrospectionRequest introspectionRequest = new TokenIntrospectionRequest(swt, authServerConfig);
        // The selected server may be shared by all requests. Override only this request's credentials.
        if (clientId != null && clientSecret != null) {
            introspectionRequest.setClientId(clientId);
            introspectionRequest.setClientSecret(clientSecret);
        }

        try {
            if (logger.isTraceEnabled())
                logger.trace("Getting token info from {}", introspectionRequest.getServerUrl());

            Result<String> result = OauthHelper.getIntrospection(swt, introspectionRequest);

            if (logger.isTraceEnabled())
                logger.trace("Received token introspection response from {}", introspectionRequest.getServerUrl());
            // only active is true will be converted to TokenInfo. Other responses will be converted to failure status.
            if(result.isFailure()) {
                return Failure.of(result.getError());
            } else {
                TokenInfo tokenInfo = JsonMapper.fromJson(result.getResult(), TokenInfo.class);
                if(tokenInfo.getError() != null) {
                    // An endpoint can echo the submitted token in either error field.
                    logger.error("Token introspection rejected by {}: {}", introspectionRequest.getServerUrl(),
                            safeOAuthError(tokenInfo.getError()));
                    return Failure.of(new Status(TOKEN_INFO_ERROR));
                } else if(!tokenInfo.isActive()){
                    // token expired already.
                    return Failure.of(new Status(INTROSPECTED_TOKEN_EXPIRED));
                } else {
                    // token is active and need to return the token info.
                    return Success.of(tokenInfo);
                }
            }
        } catch (Exception e) {
            // Exception messages and causes can contain the raw response.
            Status status = new Status(OAUTH_INTROSPECTION_ERROR);
            logger.error("Failed to get token info from {}: {} ({})", introspectionRequest.getServerUrl(),
                    status, exceptionTypes(e));
            return Failure.of(status);
        }
    }


}
