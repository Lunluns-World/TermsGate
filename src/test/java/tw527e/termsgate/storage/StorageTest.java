package tw527e.termsgate.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.slf4j.helpers.NOPLogger;
import tw527e.termsgate.config.DatabaseConfig;

class StorageTest {

    static final class FakeStore implements AcceptanceStore {
        boolean closed;

        @Override public CompletableFuture<Map<String, String>> latestVersions(UUID uuid) { return CompletableFuture.completedFuture(Map.of()); }
        @Override public CompletableFuture<Void> record(List<AcceptanceRecord> records) { return CompletableFuture.completedFuture(null); }
        @Override public CompletableFuture<List<AcceptanceRecord>> history(UUID uuid) { return CompletableFuture.completedFuture(List.of()); }
        @Override public CompletableFuture<Optional<UUID>> findUuidByName(String name) { return CompletableFuture.completedFuture(Optional.empty()); }
        @Override public CompletableFuture<Void> initialize() { return CompletableFuture.completedFuture(null); }
        @Override public void close() { closed = true; }
    }

    @Test
    void 設定變更時換成新的連線並關閉舊的() {
        List<FakeStore> created = new ArrayList<>();
        Storage storage = new Storage(NOPLogger.NOP_LOGGER, config -> {
            FakeStore store = new FakeStore();
            created.add(store);
            return store;
        });
        DatabaseConfig a = new DatabaseConfig("localhost", 3306, "termsgate", "termsgate", "");
        DatabaseConfig b = new DatabaseConfig("localhost", 3306, "termsgate", "termsgate", "new-password");

        assertTrue(storage.apply(a));
        assertFalse(storage.apply(a));
        assertEquals(1, created.size());

        assertTrue(storage.apply(b));
        assertEquals(2, created.size());
        assertTrue(created.get(0).closed);
        assertSame(created.get(1), storage.store());

        storage.close();
        assertTrue(created.get(1).closed);
    }
}
