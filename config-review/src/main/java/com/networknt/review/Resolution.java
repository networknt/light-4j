package com.networknt.review;

import com.networknt.config.ConfigException;
import com.networknt.config.ConfigSubstitution;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Per-review substitution state. Never initialize the runtime's global value maps. */
final class Resolution {
    private static final String VALUES_FILE = "values";

    enum Unknown { VALUE }

    // Keep provenance separate from the plain maps passed to Jackson. Only a winning field
    // in a selected section makes its dependencies reachable.
    private static final class Reads {
        // An entry keeps its original key even if key injection moves it over another entry.
        private final String originalKey;
        private final Set<String> placeholders = new HashSet<>();
        private final Set<String> fileKeys = new HashSet<>();
        private final List<Reads> dependencies = new ArrayList<>();
        private String origin;
        private int missingIndex = -1;

        Reads(String originalKey) {
            this.originalKey = originalKey;
        }

        void recordFile(String source, String key, Reads dependency) {
            origin = source;
            // Forward references see the raw entry. After renaming, the same lookup can
            // refer to a different entry with a different original key.
            fileKeys.add(dependency == null ? key : dependency.originalKey);
            if (dependency != null) dependencies.add(dependency);
        }

        void include(Reads other) {
            placeholders.addAll(other.placeholders);
            fileKeys.addAll(other.fileKeys);
            dependencies.addAll(other.dependencies);
        }
    }

    private final Map<String, Object> values;
    private final Map<String, Object> env;
    private final Map<String, String> sources;
    private final List<ReviewReport.Finding> findings;
    private final Map<Map<?, ?>, Map<Object, Reads>> origins = new IdentityHashMap<>();
    private final Set<Reads> visited = new HashSet<>();
    private final Set<String> consumed = new HashSet<>();
    private final Set<String> placeholders = new HashSet<>();
    private final List<?> exclusions;
    private final String order;
    private final boolean configPresent;
    private final boolean convert;
    private final boolean allowEmpty;
    private int remaining = 4 * Documents.LIMIT;
    private int nodes = 50_000;

    Resolution(int order, Sources.Document settings, Map<String, Object> values,
               Map<String, Object> env, Map<String, String> sources, List<ReviewReport.Finding> findings) {
        this.order = Integer.toString(order);
        this.env = env;
        this.sources = sources;
        this.findings = findings;
        this.values = new LinkedHashMap<>(values);
        configPresent = settings.present();
        var config = settings.fields();
        exclusions = (List<?>) Objects.requireNonNullElse(config.get("exclusionConfigFileList"), List.of());
        convert = (boolean) Objects.requireNonNullElse(config.get("convertEnvVars"), true);
        allowEmpty = (boolean) Objects.requireNonNullElse(config.get("allowDefaultValueEmpty"), false);
    }

    void expandValues() {
        expand(VALUES_FILE, values, new Reads(VALUES_FILE), 0);
        if (origins.get(values).containsKey(Unknown.VALUE)) throw new IllegalArgumentException();
    }

    /** Expand original nodes only. A map returned by a placeholder was already processed in values. */
    Map<String, Object> template(String name, Map<String, Object> input) {
        var result = new LinkedHashMap<>(input);
        expand(name, result, new Reads(name), 0);
        return result;
    }

    private Object expand(String name, Object input, Reads reads, int depth) {
        if (--nodes < 0 || depth > 48) throw new IllegalArgumentException();
        if (input instanceof Map<?, ?> map) {
            expandMapping(name, map, reads, depth);
        } else if (input instanceof List<?> list) {
            var result = new ArrayList<>();
            for (Object element : list) result.add(expand(name, element, reads, depth + 1));
            return result;
        } else if (input instanceof String text) {
            return scalar(name, text, reads);
        }
        return input;
    }

