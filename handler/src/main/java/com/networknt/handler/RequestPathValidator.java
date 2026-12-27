package com.networknt.handler;

import io.undertow.server.HttpServerExchange;

import java.util.regex.Pattern;

/** Shared request path checks for handlers that make routing or authorization decisions. */
public final class RequestPathValidator {
    public static final String AMBIGUOUS_REQUEST_PATH = "ERR10099";
    // Separators that a backend may honor, including encoded slashes that Undertow leaves in the request path.
    private static final Pattern PATH_SEPARATOR = Pattern.compile("[/\\\\]|%2f|%5c", Pattern.CASE_INSENSITIVE);
    private static final Pattern PATH_PARAMETER = Pattern.compile(";|%3b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ENCODED_DOT = Pattern.compile("%2e", Pattern.CASE_INSENSITIVE);

    private RequestPathValidator() {
    }

    /**
     * Checks both the decoded request path and the original URI for dot segments.
     * A proxy may forward the original URI after a handler has checked the decoded path.
     *
     * @param exchange the current request
     * @return true if either representation contains a dot segment
     */
    public static boolean hasDotSegment(HttpServerExchange exchange) {
        return hasDotSegment(exchange.getRequestPath()) || hasDotSegment(exchange.getRequestURI());
    }

    /** Detect "." and ".." segments, including encoded forms and segments with path parameters such as "..;a=b". */
    private static boolean hasDotSegment(String path) {
        if (path == null || (path.indexOf('.') < 0 && path.indexOf('%') < 0)) return false;
        for (String segment : PATH_SEPARATOR.split(path)) {
            String name = ENCODED_DOT.matcher(PATH_PARAMETER.split(segment, 2)[0]).replaceAll(".");
            if (name.equals(".") || name.equals("..")) return true;
        }
        return false;
    }
}
