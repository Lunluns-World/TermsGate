package tw527e.termsgate.storage;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 同意紀錄的儲存。所有方法皆為非同步，不會阻塞呼叫端執行緒；失敗時以 {@link StorageException} 結束。
 * 紀錄只新增，不覆蓋、不刪除。
 */
public interface AcceptanceStore extends AutoCloseable {

    /** 玩家各條款已同意的最大版本（沒有紀錄的條款不會出現在結果中）。 */
    CompletableFuture<Map<String, String>> latestVersions(UUID uuid);

    /** 新增紀錄（同一交易）。同一玩家、條款、版本已有紀錄時保留原本那筆，不覆蓋。 */
    CompletableFuture<Void> record(List<AcceptanceRecord> records);

    /** 玩家所有同意紀錄，依條款與版本排序。 */
    CompletableFuture<List<AcceptanceRecord>> history(UUID uuid);

    /** 以紀錄中的玩家名稱（不分大小寫）找 UUID；多人用過同一名稱時取最近同意的那位。 */
    CompletableFuture<Optional<UUID>> findUuidByName(String name);

    /** 確認可以連線並建立資料表。 */
    CompletableFuture<Void> initialize();

    @Override
    void close();
}
