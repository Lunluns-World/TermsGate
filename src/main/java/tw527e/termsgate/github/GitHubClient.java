package tw527e.termsgate.github;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import com.google.gson.JsonObject;
import tw527e.termsgate.terms.ReleaseInfo;
import tw527e.termsgate.terms.TermsDates;
import tw527e.termsgate.terms.TermsFetchException;
import tw527e.termsgate.terms.TermsSource;

/**
 * 從 GitHub 讀取條款。release tag 用 GitHub API（未驗證每小時 60 次），
 * 條款 json 一律讀 tag 底下的檔案（raw.githubusercontent.com，不計入 API 次數）。
 */
public final class GitHubClient implements TermsSource {

    /** tag 會被放進網址路徑，只接受安全字元。 */
    private static final Pattern TAG = Pattern.compile("[A-Za-z0-9._+\\-/]{1,100}");
    private static final int MAX_BODY = 1024 * 1024;
    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    private final HttpClient http;
    private final String userAgent;

    public GitHubClient(String pluginVersion) {
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        this.userAgent = "TermsGate/" + pluginVersion;
    }

    @Override
    public CompletableFuture<ReleaseInfo> latestRelease(String repo) {
        HttpRequest request = request("https://api.github.com/repos/" + repo + "/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .build();
        return send(request).thenApply(response -> {
            int code = response.statusCode();
            if (code == 404) {
                throw new TermsFetchException("倉庫 " + repo + " 不存在或沒有任何 release");
            }
            if (code == 403 || code == 429) {
                throw new TermsFetchException(rateLimitMessage(response));
            }
            if (code != 200) {
                throw new TermsFetchException("GitHub API 回應 HTTP " + code);
            }
            ReleaseInfo release = parseRelease(repo, response.body());
            String tag = release.tag();
            if (!TAG.matcher(tag).matches() || tag.contains("..") || tag.startsWith("/") || tag.endsWith("/")) {
                throw new TermsFetchException("release tag 含有不支援的字元：" + tag);
            }
            return release;
        });
    }

    @Override
    public CompletableFuture<Optional<String>> document(String repo, String tag, String document) {
        HttpRequest request = request(
                "https://raw.githubusercontent.com/" + repo + "/" + tag + "/terms/" + document + ".json").build();
        return send(request).thenApply(response -> {
            int code = response.statusCode();
            if (code == 404) {
                return Optional.empty();
            }
            if (code != 200) {
                throw new TermsFetchException("讀取 terms/" + document + ".json 回應 HTTP " + code);
            }
            return Optional.of(response.body());
        });
    }

    private HttpRequest.Builder request(String url) {
        return HttpRequest.newBuilder(URI.create(url))
                .timeout(TIMEOUT)
                .header("User-Agent", userAgent)
                .GET();
    }

    private CompletableFuture<HttpResponse<String>> send(HttpRequest request) {
        return http.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray())
                .handle((response, error) -> {
                    if (error != null) {
                        throw new TermsFetchException("無法連線到 " + request.uri().getHost() + "：" + error.getMessage(), error);
                    }
                    if (response.body().length > MAX_BODY) {
                        throw new TermsFetchException(request.uri().getPath() + " 超過大小上限");
                    }
                    return new StringResponse(response, new String(response.body(), StandardCharsets.UTF_8));
                });
    }

    /** 解析 releases/latest 的回應。body 與 html_url 缺少或格式不對時當作空字串，不影響條款讀取。 */
    static ReleaseInfo parseRelease(String repo, String body) {
        try {
            JsonElement root = JsonParser.parseString(body);
            if (!root.isJsonObject()) {
                throw new TermsFetchException("GitHub API 回應缺少 tag_name");
            }
            JsonObject object = root.getAsJsonObject();
            String tag = stringField(object, "tag_name");
            if (tag == null) {
                throw new TermsFetchException("GitHub API 回應缺少 tag_name");
            }
            return new ReleaseInfo(repo, tag, stringField(object, "body"), stringField(object, "html_url"));
        } catch (JsonParseException e) {
            throw new TermsFetchException("GitHub API 回應不是有效的 json", e);
        }
    }

    private static String stringField(JsonObject object, String name) {
        JsonElement value = object.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            return null;
        }
        return value.getAsString();
    }

    private static String rateLimitMessage(HttpResponse<?> response) {
        Optional<String> remaining = response.headers().firstValue("x-ratelimit-remaining");
        Optional<String> reset = response.headers().firstValue("x-ratelimit-reset");
        if (remaining.isPresent() && remaining.get().equals("0") && reset.isPresent()) {
            try {
                ZonedDateTime at = Instant.ofEpochSecond(Long.parseLong(reset.get())).atZone(TermsDates.ZONE);
                return "超過 GitHub API 次數限制，" + at.format(DateTimeFormatter.ofPattern("HH:mm")) + " 後重設";
            } catch (NumberFormatException ignored) {
                // 落到下面的通用訊息
            }
        }
        return "GitHub API 拒絕請求（HTTP " + response.statusCode() + "），可能超過次數限制";
    }

    /** 把 byte[] 回應包成字串回應，保留狀態碼與標頭。 */
    private record StringResponse(HttpResponse<byte[]> raw, String body) implements HttpResponse<String> {
        @Override public int statusCode() { return raw.statusCode(); }
        @Override public HttpRequest request() { return raw.request(); }
        @Override public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
        @Override public java.net.http.HttpHeaders headers() { return raw.headers(); }
        @Override public Optional<javax.net.ssl.SSLSession> sslSession() { return raw.sslSession(); }
        @Override public URI uri() { return raw.uri(); }
        @Override public HttpClient.Version version() { return raw.version(); }
    }
}
