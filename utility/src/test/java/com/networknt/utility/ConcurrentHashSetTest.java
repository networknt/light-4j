package com.networknt.utility;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.reflect.Field;
import java.util.Set;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ConcurrentSkipListMap;

import static org.junit.jupiter.api.Assertions.*;

class ConcurrentHashSetTest {
    @Test
    void nonEmptySetSurvivesSerialization() throws Exception {
        ConcurrentHashSet<String> original = new ConcurrentHashSet<>();
        original.add("alpha");
        original.add("beta");

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(original);
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            @SuppressWarnings("unchecked")
            Set<String> restored = assertInstanceOf(ConcurrentHashSet.class, in.readObject());
            assertEquals(original, restored);
            assertTrue(restored.remove("alpha"));
            assertFalse(restored.contains("alpha"));
            assertFalse(restored.remove("alpha"));
            assertTrue(restored.add("alpha"));
            assertFalse(restored.add("alpha"));
        }
    }

    @Test
    void readsLegacyEmptySet() throws Exception {
        // Generated from unmodified ab14cbdd4 with Temurin 25.0.5.1.
        try (InputStream bytes = getClass().getResourceAsStream("concurrent-hash-set-empty-ab14cbd.ser")) {
            assertNotNull(bytes);
            try (ObjectInputStream in = new ObjectInputStream(bytes)) {
                @SuppressWarnings("unchecked")
                Set<String> restored = assertInstanceOf(ConcurrentHashSet.class, in.readObject());
                assertTrue(restored.isEmpty());
                assertTrue(restored.add("alpha"));
                assertTrue(restored.remove("alpha"));
                assertTrue(restored.isEmpty());
            }
        }
    }

    @Test
    void rejectsMissingBackingMap() throws Exception {
        assertInvalidBackingMap(null);
    }

    @Test
    void rejectsUnexpectedBackingMapImplementation() throws Exception {
        assertInvalidBackingMap(new ConcurrentSkipListMap<>());
    }

    private void assertInvalidBackingMap(ConcurrentMap<String, Object> map) throws Exception {
        ConcurrentHashSet<String> set = new ConcurrentHashSet<>();
        Field field = ConcurrentHashSet.class.getDeclaredField("map");
        field.setAccessible(true);
        field.set(set, map);

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(set);
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            assertThrows(InvalidObjectException.class, in::readObject);
        }
    }
}
