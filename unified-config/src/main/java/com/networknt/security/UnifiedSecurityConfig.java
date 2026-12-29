package com.networknt.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.networknt.utility.PathPolicy;
import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import com.networknt.config.schema.ArrayField;
import com.networknt.config.schema.BooleanField;
import com.networknt.config.schema.ConfigSchema;
import com.networknt.config.schema.OutputFormat;
import com.networknt.server.ModuleRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

@ConfigSchema(
        configKey = "unified-security",
        configName = "unified-security",
        configDescription = "Unified security configuration.",
        outputFormats = {OutputFormat.JSON_SCHEMA, OutputFormat.YAML, OutputFormat.CLOUD}
)
public class UnifiedSecurityConfig {
    private static final Logger logger = LoggerFactory.getLogger(UnifiedSecurityConfig.class);
    public static final String CONFIG_NAME = "unified-security";
    public static final String ENABLED = "enabled";
    public static final String ANONYMOUS_PREFIXES = "anonymousPrefixes";
    public static final String PATH_PREFIX_AUTHS = "pathPrefixAuths";
    public static final String PREFIX = "prefix";
    public static final String BASIC = "basic";
    public static final String JWT = "jwt";
    public static final String SJWT = "sjwt";
    public static final String SWT = "swt";
    public static final String APIKEY = "apikey";
    public static final String HMAC_PROFILE = "hmacProfile";
    public static final String JWK_SERVICE_IDS = "jwkServiceIds";
    public static final String SJWK_SERVICE_IDS = "sjwkServiceIds";
    public static final String SWT_SERVICE_IDS = "swtServiceIds";
    public static final String SWT_HEADER_SERVICE_ID = "swtHeaderServiceId";

    @BooleanField(
            configFieldName = ENABLED,
            externalizedKeyName = ENABLED,
            defaultValue = "true",
            description = "indicate if this handler is enabled. By default, it will be enabled if it is injected into the\n" +
                          "request/response chain in the handler.yml configuration."
    )
    boolean enabled;

    @ArrayField(
            configFieldName = ANONYMOUS_PREFIXES,
            externalizedKeyName = ANONYMOUS_PREFIXES,
            items = String.class,
            description = "Anonymous prefixes bypass authentication and match whole path segments. /health covers /health/live\n" +
                          "but does not cover /healthcare. Empty entries are ignored. A trailing slash matches descendants.\n" +
                          "pathPrefixAuths also matches whole segments in configuration order. Use a JSON array, comma-separated string or YAML list."
    )
    List<String> anonymousPrefixes;

