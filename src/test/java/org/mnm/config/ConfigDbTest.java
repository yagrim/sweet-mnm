package org.mnm.config;

import java.io.File;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.mnm.ConfigTestDatabase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mnm.config.Client.Status.INSTALLING;
import static org.mnm.config.ConfigDbTest.Clients.testConfigDatabase;

class ConfigDbTest {

    private static final String CLIENTS_TABLE_NAME = "clients";
    private static final String TOKENS_TABLE_NAME = "tokens";
    private static final String SETTINGS_TABLE_NAME = "settings";

    @Test
    void shouldInitialize(@TempDir Path tempDir) throws SQLException {
        final Path dbFile = testConfigDatabase(tempDir);

        try (ConfigDb config = ConfigDb.open(dbFile)) {
        }

        try (var testDatabase = ConfigTestDatabase.open(dbFile)) {
            assertThat(testDatabase.getTables()).containsExactlyInAnyOrder(CLIENTS_TABLE_NAME, TOKENS_TABLE_NAME, SETTINGS_TABLE_NAME);
            testDatabase.assertThatTable(CLIENTS_TABLE_NAME).isEmpty();
            testDatabase.assertThatTable(TOKENS_TABLE_NAME).isEmpty();
            testDatabase.assertThatTable(SETTINGS_TABLE_NAME).isEmpty();
        }
    }

    @Test
    void shouldNotFailWhenOpeningMultipleTimes(@TempDir Path tempDir) throws SQLException {
        final Path dbFile = testConfigDatabase(tempDir);

        try (ConfigDb config1 = ConfigDb.open(dbFile)) {
            try (ConfigDb config2 = ConfigDb.open(dbFile)) {
                try (ConfigDb config3 = ConfigDb.open(dbFile)) {
                    assertThat(config1.getClients()).isEmpty();
                    assertThat(config2.getClients()).isEmpty();
                    assertThat(config3.getClients()).isEmpty();
                }
            }
        }

        try (var testDatabase = ConfigTestDatabase.open(dbFile)) {
            assertThat(testDatabase.getTables()).containsExactlyInAnyOrder(CLIENTS_TABLE_NAME, TOKENS_TABLE_NAME, SETTINGS_TABLE_NAME);
            testDatabase.assertThatTable(CLIENTS_TABLE_NAME).isEmpty();
            testDatabase.assertThatTable(TOKENS_TABLE_NAME).isEmpty();
            testDatabase.assertThatTable(SETTINGS_TABLE_NAME).isEmpty();
        }
    }

    @Test
    void shouldSetBusyTimeout(@TempDir Path tempDir) {
        try (ConfigDb config = ConfigDb.open(testConfigDatabase(tempDir))) {
            assertThat(config.busyTimeout()).isEqualTo(ConfigDb.BUSY_TIMEOUT_MS);
        }
    }

