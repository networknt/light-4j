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

package com.networknt.handler;

import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Keeps each request on a single configuration and its fully built proxy. */
public final class ReloadableProxy<C> {
    public record Snapshot<C>(C config, ProxyHandler handler) {}

    private final Supplier<C> load;
    private final Predicate<C> isCurrent;
    private final Function<C, ProxyHandler> build;
    private volatile Snapshot<C> active;

    public ReloadableProxy(Supplier<C> load, Function<C, ProxyHandler> build) {
        this(load, config -> config == load.get(), build);
    }

    /** Use a source-specific freshness check when loading creates a new wrapper each time. */
    public ReloadableProxy(Supplier<C> load, Predicate<C> isCurrent, Function<C, ProxyHandler> build) {
        this.load = load;
        this.isCurrent = isCurrent;
        this.build = build;
        active = create(load.get());
    }

    /**
     * Returns the current configuration and handler together. A failed reload propagates
     * to the caller and leaves the last successful snapshot intact. Subsequent requests
     * retry the reload while the configuration differs.
     */
    public Snapshot<C> current() {
        Snapshot<C> snapshot = active;
        return isCurrent.test(snapshot.config()) ? snapshot : reload();
    }

    private synchronized Snapshot<C> reload() {
        if (!isCurrent.test(active.config())) {
            // If construction fails, retain the old pair and retry on the next request.
            active = create(load.get());
        }
        return active;
    }

    private Snapshot<C> create(C config) {
        return new Snapshot<>(config, build.apply(config));
    }
}
