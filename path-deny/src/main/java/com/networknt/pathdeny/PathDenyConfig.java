package com.networknt.pathdeny;

import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import com.networknt.config.JsonMapper;
import com.networknt.config.schema.ArrayField;
import com.networknt.config.schema.BooleanField;
import com.networknt.config.schema.ConfigSchema;
import com.networknt.config.schema.IntegerField;
import com.networknt.config.schema.OutputFormat;
import com.networknt.config.schema.StringField;
import io.undertow.util.PathTemplateMatcher;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@ConfigSchema(
        configKey = PathDenyConfig.CONFIG_NAME,
        configName = PathDenyConfig.CONFIG_NAME,
        configDescription = "Gateway path-deny middleware configuration.",
        outputFormats = {OutputFormat.JSON_SCHEMA, OutputFormat.YAML, OutputFormat.CLOUD}
)
final class PathDenyConfig {
    static final String CONFIG_NAME = "path-deny";
    private static final String METHOD_PATTERN = "[!#$%&'*+.^_`|~0-9A-Za-z-]+";

    @BooleanField(configFieldName = "enabled", externalizedKeyName = "enabled", defaultValue = "false",
            description = "Enable the path-deny middleware.")
    private final boolean enabled;

    @ArrayField(configFieldName = "rules", externalizedKeyName = "rules", defaultValue = "[]", items = Rule.class,
            description = "Path-deny rules in evaluation order. Use a YAML list or a JSON array string.")
    private final List<Rule> rules;

    PathDenyConfig(String configName, Map<String, Object> mapped) {
        Map<String, Object> source = mapped == null ? Map.of() : mapped;
        Object enabledValue = source.get("enabled");
        enabled = enabledValue != null && Config.loadBooleanValue("enabled", enabledValue);
        rules = compileRules(configName, source.get("rules"));
    }

    boolean isEnabled() {
        return enabled;
    }

    boolean hasRules() {
        return !rules.isEmpty();
    }

    Rule match(String method, String forwardedPath, String parsedPath) {
        String decoded = normalize(forwardedPath);
        String parsed = normalize(parsedPath);
        for (Rule rule : rules) {
            if (rule.matchesMethod(method) && (rule.matchesPath(decoded) || rule.matchesPath(parsed))) {
                return rule;
            }
        }
        return null;
    }

    private static List<Rule> compileRules(String configName, Object value) {
        if (value == null) {
            return List.of();
        }
        Object entries = value instanceof String json ? JsonMapper.string2List(json) : value;
        if (!(entries instanceof List<?> rules)) {
            throw new ConfigException(configName + ".rules must be a list");
        }
        List<Rule> compiled = new ArrayList<>();
        for (Object entry : rules) {
            if (!(entry instanceof Map<?, ?> rule)) {
                throw new ConfigException(configName + ".rules entries must be objects");
            }
            compiled.add(new Rule(rule));
        }
        return List.copyOf(compiled);
    }

    private static String normalize(String path) {
        var segments = new ArrayDeque<String>();
        for (String segment : path.split("/")) {
            if (segment.isEmpty() || segment.equals(".")) {
                continue;
            }
            if (segment.equals("..")) {
                segments.pollLast();
            } else {
                segments.addLast(segment);
            }
        }
        return "/" + String.join("/", segments).toLowerCase(Locale.ROOT);
    }

    static final class Rule {
        @StringField(configFieldName = "path", pattern = "^/[^?#]*$",
                description = "Absolute decoded path without a query or fragment.")
        private final String path;

        @StringField(configFieldName = "match", defaultValue = "exact", pattern = "^(exact|prefix|template)$",
                description = "Exact, path-segment prefix, or Undertow template matching.")
        private final String match;

        @ArrayField(configFieldName = "methods", defaultValue = "[]", items = String.class, itemsPattern = METHOD_PATTERN,
                description = "HTTP methods. An empty list matches all methods. GET also matches HEAD.")
        private final Set<String> methods;

