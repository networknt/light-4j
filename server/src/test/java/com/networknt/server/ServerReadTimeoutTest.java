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

import org.junit.jupiter.api.Test;
import org.xnio.Options;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ServerReadTimeoutTest {
    @Test
    void configuredReadTimeoutReachesAcceptedSockets() throws Exception {
        var config = ServerConfig.load("read-timeout-test");
        var server = Server.createBuilder(config).addHttpListener(0, "127.0.0.1")
                .setIoThreads(1).setWorkerThreads(2)
                .setHandler(exchange -> exchange.getResponseSender().send(
                        String.valueOf(exchange.getConnection().getOption(Options.READ_TIMEOUT))))
                .build();
        server.start();
        try (var client = HttpClient.newHttpClient()) {
            int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/"))
                    .timeout(Duration.ofSeconds(5)).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertEquals("5000", response.body());
        } finally {
            server.stop();
        }
    }
}
