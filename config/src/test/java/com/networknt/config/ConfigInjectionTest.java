package com.networknt.config;

import com.networknt.decrypt.Decryptor;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@Isolated
public class ConfigInjectionTest {

    private static final String value = "${valueKey}";
    private static final String configKey = "valueKey";
    private static final String configValue = "password";
    private static final String valueMapKey = "values";
    private static final Map<String, Object> valueMap = Config.getInstance().getDefaultJsonMapConfig(valueMapKey);

    /**
     * This test depends on the cached values.yml file. However, we have changed to loading for values.yml to the no cache
     * method to support config-reload locally. Hence, this test is retired.
     */
    @Test
    @Disabled
    public void testGetInjectValueIssue744() {

        Object oldConfigValue = null;
        try {
            oldConfigValue = ConfigInjection.getInjectValue(value, true);
        } catch (Exception ce) {
            // expected exception since no valuemap defined yet.
            Assertions.assertTrue(ce instanceof ConfigException);
        }
        Assertions.assertNull(oldConfigValue);

        Map<String, Object> newValueMap = new HashMap<>();
        newValueMap.put(configKey, configValue);
        Config.getInstance().putInConfigCache(valueMapKey, newValueMap);

        Object newConfigValue = ConfigInjection.getInjectValue(value, true);

        Assertions.assertNotNull(newConfigValue);
        Assertions.assertEquals(configValue, newConfigValue);
    }

    @Test
    void emptyObjectDefaultWorksUnderStrictInjectionWithoutChangingOverrides() {
        String placeholder = "${fixture.retryLimits:{}}";
        var previous = ConfigInjection.getDecryptedValueMap();
        try {
            ConfigInjection.setDecryptedValueMap(new HashMap<>());
            assertThrows(ConfigException.class, () -> ConfigInjection.getInjectValue("${fixture.retryLimits:}", true));
            assertEquals("{}", ConfigInjection.getInjectValue(placeholder, true));
            String json = "{\"/pay\":0}";
            ConfigInjection.getDecryptedValueMap().put("fixture.retryLimits", json);
            assertEquals(json, ConfigInjection.getInjectValue(placeholder, true));
            assertEquals(json + "-{}", ConfigInjection.getInjectValue(placeholder + "-${other:{}}", true));
            Map<String, Integer> limits = Map.of("/pay", 0);
            ConfigInjection.getDecryptedValueMap().put("fixture.retryLimits", limits);
            assertEquals(limits, ConfigInjection.getInjectValue(placeholder, true));
        } finally {
            ConfigInjection.setDecryptedValueMap(previous);
        }
    }

    @Test
    void convertsEnvironmentKeysUnderTurkishLocale() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertEquals("TOKEN_EXCHANGE_CLIENTMAPPINGS",
                    ConfigInjection.convertEnvVars("token-exchange.clientMappings"));
        } finally {
            Locale.setDefault(original);
        }
    }

    @Test
    public void testConvertEnvVarsUsingDotInValue() {
        String testInput = ConfigInjection.convertEnvVars("server.environment");
        Assertions.assertEquals("SERVER_ENVIRONMENT", testInput);
    }

    @Test
    public void testConvertEnvVarsUsingDotInValueWithMixCases() {
        String testInput = ConfigInjection.convertEnvVars("serVER.ENVironment");
        Assertions.assertEquals("SERVER_ENVIRONMENT", testInput);
    }

    @Test
    public void testConvertEnvVarsUsingDotInValueWithCamelCasing() {
        String testInput = ConfigInjection.convertEnvVars("server.ENVIRONMENT");
        Assertions.assertEquals("SERVER_ENVIRONMENT", testInput);
    }

    @Test
    public void testConvertEnvVarsKafkaPassword() {
        String testInput = ConfigInjection.convertEnvVars("kafka-consumer.password");
        Assertions.assertEquals("KAFKA_CONSUMER_PASSWORD", testInput);
    }

    @Test
    public void testConvertEnvVarsUsingNullValue() {
        String testInput2 = ConfigInjection.convertEnvVars(null);
        Assertions.assertEquals(null, testInput2);
    }

    @Test
    public void testConvertEnvVarsUsingEmptyString() {
        String testInput3 = ConfigInjection.convertEnvVars("");
        Assertions.assertEquals("", testInput3);
    }

    @Test
    @Disabled
    public void testDecryptEnvValueWithEncryptedValue() {

        Decryptor aesDecryptor = ConfigInjection.getDecryptor();
        Object envValue = ConfigInjection.decryptEnvValue(aesDecryptor, "CRYPT:e6e1b4a099902a2106509e87df909de4:cd9153addc755eb7e00d817c:e499d4501d0372fe37073d88a1025f1970a30cbd9acec7d5");
        Assertions.assertEquals("password", envValue);
    }

    @Test
    public void testDecryptEnvValueWithNonEncryptedValue() {

        Decryptor aesDecryptor = ConfigInjection.getDecryptor();
        Object envValue = ConfigInjection.decryptEnvValue(aesDecryptor, "password");
        Assertions.assertEquals("password", envValue);
    }

    @Test
    public void testDecryptEnvValueWithEmptyValue() {

        Decryptor aesDecryptor = ConfigInjection.getDecryptor();
        Object envValue = ConfigInjection.decryptEnvValue(aesDecryptor, "");
        Assertions.assertEquals("", envValue);
    }

    @Test
    public void testDecryptEnvValueWithNullValue() {

        Decryptor aesDecryptor = ConfigInjection.getDecryptor();
        Object envValue = ConfigInjection.decryptEnvValue(aesDecryptor, null);
        Assertions.assertEquals(null, envValue);
    }

    /**
     * This test depends on the values.json in the test config folder, which cannot be loaded when values.yml in the same
     * folder and values.yml in the src config folder. You need to rename both values.yml files in order to load the values.json
     * to perform the following test. This test is to ensure that normal backslash in the stringify json is not escaped.
     */
    @Test
    @Disabled
    public void testStringifiesJson() {
        String value = "users: [{\"username\":\"ML\\PAYOUT\"}]";
        String template = "users: ${basic.users:}";
        Object actual = ConfigInjection.getInjectValue(template, false);
        Assertions.assertEquals(value, actual);
    }
}
