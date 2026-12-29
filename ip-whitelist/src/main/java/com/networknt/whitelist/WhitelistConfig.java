/*
 * JBoss, Home of Professional Open Source.
 * Copyright 2014 Red Hat, Inc., and individual contributors
 * as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */


package com.networknt.whitelist;

import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import com.networknt.config.JsonMapper;
import com.networknt.config.schema.*;
import com.networknt.server.ModuleRegistry;
import com.networknt.utility.PathPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xnio.Bits;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@ConfigSchema(
        configKey = "whitelist",
        configName = "whitelist",
        configDescription = "IP Whitelist configuration",
        outputFormats = {OutputFormat.JSON_SCHEMA, OutputFormat.YAML, OutputFormat.CLOUD}
)
public class WhitelistConfig {
    public static final Logger logger = LoggerFactory.getLogger(WhitelistConfig.class);

    public static final String CONFIG_NAME = "whitelist";
    public static final String ENABLED = "enabled";
    public static final String DEFAULT_ALLOW = "defaultAllow";
    public static final String PATHS = "paths";

    /**
     * Standard IP address
     */
    private static final Pattern IP4_EXACT = Pattern.compile("(?:\\d{1,3}\\.){3}\\d{1,3}");

    /**
     * Standard IP address, with some octets replaced by a '*'
     */
    private static final Pattern IP4_WILDCARD = Pattern.compile("(?:(?:\\d{1,3}|\\*)\\.){3}(?:\\d{1,3}|\\*)");

    /**
     * IPv4 address with subnet specified via slash notation
     */
    private static final Pattern IP4_SLASH = Pattern.compile("(?:\\d{1,3}\\.){3}\\d{1,3}\\/\\d\\d?");

    /**
     * Standard full IPv6 address
     */
    private static final Pattern IP6_EXACT = Pattern.compile("(?:[a-fA-F0-9]{1,4}:){7}[a-fA-F0-9]{1,4}");

    /**
     * Standard full IPv6 address, with some parts replaced by a '*'
     */
    private static final Pattern IP6_WILDCARD = Pattern.compile("(?:(?:[a-fA-F0-9]{1,4}|\\*):){7}(?:[a-fA-F0-9]{1,4}|\\*)");

    /**
     * Standard full IPv6 address with subnet specified via slash notation
     */
    private static final Pattern IP6_SLASH = Pattern.compile("(?:[a-fA-F0-9]{1,4}:){7}[a-fA-F0-9]{1,4}\\/\\d{1,3}");

    @BooleanField(
            configFieldName = ENABLED,
            externalizedKeyName = ENABLED,
            defaultValue = "true",
            description = """
                    Indicate if this handler is enabled or not. It is normally used for the third party integration
                    so that only approved IPs can connect to the light-gateway or http-sidecar at certain endpoints.
                    The default value is true, and it will take effect as long as this handler is in the chain.
                    """
    )
    boolean enabled;

    @BooleanField(
            configFieldName = DEFAULT_ALLOW,
            externalizedKeyName = DEFAULT_ALLOW,
            defaultValue = "true",
            description = """
                    When no path matches, defaultAllow determines whether the request is allowed.
                    On a matched path, true allows only listed addresses. False blocks listed addresses
                    and allows every other address.
                    """
    )
    boolean defaultAllow;

    @MapField(
            configFieldName = PATHS,
            externalizedKeyName = PATHS,
            description = """
                    List of path prefixes and their access rules. It supports IPv4 and IPv6 with Exact, Wildcard and
                    Slash format. The first matching prefix wins for all HTTP methods. Prefixes match whole path
                    segments. A trailing slash matters. /admin/ covers /admin/users but leaves /admin uncovered.
                    Put specific paths first and use / last as a catch-all. Blank prefixes are ignored.
                    Prefixes and request paths use the same separators and ignore path parameters.
                    Surrounding whitespace is removed from configured prefixes. Each nonblank prefix must start
                    with / and be unique after trimming and normalization. JSON strings reject repeated keys.
                    Avoid duplicate YAML keys because the YAML loader may discard earlier rules.
                    When enabled, each nonblank prefix requires a non-empty list of IP rules.
                    While enabled, the whitelist keeps its current policy if a reload rejects an IP list.
                    Disabling the whitelist clears that policy and forwards requests to the next handler.
                    Re-enabling with an invalid list causes requests through this handler to fail with HTTP 500.
                    The following format is the YAML format suitable for externalized values.yml in local filesystem.
                     /health/com.networknt.petstore-1.0.0:
                       - 127.0.0.1
                       - 10.10.*.*
                       - 127.0.0.48/30
                     /prometheus:
                       - FE45:00:00:000:0:AAA:FFFF:0045
                       - FE45:00:00:000:0:AAA:FFFF:*
                       - FE45:00:00:000:0:AAA:FFFF:01F4/127
                     /data:
                       - 127.0.0.2
                       - 10.10.*.*
                       - 127.0.0.48/30

                    The following format is the JSON format suitable for both local values.yml and config server.
                    paths: {"/health/com.networknt.petstore-1.0.0":["127.0.0.1","10.10.*.*","127.0.0.48/30"],"/prometheus":["FE45:00:00:000:0:AAA:FFFF:0045","FE45:00:00:000:0:AAA:FFFF:*","FE45:00:00:000:0:AAA:FFFF:01F4/127"],"/data":["127.0.0.2","10.10.*.*","127.0.0.48/30"]}
                    """,
            valueArray = @ArrayField(configFieldName = "rules", items = String.class, minItems = 1, itemsPattern = "[^\\s]")
    )
    Map<String, IpAcl> prefixAcl = new LinkedHashMap<>();

