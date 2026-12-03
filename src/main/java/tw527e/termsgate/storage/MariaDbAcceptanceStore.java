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
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.mariadb.jdbc.MariaDbDataSource;
import tw527e.termsgate.config.DatabaseConfig;

/** MariaDB 實作。查詢在有界佇列的專用執行緒池執行，連線池為 HikariCP。 */
public final class MariaDbAcceptanceStore implements AcceptanceStore {

    private static final Pattern SAFE_TABLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");
    private static final Set<String> ALLOWED_SSL_MODES = Set.of("disable", "trust", "verify-ca", "verify-full");
    private static final int MAX_QUEUED_TASKS = 256;

    private final HikariDataSource dataSource;
    private final ThreadPoolExecutor executor;
    private final Set<CompletableFuture<?>> inFlight = ConcurrentHashMap.newKeySet();
    private final String table;
    private final String createTableSql;
    private final long taskTimeoutMs;
    private volatile boolean schemaReady;
    private volatile boolean closed;

    public MariaDbAcceptanceStore(DatabaseConfig config) {
        if (config.table() == null || !SAFE_TABLE.matcher(config.table()).matches()) {
            throw new StorageException("無效的資料表名稱：" + config.table(), null);
        }
        String sslMode = config.sslMode() == null
                ? DatabaseConfig.DEFAULT_SSL_MODE : config.sslMode().toLowerCase(Locale.ROOT);
        if (!ALLOWED_SSL_MODES.contains(sslMode)) {
            throw new StorageException("無效的資料庫 ssl_mode：" + config.sslMode(), null);
        }
        this.table = "`" + config.table() + "`";
        // 使用固定的短索引名稱，確保表名達 MariaDB 64 字元上限時仍可成功建立索引
        this.createTableSql = """
                CREATE TABLE IF NOT EXISTS %s (
                  uuid        CHAR(36)    NOT NULL,
                  name        VARCHAR(16) NOT NULL,
                  document    VARCHAR(32) NOT NULL,
                  version     VARCHAR(16) NOT NULL,
                  accepted_at BIGINT      NOT NULL,
                  method      VARCHAR(16) NOT NULL,
                  PRIMARY KEY (uuid, document, version),
                  INDEX idx_name (name)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4""".formatted(this.table);

        int poolSize = Math.clamp(config.poolSize(), 1, 32);
        int connectTimeout = Math.clamp(config.connectionTimeoutMs(), 500, 60_000);
        int socketTimeout = Math.clamp(config.socketTimeoutMs(), 1_000, 120_000);
        this.taskTimeoutMs = (long) connectTimeout + socketTimeout;

        MariaDbDataSource source = new MariaDbDataSource();
        try {
            source.setUrl("jdbc:mariadb://" + config.host() + ":" + config.port() + "/" + config.name()
                    + "?connectTimeout=" + connectTimeout
                    + "&socketTimeout=" + socketTimeout
                    + "&sslMode=" + sslMode);
            source.setUser(config.user());
            source.setPassword(config.password());
        } catch (SQLException e) {
            throw new StorageException("資料庫連線設定無效：" + e.getMessage(), e);
        }

        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("TermsGate");
        hikari.setDataSource(source);
        hikari.setMaximumPoolSize(poolSize);
        hikari.setMinimumIdle(1);
        hikari.setConnectionTimeout(connectTimeout);
        hikari.setValidationTimeout(Math.min(3_000, connectTimeout));
        hikari.setMaxLifetime(TimeUnit.MINUTES.toMillis(30));
        // 啟動時資料庫連不上也不要丟例外，之後每次操作再嘗試
        hikari.setInitializationFailTimeout(-1);
        this.dataSource = new HikariDataSource(hikari);

        AtomicInteger counter = new AtomicInteger();
        this.executor = new ThreadPoolExecutor(
                poolSize, poolSize, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(MAX_QUEUED_TASKS),
                runnable -> {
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
            String sql = "SELECT document, MAX(version) FROM " + table + " WHERE uuid = ? GROUP BY document";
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
            String sql = "INSERT INTO " + table + " (uuid, name, document, version, accepted_at, method) "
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
            String sql = "SELECT uuid, name, document, version, accepted_at, method FROM " + table + " "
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
            String sql = "SELECT uuid FROM " + table + " WHERE name = ? ORDER BY accepted_at DESC LIMIT 1";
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
        closed = true;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        // 確保任何被中斷或尚未開始的排隊任務都會完成 future，不讓等待方永久掛起
        StorageException closedError = new StorageException("資料庫連線池已關閉", null);
        for (CompletableFuture<?> future : List.copyOf(inFlight)) {
            future.completeExceptionally(closedError);
        }
        inFlight.clear();
        dataSource.close();
    }

    private void ensureSchema(Connection connection) throws SQLException {
        if (schemaReady) {
            return;
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute(createTableSql);
        }
        schemaReady = true;
    }

    private <T> CompletableFuture<T> run(String action, SqlFunction<T> work) {
        if (closed) {
            return CompletableFuture.failedFuture(new StorageException(action + "失敗：資料庫已關閉", null));
        }
        CompletableFuture<T> taskFuture = new CompletableFuture<>();
        CompletableFuture<T> guarded = new CompletableFuture<>();
        inFlight.add(guarded);
        Runnable task = () -> {
            if (guarded.isDone() || closed) {
                taskFuture.completeExceptionally(new StorageException(action + "失敗：工作已逾時或關閉", null));
                return;
            }
            try (Connection connection = dataSource.getConnection()) {
                ensureSchema(connection);
                taskFuture.complete(work.apply(connection));
            } catch (SQLException e) {
                // HikariCP 逾時時，真正的原因（例如密碼錯誤）放在 next exception 中
                SQLException next = e.getNextException();
                String reason = next != null ? next.getMessage() : e.getMessage();
                taskFuture.completeExceptionally(new StorageException(action + "失敗：" + reason, e));
            } catch (Throwable t) {
                taskFuture.completeExceptionally(new StorageException(action + "失敗：" + t.getMessage(), t));
            }
        };
        taskFuture.whenComplete((value, error) -> {
            if (error != null) {
                guarded.completeExceptionally(error);
            } else {
                guarded.complete(value);
            }
        });
        guarded.whenComplete((ignored, error) -> {
            inFlight.remove(guarded);
            if (error != null) {
                // 逾時或關閉時主動從佇列移除尚未開始的工作，避免持續佔用佇列與 worker
                executor.remove(task);
            }
        });
        try {
            executor.execute(task);
            return guarded.orTimeout(taskTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            inFlight.remove(guarded);
            String reason = closed ? "資料庫已關閉" : "資料庫佇列已滿";
            return CompletableFuture.failedFuture(new StorageException(action + "失敗：" + reason, e));
        }
    }

    @FunctionalInterface
    private interface SqlFunction<T> {
        T apply(Connection connection) throws SQLException;
    }
}
