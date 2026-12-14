package com.networknt.limit;

import com.networknt.exception.FrameworkException;
import com.networknt.limit.key.KeyResolver;
import com.networknt.status.Status;
import com.networknt.utility.Constants;
import io.undertow.server.HttpServerExchange;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 *  Rate limit logic for light-4j framework. The config will define in the limit.yml config file.
 *
 * By default, Rate limit will handle on the server(service) level. But framework support client and address level limitation
 *
 * @author Gavin Chen
 */
public class RateLimiter {
    private static final String LIMIT_KEY_NOT_FOUND = "ERR10073";


    private final Clock clock;

    private final Map<String, Map<TimeUnit, Map<Long, AtomicLong>>> serverTimeMap = new HashMap<>();

    private static final int MAX_EXPIRATIONS_PER_REQUEST = 16;
    private final Map<String, DirectCounter> directTimeMap = new HashMap<>();
    private final NavigableMap<Long, LinkedHashSet<String>> keysByExpiry = new TreeMap<>();

    private static final class DirectCounter {
        final Map<TimeUnit, Map<Long, AtomicLong>> windows = new EnumMap<>(TimeUnit.class);
        long expiresAt = Long.MIN_VALUE;
    }

    private static final Logger logger = LoggerFactory.getLogger(RateLimiter.class);
    static final String ADDRESS_TYPE = "address";
    static final String CLIENT_TYPE = "client";
    static final String USER_TYPE = "user";

    private KeyResolver clientIdKeyResolver;
    private KeyResolver addressKeyResolver;
    private KeyResolver userIdKeyResolver;

    static final DateTimeFormatter formatter = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss z", Locale.ENGLISH).withZone(ZoneId.of("GMT"));

    /**
     * Load config and initial model by Rate limit key.
     * @param config LimitConfig object
     */
    public RateLimiter(LimitConfig config) {
        this(config, Clock.systemUTC());
    }

    RateLimiter(LimitConfig config, Clock clock) {
        this.clock = Objects.requireNonNull(clock);
    }

    static String resolverClass(LimitConfig config) {
        return switch (config.getKey()) {
            case ADDRESS -> Objects.requireNonNullElse(config.getAddressKeyResolver(), "com.networknt.limit.key.RemoteAddressKeyResolver");
            case CLIENT -> Objects.requireNonNullElse(config.getClientIdKeyResolver(), "com.networknt.limit.key.JwtClientIdKeyResolver");
            case USER -> Objects.requireNonNullElse(config.getUserIdKeyResolver(), "com.networknt.limit.key.JwtUserIdKeyResolver");
            case SERVER -> null;
        };
    }

    private void initResolvers(LimitConfig config) throws Exception {
        if (LimitKey.ADDRESS.equals(config.getKey())) {
            String addressKey = resolverClass(config);
            if(addressKeyResolver == null || !addressKeyResolver.getClass().getName().equals(addressKey)) {
                addressKeyResolver = (KeyResolver)Class.forName(addressKey).getDeclaredConstructor().newInstance();
            }
        } else if (LimitKey.CLIENT.equals(config.getKey())) {
            String clientIdKey = resolverClass(config);
            if(clientIdKeyResolver == null || !clientIdKeyResolver.getClass().getName().equals(clientIdKey)) {
                clientIdKeyResolver = (KeyResolver)Class.forName(clientIdKey).getDeclaredConstructor().newInstance();
            }
        } else if (LimitKey.USER.equals(config.getKey())) {
            String userIdKey = resolverClass(config);
            if(userIdKeyResolver == null || !userIdKeyResolver.getClass().getName().equals(userIdKey)) {
                userIdKeyResolver = (KeyResolver)Class.forName(userIdKey).getDeclaredConstructor().newInstance();
            }
        }
    }

