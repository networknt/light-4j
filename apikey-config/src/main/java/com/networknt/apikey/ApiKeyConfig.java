package com.networknt.apikey;

import com.fasterxml.jackson.core.type.TypeReference;
import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import com.networknt.config.schema.ArrayField;
import com.networknt.config.schema.BooleanField;
import com.networknt.config.schema.ConfigSchema;
import com.networknt.config.schema.OutputFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.networknt.server.ModuleRegistry;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@ConfigSchema(
        configKey = "apikey",
        configName = "apikey",
        configDescription = "ApiKey Authentication Security Configuration for light-4j",
        outputFormats = {
                OutputFormat.JSON_SCHEMA,
                OutputFormat.YAML,
                OutputFormat.CLOUD
        }
)
public class ApiKeyConfig {
    private static final Logger logger = LoggerFactory.getLogger(ApiKeyConfig.class);

    public static final String CONFIG_NAME = "apikey";
    public static final String ENABLED = "enabled";
    public static final String HASH_ENABLED = "hashEnabled";
    public static final String PATH_PREFIX = "pathPrefix";
    public static final String HEADER_NAME = "headerName";
    public static final String API_KEY = "apiKey";
    public static final String PATH_PREFIX_AUTHS = "pathPrefixAuths";

    @BooleanField(
            configFieldName = ENABLED,
            externalizedKeyName = ENABLED,
            defaultValue = "true",
            description = "Enable ApiKey Authentication Handler, default is false."
    )
    boolean enabled;

    @BooleanField(
            configFieldName = HASH_ENABLED,
            externalizedKeyName = HASH_ENABLED,
            defaultValue = "false",
            description = """
                          If API key hash is enabled. The API key will be hashed with PBKDF2WithHmacSHA1 before it is
                          stored in the config file. It is more secure than put the encrypted key into the config file.
                          The default value is false. If you want to enable it, you need to use the following repo
                          https://github.com/networknt/light-hash command line tool to hash the clear text key."""
    )
    boolean hashEnabled;

    @ArrayField(
            configFieldName = PATH_PREFIX_AUTHS,
            externalizedKeyName = PATH_PREFIX_AUTHS,
            items = ApiKey.class,
            description = """
                    Each entry requires a pathPrefix starting with /, a headerName and an apiKey.
                    Matching normalizes separators and removes path parameters without rewriting the configured prefix.
                    Use identical prefix spelling for multiple keys on one path. Conflicting spellings are rejected when enabled.
                    A key grants access to whole path segments. /orders covers /orders and /orders/1 but excludes /orders-admin.
                    A trailing slash matches descendants only. Use / for all absolute paths.
                    Standalone mode denies partial matches unless another matching entry grants access.
                    """
    )
    List<ApiKey> pathPrefixAuths;


    private final Map<String, Object> mappedConfig;
    private record CachedConfig(Map<String, Object> source, ApiKeyConfig active) {}
    private static volatile CachedConfig cached;

    private ApiKeyConfig(Map<String, Object> source) {
        mappedConfig = source;
        setConfigData();
    }

    public static ApiKeyConfig load() {
        return load(CONFIG_NAME);
    }

    public static ApiKeyConfig load(String configName) {
        var source = Config.getInstance().getJsonMapConfig(configName);
        if (!CONFIG_NAME.equals(configName)) return new ApiKeyConfig(source);
        var current = cached;
        return current != null && current.source() == source ? current.active() : reload();
    }

    private static synchronized ApiKeyConfig reload() {
        var source = Config.getInstance().getJsonMapConfig(CONFIG_NAME);
        var current = cached;
        if (current != null && current.source() == source) return current.active();
        ApiKeyConfig next;
        try {
            next = new ApiKeyConfig(source);
        } catch (RuntimeException e) {
            if (current == null || !current.active().isEnabled()) throw e;
            // Remember the rejected source identity so subsequent requests do not retry or log it.
            logger.error("Rejected API key reload ({}). Keeping the active configuration.", e.getClass().getSimpleName());
            cached = new CachedConfig(source, current.active());
            return current.active();
        }
        List<String> masks = next.hashEnabled ? List.of() : List.of(API_KEY);
        ModuleRegistry.registerModule(CONFIG_NAME, ApiKeyConfig.class.getName(),
                Config.getNoneDecryptedInstance().getJsonMapConfigNoCache(CONFIG_NAME), masks);
        cached = new CachedConfig(source, next);
        return next;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        if (enabled && pathPrefixAuths != null) validateRules(pathPrefixAuths, true);
        this.enabled = enabled;
    }

    public boolean isHashEnabled() {
        return hashEnabled;
    }

    public void setHashEnabled(boolean hashEnabled) {
        this.hashEnabled = hashEnabled;
    }

    public List<ApiKey> getPathPrefixAuths() {
        return pathPrefixAuths;
    }

