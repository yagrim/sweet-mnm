package org.mnm.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Owns one Config DB connection that all callers in the process share.
 * get() gives the connection to a caller, and opens it if necessary. The caller closes the ConfigDb to release it.
 * When no caller uses the connection for the idle timeout, the provider closes it.
 * closeWhenIdle() closes the connection when no caller uses it. close() closes it immediately.
 * After a close, the next get() opens a new connection.
 */
public class ConfigDbProvider implements AutoCloseable {

    static final Duration DEFAULT_IDLE_TIMEOUT = Duration.ofSeconds(10);

    private final Supplier<Path> configDbLocator;
    private final Duration idleTimeout;
    private final ScheduledExecutorService executor;

    private ConfigDb configDb;
    private int users;
    private boolean closeRequested;
    private ScheduledFuture<?> idleCloseFuture;

    public ConfigDbProvider(Supplier<Path> configDbLocator) {
        this(configDbLocator, DEFAULT_IDLE_TIMEOUT, newIdleCloseExecutor());
    }

    // Test-only constructor. Do not call it from production code.
    ConfigDbProvider(Supplier<Path> configDbLocator, Duration idleTimeout, ScheduledExecutorService executor) {
        this.configDbLocator = configDbLocator;
        this.idleTimeout = idleTimeout;
        this.executor = executor;
    }

    public synchronized ConfigDb get() {
        cancelIdleClose();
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
        if (users > 0) {
            return;
        }
        if (closeRequested) {
            closeConnection();
        } else {
            scheduleIdleClose();
        }
    }

    private void scheduleIdleClose() {
        idleCloseFuture = executor.schedule(this::closeAfterIdleTimeout, idleTimeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    private synchronized void closeAfterIdleTimeout() {
        // The task can run after a cancel, when get() cancels it while it waits for the lock
        if (users == 0) {
            closeConnection();
        }
    }

    private void cancelIdleClose() {
        if (idleCloseFuture != null) {
            idleCloseFuture.cancel(false);
        }
        idleCloseFuture = null;
    }

    private void closeConnection() {
        cancelIdleClose();
        if (configDb != null) {
            configDb.closeShared();
            configDb = null;
        }
        users = 0;
        closeRequested = false;
    }

    private static ScheduledExecutorService newIdleCloseExecutor() {
        final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, task -> {
            final Thread thread = new Thread(task, "config-db-idle-close");
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        // The thread stops when no close is scheduled
        executor.setKeepAliveTime(1, TimeUnit.SECONDS);
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }
}
