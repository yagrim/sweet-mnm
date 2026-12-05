package org.mnm.gui;

import javax.swing.BoxLayout;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.Container;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.event.WindowListener;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.mnm.api.ApiConnector;
import org.mnm.api.ReauthenticationRequiredException;
import org.mnm.api.TokenSupplier;
import org.mnm.cache.CacheCleaner;
import org.mnm.cache.CacheHandler;
import org.mnm.cli.Arguments;
import org.mnm.cli.Command;
import org.mnm.cli.DevFlags;
import org.mnm.client.ClientInstaller;
import org.mnm.client.ClientRunner;
import org.mnm.client.Factories;
import org.mnm.client.InstallerOptions;
import org.mnm.client.LoginService;
import org.mnm.client.RunnerOptions;
import org.mnm.client.SlugSelection;
import org.mnm.config.Client;
import org.mnm.config.ConfigDb;
import org.mnm.config.ConfigDbLocator;
import org.mnm.config.ConfigDbProvider;
import org.mnm.config.ConfigDbSettingsStore;
import org.mnm.config.Environment;
import org.mnm.config.OS;
import org.mnm.config.SettingsStore;
import org.mnm.config.VersionDetails;
import org.mnm.events.ClientEventHandler;
import org.mnm.release.ReleaseChecker;
import org.mnm.tools.JwtParser;
import org.mnm.tools.ProcessUtils;

import static org.mnm.config.Environment.API_BASE_URL;
import static org.mnm.config.Environment.NATIVE_IMAGE;
import static org.mnm.config.Environment.getWorkDir;
import static org.mnm.config.Settings.readUiScaling;
import static org.mnm.config.SettingsStore.SELECTED_SLUG_KEY;
import static org.mnm.tools.FileUtils.installClasspathResource;

public class GuiCommand implements Command {

    private static final Logger logger = LoggerFactory.getLogger(GuiCommand.class);

    // https://docs.oracle.com/javase/8/docs/technotes/guides/intl/fontconfig.html
    private static final String FONTCONFIG_PROTON = "fontconfig-proton.properties";

    static final String VERSION_CHECK_FAILED_MESSAGE = """
        Could not check if client is up-to-date.
        Using last known information.""";

    static final String TOKEN_REJECTED_MESSAGE = """
        The access token has been revoked.
        Click %s to get a new one.""";

    static final String TOKEN_MALFORMED_MESSAGE = """
        The stored access token is not valid.
        Click %s to get a new one.""";

    static final String GUI_STATE_FAILED_MESSAGE = "Could not load client information.";

    @FunctionalInterface
    interface GuiStarter {
        void start(Supplier<GuiState> guiState);
    }

    // Validations run after initializing the UI
    @FunctionalInterface
    interface PostInitializationAction {
        void run(GuiState guiState);
    }

    @FunctionalInterface
    interface SelectSlugAction {
        ClientStatus select(String slug);
    }

    @FunctionalInterface
    interface RepairAction {
        ClientStatus repair(String slug, Client.Status status, boolean inMemoryHashing);
    }

    @FunctionalInterface
    interface LoginAction {
        ClientStatus login(String username, String password);
    }

    @FunctionalInterface
    interface LogoutAction {
        ClientStatus logout(String slug);
    }

    @FunctionalInterface
    interface PlayAction {
        Process run(RunnerOptions options);
    }

    private final ConfigDbProvider configDbProvider;
    private final SettingsStore settingsStore;
    private final CredentialsHandler credentialsHandler;
    private final CacheHandler cacheHandler;

    private final GuiStarter guiStarter;
    private final PostInitializationAction postInitAction;
    private final Runnable cacheCleanupAction;

    private final PlayAction runAction;
    private final RepairAction repairAction;
    private final LoginAction loginAction;
    private final LogoutAction logoutAction;
    private final SelectSlugAction selectSlugAction;

    private final ApiConnector apiConnector;
    private final TokenSupplier tokenSupplier;

    private JFrame frame;
    private SlugSelectorPanel slugSelector;
    private NewReleaseBar newReleaseBar;

    public GuiCommand() {
        this(new ConfigDbLocator());
    }

