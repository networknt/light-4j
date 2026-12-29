package com.networknt.token.exchange;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import com.networknt.config.Config;
import com.networknt.config.schema.*;
import com.networknt.server.ModuleRegistry;
import com.networknt.token.exchange.extract.AuthType;
import com.networknt.token.exchange.schema.TokenSchema;
import com.networknt.utility.PathPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

@ConfigSchema(
        configKey = "token-exchange",
        configName = "token-exchange",
        configDescription = "Token Exchange Handler configuration",
        outputFormats = {
                OutputFormat.JSON_SCHEMA,
                OutputFormat.YAML,
                OutputFormat.CLOUD
        }
)
public class TokenExchangeConfig {
    private static final Logger logger = LoggerFactory.getLogger(TokenExchangeConfig.class);

    public static final String ENABLED_FIELD = "enabled";
    public static final String CONFIG_NAME = "token-exchange";
    public static final String TOKEN_SCHEMA = "tokenSchemas";
    public static final String CLIENT_MAPPINGS = "clientMappings";
    public static final String PATH_AUTH_MAPPINGS = "pathAuthMappings";
    public static final String DEFAULT_AUTH_TYPE = "defaultAuthType";
    public static final String PROXY_HOST = "proxyHost";
    public static final String PROXY_PORT = "proxyPort";
    public static final String ENABLE_HTTP2 = "enableHttp2";
    public static final String MODULE_MASKS = "moduleMasks";

    private final Map<String, Object> mappedConfig;

    @BooleanField(
            configFieldName = ENABLED_FIELD,
            externalizedKeyName = ENABLED_FIELD,
            description = "Enable Token Exchange Handler",
            defaultValue = "true"
    )
    @JsonProperty(ENABLED_FIELD)
    private boolean enabled;

    @IntegerField(
            configFieldName = PROXY_PORT,
            externalizedKeyName = PROXY_PORT,
            description = "Default proxy port."
    )
    @JsonProperty(PROXY_PORT)
    private int proxyPort;

    @StringField(
            configFieldName = PROXY_HOST,
            externalizedKeyName = PROXY_HOST,
            description = "Default proxy host used in token requests."
    )
    @JsonProperty(PROXY_HOST)
    private String proxyHost;

    @BooleanField(
            configFieldName = ENABLE_HTTP2,
            externalizedKeyName = ENABLE_HTTP2,
            defaultValue = "true",
            description = "Enable/disable http2. Default enabled."
    )
    @JsonProperty(ENABLE_HTTP2)
    private boolean enableHttp2;

    @ArrayField(
            configFieldName = MODULE_MASKS,
            externalizedKeyName = MODULE_MASKS,
            items = String.class
    )
    @JsonProperty(MODULE_MASKS)
    private List<String> moduleMasks;

    @MapField(
            configFieldName = TOKEN_SCHEMA,
            externalizedKeyName = TOKEN_SCHEMA,
            valueType = TokenSchema.class
    )
    @JsonProperty(TOKEN_SCHEMA)
    private Map<String, TokenSchema> tokenSchemas;

    @MapField(
            configFieldName = CLIENT_MAPPINGS,
            externalizedKeyName = CLIENT_MAPPINGS,
            description = """
                    Maps client IDs (from Authorization headers) to token schema names.
                    This allows automatic schema selection based on the incoming request's credentials."""
    )
    @JsonProperty(CLIENT_MAPPINGS)
    private Map<String, String> clientMappings;

    @MapField(
            configFieldName = PATH_AUTH_MAPPINGS,
            externalizedKeyName = PATH_AUTH_MAPPINGS,
            description = """
                    The first matching path prefix determines how to extract client identity from the Authorization header.
                    Prefixes match whole path segments. Use / for all paths. A trailing slash is significant."""
    )
    @JsonProperty(PATH_AUTH_MAPPINGS)
    private Map<String, AuthType> pathAuthMappings = new HashMap<>();

    @StringField(
            configFieldName = DEFAULT_AUTH_TYPE,
            externalizedKeyName = DEFAULT_AUTH_TYPE,
            description = "Default auth type to use when no path prefix matches."
    )
    @JsonProperty(DEFAULT_AUTH_TYPE)
    private AuthType defaultAuthType;

    // Remember rejected source maps too, so each reload is parsed and logged at most once.
    private record CachedConfig(Map<String, Object> source, TokenExchangeConfig config) {}

    private static volatile CachedConfig cached;

    public TokenExchangeConfig() {
        this(CONFIG_NAME);
    }

    public TokenExchangeConfig(final String configName) {
        this(Config.getInstance().getJsonMapConfig(configName));
    }

    private TokenExchangeConfig(Map<String, Object> source) {
        this.mappedConfig = source;
        setConfigData();
    }