    /**
     * Handle the request with the rate limit logic.
     * @param exchange HttpServerExchange
     * @param config LimitConfig
     * @return RateLimitResponse
     */
    public RateLimitResponse handleRequest(final HttpServerExchange exchange, LimitConfig config) {
        try {
            initResolvers(config);
        } catch (Exception e) {
            logger.error("Exception in initResolvers", e);
            throw new FrameworkException(new Status(LIMIT_KEY_NOT_FOUND, "initResolvers"));
        }
        LimitKey limitKey = config.getKey();
        if (LimitKey.ADDRESS.equals(limitKey)) {
            String address = addressKeyResolver.resolve(exchange);
            if(address == null) {
                logger.error("Failed to resolve the address with the address resolver " + addressKeyResolver.getClass().getPackageName());
                Status status = new Status(LIMIT_KEY_NOT_FOUND, LimitKey.ADDRESS, addressKeyResolver.toString());
                throw new FrameworkException(status);
            }
            String path = exchange.getRequestPath();
            return isAllowDirect(address, path, ADDRESS_TYPE, config);
        } else if (LimitKey.CLIENT.equals(limitKey)) {
            String clientId = clientIdKeyResolver.resolve(exchange);
            if(clientId == null) {
                logger.error("Failed to resolve the clientId with the clientId resolver " + clientIdKeyResolver.getClass().getPackageName()  + ". You must put the limit handler after the security handler in the request/response chain.");
                Status status = new Status(LIMIT_KEY_NOT_FOUND, LimitKey.CLIENT, clientIdKeyResolver.getClass().getPackageName());
                throw new FrameworkException(status);
            }
            String path = exchange.getRequestPath();
            return isAllowDirect(clientId, path, CLIENT_TYPE, config);
        } else if (LimitKey.USER.equals(limitKey)) {
            String userId = userIdKeyResolver.resolve(exchange);
            if(userId == null) {
                logger.error("Failed to resolve the userId with the userId resolver " + userIdKeyResolver.getClass().getPackageName()  + ". You must put the limit handler after the security handler in the request/response chain.");
                Status status = new Status(LIMIT_KEY_NOT_FOUND, LimitKey.USER, userIdKeyResolver.getClass().getPackageName());
                throw new FrameworkException(status);
            }
            String path = exchange.getRequestPath();
            return isAllowDirect(userId, path, USER_TYPE, config);
        } else  {
            //By default, the key is server
            String path = exchange.getRequestPath();
            return isAllowByServer(path, config);
        }
    }

    /**
     * Handle logic for direct rate limit setting for address, client and user.
     * Use the type for differential the address/client/user
     * @param directKey direct key
     * @param path String
     * @param type String
     * @param config LimitConfig
     * @return RateLimitResponse response
     */
    protected RateLimitResponse isAllowDirect(String directKey, String path, String type, LimitConfig config) {
        String keyWithPath = directKey + LimitConfig.SEPARATE_KEY + path;
        List<LimitQuota> rateLimit;
        String mapKey = directKey;
        if (ADDRESS_TYPE.equalsIgnoreCase(type)) {
            if (config.getAddress() != null && config.getAddress().directMaps.containsKey(keyWithPath)) {
                rateLimit = config.getAddress().directMaps.get(keyWithPath);
                mapKey = keyWithPath;
            } else if (config.getAddress() != null && config.getAddress().directMaps.containsKey(directKey)) {
                rateLimit = config.getAddress().directMaps.get(directKey);
            } else {
                if(logger.isTraceEnabled()) logger.trace("both keyWithPath and directKey not found in the config, use the default rate limit");
                rateLimit = config.getRateLimit();
            }
        } else if(CLIENT_TYPE.equalsIgnoreCase(type)) {
            if (config.getClient() != null && config.getClient().directMaps.containsKey(keyWithPath)) {
                rateLimit = config.getClient().directMaps.get(keyWithPath);
                mapKey = keyWithPath;
            } else if (config.getClient() != null && config.getClient().directMaps.containsKey(directKey)) {
                rateLimit = config.getClient().directMaps.get(directKey);
            } else {
                rateLimit = config.getRateLimit();
            }
        } else {
            if (config.getUser() != null && config.getUser().directMaps.containsKey(keyWithPath)) {
                rateLimit = config.getUser().directMaps.get(keyWithPath);
                mapKey = keyWithPath;
            } else if (config.getUser() != null && config.getUser().directMaps.containsKey(directKey)) {
                rateLimit = config.getUser().directMaps.get(directKey);
            } else {
                rateLimit = config.getRateLimit();
            }
        }

        synchronized (this) {
            long now = clock.instant().getEpochSecond();
            expireIdleKeys(now);
            DirectCounter counter = directTimeMap.get(mapKey);
            if (counter == null) {
                counter = new DirectCounter();
            }
            RateLimitResponse response = applyQuotas(now, counter.windows, rateLimit, config.isHeadersAlwaysSet());
            if (response.isAllow() && !rateLimit.isEmpty()) {
                long expiresAt = counter.expiresAt;
                for (LimitQuota quota : rateLimit) {
                    expiresAt = Math.max(expiresAt, now + getWindow(quota.unit));
                }
                if (expiresAt > counter.expiresAt) {
                    scheduleExpiry(mapKey, counter, expiresAt);
                }
            }
            return response;
        }
    }

