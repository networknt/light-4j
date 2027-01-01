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

import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Placeholder grammar shared by live injection and offline tools. No global configuration access. */
public final class ConfigSubstitution {
    private ConfigSubstitution() {}

    /** A missing key permits the template default. A present null explicitly overrides it. */
    public enum Missing { VALUE }

    // Consume the empty object default so overrides do not retain a trailing brace.
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{(.*?(?::\\{\\})?)\\}");

    public static String environmentName(String key) {
        return key.replaceAll("[^A-Za-z0-9]", "_").toUpperCase(Locale.ROOT);
    }

    public static boolean preferEnvironment(String order, Object env, Object file) {
        return ("2".equals(order) && env != null) || ("1".equals(order) && file == null);
    }

    /** Expand a scalar. The lookup returns a value, explicit null, or Missing.VALUE. */
    public static Object expand(String string, Function<String, Object> lookup, BooleanSupplier allowEmpty) {
        Matcher matcher = PLACEHOLDER.matcher(string);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            Object value = resolve(matcher.group(1), lookup, allowEmpty);
            // A typed replacement is the entire field, even inside a longer string.
            if (!(value instanceof String text)) return value;
            matcher.appendReplacement(result, text.contains("\\$") ? text : Matcher.quoteReplacement(text));
        }
        return matcher.appendTail(result).toString();
    }

    private static Object resolve(String content, Function<String, Object> lookup, BooleanSupplier allowEmpty) {
        String[] parts = content.trim().split(":", 2);
        String key = parts[0].trim();
        if (key.isEmpty()) return null;
        Object value = lookup.apply(key);
        if (value != Missing.VALUE) return value;

        String fallback = parts.length == 2 ? parts[1].trim() : "";
        if (fallback.startsWith("?")) {
            if (fallback.length() > 1) throw new ConfigException(fallback.substring(1));
            fallback = "";
        }
        if ("$".equals(fallback)) return "\\$\\{" + key + "\\}";
        if (fallback.startsWith("$")) return "\\" + fallback;
        if (fallback.isEmpty() && !allowEmpty.getAsBoolean()) {
            throw new ConfigException("\"${" + content + "}\" appears in config file cannot be expanded");
        }
        return typeCast(fallback);
    }

    static Object typeCast(String text) {
        if (text == null || text.isEmpty()) return null;
        return switch (text) {
            case "y", "Y", "yes", "Yes", "YES", "true", "True", "TRUE", "on", "On", "ON" -> true;
            case "n", "N", "no", "No", "NO", "false", "False", "FALSE", "off", "Off", "OFF" -> false;
            default -> numberOrString(text);
        };
    }

    private static Object numberOrString(String text) {
        try {
            return Integer.valueOf(text);
        } catch (NumberFormatException _) {
            try {
                return Double.valueOf(text);
            } catch (NumberFormatException _) {
                return text;
            }
        }
    }
}