    // NOTE: we wrap logic in Actions to keep ConfigDB handling here
    // Test-only constructor. Do not call it from production code.
    GuiCommand(Supplier<Path> configDbLocator) {
        this.configDbProvider = new ConfigDbProvider(configDbLocator);
        final Supplier<ConfigDb> configDbSupplier = configDbProvider::get;
        this.settingsStore = new ConfigDbSettingsStore(configDbProvider);
        this.credentialsHandler = new CredentialsHandler(settingsStore);
        this.cacheHandler = new CacheHandler(settingsStore, Environment.getDownloadsLocation());
        this.repairAction = (slug, status, inMemoryHashing) -> repairClient(configDbSupplier, slug, status, inMemoryHashing);
        this.runAction = new DetachedPlayRunner(configDbSupplier);
        this.loginAction = (username, password) -> login(configDbSupplier, username, password);
        this.logoutAction = slug -> logout(configDbSupplier, slug);
        this.selectSlugAction = slug -> storeSlug(configDbSupplier, slug);
        this.guiStarter = this::startSwingInterface;
        this.postInitAction = this::postInitializeSwing;
        this.cacheCleanupAction = () -> startCacheCleanup(configDbSupplier, cacheHandler);

        this.apiConnector = Factories.apiConnector(API_BASE_URL);
        this.tokenSupplier = new PopUpTwoFactorTokenSupplier(apiConnector);
    }

    @Override
    public void run(Arguments args) {
        final DevFlags devFlags = DevFlags.parse(args);
        final String apiEndpoint = devFlags.enabled() ? devFlags.apiEndpoint() : API_BASE_URL;

        initialize();
        UncaughtErrorHandler.install();
        // The window listener closes the Config DB on a normal close. This is for other cases.
        Runtime.getRuntime().addShutdownHook(new Thread(configDbProvider::close, "config-db-close"));
        guiStarter.start(() -> {
            try (ConfigDb configDb = configDbProvider.get()) {
                return initGuiState(
                    configDb,
                    apiEndpoint,
                    Factories.releaseChecker(),
                    settingsStore,
                    message -> SwingUtilities.invokeLater(() -> MessageDialog.showWarningMessageDialogSync(message))
                );
            } finally {
                // Starts after the GUI state is read
                initCacheAndStartCleanup(cacheHandler, cacheCleanupAction);
            }
        });
    }

    @Override
    public String name() {
        return "gui";
    }

    @Override
    public String description() {
        return "Opens a simple Swing interface";
    }

    @Override
    public String help() {
        return """
            %s
            
            Usage:
              sweet %s
            
            Options:
              --debug  Enables debug messages
              --help   Shows this help
            """.formatted(description(), name());
    }

    // Commands should not initialize in constructor because debug is configured after it
    private static void initialize() {
        logger.debug("Runtime: native_image:={},windows={}", NATIVE_IMAGE, OS.isWindows());
        VersionDetails versionDetails = Environment.versionDetails();
        logger.info("Launcher version: {} ({})", versionDetails.version(), versionDetails.gitSha());
        if (NATIVE_IMAGE) {
            System.setProperty("java.home", "");
            if (OS.isWindows()) {
                final Path fontconfig = getWorkDir().resolve(FONTCONFIG_PROTON).toAbsolutePath();
                if (!fontconfig.toFile().exists()) {
                    ProcessUtils.panic(FONTCONFIG_PROTON + " not found");
                }
                logger.debug("Setting sun.awt.fontconfig: {}", fontconfig);
                System.setProperty("sun.awt.fontconfig", fontconfig.toString());
            }
        } else {
            final Path fontconfig = installClasspathResource("distribution/" + FONTCONFIG_PROTON);
            logger.debug("Installing fontconfig into: {}", fontconfig);
            System.setProperty("sun.awt.fontconfig", fontconfig.toString());
        }
    }

    private void startSwingInterface(Supplier<GuiState> guiStateSupplier) {
        try {
            SwingUtilities.invokeAndWait(() -> {
                float uiScaling = readUiScaling(settingsStore);

                // For popup windows
                UIManager.put("OptionPane.messageFont", new Font("Dialog", Font.PLAIN, 18));
                UIManager.put("OptionPane.buttonFont", new Font("Dialog", Font.PLAIN, 15));
                GuiComponents.scaleUi(uiScaling);

                this.frame = new JFrame("Sweet GUI");

                final var optionsPanel = new OptionsPanel(frame, settingsStore, credentialsHandler, cacheHandler);
                this.slugSelector = new SlugSelectorPanel(selectSlugAction, uiScaling);
                final var clientPanel = new ClientPanel(frame, loginAction, logoutAction, repairAction, () -> optionsPanel.useInMemoryHashing(), settingsStore, credentialsHandler, slugSelector, uiScaling);
                final var playPanel = new PlayPanel(runAction, () -> optionsPanel.getRunnerOptions(slugSelector.getSelectedSlug()), uiScaling);

                final MainTabs tabs = new MainTabs(settingsStore, clientPanel, optionsPanel);
                this.newReleaseBar = new NewReleaseBar(uiScaling);

                frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
                frame.addWindowListener(configDbCloser(configDbProvider));
                Container contentPane = frame.getContentPane();
                contentPane.setLayout(new BoxLayout(contentPane, BoxLayout.Y_AXIS));
                contentPane.add(tabs);
                contentPane.add(playPanel);
                contentPane.add(newReleaseBar);

                frame.setResizable(false);
                frame.pack();
                frame.setLocationRelativeTo(null);
                frame.setVisible(true);

                // Prevent UI locking for some seconds
                CompletableFuture
                    .supplyAsync(() -> guiStateSupplier.get())
                    .whenComplete((guiState, error) -> SwingUtilities.invokeLater(() -> {
                        if (error != null) {

                            handleGuiStateFailure(error, MessageDialog::showErrorMessageDialogSync);
                            return;
                        }
                        postInitAction.run(guiState);
                    }));
            });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while starting the GUI", e);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException("Failed to start the GUI", e.getCause());
        }
    }

