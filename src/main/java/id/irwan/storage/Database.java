package id.irwan.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.jetbrains.annotations.NotNull;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** The MariaDB side: one row per stored item, claimed with a delete so no item is taken twice. */
final class Database implements AutoCloseable {

    /** one stored item: its id and the bytes of the item */
    record Row(long id, byte @NotNull [] data) {
    }

    private final HikariDataSource source;

    Database(@NotNull Settings settings) {
        final HikariConfig config = new HikariConfig();
        config.setDriverClassName("org.mariadb.jdbc.Driver");
        config.setJdbcUrl("jdbc:mariadb://" + settings.host + ":" + settings.port + "/" + settings.database);
        config.setUsername(settings.user);
        config.setPassword(settings.password);
        config.setMaximumPoolSize(settings.poolSize);
        config.setPoolName("Storage");
        config.setConnectionTimeout(10_000);
        this.source = new HikariDataSource(config);
    }

    void init() throws SQLException {
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate(
                "CREATE TABLE IF NOT EXISTS storage_items ("
                    + "id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,"
                    + "owner VARCHAR(64) NOT NULL,"
                    + "item MEDIUMBLOB NOT NULL,"
                    + "realm VARCHAR(32) NOT NULL,"
                    + "created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                    + "INDEX idx_owner (owner)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            statement.executeUpdate(
                "CREATE TABLE IF NOT EXISTS storage_log ("
                    + "id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,"
                    + "owner VARCHAR(64) NOT NULL,"
                    + "action VARCHAR(16) NOT NULL,"
                    + "realm VARCHAR(32) NOT NULL,"
                    + "item VARCHAR(128) NOT NULL,"
                    + "created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                    + "INDEX idx_log_owner (owner)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        }
    }

    int count(@NotNull String owner) throws SQLException {
        try (Connection connection = source.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM storage_items WHERE owner = ?")) {
            statement.setString(1, owner);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getInt(1) : 0;
            }
        }
    }

    @NotNull List<Row> page(@NotNull String owner, int offset, int limit) throws SQLException {
        final List<Row> rows = new ArrayList<>();
        try (Connection connection = source.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                 "SELECT id, item FROM storage_items WHERE owner = ? ORDER BY id LIMIT ? OFFSET ?")) {
            statement.setString(1, owner);
            statement.setInt(2, limit);
            statement.setInt(3, offset);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    rows.add(new Row(result.getLong(1), result.getBytes(2)));
                }
            }
        }
        return rows;
    }

    /**
     * Stores an item unless the owner already holds {@code max}.
     *
     * @return whether it was stored
     */
    boolean insert(@NotNull String owner, byte @NotNull [] data, @NotNull String realm, int max) throws SQLException {
        // one statement, so two realms that store at the same time cannot go over the limit by much
        try (Connection connection = source.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                 "INSERT INTO storage_items (owner, item, realm) "
                     + "SELECT ?, ?, ? FROM DUAL WHERE (SELECT COUNT(*) FROM storage_items WHERE owner = ?) < ?")) {
            statement.setString(1, owner);
            statement.setBytes(2, data);
            statement.setString(3, realm);
            statement.setString(4, owner);
            statement.setInt(5, max);
            return statement.executeUpdate() == 1;
        }
    }

    /** Stores an item without the limit, for an item that must not be lost (it came out and did not fit). */
    void insertForce(@NotNull String owner, byte @NotNull [] data, @NotNull String realm) throws SQLException {
        try (Connection connection = source.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                 "INSERT INTO storage_items (owner, item, realm) VALUES (?, ?, ?)")) {
            statement.setString(1, owner);
            statement.setBytes(2, data);
            statement.setString(3, realm);
            statement.executeUpdate();
        }
    }

    /**
     * Takes an item out of the storage. Only one realm can succeed for the same item.
     *
     * @return whether this call removed it
     */
    boolean claim(long id, @NotNull String owner) throws SQLException {
        try (Connection connection = source.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                 "DELETE FROM storage_items WHERE id = ? AND owner = ?")) {
            statement.setLong(1, id);
            statement.setString(2, owner);
            return statement.executeUpdate() == 1;
        }
    }

    void log(@NotNull String owner, @NotNull String action, @NotNull String realm, @NotNull String item) {
        try (Connection connection = source.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                 "INSERT INTO storage_log (owner, action, realm, item) VALUES (?, ?, ?, ?)")) {
            statement.setString(1, owner);
            statement.setString(2, action);
            statement.setString(3, realm);
            statement.setString(4, item.length() > 128 ? item.substring(0, 128) : item);
            statement.executeUpdate();
        } catch (SQLException ignored) {
            // a missing log line must never stop a transfer
        }
    }

    @Override
    public void close() {
        source.close();
    }
}
