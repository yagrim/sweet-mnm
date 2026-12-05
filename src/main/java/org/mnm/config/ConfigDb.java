package org.mnm.config;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.mnm.tools.FileUtils;

import static org.mnm.config.Mappers.mapClient;
import static org.mnm.tools.StringUtils.isEmpty;

public class ConfigDb implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(ConfigDb.class);

    private static String CLIENTS = """
        CREATE TABLE clients (
            slug text NOT NULL PRIMARY KEY,
            version text NOT NULL,
            status text NOT NULL,
            path text NOT NULL
        );
        """;

    private static String TOKENS = """
        CREATE TABLE tokens (
            id INTEGER PRIMARY KEY,
            slug text NOT NULL,
            token text,
            FOREIGN KEY (slug) REFERENCES clients(slug)
        );
        """;

    private static String SETTINGS = """
        CREATE TABLE settings (
            key text NOT NULL PRIMARY KEY,
            value text NOT NULL
        );
        """;

    static final int BUSY_TIMEOUT_MS = 5000;

    private final Connection connection;
    // Only for a shared instance: tells the ConfigDbProvider that a caller does not use the instance anymore
    private final Consumer<ConfigDb> releaser;

    private ConfigDb(Connection connection, Consumer<ConfigDb> releaser) {
        this.connection = connection;
        this.releaser = releaser;
    }

    public static ConfigDb open(Path dbFile) {
        return open(dbFile, null);
    }

    static ConfigDb openShared(Path dbFile, Consumer<ConfigDb> releaser) {
        return open(dbFile, releaser);
    }

    private static ConfigDb open(Path dbFile, Consumer<ConfigDb> releaser) {
        boolean dbFileExists = dbFile.toFile().exists();
        logger.debug("Opening Config DB: {}", dbFile.toAbsolutePath());
        if (!dbFileExists) {
            FileUtils.createDirectories(dbFile);
        }
        try {
            var connection = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
            return new ConfigDb(connection, releaser).initialize();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    // For a shared instance, this only releases it: only the ConfigDbProvider closes the connection.
    // Callers can use try-with-resources in the same way for both.
    // Not synchronized for a shared instance: the releaser locks the provider, and the provider locks this instance to close it.
    @Override
    public void close() {
        if (releaser != null) {
            releaser.accept(this);
            return;
        }
        synchronized (this) {
            closeConnection();
        }
    }

    synchronized void closeShared() {
        closeConnection();
    }

    private void closeConnection() {
        try {
            connection.close();
            logger.debug("Config DB closed");
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    private ConfigDb initialize() {
        try {
            final List<String> tableNames = getTableNames(connection);
            try (Statement stmt = connection.createStatement()) {
                stmt.execute("PRAGMA foreign_keys = ON;");
                stmt.execute("PRAGMA busy_timeout = " + BUSY_TIMEOUT_MS + ";");
            }
            if (!tableNames.contains("clients")) {
                createTableSchema(connection, CLIENTS);
            }
            if (!tableNames.contains("tokens")) {
                createTableSchema(connection, TOKENS);
            }
            if (!tableNames.contains("settings")) {
                createTableSchema(connection, SETTINGS);
            }
            return this;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    public static void createTableSchema(Connection connection, String createTableSql) throws SQLException {
        try (Statement stmt = connection.createStatement()) {
            stmt.executeUpdate(createTableSql);
        }
    }

    public static List<String> getTableNames(Connection connection) throws SQLException {
        final List<String> tableNames = new ArrayList<>();
        DatabaseMetaData metaData = connection.getMetaData();
        try (ResultSet rs = metaData.getTables(null, null, "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                tableNames.add(rs.getString("TABLE_NAME"));
            }
        }
        return tableNames;
    }

    private static final String INSERT_CLIENT_QUERY = "INSERT INTO clients (slug, version, status, path) VALUES (?, ?, ?, ?)";

    public synchronized void addClient(Client client) {
        try (PreparedStatement ps = connection.prepareStatement(INSERT_CLIENT_QUERY)) {
            ps.setString(1, client.slug());
            ps.setString(2, client.version());
            ps.setString(3, client.status().name());
            ps.setString(4, client.path().toString());

            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    private static final String INSERT_TOKEN_QUERY = "INSERT INTO tokens (slug, token) VALUES (?, ?)";

    public synchronized int addToken(Token token) {
        try (PreparedStatement ps = connection.prepareStatement(INSERT_TOKEN_QUERY)) {
            ps.setString(1, token.slug());
            ps.setString(2, token.token());

            ps.executeUpdate();

            try (ResultSet rs = ps.getGeneratedKeys()) {
                if (rs.next()) {
                    int id = rs.getInt(1);
                    logger.debug("Inserted new token: {}, {}", id, token.slug());
                    return id;
                } else {
                    throw new IllegalStateException("No generated key found");
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    public synchronized List<Client> getClients() {
        return select("clients", null, Mappers::mapClient);
    }

    public synchronized Client getClient(String slug) {
        try (PreparedStatement ps = connection.prepareStatement("select * from clients where slug = ? group by slug")) {
            ps.setString(1, slug);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Client client = mapClient(rs);
                    logger.debug("Client: {}", client);
                    return client;
                } else {
                    return null;
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    public synchronized List<Token> getTokens(String slug) {
        return select("tokens", "slug = '%s'".formatted(slug), Mappers::mapToken);
    }

    public synchronized List<Token> getTokens() {
        return select("tokens", null, Mappers::mapToken);
    }

    public synchronized Token getToken(int id) {
        try (PreparedStatement ps = connection.prepareStatement("select * from tokens where id = ? order by id")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Mappers.mapToken(rs);
                } else {
                    return null;
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    private <T> List<T> select(String table, String where, Function<ResultSet, T> mapper) {
        final String query = "select * from %s%s".formatted(table, isEmpty(where) ? "" : " where " + where);
        try (PreparedStatement ps = connection.prepareStatement(query)) {
            final List<T> results = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    results.add(mapper.apply(rs));
                }
            }
            return results;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    public synchronized void updateClient(String slug, String version, Client.Status status, Path path) {
        try (PreparedStatement ps = connection.prepareStatement("update clients set version = ?, status = ?, path = ? where slug = ?")) {
            ps.setString(1, version);
            ps.setString(2, status.name());
            ps.setString(3, path.toString());
            ps.setString(4, slug);
            ps.execute();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    public synchronized void updateClient(String slug, String version, Client.Status status) {
        try (PreparedStatement ps = connection.prepareStatement("update clients set version = ?, status = ? where slug = ?")) {
            ps.setString(1, version);
            ps.setString(2, status.name());
            ps.setString(3, slug);
            ps.execute();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    public synchronized void updateClientStatus(String slug, Client.Status status) {
        try (PreparedStatement ps = connection.prepareStatement("update clients set status = ? where slug = ?")) {
            ps.setString(1, status.name());
            ps.setString(2, slug);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    public synchronized void updateToken(Integer id, String token) {
        try (PreparedStatement ps = connection.prepareStatement("update tokens set token = ? where id = ?")) {
            ps.setString(1, token);
            ps.setInt(2, id);
            ps.execute();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    public synchronized int deleteTokensByValue(String token) {
        try (PreparedStatement ps = connection.prepareStatement("delete from tokens where token = ?")) {
            ps.setString(1, token);
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    public synchronized int deleteTokens(String slug) {
        try (PreparedStatement ps = connection.prepareStatement("delete from tokens where slug = ?")) {
            ps.setString(1, slug);
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    public synchronized String getSettings(String key) {
        try (PreparedStatement ps = connection.prepareStatement("select value from settings where key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString("value") : null;
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    public synchronized void putSettings(String key, String value) {
        final String query = """
            INSERT INTO settings (key, value) VALUES (?, ?)
            ON CONFLICT(key) DO UPDATE SET value = excluded.value
            """;
        try (PreparedStatement ps = connection.prepareStatement(query)) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    synchronized int busyTimeout() {
        try (Statement stmt = connection.createStatement(); ResultSet rs = stmt.executeQuery("PRAGMA busy_timeout")) {
            return rs.getInt(1);
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    public synchronized void deleteSettings(String key) {
        try (PreparedStatement ps = connection.prepareStatement("delete from settings where key = ?")) {
            ps.setString(1, key);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }
}
