package org.mnm.gui;

import javax.swing.JFrame;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import org.mnm.cache.CacheHandler;
import org.mnm.config.Client;
import org.mnm.config.SettingsStore;

import static org.assertj.core.api.Assertions.assertThat;

class MainTabsTest {

    private static final Path UNUSED_DOWNLOADS = Path.of("build", "unused-downloads");

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void shouldCreateTabbedPanelWithMainAndOptionsTabs() {
        SettingsStore settingsStore = new SettingsStore() {
            @Override
            public String get(String key) {
                return null;
            }

            @Override
            public void put(String key, String value) {
            }

            @Override
            public void delete(String key) {
            }
        };

        JFrame root = new JFrame();
        CredentialsHandler credentialsHandler = new CredentialsHandler(settingsStore);
        ClientPanel clientPanel = new ClientPanel(root,
            new GuiCommand.LoginAction() {
                @Override
                public ClientStatus login(String username, String password) {
                    return null;
                }
            },
            new GuiCommand.LogoutAction() {
                @Override
                public void logout(String slug) {

                }
            },
            new GuiCommand.RepairAction() {
                @Override
                public ClientStatus repair(String slug, Client.Status status, boolean inMemoryHashing) {
                    return null;
                }
            }, () -> false, settingsStore, credentialsHandler, new SlugSelectorPanel(_ -> new ClientStatus(null, false, null), 1f), 1f);

        var tabs = new MainTabs(settingsStore, clientPanel, new OptionsPanel(null, settingsStore, credentialsHandler, new CacheHandler(settingsStore, UNUSED_DOWNLOADS)));

        assertThat(tabs).isNotNull();
    }

}
