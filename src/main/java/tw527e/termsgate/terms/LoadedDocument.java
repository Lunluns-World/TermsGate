package tw527e.termsgate.terms;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import tw527e.termsgate.config.GitHubConfig;

/**
 * 從某個 release tag 讀到的一份條款。每份條款各自記住來源 tag，
 * 因為讀取失敗時會沿用舊資料，不同條款可能來自不同的 tag。
 *
 * @param rawJson 原始 json，寫入本機快取用
 */
public record LoadedDocument(String repo, String tag, TermsDocument document, String rawJson) {

    /** 該版本 tag 的條款全文連結（預設使用 https://github.com）。 */
    public String fullTextUrl() {
        return fullTextUrl(GitHubConfig.DEFAULT_WEB_BASE_URL);
    }

    /** 該版本 tag 的條款全文連結（可自訂 GitHub 網頁基底網址）。 */
    public String fullTextUrl(String webBaseUrl) {
        return fullTextUrl(webBaseUrl, document.file());
    }

    /** 指定條款版本的全文連結（若該版本有設定專屬 {@code file} 則優先使用）。 */
    public String fullTextUrl(String webBaseUrl, TermsVersion version) {
        String path = (version != null && version.file().isPresent()) ? version.file().get() : document.file();
        return fullTextUrl(webBaseUrl, path);
    }

    /**
     * 該版本與來源內容的不可變修訂指紋（涵蓋 repo、tag、全文路徑與 rawJson 雜湊），
     * 用於將同意按鈕與提示綁定至確切的條款來源與修訂內容。
     */
    public String revisionKey(TermsVersion version) {
        String path = (version != null && version.file().isPresent()) ? version.file().get() : document.file();
        return repo + "@" + tag + ":" + path + "#" + shortSha256(rawJson == null ? "" : rawJson);
    }

    private static String shortSha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String fullTextUrl(String webBaseUrl, String filePath) {
        String base = (webBaseUrl == null || webBaseUrl.isBlank())
                ? GitHubConfig.DEFAULT_WEB_BASE_URL : webBaseUrl.replaceAll("/+$", "");
        return base + "/" + repo + "/blob/" + tag + "/" + filePath;
    }
}
