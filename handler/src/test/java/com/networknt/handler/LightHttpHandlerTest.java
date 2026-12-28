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

import com.networknt.service.SingletonServiceFactory;
import com.networknt.status.Status;
import com.networknt.status.StatusWrapper;
import io.undertow.io.Sender;
import io.undertow.server.HttpServerExchange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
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
    void escapesBackslashesAndQuotesInDescription() {
        handler.setExchangeStatus(exchange, new Status(400, "CUSTOM", "Bad request", "a\\b\"c"));
        assertResponse(new Status(400, "CUSTOM", "Bad request", "a\\\\b\\\"c"));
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
    void wrapperReceivesFallbackAndControlsResponse() {
        var missing = new Status(MISSING);
        StatusWrapper wrapper = (status, request) -> {
            assertSame(exchange, request);
            assertEquals("ERR10042", status.getCode());
            return new Status(502, "CUSTOM", "Custom error", null);
        };
        try (var services = mockStatic(SingletonServiceFactory.class)) {
            services.when(() -> SingletonServiceFactory.getBean(StatusWrapper.class)).thenReturn(wrapper);
            handler.setExchangeStatus(exchange, missing);
        }
        assertResponse(new Status(502, "CUSTOM", "Custom error", ""));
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
