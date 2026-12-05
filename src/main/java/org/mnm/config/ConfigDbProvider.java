package org.mnm.config;

import java.nio.file.Path;
import java.util.function.Supplier;

/**
 * Owns one Config DB connection that all callers in the process share.
 * get() gives the connection to a caller, and opens it if necessary. The caller closes the ConfigDb to release it.
 * closeWhenIdle() closes the connection when no caller uses it. close() closes it immediately.
 * After a close, the next get() opens a new connection.
 */
public class ConfigDbProvider implements AutoCloseable {

    private final Supplier<Path> configDbLocator;

    private ConfigDb configDb;
    private int users;
    private boolean closeRequested;

    public ConfigDbProvider(Supplier<Path> configDbLocator) {
        this.configDbLocator = configDbLocator;
    }

    public synchronized ConfigDb get() {
        if (configDb == null) {
            configDb = ConfigDb.openShared(configDbLocator.get(), this::release);
        }
        users++;
        return configDb;
    }

    public synchronized void closeWhenIdle() {
        if (users == 0) {
            closeConnection();
        } else {
            closeRequested = true;
        }
    }

    @Override
    public synchronized void close() {
        closeConnection();
    }

    synchronized int users() {
        return users;
    }

    private synchronized void release(ConfigDb released) {
        // A caller of a connection that is already closed must not change the count of the current connection
        if (released != configDb || users == 0) {
            return;
        }
        users--;
        if (users == 0 && closeRequested) {
            closeConnection();
        }
    }

    private void closeConnection() {
        if (configDb != null) {
            configDb.closeShared();
            configDb = null;
        }
        users = 0;
        closeRequested = false;
    }
}
