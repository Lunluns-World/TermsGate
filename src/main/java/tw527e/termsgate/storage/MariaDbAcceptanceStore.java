package tw527e.termsgate.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.mariadb.jdbc.MariaDbDataSource;
import tw527e.termsgate.config.DatabaseConfig;

/** MariaDB 實作。查詢在專用的執行緒池執行，連線池為 HikariCP。 */
public final class MariaDbAcceptanceStore implements AcceptanceStore {

    private static final int POOL_SIZE = 4;

    static final String CREATE_TABLE = """
            CREATE TABLE IF NOT EXISTS terms_acceptance (
              uuid        CHAR(36)    NOT NULL,
              name        VARCHAR(16) NOT NULL,
              document    VARCHAR(32) NOT NULL,
              version     VARCHAR(16) NOT NULL,
              accepted_at BIGINT      NOT NULL,
              method      VARCHAR(16) NOT NULL,
              PRIMARY KEY (uuid, document, version),
              INDEX idx_terms_acceptance_name (name)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4""";

    private final HikariDataSource dataSource;
    private final ExecutorService executor;
    private volatile boolean schemaReady;

    public MariaDbAcceptanceStore(DatabaseConfig config) {
        MariaDbDataSource source = new MariaDbDataSource();
        try {
            source.setUrl("jdbc:mariadb://" + config.host() + ":" + config.port() + "/" + config.name()
                    + "?connectTimeout=5000&socketTimeout=10000");
            source.setUser(config.user());
            source.setPassword(config.password());
        } catch (SQLException e) {
            throw new StorageException("資料庫連線設定無效：" + e.getMessage(), e);
        }

        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("TermsGate");
        hikari.setDataSource(source);
        hikari.setMaximumPoolSize(POOL_SIZE);
        hikari.setMinimumIdle(1);
        hikari.setConnectionTimeout(5_000);
        hikari.setValidationTimeout(3_000);
        hikari.setMaxLifetime(TimeUnit.MINUTES.toMillis(30));
        // 啟動時資料庫連不上也不要丟例外，之後每次操作再嘗試
        hikari.setInitializationFailTimeout(-1);
        this.dataSource = new HikariDataSource(hikari);

        AtomicInteger counter = new AtomicInteger();
        this.executor = Executors.newFixedThreadPool(POOL_SIZE, runnable -> {
            Thread thread = new Thread(runnable, "TermsGate-DB-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public CompletableFuture<Void> initialize() {
        return run("建立資料表", connection -> {
            ensureSchema(connection);
            return null;
        });
    }

    @Override
    public CompletableFuture<Map<String, String>> latestVersions(UUID uuid) {
        return run("讀取同意紀錄", connection -> {
            String sql = "SELECT document, MAX(version) FROM terms_acceptance WHERE uuid = ? GROUP BY document";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, uuid.toString());
                Map<String, String> result = new LinkedHashMap<>();
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        result.put(rs.getString(1), rs.getString(2));
                    }
                }
                return result;
            }
        });
    }

    @Override
    public CompletableFuture<Void> record(List<AcceptanceRecord> records) {
        List<AcceptanceRecord> copy = List.copyOf(records);
        return run("寫入同意紀錄", connection -> {
            // 主鍵重複時不更新任何欄位，保留最早的那筆作為證據
            String sql = "INSERT INTO terms_acceptance (uuid, name, document, version, accepted_at, method) "
                    + "VALUES (?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE uuid = uuid";
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (AcceptanceRecord record : copy) {
                    statement.setString(1, record.uuid().toString());
                    statement.setString(2, record.name());
                    statement.setString(3, record.document());
                    statement.setString(4, record.version());
                    statement.setLong(5, record.acceptedAt().toEpochMilli());
                    statement.setString(6, record.method().id());
                    statement.addBatch();
                }
                statement.executeBatch();
                connection.commit();
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(true);
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<List<AcceptanceRecord>> history(UUID uuid) {
        return run("讀取同意紀錄", connection -> {
            String sql = "SELECT uuid, name, document, version, accepted_at, method FROM terms_acceptance "
                    + "WHERE uuid = ? ORDER BY document, version";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, uuid.toString());
                List<AcceptanceRecord> result = new ArrayList<>();
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        result.add(new AcceptanceRecord(
                                UUID.fromString(rs.getString(1)),
                                rs.getString(2),
                                rs.getString(3),
                                rs.getString(4),
                                Instant.ofEpochMilli(rs.getLong(5)),
                                AcceptanceMethod.fromId(rs.getString(6))));
                    }
                }
                return result;
            }
        });
    }

    @Override
    public CompletableFuture<Optional<UUID>> findUuidByName(String name) {
        return run("查詢玩家", connection -> {
            String sql = "SELECT uuid FROM terms_acceptance WHERE name = ? ORDER BY accepted_at DESC LIMIT 1";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, name);
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next() ? Optional.of(UUID.fromString(rs.getString(1))) : Optional.empty();
                }
            }
        });
    }

    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        dataSource.close();
    }

    private void ensureSchema(Connection connection) throws SQLException {
        if (schemaReady) {
            return;
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute(CREATE_TABLE);
        }
        schemaReady = true;
    }

    private <T> CompletableFuture<T> run(String action, SqlFunction<T> work) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                try (Connection connection = dataSource.getConnection()) {
                    ensureSchema(connection);
                    return work.apply(connection);
                } catch (SQLException e) {
                    // HikariCP 逾時時，真正的原因（例如密碼錯誤）放在 next exception 中
                    SQLException next = e.getNextException();
                    String reason = next != null ? next.getMessage() : e.getMessage();
                    throw new StorageException(action + "失敗：" + reason, e);
                }
            }, executor);
        } catch (RejectedExecutionException e) {
            return CompletableFuture.failedFuture(new StorageException(action + "失敗：資料庫已關閉", e));
        }
    }

    @FunctionalInterface
    private interface SqlFunction<T> {
        T apply(Connection connection) throws SQLException;
    }
}
