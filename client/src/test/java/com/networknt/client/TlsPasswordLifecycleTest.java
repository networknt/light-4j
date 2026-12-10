package com.networknt.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TlsPasswordLifecycleTest {
    private Field configNameField;
    private String previousConfigName;

    @BeforeEach
    void selectDefaultClientConfiguration() throws Exception {
        // Other client tests select named configurations through this shared static field.
        configNameField = ClientConfig.class.getDeclaredField("configName");
        configNameField.setAccessible(true);
        previousConfigName = (String) configNameField.get(null);
        configNameField.set(null, "client");
    }

    @AfterEach
    void restoreClientConfigurationSelection() throws Exception {
        configNameField.set(null, previousConfigName);
    }

    @Test
    void clientContextLoadsWithoutClearingBorrowedConfigurationPasswords() throws Exception {
        TlsConfig config = ClientConfig.get().getTls();
        char[] keyStore = config.getKeyStorePass().clone();
        char[] key = config.getKeyPass().clone();
        char[] trustStore = config.getTrustStorePass().clone();
        assertNotNull(Http2Client.createSSLContext());
        assertArrayEquals(keyStore, config.getKeyStorePass());
        assertArrayEquals(key, config.getKeyPass());
        assertArrayEquals(trustStore, config.getTrustStorePass());
    }

    @Test
    void configuredTlsFilesTakePrecedenceAndNeverFallBackAfterReadFailure(@TempDir Path directory) throws Exception {
        Path passwordFile = Files.writeString(directory.resolve("tls-password"), "password");
        String[] properties = {Http2Client.KEY_STORE_PASSWORD_FILE, Http2Client.KEY_PASSWORD_FILE,
                Http2Client.TRUST_STORE_PASSWORD_FILE, Http2Client.KEY_STORE_PROPERTY,
                Http2Client.KEY_STORE_PASSWORD_PROPERTY};
        Map<String, String> previous = new HashMap<>();
        for (String property : properties) previous.put(property, System.getProperty(property));
        try {
            System.setProperty(Http2Client.KEY_STORE_PROPERTY, "client.keystore");
            System.setProperty(Http2Client.KEY_STORE_PASSWORD_PROPERTY, "incorrect-password");
            for (int i = 0; i < 3; i++) System.setProperty(properties[i], passwordFile.toString());
            assertNotNull(Http2Client.createSSLContext());
            System.clearProperty(Http2Client.KEY_STORE_PROPERTY);
            assertNotNull(Http2Client.createSSLContext());

            for (int i = 0; i < 3; i++) {
                String property = properties[i];
                System.setProperty(property, directory.resolve("missing").toString());
                IOException error = assertThrows(IOException.class, Http2Client::createSSLContext);
                Throwable detail = error.getCause() == null ? error : error.getCause();
                assertTrue(detail.getMessage().contains(property));
                assertFalse(detail.getMessage().contains(directory.toString()));
                System.setProperty(property, passwordFile.toString());
            }
        } finally {
            for (String property : properties) {
                if (previous.get(property) == null) System.clearProperty(property);
                else System.setProperty(property, previous.get(property));
            }
        }
    }

    @Test
    void explicitMissingOrNonFileTrustStoreFailsContextInitialization(@TempDir Path directory) throws Exception {
        String trustStoreProperty = Http2Client.TRUST_STORE_PROPERTY;
        String fileProperty = Http2Client.DEFAULT_TRUST_STORE_PASSWORD_FILE;
        String previousTrustStore = System.getProperty(trustStoreProperty);
        String previousPasswordFile = System.getProperty(fileProperty);
        TlsConfig config = ClientConfig.get().getTls();
        Field loadDefaultTrust = TlsConfig.class.getDeclaredField("loadDefaultTrustStore");
        loadDefaultTrust.setAccessible(true);
        Object previousLoadDefaultTrust = loadDefaultTrust.get(config);
        try {
            loadDefaultTrust.set(config, true);
            System.clearProperty(fileProperty);
            for (Path invalid : new Path[]{directory.resolve("missing"), directory}) {
                System.setProperty(trustStoreProperty, invalid.toString());
                IOException failure = assertThrows(IOException.class, Http2Client::createSSLContext);
                IOException cause = assertInstanceOf(IOException.class, failure.getCause());
                assertTrue(cause.getMessage().contains(trustStoreProperty));
            }
        } finally {
            loadDefaultTrust.set(config, previousLoadDefaultTrust);
            if (previousTrustStore == null) System.clearProperty(trustStoreProperty);
            else System.setProperty(trustStoreProperty, previousTrustStore);
            if (previousPasswordFile == null) System.clearProperty(fileProperty);
            else System.setProperty(fileProperty, previousPasswordFile);
        }
    }

    @Test
    void defaultTrustLoadPreservesBorrowedPasswordAndSystemPropertyPrecedence(@TempDir Path directory) throws Exception {
        String[] properties = {"javax.net.ssl.trustStore", "javax.net.ssl.trustStorePassword", "javax.net.ssl.trustStoreType",
                Http2Client.DEFAULT_TRUST_STORE_PASSWORD_FILE};
        Map<String, String> previous = new HashMap<>();
        for (String property : properties) previous.put(property, System.getProperty(property));
        TlsConfig config = ClientConfig.get().getTls();
        Field field = TlsConfig.class.getDeclaredField("defaultCertPassword");
        field.setAccessible(true);
        char[] original = config.getDefaultCertPassword();
        char[] borrowed = "password".toCharArray();
        try {
            field.set(config, borrowed);
            System.setProperty(properties[0], Path.of(getClass().getClassLoader().getResource("config/client.truststore").toURI()).toString());
            System.setProperty(properties[2], "JKS");
            System.clearProperty(properties[1]);
            assertTrue(Http2Client.loadDefaultTrustStore().length > 0);
            assertArrayEquals("password".toCharArray(), borrowed);
            System.setProperty(properties[1], "incorrect-password");
            assertThrows(Exception.class, Http2Client::loadDefaultTrustStore);
            assertArrayEquals("password".toCharArray(), borrowed);
            System.setProperty(properties[1], "password");
            assertTrue(Http2Client.loadDefaultTrustStore().length > 0);
            System.setProperty(properties[1], "incorrect-password");
            Path file = Files.writeString(directory.resolve("default-trust"), "password");
            System.setProperty(properties[3], file.toString());
            assertTrue(Http2Client.loadDefaultTrustStore().length > 0);
            Files.delete(file);
            assertThrows(IOException.class, Http2Client::loadDefaultTrustStore);
        } finally {
            field.set(config, original);
            for (String property : properties) {
                if (previous.get(property) == null) System.clearProperty(property);
                else System.setProperty(property, previous.get(property));
            }
        }
    }
}
