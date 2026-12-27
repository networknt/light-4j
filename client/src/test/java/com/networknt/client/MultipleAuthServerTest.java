package com.networknt.client;

import com.networknt.client.oauth.TokenKeyRequest;
import com.networknt.config.Config;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.networknt.client.ClientConfig.CLIENT_CREDENTIALS;
import static com.networknt.client.ClientConfig.SERVICE_ID_AUTH_SERVERS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Test the client.yml with multiple auth servers in the configuration for
 * client credentials and key.
 */
public class MultipleAuthServerTest {
    public static final String CONFIG_NAME = "client-multiple";
    private static Map<String, Object> previousClient;
    static ClientConfig config;

    @BeforeAll
    public static void beforeClass() {
        Config cache = Config.getInstance();
        previousClient = cache.getJsonMapConfig(ClientConfig.CONFIG_NAME);
        cache.putInConfigCache(ClientConfig.CONFIG_NAME, cache.getJsonMapConfig(CONFIG_NAME));
        config = ClientConfig.get();
    }

    @AfterAll
    static void restoreClientSettings() {
        Config.getInstance().putInConfigCache(ClientConfig.CONFIG_NAME, previousClient);
    }

    @Test
    public void multipleAuthServerTrue() {
        assertTrue(config.isMultipleAuthServers());
    }
    @Test
    public void pathPrefixServiceExists() {
        Map<String, String> pathPrefixServices = config.getPathPrefixServices();
        assertTrue(pathPrefixServices.size() > 0);
    }

    @Test
    public void ccAuthServersMapExists() {
        Map<String, Object> tokenConfig = config.getTokenConfig();
        Map<String, Object> ccMap = (Map<String, Object>)tokenConfig.get(CLIENT_CREDENTIALS);
        Map<String, Object> serverMap = (Map<String, Object>)ccMap.get(SERVICE_ID_AUTH_SERVERS);
        assertTrue(serverMap.size() > 0);
    }

    @Test
    public void testKeyConfig() {
        ClientConfig clientConfig = ClientConfig.get();
        assertTrue(clientConfig.getOAuth().isMultipleAuthServers());
        OAuthTokenKeyConfig keyConfig = clientConfig.getOAuth().getToken().getKey();
        Map<String, AuthServerConfig> servers = keyConfig.getServiceIdAuthServers();
        assertFalse(servers.isEmpty());
        for (AuthServerConfig server : servers.values()) {
            TokenKeyRequest request = new TokenKeyRequest(null, true, server);
            assertEquals(server.getServerUrl(), request.getServerUrl());
        }
    }
}
