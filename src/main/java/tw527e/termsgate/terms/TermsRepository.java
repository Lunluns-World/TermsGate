package tw527e.termsgate.terms;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.slf4j.Logger;

/**
 * 保存目前有效的條款資料，負責讀取、合併與寫入快取。
 *
 * <p>讀取規則：
 * <ul>
 *   <li>tag 讀不到（GitHub 無法連線等）→ 全部沿用目前資料</li>
 *   <li>某份條款 json 格式錯誤或不存在 → 該份沿用上一份有效資料（保留當時的 tag）</li>
 *   <li>沒有可沿用的資料 → 該份條款沒有資料，由呼叫端依 fail_open 處理</li>
 * </ul>
 */
public final class TermsRepository {

    private final TermsSource source;
    private final TermsCache cache;
    private final Logger logger;

    private volatile TermsSnapshot current = TermsSnapshot.EMPTY;
    private CompletableFuture<RefreshResult> inFlight;

    public TermsRepository(TermsSource source, TermsCache cache, Logger logger) {
        this.source = source;
        this.cache = cache;
        this.logger = logger;
    }

    public TermsSnapshot snapshot() {
        return current;
    }

    /** 啟動時先從本機快取載入，讓 GitHub 讀取完成前也有資料可用。 */
    public void loadCache(String repo, List<String> documents) {
        TermsSnapshot cached = cache.load(repo, documents);
        current = cached;
        if (!cached.documents().isEmpty()) {
            logger.info("已從本機快取載入條款：{}", cached.documents().keySet());
        }
    }

    /** 重新讀取。若已有讀取進行中，回傳同一個結果，不重複送出請求。 */
    public synchronized CompletableFuture<RefreshResult> refresh(String repo, List<String> documents) {
        if (inFlight != null && !inFlight.isDone()) {
            return inFlight;
        }
        List<String> docs = List.copyOf(documents);
        CompletableFuture<RefreshResult> future = source.latestRelease(repo)
                .thenCompose(release -> fetchAll(repo, release, docs))
                .exceptionally(error -> {
                    String reason = describe(error);
                    logger.warn("無法取得 {} 的最新 release，沿用目前資料：{}", repo, reason);
                    TermsSnapshot kept = retain(current, repo, docs);
                    current = kept;
                    return new RefreshResult(null, List.of(), Map.of("*", reason), missing(kept, docs));
                });
        inFlight = future;
        return future;
    }

    private CompletableFuture<RefreshResult> fetchAll(String repo, ReleaseInfo release, List<String> docs) {
        String tag = release.tag();
        Map<String, CompletableFuture<Outcome>> pending = new LinkedHashMap<>();
        for (String doc : docs) {
            pending.put(doc, source.document(repo, tag, doc)
                    .handle((body, error) -> outcome(repo, tag, doc, body, error)));
        }
        return CompletableFuture.allOf(pending.values().toArray(CompletableFuture[]::new))
                .thenApply(ignored -> merge(repo, release, docs, pending));
    }

    private Outcome outcome(String repo, String tag, String doc, Optional<String> body, Throwable error) {
        if (error != null) {
            return Outcome.failure(describe(error));
        }
        if (body.isEmpty()) {
            return Outcome.failure("tag " + tag + " 中找不到 terms/" + doc + ".json");
        }
        try {
            return Outcome.success(new LoadedDocument(repo, tag, TermsParser.parse(body.get(), doc), body.get()));
        } catch (TermsParseException e) {
            return Outcome.failure("json 格式錯誤：" + e.getMessage());
        }
    }

    private RefreshResult merge(String repo, ReleaseInfo release, List<String> docs,
                                Map<String, CompletableFuture<Outcome>> pending) {
        String tag = release.tag();
        TermsSnapshot previous = current;
        Map<String, LoadedDocument> next = new LinkedHashMap<>();
        List<String> updated = new ArrayList<>();
        Map<String, String> failures = new LinkedHashMap<>();
        for (String doc : docs) {
            Outcome outcome = pending.get(doc).join();
            if (outcome.document != null) {
                next.put(doc, outcome.document);
                updated.add(doc);
                continue;
            }
            failures.put(doc, outcome.error);
            Optional<LoadedDocument> old = previous.get(doc).filter(d -> d.repo().equals(repo));
            if (old.isPresent()) {
                next.put(doc, old.get());
                logger.warn("條款 {} 讀取失敗，沿用 tag {} 的資料：{}", doc, old.get().tag(), outcome.error);
            } else {
                logger.warn("條款 {} 讀取失敗，且沒有可沿用的資料：{}", doc, outcome.error);
            }
        }
        // Release 資訊一律換成最新的；沿用舊 tag 的條款不會顯示修改紀錄（見 Changelog）
        TermsSnapshot snapshot = new TermsSnapshot(next, Optional.of(release));
        current = snapshot;
        cache.save(snapshot);
        if (failures.isEmpty()) {
            logger.info("已讀取條款 tag {}：{}", tag, updated);
        }
        return new RefreshResult(tag, updated, failures, missing(snapshot, docs));
    }

    /** 只保留同一倉庫、仍在清單中的條款，順序依清單。 */
    private static TermsSnapshot retain(TermsSnapshot snapshot, String repo, List<String> docs) {
        Map<String, LoadedDocument> kept = new LinkedHashMap<>();
        for (String doc : docs) {
            snapshot.get(doc).filter(d -> d.repo().equals(repo)).ifPresent(d -> kept.put(doc, d));
        }
        return new TermsSnapshot(kept, snapshot.release().filter(r -> r.repo().equals(repo)));
    }

    private static List<String> missing(TermsSnapshot snapshot, List<String> docs) {
        return docs.stream().filter(doc -> snapshot.get(doc).isEmpty()).toList();
    }

    private static String describe(Throwable error) {
        Throwable cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return message == null ? cause.getClass().getSimpleName() : message;
    }

    private record Outcome(LoadedDocument document, String error) {
        static Outcome success(LoadedDocument document) {
            return new Outcome(document, null);
        }

        static Outcome failure(String error) {
            return new Outcome(null, error);
        }
    }
}
