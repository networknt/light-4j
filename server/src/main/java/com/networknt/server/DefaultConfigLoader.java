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

import com.networknt.config.PasswordChars;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.core.joran.spi.JoranException;
import com.networknt.client.ClientConfig;
import com.networknt.client.Http2Client;
import com.networknt.client.ssl.CompositeX509TrustManager;
import com.networknt.common.ContentType;
import com.networknt.config.Config;
import com.networknt.config.ConfigInjection;
import com.networknt.config.JsonMapper;
import io.undertow.util.Headers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.*;

import static com.networknt.server.Server.STARTUP_CONFIG_NAME;

/**
 * Default Config Loader to fetch and load configs from light config server
 *
 * @author santosh.aherkar@gmail.com
 *
 */
public class DefaultConfigLoader implements IConfigLoader{
    /**
     * Default constructor for DefaultConfigLoader.
     */
    public DefaultConfigLoader() {
    }
    static final Logger logger = LoggerFactory.getLogger(DefaultConfigLoader.class);

    /** startup configuration */
    public static Map<String, Object> startupConfig = Config.getInstance().getJsonMapConfig(STARTUP_CONFIG_NAME);
    private static final String CENTRALIZED_MANAGEMENT = "values";
    /** environment tag property name */
    public static final String LIGHT_ENV = "light-env";
    /** verify hostname false constant */
    public static final String VERIFY_HOSTNAME_FALSE = "false";

    /** default environment */
    public static final String DEFAULT_ENV = "dev";
    /** default target configs directory */
    public static final String DEFAULT_TARGET_CONFIGS_DIRECTORY ="src/main/resources/config";

    /** config server URI property name */
    public static final String CONFIG_SERVER_URI = "light-config-server-uri";
    /** config server configs context root */
    public static final String CONFIG_SERVER_CONFIGS_CONTEXT_ROOT = "/config-server/configs";
    /** config server certs context root */
    public static final String CONFIG_SERVER_CERTS_CONTEXT_ROOT = "/config-server/certs";
    /** config server files context root */
    public static final String CONFIG_SERVER_FILES_CONTEXT_ROOT = "/config-server/files";
    /** authorization property name */
    public static final String AUTHORIZATION = "light_portal_authorization";
    /** client truststore password property name */
    public static final String CLIENT_TRUSTSTORE_PASS = "config_server_client_truststore_password";
    /** client truststore location property name */
    public static final String CLIENT_TRUSTSTORE_LOC = "config_server_client_truststore_location";
    /** verify host name property name */
    public static final String VERIFY_HOST_NAME = "config_server_client_verify_host_name";

    /** host property name */
    public static final String HOST = "host";
    /** service ID property name */
    public static final String SERVICE_ID = "serviceId";
    /** product ID property name. Deprecated as a lookup parameter; retained for custom Config Server compatibility. */
    public static final String PRODUCT_ID = "productId";
    /** product version property name. Deprecated as a lookup parameter; retained for custom Config Server compatibility. */
    public static final String PRODUCT_VERSION = "productVersion";
    /** API ID property name. Deprecated as a lookup parameter; retained for custom Config Server compatibility. */
    public static final String API_ID = "apiId";
    /** API version property name. Deprecated as a lookup parameter; retained for custom Config Server compatibility. */
    public static final String API_VERSION = "apiVersion";
    /** environment tag property name */
    public static final String ENV_TAG = "envTag";
    /** accept header property name */
    public static final String ACCEPT_HEADER = "acceptHeader";
    /** timeout property name */
    public static final String TIMEOUT = "timeout";
    /** connect timeout property name */
    public static final String CONNECT_TIMEOUT = "connectTimeout";

    /** light environment */
    public static String lightEnv = null;
    /** config server URI */
    public static String configServerUri = null;
    /** target configs directory */
    public static String targetConfigsDirectory = null;

    // Using JDK 11 HTTP client to connect to the config server with bootstrap.truststore
    private HttpClient configClient;

