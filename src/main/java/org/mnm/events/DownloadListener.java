package org.mnm.events;


public interface DownloadListener extends EventListener {

    void dataToDownload(long bytes);

    // bytesPerSecond is 0 when there is no speed yet.
    void dataDownloaded(long bytes, long bytesPerSecond);
}
