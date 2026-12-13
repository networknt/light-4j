/*
 *  Copyright 2009-2016 Weibo, Inc.
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *        http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */
package com.networknt.utility;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.Serial;
import java.util.AbstractSet;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * ConcurrentHashSet implementation. Null elements are not permitted.
 *
 * <p>Serialized non-empty sets contain the presence-marker enum
 * {@code com.networknt.utility.ConcurrentHashSet$Present} and
 * {@code java.lang.Enum}. Deserialization allowlists must permit both
 * in addition to the existing serialized types. Earlier versions cannot
 * read these non-empty sets; upgrade readers before writers during a
 * rolling upgrade. Previously serialized empty sets remain readable.
 *
 * @param <E> element
 */
public class ConcurrentHashSet<E> extends AbstractSet<E> implements Set<E>, java.io.Serializable {

    private static final long serialVersionUID = -8672117787651310382L;

    // The enum class and constant names are part of the serialized form. Do not rename them.
    private enum Present { INSTANCE }

    private static final Object PRESENT = Present.INSTANCE;

    /** Internal map for storing set elements */
    private volatile ConcurrentMap<E, Object> map;

    /**
     * Constructs a new, empty ConcurrentHashSet.
     */
    public ConcurrentHashSet() {
        map = new ConcurrentHashMap<E, Object>();
    }

    /**
     * Constructs a new, empty ConcurrentHashSet with the specified initial capacity.
     * @param initialCapacity initial capacity
     */
    public ConcurrentHashSet(int initialCapacity) {
        map = new ConcurrentHashMap<E, Object>(initialCapacity);
    }

    @Serial
    private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
        Object restored;
        try {
            restored = in.readFields().get("map", null);
        } catch (ClassCastException e) {
            InvalidObjectException invalid = new InvalidObjectException("Invalid ConcurrentHashSet stream");
            invalid.initCause(e);
            throw invalid;
        }
        if (restored == null || restored.getClass() != ConcurrentHashMap.class) {
            throw new InvalidObjectException("Invalid backing map");
        }
        @SuppressWarnings("unchecked")
        ConcurrentHashMap<E, ?> source = (ConcurrentHashMap<E, ?>) restored;
        ConcurrentHashMap<E, Object> copy = new ConcurrentHashMap<>(source.size());
        for (E key : source.keySet()) {
            copy.put(key, PRESENT);
        }
        map = copy;
    }

    @Serial
    private void readObjectNoData() throws InvalidObjectException {
        throw new InvalidObjectException("Stream data required");
    }

    /**
     * Returns an iterator over the elements in this set. The elements are returned in no particular
     * order. The iterator is weakly consistent.
     *
     * @return an Iterator over the elements in this set
     */
    @Override
    public Iterator<E> iterator() {
        return map.keySet().iterator();
    }

    /**
     * Returns the number of elements in this set (its cardinality).
     *
     * @return the number of elements in this set (its cardinality)
     */
    @Override
    public int size() {
        return map.size();
    }

    /**
     * Returns <i>true</i> if this set contains no elements.
     *
     * @return <i>true</i> if this set contains no elements
     */
    @Override
    public boolean isEmpty() {
        return map.isEmpty();
    }

    /**
     * Returns <i>true</i> if this set contains the specified element. More formally, returns
     * <i>true</i> if and only if this set contains an element <i>e</i> such that
     * <i>o.equals(e)</i>.
     *
     * @param o element whose presence in this set is to be tested
     * @return <i>true</i> if this set contains the specified element
     * @throws NullPointerException if the specified element is null
     */
    @Override
    public boolean contains(Object o) {
        return map.containsKey(o);
    }

    /**
     * Adds the specified element to this set if it is not already present. More formally, adds the
     * specified element <i>e</i> to this set if this set contains no element <i>e2</i> such
     * that <i>e.equals(e2)</i>. If this set already
     * contains the element, the call leaves the set unchanged and returns <i>false</i>.
     *
     * @param e element to be added to this set
     * @return <i>true</i> if this set did not already contain the specified element
     * @throws NullPointerException if the specified element is null
     */
    @Override
    public boolean add(E e) {
        return map.put(e, PRESENT) == null;
    }

    /**
     * Removes the specified element from this set if it is present. More formally, removes an
     * element <i>e</i> such that <i>o.equals(e)</i>,
     * if this set contains such an element. Returns <i>true</i> if this set contained the element
     * (or equivalently, if this set changed as a result of the call). (This set will not contain
     * the element once the call returns.)
     *
     * @param o object to be removed from this set, if present
     * @return <i>true</i> if the set contained the specified element
     * @throws NullPointerException if the specified element is null
     */
    @Override
    public boolean remove(Object o) {
        return map.remove(o) != null;
    }

    /**
     * Removes all of the elements from this set. The set will be empty after this call returns.
     */
    @Override
    public void clear() {
        map.clear();
    }

}
