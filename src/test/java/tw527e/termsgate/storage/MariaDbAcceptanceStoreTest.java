package tw527e.termsgate.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mariadb.jdbc.MariaDbDataSource;
import tw527e.termsgate.config.DatabaseConfig;

/**
 * MariaDB 整合測試。需要設定環境變數 TERMSGATE_TEST_DB=host:port，
 * 資料庫 termsgate_test、帳號密碼皆為 termsgate；未設定時略過。
 */
class MariaDbAcceptanceStoreTest {

    private static final String TARGET = System.getenv().getOrDefault("TERMSGATE_TEST_DB", "");
    private static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final Instant T0 = Instant.parse("2026-11-24T04:00:00.123Z");

    private MariaDbAcceptanceStore store;

    private static DatabaseConfig config() {
        String[] parts = TARGET.split(":");
        return new DatabaseConfig(parts[0], Integer.parseInt(parts[1]), "termsgate_test", "termsgate", "termsgate");
    }

    private static AcceptanceRecord rec(UUID uuid, String name, String doc, String version, Instant at, AcceptanceMethod method) {
        return new AcceptanceRecord(uuid, name, doc, version, at, method);
    }

    @BeforeEach
    void setUp() throws Exception {
        assumeTrue(!TARGET.isBlank(), "未設定 TERMSGATE_TEST_DB，略過 MariaDB 整合測試");
        DatabaseConfig c = config();
        MariaDbDataSource raw = new MariaDbDataSource("jdbc:mariadb://" + c.host() + ":" + c.port() + "/" + c.name());
        try (Connection connection = raw.getConnection(c.user(), c.password());
             Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS terms_acceptance");
        }
        store = new MariaDbAcceptanceStore(c);
        store.initialize().join();
    }

    @AfterEach
    void tearDown() {
        if (store != null) {
            store.close();
        }
    }

    @Test
    void 沒有紀錄() {
        assertEquals(Map.of(), store.latestVersions(ALICE).join());
        assertEquals(List.of(), store.history(ALICE).join());
        assertEquals(Optional.empty(), store.findUuidByName("Alice").join());
    }

    @Test
    void 每份條款取最大版本() {
        store.record(List.of(
                rec(ALICE, "Alice", "minecraft", "2026.12.01", T0, AcceptanceMethod.LIMBO),
                rec(ALICE, "Alice", "general", "2026.12.01", T0, AcceptanceMethod.LIMBO))).join();
        store.record(List.of(
                rec(ALICE, "Alice", "minecraft", "2027.01.01", T0.plusSeconds(60), AcceptanceMethod.IN_GAME))).join();

        assertEquals(Map.of("minecraft", "2027.01.01", "general", "2026.12.01"), store.latestVersions(ALICE).join());
        assertEquals(Map.of(), store.latestVersions(BOB).join());
    }

    @Test
    void 欄位完整保存() {
        AcceptanceRecord r = rec(ALICE, "Alice", "minecraft", "2026.12.01", T0, AcceptanceMethod.ACKNOWLEDGED);
        store.record(List.of(r)).join();
        assertEquals(List.of(r), store.history(ALICE).join());
    }

    @Test
    void 重複同意不覆蓋原本的紀錄() {
        AcceptanceRecord first = rec(ALICE, "Alice", "minecraft", "2026.12.01", T0, AcceptanceMethod.LIMBO);
        store.record(List.of(first)).join();
        store.record(List.of(rec(ALICE, "AliceNew", "minecraft", "2026.12.01", T0.plusSeconds(3600),
                AcceptanceMethod.IN_GAME))).join();
        assertEquals(List.of(first), store.history(ALICE).join());
    }

    @Test
    void 依名稱找玩家() {
        store.record(List.of(rec(ALICE, "Steve", "minecraft", "2026.12.01", T0, AcceptanceMethod.LIMBO))).join();
        // BOB 之後改名成 Steve 並同意 → 取最近的
        store.record(List.of(rec(BOB, "Steve", "minecraft", "2026.12.01", T0.plusSeconds(10), AcceptanceMethod.LIMBO))).join();
        assertEquals(Optional.of(BOB), store.findUuidByName("steve").join());
        assertEquals(Optional.empty(), store.findUuidByName("Nobody").join());
    }

    @Test
    void 批次寫入失敗時整批不寫入() {
        CompletionException e = assertThrows(CompletionException.class, () -> store.record(List.of(
                rec(ALICE, "Alice", "general", "2026.12.01", T0, AcceptanceMethod.LIMBO),
                rec(ALICE, "名稱太長名稱太長名稱太長名稱太長名稱太長", "minecraft", "2026.12.01", T0,
                        AcceptanceMethod.LIMBO))).join());
        assertInstanceOf(StorageException.class, e.getCause());
        assertEquals(List.of(), store.history(ALICE).join());
    }

    @Test
    void 關閉後的操作會失敗() {
        store.close();
        CompletionException e = assertThrows(CompletionException.class, () -> store.latestVersions(ALICE).join());
        assertInstanceOf(StorageException.class, e.getCause());
        store = null;
    }

    @Test
    void 資料庫連不上時會在時限內失敗() {
        MariaDbAcceptanceStore down = new MariaDbAcceptanceStore(
                new DatabaseConfig("127.0.0.1", 1, "termsgate_test", "termsgate", "termsgate"));
        try {
            long start = System.nanoTime();
            CompletionException e = assertThrows(CompletionException.class, () -> down.latestVersions(ALICE).join());
            assertInstanceOf(StorageException.class, e.getCause());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 15);
        } finally {
            down.close();
        }
    }
}
