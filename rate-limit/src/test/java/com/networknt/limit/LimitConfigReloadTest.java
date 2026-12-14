package com.networknt.limit;

import com.networknt.client.Http2Client;
import com.networknt.client.simplepool.SimpleConnectionState;
import com.networknt.config.Config;
import com.networknt.exception.ClientException;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xnio.IoUtils;
import org.xnio.OptionMap;

import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

public class LimitConfigReloadTest {
    static final Logger logger = LoggerFactory.getLogger(LimitConfigReloadTest.class);
    static Undertow server = null;
    @TempDir
    static Path configDirectory;
    private static URLClassLoader fixtureLoader;

    @BeforeAll
    public static void setUp() throws Exception {
        Config.getInstance().clear();
        fixtureLoader = new URLClassLoader(new URL[]{configDirectory.toUri().toURL()},
                LimitConfigReloadTest.class.getClassLoader());
        Config.getInstance().setClassLoader(fixtureLoader);
        Config.getNoneDecryptedInstance().setClassLoader(fixtureLoader);
        if (server == null) {
            logger.info("starting server");
            // Load initial config
            Config.getInstance().getMapper().writeValue(
                    configDirectory.resolve("limit.yml").toFile(),
                    java.util.Map.of(
                            "enabled", true,
                            "concurrentRequest", 1,
                            "queueSize", -1,
                            "errorCode", 429,
                            "key", "server",
                            "rateLimit", "1/m"
                    )
            );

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

    @AfterAll
    public static void tearDown() throws Exception {
        try {
            if (server != null) {
                server.stop();
                logger.info("The server is stopped.");
            }
        } finally {
            if (fixtureLoader != null) {
                try (URLClassLoader loader = fixtureLoader) {
                    Config.getInstance().setClassLoader(null);
                    Config.getNoneDecryptedInstance().setClassLoader(null);
                }
            }
        }
    }

    static RoutingHandler getTestHandler() {
        return Handlers.routing()
                .add(Methods.GET, "/", exchange -> {
                    exchange.getResponseSender().send("OK");
                });
    }

    @Test
    public void testLimitReload() throws Exception {
        Assertions.assertEquals(1, LimitConfig.load().getRateLimit().getFirst().getValue());
        Assertions.assertEquals(200, sendRequest());
        Assertions.assertEquals(429, sendRequest(), "The initial quota should reject the second request");

        // Increase the quota while keeping the same window.
        Config.getInstance().getMapper().writeValue(
                configDirectory.resolve("limit.yml").toFile(),
                java.util.Map.of(
                        "enabled", true,
                        "concurrentRequest", 100,
                        "queueSize", -1,
                        "errorCode", 429,
                        "key", "server",
                        "rateLimit", "100/m"
                )
        );

        Config.getInstance().clear();
        Assertions.assertEquals(100, LimitConfig.load().getRateLimit().getFirst().getValue());
        for(int i=0; i<5; i++) {
            Assertions.assertEquals(200, sendRequest(), "Request " + i + " should succeed after reload");
        }
    }

    private int sendRequest() throws Exception {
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
            ClientRequest request = new ClientRequest().setPath("/").setMethod(Methods.GET);
            request.getRequestHeaders().put(Headers.HOST, "localhost");
            connection.sendRequest(request, client.createClientCallback(reference, latch));
            latch.await();
        } catch (Exception e) {
            logger.error("Exception: ", e);
            throw new ClientException(e);
        } finally {

            client.restore(token);

        }
        return reference.get().getResponseCode();
    }
}
