package org.mnm.config;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class ConfigDbSettingsStoreTest {

    @Test
    void shouldStoreValuesWithOwnConnections(@TempDir Path tempDir) {
        final Path dbFile = tempDir.resolve("config.db");
        final SettingsStore store = new ConfigDbSettingsStore(() -> dbFile);

        store.put("key", "value");
        store.put("to-delete", "value");
        store.delete("to-delete");

        assertThat(store.get("key")).isEqualTo("value");
        assertThat(store.get("to-delete")).isNull();
    }

    @Test
    void shouldStoreValuesWithSharedConnection(@TempDir Path tempDir) {
        final Path dbFile = tempDir.resolve("config.db");
        try (ConfigDbProvider provider = new ConfigDbProvider(() -> dbFile)) {
            final ConfigDb shared = provider.get();
            final SettingsStore store = new ConfigDbSettingsStore(provider);

            store.put("key", "value");
            store.put("to-delete", "value");
            store.delete("to-delete");

            assertThat(store.get("key")).isEqualTo("value");
            assertThat(store.get("to-delete")).isNull();
            // The store does not close the shared connection
            assertThat(provider.get()).isSameAs(shared);
            assertThat(shared.getSettings("key")).isEqualTo("value");
        }

        try (ConfigDb configDb = ConfigDb.open(dbFile)) {
            assertThat(configDb.getSettings("key")).isEqualTo("value");
        }
    }
}
