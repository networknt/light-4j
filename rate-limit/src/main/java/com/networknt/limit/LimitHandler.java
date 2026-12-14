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

package com.networknt.limit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.config.Config;
import com.networknt.handler.Handler;
import com.networknt.handler.MiddlewareHandler;
import com.networknt.status.HttpStatus;
import io.undertow.Handlers;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.HttpString;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;

/**
 * A handler which limits the maximum number of concurrent requests.  Requests beyond the limit will
 * be queued with limited size of queue. If the queue is full, then request will be dropped.
 *
 * @author Steve Hu
 */
public class LimitHandler implements MiddlewareHandler {
    static final Logger logger = LoggerFactory.getLogger(LimitHandler.class);

    private volatile HttpHandler next;
    private record State(LimitConfig config, RateLimiter limiter) {}
    private volatile State state;
    private final String configName;
    private static final ObjectMapper mapper = Config.getInstance().getMapper();


    public LimitHandler() {
        this(LimitConfig.CONFIG_NAME);
    }

    public LimitHandler(String configName) {
        this.configName = configName;
        LimitConfig config = LimitConfig.load(configName);
        state = new State(config, new RateLimiter(config));
        logger.info("RateLimit started with key type {}", config.getKey().name());
    }

    private State currentState() {
        State current = state;
        // Named loads can create new wrappers around the same cached configuration map.
        if (current.config().getMappedConfig() == Config.getInstance().getJsonMapConfig(configName)) {
            return current;
        }
        synchronized (this) {
            LimitConfig config = LimitConfig.load(configName);
            LimitConfig previous = state.config();
            if (previous.getMappedConfig() == config.getMappedConfig()) {
                return state;
            }
            boolean sameKeys = previous.getKey() == config.getKey()
                    && Objects.equals(RateLimiter.resolverClass(previous), RateLimiter.resolverClass(config));
            state = new State(config, sameKeys ? state.limiter() : new RateLimiter(config));
            return state;
        }
    }

    @Override
    public void handleRequest(final HttpServerExchange exchange) throws Exception {
        if(logger.isDebugEnabled()) logger.debug("LimitHandler.handleRequest starts.");
        State current = currentState();
        LimitConfig config = current.config();
        RateLimitResponse rateLimitResponse = current.limiter().handleRequest(exchange, config);
        if (rateLimitResponse.getHeaders() != null) {
            rateLimitResponse.getHeaders().forEach((name, value) ->
                    exchange.getResponseHeaders().add(new HttpString(name), value));
        }
        if (rateLimitResponse.allow) {
            if(logger.isDebugEnabled()) logger.debug("LimitHandler.handleRequest ends.");
            Handler.next(exchange, next);
        } else {
            exchange.getResponseHeaders().add(new HttpString("Content-Type"), "application/json");
            int statusCode = config.getErrorCode()==0 ? HttpStatus.TOO_MANY_REQUESTS.value():config.getErrorCode();
            exchange.setStatusCode(statusCode);
            logger.debug("LimitHandler.handleRequest ends with an error code {}", statusCode);
            exchange.getResponseSender().send(mapper.writeValueAsString(rateLimitResponse));
        }
    }

    @Override
    public HttpHandler getNext() {
        return next;
    }

    @Override
    public MiddlewareHandler setNext(final HttpHandler next) {
        Handlers.handlerNotNull(next);
        this.next = next;
        return this;
    }

    @Override
    public boolean isEnabled() {
        return LimitConfig.load(configName).isEnabled();
    }

}
