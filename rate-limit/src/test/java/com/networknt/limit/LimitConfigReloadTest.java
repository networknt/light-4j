package com.networknt.limit;

import com.networknt.client.Http2Client;
import com.networknt.client.simplepool.SimpleConnectionState;
import com.networknt.config.Config;
import com.networknt.limit.key.KeyResolver;
import io.undertow.server.HttpServerExchange;
import io.undertow.Handlers;
import io.undertow.Undertow;
import io.undertow.UndertowOptions;
import io.undertow.client.ClientConnection;
import io.undertow.client.ClientRequest;
import io.undertow.client.ClientResponse;
import io.undertow.server.RoutingHandler;
import io.undertow.util.Headers;
import io.undertow.util.Methods;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.xnio.OptionMap;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class LimitConfigReloadTest {
    private Undertow server;
    private URI uri;
    @TempDir
    Path configDirectory;
    private URLClassLoader fixtureLoader;
    private static volatile CountDownLatch entered;
    private static volatile CountDownLatch resume;

    @BeforeEach
    public void setUp() throws Exception {
        Config.getInstance().clear();
        fixtureLoader = new URLClassLoader(new URL[]{configDirectory.toUri().toURL()},
                LimitConfigReloadTest.class.getClassLoader());
        Config.getInstance().setClassLoader(fixtureLoader);
        Config.getNoneDecryptedInstance().setClassLoader(fixtureLoader);
        reload(Map.of("key", "server", "rateLimit", "1/d", "errorCode", 429));
        LimitHandler limitHandler = new LimitHandler();
        limitHandler.setNext(getTestHandler());
        server = Undertow.builder()
                .setServerOption(UndertowOptions.ENABLE_HTTP2, true)
                .addHttpListener(0, "localhost")
                .setHandler(exchange -> exchange.dispatch(limitHandler))
                .build();
        server.start();
        int port = ((InetSocketAddress) server.getListenerInfo().getFirst().getAddress()).getPort();
        uri = URI.create("http://localhost:" + port);
    }

    @AfterEach
    public void tearDown() throws Exception {
        try {
            if (server != null) server.stop();
        } finally {
            try (URLClassLoader loader = fixtureLoader) {
                Config.getInstance().setClassLoader(null);
                Config.getNoneDecryptedInstance().setClassLoader(null);
                Config.getInstance().clear();
            }
        }
    }

    private void reload(Map<String, Object> settings) throws Exception {
        Config.getInstance().getMapper().writeValue(configDirectory.resolve("limit.yml").toFile(), settings);
        Config.getInstance().clear();
    }

    static RoutingHandler getTestHandler() {
        return Handlers.routing()
                .add(Methods.GET, "/", exchange -> {
                    exchange.getResponseSender().send("OK");
                });
    }

    @Test
    void unchangedConfigurationsServeRequestsWhileTheHandlerMonitorIsHeld() throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            for (String name : java.util.List.of(LimitConfig.CONFIG_NAME, "limit-handler-test")) {
                LimitHandler handler = new LimitHandler(name);
                handler.setNext(exchange -> exchange.setStatusCode(204));
                synchronized (handler) {
                    var pending = executor.submit(() -> {
                        HttpServerExchange exchange = new HttpServerExchange(null).setRequestPath("/");
                        handler.handleRequest(exchange);
                        return exchange.getStatusCode();
                    });
                    Assertions.assertEquals(204, pending.get(5, TimeUnit.SECONDS));
                }
            }
        }
    }

    @Test
    public void testLimitReload() throws Exception {
        Assertions.assertEquals(200, sendRequest("/"));
        Assertions.assertEquals(429, sendRequest("/"));
        Config.getInstance().clear();
        Assertions.assertEquals(429, sendRequest("/"), "Refreshing the same exhausted day quota must retain usage");

        reload(Map.of("key", "server", "rateLimit", "2/d", "errorCode", 429));
        Assertions.assertEquals(200, sendRequest("/"));
        Assertions.assertEquals(429, sendRequest("/"), "Raising the quota opens only the additional slot");

        reload(Map.of("key", "server", "rateLimit", "1/d", "errorCode", 503));
        Assertions.assertEquals(503, sendRequest("/"), "A reduced quota applies to outstanding usage");
        reload(Map.of("key", "server", "rateLimit", "1/h", "errorCode", 429));
        Assertions.assertEquals(200, sendRequest("/"), "A newly tracked time unit starts empty");
        Assertions.assertEquals(429, sendRequest("/"));
    }

    public static class PausingResolver implements KeyResolver {
        @Override
        public String resolve(HttpServerExchange exchange) {
            if (exchange.getRequestPath().equals("/paused")) {
                entered.countDown();
                try {
                    Assertions.assertTrue(resume.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
            }
            return "shared";
        }
    }

    public static class ReplacementResolver implements KeyResolver {
        @Override
        public String resolve(HttpServerExchange exchange) {
            return "shared";
        }
    }

    @Test
    void inFlightRejectionUsesItsOriginalLimiterAndStatus() throws Exception {
        entered = new CountDownLatch(1);
        resume = new CountDownLatch(1);
        reload(Map.of("key", "client", "clientIdKeyResolver", PausingResolver.class.getName(),
                "rateLimit", "1/d", "errorCode", 429));
        Assertions.assertEquals(200, sendRequest("/"));
        try (var executor = Executors.newSingleThreadExecutor()) {
            var pending = executor.submit(() -> sendRequest("/paused"));
            try {
                Assertions.assertTrue(entered.await(10, TimeUnit.SECONDS));
                reload(Map.of("key", "client", "clientIdKeyResolver", ReplacementResolver.class.getName(),
                        "rateLimit", "2/d", "errorCode", 503));
                Assertions.assertEquals(200, sendRequest("/"));
                Assertions.assertEquals(200, sendRequest("/"));
                Assertions.assertEquals(503, sendRequest("/"));
            } finally {
                resume.countDown();
            }
            Assertions.assertEquals(429, pending.get(10, TimeUnit.SECONDS));
        }
    }

    private int sendRequest(String path) throws Exception {
        final Http2Client client = Http2Client.getInstance();
        final CountDownLatch latch = new CountDownLatch(1);
        final SimpleConnectionState.ConnectionToken token = client.borrow(uri, Http2Client.WORKER, Http2Client.SSL,
                Http2Client.BUFFER_POOL, OptionMap.create(UndertowOptions.ENABLE_HTTP2, true));
        final ClientConnection connection = (ClientConnection) token.getRawConnection();
        final AtomicReference<ClientResponse> reference = new AtomicReference<>();
        try {
            ClientRequest request = new ClientRequest().setPath(path).setMethod(Methods.GET);
            request.getRequestHeaders().put(Headers.HOST, "localhost");
            connection.getIoThread().execute(() ->
                    connection.sendRequest(request, client.createClientCallback(reference, latch)));
            Assertions.assertTrue(latch.await(10, TimeUnit.SECONDS), "HTTP fixture response timed out");

        } finally {

            client.restore(token);

        }
        return reference.get().getResponseCode();
    }
}
