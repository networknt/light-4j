package com.networknt.handler;

import io.undertow.server.handlers.proxy.LoadBalancingProxyClient;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ReloadableProxyTest {
    private static ProxyHandler build(Map<String, Integer> limits) {
        return ProxyHandler.builder().setProxyClient(new LoadBalancingProxyClient())
                .setMaxConnectionRetries(1).setPathPrefixMaxConnectionRetries(limits).build();
    }

    @Test
    void concurrentRequestsAdoptTheSameCompletedReplacement() throws Exception {
        var source = new AtomicReference<>(Map.of("/pay", 3));
        var building = new CountDownLatch(1);
        var observed = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var proxy = new ReloadableProxy<>(() -> {
            var config = source.get();
            if (building.getCount() == 0) observed.countDown();
            return config;
        }, limits -> {
            if (limits.get("/pay") == 0) {
                building.countDown();
                await(release);
            }
            return build(limits);
        });
        var original = proxy.current();
        source.set(Map.of("/pay", 0));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(proxy::current);
            await(building);
            var second = pool.submit(proxy::current);
            try {
                await(observed);
                assertEquals(3, original.handler().resolveMaxConnectionRetries("/pay", null));
            } finally {
                release.countDown();
            }
            var replacement = first.get(5, TimeUnit.SECONDS);
            assertSame(replacement, second.get(5, TimeUnit.SECONDS));
            assertSame(source.get(), replacement.config());
            assertEquals(0, replacement.handler().resolveMaxConnectionRetries("/pay", null));
        }
    }

    @Test
    void failedBuildLeavesPreviousSnapshotIntactAndRetriesTheSameConfig() {
        var originalLimits = Map.of("/pay", 3);
        var source = new AtomicReference<>(originalLimits);
        var fail = new AtomicBoolean();
        var proxy = new ReloadableProxy<>(source::get, limits -> {
            if (fail.getAndSet(false)) throw new IllegalStateException("build failed");
            return build(limits);
        });
        var original = proxy.current();
        var changed = Map.of("/pay", 0);
        source.set(changed);
        fail.set(true);
        assertThrows(IllegalStateException.class, proxy::current);
        source.set(originalLimits);
        assertSame(original, proxy.current());
        source.set(changed);
        fail.set(true);
        assertThrows(IllegalStateException.class, proxy::current);
        assertEquals(0, proxy.current().handler().resolveMaxConnectionRetries("/pay", null));
        source.set(Map.of());
        assertEquals(1, proxy.current().handler().resolveMaxConnectionRetries("/pay", null));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
