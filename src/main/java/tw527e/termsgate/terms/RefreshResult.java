package tw527e.termsgate.terms;

import java.util.List;
import java.util.Map;

/**
 * 一次讀取的結果。
 *
 * @param tag 這次讀到的 tag；連 tag 都讀不到時為 null
 * @param updated 這次成功更新的條款
 * @param failures 讀取失敗的條款與原因（tag 讀取失敗時，key 為 {@code *}）
 * @param missing 讀取後仍完全沒有資料的條款（沒有可沿用的舊資料）
 */
public record RefreshResult(String tag, List<String> updated, Map<String, String> failures, List<String> missing) {

    public boolean fullySucceeded() {
        return failures.isEmpty();
    }
}
