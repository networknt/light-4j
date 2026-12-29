package com.networknt.apikey;

import com.networknt.client.Http2Client;
import com.networknt.client.simplepool.SimpleConnectionState;
import com.networknt.config.Config;
import com.networknt.exception.ClientException;
import com.networknt.status.Status;
import io.undertow.Handlers;
import io.undertow.Undertow;
import io.undertow.client.ClientConnection;
import io.undertow.client.ClientRequest;
import io.undertow.client.ClientResponse;
import io.undertow.server.HttpHandler;
import io.undertow.server.RoutingHandler;
import io.undertow.util.Headers;
import io.undertow.util.HttpString;
import io.undertow.util.Methods;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.util.SetSystemProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xnio.IoUtils;
import org.xnio.OptionMap;

import java.net.URI;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@SetSystemProperty(key = "light_4j_config_password", value = "light")
public class ApiKeyHandlerTest {
    static final Logger logger = LoggerFactory.getLogger(ApiKeyHandlerTest.class);

    static Undertow server = null;

    @BeforeAll
    public static void setUp() {
        if(server == null) {
            logger.info("starting server");
            HttpHandler handler = getTestHandler();
            // need to pass in the config from the test resources folder here.
            ApiKeyHandler apiKeyHandler = new ApiKeyHandler("apikey");
            apiKeyHandler.setNext(handler);
            server = Undertow.builder()
                    .addHttpListener(17352, "localhost")
                    .setHandler(apiKeyHandler)
                    .build();
            server.start();
        }
    }

