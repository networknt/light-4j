package com.networknt.limit;

import com.networknt.httpstring.AttachmentConstants;
import com.networknt.utility.Constants;
import io.undertow.server.HttpServerExchange;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class RateLimiterHeaderTest {
    @Test
    @ResourceLock(Resources.TIME_ZONE)
    void retryAfterUsesGmtInBothWindowPaths() {
        TimeZone previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Toronto"));
            RateLimiter limiter = new RateLimiter(null);
            long now = Instant.now().getEpochSecond();
            assertAll(
                    () -> assertEquals(Instant.ofEpochSecond(now + 1), retryInstant(limiter.getRetryAfter(now,
                            Map.of(now, new AtomicLong(1)), new LimitQuota(1, TimeUnit.SECONDS)))),
                    () -> assertEquals(Instant.ofEpochSecond(now + 30), retryInstant(limiter.getRetryAfter(now,
                            Map.of(now - 30, new AtomicLong(1)), new LimitQuota(1, TimeUnit.MINUTES)))));
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    @Test
    void retryAfterUsesOldestActiveWindowRegardlessOfIterationOrder() {
        RateLimiter limiter = new RateLimiter(null);
        long now = Instant.now().getEpochSecond();
        Map<Long, AtomicLong> windows = new LinkedHashMap<>();
        windows.put(now - 5, new AtomicLong(1));
        windows.put(now - 40, new AtomicLong(2));
        windows.put(now - 20, new AtomicLong(1));
        assertEquals(Instant.ofEpochSecond(now + 20), retryInstant(limiter.getRetryAfter(now,
                windows, new LimitQuota(4, TimeUnit.MINUTES))));
    }

    @Test
    void retryAfterWaitsForEnoughBucketsToExpire() {
        RateLimiter limiter = new RateLimiter(null);
        long now = 1_700_000_045L;
        Map<Long, AtomicLong> windows = new LinkedHashMap<>();
        windows.put(now - 5, new AtomicLong(1));
        windows.put(now - 45, new AtomicLong(1));
        windows.put(now - 25, new AtomicLong(2));
        assertEquals(Instant.ofEpochSecond(now + 35), retryInstant(limiter.getRetryAfter(now,
                windows, new LimitQuota(2, TimeUnit.MINUTES))));
    }

    @Test
    void retryAfterHandlesHourAndDayWindows() {
        RateLimiter limiter = new RateLimiter(null);
        long now = 1_700_000_045L;
        for (TimeUnit unit : List.of(TimeUnit.HOURS, TimeUnit.DAYS)) {
            long window = unit.toSeconds(1);
            Map<Long, AtomicLong> windows = new LinkedHashMap<>();
            windows.put(now - 1, new AtomicLong(1));
            windows.put(now - window + 7, new AtomicLong(1));
            assertEquals(Instant.ofEpochSecond(now + 7), retryInstant(limiter.getRetryAfter(now,
                    windows, new LimitQuota(2, unit))));
        }
    }

    @Test
    void serverAndAddressHeadersMatchActualQuotaRecovery() {
        for (LimitKey key : List.of(LimitKey.SERVER, LimitKey.ADDRESS)) {
            LimitConfig config = config(key, 3, TimeUnit.MINUTES);
            MutableClock clock = new MutableClock();
            RateLimiter limiter = new RateLimiter(config, clock);
            assertTrue(request(limiter, config).isAllow());
            clock.advance(20);
            RateLimitResponse second = request(limiter, config);
            assertTrue(second.isAllow());
            assertEquals("40s", second.getHeaders().get(Constants.RATELIMIT_RESET));
            assertFalse(second.getHeaders().containsKey(Constants.RETRY_AFTER));
            clock.advance(20);
            assertTrue(request(limiter, config).isAllow());
            clock.advance(5);
            assertRejected(request(limiter, config), clock, 15);
            clock.advance(14);
            assertRejected(request(limiter, config), clock, 1);
            clock.advance(1);
            RateLimitResponse recovered = request(limiter, config);
            assertTrue(recovered.isAllow());
            assertEquals("20s", recovered.getHeaders().get(Constants.RATELIMIT_RESET));
        }
    }

    @Test
    void secondQuotaExpiresAtTheNextSecondBoundary() {
        for (LimitKey key : List.of(LimitKey.SERVER, LimitKey.ADDRESS)) {
            LimitConfig config = config(key, 1, TimeUnit.SECONDS);
            MutableClock clock = new MutableClock();
            RateLimiter limiter = new RateLimiter(config, clock);
            assertTrue(request(limiter, config).isAllow());
            assertRejected(request(limiter, config), clock, 1);
            clock.advance(1);
            assertTrue(request(limiter, config).isAllow());
        }
    }

    @Test
    void existingUsageAboveQuotaNeedsMoreThanOneExpiry() {
        LimitConfig config = config(LimitKey.SERVER, 4, TimeUnit.MINUTES);
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(config, clock);
        assertTrue(request(limiter, config).isAllow());
        clock.advance(20);
        assertTrue(request(limiter, config).isAllow());
        assertTrue(request(limiter, config).isAllow());
        clock.advance(20);
        assertTrue(request(limiter, config).isAllow());
        config.setRateLimit(List.of(new LimitQuota(2, TimeUnit.MINUTES)));
        clock.advance(5);
        assertRejected(request(limiter, config), clock, 35);
        clock.advance(15);
        assertRejected(request(limiter, config), clock, 20);
        clock.advance(20);
        assertTrue(request(limiter, config).isAllow());
    }

    @Test
    void remainingIncludesTheFirstAndCurrentRequest() {
        for (LimitKey key : List.of(LimitKey.SERVER, LimitKey.ADDRESS)) {
            LimitConfig config = config(key, 3, TimeUnit.MINUTES);
            MutableClock clock = new MutableClock();
            RateLimiter limiter = new RateLimiter(config, clock);
            for (int remaining = 2; remaining >= 0; remaining--) {
                RateLimitResponse response = request(limiter, config);
                assertTrue(response.isAllow());
                assertEquals(Map.of(Constants.RATELIMIT_LIMIT, "3/MINUTES",
                        Constants.RATELIMIT_REMAINING, String.valueOf(remaining),
                        Constants.RATELIMIT_RESET, "60s"), response.getHeaders());
            }
            assertRejected(request(limiter, config), clock, 60);
            clock.advance(60);
            assertEquals("2", request(limiter, config).getHeaders().get(Constants.RATELIMIT_REMAINING));
            config.setHeadersAlwaysSet(false);
            assertNull(request(limiter, config).getHeaders());
        }
    }

    @Test
    void clientChargesEveryDistinctWindowOnlyOnAdmission() {
        LimitConfig config = config(LimitKey.CLIENT, 2, TimeUnit.SECONDS);
        config.setRateLimit(List.of(new LimitQuota(2, TimeUnit.SECONDS), new LimitQuota(3, TimeUnit.MINUTES),
                new LimitQuota(5, TimeUnit.MINUTES)));
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(config, clock);
        assertTrue(request(limiter, config).isAllow());
        assertTrue(request(limiter, config).isAllow());
        assertRejected(request(limiter, config), clock, 1);
        clock.advance(1);
        RateLimitResponse third = request(limiter, config);
        assertTrue(third.isAllow());
        assertEquals("0", third.getHeaders().get(Constants.RATELIMIT_REMAINING));
        RateLimitResponse rejected = request(limiter, config);
        assertEquals("3/MINUTES", rejected.getHeaders().get(Constants.RATELIMIT_LIMIT));
        assertRejected(rejected, clock, 59);

        // The rejection by the minute quota must leave the second quota's last slot available.
        config.setRateLimit(List.of(new LimitQuota(2, TimeUnit.SECONDS), new LimitQuota(4, TimeUnit.MINUTES)));
        assertTrue(request(limiter, config).isAllow());
        assertRejected(request(limiter, config), clock, 59);
    }

    @Test
    void tiedClientQuotasReportTheLongestWaitInEitherOrder() {
        LimitQuota second = new LimitQuota(2, TimeUnit.SECONDS);
        LimitQuota minute = new LimitQuota(2, TimeUnit.MINUTES);
        for (List<LimitQuota> quotas : List.of(List.of(second, minute), List.of(minute, second))) {
            LimitConfig config = config(LimitKey.CLIENT, 2, TimeUnit.SECONDS);
            config.setRateLimit(quotas);
            MutableClock clock = new MutableClock();
            RateLimiter limiter = new RateLimiter(config, clock);
            for (int remaining = 1; remaining >= 0; remaining--) {
                RateLimitResponse response = request(limiter, config);
                assertTrue(response.isAllow());
                assertEquals(Map.of(Constants.RATELIMIT_LIMIT, "2/MINUTES",
                        Constants.RATELIMIT_REMAINING, String.valueOf(remaining),
                        Constants.RATELIMIT_RESET, "60s"), response.getHeaders());
            }
            RateLimitResponse rejected = request(limiter, config);
            assertRejected(rejected, clock, 60);
            assertEquals("2/MINUTES", rejected.getHeaders().get(Constants.RATELIMIT_LIMIT));
            clock.advance(59);
            assertRejected(request(limiter, config), clock, 1);
            clock.advance(1);
            assertTrue(request(limiter, config).isAllow());
        }
    }

    @Test
    void serverDefaultsShareAllWindowsAcrossUnmatchedPaths() {
        LimitConfig config = config(LimitKey.SERVER, 2, TimeUnit.SECONDS);
        config.setRateLimit(List.of(new LimitQuota(2, TimeUnit.SECONDS), new LimitQuota(3, TimeUnit.MINUTES)));
        config.setServer(Map.of("/special", new LimitQuota(1, TimeUnit.HOURS)));
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(config, clock);
        assertTrue(limiter.isAllowByServer("/a", config).isAllow());
        assertTrue(limiter.isAllowByServer("/b", config).isAllow());
        assertRejected(limiter.isAllowByServer("/c", config), clock, 1);
        clock.advance(1);
        assertTrue(limiter.isAllowByServer("/c", config).isAllow());
        assertRejected(limiter.isAllowByServer("/a", config), clock, 59);
        assertTrue(limiter.isAllowByServer("/special/a", config).isAllow());
        assertRejected(limiter.isAllowByServer("/special/b", config), clock, 3600);
        clock.advance(59);
        assertTrue(limiter.isAllowByServer("/b", config).isAllow());
    }

    @Test
    void sweepRemovesIdleKeysOnlyAfterTheirLongestWindowExpires() throws ReflectiveOperationException {
        LimitConfig config = config(LimitKey.CLIENT, 1, TimeUnit.SECONDS);
        config.setRateLimit(List.of(new LimitQuota(1, TimeUnit.SECONDS), new LimitQuota(1, TimeUnit.HOURS)));
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(config, clock);
        assertTrue(limiter.isAllowDirect("idle", "/", RateLimiter.CLIENT_TYPE, config).isAllow());
        Map<?, ?> counters = directCounters(limiter);
        clock.advance(60);
        assertTrue(limiter.isAllowDirect("later", "/", RateLimiter.CLIENT_TYPE, config).isAllow());
        assertRejected(limiter.isAllowDirect("idle", "/", RateLimiter.CLIENT_TYPE, config), clock, 3540);
        clock.advance(3540);
        assertTrue(limiter.isAllowDirect("new", "/", RateLimiter.CLIENT_TYPE, config).isAllow());
        assertFalse(counters.containsKey("idle"));
        assertRejected(limiter.isAllowDirect("later", "/", RateLimiter.CLIENT_TYPE, config), clock, 60);
    }

    @Test
    void simultaneousExpirationsDrainInBatchesAndAnExtendedDeadlineSurvives() throws ReflectiveOperationException {
        LimitConfig config = config(LimitKey.CLIENT, 2, TimeUnit.MINUTES);
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(config, clock);
        Map<?, ?> counters = directCounters(limiter);
        for (int i = 0; i < 100; i++) {
            assertTrue(limiter.isAllowDirect("idle-" + i, "/", RateLimiter.CLIENT_TYPE, config).isAllow());
        }
        assertTrue(limiter.isAllowDirect("active", "/", RateLimiter.CLIENT_TYPE, config).isAllow());
        clock.advance(30);
        assertTrue(limiter.isAllowDirect("active", "/", RateLimiter.CLIENT_TYPE, config).isAllow());
        clock.advance(30);
        assertTrue(limiter.isAllowDirect("active", "/", RateLimiter.CLIENT_TYPE, config).isAllow());
        assertTrue(counters.size() > 1 && counters.size() < 101);
        for (int i = 0; i < 100; i++) {
            assertRejected(limiter.isAllowDirect("active", "/", RateLimiter.CLIENT_TYPE, config), clock, 30);
        }
        assertEquals(java.util.Set.of("active"), counters.keySet());
    }

    private static Map<?, ?> directCounters(RateLimiter limiter) throws ReflectiveOperationException {
        var field = RateLimiter.class.getDeclaredField("directTimeMap");
        field.setAccessible(true);
        return (Map<?, ?>) field.get(limiter);
    }

    @Test
    void zeroQuotaRejectsWithEmptyAndPreviouslyActiveWindows() {
        for (LimitKey key : List.of(LimitKey.SERVER, LimitKey.ADDRESS)) {
            for (TimeUnit unit : List.of(TimeUnit.SECONDS, TimeUnit.MINUTES, TimeUnit.HOURS, TimeUnit.DAYS)) {
                LimitConfig config = config(key, 0, unit);
                config.setHeadersAlwaysSet(false);
                MutableClock clock = new MutableClock();
                RateLimiter limiter = new RateLimiter(config, clock);
                long window = unit.toSeconds(1);
                assertBlocked(request(limiter, config), unit);
                config.setRateLimit(List.of(new LimitQuota(1, unit)));
                assertTrue(request(limiter, config).isAllow());
                config.setRateLimit(List.of(new LimitQuota(0, unit)));
                assertBlocked(request(limiter, config), unit);
                clock.advance(window);
                assertBlocked(request(limiter, config), unit);
            }
        }
    }

    private static void assertBlocked(RateLimitResponse response, TimeUnit unit) {
        assertFalse(response.isAllow());
        assertEquals(Map.of(Constants.RATELIMIT_LIMIT, "0/" + unit,
                Constants.RATELIMIT_REMAINING, "0"), response.getHeaders());
    }

    private static LimitConfig config(LimitKey key, int quota, TimeUnit unit) {
        LimitConfig config = LimitConfig.load("rate-limiter-test");
        config.setKey(key);
        config.setServer(null);
        config.setAddress(null);
        config.setHeadersAlwaysSet(true);
        config.setRateLimit(List.of(new LimitQuota(quota, unit)));
        return config;
    }

    private static RateLimitResponse request(RateLimiter limiter, LimitConfig config) {
        HttpServerExchange exchange = new HttpServerExchange(null);
        exchange.setRequestPath("/headers-test");
        exchange.setSourceAddress(new InetSocketAddress("127.0.0.1", 12345));
        exchange.putAttachment(AttachmentConstants.AUDIT_INFO, Map.of(Constants.CLIENT_ID_STRING, "test-client"));
        return limiter.handleRequest(exchange, config);
    }

    private static void assertRejected(RateLimitResponse response, Clock clock, long seconds) {
        assertFalse(response.isAllow());
        assertEquals("0", response.getHeaders().get(Constants.RATELIMIT_REMAINING));
        assertEquals(seconds + "s", response.getHeaders().get(Constants.RATELIMIT_RESET));
        String retry = response.getHeaders().get(Constants.RETRY_AFTER);
        assertTrue(retry.endsWith(" GMT"));
        assertEquals(Instant.ofEpochSecond(clock.instant().getEpochSecond() + seconds), retryInstant(retry));
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.ofEpochSecond(1_700_000_012L, 900_000_000L);

        void advance(long seconds) {
            now = now.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static Instant retryInstant(String header) {
        return ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
    }
}
