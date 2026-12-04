package io.openidea.sql.bridge;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

final class WeakIdentityMap<V> {
    private final ReferenceQueue<Object> queue = new ReferenceQueue<>();
    private final Map<Key, V> entries = new HashMap<>();
    private final Consumer<V> collected;

    WeakIdentityMap() { this(value -> { }); }
    WeakIdentityMap(Consumer<V> collected) { this.collected = collected; }

    V get(Object key) {
        clean();
        return entries.get(new Key(key, null));
    }

    void put(Object key, V value) {
        clean();
        entries.put(new Key(key, queue), value);
    }

    V remove(Object key) {
        clean();
        return entries.remove(new Key(key, null));
    }

    void clear() {
        entries.clear();
        while (queue.poll() != null) { }
    }

    int size() { clean(); return entries.size(); }

    Iterable<V> values() {
        clean();
        return entries.values();
    }

    private void clean() {
        Key key;
        while ((key = (Key) queue.poll()) != null) {
            V value = entries.remove(key);
            if (value != null) collected.accept(value);
        }
    }

    private static final class Key extends WeakReference<Object> {
        private final int hash;

        Key(Object referent, ReferenceQueue<Object> queue) {
            super(referent, queue);
            hash = System.identityHashCode(referent);
        }

        @Override public int hashCode() { return hash; }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Key)) return false;
            Object value = get();
            return value != null && value == ((Key) other).get();
        }
    }
}
