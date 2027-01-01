package com.networknt.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PathPrefixConfigTest {
    @Test
    void acceptsIntegralNumbersWithoutChangingStringParsing() {
        var limits = Map.of("/double", 1.0, "/float", 2.0f, "/long", 3L,
                "/decimal", new BigDecimal("4.00"), "/big", BigInteger.valueOf(Integer.MAX_VALUE), "/text", "5");
        assertEquals(Map.of("/double", 1, "/float", 2, "/long", 3, "/decimal", 4,
                "/big", Integer.MAX_VALUE, "/text", 5), PathPrefixConfig.nonNegativeLimits("limits", limits));
        assertEquals(Map.of("/pay", 1, "/read", 1),
                PathPrefixConfig.nonNegativeLimits("limits", "{\"/pay\":1.0,\"/read\":1e0}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"/pay\":0}garbage", "{\"/pay\":0} {\"/pay\":1}"})
    void rejectsTrailingJsonContent(String json) {
        var error = assertThrows(ConfigException.class,
                () -> PathPrefixConfig.nonNegativeLimits("pathPrefixMaxConnectionRetries", json));
        assertTrue(error.getMessage().contains("pathPrefixMaxConnectionRetries"));
        assertNotNull(error.getCause());
    }

    @Test
    void acceptsTrailingWhitespace() {
        assertEquals(Map.of("/pay", 0), PathPrefixConfig.nonNegativeLimits("limits", "{\"/pay\":0} \n\t"));
    }

    @Test
    void rejectsFractionsOverflowAndNonFiniteValues() {
        for (Object value : new Object[]{1.5, -1.0, Double.NaN, Double.POSITIVE_INFINITY, 2147483648L,
                new BigDecimal("1.00000000000000000001"), BigInteger.ONE.shiftLeft(64), "1.0"}) {
            var limits = Map.of("/pay", value);
            ConfigException error = assertThrows(ConfigException.class,
                    () -> PathPrefixConfig.nonNegativeLimits("limits", limits), value.toString());
            assertTrue(error.getMessage().contains("/pay"));
        }
        assertThrows(ConfigException.class,
                () -> PathPrefixConfig.nonNegativeLimits("limits", "{\"/pay\":1.00000000000000000001}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "2147483648"})
    void identifiesInvalidRetryLimitAndPreservesCause(String value) {
        var limits = Map.of("/pay", value);
        ConfigException error = assertThrows(ConfigException.class, () ->
                PathPrefixConfig.nonNegativeLimits("pathPrefixMaxConnectionRetries", limits));

        assertTrue(error.getMessage().contains("pathPrefixMaxConnectionRetries[/pay]"));
        assertInstanceOf(NumberFormatException.class, error.getCause());
    }
}
