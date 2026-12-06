package org.mnm.events;

import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

import org.mnm.gui.ClientStatus;

public class ClientEventHandler implements
    LoginListener, RepairListener, Refreshable, FilesValidationListener,
    RepairFilesListener, AssemblyListener,
    DownloadListener,
    InstallationListener,
    CacheListener,
    RunningClientsListener {

    private static final ClientEventHandler instance = new ClientEventHandler();

    private final Set<EventListener> listeners;

    // The installer sends events on a worker thread while the EDT registers and unregisters listeners.
    // A copy-on-write set lets each dispatch iterate safely while the set changes.
    private ClientEventHandler() {
        listeners = new CopyOnWriteArraySet<>();
    }

    public static ClientEventHandler getInstance() {
        return instance;
    }

    public void register(EventListener listener) {
        listeners.add(listener);
    }

    public void unregister(EventListener listener) {
        listeners.remove(listener);
    }

    public void clear() {
        listeners.clear();
    }

    @Override
    public void loginStart() {
        listeners.stream()
            .filter(l -> l instanceof LoginListener)
            .forEach(listener -> ((LoginListener) listener).loginStart());
    }

    @Override
    public void loginDone(ClientStatus client) {
        listeners.stream()
            .filter(l -> l instanceof LoginListener)
            .forEach(listener -> ((LoginListener) listener).loginDone(client));
    }

    @Override
    public void logoutDone(ClientStatus client) {
        listeners.stream()
            .filter(l -> l instanceof LoginListener)
            .forEach(listener -> ((LoginListener) listener).logoutDone(client));
    }

    @Override
    public void repairStart() {
        listeners.stream()
            .filter(l -> l instanceof RepairListener)
            .forEach(listener -> ((RepairListener) listener).repairStart());
    }

    @Override
    public void repairDone(ClientStatus client) {
        listeners.stream()
            .filter(l -> l instanceof RepairListener)
            .forEach(listener -> ((RepairListener) listener).repairDone(client));
    }

    @Override
    public void refresh(ClientStatus client) {
        listeners.stream()
            .filter(l -> l instanceof Refreshable)
            .forEach(listener -> ((Refreshable) listener).refresh(client));
    }

    @Override
    public void validationStart(int filesCount) {
        listeners.stream()
            .filter(l -> l instanceof FilesValidationListener)
            .forEach(listener -> ((FilesValidationListener) listener).validationStart(filesCount));
    }

    @Override
    public void fileValidated() {
        listeners.stream()
            .filter(l -> l instanceof FilesValidationListener)
            .forEach(listener -> ((FilesValidationListener) listener).fileValidated());
    }

    @Override
    public void filesToInstall(int filesCount) {
        listeners.stream()
            .filter(l -> l instanceof RepairFilesListener)
            .forEach(listener -> ((RepairFilesListener) listener).filesToInstall(filesCount));
    }

    @Override
    public void fileInstalled() {
        listeners.stream()
            .filter(l -> l instanceof RepairFilesListener)
            .forEach(listener -> ((RepairFilesListener) listener).fileInstalled());
    }

    @Override
    public void dataToDownload(long bytes) {
        listeners.stream()
            .filter(l -> l instanceof DownloadListener)
            .forEach(listener -> ((DownloadListener) listener).dataToDownload(bytes));
    }

    @Override
    public void dataDownloaded(long bytes, long bytesPerSecond) {
        listeners.stream()
            .filter(l -> l instanceof DownloadListener)
            .forEach(listener -> ((DownloadListener) listener).dataDownloaded(bytes, bytesPerSecond));
    }

    @Override
    public void dataToAssemble(long bytes) {
        listeners.stream()
            .filter(l -> l instanceof AssemblyListener)
            .forEach(listener -> ((AssemblyListener) listener).dataToAssemble(bytes));
    }

    @Override
    public void dataAssembled(long bytes) {
        listeners.stream()
            .filter(l -> l instanceof AssemblyListener)
            .forEach(listener -> ((AssemblyListener) listener).dataAssembled(bytes));
    }

    @Override
    public void cacheCleared() {
        listeners.stream()
            .filter(l -> l instanceof CacheListener)
            .forEach(listener -> ((CacheListener) listener).cacheCleared());
    }

    @Override
    public void pause() {
        listeners.stream()
            .filter(l -> l instanceof InstallationListener)
            .forEach(listener -> ((InstallationListener) listener).pause());
    }

    @Override
    public void clientStarted(String slug) {
        listeners.stream()
            .filter(l -> l instanceof RunningClientsListener)
            .forEach(listener -> ((RunningClientsListener) listener).clientStarted(slug));
    }

    @Override
    public void clientStopped(String slug) {
        listeners.stream()
            .filter(l -> l instanceof RunningClientsListener)
            .forEach(listener -> ((RunningClientsListener) listener).clientStopped(slug));
    }
}
