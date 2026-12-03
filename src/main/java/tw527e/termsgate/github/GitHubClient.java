package tw527e.termsgate.github;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import tw527e.termsgate.config.GitHubConfig;
import tw527e.termsgate.terms.ReleaseInfo;
import tw527e.termsgate.terms.TermsDates;
import tw527e.termsgate.terms.TermsFetchException;
import tw527e.termsgate.terms.TermsSource;

/**
 * 從 GitHub 讀取條款。release tag 用 GitHub API（未驗證每小時 60 次；可設定 token 提高上限），
 * 條款 json 一律讀 tag 底下的檔案（預設 raw.githubusercontent.com，不計入 API 次數）。
 */
public final class GitHubClient implements TermsSource {

    /** tag 會被放進網址路徑，只接受安全字元。 */
    private static final Pattern TAG = Pattern.compile("[A-Za-z0-9._+\\-/]{1,100}");
    private static final int MAX_REDIRECTS = 5;
    private static final Set<String> OFFICIAL_GITHUB_HOSTS = Set.of(
            "api.github.com",
            "raw.githubusercontent.com",
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com");

    private final Supplier<GitHubConfig> configSupplier;
    private final Supplier<ZoneId> zoneSupplier;
    private final String userAgent;

    private volatile int cachedConnectTimeout;
    private volatile HttpClient cachedHttp;

    public GitHubClient(String pluginVersion) {
        this(pluginVersion, () -> GitHubConfig.DEFAULT, () -> TermsDates.ZONE);
    }

    public GitHubClient(String pluginVersion, Supplier<GitHubConfig> configSupplier, Supplier<ZoneId> zoneSupplier) {
        this.userAgent = "TermsGate/" + pluginVersion;
        this.configSupplier = configSupplier;
        this.zoneSupplier = zoneSupplier;
    }

    public static boolean isValidTag(String tag) {
        if (tag == null || !TAG.matcher(tag).matches() || tag.startsWith("/") || tag.endsWith("/") || tag.contains("//")) {
            return false;
        }
        for (String segment : tag.split("/")) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public CompletableFuture<ReleaseInfo> latestRelease(String repo) {
        return latestRelease(repo, configSupplier.get());
    }

    @Override
    public CompletableFuture<ReleaseInfo> latestRelease(String repo, GitHubConfig config) {
        String url = config.apiBaseUrl() + "/repos/" + repo + "/releases/latest";
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(config.requestTimeoutSeconds());
        return sendWithRedirects(URI.create(url), config, true, config.hasToken(), 0, deadlineNanos).thenApply(response -> {
            int code = response.statusCode();
            if (code == 404) {
                throw new TermsFetchException("倉庫 " + repo + " 不存在或沒有任何 release");
            }
            if (code == 403 || code == 429) {
                throw new TermsFetchException(rateLimitMessage(response, zoneSupplier.get()));
            }
            if (code != 200) {
                throw new TermsFetchException("GitHub API 回應 HTTP " + code);
            }
            ReleaseInfo release = parseRelease(repo, response.body());
            if (!isValidTag(release.tag())) {
                throw new TermsFetchException("release tag 含有不支援的字元：" + sanitizeError(release.tag()));
            }
            return release;
        });
    }

    @Override
    public CompletableFuture<Optional<String>> document(String repo, String tag, String document) {
        return document(repo, tag, document, configSupplier.get());
    }

    @Override
    public CompletableFuture<Optional<String>> document(String repo, String tag, String document, GitHubConfig config) {
        String path = config.resolveTermsPath(document);
        String url = config.rawBaseUrl() + "/" + repo + "/" + tag + "/" + path;
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(config.requestTimeoutSeconds());
        return sendWithRedirects(URI.create(url), config, false, config.shouldSendTokenToRaw(), 0, deadlineNanos)
                .thenApply(response -> {
                    int code = response.statusCode();
                    if (code == 404) {
                        return Optional.empty();
                    }
                    if (code != 200) {
                        throw new TermsFetchException("讀取 " + path + " 回應 HTTP " + code);
                    }
                    return Optional.of(response.body());
                });
    }

    private HttpClient httpClient(int connectTimeoutSeconds) {
        HttpClient client = cachedHttp;
        if (client != null && cachedConnectTimeout == connectTimeoutSeconds) {
            return client;
        }
        synchronized (this) {
            if (cachedHttp != null && cachedConnectTimeout == connectTimeoutSeconds) {
                return cachedHttp;
            }
            // 手動處理重新導向以限制允許來源、強制 HTTPS 並在跨網域時移除 Authorization 標頭
            cachedHttp = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(connectTimeoutSeconds))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
            cachedConnectTimeout = connectTimeoutSeconds;
            return cachedHttp;
        }
    }

    private static final int MAX_REDIRECT_BODY_BYTES = 8 * 1024;

    private CompletableFuture<SimpleResponse> sendWithRedirects(URI uri, GitHubConfig config, boolean apiHeaders,
                                                                boolean sendAuth, int redirectDepth,
                                                                long deadlineNanos) {
        long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        if (remainingMs <= 0) {
            return CompletableFuture.failedFuture(new TermsFetchException(
                    "讀取 " + uri.getHost() + " 逾時（超過 " + config.requestTimeoutSeconds() + " 秒）"));
        }
        HttpRequest request;
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofMillis(remainingMs))
                    .header("User-Agent", userAgent)
                    .GET();
            if (apiHeaders) {
                builder.header("Accept", "application/vnd.github+json")
                        .header("X-GitHub-Api-Version", "2022-11-28");
            }
            if (sendAuth && config.hasToken()) {
                builder.header("Authorization", "Bearer " + config.token());
            }
            request = builder.build();
        } catch (IllegalArgumentException e) {
            // 避免例外訊息回顯敏感標頭或無效網址
            return CompletableFuture.failedFuture(new TermsFetchException("無法建立請求至 " + uri.getHost()));
        }