        @IntegerField(configFieldName = "status", defaultValue = "403", min = 403, max = 404,
                description = "403 for forbidden or 404 for the gateway's standard path-not-found response.")
        private final int status;

        @StringField(configFieldName = "notFoundBasePath", pattern = "^/[^?#]*$",
                description = "Optional literal OpenAPI base path for a 404 rule. Use / for a root-mounted spec.")
        private final String notFoundBasePath;

        private final PathTemplateMatcher<Boolean> template;

        Rule(Map<?, ?> rule) {
            if (!(rule.get("path") instanceof String configuredPath) || !configuredPath.startsWith("/")
                    || configuredPath.contains("?") || configuredPath.contains("#")) {
                throw new ConfigException("Path-deny rule path must be an absolute path without a query or fragment");
            }
            path = normalize(configuredPath);
            match = rule.get("match") == null ? "exact" : rule.get("match").toString();
            // Compile each template independently so overlapping rules can have different methods.
            template = switch (match) {
                case "exact", "prefix" -> null;
                case "template" -> new PathTemplateMatcher<Boolean>().add(path, Boolean.TRUE);
                default -> throw new ConfigException("Path-deny rule match must be exact, prefix or template");
            };
            String code = rule.get("status") == null ? "403" : rule.get("status").toString();
            status = switch (code) {
                case "403" -> 403;
                case "404" -> 404;
                default -> throw new ConfigException("Path-deny rule status must be 403 or 404");
            };
            notFoundBasePath = parseNotFoundBasePath(rule.get("notFoundBasePath"));
            methods = parseMethods(rule.get("methods"));
        }

        private static String parseNotFoundBasePath(Object value) {
            if (value == null) {
                return null;
            }
            if (!(value instanceof String basePath) || !basePath.startsWith("/")
                    || basePath.contains("?") || basePath.contains("#")) {
                throw new ConfigException("Path-deny rule notFoundBasePath must be a literal absolute path");
            }
            // Keep the root prefix so the formatter can remove one extra leading slash.
            if (basePath.equals("/")) {
                return basePath;
            }
            int end = basePath.length();
            while (end > 0 && basePath.charAt(end - 1) == '/') {
                end--;
            }
            return basePath.substring(0, end);
        }

        String notFoundPath(String requestUri, String requestPath) {
            if (notFoundBasePath == null) {
                return requestPath;
            }
            // OpenAPI formats a miss against the raw URI after stripping the base at a segment boundary.
            String relative = requestUri;
            if (requestUri.equals(notFoundBasePath) || requestUri.startsWith(notFoundBasePath + "/")) {
                relative = requestUri.substring(notFoundBasePath.length());
            }
            return relative.startsWith("/") ? relative : "/" + relative;
        }

        private static Set<String> parseMethods(Object value) {
            if (value == null) {
                return Set.of();
            }
            if (!(value instanceof List<?> configuredMethods)) {
                throw new ConfigException("Path-deny rule methods must be a list");
            }
            Set<String> methods = new HashSet<>();
            for (Object method : configuredMethods) {
                if (!(method instanceof String name) || !name.matches(METHOD_PATTERN)) {
                    throw new ConfigException("Path-deny rule methods must contain HTTP method names");
                }
                methods.add(name.toUpperCase(Locale.ROOT));
            }
            if (methods.contains("GET")) {
                methods.add("HEAD");
            }
            return Set.copyOf(methods);
        }

        int status() {
            return status;
        }

        boolean matchesMethod(String method) {
            return methods.isEmpty() || methods.contains(method.toUpperCase(Locale.ROOT));
        }

        boolean matchesPath(String requestPath) {
            return switch (match) {
                case "prefix" -> path.equals("/") || requestPath.equals(path) || requestPath.startsWith(path + "/");
                case "template" -> template.match(requestPath) != null;
                default -> requestPath.equals(path);
            };
        }
    }
}
