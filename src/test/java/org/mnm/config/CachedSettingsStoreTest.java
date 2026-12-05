package org.mnm.config;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class CachedSettingsStoreTest {

    @Test
    void shouldLoadAllSettingsOnlyOnce() {
        final CountingStore delegate = new CountingStore(Map.of("key-1", "value-1", "key-2", "value-2"));
        final CachedSettingsStore store = new CachedSettingsStore(delegate, delegate.loader());

        assertThat(store.get("key-1")).isEqualTo("value-1");
        assertThat(store.get("key-2")).isEqualTo("value-2");
        assertThat(store.get("missing")).isNull();
        assertThat(store.getBoolean("missing", true)).isTrue();

        assertThat(delegate.loads.get()).isEqualTo(1);
        assertThat(delegate.gets.get()).isZero();
    }

    @Test
    void shouldNotLoadBeforeFirstAccess() {
        final CountingStore delegate = new CountingStore(Map.of());

        new CachedSettingsStore(delegate, delegate.loader());

        assertThat(delegate.loads.get()).isZero();
    }

    @Test
    void shouldWriteThroughAndReadNewValueFromMemory() {
        final CountingStore delegate = new CountingStore(Map.of("key", "old"));
        final CachedSettingsStore store = new CachedSettingsStore(delegate, delegate.loader());

        store.put("key", "new");

        assertThat(delegate.values).containsEntry("key", "new");
        assertThat(store.get("key")).isEqualTo("new");
        assertThat(delegate.loads.get()).isEqualTo(1);
        assertThat(delegate.gets.get()).isZero();
    }

    @Test
    void shouldDeleteFromDelegateAndMemory() {
        final CountingStore delegate = new CountingStore(Map.of("key", "value"));
        final CachedSettingsStore store = new CachedSettingsStore(delegate, delegate.loader());

        store.delete("key");

        assertThat(delegate.values).doesNotContainKey("key");
        assertThat(store.get("key")).isNull();
    }

    @Test
    void shouldKeepOldValueWhenWriteFails() {
        final CountingStore delegate = new CountingStore(Map.of("key", "old"));
        delegate.failWrites = true;
        final CachedSettingsStore store = new CachedSettingsStore(delegate, delegate.loader());

        final Throwable thrown = catchThrowable(() -> store.put("key", "new"));

        assertThat(thrown).isInstanceOf(IllegalStateException.class);
        assertThat(store.get("key")).isEqualTo("old");
    }

    @Test
    void shouldKeepValueWhenDeleteFails() {
        final CountingStore delegate = new CountingStore(Map.of("key", "value"));
        delegate.failWrites = true;
        final CachedSettingsStore store = new CachedSettingsStore(delegate, delegate.loader());

        final Throwable thrown = catchThrowable(() -> store.delete("key"));

        assertThat(thrown).isInstanceOf(IllegalStateException.class);
        assertThat(store.get("key")).isEqualTo("value");
    }

    @Test
    void shouldReadValuesFromConfigDbAndPersistChanges(@TempDir Path tempDir) {
        final Path dbFile = tempDir.resolve("config.db");
        try (ConfigDb configDb = ConfigDb.open(dbFile)) {
            configDb.putSettings("existing", "value");
            configDb.putSettings("to-delete", "value");
        }

        final CachedSettingsStore store = new CachedSettingsStore(() -> dbFile);
        assertThat(store.get("existing")).isEqualTo("value");
        store.put("new", "new-value");
        store.delete("to-delete");

        try (ConfigDb configDb = ConfigDb.open(dbFile)) {
            assertThat(configDb.getAllSettings()).containsExactlyInAnyOrderEntriesOf(Map.of("existing", "value", "new", "new-value"));
        }
        final CachedSettingsStore nextStart = new CachedSettingsStore(() -> dbFile);
        assertThat(nextStart.get("new")).isEqualTo("new-value");
        assertThat(nextStart.get("to-delete")).isNull();
    }

    private static class CountingStore implements SettingsStore {

        private final Map<String, String> values;
        private final AtomicInteger loads = new AtomicInteger();
        private final AtomicInteger gets = new AtomicInteger();
        private boolean failWrites;

        private CountingStore(Map<String, String> values) {
            this.values = new HashMap<>(values);
        }

        private Supplier<Map<String, String>> loader() {
            return () -> {
                loads.incrementAndGet();
                return new HashMap<>(values);
            };
        }

        @Override
        public String get(String key) {
            gets.incrementAndGet();
            return values.get(key);
        }

        @Override
        public void put(String key, String value) {
            if (failWrites) {
                throw new IllegalStateException("write failed");
            }
            values.put(key, value);
        }

        @Override
        public void delete(String key) {
            if (failWrites) {
                throw new IllegalStateException("delete failed");
            }
            values.remove(key);
        }
    }
}
