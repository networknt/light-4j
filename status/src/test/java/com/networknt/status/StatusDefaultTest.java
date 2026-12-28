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

package com.networknt.status;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.config.Config;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

/**
 * Created by steve on 23/09/16.
 */
public class StatusDefaultTest {

    @Test
    public void unsupportedContentTypeReturns415() {
        Status status = new Status("ERR11108", "text/plain");
        Assertions.assertEquals(415, status.getStatusCode());
        Assertions.assertEquals("CONTENT_TYPE_NOT_SUPPORTED", status.getMessage());
        Assertions.assertEquals("Content-Type text/plain is not supported for this operation.", status.getDescription());
    }

    @Test
    public void testConstructor() {
        Status status = new Status("ERR10001");
        Assertions.assertEquals(401, status.getStatusCode());
    }

    @Test
    public void testConstructorMissingArgs() {
        Status status = new Status("ERR10048");
        Assertions.assertEquals(404, status.getStatusCode());
        Assertions.assertTrue(status.getDescription().contains("%s"));
    }

    @Test
    public void testLogoutCsrfValidationStatusDoesNotExposeValues() {
        Status status = new Status("ERR11649");
        Assertions.assertEquals(400, status.getStatusCode());
        Assertions.assertEquals("ERR11649", status.getCode());
        Assertions.assertEquals("LOGOUT_CSRF_VALIDATION_FAILED", status.getMessage());
        Assertions.assertEquals("CSRF cookie/header validation failed for logout.", status.getDescription());
        Assertions.assertFalse(status.getDescription().contains("%"));
    }

    @Test
    public void testToString() {
        Status status = new Status("ERR10001");
        System.out.println(status);
        Assertions.assertEquals("{\"statusCode\":401,\"code\":\"ERR10001\",\"message\":\"AUTH_TOKEN_EXPIRED\",\"description\":\"Jwt token in authorization header expired\",\"severity\":\"ERROR\"}", status.toString());
    }

    @Test
    public void testToStringConditionallyWithDefault() {
        Status status = new Status("ERR10001");
        System.out.println(status.toStringConditionally());
        Assertions.assertEquals("{\"statusCode\":401,\"code\":\"ERR10001\",\"message\":\"AUTH_TOKEN_EXPIRED\",\"description\":\"Jwt token in authorization header expired\",\"severity\":\"ERROR\"}", status.toStringConditionally());
    }

    @Test
    public void testToStringWithArgs() {
        Status status = new Status("ERR11000", "parameter name", "original url");
        System.out.println(status);
        Assertions.assertEquals("{\"statusCode\":400,\"code\":\"ERR11000\",\"message\":\"VALIDATOR_REQUEST_PARAMETER_QUERY_MISSING\",\"description\":\"Query parameter parameter name is required on path original url but not found in request.\",\"severity\":\"ERROR\"}", status.toString());
    }

    @Test
    public void testToStringWithoutSeverity() {
        Status status = new Status(400, "ERR11000", "INVALID_AUTH_TOKEN","Incorrect signature or malformed token in authorization header");
        System.out.println(status);
        Assertions.assertEquals("{\"statusCode\":400,\"code\":\"ERR11000\",\"message\":\"INVALID_AUTH_TOKEN\",\"description\":\"Incorrect signature or malformed token in authorization header\",\"severity\":\"ERROR\"}", status.toString());
    }

    @Test
    public void testToStringWithAllArgs() {
        Status status = new Status(400, "ERR11000", "INVALID_AUTH_TOKEN","Incorrect signature or malformed token in authorization header", "SEVERE");
        System.out.println(status);
        Assertions.assertEquals("{\"statusCode\":400,\"code\":\"ERR11000\",\"message\":\"INVALID_AUTH_TOKEN\",\"description\":\"Incorrect signature or malformed token in authorization header\",\"severity\":\"SEVERE\"}", status.toString());
    }

    @Test
    public void testToStringWithMetadata() throws JsonProcessingException {

        Status status = new Status("ERR11000", Map.of("metaKey", Map.of("nestedKey", "nestedValue")), "parameter name", "original url");
        System.out.println(status);
        String expected = "{\"statusCode\":400,\"code\":\"ERR11000\",\"message\":\"VALIDATOR_REQUEST_PARAMETER_QUERY_MISSING\",\"description\":\"Query parameter parameter name is required on path original url but not found in request.\",\"metadata\":{\"metaKey\":{\"nestedKey\":\"nestedValue\"}},\"severity\":\"ERROR\"}";
        ObjectMapper mapper = new ObjectMapper();
        Assertions.assertEquals(expected, status.toStringConditionally());
        HashMap<String, Object> deSerialized = mapper.readValue(expected, new TypeReference<HashMap<String, Object>>() {
        });
        Assertions.assertEquals(deSerialized.get("statusCode"), 400);
        Assertions.assertEquals(deSerialized.get("code"), "ERR11000");
        Assertions.assertEquals(deSerialized.get("message"), "VALIDATOR_REQUEST_PARAMETER_QUERY_MISSING");
        Assertions.assertEquals(deSerialized.get("description"), "Query parameter parameter name is required on path original url but not found in request.");
        Map<String, Object> meta = (Map<String, Object>) deSerialized.get("metadata");
        Assertions.assertNotNull(meta.get("metaKey"));
        Map<String, Object> nested = (Map<String, Object>) meta.get("metaKey");
        Assertions.assertEquals(nested.get("nestedKey"), "nestedValue");
    }

