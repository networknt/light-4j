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

package com.networknt.handler;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.networknt.handler.config.EndpointSource;
import com.networknt.handler.config.HandlerConfig;
import com.networknt.handler.config.PathChain;
import com.networknt.utility.PathTemplateMatcher;
import io.undertow.Undertow;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.HttpString;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@Isolated
class DuplicatePathChainTest {
    private HandlerConfig oldConfig;
    private Map<String, HttpHandler> oldHandlers;
    private Map<String, List<HttpHandler>> oldChains;
    private Map<HttpString, PathTemplateMatcher<String>> oldMatchers;
    private List<HttpHandler> oldDefaultHandlers;

    @BeforeEach
    void isolateRegistry() {
        oldConfig = Handler.config;
        oldHandlers = new HashMap<>(Handler.handlers);
        oldChains = new HashMap<>(Handler.handlerListById);
        oldMatchers = new HashMap<>(Handler.methodToMatcherMap);
        oldDefaultHandlers = Handler.defaultHandlers;
        Handler.handlers.clear();
        Handler.handlerListById.clear();
        Handler.methodToMatcherMap.clear();
        Handler.defaultHandlers = null;
        Handler.config = HandlerConfig.load("handler-duplicate-paths");
    }

    @AfterEach
    void restoreRegistry() {
        Handler.config = oldConfig;
        Handler.handlers.clear();
        Handler.handlers.putAll(oldHandlers);
        Handler.handlerListById.clear();
        Handler.handlerListById.putAll(oldChains);
        Handler.methodToMatcherMap.clear();
        Handler.methodToMatcherMap.putAll(oldMatchers);
        Handler.defaultHandlers = oldDefaultHandlers;
    }

    @Test
    void duplicatePathsKeepFirstChainAndWarnWithoutRegisteringOrphans() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(Handler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            Handler.init();
            Undertow server = Undertow.builder()
                    .addHttpListener(0, "127.0.0.1")
                    .setHandler(new OrchestrationHandler()).build();
            server.start();
            try (HttpClient client = HttpClient.newHttpClient()) {
                InetSocketAddress address = (InetSocketAddress) server.getListenerInfo().getFirst().getAddress();
                URI base = URI.create("http://127.0.0.1:" + address.getPort());
                assertEquals("first", request(client, base.resolve("/duplicate/123"), "GET"));
                assertEquals("second", request(client, base.resolve("/duplicate/123"), "POST"));
                assertEquals("first", request(client, base.resolve("/empty"), "GET"));
                assertEquals("second", request(client, base.resolve("/from-source"), "GET"));
                assertEquals("second", request(client, base.resolve("/reverse/123"), "GET"));
            } finally {
                server.stop();
            }
            // Two named handlers and exactly five reachable path chains.
            List<String> warnings = appender.list.stream()
                    .filter(event -> event.getLevel() == Level.WARN)
                    .map(ILoggingEvent::getFormattedMessage)
                    .filter(message -> message.startsWith("Duplicate handler.yml path"))
                    .toList();
            assertAll(
                    () -> assertEquals(7, Handler.handlerListById.size()),
                    () -> assertEquals(3, warnings.size()),
                    () -> assertEquals(2, warnings.stream().filter(message -> message.contains("GET /duplicate/{id}:")).count()),
                    () -> assertTrue(warnings.stream().anyMatch(message -> message.contains("GET /reverse/{id}:"))));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @ParameterizedTest
    @CsvSource({
            "/compat/{id}, /compat/{id}, false",
            "compat/{id}, /compat/{id}, false",
            "/compat/{id}, compat/{id}, true",
            "compat/{id}, compat/{id}, true"
    })
    void duplicateStartupBehaviorRemainsCompatible(String firstPath, String secondPath, boolean rejects) {
        PathChain first = new PathChain();
        first.setPath(firstPath);
        first.setMethod("GET");
        first.setExec(List.of("first"));
        PathChain duplicate = new PathChain();
        duplicate.setPath(secondPath);
        duplicate.setMethod("GET");
        duplicate.setExec(List.of("second"));
        Handler.config.setPaths(List.of(first, duplicate));
        if (rejects) {
            RuntimeException error = assertThrows(RuntimeException.class, Handler::init);
            assertTrue(error.getMessage().contains("Cannot add path template"));
        } else {
            assertDoesNotThrow(Handler::init);
        }
        // The rejected or skipped chain must not acquire an ID.
        assertEquals(3, Handler.handlerListById.size());
    }

    @Test
    void sourcedDuplicateWithoutSlashStillRejectsStartup() {
        PathChain first = Handler.config.getPaths().getFirst();
        PathChain source = new PathChain();
        source.setSource(NoSlashDuplicateSource.class.getName());
        source.setExec(List.of("second"));
        Handler.config.setPaths(List.of(first, source));
        RuntimeException error = assertThrows(RuntimeException.class, Handler::init);
        assertTrue(error.getMessage().contains("Cannot add path template"));
        assertEquals(3, Handler.handlerListById.size());
    }

    @Test
    void equivalentPatternsWithDifferentParameterNamesStillFail() {
        PathChain first = Handler.config.getPaths().getFirst();
        PathChain equivalent = new PathChain();
        equivalent.setPath("/duplicate/{name}");
        equivalent.setMethod("GET");
        equivalent.setExec(List.of("second"));
        Handler.config.setPaths(List.of(first, equivalent));
        RuntimeException error = assertThrows(RuntimeException.class, Handler::init);
        assertTrue(error.getMessage().contains("Cannot add path template"));
        assertEquals(3, Handler.handlerListById.size());
    }

    @Test
    void duplicatePathWithInvalidExecutionListStillFailsValidation() {
        PathChain first = Handler.config.getPaths().getFirst();
        PathChain duplicate = new PathChain();
        duplicate.setPath(first.getPath());
        duplicate.setMethod(first.getMethod());
        duplicate.setExec(List.of("unknown-handler"));
        Handler.config.setPaths(List.of(first, duplicate));
        RuntimeException error = assertThrows(RuntimeException.class, Handler::init);
        assertTrue(error.getMessage().contains("Unknown handler or chain: unknown-handler"));
        assertEquals(3, Handler.handlerListById.size());
    }

    private static String request(HttpClient client, URI uri, String method) throws Exception {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(uri)
                .method(method, HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        return response.body();
    }

    public static class FirstHandler implements HttpHandler {
        @Override public void handleRequest(HttpServerExchange exchange) {
            exchange.getResponseSender().send("first");
        }
    }

    public static class SecondHandler implements HttpHandler {
        @Override public void handleRequest(HttpServerExchange exchange) {
            exchange.getResponseSender().send("second");
        }
    }

    public static class NoSlashDuplicateSource implements EndpointSource {
        @Override public Iterable<Endpoint> listEndpoints() {
            return List.of(new Endpoint("duplicate/{id}", "GET"));
        }
    }

    public static class DuplicateSource implements EndpointSource {
        @Override public Iterable<Endpoint> listEndpoints() {
            return List.of(new Endpoint("/duplicate/{id}", "GET"),
                    new Endpoint("/from-source", "GET"));
        }
    }
}
