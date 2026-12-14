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

package com.networknt.limit;

import com.networknt.client.Http2Client;
import com.networknt.client.simplepool.SimpleConnectionState;
import com.networknt.config.Config;
import com.networknt.exception.ClientException;
import com.networknt.limit.key.KeyResolver;
import com.networknt.service.SingletonServiceFactory;
import io.undertow.Handlers;
import io.undertow.Undertow;
import io.undertow.UndertowOptions;
import io.undertow.client.ClientConnection;
import io.undertow.client.ClientRequest;
import io.undertow.client.ClientResponse;
import io.undertow.server.HttpHandler;
import io.undertow.server.RoutingHandler;
import io.undertow.util.Headers;
import io.undertow.util.Methods;
import org.junit.jupiter.api.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xnio.IoUtils;
import org.xnio.OptionMap;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;


/**
 * Created by steve on 23/09/16.
 */
public class LimitHandlerTest {
    static final Logger logger = LoggerFactory.getLogger(LimitHandlerTest.class);
    static final String CONFIG_NAME = "limit-handler-test";
    static LimitConfig config;
    private java.util.Map<String, Object> previousConfig;
    static Undertow server = null;

    @BeforeEach
    public void setUp() {
        previousConfig = Config.getInstance().getJsonMapConfig(LimitConfig.CONFIG_NAME);
        Config.getInstance().putInConfigCache(LimitConfig.CONFIG_NAME,
                Config.getInstance().getJsonMapConfig(CONFIG_NAME));
        config = LimitConfig.load();
        if(server == null) {
            logger.info("starting serverconfig");
            HttpHandler handler = getTestHandler();
            LimitHandler limitHandler = new LimitHandler();
            limitHandler.setNext(handler);
            handler = limitHandler;
            server = Undertow.builder()
                    .setServerOption(UndertowOptions.ENABLE_HTTP2, true)
                    .addHttpListener(7080, "localhost")
                    .setHandler(handler)
                    .build();
            server.start();
        }
    }

    @AfterEach
    public void tearDown() throws Exception {
        if(server != null) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException ignored) {

            }
            server.stop();
            server = null;
            logger.info("The server is stopped.");
        }
        Config.getInstance().clearConfigCache(LimitConfig.CONFIG_NAME);
        if (previousConfig != null) {
            Config.getInstance().putInConfigCache(LimitConfig.CONFIG_NAME, previousConfig);
        }
    }

    static RoutingHandler getTestHandler() {
        return Handlers.routing()
                .add(Methods.GET, "/", exchange -> {
                    exchange.getResponseSender().send("OK");
                });
    }

    @Test
    public void testOneRequest() throws Exception {
        ClientResponse response = sendRequest("/");
        int statusCode = response.getResponseCode();
        String body = response.getAttachment(Http2Client.RESPONSE_BODY);
        Assertions.assertEquals(200, statusCode);
        if(statusCode == 200) {
            Assertions.assertEquals("OK", body);
        }
    }

    @Test
    public void zeroQuotaOmitsRetryAndResetOnHttpResponse() throws Exception {
        ClientResponse response = sendRequest("/blocked");
        Assertions.assertEquals(429, response.getResponseCode());
        Assertions.assertEquals("0", response.getResponseHeaders().getFirst("RateLimit-Remaining"));
        Assertions.assertFalse(response.getResponseHeaders().contains("Retry-After"));
        Assertions.assertFalse(response.getResponseHeaders().contains("RateLimit-Reset"));
    }

    private ClientResponse sendRequest(String path) throws Exception {
        final Http2Client client = Http2Client.getInstance();
        final CountDownLatch latch = new CountDownLatch(1);
        final SimpleConnectionState.ConnectionToken token;

        try {

            token = client.borrow(new URI("http://localhost:7080"), Http2Client.WORKER, Http2Client.SSL, Http2Client.BUFFER_POOL, OptionMap.create(UndertowOptions.ENABLE_HTTP2, true));

        } catch (Exception e) {

            throw new ClientException(e);

        }

        final ClientConnection connection = (ClientConnection) token.getRawConnection();
        final AtomicReference<ClientResponse> reference = new AtomicReference<>();
        try {
            ClientRequest request = new ClientRequest().setPath(path).setMethod(Methods.GET);
            request.getRequestHeaders().put(Headers.HOST, "localhost");
            connection.getIoThread().execute(() ->
                    connection.sendRequest(request, client.createClientCallback(reference, latch)));
            Assertions.assertTrue(latch.await(10, TimeUnit.SECONDS), "HTTP fixture response timed out");
        } catch (Exception e) {
            logger.error("Exception: ", e);
            throw new ClientException(e);
        } finally {

            client.restore(token);

        }
        return reference.get();
    }

    public String callApi() throws Exception {
        final Http2Client client = Http2Client.getInstance();
        final CountDownLatch latch = new CountDownLatch(1);
        final SimpleConnectionState.ConnectionToken token;

        try {

            token = client.borrow(new URI("http://localhost:7080"), Http2Client.WORKER, Http2Client.BUFFER_POOL, OptionMap.EMPTY);

        } catch (Exception e) {

            throw new ClientException(e);

        }

        final ClientConnection connection = (ClientConnection) token.getRawConnection();
        final AtomicReference<ClientResponse> reference = new AtomicReference<>();
        try {
            ClientRequest request = new ClientRequest().setPath("/").setMethod(Methods.GET);
            request.getRequestHeaders().put(Headers.HOST, "localhost");
            connection.getIoThread().execute(() ->
                    connection.sendRequest(request, client.createClientCallback(reference, latch)));
            Assertions.assertTrue(latch.await(10, TimeUnit.SECONDS), "HTTP fixture response timed out");
        } catch (Exception e) {
            logger.error("Exception: ", e);
            throw new ClientException(e);
        } finally {

            client.restore(token);

        }
        return reference.get().getAttachment(Http2Client.RESPONSE_BODY) + ":" + reference.get().getResponseCode();
    }

    @Test
    public void testMoreRequests() throws Exception {
        // Even across a minute boundary, 24 requests exceed two windows of 10.
        // Bound the burst so scheduler speed cannot change that precondition.
        List<Callable<String>> tasks = Collections.nCopies(24, this::callApi);
        try (ExecutorService executorService = Executors.newFixedThreadPool(2)) {
            List<Future<String>> futures = executorService.invokeAll(tasks, 10, TimeUnit.SECONDS);
            List<String> resultList = new ArrayList<>(futures.size());
            for (Future<String> future : futures) {
                Assertions.assertFalse(future.isCancelled(),
                        "HTTP burst did not finish within 10 seconds; a request timed out");
                resultList.add(future.get());
            }
            List<String> errorList = resultList.stream()
                    .filter(r -> r.contains(":" + config.getErrorCode())).toList();
            Assertions.assertFalse(errorList.isEmpty(), "The burst must exceed the configured quota");
        }
    }
}
