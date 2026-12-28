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

package com.networknt.server;

import io.undertow.UndertowOptions;
import org.junit.jupiter.api.Test;
import org.xnio.Options;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ServerReadTimeoutTest {
    @Test
    void configuredReadTimeoutReachesAcceptedSockets() throws Exception {
        var config = ServerConfig.load("read-timeout-test");
        var server = Server.createBuilder(config).addHttpListener(0, "127.0.0.1")
                .setIoThreads(1).setWorkerThreads(2)
                .setHandler(exchange -> exchange.getResponseSender().send(
                        exchange.getConnection().getOption(Options.READ_TIMEOUT) + "/"
                                + exchange.getConnection().getUndertowOptions().get(UndertowOptions.SHUTDOWN_TIMEOUT)))
                .build();
        server.start();
        try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/"))
                    .timeout(Duration.ofSeconds(5)).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertEquals("5000/1234", response.body());
        } finally {
            server.stop();
        }
    }

    @Test
    void stalledUploadClosesTheConnection() throws Exception {
        var config = ServerConfig.load("read-timeout-test");
        config.setReadTimeout(1000);
        var server = Server.createBuilder(config).addHttpListener(0, "127.0.0.1")
                .setIoThreads(1).setWorkerThreads(2)
                .setHandler(exchange -> exchange.getRequestReceiver().receiveFullBytes(
                        (ex, bytes) -> ex.getResponseSender().send("unexpected"))).build();
        server.start();
        try (var socket = new Socket("127.0.0.1", ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort())) {
            socket.setSoTimeout(6000);
            socket.getOutputStream().write(("POST / HTTP/1.1\r\nHost: localhost\r\n"
                    + "Content-Length: 10\r\n\r\nx").getBytes(StandardCharsets.US_ASCII));
            assertEquals(-1, socket.getInputStream().read());
        } finally {
            server.stop();
        }
    }

    @Test
    void slowResponsesCompleteWithinTheConfiguredBudgetOverTls() throws Exception {
        var config = ServerConfig.load("read-timeout-test");
        var keys = Server.loadKeyStore();
        var km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(keys, ServerConfig.load().getKeyPass().toCharArray());
        var tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tm.init(keys);
        var tls = SSLContext.getInstance("TLS");
        tls.init(km.getKeyManagers(), tm.getTrustManagers(), null);
        var server = Server.createBuilder(config).addHttpsListener(0, "127.0.0.1", tls)
                .setIoThreads(1).setWorkerThreads(2)
                .setHandler(exchange -> exchange.dispatch(() -> {
                    try {
                        TimeUnit.MILLISECONDS.sleep(1200);
                        exchange.getResponseSender().send("done");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        exchange.endExchange();
                    }
                })).build();
        server.start();
        try {
            int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
            var request = HttpRequest.newBuilder(URI.create("https://localhost:" + port + "/"))
                    .timeout(Duration.ofSeconds(10)).build();
            for (var version : List.of(HttpClient.Version.HTTP_1_1, HttpClient.Version.HTTP_2)) {
                try (var client = HttpClient.newBuilder().sslContext(tls).version(version).build()) {
                    var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                    assertEquals(version, response.version());
                    assertEquals(200, response.statusCode());
                    assertEquals("done", response.body());
                }
            }
        } finally {
            server.stop();
        }
    }
}
