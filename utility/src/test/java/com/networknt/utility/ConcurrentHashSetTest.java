package com.networknt.utility;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InvalidObjectException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ConcurrentSkipListMap;

import static org.junit.jupiter.api.Assertions.*;

class ConcurrentHashSetTest {
    private static final ObjectInputFilter FIXTURE_FILTER = ObjectInputFilter.Config.createFilter(
            "maxdepth=16;maxrefs=256;maxbytes=8192;maxarray=64;"
                    + "com.networknt.utility.ConcurrentHashSet;"
                    + "com.networknt.utility.ConcurrentHashSet$Present;"
                    + "com.networknt.utility.ConcurrentHashSetLegacySubclass;"
                    + "java.util.concurrent.ConcurrentHashMap;"
                    + "java.util.concurrent.ConcurrentHashMap$Segment;"
                    + "java.util.concurrent.locks.ReentrantLock;"
                    + "java.util.concurrent.locks.ReentrantLock$NonfairSync;"
                    + "java.util.concurrent.locks.ReentrantLock$Sync;"
                    + "java.util.concurrent.locks.AbstractQueuedSynchronizer;"
                    + "java.util.concurrent.locks.AbstractOwnableSynchronizer;"
                    + "java.lang.Enum;!*");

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
        @SuppressWarnings("unchecked")
        Set<String> restored = assertInstanceOf(ConcurrentHashSet.class,
                readFixture("concurrent-hash-set-empty-ab14cbd.ser"));
        assertTrue(restored.isEmpty());
        assertTrue(restored.add("alpha"));
        assertTrue(restored.remove("alpha"));
        assertTrue(restored.isEmpty());
    }

    @Test
    void readsPreviouslySerializedNonEmptySet() throws Exception {
        @SuppressWarnings("unchecked")
        Set<String> restored = assertInstanceOf(ConcurrentHashSet.class,
                readFixture("concurrent-hash-set-nonempty-v1.ser"));
        assertEquals(Set.of("alpha", "beta"), restored);
        assertTrue(restored.remove("alpha"));
        assertTrue(restored.add("gamma"));
        assertEquals(Set.of("beta", "gamma"), restored);
    }

    @Test
    void rejectsMissingSuperclassData() {
        assertThrows(InvalidObjectException.class,
                () -> readFixture("concurrent-hash-set-legacy-subclass.ser"));
    }

    @Test
    void restoresIndependentSetsFromSharedBackingMap() throws Exception {
        ConcurrentMap<String, Object> shared = new ConcurrentHashMap<>();
        shared.put("alpha", "marker");
        ConcurrentHashSet<String> first = new ConcurrentHashSet<>();
        byte[] bytes = writeWithBackingMap(shared, first, new ConcurrentHashSet<String>(), shared, first);
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            @SuppressWarnings("unchecked")
            Set<String> left = assertInstanceOf(ConcurrentHashSet.class, in.readObject());
            @SuppressWarnings("unchecked")
            Set<String> right = assertInstanceOf(ConcurrentHashSet.class, in.readObject());
            ConcurrentMap<?, ?> external = assertInstanceOf(ConcurrentMap.class, in.readObject());
            assertSame(left, in.readObject());
            assertEquals(Set.of("alpha"), left);
            assertEquals(left, right);

            assertTrue(left.remove("alpha"));
            assertTrue(right.contains("alpha"));
            assertTrue(right.add("beta"));
            assertTrue(left.isEmpty());
            assertEquals(Set.of("alpha"), external.keySet());
            external.clear();
            assertEquals(Set.of("alpha", "beta"), right);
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

    @Test
    void rejectsIncompatibleBackingMapType() throws Exception {
        assertInvalidBackingMap(new HashMap<>());
    }

    @Test
    void rejectsNullElements() {
        ConcurrentHashSet<String> set = new ConcurrentHashSet<>();
        assertThrows(NullPointerException.class, () -> set.add(null));
        assertThrows(NullPointerException.class, () -> set.contains(null));
        assertThrows(NullPointerException.class, () -> set.remove(null));
        assertTrue(set.isEmpty());
    }

    private Object readFixture(String name) throws IOException, ClassNotFoundException {
        try (InputStream bytes = getClass().getResourceAsStream(name)) {
            assertNotNull(bytes);
            try (ObjectInputStream in = new ObjectInputStream(bytes)) {
                in.setObjectInputFilter(FIXTURE_FILTER);
                return in.readObject();
            }
        }
    }

    private void assertInvalidBackingMap(Object replacement) throws Exception {
        byte[] bytes = writeWithBackingMap(replacement, new ConcurrentHashSet<String>());
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            assertThrows(InvalidObjectException.class, in::readObject);
        }
    }

    private byte[] writeWithBackingMap(Object replacement, Object... objects) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes) {
            {
                enableReplaceObject(true);
            }

            @Override
            protected Object replaceObject(Object obj) {
                return obj instanceof ConcurrentMap<?, ?> ? replacement : obj;
            }
        }) {
            for (Object object : objects) {
                out.writeObject(object);
            }
        }
        return bytes.toByteArray();
    }
}

class ConcurrentHashSetLegacySubclass extends ConcurrentHashSet<String> {
    private static final long serialVersionUID = 1L;
}