    // Keep one deadline per key. Never shorten a deadline while an older bucket may still be live.
    private void scheduleExpiry(String key, DirectCounter counter, long expiresAt) {
        if (counter.expiresAt == Long.MIN_VALUE) {
            directTimeMap.put(key, counter);
        } else {
            LinkedHashSet<String> previous = keysByExpiry.get(counter.expiresAt);
            previous.remove(key);
            if (previous.isEmpty()) {
                keysByExpiry.remove(counter.expiresAt);
            }
        }
        counter.expiresAt = expiresAt;
        keysByExpiry.computeIfAbsent(expiresAt, ignored -> new LinkedHashSet<>()).add(key);
    }

    // Called under the limiter lock. A burst of simultaneous expirations drains across requests.
    private void expireIdleKeys(long now) {
        for (int i = 0; i < MAX_EXPIRATIONS_PER_REQUEST; i++) {
            var first = keysByExpiry.firstEntry();
            if (first == null || first.getKey() > now) {
                return;
            }
            LinkedHashSet<String> keys = first.getValue();
            directTimeMap.remove(keys.removeFirst());
            if (keys.isEmpty()) {
                keysByExpiry.pollFirstEntry();
            }
        }
    }

    private RateLimitResponse applyQuotas(long now, Map<TimeUnit, Map<Long, AtomicLong>> windows,
                                          List<LimitQuota> rateLimit, boolean headersAlwaysSet) {
        Map<TimeUnit, Long> counts = new EnumMap<>(TimeUnit.class);
        long remaining = Long.MAX_VALUE;
        for (LimitQuota quota : rateLimit) {
            if (quota.value <= 0) {
                return quotaResponse(false, now, quota, 0, 0);
            }
            Map<Long, AtomicLong> buckets = windows.computeIfAbsent(quota.unit, ignored -> new HashMap<>());
            long count = counts.computeIfAbsent(quota.unit, unit -> removeOldEntriesForUser(now, buckets, unit));
            remaining = Math.min(remaining, Math.max(0L, quota.value - count));
        }
        boolean allowed = remaining > 0;
        if (allowed) {
            // Charge each distinct window once, only after all quotas admit the request.
            for (TimeUnit unit : counts.keySet()) {
                windows.get(unit).computeIfAbsent(now, ignored -> new AtomicLong()).incrementAndGet();
            }
            if (!headersAlwaysSet || rateLimit.isEmpty()) {
                return new RateLimitResponse(true, null);
            }
        }

        // Exhausted quotas all have zero remaining. Among tied quotas the last to
        // recover determines the reset, using buckets that include any admitted request.
        LimitQuota selected = rateLimit.getFirst();
        long longestReset = -1;
        for (LimitQuota quota : rateLimit) {
            if (Math.max(0L, quota.value - counts.get(quota.unit)) != remaining) {
                continue;
            }
            long reset = getResetSeconds(now, windows.get(quota.unit), quota);
            if (reset > longestReset) {
                selected = quota;
                longestReset = reset;
            }
        }
        return quotaResponse(allowed, now, selected, allowed ? remaining - 1 : 0, longestReset);
    }

