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

import com.networknt.config.Config;
import com.networknt.config.schema.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Server configuration class that maps to server.yml properties. This class is a singleton and can be shared
 * by all modules.
 *
 * @author Steve Hu
 */
@ConfigSchema(
        configKey = "server",
        configName = "server",
        configDescription = "Server configuration.",
        outputFormats = {OutputFormat.JSON_SCHEMA, OutputFormat.YAML, OutputFormat.CLOUD}
)
public class  ServerConfig {
    public static Logger logger = LoggerFactory.getLogger(ServerConfig.class);

    public static final String CONFIG_NAME = "server";
    public static final String IP = "ip";
    public static final String HTTP_PORT = "httpPort";
    public static final String ENABLE_HTTP = "enableHttp";
    public static final String HTTPS_PORT = "httpsPort";
    public static final String ENABLE_HTTPS = "enableHttps";
    public static final String ENABLE_HTTP2 = "enableHttp2";
    public static final String KEYSTORE_NAME = "keystoreName";
    public static final String KEYSTORE_PASS = "keystorePass";
    public static final String KEY_PASS = "keyPass";
    public static final String ENABLE_TWO_WAY_TLS = "enableTwoWayTls";
    public static final String TRUSTSTORE_NAME = "truststoreName";
    public static final String TRUSTSTORE_PASS = "truststorePass";
    public static final String ENABLE_REGISTRY = "enableRegistry";
    public static final String SERVICE_ID = "serviceId";
    public static final String SERVICE_NAME = "serviceName";
    public static final String ENVIRONMENT = "environment";
    public static final String BUILD_NUMBER = "buildNumber";
    public static final String DYNAMIC_PORT = "dynamicPort";
    public static final String MIN_PORT = "minPort";
    public static final String MAX_PORT = "maxPort";
    public static final String BUFFER_SIZE = "bufferSize";
    public static final String IO_THREADS = "ioThreads";
    public static final String WORKER_THREADS = "workerThreads";
    public static final String BACKLOG = "backlog";
    public static final String READ_TIMEOUT = "readTimeout";
    public static final String SHUTDOWN_TIMEOUT = "shutdownTimeout";
    public static final String SHUTDOWN_GRACEFUL_PERIOD = "shutdownGracefulPeriod";
    public static final String ALWAYS_SET_DATE = "alwaysSetDate";
    public static final String ALLOW_UNESCAPED_CHARACTERS_IN_URL = "allowUnescapedCharactersInUrl";
    public static final String SERVER_STRING = "serverString";
    public static final String BOOTSTRAP_STORE_NAME = "bootstrapStoreName";
    public static final String BOOTSTRAP_STORE_PASS = "bootstrapStorePass";
    public static final String MAX_TRANSFER_FILE_SIZE = "maxTransferFileSize";
    public static final String START_ON_REGISTRY_FAILURE = "startOnRegistryFailure";
    public static final String MASK_CONFIG_PROPERTIES = "maskConfigProperties";

    @StringField(
            configFieldName = IP,
            externalizedKeyName = IP,
            defaultValue = "0.0.0.0",
            description = "This is the default binding address if the service is dockerized."
    )
    String ip;

    @IntegerField(
            configFieldName = HTTP_PORT,
            externalizedKeyName = HTTP_PORT,
            defaultValue = "8080",
            description = "Http port if enableHttp is true. It will be ignored if dynamicPort is true."
    )
    int httpPort;

    @BooleanField(
            configFieldName = ENABLE_HTTP,
            externalizedKeyName = ENABLE_HTTP,
            defaultValue = "false",
            description = "Enable HTTP should be false by default. It should be only used for testing with clients or tools\n" +
                    "that don't support https or very hard to import the certificate. Otherwise, https should be used.\n" +
                    "When enableHttp, you must set enableHttps to false, otherwise, this flag will be ignored. There is\n" +
                    "only one protocol will be used for the server at anytime. If both http and https are true, only\n" +
                    "https listener will be created and the server will bind to https port only."
    )
    boolean enableHttp;

