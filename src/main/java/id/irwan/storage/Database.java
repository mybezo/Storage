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

/** The MariaDB side: one row per stored item, and a lock so only one menu per player is open at a time. */
final class Database implements AutoCloseable {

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
            statement.executeUpdate("ALTER TABLE storage_items ADD COLUMN IF NOT EXISTS slot INT NOT NULL DEFAULT -1");
            statement.executeUpdate(
                "CREATE TABLE IF NOT EXISTS storage_lock ("
                    + "owner VARCHAR(64) NOT NULL PRIMARY KEY,"
                    + "holder VARCHAR(96) NOT NULL,"
                    + "expires BIGINT NOT NULL"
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

    /** one stored item, the slot of the menu it sits in (-1: no slot known yet) and the realm it was stored from */
    record Row(int slot, byte @NotNull [] data, @NotNull String realm) {
    }

    /** Every item of a player, the ones with a known slot first. */
    @NotNull List<Row> load(@NotNull String owner) throws SQLException {
        final List<Row> rows = new ArrayList<>();
        try (Connection connection = source.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                 "SELECT slot, item, realm FROM storage_items WHERE owner = ? ORDER BY slot DESC, id")) {
            statement.setString(1, owner);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    rows.add(new Row(result.getInt(1), result.getBytes(2), result.getString(3)));
                }
            }
        }
        return rows;
    }

    /**
     * Takes the lock of a storage: only one menu at a time may be open for a player, on any realm. A lock that
     * is not refreshed runs out, so a crashed server cannot keep a storage closed for ever.
     *
     * @return whether {@code holder} now has the lock
     */
    boolean lock(@NotNull String owner, @NotNull String holder, long ttlMillis) throws SQLException {
        final long now = System.currentTimeMillis();
        try (Connection connection = source.getConnection()) {
            try (PreparedStatement statement = connection.prepareStatement(
                "INSERT IGNORE INTO storage_lock (owner, holder, expires) VALUES (?, ?, ?)")) {
                statement.setString(1, owner);
                statement.setString(2, holder);
                statement.setLong(3, now + ttlMillis);
                if (statement.executeUpdate() == 1) {
                    return true;
                }
            }
            try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE storage_lock SET holder = ?, expires = ? WHERE owner = ? AND (holder = ? OR expires < ?)")) {
                statement.setString(1, holder);
                statement.setLong(2, now + ttlMillis);
                statement.setString(3, owner);
                statement.setString(4, holder);
                statement.setLong(5, now);
                return statement.executeUpdate() == 1;
            }
        }
    }

    void unlock(@NotNull String owner, @NotNull String holder) throws SQLException {
        try (Connection connection = source.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                 "DELETE FROM storage_lock WHERE owner = ? AND holder = ?")) {
            statement.setString(1, owner);
            statement.setString(2, holder);
            statement.executeUpdate();
        }
    }

    /**
     * Writes the whole content of a menu, in one transaction. Nothing is written when the lock was lost, so a
     * menu that ran out of time cannot overwrite what another realm saved.
     *
     * @return whether the content was written
     */
    boolean save(@NotNull String owner, @NotNull String holder, long ttlMillis, @NotNull List<Row> rows) throws SQLException {
        try (Connection connection = source.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE storage_lock SET expires = ? WHERE owner = ? AND holder = ?")) {
                    statement.setLong(1, System.currentTimeMillis() + ttlMillis);
                    statement.setString(2, owner);
                    statement.setString(3, holder);
                    if (statement.executeUpdate() != 1) {
                        connection.rollback();
                        return false;
                    }
                }
                try (PreparedStatement statement = connection.prepareStatement(
                    "DELETE FROM storage_items WHERE owner = ?")) {
                    statement.setString(1, owner);
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO storage_items (owner, item, realm, slot) VALUES (?, ?, ?, ?)")) {
                    for (Row row : rows) {
                        statement.setString(1, owner);
                        statement.setBytes(2, row.data());
                        statement.setString(3, row.realm());
                        statement.setInt(4, row.slot());
                        statement.addBatch();
                    }
                    statement.executeBatch();
                }
                connection.commit();
                return true;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            }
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
