package tw527e.termsgate.terms;

import java.util.Objects;

/**
 * 最新一次 Release 的資訊，用來顯示修改紀錄。
 *
 * @param body Release 說明（Markdown 原文）；沒有說明時為空字串
 * @param htmlUrl Release 頁面網址；沒有時為空字串
 */
public record ReleaseInfo(String repo, String tag, String body, String htmlUrl) {

    public ReleaseInfo {
        Objects.requireNonNull(repo, "repo");
        Objects.requireNonNull(tag, "tag");
        body = body == null ? "" : body;
        htmlUrl = htmlUrl == null ? "" : htmlUrl;
    }
}