    @IntegerField(
            configFieldName = HTTPS_PORT,
            externalizedKeyName = HTTPS_PORT,
            defaultValue = "8443",
            description = "Https port if enableHttps is true. It will be ignored if dynamicPort is true."
    )
    int httpsPort;

    @BooleanField(
            configFieldName = ENABLE_HTTPS,
            externalizedKeyName = ENABLE_HTTPS,
            defaultValue = "true",
            description = "Enable HTTPS should be true on official environment and most dev environments."
    )
    boolean enableHttps;

    @BooleanField(
            configFieldName = ENABLE_HTTP2,
            externalizedKeyName = ENABLE_HTTP2,
            defaultValue = "true",
            description = "Http/2 is enabled by default for better performance and it works with the client module\n" +
                    "Please note that HTTP/2 only works with HTTPS."
    )
    boolean enableHttp2;

    @StringField(
            configFieldName = KEYSTORE_NAME,
            externalizedKeyName = KEYSTORE_NAME,
            defaultValue = "server.keystore",
            description = "Keystore file name in config folder."
    )
    String keystoreName;

    @StringField(
            configFieldName = KEYSTORE_PASS,
            externalizedKeyName = KEYSTORE_PASS,
            defaultValue = "password",
            description = "Keystore password"
    )
    String keystorePass;

    @StringField(
            configFieldName = KEY_PASS,
            externalizedKeyName = KEY_PASS,
            defaultValue = "password",
            description = "Private key password"
    )
    String keyPass;

    @BooleanField(
            configFieldName = ENABLE_TWO_WAY_TLS,
            externalizedKeyName = ENABLE_TWO_WAY_TLS,
            defaultValue = "false",
            description = "Flag that indicate if two way TLS is enabled. Not recommended in docker container."
    )
    boolean enableTwoWayTls;

    @StringField(
            configFieldName = TRUSTSTORE_NAME,
            externalizedKeyName = TRUSTSTORE_NAME,
            defaultValue = "server.truststore",
            description = "Truststore file name in config folder."
    )
    String truststoreName;

    @StringField(
            configFieldName = TRUSTSTORE_PASS,
            externalizedKeyName = TRUSTSTORE_PASS,
            defaultValue = "password",
            description = "Truststore password"
    )
    String truststorePass;

    @StringField(
            configFieldName = BOOTSTRAP_STORE_NAME,
            externalizedKeyName = BOOTSTRAP_STORE_NAME,
            defaultValue = "bootstrap.truststore",
            description = "Bootstrap truststore name used to connect to the light-config-server if it is used."
    )
    String bootstrapStoreName;

    @StringField(
            configFieldName = BOOTSTRAP_STORE_PASS,
            externalizedKeyName = BOOTSTRAP_STORE_PASS,
            defaultValue = "password",
            description = "Bootstrap truststore password"
    )
    String bootstrapStorePass;

    @StringField(
            configFieldName = SERVICE_ID,
            externalizedKeyName = SERVICE_ID,
            defaultValue = "com.networknt.petstore-1.0.0",
            description = "Unique service identifier. Used in service registration and discovery etc."
    )
    String serviceId;

    @BooleanField(
            configFieldName = ENABLE_REGISTRY,
            externalizedKeyName = ENABLE_REGISTRY,
            defaultValue = "false",
            description = "Flag to enable self service registration. This should be turned on on official test and production. And\n" +
                    "dynamicPort should be enabled if any orchestration tool is used like Kubernetes."
    )
    boolean enableRegistry;

    @BooleanField(
            configFieldName = START_ON_REGISTRY_FAILURE,
            externalizedKeyName = START_ON_REGISTRY_FAILURE,
            defaultValue = "false",
            description = "When enableRegistry is true and the registry/discovery service is not reachable. Stop the server or continue\n" +
                    "starting the server. When your global registry is not setup as high availability and only for monitoring, you\n" +
                    "can set it true. If you are using it for global service discovery, leave it with false."
    )
    boolean startOnRegistryFailure;


