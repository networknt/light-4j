package com.networknt.config;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.DeserializationFeature;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Shared loading for path-prefix limits supplied as YAML maps or externalized JSON. */
public final class PathPrefixConfig {
    private PathPrefixConfig() {}

    public static Map<String, Integer> nonNegativeLimits(String name, Object value) {
        if (value == null) return Map.of();
        if (value instanceof String json) {
            if (json.isBlank()) return Map.of();
            // Preserve decimal precision until we have checked that each limit is integral.
            try {
                value = JsonMapper.objectMapper.readerFor(Map.class)
                        .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .readValue(json);
            } catch (JacksonException e) {
                throw new ConfigException(name + " must be a JSON object", e);
            }
        }
        if (!(value instanceof Map<?, ?> entries)) {
            throw new ConfigException(name + " must be a map of path prefixes to limits");
        }
        Map<String, Integer> limits = new LinkedHashMap<>();
        entries.forEach((key, raw) -> {
            if (!(key instanceof String prefix) || !prefix.startsWith("/")) {
                throw new ConfigException(name + " requires a path prefix starting with /");
            }
            limits.put(prefix, parseLimit(name, prefix, raw));
        });
        return Collections.unmodifiableMap(limits);
    }

    private static int parseLimit(String name, String prefix, Object raw) {
        if (raw instanceof String text && text.isBlank()) {
            throw new ConfigException(name + " requires a limit for " + prefix);
        }
        String entryName = name + "[" + prefix + "]";
        int limit;
        try {
            limit = raw instanceof Number number ? exactInteger(number) : Config.loadIntegerValue(entryName, raw);
        } catch (ArithmeticException | NumberFormatException e) {
            throw new ConfigException(entryName + " must be a non-negative integer", e);
        }
        if (limit < 0) throw new ConfigException(name + " cannot be negative for " + prefix);
        return limit;
    }

    private static int exactInteger(Number number) {
        if (number instanceof Integer value) return value;
        if (number instanceof BigDecimal decimal) return decimal.intValueExact();
        if (number instanceof Float || number instanceof Double) {
            return BigDecimal.valueOf(number.doubleValue()).intValueExact();
        }
        return new BigDecimal(number.toString()).intValueExact();
    }
}