    public void setPathPrefixAuths(List<ApiKey> pathPrefixAuths) {
        if (pathPrefixAuths == null) {
            this.pathPrefixAuths = null;
            return;
        }
        validateRules(pathPrefixAuths, enabled);
        this.pathPrefixAuths = pathPrefixAuths.stream().map(ApiKey::copy).toList();
    }

    public Map<String, Object> getMappedConfig() {
        return mappedConfig;
    }



    private void setConfigData() {
        if (mappedConfig != null) {
            Object object = mappedConfig.get(ENABLED);
            if (object != null) enabled = Config.loadBooleanValue(ENABLED, object);
            object = mappedConfig.get(HASH_ENABLED);
            if (object != null) hashEnabled = Config.loadBooleanValue(HASH_ENABLED, object);
            setConfigList();
        }
    }

    private void setConfigList() {
        // path prefix auth mapping
        if (mappedConfig.get(PATH_PREFIX_AUTHS) != null) {
            Object object = mappedConfig.get(PATH_PREFIX_AUTHS);
            pathPrefixAuths = new ArrayList<>();
            switch (object) {
                case String jsonList -> {
                    jsonList = jsonList.trim();
                    if (jsonList.startsWith("[")) {
                        // json format
                        try {
                            List<Map<String, Object>> values = Config.getInstance().getMapper().readValue(jsonList, new TypeReference<>() {
                            });
                            pathPrefixAuths = populatePathPrefixAuths(values, enabled);
                        } catch (ConfigException e) {
                            throw e;
                        } catch (Exception e) {
                            throw new ConfigException("could not parse the pathPrefixAuth json with a list of string and object.");
                        }
                    } else {
                        throw new ConfigException("pathPrefixAuth must be a list of string object map.");
                    }
                }
                case List<?> authList when authList.stream().allMatch(item -> item instanceof Map<?, ?>) -> {
                    // the object is a list of map, we need convert it to PathPrefixAuth object.
                    @SuppressWarnings("unchecked") final var castAuthList = (List<Map<String, Object>>) authList;
                    pathPrefixAuths = populatePathPrefixAuths(castAuthList, enabled);
                }
                default -> throw new ConfigException("pathPrefixAuth must be a list of string object map.");
            }
        }
    }

    public static List<ApiKey> populatePathPrefixAuths(List<Map<String, Object>> values) {
        return populatePathPrefixAuths(values, true);
    }

    private static List<ApiKey> populatePathPrefixAuths(List<Map<String, Object>> values, boolean enabled) {
        List<ApiKey> pathPrefixAuths = new ArrayList<>();
        for (int index = 0; index < values.size(); index++) {
            Map<String, Object> value = values.get(index);
            if (value == null || !(value.get(PATH_PREFIX) instanceof String prefix)) {
                throw invalidPrefix(index);
            }
            ApiKey apiKey = new ApiKey();
            apiKey.setPathPrefix(prefix);
            apiKey.setHeaderName((String) value.get(HEADER_NAME));
            apiKey.setApiKey((String) value.get(API_KEY));
            pathPrefixAuths.add(apiKey);
        }
        validateRules(pathPrefixAuths, enabled);
        return pathPrefixAuths;
    }

    private static ConfigException invalidPrefix(int index) {
        return new ConfigException(PATH_PREFIX_AUTHS + "[" + index + "]." + PATH_PREFIX
                + " must be a string starting with /. Use / for all absolute paths.");
    }

    private static void validateRules(List<ApiKey> rules, boolean enabled) {
        Map<String, Integer> firstIndex = new HashMap<>();
        for (int index = 0; index < rules.size(); index++) {
            ApiKey rule = rules.get(index);
            if (rule == null || rule.getPathPrefix() == null || !rule.getPathPrefix().startsWith("/")) {
                throw invalidPrefix(index);
            }
            if (rule.getHeaderName() == null || rule.getHeaderName().isBlank()) {
                throw new ConfigException(PATH_PREFIX_AUTHS + "[" + index + "]." + HEADER_NAME + " is required.");
            }
            if (rule.getApiKey() == null || rule.getApiKey().isBlank()) {
                throw new ConfigException(PATH_PREFIX_AUTHS + "[" + index + "]." + API_KEY + " is required.");
            }
            if (enabled) checkPrefixCollision(rules, firstIndex, index);
        }
    }

    private static void checkPrefixCollision(List<ApiKey> rules, Map<String, Integer> firstIndex, int index) {
        ApiKey rule = rules.get(index);
        Integer first = firstIndex.putIfAbsent(rule.normalizedPathPrefix(), index);
        if (first != null && !rule.getPathPrefix().equals(rules.get(first).getPathPrefix())) {
            throw new ConfigException(PATH_PREFIX_AUTHS + "[" + index + "]." + PATH_PREFIX
                    + " normalizes to the same path as " + PATH_PREFIX_AUTHS + "[" + first + "]." + PATH_PREFIX
                    + ". Use identical prefixes for multiple keys on one path.");
        }
    }
}