    @BooleanField(
            configFieldName = DYNAMIC_PORT,
            externalizedKeyName = DYNAMIC_PORT,
            defaultValue = "false",
            description = "Dynamic port is used in situation that multiple services will be deployed on the same host and normally\n" +
                    "you will have enableRegistry set to true so that other services can find the dynamic port service. When\n" +
                    "deployed to Kubernetes cluster, the Pod must be annotated as hostNetwork: true"
    )
    boolean dynamicPort;

    @IntegerField(
            configFieldName = MIN_PORT,
            externalizedKeyName = MIN_PORT,
            defaultValue = "2400",
            description = "Minimum port range. This define a range for the dynamic allocated ports so that it is easier to setup\n" +
                    "firewall rule to enable this range. Default 2400 to 2500 block has 100 port numbers and should be\n" +
                    "enough for most cases unless you are using a big bare metal box as Kubernetes node that can run 1000s pods"
    )
    int minPort;

    @IntegerField(
            configFieldName = MAX_PORT,
            externalizedKeyName = MAX_PORT,
            defaultValue = "2500",
            description = "Maximum port rang. The range can be customized to adopt your network security policy and can be increased or\n" +
                    "reduced to ease firewall rules."
    )
    int maxPort;

    @StringField(
            configFieldName = ENVIRONMENT,
            externalizedKeyName = ENVIRONMENT,
            description = "environment tag that will be registered on consul to support multiple instances per env for testing.\n" +
                    "https://github.com/networknt/light-doc/blob/master/docs/content/design/env-segregation.md\n" +
                    "This tag should only be set for testing env, not production. The production certification process will enforce it."
    )
    String environment;

    @StringField(
            configFieldName = BUILD_NUMBER,
            externalizedKeyName = BUILD_NUMBER,
            defaultValue = "latest",
            description = "Build Number, to be set by teams for auditing or tracing purposes.\n" +
                    "Allows teams to audit the value and set it according to their release management process"
    )
    String buildNumber;

    @IntegerField(
            configFieldName = SHUTDOWN_GRACEFUL_PERIOD,
            externalizedKeyName = SHUTDOWN_GRACEFUL_PERIOD,
            defaultValue = "2000",
            description = "Shutdown gracefully wait period in milliseconds\n" +
                    "In this period, it allows the in-flight requests to complete but new requests are not allowed. It needs to be set\n" +
                    "based on the slowest request possible."
    )
    int shutdownGracefulPeriod;


    @StringField(
            configFieldName = SERVICE_NAME,
            externalizedKeyName = SERVICE_NAME,
            defaultValue = "petstore",
            description = "-----------------------------------------------------------------------------------------------------------\n" +
                    "The following parameters are for advanced users to fine tune the service in a container environment. Please leave\n" +
                    "these values default if you do not understand. For more info, visit https://doc.networknt.com/concern/server/\n" +
                    "\n" +
                    "Unique service name. Used in microservice to associate a given name to a service with configuration\n" +
                    "or as a key within the configuration of a particular domain"
    )
    String serviceName;

    @IntegerField(
            configFieldName = BUFFER_SIZE,
            externalizedKeyName = BUFFER_SIZE,
            defaultValue = "16384",
            description = "Buffer size of undertow server. Default to 16K"
    )
    int bufferSize;


    @IntegerField(
            configFieldName = IO_THREADS,
            externalizedKeyName = IO_THREADS,
            defaultValue = "4",
            description = "Number of IO thread. Default to number of processor * 2"
    )
    int ioThreads;

    @IntegerField(
            configFieldName = WORKER_THREADS,
            externalizedKeyName = WORKER_THREADS,
            defaultValue = "200",
            description = "Number of worker threads. Default to 200 and it can be reduced to save memory usage in a container with only one cpu"
    )
    int workerThreads;