    // The loader replaces values in insertion order, then renames keys. A colliding literal
    // still has to expand successfully, even though the injected entry will win.
    @SuppressWarnings("unchecked")
    private void expandMapping(String name, Map<?, ?> input, Reads parent, int depth) {
        Map<Object, Object> map = (Map<Object, Object>) input;
        var renamed = new LinkedHashMap<Object, Object>();
        // The loader revisits aliased maps. A second pass can expand another placeholder,
        // but it must retain the reads that produced the current value.
        var metadata = origins.computeIfAbsent(map, _ -> new LinkedHashMap<>());
        for (var entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String raw)) continue;
            var reads = metadata.get(raw);
            if (reads == null) reads = new Reads(raw);
            Object resolved = expand(name, entry.getValue(), reads, depth + 1);
            var keyReads = new Reads(raw);
            Object key = scalar(name, raw, keyReads);
            reads.include(keyReads);
            if (!raw.equals(key)) renamed.put(raw, validatedKey(key));
            entry.setValue(resolved);
            metadata.put(raw, reads);
        }
        if (!renamed.isEmpty()) {
            rename(map, renamed);
            rename(metadata, renamed);
        }
        parent.dependencies.addAll(metadata.values());
    }

    private static Object validatedKey(Object key) {
        if (key == Unknown.VALUE) return key;
        if (!(key instanceof String text) || text.isBlank()) throw new IllegalArgumentException();
        return text;
    }

    private static <T> void rename(Map<Object, T> map, Map<Object, Object> renamed) {
        var result = new LinkedHashMap<Object, T>();
        var replacements = new HashSet<>(renamed.values());
        map.forEach((k, v) -> {
            if (renamed.containsKey(k) || !replacements.contains(k)) {
                result.put(renamed.getOrDefault(k, k), v);
            }
        });
        map.clear();
        map.putAll(result);
    }

    private Object lookup(String key, Reads reads) {
        // ConfigInjection consults config on every lookup, even with values-only injection.
        if (!configPresent || --nodes < 0) throw new IllegalArgumentException();
        reads.placeholders.add(key);
        Object file = values.get(key);
        Object supplied = env.get(convert ? ConfigSubstitution.environmentName(key) : key);
        boolean useEnv = supplied != null && ConfigSubstitution.preferEnvironment(order, supplied, file);
        Object value = useEnv ? supplied : file;
        if (value == null && !values.containsKey(key) && !env.containsKey(key)) {
            return ConfigSubstitution.Missing.VALUE;
        }
        if (useEnv || !values.containsKey(key)) {
            reads.origin = "environment";
        } else {
            reads.recordFile(sources.get(VALUES_FILE), key, origins.get(values).get(key));
        }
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

    private Object scalar(String name, String text, Reads reads) {
        spend(text);
        if (text.length() > 16384 && text.contains("${")) throw new IllegalArgumentException();
        if (encrypted(text)) return Unknown.VALUE;
        if (!VALUES_FILE.equals(name) && exclusions.contains(name)) return text;
        try {
            Object value = ConfigSubstitution.expand(text, key -> lookup(key, reads), () -> allowEmpty);
            return value instanceof String s && encrypted(s) ? Unknown.VALUE : value;
        } catch (IndexOutOfBoundsException _) {
            // Matcher.appendReplacement rejects invalid group references. Never echo its input.
            throw new IllegalArgumentException("Invalid placeholder replacement");
        } catch (ConfigException _) {
            reads.missingIndex = findings.size();
            findings.add(new ReviewReport.Finding("CFG002", "error", name, sources.get(name), "", "",
                    "Required placeholder cannot be expanded.", "Supply the referenced key or a default."));
            return Unknown.VALUE;
        }
    }

    /** Follow only file lookups reachable from selected fields. Cycles are visited once. */
    void select(Map<?, ?> section, String key, String path) {
        Reads root = origins.getOrDefault(section, Map.of()).get(key);
        if (root == null) return;
        if (root.origin != null) sources.put(path, root.origin);
        // Only schema-backed paths may be printed. For discarded entries keep the file-only finding.
        if (root.missingIndex >= 0) {
            var error = findings.get(root.missingIndex);
            findings.set(root.missingIndex, new ReviewReport.Finding(error.id(), error.severity(), error.module(),
                    error.source(), path, "", error.reason(), error.action()));
        }
        var pending = new ArrayDeque<Reads>();
        pending.add(root);
        while (!pending.isEmpty()) {
            Reads reads = pending.removeFirst();
            if (!visited.add(reads)) continue;
            placeholders.addAll(reads.placeholders);
            consumed.addAll(reads.fileKeys);
            pending.addAll(reads.dependencies);
        }
    }

    boolean references(String key) {
        return placeholders.contains(key);
    }

    Set<String> unused() {
        var unused = new HashSet<>(values.keySet());
        unused.removeIf(key -> consumed.contains(origins.get(values).get(key).originalKey));
        return unused;
    }
}
