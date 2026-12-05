package org.mnm.gui;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import org.mnm.cache.CacheHandler;
import org.mnm.config.Client;
import org.mnm.config.ConfigDbSettingsStore;
import org.mnm.config.SettingsStore;
import org.mnm.events.ClientEventHandler;
import org.mnm.tools.FileUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mnm.config.SettingsStore.DEBUG_KEY;
import static org.mnm.config.SettingsStore.IN_MEMORY_HASHING_KEY;
import static org.mnm.config.SettingsStore.OPTIONS_FONT_SCALING_KEY;
import static org.mnm.config.SettingsStore.SKIP_UI_WARNINGS;
import static org.mnm.gui.InMemorySettingsStore.CACHE_AUTO_CLEAR_KEY;
import static org.mnm.gui.InMemorySettingsStore.CACHE_RETENTION_DAYS_KEY;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;

class GeneralOptionsPanelTest {

    @TempDir
    Path globalDir;

    @AfterEach
    void clearListeners() {
        ClientEventHandler.getInstance().clear();
    }

    @Test
    void shouldShowLoginWhenStoredCredentialsAreDeletedAfterLogout() {
        ClientEventHandler.getInstance().clear();
        InMemorySettingsStore settings = new InMemorySettingsStore(Map.of());
        CredentialsHandler credentialsHandler = new CredentialsHandler(settings);
        credentialsHandler.saveStoreCredentials(true);
        GeneralOptionsPanel optionsPanel = new GeneralOptionsPanel(settings, credentialsHandler, new CacheHandler(settings, globalDir.resolve("downloads")), new JPanel());
        Client client = new Client("test", "1.0.0", Client.Status.UPDATED, globalDir);
        ClientButtonsPanel buttonsPanel = new ClientButtonsPanel(null, null, _ -> new ClientStatus(client, false, null), null, null, credentialsHandler, () -> "test", 1f);
        JButton login = (JButton) ReflectionTestTools.get(buttonsPanel, "login");
        JButton logout = (JButton) ReflectionTestTools.get(buttonsPanel, "logout");
        ClientEventHandler.getInstance().refresh(new ClientStatus(client, true, null));

        logout.doClick();
        try (MockedStatic<ConfirmationDialog> dialogMock = Mockito.mockStatic(ConfirmationDialog.class)) {
            dialogMock.when(() -> ConfirmationDialog.showConfirmationDialog(any(), anyString(), anyString()))
                .thenReturn(JOptionPane.OK_OPTION);
            option(optionsPanel, "storeCredentials").doClick();
        }

        assertThat(login.isEnabled()).isTrue();
        assertThat(login.getText()).isEqualTo("Login");
        assertThat(logout.isEnabled()).isFalse();
    }

    @Test
    void shouldKeepClientStatusAndNotReadCacheOnLogout(@TempDir Path tempDir) throws IOException {
        GeneralOptionsPanel panel = panel(new InMemorySettingsStore(Map.of()));
        Client client = new Client("test", "1.0.0", Client.Status.UPDATED, tempDir);
        panel.refresh(new ClientStatus(client, true, null));
        Path downloadsPath = Files.createDirectories(globalDir.resolve("downloads"));
        Files.writeString(downloadsPath.resolve("cache"), "cache");

        panel.logoutDone(new ClientStatus(client, false, null));

        assertThat(ReflectionTestTools.get(panel, "clientStatus")).isEqualTo(new ClientStatus(client, false, null));
        assertThat(button(panel, "clearCache").getText()).isEqualTo("Clear cache (empty)");
    }

    @Test
    void shouldKeepClientStatusAndNotReadCacheOnLogin(@TempDir Path tempDir) throws IOException {
        GeneralOptionsPanel panel = panel(new InMemorySettingsStore(Map.of()));
        Client client = new Client("test", "1.0.0", Client.Status.UPDATED, tempDir);
        panel.refresh(new ClientStatus(client, false, null));
        Path downloadsPath = Files.createDirectories(globalDir.resolve("downloads"));
        Files.writeString(downloadsPath.resolve("cache"), "cache");

        panel.loginDone(new ClientStatus(client, true, null));

        assertThat(ReflectionTestTools.get(panel, "clientStatus")).isEqualTo(new ClientStatus(client, true, null));
        assertThat(button(panel, "clearCache").getText()).isEqualTo("Clear cache (empty)");
    }

