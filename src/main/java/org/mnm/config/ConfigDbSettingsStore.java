package org.mnm.config;

import java.nio.file.Path;
import java.util.function.Supplier;

public class ConfigDbSettingsStore implements SettingsStore {

    private final Supplier<ConfigDb> configDbSupplier;

    // Opens and closes the Config DB for each operation
    public ConfigDbSettingsStore(Supplier<Path> configDbLocator) {
        this.configDbSupplier = () -> ConfigDb.open(configDbLocator.get());
    }

    // Uses the shared connection of the provider
    public ConfigDbSettingsStore(ConfigDbProvider configDbProvider) {
        this.configDbSupplier = configDbProvider::get;
    }

    @Override
    public String get(String key) {
        try (ConfigDb configDb = configDbSupplier.get()) {
            return configDb.getSettings(key);
        }
    }

    @Override
    public void put(String key, String value) {
        try (ConfigDb configDb = configDbSupplier.get()) {
            configDb.putSettings(key, value);
        }
    }

    @Override
    public void delete(String key) {
        try (ConfigDb configDb = configDbSupplier.get()) {
            configDb.deleteSettings(key);
        }
    }
}