    // Without a refresh, all buttons stay disabled. An empty client status enables Login.
    static void handleGuiStateFailure(Throwable error, Consumer<String> errorDialog) {
        logger.error(GUI_STATE_FAILED_MESSAGE, error);
        ClientEventHandler.getInstance().refresh(new ClientStatus(null, false, null));
        errorDialog.accept(GUI_STATE_FAILED_MESSAGE);
    }

    private void postInitializeSwing(GuiState guiState) {
        if (guiState.clientStatus().client() == null) {
            logger.debug("No client found in config db");
        }
        // TODO We should make SlugSelectorPanel implement Refreshable, but that
        //   requires a new concept that has the information of the Client and the Slugs.
        slugSelector.setItems(guiState.slugs(), guiState.selectedSlug());
        ClientEventHandler.getInstance().refresh(guiState.clientStatus());
        if (guiState.newRelease() != null) {
            newReleaseBar.showRelease(guiState.newRelease());
        }
    }

    void close() {
        frame.dispatchEvent(new WindowEvent(frame, WindowEvent.WINDOW_CLOSING));
    }

    // Background tasks can still use the Config DB after the window closes, thus it closes when idle
    static WindowListener configDbCloser(ConfigDbProvider configDbProvider) {
        return new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                configDbProvider.closeWhenIdle();
            }
        };
    }

    private ClientStatus repairClient(Supplier<ConfigDb> configDbSupplier, String slug, Client.Status status, boolean inMemoryHashing) {
        try (ConfigDb configDb = configDbSupplier.get()) {

            final InstallerOptions options = InstallerOptions.forRepair(slug, inMemoryHashing);

            new ClientInstaller(configDb, apiConnector)
                .install(options, getWorkDir(), status, tokenSupplier);

            return buildClientStatus(configDb, slug);
        }
    }

    private ClientStatus login(Supplier<ConfigDb> configDbSupplier, String username, String password) {
        try (ConfigDb configDb = configDbSupplier.get()) {

            new LoginService(configDb, apiConnector)
                .login(username, password, getWorkDir(), tokenSupplier);

            // Login can add new slugs. Read them from DB to keep slugs that the server does not return.
            // We keep the files locally, so we want to make the user aware of that.
            // TODO feature to delete slugs
            final GuiState guiState = loadGuiState(configDb, slugSelector.getSelectedSlug());
            slugSelector.setItems(guiState.slugs(), guiState.selectedSlug());
            return guiState.clientStatus();
        }
    }

    // Consumer only for tests
    static GuiState initGuiState(ConfigDb configDb, String apiEndpoint, ReleaseChecker releaseChecker,
                                 SettingsStore settingsStore, Consumer<String> onWarning) {
        // Before the version check, so that an API error does not hide this warning
        final List<String> malformedTokenSlugs = ClientStatus.findMalformedTokens(configDb);
        if (!malformedTokenSlugs.isEmpty()) {
            logger.info("Malformed tokens for slugs: {}", malformedTokenSlugs);
            onWarning.accept(TOKEN_MALFORMED_MESSAGE.formatted(loginButtonText(settingsStore)));
        }
        try {
            ClientStatus.updateVersions(configDb, apiEndpoint);
        } catch (ReauthenticationRequiredException e) {
            logger.info("Token rejected by the server: {}", e.getMessage());
            onWarning.accept(TOKEN_REJECTED_MESSAGE.formatted(loginButtonText(settingsStore)));
        } catch (RuntimeException e) {
            logger.info("Could not validate client versions: {}", e.getMessage());
            onWarning.accept(VERSION_CHECK_FAILED_MESSAGE);
        }
        return guiStateBuilder(configDb, configDb.getSettings(SELECTED_SLUG_KEY))
            .newRelease(releaseChecker.findNewRelease(settingsStore).orElse(null))
            .build();
    }

    // Same condition that the GUI uses to select the button label
    private static String loginButtonText(SettingsStore settingsStore) {
        return new CredentialsHandler(settingsStore).isStoreCredentials() ? "Refresh" : "Login";
    }

    // "First start" is a start where the auto-clear option is not in the Config DB. For example:
    // - the first start after an update to a Sweet version with this feature
    // - the first start with a new Config DB
    // On the first start, it only sets the default options and does not delete files.
    // The cleanup starts on the next start. If the user changes the option before
    // the next start, the next start uses the value of the user.
    static void initCacheAndStartCleanup(CacheHandler cacheHandler, Runnable cacheCleanupAction) {
        final boolean firstStart = cacheHandler.initDefaults();
        if (firstStart) {
            logger.debug("Cache auto-clear starts on the next start");
            return;
        }
        cacheCleanupAction.run();
    }

    static CompletableFuture<CacheCleaner.Result> startCacheCleanup(Supplier<ConfigDb> configDbSupplier, CacheHandler cacheHandler) {
        return CompletableFuture
            .supplyAsync(() -> {
                final List<Path> clientPaths;
                try (ConfigDb configDb = configDbSupplier.get()) {
                    clientPaths = configDb.getClients().stream().map(Client::path).toList();
                }
                return new CacheCleaner(cacheHandler).clean(clientPaths);
            })
            .whenComplete((result, error) -> {
                if (error != null) {
                    logger.warn("Cache auto-clear failed: {}", error.getMessage());
                } else if (result.deletedFiles() > 0) {
                    SwingUtilities.invokeLater(() -> ClientEventHandler.getInstance().cacheCleared());
                }
            });
    }

    static GuiState loadGuiState(ConfigDb configDb, String slug) {
        return guiStateBuilder(configDb, slug).build();
    }

    private static GuiState.Builder guiStateBuilder(ConfigDb configDb, String slug) {
        final List<String> slugs = configDb.getClients().stream().map(Client::slug).toList();
        final String selectedSlug = SlugSelection.select(slugs, slug);
        final ClientStatus clientStatus = selectedSlug == null
            ? new ClientStatus(null, false, null)
            : ClientStatus.read(configDb, selectedSlug);
        return GuiState.builder()
            .slugs(slugs)
            .clientStatus(clientStatus);
    }

    static ClientStatus storeSlug(Supplier<ConfigDb> configDbSupplier, String slug) {
        try (ConfigDb configDb = configDbSupplier.get()) {
            configDb.putSettings(SELECTED_SLUG_KEY, slug);
            return loadGuiState(configDb, slug).clientStatus();
        }
    }

    /**
     * Returns data with the most up-to-date information from DB.
     */
    private static ClientStatus buildClientStatus(ConfigDb configDb, String slug) {
        JwtParser.JwtClaims claims = JwtParser.parse(configDb.getTokens(slug).get(0).token());
        return new ClientStatus(configDb.getClient(slug), true, claims.expirationTime());
    }

    static ClientStatus logout(Supplier<ConfigDb> configDbSupplier, String slug) {
        try (ConfigDb configDb = configDbSupplier.get()) {
            configDb.deleteTokens(slug);
            return ClientStatus.read(configDb, slug);
        }
    }

    static class DetachedPlayRunner implements PlayAction {

        private static final long EARLY_EXIT_SECONDS = 3;

        private final Supplier<ConfigDb> configDbSupplier;

        DetachedPlayRunner(Supplier<ConfigDb> configDbSupplier) {
            this.configDbSupplier = configDbSupplier;
        }

        @Override
        public Process run(RunnerOptions options) {
            try (ConfigDb configDb = configDbSupplier.get()) {
                final ClientRunner.ClientRuntime runtime = new ClientRunner(configDb).runDetached(options);
                watchEarlyExit(runtime);
                return runtime.process();
            }
        }

        private static void watchEarlyExit(ClientRunner.ClientRuntime launch) {
            Thread.ofVirtual().name("game-start-watch").start(() -> {
                try {
                    final Process process = launch.process();
                    if (process.waitFor(EARLY_EXIT_SECONDS, TimeUnit.SECONDS) && process.exitValue() != 0) {
                        String errorMsg = "Game client stopped with exit code %d. See the log: %s"
                            .formatted(process.exitValue(), launch.logFile());
                        throw new IllegalStateException(errorMsg);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }

    }

}
