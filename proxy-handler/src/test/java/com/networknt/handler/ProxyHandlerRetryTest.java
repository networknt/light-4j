package com.networknt.handler;

import io.undertow.Undertow;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.handlers.proxy.LoadBalancingProxyClient;
import io.undertow.server.handlers.proxy.ProxyCallback;
import io.undertow.server.handlers.proxy.ProxyClient;
import io.undertow.server.handlers.proxy.ProxyConnection;
import org.junit.jupiter.api.Test;

import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProxyHandlerRetryTest {
    @Test
    void longestSegmentMatchOverridesBothGlobalAndTargetRetries() throws Exception {
        LinkedHashMap<String, Integer> limits = new LinkedHashMap<>();
        limits.put("/pay", 0);
        limits.put("/pay/status", 1);
        limits.put("/read", 4);
        for (Map<String, Integer> order : java.util.List.of(limits, limits.reversed())) {
            verifyAttempts(order, 3, Map.of("/pay", 1, "/pay/42", 1, "/pay/status/42", 2,
                    "/payments", 4, "/read", 5, "/other", 4));
        }
    }

    @Test
    void absentLimitsKeepTheGreaterOfGlobalAndTargetRetries() throws Exception {
        verifyAttempts(null, 1, Map.of("/pay", 3));
        verifyAttempts(null, 3, Map.of("/pay", 4));
    }

    @Test
    void retriesOnlyIdempotentRequestsAfterBackendDisconnects() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        Undertow backend = Undertow.builder().addHttpListener(0, "127.0.0.1")
                .setIoThreads(1).setWorkerThreads(2).setHandler(exchange -> {
                    requests.incrementAndGet();
                    exchange.getConnection().close();
                }).build();
        backend.start();
        try {
            // Undertow excludes previously attempted hosts. Give each attempt a distinct pool.
            URI endpoint = uri(backend, "/");
            LoadBalancingProxyClient client = new LoadBalancingProxyClient()
                    .addHost(endpoint).addHost(endpoint).addHost(endpoint);
            ProxyHandler proxy = ProxyHandler.builder()
                    .setProxyClient(client)
                    .setMaxConnectionRetries(0)
                    .setPathPrefixMaxConnectionRetries(Map.of("/retry", 2, "/once", 0))
                    .build();
            Undertow frontend = Undertow.builder().addHttpListener(0, "127.0.0.1")
                    .setIoThreads(1).setWorkerThreads(2).setHandler(proxy).build();
            frontend.start();
            try {
                assertAttempts(frontend, requests, "GET", "/retry", 3);
                assertAttempts(frontend, requests, "GET", "/once", 1);
                assertAttempts(frontend, requests, "POST", "/retry", 1);
            } finally {
                frontend.stop();
            }
        } finally {
            backend.stop();
        }
    }

    private URI uri(Undertow server, String path) {
        int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private void assertAttempts(Undertow server, AtomicInteger attempts, String method, String path,
                                int expected) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) uri(server, path).toURL().openConnection();
        connection.setRequestMethod(method);
        connection.setReadTimeout(5000);
        try {
            assertEquals(503, connection.getResponseCode());
            assertEquals(expected, attempts.getAndSet(0), method + " " + path);
        } finally {
            connection.disconnect();
        }
    }

    private void verifyAttempts(Map<String, Integer> limits, int targetRetries,
                                Map<String, Integer> expected) throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        ProxyClient client = new ProxyClient() {
            private final MaxRetriesProxyTarget target = () -> targetRetries;

            @Override
            public ProxyTarget findTarget(HttpServerExchange exchange) {
                return target;
            }

            @Override
            public void getConnection(ProxyTarget target, HttpServerExchange exchange,
                                      ProxyCallback<ProxyConnection> callback, long timeout, TimeUnit unit) {
                attempts.incrementAndGet();
                callback.failed(exchange);
            }
        };
        ProxyHandler.Builder builder = ProxyHandler.builder().setProxyClient(client).setMaxConnectionRetries(2);
        if (limits != null) builder.setPathPrefixMaxConnectionRetries(limits);
        Undertow server = Undertow.builder().addHttpListener(0, "127.0.0.1")
                .setIoThreads(1).setWorkerThreads(2).setHandler(builder.build()).build();
        server.start();
        try {
            for (var route : expected.entrySet()) {
                assertAttempts(server, attempts, "GET", route.getKey(), route.getValue());
            }
        } finally {
            server.stop();
        }
    }
}
