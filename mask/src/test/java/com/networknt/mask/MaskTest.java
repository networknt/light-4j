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

package com.networknt.mask;

import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.Option;
import com.jayway.jsonpath.spi.json.Jackson3JsonProvider;
import com.jayway.jsonpath.spi.json.JsonProvider;
import com.jayway.jsonpath.spi.json.JsonSmartJsonProvider;
import com.jayway.jsonpath.spi.mapper.Jackson3MappingProvider;
import com.jayway.jsonpath.spi.mapper.MappingProvider;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InputStream;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public class MaskTest {

    @BeforeAll
    public static void runOnceBeforeClass() {
        Configuration.setDefaults(new Configuration.Defaults() {

            private final JsonProvider jsonProvider = new Jackson3JsonProvider(com.networknt.config.Jackson2Defaults.mapper());
            private final MappingProvider mappingProvider = new Jackson3MappingProvider(com.networknt.config.Jackson2Defaults.mapper());

            @Override
            public JsonProvider jsonProvider() {
                return jsonProvider;
            }

            @Override
            public MappingProvider mappingProvider() {
                return mappingProvider;
            }

            @Override
            public Set<Option> options() {
                return EnumSet.noneOf(Option.class);
            }
        });
    }

    @Test
    public void testMaskString() {
        String url1 = "/v1/customer?sin=123456789&password=secret&number=1234567890123456";
        String output = Mask.maskString(url1, "uri");
        System.out.println("ouput = " + output);
        Assertions.assertEquals("/v1/customer?sin=masked&password=******&number=----------------", output);
    }

    @Test
    public void testMaskQueryParameter() {
        String test = "aaaa";
        String output = Mask.maskRegex(test, "queryParameter", "accountNo");
        System.out.println("output = " + output);
        Assertions.assertEquals(output, "****");
    }

    @Test
    public void testMaskRequestHeader() {
        String testHeader1 = "test";
        String testHeader2 = "tests";
        String output1 = Mask.maskRegex(testHeader1, "requestHeader", "header1");
        System.out.println("output1 = " + output1);
        Assertions.assertEquals(output1, "****");
        String output2 = Mask.maskRegex(testHeader2, "requestHeader", "header2");
        Assertions.assertEquals(output2, "*****");
    }

    @Test
    public void testMaskResponseHeader() {
        String testHeader = "header";
        String output = Mask.maskRegex(testHeader, "responseHeader", "header3");
        System.out.println("output = " + output);
        Assertions.assertEquals(output, "******");
    }
    @Test
    public void testMaskRequestBody() {
        String input = "{\"name\":\"Steve\",\"contact\":{\"phone\":\"416-111-1111\"},\"password\":\"secret\"}";
        String output = Mask.maskJson(input, "test1");
        System.out.println(output);
        Assertions.assertEquals(JsonPath.parse(output).read("$.contact.phone"), "************");
        Assertions.assertEquals(JsonPath.parse(output).read("$.password"), "******");
        Assertions.assertEquals(output, "{\"name\":\"Steve\",\"contact\":{\"phone\":\"************\"},\"password\":\"******\"}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"12345678901234", "12.34", "true", "{\"secret\":\"fixture\"}"})
    void masksNonStringTargetAfterAnotherRuleMatches(String value) {
        String input = "{\"contact\":{\"phone\":\"123\"},\"password\":" + value + "}";
        String masked = Mask.maskJson(input, "test1");
        Assertions.assertEquals("{\"contact\":{\"phone\":\"***\"},\"password\":\"*\"}", masked);
    }

    @Test
    void masksDetachedCopyOfRequestBody() {
        Map<String, Object> contact = new LinkedHashMap<>();
        contact.put("phone", "123");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("contact", contact);
        body.put("password", true);

        String masked = Mask.maskJson(body, "test1");

        Assertions.assertEquals("{\"contact\":{\"phone\":\"***\"},\"password\":\"*\"}", masked);
        Assertions.assertEquals(true, body.get("password"));
        Assertions.assertSame(contact, body.get("contact"));
        Assertions.assertEquals("123", contact.get("phone"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"$", "@", " @ "})
    void masksRootObjectWithDynamicRule(String path) {
        Assertions.assertEquals("\"*\"", Mask.maskJson("{\"id\":123}", Map.of(path, "(.*)")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"root", "rootAlias", "paddedRootAlias"})
    void masksRootObjectWithConfiguredRule(String key) {
        Assertions.assertEquals("\"*\"", Mask.maskJson("{\"id\":123}", key));
    }

    @ParameterizedTest
    @ValueSource(strings = {"$", "@", " @ "})
    void rootRuleHonorsListenersAndPreservesDocumentShape(String path) {
        Configuration config = Configuration.defaultConfiguration()
                .jsonProvider(new JsonSmartJsonProvider())
                .addOptions(Option.ALWAYS_RETURN_LIST);
        Map<String, String> rootRule = Map.of(path, "(.*)");
        DocumentContext ctx = JsonPath.using(config).parse("{\"id\":123}");
        Assertions.assertEquals("\"*\"", Mask.maskJson(ctx, rootRule));

        Configuration guarded = config.addEvaluationListeners(match -> {
            throw new IllegalArgumentException("Unsupported target");
        });
        DocumentContext guardedCtx = JsonPath.using(guarded).parse("{\"id\":123}");
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> Mask.maskJson(guardedCtx, rootRule));
    }

    @Test
    void masksEachWildcardMatchAndPreservesNull() {
        String input = "{\"items\":[\"abc\",123,12345678901234,12.34,false,{\"secret\":1},null]}";
        String masked = Mask.maskJson(input, Map.of("$.items[*]", "(.*)"));
        Assertions.assertEquals("{\"items\":[\"***\",\"***\",\"*\",\"*\",\"*\",\"*\",null]}", masked);
    }

    @Test
    void masksSingleWildcardMatchAndDirectArray() {
        String input = "{\"items\":[{\"id\":12345678901234}],\"values\":[true,\"abc\",null]}";
        String masked = Mask.maskJson(input, Map.of("$.items[*].id", "(.*)", "$.values", "(.*)"));
        Assertions.assertEquals("{\"items\":[{\"id\":\"*\"}],\"values\":[\"*\",\"***\",null]}", masked);
    }

    @Test
    public void testMaskResponseBody() {
        String input =
                "{\"name\":\"Steve\",\n" +
                        "\"list\":[\n" +
                        "    {\"name\": \"Nick\"},\n" +
                        "    {\n" +
                        "        \"name\": \"Wen\",\n" +
                        "        \"accounts\": [\"1\", \"2\", \"3\"]\n" +
                        "    },\n" +
                        "    {\n" +
                        "        \"name\": \"Steve\",\n" +
                        "        \"accounts\": [\"4\", \"5\", \"666666\"]\n" +
                        "    },\n" +
                        "    \"secret1\", \"secret2\"],\n" +
                        "\"list1\": [\"1\", \"333\", \"55555\"],\n" +
                        "\"password\":\"secret\"}";
//        String input = "{\"name\":\"Steve\",\"list\":[\"secret1\", \"secret2\"],\"password\":\"secret\"}";
        String output = Mask.maskJson(input, "test2");
        System.out.println(output);
        Assertions.assertEquals(JsonPath.parse(output).read("$.list[2].accounts[2]"), "******");
        Assertions.assertEquals(JsonPath.parse(output).read("$.list[1].name"), "***");
        Assertions.assertEquals(JsonPath.parse(output).read("$.list1[2]"), "*****");
        Assertions.assertEquals(JsonPath.parse(output).read("$.password"), "******");
    }

    @Test
    public void testMaskIssue942()
    {
        String input = "{\"name\":\"Steve\", \"list\":[{\"name\":\"Josh\", \"creditCardNumber\":\"4586996854721123\"}],\"password\":\"secret\"}";
        String output = Mask.maskJson(input, "testIssue942");
        System.out.println(output);
        Assertions.assertEquals(output, "{\"name\":\"Steve\",\"list\":[{\"name\":\"Josh\",\"creditCardNumber\":\"****************\"}],\"password\":\"secret\"}");
    }

    @Test
    public void testNullInput()
    {
        String output;

        // Mask.maskString((String) null, "");
        output = Mask.maskString((String) null, "uri");
        System.out.println("ouput = " + output);
        Assertions.assertEquals(null, output);

        // Mask.maskRegex((String) null, "", "");
        output = Mask.maskRegex((String) null, "queryParameter", "accountNo");
        System.out.println("output = " + output);
        Assertions.assertEquals(null, output);

        // Mask.maskJson((String) null,"key");
        output = Mask.maskJson((String) null, "uri");
        System.out.println("output = " + output);
        Assertions.assertEquals(null, output);

        // Mask.maskJson((InputStream) null, "");
        output = Mask.maskJson((InputStream) null, "uri");
        System.out.println("output = " + output);
        Assertions.assertEquals(null, output);

        // Mask.maskJson((Object) null, "");
        output = Mask.maskJson((Object) null, "uri");
        System.out.println("output = " + output);
        Assertions.assertEquals(null, output);

        // Mask.maskJson((DocumentContext) null, "");
        output = Mask.maskJson((DocumentContext) null, "uri");
        System.out.println("output = " + output);
        Assertions.assertEquals(null, output);
    }
}
