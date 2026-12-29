package com.networknt.router.middleware;

import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import com.networknt.config.schema.BooleanField;
import com.networknt.config.schema.ConfigSchema;
import com.networknt.config.schema.MapField;
import com.networknt.config.schema.OutputFormat;
import com.networknt.handler.config.HandlerUtils;
import com.networknt.server.ModuleRegistry;
import com.networknt.utility.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * create the config class to enable loading from the config-server. With this class, it allows
 * the mapping from the path to the serviceId to be defined as a string. And also a map in YAML.
 *
 * @author Steve Hu
 */
@ConfigSchema(
        configKey = "serviceDict",
        configName = "serviceDict",
        configDescription = "Service dict configuration",
        outputFormats = {OutputFormat.JSON_SCHEMA, OutputFormat.YAML, OutputFormat.CLOUD}
)
public class ServiceDictConfig {
    private static final Logger logger = LoggerFactory.getLogger(ServiceDictConfig.class);
    public static final String CONFIG_NAME = "serviceDict";

    // keys in the config file
    private static final String ENABLED = "enabled";
    private static final String MAPPING = "mapping";

    // variables
    private Map<String, Object> mappedConfig;

    @BooleanField(
            configFieldName = ENABLED,
            externalizedKeyName = ENABLED,
            defaultValue = "true",
            description = "indicate if ServiceDictHandler is enabled or not"
    )
    private boolean enabled;

    @MapField(
            configFieldName = MAPPING,
            externalizedKeyName = MAPPING,
            description = "mapping from 'pathPrefix@requestMethod' to serviceIds\n" +
            "The following are examples in values.yml\n" +
            "  /v1/address@get: party.address-1.0.0\n" +
            "  /v2/address@get: party.address-2.0.0\n" +
            "  /v1/contact@post: party.contact-1.0.0",
            valueType = String.class
    )
    private Map<String, String> mapping;

    // the config object
    private Config config;
    private static volatile ServiceDictConfig instance;

    private ServiceDictConfig() {
        this(CONFIG_NAME);
    }

    private ServiceDictConfig(String configName) {
        config = Config.getInstance();
        mappedConfig = config.getJsonMapConfig(configName);
        setMap();
        setConfigData();
    }

    public static ServiceDictConfig load() {
        return load(CONFIG_NAME);
    }

    public static ServiceDictConfig load(String configName) {
        if (CONFIG_NAME.equals(configName)) {
            Map<String, Object> mappedConfig = Config.getInstance().getJsonMapConfig(configName);
            if (instance != null && instance.getMappedConfig() == mappedConfig) {
                return instance;
            }
            synchronized (ServiceDictConfig.class) {
                mappedConfig = Config.getInstance().getJsonMapConfig(configName);
                if (instance != null && instance.getMappedConfig() == mappedConfig) {
                    return instance;
                }
                instance = new ServiceDictConfig(configName);
                ModuleRegistry.registerModule(configName, ServiceDictConfig.class.getName(), Config.getNoneDecryptedInstance().getJsonMapConfigNoCache(configName), null);
                return instance;
            }
        }
        return new ServiceDictConfig(configName);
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
        Map<String, String> rawMapping;
        if(mappedConfig.get(MAPPING) != null) {
            if(mappedConfig.get(MAPPING) instanceof String) {
                String s = (String)mappedConfig.get(MAPPING);
                s = s.trim();
                if(logger.isTraceEnabled()) logger.trace("s = " + s);
                if(s.startsWith("{")) {
                    // json map
                    try {
                        rawMapping = Config.getInstance().getMapper().readValue(s, Map.class);
                    } catch (IOException e) {
                        throw new ConfigException("Invalid JSON in serviceDict mapping: " + e.getMessage());
                    }
                } else {
                    // Normalize before insertion so duplicates retain their first position and last value.
                    Map<String, String> map = new LinkedHashMap<>();
                    for(String keyValue : s.split(" *& *")) {
                        String[] pairs = keyValue.split(" *= *", 2);
                        map.put(HandlerUtils.toInternalKey(pairs[0]), pairs.length == 1 ? "" : pairs[1]);
                    }
                    mapping = Collections.unmodifiableMap(map);
                    return;
                }
            } else if (mappedConfig.get(MAPPING) instanceof Map) {
                rawMapping = (Map<String, String>) mappedConfig.get(MAPPING);
            } else {
                throw new ConfigException("serviceDict mapping must be a string or map");
            }
            // Prefix lookup stops at the first match, so preserve configuration order.
            mapping = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry : rawMapping.entrySet()) {
                mapping.put(HandlerUtils.toInternalKey(entry.getKey()), entry.getValue());
            }
            mapping = Collections.unmodifiableMap(mapping);
        }
    }

    private void setConfigData() {
        Object object = getMappedConfig().get(ENABLED);
        if(object != null) enabled = Config.loadBooleanValue(ENABLED, object);
    }
}