    @IntegerField(
            configFieldName = BACKLOG,
            externalizedKeyName = BACKLOG,
            defaultValue = "10000",
            description = "Backlog size. Default to 10000"
    )
    int backlog;

    @BooleanField(
            configFieldName = ALWAYS_SET_DATE,
            externalizedKeyName = ALWAYS_SET_DATE,
            defaultValue = "false",
            description = "Flag to set UndertowOptions.ALWAYS_SET_DATE"
    )
    boolean alwaysSetDate;

    @StringField(
            configFieldName = SERVER_STRING,
            externalizedKeyName = SERVER_STRING,
            defaultValue = "L",
            description = "Server string used to mark the server. Default to L for light-4j."
    )
    String serverString;


    @IntegerField(
            configFieldName = READ_TIMEOUT,
            externalizedKeyName = READ_TIMEOUT,
            description = "Socket read timeout in milliseconds for all listeners. With HTTP/2 this covers the whole connection, including time spent waiting for a response. Omit or leave blank to keep the transport default."
    )
    Integer readTimeout;

    @IntegerField(
            configFieldName = SHUTDOWN_TIMEOUT,
            externalizedKeyName = SHUTDOWN_TIMEOUT,
            description = "The server shutdown timeout in milliseconds after which the executor will be forcefully shut down\n" +
                    "interrupting tasks which are still executing."
    )
    Integer shutdownTimeout;

    @BooleanField(
            configFieldName = ALLOW_UNESCAPED_CHARACTERS_IN_URL,
            externalizedKeyName = ALLOW_UNESCAPED_CHARACTERS_IN_URL,
            defaultValue = "false",
            description = "Flag to set UndertowOptions.ALLOW_UNESCAPED_CHARACTERS_IN_URL. Default to false.\n" +
                    "Please note that this option widens the attack surface and attacker can potentially access your filesystem.\n" +
                    "This should only be used on an internal server and never be used on a server accessed from the Internet."
    )
    boolean allowUnescapedCharactersInUrl;

    @IntegerField(
            configFieldName = MAX_TRANSFER_FILE_SIZE,
            externalizedKeyName = MAX_TRANSFER_FILE_SIZE,
            defaultValue = "1000000",
            description = "Set the max transfer file size for uploading files. Default to 1000000 which is 1 MB.",
            format = Format.u64
    )
    long maxTransferFileSize;

    @BooleanField(
            configFieldName = MASK_CONFIG_PROPERTIES,
            externalizedKeyName = MASK_CONFIG_PROPERTIES,
            defaultValue = "true",
            description = "Indicate if the mask for the module registry should be applied or not. Default to true. If all the sensitive\n" +
                    "properties are encrypted, then this flag can be set to false. This allows the encrypted sensitive properties\n" +
                    "to show up in the server info response. When config server is used, this flag should be set to false so that\n" +
                    "the server info response can be automatically compared with the config server generated server info based on\n" +
                    "the config properties."
    )
    boolean maskConfigProperties;

    private static final List<String> masks = Arrays.asList("keystorePass", "keyPass", "truststorePass", "bootstrapStorePass");
    private Map<String, Object> mappedConfig;
    private static volatile ServerConfig instance;

    private ServerConfig() {
        this(CONFIG_NAME);
    }

    /**
     * Please note that this constructor is only for testing to load different config files
     * to test different configurations.
     * @param configName String
     */
    private ServerConfig(String configName) {
        mappedConfig = Config.getInstance().getJsonMapConfig(configName);
        if (mappedConfig != null) {
            loadData();
        }
    }

    public static ServerConfig load() {
        return load(CONFIG_NAME);
    }

