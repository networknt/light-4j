package com.networknt.config;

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
            value = JsonMapper.string2Map(json);
        }
        if (!(value instanceof Map<?, ?> entries)) {
            throw new ConfigException(name + " must be a map of path prefixes to limits");
        }
        Map<String, Integer> limits = new LinkedHashMap<>();
        entries.forEach((key, raw) -> {
            if (!(key instanceof String prefix) || !prefix.startsWith("/")) {
                throw new ConfigException(name + " requires a path prefix starting with /");
            }
            if (raw instanceof String text && text.isBlank()) {
                throw new ConfigException(name + " requires a limit for " + prefix);
            }
            String entryName = name + "[" + prefix + "]";
            int limit;
            try {
                limit = Config.loadIntegerValue(entryName, raw);
            } catch (NumberFormatException e) {
                throw new ConfigException(entryName + " must be a non-negative integer", e);
            }
            if (limit < 0) throw new ConfigException(name + " cannot be negative for " + prefix);
            limits.put(prefix, limit);
        });
        return Collections.unmodifiableMap(limits);
    }
}
