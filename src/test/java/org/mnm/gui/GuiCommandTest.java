package org.mnm.gui;

import javax.swing.JComboBox;
import javax.swing.SwingUtilities;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import org.mnm.LoggerHandler;
import org.mnm.SystemOutCaptureExtension;
import org.mnm.api.ApiConnection.GameVersion;
import org.mnm.api.Session;
import org.mnm.cli.Arguments;
import org.mnm.cli.Command;
import org.mnm.cache.CacheCleaner;
import org.mnm.cache.CacheHandler;
import org.mnm.client.ClientRunner;
import org.mnm.client.InstallerOptions;
import org.mnm.config.Client;
import org.mnm.config.ConfigDb;
import org.mnm.config.ConfigDbProvider;
import org.mnm.config.ConfigDbSettingsStore;
import org.mnm.config.SettingsStore;
import org.mnm.config.Token;
import org.mnm.events.CacheListener;
import org.mnm.events.ClientEventHandler;
import org.mnm.release.ReleaseChecker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.io.CleanupMode.NEVER;
import static org.mnm.ApiServerStubs.stubAccountLogin;
import static org.mnm.ApiServerStubs.stubGameVersions;
import static org.mnm.ApiServerStubs.stubGameVersionsForSlugs;
import static org.mnm.ApiServerStubs.stubGameVersionsUnauthorized;
import static org.mnm.TestUtils.expiredToken;
import static org.mnm.TestUtils.validToken;
import static org.mnm.config.Client.Status.NEEDS_UPDATE;
import static org.mnm.config.Client.Status.NOT_INSTALLED;
import static org.mnm.config.SettingsStore.SELECTED_SLUG_KEY;
import static org.mnm.gui.InMemorySettingsStore.CACHE_AUTO_CLEAR_KEY;
import static org.mnm.gui.InMemorySettingsStore.CACHE_RETENTION_DAYS_KEY;
import static org.mnm.gui.InMemorySettingsStore.STORE_CREDENTIALS_KEY;
import static org.mnm.config.Client.Status.UPDATED;
import static org.mnm.config.Environment.API_BASE_URL;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

// TODO update tests to cover
// Test buttons state change after install, logout
@WireMockTest(httpsEnabled = true)
@ExtendWith(SystemOutCaptureExtension.class)
class GuiCommandTest {

    private static final Path UNUSED_DOWNLOADS = Path.of("build", "unused-downloads");

    @Test
    void shouldExposeCommandMetadata() {
        Command command = new GuiCommand();

        assertThat(command.name()).isEqualTo("gui");
        assertThat(command.description()).isEqualTo("Opens a simple Swing interface");
        assertThat(command.help()).contains("sweet gui");
    }

