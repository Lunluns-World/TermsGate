package tw527e.termsgate.terms;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import tw527e.termsgate.config.GitHubConfig;
import tw527e.termsgate.github.GitHubClient;

/** 條款資料的本機快取（plugin data folder 中的 terms-cache.json）。 */
public final class TermsCache {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    /** 2：新增 release（修改紀錄）；3：新增 sourceKey（區分不同 GitHub 鏡像與路徑樣板）。仍相容格式 1 與 2。 */
    private static final int FORMAT = 3;
    static final long MAX_CACHE_BYTES = 16L * 1024 * 1024;

    private final Path file;
    private final Logger logger;

    public TermsCache(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    /** 寫入快取（使用預設 GitHub 來源鍵）。 */
    public synchronized void save(TermsSnapshot snapshot) {
        save(snapshot, GitHubConfig.DEFAULT.sourceKey());
    }

    /** 寫入快取；先檢查聚合大小再寫暫存檔取代，避免寫到一半留下壞檔或記憶體暴漲。 */
    public synchronized void save(TermsSnapshot snapshot, String sourceKey) {
        long estimated = 0;
        List<Entry> entries = new ArrayList<>();
        for (LoadedDocument doc : snapshot.documents().values()) {
            String raw = doc.rawJson() == null ? "" : doc.rawJson();
            estimated += raw.length() * 2L + 256L;
            if (estimated > MAX_CACHE_BYTES) {
                logger.warn("條款快取聚合大小超過上限，略過寫入 {}", file);
                return;
            }
            entries.add(new Entry(doc.repo(), doc.tag(), doc.document().document(), raw));
        }
        Release release = snapshot.release()
                .map(r -> new Release(r.repo(), r.tag(), r.body(), r.htmlUrl()))
                .orElse(null);
        String json = GSON.toJson(new CacheFile(FORMAT, sourceKey, entries, release));
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_CACHE_BYTES) {
            logger.warn("條款快取大小超過上限，略過寫入 {}", file);
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            logger.warn("無法寫入條款快取 {}：{}", file, e.getMessage());
        }
    }

    /** 讀取快取（預設來源鍵）。 */
    public synchronized TermsSnapshot load(String repo, List<String> documents) {
        return load(repo, documents, GitHubConfig.DEFAULT.sourceKey());
    }

    /**
     * 讀取快取中屬於該倉庫與來源、且在清單中的條款。每份條款重新以 {@link TermsParser} 驗證，
     * 無效的項目略過；快取不存在、過大或損壞時回傳空的資料。
     */
    public synchronized TermsSnapshot load(String repo, List<String> documents, String sourceKey) {
        if (Files.notExists(file)) {
            return TermsSnapshot.EMPTY;
        }
        CacheFile cache;
        try {
            long size = Files.size(file);
            if (size > MAX_CACHE_BYTES) {
                logger.warn("條款快取檔案過大（{} bytes），略過", size);
                return TermsSnapshot.EMPTY;
            }
            cache = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), CacheFile.class);
        } catch (IOException | JsonParseException e) {
            logger.warn("條款快取損壞，略過：{}", e.getMessage());
            return TermsSnapshot.EMPTY;
        }
        if (cache == null || cache.format < 1 || cache.format > FORMAT || cache.documents == null) {
            logger.warn("條款快取格式不符，略過");
            return TermsSnapshot.EMPTY;
        }
        // 格式 1/2 沒有 sourceKey：視為預設 GitHub 來源；格式 3 必須帶有明確且相符的 sourceKey
        if (cache.format >= 3 && (cache.sourceKey == null || cache.sourceKey.isBlank())) {
            logger.warn("條款快取缺少 sourceKey，略過");
            return TermsSnapshot.EMPTY;
        }
        String cachedSource = cache.sourceKey == null ? GitHubConfig.DEFAULT.sourceKey() : cache.sourceKey;
        if (sourceKey != null && !sourceKey.equals(cachedSource)) {
            return TermsSnapshot.EMPTY;
        }

        Map<String, LoadedDocument> found = new LinkedHashMap<>();
        for (Entry entry : cache.documents) {
            if (entry == null || !repo.equals(entry.repo) || !documents.contains(entry.document)
                    || !GitHubClient.isValidTag(entry.tag) || entry.json == null) {
                continue;
            }
            try {
                TermsDocument parsed = TermsParser.parse(entry.json, entry.document);
                found.put(entry.document, new LoadedDocument(entry.repo, entry.tag, parsed, entry.json));
            } catch (TermsParseException e) {
                logger.warn("快取中的條款 {} 無效，略過：{}", entry.document, e.getMessage());
            }
        }
        Map<String, LoadedDocument> ordered = new LinkedHashMap<>();
        for (String document : documents) {
            if (found.containsKey(document)) {
                ordered.put(document, found.get(document));
            }
        }
        Optional<ReleaseInfo> release = Optional.ofNullable(cache.release)
                .filter(r -> repo.equals(r.repo) && GitHubClient.isValidTag(r.tag))
                .map(r -> new ReleaseInfo(r.repo, r.tag, r.body, r.htmlUrl));
        return new TermsSnapshot(ordered, release);
    }

    private record CacheFile(int format, String sourceKey, List<Entry> documents, Release release) {
    }

    private record Release(String repo, String tag, String body, String htmlUrl) {
    }

    private record Entry(String repo, String tag, String document, String json) {
    }
}
