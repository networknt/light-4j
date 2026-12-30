package com.networknt.review;

import com.networknt.client.RequestConfig;
import com.networknt.config.Config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Optional;

import static com.networknt.review.Resolution.Unknown.VALUE;

/** Reviews only the local snapshot described by the request. Each call has independent state. */
public final class ConfigReviewer {
    private static final String SERVER = "server";
    private static final String CLIENT = "client";
    private static final String CLIENT_REQUEST = "client.request";
    private static final String VALUES = "values";
    private static final String INVALID_INPUT = "CFG001";
    private static final String WARNING = "warning";
    private static final String ERROR = "error";

    private final ReviewRequest request;
    private final Map<String, String> sources = new HashMap<>();
    private final List<ReviewReport.Finding> findings = new ArrayList<>();
    private final Sources files;
    private final int threshold;
    private Resolution resolution;

    private ConfigReviewer(ReviewRequest request) throws IOException {
        this.request = request;
        files = new Sources(request, sources, findings);
        threshold = Documents.threshold(request.policy());
        if (threshold > 0 && !request.modules().contains(CLIENT_REQUEST)) {
            throw new IllegalArgumentException("Client policy requires client.request");
        }
    }

    public static ReviewReport review(ReviewRequest request) throws IOException {
        String version;
        try (var in = ConfigReviewer.class.getResourceAsStream("/review-version.txt")) {
            version = new String(Documents.read(in), StandardCharsets.UTF_8).trim();
        }
        if (request.targetVersion() != null && !version.equals(request.targetVersion())) {
            throw new IllegalArgumentException("Framework version mismatch");
        }
        // Never attach parser exceptions to public failures. They may contain source values.
        try {
            var reviewer = new ConfigReviewer(request);
            reviewer.check(Documents.environment(request.envFile()));
            return reviewer.report(version);
        } catch (RuntimeException | IOException _) {
            throw new IOException("Cannot review these inputs. Check the selected files and policy.");
        }
    }

    private ReviewReport report(String version) {
        boolean partial = findings.stream().anyMatch(f -> f.id().equals("COV001") || f.id().equals(INVALID_INPUT)
                || f.id().equals("CFG002"));
        return new ReviewReport(1, version, List.copyOf(request.modules()), request.injectionOrder(),
                request.envFile() == null ? "empty" : "file", threshold > 0 ? 1 : 0,
                sources, partial ? "partial" : "complete", findings);
    }

    private void check(Map<String, Object> env) throws IOException {
        var config = files.load("config");
        var values = files.load(VALUES);
        var startup = files.load("startup");
        if (config.isEmpty() || values.isEmpty() || startup.isEmpty()) return;
        if (config.get().get("configLoaderClass") != null || startup.get().get("configLoaderClass") != null
                || env.containsKey("light-config-server-uri") || env.containsKey("LIGHT-CONFIG-SERVER-URI")
                || env.containsKey("LIGHT_CONFIG_SERVER_URI")) {
            incomplete("startup", "", "Custom or remote loading is outside the local snapshot.");
        }
        try {
            resolution = new Resolution(request.injectionOrder(), config.get(), values.get(), env, sources, findings);
        } catch (RuntimeException _) {
            finding(INVALID_INPUT, ERROR, "config", "", "Invalid injection settings or values structure.",
                    "Check config and values types, keys and expansion limits.");
            return;
        }
        for (String module : request.modules().stream().sorted().toList()) {
            String name = module.equals(SERVER) ? SERVER : CLIENT;
            var template = files.load(name);
            if (template.isEmpty()) continue;
            var schema = schema(name);
            try {
                if (name.equals(SERVER)) server(template.get(), schema);
                else client(template.get(), schema);
                unused(name, schema.keySet());
            } catch (IllegalArgumentException _) {
                finding(INVALID_INPUT, ERROR, name, "", "Invalid mapping or expansion limit reached.",
                        "Check injected keys, mapping types and input size.");
            }
        }
    }

    // Schemas describe field names and scalar types. Their root required lists are not binding rules.
    private static Map<String, Object> schema(String name) throws IOException {
        try (var in = Documents.stock(name + "-schema.json")) {
            var schema = Documents.JSON.readValue(in, Map.class);
            var fields = Documents.mapping(schema.get("properties"));
            if (name.equals(CLIENT)) {
                fields = Documents.mapping(Documents.mapping(fields.get("request")).get("properties"));
            }
            return fields;
        }
    }

    private void finding(String id, String severity, String name, String path, String reason, String action) {
        findings.add(new ReviewReport.Finding(id, severity, name,
                name.equals(VALUES) ? sources.getOrDefault(name, name)
                        : sources.getOrDefault(path, sources.getOrDefault(name, name)), path, "", reason, action));
    }

    private void incomplete(String name, String path, String reason) {
        finding("COV001", "info", name, path, reason, "Verify the affected settings separately.");
    }

    private Optional<Map<String, Object>> keys(String name, Map<String, Object> raw) {
        var fields = new LinkedHashMap<String, Object>();
        var injected = new LinkedHashMap<String, Object>();
        for (var entry : raw.entrySet()) {
            String key = resolution.key(name, entry.getKey());
            if (key == null) {
                incomplete(name, "", "An opaque key prevents checking this section.");
                return Optional.empty();
            }
            (key.equals(entry.getKey()) ? fields : injected).put(key, entry.getValue());
        }
        fields.putAll(injected);
        return Optional.of(fields);
    }