    @ArrayField(
            configFieldName = PATH_PREFIX_AUTHS,
            externalizedKeyName = PATH_PREFIX_AUTHS,
            items = UnifiedPathPrefixAuth.class,
            description =
                    "String format with comma separator\n" +
                    "/v1/pets,/v1/cats,/v1/dogs\n" +
                    "JSON format as a string\n" +
                    "[\"/v1/pets\", \"/v1/dogs\", \"/v1/cats\"]\n" +
                    "YAML format\n" +
                    "  - /v1/pets\n" +
                    "  - /v1/dogs\n" +
                    "  - /v1/cats\n" +
                    "format as a string for config server.\n" +
                    "[{\"prefix\":\"/salesforce\",\"basic\":true,\"jwt\":true,\"jwkServiceIds\":\"com.networknt.petstore-1.0.0, com.networknt.market-1.0.0\"},{\"prefix\":\"/blackrock\",\"basic\":true,\"jwt\":true,\"jwkServiceIds\":[\"com.networknt.petstore-1.0.0\",\"com.networknt.market-1.0.0\"]}]\n" +
                    "format with YAML for readability\n" +
                    "   path prefix security configuration.\n" +
                    "   - prefix: /salesforce\n" +
                    "     # indicate if the basic auth is enabled for this path prefix\n" +
                    "     basic: true\n" +
                    "     # indicate if the jwt token verification is enabled for this path prefix\n" +
                    "     jwt: true\n" +
                    "     # indicate if the simple jwt (jwt token without scopes) is used. The UnifiedSecurityHandler will pre-parse the jwt token if this is true to\n" +
                    "     # make decision which verifier will be invoked. If this is false, the UnifiedSecurityHandler will invoke the JwtVerifier to verify the jwt token.\n" +
                    "     sjwt: true\n" +
                    "     # API keys are ignored when basic, jwt, sjwt or swt is enabled. Authorization is then required.\n" +
                    "     apikey: false\n" +
                    "     # if jwt is true and there are two or more jwk servers for the path prefix, then list all the\n" +
                    "     # serviceIds for jwk in client.yml for the jwt token\n" +
                    "     jwkServiceIds: service1,service2\n" +
                    "     # if sjwt is true and there are two or more jwk servers for the path prefix, then list all the\n" +
                    "     # serviceIds for jwk in client.yml for the sjwt token\n" +
                    "     sjwkServiceIds: service1,service2\n" +
                    "     # if swt is true and there are two or more introspection servers for the path prefix, then list all the\n" +
                    "     # serviceIds for swt in client.yml for the swt token\n" +
                    "     swtServiceIds: service1,service2\n" +
                    "     # With multipleAuthServers enabled, only this service receives SWT client credentials from headers.\n" +
                    "     # Omit this field to use configured credentials for all services in a multi-service list.\n" +
                    "     swtHeaderServiceId: service2"
    )
    List<UnifiedPathPrefixAuth> pathPrefixAuths;

    private static volatile UnifiedSecurityConfig instance;
    private final Config config;
    private final Map<String, Object> mappedConfig;

    private UnifiedSecurityConfig() {
        this(CONFIG_NAME);
    }

    /**
     * Please note that this constructor is only for testing to load different config files
     * to test different configurations.
     * @param configName String
     */
    private UnifiedSecurityConfig(String configName) {
        config = Config.getInstance();
        mappedConfig = config.getJsonMapConfig(configName);
        if (mappedConfig != null) {
            setConfigData();
            setConfigList();
            validateHmacRules();
        }
    }

    public static UnifiedSecurityConfig load() {
        return load(CONFIG_NAME);
    }

