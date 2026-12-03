package org.mnm.gui;

import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.GridLayout;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.mnm.config.Client;
import org.mnm.events.ClientEventHandler;
import org.mnm.events.LoginListener;
import org.mnm.events.Refreshable;
import org.mnm.events.RepairListener;
import org.mnm.events.RunningClientsListener;
import org.mnm.tools.CommandNotFound;

import static org.mnm.config.Client.Status.INSTALLING;
import static org.mnm.config.Client.Status.NOT_INSTALLED;
import static org.mnm.config.Client.Status.REPAIRING;
import static org.mnm.gui.GuiComponents.setFontSize;
import static org.mnm.gui.MessageDialog.showErrorMessageDialogSync;
import static org.mnm.gui.Style.ACTION_BUTTON_FONT_SIZE;
import static org.mnm.gui.Style.SCALE;
import static org.mnm.tools.StringUtils.isEmpty;

class ClientButtonsPanel extends JPanel
    implements LoginListener, RepairListener, Refreshable, RunningClientsListener {

    private static final Logger logger = LoggerFactory.getLogger(ClientButtonsPanel.class);

    private final JButton install;
    private final JButton repair;

    private final JButton login;
    private final JButton logout;
    private final CredentialsHandler credentialsHandler;
    private final Supplier<String> selectedSlug;
    // Store the original one to avoid size changes when uses modifies values before restart
    private final float uiScaling;

    // Repair must not run while the game of the client runs
    private final Set<String> runningSlugs = new HashSet<>();

    private ClientStatus clientStatus;
    private boolean refreshToken = false;

    public ClientButtonsPanel(
        JFrame mainWindow,
        GuiCommand.LoginAction loginAction,
        GuiCommand.LogoutAction logoutAction,
        GuiCommand.RepairAction repairAction, BooleanSupplier inMemoryHashing,
        CredentialsHandler credentialsHandler,
        Supplier<String> selectedSlug,
        float uiScaling) {

        super(new GridLayout(1, 2, SCALE, 0));

        install = createButton("Install", uiScaling);
        repair = createButton("Repair", uiScaling);
        login = createButton("Refresh", uiScaling);
        logout = createButton("Logout", uiScaling);
        this.credentialsHandler = credentialsHandler;
        this.selectedSlug = selectedSlug;

        this.uiScaling = uiScaling;

        this.add(login);
        this.add(install);
        this.add(repair);
        this.add(logout);

        this.login.addActionListener(e -> handleLogin(mainWindow, loginAction));
        this.logout.addActionListener(e -> handleLogout(logoutAction));
        this.install.addActionListener(e -> handleInstall(mainWindow, repairAction, inMemoryHashing));
        this.repair.addActionListener(e -> handleRepair(mainWindow, repairAction, inMemoryHashing));

        ClientEventHandler.getInstance().register(this);
    }

    private static JButton createButton(String text, float uiScaling) {
        JButton button = new JButton(text);
        setFontSize(button, ACTION_BUTTON_FONT_SIZE * uiScaling);
        button.setEnabled(false);
        return button;
    }

    @Override
    public void repairStart() {
        install.setEnabled(false);
        repair.setEnabled(false);
        logout.setEnabled(false);
    }

    @Override
    public void repairDone(ClientStatus client) {
        refresh(client);
    }

    @Override
    public void loginStart() {
        login.setEnabled(false);
    }

    @Override
    public void loginDone(ClientStatus client) {
        refresh(client);
    }

    @Override
    public void logoutDone(ClientStatus client) {
        refresh(client);
    }

    @Override
    public void clientStarted(String slug) {
        runningSlugs.add(slug);
        if (slug.equals(selectedSlug.get())) {
            refresh(clientStatus);
        }
    }

    @Override
    public void clientStopped(String slug) {
        runningSlugs.remove(slug);
        if (slug.equals(selectedSlug.get())) {
            refresh(clientStatus);
        }
    }

    @Override
    public void refresh(ClientStatus client) {
        this.clientStatus = client;

        boolean hasClient = client != null && client.client() != null;
        boolean validToken = hasClient && client.validToken();
        boolean toInstall = hasClient && (client.statusIs(NOT_INSTALLED) || client.client().status().isInProgress());
        install.setEnabled(validToken && toInstall);
        final boolean running = hasClient && runningSlugs.contains(client.client().slug());
        repair.setEnabled(validToken && !toInstall && !running);

        refreshToken = credentialsHandler.isStoreCredentials();
        // With a valid token, "Refresh" is disabled while the client runs. Without it, the button stays enabled to get a new token.
        login.setEnabled((refreshToken && !running) || !validToken);
        setLoginText(refreshToken ? "Refresh" : "Login");
        setToolTip(refreshToken ? "Regenerate token with stored credentials" : "Obtain a new token");
        logout.setEnabled(validToken);
    }

    private void setLoginText(String text) {
        if (!text.equals(login.getText())) {
            login.setText(text);
        }
    }

    private void setToolTip(String text) {
        if (!text.equals(login.getToolTipText())) {
            login.setToolTipText(text);
        }
    }

    private void handleLogin(JFrame parent, GuiCommand.LoginAction loginAction) {
        ClientEventHandler eventHandler = ClientEventHandler.getInstance();

        eventHandler.loginStart();

        try {
            if (refreshToken) {
                final ClientStatus client = loginAction.login(credentialsHandler.getEmail(), credentialsHandler.getPassword());
                eventHandler.loginDone(client);
            } else {
                final CredentialsPanel credentialsPanel = new CredentialsPanel(credentialsHandler);
                final int result = credentialsPanel.show(parent);
                if (result == JOptionPane.OK_OPTION && !isEmpty(credentialsPanel.getUsername()) && !isEmpty(credentialsPanel.getPassword())) {
                    final ClientStatus client = loginAction.login(credentialsPanel.getUsername(), credentialsPanel.getPassword());
                    credentialsPanel.storeCredentials();
                    eventHandler.loginDone(client);
                }
            }
        } catch (Exception e) {
            if (!(e instanceof CancelException)) {
                logger.error("", e);
                showErrorMessageDialogSync("Error: " + e.getMessage());
                eventHandler.refresh(clientStatus);
            } else {
                logger.debug("Cancel detected: {}", e.getMessage());
            }
        }

        eventHandler.refresh(clientStatus);
    }

    private void handleInstall(JFrame mainWindow, GuiCommand.RepairAction installAction, BooleanSupplier inMemoryHashing) {
        runRepair(mainWindow, installAction, inMemoryHashing, INSTALLING, "Installation completed");
    }

    private void handleRepair(JFrame mainWindow, GuiCommand.RepairAction repairAction, BooleanSupplier inMemoryHashing) {
        runRepair(mainWindow, repairAction, inMemoryHashing, REPAIRING, "Repair completed");
    }

    private void runRepair(JFrame mainWindow, GuiCommand.RepairAction repairAction, BooleanSupplier inMemoryHashing, Client.Status status, String completedMessage) {
        ClientEventHandler.getInstance().repairStart();
        ProgressBarWindow progressWindow;
        if (status == REPAIRING) {
            progressWindow = new ProgressBarWindow(mainWindow, "Checking installation", "Downloading", "Patching", uiScaling);
        } else {
            progressWindow = new ProgressBarWindow(mainWindow, "Preparing files", "Downloading", "Extracting", uiScaling);
        }

        progressWindow.resetProgress();

        // Read in the Swing thread, the modal progress window blocks selection changes during repair
        final String slug = selectedSlug.get();
        CompletableFuture
            .supplyAsync(() -> {
                ClientStatus repair1 = repairAction.repair(slug, status, inMemoryHashing.getAsBoolean());
                return new Tuple(repair1, progressWindow);
            })
            .whenComplete((tuple, error) -> SwingUtilities.invokeLater(() -> {
                logger.debug("", error);
                Throwable candidate = findKnownException(error);
                if (candidate == null) {
                    ClientEventHandler.getInstance().repairDone(tuple.clientStatus());
                } else {
                    if (candidate instanceof CommandNotFound) {
                        MessageDialog.showErrorMessageDialogSync("""
                            Required tool not found: %s.
                            Try setting "In-memory hashing" in options. 
                            """.formatted(candidate.getMessage()));
                    } else {
                        MessageDialog.showErrorMessageDialogSync("Error: " + error.getMessage());
                    }
                    ClientEventHandler.getInstance().repairDone(clientStatus);
                    progressWindow.close();
                }
            }));

        progressWindow.setVisible(true);
    }

    private Throwable findKnownException(Throwable error) {
        Throwable cause = error;
        while (cause != null) {
            if (cause instanceof CommandNotFound) {
                return cause;
            }
            cause = cause.getCause();
        }
        return error;
    }

    record Tuple(ClientStatus clientStatus, ProgressBarWindow dialog) {
    }

    private void handleLogout(GuiCommand.LogoutAction logoutAction) {
        final ClientStatus client = logoutAction.logout(selectedSlug.get());
        ClientEventHandler.getInstance().logoutDone(client);
    }

}
