/*
 * Copyright (c) 2016 Network New Technologies Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.networknt.pathdeny;

import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import com.networknt.config.JsonMapper;
import com.networknt.handler.Handler;
import com.networknt.handler.HandlerChainValidator;
import com.networknt.handler.MiddlewareHandler;
import com.networknt.server.ModuleRegistry;
import io.undertow.Handlers;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.PathTemplateMatcher;
import io.undertow.util.StatusCodes;
import io.undertow.util.URLUtils;
import io.undertow.util.UrlDecodeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class PathDenyHandler implements MiddlewareHandler, HandlerChainValidator {
    private static final Logger LOG = LoggerFactory.getLogger(PathDenyHandler.class);
    private static final String CONFIG_NAME = "path-deny";
    private static final String RATE_LIMIT_HANDLER = "com.networknt.limit.LimitHandler";

    private final String configName;
    private volatile HttpHandler next;
    private volatile Settings settings;

    public PathDenyHandler() {
        this(CONFIG_NAME);
    }

    public PathDenyHandler(String configName) {
        this.configName = configName;
        currentSettings();
    }

    @Override
    public void handleRequest(HttpServerExchange exchange) throws Exception {
        Settings current = currentSettings();
        if (current.enabled() && !current.rules().isEmpty()) {
            String requestUri = exchange.getRequestURI();
            String rawPath = requestUri;
            if (exchange.isHostIncludedInRequestURI()) {
                int pathStart = requestUri.indexOf('/', requestUri.indexOf("://") + 3);
                rawPath = pathStart < 0 ? "/" : requestUri.substring(pathStart);
            }

            // The proxy forwards the raw URI. Decode its path once, even when Undertow preserves
            // encoded separators in getRequestPath(). Compare against the parsed path as well.
            String forwardedPath;
            try {
                forwardedPath = normalize(URLUtils.decode(rawPath, StandardCharsets.UTF_8.name(),
                        true, false, new StringBuilder()));
            } catch (UrlDecodeException e) {
                exchange.setStatusCode(StatusCodes.BAD_REQUEST);
                exchange.endExchange();
                return;
            }
            String parsedPath = normalize(exchange.getRequestPath());
            String method = exchange.getRequestMethod().toString();
            for (Rule rule : current.rules()) {
                if (rule.matchesMethod(method) && (rule.matchesPath(forwardedPath) || rule.matchesPath(parsedPath))) {
                    LOG.warn("Path deny blocked {} {}", method, rawPath);
                    setExchangeStatus(exchange, rule.errorCode());
                    return;
                }
            }
        }
        Handler.next(exchange, next);
    }

    @Override
    public HttpHandler getNext() {
        return next;
    }

    @Override
    public MiddlewareHandler setNext(HttpHandler next) {
        Handlers.handlerNotNull(next);
        this.next = next;
        return this;
    }

    @Override
    public boolean isEnabled() {
        return currentSettings().enabled();
    }

    @Override
    public void validateChain(List<HttpHandler> chain, int index, String location) {
        for (HttpHandler handler : chain.subList(0, index)) {
            if (handler.getClass().getName().equals(RATE_LIMIT_HANDLER)) {
                LOG.warn("PathDenyHandler follows LimitHandler in {}. Move path-deny before rate limiting "
                        + "so blocked requests do not consume quota.", location);
                return;
            }
        }
    }

    private Settings currentSettings() {
        Config config = Config.getInstance();
        Map<String, Object> mapped = config.getJsonMapConfig(configName);
        Settings current = settings;
        if (current != null && current.source() == mapped) {
            return current;
        }
        synchronized (this) {
            mapped = config.getJsonMapConfig(configName);
            if (settings == null || settings.source() != mapped) {
                Settings replacement = parse(mapped);
                ModuleRegistry.registerModule(configName, getClass().getName(),
                        Config.getNoneDecryptedInstance().getJsonMapConfigNoCache(configName), null);
                settings = replacement;
            }
            return settings;
        }
    }

    private Settings parse(Map<String, Object> mapped) {
        Object enabledValue = mapped == null ? null : mapped.get("enabled");
        boolean enabled = enabledValue != null && Config.loadBooleanValue("enabled", enabledValue);
        Object configuredRules = mapped == null ? null : mapped.get("rules");
        if (configuredRules == null) {
            return new Settings(mapped, enabled, List.of());
        }
        if (configuredRules instanceof String json) {
            configuredRules = JsonMapper.string2List(json);
        }
        if (!(configuredRules instanceof List<?> rules)) {
            throw new ConfigException(configName + ".rules must be a list");
        }
        List<Rule> compiled = new ArrayList<>();
        for (Object entry : rules) {
            if (!(entry instanceof Map<?, ?> rule)) {
                throw new ConfigException(configName + ".rules entries must be objects");
            }
            compiled.add(compile(rule));
        }
        return new Settings(mapped, enabled, List.copyOf(compiled));
    }

    private Rule compile(Map<?, ?> rule) {
        if (!(rule.get("path") instanceof String path) || !path.startsWith("/")
                || path.contains("?") || path.contains("#")) {
            throw new ConfigException(configName + " rule path must be an absolute path without a query or fragment");
        }
        String normalized = normalize(path);
        String match = rule.get("match") == null ? "exact" : rule.get("match").toString();
        String status = rule.get("status") == null ? "403" : rule.get("status").toString();
        String errorCode = switch (status) {
            case "403" -> "ERR10098";
            case "404" -> "ERR10099";
            default -> throw new ConfigException(configName + " rule status must be 403 or 404");
        };

        Set<String> methods = new HashSet<>();
        if (rule.get("methods") != null) {
            if (!(rule.get("methods") instanceof List<?> configuredMethods)) {
                throw new ConfigException(configName + " rule methods must be a list");
            }
            for (Object method : configuredMethods) {
                if (!(method instanceof String name) || !name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) {
                    throw new ConfigException(configName + " rule methods must contain HTTP method names");
                }
                methods.add(name);
            }
        }

        // Compile each template independently so overlapping rules can have different methods.
        PathTemplateMatcher<Boolean> template = switch (match) {
            case "exact", "prefix" -> null;
            case "template" -> new PathTemplateMatcher<Boolean>().add(normalized, Boolean.TRUE);
            default -> throw new ConfigException(configName + " rule match must be exact, prefix or template");
        };
        return new Rule(normalized, match, Set.copyOf(methods), errorCode, template);
    }

    private static String normalize(String path) {
        var segments = new ArrayDeque<String>();
        for (String segment : path.split("/")) {
            switch (segment) {
                case "", "." -> { }
                case ".." -> segments.pollLast();
                default -> segments.addLast(segment);
            }
        }
        return "/" + String.join("/", segments).toLowerCase(Locale.ROOT);
    }

    private record Settings(Map<String, Object> source, boolean enabled, List<Rule> rules) { }

    private record Rule(String path, String match, Set<String> methods, String errorCode,
                        PathTemplateMatcher<Boolean> template) {
        boolean matchesMethod(String method) {
            return methods.isEmpty() || methods.contains(method);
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
