package tw527e.termsgate.terms;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import tw527e.termsgate.config.GitHubConfig;

/** 讀取條款資料的抽象介面，方便單元測試以假資料替換。 */
public interface TermsSource {

    /** 取得最新 release 的 tag、說明與網址；失敗時以 {@link TermsFetchException} 結束。 */
    CompletableFuture<ReleaseInfo> latestRelease(String repo);

    /** 取得指定 tag 下該份條款的 json；404 時回傳空，其他錯誤以 {@link TermsFetchException} 結束。 */
    CompletableFuture<Optional<String>> document(String repo, String tag, String document);

    /** 以指定的不可變 {@link GitHubConfig} 取得最新 release（預設委派無參數版本，方便測試實作）。 */
    default CompletableFuture<ReleaseInfo> latestRelease(String repo, GitHubConfig config) {
        return latestRelease(repo);
    }

    /** 以指定的不可變 {@link GitHubConfig} 取得條款 json。 */
    default CompletableFuture<Optional<String>> document(String repo, String tag, String document, GitHubConfig config) {
        return document(repo, tag, document);
    }
}
