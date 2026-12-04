package org.mnm.client;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Calculates an approximate download speed from the data that comes from the network.
 * <p>
 * Do not record data that comes from the cache, because it gives an incorrect speed.
 */
class DownloadSpeedMeter {

    private static final long NANOS_PER_SECOND = TimeUnit.SECONDS.toNanos(1);

    private final LongSupplier clock;

    private long totalBytes;
    private long totalNanos;

    DownloadSpeedMeter() {
        this(System::nanoTime);
    }

    // Test-only constructor. Do not call it from production code.
    DownloadSpeedMeter(LongSupplier clock) {
        this.clock = clock;
    }

    /**
     * Runs the download and measures its time.
     *
     * @param download the download to run. It returns the number of bytes that it downloaded.
     */
    void record(LongSupplier download) {
        final long start = clock.getAsLong();
        final long bytes = download.getAsLong();
        final long elapsedNanos = clock.getAsLong() - start;
        if (bytes <= 0 || elapsedNanos <= 0) {
            return;
        }
        totalBytes += bytes;
        totalNanos += elapsedNanos;
    }

    boolean hasData() {
        return totalNanos > 0;
    }

    long bytesPerSecond() {
        if (!hasData()) {
            return 0;
        }
        return Math.round((double) totalBytes * NANOS_PER_SECOND / totalNanos);
    }
}