    @Test
    void shouldReleaseAndNotCloseSharedInstanceOnClose(@TempDir Path tempDir) {
        final List<ConfigDb> released = new ArrayList<>();
        final ConfigDb shared = ConfigDb.openShared(testConfigDatabase(tempDir), released::add);

        shared.close();

        assertThat(released).containsExactly(shared);
        assertThat(shared.getClients()).isEmpty();
        shared.closeShared();
        assertThat(catchThrowable(shared::getClients)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void shouldCloseNotSharedInstanceOnClose(@TempDir Path tempDir) {
        final ConfigDb config = ConfigDb.open(testConfigDatabase(tempDir));

        config.close();

        assertThat(catchThrowable(config::getClients)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void shouldAcceptConcurrentWritesOnSharedInstance(@TempDir Path tempDir) throws Exception {
        final int threads = 8;
        final int writesPerThread = 25;
        final ConfigDb shared = ConfigDb.openShared(testConfigDatabase(tempDir), _ -> {
        });
        final CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            final List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                final int thread = t;
                futures.add(executor.submit(() -> {
                    start.await();
                    for (int i = 0; i < writesPerThread; i++) {
                        shared.putSettings("key-" + thread + "-" + i, "value");
                        shared.getSettings("key-" + thread + "-" + i);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        }

        try (ConfigDb config = ConfigDb.open(testConfigDatabase(tempDir))) {
            for (int t = 0; t < threads; t++) {
                for (int i = 0; i < writesPerThread; i++) {
                    assertThat(config.getSettings("key-" + t + "-" + i)).isEqualTo("value");
                }
            }
        } finally {
            shared.closeShared();
        }
    }

    @Nested
    class Clients {

        @Test
        void shouldAddANewClient(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            Client client = testClient();

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                config.addClient(client);
            }

            try (var testDatabase = ConfigTestDatabase.open(dbFile)) {
                testDatabase.assertThatTable(CLIENTS_TABLE_NAME)
                    .containsClient(testClient("mnm"))
                    .hasRows(1);
            }
        }

        @Test
        void shouldAddMultipleClients(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            Client client1 = testClient("1");
            Client client2 = testClient("22");
            Client client3 = testClient("333");

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                config.addClient(client1);
                config.addClient(client2);
                config.addClient(client3);
            }

            try (var testDatabase = ConfigTestDatabase.open(dbFile)) {
                testDatabase.assertThatTable(CLIENTS_TABLE_NAME)
                    .containsClient(client1)
                    .containsClient(client2)
                    .containsClient(client3)
                    .hasRows(3);
            }
        }

        @Test
        void shouldGetClientBySlug(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);
            final String slug = "slugslug";

            Client initClient = testClient(slug);
            try (ConfigDb config = ConfigDb.open(dbFile)) {
                config.addClient(initClient);

                Client client = config.getClient(slug);
                assertThat(client).isEqualTo(initClient);
            }
        }

        @Test
        void shouldGetAllClients(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                config.addClient(testClient("slug_1"));
                config.addClient(testClient("slug_2"));
                config.addClient(testClient("slug_3"));

                List<Client> clients = config.getClients();
                assertThat(clients)
                    .containsExactlyInAnyOrder(testClient("slug_1"), testClient("slug_2"), testClient("slug_3"))
                    .hasSize(3);
            }
        }

        @Test
        void shouldReturnNullWhenClientBySlug(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                Client client = config.getClient("slugslug");
                assertThat(client).isNull();
            }
        }

        @Test
        void shouldUpdateClient(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);
            final String slug = "mnm";

            Client initClient = testClient(slug);
            try (ConfigDb config = ConfigDb.open(dbFile)) {
                config.addClient(initClient);

                config.updateClient(slug, "1.2.3-e42", INSTALLING, Path.of("/some/location"));

                Client client = config.getClient(slug);
                assertThat(client.version()).isEqualTo("1.2.3-e42");
                assertThat(client.status()).isEqualTo(INSTALLING);

                assertThat(client.path().toString()).isEqualTo(File.separator + String.join(File.separator, "some", "location"));
            }
        }

        @Test
        void shouldUpdateOnlyClientStatus(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);
            final String slug = "mnm";

            Client initClient = testClient(slug);
            try (ConfigDb config = ConfigDb.open(dbFile)) {
                config.addClient(initClient);

                config.updateClientStatus(slug, INSTALLING);
            }

            try (var testDatabase = ConfigTestDatabase.open(dbFile)) {
                testDatabase.assertThatTable(CLIENTS_TABLE_NAME)
                    .containsClient(new Client(slug, initClient.version(), INSTALLING, initClient.path()));
            }
        }

        @Test
        void shouldNotFailUpdatingMissingClientStatusAndNotAddNewRow(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                config.updateClientStatus("missing-slug", INSTALLING);
            }

            try (var testDatabase = ConfigTestDatabase.open(dbFile)) {
                testDatabase.assertThatTable(CLIENTS_TABLE_NAME).hasRows(0);
            }
        }

        @Test
        void shouldFailIfSlugExists(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            Throwable t;
            try (ConfigDb config = ConfigDb.open(dbFile)) {
                Client client = testClient("my-slug");
                config.addClient(client);

                t = catchThrowable(() -> config.addClient(client));
            }

            assertThat(t)
                .isInstanceOf(RuntimeException.class)
                .cause()
                .isInstanceOf(SQLException.class)
                .hasMessage("[SQLITE_CONSTRAINT_PRIMARYKEY] A PRIMARY KEY constraint failed (UNIQUE constraint failed: clients.slug)");
        }