    @Test
    void shouldRestorePersistedOptions() {
        InMemorySettingsStore settings = new InMemorySettingsStore(Map.of(
            DEBUG_KEY, "true",
            IN_MEMORY_HASHING_KEY, "false",
            SKIP_UI_WARNINGS, "true"));

        GeneralOptionsPanel panel = panel(settings);

        assertThat(option(panel, "debugOption").isSelected()).isTrue();
        assertThat(option(panel, "inMemoryHashingOption").isSelected()).isFalse();
    }

    @Test
    void shouldPersistModifiedDebugAndHashingOptions() {
        InMemorySettingsStore settings = new InMemorySettingsStore(Map.of());
        GeneralOptionsPanel panel = panel(settings);

        option(panel, "debugOption").doClick();
        option(panel, "inMemoryHashingOption").doClick();

        assertThat(settings.get(DEBUG_KEY)).isEqualTo("true");
        assertThat(settings.get(IN_MEMORY_HASHING_KEY)).isEqualTo("false");
    }

    @ParameterizedTest
    @CsvSource({
        "debugOption, " + DEBUG_KEY,
        "inMemoryHashingOption, " + IN_MEMORY_HASHING_KEY
    })
    void shouldWriteCheckboxSettingOnlyOneTimePerClick(String fieldName, String settingKey) {
        List<String> writtenKeys = new ArrayList<>();
        InMemorySettingsStore delegate = new InMemorySettingsStore(Map.of());
        SettingsStore settings = new SettingsStore() {
            @Override
            public String get(String key) {
                return delegate.get(key);
            }

            @Override
            public void put(String key, String value) {
                writtenKeys.add(key);
                delegate.put(key, value);
            }

            @Override
            public void delete(String key) {
                delegate.delete(key);
            }
        };
        GeneralOptionsPanel panel = panel(settings);
        writtenKeys.clear();

        option(panel, fieldName).doClick();

        assertThat(writtenKeys).containsExactly(settingKey);
    }

    @Test
    void shouldRestoreModifiedOptionsFromConfigDatabase(@TempDir Path tempDir) {
        Path database = tempDir.resolve("config.db");
        SettingsStore settings = new ConfigDbSettingsStore(() -> database);
        GeneralOptionsPanel panel = panel(settings);

        option(panel, "debugOption").doClick();
        option(panel, "inMemoryHashingOption").doClick();

        GeneralOptionsPanel restoredPanel = panel(settings);
        assertThat(option(restoredPanel, "debugOption").isSelected()).isTrue();
        assertThat(option(restoredPanel, "inMemoryHashingOption").isSelected()).isFalse();
    }

    @Test
    void shouldDisableClearCacheWhenNoClientIsAvailable() {
        GeneralOptionsPanel panel = panel(new InMemorySettingsStore(Map.of()));

        panel.refresh(null);

        JButton clearCacheButton = button(panel, "clearCache");
        assertThat(clearCacheButton.isEnabled()).isFalse();
        assertThat(clearCacheButton.getText()).isEqualTo("Clear cache (empty)");
    }

    @Test
    void shouldEnableClearCacheAndShowDownloadSizeWhenCacheContainsFiles(@TempDir Path tempDir) throws IOException {
        InMemorySettingsStore settings = new InMemorySettingsStore(Map.of(SKIP_UI_WARNINGS, "true"));
        CredentialsHandler credentialsHandler = new CredentialsHandler(settings);
        credentialsHandler.saveStoreCredentials(true);
        GeneralOptionsPanel panel = new GeneralOptionsPanel(settings, credentialsHandler, new CacheHandler(settings, globalDir.resolve("downloads")), new JPanel());
        Path downloadsPath = Files.createDirectories(globalDir.resolve("downloads"));
        Files.writeString(downloadsPath.resolve("cache"), "cache");
        Client client = new Client("test", "1.0.0", Client.Status.UPDATED, tempDir);

        panel.refresh(new ClientStatus(client, false, null));

        JButton clearCacheButton = button(panel, "clearCache");
        assertThat(clearCacheButton.isEnabled()).isTrue();
        assertThat(clearCacheButton.getText()).isEqualTo("Clear cache (5 B)");
        assertThat(option(panel, "storeCredentials").isEnabled()).isTrue();
    }

