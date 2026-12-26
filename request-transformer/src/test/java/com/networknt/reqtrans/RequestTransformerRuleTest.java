package com.networknt.reqtrans;

import com.networknt.rule.RuleConstants;
import com.networknt.rule.RuleExecutor;
import com.networknt.service.SingletonServiceFactory;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.Headers;
import io.undertow.util.Methods;
import org.junit.jupiter.api.util.DefaultLocale;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.*;

class RequestTransformerRuleTest {
    @ParameterizedTest
    @ValueSource(strings = {"OPTIONS", "options", "OpTiOnS"})
    @DefaultLocale("tr-TR")
    void executesConfiguredMethodRegardlessOfCase(String method) throws Exception {
        String key = "/pets@" + method;
        RuleExecutor original = SingletonServiceFactory.getBean(RuleExecutor.class);
        RuleExecutor executor = mock(RuleExecutor.class);
        when(executor.getEndpointRules()).thenReturn(Map.of(key, Map.of("req-tra", List.of("validate"))));
        when(executor.executeRules(eq(key), eq("req-tra"), anyMap())).thenReturn(Map.of(RuleConstants.RESULT, true));
        HttpServerExchange exchange = new HttpServerExchange(null);
        exchange.setRequestMethod(Methods.OPTIONS);
        exchange.setRequestURI("/pets");
        exchange.setRequestPath("/pets");
        exchange.getRequestHeaders().put(Headers.HOST, "localhost");
        try {
            SingletonServiceFactory.setBean(RuleExecutor.class.getName(), executor);
            new RequestTransformerInterceptor().handleRequest(exchange);
            verify(executor).executeRules(eq(key), eq("req-tra"), anyMap());
        } finally {
            SingletonServiceFactory.setBean(RuleExecutor.class.getName(), original);
        }
    }
}