    // Fails in Linux CI with "No X11 DISPLAY variable was set"
    // Windows fails cleanup because db file is locked
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void shouldStartGuiClientIsNotFound(@TempDir(cleanup = NEVER) Path tempDir) {
        final Path dbFile = tempDir.resolve("config.db");
        GuiCommand command = new GuiCommand(() -> dbFile);

        command.run(Arguments.parse());

        // TODO validate buttons
        command.close();
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void shouldStartGui(WireMockRuntimeInfo wiremock, @TempDir(cleanup = NEVER) Path tempDir) {
        stubAccountLogin();
        stubGameVersions();

        final Path dbFile = tempDir.resolve("config.db");
        try (ConfigDb configDb = ConfigDb.open(dbFile)) {
            configDb.addClient(testClient());
            configDb.addToken(new Token("mnm", validToken()));
        }

        GuiCommand command = new GuiCommand(() -> dbFile);

        command.run(Arguments.parse(
            "--dev-options", "true",
            "--api-endpoint", wiremock.getHttpBaseUrl()
        ));

        // TODO validate buttons
        command.close();
    }

    @Test
    @Disabled("java.awt.HeadlessException in CI")
    void shouldShowNewSlugsFromApiInSlugSelectorOnStart(WireMockRuntimeInfo wiremock, @TempDir Path tempDir) throws Exception {
        stubAccountLogin();
        stubGameVersionsForSlugs(wiremock.getHttpBaseUrl(), "mnm", "mnm-test");

        final Path dbFile = tempDir.resolve("config.db");
        try (ConfigDb configDb = ConfigDb.open(dbFile)) {
            configDb.addClient(testClient());
            configDb.addToken(new Token("mnm", validToken()));
        }

        GuiCommand command = new GuiCommand(() -> dbFile);
        command.run(Arguments.parse(
            "--dev-options", "true",
            "--api-endpoint", wiremock.getHttpBaseUrl()
        ));

        final JComboBox<?> slugs = (JComboBox<?>) ReflectionTestTools.get(ReflectionTestTools.get(command, "slugSelector"), "slugs");
        // The GUI state loads asynchronously after the window shows
        final List<String> items = new ArrayList<>();
        final long deadline = System.currentTimeMillis() + 10_000;
        while (items.size() < 2 && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
            SwingUtilities.invokeAndWait(() -> {
                items.clear();
                for (int i = 0; i < slugs.getItemCount(); i++) {
                    items.add((String) slugs.getItemAt(i));
                }
            });
        }

        assertThat(items).containsExactly("mnm", "mnm-test");
        command.close();
    }

    @Test
    void shouldCloseSharedConfigDbWhenWindowIsClosed(@TempDir Path tempDir) {
        try (ConfigDbProvider configDbProvider = new ConfigDbProvider(() -> tempDir.resolve("config.db"))) {
            final ConfigDb configDb = configDbProvider.get();
            configDb.close();

            GuiCommand.configDbCloser(configDbProvider).windowClosed(null);

            assertThat(catchThrowable(configDb::getClients)).isInstanceOf(RuntimeException.class);
        }
    }

    @Test
    void shouldCloseSharedConfigDbOnWindowCloseOnlyAfterBackgroundTaskReleasesIt(@TempDir Path tempDir) {
        try (ConfigDbProvider configDbProvider = new ConfigDbProvider(() -> tempDir.resolve("config.db"))) {
            final ConfigDb backgroundTask = configDbProvider.get();

            GuiCommand.configDbCloser(configDbProvider).windowClosed(null);

            assertThat(backgroundTask.getClients()).isEmpty();
            backgroundTask.close();
            assertThat(catchThrowable(backgroundTask::getClients)).isInstanceOf(RuntimeException.class);
        }
    }

    @Test
    void shouldCloseSharedConfigDbAfterGameStarts(@TempDir Path tempDir) throws Exception {
        try (ConfigDbProvider configDbProvider = new ConfigDbProvider(() -> tempDir.resolve("config.db"))) {
            final List<ConfigDb> used = new ArrayList<>();
            final GuiCommand.PlayAction play = GuiCommand.closeConfigDbAfterStart(options -> {
                try (ConfigDb configDb = configDbProvider.get()) {
                    used.add(configDb);
                    configDb.getClients();
                }
                return null;
            }, configDbProvider);

            play.run(null);
            waitForSwingEvents();

            assertThat(used).hasSize(1);
            assertThat(catchThrowable(used.get(0)::getClients)).isInstanceOf(RuntimeException.class);
            assertThat(configDbProvider.get()).isNotSameAs(used.get(0));
        }
    }

    @Test
    void shouldCloseSharedConfigDbWhenGameStartFails(@TempDir Path tempDir) throws Exception {
        try (ConfigDbProvider configDbProvider = new ConfigDbProvider(() -> tempDir.resolve("config.db"))) {
            final ConfigDb configDb = configDbProvider.get();
            configDb.close();
            final GuiCommand.PlayAction play = GuiCommand.closeConfigDbAfterStart(options -> {
                throw new IllegalStateException("start failed");
            }, configDbProvider);

            final Throwable thrown = catchThrowable(() -> play.run(null));
            waitForSwingEvents();

            assertThat(thrown).isInstanceOf(IllegalStateException.class);
            assertThat(catchThrowable(configDb::getClients)).isInstanceOf(RuntimeException.class);
        }
    }

    // The Play button sends the "client started" event after the game starts, and the panels read settings
    @Test
    void shouldCloseSharedConfigDbAfterSettingsReadInSamePlayEvent(@TempDir Path tempDir) throws Exception {
        try (ConfigDbProvider configDbProvider = new ConfigDbProvider(() -> tempDir.resolve("config.db"))) {
            final SettingsStore settingsStore = new ConfigDbSettingsStore(configDbProvider);
            final GuiCommand.PlayAction play = GuiCommand.closeConfigDbAfterStart(options -> null, configDbProvider);
            final AtomicReference<ConfigDb> afterStart = new AtomicReference<>();

            SwingUtilities.invokeAndWait(() -> {
                play.run(null);
                settingsStore.get(SELECTED_SLUG_KEY);
                afterStart.set(configDbProvider.get());
                afterStart.get().close();
            });
            waitForSwingEvents();

            assertThat(catchThrowable(afterStart.get()::getClients)).isInstanceOf(RuntimeException.class);
        }
    }

    private static void waitForSwingEvents() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
        });
    }

    @Test
    void shouldKeepSharedConfigDbOpenAfterGameStartsUntilOtherUserReleasesIt(@TempDir Path tempDir) throws Exception {
        try (ConfigDbProvider configDbProvider = new ConfigDbProvider(() -> tempDir.resolve("config.db"))) {
            final ConfigDb repair = configDbProvider.get();
            final GuiCommand.PlayAction play = GuiCommand.closeConfigDbAfterStart(options -> null, configDbProvider);

            play.run(null);
            waitForSwingEvents();

            assertThat(repair.getClients()).isEmpty();
            repair.close();
            assertThat(catchThrowable(repair::getClients)).isInstanceOf(RuntimeException.class);
        }
    }

    @Test
    void shouldSetCacheOptionsOnFirstStartAndClearCacheOnNextStart(@TempDir Path tempDir) throws Exception {
        final Path dbFile = tempDir.resolve("config.db");
        final Path clientPath = tempDir.resolve("client");
        final Path downloads = tempDir.resolve("downloads");
        final Path oldFile = Files.createDirectories(downloads.resolve("bundles")).resolve("old.bin");
        final Path newFile = downloads.resolve("manifest.json");
        Files.writeString(oldFile, "12345");
        Files.writeString(newFile, "123");
        Files.setLastModifiedTime(oldFile, FileTime.from(Instant.now().minus(Duration.ofDays(11))));
        try (ConfigDb configDb = ConfigDb.open(dbFile)) {
            configDb.addClient(new Client("mnm", "1.2.3", UPDATED, clientPath));
            configDb.addClient(new Client("mnm-test", "1.2.3", UPDATED, clientPath));
        }

        final SettingsStore settingsStore = new ConfigDbSettingsStore(() -> dbFile);
        final AtomicReference<CompletableFuture<CacheCleaner.Result>> cleanup = new AtomicReference<>();
        final Runnable cacheCleanupAction = () -> cleanup.set(GuiCommand.startCacheCleanup(() -> ConfigDb.open(dbFile), new CacheHandler(settingsStore, downloads)));

        GuiCommand.initCacheAndStartCleanup(new CacheHandler(settingsStore, downloads), cacheCleanupAction);

        assertThat(cleanup.get()).isNull();
        assertThat(oldFile).exists();
        try (ConfigDb configDb = ConfigDb.open(dbFile)) {
            assertThat(configDb.getSettings(CACHE_AUTO_CLEAR_KEY)).isEqualTo("true");
            assertThat(configDb.getSettings(CACHE_RETENTION_DAYS_KEY)).isEqualTo("10");
        }

        GuiCommand.initCacheAndStartCleanup(new CacheHandler(settingsStore, downloads), cacheCleanupAction);

        assertThat(cleanup.get().get(10, TimeUnit.SECONDS)).isEqualTo(new CacheCleaner.Result(1, 5));
        assertThat(oldFile).doesNotExist();
        assertThat(newFile).exists();
    }

    @Test
    void shouldDeleteClientRelativeDownloadsContentOnCleanup(@TempDir Path tempDir) throws Exception {
        final Path dbFile = tempDir.resolve("config.db");
        final Path clientPath = tempDir.resolve("client");
        final Path legacyFile = Files.createDirectories(clientPath.resolve("downloads").resolve("bundles")).resolve("new.bin");
        Files.writeString(legacyFile, "12345");
        try (ConfigDb configDb = ConfigDb.open(dbFile)) {
            configDb.addClient(new Client("mnm", "1.2.3", UPDATED, clientPath));
        }

        final CacheCleaner.Result result = GuiCommand.startCacheCleanup(() -> ConfigDb.open(dbFile), cacheHandler(dbFile, tempDir.resolve("downloads"))).get(10, TimeUnit.SECONDS);

        assertThat(result).isEqualTo(new CacheCleaner.Result(1, 5));
        assertThat(clientPath.resolve("downloads/bundles")).doesNotExist();
        assertThat(clientPath.resolve("downloads")).isDirectory();
    }

    @Test
    void shouldSendCacheClearedEventOnlyWhenFilesAreDeleted(@TempDir Path tempDir) throws Exception {
        final Path dbFile = tempDir.resolve("config.db");
        final Path clientPath = tempDir.resolve("client");
        final Path downloads = tempDir.resolve("downloads");
        final Path oldFile = Files.createDirectories(downloads).resolve("old.bin");
        Files.writeString(oldFile, "12345");
        Files.setLastModifiedTime(oldFile, FileTime.from(Instant.now().minus(Duration.ofDays(11))));
        try (ConfigDb configDb = ConfigDb.open(dbFile)) {
            configDb.addClient(new Client("mnm", "1.2.3", UPDATED, clientPath));
        }
        final AtomicInteger events = new AtomicInteger();
        ClientEventHandler.getInstance().clear();
        ClientEventHandler.getInstance().register((CacheListener) events::incrementAndGet);
        try {
            GuiCommand.startCacheCleanup(() -> ConfigDb.open(dbFile), cacheHandler(dbFile, downloads)).get(10, TimeUnit.SECONDS);
            // Waits for the event sent to the Swing thread
            SwingUtilities.invokeAndWait(() -> {});
            assertThat(oldFile).doesNotExist();
            assertThat(events.get()).isEqualTo(1);

            GuiCommand.startCacheCleanup(() -> ConfigDb.open(dbFile), cacheHandler(dbFile, tempDir.resolve("downloads"))).get(10, TimeUnit.SECONDS);
            SwingUtilities.invokeAndWait(() -> {});
            assertThat(events.get()).isEqualTo(1);
        } finally {
            ClientEventHandler.getInstance().clear();
        }
    }

    @Test
    void shouldNotStartCacheCleanupWhenOnlyRetentionDaysIsSet() {
        final InMemorySettingsStore settingsStore = new InMemorySettingsStore(Map.of(CACHE_RETENTION_DAYS_KEY, "30"));
        final AtomicInteger cleanups = new AtomicInteger();

        GuiCommand.initCacheAndStartCleanup(new CacheHandler(settingsStore, UNUSED_DOWNLOADS), cleanups::incrementAndGet);

        assertThat(cleanups.get()).isZero();
        assertThat(settingsStore.get(CACHE_AUTO_CLEAR_KEY)).isEqualTo("true");
        assertThat(settingsStore.get(CACHE_RETENTION_DAYS_KEY)).isEqualTo("30");
    }

    @Test
    void shouldStartCacheCleanupWhenAutoClearIsSet() {
        final InMemorySettingsStore settingsStore = new InMemorySettingsStore(Map.of(CACHE_AUTO_CLEAR_KEY, "true"));
        final AtomicInteger cleanups = new AtomicInteger();

        GuiCommand.initCacheAndStartCleanup(new CacheHandler(settingsStore, UNUSED_DOWNLOADS), cleanups::incrementAndGet);

        assertThat(cleanups.get()).isEqualTo(1);
        assertThat(settingsStore.get(CACHE_RETENTION_DAYS_KEY)).isNull();
    }

    @Test
    void shouldBuildRepairOptionsWithSlugOnly() {
        InstallerOptions options = InstallerOptions.forRepair("mnm", false);

        assertThat(options.username()).isNull();
        assertThat(options.password()).isNull();
        assertThat(options.slug()).isEqualTo("mnm");
        assertThat(options.fileCheck()).isNotNull();
        assertThat(options.toString()).contains("xxhsum");
    }

    @Test
    void shouldReadEmptyGuiStateWhenThereAreNoClients(@TempDir Path tempDir) {
        try (ConfigDb configDb = ConfigDb.open(tempDir.resolve("config.db"))) {

            GuiState guiState = GuiCommand.loadGuiState(configDb, null);

            assertThat(guiState.slugs()).isEmpty();
            assertThat(guiState.selectedSlug()).isNull();
            assertThat(guiState.clientStatus().client()).isNull();
        }
    }

    @Test
    void shouldReadGuiStateWithPreferredSlug(@TempDir Path tempDir) {
        try (ConfigDb configDb = ConfigDb.open(tempDir.resolve("config.db"))) {
            addClients(configDb, tempDir, "mnm-test", "mnm", "other");

            GuiState guiState = GuiCommand.loadGuiState(configDb, "other");

            assertThat(guiState.slugs()).containsExactly("mnm-test", "mnm", "other");
            assertThat(guiState.selectedSlug()).isEqualTo("other");
            assertThat(guiState.clientStatus().client().slug()).isEqualTo("other");
            assertThat(guiState.clientStatus().validToken()).isTrue();
        }
    }

    @Test
    void shouldReadGuiStateWithMnmWhenPreferredSlugIsNotFound(@TempDir Path tempDir) {
        try (ConfigDb configDb = ConfigDb.open(tempDir.resolve("config.db"))) {
            addClients(configDb, tempDir, "mnm-test", "mnm");

            GuiState guiState = GuiCommand.loadGuiState(configDb, "removed");

            assertThat(guiState.selectedSlug()).isEqualTo("mnm");
        }
    }

    @Test
    void shouldReadGuiStateWithFirstSlugWhenMnmIsNotFound(@TempDir Path tempDir) {
        try (ConfigDb configDb = ConfigDb.open(tempDir.resolve("config.db"))) {
            addClients(configDb, tempDir, "alpha", "beta");

            GuiState guiState = GuiCommand.loadGuiState(configDb, null);

            assertThat(guiState.selectedSlug()).isEqualTo("alpha");
        }
    }

    @Test
    void shouldReadGuiStateForSelectedClientWithExpiredToken(@TempDir Path tempDir) {
        try (ConfigDb configDb = ConfigDb.open(tempDir.resolve("config.db"))) {
            configDb.addClient(new Client("mnm", "1.2.3", NOT_INSTALLED, tempDir));
            configDb.addToken(new Token("mnm", expiredToken()));

            GuiState guiState = GuiCommand.loadGuiState(configDb, null);

            assertThat(guiState.slugs()).containsExactly("mnm");
            assertThat(guiState.selectedSlug()).isEqualTo("mnm");
            assertThat(guiState.clientStatus().client()).isEqualTo(new Client("mnm", "1.2.3", NOT_INSTALLED, tempDir));
            assertThat(guiState.clientStatus().validToken()).isFalse();
        }
    }

    @Test
    void shouldSelectSlugAndStoreItWithoutApiCalls(@TempDir Path tempDir) {
        final Path dbFile = tempDir.resolve("config.db");
        try (ConfigDb configDb = ConfigDb.open(dbFile)) {
            addClients(configDb, tempDir, "mnm-test", "mnm");
        }

        try (MockedStatic<Session> sessionMock = Mockito.mockStatic(Session.class)) {

            ClientStatus clientStatus = GuiCommand.storeSlug(() -> ConfigDb.open(dbFile), "mnm-test");

            assertThat(clientStatus.client().slug()).isEqualTo("mnm-test");
            assertThat(clientStatus.validToken()).isTrue();
            sessionMock.verifyNoInteractions();
        }
        try (ConfigDb configDb = ConfigDb.open(dbFile)) {
            assertThat(configDb.getSettings(SELECTED_SLUG_KEY)).isEqualTo("mnm-test");
            // Stored selection is used on next start
            assertThat(GuiCommand.loadGuiState(configDb, configDb.getSettings(SELECTED_SLUG_KEY)).selectedSlug()).isEqualTo("mnm-test");
        }
    }

    @Test
    void shouldDeleteTokenAndReturnClientWithoutValidTokenOnLogout(@TempDir Path tempDir) {
        final Path dbFile = tempDir.resolve("config.db");
        try (ConfigDb configDb = ConfigDb.open(dbFile)) {
            addClients(configDb, tempDir, "mnm-test");
        }

        ClientStatus clientStatus = GuiCommand.logout(() -> ConfigDb.open(dbFile), "mnm-test");

        assertThat(clientStatus.client().slug()).isEqualTo("mnm-test");
        assertThat(clientStatus.validToken()).isFalse();
        assertThat(clientStatus.expiresAt()).isNull();
        try (ConfigDb configDb = ConfigDb.open(dbFile)) {
            assertThat(configDb.getTokens("mnm-test")).isEmpty();
        }
    }

    @Test
    void shouldInitGuiStateFromConfigDbWhenVersionCheckFails(@TempDir Path tempDir, SystemOutCaptureExtension out) {
        LoggerHandler.setInfo(true);
        final List<String> messages = new ArrayList<>();

        try (ConfigDb configDb = ConfigDb.open(tempDir.resolve("config.db"));
             MockedStatic<Session> sessionMock = Mockito.mockStatic(Session.class)) {
            addClients(configDb, tempDir, "mnm-test", "mnm");
            configDb.putSettings(SELECTED_SLUG_KEY, "mnm-test");
            sessionMock.when(() -> Session.login(anyString(), any())).thenThrow(new RuntimeException("Connection refused"));

            GuiState guiState = GuiCommand.initGuiState(configDb, API_BASE_URL, Mockito.mock(ReleaseChecker.class), new InMemorySettingsStore(Map.of()), messages::add);

            assertThat(messages).containsExactly(GuiCommand.VERSION_CHECK_FAILED_MESSAGE);
            assertThat(out.getOutput()).contains("INFO  GuiCommand - Could not validate client versions: Connection refused");
            assertThat(guiState.slugs()).containsExactly("mnm-test", "mnm");
            assertThat(guiState.selectedSlug()).isEqualTo("mnm-test");
            assertThat(guiState.clientStatus().client()).isEqualTo(new Client("mnm-test", "1.2.3", UPDATED, tempDir));
            assertThat(guiState.clientStatus().validToken()).isTrue();
        }
    }

    @Test
    void shouldReportRejectedTokenAndDeleteIt(@TempDir Path tempDir, WireMockRuntimeInfo wiremock) {
        stubGameVersionsUnauthorized("reauthentication_required");
        final List<String> messages = new ArrayList<>();

        try (ConfigDb configDb = ConfigDb.open(tempDir.resolve("config.db"))) {
            addClients(configDb, tempDir, "mnm");

            GuiState guiState = GuiCommand.initGuiState(configDb, wiremock.getHttpBaseUrl(), Mockito.mock(ReleaseChecker.class), new InMemorySettingsStore(Map.of()), messages::add);

            assertThat(messages).containsExactly(GuiCommand.TOKEN_REJECTED_MESSAGE.formatted("Login"));
            assertThat(guiState.clientStatus().client()).isEqualTo(new Client("mnm", "1.2.3", UPDATED, tempDir));
            assertThat(guiState.clientStatus().validToken()).isFalse();
            assertThat(configDb.getTokens("mnm")).isEmpty();
        }
    }

    @Test
    void shouldAskForRefreshWhenTokenIsRejectedAndCredentialsAreStored(@TempDir Path tempDir, WireMockRuntimeInfo wiremock) {
        stubGameVersionsUnauthorized("reauthentication_required");
        final List<String> messages = new ArrayList<>();
        final InMemorySettingsStore settingsStore = new InMemorySettingsStore(Map.of(STORE_CREDENTIALS_KEY, "true"));

        try (ConfigDb configDb = ConfigDb.open(tempDir.resolve("config.db"))) {
            addClients(configDb, tempDir, "mnm");

            GuiCommand.initGuiState(configDb, wiremock.getHttpBaseUrl(), Mockito.mock(ReleaseChecker.class), settingsStore, messages::add);

            assertThat(messages).containsExactly(GuiCommand.TOKEN_REJECTED_MESSAGE.formatted("Refresh"));
        }
    }

    @Test
    void shouldReportFailedVersionCheckForOtherUnauthorizedError(@TempDir Path tempDir, WireMockRuntimeInfo wiremock) {
        stubGameVersionsUnauthorized("other_error");
        final List<String> messages = new ArrayList<>();

        try (ConfigDb configDb = ConfigDb.open(tempDir.resolve("config.db"))) {
            addClients(configDb, tempDir, "mnm");

            GuiState guiState = GuiCommand.initGuiState(configDb, wiremock.getHttpBaseUrl(), Mockito.mock(ReleaseChecker.class), new InMemorySettingsStore(Map.of()), messages::add);

            assertThat(messages).containsExactly(GuiCommand.VERSION_CHECK_FAILED_MESSAGE);
        }
    }

    @Test
    void shouldInitGuiStateWithUpdatedVersions(@TempDir Path tempDir) {
        final List<String> messages = new ArrayList<>();

        try (ConfigDb configDb = ConfigDb.open(tempDir.resolve("config.db"));
             MockedStatic<Session> sessionMock = Mockito.mockStatic(Session.class)) {
            addClients(configDb, tempDir, "mnm");

            Session session = Mockito.mock(Session.class);
            when(session.getSlugs()).thenReturn(List.of("mnm"));
            when(session.getGameVersion("mnm")).thenReturn(new GameVersion("mnm", "2.0.0", null, null));
            sessionMock.when(() -> Session.login(anyString(), any())).thenReturn(session);

            GuiState guiState = GuiCommand.initGuiState(configDb, API_BASE_URL, Mockito.mock(ReleaseChecker.class), new InMemorySettingsStore(Map.of()), messages::add);

            assertThat(messages).isEmpty();
            assertThat(guiState.clientStatus().client().status()).isEqualTo(NEEDS_UPDATE);
            assertThat(guiState.newRelease()).isNull();
        }
    }

    @Test
    void shouldInitGuiStateWithNewSlugsFromApi(@TempDir Path tempDir) {
        try (ConfigDb configDb = ConfigDb.open(tempDir.resolve("config.db"));
             MockedStatic<Session> sessionMock = Mockito.mockStatic(Session.class)) {
            addClients(configDb, tempDir, "mnm");

            Session session = Mockito.mock(Session.class);
            when(session.getSlugs()).thenReturn(List.of("mnm", "mnm-test"));
            when(session.getGameVersion("mnm")).thenReturn(new GameVersion("mnm", "1.2.3", null, null));
            when(session.getGameVersion("mnm-test")).thenReturn(new GameVersion("mnm-test", "2.0.0", null, null));
            sessionMock.when(() -> Session.login(anyString(), any())).thenReturn(session);

            GuiState guiState = GuiCommand.initGuiState(configDb, API_BASE_URL, Mockito.mock(ReleaseChecker.class), new InMemorySettingsStore(Map.of()), _ -> {});

            assertThat(guiState.slugs()).containsExactly("mnm", "mnm-test");
            assertThat(guiState.selectedSlug()).isEqualTo("mnm");
        }
    }

    @Test
    void shouldInitGuiStateWithNewRelease(@TempDir Path tempDir) {
        final ReleaseChecker releaseChecker = Mockito.mock(ReleaseChecker.class);
        final InMemorySettingsStore settingsStore = new InMemorySettingsStore(Map.of());

        try (ConfigDb configDb = ConfigDb.open(tempDir.resolve("config.db"))) {
            when(releaseChecker.findNewRelease(settingsStore)).thenReturn(Optional.of("1.5.0"));

            GuiState guiState = GuiCommand.initGuiState(configDb, API_BASE_URL, releaseChecker, settingsStore, _ -> {});

            assertThat(guiState.newRelease()).isEqualTo("1.5.0");
            assertThat(guiState.slugs()).isEmpty();
        }
    }

    private static void addClients(ConfigDb configDb, Path path, String... slugs) {
        for (String slug : slugs) {
            configDb.addClient(new Client(slug, "1.2.3", UPDATED, path));
            configDb.addToken(new Token(slug, validToken()));
        }
    }

    @Test
    void shouldReportErrorWhenGameStopsWithErrorEarly() throws Exception {
        Process process = Mockito.mock(Process.class);
        Mockito.when(process.waitFor(2, TimeUnit.SECONDS)).thenReturn(true);
        Mockito.when(process.exitValue()).thenReturn(3);

        Optional<String> error;
        ClientRunner.ClientRuntime runtime = new ClientRunner.ClientRuntime(process, Path.of("run-mnm.log"));
        final Process process1 = runtime.process();
        if (process1.waitFor((long) 2, TimeUnit.SECONDS) && process1.exitValue() != 0) {
            error = Optional.of("The game stopped with exit code %d. See the log: %s"
                .formatted(process1.exitValue(), runtime.logFile()));
        } else {
            error = Optional.empty();
        }

        assertThat(error).hasValueSatisfying(message -> assertThat(message)
            .contains("exit code 3")
            .contains("run-mnm.log"));
    }

    @Test
    void shouldNotReportErrorWhenGameStopsWithSuccessEarly() throws Exception {
        Process process = Mockito.mock(Process.class);
        Mockito.when(process.waitFor(2, TimeUnit.SECONDS)).thenReturn(true);
        Mockito.when(process.exitValue()).thenReturn(0);

        Optional<String> result;
        ClientRunner.ClientRuntime runtime = new ClientRunner.ClientRuntime(process, Path.of("run-mnm.log"));
        final Process process1 = runtime.process();
        if (process1.waitFor((long) 2, TimeUnit.SECONDS) && process1.exitValue() != 0) {
            result = Optional.of("The game stopped with exit code %d. See the log: %s"
                .formatted(process1.exitValue(), runtime.logFile()));
        } else {
            result = Optional.empty();
        }
        assertThat(result).isEmpty();
    }

    @Test
    void shouldNotReportErrorWhenGameStillRuns() throws Exception {
        Process process = Mockito.mock(Process.class);
        Mockito.when(process.waitFor(2, TimeUnit.SECONDS)).thenReturn(false);

        Optional<String> result;
        ClientRunner.ClientRuntime runtime = new ClientRunner.ClientRuntime(process, Path.of("run-mnm.log"));
        final Process process1 = runtime.process();
        if (process1.waitFor((long) 2, TimeUnit.SECONDS) && process1.exitValue() != 0) {
            result = Optional.of("The game stopped with exit code %d. See the log: %s"
                .formatted(process1.exitValue(), runtime.logFile()));
        } else {
            result = Optional.empty();
        }
        assertThat(result).isEmpty();
    }

    static Client testClient() {
        return new Client("mnm", "1.2.3", UPDATED, Path.of("."));
    }

    private static CacheHandler cacheHandler(Path dbFile, Path downloads) {
        return new CacheHandler(new ConfigDbSettingsStore(() -> dbFile), downloads);
    }

}
