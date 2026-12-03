package tw527e.termsgate.config;

import java.net.URI;

/** GitHub 連線與條款路徑相關設定。 */
public record GitHubConfig(
        String webBaseUrl,
        String apiBaseUrl,
        String rawBaseUrl,
        String termsPathTemplate,
        String token,
        boolean sendTokenToRaw,
        int connectTimeoutSeconds,
        int requestTimeoutSeconds,
        int maxResponseBytes) {

    public static final String DEFAULT_WEB_BASE_URL = "https://github.com";
    public static final String DEFAULT_API_BASE_URL = "https://api.github.com";
    public static final String DEFAULT_RAW_BASE_URL = "https://raw.githubusercontent.com";
    public static final String DEFAULT_TERMS_PATH_TEMPLATE = "terms/{document}.json";
    public static final int DEFAULT_CONNECT_TIMEOUT_SECONDS = 10;
    public static final int DEFAULT_REQUEST_TIMEOUT_SECONDS = 15;
    public static final int DEFAULT_MAX_RESPONSE_BYTES = 1024 * 1024;

    public static final GitHubConfig DEFAULT = new GitHubConfig(
            DEFAULT_WEB_BASE_URL,
            DEFAULT_API_BASE_URL,
            DEFAULT_RAW_BASE_URL,
            DEFAULT_TERMS_PATH_TEMPLATE,
            "",
            false,
            DEFAULT_CONNECT_TIMEOUT_SECONDS,
            DEFAULT_REQUEST_TIMEOUT_SECONDS,
            DEFAULT_MAX_RESPONSE_BYTES);

    public GitHubConfig(String webBaseUrl, String apiBaseUrl, String rawBaseUrl, String termsPathTemplate,
                        String token, int connectTimeoutSeconds, int requestTimeoutSeconds, int maxResponseBytes) {
        this(webBaseUrl, apiBaseUrl, rawBaseUrl, termsPathTemplate, token, false,
                connectTimeoutSeconds, requestTimeoutSeconds, maxResponseBytes);
    }

    public boolean hasToken() {
        return token != null && !token.isEmpty();
    }

    /**
     * 判斷向 {@code rawBaseUrl} 請求時是否允許附上 Token：
     * 同來源、預設官方 GitHub 組合（api.github.com + raw.githubusercontent.com），或明確設定 {@code sendTokenToRaw=true} 時才送出。
     */
    public boolean shouldSendTokenToRaw() {
        if (!hasToken()) {
            return false;
        }
        if (sendTokenToRaw) {
            return true;
        }
        URI api = URI.create(apiBaseUrl);
        URI raw = URI.create(rawBaseUrl);
        if (api.getHost() != null && api.getHost().equalsIgnoreCase(raw.getHost())
                && effectivePort(api) == effectivePort(raw)) {
            return true;
        }
        return "api.github.com".equalsIgnoreCase(api.getHost())
                && "raw.githubusercontent.com".equalsIgnoreCase(raw.getHost());
    }

    /** 用來識別條款來源的鍵（不含敏感 Token），避免切換鏡像或路徑樣板後誤載舊快取。 */
    public String sourceKey() {
        return apiBaseUrl + "|" + rawBaseUrl + "|" + termsPathTemplate;
    }

    /** 將樣板中的 {@code {document}} 替換為條款代號。 */
    public String resolveTermsPath(String document) {
        return termsPathTemplate.replace("{document}", document);
    }

    private static int effectivePort(URI uri) {
        return uri.getPort() >= 0 ? uri.getPort() : 443;
    }

    @Override
    public String toString() {
        // 避免 token 被印到日誌
        return "GitHubConfig[webBaseUrl=" + webBaseUrl
                + ", apiBaseUrl=" + apiBaseUrl
                + ", rawBaseUrl=" + rawBaseUrl
                + ", termsPathTemplate=" + termsPathTemplate
                + ", hasToken=" + hasToken()
                + ", sendTokenToRaw=" + sendTokenToRaw
                + ", connectTimeoutSeconds=" + connectTimeoutSeconds
                + ", requestTimeoutSeconds=" + requestTimeoutSeconds
                + ", maxResponseBytes=" + maxResponseBytes + "]";
    }
}