    private final Map<String, Object> mappedConfig;

    // Remember rejected maps too, so each bad reload is logged only once.
    private record Snapshot(Map<String, Object> source, WhitelistConfig policy) {}
    private static volatile Snapshot snapshot;

    private WhitelistConfig(Map<String, Object> mappedConfig) {
        this.mappedConfig = mappedConfig;
        setConfigData();
        if (enabled) {
            setConfigMap();
        }
    }

    public static WhitelistConfig load() {
        return load(CONFIG_NAME);
    }

    public static WhitelistConfig load(String configName) {
        Map<String, Object> source = Config.getInstance().getJsonMapConfig(configName);
        if (!CONFIG_NAME.equals(configName)) {
            return new WhitelistConfig(source);
        }
        Snapshot current = snapshot;
        if (current != null && current.source() == source) {
            return current.policy();
        }
        synchronized (WhitelistConfig.class) {
            source = Config.getInstance().getJsonMapConfig(configName);
            current = snapshot;
            if (current != null && current.source() == source) {
                return current.policy();
            }
            WhitelistConfig policy;
            try {
                policy = new WhitelistConfig(source);
            } catch (ConfigException e) {
                if (current == null || !current.policy().isEnabled()) {
                    throw e;
                }
                logger.error("Rejected whitelist reload. Keeping the previous policy. {}", e.getMessage());
                snapshot = new Snapshot(source, current.policy());
                return current.policy();
            }
            ModuleRegistry.registerModule(configName, WhitelistConfig.class.getName(),
                    Config.getNoneDecryptedInstance().getJsonMapConfigNoCache(configName), null);
            snapshot = new Snapshot(source, policy);
            return policy;
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isDefaultAllow() {
        return defaultAllow;
    }

    public void setDefaultAllow(boolean defaultAllow) {
        this.defaultAllow = defaultAllow;
    }

    public Map<String, IpAcl> getPrefixAcl() {
        return prefixAcl;
    }

    public Map<String, Object> getMappedConfig() {
        return mappedConfig;
    }

    private void setConfigData() {
        Object object = mappedConfig.get(ENABLED);
        if(object != null) enabled = Config.loadBooleanValue(ENABLED, object);
        object = mappedConfig.get(DEFAULT_ALLOW);
        if(object != null) defaultAllow = Config.loadBooleanValue(DEFAULT_ALLOW, object);
    }

    private void setConfigMap() {
        // paths white list mapping
        if (mappedConfig.get(PATHS) != null) {
            Object object = mappedConfig.get(PATHS);
            if(object != null) {
                Map<String, Object> paths;
                if(object instanceof String) {
                    String s = (String)object;
                    s = s.trim();
                    if(logger.isTraceEnabled()) logger.trace("paths = " + s);
                    if(s.startsWith("{")) {
                        // json format
                        try {
                            paths = JsonMapper.objectMapper.readerForMapOf(Object.class)
                                    .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                                    .readValue(s);
                        } catch (JsonProcessingException e) {
                            throw new ConfigException("Invalid whitelist paths JSON: " + e.getOriginalMessage());
                        }
                    } else {
                        throw new ConfigException("paths must be a string start with { in json format.");
                    }
                } else if (object instanceof Map) {
                    paths = (Map)object;
                } else {
                    throw new ConfigException("paths must be string to string list map.");
                }
                setPaths(paths);
            }
        }
    }

    private static boolean isPrefixSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    private static String configuredPrefix(String key) {
        int start = 0;
        int end = key == null ? 0 : key.length();
        while (start < end && isPrefixSpace(key.charAt(start))) {
            start++;
        }
        while (end > start && isPrefixSpace(key.charAt(end - 1))) {
            end--;
        }
        if (start == end) {
            logger.warn("Skipping blank prefix in whitelist paths. Use '/' to match all paths.");
            return null;
        }
        String trimmed = key.substring(start, end);
        if (!trimmed.startsWith("/")) {
            throw new ConfigException("Whitelist path '" + key + "' must start with '/'");
        }
        return PathPolicy.normalizePath(trimmed);
    }

    public void setPaths(Map<String, Object> paths) {
        var prefixes = new HashSet<String>();
        for (Map.Entry<String, Object> entry : paths.entrySet()) {
            String prefix = configuredPrefix(entry.getKey());
            if (prefix == null) {
                continue;
            }
            if (!prefixes.add(prefix)) {
                throw new ConfigException("Duplicate whitelist path after normalization: " + prefix);
            }
            if (!(entry.getValue() instanceof List<?> peers) || peers.isEmpty()) {
                throw new ConfigException("Whitelist path '" + entry.getKey() + "' requires a non-empty list of IP rules");
            }
            for (Object rule : peers) {
                if (!(rule instanceof String peer) || peer.isBlank()) {
                    throw new ConfigException("Invalid IP rule '" + rule + "' for whitelist path '" + entry.getKey() + "'");
                }
                addRule(prefix, peer, !this.defaultAllow);
            }
        }
    }

    private void addRule(final String pathPrefix, final String peer, final boolean deny) {
        if (IP4_EXACT.matcher(peer).matches()) {
            addIpV4ExactMatch(pathPrefix, peer, deny);
        } else if (IP4_WILDCARD.matcher(peer).matches()) {
            addIpV4WildcardMatch(pathPrefix, peer, deny);
        } else if (IP4_SLASH.matcher(peer).matches()) {
            addIpV4SlashPrefix(pathPrefix, peer, deny);
        } else if (IP6_EXACT.matcher(peer).matches()) {
            addIpV6ExactMatch(pathPrefix, peer, deny);
        } else if (IP6_WILDCARD.matcher(peer).matches()) {
            addIpV6WildcardMatch(pathPrefix, peer, deny);
        } else if (IP6_SLASH.matcher(peer).matches()) {
            addIpV6SlashPrefix(pathPrefix, peer, deny);
        } else {
            throw new ConfigException("Invalid IP rule '" + peer + "' for whitelist path '" + pathPrefix + "'");
        }
    }

    private static int parsePrefixLength(String length, int maxLength, String pathPrefix, String peer) {
        int bits = Integer.parseInt(length);
        if (bits < 0 || bits > maxLength) {
            throw new ConfigException("Invalid CIDR prefix length in rule '" + peer + "' for whitelist path '"
                    + pathPrefix + "'. Expected 0 through " + maxLength);
        }
        return bits;
    }

    private void addIpV6SlashPrefix(final String pathPrefix, final String peer, final boolean deny) {
        String[] components = peer.split("\\/");
        String[] parts = components[0].split("\\:");
        int maskLen = parsePrefixLength(components[1], 128, pathPrefix, peer);
        assert parts.length == 8;


        byte[] pattern = new byte[16];
        byte[] mask = new byte[16];

        for (int i = 0; i < 8; ++i) {
            int val = Integer.parseInt(parts[i], 16);
            pattern[i * 2] = (byte) (val >> 8);
            pattern[i * 2 + 1] = (byte) (val & 0xFF);
        }
        for (int i = 0; i < 16; ++i) {
            if (maskLen > 8) {
                mask[i] = (byte) (0xFF);
                maskLen -= 8;
            } else if (maskLen != 0) {
                mask[i] = (byte) (Bits.intBitMask(8 - maskLen, 7) & 0xFF);
                maskLen = 0;
            }
            // Keep masking the remaining host bytes even after the prefix ends.
            pattern[i] &= mask[i];
        }
        IpAcl ipAcl = prefixAcl.get(pathPrefix);
        if(ipAcl == null) {
            ipAcl = new IpAcl();
            prefixAcl.put(pathPrefix, ipAcl);
        }
        ipAcl.getIpv6acl().add(new WhitelistHandler.PrefixIpV6PeerMatch(deny, peer, mask, pattern));
    }

    private static int parseIpv4Octet(String part, String pathPrefix, String peer) {
        int octet = Integer.parseInt(part);
        if (octet > 255) {
            throw new ConfigException("Invalid IPv4 octet '" + part + "' in rule '" + peer
                    + "' for whitelist path '" + pathPrefix + "'. Expected 0 through 255");
        }
        return octet;
    }

    private void addIpV4SlashPrefix(final String pathPrefix, final String peer, final boolean deny) {
        String[] components = peer.split("\\/");
        String[] parts = components[0].split("\\.");
        int maskLen = parsePrefixLength(components[1], 32, pathPrefix, peer);
        final int mask = maskLen == 0 ? 0 : Bits.intBitMask(32 - maskLen, 31);
        int prefix = 0;
        for (int i = 0; i < 4; ++i) {
            prefix <<= 8;
            prefix |= parseIpv4Octet(parts[i], pathPrefix, peer);
        }
        IpAcl ipAcl = prefixAcl.get(pathPrefix);
        if(ipAcl == null) {
            ipAcl = new IpAcl();
            prefixAcl.put(pathPrefix, ipAcl);
        }
        ipAcl.getIpv4acl().add(new WhitelistHandler.PrefixIpV4PeerMatch(deny, peer, mask, prefix & mask));
    }

    private void addIpV6WildcardMatch(final String pathPrefix, final String peer, final boolean deny) {
        byte[] pattern = new byte[16];
        byte[] mask = new byte[16];
        String[] parts = peer.split("\\:");
        assert parts.length == 8;
        for (int i = 0; i < 8; ++i) {
            if (!parts[i].equals("*")) {
                int val = Integer.parseInt(parts[i], 16);
                pattern[i * 2] = (byte) (val >> 8);
                pattern[i * 2 + 1] = (byte) (val & 0xFF);
                mask[i * 2] = (byte) (0xFF);
                mask[i * 2 + 1] = (byte) (0xFF);
            }
        }
        IpAcl ipAcl = prefixAcl.get(pathPrefix);
        if(ipAcl == null) {
            ipAcl = new IpAcl();
            prefixAcl.put(pathPrefix, ipAcl);
        }
        ipAcl.getIpv6acl().add(new WhitelistHandler.PrefixIpV6PeerMatch(deny, peer, mask, pattern));
    }

    private void addIpV4WildcardMatch(final String pathPrefix, final String peer, final boolean deny) {
        String[] parts = peer.split("\\.");
        int mask = 0;
        int prefix = 0;
        for (int i = 0; i < 4; ++i) {
            mask <<= 8;
            prefix <<= 8;
            String part = parts[i];
            if (!part.equals("*")) {
                mask |= 0xFF;
                prefix |= parseIpv4Octet(part, pathPrefix, peer);
            }
        }
        IpAcl ipAcl = prefixAcl.get(pathPrefix);
        if(ipAcl == null) {
            ipAcl = new IpAcl();
            prefixAcl.put(pathPrefix, ipAcl);
        }
        ipAcl.getIpv4acl().add(new WhitelistHandler.PrefixIpV4PeerMatch(deny, peer, mask, prefix));
    }

    private void addIpV6ExactMatch(final String pathPrefix, final String peer, final boolean deny) {
        byte[] bytes = new byte[16];
        String[] parts = peer.split("\\:");
        assert parts.length == 8;
        for (int i = 0; i < 8; ++i) {
            int val = Integer.parseInt(parts[i], 16);
            bytes[i * 2] = (byte) (val >> 8);
            bytes[i * 2 + 1] = (byte) (val & 0xFF);
        }
        IpAcl ipAcl = prefixAcl.get(pathPrefix);
        if(ipAcl == null) {
            ipAcl = new IpAcl();
            prefixAcl.put(pathPrefix, ipAcl);
        }
        ipAcl.getIpv6acl().add(new WhitelistHandler.ExactIpV6PeerMatch(deny, peer, bytes));
    }

    private void addIpV4ExactMatch(final String pathPrefix, final String peer, final boolean deny) {
        String[] parts = peer.split("\\.");
        byte[] bytes = new byte[4];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) parseIpv4Octet(parts[i], pathPrefix, peer);
        }
        IpAcl ipAcl = prefixAcl.get(pathPrefix);
        if(ipAcl == null) {
            ipAcl = new IpAcl();
            prefixAcl.put(pathPrefix, ipAcl);
        }
        ipAcl.getIpv4acl().add(new WhitelistHandler.ExactIpV4PeerMatch(deny, peer, bytes));
    }

    @Override
    public String toString() {
        return "WhitelistConfig{" +
                "enabled=" + enabled +
                ", defaultAllow=" + defaultAllow +
                ", prefixAcl=" + prefixAcl +
                '}';
    }
}
