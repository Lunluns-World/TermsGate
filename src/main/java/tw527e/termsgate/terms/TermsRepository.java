package tw527e.termsgate.terms;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.slf4j.Logger;
import tw527e.termsgate.config.GitHubConfig;

/**
 * 保存目前有效的條款資料，負責讀取、合併與寫入快取。
 *
 * <p>讀取規則：
 * <ul>
 *   <li>每次更新固定持有一份不可變的 {@link GitHubConfig} 與世代號，設定變更時不會與舊來源混用</li>
 *   <li>tag 讀不到（GitHub 無法連線等）→ 全部沿用同一來源的目前資料</li>
 *   <li>某份條款 json 格式錯誤或不存在 → 該份沿用同一來源上一份有效資料（保留當時的 tag）</li>
 *   <li>沒有可沿用的資料 → 該份條款沒有資料，由呼叫端依 fail_open 處理</li>
 * </ul>
 */
public final class TermsRepository {

    private final TermsSource source;
    private final TermsCache cache;
    private final Logger logger;

    private volatile TermsSnapshot current = TermsSnapshot.EMPTY;
    private volatile String currentRepo = "";
    private volatile String currentSourceKey = GitHubConfig.DEFAULT.sourceKey();
    private volatile boolean initialFetchLogged;
    private volatile Runnable onSnapshotChanged = () -> { };

    private long generation;
    private RefreshKey inFlightKey;
    private CompletableFuture<RefreshResult> inFlight;
    private AtomicBoolean inFlightManual;

    public TermsRepository(TermsSource source, TermsCache cache, Logger logger) {
        this.source = source;
        this.cache = cache;
        this.logger = logger;
    }

    /** 註冊快照更新後的回呼（例如讓 GateService 重新檢查既有 limbo session）。 */
    public void setOnSnapshotChanged(Runnable listener) {
        this.onSnapshotChanged = listener == null ? () -> { } : listener;
    }

    public TermsSnapshot snapshot() {
        return current;
    }

    /** 啟動時先從本機快取載入，讓 GitHub 讀取完成前也有資料可用。 */
    public synchronized void loadCache(String repo, List<String> documents) {
        loadCache(repo, documents, GitHubConfig.DEFAULT);
    }

    public synchronized void loadCache(String repo, List<String> documents, GitHubConfig github) {
        String sourceKey = github.sourceKey();
        TermsSnapshot cached = cache.load(repo, documents, sourceKey);
        current = cached;
        currentRepo = repo;
        currentSourceKey = sourceKey;
        if (!cached.documents().isEmpty()) {
            logger.info("已從本機快取載入條款：{}", cached.documents().keySet());
        }
    }

    /**
     * 設定重載後立即與新的倉庫／來源／必要條款清單同步，避免在 GitHub 抓取完成前
     * 以舊倉庫或舊來源的快照放行玩家；同時推進世代號使未完成的舊抓取結果被丟棄。
     */
    public synchronized void syncConfig(String repo, List<String> documents, GitHubConfig github) {
        List<String> docs = List.copyOf(documents);
        String sourceKey = github.sourceKey();
        boolean sourceChanged = !repo.equals(currentRepo) || !sourceKey.equals(currentSourceKey);
        if (sourceChanged) {
            generation++;
            inFlight = null;
            inFlightKey = null;
            inFlightManual = null;
            current = cache.load(repo, docs, sourceKey);
            currentRepo = repo;
            currentSourceKey = sourceKey;
        } else {
            TermsSnapshot retained = retain(current, repo, docs);
            if (!retained.equals(current)) {
                generation++;
                inFlight = null;
                inFlightKey = null;
                inFlightManual = null;
                current = retained;
            }
        }
    }

    /** 重新讀取（一般定時檢查，使用預設 GitHub 設定）。 */
    public CompletableFuture<RefreshResult> refresh(String repo, List<String> documents) {
        return refresh(repo, documents, false, GitHubConfig.DEFAULT);
    }

    /** 重新讀取（使用預設 GitHub 設定）。 */
    public CompletableFuture<RefreshResult> refresh(String repo, List<String> documents, boolean manual) {
        return refresh(repo, documents, manual, GitHubConfig.DEFAULT);
    }

    /**
     * 以不可變的 {@link GitHubConfig} 重新讀取條款。
     * <ul>
     *   <li>若已有完全相同來源與條款清單的請求進行中，共用同一個結果；若是手動觸發，仍保證輸出手動日誌</li>
     *   <li>若倉庫、條款清單或 GitHub 來源設定已變更，推進世代號並發起新請求，舊請求完成時不得覆寫新世代資料</li>
     * </ul>
     */
    public synchronized CompletableFuture<RefreshResult> refresh(String repo, List<String> documents,
                                                                 boolean manual, GitHubConfig github) {
        List<String> docs = List.copyOf(documents);
        RefreshKey key = new RefreshKey(repo, docs, github);
        if (inFlight != null && !inFlight.isDone() && key.equals(inFlightKey)) {
            if (manual && inFlightManual != null) {
                inFlightManual.set(true);
            }
            return inFlight;
        }
        long gen = ++generation;
        AtomicBoolean manualFlag = new AtomicBoolean(manual);
        inFlightKey = key;
        inFlightManual = manualFlag;

        // 若倉庫或來源已更換，先嘗試載入該來源的本機快取（否則清空舊來源資料，避免沿用錯倉庫／錯鏡像的條款）
        if (!repo.equals(currentRepo) || !github.sourceKey().equals(currentSourceKey)) {
            current = cache.load(repo, docs, github.sourceKey());
            currentRepo = repo;
            currentSourceKey = github.sourceKey();
        }

        CompletableFuture<RefreshResult> future = source.latestRelease(repo, github)
                .thenCompose(release -> fetchAll(repo, release, docs, github, gen, manualFlag))
                .exceptionally(error -> {
                    String reason = describe(error);
                    synchronized (TermsRepository.this) {
                        if (gen != generation) {
                            return new RefreshResult(null, List.of(), Map.of("*", reason), docs);
                        }
                        logger.warn("無法取得 {} 的最新 release，沿用目前資料：{}", repo, reason);
                        TermsSnapshot kept = retain(current, repo, docs);
                        current = kept;
                        return new RefreshResult(null, List.of(), Map.of("*", reason), missing(kept, docs));
                    }
                });
        inFlight = future;
        return future;
    }

