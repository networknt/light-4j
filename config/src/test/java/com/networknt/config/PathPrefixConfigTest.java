package com.networknt.config;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PathPrefixConfigTest {
    @ParameterizedTest
    @ValueSource(strings = {"abc", "2147483648"})
    void identifiesInvalidRetryLimitAndPreservesCause(String value) {
        ConfigException error = assertThrows(ConfigException.class, () ->
                PathPrefixConfig.nonNegativeLimits("pathPrefixMaxConnectionRetries", Map.of("/pay", value)));

        assertTrue(error.getMessage().contains("pathPrefixMaxConnectionRetries[/pay]"));
        assertInstanceOf(NumberFormatException.class, error.getCause());
    }
}