        int maxBytes = config.maxResponseBytes();
        String safePath = sanitizeError(uri.getRawPath());
        CompletableFuture<HttpResponse<byte[]>> rawFuture = httpClient(config.connectTimeoutSeconds())
                .sendAsync(request, responseInfo -> isRedirect(responseInfo.statusCode())
                        ? new BoundedBodySubscriber(MAX_REDIRECT_BODY_BYTES, safePath)
                        : new BoundedBodySubscriber(maxBytes, safePath));

        // 以獨立的 guarded future 計時：逾時時 rawFuture 尚未完成，因此 cancel(true) 能真正中止底層 HTTP 串流
        CompletableFuture<HttpResponse<byte[]>> guarded = new CompletableFuture<>();
        rawFuture.whenComplete((resp, err) -> {
            if (err != null) {
                guarded.completeExceptionally(err);
            } else {
                guarded.complete(resp);
            }
        });
        CompletableFuture<HttpResponse<byte[]>> timedFuture = guarded
                .orTimeout(remainingMs, TimeUnit.MILLISECONDS)
                .whenComplete((ignored, error) -> {
                    if (error != null) {
                        rawFuture.cancel(true);
                    }
                });

        return timedFuture.thenCompose(response -> {
            int code = response.statusCode();
            if (isRedirect(code)) {
                if (redirectDepth >= MAX_REDIRECTS) {
                    return CompletableFuture.failedFuture(
                            new TermsFetchException("重新導向次數過多：" + uri.getHost()));
                }
                Optional<String> location = response.headers().firstValue("location");
                if (location.isEmpty()) {
                    return CompletableFuture.failedFuture(
                            new TermsFetchException("HTTP " + code + " 缺少 Location 標頭"));
                }
                URI next;
                try {
                    next = uri.resolve(location.get());
                } catch (IllegalArgumentException e) {
                    return CompletableFuture.failedFuture(new TermsFetchException("重新導向網址無效"));
                }
                if (!isAllowedRedirect(uri, next, config)) {
                    return CompletableFuture.failedFuture(
                            new TermsFetchException("拒絕不受信任的重新導向目標：" + sanitizeError(next.getHost())));
                }
                boolean sameOrigin = sameOrigin(uri, next);
                return sendWithRedirects(next, config, apiHeaders && sameOrigin,
                        sendAuth && sameOrigin, redirectDepth + 1, deadlineNanos);
            }
            String body = new String(response.body(), StandardCharsets.UTF_8);
            return CompletableFuture.completedFuture(new SimpleResponse(code, response.headers(), body));
        }).handle((response, error) -> {
            if (error != null) {
                Throwable cause = unwrap(error);
                if (cause instanceof TermsFetchException tfe) {
                    throw tfe;
                }
                if (cause instanceof TimeoutException) {
                    throw new TermsFetchException("讀取 " + uri.getHost() + " 逾時（超過 "
                            + config.requestTimeoutSeconds() + " 秒）");
                }
                throw new TermsFetchException("無法連線到 " + uri.getHost() + "：" + sanitizeError(cause.getMessage()), cause);
            }
            return response;
        });
    }

    /** 僅允許重新導向至同來源、設定中的 API／Raw 來源，或官方 GitHub 網域（且必須為 HTTPS）。 */
    static boolean isAllowedRedirect(URI from, URI to, GitHubConfig config) {
        if (to == null || !"https".equalsIgnoreCase(to.getScheme())
                || to.getHost() == null || to.getHost().isBlank()
                || to.getRawUserInfo() != null) {
            return false;
        }
        if (sameOrigin(from, to)) {
            return true;
        }
        URI api = URI.create(config.apiBaseUrl());
        URI raw = URI.create(config.rawBaseUrl());
        if (sameOrigin(api, to) || sameOrigin(raw, to)) {
            return true;
        }
        String fromHost = from.getHost() == null ? "" : from.getHost().toLowerCase(java.util.Locale.ROOT);
        String toHost = to.getHost().toLowerCase(java.util.Locale.ROOT);
        return OFFICIAL_GITHUB_HOSTS.contains(fromHost)
                && OFFICIAL_GITHUB_HOSTS.contains(toHost)
                && effectivePort(to) == 443;
    }

    public static boolean sameOrigin(URI a, URI b) {
        if (a.getScheme() == null || b.getScheme() == null || a.getHost() == null || b.getHost() == null) {
            return false;
        }
        return a.getScheme().equalsIgnoreCase(b.getScheme())
                && a.getHost().equalsIgnoreCase(b.getHost())
                && effectivePort(a) == effectivePort(b);
    }

    private static int effectivePort(URI uri) {
        int port = uri.getPort();
        if (port >= 0) {
            return port;
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static boolean isRedirect(int statusCode) {
        return statusCode == 301 || statusCode == 302 || statusCode == 303
                || statusCode == 307 || statusCode == 308;
    }

    private static Throwable unwrap(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && (cause instanceof CompletionException)) {
            cause = cause.getCause();
        }
        return cause;
    }

    private static String sanitizeError(String message) {
        if (message == null || message.isBlank()) {
            return "未知錯誤";
        }
        String cleaned = message.replaceAll("[\\p{Cntrl}]", " ").strip();
        return cleaned.length() > 160 ? cleaned.substring(0, 160) + "…" : cleaned;
    }

    /** 邊收邊計算位元組上限的 BodySubscriber，超過上限立即取消訂閱並失敗，避免無界緩衝 OOM。 */
    static final class BoundedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {

        private final int maxBytes;
        private final String path;
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private Flow.Subscription subscription;
        private boolean failed;

        BoundedBodySubscriber(int maxBytes, String path) {
            this.maxBytes = maxBytes;
            this.path = path;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            if (failed) {
                return;
            }
            for (ByteBuffer buf : items) {
                int remaining = buf.remaining();
                if (out.size() + remaining > maxBytes) {
                    failed = true;
                    if (subscription != null) {
                        subscription.cancel();
                    }
                    result.completeExceptionally(
                            new TermsFetchException(path + " 超過大小上限（" + maxBytes + " bytes）"));
                    return;
                }
                byte[] chunk = new byte[remaining];
                buf.get(chunk);
                out.writeBytes(chunk);
            }
        }

        @Override
        public void onError(Throwable throwable) {
            if (!failed) {
                failed = true;
                result.completeExceptionally(throwable);
            }
        }

        @Override
        public void onComplete() {
            if (!failed) {
                result.complete(out.toByteArray());
            }
        }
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

    private static String rateLimitMessage(SimpleResponse response, ZoneId zone) {
        Optional<String> remaining = response.headers().firstValue("x-ratelimit-remaining");
        Optional<String> reset = response.headers().firstValue("x-ratelimit-reset");
        if (remaining.isPresent() && remaining.get().equals("0") && reset.isPresent()) {
            try {
                ZonedDateTime at = Instant.ofEpochSecond(Long.parseLong(reset.get()))
                        .atZone(zone == null ? TermsDates.ZONE : zone);
                return "超過 GitHub API 次數限制，" + at.format(DateTimeFormatter.ofPattern("HH:mm")) + " 後重設";
            } catch (NumberFormatException ignored) {
                // 落到下面的通用訊息
            }
        }
        return "GitHub API 拒絕請求（HTTP " + response.statusCode() + "），可能超過次數限制";
    }

    private record SimpleResponse(int statusCode, HttpHeaders headers, String body) {
    }
}