    public static TokenExchangeConfig load() {
        return load(CONFIG_NAME);
    }

    public static TokenExchangeConfig load(final String configName) {
        if (!CONFIG_NAME.equals(configName)) {
            return new TokenExchangeConfig(configName);
        }
        var source = Config.getInstance().getJsonMapConfig(configName);
        var current = cached;
        if (current != null && current.source() == source) {
            return current.config();
        }
        return reload();
    }

    private static synchronized TokenExchangeConfig reload() {
        var source = Config.getInstance().getJsonMapConfig(CONFIG_NAME);
        var current = cached;
        if (current != null && current.source() == source) {
            return current.config();
        }
        TokenExchangeConfig config;
        try {
            config = new TokenExchangeConfig(source);
        } catch (IllegalArgumentException | JacksonException e) {
            if (current == null || !current.config().isEnabled()) {
                throw e;
            }
            // Conversion and enum errors can include configuration values.
            String reason = e instanceof PathPrefixException ? e.getMessage() : e.getClass().getSimpleName();
            logger.error("Rejected token exchange reload ({}). Keeping the active configuration.", reason);
            cached = new CachedConfig(source, current.config());
            return current.config();
        }
        ModuleRegistry.registerModule(CONFIG_NAME, TokenExchangeConfig.class.getName(),
                Config.getNoneDecryptedInstance().getJsonMapConfigNoCache(CONFIG_NAME), null);
        cached = new CachedConfig(source, config);
        return config;
    }