    /**
     * This method is only for testing. Please use load() instead.
     * @param configName String
     * @return ServerConfig
     */
    public static ServerConfig load(String configName) {
        if (CONFIG_NAME.equals(configName)) {
            if (instance != null && instance.getMappedConfig() == Config.getInstance().getJsonMapConfig(configName)) {
                return instance;
            }
            synchronized (ServerConfig.class) {
                if (instance != null && instance.getMappedConfig() == Config.getInstance().getJsonMapConfig(configName)) {
                    return instance;
                }
                ValidatedConfig loaded = loadValidated(configName);
                loaded.options().forEach((key, option) -> {
                    if (option.corrected() && option.originalValue() != null) {
                        logger.warn("Server option: {} set in server.yml is invalid, has been reset to default value.", key);
                    }
                });
                instance = loaded.config();
                Map<String, Object> reportedConfig = validatedConfig(
                        Config.getNoneDecryptedInstance().getJsonMapConfigNoCache(CONFIG_NAME), loaded);
                ModuleRegistry.registerModule(CONFIG_NAME, ServerConfig.class.getName(), reportedConfig, masks);
                return instance;
            }
        }
        return loadValidated(configName).config();
    }

    private static ValidatedConfig loadValidated(String configName) {
        ServerConfig config = new ServerConfig(configName);
        return new ValidatedConfig(config, ServerOption.validateServerOptions(config.mappedConfig, config));
    }

    private record ValidatedConfig(ServerConfig config, Map<String, ServerOption.ValidatedOption> options) {}

    /** Preserve raw key presence and values unless the same input was corrected by validation. */
    private static Map<String, Object> validatedConfig(Map<String, Object> rawConfig, ValidatedConfig loaded) {
        // Never fall back to mappedConfig: it can contain decrypted credentials.
        if (rawConfig == null) {
            if (loaded.config().mappedConfig != null) {
                logger.warn("Non-decrypted server configuration is unavailable; server-info configuration will be empty.");
            }
            return null;
        }
        Map<String, Object> reportedConfig = new HashMap<>(rawConfig);
        loaded.options().forEach((key, option) -> {
            boolean rawPresent = rawConfig.containsKey(key);
            if (option.present() && !rawPresent) {
                logger.warn("Server option {} is absent from non-decrypted reporting configuration; retaining its absence.", key);
            } else if (!option.present() && rawPresent) {
                logger.warn("Server option {} is present only in non-decrypted reporting configuration; retaining the raw reporting value.", key);
            } else if (rawPresent) {
                ServerOption.Comparison comparison = option.compare(rawConfig.get(key));
                if (comparison.decryptionFailureType() != null) {
                    logger.warn("Server option {} could not be decrypted for reporting comparison ({}); check the configured key and ciphertext. Retaining the raw reporting value.",
                            key, comparison.decryptionFailureType());
                } else if (!comparison.matches()) {
                    logger.warn("Server option {} differs between validated and non-decrypted configuration; retaining the raw reporting value.", key);
                } else if (option.corrected()) {
                    reportedConfig.put(key, option.effectiveValue());
                }
            }
        });
        return reportedConfig;
    }

