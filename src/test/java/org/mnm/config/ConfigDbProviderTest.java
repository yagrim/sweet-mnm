package org.mnm.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class ConfigDbProviderTest {

    @Test
    void shouldReturnSameInstance(@TempDir Path tempDir) {
        try (ConfigDbProvider provider = new ConfigDbProvider(() -> tempDir.resolve("config.db"))) {
            assertThat(provider.get()).isSameAs(provider.get());
        }
    }

    @Test
    void shouldNotOpenBeforeFirstGet(@TempDir Path tempDir) {
        final Path dbFile = tempDir.resolve("config.db");

        try (ConfigDbProvider _ = new ConfigDbProvider(() -> dbFile)) {
            assertThat(dbFile).doesNotExist();
        }
    }

    @Test
    void shouldKeepConnectionOpenWhenCallerClosesSharedInstance(@TempDir Path tempDir) {
        try (ConfigDbProvider provider = new ConfigDbProvider(() -> tempDir.resolve("config.db"))) {
            try (ConfigDb configDb = provider.get()) {
                configDb.putSettings("key", "value");
            }

            assertThat(provider.get().getSettings("key")).isEqualTo("value");
        }
    }

    @Test
    void shouldCloseConnectionAndOpenNewOneOnNextGet(@TempDir Path tempDir) {
        final ConfigDbProvider provider = new ConfigDbProvider(() -> tempDir.resolve("config.db"));
        final ConfigDb first = provider.get();
        first.putSettings("key", "value");

        provider.close();

        assertThat(catchThrowable(() -> first.getSettings("key"))).isInstanceOf(RuntimeException.class);
        final ConfigDb second = provider.get();
        assertThat(second).isNotSameAs(first);
        assertThat(second.getSettings("key")).isEqualTo("value");
        provider.close();
    }

    @Test
    void shouldAllowCloseWithoutGetAndMoreThanOnce(@TempDir Path tempDir) {
        final ConfigDbProvider provider = new ConfigDbProvider(() -> tempDir.resolve("config.db"));

        provider.close();
        provider.get();
        provider.close();
        provider.close();

        assertThat(tempDir.resolve("config.db")).exists();
    }

    @Test
    void shouldCountUsersUntilTheyCloseTheInstance(@TempDir Path tempDir) {
        try (ConfigDbProvider provider = new ConfigDbProvider(() -> tempDir.resolve("config.db"))) {
            try (ConfigDb _ = provider.get(); ConfigDb _ = provider.get()) {
                assertThat(provider.users()).isEqualTo(2);
            }

            assertThat(provider.users()).isZero();
        }
    }

    @Test
    void shouldCloseImmediatelyWhenIdle(@TempDir Path tempDir) {
        try (ConfigDbProvider provider = new ConfigDbProvider(() -> tempDir.resolve("config.db"))) {
            final ConfigDb configDb = provider.get();
            configDb.close();

            provider.closeWhenIdle();

            assertThat(catchThrowable(configDb::getClients)).isInstanceOf(RuntimeException.class);
            assertThat(provider.get()).isNotSameAs(configDb);
        }
    }

    @Test
    void shouldCloseWhenLastUserReleasesTheInstance(@TempDir Path tempDir) {
        try (ConfigDbProvider provider = new ConfigDbProvider(() -> tempDir.resolve("config.db"))) {
            final ConfigDb configDb = provider.get();

            provider.closeWhenIdle();

            // The user can continue to work with the connection
            configDb.putSettings("key", "value");
            assertThat(configDb.getSettings("key")).isEqualTo("value");

            configDb.close();

            assertThat(catchThrowable(configDb::getClients)).isInstanceOf(RuntimeException.class);
        }
    }

    @Test
    void shouldKeepCloseRequestWhenNewUserArrives(@TempDir Path tempDir) {
        try (ConfigDbProvider provider = new ConfigDbProvider(() -> tempDir.resolve("config.db"))) {
            final ConfigDb first = provider.get();
            provider.closeWhenIdle();
            final ConfigDb second = provider.get();

            first.close();
            assertThat(second.getClients()).isEmpty();
            second.close();

            assertThat(catchThrowable(second::getClients)).isInstanceOf(RuntimeException.class);
        }
    }

    @Test
    void shouldIgnoreReleaseOfConnectionThatIsAlreadyClosed(@TempDir Path tempDir) {
        try (ConfigDbProvider provider = new ConfigDbProvider(() -> tempDir.resolve("config.db"))) {
            final ConfigDb old = provider.get();
            provider.close();
            final ConfigDb current = provider.get();

            old.close();

            assertThat(provider.users()).isEqualTo(1);
            assertThat(current.getClients()).isEmpty();
        }
    }

    @Test
    void shouldOpenOnlyOneConnectionForConcurrentCalls(@TempDir Path tempDir) throws Exception {
        final int threads = 10;
        final Set<ConfigDb> instances = ConcurrentHashMap.newKeySet();
        final CountDownLatch start = new CountDownLatch(1);
        try (ConfigDbProvider provider = new ConfigDbProvider(() -> tempDir.resolve("config.db"));
             ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            final List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return instances.add(provider.get());
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        }

        assertThat(instances).hasSize(1);
    }

    @Test
    void shouldScheduleIdleCloseOnlyWhenLastUserReleasesTheInstance(@TempDir Path tempDir) {
        final ScheduledThreadPoolExecutor executor = newExecutor();
        try (ConfigDbProvider provider = new ConfigDbProvider(() -> tempDir.resolve("config.db"), Duration.ofHours(1), executor)) {
            final ConfigDb first = provider.get();
            final ConfigDb second = provider.get();
            first.close();

            assertThat(executor.getQueue()).isEmpty();

            second.close();

            assertThat(executor.getQueue()).hasSize(1);
            assertThat(first.getClients()).isEmpty();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void shouldCloseConnectionWhenIdleTimeoutExpires(@TempDir Path tempDir) throws Exception {
        final ScheduledThreadPoolExecutor executor = newExecutor();
        try (ConfigDbProvider provider = new ConfigDbProvider(() -> tempDir.resolve("config.db"), Duration.ZERO, executor)) {
            final ConfigDb configDb = provider.get();
            configDb.close();

            // The executor has one thread, so this task runs after the idle close
            executor.submit(() -> { }).get();

            assertThat(catchThrowable(configDb::getClients)).isInstanceOf(RuntimeException.class);
            assertThat(provider.get()).isNotSameAs(configDb);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void shouldCancelIdleCloseWhenNewUserArrives(@TempDir Path tempDir) {
        final ScheduledThreadPoolExecutor executor = newExecutor();
        try (ConfigDbProvider provider = new ConfigDbProvider(() -> tempDir.resolve("config.db"), Duration.ofHours(1), executor)) {
            final ConfigDb configDb = provider.get();
            configDb.close();

            final ConfigDb again = provider.get();

            assertThat(executor.getQueue()).isEmpty();
            assertThat(again).isSameAs(configDb);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void shouldCancelIdleCloseOnImmediateClose(@TempDir Path tempDir) {
        final ScheduledThreadPoolExecutor executor = newExecutor();
        try {
            final ConfigDbProvider provider = new ConfigDbProvider(() -> tempDir.resolve("config.db"), Duration.ofHours(1), executor);
            provider.get().close();

            provider.close();

            assertThat(executor.getQueue()).isEmpty();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void shouldNotCloseWhenIdleCloseStartedBeforeNewUserArrived(@TempDir Path tempDir) throws Exception {
        final AtomicReference<Thread> closeThread = new AtomicReference<>();
        final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, task -> {
            final Thread thread = new Thread(task);
            closeThread.set(thread);
            return thread;
        });
        try (ConfigDbProvider provider = new ConfigDbProvider(() -> tempDir.resolve("config.db"), Duration.ZERO, executor)) {
            final ConfigDb configDb;
            synchronized (provider) {
                provider.get().close();
                // The idle close starts, and waits for the provider lock that this thread holds
                while (closeThread.get() == null || closeThread.get().getState() != Thread.State.BLOCKED) {
                    Thread.onSpinWait();
                }
                configDb = provider.get();
            }
            executor.submit(() -> { }).get();

            assertThat(configDb.getClients()).isEmpty();
            assertThat(provider.users()).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void shouldUseTenSecondsIdleTimeoutByDefault() {
        assertThat(ConfigDbProvider.DEFAULT_IDLE_TIMEOUT).isEqualTo(Duration.ofSeconds(10));
    }

    private static ScheduledThreadPoolExecutor newExecutor() {
        final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1);
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }
}