    private HttpClient createHttpClient() {
        String verifyHostname = getPropertyOrEnv(VERIFY_HOST_NAME);
        if(VERIFY_HOSTNAME_FALSE.equals(verifyHostname)) {
            final Properties props = System.getProperties();
            props.setProperty("jdk.internal.httpclient.disableHostnameVerification", Boolean.TRUE.toString());
        }
        int connectTimeout = ClientConfig.get().getRequest().getConnectTimeout();
        if(startupConfig.get(CONNECT_TIMEOUT) != null) connectTimeout = Config.loadIntegerValue(CONNECT_TIMEOUT, startupConfig.get(CONNECT_TIMEOUT));
        HttpClient.Builder clientBuilder = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofMillis(connectTimeout)) // connectTimeout from the startup.yml and fall back to client.yml
                .version(HttpClient.Version.HTTP_2)
                .sslContext(createBootstrapContext());
        return clientBuilder.build();
    }

    @Override
    public void init() {
        lightEnv = getPropertyOrEnv(LIGHT_ENV);
        if (lightEnv == null) {
            lightEnv = (String)startupConfig.get(ENV_TAG);
            if(lightEnv == null) {
                // light-env is not set in the environment and the startup config. Use the default value.
                logger.warn("light-env is not set in the environment and envTag is not set in the startup config. Use the default value: " + DEFAULT_ENV);
                lightEnv = DEFAULT_ENV;
            } else {
                logger.debug("light-env is not set in the environment; defaulting to the value in the startup config: " + lightEnv);
            }
        }
        targetConfigsDirectory  = getTargetConfigsDirectory();

        configServerUri = getPropertyOrEnv(CONFIG_SERVER_URI);
        if (configServerUri != null) {
            logger.info("Loading configs from config server");
            if(logger.isDebugEnabled()) {
                logger.debug("light-env:" + lightEnv);
                logger.debug("targetConfigsDirectory:" + targetConfigsDirectory);
                logger.debug("configServerUri:" + configServerUri);
            }
            // lazy create client for config server access.
            configClient = createHttpClient();

            String queryParameters = getConfigServerQueryParameters();

            // This is the method to load values.yml from the config server
            boolean loadedFromConfigServer = loadConfigs(queryParameters);
            if (loadedFromConfigServer) {
                logger.info("Server startup config source: config server");
            } else {
                logger.info("Server startup config source: existing local values.yml cache (config server did not return usable configs)");
            }

            loadFiles(queryParameters, CONFIG_SERVER_CERTS_CONTEXT_ROOT);

            loadFiles(queryParameters, CONFIG_SERVER_FILES_CONTEXT_ROOT);

            try {
                String filename = System.getProperty("logback.configurationFile");
                if (filename != null && Files.exists(Paths.get(filename))) {
                    // reset the default context (which may already have been initialized)
                    // since we want to reconfigure it
                    logger.info("Resetting logback configuration from {}", filename);
                    LoggerContext lc = (LoggerContext)LoggerFactory.getILoggerFactory();
                    lc.reset();
                    JoranConfigurator config = new JoranConfigurator();
                    config.setContext(lc);
                    config.doConfigure(filename);
                }
            } catch (JoranException e) {
                logger.error("Logback configuration failed", e);
            }
        } else {
            logger.warn("Warning! {} is not provided; using local values.yml", CONFIG_SERVER_URI);
        }
    }

    @Override
    public void reloadConfig() {
        configServerUri = getPropertyOrEnv(CONFIG_SERVER_URI);
        if (configServerUri != null) {
            logger.info("Loading configs from config server");
            if(logger.isDebugEnabled()) {
                logger.debug("light-env:" + lightEnv);
                logger.debug("targetConfigsDirectory:" + targetConfigsDirectory);
                logger.debug("configServerUri:" + configServerUri);
            }
            // lazy create client for config server access.
            configClient = createHttpClient();

            String queryParameters = getConfigServerQueryParameters();
            // This is the method to load values.yml from the config server
            boolean loadedFromConfigServer = loadConfigs(queryParameters);
            if (loadedFromConfigServer) {
                logger.info("Config reload source: config server");
            } else {
                logger.info("Config reload source: existing local values.yml cache (config server did not return usable configs)");
            }
        } else {
            logger.warn("Warning! {} is not provided; using local values.yml", CONFIG_SERVER_URI);
        }
    }

    /**
     * load config properties from light config server. This method should only be accessed by one
     * thread only as it is synchronized due to the Yaml constructor is not thread safe.
     * @param queryParameters query parameters
     */
    private synchronized boolean loadConfigs(String queryParameters) {
        //config Server Configs Path
        String configServerConfigsPath = CONFIG_SERVER_CONFIGS_CONTEXT_ROOT + queryParameters;
        //get service configs and put them in config cache
        Map<String, Object> serviceConfigs = getServiceConfigs(configServerConfigsPath);
        if(serviceConfigs == null || serviceConfigs.isEmpty()) {
            logger.error("Failed to load usable configs from config server; retaining existing local values.yml cache when available.");
            return false;
        }
        if(logger.isTraceEnabled())
            logger.trace("serviceConfigs received from Config Server: {}", JsonMapper.toJson(serviceConfigs));

        // pass serviceConfigs through Config.yaml's load method so that it can decrypt any encrypted values
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);//to get yaml string without curly brackets and commas

        // save the values.yml to the target folder. This is for the case of reload to overwrite and start without config server.
        try {
            Path filePath = Paths.get(targetConfigsDirectory);
            if (!Files.exists(filePath)) {
                Files.createDirectories(filePath);
                logger.info("target configs directory {} created", targetConfigsDirectory);
            }

            filePath = Paths.get(targetConfigsDirectory + "/values.yml");
            Files.write(filePath, new Yaml(options).dump(serviceConfigs).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            logger.error("Exception while creating " + targetConfigsDirectory, e);
        }

        // clear config cache: this is required just in case other classes have already loaded something in cache
        // only the config file templates are in the cache, so it is safe to clear the cache.
        Config.getInstance().clear();
        Config.getNoneDecryptedInstance().clear();
        // Reload the values.yml for both decrypted and un-decrypted values so that they can be merged to the templates.
        // The cached values.yml can avoid reload the values.yml file for each property merge.
        ConfigInjection.setDecryptedValueMap(Config.getInstance().getDefaultJsonMapConfigNoCache(CENTRALIZED_MANAGEMENT));
        ConfigInjection.setUndecryptedValueMap(Config.getNoneDecryptedInstance().getDefaultJsonMapConfigNoCache(CENTRALIZED_MANAGEMENT));

        //You can call Server.getServerConfig() now.
        return true;
    }

    /**
     * load config/cert files from light config server
     * @param configPath config path
     * @param contextRoot context root
     */
    private void loadFiles(String configPath, String contextRoot) {
        //config Server Files Path
        String configServerFilesPath = contextRoot + configPath;
        //get service files and put them in config dir
        Map<String, Object> serviceFiles = getServiceConfigs(configServerFilesPath);
        if(serviceFiles == null) {
            logger.error("Failed to load files from config server. Please check the logs for more details.");
            return;
        }
        if(logger.isDebugEnabled()) logger.debug("loadFiles: {}", JsonMapper.toJson(serviceFiles));
        try {
            Path filePath = Paths.get(targetConfigsDirectory);
            if (!Files.exists(filePath)) {
                Files.createDirectories(filePath);
                logger.info("target configs directory created : " + targetConfigsDirectory);
            }
            Base64.Decoder decoder = Base64.getMimeDecoder();
            for (String fileName : serviceFiles.keySet()) {
                String downloadedFileName = normalizeDownloadedFileName(fileName, contextRoot);
                filePath = Paths.get(targetConfigsDirectory, downloadedFileName);
                byte[] ba = decoder.decode(serviceFiles.get(fileName).toString().getBytes(StandardCharsets.UTF_8));
                Files.write(filePath, ba);
            }
        }  catch (IOException e) {
            logger.error("Exception while creating {} dir or creating files there", targetConfigsDirectory, e);
        }
    }

    static String normalizeDownloadedFileName(String fileName, String contextRoot) {
        String prefix = null;
        if (CONFIG_SERVER_CERTS_CONTEXT_ROOT.equals(contextRoot)) {
            prefix = "certs.";
        } else if (CONFIG_SERVER_FILES_CONTEXT_ROOT.equals(contextRoot)) {
            prefix = "files.";
        }
        return prefix != null && fileName.startsWith(prefix)
            ? fileName.substring(prefix.length())
            : fileName;
    }

    /**
     * This is a public method that is used to test the connectivity in the integration test to ensure that the
     * light-config-server can be connected with the default bootstrap.truststore. There is no real value for
     * this method other than that.
     * @param host config server host
     * @param path config server path
     * @return String of OK
     */
    public String getConfigServerHealth(String host, String path) {
        String result = null;
        int timeout = ClientConfig.get().getRequest().getTimeout();
        if(startupConfig.get(TIMEOUT) != null) timeout = Config.loadIntegerValue(TIMEOUT, startupConfig.get(TIMEOUT));
        HttpRequest request = HttpRequest.newBuilder()
                .timeout(Duration.ofMillis(timeout))
                .uri(URI.create(host + path))
                .build();
        try {
            HttpResponse<String> response = configClient.send(request, HttpResponse.BodyHandlers.ofString());
            result = response.body();
        } catch (Exception e) {
            logger.error("Exception while calling config server:", e);
        }
        return result;
    }

    private Map<String, Object> getServiceConfigs(String configServerPath) {
        String authorization = getPropertyOrEnv(AUTHORIZATION);
        if(authorization == null) authorization = ""; // give it an empty string to avoid NPE.

        Map<String, Object> configs = new HashMap<>();

        if(logger.isDebugEnabled()) logger.debug("Calling Config Server host{} path{}", configServerUri, configServerPath);
        String acceptHeader = "application/json";
        if(startupConfig.get(ACCEPT_HEADER) != null) acceptHeader = (String)startupConfig.get(ACCEPT_HEADER);

        int timeout = ClientConfig.get().getRequest().getTimeout();
        if(startupConfig.get(TIMEOUT) != null) timeout = Config.loadIntegerValue(TIMEOUT, startupConfig.get(TIMEOUT));
        HttpRequest request = HttpRequest.newBuilder()
                .timeout(Duration.ofMillis(timeout))
                .uri(URI.create(configServerUri.trim() + configServerPath.trim()))
                .header(Headers.AUTHORIZATION_STRING, authorization)
                .header(Headers.ACCEPT_STRING, acceptHeader)
                .build();

        try {
            HttpResponse<String> response = configClient.send(request, HttpResponse.BodyHandlers.ofString());
            int statusCode = response.statusCode();
            String body = response.body();
            if (statusCode >= 300) {
                logger.error("Failed to load configs from config server with status {} and body {}.", statusCode, body);
                // throw an exception to stop the server from starting if there is no values.yml in the externalized config folder.
                Path filePath = Paths.get(targetConfigsDirectory);
                if (Files.exists(filePath)) {
                    File file = new File(targetConfigsDirectory, "values.yml");
                    if (!file.exists()) {
                        // there is no values.yml generated from the previous call to the config server. throw an exception.
                        throw new RuntimeException(String.format("Failed to load configs from config server with status %s and body %s.", statusCode, body));
                    } else {
                        // there is a values.yml in the externalized config folder. continue to start the server.
                        logger.error("Failed to load configs from config server with status {} and body {}. Use the local fallback config.", statusCode, body);
                    }
                }
            } else {
                // validate the headers against the product id and version. If they are not matched, throw an exception.
                // this validation call is commented out for now as it is not ready on the config server side.

                /*
                if(!isHeadersMatchedJar(response.headers())) {
                    logger.error("The headers in the config server response are not matched with the jar file.");
                    throw new Exception("The headers in the config server response are not matched with the jar file.");
                }
                */
                // two cases: 1. the response is a json object. 2. the response is a yaml string. based on the response header.
                Optional<String> contentType = response.headers().firstValue((Headers.CONTENT_TYPE_STRING));
                if (contentType.isPresent()) {
                    if (contentType.get().startsWith(ContentType.APPLICATION_JSON.value())) {
                        configs = JsonMapper.string2Map(body);
                        processNestedMap(configs);
                    } else if (contentType.get().startsWith(ContentType.APPLICATION_YAML.value())) {
                        configs = Config.getNoneDecryptedInstance().getYaml().load(body);
                    } else {
                        // the content type is not supported, throw an exception.
                        logger.error("The content type {} in the response from the config server is not supported.", contentType.get());
                        throw new RuntimeException(String.format("The content type %s in the response from the config server is not supported.", contentType.get()));
                    }
                } else {
                    // there is no content type header in the response, throw an exception.
                    logger.error("The content type header is not set in the response from the config server.");
                    throw new RuntimeException("The content type header is not set in the response from the config server.");
                }
            }
        } catch (ConnectException | HttpConnectTimeoutException e) {
            // if the config server is not available or timeout, the server will start with the fallback values.yml.
            logger.error("Failed to connect to config server:", e);
            Path filePath = Paths.get(targetConfigsDirectory);
            if (Files.exists(filePath)) {
                File file = new File(targetConfigsDirectory, "values.yml");
                if (!file.exists()) {
                    // there is no values.yml generated from the previous call to the config server. throw an exception.
                    throw new RuntimeException("Failed to connect to config server and no fallback config cache found.");
                } else {
                    // there is a values.yml in the externalized config folder. continue to start the server.
                    logger.error("Failed to connect to config server. Use the local fallback config.");
                }
            }
        } catch (IOException | InterruptedException e) {
            logger.error("Exception while calling config server:", e);
            throw new RuntimeException("Exception while calling config server:", e);
        }
        return configs;
    }

    private void processNestedMap(Map<String, Object> map) {
        for(String key : map.keySet()) {
            String value = (String) map.get(key);
            if (value.contains("\n")) {
                Object valueObject = processNestedString(value);
                map.put(key, valueObject);
            }
        }
    }

    // A YAML mapping separator is followed by whitespace or the end of the line.
    // Keep compact key:value entries in known maps, but treat e.g. "- host:port" as a scalar.
    private static int mappingSeparator(String line, boolean allowCompact) {
        int depth = 0;
        int firstColon = -1;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (line.startsWith("${", i)) {
                depth++;
            } else if (ch == '}' && depth > 0) {
                depth--;
            } else if (ch == ':' && depth == 0) {
                if (i + 1 == line.length() || Character.isWhitespace(line.charAt(i + 1))) {
                    return i;
                }
                if (firstColon < 0) {
                    firstColon = i;
                }
            }
        }
        return allowCompact ? firstColon : -1;
    }

    private boolean isListItemAtLevel(String line, int level) {
        return getLeadingSpaces(line) == level && line.charAt(level) == '-'
                && (line.length() == level + 1 || Character.isWhitespace(line.charAt(level + 1)));
    }

    private Object processNestedString(String str) {
        String[] lines = str.lines().filter(line -> !line.isBlank()).toArray(String[]::new);
        if (lines.length == 0) {
            return "";
        }
        int level = getLeadingSpaces(lines[0]);
        boolean isList = lines[0].stripLeading().startsWith("-");
        List<Object> items = new ArrayList<>();
        Map<String, Object> entries = new LinkedHashMap<>();
        for (int i = 0; i < lines.length; ) {
            String line = lines[i++];
            String entry = line.stripLeading();
            int separator = isList ? -1 : mappingSeparator(entry, true);
            // YAML allows a sequence to start at the same indentation as its parent key.
            boolean sameIndentList = separator >= 0 && entry.substring(separator + 1).isBlank()
                    && i < lines.length && isListItemAtLevel(lines[i], level);
            // Collect the entire entry before deciding whether a compact list item is a map.
            StringBuilder children = new StringBuilder();
            while (i < lines.length && (getLeadingSpaces(lines[i]) > level
                    || (sameIndentList && isListItemAtLevel(lines[i], level)))) {
                children.append("\n").append(lines[i++]);
            }
            if (isList) {
                String item = entry.substring(1).stripLeading();
                if (item.isEmpty()) {
                    items.add(processNestedString(children.toString()));
                } else if (mappingSeparator(item, !children.isEmpty()) >= 0) {
                    items.add(processNestedString(line.replaceFirst("-", " ") + children));
                } else {
                    items.add(item);
                    if (!children.isEmpty()) {
                        logger.warn("Ignoring indented lines after a scalar Config Server list item");
                    }
                }
            } else {
                if (separator < 0) {
                    logger.warn("Skipping nested Config Server entry without a mapping separator");
                    continue;
                }
                String key = entry.substring(0, separator);
                String value = entry.substring(separator + 1).stripLeading();
                if (!value.isEmpty() && !children.isEmpty()) {
                    logger.warn("Ignoring indented lines after a scalar Config Server map value");
                }
                entries.put(key, value.isEmpty() && !children.isEmpty()
                        ? processNestedString(children.toString()) : value);
            }
        }
        return isList ? items : entries;
    }

    private int getLeadingSpaces(String s) {
        int res = 0;
        for(char c : s.toCharArray()) {
            if(c == ' ') {
                res++;
            } else {
                break;
            }
        }
        return res;
    }

    // Legacy lookup parameters are deprecated. The portal-service Config Server uses published snapshots
    // identified only by host, serviceId, and envTag; custom servers may still need these.
    private static final List<String> LEGACY_LOOKUP_PARAMETERS =
            List.of(PRODUCT_ID, PRODUCT_VERSION, API_ID, API_VERSION);

    private static String getConfigServerQueryParameters() {
        StringBuilder qs = new StringBuilder();
        String host = Objects.toString(startupConfig.get(HOST), "lightapi.net").trim();
        String serviceId = Objects.toString(startupConfig.get(SERVICE_ID), "").trim();
        String envTag = Objects.toString(lightEnv, "").trim();
        if (host.isEmpty()) {
            throw new IllegalStateException("startup.host is required for Config Server");
        }
        Map<String, String> legacyParameters = new LinkedHashMap<>();
        for (String name : LEGACY_LOOKUP_PARAMETERS) {
            String value = Objects.toString(startupConfig.get(name), "");
            if (!value.isBlank()) {
                legacyParameters.put(name, value.trim());
            }
        }
        boolean legacyLookup = !legacyParameters.isEmpty();
        if (serviceId.isEmpty() && !legacyLookup) {
            throw new IllegalStateException("startup.serviceId is required for Config Server");
        }
        if (envTag.isEmpty()) {
            throw new IllegalStateException("startup.envTag is required for Config Server");
        }
        qs.append("?").append(HOST).append("=").append(URLEncoder.encode(host, StandardCharsets.UTF_8));
        if (!serviceId.isEmpty()) {
            qs.append("&").append(SERVICE_ID).append("=").append(URLEncoder.encode(serviceId, StandardCharsets.UTF_8));
        }
        legacyParameters.forEach((name, value) -> qs.append("&").append(name).append("=")
                .append(URLEncoder.encode(value, StandardCharsets.UTF_8)));
        if (legacyLookup) {
            // Built once per bootstrap/reload and reused for all downloads.
            logger.warn("Config Server lookup parameters productId, productVersion, apiId, and apiVersion "
                    + "are deprecated and retained only for custom Config Server compatibility. "
                    + "Use host, serviceId, and envTag with published configuration snapshots for new deployments.");
        }
        qs.append("&").append(ENV_TAG).append("=").append(URLEncoder.encode(envTag, StandardCharsets.UTF_8));
        if(logger.isDebugEnabled()) logger.debug("configParameters: {}", qs);
        return qs.toString();
    }

    private static KeyStore loadBootstrapTrustStore(){
        String truststorePassword = getPropertyOrEnv(CLIENT_TRUSTSTORE_PASS);
        String truststoreLocation = getPropertyOrEnv(CLIENT_TRUSTSTORE_LOC);
        if(truststoreLocation == null) truststoreLocation = ServerConfig.load().getBootstrapStoreName();
        if(truststorePassword == null) truststorePassword = ServerConfig.load().getBootstrapStorePass();

        try (PasswordChars password = PasswordChars.copyOf(truststorePassword);
             InputStream stream = new FileInputStream(truststoreLocation)) {
            if (stream == null) {
                String message = "Unable to load truststore '" + truststoreLocation + "', please provide the correct truststore to enable TLS connection.";
                if (logger.isErrorEnabled()) {
                    logger.error(message);
                }
                throw new RuntimeException(message);
            }
            KeyStore loadedKeystore = KeyStore.getInstance("JKS");
            loadedKeystore.load(stream, password.value());
            return loadedKeystore;
        } catch (Exception e) {
            logger.error("Unable to load truststore: " + truststoreLocation, e);
            throw new RuntimeException("Unable to load truststore: " + truststoreLocation, e);
        }
    }

    private static TrustManager[] buildTrustManagers(final KeyStore trustStore) {
        TrustManager[] trustManagers = null;
        try {
            TrustManagerFactory trustManagerFactory = TrustManagerFactory
                    .getInstance(KeyManagerFactory.getDefaultAlgorithm());
            trustManagerFactory.init(trustStore);
            trustManagers = trustManagerFactory.getTrustManagers();
        } catch (NoSuchAlgorithmException | KeyStoreException e) {
            logger.error("Unable to initialise TrustManager[]", e);
            throw new RuntimeException("Unable to initialise TrustManager[]", e);
        }
        return trustManagers;
    }

    static TrustManager[] composeBootstrapTrustManagers(TrustManager[] bootstrapTrustManagers,
                                                        TrustManager[] defaultTrustManagers) {
        if (defaultTrustManagers == null || defaultTrustManagers.length == 0) {
            return bootstrapTrustManagers;
        }

        List<TrustManager> trustManagerList = new ArrayList<>();
        if (bootstrapTrustManagers != null && bootstrapTrustManagers.length > 0) {
            trustManagerList.addAll(Arrays.asList(bootstrapTrustManagers));
        }
        trustManagerList.addAll(Arrays.asList(defaultTrustManagers));
        return new TrustManager[] {
                new CompositeX509TrustManager(Http2Client.convertTrustManagers(trustManagerList))
        };
    }

    static TrustManager[] loadDefaultTrustManagers() {
        try {
            return Http2Client.loadDefaultTrustStore();
        } catch (Exception e) {
            logger.warn("Unable to load Java default truststore for config server client: {}. " +
                    "Continuing with bootstrap truststore only.", e.getMessage());
            if (logger.isDebugEnabled()) logger.debug("Unable to load Java default truststore for config server client.", e);
            return null;
        }
    }

    static TrustManager[] buildBootstrapTrustManagers() {
        TrustManager[] bootstrapTrustManagers = buildTrustManagers(loadBootstrapTrustStore());
        return composeBootstrapTrustManagers(bootstrapTrustManagers, loadDefaultTrustManagers());
    }

    private static SSLContext createBootstrapContext() throws RuntimeException {
        SSLContext sslContext = null;
        try {
            TrustManager[] trustManagers = buildBootstrapTrustManagers();
            sslContext = SSLContext.getInstance("TLSv1.2");
            sslContext.init(null, trustManagers, null);
        } catch (Exception e) {
            logger.error("Unable to create SSLContext", e);
            throw new RuntimeException("Unable to create SSLContext", e);
        }
        return sslContext;
    }

    /**
     * Gets a property from system properties or environment variables.
     * @param key property key
     * @return String property value
     */
    public static String getPropertyOrEnv(String key) {
        // The key should be in lower case and separated with hyphen.
        // Always check the -D and then env variable for the key with lower and upper case.
        String s = System.getProperty(key);
        if(s == null) {
            s = System.getenv(key);
        }
        if(s == null) {
            s = System.getenv(key.toUpperCase(Locale.ROOT));
        }
        if(s == null) {
            // Linux convention for the environment variables with underscore.
            s = System.getenv(key.toUpperCase(Locale.ROOT).replaceAll("-", "_"));
        }
        return s;
    }

    private static boolean isHeadersMatchedJar(HttpHeaders headers) {
        String productId = headers.firstValue(PRODUCT_ID).orElse(null);
        String productVersion = headers.firstValue(PRODUCT_VERSION).orElse(null);
        String apiId = headers.firstValue(API_ID).orElse(null);
        String apiVersion = headers.firstValue(API_VERSION).orElse(null);
        String envTag = headers.firstValue(ENV_TAG).orElse(null);
        if(logger.isTraceEnabled()) logger.trace("headers productId = " + productId + " productVersion = " + productVersion + " apiId = " + apiId + " apiVersion = " + apiVersion + " envTag = " + envTag);
        // the above headers are sent to the config server except productVersion that might be current/default version.
        // as the productId and productVersion are embedded in the jar file, we need to retrieve them from the jar.
        if(productId != null && productVersion != null && apiId != null && apiVersion != null && envTag != null) {
            if(logger.isInfoEnabled()) logger.trace("jar productId = " + Server.getLight4jProduct() + " productVersion = " + Server.getLight4jVersion() + " startup apiId = " + startupConfig.get(API_ID) + " apiVersion = " + startupConfig.get(API_VERSION) + " envTag = " + (lightEnv == null ? startupConfig.get(ENV_TAG) : lightEnv)) ;
            return productId.equals(Server.getLight4jProduct()) &&
                     productVersion.equals(Server.getLight4jVersion()) &&
                     apiId.equals(startupConfig.get(API_ID)) &&
                     apiVersion.equals(startupConfig.get(API_VERSION)) &&
                    (lightEnv != null ? envTag.equals(lightEnv) : envTag.equals(startupConfig.get(ENV_TAG)));
        }
        return false;
    }

    /**
     * Gets the target configuration directory.
     * @return String target configuration directory
     */
    public static String getTargetConfigsDirectory() {
        targetConfigsDirectory = getPropertyOrEnv(Config.LIGHT_4J_CONFIG_DIR);
        if (targetConfigsDirectory == null) {
            logger.warn("Warning! {} is not provided; defaulting to {}", Config.LIGHT_4J_CONFIG_DIR, DEFAULT_TARGET_CONFIGS_DIRECTORY);
            targetConfigsDirectory = DEFAULT_TARGET_CONFIGS_DIRECTORY;
        }
        return targetConfigsDirectory;
    }

}
