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

package com.networknt.config;

import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

/** Compatibility facade for the lightweight shared Jackson policy. */
public final class Jackson2Defaults {
    private Jackson2Defaults() { }

    public static JsonMapper mapper() {
        return com.networknt.jackson.JacksonDefaults.mapper();
    }

    /** Independent mapper for configuration binding without initializing Config or its providers. */
    public static JsonMapper newConfigMapper() {
        return builder().disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS).build();
    }

    public static JsonMapper.Builder builder() {
        return com.networknt.jackson.JacksonDefaults.builder();
    }
}