    private void loadData() {
        if(mappedConfig != null) {
            Object object = mappedConfig.get(IP);
            if(object != null) ip = (String)object;
            object = mappedConfig.get(HTTP_PORT);
            if(object != null) httpPort = Config.loadIntegerValue(HTTP_PORT, object);
            object = mappedConfig.get(ENABLE_HTTP);
            if(object != null) enableHttp = Config.loadBooleanValue(ENABLE_HTTP, object);
            object = mappedConfig.get(HTTPS_PORT);
            if(object != null) httpsPort = Config.loadIntegerValue(HTTPS_PORT, object);
            object = mappedConfig.get(ENABLE_HTTPS);
            if(object != null) enableHttps = Config.loadBooleanValue(ENABLE_HTTPS, object);
            object = mappedConfig.get(ENABLE_HTTP2);
            if(object != null) enableHttp2 = Config.loadBooleanValue(ENABLE_HTTP2, object);
            object = mappedConfig.get(KEYSTORE_NAME);
            if(object != null) keystoreName = (String)object;
            object = mappedConfig.get(KEYSTORE_PASS);
            if(object != null) keystorePass = (String)object;
            object = mappedConfig.get(KEY_PASS);
            if(object != null) keyPass = (String)object;
            object = mappedConfig.get(ENABLE_TWO_WAY_TLS);
            if(object != null) enableTwoWayTls = Config.loadBooleanValue(ENABLE_TWO_WAY_TLS, object);
            object = mappedConfig.get(TRUSTSTORE_NAME);
            if(object != null) truststoreName = (String)object;
            object = mappedConfig.get(TRUSTSTORE_PASS);
            if(object != null) truststorePass = (String)object;
            object = mappedConfig.get(ENABLE_REGISTRY);
            if(object != null) enableRegistry = Config.loadBooleanValue(ENABLE_REGISTRY, object);
            object = mappedConfig.get(SERVICE_ID);
            if(object != null) serviceId = (String)object;
            object = mappedConfig.get(SERVICE_NAME);
            if(object != null) serviceName = (String)object;
            object = mappedConfig.get(ENVIRONMENT);
            if(object != null) environment = (String)object;
            object = mappedConfig.get(BUILD_NUMBER);
            if(object != null) buildNumber = (String)object;
            object = mappedConfig.get(DYNAMIC_PORT);
            if(object != null) dynamicPort = Config.loadBooleanValue(DYNAMIC_PORT, object);
            object = mappedConfig.get(MIN_PORT);
            if(object != null) minPort = Config.loadIntegerValue(MIN_PORT, object);
            object = mappedConfig.get(MAX_PORT);
            if(object != null) maxPort = Config.loadIntegerValue(MAX_PORT, object);
            object = mappedConfig.get(BUFFER_SIZE);
            if(object != null) bufferSize = Config.loadIntegerValue(BUFFER_SIZE, object);
            object = mappedConfig.get(IO_THREADS);
            if(object != null) ioThreads = Config.loadIntegerValue(IO_THREADS, object);
            object = mappedConfig.get(WORKER_THREADS);
            if(object != null) workerThreads = Config.loadIntegerValue(WORKER_THREADS, object);
            object = mappedConfig.get(BACKLOG);
            if(object != null) backlog = Config.loadIntegerValue(BACKLOG, object);
            object = mappedConfig.get(READ_TIMEOUT);
            if(object != null) readTimeout = Config.loadIntegerValue(READ_TIMEOUT, object);
            object = mappedConfig.get(SHUTDOWN_TIMEOUT);
            if(object != null) shutdownTimeout = Config.loadIntegerValue(SHUTDOWN_TIMEOUT, object);
            object = mappedConfig.get(SHUTDOWN_GRACEFUL_PERIOD);
            if(object != null) shutdownGracefulPeriod = Config.loadIntegerValue(SHUTDOWN_GRACEFUL_PERIOD, object);
            object = mappedConfig.get(ALWAYS_SET_DATE);
            if(object != null) alwaysSetDate = Config.loadBooleanValue(ALWAYS_SET_DATE, object);
            object = mappedConfig.get(ALLOW_UNESCAPED_CHARACTERS_IN_URL);
            if(object != null) allowUnescapedCharactersInUrl = Config.loadBooleanValue(ALLOW_UNESCAPED_CHARACTERS_IN_URL, object);
            object = mappedConfig.get(SERVER_STRING);
            if(object != null) serverString = (String)object;
            object = mappedConfig.get(BOOTSTRAP_STORE_NAME);
            if(object != null) bootstrapStoreName = (String)object;
            object = mappedConfig.get(BOOTSTRAP_STORE_PASS);
            if(object != null) bootstrapStorePass = (String)object;
            object = mappedConfig.get(MAX_TRANSFER_FILE_SIZE);
            if(object != null) maxTransferFileSize = Config.loadLongValue(MAX_TRANSFER_FILE_SIZE, object);
            object = mappedConfig.get(START_ON_REGISTRY_FAILURE);
            if(object != null) startOnRegistryFailure = Config.loadBooleanValue(START_ON_REGISTRY_FAILURE, object);
            object = mappedConfig.get(MASK_CONFIG_PROPERTIES);
            if(object != null) maskConfigProperties = Config.loadBooleanValue(MASK_CONFIG_PROPERTIES, object);
        }
    }