    public Map<String, Object> getMappedConfig() {
        return mappedConfig;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public int getProxyPort() {
        return proxyPort;
    }

    public String getProxyHost() {
        return proxyHost;
    }

    public boolean isEnableHttp2() {
        return enableHttp2;
    }

    public Map<String, TokenSchema> getTokenSchemas() {
        return tokenSchemas;
    }

    public List<String> getModuleMasks() {
        return moduleMasks;
    }

    public Map<String, String> getClientMappings() {
        return clientMappings;
    }

    public Map<String, AuthType> getPathAuthMappings() {
        return pathAuthMappings;
    }

    public AuthType getDefaultAuthType() {
        return defaultAuthType;
    }

    /**
     * Resolves the authentication type for a given request path.
     * Returns the first configured match on a path segment boundary.
     *
     * @param requestPath the request path
     * @return the resolved AuthType, or defaultAuthType if no prefix matches, or null if no default
     */
    public AuthType resolveAuthTypeFromPath(final String requestPath) {
        if (requestPath == null || pathAuthMappings == null || pathAuthMappings.isEmpty()) {
            return defaultAuthType;
        }

        String policyPath = PathPolicy.normalizePath(requestPath);
        for (final var entry : pathAuthMappings.entrySet()) {
            if (PathPolicy.matchesPathPrefix(policyPath, entry.getKey())) {
                return entry.getValue();
            }
        }

        return defaultAuthType;
    }

    /**
     * Resolves a token schema name from a client ID using the clientMappings configuration.
     *
     * @param clientId the client ID extracted from the Authorization header
     * @return the token schema name if a mapping exists, null otherwise
     */
    public String resolveSchemaFromClientId(final String clientId) {
        if (clientMappings == null || clientId == null) {
            return null;
        }
        return clientMappings.get(clientId);
    }

    private void setModuleMasks(List<String> moduleMasks) {
        this.moduleMasks = moduleMasks;
    }

    private void setTokenSchemas(Map<String, TokenSchema> tokenSchemas) {
        if (enabled && tokenSchemas != null) {
            tokenSchemas.forEach(TokenExchangeConfig::validateTokenReuse);
        }
        this.tokenSchemas = tokenSchemas;
    }

    private static void validateTokenReuse(String name, TokenSchema schema) {
        if (schema == null || schema.getTokenRequest() == null) {
            return;
        }
        var request = schema.getTokenRequest();
        var refs = Stream.concat(VariableResolver.references(request.getHeaders()),
                VariableResolver.references(request.getBody())).toList();
        var caller = refs.stream().filter(VariableResolver::isRequestReference).findFirst();
        if (caller.isEmpty()) {
            return;
        }
        var source = schema.getTokenSource();
        if (source != null) {
            var inputs = refs.stream().filter(ref -> !VariableResolver.isRequestReference(ref))
                    .map(VariableResolver::extractVariableName).toList();
            boolean carriesState = Stream.of(source.getHeaders(), source.getBody())
                    .filter(mappings -> mappings != null)
                    .flatMap(List::stream)
                    .map(mapping -> {
                        if (mapping == null || mapping.getDestination() == null) {
                            throw new IllegalArgumentException("Missing source destination in token schema " + name);
                        }
                        return VariableResolver.extractDestinationVariable(mapping.getDestination());
                    })
                    .anyMatch(inputs::contains);
            if (carriesState) {
                throw new IllegalArgumentException("Caller-dependent token schema " + name
                        + " cannot reuse a provider response variable in its next request");
            }
        }
        logger.warn("Token schema {} references {}. Each request calls the provider regardless of tokenTtl.",
                name, caller.get());
    }

    private void setPathAuthMappings(Map<String, AuthType> pathAuthMappings) {
        this.pathAuthMappings = pathAuthMappings != null ? pathAuthMappings : new HashMap<>();
    }

    @SuppressWarnings("unchecked")
    private void setConfigData() {
        var object = this.mappedConfig.get(ENABLED_FIELD);
        if (object instanceof Boolean enabledValue) {
            this.enabled = enabledValue;
        }

        object = this.mappedConfig.get(PROXY_HOST);
        if (object instanceof String host) {
            this.proxyHost = host;
        }

        object = this.mappedConfig.get(PROXY_PORT);
        if (object instanceof Integer port) {
            this.proxyPort = port;
        }

        object = this.mappedConfig.get(ENABLE_HTTP2);
        if (object instanceof Boolean val) {
            this.enableHttp2 = val;
        }

        object = this.mappedConfig.get(MODULE_MASKS);
        if (object instanceof List && !((List<?>) object).isEmpty() && ((List<?>) object).getFirst() instanceof String) {
            setModuleMasks((List<String>) object);
        }

        if (this.mappedConfig.get(TOKEN_SCHEMA) != null) {
            final var rawTokenSchemas = this.mappedConfig.get(TOKEN_SCHEMA);
            if (rawTokenSchemas instanceof Map) {
                final var converted = Config.getInstance().getMapper().convertValue(rawTokenSchemas, new TypeReference<Map<String, TokenSchema>>() {});
                setTokenSchemas(converted);
            }
        }

        // Load client mappings
        object = this.mappedConfig.get(CLIENT_MAPPINGS);
        if (object instanceof Map) {
            this.clientMappings = (Map<String, String>) object;
        }

        // Load path auth mappings
        object = this.mappedConfig.get(PATH_AUTH_MAPPINGS);
        this.setPathAuthMappingsFromConfig(object);

        // Load default auth type
        object = this.mappedConfig.get(DEFAULT_AUTH_TYPE);
        if (object != null) {
            this.defaultAuthType = this.parseAuthType(object);
        }
    }

    private void setPathAuthMappingsFromConfig(final Object value) {
        if (value instanceof Map) {
            final var pathMappings = new LinkedHashMap<String, AuthType>();
            for (final var entry : ((Map<String, Object>) value).entrySet()) {
                final var prefix = entry.getKey();
                if (prefix == null || prefix.isBlank()) {
                    logger.warn("Skipping blank prefix in pathAuthMappings. Use '/' to match all paths.");
                    continue;
                }
                final var authType = parseAuthType(entry.getValue());
                if (authType != null) {
                    addPathMapping(pathMappings, prefix, authType);
                } else if (entry.getValue() instanceof String) {
                    logger.warn("Skipping blank auth type for path {}", prefix);
                }
            }
            setPathAuthMappings(pathMappings);
        }
    }

    private static final class PathPrefixException extends IllegalArgumentException {
        private PathPrefixException(String message) {
            super(message.replace('\r', ' ').replace('\n', ' '));
        }
    }

    private void addPathMapping(Map<String, AuthType> mappings, String prefix, AuthType authType) {
        String normalized = PathPolicy.normalizePath(prefix);
        if (normalized.isBlank()) {
            if (enabled) {
                throw new PathPrefixException("Empty pathAuthMappings prefix after normalization");
            }
            return;
        }
        if (mappings.putIfAbsent(normalized, authType) != null && enabled) {
            throw new PathPrefixException("Duplicate pathAuthMappings prefix after normalization: " + normalized);
        }
    }

    private AuthType parseAuthType(final Object value) throws IllegalArgumentException {
        if (value instanceof AuthType auth) {
            return auth;
        }

        if (value instanceof String authStr && !authStr.isBlank()) {
            return AuthType.valueOf(authStr.strip().toUpperCase(Locale.ROOT));
        }

        return null;
    }

    // Avoid the native-image primitive field-handle path; retain primitive coercion.
    @JsonSetter(ENABLED_FIELD)
    private void setEnabled(boolean value) {
        this.enabled = value;
    }

    // Avoid the native-image primitive field-handle path; retain primitive coercion.
    @JsonSetter(ENABLE_HTTP2)
    private void setEnableHttp2(boolean value) {
        this.enableHttp2 = value;
    }
}