    @AfterAll
    public static void tearDown() throws Exception {
        if(server != null) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException ignored) {

            }
            server.stop();
            logger.info("The server is stopped.");
        }
    }

    static RoutingHandler getTestHandler() {
        return Handlers.routing()
                .add(Methods.GET, "/test1", exchange -> exchange.getResponseSender().send("OK"))
                .add(Methods.GET, "/test1/item", exchange -> exchange.getResponseSender().send("OK"))
                .add(Methods.GET, "/test1-admin", exchange -> exchange.getResponseSender().send("OK"))
                .add(Methods.GET, "/test1-other", exchange -> exchange.getResponseSender().send("OK"))
                .add(Methods.GET, "/test2", exchange -> exchange.getResponseSender().send("OK"))
                .add(Methods.GET, "/test3", exchange -> exchange.getResponseSender().send("OK"));
    }

    @Test
    void equivalentPathsRequireAnApiKey() throws Exception {
        try (var client = java.net.http.HttpClient.newHttpClient()) {
            for (String path : java.util.List.of("/test1/item", "//test1/item", "/test1%2Fitem", "/test1%5Citem", "/test1%3Bv=1/item")) {
                assertPath(client, path, null, 401);
                assertPath(client, path, "wrong", 401);
            }
        }
    }

    @Test
    void missingHashedHeaderSkipsTheEntryWithoutAnException() throws Exception {
        var config = ApiKeyConfig.load();
        var previous = config.isHashEnabled();
        var log = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(ApiKeyHandler.class);
        var events = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        events.start();
        log.addAppender(events);
        try (var client = java.net.http.HttpClient.newHttpClient()) {
            config.setHashEnabled(true);
            assertPath(client, "/test1", null, 401);
            Assertions.assertTrue(events.list.stream().noneMatch(event -> event.getThrowableProxy() != null
                    || event.getFormattedMessage().contains("verification failed")));
        } finally {
            config.setHashEnabled(previous);
            log.detachAppender(events);
            events.stop();
        }
    }

    @Test
    void validKeyReachesNextHandlerWithOriginalPath() throws Exception {
        var handler = new ApiKeyHandler();
        handler.setNext(exchange -> exchange.getResponseSender().send(exchange.getRequestPath()));
        var local = Undertow.builder().addHttpListener(0, "127.0.0.1").setHandler(handler).build();
        local.start();
        try (var client = java.net.http.HttpClient.newHttpClient()) {
            int port = ((java.net.InetSocketAddress) local.getListenerInfo().getFirst().getAddress()).getPort();
            String path = "//test1/item";
            var request = java.net.http.HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                    .header("x-gateway-apikey", "abcdefg").timeout(java.time.Duration.ofSeconds(5)).build();
            var response = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
            Assertions.assertEquals(200, response.statusCode());
            Assertions.assertEquals(path, response.body());
        } finally {
            local.stop();
        }
    }

    @Test
    void siblingPathsRequireTheirOwnGrant() throws Exception {
        try (var client = java.net.http.HttpClient.newHttpClient()) {
            Assertions.assertAll(
                    () -> assertPath(client, "/test1/item", "abcdefg", 200),
                    () -> assertPath(client, "/test1-other", null, 401),
                    () -> assertPath(client, "/test1-other", "abcdefg", 401),
                    () -> assertPath(client, "/test1-admin", "abcdefg", 401),
                    () -> assertPath(client, "/test1-admin", "admin-fixture", 200),
                    () -> assertPath(client, "/test3", null, 200));
        }
    }

    private static void assertPath(java.net.http.HttpClient client, String path, String key, int expected) throws Exception {
        var request = java.net.http.HttpRequest.newBuilder(URI.create("http://localhost:17352" + path))
                .timeout(java.time.Duration.ofSeconds(5));
        if (key != null) request.header("x-gateway-apikey", key);
        var response = client.send(request.build(), java.net.http.HttpResponse.BodyHandlers.discarding());
        Assertions.assertEquals(expected, response.statusCode(), path);
    }

    /**
     * Test with a path that is not in the apikey pathPrefixAuths definition. We are expecting return OK.
     *
     * @throws Exception
     */
    @Test
    public void testWithNotConfiguredPath() throws Exception {
        final Http2Client client = Http2Client.getInstance();
        final CountDownLatch latch = new CountDownLatch(1);
        final SimpleConnectionState.ConnectionToken token;

        try {

            token = client.borrow(new URI("http://localhost:17352"), Http2Client.WORKER, Http2Client.SSL, Http2Client.BUFFER_POOL, OptionMap.EMPTY);

        } catch (Exception e) {

            throw new ClientException(e);

        }

        final ClientConnection connection = (ClientConnection) token.getRawConnection();
        final AtomicReference<ClientResponse> reference = new AtomicReference<>();
        try {
            ClientRequest request = new ClientRequest().setPath("/test3").setMethod(Methods.GET);
            request.getRequestHeaders().put(Headers.HOST, "localhost");
            connection.getIoThread().execute(() ->
                    connection.sendRequest(request, client.createClientCallback(reference, latch)));
            Assertions.assertTrue(latch.await(30, TimeUnit.SECONDS), "HTTP fixture response timed out");
        } catch (Exception e) {
            logger.error("Exception: ", e);
            throw new ClientException(e);
        } finally {

            client.restore(token);

        }
        int statusCode = reference.get().getResponseCode();
        String responseBody = reference.get().getAttachment(Http2Client.RESPONSE_BODY);
        Assertions.assertEquals(200, statusCode);
        Assertions.assertEquals("OK", responseBody);
    }

    /**
     * Test with a path that is defined in the pathPrefixAuths list and with a property ApiKey in the right header.
     * We are expecting a positive response of OK.
     *
     * @throws Exception
     */
    @Test
    public void testWithRightPathRightApiKey() throws Exception {
        final Http2Client client = Http2Client.getInstance();
        final CountDownLatch latch = new CountDownLatch(1);
        final SimpleConnectionState.ConnectionToken token;

        try {

            token = client.borrow(new URI("http://localhost:17352"), Http2Client.WORKER, Http2Client.SSL, Http2Client.BUFFER_POOL, OptionMap.EMPTY);

        } catch (Exception e) {

            throw new ClientException(e);

        }

        final ClientConnection connection = (ClientConnection) token.getRawConnection();
        final AtomicReference<ClientResponse> reference = new AtomicReference<>();
        try {
            ClientRequest request = new ClientRequest().setPath("/test1").setMethod(Methods.GET);
            request.getRequestHeaders().put(Headers.HOST, "localhost");
            request.getRequestHeaders().put(new HttpString("x-gateway-apikey"), "abcdefg");
            connection.getIoThread().execute(() ->
                    connection.sendRequest(request, client.createClientCallback(reference, latch)));
            Assertions.assertTrue(latch.await(30, TimeUnit.SECONDS), "HTTP fixture response timed out");
        } catch (Exception e) {
            logger.error("Exception: ", e);
            throw new ClientException(e);
        } finally {

            client.restore(token);

        }
        int statusCode = reference.get().getResponseCode();
        String responseBody = reference.get().getAttachment(Http2Client.RESPONSE_BODY);
        Assertions.assertEquals(200, statusCode);
        Assertions.assertEquals("OK", responseBody);
    }

    @Test
    public void testWithSecondRightPathRightApiKey() throws Exception {
        final Http2Client client = Http2Client.getInstance();
        final CountDownLatch latch = new CountDownLatch(1);
        final SimpleConnectionState.ConnectionToken token;

        try {

            token = client.borrow(new URI("http://localhost:17352"), Http2Client.WORKER, Http2Client.SSL, Http2Client.BUFFER_POOL, OptionMap.EMPTY);

        } catch (Exception e) {

            throw new ClientException(e);

        }

        final ClientConnection connection = (ClientConnection) token.getRawConnection();
        final AtomicReference<ClientResponse> reference = new AtomicReference<>();
        try {
            ClientRequest request = new ClientRequest().setPath("/test1").setMethod(Methods.GET);
            request.getRequestHeaders().put(Headers.HOST, "localhost");
            request.getRequestHeaders().put(new HttpString("authorization"), "xyz");
            connection.getIoThread().execute(() ->
                    connection.sendRequest(request, client.createClientCallback(reference, latch)));
            Assertions.assertTrue(latch.await(30, TimeUnit.SECONDS), "HTTP fixture response timed out");
        } catch (Exception e) {
            logger.error("Exception: ", e);
            throw new ClientException(e);
        } finally {

            client.restore(token);

        }
        int statusCode = reference.get().getResponseCode();
        String responseBody = reference.get().getAttachment(Http2Client.RESPONSE_BODY);
        Assertions.assertEquals(200, statusCode);
        Assertions.assertEquals("OK", responseBody);
    }

    /**
     * Test with a right path and a right header but an unmatched apikey. We are expecting an exception
     * with error code ERR10075 returned.
     *
     * @throws Exception
     */
    @Test
    public void testWithRightPathWrongKey() throws Exception {
        final Http2Client client = Http2Client.getInstance();
        final CountDownLatch latch = new CountDownLatch(1);
        final SimpleConnectionState.ConnectionToken token;

        try {

            token = client.borrow(new URI("http://localhost:17352"), Http2Client.WORKER, Http2Client.SSL, Http2Client.BUFFER_POOL, OptionMap.EMPTY);

        } catch (Exception e) {

            throw new ClientException(e);

        }

        final ClientConnection connection = (ClientConnection) token.getRawConnection();
        final AtomicReference<ClientResponse> reference = new AtomicReference<>();
        try {
            ClientRequest request = new ClientRequest().setPath("/test1").setMethod(Methods.GET);
            request.getRequestHeaders().put(Headers.HOST, "localhost");
            request.getRequestHeaders().put(new HttpString("x-gateway-apikey"), "wrong-key");
            connection.getIoThread().execute(() ->
                    connection.sendRequest(request, client.createClientCallback(reference, latch)));
            Assertions.assertTrue(latch.await(30, TimeUnit.SECONDS), "HTTP fixture response timed out");
        } catch (Exception e) {
            logger.error("Exception: ", e);
            throw new ClientException(e);
        } finally {

            client.restore(token);

        }
        int statusCode = reference.get().getResponseCode();
        String responseBody = reference.get().getAttachment(Http2Client.RESPONSE_BODY);
        Assertions.assertEquals(401, statusCode);
        if(statusCode == 401) {
            Status status = Config.getInstance().getMapper().readValue(responseBody, Status.class);
            Assertions.assertNotNull(status);
            Assertions.assertEquals("ERR10075", status.getCode());
        }
    }

    /**
     * The path is configured for the apikey verification, however, the apikey was put into a wrong header
     * that is not the defined header in the configuration. Expecting an error return with code ERR10057.
     *
     * @throws Exception
     */
    @Test
    public void testWithRightPathWrongHeader() throws Exception {
        final Http2Client client = Http2Client.getInstance();
        final CountDownLatch latch = new CountDownLatch(1);
        final SimpleConnectionState.ConnectionToken token;

        try {

            token = client.borrow(new URI("http://localhost:17352"), Http2Client.WORKER, Http2Client.SSL, Http2Client.BUFFER_POOL, OptionMap.EMPTY);

        } catch (Exception e) {

            throw new ClientException(e);

        }

        final ClientConnection connection = (ClientConnection) token.getRawConnection();
        final AtomicReference<ClientResponse> reference = new AtomicReference<>();
        try {
            ClientRequest request = new ClientRequest().setPath("/test1").setMethod(Methods.GET);
            request.getRequestHeaders().put(Headers.HOST, "localhost");
            request.getRequestHeaders().put(new HttpString("wrong-header"), "abcdefg");
            connection.getIoThread().execute(() ->
                    connection.sendRequest(request, client.createClientCallback(reference, latch)));
            Assertions.assertTrue(latch.await(30, TimeUnit.SECONDS), "HTTP fixture response timed out");
        } catch (Exception e) {
            logger.error("Exception: ", e);
            throw new ClientException(e);
        } finally {

            client.restore(token);

        }
        int statusCode = reference.get().getResponseCode();
        String responseBody = reference.get().getAttachment(Http2Client.RESPONSE_BODY);
        Assertions.assertEquals(401, statusCode);
        if(statusCode == 401) {
            Status status = Config.getInstance().getMapper().readValue(responseBody, Status.class);
            Assertions.assertNotNull(status);
            Assertions.assertEquals("ERR10075", status.getCode());
        }
    }
}