    @Test
    void shouldUpdateOnlyClearCacheButtonWhenCacheIsCleared(@TempDir Path tempDir) throws IOException {
        InMemorySettingsStore settings = new InMemorySettingsStore(Map.of(SKIP_UI_WARNINGS, "true"));
        CredentialsHandler credentialsHandler = new CredentialsHandler(settings);
        credentialsHandler.saveStoreCredentials(true);
        GeneralOptionsPanel panel = new GeneralOptionsPanel(settings, credentialsHandler, new CacheHandler(settings, globalDir.resolve("downloads")), new JPanel());
        Path downloadsPath = Files.createDirectories(globalDir.resolve("downloads"));
        Files.writeString(downloadsPath.resolve("cache"), "cache");
        panel.refresh(new ClientStatus(new Client("test", "1.0.0", Client.Status.UPDATED, tempDir), false, null));
        assertThat(option(panel, "storeCredentials").isEnabled()).isTrue();

        credentialsHandler.saveStoreCredentials(false);
        Files.delete(downloadsPath.resolve("cache"));
        panel.cacheCleared();

        assertThat(button(panel, "clearCache").getText()).isEqualTo("Clear cache (empty)");
        assertThat(button(panel, "clearCache").isEnabled()).isFalse();
        assertThat(option(panel, "storeCredentials").isEnabled()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldShowStoreCredentialsCheckboxAccordingToStoredSetting(boolean stored) {
        InMemorySettingsStore settings = new InMemorySettingsStore(Map.of());
        CredentialsHandler credentialsHandler = new CredentialsHandler(settings);
        credentialsHandler.saveStoreCredentials(stored);

        GeneralOptionsPanel panel = new GeneralOptionsPanel(settings, credentialsHandler, new CacheHandler(settings, globalDir.resolve("downloads")), new JPanel());

        JCheckBox checkbox = option(panel, "storeCredentials");
        assertThat(checkbox.getText()).isEqualTo("Remember login information");
        assertThat(checkbox.isSelected()).isEqualTo(stored);
        assertThat(checkbox.isEnabled()).isEqualTo(stored);
    }

    @ParameterizedTest
    @CsvSource({
        "0, false",
        "2, true"
    })
    void shouldDeleteCredentialsOnlyWhenUserConfirmsAfterClickingStoreCredentialsCheckbox(int dialogResult, boolean expectedStored) {
        InMemorySettingsStore settings = new InMemorySettingsStore(Map.of());
        CredentialsHandler credentialsHandler = new CredentialsHandler(settings);
        credentialsHandler.saveStoreCredentials(true);
        GeneralOptionsPanel panel = new GeneralOptionsPanel(settings, credentialsHandler, new CacheHandler(settings, globalDir.resolve("downloads")), new JPanel());
        JCheckBox checkbox = option(panel, "storeCredentials");

        try (MockedStatic<ConfirmationDialog> dialogMock = Mockito.mockStatic(ConfirmationDialog.class)) {
            dialogMock.when(() -> ConfirmationDialog.showConfirmationDialog(any(), anyString(), anyString()))
                .thenReturn(dialogResult);

            checkbox.doClick();
        }

        assertThat(credentialsHandler.isStoreCredentials()).isEqualTo(expectedStored);
        assertThat(checkbox.isSelected()).isEqualTo(expectedStored);
        assertThat(checkbox.isEnabled()).isEqualTo(expectedStored);
    }

    @Test
    void shouldClearCache(@TempDir Path tempDir) throws IOException {
        GeneralOptionsPanel panel = panelWithCache(tempDir);
        JButton clearCacheButton = button(panel, "clearCache");

        try (MockedStatic<ConfirmationDialog> dialogMock = Mockito.mockStatic(ConfirmationDialog.class)) {
            dialogMock.when(() -> ConfirmationDialog.showConfirmationDialog(any(), anyString(), anyString()))
                .thenReturn(JOptionPane.OK_OPTION);

            clearCacheButton.doClick();
        }

        assertThat(globalDir.resolve("downloads").resolve("cache")).doesNotExist();
        assertThat(clearCacheButton.isEnabled()).isFalse();
        assertThat(clearCacheButton.getText()).isEqualTo("Clear cache (empty)");
    }

    @Test
    void shouldDeleteManifestFilesWhenClearCache(@TempDir Path tempDir) throws IOException {
        GeneralOptionsPanel panel = panelWithCache(tempDir);
        Path manifest = globalDir.resolve("downloads").resolve("65ab2c20cf879a5a25ea4212df4f6774ef96774e.manifest");
        Files.writeString(manifest, "manifest");
        JButton clearCacheButton = button(panel, "clearCache");

        try (MockedStatic<ConfirmationDialog> dialogMock = Mockito.mockStatic(ConfirmationDialog.class)) {
            dialogMock.when(() -> ConfirmationDialog.showConfirmationDialog(any(), anyString(), anyString()))
                .thenReturn(JOptionPane.OK_OPTION);

            clearCacheButton.doClick();
        }

        assertThat(manifest).doesNotExist();
        assertThat(clearCacheButton.getText()).isEqualTo("Clear cache (empty)");
    }

    @Test
    void shouldThrowErrorAndRefreshWhenClearCacheFails(@TempDir Path tempDir) throws IOException {
        GeneralOptionsPanel panel = panelWithCache(tempDir);
        JButton clearCacheButton = button(panel, "clearCache");

        try (MockedStatic<ConfirmationDialog> dialogMock = Mockito.mockStatic(ConfirmationDialog.class);
             MockedStatic<FileUtils> fileUtilsMock = Mockito.mockStatic(FileUtils.class, Mockito.CALLS_REAL_METHODS)) {
            dialogMock.when(() -> ConfirmationDialog.showConfirmationDialog(any(), anyString(), anyString()))
                .thenReturn(JOptionPane.OK_OPTION);
            // Deletes the file and then fails, to simulate a partial delete
            fileUtilsMock.when(() -> FileUtils.deleteFolder(any())).thenAnswer(invocation -> {
                Files.delete(globalDir.resolve("downloads").resolve("cache"));
                throw new IOException("Access denied");
            });

            assertThatThrownBy(clearCacheButton::doClick)
                .isInstanceOf(UncheckedIOException.class)
                .hasMessage("Access denied");
        }

        assertThat(clearCacheButton.isEnabled()).isFalse();
        assertThat(clearCacheButton.getText()).isEqualTo("Clear cache (empty)");
    }

    @Test
    void shouldRestorePersistedCacheAutoClearOptions() {
        InMemorySettingsStore settings = new InMemorySettingsStore(Map.of(
            CACHE_AUTO_CLEAR_KEY, "false",
            CACHE_RETENTION_DAYS_KEY, "30"));

        GeneralOptionsPanel panel = panel(settings);

        assertThat(option(panel, "autoClearCacheOption").isSelected()).isFalse();
        assertThat(cacheRetentionSelector(panel).getSelectedItem()).isEqualTo(30);
        assertThat(cacheRetentionSelector(panel).isEnabled()).isFalse();
    }

    @Test
    void shouldPersistModifiedCacheAutoClearOptions() {
        InMemorySettingsStore settings = new InMemorySettingsStore(Map.of());
        GeneralOptionsPanel panel = panel(settings);
        JComboBox<Integer> selector = cacheRetentionSelector(panel);

        selector.setSelectedItem(15);
        assertThat(settings.get(CACHE_RETENTION_DAYS_KEY)).isEqualTo("15");
        selector.setSelectedItem(5);
        assertThat(settings.get(CACHE_RETENTION_DAYS_KEY)).isEqualTo("5");

        option(panel, "autoClearCacheOption").doClick();
        assertThat(settings.get(CACHE_AUTO_CLEAR_KEY)).isEqualTo("false");
        assertThat(selector.isEnabled()).isFalse();

        option(panel, "autoClearCacheOption").doClick();
        assertThat(settings.get(CACHE_AUTO_CLEAR_KEY)).isEqualTo("true");
        assertThat(selector.isEnabled()).isTrue();
    }

    @Test
    void shouldNotUpdateUIScalingWhenNotModified() {
        InMemorySettingsStore settings = new InMemorySettingsStore(Map.of());
        GeneralOptionsPanel panel = panel(settings);

        JComboBox<Integer> selector = uiScalingSelector(panel);
        assertThat(comboBoxOption(panel, "uiScalingSelector").getLabelText()).isEqualTo("Font Scaling");
        assertThat(selector.getItemCount()).isEqualTo(7);

        // 1.0 is the default
        selector.setSelectedIndex(0);
        Float firstItem = (Float) selector.getSelectedItem();
        assertThat(firstItem).isEqualTo(1.0f);
        assertThat(settings.get(OPTIONS_FONT_SCALING_KEY)).isNull();

        selector.setSelectedIndex(0);
        Float currentItem = (Float) selector.getSelectedItem();
        assertThat(currentItem).isEqualTo(1.0f);
        assertThat(settings.get(OPTIONS_FONT_SCALING_KEY)).isNull();
    }

    @Test
    void shouldUpdateAndPersistUIScaling() {
        InMemorySettingsStore settings = new InMemorySettingsStore(Map.of(SKIP_UI_WARNINGS, "true"));
        GeneralOptionsPanel panel = panel(settings);

        JComboBox<Integer> selector = uiScalingSelector(panel);
        assertThat(comboBoxOption(panel, "uiScalingSelector").getLabelText()).isEqualTo("Font Scaling");
        assertThat(selector.getItemCount()).isEqualTo(7);

        selector.setSelectedIndex(1);
        Float secondItem = (Float) selector.getSelectedItem();
        assertThat(secondItem).isEqualTo(1.5f);
        assertThat(settings.get(OPTIONS_FONT_SCALING_KEY)).isEqualTo("1.5");

        selector.setSelectedIndex(selector.getItemCount() - 1);
        Float lastItem = (Float) selector.getSelectedItem();
        assertThat(lastItem).isEqualTo(4.0f);
        assertThat(settings.get(OPTIONS_FONT_SCALING_KEY)).isEqualTo("4.0");
    }

    @Test
    void shouldApplySavedFontSizeOnlyWhenOptionsPanelIsCreated() {
        InMemorySettingsStore settings = new InMemorySettingsStore(Map.of(OPTIONS_FONT_SCALING_KEY, "16"));
        OptionsPanel optionsPanel = new OptionsPanel(null, settings, new CredentialsHandler(settings), new CacheHandler(settings, globalDir.resolve("downloads")));
        GeneralOptionsPanel generalPanel = (GeneralOptionsPanel) ReflectionTestTools.get(optionsPanel, "generalPanel");

        assertThat(generalPanel.getFont().getSize2D()).isEqualTo(12f);

        uiScalingSelector(generalPanel).setSelectedItem(20);

        assertThat(settings.get(OPTIONS_FONT_SCALING_KEY)).isEqualTo("16");
        assertThat(generalPanel.getFont().getSize2D()).isEqualTo(12f);
    }

    private GeneralOptionsPanel panel(SettingsStore settings) {
        return new GeneralOptionsPanel(settings, new CredentialsHandler(settings), new CacheHandler(settings, globalDir.resolve("downloads")), new JPanel());
    }

    private static JCheckBox option(GeneralOptionsPanel panel, String fieldName) {
        return (JCheckBox) ReflectionTestTools.get(panel, fieldName);
    }

    private GeneralOptionsPanel panelWithCache(Path tempDir) throws IOException {
        InMemorySettingsStore settings = new InMemorySettingsStore(Map.of(SKIP_UI_WARNINGS, "true"));
        GeneralOptionsPanel panel = new GeneralOptionsPanel(settings, new CredentialsHandler(settings), new CacheHandler(settings, globalDir.resolve("downloads")), new JPanel());
        Path downloadsPath = Files.createDirectories(globalDir.resolve("downloads"));
        Files.writeString(downloadsPath.resolve("cache"), "cache");
        Client client = new Client("test", "1.0.0", Client.Status.UPDATED, tempDir);
        panel.refresh(new ClientStatus(client, false, null));
        return panel;
    }

    private static JButton button(GeneralOptionsPanel panel, String fieldName) {
        return (JButton) ReflectionTestTools.get(panel, fieldName);
    }

    @SuppressWarnings("rawtypes")
    private static ComboBoxOption comboBoxOption(GeneralOptionsPanel panel, String fieldName) {
        return (ComboBoxOption) ReflectionTestTools.get(panel, fieldName);
    }

    @SuppressWarnings("unchecked")
    private static JComboBox<Integer> cacheRetentionSelector(GeneralOptionsPanel panel) {
        return comboBoxOption(panel, "cacheRetentionSelector").getComboBox();
    }

    @SuppressWarnings("unchecked")
    private static JComboBox<Integer> uiScalingSelector(GeneralOptionsPanel panel) {
        return comboBoxOption(panel, "uiScalingSelector").getComboBox();
    }

}
