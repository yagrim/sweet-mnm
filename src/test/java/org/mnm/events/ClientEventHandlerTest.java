package org.mnm.events;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class ClientEventHandlerTest {

    private ClientEventHandler eventHandler;

    @BeforeEach
    void setUp() {
        eventHandler = ClientEventHandler.getInstance();
        eventHandler.clear();
    }

    @Test
    void shouldRegisterAndCallListener() {
        final var ref1 = new AtomicInteger();
        final var ref2 = new AtomicInteger();
        eventHandler.register(new FilesValidationListener() {
            @Override
            public void validationStart(int filesCount) {
                ref1.set(filesCount);
            }

            @Override
            public void fileValidated() {
                ref2.set(99);
            }
        });

        eventHandler.validationStart(24);
        eventHandler.fileValidated();

        assertThat(ref1.get()).isEqualTo(24);
        assertThat(ref2.get()).isEqualTo(99);
    }

    @Test
    void shouldCallDownloadListenerWithDataAndDownloadSpeed() {
        final var data = new AtomicLong();
        final var speed = new AtomicLong();
        eventHandler.register(new DownloadListener() {
            @Override
            public void dataToDownload(long bytes) {
            }

            @Override
            public void dataDownloaded(long bytes, long bytesPerSecond) {
                data.set(bytes);
                speed.set(bytesPerSecond);
            }
        });

        eventHandler.dataDownloaded(1024, 4096);

        assertThat(data.get()).isEqualTo(1024);
        assertThat(speed.get()).isEqualTo(4096);
    }

    @Test
    void shouldCallCacheListenerWhenCacheIsCleared() {
        final var calls = new AtomicInteger();
        eventHandler.register((CacheListener) calls::incrementAndGet);

        eventHandler.cacheCleared();

        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void shouldCallRunningClientsListenerOnly() {
        final var started = new java.util.ArrayList<String>();
        final var stopped = new java.util.ArrayList<String>();
        final var cacheCalls = new AtomicInteger();
        eventHandler.register(new RunningClientsListener() {
            @Override
            public void clientStarted(String slug) {
                started.add(slug);
            }

            @Override
            public void clientStopped(String slug) {
                stopped.add(slug);
            }
        });
        eventHandler.register((CacheListener) cacheCalls::incrementAndGet);

        eventHandler.clientStarted("mnm");
        eventHandler.clientStopped("ptr");

        assertThat(started).containsExactly("mnm");
        assertThat(stopped).containsExactly("ptr");
        assertThat(cacheCalls.get()).isZero();
    }

    @Test
    void shouldNotCallListenerAfterUnregister() {
        final var calls = new AtomicInteger();
        final CacheListener listener = calls::incrementAndGet;
        eventHandler.register(listener);
        eventHandler.cacheCleared();

        eventHandler.unregister(listener);
        eventHandler.cacheCleared();

        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void shouldKeepOtherListenersAfterUnregister() {
        final var removedCalls = new AtomicInteger();
        final var keptCalls = new AtomicInteger();
        final CacheListener removed = removedCalls::incrementAndGet;
        eventHandler.register(removed);
        eventHandler.register((CacheListener) keptCalls::incrementAndGet);

        eventHandler.unregister(removed);
        eventHandler.cacheCleared();

        assertThat(removedCalls.get()).isZero();
        assertThat(keptCalls.get()).isEqualTo(1);
    }
    @Test
    void shouldDispatchEventsWhileListenersAreRegisteredAndUnregistered() throws Exception {
        final AtomicBoolean running = new AtomicBoolean(true);
        final CountDownLatch start = new CountDownLatch(1);
        final ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            final Future<?> dispatcher = executor.submit(() -> {
                start.await();
                while (running.get()) {
                    eventHandler.dataDownloaded(1, 1);
                }
                return null;
            });
            final Future<?> registrar = executor.submit(() -> {
                start.await();
                for (int i = 0; i < 20_000; i++) {
                    final DownloadListener listener = new DownloadListener() {
                        @Override
                        public void dataToDownload(long bytes) {
                        }

                        @Override
                        public void dataDownloaded(long bytes, long bytesPerSecond) {
                        }
                    };
                    eventHandler.register(listener);
                    eventHandler.unregister(listener);
                }
                return null;
            });

            start.countDown();
            registrar.get(30, TimeUnit.SECONDS);
            running.set(false);

            assertThat(catchThrowable(() -> dispatcher.get(30, TimeUnit.SECONDS))).isNull();
        } finally {
            executor.shutdownNow();
        }
    }
}
