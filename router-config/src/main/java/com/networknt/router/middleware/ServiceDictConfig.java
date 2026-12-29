package com.networknt.router.middleware;

import com.fasterxml.jackson.annotation.JsonAnySetter;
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
        Object value = mappedConfig.get(MAPPING);
        if (value == null) return;

        Routes routes;
        if (value instanceof String mappingString) {
            String s = mappingString.trim();
            if (logger.isTraceEnabled()) logger.trace("s = " + s);
            if (s.startsWith("{")) {
                try {
                    routes = Config.getInstance().getMapper().readValue(s, Routes.class);
                } catch (IOException e) {
                    throw new ConfigException("Invalid JSON in serviceDict mapping: " + e.getMessage());
                }
            } else {
                routes = new Routes();
                for (String keyValue : s.split(" *& *")) {
                    String[] pairs = keyValue.split(" *= *", 2);
                    routes.put(pairs[0], pairs.length == 1 ? "" : pairs[1]);
                }
            }
        } else if (value instanceof Map) {
            routes = new Routes();
            ((Map<String, ?>) value).forEach(routes::put);
        } else {
            throw new ConfigException("serviceDict mapping must be a string or map");
        }
        mapping = Collections.unmodifiableMap(routes.entries);
    }

    private static final class Routes {
        private final Map<String, String> entries = new LinkedHashMap<>();

        // Receive each JSON property before a raw map can collapse repeated keys.
        // Normalized duplicates keep their first prefix position and last service ID.
        @JsonAnySetter
        public void put(String key, Object serviceId) {
            if (serviceId != null && !(serviceId instanceof String)) {
                throw new ConfigException("serviceDict service ID must be a string");
            }
            entries.put(HandlerUtils.toInternalKey(key), (String) serviceId);
        }
    }

    private void setConfigData() {
        Object object = getMappedConfig().get(ENABLED);
        if(object != null) enabled = Config.loadBooleanValue(ENABLED, object);
    }
}
