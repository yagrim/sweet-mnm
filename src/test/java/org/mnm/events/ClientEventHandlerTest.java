package org.mnm.events;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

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

}
