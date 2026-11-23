package tw527e.termsgate.terms;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** 條款資料來源（正式環境為 GitHub，測試時替換）。所有方法皆為非同步。 */
public interface TermsSource {

    /** 取得最新 release 的 tag、說明與網址；失敗時以 {@link TermsFetchException} 結束。 */
    CompletableFuture<ReleaseInfo> latestRelease(String repo);

    /** 取得該 tag 下 terms/{document}.json 的內容；檔案不存在時為空。 */
    CompletableFuture<Optional<String>> document(String repo, String tag, String document);
}
