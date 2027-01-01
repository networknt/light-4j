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
import java.util.function.Supplier;

/** Keeps each request on a single configuration and its fully built proxy. */
public final class ReloadableProxy<C> {
    public record Snapshot<C>(C config, ProxyHandler handler) {}

    private final Supplier<C> load;
    private final Function<C, ProxyHandler> build;
    private volatile Snapshot<C> active;

    public ReloadableProxy(Supplier<C> load, Function<C, ProxyHandler> build) {
        this.load = load;
        this.build = build;
        active = create(load.get());
    }

    public Snapshot<C> current() {
        Snapshot<C> snapshot = active;
        return snapshot.config() == load.get() ? snapshot : reload();
    }

    private synchronized Snapshot<C> reload() {
        C config = load.get();
        if (active.config() != config) {
            // If construction fails, retain the old pair and retry on the next request.
            active = create(config);
        }
        return active;
    }

    private Snapshot<C> create(C config) {
        return new Snapshot<>(config, build.apply(config));
    }
}
