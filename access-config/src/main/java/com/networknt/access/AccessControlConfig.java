/*
 * Copyright (c) 2019 Network New Technologies Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.networknt.access;

import com.fasterxml.jackson.core.type.TypeReference;
import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import com.networknt.config.schema.*;
import com.networknt.server.ModuleRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * A config class for fine-grained access control for rest and hybrid frameworks.
 */
@ConfigSchema(
        configName = "access-control",
        configKey = "access-control",
        configDescription = """
                AccessControlHandler will be the last middleware handler before the proxy on the sidecar or the last
                one before the business handler to handle the fine-grained authorization in the business domain.""",
        outputFormats = {OutputFormat.JSON_SCHEMA, OutputFormat.YAML, OutputFormat.CLOUD}
)
public class AccessControlConfig {
    private static final Logger logger = LoggerFactory.getLogger(AccessControlConfig.class);
    /**
     * The name of the configuration file.
     */
    public static final String CONFIG_NAME = "access-control";
    private static final String ENABLED = "enabled";
    private static final String ACCESS_RULE_LOGIC = "accessRuleLogic";
    private static final String DEFAULT_DENY = "defaultDeny";
    private static final String SKIP_PATH_PREFIXES = "skipPathPrefixes";

    private final Map<String, Object> mappedConfig;


    @BooleanField(
            configFieldName = ENABLED,
            externalizedKeyName =  ENABLED,
            defaultValue = "true",
            description = "Enable Access Control Handler"
    )
    boolean enabled = true;

    @StringField(
            configFieldName = ACCESS_RULE_LOGIC,
            externalizedKeyName = ACCESS_RULE_LOGIC,
            defaultValue = "all",
            description = """
                    The standard executor runs access rules in parallel and requires all rules to pass.
                    This legacy setting is ignored by the standard executor, even when set to any."""
    )
    String accessRuleLogic = "all";

    @BooleanField(
            configFieldName = DEFAULT_DENY,
            externalizedKeyName = DEFAULT_DENY,
            defaultValue = "true",
            description = """
                    Deny resolved endpoints without access rules by default. Set false to allow those endpoints.
                    REST and hybrid access control deny unresolved endpoints regardless of this setting."""
    )
    boolean defaultDeny = true;

    @ArrayField(
            configFieldName = SKIP_PATH_PREFIXES,
            externalizedKeyName = SKIP_PATH_PREFIXES,
            description = """
                    Skip whole path segments. /health covers /health and /health/live but excludes /health-admin.
                    A trailing slash matches descendants only. Blank entries are ignored. Use / for all absolute paths.
                    For MCP, path@method matches an exact tool path and a case-insensitive method. A trailing @
                    matches that exact tool with any method. Supply a YAML list, JSON array or comma-separated string.""",
            items = String.class
    )
    private List<String> skipPathPrefixes;

    private static volatile AccessControlConfig instance;

    private AccessControlConfig() {
        this(CONFIG_NAME);
    }

    private AccessControlConfig(String configName) {
        mappedConfig = Config.getInstance().getJsonMapConfig(configName);
        setConfigData();
        setConfigList();
    }

    public static AccessControlConfig load() {
        return load(CONFIG_NAME);
    }

    public static AccessControlConfig load(String configName) {
        if (CONFIG_NAME.equals(configName)) {
            Map<String, Object> mappedConfig = Config.getInstance().getJsonMapConfig(configName);
            if (instance != null && instance.getMappedConfig() == mappedConfig) {
                return instance;
            }
            synchronized (AccessControlConfig.class) {
                mappedConfig = Config.getInstance().getJsonMapConfig(configName);
                if (instance != null && instance.getMappedConfig() == mappedConfig) {
                    return instance;
                }
                instance = new AccessControlConfig(configName);
                ModuleRegistry.registerModule(CONFIG_NAME, AccessControlConfig.class.getName(), Config.getNoneDecryptedInstance().getJsonMapConfigNoCache(CONFIG_NAME), null);
                return instance;
            }
        }
        return new AccessControlConfig(configName);
    }



    /**
     * Checks if the access control is enabled.
     * @return true if enabled
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Sets if the access control is enabled.
     * @param enabled boolean indicator
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * Gets the legacy logic setting. The standard executor requires all access rules to pass.
     * @return String representation of logic
     */
    public String getAccessRuleLogic() {
        return accessRuleLogic;
    }

    /**
     * Sets the legacy value for custom consumers. The standard executor ignores it.
     * @param accessRuleLogic String representation of logic
     */
    public void setAccessRuleLogic(String accessRuleLogic) {
        this.accessRuleLogic = accessRuleLogic;
    }

    /**
     * Checks if default access is denied when no rule matches.
     * @return true if default deny is enabled
     */
    public boolean isDefaultDeny() {
        return defaultDeny;
    }

    /**
     * Sets the default deny behavior.
     * @param defaultDeny boolean indicator
     */
    public void setDefaultDeny(boolean defaultDeny) {
        this.defaultDeny = defaultDeny;
    }

    /**
     * Gets the list of path prefixes to skip access control.
     * @return list of strings
     */
    public List<String> getSkipPathPrefixes() {
        return skipPathPrefixes;
    }

    /**
     * Sets the list of path prefixes to skip access control.
     * @param skipPathPrefixes list of strings
     */
    public void setSkipPathPrefixes(List<String> skipPathPrefixes) {
        this.skipPathPrefixes = skipPathPrefixes;
    }

    /**
     * Gets the mapped configuration.
     * @return map of config items
     */
    public Map<String, Object> getMappedConfig() {
        return mappedConfig;
    }

    private void setConfigData() {
        if(getMappedConfig() != null) {
            Object object = getMappedConfig().get(ENABLED);
            if(object != null) enabled = Config.loadBooleanValue(ENABLED, object);
            object = getMappedConfig().get(DEFAULT_DENY);
            if(object != null) defaultDeny = Config.loadBooleanValue(DEFAULT_DENY, object);
            object = getMappedConfig().get(ACCESS_RULE_LOGIC);
            if(object != null) accessRuleLogic = (String)object;
        }
    }

    private void setConfigList() {
        if (mappedConfig != null && mappedConfig.get(SKIP_PATH_PREFIXES) != null) {
            Object object = mappedConfig.get(SKIP_PATH_PREFIXES);
            skipPathPrefixes = new ArrayList<>();
            if(object instanceof String) {
                String s = (String)object;
                s = s.trim();
                if(logger.isTraceEnabled()) logger.trace("s = {}", s);
                if(s.startsWith("[")) {
                    // json format
                    try {
                        skipPathPrefixes = Config.getInstance().getMapper().readValue(s, new TypeReference<List<String>>() {});
                    } catch (Exception e) {
                        throw new ConfigException("could not parse the skipPathPrefixes json with a list of strings.");
                    }
                } else {
                    // comma separated
                    skipPathPrefixes = Arrays.asList(s.split("\\s*,\\s*"));
                }
            } else if (object instanceof List) {
                List prefixes = (List)object;
                prefixes.forEach(item -> {
                    skipPathPrefixes.add((String)item);
                });
            } else {
                throw new ConfigException("skipPathPrefixes must be a string or a list of strings.");
            }
        }
    }

}
