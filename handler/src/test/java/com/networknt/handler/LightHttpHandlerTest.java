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

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.networknt.config.Config;
import com.networknt.service.SingletonServiceFactory;
import com.networknt.status.Status;
import com.networknt.status.StatusWrapper;
import io.undertow.Undertow;
import io.undertow.io.Sender;
import io.undertow.server.HttpServerExchange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class LightHttpHandlerTest {
    private static final String MISSING = "ERR_NOT_IN_CATALOG";
    private final LightHttpHandler handler = ignored -> {};
    private final HttpServerExchange exchange = spy(new HttpServerExchange(null));
    private final Sender sender = mock(Sender.class);

    @BeforeEach
    void captureResponse() {
        doReturn(sender).when(exchange).getResponseSender();
    }

    @Test
    void missingStatusObjectFallsBackWithMetadata() {
        var status = new Status(MISSING);
        status.putMetadata("id", 1);
        handler.setExchangeStatus(exchange, status);

        var expected = new Status("ERR10042", MISSING);
        expected.putMetadata("id", 1);
        assertResponse(expected);
    }

    @Test
    void missingCodeFallsBack() {
        handler.setExchangeStatus(exchange, MISSING);
        assertResponse(new Status("ERR10042", MISSING));
    }

    @Test
    void missingCodeWithMetadataFallsBack() {
        handler.setExchangeStatus(exchange, MISSING, Map.of("id", 1));
        var expected = new Status("ERR10042", MISSING);
        expected.putMetadata("id", 1);
        assertResponse(expected);
    }

    @Test
    void missingCodeWithLoggingDisabledFallsBack() {
        handler.setExchangeStatus(exchange, false, MISSING);
        assertResponse(new Status("ERR10042", MISSING));
    }

    @Test
    void descriptionSurvivesJsonRoundTrip() throws Exception {
        String description = "a\\b\"c\n\r\t\b\f" + (char) 1;
        var status = new Status(400, "CUSTOM", "Bad request", description);
        handler.setExchangeStatus(exchange, status);
        var body = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(sender).send(body.capture());
        var response = Config.getInstance().getMapper().readValue(body.getValue(), Map.class);
        assertEquals(description, response.get("description"));
        assertEquals(description, status.getDescription());
    }

    @Test
    void stringOverloadsResolveBeforeDispatchingToOverride() {
        LightHttpHandler custom = new LightHttpHandler() {
            @Override
            public void handleRequest(HttpServerExchange request) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void setExchangeStatus(HttpServerExchange request, Status status) {
                assertEquals("ERR10042", status.getCode());
                assertEquals(400, status.getStatusCode());
                request.setStatusCode(status.getStatusCode());
            }
        };
        custom.setExchangeStatus(exchange, MISSING);
        assertEquals(400, exchange.getStatusCode());
        exchange.setStatusCode(200);
        custom.setExchangeStatus(exchange, MISSING, Map.of("id", 1));
        assertEquals(400, exchange.getStatusCode());
    }

    @Test
    void missingCodeRetainsConstructorMetadata() {
        var metadata = Map.<String, Object>of("id", 1);
        var missing = new Status(MISSING, metadata);
        assertEquals(metadata, missing.getMetadata());
        handler.setExchangeStatus(exchange, missing);
        assertResponse(new Status("ERR10042", metadata, MISSING));
    }

    @Test
    void fallbackLogsOriginalCodeOnlyWhenLoggingIsEnabled() {
        var logger = (Logger) LightHttpHandler.logger;
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        var catalog = Status.getConfig();
        String code = "DOWN1";
        var previous = catalog.put(code, Map.of("description", "Downstream failed"));
        try {
            handler.setExchangeStatus(exchange, false, code);
            assertTrue(events.list.stream().noneMatch(event -> event.getFormattedMessage().contains(code)));
            var resolved = LightHttpHandler.resolveStatus(code);
            assertEquals("Downstream failed", resolved.getDescription());
            assertTrue(events.list.stream().anyMatch(event -> event.getFormattedMessage().contains(code)));
        } finally {
            logger.detachAppender(events);
            events.stop();
            if (previous == null) catalog.remove(code);
            else catalog.put(code, previous);
        }
    }

    @Test
    void incompleteCatalogEntryRetainsErrorDetails() {
        var catalog = Status.getConfig();
        String code = "ERR_NO_HTTP_CODE";
        catalog.put(code, Map.of("message", "Failed", "description", "Reason", "severity", "WARN"));
        try {
            var status = LightHttpHandler.resolveStatus(code);
            assertEquals(400, status.getStatusCode());
            assertEquals("ERR10042", status.getCode());
            assertEquals("Failed", status.getMessage());
            assertEquals("Reason", status.getDescription());
            assertEquals("WARN", status.getSeverity());
            handler.setExchangeStatus(exchange, new Status(code, Map.of("id", 1)));
            status.putMetadata("id", 1);
            assertResponse(status);
        } finally {
            catalog.remove(code);
        }
    }

    @Test
    void explicitStatusWithoutDescriptionKeepsItsHttpCode() {
        handler.setExchangeStatus(exchange, new Status(503, MISSING, "Unavailable", null));
        assertResponse(new Status(503, MISSING, "Unavailable", ""));
    }

    @Test
    void catalogEntryWithoutDescriptionKeepsItsHttpCode() {
        var catalog = Status.getConfig();
        String code = "ERR_NO_DESCRIPTION";
        catalog.put(code, Map.of("statusCode", 503, "message", "Unavailable"));
        try {
            handler.setExchangeStatus(exchange, code);
            assertResponse(new Status(503, code, "Unavailable", ""));
            var status = new Status(code, Map.of("id", 1));
            assertEquals(503, status.getStatusCode());
            assertEquals("", status.getDescription());
        } finally {
            catalog.remove(code);
        }
    }

    @Test
    void wrapperCanMapOriginalCodeAndUnresolvedResultsFallBackOverHttp() throws Exception {
        StatusWrapper wrapper = (status, request) -> MISSING.equals(status.getCode())
                ? new Status(503, "CUSTOM", "Custom error", null) : new Status(MISSING);
        var server = Undertow.builder().setIoThreads(1).addHttpListener(0, "127.0.0.1").setHandler(request -> {
            // Mockito static mocks are scoped to the thread processing the request.
            try (var services = mockStatic(SingletonServiceFactory.class)) {
                services.when(() -> SingletonServiceFactory.getBean(StatusWrapper.class)).thenReturn(wrapper);
                String code = "/mapped".equals(request.getRequestPath()) ? MISSING : "ERR10042";
                handler.setExchangeStatus(request, new Status(code));
            }
        }).build();
        server.start();
        try (var client = HttpClient.newHttpClient()) {
            int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
            assertHttpResponse(client, port, "/mapped", new Status(503, "CUSTOM", "Custom error", ""));
            assertHttpResponse(client, port, "/unresolved", new Status("ERR10042", MISSING));
        } finally {
            server.stop();
        }
    }

    private static void assertHttpResponse(HttpClient client, int port, String path, Status expected) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(expected.getStatusCode(), response.statusCode());
        assertEquals(expected.toStringConditionally(), response.body());
    }

    @Test
    void missingFallbackEntryStillReturnsAnErrorResponse() {
        var catalog = Status.getConfig();
        Object entry = catalog.remove("ERR10042");
        try {
            handler.setExchangeStatus(exchange, MISSING);
        } finally {
            if (entry != null) catalog.put("ERR10042", entry);
        }
        assertResponse(new Status("ERR10042", MISSING));
    }

    private void assertResponse(Status expected) {
        assertEquals(expected.getStatusCode(), exchange.getStatusCode());
        verify(sender).send(expected.toStringConditionally());
    }
}
