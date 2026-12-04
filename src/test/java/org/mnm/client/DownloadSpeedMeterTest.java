package org.mnm.client;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class DownloadSpeedMeterTest {

    private static final long ONE_SECOND = TimeUnit.SECONDS.toNanos(1);

    @Test
    void shouldReturnZeroWithoutData() {
        final var meter = new DownloadSpeedMeter(clock());

        assertThat(meter.hasData()).isFalse();
        assertThat(meter.bytesPerSecond()).isZero();
    }

    @Test
    void shouldRunTheDownload() {
        final var called = new AtomicBoolean();
        final var meter = new DownloadSpeedMeter(clock(0, ONE_SECOND));

        meter.record(() -> {
            called.set(true);
            return 1024;
        });

        assertThat(called).isTrue();
    }

    @Test
    void shouldCalculateSpeedOfOneDownload() {
        final var meter = new DownloadSpeedMeter(clock(0, ONE_SECOND / 2));

        meter.record(() -> 2048);

        assertThat(meter.hasData()).isTrue();
        assertThat(meter.bytesPerSecond()).isEqualTo(4096);
    }

    @Test
    void shouldCalculateAverageSpeedOfAllDownloads() {
        final var meter = new DownloadSpeedMeter(clock(0, ONE_SECOND, 5 * ONE_SECOND, 6 * ONE_SECOND));

        meter.record(() -> 1000);
        meter.record(() -> 5000);

        assertThat(meter.bytesPerSecond()).isEqualTo(3000);
    }

    @Test
    void shouldIgnoreDownloadsWithoutBytesOrTime() {
        final var meter = new DownloadSpeedMeter(clock(0, ONE_SECOND, ONE_SECOND, ONE_SECOND));

        meter.record(() -> 0);
        meter.record(() -> 1000);

        assertThat(meter.hasData()).isFalse();
        assertThat(meter.bytesPerSecond()).isZero();
    }

    @Test
    void shouldNotRecordFailedDownload() {
        final var meter = new DownloadSpeedMeter(clock(0, ONE_SECOND));

        Throwable thrown = catchThrowable(() -> meter.record(() -> {
            throw new RuntimeException("Could not download");
        }));

        assertThat(thrown).hasMessage("Could not download");
        assertThat(meter.hasData()).isFalse();
    }

    @Test
    void shouldUseSystemClockByDefault() {
        final var meter = new DownloadSpeedMeter();

        meter.record(() -> {
            sleep();
            return 1024;
        });

        assertThat(meter.hasData()).isTrue();
        assertThat(meter.bytesPerSecond()).isPositive();
    }

    private static LongSupplier clock(long... times) {
        final var index = new AtomicInteger();
        return () -> times[index.getAndIncrement()];
    }

    private static void sleep() {
        try {
            Thread.sleep(5);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
