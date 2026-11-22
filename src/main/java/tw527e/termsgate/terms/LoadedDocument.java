package tw527e.termsgate.terms;

/**
 * 從某個 release tag 讀到的一份條款。每份條款各自記住來源 tag，
 * 因為讀取失敗時會沿用舊資料，不同條款可能來自不同的 tag。
 *
 * @param rawJson 原始 json，寫入本機快取用
 */
public record LoadedDocument(String repo, String tag, TermsDocument document, String rawJson) {

    /** 該版本 tag 的條款全文連結。 */
    public String fullTextUrl() {
        return "https://github.com/" + repo + "/blob/" + tag + "/" + document.file();
    }
}
