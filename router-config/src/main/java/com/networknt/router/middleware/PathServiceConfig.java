package com.networknt.router.middleware;

import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import com.networknt.config.schema.BooleanField;
import com.networknt.config.schema.ConfigSchema;
import com.networknt.config.schema.MapField;
import com.networknt.config.schema.OutputFormat;
import com.networknt.server.ModuleRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * create the config class to enable loading from the config-server. With this class, it allows
 * the mapping from the path to the serviceId to be defined as a string. And also a map in YAML.
 *
 * @author Steve Hu
 */
@ConfigSchema(
        configKey = "pathService",
        configName = "pathService",
        configDescription = "Path service configuration",
        outputFormats = {OutputFormat.JSON_SCHEMA, OutputFormat.YAML, OutputFormat.CLOUD}
)
public class PathServiceConfig {
    private static final Logger logger = LoggerFactory.getLogger(PathServiceConfig.class);
    public static final String CONFIG_NAME = "pathService";

    // keys in the config file
    private static final String ENABLED = "enabled";
    private static final String MAPPING = "mapping";

    // variables
    private Map<String, Object> mappedConfig;

    @BooleanField(
            configFieldName = ENABLED,
            externalizedKeyName = ENABLED,
            defaultValue = "true",
            description = "indicate if PathServiceHandler is enabled or not"
    )
    private boolean enabled;

    @MapField(
        configFieldName = MAPPING,
        externalizedKeyName = MAPPING,
        description = "mapping from request endpoints to serviceIds.\n" +
                "The following are examples in the values.yml\n" +
                "  /v1/address/{id}@get: party.address-1.0.0\n" +
                "  /v2/address@get: party.address-2.0.0\n" +
                "  /v1/contact@post: party.contact-1.0.0",
        valueType = String.class
    )
    private Map<String, String> mapping;


    // the config object
    private Config config;
    private static volatile PathServiceConfig instance;

    private PathServiceConfig() {
        this(CONFIG_NAME);
    }

    private PathServiceConfig(String configName) {
        config = Config.getInstance();
        mappedConfig = config.getJsonMapConfig(configName);
        setMap();
        setConfigData();
    }

    public static PathServiceConfig load() {
        return load(CONFIG_NAME);
    }

    public static PathServiceConfig load(String configName) {
        if (CONFIG_NAME.equals(configName)) {
            Map<String, Object> mappedConfig = Config.getInstance().getJsonMapConfig(configName);
            if (instance != null && instance.getMappedConfig() == mappedConfig) {
                return instance;
            }
            synchronized (PathServiceConfig.class) {
                mappedConfig = Config.getInstance().getJsonMapConfig(configName);
                if (instance != null && instance.getMappedConfig() == mappedConfig) {
                    return instance;
                }
                instance = new PathServiceConfig(configName);
                ModuleRegistry.registerModule(configName, PathServiceConfig.class.getName(), Config.getNoneDecryptedInstance().getJsonMapConfigNoCache(configName), null);
                return instance;
            }
        }
        return new PathServiceConfig(configName);
    }

    public Map<String, String> getMapping() {
        return mapping;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Map<String, Object> getMappedConfig() {
        return mappedConfig;
    }

    Config getConfig() {
        return config;
    }

    private void setMap() {
        if(mappedConfig.get(MAPPING) != null) {
            if(mappedConfig.get(MAPPING) instanceof String) {
                String s = (String)mappedConfig.get(MAPPING);
                s = s.trim();
                if(logger.isTraceEnabled()) logger.trace("s = " + s);
                if(s.startsWith("{")) {
                    // json map
                    try {
                        mapping = Config.getInstance().getMapper().readValue(s, Map.class);
                    } catch (IOException e) {
                        throw new ConfigException("Invalid JSON in " + CONFIG_NAME + " mapping: " + e.getMessage());
                    }
                } else {
                    Map<String, String> map = new LinkedHashMap<>();
                    for(String keyValue : s.split(" *& *")) {
                        String[] pairs = keyValue.split(" *= *", 2);
                        map.put(pairs[0], pairs.length == 1 ? "" : pairs[1]);
                    }
                    mapping = map;
                }
            } else if (mappedConfig.get(MAPPING) instanceof Map) {
                mapping = (Map<String, String>) mappedConfig.get(MAPPING);
            } else {
                throw new ConfigException(CONFIG_NAME + " mapping must be a string or map");
            }
        }
    }

    private void setConfigData() {
        Object object = getMappedConfig().get(ENABLED);
        if(object != null) enabled = Config.loadBooleanValue(ENABLED, object);
    }
}
