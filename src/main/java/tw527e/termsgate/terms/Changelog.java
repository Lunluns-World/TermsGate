package tw527e.termsgate.terms;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import tw527e.termsgate.config.GitHubConfig;
import tw527e.termsgate.github.GitHubClient;

/**
 * 提示中某份條款要顯示的修改紀錄（來自最新 Release 的 body）。不依賴 Velocity。
 *
 * @param shown 要顯示的項目（已去掉 commit 編號）
 * @param remaining 沒有顯示的項目數
 * @param fullUrl 「查看完整修改紀錄」的網址；沒有剩餘項目或網址不合格時為空
 */
public record Changelog(List<String> shown, int remaining, Optional<String> fullUrl) {

    /** 行尾的 commit 編號：空白＋半形括號內 7–40 個小寫 16 進位字元。 */
    private static final Pattern COMMIT = Pattern.compile("\\s\\([0-9a-f]{7,40}\\)$");
    private static final int MAX_BODY_CHARS = 128 * 1024;
    private static final int MAX_ITEM_CHARS = 300;

    public Changelog {
        shown = List.copyOf(shown);
    }

    /**
     * 取得該份條款要顯示的修改紀錄。以下情況回傳空（只顯示 summary）：
     * <ul>
     *   <li>{@code maxLines} 為 0</li>
     *   <li>沒有 Release 資訊，或該份條款資料不是來自最新 Release 的 tag</li>
     *   <li>提示顯示的版本不是該 tag json 中最大的版本</li>
     *   <li>body 中沒有對應段落、段落中沒有項目，或解析失敗</li>
     * </ul>
     */
    public static Optional<Changelog> forDocument(Optional<ReleaseInfo> release, LoadedDocument loaded,
                                                  TermsVersion shownVersion, int maxLines) {
        return forDocument(release, loaded, shownVersion, maxLines,
                tw527e.termsgate.config.GitHubConfig.DEFAULT_WEB_BASE_URL);
    }

    public static Optional<Changelog> forDocument(Optional<ReleaseInfo> release, LoadedDocument loaded,
                                                  TermsVersion shownVersion, int maxLines, String webBaseUrl) {
        try {
            if (maxLines <= 0 || release.isEmpty()) {
                return Optional.empty();
            }
            ReleaseInfo info = release.get();
            if (!info.repo().equals(loaded.repo()) || !info.tag().equals(loaded.tag())) {
                return Optional.empty();
            }
            List<TermsVersion> versions = loaded.document().versions();
            if (versions.isEmpty() || !versions.getLast().version().equals(shownVersion.version())) {
                return Optional.empty();
            }
            List<String> items = items(info.body(), loaded.document().document());
            if (items.isEmpty()) {
                return Optional.empty();
            }
            int shown = Math.min(maxLines, items.size());
            int remaining = items.size() - shown;
            Optional<String> url = remaining > 0 && isReleaseUrl(info.htmlUrl(), info.repo(), webBaseUrl)
                    ? Optional.of(info.htmlUrl()) : Optional.empty();
            return Optional.of(new Changelog(items.subList(0, shown), remaining, url));
        } catch (RuntimeException e) {
            // body 解析失敗不可影響同意流程
            return Optional.empty();
        }
    }

    /**
     * 找出 {@code <!-- document -->} 標記的段落（標記下一行起到下一個 {@code ## } 或結尾），
     * 取出 {@code - } 或 {@code * } 開頭的項目並去掉 commit 編號。找不到段落時回傳空清單。
     */
    static List<String> items(String body, String document) {
        if (body == null || body.isEmpty()) {
            return List.of();
        }
        String bounded = body.length() > MAX_BODY_CHARS ? body.substring(0, MAX_BODY_CHARS) : body;
        Pattern marker = Pattern.compile("<!--\\s*" + Pattern.quote(document) + "\\s*-->");
        String[] lines = bounded.split("\\r?\\n", -1);
        int start = -1;
        for (int i = 0; i < lines.length; i++) {
            if (marker.matcher(lines[i].strip()).matches()) {
                start = i + 1;
                break;
            }
        }
        if (start < 0) {
            return List.of();
        }
        List<String> items = new ArrayList<>();
        for (int i = start; i < lines.length; i++) {
            String line = lines[i].strip();
            if (lines[i].stripLeading().startsWith("## ")) {
                break;
            }
            if (!line.startsWith("- ") && !line.startsWith("* ")) {
                continue;
            }
            String text = COMMIT.matcher(line.substring(2).strip()).replaceFirst("").strip();
            if (!text.isEmpty()) {
                if (text.length() > MAX_ITEM_CHARS) {
                    text = text.substring(0, MAX_ITEM_CHARS) + "…";
                }
                items.add(text);
            }
        }
        return items;
    }

    /** 只接受該倉庫的 Release 頁面，且不含空白或控制字元。 */
    static boolean isReleaseUrl(String url, String repo) {
        return isReleaseUrl(url, repo, GitHubConfig.DEFAULT_WEB_BASE_URL);
    }

    /** 只接受該倉庫在指定 GitHub 基底網址下的 Release 頁面，驗證來源與正規化路徑區段。 */
    static boolean isReleaseUrl(String url, String repo, String webBaseUrl) {
        String base = (webBaseUrl == null || webBaseUrl.isBlank())
                ? GitHubConfig.DEFAULT_WEB_BASE_URL
                : webBaseUrl.replaceAll("/+$", "");
        if (url == null || url.chars().anyMatch(c -> c <= ' ' || c == 0x7f)) {
            return false;
        }
        try {
            URI baseUri = URI.create(base);
            URI targetUri = URI.create(url);
            if (!"https".equalsIgnoreCase(targetUri.getScheme())
                    || !GitHubClient.sameOrigin(baseUri, targetUri)
                    || targetUri.getRawUserInfo() != null
                    || targetUri.getRawQuery() != null
                    || targetUri.getRawFragment() != null) {
                return false;
            }
            String rawPath = targetUri.getRawPath();
            if (rawPath == null || rawPath.contains("%2e") || rawPath.contains("%2E") || rawPath.contains("%2f") || rawPath.contains("%2F")) {
                return false;
            }
            String basePath = baseUri.getRawPath() == null ? "" : baseUri.getRawPath().replaceAll("/+$", "");
            String expectedPrefix = basePath + "/" + repo + "/releases/";
            if (!rawPath.startsWith(expectedPrefix)) {
                return false;
            }
            for (String segment : rawPath.split("/")) {
                if (".".equals(segment) || "..".equals(segment)) {
                    return false;
                }
            }
            return targetUri.normalize().getRawPath().startsWith(expectedPrefix);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