        static Path testConfigDatabase(Path tempDir) {
            return tempDir.resolve("sweet-test.db");
        }
    }

    @Nested
    class Settings {

        @Test
        void shouldReturnNullForMissingValue(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                assertThat(config.getSettings("missing")).isNull();
            }
        }

        @Test
        void shouldInsertAndRetrieveValue(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                config.putSettings("setting", "value");

                assertThat(config.getSettings("setting")).isEqualTo("value");
            }
        }

        @Test
        void shouldUpdateExistingValue(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                config.putSettings("setting", "first-value");
                assertThat(config.getSettings("setting")).isEqualTo("first-value");

                config.putSettings("setting", "updated-value");
                assertThat(config.getSettings("setting")).isEqualTo("updated-value");
            }
        }

        @Test
        void shouldDeleteExistingValue(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                config.putSettings("setting", "value");
                config.deleteSettings("setting");

                assertThat(config.getSettings("setting")).isNull();
            }
        }
    }

    @Nested
    class Tokens {

        @Test
        void shouldAddNewToken(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            Client client = testClient();
            Token token = testToken(client.slug());

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                config.addClient(client);
                config.addToken(token);
            }

            try (var testDatabase = ConfigTestDatabase.open(dbFile)) {
                testDatabase.assertThatTable(TOKENS_TABLE_NAME)
                    .containsToken(new Token(1, token.slug(), token.token()))
                    .hasRows(1);
            }
        }

        @Test
        void shouldGetTokenById(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            Client client = testClient();
            Token token = testToken(client.slug());

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                config.addClient(client);
                config.addToken(token);

                Token actual = config.getToken(1);
                assertThat(actual).isEqualTo(new Token(1, token.slug(), token.token()));
            }
        }

        @Test
        void shouldUpdateExistingToken(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            Client client = testClient();
            Token token = testToken(client.slug());

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                config.addClient(client);
                config.addToken(token);

                config.updateToken(1, "new-token");
            }

            try (var testDatabase = ConfigTestDatabase.open(dbFile)) {
                testDatabase.assertThatTable(TOKENS_TABLE_NAME)
                    .containsToken(new Token(1, token.slug(), "new-token"))
                    .hasRows(1);
            }
        }

        @Test
        void shouldNotFailUpdatingMissingTokenAndNotAddNewRow(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                config.addClient(testClient());

                config.updateToken(1, "new-token");
            }

            try (var testDatabase = ConfigTestDatabase.open(dbFile)) {
                testDatabase.assertThatTable(TOKENS_TABLE_NAME)
                    .hasRows(0);
            }
        }

        @Test
        void shouldAddMultipleTokensForTheSameClient(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            Client client = testClient();
            Token token = testToken(client.slug());

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                config.addClient(client);
                config.addToken(token);
                config.addToken(token);
                config.addToken(token);
            }

            try (var testDatabase = ConfigTestDatabase.open(dbFile)) {
                testDatabase.assertThatTable(TOKENS_TABLE_NAME)
                    .containsToken(new Token(1, token.slug(), token.token()))
                    .containsToken(new Token(2, token.slug(), token.token()))
                    .containsToken(new Token(3, token.slug(), token.token()))
                    .hasRows(3);
            }
        }

        @Test
        void shouldDeleteTokensBySlug(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                Stream.of("mnm-1", "mnm-2")
                    .forEach(slug -> config.addClient(testClient(slug)));

                config.addToken(new Token("mnm-1", "1"));
                config.addToken(new Token("mnm-1", "11"));
                config.addToken(new Token("mnm-2", "2"));

                int deleted = config.deleteTokens("mnm-1");

                assertThat(deleted).isEqualTo(2);
            }

            try (var testDatabase = ConfigTestDatabase.open(dbFile)) {
                testDatabase.assertThatTable(TOKENS_TABLE_NAME)
                    .hasRows(1);
            }
        }

        @Test
        void shouldGetAllTokensBySlug(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                Stream.of("mnm-1", "mnm-2", "mnm-3")
                    .forEach(slug -> config.addClient(testClient(slug)));

                Token token1 = new Token("mnm-1", "1");
                Token token2 = new Token("mnm-2", "2");
                Token token3 = new Token("mnm-3", "3");
                Token token4 = new Token("mnm-1", "11");
                Token token5 = new Token("mnm-2", "22");

                config.addToken(token1);
                config.addToken(token2);
                config.addToken(token3);
                config.addToken(token4);
                config.addToken(token5);

                assertThat(config.getTokens("mnm-1"))
                    .containsExactlyInAnyOrder(
                        new Token(1, "mnm-1", "1"),
                        new Token(4, "mnm-1", "11"));
                assertThat(config.getTokens("mnm-2"))
                    .containsExactlyInAnyOrder(
                        new Token(2, "mnm-2", "2"),
                        new Token(5, "mnm-2", "22"));
                assertThat(config.getTokens("mnm-3"))
                    .containsExactlyInAnyOrder(new Token(3, "mnm-3", "3"));
            }
        }

        @Test
        void shouldGetAllTokens(@TempDir Path tempDir) {
            final Path dbFile = testConfigDatabase(tempDir);

            try (ConfigDb config = ConfigDb.open(dbFile)) {
                Stream.of("mnm-1", "mnm-2", "mnm-3")
                    .forEach(slug -> config.addClient(testClient(slug)));

                Token token1 = new Token("mnm-1", "1");
                Token token2 = new Token("mnm-2", "2");
                Token token3 = new Token("mnm-3", "3");
                Token token4 = new Token("mnm-1", "11");
                Token token5 = new Token("mnm-2", "22");

                config.addToken(token1);
                config.addToken(token2);
                config.addToken(token3);
                config.addToken(token4);
                config.addToken(token5);

                assertThat(config.getTokens())
                    .containsExactlyInAnyOrder(
                        new Token(1, "mnm-1", "1"),
                        new Token(2, "mnm-2", "2"),
                        new Token(3, "mnm-3", "3"),
                        new Token(4, "mnm-1", "11"),
                        new Token(5, "mnm-2", "22"));
            }
        }
    }

    private static Client testClient() {
        return testClient("mnm");
    }

    private static Client testClient(String slug) {
        return new Client(slug, "1.0.0-patch", Client.Status.UPDATED, Path.of(""));
    }

    private static Token testToken(String slug) {
        return new Token(slug, "123456789.123456789.123456789");
    }

}