    @Test
    public void testToStringWithEverything() throws JsonProcessingException {

        Status status = new Status("ERR11000", Map.of("metaKey", Map.of("nestedKey", "nestedValue")), "parameter name", "original url");
        System.out.println(status);
        String expected = "{\"statusCode\":400,\"code\":\"ERR11000\",\"message\":\"VALIDATOR_REQUEST_PARAMETER_QUERY_MISSING\",\"description\":\"Query parameter parameter name is required on path original url but not found in request.\",\"metadata\":{\"metaKey\":{\"nestedKey\":\"nestedValue\"}},\"severity\":\"ERROR\"}";
        Assertions.assertEquals(expected, status.toString());
        Assertions.assertEquals(status.toString(), status.toStringConditionally());
    }

    @Test
    public void testToStringWithNullMetadata() {

        Status status = new Status("ERR11000", "parameter name", "original url");
        System.out.println(status);
        Assertions.assertEquals("{\"statusCode\":400,\"code\":\"ERR11000\",\"message\":\"VALIDATOR_REQUEST_PARAMETER_QUERY_MISSING\",\"description\":\"Query parameter parameter name is required on path original url but not found in request.\",\"severity\":\"ERROR\"}", status.toString());
    }

    @Test
    public void testToStringWithoutMetadata() {
        Map<String, Object> config = Status.getConfig();
        config.put("showMessage", true);
        config.put("showDescription", true);
        config.put("showMetadata", false);
        Status status = new Status("ERR11000", Map.of("metaKey", "metaValue"), "parameter name", "original url");
        System.out.println(status.toStringConditionally());
        Assertions.assertEquals("{\"statusCode\":400,\"code\":\"ERR11000\",\"message\":\"VALIDATOR_REQUEST_PARAMETER_QUERY_MISSING\",\"description\":\"Query parameter parameter name is required on path original url but not found in request.\",\"severity\":\"ERROR\"}", status.toStringConditionally());
    }

    @Test
    public void testToStringWithoutMessage() {
        Map<String, Object> config = Status.getConfig();
        config.put("showMessage", false);
        config.put("showDescription", true);
        config.put("showMetadata", true);
        Status status = new Status("ERR11000", Map.of("metaKey", "metaValue"), "parameter name", "original url");
        System.out.println(status);
        Assertions.assertEquals("{\"statusCode\":400,\"code\":\"ERR11000\",\"description\":\"Query parameter parameter name is required on path original url but not found in request.\",\"metadata\":{\"metaKey\":\"metaValue\"},\"severity\":\"ERROR\"}", status.toStringConditionally());
    }

    @Test
    public void testToStringWithoutDescription() {
        Map<String, Object> config = Status.getConfig();
        config.put("showMessage", true);
        config.put("showDescription", false);
        config.put("showMetadata", true);
        Status status = new Status("ERR11000", Map.of("metaKey", "metaValue"), "parameter name", "original url");
        System.out.println(status);
        Assertions.assertEquals("{\"statusCode\":400,\"code\":\"ERR11000\",\"message\":\"VALIDATOR_REQUEST_PARAMETER_QUERY_MISSING\",\"metadata\":{\"metaKey\":\"metaValue\"},\"severity\":\"ERROR\"}", status.toStringConditionally());
    }

    @Test
    public void testToStringWithoutAnything() {
        Map<String, Object> config = Status.getConfig();
        config.put("showDescription", false);
        config.put("showMetadata", false);
        config.put("showMessage", false);
        Status status = new Status("ERR11000", Map.of("metaKey", "metaValue"), "parameter name", "original url");
        System.out.println(status);
        Assertions.assertEquals("{\"statusCode\":400,\"code\":\"ERR11000\",\"severity\":\"ERROR\"}", status.toStringConditionally());
    }


    @Test
    public void testToStringPerf() {
        long start = System.currentTimeMillis();
        Status status = new Status("ERR10001");
        String s = null;
        for(int i = 0; i < 1000000; i++) {
            s = status.toString();
        }
        System.out.println("ToString Perf " + (System.currentTimeMillis() - start));
    }

    /*
    @Test
    public void testToStringAppendPerf() {
        long start = System.currentTimeMillis();
        Status status = new Status("ERR10001");
        String s = null;
        for(int i = 0; i < 1000000; i++) {
            s = status.toStringAppend();
        }
        System.out.println("ToStringAppend Perf " + (System.currentTimeMillis() - start));
    }
    */

    @Test
    public void testJacksonPerf() throws JsonProcessingException {
        ObjectMapper mapper = Config.getInstance().getMapper();
        long start = System.currentTimeMillis();
        Status status = new Status("ERR10001");
        String s = null;
        for(int i = 0; i < 1000000; i++) {
            s = mapper.writeValueAsString(status);
        }
        System.out.println("Jackson Perf " + (System.currentTimeMillis() - start));
    }
}