    private static final int FETCH_BATCH_SIZE = 4;

    private CompletableFuture<RefreshResult> fetchAll(String repo, ReleaseInfo release, List<String> docs,
                                                      GitHubConfig github, long gen, AtomicBoolean manualFlag) {
        String tag = release.tag();
        Map<String, CompletableFuture<Outcome>> pending = new LinkedHashMap<>();
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (int i = 0; i < docs.size(); i += FETCH_BATCH_SIZE) {
            List<String> batch = docs.subList(i, Math.min(i + FETCH_BATCH_SIZE, docs.size()));
            chain = chain.thenCompose(ignored -> {
                synchronized (TermsRepository.this) {
                    if (gen != generation) {
                        return CompletableFuture.completedFuture(null);
                    }
                }
                List<CompletableFuture<Outcome>> batchFutures = new ArrayList<>(batch.size());
                for (String doc : batch) {
                    CompletableFuture<Outcome> f = source.document(repo, tag, doc, github)
                            .handle((body, error) -> outcome(repo, tag, doc, body, error));
                    pending.put(doc, f);
                    batchFutures.add(f);
                }
                return CompletableFuture.allOf(batchFutures.toArray(CompletableFuture[]::new));
            });
        }
        return chain.thenApply(ignored -> merge(repo, release, docs, github, pending, gen, manualFlag));
    }

    private Outcome outcome(String repo, String tag, String doc, Optional<String> body, Throwable error) {
        if (error != null) {
            return Outcome.failure(describe(error));
        }
        if (body.isEmpty()) {
            return Outcome.failure("tag " + tag + " 中找不到該條款的 json");
        }
        try {
            return Outcome.success(new LoadedDocument(repo, tag, TermsParser.parse(body.get(), doc), body.get()));
        } catch (TermsParseException e) {
            return Outcome.failure("json 格式錯誤：" + e.getMessage());
        }
    }

    private RefreshResult merge(String repo, ReleaseInfo release, List<String> docs, GitHubConfig github,
                                Map<String, CompletableFuture<Outcome>> pending, long gen, AtomicBoolean manualFlag) {
        boolean notifyChanged = false;
        RefreshResult result;
        synchronized (this) {
            if (gen != generation) {
                // 已被更新世代取代，丟棄過期結果，不覆寫目前快照與快取，並回報已由較新重載取代
                return new RefreshResult(null, List.of(), Map.of("*", "已被較新的條款重載取代"), List.of());
            }
            String tag = release.tag();
            TermsSnapshot previous = current;
            Map<String, LoadedDocument> next = new LinkedHashMap<>();
            List<String> updated = new ArrayList<>();
            Map<String, String> failures = new LinkedHashMap<>();
            long aggregateChars = 0;
            for (String doc : docs) {
                CompletableFuture<Outcome> future = pending.get(doc);
                Outcome outcome = future == null ? Outcome.failure("已取消") : future.join();
                if (outcome.document != null) {
                    long docSize = outcome.document.rawJson() == null ? 0 : outcome.document.rawJson().length();
                    if (aggregateChars + docSize > TermsCache.MAX_CACHE_BYTES) {
                        outcome = Outcome.failure("條款總大小超過上限");
                    } else {
                        aggregateChars += docSize;
                        next.put(doc, outcome.document);
                        updated.add(doc);
                        continue;
                    }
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
            boolean changed = !previous.equals(snapshot);
            current = snapshot;
            currentRepo = repo;
            currentSourceKey = github.sourceKey();
            if (changed || !initialFetchLogged) {
                cache.save(snapshot, github.sourceKey());
            }
            if (failures.isEmpty()) {
                boolean first = !initialFetchLogged;
                initialFetchLogged = true;
                if (first || manualFlag.get()) {
                    logger.info("已讀取條款 tag {}：{}", tag, updated);
                } else if (changed) {
                    logger.info("偵測到新版本條款 tag {}：{}", tag, updated);
                } else {
                    logger.debug("定時檢查條款無變更（tag {}）", tag);
                }
            }
            notifyChanged = changed;
            result = new RefreshResult(tag, updated, failures, missing(snapshot, docs));
        }
        if (notifyChanged) {
            onSnapshotChanged.run();
        }
        return result;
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

    private record RefreshKey(String repo, List<String> documents, GitHubConfig github) {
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