    public static UnifiedSecurityConfig load(String configName) {
        if (CONFIG_NAME.equals(configName)) {
            Map<String, Object> mappedConfig = Config.getInstance().getJsonMapConfig(configName);
            if (instance != null && instance.getMappedConfig() == mappedConfig) {
                return instance;
            }
            synchronized (UnifiedSecurityConfig.class) {
                if (instance != null && instance.getMappedConfig() == mappedConfig) {
                    return instance;
                }
                instance = new UnifiedSecurityConfig(configName);
                ModuleRegistry.registerModule(CONFIG_NAME, UnifiedSecurityConfig.class.getName(), Config.getNoneDecryptedInstance().getJsonMapConfigNoCache(CONFIG_NAME), null);
                return instance;
            }
        }
        return new UnifiedSecurityConfig(configName);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** Anonymous prefixes match whole path segments. A trailing slash already supplies the boundary. */
    public boolean isAnonymousPath(String path) {
        if (anonymousPrefixes == null) return false;
        for (String prefix : anonymousPrefixes) {
            if (matchesPathPrefix(path, prefix)) return true;
        }
        return false;
    }

    /** Match an exact path or a descendant, preserving the boundary supplied by a trailing slash. */
    public static boolean matchesPathPrefix(String path, String prefix) {
        return PathPolicy.matchesPathPrefix(path, prefix);
    }

    /** Check both configured and normalized paths so validation covers either routing view. */
    public static boolean prefixesOverlap(String first, String second) {
        if (matchesPathPrefix(first, second) || matchesPathPrefix(second, first)) return true;
        String left = PathPolicy.normalizePath(first);
        String right = PathPolicy.normalizePath(second);
        return matchesPathPrefix(left, right) || matchesPathPrefix(right, left);
    }

    /** A standalone key policy cannot replace an Authorization or HMAC requirement. */
    public static boolean isApiKeyOnly(UnifiedPathPrefixAuth rule) {
        return rule.isApikey() && rule.getHmacProfile() == null && !requiresAuthorization(rule);
    }

    public static boolean requiresAuthorization(UnifiedPathPrefixAuth rule) {
        return rule.isBasic() || rule.isJwt() || rule.isSjwt() || rule.isSwt();
    }

    private static void validateKeyPrefix(UnifiedPathPrefixAuth rule, int index) {
        String prefix = rule.getPrefix();
        if (rule.isApikey() && requiresAuthorization(rule)) {
            logger.warn("Ignoring apikey for pathPrefixAuths[{}] because Basic, JWT, simple JWT or SWT requires Authorization", index);
        }
        if (isApiKeyOnly(rule) && (prefix == null || !prefix.equals(PathPolicy.normalizePath(prefix)))) {
            throw new ConfigException(PATH_PREFIX_AUTHS + "[" + index + "].prefix must be canonical for an API-key-only rule.");
        }
    }

    /** Anonymous and HMAC paths must be disjoint regardless of which prefix is more specific. */
    public void validateAnonymousOverlap(String protectedPrefix, String rulePath) {
        if (anonymousPrefixes == null) return;
        for (String anonymous : anonymousPrefixes) {
            if (prefixesOverlap(anonymous, protectedPrefix)) {
                throw new ConfigException(rulePath + " overlaps anonymous prefix " + anonymous + '.');
            }
        }
    }

    public List<String> getAnonymousPrefixes() {
        return anonymousPrefixes;
    }

    public void setAnonymousPrefixes(List<String> anonymousPrefixes) {
        this.anonymousPrefixes = anonymousPrefixes;
    }

    public List<UnifiedPathPrefixAuth> getPathPrefixAuths() {
        return pathPrefixAuths;
    }

    public void setPathPrefixAuths(List<UnifiedPathPrefixAuth> pathPrefixAuths) {
        if (pathPrefixAuths != null) {
            for (int i = 0; i < pathPrefixAuths.size(); i++) {
                validateKeyPrefix(pathPrefixAuths.get(i), i);
            }
        }
        this.pathPrefixAuths = pathPrefixAuths;
    }

    public Map<String, Object> getMappedConfig() {
        return mappedConfig;
    }

    Config getConfig() {
        return config;
    }

    private void setConfigData() {
        Object object = mappedConfig.get(ENABLED);
        if(object != null) {
            if(object instanceof String) {
                enabled = Boolean.parseBoolean((String)object);
            } else if (object instanceof Boolean) {
                enabled = (Boolean) object;
            } else {
                throw new ConfigException("enabled must be a boolean value.");
            }
        }
    }

    private void setConfigList() {
        // anonymous prefixes
        if (mappedConfig != null && mappedConfig.get(ANONYMOUS_PREFIXES) != null) {
            Object object = mappedConfig.get(ANONYMOUS_PREFIXES);
            anonymousPrefixes = new ArrayList<>();
            if(object instanceof String) {
                String s = (String)object;
                s = s.trim();
                if(logger.isTraceEnabled()) logger.trace("s = " + s);
                if(s.startsWith("[")) {
                    // json format
                    try {
                        anonymousPrefixes = Config.getInstance().getMapper().readValue(s, new TypeReference<List<String>>() {});
                    } catch (Exception e) {
                        logger.error("could not parse the anonymousPrefixes json with a list of strings.", e);
                        throw new ConfigException("could not parse the anonymousPrefixes json with a list of strings.");
                    }
                } else {
                    // comma separated
                    anonymousPrefixes = Arrays.asList(s.split("\\s*,\\s*"));
                }
            } else if (object instanceof List) {
                List prefixes = (List)object;
                prefixes.forEach(item -> {
                    anonymousPrefixes.add((String)item);
                });
            } else {
                throw new ConfigException("anonymousPrefixes must be a string or a list of strings.");
            }
        }

        // path prefix auth mapping
        if (mappedConfig.get(PATH_PREFIX_AUTHS) != null) {
            Object object = mappedConfig.get(PATH_PREFIX_AUTHS);
            pathPrefixAuths = new ArrayList<>();
            if(object instanceof String) {
                String s = (String)object;
                s = s.trim();
                if(logger.isTraceEnabled()) logger.trace("pathPrefixAuth s = " + s);
                if(s.startsWith("[")) {
                    // json format
                    List<Map<String, Object>> values;
                    try {
                        values = Config.getInstance().getMapper().readValue(s, new TypeReference<>() {});
                    } catch (Exception e) {
                        logger.error("could not parse the pathPrefixAuths json with a list of string and object.", e);
                        throw new ConfigException("could not parse the pathPrefixAuths json with a list of string and object.");
                    }
                    pathPrefixAuths = populatePathPrefixAuths(values);
                } else {
                    throw new ConfigException("pathPrefixAuths must be a list of string object map.");
                }
            } else if (object instanceof List) {
                // the object is a list of map, we need convert it to PathPrefixAuth object.
                pathPrefixAuths = populatePathPrefixAuths((List<Map<String, Object>>)object);
            } else {
                throw new ConfigException("pathPrefixAuth must be a list of string object map.");
            }
        }
    }

    private static void setSwtHeaderServiceId(UnifiedPathPrefixAuth rule, Object value, int index) {
        if (value == null) return;
        List<String> ids = rule.getSwtServiceIds();
        if (!(value instanceof String id) || id.isBlank() || ids == null || !ids.contains(id.strip())) {
            throw new ConfigException(PATH_PREFIX_AUTHS + "[" + index + "]." + SWT_HEADER_SERVICE_ID
                    + " must name a service in " + SWT_SERVICE_IDS + ".");
        }
        rule.setSwtHeaderServiceId(id.strip());
    }

    private static List<String> parseServiceIds(Object setting, String name) {
        if (setting instanceof String text) {
            String ids = text.trim();
            try {
                setting = ids.startsWith("[")
                        ? Config.getInstance().getMapper().readValue(ids, new TypeReference<List<String>>() {})
                        : Arrays.asList(ids.split(","));
            } catch (Exception _) {
                throw new ConfigException("Could not parse " + name + " as a list of strings.");
            }
        }
        if (setting instanceof List<?> ids && ids.stream().allMatch(String.class::isInstance)) {
            return ids.stream().map(String.class::cast).map(String::trim).filter(id -> !id.isEmpty()).toList();
        }
        throw new ConfigException(name + " must be a list of strings.");
    }

    public static List<UnifiedPathPrefixAuth> populatePathPrefixAuths(List<Map<String, Object>> values) {
        List<UnifiedPathPrefixAuth> pathPrefixAuths = new ArrayList<>();
        for (int index = 0; index < values.size(); index++) {
            Map<String, Object> value = values.get(index);
            if (value == null || !(value.get(PREFIX) instanceof String prefix)) {
                String hint = value != null && value.containsKey("pathPrefix") ? " Use 'prefix' instead of 'pathPrefix'." : "";
                throw new ConfigException(PATH_PREFIX_AUTHS + "[" + index + "].prefix is required and must be a string." + hint);
            }
            if (prefix.isBlank()) {
                if (value.get(HMAC_PROFILE) != null) {
                    throw new ConfigException(PATH_PREFIX_AUTHS + "[" + index + "].prefix must not be blank for an HMAC rule.");
                }
                logger.warn("Ignoring blank pathPrefixAuths[{}].prefix", index);
                continue;
            }
            UnifiedPathPrefixAuth unifiedPathPrefixAuth = new UnifiedPathPrefixAuth();
            unifiedPathPrefixAuth.sourceIndex = index;
            unifiedPathPrefixAuth.setPrefix(prefix);
            unifiedPathPrefixAuth.setBasic(value.get(BASIC) == null ? false : (Boolean)value.get(BASIC));
            unifiedPathPrefixAuth.setJwt(value.get(JWT) == null ? false : (Boolean)value.get(JWT));
            unifiedPathPrefixAuth.setSjwt(value.get(SJWT) == null ? false : (Boolean)value.get(SJWT));
            unifiedPathPrefixAuth.setSwt(value.get(SWT) == null ? false : (Boolean)value.get(SWT));
            unifiedPathPrefixAuth.setApikey(value.get(APIKEY) == null ? false : (Boolean)value.get(APIKEY));
            Object hmacProfile = value.get(HMAC_PROFILE);
            if (hmacProfile != null && !(hmacProfile instanceof String))
                throw new ConfigException(PATH_PREFIX_AUTHS + "[" + index + "]." + HMAC_PROFILE + " must be a string value.");
            unifiedPathPrefixAuth.setHmacProfile((String) hmacProfile);
            if (value.get(JWK_SERVICE_IDS) != null) {
                unifiedPathPrefixAuth.setJwkServiceIds(parseServiceIds(value.get(JWK_SERVICE_IDS), JWK_SERVICE_IDS));
            }
            if (value.get(SJWK_SERVICE_IDS) != null) {
                unifiedPathPrefixAuth.setSjwkServiceIds(parseServiceIds(value.get(SJWK_SERVICE_IDS), SJWK_SERVICE_IDS));
            }
            if (value.get(SWT_SERVICE_IDS) != null) {
                unifiedPathPrefixAuth.setSwtServiceIds(parseServiceIds(value.get(SWT_SERVICE_IDS), SWT_SERVICE_IDS));
            }
            setSwtHeaderServiceId(unifiedPathPrefixAuth, value.get(SWT_HEADER_SERVICE_ID), index);
            validateKeyPrefix(unifiedPathPrefixAuth, index);
            pathPrefixAuths.add(unifiedPathPrefixAuth);
        }
        return pathPrefixAuths;
    }

    /**
     * Validate HMAC-specific route structure in Unified Security itself. This
     * must not depend on the optional HMAC interceptor or handler being wired,
     * otherwise an anonymous or shadowed route could bypass the evidence check.
     */
    private void validateHmacRules() {
        if (pathPrefixAuths == null) return;
        for (int index = 0; index < pathPrefixAuths.size(); index++) {
            UnifiedPathPrefixAuth rule = pathPrefixAuths.get(index);
            String profile = rule.getHmacProfile();
            if (profile == null) continue;
            String path = PATH_PREFIX_AUTHS + '[' + rule.sourceIndexOr(index) + ']';
            if (profile.isBlank())
                throw new ConfigException(path + ".hmacProfile must not be blank.");
            if (rule.getPrefix() == null || rule.getPrefix().isBlank())
                throw new ConfigException(path + ".prefix must not be blank for an HMAC rule.");
            if (rule.isBasic() || rule.isSjwt() || rule.isSwt())
                throw new ConfigException(path + " combines HMAC with an unsupported authentication factor.");
            if (rule.isJwt() && rule.isApikey())
                throw new ConfigException(path + " cannot combine HMAC with both JWT and API key.");

            for (int earlier = 0; earlier < index; earlier++) {
                String earlierPrefix = pathPrefixAuths.get(earlier).getPrefix();
                if (prefixesOverlap(rule.getPrefix(), earlierPrefix))
                    throw new ConfigException(path + " is shadowed by earlier prefix " + earlierPrefix + '.');
            }
            validateAnonymousOverlap(rule.getPrefix(), path);
        }
    }
}