    /**
     * Handle logic for Server type (key = server) rate limit
     * @param path String
     * @param config LimitConfig
     * @return RateLimitResponse rate limit response
     */
    public synchronized RateLimitResponse isAllowByServer(String path, LimitConfig config) {
        String prefix = null; // Unmatched paths share one default quota pool.
        List<LimitQuota> quotas = config.getRateLimit();
        if (config.getServer() != null) {
            for (Map.Entry<String, LimitQuota> entry : config.getServer().entrySet()) {
                if (path.startsWith(entry.getKey())) {
                    prefix = entry.getKey();
                    quotas = List.of(entry.getValue());
                    break;
                }
            }
        }
        Map<TimeUnit, Map<Long, AtomicLong>> windows = serverTimeMap.computeIfAbsent(prefix,
                ignored -> new EnumMap<>(TimeUnit.class));
        return applyQuotas(clock.instant().getEpochSecond(), windows, quotas, config.isHeadersAlwaysSet());
    }

    private long getResetSeconds(long currentTimeWindow, Map<Long, AtomicLong> timeMap, LimitQuota limitQuota) {
        long window = getWindow(limitQuota.unit);
        if (timeMap.isEmpty()) {
            return window;
        }
        long oldest = Long.MAX_VALUE;
        long count = 0;
        long oldestCount = 0;
        for (Map.Entry<Long, AtomicLong> entry : timeMap.entrySet()) {
            long bucketCount = entry.getValue().get();
            count += bucketCount;
            if (entry.getKey() < oldest) {
                oldest = entry.getKey();
                oldestCount = bucketCount;
            }
        }
        // Usually the oldest bucket is enough. If usage exceeds the quota, more buckets may need to expire.
        if (count - oldestCount >= limitQuota.value) {
            for (Map.Entry<Long, AtomicLong> entry : new TreeMap<>(timeMap).entrySet()) {
                count -= entry.getValue().get();
                oldest = entry.getKey();
                if (count < limitQuota.value) {
                    break;
                }
            }
        }
        return Math.max(0L, oldest + window - currentTimeWindow);
    }

    /**
     * Get the Retry-After HTTP date from the same request time and active windows as RateLimit-Reset.
     * @param currentTimeWindow Current time window in epoch seconds
     * @param timeMap Active time windows
     * @param limitQuota Limit quota
     * @return Retry-After header value, or null for a permanently blocked quota
     */
    public String getRetryAfter(Long currentTimeWindow, Map<Long, AtomicLong> timeMap, LimitQuota limitQuota) {
        if (limitQuota.value <= 0) {
            return null;
        }
        long reset = getResetSeconds(currentTimeWindow, timeMap, limitQuota);
        return formatter.format(Instant.ofEpochSecond(currentTimeWindow).plusSeconds(reset));
    }

    private RateLimitResponse quotaResponse(boolean allowed, long now, LimitQuota quota, long remaining, long reset) {
        Map<String, String> headers = new HashMap<>();
        headers.put(Constants.RATELIMIT_LIMIT, quota.value + "/" + quota.unit);
        headers.put(Constants.RATELIMIT_REMAINING, String.valueOf(remaining));
        if (quota.value > 0) {
            headers.put(Constants.RATELIMIT_RESET, reset + "s");
        }
        if (!allowed && quota.value > 0) {
            headers.put(Constants.RETRY_AFTER, formatter.format(Instant.ofEpochSecond(now).plusSeconds(reset)));
        }
        return new RateLimitResponse(allowed, headers);
    }

    private long removeOldEntriesForUser( long currentTimeWindow, Map<Long, AtomicLong> timeWindowVSCountMap, TimeUnit unit)
    {
        List <Long> oldEntriesToBeDeleted=new ArrayList<>();
        long overallCount=0L;
        for (Long timeWindow : timeWindowVSCountMap.keySet()) {
            //Mark old entries (Entries older than the oldest valid time window within the time limit) for deletion
            if ((currentTimeWindow - timeWindow) >= getWindow(unit))
                oldEntriesToBeDeleted.add(timeWindow);
            else
                overallCount+=timeWindowVSCountMap.get(timeWindow).longValue();
        }
        timeWindowVSCountMap.keySet().removeAll(oldEntriesToBeDeleted);
        return overallCount;
    }

    private int getWindow(TimeUnit unit) {
        if (TimeUnit.DAYS.equals(unit)) {
            return 24*60*60;
        } else if (TimeUnit.HOURS.equals(unit)) {
            return 60*60;
        } else if (TimeUnit.MINUTES.equals(unit)) {
            return 60;
        } else {
            return 1;
        }
    }
}
