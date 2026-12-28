package com.networknt.utility;

/** Shared path checks for request authentication and authorization. */
public final class PathPolicy {
    private PathPolicy() {}

    /** Match an exact path or a descendant, preserving the boundary supplied by a trailing slash. */
    public static boolean matchesPathPrefix(String path, String prefix) {
        return path != null && prefix != null && !prefix.isBlank() && path.startsWith(prefix)
                && (path.length() == prefix.length() || prefix.endsWith("/") || path.charAt(prefix.length()) == '/');
    }
}
