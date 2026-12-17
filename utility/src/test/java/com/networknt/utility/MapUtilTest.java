package com.networknt.utility;


import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static com.networknt.utility.MapUtil.getValueIgnoreCase;

@Isolated
public class MapUtilTest {
    @Test
    public void testGetValueIgnoreCase() {
        Map<String, String> hashMap = new HashMap<>();
        hashMap.put("Key1", "Value1");
        hashMap.put("Key2", "Value2");

        // Get value from HashMap with case-insensitive key lookup
        String key = "key1";
        Optional<String> value = getValueIgnoreCase(hashMap, key);
        Assertions.assertTrue(value.isPresent());
    }

    @Test
    void testGetValueIgnoreCaseWithTurkishLocale() {
        withTurkishLocale(() -> {
            Map<String, String> map = new HashMap<>();
            map.put("TITLE", "value");
            Assertions.assertEquals(Optional.of("value"), MapUtil.getValueIgnoreCase(map, "title"));
            Assertions.assertEquals(Optional.empty(), MapUtil.getValueIgnoreCase(map, "missing"));
            Assertions.assertEquals(Map.of("TITLE", "value"), map);
        });
    }

    @Test
    void testDelValueIgnoreCaseWithTurkishLocale() {
        withTurkishLocale(() -> {
            Map<String, String> map = new HashMap<>();
            map.put("TITLE", "value");
            map.put("other", "keep");
            Assertions.assertEquals(Optional.of("value"), MapUtil.delValueIgnoreCase(map, "title"));
            Assertions.assertEquals(Map.of("other", "keep"), map);
            Assertions.assertEquals(Optional.empty(), MapUtil.delValueIgnoreCase(map, "missing"));
        });
    }

    private static void withTurkishLocale(Runnable test) {
        Locale original = Locale.getDefault();
        Locale display = Locale.getDefault(Locale.Category.DISPLAY);
        Locale format = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            test.run();
        } finally {
            Locale.setDefault(original);
            Locale.setDefault(Locale.Category.DISPLAY, display);
            Locale.setDefault(Locale.Category.FORMAT, format);
        }
    }

}
