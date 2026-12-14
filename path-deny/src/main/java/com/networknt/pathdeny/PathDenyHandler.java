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
import com.networknt.handler.Handler;
import com.networknt.handler.HandlerChainValidator;
import com.networknt.handler.MiddlewareHandler;
import com.networknt.server.ModuleRegistry;
import io.undertow.Handlers;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.StatusCodes;
import io.undertow.util.URLUtils;
import io.undertow.util.UrlDecodeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public class PathDenyHandler implements MiddlewareHandler, HandlerChainValidator {
    private static final Logger LOG = LoggerFactory.getLogger(PathDenyHandler.class);
    private static final long LOG_INTERVAL = TimeUnit.MINUTES.toNanos(1);
    private static final String RATE_LIMIT_HANDLER = "com.networknt.limit.LimitHandler";

    private final String configName;
    private volatile HttpHandler next;
    private volatile Settings settings;
    private long lastWarning = System.nanoTime() - LOG_INTERVAL;
    private long suppressedWarnings;

    public PathDenyHandler() {
        this(PathDenyConfig.CONFIG_NAME);
    }

    public PathDenyHandler(String configName) {
        this.configName = configName;
        currentSettings();
    }

    @Override
    public void handleRequest(HttpServerExchange exchange) throws Exception {
        PathDenyConfig config = currentSettings().config();
        if (config.isEnabled() && config.hasRules() && deny(exchange, config)) {
            return;
        }
        Handler.next(exchange, next);
    }

    private boolean deny(HttpServerExchange exchange, PathDenyConfig config) {
        String rawPath = rawPath(exchange);
        String decodedPath;
        try {
            // The proxy forwards the raw URI even when Undertow preserves encoded slashes.
            decodedPath = URLUtils.decode(rawPath, StandardCharsets.UTF_8.name(), true, false, new StringBuilder());
        } catch (UrlDecodeException _) {
            exchange.setStatusCode(StatusCodes.BAD_REQUEST);
            exchange.endExchange();
            return true;
        }

        String method = exchange.getRequestMethod().toString();
        var rule = config.match(method, decodedPath, exchange.getRequestPath());
        if (rule == null) {
            return false;
        }
        logDenial(method, rawPath);
        if (rule.status() == 404) {
            setExchangeStatus(exchange, false, "ERR10007", rule.notFoundPath(exchange.getRequestURI(), exchange.getRequestPath()));
        } else {
            setExchangeStatus(exchange, false, "ERR10098");
        }
        return true;
    }

    private static String rawPath(HttpServerExchange exchange) {
        String uri = exchange.getRequestURI();
        if (!exchange.isHostIncludedInRequestURI()) {
            return uri;
        }
        int pathStart = uri.indexOf('/', uri.indexOf("://") + 3);
        return pathStart < 0 ? "/" : uri.substring(pathStart);
    }

    private synchronized void logDenial(String method, String rawPath) {
        long now = System.nanoTime();
        if (now - lastWarning < LOG_INTERVAL) {
            suppressedWarnings++;
            return;
        }
        LOG.warn("Path deny blocked {} {} ({} additional denials since the previous warning)",
                method, rawPath, suppressedWarnings);
        lastWarning = now;
        suppressedWarnings = 0;
    }

    @Override
    public boolean isEnabled() {
        return currentSettings().config().isEnabled();
    }

    @Override
    public HttpHandler getNext() {
        return next;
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

    @Override
    public PathDenyHandler setNext(HttpHandler next) {
        Handlers.handlerNotNull(next);
        this.next = next;
        return this;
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
                settings = reload(mapped, settings);
            }
            return settings;
        }
    }

    private Settings reload(Map<String, Object> mapped, Settings previous) {
        PathDenyConfig replacement;
        try {
            replacement = new PathDenyConfig(configName, mapped);
        } catch (RuntimeException e) {
            if (previous == null) {
                throw e;
            }
            LOG.error("Invalid {} configuration. Keeping the previous path-deny rules.", configName, e);
            return new Settings(mapped, previous.config());
        }
        ModuleRegistry.registerModule(configName, PathDenyConfig.class.getName(),
                Config.getNoneDecryptedInstance().getJsonMapConfigNoCache(configName), null);
        return new Settings(mapped, replacement);
    }

    private record Settings(Map<String, Object> source, PathDenyConfig config) { }
}