    private Map<String, Object> fields(String name, Map<String, Object> input, Map<String, Object> schema) {
        var result = new HashMap<String, Object>();
        int index = 0;
        for (var entry : input.entrySet()) {
            index++;
            String key = entry.getKey();
            if (!schema.containsKey(key)) {
                finding("CFG102", WARNING, name, prefix(name) + "[entry " + index + "]",
                        "Field is outside the supported section schema.", "Check the spelling against the selected release.");
                continue;
            }
            String path = prefix(name) + "." + key;
            Object value = resolution.field(name, path, entry.getValue());
            if (value == VALUE) {
                incomplete(name, path, "Value unavailable. Dependent checks skipped.");
            } else if (value != null && name.equals(SERVER)) {
                String type = (String) Documents.mapping(schema.get(key)).get("type");
                value = serverValue(key, type, value);
            }
            result.put(key, value);
        }
        return result;
    }

    private Object serverValue(String key, String type, Object value) {
        try {
            if (key.equals("maxTransferFileSize")) return Config.loadLongValue(key, value);
            return switch (type) {
                case "integer" -> Config.loadIntegerValue(key, value);
                case "boolean" -> Config.loadBooleanValue(key, value);
                default -> String.class.cast(value);
            };
        } catch (RuntimeException _) {
            finding(INVALID_INPUT, ERROR, SERVER, "server." + key,
                    "Field cannot bind as " + type + ".", "Correct the field or its override.");
            return VALUE;
        }
    }

    private void server(Map<String, Object> template, Map<String, Object> schema) {
        var keys = keys(SERVER, template);
        if (keys.isEmpty()) return;
        var fields = fields(SERVER, keys.get(), schema);
        if (disabled(fields.get("enableHttp")) && disabled(fields.get("enableHttps"))) {
            finding("SRV001", ERROR, SERVER, "server.enableHttp",
                    "Both HTTP and HTTPS listeners are disabled.", "Enable at least one listener.");
        }
        if (Boolean.TRUE.equals(fields.get("dynamicPort")) && fields.get("minPort") != VALUE
                && fields.get("maxPort") != VALUE && number(fields, "minPort") > number(fields, "maxPort")) {
            finding("SRV001", ERROR, SERVER, "server.minPort",
                    "Dynamic port range is reversed.", "Set minPort at or below maxPort.");
        }
        if (fields.get("workerThreads") instanceof Integer workers && workers <= 0) {
            finding("SRV101", WARNING, SERVER, "server.workerThreads",
                    "The server resets this worker count to 200.", "Specify a positive count or omit the setting.");
        }
        if (Boolean.TRUE.equals(fields.get("enableHttp2")) && number(fields, "readTimeout") > 0) {
            finding("SRV102", WARNING, SERVER, "server.readTimeout",
                    "Read timeout applies to the entire HTTP/2 connection.", "Allow for streaming gaps and idle periods.");
        }
    }

    private static boolean disabled(Object value) {
        return value == null || Boolean.FALSE.equals(value);
    }

    private static int number(Map<String, Object> fields, String key) {
        return fields.get(key) instanceof Integer n ? n : 0;
    }

    private void client(Map<String, Object> template, Map<String, Object> schema) {
        var root = keys(CLIENT, template);
        if (root.isEmpty()) return;
        Object section = resolution.field(CLIENT, CLIENT_REQUEST, root.get().get("request"));
        if (!(section instanceof Map<?, ?>)) {
            incomplete(CLIENT, CLIENT_REQUEST, "No usable request mapping. Client checks skipped.");
            return;
        }
        var requestKeys = keys(CLIENT, Documents.mapping(section));
        if (requestKeys.isEmpty()) return;
        var fields = fields(CLIENT, requestKeys.get(), schema);
        boolean unknown = fields.get("timeout") == VALUE || fields.get("maxRequestRetry") == VALUE;
        fields.values().removeIf(v -> v == VALUE);
        RequestConfig bound;
        try {
            bound = Documents.JSON.convertValue(fields, RequestConfig.class);
        } catch (RuntimeException _) {
            finding(INVALID_INPUT, ERROR, CLIENT, CLIENT_REQUEST,
                    "Cannot bind the request settings.", "Check request field types and overrides.");
            return;
        }
        if (unknown || threshold == 0) return;
        Integer timeout = bound.getTimeout();
        Integer attempts = bound.getMaxRequestRetry();
        if (timeout == null || attempts == null || timeout <= 0 || attempts <= 0) {
            incomplete(CLIENT, CLIENT_REQUEST, "Retry policy needs positive timeout and attempt settings.");
        } else if (timeout < threshold && attempts > 1) {
            finding("CLI101", WARNING, CLIENT, "client.request.timeout",
                    "Request timeout is below policy and the JDK wrapper permits multiple attempts.",
                    "Check replay safety, increase the timeout or use one attempt.");
        }
    }

    private static String prefix(String name) {
        return name.equals(SERVER) ? SERVER : CLIENT_REQUEST;
    }

    private void unused(String name, Set<String> fields) {
        Set<String> unused = resolution.unused();
        for (String field : fields) {
            String path = prefix(name) + "." + field;
            String stock = name + "." + field;
            boolean referenced = resolution.references(stock);
            boolean wrongCase = referenced && unused.stream().anyMatch(stock::equalsIgnoreCase);
            if (unused.contains(stock) || unused.contains(path) || wrongCase) {
                finding("CFG102", WARNING, VALUES, path, "Override is unused by the selected section.",
                        referenced ? "Check the spelling and precedence of " + stock + "."
                                : "The selected template does not reference " + stock + ".");
            }
        }
    }
}
