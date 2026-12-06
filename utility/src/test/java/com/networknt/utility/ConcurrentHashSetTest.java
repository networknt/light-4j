package com.networknt.utility;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.Set;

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
            Set<String> restored = (Set<String>) in.readObject();
            assertEquals(original, restored);
            assertTrue(restored.remove("alpha"));
            assertFalse(restored.contains("alpha"));
            assertTrue(restored.add("alpha"));
            assertFalse(restored.add("alpha"));
        }
    }
}
