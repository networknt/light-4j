package com.networknt.client.oauth;

import com.networknt.client.ClientConfig;
import com.networknt.config.Config;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;

public class ProxyHostTest {
    public static final String CONFIG_NAME = "client-proxy";
    private static Map<String, Object> previousClient;

    @BeforeAll
    static void installProxySettings() {
        Config cache = Config.getInstance();
        previousClient = cache.getJsonMapConfig(ClientConfig.CONFIG_NAME);
        cache.putInConfigCache(ClientConfig.CONFIG_NAME, cache.getJsonMapConfig(CONFIG_NAME));
    }

    @AfterAll
    static void restoreClientSettings() {
        Config.getInstance().putInConfigCache(ClientConfig.CONFIG_NAME, previousClient);
    }

    @Test
    public void testKeyRequest() {
        TokenKeyRequest request = new TokenKeyRequest("001");
        Assertions.assertEquals("proxy.lightapi.net", request.getProxyHost());
        Assertions.assertEquals(3128, request.getProxyPort());
    }

    @Test
    public void testClientCredentialsRequest() {
        ClientCredentialsRequest request = new ClientCredentialsRequest(null);
        Assertions.assertEquals("proxy.lightapi.net", request.getProxyHost());
        Assertions.assertEquals(3128, request.getProxyPort());
    }

    @Test
    public void testAuthorizationCodeRequest() {
        AuthorizationCodeRequest request = new AuthorizationCodeRequest();
        Assertions.assertEquals("proxy.lightapi.net", request.getProxyHost());
        Assertions.assertEquals(3128, request.getProxyPort());
    }

    @Test
    public void testClientAuthenticatedUserRequest() {
        ClientAuthenticatedUserRequest request = new ClientAuthenticatedUserRequest("Employee", "userId", "admin");
        Assertions.assertEquals("proxy.lightapi.net", request.getProxyHost());
        Assertions.assertEquals(3128, request.getProxyPort());
    }

}
