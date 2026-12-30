package com.networknt.review;

import com.networknt.config.ConfigException;
import com.networknt.config.ConfigSubstitution;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Per-review substitution state. Never initialize the runtime's global value maps. */
final class Resolution {
    private static final String VALUES_FILE = "values";

    enum Unknown { VALUE }

    private final Map<String, Object> values;
    private final Map<String, Object> env;
    private final Map<String, String> sources;
    private final List<ReviewReport.Finding> findings;
    private final Set<String> consumed = new HashSet<>();
    private final Set<String> placeholders = new HashSet<>();
    private final List<?> exclusions;
    private final String order;
    private final boolean convert;
    private final boolean allowEmpty;
    private int remaining = 4 * Documents.LIMIT;
    private int nodes = 50_000;
    private String origin;

    Resolution(int order, Map<String, Object> config, Map<String, Object> values,
               Map<String, Object> env, Map<String, String> sources, List<ReviewReport.Finding> findings) {
        this.order = Integer.toString(order);
        this.env = env;
        this.sources = sources;
        this.findings = findings;
        this.values = new LinkedHashMap<>(values);
        exclusions = (List<?>) config.getOrDefault("exclusionConfigFileList", List.of());
        convert = (boolean) config.getOrDefault("convertEnvVars", true);
        allowEmpty = (boolean) config.getOrDefault("allowDefaultValueEmpty", false);
        if (exclusions == null) throw new IllegalArgumentException();
        if (!values.isEmpty()) resolveValues(this.values, 0);
        placeholders.clear();
    }

    // The runtime walks values once in insertion order, including map keys and list elements.
    private Object resolveValues(Object input, int depth) {
        if (--nodes < 0 || depth > 48) throw new IllegalArgumentException();
        if (input instanceof Map<?, ?>) {
            resolveMapping(Documents.mapping(input), depth);
        } else if (input instanceof List<?> list) {
            var result = new ArrayList<>();
            for (Object element : list) result.add(resolveValues(element, depth + 1));
            return result;
        } else if (input instanceof String text) {
            return scalar(VALUES_FILE, "", text);
        }
        return input;
    }

    private void resolveMapping(Map<String, Object> map, int depth) {
        var renamed = new LinkedHashMap<String, String>();
        for (var entry : map.entrySet()) {
            Object value = resolveValues(entry.getValue(), depth + 1);
            entry.setValue(value);
            String key = key(VALUES_FILE, entry.getKey());
            if (key == null) throw new IllegalArgumentException();
            if (!key.equals(entry.getKey())) renamed.put(entry.getKey(), key);
        }
        if (!renamed.isEmpty()) {
            var result = new LinkedHashMap<String, Object>();
            var replacements = new HashSet<>(renamed.values());
            map.forEach((k, v) -> {
                if (renamed.containsKey(k) || !replacements.contains(k)) {
                    result.put(renamed.getOrDefault(k, k), v);
                }
            });
            map.clear();
            map.putAll(result);
        }
    }

    private Object lookup(String key) {
        if (--nodes < 0) throw new IllegalArgumentException();
        placeholders.add(key);
        Object file = values.get(key);
        Object supplied = env.get(convert ? ConfigSubstitution.environmentName(key) : key);
        boolean useEnv = ConfigSubstitution.preferEnvironment(order, supplied, file);
        Object value = useEnv ? supplied : file;
        if (!useEnv) consumed.add(key);
        if (value == null && !values.containsKey(key) && !env.containsKey(key)) {
            return ConfigSubstitution.Missing.VALUE;
        }
        origin = useEnv ? "environment" : sources.getOrDefault(VALUES_FILE, origin);
        if (value instanceof String str) {
            spend(str);
            if (encrypted(str)) return Unknown.VALUE;
        }
        return value;
    }

    private void spend(String text) {
        remaining -= text.length();
        if (remaining < 0) throw new IllegalArgumentException();
    }

    private static boolean encrypted(String text) {
        return text.stripLeading().startsWith("CRYPT:");
    }

    private Object scalar(String name, String path, String text) {
        spend(text);
        if (text.length() > 16384 && text.contains("${")) throw new IllegalArgumentException();
        if (encrypted(text)) return Unknown.VALUE;
        if (!VALUES_FILE.equals(name) && exclusions.contains(name)) return text;
        try {
            Object value = ConfigSubstitution.expand(text, this::lookup, () -> allowEmpty);
            return value instanceof String s && encrypted(s) ? Unknown.VALUE : value;
        } catch (ConfigException _) {
            findings.add(new ReviewReport.Finding("CFG002", "error", name, sources.get(name), path, "",
                    "Required placeholder cannot be expanded.", "Supply the referenced key or a default."));
            return Unknown.VALUE;
        }
    }

    String key(String name, String raw) {
        Object resolved = scalar(name, "", raw);
        if (resolved == Unknown.VALUE) return null;
        if (!(resolved instanceof String key) || key.isBlank()) throw new IllegalArgumentException();
        return key;
    }

    Object field(String name, String path, Object input) {
        origin = sources.get(name);
        Object value = input instanceof String s ? scalar(name, path, s) : input;
        if (!path.isEmpty() && !origin.equals(sources.get(name))) sources.put(path, origin);
        return value;
    }

    boolean references(String key) {
        return placeholders.contains(key);
    }

    Set<String> unused() {
        var unused = new HashSet<>(values.keySet());
        unused.removeAll(consumed);
        return unused;
    }
}
