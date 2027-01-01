/*
 * Copyright (c) 2016 Network New Technologies Inc.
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

package com.networknt.config;

import com.networknt.config.yml.DecryptConstructor;
import com.networknt.decrypt.Decryptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * This class has a public method called getInjectValue which is used to generate
 * the values which need to be injected from environment variables or a specific
 * file called "values.yaml".
 * <p>
 * Three injection order defined as following and default mode is [2]:
 * [0] Inject from "values.yaml" only.
 * [1] Inject from system environment first, then overwrite by "values.yaml"
 * if exist.
 * [2] Inject from "values.yaml" first, then overwrite with the values in the
 * system environment.
 * This parameter can be set through setting system property "injection_order" in
 * commend line
 * <p>
 * Created by jiachen on 2019-01-08.
 */
public class ConfigInjection {
    /**
     * Default constructor for ConfigInjection.
     */
    public ConfigInjection() {
    }

    // Define the injection order
    private static final String INJECTION_ORDER = "injection_order";
    private static final String INJECTION_ORDER_CODE = (!System.getProperty(INJECTION_ORDER, "").equals("")) ?
            System.getProperty(INJECTION_ORDER, "") : "2";

    // Define one of the injection value source "values.yaml" and list of exclusion config files
    /** Constant for centralized management: values */
    public static final String CENTRALIZED_MANAGEMENT = "values";
    private static final String SCALABLE_CONFIG = "config";
    private static final String EXCLUSION_CONFIG_FILE_LIST = "exclusionConfigFileList";
    private static final String ALLOW_DEFAULT_EMPTY = "allowDefaultValueEmpty";
    private static final String CONVERT_ENV_VARS = "convertEnvVars";

    private static final Map<String, Object> exclusionMap = Config.getInstance().getJsonMapConfig(SCALABLE_CONFIG);

    private static final Decryptor decryptor = DecryptConstructor.getInstance().getDecryptor();

    private static volatile Map<String, Object> decryptedValueMap;
    private static volatile Map<String, Object> undecryptedValueMap;

    static {
        // JVM class-initialization is single-threaded (JLS 12.4.2), so no other thread can
        // read these fields until the static block completes.  We therefore assign both
        // volatiles before merging so that self-references between entries in values.yml
        // (e.g. apiUrl: ${baseUrl}/api) resolve correctly during the initial merge.
        Map<String, Object> decryptedMap = Config.getInstance().getDefaultJsonMapConfigNoCache(CENTRALIZED_MANAGEMENT);
        Map<String, Object> undecryptedMap = Config.getNoneDecryptedInstance().getDefaultJsonMapConfigNoCache(CENTRALIZED_MANAGEMENT);
        decryptedValueMap = decryptedMap;
        undecryptedValueMap = undecryptedMap;
        if (decryptedMap != null) {
            CentralizedManagement.mergeMap(true, decryptedMap);
        }
        if (undecryptedMap != null) {
            CentralizedManagement.mergeMap(false, undecryptedMap);
        }
    }

    /**
     * Gets the decrypted value map.
     *
     * @return Map of decrypted values
     */
    public static Map<String, Object> getDecryptedValueMap() {
        return decryptedValueMap;
    }

    /**
     * Sets the decrypted value map.
     *
     * @param decryptedValueMap Map of decrypted values to set
     */
    public static void setDecryptedValueMap(Map<String, Object> decryptedValueMap) {
        if (decryptedValueMap != null) {
            CentralizedManagement.mergeMap(true, decryptedValueMap);
        }
        ConfigInjection.decryptedValueMap = decryptedValueMap;
    }

    /**
     * Gets the undecrypted value map.
     *
     * @return Map of undecrypted values
     */
    public static Map<String, Object> getUndecryptedValueMap() {
        return undecryptedValueMap;
    }

    /**
     * Sets the undecrypted value map.
     *
     * @param undecryptedValueMap Map of undecrypted values to set
     */
    public static void setUndecryptedValueMap(Map<String, Object> undecryptedValueMap) {
        if (undecryptedValueMap != null) {
            CentralizedManagement.mergeMap(false, undecryptedValueMap);
        }
        ConfigInjection.undecryptedValueMap = undecryptedValueMap;
    }


    // Method used to generate the values from environment variables or "values.yaml"
    /**
     * Gets the inject value for a given string.
     *
     * @param string  The string to inject values into
     * @param decrypt Whether to decrypt the injected values
     * @return The object with injected values
     */
    public static Object getInjectValue(String string, boolean decrypt) {
        return ConfigSubstitution.expand(string, key -> lookup(key, decrypt),
                () -> Boolean.TRUE.equals(exclusionMap.get(ALLOW_DEFAULT_EMPTY)));
    }

    // Return the list of exclusion files list which includes the names of config files that shouldn't be injected
    // Double check values and exclusions to ensure no dead loop
    /**
     * Checks if a config file is excluded from injection.
     *
     * @param configName The name of the config file
     * @return true if excluded
     */
    public static boolean isExclusionConfigFile(String configName) {
        List<Object> exclusionConfigFileList = (exclusionMap == null || exclusionMap.get(EXCLUSION_CONFIG_FILE_LIST) == null) ? new ArrayList<>() : (List<Object>) exclusionMap.get(EXCLUSION_CONFIG_FILE_LIST);
        return SCALABLE_CONFIG.equals(configName)
                || CENTRALIZED_MANAGEMENT.equals(configName)
                || exclusionConfigFileList.contains(configName);
    }

    /**
     * Gets the decryptor instance.
     *
     * @return Decryptor instance
     */
    public static Decryptor getDecryptor() {
        return decryptor;
    }

    static String convertEnvVars(String input){
        // check for any non-alphanumeric chars and convert to underscore
        // convert to upper case
        if (input == null) {
            return null;
        }
        if (exclusionMap.get(CONVERT_ENV_VARS) != null && !(Boolean)exclusionMap.get(CONVERT_ENV_VARS)) {
            // only if the flag is set to false, then don't convert.
            return input;
        }
        return ConfigSubstitution.environmentName(input);
    }

    /**
     * Decrypts an environment variable value.
     *
     * @param decryptor The decryptor to use
     * @param envVal    The environment variable value
     * @return The decrypted object
     */
    public static Object decryptEnvValue(Decryptor decryptor, String envVal) {
        Object decryptedEnvValue;
        //checking if the value put in env is encrypted. If yes then decrypting it.
        if (envVal != null && envVal.trim().startsWith(Decryptor.CRYPT_PREFIX)) {
            decryptedEnvValue = ConfigSubstitution.typeCast(decryptor.decrypt(envVal));
        }else
            decryptedEnvValue = envVal;
        return decryptedEnvValue;
    }


    private static Object lookup(String key, boolean decrypt) {
        String raw = System.getenv(convertEnvVars(key));
        Object env = decrypt ? decryptEnvValue(decryptor, raw) : raw;
        Map<String, Object> values = decrypt ? decryptedValueMap : undecryptedValueMap;
        Object file = values == null ? null : values.get(key);
        Object value = ConfigSubstitution.preferEnvironment(INJECTION_ORDER_CODE, env, file) ? env : file;
        if (value != null || (values != null && values.containsKey(key)) || System.getenv().containsKey(key)) {
            return value;
        }
        return ConfigSubstitution.Missing.VALUE;
    }
}
