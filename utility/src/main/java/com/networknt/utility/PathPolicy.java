package com.networknt.utility;

import java.util.regex.Pattern;

/** Shared path checks for request authentication and authorization. */
public final class PathPolicy {
    private static final Pattern ALTERNATE_SEPARATOR = Pattern.compile("\\\\|%2[fF]|%5[cC]");
    private static final Pattern PATH_PARAMETERS = Pattern.compile("(?:;|%3[bB])[^/]*");
    private static final Pattern REPEATED_SLASHES = Pattern.compile("/{2,}");

    private PathPolicy() {}

    /**
     * Normalize separators and strip segment parameters for policy comparison only.
     * Apply to both configured prefixes and request paths without rewriting the request.
     * @param path configured prefix or request path
     * @return the normalized path, or null for a null input
     */
    public static String normalizePath(String path) {
        if (path == null || (path.indexOf('%') < 0 && path.indexOf('\\') < 0
                && path.indexOf(';') < 0 && !path.contains("//"))) {
            return path;
        }
        // Resolve separators first so removing a parameter cannot consume the next segment.
        String separated = ALTERNATE_SEPARATOR.matcher(path).replaceAll("/");
        String withoutParameters = PATH_PARAMETERS.matcher(separated).replaceAll("");
        return REPEATED_SLASHES.matcher(withoutParameters).replaceAll("/");
    }

    /** Match an exact path or a descendant, preserving the boundary supplied by a trailing slash. */
    public static boolean matchesPathPrefix(String path, String prefix) {
        return path != null && prefix != null && !prefix.isBlank() && path.startsWith(prefix)
                && (path.length() == prefix.length() || prefix.endsWith("/") || path.charAt(prefix.length()) == '/');
    }
}