    @Deprecated
    public static ServerConfig getInstance() {
        return load();
    }

    @Deprecated
    public static ServerConfig getInstance(String configName) {
        return load(configName);
    }

    /**
     * This method is not supposed to be used in production but only in testing.
     * @param configName String
     * @return ServerConfig object
     */
    @Deprecated
    public static ServerConfig get(String configName) {
        return load(configName);
    }

    public Map<String, Object> getMappedConfig() {
        return mappedConfig;
    }

    public String getIp() {
        return ip;
    }

    public void setIp(String ip) {
        this.ip = ip;
    }

    public int getHttpPort() {
    	String port = System.getProperty("httpPort");
    	if (port != null) {
    		try {
    			int newPort = Integer.parseInt(port);
    			httpPort = newPort;
    		}
    		catch (NumberFormatException ex) {
    			ex.printStackTrace(System.err);
    		}
    	}
        return httpPort;
    }

    public void setHttpPort(int httpPort) {
        this.httpPort = httpPort;
    }

    public boolean isEnableHttp() {
        return enableHttp;
    }

    public void setEnableHttp(boolean enableHttp) {
        this.enableHttp = enableHttp;
    }

    public int getHttpsPort() {
    	String port = System.getProperty("httpsPort");
    	if (port != null) {
    		try {
    			int newPort = Integer.parseInt(port);
    			httpsPort = newPort;
    		}
    		catch (NumberFormatException ex) {
    			ex.printStackTrace(System.err);
    		}
    	}
        return httpsPort;
    }

    public void setHttpsPort(int httpsPort) {
        this.httpsPort = httpsPort;
    }

    public boolean isEnableHttps() {
        return enableHttps;
    }

    public void setEnableHttps(boolean enableHttps) {
        this.enableHttps = enableHttps;
    }

    public String getKeystoreName() {
        return keystoreName;
    }

    public void setKeystoreName(String keystoreName) {
        this.keystoreName = keystoreName;
    }

    public String getTruststoreName() {
        return truststoreName;
    }

    public void setTruststoreName(String truststoreName) {
        this.truststoreName = truststoreName;
    }

    public String getKeystorePass() {
        return keystorePass;
    }

    public void setKeystorePass(String keystorePass) {
        this.keystorePass = keystorePass;
    }

    public String getKeyPass() {
        return keyPass;
    }

    public void setKeyPass(String keyPass) {
        this.keyPass = keyPass;
    }

    public String getTruststorePass() {
        return truststorePass;
    }

    public void setTruststorePass(String truststorePass) {
        this.truststorePass = truststorePass;
    }

    public boolean isEnableTwoWayTls() {
        return enableTwoWayTls;
    }

    public void setEnableTwoWayTls(boolean enableTwoWayTls) {
        this.enableTwoWayTls = enableTwoWayTls;
    }

    public boolean isEnableRegistry() {
        return enableRegistry;
    }

    public void setEnableRegistry(boolean enableRegistry) {
        this.enableRegistry = enableRegistry;
    }

    public String getServiceId() {
        return serviceId;
    }

    public void setServiceId(String serviceId) {
        this.serviceId = serviceId;
    }

    public String getServiceName() {
		return serviceName;
	}

	public void setServiceName(String serviceName) {
		this.serviceName = serviceName;
	}

    public boolean isEnableHttp2() {
        return enableHttp2;
    }

