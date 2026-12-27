package com.networknt.router.middleware;

import com.networknt.httpstring.AttachmentConstants;
import com.networknt.httpstring.HttpStringConstants;
import com.networknt.utility.Constants;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.Methods;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.util.DefaultLocale;

import static org.junit.jupiter.api.Assertions.assertEquals;

@DefaultLocale("tr-TR")
class EndpointMethodLocaleTest {
    @Test
    void serviceDictionaryMatchesOptions() throws Exception {
        var exchange = options("/v1/address");
        new ServiceDictHandler().serviceDict(exchange);
        assertEquals("party.address-1.0.0", exchange.getRequestHeaders().getFirst(HttpStringConstants.SERVICE_ID));
        assertEquals("options /v1/address", endpoint(exchange));
    }

    @Test
    void pathPrefixIncludesOptionsInAuditEndpoint() throws Exception {
        var exchange = options("/v1/address");
        new PathPrefixServiceHandler().pathPrefixService(exchange);
        assertEquals("/v1/address@options", endpoint(exchange));
    }

    @Test
    void unknownEndpointsKeepAsciiMethod() throws Exception {
        var exchange = options("/unmapped");
        new ServiceDictHandler().serviceDict(exchange);
        assertEquals(Constants.UNKNOWN + "@options", endpoint(exchange));
        var prefixExchange = options("/unmapped");
        new PathPrefixServiceHandler().pathPrefixService(prefixExchange);
        assertEquals(Constants.UNKNOWN + "@options", endpoint(prefixExchange));
    }

    private static HttpServerExchange options(String path) {
        return new HttpServerExchange(null).setRequestMethod(Methods.OPTIONS).setRequestURI(path);
    }

    private static Object endpoint(HttpServerExchange exchange) {
        return exchange.getAttachment(AttachmentConstants.AUDIT_INFO).get(Constants.ENDPOINT_STRING);
    }
}
