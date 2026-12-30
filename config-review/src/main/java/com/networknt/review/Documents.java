package com.networknt.review;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.config.Jackson2Defaults;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Data-only readers. Do not call Config.getInstance() or initialize application providers. */
final class Documents {
    static final int LIMIT = 1_048_576;
    static final ObjectMapper JSON = Jackson2Defaults.newConfigMapper();

    private Documents() {}

    static byte[] read(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
        try (var in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            return read(in);
        }
    }

    static byte[] read(InputStream in) throws IOException {
        byte[] data = in.readNBytes(LIMIT + 1);
        if (data.length > LIMIT) throw new IOException();
        return data;
    }

    static InputStream stock(String name) {
        return Documents.class.getResourceAsStream("/META-INF/light-4j-review/" + name);
    }

    // convertValue may wrap a mapping failure. The caller must validate this name against
    // the bundled schema before displaying it. Never use the exception text or path string.
    static Optional<String> bindingField(RuntimeException error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof JsonMappingException mapping && !mapping.getPath().isEmpty()) {
                return Optional.ofNullable(mapping.getPath().getFirst().getFieldName());
            }
        }
        return Optional.empty();
    }

    static String location(Exception error) {
        if (error instanceof org.yaml.snakeyaml.error.MarkedYAMLException marked) {
            var mark = marked.getProblemMark();
            if (mark != null) return "line " + (mark.getLine() + 1) + ", column " + (mark.getColumn() + 1);
        }
        return "";
    }

    static Optional<Map<String, Object>> yaml(byte[] data, boolean valuesFile) {
        LoaderOptions options = new LoaderOptions();
        // Retain last-value-wins without SnakeYAML logging the raw duplicate key.
        options.setAllowDuplicateKeys(true);
        options.setWarnOnDuplicateKeys(false);
        Object root = new Yaml(new SafeConstructor(options)).load(new java.io.ByteArrayInputStream(data));
        if (valuesFile && root instanceof Map<?, ?> values) {
            // Only string keys are addressable by placeholders. Do not stringify application keys.
            var named = new LinkedHashMap<String, Object>();
            values.forEach((key, value) -> {
                if (key instanceof String name) named.put(name, value);
            });
            return Optional.of(named);
        }
        return Optional.ofNullable(root).map(Documents::mapping);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> mapping(Object value) {
        if (!(value instanceof Map<?, ?> map) || !map.keySet().stream().allMatch(String.class::isInstance)) {
            throw new IllegalArgumentException("Expected a mapping");
        }
        return (Map<String, Object>) map;
    }

    static Map<String, Object> environment(Path file) throws IOException {
        if (file == null) return Map.of();
        var reader = JSON.readerFor(Object.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        var map = mapping(reader.readValue(read(file)));
        if (!map.values().stream().allMatch(String.class::isInstance)) {
            throw new IllegalArgumentException("Expected a JSON string map");
        }
        return map;
    }

    static int threshold(Path file) throws IOException {
        if (file == null) return 0;
        var policy = yaml(read(file), false).orElseThrow(() -> new IllegalArgumentException("Empty review policy"));
        var rules = mapping(policy.get("rules"));
        var rule = mapping(rules.get("CLI101"));
        if (policy.size() != 3 || !Integer.valueOf(1).equals(policy.get("version"))
                || !"networknt-jdk".equals(policy.get("client")) || rules.size() != 1
                || rule.size() != 1 || !(rule.get("minRequestTimeoutMs") instanceof Integer ms) || ms <= 0) {
            throw new IllegalArgumentException("Invalid review policy");
        }
        return ms;
    }
}