    public void setEnableHttp2(boolean enableHttp2) {
        this.enableHttp2 = enableHttp2;
    }

    public String getEnvironment() {
        return environment;
    }

    public void setEnvironment(String environment) {
        this.environment = environment;
    }

    public String getBuildNumber() {
        return buildNumber;
    }

    public void setBuildNumber(String buildNumber) {
        this.buildNumber = buildNumber;
    }

    public boolean isDynamicPort() {
        return dynamicPort;
    }

    public void setDynamicPort(boolean dynamicPort) {
        this.dynamicPort = dynamicPort;
    }

    public int getMinPort() {
        return minPort;
    }

    public void setMinPort(int minPort) {
        this.minPort = minPort;
    }

    public int getMaxPort() {
        return maxPort;
    }

    public void setMaxPort(int maxPort) {
        this.maxPort = maxPort;
    }

    public int getBufferSize() {
        return bufferSize;
    }

    public void setBufferSize(int bufferSize) {
        this.bufferSize = bufferSize;
    }

    public int getIoThreads() {
        return ioThreads;
    }

    public void setIoThreads(int ioThreads) {
        this.ioThreads = ioThreads;
    }

    public int getWorkerThreads() {
        return workerThreads;
    }

    public void setWorkerThreads(int workerThreads) {
        this.workerThreads = workerThreads;
    }

    public int getBacklog() {
        return backlog;
    }

    public void setBacklog(int backlog) {
        this.backlog = backlog;
    }

    public Integer getReadTimeout() {
        return readTimeout;
    }

    public void setReadTimeout(Integer readTimeout) {
        this.readTimeout = readTimeout;
    }

    public Integer getShutdownTimeout() {
        return shutdownTimeout;
    }

    public void setShutdownTimeout(Integer shutdownTimeout) {
        this.shutdownTimeout = shutdownTimeout;
    }

    public int getShutdownGracefulPeriod() {
        return shutdownGracefulPeriod;
    }

    public void setShutdownGracefulPeriod(int shutdownGracefulPeriod) {
        this.shutdownGracefulPeriod = shutdownGracefulPeriod;
    }

    public boolean isAlwaysSetDate() {
        return alwaysSetDate;
    }

    public void setAlwaysSetDate(boolean alwaysSetDate) {
        this.alwaysSetDate = alwaysSetDate;
    }

    public String getServerString() {
        return serverString;
    }

    public void setServerString(String serverString) {
        this.serverString = serverString;
    }

    public boolean isAllowUnescapedCharactersInUrl() {
        return allowUnescapedCharactersInUrl;
    }

    public void setAllowUnescapedCharactersInUrl(boolean allowUnescapedCharactersInUrl) {
        this.allowUnescapedCharactersInUrl = allowUnescapedCharactersInUrl;
    }

    public String getBootstrapStoreName() {
        return bootstrapStoreName;
    }

    public void setBootstrapStoreName(String bootstrapStoreName) {
        this.bootstrapStoreName = bootstrapStoreName;
    }

    public String getBootstrapStorePass() {
        return bootstrapStorePass;
    }

    public void setBootstrapStorePass(String bootstrapStorePass) {
        this.bootstrapStorePass = bootstrapStorePass;
    }

    public long getMaxTransferFileSize() {
        return maxTransferFileSize;
    }

    public void setMaxTransferFileSize(long maxTransferFileSize) {
        this.maxTransferFileSize = maxTransferFileSize;
    }

    public boolean isStartOnRegistryFailure() {
        return startOnRegistryFailure;
    }

    public void setStartOnRegistryFailure(boolean startOnRegistryFailure) {
        this.startOnRegistryFailure = startOnRegistryFailure;
    }

    public boolean isMaskConfigProperties() {
        return maskConfigProperties;
    }

    public void setMaskConfigProperties(boolean maskConfigProperties) {
        this.maskConfigProperties = maskConfigProperties;
    }
}
