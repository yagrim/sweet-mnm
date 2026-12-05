package org.mnm.config;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Keeps all settings in memory, to read them without a Config DB open.
 * The first read loads all settings in one Config DB open.
 * Writes and deletes go to the delegate store first, then to the memory (write-through).
 * Note: changes that a different process makes are not visible until the next start.
 */
public class CachedSettingsStore implements SettingsStore {

    private final SettingsStore delegate;
    private final Supplier<Map<String, String>> loader;

    private Map<String, String> cache;

    public CachedSettingsStore(Supplier<Path> configDbLocator) {
        this(new ConfigDbSettingsStore(configDbLocator), () -> {
            try (ConfigDb configDb = ConfigDb.open(configDbLocator.get())) {
                return configDb.getAllSettings();
            }
        });
    }

    // Test-only constructor. Do not call it from production code.
    CachedSettingsStore(SettingsStore delegate, Supplier<Map<String, String>> loader) {
        this.delegate = delegate;
        this.loader = loader;
    }

    @Override
    public String get(String key) {
        return cache().get(key);
    }

    @Override
    public void put(String key, String value) {
        final Map<String, String> values = cache();
        delegate.put(key, value);
        values.put(key, value);
    }

    @Override
    public void delete(String key) {
        final Map<String, String> values = cache();
        delegate.delete(key);
        values.remove(key);
    }

    private synchronized Map<String, String> cache() {
        if (cache == null) {
            cache = new ConcurrentHashMap<>(loader.get());
        }
        return cache;
    }
}
