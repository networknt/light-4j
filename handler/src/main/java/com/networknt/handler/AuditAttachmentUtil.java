package com.networknt.handler;

import com.networknt.httpstring.AttachmentConstants;
import com.networknt.utility.Constants;
import io.undertow.server.HttpServerExchange;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Utility class for managing audit info attachments in the HttpServerExchange.
 */
public class AuditAttachmentUtil {
    private AuditAttachmentUtil() {
        /* This utility class should not be instantiated */
    }

    private static final Logger logger = LoggerFactory.getLogger(AuditAttachmentUtil.class);

    /** Returns the lowercase HTTP method used in endpoint names and service lookups. */
    public static String endpointMethod(HttpServerExchange exchange) {
        return exchange.getRequestMethod().toString().toLowerCase(Locale.ROOT);
    }

    /** Records the fallback endpoint when no service mapping matches the request. */
    public static void recordUnknownEndpoint(HttpServerExchange exchange, String httpMethod) {
        String endpoint = Constants.UNKNOWN + "@" + httpMethod;
        logger.trace("No matching service entry, setting endpoint to '{}'", endpoint);
        populateAuditAttachmentField(exchange, Constants.ENDPOINT_STRING, endpoint);
    }

    /**
     * Populates a field in the audit attachment within the HttpServerExchange.
     * @param exchange The current HttpServerExchange.
     * @param fieldName The name of the field to be populated.
     * @param fieldValue The value of the field to be populated.
     */
    public static void populateAuditAttachmentField(final HttpServerExchange exchange, String fieldName, String fieldValue) {
        Map<String, Object> auditInfo = exchange.getAttachment(AttachmentConstants.AUDIT_INFO);

        if(auditInfo == null) {
            logger.trace("AuditInfo is null, creating a new one and inserting the key-value pair '{}:{}'", fieldName, fieldValue);
            auditInfo = new HashMap<>();
            auditInfo.put(fieldName, fieldValue);

        } else {
            logger.trace("AuditInfo is not null, inserting the key-value pair '{}:{}'", fieldName, fieldValue);

            if (auditInfo.containsKey(fieldName))
                logger.debug("AuditInfo already contains the field '{}'! Replacing the value '{}' with '{}'.", fieldName, auditInfo.get(fieldName), fieldValue);

            auditInfo.put(fieldName, fieldValue);
        }
        exchange.putAttachment(AttachmentConstants.AUDIT_INFO, auditInfo);
    }

}
